package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong

/** Thread-safe accumulator shared between the outer and inner link-loading jobs. */
internal class LinkAccumulator {
    private val links: MutableSet<ExtractorLink> = ConcurrentHashMap.newKeySet()
    private val subs: MutableSet<SubtitleData> = ConcurrentHashMap.newKeySet()

    val linkCount: Int get() = links.size
    val subtitleCount: Int get() = subs.size
    val linksSnapshot: Set<ExtractorLink> get() = links.toSet()
    val subsSnapshot: Set<SubtitleData> get() = subs.toSet()

    fun addLink(link: ExtractorLink) {
        links.add(link)
    }

    fun addSubtitle(sub: SubtitleData) {
        subs.add(sub)
    }

    fun buildResult(syncData: Map<String, String>): LinkLoadingResult {
        val sortedLinks = GhostScanner.rankExtractorLinks(sortUrls(links.toSet()))
        val sortedSubs = sortSubs(subs.toSet())
        return LinkLoadingResult(sortedLinks, sortedSubs, HashMap(syncData))
    }
}

/**
 * Owns one inner link-loading job and always delivers a snapshot of the accumulator to [work],
 * including partial results when [skipLoading] cancels the inner job.
 */
internal class LinkLoadingSession(
    val accumulator: LinkAccumulator = LinkAccumulator(),
) {
    var innerJob: Job? = null

    fun skipLoading() {
        innerJob?.cancel()
        innerJob = null
    }
}

/**
 * Owns one inner link-loading job and always delivers a snapshot of the accumulator to [work],
 * including partial results when [LinkLoadingSession.skipLoading] cancels the inner job.
 */
internal suspend fun CoroutineScope.collectLinkLoading(
    session: LinkLoadingSession,
    load: suspend CoroutineScope.(LinkAccumulator) -> Unit,
    buildResult: (LinkAccumulator) -> LinkLoadingResult,
    work: suspend (LinkLoadingResult) -> Unit,
) {
    val outerJob = coroutineContext.job
    val inner = launch { load(session.accumulator) }
    session.innerJob = inner
    try {
        inner.join()
    } finally {
        if (session.innerJob === inner) session.innerJob = null
    }
    if (outerJob.isCancelled) return
    work(buildResult(session.accumulator))
}

/** Monotonic generation ownership for result loads. */
internal class LoadGenerationTracker {
    private val generation = AtomicLong(0L)

    fun begin(): Long = generation.incrementAndGet()

    fun invalidate() {
        generation.incrementAndGet()
    }

    fun current(): Long = generation.get()

    fun isCurrent(token: Long): Boolean = generation.get() == token
}

internal enum class EpisodePlayDestination {
    GENERATOR_PLAYER,
}

internal object ResultEpisodeActionPolicy {
    /** Every play action, including CustomMedia, must navigate to the generator player. */
    fun playDestination(@Suppress("UNUSED_PARAMETER") type: TvType?): EpisodePlayDestination =
        EpisodePlayDestination.GENERATOR_PLAYER
}

internal object ResultSelectionPolicy {
    fun emptySelectionMessage(isSubtitle: Boolean, optionCount: Int): Int? {
        if (optionCount > 0) return null
        return if (isSubtitle) R.string.no_subtitles else R.string.no_links_found_toast
    }
}

/**
 * Normalizes episode lists before ranges are computed. `ResultEpisode.index` is intentionally
 * left untouched because it is the provider index, not the sorted position.
 */
internal object EpisodeListOrdering {
    fun sortByEpisode(
        episodes: Map<ResultViewModel2.EpisodeIndexer, List<ResultEpisode>>
    ): Map<ResultViewModel2.EpisodeIndexer, List<ResultEpisode>> {
        return episodes.mapValues { (_, list) -> list.sortedBy { it.episode } }
    }
}

/** Range bucketing that assumes (and therefore requires) ascending episode numbers. */
internal object EpisodeRangePolicy {
    fun ranges(episodes: List<ResultEpisode>, rangeSize: Int): List<EpisodeRange> {
        if (episodes.isEmpty()) return emptyList()
        val bucketSize = rangeSize.coerceAtLeast(1)

        // fast case
        val overload = bucketSize + 10
        if (episodes.size <= overload) {
            return listOf(
                EpisodeRange(
                    startIndex = 0,
                    length = episodes.size,
                    startEpisode = episodes.minOf { it.episode },
                    endEpisode = episodes.maxOf { it.episode },
                )
            )
        }

        val ranges = mutableListOf<EpisodeRange>()
        var currentIndex = 0
        var currentMin = episodes.first().episode
        var currentMax = episodes.first().episode
        while (currentIndex < episodes.size) {
            val startIndex = currentIndex
            val episodeNumber = episodes[currentIndex].episode
            val bucketEnd = if (episodeNumber <= 0) {
                bucketSize.toLong()
            } else {
                (((episodeNumber - 1L) / bucketSize) + 1L) * bucketSize
            }
            while (currentIndex < episodes.size &&
                episodes[currentIndex].episode.toLong() <= bucketEnd
            ) {
                val current = episodes[currentIndex].episode
                if (current < currentMin) currentMin = current
                if (current > currentMax) currentMax = current
                currentIndex++
            }

            val length = currentIndex - startIndex
            if (length <= 0) {
                currentIndex++
                continue
            }
            ranges.add(
                EpisodeRange(
                    startIndex = startIndex,
                    length = length,
                    startEpisode = currentMin,
                    endEpisode = currentMax,
                )
            )
            currentMin = Int.MAX_VALUE
            currentMax = Int.MIN_VALUE
        }
        return ranges
    }
}

