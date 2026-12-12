package com.lagradost.cloudstream3.ui.anilist

import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

class AniListBrowseTest {

    private val today = LocalDate.of(2026, 12, 12)

    // --- three-state filter selection ---

    @Test
    fun `toggle cycles off include exclude off`() {
        var selection = AniListFilterSelection()
        assertEquals(AniListFilterState.OFF, selection.stateOf("Action"))

        selection = selection.toggle("Action")
        assertEquals(AniListFilterState.INCLUDE, selection.stateOf("Action"))
        assertEquals(setOf("Action"), selection.included)
        assertTrue(selection.excluded.isEmpty())

        selection = selection.toggle("Action")
        assertEquals(AniListFilterState.EXCLUDE, selection.stateOf("Action"))
        assertTrue(selection.included.isEmpty())
        assertEquals(setOf("Action"), selection.excluded)

        selection = selection.toggle("Action")
        assertEquals(AniListFilterState.OFF, selection.stateOf("Action"))
        assertEquals(0, selection.count)
    }

    @Test
    fun `toggling another name never leaves one name in both buckets`() {
        val selection = AniListFilterSelection()
            .toggle("Action")
            .toggle("Comedy")
            .toggle("Action")

        assertEquals(setOf("Comedy"), selection.included)
        assertEquals(setOf("Action"), selection.excluded)
        assertEquals(2, selection.count)
    }

    // --- query variables ---

    @Test
    fun `default variables pin the page sort and adult exclusion`() {
        val variables = AniListBrowseFilters.DEFAULT.buildVariables(page = 1)

        assertEquals(1, variables["page"]!!.jsonPrimitive.int)
        assertEquals(AniListBrowseFilters.PER_PAGE, variables["perPage"]!!.jsonPrimitive.int)
        assertEquals(listOf("TRENDING_DESC"), variables.strings("sort"))
        assertEquals(false, variables["isAdult"]!!.jsonPrimitive.content.toBoolean())
        assertNull(variables["search"])
        assertNull(variables["seasonYear"])
        assertNull(variables["season"])
        assertNull(variables["format"])
        assertNull(variables["genre_in"])
        assertNull(variables["tag_not_in"])
    }

    @Test
    fun `all filters map to their graphql variable names`() {
        val filters = AniListBrowseFilters(
            query = "  frieren  ",
            sort = AniListSort.SCORE,
            season = AniListSeason.FALL,
            year = 2023,
            format = AniListFormat.TV,
            genres = AniListFilterSelection(
                included = setOf("Adventure", "Drama"),
                excluded = setOf("Ecchi"),
            ),
            tags = AniListFilterSelection(
                included = setOf("Female Protagonist"),
                excluded = setOf("Isekai", "School"),
            ),
        )

        val variables = filters.buildVariables(page = 2)

        assertEquals("frieren", variables["search"]!!.jsonPrimitive.content)
        assertEquals(listOf("SCORE_DESC"), variables.strings("sort"))
        assertEquals("FALL", variables["season"]!!.jsonPrimitive.content)
        assertEquals(2023, variables["seasonYear"]!!.jsonPrimitive.int)
        assertEquals("TV", variables["format"]!!.jsonPrimitive.content)
        assertEquals(listOf("Adventure", "Drama"), variables.strings("genre_in"))
        assertEquals(listOf("Ecchi"), variables.strings("genre_not_in"))
        assertEquals(listOf("Female Protagonist"), variables.strings("tag_in"))
        assertEquals(listOf("Isekai", "School"), variables.strings("tag_not_in"))
    }

