package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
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

    private fun episode(
        id: Int,
        episode: Int,
        season: Int? = 1,
        seasonIndex: Int? = season,
        watchState: VideoWatchState = VideoWatchState.None,
        position: Long = 0L,
        duration: Long = 0L,
        index: Int = episode - 1,
    ) = ResultEpisode(
        headerName = "Show",
        name = "Episode $episode",
        poster = null,
        episode = episode,
        seasonIndex = seasonIndex,
        season = season,
        data = "data-$id",
        apiName = "Test",
        id = id,
        index = index,
        position = position,
        duration = duration,
        score = null,
        description = null,
        isFiller = null,
        tvType = TvType.Anime,
        parentId = 1,
        videoWatchState = watchState,
    )

    private fun subtitle(url: String = "https://example.com/sub.vtt") = SubtitleData(
        originalName = "English",
        nameSuffix = "",
        url = url,
        origin = SubtitleOrigin.URL,
        mimeType = "text/vtt",
        headers = emptyMap(),
        languageCode = "en",
    )

    @Test
    fun episodeOrderingSortsProviderOrderButKeepsProviderIndex() {
        val indexer = ResultViewModel2.EpisodeIndexer(DubStatus.Subbed, 1)
        val providerOrder = listOf(
            episode(id = 1, episode = 3, index = 0),
            episode(id = 2, episode = 1, index = 1),
            episode(id = 3, episode = 2, index = 2),
        )

        val sorted = EpisodeListOrdering.sortByEpisode(mapOf(indexer to providerOrder))
            .getValue(indexer)

        assertEquals(listOf(1, 2, 3), sorted.map { it.episode })
        assertEquals(listOf(1, 2, 0), sorted.map { it.index })
    }

    @Test
    fun episodeRangePolicyBucketsAscendingEpisodes() {
        val episodes = (1..61).map { episode(id = it, episode = it) }
        val ranges = EpisodeRangePolicy.ranges(episodes, rangeSize = 50)

        assertEquals(
            listOf(
                EpisodeRange(0, 50, 1, 50),
                EpisodeRange(50, 11, 51, 61),
            ),
            ranges
        )
        assertEquals(
            listOf(EpisodeRange(0, 10, 1, 10)),
            EpisodeRangePolicy.ranges(episodes.take(10), rangeSize = 50)
        )
        assertTrue(EpisodeRangePolicy.ranges(emptyList(), rangeSize = 50).isEmpty())
    }

    @Test
    fun resumeLatestPolicySkipsWatchedAndFinishedEpisodes() {
        val episodes = listOf(
            episode(id = 1, episode = 1),
            episode(
                id = 2,
                episode = 2,
                watchState = VideoWatchState.Watched,
                position = 0L,
                duration = 0L,
            ),
            episode(id = 3, episode = 3, position = 950L, duration = 1000L),
            episode(id = 4, episode = 4, position = 500L, duration = 1000L),
            episode(id = 5, episode = 5),
        )

        val resolved = ResumeLatestPolicy.resolve(
            orderedEpisodes = episodes,
            savedEpisodeId = 2,
            targetSeason = 1,
            targetEpisode = 1,
        )

        assertEquals(4, resolved?.id)
    }

    @Test
    fun resumeLatestPolicyUsesAutostartTargetWhenNoSavedResume() {
        val episodes = listOf(
            episode(id = 1, episode = 1, season = 1),
            episode(id = 2, episode = 2, season = 1),
            episode(id = 3, episode = 1, season = 2),
            episode(id = 4, episode = 2, season = 2),
        )

        val resolved = ResumeLatestPolicy.resolve(
            orderedEpisodes = episodes,
            savedEpisodeId = null,
            targetSeason = 2,
            targetEpisode = 1,
        )

        assertEquals(3, resolved?.id)
    }

    @Test
    fun resumeLatestPolicyWrapsAcrossRangesAndNeverReturnsNullForWatchedList() {
        val episodes = listOf(
            episode(id = 1, episode = 1),
            episode(id = 2, episode = 2),
            episode(
                id = 3,
                episode = 3,
                watchState = VideoWatchState.Watched,
                position = 0L,
            ),
            episode(
                id = 4,
                episode = 4,
                watchState = VideoWatchState.Watched,
                position = 0L,
            ),
        )

        assertEquals(
            1,
            ResumeLatestPolicy.resolve(
                orderedEpisodes = episodes,
                savedEpisodeId = 3,
                targetSeason = 1,
                targetEpisode = 1,
            )?.id
        )

        val allWatched = episodes.map { it.copy(videoWatchState = VideoWatchState.Watched) }
        assertEquals(
            allWatched.last().id,
            ResumeLatestPolicy.resolve(
                orderedEpisodes = allWatched,
                savedEpisodeId = 2,
                targetSeason = 1,
                targetEpisode = 1,
            )?.id
        )
        assertNull(
            ResumeLatestPolicy.resolve(
                orderedEpisodes = emptyList(),
                savedEpisodeId = null,
                targetSeason = null,
                targetEpisode = null,
            )
        )
    }

    @Test
    fun episodeJumpPolicyRequiresExactRangeAndActualEpisode() {
        val episodes = listOf(
            episode(id = 1, episode = 1),
            episode(id = 2, episode = 2),
            episode(id = 3, episode = 5),
            episode(id = 4, episode = 6),
            episode(id = 5, episode = 10),
            episode(id = 6, episode = 11),
        )
        val ranges = listOf(
            EpisodeRange(startIndex = 0, length = 4, startEpisode = 1, endEpisode = 6),
            EpisodeRange(startIndex = 4, length = 2, startEpisode = 10, endEpisode = 11),
        )

        assertEquals(
            ranges[0],
            EpisodeJumpPolicy.findContainingRange(ranges, episodes, targetEpisode = 5)
        )
        assertEquals(
            ranges[1],
            EpisodeJumpPolicy.findContainingRange(ranges, episodes, targetEpisode = 10)
        )
        // Numerically inside the first range, but episode 3 does not exist.
        assertNull(EpisodeJumpPolicy.findContainingRange(ranges, episodes, targetEpisode = 3))
        assertNull(EpisodeJumpPolicy.findContainingRange(ranges, episodes, targetEpisode = 12))
        assertNull(EpisodeJumpPolicy.findContainingRange(emptyList(), episodes, targetEpisode = 1))
    }

    @Test
    fun episodeRangeLocatorFindsOwningIndexerAndRange() {
        val subbed = ResultViewModel2.EpisodeIndexer(DubStatus.Subbed, 1)
        val dubbed = ResultViewModel2.EpisodeIndexer(DubStatus.Dubbed, 1)
        val episodes = mapOf(
            subbed to (1..3).map { episode(id = 100 + it, episode = it) },
            dubbed to (1..3).map { episode(id = 200 + it, episode = it) },
        )
        val ranges = episodes.mapValues { (_, list) ->
            EpisodeRangePolicy.ranges(list, rangeSize = 50)
        }

        val located = EpisodeRangeLocator.locate(episodes, ranges, episodeId = 202)
        assertEquals(dubbed, located?.first)
        assertEquals(ranges.getValue(dubbed).first(), located?.second)
        assertNull(EpisodeRangeLocator.locate(episodes, ranges, episodeId = 999))
    }

    @Test
    fun markWatchedPolicyUsesClickedEpisodesDubAndSeason() {
        val dubbedSeason1 = ResultViewModel2.EpisodeIndexer(DubStatus.Dubbed, 1)
        val dubbedSeason2 = ResultViewModel2.EpisodeIndexer(DubStatus.Dubbed, 2)
        val dubbedSeason3 = ResultViewModel2.EpisodeIndexer(DubStatus.Dubbed, 3)
        val subbedSeason1 = ResultViewModel2.EpisodeIndexer(DubStatus.Subbed, 1)
        val specials = ResultViewModel2.EpisodeIndexer(DubStatus.Dubbed, 0)
        val episodes = mapOf(
            dubbedSeason1 to listOf(
                episode(id = 10, episode = 1),
                episode(id = 11, episode = 2),
                episode(id = 12, episode = 3),
            ),
            dubbedSeason2 to listOf(
                episode(id = 20, episode = 1, season = 2),
                episode(id = 21, episode = 2, season = 2),
                episode(id = 22, episode = 3, season = 2),
            ),
            dubbedSeason3 to listOf(episode(id = 30, episode = 1, season = 3)),
            subbedSeason1 to listOf(
                episode(id = 40, episode = 1),
                episode(id = 41, episode = 2),
            ),
            specials to listOf(episode(id = 50, episode = 1, season = 0, seasonIndex = 0)),
        )

        val target = MarkWatchedPolicy.findIndexer(episodes, episodeId = 21)
        assertEquals(dubbedSeason2, target)
        assertEquals(
            setOf(10, 11, 12, 20, 21),
            MarkWatchedPolicy.episodeIdsUpTo(episodes, target!!, targetEpisode = 2).toSet()
        )

        val subTarget = MarkWatchedPolicy.findIndexer(episodes, episodeId = 41)
        assertEquals(subbedSeason1, subTarget)
        assertEquals(
            setOf(40, 41),
            MarkWatchedPolicy.episodeIdsUpTo(episodes, subTarget!!, targetEpisode = 2).toSet()
        )
        assertNull(MarkWatchedPolicy.findIndexer(episodes, episodeId = 999))
    }

    @Test
    fun linkReloadPolicyOnlyReportsSuccessWhenLinksOrSubsExist() {
        val empty = LinkLoadingResult(emptyList(), emptyList(), hashMapOf())
        assertEquals(R.string.no_links_found_toast, LinkReloadPolicy.toastRes(empty))
        assertFalse(LinkReloadPolicy.hasLinks(empty))

        val withLink = LinkLoadingResult(listOf(extractorLink()), emptyList(), hashMapOf())
        assertEquals(R.string.links_reloaded_toast, LinkReloadPolicy.toastRes(withLink))
        assertTrue(LinkReloadPolicy.hasLinks(withLink))

        val withSub = LinkLoadingResult(emptyList(), listOf(subtitle()), hashMapOf())
        assertEquals(R.string.links_reloaded_toast, LinkReloadPolicy.toastRes(withSub))
        assertTrue(LinkReloadPolicy.hasLinks(withSub))
    }

    @Test
    fun episodeReloadPolicySlicesSafelyAndFallsBackToEmpty() {
        val indexer = ResultViewModel2.EpisodeIndexer(DubStatus.Subbed, 1)
        val episodes = mapOf(
            indexer to (1..5).map { episode(id = it, episode = it) }
        )
        val range = EpisodeRange(startIndex = 1, length = 3, startEpisode = 2, endEpisode = 4)

        assertEquals(
            listOf(2, 3, 4),
            EpisodeReloadPolicy.slice(episodes, indexer, range).map { it.episode }
        )
        assertTrue(EpisodeReloadPolicy.slice(episodes, null, range).isEmpty())
        assertTrue(EpisodeReloadPolicy.slice(episodes, indexer, null).isEmpty())
        assertTrue(EpisodeReloadPolicy.slice(emptyMap(), indexer, range).isEmpty())
        assertEquals(
            listOf(5),
            EpisodeReloadPolicy.slice(
                episodes,
                indexer,
                EpisodeRange(startIndex = 4, length = 10, startEpisode = 5, endEpisode = 5),
            ).map { it.episode }
        )
    }

    @Test
    fun comingSoonUiPolicyHidesPlayAndEpisodesForCachedComingSoonPage() {
        val comingSoon = ComingSoonUiPolicy.resolve(
            comingSoon = true,
            movieAvailable = true,
            episodesAvailable = true,
            resumeVisible = false,
        )
        assertTrue(comingSoon.bannerVisible)
        assertEquals(false, comingSoon.playMovieVisible)
        assertEquals(false, comingSoon.playSeriesVisible)
        assertEquals(false, comingSoon.episodesVisible)
        assertTrue(comingSoon.focusBookmark)

        val normalMovie = ComingSoonUiPolicy.resolve(
            comingSoon = false,
            movieAvailable = true,
            episodesAvailable = false,
            resumeVisible = false,
        )
        assertFalse(normalMovie.bannerVisible)
        assertEquals(true, normalMovie.playMovieVisible)
        assertNull(normalMovie.playSeriesVisible)
        assertNull(normalMovie.episodesVisible)
        assertFalse(normalMovie.focusBookmark)

        val resumedSeries = ComingSoonUiPolicy.resolve(
            comingSoon = false,
            movieAvailable = false,
            episodesAvailable = true,
            resumeVisible = true,
        )
        assertNull(resumedSeries.playMovieVisible)
        assertEquals(false, resumedSeries.playSeriesVisible)
        assertEquals(true, resumedSeries.episodesVisible)
    }

    @Test
    fun pendingPathActionQueueDrainsInOrderAndClears() {
        val queue = PendingPathActionQueue()
        val first = 1 to episode(id = 1, episode = 1)
        val second = 2 to episode(id = 2, episode = 2)

        assertTrue(queue.isEmpty())
        queue.addAll(listOf(first, second))
        assertFalse(queue.isEmpty())
        assertEquals(listOf(first, second), queue.drain())
        assertTrue(queue.isEmpty())

        queue.addAll(listOf(first))
        queue.clear()
        assertTrue(queue.isEmpty())
    }

    @Test
    fun pendingStartActionStoreIsOneShotAcrossReloads() {
        val action = AutoResume(
            season = 1,
            episode = 4,
            id = 44,
            startAction = START_ACTION_LOAD_EP,
        )
        val store = PendingStartActionStore()
        store.remember(action)
        assertEquals(action, store.peek())
        assertEquals(action, store.consume())
        assertNull(store.consume())

        // A read-only arguments bundle returns the same action again on reload; do not replay it.
        store.remember(action)
        assertNull(store.peek())
        assertNull(store.consume())

        // A genuinely new action still works.
        val other = action.copy(episode = 5, id = 55)
        store.remember(other)
        assertEquals(other, store.consume())

        // Simulates restoration with a fresh ViewModel store after process death.
        val restored = PendingStartActionStore()
        restored.remember(action)
        assertEquals(action, restored.peek())
    }

    @Test
    fun syncUpdateGateSeparatesMetadataAndUserDataGenerations() {
        val gate = SyncUpdateGate()
        val meta1 = gate.beginMetadata()
        val user1 = gate.beginUserData()
        val meta2 = gate.beginMetadata()

        assertFalse(gate.isMetadataCurrent(meta1))
        assertTrue(gate.isMetadataCurrent(meta2))
        assertTrue(gate.isUserDataCurrent(user1))

        val user2 = gate.beginUserData()
        assertFalse(gate.isUserDataCurrent(user1))
        assertTrue(gate.isUserDataCurrent(user2))

        // Mirrors setSync()/clear() invalidating both in-flight requests.
        gate.invalidate()
        assertFalse(gate.isMetadataCurrent(meta2))
        assertFalse(gate.isUserDataCurrent(user2))

        val meta3 = gate.beginMetadata()
        val user3 = gate.beginUserData()
        assertTrue(gate.isMetadataCurrent(meta3))
        assertTrue(gate.isUserDataCurrent(user3))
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
