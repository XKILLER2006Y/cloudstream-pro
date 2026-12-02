package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.GenreCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenreDiscoverApiTest {

    @Test
    fun `single genre produces both movie and tv discover queries when supported`() {
        val action = GenreCatalog.byId("action")!!
        val queries = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(action),
            selectedTypes = emptySet(),
            allowNsfw = false,
            page = 1,
        )

        assertEquals(2, queries.size)
        val movie = queries[0]
        assertEquals("/discover/movie", movie.endpointPath)
        assertFalse(movie.isTv)
        assertEquals("28", movie.params["with_genres"])
        assertEquals("false", movie.params["include_adult"])
        assertEquals("1", movie.params["page"])

        val tv = queries[1]
        assertEquals("/discover/tv", tv.endpointPath)
        assertTrue(tv.isTv)
        assertEquals("10759", tv.params["with_genres"])
    }

    @Test
    fun `multi-genre combo joins TMDB genre IDs for both movie and tv`() {
        val action = GenreCatalog.byId("action")!!
        val scifi = GenreCatalog.byId("scifi")!!
        val queries = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(action, scifi),
            selectedTypes = emptySet(),
            allowNsfw = true,
            page = 2,
        )

        assertEquals(2, queries.size)
        assertEquals("28,878", queries[0].params["with_genres"])
        assertEquals("true", queries[0].params["include_adult"])
        assertEquals("2", queries[0].params["page"])
        assertEquals("10759,10765", queries[1].params["with_genres"])
    }

    @Test
    fun `movie-only secondary genre skips TV query so unrelated TV does not leak`() {
        val action = GenreCatalog.byId("action")!!
        val horror = GenreCatalog.byId("horror")!!
        val queries = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(action, horror),
            selectedTypes = emptySet(),
            allowNsfw = false,
            page = 1,
        )

        assertEquals(1, queries.size)
        assertEquals("/discover/movie", queries[0].endpointPath)
        assertEquals("28,27", queries[0].params["with_genres"])
    }

    @Test
    fun `anime adds Japanese original language filter and marks isAnime`() {
        val anime = GenreCatalog.byId("anime")!!
        val queries = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(anime),
            selectedTypes = emptySet(),
            allowNsfw = false,
            page = 1,
        )

        assertEquals(2, queries.size)
        for (q in queries) {
            assertTrue(q.isAnime)
            assertEquals("16", q.params["with_genres"])
            assertEquals("ja", q.params["with_original_language"])
        }
    }

    @Test
    fun `keyword genres biography and sport map to with_keywords`() {
        val bio = GenreCatalog.byId("biography")!!
        val sport = GenreCatalog.byId("sport")!!

        val bioQueries = GenreDiscoverApi.buildDiscoverQueries(listOf(bio), emptySet(), false, 1)
        assertEquals(2, bioQueries.size)
        assertEquals("9672", bioQueries[0].params["with_keywords"])
        assertEquals(null, bioQueries[0].params["with_genres"])

        val sportQueries = GenreDiscoverApi.buildDiscoverQueries(listOf(sport), emptySet(), false, 1)
        assertEquals(2, sportQueries.size)
        assertEquals("6075", sportQueries[0].params["with_keywords"])
    }

    @Test
    fun `selectedTypes restricts endpoints to Movie or TvSeries`() {
        val action = GenreCatalog.byId("action")!!

        val movieOnly = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(action),
            selectedTypes = setOf(TvType.Movie),
            allowNsfw = false,
            page = 1,
        )
        assertEquals(1, movieOnly.size)
        assertEquals("/discover/movie", movieOnly[0].endpointPath)

        val tvOnly = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(action),
            selectedTypes = setOf(TvType.TvSeries),
            allowNsfw = false,
            page = 1,
        )
        assertEquals(1, tvOnly.size)
        assertEquals("/discover/tv", tvOnly[0].endpointPath)
    }

    @Test
    fun `anime adapts responseType when filtered by Movie or TvSeries`() {
        val anime = GenreCatalog.byId("anime")!!

        val unfiltered = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(anime),
            selectedTypes = emptySet(),
            allowNsfw = false,
            page = 1,
        )
        assertEquals(listOf(TvType.AnimeMovie, TvType.Anime), unfiltered.map { it.responseType })

        val animeMovies = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(anime),
            selectedTypes = setOf(TvType.Movie),
            allowNsfw = false,
            page = 1,
        )
        assertEquals(1, animeMovies.size)
        assertEquals("/discover/movie", animeMovies[0].endpointPath)
        assertEquals(TvType.Movie, animeMovies[0].responseType)

        val animeSeries = GenreDiscoverApi.buildDiscoverQueries(
            genres = listOf(anime),
            selectedTypes = setOf(TvType.TvSeries),
            allowNsfw = false,
            page = 1,
        )
        assertEquals(1, animeSeries.size)
        assertEquals("/discover/tv", animeSeries[0].endpointPath)
        assertEquals(TvType.TvSeries, animeSeries[0].responseType)
    }
}
