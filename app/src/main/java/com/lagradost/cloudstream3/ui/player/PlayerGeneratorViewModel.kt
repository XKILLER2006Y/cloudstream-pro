package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.app

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.isLiveStream
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.ui.player.source_priority.ProfileSettings
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper.getLinkPriority
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.ioWorkSafe
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.awaitBodySample
import com.lagradost.cloudstream3.utils.videoskip.SkipAPI
import com.lagradost.cloudstream3.utils.videoskip.VideoSkipStamp
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Contract
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.net.toUri

typealias VideoLink = Pair<ExtractorLink?, ExtractorUri?>

data class GeneratorState(
    val meta: Any?,
    val nextMeta: Any?,
    val allMeta: List<*>?,
    val response: LoadResponse?,
    val index: Int,
    val id: Int?,
)

data class DisplayLink(
    val link: VideoLink,
    // If the link should be displayed and used by the player
    val shouldUseLink: Boolean,
    val priority: Int
)

private val FILE_SIZE_REGEX = Regex("""(?i)\b(\d+(?:\.\d+)?)\s*(GB|GIB|MB|MIB|TB|TIB)\b""")

/**
 * A boolean request that is consumed by the operation it was set for. Without this, a one-off
 * cache bypass stayed set when its load was cancelled and silently disabled the provider cache
 * for every later, unrelated load.
 */
internal class OneShotFlag {
    private val pending = AtomicBoolean(false)

    var value: Boolean
        get() = pending.get()
        set(newValue) {
            pending.set(newValue)
        }

    fun consume(): Boolean = pending.getAndSet(false)
}

fun parseSizeInMb(name: String?): Int? {
    if (name.isNullOrBlank()) return null
    val match = FILE_SIZE_REGEX.find(name) ?: return null
    val (numStr, unit) = match.destructured
    val num = numStr.toDoubleOrNull() ?: return null
    return when (unit.uppercase()) {
        "GB", "GIB" -> (num * 1024).toInt()
        "MB", "MIB" -> num.toInt()
        "TB", "TIB" -> (num * 1024 * 1024).toInt()
        else -> null
    }
}

