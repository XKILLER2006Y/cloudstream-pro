package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.ui.discover.TmdbTitle
import com.lagradost.cloudstream3.ui.discover.TmdbJson
import com.lagradost.cloudstream3.ui.search.GenreDiscoverApi
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbCatalogTest {
    private fun credit(
        name: String,
        year: Int?,
        score: Double?,
        isTv: Boolean,
        popularity: Double = 0.0,
    ): FilmographyCredit {
        val title = TmdbTitle(
            id = kotlin.math.abs(name.hashCode()) + 1,
            title = if (isTv) null else name,
            name = if (isTv) name else null,
            releaseDate = if (year != null && !isTv) "$year-01-01" else null,
            firstAirDate = if (year != null && isTv) "$year-01-01" else null,
            voteAverage = score,
            voteCount = 100,
            mediaType = if (isTv) "tv" else "movie",
            popularity = popularity,
        )
        return FilmographyCredit(
            card = requireNotNull(title.toSearchResponse()),
            popularity = popularity,
            year = year,
            isTv = isTv,
            language = "en",
        )
    }

    @Test
    fun `type filter separates movies and series`() {
        val credits = listOf(
            credit("Movie A", 2020, 7.0, isTv = false),
            credit("Series A", 2021, 8.0, isTv = true),
        )
        assertEquals(
            listOf("Movie A"),
            credits.applyFilmographyFilters(FilmographyFilters(type = FilmographyType.MOVIES))
                .map { it.card.name },
        )
        assertEquals(
            listOf("Series A"),
            credits.applyFilmographyFilters(FilmographyFilters(type = FilmographyType.SERIES))
                .map { it.card.name },
        )
        assertEquals(2, credits.applyFilmographyFilters(FilmographyFilters(type = FilmographyType.ALL)).size)
    }

    @Test
    fun `rating filter uses the score threshold and keeps unrated entries only for ANY`() {
        val credits = listOf(
            credit("Rated 8", 2020, 8.0, isTv = false),
            credit("Rated 6", 2021, 6.0, isTv = false),
            credit("Unrated", 2022, null, isTv = false),
        )
        assertEquals(
            listOf("Rated 8"),
            credits.applyFilmographyFilters(FilmographyFilters(rating = FilmographyRating.EIGHT))
                .map { it.card.name },
        )
        assertEquals(
            listOf("Rated 8", "Rated 6"),
            credits.applyFilmographyFilters(FilmographyFilters(rating = FilmographyRating.SIX))
                .map { it.card.name },
        )
        assertEquals(
            3,
            credits.applyFilmographyFilters(FilmographyFilters(rating = FilmographyRating.ANY)).size,
        )
    }

    @Test
    fun `sorts cover rating year and title while popularity keeps repository order`() {
        val credits = listOf(
            credit("Beta", 2019, 7.0, isTv = false, popularity = 9.0),
            credit("Alpha", 2022, 9.0, isTv = false, popularity = 5.0),
            credit("Gamma", 2015, 6.0, isTv = false, popularity = 7.0),
        )
        assertEquals(
            listOf("Beta", "Alpha", "Gamma"),
            credits.applyFilmographyFilters(FilmographyFilters(sort = FilmographySort.POPULAR))
                .map { it.card.name },
        )
        assertEquals(
            listOf("Alpha", "Beta", "Gamma"),
            credits.applyFilmographyFilters(FilmographyFilters(sort = FilmographySort.TOP_RATED))
                .map { it.card.name },
        )
        assertEquals(
            listOf("Alpha", "Beta", "Gamma"),
            credits.applyFilmographyFilters(FilmographyFilters(sort = FilmographySort.NEWEST))
                .map { it.card.name },
        )
        assertEquals(
            listOf("Gamma", "Beta", "Alpha"),
            credits.applyFilmographyFilters(FilmographyFilters(sort = FilmographySort.OLDEST))
                .map { it.card.name },
        )
        assertEquals(
            listOf("Alpha", "Beta", "Gamma"),
            credits.applyFilmographyFilters(FilmographyFilters(sort = FilmographySort.TITLE_AZ))
                .map { it.card.name },
        )
    }

    @Test
    fun `default filters are recognised for the reset chip`() {
        assertTrue(FilmographyFilters.DEFAULT.isDefault)
        assertFalse(FilmographyFilters(type = FilmographyType.SERIES).isDefault)
        assertFalse(FilmographyFilters(rating = FilmographyRating.SEVEN).isDefault)
        assertFalse(FilmographyFilters(sort = FilmographySort.NEWEST).isDefault)
    }

    @Test
    fun `movie and series cards get distinct signed ids and the provider search name`() {
        val movie = TmdbTitle(
            id = 10,
            title = "Same Id",
            releaseDate = "2020-05-01",
            voteAverage = 8.0,
            voteCount = 100,
        ).toSearchResponse("movie") as MovieSearchResponse
        val series = TmdbTitle(
            id = 10,
            name = "Same Id",
            firstAirDate = "2024-05-01",
            mediaType = "tv",
        ).toSearchResponse() as TvSeriesSearchResponse

        assertEquals(10, movie.id)
        assertEquals(-10, series.id)
        assertNotEquals(movie.id, series.id)
        assertEquals(GenreDiscoverApi.DISCOVER_PROVIDER_NAME, movie.apiName)
        assertEquals(2020, movie.year)
        assertEquals(2024, series.year)
        assertEquals("https://www.themoviedb.org/movie/10", movie.url)
        assertEquals("https://www.themoviedb.org/tv/10", series.url)
        assertEquals(8.0, movie.score?.toDouble() ?: 0.0, 0.01)
    }

    @Test
    fun `adult blank and id-less titles never become cards`() {
        assertNull(TmdbTitle(id = 1, title = "Adult", adult = true).toSearchResponse())
        assertNull(TmdbTitle(id = 1, title = "   ").toSearchResponse())
        assertNull(TmdbTitle(id = 0, title = "Bad id").toSearchResponse())
        assertNull(TmdbTitle(title = "No id").toSearchResponse())
    }

    @Test
    fun `title falls back to original title and empty dates give no year`() {
        val card = TmdbTitle(
            id = 3,
            title = "",
            originalTitle = " Original ",
            releaseDate = "",
        ).toSearchResponse()
        assertEquals("Original", card?.name)
        assertNull((card as MovieSearchResponse).year)
    }

    @Test
    fun `payload parsing ignores unknown fields and keeps media types`() {
        val payload = """
            {"cast":[
              {"id":1,"media_type":"movie","title":"Film","release_date":"2020-01-02",
               "unknown_field":{"nested":true}},
              {"id":2,"media_type":"tv","name":"Show","first_air_date":"2021-03-04"}
            ]}
        """.trimIndent()
        val credits = TmdbJson.decodeFromString<FilmographyCreditsFixture>(payload)
        assertEquals(2, credits.cast?.size)
        assertEquals("movie", credits.cast?.get(0)?.mediaType)
        assertEquals("tv", credits.cast?.get(1)?.mediaType)
    }

    @Test
    fun `score conversion keeps the TMDB scale`() {
        assertEquals(7.5, Score.from10(7.5)?.toDouble() ?: 0.0, 0.01)
        assertEquals(0.0, Score.from10(0.0)?.toDouble() ?: -1.0, 0.01)
    }
}

@kotlinx.serialization.Serializable
private data class FilmographyCreditsFixture(
    val cast: List<TmdbTitle>? = null,
)
