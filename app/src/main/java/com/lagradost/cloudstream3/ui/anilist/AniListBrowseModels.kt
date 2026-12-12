package com.lagradost.cloudstream3.ui.anilist

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.LocalDate

/**
 * AniList browse filters, kept free of Android types so the query mapping and preset rules are
 * JVM-tested. The reference fork's Browse tab is the model: three-state genre/tag filters plus
 * season, year, format and sort over `Page.media(type: ANIME)`.
 */
internal enum class AniListSort(val api: String) {
    TRENDING("TRENDING_DESC"),
    POPULAR("POPULARITY_DESC"),
    SCORE("SCORE_DESC"),
    FAVOURITES("FAVOURITES_DESC"),
    TITLE("TITLE_ROMAJI"),
    NEWEST("START_DATE_DESC"),
}

internal enum class AniListSeason(val api: String) {
    WINTER("WINTER"),
    SPRING("SPRING"),
    SUMMER("SUMMER"),
    FALL("FALL");

    companion object {
        fun of(date: LocalDate): AniListSeason = when (date.monthValue) {
            in 1..3 -> WINTER
            in 4..6 -> SPRING
            in 7..9 -> SUMMER
            else -> FALL
        }
    }
}

internal enum class AniListFormat(val api: String) {
    TV("TV"),
    MOVIE("MOVIE"),
    TV_SHORT("TV_SHORT"),
    SPECIAL("SPECIAL"),
    OVA("OVA"),
    ONA("ONA"),
}

/** A filter cycles off -> include -> exclude -> off, like the reference's 3-state checkboxes. */
internal enum class AniListFilterState {
    OFF,
    INCLUDE,
    EXCLUDE;

    fun next(): AniListFilterState = when (this) {
        OFF -> INCLUDE
        INCLUDE -> EXCLUDE
        EXCLUDE -> OFF
    }
}

internal data class AniListFilterSelection(
    val included: Set<String> = emptySet(),
    val excluded: Set<String> = emptySet(),
) {
    val count: Int get() = included.size + excluded.size

    fun stateOf(name: String): AniListFilterState = when (name) {
        in included -> AniListFilterState.INCLUDE
        in excluded -> AniListFilterState.EXCLUDE
        else -> AniListFilterState.OFF
    }

    fun toggle(name: String): AniListFilterSelection {
        val next = stateOf(name).next()
        val cleared = copy(
            included = included - name,
            excluded = excluded - name,
        )
        return when (next) {
            AniListFilterState.OFF -> cleared
            AniListFilterState.INCLUDE -> cleared.copy(included = cleared.included + name)
            AniListFilterState.EXCLUDE -> cleared.copy(excluded = cleared.excluded + name)
        }
    }
}

internal data class AniListBrowseFilters(
    val query: String = "",
    val sort: AniListSort = AniListSort.TRENDING,
    val season: AniListSeason? = null,
    val year: Int? = null,
    val format: AniListFormat? = null,
    val genres: AniListFilterSelection = AniListFilterSelection(),
    val tags: AniListFilterSelection = AniListFilterSelection(),
) {
    val isDefault: Boolean get() = this == DEFAULT

    /**
     * `isAdult` is always false: the browse surface is a catalogue, not an adult switch, and
     * AniList treats an explicit false as "exclude adult entries".
     */
    fun buildVariables(page: Int, perPage: Int = PER_PAGE): JsonObject = buildJsonObject {
        put("page", page.coerceIn(1, MAX_PAGE))
        put("perPage", perPage.coerceIn(1, MAX_PER_PAGE))
        val term = query.trim()
        if (term.isNotEmpty()) put("search", term)
        putFilter("genre_in", genres.included)
        putFilter("genre_not_in", genres.excluded)
        putFilter("tag_in", tags.included)
        putFilter("tag_not_in", tags.excluded)
        year?.takeIf { it in MIN_YEAR..MAX_YEAR }?.let { put("seasonYear", it) }
        season?.let { put("season", it.api) }
        format?.let { put("format", it.api) }
        putJsonArray("sort") { add(sort.api) }
        put("isAdult", false)
    }

    companion object {
        const val MAX_PAGE = 50
        const val PER_PAGE = 24
        const val MAX_PER_PAGE = 50
        const val MIN_YEAR = 1940
        const val MAX_YEAR = 2100

        val DEFAULT = AniListBrowseFilters()
    }
}

private fun JsonObjectBuilder.putFilter(key: String, names: Set<String>) {
    val clean = names.filter { it.isNotBlank() }.sorted()
    if (clean.isNotEmpty()) putJsonArray(key) { clean.forEach { add(it) } }
}

/**
 * Built-in filter sets. The reference saves user-defined defaults; built-in presets ship the same
 * idea without a preferences surface, and season/year are derived from a date so they are testable.
 */
internal enum class AniListPreset {
    TRENDING,
    THIS_SEASON,
    TOP_RATED,
    MOVIES;

    fun apply(filters: AniListBrowseFilters, today: LocalDate): AniListBrowseFilters =
        when (this) {
            TRENDING -> filters.copy(
                sort = AniListSort.TRENDING,
                season = null,
                year = null,
                format = null,
            )

            THIS_SEASON -> filters.copy(
                sort = AniListSort.POPULAR,
                season = AniListSeason.of(today),
                year = today.year,
                format = AniListFormat.TV,
            )

            TOP_RATED -> filters.copy(
                sort = AniListSort.SCORE,
                season = null,
                year = null,
                format = null,
            )

            MOVIES -> filters.copy(
                sort = AniListSort.POPULAR,
                season = null,
                year = null,
                format = AniListFormat.MOVIE,
            )
        }
}

/** AniList's official genre list. */
internal object AniListGenres {
    val ALL = listOf(
        "Action", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy", "Horror", "Mahou Shoujo",
        "Mecha", "Music", "Mystery", "Psychological", "Romance", "Sci-Fi", "Slice of Life",
        "Sports", "Supernatural", "Thriller",
    )
}

/**
 * A curated slice of AniList's tag taxonomy: enough for the common 3-state filter use without
 * shipping the reference's ~430-entry list and a four-hundred-chip wall.
 */
internal object AniListTags {
    val ALL = listOf(
        "Isekai", "Time Travel", "Reincarnation", "School", "Coming of Age", "Found Family",
        "Female Protagonist", "Male Protagonist", "Ensemble Cast", "Anti-Hero", "Villainess",
        "Historical", "Military", "Martial Arts", "Super Power", "Demons", "Gods", "Magic",
        "Love Triangle", "Time Skip", "Tragedy", "Survival", "Revenge", "Post-Apocalyptic",
    )
}