/**
 * Resolves `START_ACTION_RESUME_LATEST` from the saved resume target, falling back to the
 * autostart season/episode. Watched and effectively-finished episodes are skipped, and the scan
 * continues past the currently displayed range instead of giving up.
 */
internal object ResumeLatestPolicy {
    const val FINISHED_PROGRESS = 0.9f

    fun resolve(
        orderedEpisodes: List<ResultEpisode>,
        savedEpisodeId: Int?,
        targetSeason: Int?,
        targetEpisode: Int?,
        isWatched: (ResultEpisode) -> Boolean = {
            it.videoWatchState == VideoWatchState.Watched
        },
        progress: (ResultEpisode) -> Float = { it.getWatchProgress() },
    ): ResultEpisode? {
        if (orderedEpisodes.isEmpty()) return null

        val savedIndex = savedEpisodeId?.let { id ->
            orderedEpisodes.indexOfFirst { it.id == id }
        } ?: -1
        val startIndex = when {
            savedIndex >= 0 -> savedIndex
            targetEpisode != null -> targetIndex(orderedEpisodes, targetSeason, targetEpisode)
            else -> 0
        }.coerceIn(0, orderedEpisodes.size)

        fun playable(episode: ResultEpisode): Boolean {
            return !isWatched(episode) && progress(episode) <= FINISHED_PROGRESS
        }

        for (index in startIndex until orderedEpisodes.size) {
            val episode = orderedEpisodes[index]
            if (playable(episode)) return episode
        }
        // The requested range/season is fully watched; look at earlier episodes before giving up.
        for (index in 0 until startIndex) {
            val episode = orderedEpisodes[index]
            if (playable(episode)) return episode
        }
        // Everything is marked watched; replay the most recent episode rather than nothing.
        return orderedEpisodes.lastOrNull()
    }

    private fun targetIndex(
        orderedEpisodes: List<ResultEpisode>,
        targetSeason: Int?,
        targetEpisode: Int,
    ): Int {
        val exact = orderedEpisodes.indexOfFirst { episode ->
            episode.episode == targetEpisode &&
                (targetSeason == null || episode.seasonIndex == targetSeason || episode.season == targetSeason)
        }
        if (exact >= 0) return exact

        val season = targetSeason ?: 0
        val atOrAfter = orderedEpisodes.indexOfFirst { episode ->
            val episodeSeason = episode.seasonIndex ?: episode.season ?: 0
            episodeSeason > season ||
                (episodeSeason == season && episode.episode >= targetEpisode)
        }
        return if (atOrAfter >= 0) atOrAfter else 0
    }
}

/** Locates the exact range that contains an episode number, refusing to fall back to range 0. */
internal object EpisodeJumpPolicy {
    fun findContainingRange(
        ranges: List<EpisodeRange>,
        episodes: List<ResultEpisode>,
        targetEpisode: Int,
    ): EpisodeRange? {
        val range = ranges.firstOrNull { candidate ->
            targetEpisode in minOf(candidate.startEpisode, candidate.endEpisode)..
                maxOf(candidate.startEpisode, candidate.endEpisode)
        } ?: return null

        val start = range.startIndex.coerceIn(0, episodes.size)
        val end = (start + range.length).coerceIn(start, episodes.size)
        return range.takeIf {
            episodes.subList(start, end).any { episode -> episode.episode == targetEpisode }
        }
    }
}

/** Finds which EpisodeIndexer/range owns an episode id. */
internal object EpisodeRangeLocator {
    fun locate(
        episodes: Map<ResultViewModel2.EpisodeIndexer, List<ResultEpisode>>,
        ranges: Map<ResultViewModel2.EpisodeIndexer, List<EpisodeRange>>,
        episodeId: Int,
    ): Pair<ResultViewModel2.EpisodeIndexer, EpisodeRange>? {
        for ((indexer, list) in episodes) {
            val index = list.indexOfFirst { it.id == episodeId }
            if (index < 0) continue
            val range = ranges[indexer]?.firstOrNull {
                index >= it.startIndex && index < it.startIndex + it.length
            } ?: return null
            return indexer to range
        }
        return null
    }
}

/** Mark-watched-up-to must operate on the dub/season that owns the clicked episode. */
internal object MarkWatchedPolicy {
    fun findIndexer(
        episodes: Map<ResultViewModel2.EpisodeIndexer, List<ResultEpisode>>,
        episodeId: Int,
    ): ResultViewModel2.EpisodeIndexer? {
        return episodes.entries.firstOrNull { (_, list) ->
            list.any { it.id == episodeId }
        }?.key
    }