    @Test
    fun `paging is clamped to the accepted range`() {
        val defaults = AniListBrowseFilters.DEFAULT
        assertEquals(1, defaults.buildVariables(page = 0).page())
        assertEquals(AniListBrowseFilters.MAX_PAGE, defaults.buildVariables(page = 999).page())
        assertEquals(1, defaults.buildVariables(page = 1, perPage = 0)["perPage"]!!.jsonPrimitive.int)
        assertEquals(
            AniListBrowseFilters.MAX_PER_PAGE,
            defaults.buildVariables(page = 1, perPage = 999)["perPage"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `out of range years and blank names are dropped`() {
        val filters = AniListBrowseFilters(
            query = "   ",
            year = 1800,
            genres = AniListFilterSelection(included = setOf("", "  ", "Action")),
        )

        val variables = filters.buildVariables(page = 1)

        assertNull(variables["search"])
        assertNull(variables["seasonYear"])
        assertEquals(listOf("Action"), variables.strings("genre_in"))
    }

    // --- presets ---

    @Test
    fun `season derivation follows the calendar quarters`() {
        fun season(month: Int, day: Int = 1) =
            AniListSeason.of(LocalDate.of(2026, month, day))

        assertEquals(AniListSeason.WINTER, season(1))
        assertEquals(AniListSeason.WINTER, season(3, 31))
        assertEquals(AniListSeason.SPRING, season(4))
        assertEquals(AniListSeason.SPRING, season(6, 30))
        assertEquals(AniListSeason.SUMMER, season(7))
        assertEquals(AniListSeason.SUMMER, season(9, 30))
        assertEquals(AniListSeason.FALL, season(10))
        assertEquals(AniListSeason.FALL, season(12, 31))
    }

    @Test
    fun `this season preset pins the current year season and tv format`() {
        val filters = AniListPreset.THIS_SEASON.apply(AniListBrowseFilters(), today)

        assertEquals(AniListSort.POPULAR, filters.sort)
        assertEquals(AniListSeason.FALL, filters.season)
        assertEquals(2026, filters.year)
        assertEquals(AniListFormat.TV, filters.format)
    }

    @Test
    fun `trending and top rated clear season year and format`() {
        val base = AniListBrowseFilters(
            season = AniListSeason.SUMMER,
            year = 2024,
            format = AniListFormat.OVA,
        )

        val trending = AniListPreset.TRENDING.apply(base, today)
        assertEquals(AniListSort.TRENDING, trending.sort)
        assertNull(trending.season)
        assertNull(trending.year)
        assertNull(trending.format)

        val topRated = AniListPreset.TOP_RATED.apply(base, today)
        assertEquals(AniListSort.SCORE, topRated.sort)
        assertNull(topRated.season)
        assertNull(topRated.year)
        assertNull(topRated.format)
    }

    @Test
    fun `movies preset sets the movie format`() {
        val filters = AniListPreset.MOVIES.apply(AniListBrowseFilters(), today)

        assertEquals(AniListSort.POPULAR, filters.sort)
        assertEquals(AniListFormat.MOVIE, filters.format)
        assertNull(filters.year)
        assertNull(filters.season)
    }

    @Test
    fun `presets keep the search term and genre selections`() {
        val base = AniListBrowseFilters(
            query = "frieren",
            genres = AniListFilterSelection(included = setOf("Adventure")),
            tags = AniListFilterSelection(excluded = setOf("Isekai")),
        )

        val filters = AniListPreset.MOVIES.apply(base, today)

        assertEquals("frieren", filters.query)
        assertEquals(setOf("Adventure"), filters.genres.included)
        assertEquals(setOf("Isekai"), filters.tags.excluded)
    }

    // --- parser ---

    private fun media(
        id: Int? = 42,
        english: String? = "Frieren",
        romaji: String? = "Sousou no Frieren",
        native: String? = null,
        poster: String? = "https://img.example/large.jpg",
        medium: String? = null,
        format: String? = "TV",
        year: Int? = 2023,
        score: Int? = 86,
        adult: Boolean? = false,
    ): String = buildString {
        append("{")
        if (id != null) append("\"id\":$id,")
        append("\"title\":{")
        append(listOfNotNull(
            english?.let { "\"english\":\"$it\"" },
            romaji?.let { "\"romaji\":\"$it\"" },
            native?.let { "\"native\":\"$it\"" },
        ).joinToString(","))
        append("},")
        append("\"coverImage\":{")
        append(listOfNotNull(
            poster?.let { "\"large\":\"$it\"" },
            medium?.let { "\"medium\":\"$it\"" },
        ).joinToString(","))
        append("},")
        if (format != null) append("\"format\":\"$format\",")
        if (year != null) append("\"seasonYear\":$year,")
        if (score != null) append("\"averageScore\":$score,")
        if (adult != null) append("\"isAdult\":$adult,")
        append("\"__typename\":\"Media\"")
        append("}")
    }

    private fun payload(rows: List<String>, hasNext: Boolean = false, includePageInfo: Boolean = true): String {
        val pageInfo = if (includePageInfo) "\"pageInfo\":{\"hasNextPage\":$hasNext}," else ""
        return """{"data":{"Page":{$pageInfo"media":[${rows.joinToString(",")}]}}}"""
    }

    private fun card(raw: String): AnimeSearchResponse? =
        AniListBrowseParser.parse(raw)?.items?.singleOrNull() as? AnimeSearchResponse

    @Test
    fun `parser maps the english title and all card fields`() {
        val parsed = AniListBrowseParser.parse(payload(listOf(media())))!!

        val card = parsed.items.single() as AnimeSearchResponse
        assertEquals("Frieren", card.name)
        assertEquals("https://anilist.co/anime/42", card.url)
        assertEquals(42, card.id)
        assertEquals("https://img.example/large.jpg", card.posterUrl)
        assertEquals(2023, card.year)
        assertEquals(86, card.score?.toInt(100))
        assertEquals(TvType.Anime, card.type)
        assertEquals(AniListCatalog.PROVIDER_NAME, card.apiName)
        assertFalse(parsed.hasNext)
    }

    @Test
    fun `parser falls back from english to romaji to native`() {
        val romaji = card(payload(listOf(media(english = "  ", romaji = "Romaji"))))
        assertEquals("Romaji", romaji?.name)

        val native = card(payload(listOf(media(english = null, romaji = null, native = "日本語"))))
        assertEquals("日本語", native?.name)
    }

    @Test
    fun `movie format maps to the anime movie type`() {
        val parsed = AniListBrowseParser.parse(payload(listOf(media(format = "MOVIE"))))!!

        assertEquals(TvType.AnimeMovie, parsed.items.single().type)
    }

    @Test
    fun `parser drops adult blank and id-less rows`() {
        val parsed = AniListBrowseParser.parse(
            payload(
                listOf(
                    media(id = 1, english = "Adult", adult = true),
                    media(id = 0, english = "Zero"),
                    media(id = null, english = "No id"),
                    media(id = 2, english = "  ", romaji = " ", native = " "),
                    media(id = 3, english = "Good", adult = false),
                )
            )
        )!!

        assertEquals(1, parsed.items.size)
        assertEquals("Good", parsed.items.single().name)
    }

    @Test
    fun `parser collapses duplicate ids`() {
        val parsed = AniListBrowseParser.parse(
            payload(
                listOf(
                    media(id = 7, english = "First"),
                    media(id = 7, english = "Second"),
                )
            )
        )!!

        assertEquals(1, parsed.items.size)
        assertEquals("First", parsed.items.single().name)
    }

    @Test
    fun `poster falls back to the medium cover`() {
        val card = card(payload(listOf(media(poster = null, medium = "https://img.example/medium.jpg"))))

        assertEquals("https://img.example/medium.jpg", card?.posterUrl)
    }

    @Test
    fun `missing scores and years stay null`() {
        val card = card(payload(listOf(media(score = null, year = null))))

        assertNull(card?.score)
        assertNull(card?.year)
    }

    @Test
    fun `malformed json and graphql errors return null`() {
        assertNull(AniListBrowseParser.parse("<html>not json</html>"))
        assertNull(AniListBrowseParser.parse("""{"data":null,"errors":[{"message":"Invalid query"}]}"""))
        assertNull(AniListBrowseParser.parse("""{"errors":[{"message":"Rate limited"}]}"""))
        assertNull(AniListBrowseParser.parse("""{"data":{}}"""))
    }

    @Test
    fun `missing pageinfo means no next page`() {
        val parsed = AniListBrowseParser.parse(
            payload(listOf(media()), includePageInfo = false)
        )!!

        assertFalse(parsed.hasNext)
    }

    @Test
    fun `next page is suppressed when every row was dropped`() {
        val parsed = AniListBrowseParser.parse(
            payload(listOf(media(id = 0, english = "Dropped")), hasNext = true)
        )!!

        assertTrue(parsed.items.isEmpty())
        assertFalse(parsed.hasNext)
    }

    // --- repository ---

    private fun repositoryPayload(rows: List<String>, hasNext: Boolean = true): String =
        payload(rows, hasNext)

    @Test
    fun `repository sends the query and filter variables`() = runBlocking {
        var body = emptyMap<String, String>()
        val repository = AniListBrowseRepository { captured ->
            body = captured
            repositoryPayload(listOf(media()))
        }
        val filters = AniListBrowseFilters(
            query = "frieren",
            genres = AniListFilterSelection(included = setOf("Adventure")),
            tags = AniListFilterSelection(excluded = setOf("Isekai")),
        )

        val page = repository.load(filters, 2)

        assertTrue(body["query"]!!.contains("AniListBrowse"))
        assertTrue(body["query"]!!.contains("genre_not_in"))
        val variables = Json.parseToJsonElement(body["variables"]!!).jsonObject
        assertEquals(2, variables["page"]!!.jsonPrimitive.int)
        assertEquals("frieren", variables["search"]!!.jsonPrimitive.content)
        assertEquals(listOf("Adventure"), variables.strings("genre_in"))
        assertEquals(listOf("Isekai"), variables.strings("tag_not_in"))
        assertEquals(1, page.items.size)
        assertTrue(page.hasNext)
    }

    @Test
    fun `repository clamps the requested page before sending it`() = runBlocking {
        var variables = ""
        val repository = AniListBrowseRepository { body ->
            variables = body["variables"]!!
            repositoryPayload(listOf(media()), hasNext = false)
        }

        repository.load(AniListBrowseFilters(), 999)

        assertEquals(
            AniListBrowseFilters.MAX_PAGE,
            Json.parseToJsonElement(variables).jsonObject["page"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `repository turns a malformed payload into an error`() = runBlocking {
        val repository = AniListBrowseRepository { "<html>not json</html>" }

        val error = runCatching { repository.load(AniListBrowseFilters(), 1) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test(expected = IOException::class)
    fun `network failures propagate to the retry state`(): Unit = runBlocking {
        AniListBrowseRepository { throw IOException("Offline") }
            .load(AniListBrowseFilters(), 1)
        Unit
    }

    private fun kotlinx.serialization.json.JsonObject.page(): Int =
        this["page"]!!.jsonPrimitive.int

    private fun kotlinx.serialization.json.JsonObject.strings(key: String): List<String> =
        this[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
}
