package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchNsfwFilterTest {
    private data class FakeSearchResponse(
        override val name: String,
        override val url: String,
        override val apiName: String = "MixedProvider",
        override var type: TvType?,
        override var posterUrl: String? = null,
        override var posterHeaders: Map<String, String>? = null,
        override var id: Int? = null,
        override var quality: SearchQuality? = null,
        override var score: Score? = null,
    ) : SearchResponse

    @Test
    fun `filterSearchItems strips NSFW when allowNsfw is false`() {
        val items = listOf(
            FakeSearchResponse("Movie One", "https://example.com/1", type = TvType.Movie),
            FakeSearchResponse("Adult Clip", "https://example.com/2", type = TvType.NSFW),
            FakeSearchResponse("Series One", "https://example.com/3", type = TvType.TvSeries),
            FakeSearchResponse("Untyped Entry", "https://example.com/4", type = null),
        )

        val filtered = SearchViewModel.filterSearchItems(items, allowNsfw = false)
        assertEquals(
            listOf("Movie One", "Series One", "Untyped Entry"),
            filtered.map { it.name },
        )
    }

    @Test
    fun `filterSearchItems keeps NSFW when allowNsfw is true`() {
        val items = listOf(
            FakeSearchResponse("Movie One", "https://example.com/1", type = TvType.Movie),
            FakeSearchResponse("Adult Clip", "https://example.com/2", type = TvType.NSFW),
        )

        val unfiltered = SearchViewModel.filterSearchItems(items, allowNsfw = true)
        assertEquals(listOf("Movie One", "Adult Clip"), unfiltered.map { it.name })
    }

    @Test
    fun `filterGenreItems enforces selectedTypes while passing untyped and respecting NSFW`() {
        val items = listOf(
            FakeSearchResponse("Movie One", "https://example.com/1", type = TvType.Movie),
            FakeSearchResponse("Adult Clip", "https://example.com/2", type = TvType.NSFW),
            FakeSearchResponse("Series One", "https://example.com/3", type = TvType.TvSeries),
            FakeSearchResponse("Untyped Entry", "https://example.com/4", type = null),
        )

        val moviesOnly = SearchViewModel.filterGenreItems(
            items = items,
            allowNsfw = false,
            selectedTypes = setOf(TvType.Movie),
        )
        assertEquals(listOf("Movie One", "Untyped Entry"), moviesOnly.map { it.name })

        val allAllowed = SearchViewModel.filterGenreItems(
            items = items,
            allowNsfw = true,
            selectedTypes = emptySet(),
        )
        assertEquals(
            listOf("Movie One", "Adult Clip", "Series One", "Untyped Entry"),
            allAllowed.map { it.name },
        )

        val nsfwBlockedEvenWhenSelected = SearchViewModel.filterGenreItems(
            items = items,
            allowNsfw = false,
            selectedTypes = setOf(TvType.NSFW, TvType.TvSeries),
        )
        assertEquals(listOf("Series One", "Untyped Entry"), nsfwBlockedEvenWhenSelected.map { it.name })
    }

    @Test
    fun `intersectGenreItems matches by exact URL or normalized title`() {
        val actionList = listOf(
            FakeSearchResponse("Inception (2010)", "https://p1.example/inception", type = TvType.Movie),
            FakeSearchResponse("The Matrix", "https://p1.example/matrix-a", type = TvType.Movie),
            FakeSearchResponse("John Wick", "https://p1.example/john-wick", type = TvType.Movie),
        )
        val scifiList = listOf(
            FakeSearchResponse("Inception", "https://p1.example/inception", type = TvType.Movie),
            FakeSearchResponse("The Matrix [HD]", "https://p1.example/matrix-b", type = TvType.Movie),
            FakeSearchResponse("Interstellar", "https://p1.example/interstellar", type = TvType.Movie),
        )

        val intersected = SearchViewModel.intersectGenreItems(listOf(actionList, scifiList))
        assertEquals(listOf("Inception (2010)", "The Matrix"), intersected.map { it.name })

        val disjoint = SearchViewModel.intersectGenreItems(
            listOf(
                listOf(FakeSearchResponse("Only One", "https://p1.example/1", type = TvType.Movie)),
                listOf(FakeSearchResponse("Only Two", "https://p1.example/2", type = TvType.Movie)),
            )
        )
        assertEquals(emptyList<String>(), disjoint.map { it.name })
    }

    @Test
    fun `filterGenreItems keeps AnimeMovie when Movie type is selected`() {
        val items = listOf(
            FakeSearchResponse("Your Name", "https://example.com/your-name", type = TvType.AnimeMovie),
            FakeSearchResponse("Attack on Titan", "https://example.com/aot", type = TvType.Anime),
            FakeSearchResponse("The Dark Knight", "https://example.com/tdk", type = TvType.Movie),
        )

        val filtered = SearchViewModel.filterGenreItems(
            items = items,
            allowNsfw = false,
            selectedTypes = setOf(TvType.Movie),
        )
        assertEquals(listOf("Your Name", "The Dark Knight"), filtered.map { it.name })
    }
}