/** Immutable state of all current links relevant to displaying the video */
// @MustUseReturnValues
// @Immutable
data class VideoState(
    val subtitles: PersistentSet<SubtitleData> = persistentSetOf(),
    val links: PersistentSet<VideoLink> = persistentSetOf(),
    val erroredLinks: PersistentSet<VideoLink> = persistentSetOf(),
    val stamps: PersistentList<VideoSkipStamp> = persistentListOf(),
    val loading: Resource<Unit> = Resource.Loading(),
    val generatorState: GeneratorState? = null,
    val instance: Int,
) {
    /**
     * This acts as a local cache for sorted links that are not copied over by the copy constructor.
     *
     * sortedBy is not exactly expensive, but each hasNextMirror does it again, so this alleviates unnecessary recomputation
     * */
    private val sortedLinks: ConcurrentHashMap<String, List<DisplayLink>> = ConcurrentHashMap()

    /**
     * The cache is guaranteed to be up to date link-wise due to the immutable links.
     * However, hideNegativeSources and hideErrorSources could be updated, which requires clearing the cache.
     */
    fun clearSortedLinksCache() = sortedLinks.clear()

    private fun hasLinkErrored(link: VideoLink): Boolean {
        return erroredLinks.any { it == link }
    }

    private fun VideoLink.toDisplayLink(
        qualityProfile: Int,
        hideNegativeSources: Boolean,
        hideErrorSources: Boolean,
        maxFileSizeMb: Int = 0
    ): DisplayLink {
        var priority = getLinkPriority(qualityProfile, this.first)
        val isDead = com.lagradost.cloudstream3.network.GhostScanner.isDead(this.first)
        val parsedSizeMb = parseSizeInMb(this.first?.name)
        val isOverSize = maxFileSizeMb > 0 && parsedSizeMb != null && parsedSizeMb > maxFileSizeMb
        if (isOverSize) {
            priority -= 500_000
        }
        val shouldHideLink =
            (hideNegativeSources && priority < 0) || (hideErrorSources && (hasLinkErrored(this) || isDead)) || isOverSize
        val displayLink = DisplayLink(this, !shouldHideLink, priority)

        return displayLink
    }

    // Modifying sortedLinks is not considered a "visible" side effect, and rerunning it does not change the result
    // It is by all standards, idempotent and by extension also pure as it has no "visible" side effect
    /** Returns .links in the sorted order according to the qualityProfile.
     * Use .links if order is not needed */
    @Contract(pure = true)
    fun sortLinks(qualityProfile: Int): List<DisplayLink> {
        val hideNegativeSources =
            QualityDataHelper.getProfileSetting(qualityProfile, ProfileSettings.HideNegativeSources)
        val hideErrorSources =
            QualityDataHelper.getProfileSetting(qualityProfile, ProfileSettings.HideErrorSources)
        val maxFileSizeMb =
            QualityDataHelper.getProfileSetting(qualityProfile, ProfileSettings.MaxFileSizeMb)
        // Read regex pattern and priority boost from profile. Priority 0 = disabled.
        val sourceRegex =
            QualityDataHelper.getProfileSetting(qualityProfile, ProfileSettings.SourceRegex)
        val regexPriority =
            QualityDataHelper.getProfileSetting(qualityProfile, ProfileSettings.SourceRegexPriority)

        // Parse comma-separated patterns into case-insensitive regex. Invalid = null (safe fallback).
        val regex = sourceRegex.trim().takeIf { it.isNotEmpty() }?.let { pattern ->
            val joined = pattern.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("|")
                .takeIf { it.isNotEmpty() }
                ?: return@let null
            runCatching { Regex(joined, RegexOption.IGNORE_CASE) }.getOrNull()
        }

        val preferredLangs = buildSet {
            generatorState?.response?.apiName
                ?.let { com.lagradost.cloudstream3.APIHolder.getApiFromNameNull(it)?.lang?.lowercase() }
                ?.takeIf { it.isNotBlank() && it != "uni" }
                ?.let { add(it) }
            CS3IPlayer.preferredAudioTrackLanguage
                ?.substringBefore('-')
                ?.lowercase()
                ?.takeIf { it.isNotBlank() }
                ?.let { add(it) }
        }

        // Cache key includes regex + priority + max file size + preferred languages so
        // changing the audio language or provider re-ranks mirrors.
        val preferredLangsKey = preferredLangs.sorted().joinToString(",")
        val cacheKey = buildString {
            append(qualityProfile).append('|').append(maxFileSizeMb).append('|').append(preferredLangsKey)
            if (regex != null) append('|').append(sourceRegex.trim()).append('|').append(regexPriority)
        }
        sortedLinks[cacheKey]?.let { return it }

        val displayLinks = links.map { link ->
            link.toDisplayLink(qualityProfile, hideNegativeSources, hideErrorSources, maxFileSizeMb)
        }

        fun scoreDisplayLink(link: DisplayLink): Int {
            val firstLink = link.link.first
            val probe = com.lagradost.cloudstream3.network.GhostScanner.getProbeResult(firstLink)
            val isAdaptive = firstLink?.isM3u8 == true || firstLink?.isDash == true
            val adaptiveBonus = if (isAdaptive) 500 else 0
            val compatAdj = SmartStreamCompatibility.adjustmentForDevice(firstLink?.name, firstLink?.url)
            val contentAdj = PlayerGeneratorViewModel.computeLinkContentAdjustment(firstLink, preferredLangs)
            val probeScore = probe?.score ?: com.lagradost.cloudstream3.network.GhostScanner.calculateScore(firstLink?.quality, 500L, false, 200)
            val base = if (probe?.isDead == true) {
                -1_000_000 + probe.score
            } else {
                link.priority * 10_000 + probeScore + adaptiveBonus + compatAdj + contentAdj
            }
            return if (regex != null && regexPriority > 0 && link.shouldUseLink && regex.containsMatchIn(firstLink?.name ?: "")) {
                base + regexPriority * 1000
            } else {
                base
            }
        }

        // Boost matching sources by regexPriority*1000 so they sort first.
        // Within matching sources, composite probe + quality-integrity + language score determines ranking.
        // Dead links are pushed strictly to the bottom (-1,000,000 base).
        val sorted = displayLinks.sortedByDescending(::scoreDisplayLink)

        return sorted.also { value -> sortedLinks[cacheKey] = value }
    }

    @Contract(pure = true)
    fun add(item: SubtitleData): VideoState = copy(subtitles = subtitles.adding(item))

    @Contract(pure = true)
    fun add(item: VideoLink): VideoState = copy(links = links.adding(item))

    @Contract(pure = true)
    fun add(item: VideoSkipStamp): VideoState = copy(stamps = stamps.adding(item))

    @JvmName("addSubtitleData")
    @Contract(pure = true)
    fun add(items: Collection<SubtitleData>): VideoState = copy(subtitles = subtitles.addingAll(items))

    @JvmName("addVideoLink")
    @Contract(pure = true)
    fun add(items: Collection<VideoLink>): VideoState = copy(links = links.addingAll(items))

    @JvmName("addVideoSkipStamp")
    @Contract(pure = true)
    fun add(items: Collection<VideoSkipStamp>): VideoState = copy(stamps = stamps.addingAll(items))

    @Contract(pure = true)
    fun set(item: SubtitleData): VideoState = copy(subtitles = persistentSetOf(item))

    @Contract(pure = true)
    fun set(item: VideoLink): VideoState = copy(links = persistentSetOf(item))

    @Contract(pure = true)
    fun set(item: VideoSkipStamp): VideoState = copy(stamps = persistentListOf(item))

    @JvmName("setSubtitleData")
    @Contract(pure = true)
    fun set(items: Collection<SubtitleData>): VideoState = copy(subtitles = items.toPersistentSet())

    @JvmName("setVideoLink")
    @Contract(pure = true)
    fun set(items: Collection<VideoLink>): VideoState = copy(links = items.toPersistentSet())

    @JvmName("setVideoSkipStamp")
    @Contract(pure = true)
    fun set(items: Collection<VideoSkipStamp>): VideoState = copy(stamps = items.toPersistentList())

    @Contract(pure = true)
    fun addError(item: VideoLink): VideoState = copy(erroredLinks = erroredLinks.adding(item))

    @Contract(pure = true)
    fun setError(items: Collection<VideoLink>): VideoState = copy(erroredLinks = items.toPersistentSet())
}

