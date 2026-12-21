package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAuditHelpersTest {

    private fun TestSearch(url: String): SearchResponse = object : SearchResponse {
        override val name: String = url
        override val url: String = url
        override val apiName: String = "test"
        override var type: TvType? = null
        override var posterUrl: String? = null
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: Score? = null
    }

    @Test
    fun expansionPolicyPrefersStoredOriginAndNeverReturnsMinusOne() {
        val names = listOf("Movies", "Trending", "Anime")
        assertEquals(1, HomepageExpansionPolicy.resolveSectionIndex(1, names, "Introduced later"))
        assertEquals(2, HomepageExpansionPolicy.resolveSectionIndex(null, names, "Anime"))
        assertNull(HomepageExpansionPolicy.resolveSectionIndex(null, names, "Missing"))
        assertNull(HomepageExpansionPolicy.resolveSectionIndex(-1, names, "Missing"))
        assertEquals(0, HomepageExpansionPolicy.resolveSectionIndex(-1, names, "Movies"))
    }

    @Test
    fun previewPolicyReservesUniqueCandidatesAndRollsBackFailures() {
        val added = HashSet<String>()
        val candidates = listOf(
            TestSearch("a"),
            TestSearch("b"),
            TestSearch("a"),
            TestSearch("c"),
        )

        val first = PreviewResponsePolicy.reserve(candidates, added, 2)
        assertEquals(listOf("a", "b"), first.map { it.url })
        assertEquals(setOf("a", "b"), added)

        val next = PreviewResponsePolicy.reserve(candidates, added, 2)
        assertEquals(listOf("c"), next.map { it.url })

        // A failed preview releases its reservation so the candidate remains retryable.
        PreviewResponsePolicy.rollbackUrls(added, listOf("b"))
        assertFalse(added.contains("b"))
        assertTrue(PreviewResponsePolicy.hasMore(1, 24, added, candidates))
        val retried = PreviewResponsePolicy.reserve(candidates, added, 1)
        assertEquals(listOf("b"), retried.map { it.url })
    }

    @Test
    fun previewPolicyRollbackAllReservedOnCancellationAndComputesHasMoreFromRemaining() {
        val added = HashSet<String>()
        val candidates = listOf(TestSearch("a"), TestSearch("b"))
        val reserved = PreviewResponsePolicy.reserve(candidates, added, 2)
        PreviewResponsePolicy.rollback(added, reserved)
        assertTrue(added.isEmpty())

        added += "a"
        added += "b"
        assertFalse(PreviewResponsePolicy.hasMore(2, 24, added, candidates))
        added.remove("b")
        assertTrue(PreviewResponsePolicy.hasMore(2, 24, added, candidates))
        assertFalse(PreviewResponsePolicy.hasMore(24, 24, added, candidates))
    }

    private fun row(
        name: String,
        items: List<SearchResponse> = emptyList(),
    ) = HomeViewModel.ExpandableHomepageList(
        list = HomePageList(name = name, list = items),
        currentPage = 0,
        hasNext = false,
    )

    @Test
    fun tvHomeChannelPolicyUsesFirstNonEmptyDisplayedRowAndContentIdentity() {
        val empty = row("Empty")
        val trending = row("Trending", listOf(TestSearch("a")))
        val movies = row("Movies", listOf(TestSearch("b")))

        val ordered = TvHomeChannelPolicy.orderedRows(listOf(empty, trending, movies))
        assertEquals(listOf("Trending", "Movies", "Empty"), ordered.map { it.list.name })
        assertEquals("Trending", TvHomeChannelPolicy.firstNonEmpty(ordered)?.list?.name)
        assertNull(TvHomeChannelPolicy.firstNonEmpty(listOf(empty)))

        val page = linkedMapOf(
            "empty" to empty,
            "trending" to trending,
            "movies" to movies,
        )
        val orderedPage = TvHomeChannelPolicy.orderedPage(page)
        assertEquals(listOf("Trending", "Movies", "Empty"), orderedPage.values.map { it.list.name })
        // An already ordered map keeps its identity.
        assertEquals(orderedPage, TvHomeChannelPolicy.orderedPage(orderedPage))
        assertTrue(orderedPage === TvHomeChannelPolicy.orderedPage(orderedPage))

        val content = trending.list.list
        assertFalse(
            TvHomeChannelPolicy.shouldPersist(
                lastName = "Trending",
                lastContent = content,
                name = "Trending",
                content = content,
            )
        )
        // Same section name but a refreshed list instance must still reach the TV channel.
        assertTrue(
            TvHomeChannelPolicy.shouldPersist(
                lastName = "Trending",
                lastContent = content,
                name = "Trending",
                content = content.toList(),
            )
        )
        assertTrue(
            TvHomeChannelPolicy.shouldPersist(
                lastName = "Movies",
                lastContent = content,
                name = "Trending",
                content = content,
            )
        )
        assertTrue(
            TvHomeChannelPolicy.shouldPersist(
                lastName = null,
                lastContent = null,
                name = "Trending",
                content = content,
            )
        )
    }

    @Test
    fun bookmarkPolicyHidesEmptyPreferredSelectionButKeepsAvailableChips() {
        val available = linkedSetOf(WatchType.WATCHING, WatchType.COMPLETED)

        val empty = BookmarkPreferencePolicy.resolve(emptySet(), available)
        assertEquals(emptySet<WatchType>(), empty.preferred)
        assertFalse(empty.showBookmarks)
        assertEquals(available, empty.visible)

        val fallback = BookmarkPreferencePolicy.resolve(null, available)
        assertEquals(setOf(WatchType.WATCHING), fallback.preferred)
        assertTrue(fallback.showBookmarks)
        assertEquals(available, fallback.visible)

        val noneAvailable = BookmarkPreferencePolicy.resolve(null, emptySet())
        assertFalse(noneAvailable.showBookmarks)
        assertTrue(noneAvailable.visible.isEmpty())
    }

    private fun header(id: Int, name: String = "Show $id") = DownloadObjects.DownloadHeaderCached(
        apiName = "Provider",
        url = "https://example.com/$id",
        type = TvType.TvSeries,
        name = name,
        poster = "https://example.com/$id.jpg",
        cacheTime = 100L,
        id = id,
    )

    private fun resume(
        parentId: Int,
        episodeId: Int?,
        updateTime: Long,
        episode: Int? = 1,
        season: Int? = 1,
    ) = DownloadObjects.ResumeWatching(
        parentId = parentId,
        episodeId = episodeId,
        episode = episode,
        season = season,
        updateTime = updateTime,
        isFromDownload = false,
    )

    @Test
    fun resumePolicySortsRestoresBackupHeadersAndJoinsViewPositions() {
        val results = ResumeWatchingPolicy.merge(
            resumeWatching = listOf(
                resume(parentId = 1, episodeId = 101, updateTime = 10L),
                resume(parentId = 2, episodeId = 202, updateTime = 30L, episode = 5),
                resume(parentId = 3, episodeId = 303, updateTime = 20L),
                resume(parentId = 4, episodeId = 404, updateTime = 40L), // no header anywhere
            ),
            headers = mapOf(
                "1" to header(1, "Cached"),
                "2" to header(2, "Fresh"),
            ),
            backupHeaders = mapOf(
                "1" to header(1, "Backup ignored"),
                "3" to header(3, "Restored"),
            ),
            viewPositions = mapOf(
                "101" to DataStoreHelper.PosDur(1000L, 2000L),
                "202" to DataStoreHelper.PosDur(1500L, 3000L),
            ),
        )

        assertEquals(listOf(2, 3, 1), results.results.map { it.parentId })
        assertEquals(listOf(3), results.headersToRestore.map { it.parentId })
        assertEquals("Restored", results.headersToRestore.single().header.name)

        val first = results.results.first()
        assertEquals("Fresh", first.name)
        assertEquals(202, first.id)
        assertEquals(5, first.episode)
        assertEquals(DataStoreHelper.PosDur(1500L, 3000L), first.watchPos)

        val restored = results.results[1]
        assertEquals("Restored", restored.name)
        assertNull(restored.watchPos)

        val cached = results.results[2]
        assertEquals("Cached", cached.name)
        assertEquals(1000L, cached.watchPos?.position)
    }
}
