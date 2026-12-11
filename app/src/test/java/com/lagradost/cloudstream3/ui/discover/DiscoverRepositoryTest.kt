package com.lagradost.cloudstream3.ui.discover

import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.ui.search.GenreDiscoverApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DiscoverRepositoryTest {
    private fun payload(
        results: String,
        page: Int = 1,
        totalPages: Int = 1,
    ): String = """{"page":$page,"total_pages":$totalPages,"results":[$results]}"""

    @Test
    fun `movie page maps to positive ids with poster year and score`() = runBlocking {
        var requestedPath = ""
        var requestedParams = emptyMap<String, String>()
        val repository = DiscoverRepository { path, params ->
            requestedPath = path
            requestedParams = params
            payload(
                results = """
                    {"id":42,"title":"Film","release_date":"2021-06-02",
                     "poster_path":"/poster.jpg","vote_average":8.2,"vote_count":900},
                    {"id":43,"title":"Unrated","vote_average":9.0,"vote_count":0}
                """.trimIndent(),
            )
        }

        val page = repository.load(DiscoverFilters(), 1)

        assertEquals("/discover/movie", requestedPath)
        assertEquals("1", requestedParams["page"])
        assertEquals(2, page.items.size)
        val film = page.items[0] as MovieSearchResponse
        assertEquals(42, film.id)
        assertEquals(2021, film.year)
        assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", film.posterUrl)
        assertEquals(GenreDiscoverApi.DISCOVER_PROVIDER_NAME, film.apiName)
        assertNull((page.items[1] as MovieSearchResponse).score)
        assertFalse(page.hasNext)
    }

    @Test
    fun `series catalogue maps ids negative even without media_type`() = runBlocking {
        val repository = DiscoverRepository { _, _ ->
            payload(
                results = """{"id":42,"name":"Show","first_air_date":"2024-02-02"}""",
            )
        }

        val page = repository.load(
            DiscoverFilters(catalogue = DiscoverCatalogue.SERIES),
            1,
        )

        val show = page.items.single() as TvSeriesSearchResponse
        assertEquals(-42, show.id)
        assertEquals("Show", show.name)
        assertEquals(2024, show.year)
        assertEquals("https://www.themoviedb.org/tv/42", show.url)
    }

    @Test
    fun `adult blank and id-less results are dropped and duplicates collapse`() = runBlocking {
        val repository = DiscoverRepository { _, _ ->
            payload(
                results = """
                    {"id":1,"title":"Good"},
                    {"id":1,"title":"Good duplicate"},
                    {"id":2,"title":"   "},
                    {"id":3,"title":"Adult","adult":true},
                    {"id":0,"title":"Bad id"},
                    {"title":"No id"}
                """.trimIndent(),
            )
        }

        val page = repository.load(DiscoverFilters(), 1)

        assertEquals(1, page.items.size)
        assertEquals("Good", page.items.single().name)
    }

    @Test
    fun `pagination follows total pages and stops on an empty page`() = runBlocking {
        val repository = DiscoverRepository { _, _ ->
            payload(results = """{"id":1,"title":"Film"}""", page = 2, totalPages = 3)
        }
        val second = repository.load(DiscoverFilters(), 2)
        assertTrue(second.hasNext)

        val emptyRepository = DiscoverRepository { _, _ ->
            payload(results = "", page = 500, totalPages = 500)
        }
        val last = emptyRepository.load(DiscoverFilters(), 500)
        assertTrue(last.items.isEmpty())
        assertFalse(last.hasNext)
    }

    @Test
    fun `missing fields and unknown members do not fail parsing`() = runBlocking {
        val repository = DiscoverRepository { _, _ ->
            """{"results":[{"id":7,"title":"Film","unknown":{"nested":true}}]}"""
        }

        val page = repository.load(DiscoverFilters(), 1)

        assertEquals(1, page.items.size)
        assertEquals("Film", page.items.single().name)
        assertFalse(page.hasNext)
    }

    @Test
    fun `catalogue params are forwarded with the clamped page`() = runBlocking {
        var params = emptyMap<String, String>()
        val repository = DiscoverRepository { _, forwarded ->
            params = forwarded
            payload(results = "", page = 900, totalPages = 500)
        }

        repository.load(
            DiscoverFilters(
                catalogue = DiscoverCatalogue.SERIES,
                sort = DiscoverSort.TOP_RATED,
                rating = DiscoverRating.EIGHT,
                genreIds = setOf(18),
            ),
            900,
        )

        assertEquals("vote_average.desc", params["sort_by"])
        assertEquals("8", params["vote_average.gte"])
        assertEquals("18", params["with_genres"])
        assertEquals("500", params["page"])
    }

    @Test(expected = IOException::class)
    fun `network failures propagate to the retry state`() = runBlocking {
        DiscoverRepository { _, _ -> throw IOException("Offline") }
            .load(DiscoverFilters(), 1)
        Unit
    }

    @Test(expected = CancellationException::class)
    fun `cancellation propagates when the screen is dismissed`() = runBlocking {
        DiscoverRepository { _, _ -> throw CancellationException("Dismissed") }
            .load(DiscoverFilters(), 1)
        Unit
    }

    @Test(expected = SerializationException::class)
    fun `malformed payloads surface as an error`() = runBlocking {
        DiscoverRepository { _, _ -> "<html>not json</html>" }
            .load(DiscoverFilters(), 1)
        Unit
    }
}