data class VideoLive<T>(
    val value: T,
    val instance: Int,
)

class PlayerGeneratorViewModel : ViewModel() {
    companion object {
        const val TAG = "PlayViewGen"

        private val REGIONAL_DUB_REGEXES = mapOf(
            "hi" to Regex("""(?<![a-z])(hindi|hin)(?![a-z])""", RegexOption.IGNORE_CASE),
            "en" to Regex("""(?<![a-z])(english|eng)(?![a-z])""", RegexOption.IGNORE_CASE),
            "ta" to Regex("""(?<![a-z])(tamil|tam)(?![a-z])""", RegexOption.IGNORE_CASE),
            "te" to Regex("""(?<![a-z])(telugu|tel)(?![a-z])""", RegexOption.IGNORE_CASE),
            "ml" to Regex("""(?<![a-z])(malayalam|mal)(?![a-z])""", RegexOption.IGNORE_CASE),
            "kn" to Regex("""(?<![a-z])(kannada|kan)(?![a-z])""", RegexOption.IGNORE_CASE),
            "bn" to Regex("""(?<![a-z])(bengali|bangla|ben)(?![a-z])""", RegexOption.IGNORE_CASE),
            "mr" to Regex("""(?<![a-z])(marathi|mar)(?![a-z])""", RegexOption.IGNORE_CASE),
            "pa" to Regex("""(?<![a-z])(punjabi|pan)(?![a-z])""", RegexOption.IGNORE_CASE),
        )
        private val MULTI_AUDIO_REGEX = Regex(
            """(?<![a-z])(dual[\s._-]?audio|multi[\s._-]?audio|multi[\s._-]?sub)(?![a-z])""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Generic quality-integrity and language-alignment score adjustment for extracted links.
         * Penalizes CAM/HDCAM/TS releases when real HD encodes exist and aligns audio tags
         * with the content source language + active audio preference without hardcoding providers.
         */
        fun computeLinkContentAdjustment(
            link: ExtractorLink?,
            preferredLangs: Set<String> = emptySet(),
        ): Int {
            if (link == null) return 0
            val label = "${link.name} ${link.source}"
            var adj = 0
            if (com.lagradost.cloudstream3.network.GhostScanner.isLowQualityCamLabel(label, link.url)) {
                adj -= 60_000
            } else if (com.lagradost.cloudstream3.network.GhostScanner.isHighQualityReleaseLabel(label)) {
                adj += 2_500
            }

            if (preferredLangs.isNotEmpty() && !MULTI_AUDIO_REGEX.containsMatchIn(label)) {
                val matchedPreferred = preferredLangs.any { code ->
                    REGIONAL_DUB_REGEXES[code]?.containsMatchIn(label) == true
                }
                if (matchedPreferred) {
                    adj += 12_000
                } else {
                    val hasOtherSpecificLang = REGIONAL_DUB_REGEXES.entries.any { (code, regex) ->
                        code !in preferredLangs && regex.containsMatchIn(label)
                    }
                    if (hasOtherSpecificLang) {
                        adj -= 10_000
                    }
                }
            }
            return adj
        }
    }

    @Volatile
    var generator: VideoGenerator<*>? = null

    @Volatile
    var episodeIndex: Int = 0

    /**
     * The state of the video player, only modify it by modifyState to make sure observe is called,
     * and avoid concurrency issues.
     *
     * This value can be used without Synchronized or locking when reading, as all fields are immutable.
     * */
    @Volatile
    var state = VideoState(instance = 0)
        private set

    private val _currentLinks = MutableLiveData<VideoLive<Set<VideoLink>>>(null)
    val currentLinks: LiveData<VideoLive<Set<VideoLink>>> = _currentLinks

    private val _currentSubtitles = MutableLiveData<VideoLive<Set<SubtitleData>>>(null)
    val currentSubtitles: LiveData<VideoLive<Set<SubtitleData>>> = _currentSubtitles

    private val _loadingLinks = MutableLiveData<VideoLive<Resource<Unit>>>()
    val loadingLinks: LiveData<VideoLive<Resource<Unit>>> = _loadingLinks

    private val _currentStamps = MutableLiveData<VideoLive<List<VideoSkipStamp>>>(null)
    val currentStamps: LiveData<VideoLive<List<VideoSkipStamp>>> = _currentStamps

    fun clearSortedLinksCache() = state.clearSortedLinksCache()

    /**
     * Modifies the `state` variable safely, and with the correct observe behavior.
     *
     * Synchronized to avoid concurrency issues, and make this operation atomic.
     * Otherwise, one update may be lost if they are done in parallel.
     * */
    @Synchronized
    fun modifyState(op: VideoState.() -> VideoState) {
        val oldState = state
        state = op.invoke(oldState)

        /** New instance, always push state */
        if (state.instance != oldState.instance) {
            _currentSubtitles.postValue(VideoLive(state.subtitles, state.instance))
            _currentStamps.postValue(VideoLive(state.stamps, state.instance))
            _currentLinks.postValue(VideoLive(state.links, state.instance))
            _loadingLinks.postValue(VideoLive(state.loading, state.instance))
            return
        }

        /**
         * Only post the changed values, this makes sure we do not invoke the "observe"
         *
         * We do this by "Referential equality" https://kotlinlang.org/docs/equality.html#referential-equality
         * to avoid comparing the entire set or list as "Persistent" classes will hold the same reference if they are unchanged.
         * */
        if (state.links !== oldState.links)
            _currentLinks.postValue(VideoLive(state.links, state.instance))
        if (state.stamps !== oldState.stamps)
            _currentStamps.postValue(VideoLive(state.stamps, state.instance))
        if (state.subtitles !== oldState.subtitles)
            _currentSubtitles.postValue(VideoLive(state.subtitles, state.instance))

        /** Normal equality here as it is not a collection */
        if (state.loading != oldState.loading)
            _loadingLinks.postValue(VideoLive(state.loading, state.instance))
    }

    private val _currentSubtitleYear = MutableLiveData<Int?>(null)
    val currentSubtitleYear: LiveData<Int?> = _currentSubtitleYear

    private val forceClearCacheFlag = OneShotFlag()

    var forceClearCache: Boolean
        get() = forceClearCacheFlag.value
        set(value) {
            forceClearCacheFlag.value = value
        }

    fun setSubtitleYear(year: Int?) {
        _currentSubtitleYear.postValue(year)
    }

    fun loadLinksPrev() {
        Log.i(TAG, "loadLinksPrev")
        if (generator?.hasPrev(episodeIndex) == true) {
            episodeIndex -= 1
            loadLinks()
        }
    }

    fun loadLinksNext() {
        Log.i(TAG, "loadLinksNext")
        if (generator?.hasNext(episodeIndex) == true) {
            episodeIndex += 1
            loadLinks()
        }
    }

    fun hasNextEpisode(): Boolean? {
        return generator?.hasNext(episodeIndex)
    }

    fun hasPrevEpisode(): Boolean? {
        return generator?.hasPrev(episodeIndex)
    }

    private var preloadJob: Job? = null

    fun preLoadNextLinks(qualityProfile: Int = 1) {
        val nextIndex = episodeIndex + 1
        val gen = generator
        if (gen?.hasNext(episodeIndex) != true) return
        val nextId = gen.getId(nextIndex)

        Log.i(TAG, "preLoadNextLinks for index=$nextIndex id=$nextId")
        preloadJob?.cancel()
        preloadJob = null
        val job = viewModelScope.launchSafe(start = CoroutineStart.LAZY) {
            val selfJob = coroutineContext[Job]
            val collected = Collections.synchronizedList(mutableListOf<ExtractorLink>())
            try {
                safeApiCall {
                    gen.generateLinks(
                        sourceTypes = LOADTYPE_INAPP,
                        clearCache = false,
                        isCasting = false,
                        callback = { videoLink ->
                            val extractorLink = videoLink.first
                            if (isActive && extractorLink != null && extractorLink.url.isNotBlank()) {
                                collected.add(extractorLink)
                            }
                        },
                        subtitleCallback = {},
                        offset = nextIndex
                    )
                }
                if (!isActive || gen !== generator || episodeIndex + 1 != nextIndex) {
                    return@launchSafe
                }
                val topRanked = NextEpisodePreloadPolicy.selectTopRankedLink(collected.toList()) { link ->
                    getLinkPriority(qualityProfile, link)
                } ?: return@launchSafe
                warmNextEpisodeStream(topRanked)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logError(t)
            } finally {
                if (preloadJob === selfJob) preloadJob = null
            }
        }
        preloadJob = job
        job.start()
    }

    private suspend fun warmNextEpisodeStream(link: ExtractorLink) {
        try {
            val sanitizedHost = try { link.url.toUri().host ?: link.name } catch (_: Throwable) { link.name }
            Log.d(TAG, "warmNextEpisodeStream: Warming CDN connection for ${link.name} ($sanitizedHost)")
            val requestBuilder = okhttp3.Request.Builder()
                .url(link.url)
                .header("Range", "bytes=0-262143")
            link.headers.forEach { (k, v) ->
                requestBuilder.header(k, v)
            }
            if (!link.referer.isNullOrBlank()) {
                requestBuilder.header("Referer", link.referer)
            }
            val request = requestBuilder.build()
            // awaitBodySample enqueues the call and cancels it when the preload job is
            // cancelled/replaced, including while the body sample is still being read.
            val bytesRead = app.baseClient.awaitBodySample(request, 65_536)
            Log.d(TAG, "warmNextEpisodeStream: Pre-warmed $bytesRead bytes into connection pool")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "warmNextEpisodeStream non-fatal warmup exception: ${t.message}")
        }
    }

    fun loadThisEpisode(index: Int) {
        episodeIndex = index
        loadLinks()
    }

    /**
     * Switches the current player to a recent live channel.
     *
     * The generator is rebuilt from the stored provider reference so the provider can
     * re-extract the stream. A fresh in-memory cache is used when available; expired or
     * failing links are handled by forcing a clear and reloading.
     */
    fun loadLiveRecent(recent: ResultEpisode, pageUrl: String? = null): Boolean {
        if (!recent.tvType.isLiveStream()) return false

        val api = getApiFromNameNull(recent.apiName) ?: return false
        val page = ResultViewModel2.LoadResponseFromSearch(
            name = recent.headerName,
            url = pageUrl ?: recent.data,
            apiName = api.name,
            type = TvType.Live,
            posterUrl = recent.poster,
            id = recent.parentId,
        )

        // Use the in-memory link cache if available; re-extract only when needed.
        forceClearCache = false
        attachGenerator(RepoLinkGenerator(listOf(recent), page = page), 0)
        loadLinks()
        return true
    }

    /**
     * Re-extracts the current live channel after its link expired.
     *
     * When [usePageFallback] is true the channel page is loaded again to obtain a
     * fresh provider reference. This covers providers that sign the final URL inside
     * [com.lagradost.cloudstream3.MainAPI.load] instead of loadLinks.
     */
    fun reloadLiveChannel(usePageFallback: Boolean = false) {
        val genState = state.generatorState ?: return
        val current = genState.meta as? ResultEpisode ?: return
        if (!current.tvType.isLiveStream()) return

        val pageUrl = genState.response?.url
        if (!usePageFallback || pageUrl.isNullOrBlank()) {
            forceClearCache = true
            loadLinks()
            return
        }

        viewModelScope.launchSafe {
            val api = getApiFromNameNull(current.apiName)
            if (api == null) {
                forceClearCache = true
                loadLinks()
                return@launchSafe
            }

            val response = (safeApiCall { api.load(pageUrl) } as? Resource.Success)?.value
            if (response == null) {
                forceClearCache = true
                loadLinks()
                return@launchSafe
            }

            val freshData = when (response) {
                is LiveStreamLoadResponse -> response.dataUrl
                is MovieLoadResponse -> response.dataUrl
                is TvSeriesLoadResponse -> response.episodes.firstOrNull {
                    it.data == current.data || it.name == current.name
                }?.data ?: response.episodes.firstOrNull()?.data

                else -> null
            }

            if (freshData.isNullOrBlank()) {
                forceClearCache = true
                loadLinks()
                return@launchSafe
            }

            val fresh = current.copy(data = freshData)
            forceClearCache = true
            attachGenerator(RepoLinkGenerator(listOf(fresh), page = response), 0)
            loadLinks()
        }
    }

    fun attachGenerator(newGenerator: VideoGenerator<*>, index: Int) {
        Log.i(TAG, "attachGenerator with generator=$newGenerator and index=$index")
        preloadJob?.cancel()
        preloadJob = null
        generator = newGenerator
        episodeIndex = index
    }

    /**
     * If duplicate nothing will happen
     * */
    fun addSubtitles(file: Set<SubtitleData>) {
        val validFile = file.filter(::isValidSubtitle)
        if (validFile.isNotEmpty())
            modifyState {
                add(validFile)
            }
    }

    private var currentJob: Job? = null
    private var currentStampJob: Job? = null

    fun loadStamps(duration: Long) {
        currentStampJob?.cancel()
        currentStampJob = viewModelScope.launchSafe {
            val genState = state.generatorState ?: return@launchSafe
            val meta = genState.meta
            val page = genState.response
            val id = genState.id
            if (page == null || meta !is ResultEpisode) {
                return@launchSafe
            }
            val stamps = ioWorkSafe {
                SkipAPI.videoStamps(
                    page,
                    meta,
                    duration,
                    hasNextEpisode() ?: false
                )
            } ?: return@launchSafe

            /** Avoid adding stamps to the wrong video */
            modifyState {
                if (id != this.generatorState?.id) {
                    this
                } else {
                    set(stamps)
                }
            }
        }
    }

    var langFilterList = listOf<String>()
    var filterSubByLang = false

    fun isValidSubtitle(subtitle: SubtitleData): Boolean {
        if (langFilterList.isEmpty() || !filterSubByLang) {
            return true
        }

        if (langFilterList.contains(AllLanguagesName)) {
            return true
        }

        if (subtitle.origin == SubtitleOrigin.DOWNLOADED_FILE) {
            return true
        }

        val subtitleTag = subtitle.getIETF_tag()?.lowercase() ?: return true

        return langFilterList.any { lang ->
            subtitleTag == lang || subtitleTag.substringBefore('-') == lang.substringBefore('-')
        }
    }

    fun loadLinks(
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_INAPP,
        preserveSubtitles: Boolean = false,
    ) {
        Log.i(TAG, "loadLinks with generator=$generator and index=$episodeIndex")
        preloadJob?.cancel()
        preloadJob = null
        currentJob?.cancel()
        // Consume the one-shot request here, before the job can be cancelled or fail, so it can
        // never leak into a later unrelated load.
        val clearCache = forceClearCacheFlag.consume()
        val index = episodeIndex

        // Clear old data and reset the state (optionally carrying over subtitles across cross-provider failover)
        val expectedInstance = state.instance + 1
        modifyState {
            VideoState(
                loading = Resource.Loading(),
                subtitles = if (preserveSubtitles) this.subtitles else persistentSetOf(),
                generatorState = generator?.let { gen ->
                    GeneratorState(
                        meta = gen.videos.getOrNull(index),
                        nextMeta = gen.videos.getOrNull(index + 1),
                        id = gen.getId(index),
                        response = (gen as? RepoLinkGenerator)?.page,
                        index = index,
                        allMeta = gen.videos
                    )
                },
                instance = expectedInstance
            )
        }

        currentJob = viewModelScope.launchSafe {
            // Load more data
            val loadingState = safeApiCall {
                generator?.generateLinks(
                    sourceTypes = sourceTypes,
                    clearCache = clearCache,
                    callback = { link ->
                        if (isActive) {
                            modifyState {
                                if (this.instance == expectedInstance) add(link) else this
                            }
                            link.first?.let { extractorLink ->
                                com.lagradost.cloudstream3.network.GhostScanner.probeLinkAsync(extractorLink) {
                                    if (state.instance == expectedInstance) {
                                        clearSortedLinksCache()
                                    }
                                }
                            }
                        }
                    },
                    isCasting = false,
                    offset = index,
                    subtitleCallback = { link ->
                        if (isActive && isValidSubtitle(link))
                            modifyState {
                                if (this.instance == expectedInstance) add(link) else this
                            }
                    })
                Unit
            }

            if (!isActive) {
                return@launchSafe
            }

            /** Only mark as success if we have not skipped loading */
            modifyState {
                if (!isActive || this.instance != expectedInstance) {
                    this
                } else {
                    when (loading) {
                        is Resource.Loading -> copy(loading = loadingState)
                        else -> this
                    }
                }
            }
        }
    }
}