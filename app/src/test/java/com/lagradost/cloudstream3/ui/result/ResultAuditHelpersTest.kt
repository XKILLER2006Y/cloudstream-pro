package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultAuditHelpersTest {

    @Suppress("DEPRECATION")
    private fun extractorLink(url: String = "https://example.com/video.mp4"): ExtractorLink =
        ExtractorLink(
            source = "Test",
            name = "Test",
            url = url,
            referer = "",
            quality = 720,
            type = ExtractorLinkType.VIDEO,
        )

    @Test
    fun linkLoadingSession_deliversPartialResultWhenInnerJobIsSkipped() = runBlocking {
        val session = LinkLoadingSession()
        val emitted = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val link = extractorLink()
        var delivered: LinkLoadingResult? = null

        val job = launch {
            collectLinkLoading(
                session = session,
                load = { accumulator ->
                    accumulator.addLink(link)
                    emitted.complete(Unit)
                    gate.await()
                },
                buildResult = { accumulator ->
                    LinkLoadingResult(
                        accumulator.linksSnapshot.toList(),
                        accumulator.subsSnapshot.toList(),
                        hashMapOf(),
                    )
                },
                work = { delivered = it }
            )
        }

        emitted.await()
        session.skipLoading()
        job.join()

        assertNotNull(delivered)
        assertEquals(listOf(link), delivered!!.links)
    }

    @Test
    fun linkLoadingSession_doesNotDeliverWhenOuterJobIsCancelled() = runBlocking {
        val session = LinkLoadingSession()
        val started = CompletableDeferred<Unit>()
        var delivered: LinkLoadingResult? = null

        val job = launch {
            collectLinkLoading(
                session = session,
                load = { accumulator ->
                    accumulator.addLink(extractorLink())
                    started.complete(Unit)
                    CompletableDeferred<Unit>().await()
                },
                buildResult = { accumulator ->
                    LinkLoadingResult(
                        accumulator.linksSnapshot.toList(),
                        accumulator.subsSnapshot.toList(),
                        hashMapOf(),
                    )
                },
                work = { delivered = it }
            )
        }

        started.await()
        job.cancelAndJoin()

        assertNull(delivered)
    }

    @Test
    fun linkAccumulator_snapshotsOnlyEmittedItems() {
        val accumulator = LinkAccumulator()
        val link = extractorLink()
        accumulator.addLink(link)

        assertEquals(1, accumulator.linkCount)
        assertEquals(0, accumulator.subtitleCount)
        assertEquals(setOf(link), accumulator.linksSnapshot)
        assertTrue(accumulator.subsSnapshot.isEmpty())
    }

    @Test
    fun loadGenerationTracker_invalidatesStaleTokens() {
        val tracker = LoadGenerationTracker()
        val first = tracker.begin()
        assertTrue(tracker.isCurrent(first))

        val second = tracker.begin()
        assertFalse(tracker.isCurrent(first))
        assertTrue(tracker.isCurrent(second))
        assertEquals(second, tracker.current())

        tracker.invalidate()
        assertFalse(tracker.isCurrent(second))
        val third = tracker.current()
        assertFalse(third == second)
        assertTrue(tracker.isCurrent(third))
    }

    @Test
    fun everyTvTypeNavigatesToGeneratorPlayerForPlay() {
        for (type in TvType.values()) {
            assertEquals(
                "Unexpected play destination for $type",
                EpisodePlayDestination.GENERATOR_PLAYER,
                ResultEpisodeActionPolicy.playDestination(type),
            )
        }
        assertEquals(
            EpisodePlayDestination.GENERATOR_PLAYER,
            ResultEpisodeActionPolicy.playDestination(null),
        )
    }

    @Test
    fun emptySelectionShowsCorrectMessages() {
        assertEquals(
            R.string.no_links_found_toast,
            ResultSelectionPolicy.emptySelectionMessage(isSubtitle = false, optionCount = 0)
        )
        assertEquals(
            R.string.no_subtitles,
            ResultSelectionPolicy.emptySelectionMessage(isSubtitle = true, optionCount = 0)
        )
        assertNull(ResultSelectionPolicy.emptySelectionMessage(isSubtitle = false, optionCount = 1))
        assertNull(ResultSelectionPolicy.emptySelectionMessage(isSubtitle = true, optionCount = 2))
    }

    @Test
    fun syncEpisodePolicy_appliesNullAndRangeRules() {
        assertEquals(1, SyncEpisodePolicy.resolveDelta(null, 1, totalEpisodes = 12))
        assertNull(SyncEpisodePolicy.resolveDelta(null, -1, totalEpisodes = 12))
        assertEquals(3, SyncEpisodePolicy.resolveDelta(2, 1, totalEpisodes = 12))
        assertEquals(12, SyncEpisodePolicy.resolveDelta(11, 5, totalEpisodes = 12))
        assertEquals(5, SyncEpisodePolicy.resolveDelta(9, -4, totalEpisodes = 12))
        assertEquals(4, SyncEpisodePolicy.resolveSet(4, totalEpisodes = null))
        assertEquals(12, SyncEpisodePolicy.resolveSet(99, totalEpisodes = 12))
        assertNull(SyncEpisodePolicy.resolveSet(-1, totalEpisodes = 12))
        assertEquals(0, SyncEpisodePolicy.resolveDelta(1, -1, totalEpisodes = null))
        assertNull(SyncEpisodePolicy.resolveDelta(2, -3, totalEpisodes = 12))
        assertEquals(5, SyncEpisodePolicy.resolveMaxEpisode(null, 5))
        assertEquals(7, SyncEpisodePolicy.resolveMaxEpisode(7, 5))
        assertEquals(8, SyncEpisodePolicy.resolveMaxEpisode(8, 5))
    }
}
