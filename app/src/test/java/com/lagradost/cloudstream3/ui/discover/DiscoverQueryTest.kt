package com.lagradost.cloudstream3.ui.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverQueryTest {
    @Test
    fun `default movie query only asks for the first popular page`() {
        val params = DiscoverFilters.DEFAULT.buildParams(1)

        assertEquals("/discover/movie", DiscoverCatalogue.MOVIES.path)
        assertEquals("popularity.desc", params["sort_by"])
        assertEquals("false", params["include_adult"])
        assertEquals("en-US", params["language"])
        assertEquals("1", params["page"])
        assertNull(params["vote_average.gte"])
        assertNull(params["vote_count.gte"])
        assertNull(params["with_genres"])
        assertNull(params["with_original_language"])
        assertNull(params["primary_release_date.gte"])
        assertNull(params["first_air_date.gte"])
    }

    @Test
    fun `sort fields follow the catalogue`() {
        assertEquals(
            "primary_release_date.desc",
            DiscoverSort.NEWEST.value(DiscoverCatalogue.MOVIES),
        )
        assertEquals(
            "first_air_date.desc",
            DiscoverSort.NEWEST.value(DiscoverCatalogue.SERIES),
        )
        assertEquals(
            "primary_release_date.asc",
            DiscoverSort.OLDEST.value(DiscoverCatalogue.MOVIES),
        )
        assertEquals(
            "first_air_date.asc",
            DiscoverSort.OLDEST.value(DiscoverCatalogue.SERIES),
        )
        assertEquals(
            "original_title.asc",
            DiscoverSort.TITLE_AZ.value(DiscoverCatalogue.MOVIES),
        )
        assertEquals("name.asc", DiscoverSort.TITLE_AZ.value(DiscoverCatalogue.SERIES))
        assertEquals(
            "vote_average.desc",
            DiscoverSort.TOP_RATED.value(DiscoverCatalogue.SERIES),
        )
    }

    @Test
    fun `rating floors add a minimum score and vote count`() {
        val params = DiscoverFilters(rating = DiscoverRating.SEVEN).buildParams(1)

        assertEquals("7", params["vote_average.gte"])
        assertEquals("50", params["vote_count.gte"])
    }

    @Test
    fun `top rated always has a vote floor even without a rating filter`() {
        val params = DiscoverFilters(sort = DiscoverSort.TOP_RATED).buildParams(1)
        assertEquals("200", params["vote_count.gte"])
        assertNull(params["vote_average.gte"])

        val strict = DiscoverFilters(
            sort = DiscoverSort.TOP_RATED,
            rating = DiscoverRating.EIGHT,
        ).buildParams(1)
        assertEquals("200", strict["vote_count.gte"])
        assertEquals("8", strict["vote_average.gte"])
    }

    @Test
    fun `year ranges use the release field of the catalogue`() {
        val movies = DiscoverFilters(year = DiscoverYear.Y2010S).buildParams(2)
        assertEquals("2010-01-01", movies["primary_release_date.gte"])
        assertEquals("2019-12-31", movies["primary_release_date.lte"])
        assertNull(movies["first_air_date.gte"])

        val series = DiscoverFilters(
            catalogue = DiscoverCatalogue.SERIES,
            year = DiscoverYear.Y2020S,
        ).buildParams(1)
        assertEquals("2020-01-01", series["first_air_date.gte"])
        assertEquals("2029-12-31", series["first_air_date.lte"])
        assertNull(series["primary_release_date.gte"])
    }

    @Test
    fun `language and genres are only sent when selected`() {
        val filters = DiscoverFilters(
            language = DiscoverLanguage.JAPANESE,
            genreIds = setOf(878, 18),
        )
        val params = filters.buildParams(1)

        assertEquals("ja", params["with_original_language"])
        assertEquals("18,878", params["with_genres"])
    }

    @Test
    fun `pages outside the TMDB range are clamped`() {
        assertEquals("1", DiscoverFilters.DEFAULT.buildParams(0)["page"])
        assertEquals("1", DiscoverFilters.DEFAULT.buildParams(-4)["page"])
        assertEquals("500", DiscoverFilters.DEFAULT.buildParams(900)["page"])
    }

    @Test
    fun `switching catalogue drops genre ids the new catalogue does not have`() {
        val initial = DiscoverFilters(
            catalogue = DiscoverCatalogue.MOVIES,
            genreIds = setOf(16, 28),
        )
        val series = initial.withCatalogue(DiscoverCatalogue.SERIES)

        assertEquals(DiscoverCatalogue.SERIES, series.catalogue)
        assertEquals(setOf(16), series.genreIds)

        val action = DiscoverFilters(
            catalogue = DiscoverCatalogue.SERIES,
            genreIds = setOf(16, 10759),
        ).withCatalogue(DiscoverCatalogue.MOVIES)
        assertEquals(setOf(16), action.genreIds)
        assertTrue(action.genreIds.subtract(DiscoverGenres.idsFor(DiscoverCatalogue.MOVIES)).isEmpty())
    }

    @Test
    fun `default filters are recognised for the reset chip`() {
        assertTrue(DiscoverFilters.DEFAULT.isDefault)
        assertFalse(DiscoverFilters(rating = DiscoverRating.SIX).isDefault)
        assertFalse(DiscoverFilters(year = DiscoverYear.Y1990S).isDefault)
        assertFalse(DiscoverFilters(genreIds = setOf(18)).isDefault)
        assertFalse(DiscoverFilters(sort = DiscoverSort.NEWEST).isDefault)
    }

    @Test
    fun `genre catalogues are catalogue specific and sorted by their own ids`() {
        val movieIds = DiscoverGenres.idsFor(DiscoverCatalogue.MOVIES)
        val seriesIds = DiscoverGenres.idsFor(DiscoverCatalogue.SERIES)

        assertTrue(28 in movieIds)
        assertFalse(28 in seriesIds)
        assertTrue(10759 in seriesIds)
        assertFalse(10759 in movieIds)
        assertTrue(16 in movieIds)
        assertTrue(16 in seriesIds)
    }
}
