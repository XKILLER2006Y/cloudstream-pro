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
