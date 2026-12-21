package com.lagradost.cloudstream3.ui.player

import android.util.Log
import android.util.LruCache
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.APIHolder.unixTime
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

data class Cache(
    val linkCache: MutableSet<ExtractorLink>,
    val subtitleCache: MutableSet<SubtitleData>,
    /** When it was last updated */
    var lastCachedTimestamp: Long = unixTime,
    /** If it has fully loaded */
    var saturated: Boolean,
) {
    /** Bumped whenever the cache is cleared/expired; older in-flight extractions must not write. */
    @Volatile
    var generation: Long = 0L
}

class RepoLinkGenerator(
    episodes: List<ResultEpisode>,
    val page: LoadResponse? = null,
) : VideoGenerator<ResultEpisode>(episodes) {
    companion object {
        const val TAG = "RepoLink"
        private const val CACHE_SIZE = 50

        class RepoCache(maxSize: Int) : LruCache<Pair<String, String>, Cache>(maxSize) {
            fun clear() {
                evictAll()
            }

            operator fun set(key: Pair<String, String>, value: Cache) {
                put(key, value)
            }
        }

        val cache = RepoCache(CACHE_SIZE)

        private class InFlightExtraction(
            val generation: Long = 0L,
            val completion: CompletableDeferred<Boolean> = CompletableDeferred(),
            val linkListeners: CopyOnWriteArrayList<(ExtractorLink) -> Unit> = CopyOnWriteArrayList(),
            val subListeners: CopyOnWriteArrayList<(SubtitleData) -> Unit> = CopyOnWriteArrayList(),
        )

        private val inFlight = ConcurrentHashMap<Pair<String, String>, InFlightExtraction>()
    }

    override val hasCache = true
    override val canSkipLoading = true
    override fun getId(index: Int): Int? = videos.getOrNull(index)?.id

    // this is a simple array that is used to instantly load links if they are already loaded
    //var linkCache = Array<Set<ExtractorLink>>(size = episodes.size, init = { setOf() })
    //var subsCache = Array<Set<SubtitleData>>(size = episodes.size, init = { setOf() })

    private suspend fun joinInFlightExtraction(
        flight: InFlightExtraction,
        currentCache: Cache,
        sourceTypes: Set<ExtractorLinkType>,
        currentLinksUrls: MutableSet<String>,
        currentSubsUrls: MutableSet<String>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
    ): Boolean {
        val linkForwarder: (ExtractorLink) -> Unit = { link ->
            if (currentLinksUrls.add(link.url) && sourceTypes.contains(link.type)) {
                callback(link to null)
            }
        }
        val subForwarder: (SubtitleData) -> Unit = { sub ->
            if (currentSubsUrls.add(sub.url)) {
                subtitleCallback(sub)
            }
        }
        flight.linkListeners.add(linkForwarder)
        flight.subListeners.add(subForwarder)
        try {
            synchronized(currentCache) {
                currentCache.linkCache.forEach { link -> linkForwarder(link) }
                currentCache.subtitleCache.forEach { sub -> subForwarder(sub) }
            }
            return flight.completion.await()
        } finally {
            flight.linkListeners.remove(linkForwarder)
            flight.subListeners.remove(subForwarder)
        }
    }

    @Throws
    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean,
    ): Boolean {
        val current = videos.getOrNull(offset) ?: return false

        val cacheKey = current.apiName to "${current.id}:${current.data}"
        val currentCache = synchronized(cache) {
            cache[cacheKey] ?: Cache(
                mutableSetOf(),
                mutableSetOf(),
                unixTime,
                false
            ).also {
                cache[cacheKey] = it
            }
        }

        // These act as a general filter to prevent duplication of links or names
        // Avoid any possible ConcurrentModificationException
        val currentLinksUrls: MutableSet<String> =
            java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val currentSubsUrls: MutableSet<String> =
            java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        // Use atomics as otherwise we get race conditions when incrementing, while rare it did actually happen!
        val lastCountedSuffix = ConcurrentHashMap<String, AtomicInteger>()
        val maxExtractedQuality = AtomicInteger(0)

        if (!clearCache) {
            inFlight[cacheKey]?.let { existing ->
                val isCurrentGeneration = synchronized(currentCache) {
                    existing.generation == currentCache.generation
                }
                if (!isCurrentGeneration) return@let
                return joinInFlightExtraction(
                    existing,
                    currentCache,
                    sourceTypes,
                    currentLinksUrls,
                    currentSubsUrls,
                    callback,
                    subtitleCallback,
                )
            }
        }

        var flightToJoin: InFlightExtraction? = null
        var newFlight: InFlightExtraction? = null
        synchronized(currentCache) {
            val outdatedCache =
                unixTime - currentCache.lastCachedTimestamp > 60 * 20 // 20 minutes

            if (outdatedCache || clearCache) {
                currentCache.generation += 1
                currentCache.linkCache.clear()
                currentCache.subtitleCache.clear()
                currentCache.saturated = false
                // Any flight registered under the previous generation can no longer write
                // cache state; supersede it so the next caller starts a fresh extraction.
                inFlight.remove(cacheKey)
            } else if (currentCache.linkCache.isNotEmpty()) {
                Log.d(
                    TAG,
                    "Resumed previous loading from ${unixTime - currentCache.lastCachedTimestamp}s ago"
                )
            }

            // call all callbacks
            currentCache.linkCache.forEach { link ->
                currentLinksUrls.add(link.url)
                if (sourceTypes.contains(link.type)) {
                    callback(link to null)
                }
            }

            currentCache.subtitleCache.forEach { sub ->
                currentSubsUrls.add(sub.url)
                lastCountedSuffix.getOrPut(sub.originalName) { AtomicInteger(0) }.incrementAndGet()
                subtitleCallback(sub)
            }

            // this stops all execution if links are cached
            // no extra get requests
            if (currentCache.saturated) {
                return true
            }

            // Register the flight under the same lock that owns the generation bump, so two
            // concurrent refresh/clear calls cannot install an older-generation owner.
            val candidate = InFlightExtraction(generation = currentCache.generation)
            val existingFlight = inFlight.putIfAbsent(cacheKey, candidate)
            if (existingFlight != null) {
                flightToJoin = existingFlight
            } else {
                newFlight = candidate
            }
        }
        flightToJoin?.let { existing ->
            return joinInFlightExtraction(
                existing,
                currentCache,
                sourceTypes,
                currentLinksUrls,
                currentSubsUrls,
                callback,
                subtitleCallback,
            )
        }
        val mine = newFlight
            ?: throw IllegalStateException("No in-flight extraction was registered")

        var extractionResult = false
        try {
            val result = APIRepository(
                getApiFromNameNull(current.apiName) ?: throw Exception("This provider does not exist")
            ).loadLinks(
                current.data,
                isCasting = isCasting,
                subtitleCallback = { file ->
                    Log.d(TAG, "Loaded SubtitleFile")
                    val correctFile = PlayerSubtitleHelper.getSubtitleData(file)
                    if (correctFile.url.isBlank() || !currentSubsUrls.add(correctFile.url)) {
                        return@loadLinks
                    }

                    // this part makes sure that all names are unique for UX
                    val nameDecoded = correctFile.originalName.html().toString()
                        .trim() // `%3Ch1%3Esub%20name…` → `<h1>sub name…` → `sub name…`
                    val suffixCount =
                        lastCountedSuffix.getOrPut(nameDecoded) { AtomicInteger(0) }.incrementAndGet()

                    val updatedFile =
                        correctFile.copy(originalName = nameDecoded, nameSuffix = "$suffixCount")

                    var staleGeneration = false
                    val addedSub = synchronized(currentCache) {
                        if (currentCache.generation != mine.generation) {
                            staleGeneration = true
                            false
                        } else if (currentCache.subtitleCache.add(updatedFile)) {
                            subtitleCallback(updatedFile)
                            currentCache.lastCachedTimestamp = unixTime
                            true
                        } else false
                    }
                    if (staleGeneration) {
                        // Cache was cleared/expired while extracting: deliver to the caller that
                        // started this extraction and to anyone already joined to it, but never
                        // repopulate the new cache.
                        subtitleCallback(updatedFile)
                        mine.subListeners.forEach { listener -> listener(updatedFile) }
                        return@loadLinks
                    }
                    if (addedSub) {
                        mine.subListeners.forEach { listener -> listener(updatedFile) }
                    }
                },
                callback = { link ->
                    Log.d(
                        TAG,
                        "Loaded ExtractorLink: " +
                            PlayerLogRedaction.describeLink(link.source, link.name, link.type.name)
                    )
                    if (link.url.isBlank() || !currentLinksUrls.add(link.url)) {
                        return@loadLinks
                    }
                    maxExtractedQuality.accumulateAndGet(link.quality) { current, next ->
                        maxOf(current, next)
                    }

                    var staleGeneration = false
                    val addedLink = synchronized(currentCache) {
                        if (currentCache.generation != mine.generation) {
                            staleGeneration = true
                            false
                        } else if (currentCache.linkCache.add(link)) {
                            if (sourceTypes.contains(link.type)) {
                                callback(Pair(link, null))
                            }
                            currentCache.lastCachedTimestamp = unixTime
                            true
                        } else false
                    }
                    if (staleGeneration) {
                        if (sourceTypes.contains(link.type)) {
                            callback(Pair(link, null))
                            mine.linkListeners.forEach { listener -> listener(link) }
                        }
                        return@loadLinks
                    }
                    if (addedLink) {
                        mine.linkListeners.forEach { listener -> listener(link) }
                    }
                }
            )

            val (hasWorkingLinks, extractedCount, maxQualityHeight) = synchronized(currentCache) {
                if (currentCache.generation == mine.generation) {
                    currentCache.saturated = currentCache.linkCache.isNotEmpty()
                    currentCache.lastCachedTimestamp = unixTime
                    Triple(
                        currentCache.linkCache.isNotEmpty(),
                        currentCache.linkCache.size,
                        currentCache.linkCache.maxOfOrNull { it.quality } ?: 0
                    )
                } else {
                    // A newer clearCache superseded this extraction; report what it produced
                    // without writing stale state back into the new cache.
                    Triple(
                        currentLinksUrls.isNotEmpty(),
                        currentLinksUrls.size,
                        maxExtractedQuality.get()
                    )
                }
            }

            // Real stream extraction feedback into provider health (extraction vitality only, isPlayback = false)
            com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(current.apiName, hasWorkingLinks, isPlayback = false)
            if (hasWorkingLinks) {
                com.lagradost.cloudstream3.network.GhostScanner.recordStreamExtractionTelemetry(
                    providerName = current.apiName,
                    extractedLinkCount = extractedCount,
                    maxQualityHeight = maxQualityHeight
                )
            }

            extractionResult = result
            return result
        } finally {
            // Only remove our own flight: a newer generation may already have replaced it.
            inFlight.remove(cacheKey, mine)
            mine.completion.complete(extractionResult)
        }
    }
}