    fun episodeIdsUpTo(
        episodes: Map<ResultViewModel2.EpisodeIndexer, List<ResultEpisode>>,
        target: ResultViewModel2.EpisodeIndexer,
        targetEpisode: Int,
    ): List<Int> {
        return episodes.entries.asSequence()
            .filter { (indexer, _) ->
                indexer.dubStatus == target.dubStatus &&
                    indexer.season <= target.season &&
                    (target.season == 0 || indexer.season != 0)
            }
            .flatMap { (indexer, list) ->
                list.asSequence()
                    .filter { episode ->
                        indexer.season != target.season || episode.episode <= targetEpisode
                    }
                    .map { it.id }
            }
            .toList()
    }
}

/** Reloaded links should only report success when extraction produced something usable. */
internal object LinkReloadPolicy {
    fun hasLinks(result: LinkLoadingResult): Boolean {
        return result.links.isNotEmpty() || result.subs.isNotEmpty()
    }

    fun toastRes(result: LinkLoadingResult): Int {
        return if (hasLinks(result)) R.string.links_reloaded_toast else R.string.no_links_found_toast
    }
}

/** Slice-only episode reload policy: a missing selection yields an empty list, never an early exit. */
internal object EpisodeReloadPolicy {
    fun slice(
        episodes: Map<ResultViewModel2.EpisodeIndexer, List<ResultEpisode>>,
        indexer: ResultViewModel2.EpisodeIndexer?,
        range: EpisodeRange?,
    ): List<ResultEpisode> {
        if (indexer == null || range == null) return emptyList()
        val list = episodes[indexer] ?: return emptyList()
        val start = minOf(list.size, range.startIndex.coerceAtLeast(0))
        val end = minOf(list.size, start + range.length.coerceAtLeast(0))
        return list.subList(start, end)
    }
}

/** Visibility/focus decisions for coming-soon TV pages, derived from cached LiveData state. */
internal data class ComingSoonVisibility(
    val bannerVisible: Boolean,
    val playMovieVisible: Boolean?,
    val playSeriesVisible: Boolean?,
    val episodesVisible: Boolean?,
    val focusBookmark: Boolean,
)

internal object ComingSoonUiPolicy {
    fun resolve(
        comingSoon: Boolean,
        movieAvailable: Boolean,
        episodesAvailable: Boolean,
        resumeVisible: Boolean,
    ): ComingSoonVisibility {
        if (comingSoon) {
            return ComingSoonVisibility(
                bannerVisible = true,
                playMovieVisible = false,
                playSeriesVisible = false,
                episodesVisible = false,
                focusBookmark = true,
            )
        }
        return ComingSoonVisibility(
            bannerVisible = false,
            playMovieVisible = if (movieAvailable) !resumeVisible else null,
            playSeriesVisible = if (episodesAvailable) !resumeVisible else null,
            episodesVisible = if (episodesAvailable) true else null,
            focusBookmark = false,
        )
    }
}

/** Queue that lives in the ViewModel so an open folder picker survives activity recreation. */
internal class PendingPathActionQueue {
    private val queue = ConcurrentLinkedDeque<Pair<Int, ResultEpisode>>()

    fun addAll(items: Collection<Pair<Int, ResultEpisode>>) {
        queue.addAll(items)
    }

    fun drain(): List<Pair<Int, ResultEpisode>> {
        val drained = mutableListOf<Pair<Int, ResultEpisode>>()
        while (true) {
            drained.add(queue.pollFirst() ?: break)
        }
        return drained
    }

    fun clear() {
        queue.clear()
    }

    fun isEmpty(): Boolean = queue.isEmpty()
}

/** One-shot start action storage; re-applied after a restored load completes. */
internal class PendingStartActionStore {
    private var pending: AutoResume? = null
    private val consumed = HashSet<AutoResume>()

    @Synchronized
    fun remember(action: AutoResume?) {
        if (action == null) return
        // A read-only arguments bundle keeps handing back the same start action on reloads;
        // never replay an action that this ViewModel already consumed.
        if (action in consumed) return
        pending = action
    }

    @Synchronized
    fun consume(): AutoResume? {
        val action = pending
        pending = null
        if (action != null) consumed.add(action)
        return action
    }

    @Synchronized
    fun peek(): AutoResume? = pending
}

/** Generation gate that prevents stale metadata/user-data responses from overwriting newer ones. */
internal class SyncUpdateGate {
    private var metadataGeneration = 0L
    private var userDataGeneration = 0L

    @Synchronized
    fun beginMetadata(): Long = ++metadataGeneration

    @Synchronized
    fun beginUserData(): Long = ++userDataGeneration

    @Synchronized
    fun isMetadataCurrent(token: Long): Boolean = metadataGeneration == token

    @Synchronized
    fun isUserDataCurrent(token: Long): Boolean = userDataGeneration == token

    @Synchronized
    fun invalidate() {
        metadataGeneration++
        userDataGeneration++
    }
}
