package com.lagradost.cloudstream3.ui.anilist

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newAnimeSearchResponse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

internal object AniListCatalog {
    const val API_URL = "https://graphql.anilist.co/"
    const val PROVIDER_NAME = "Discover (AniList)"
    const val ANIME_URL = "https://anilist.co/anime"

    /** AniList cards route to installed providers, mirroring the TMDB catalogue contract. */
    val cards = object : MainAPI() {
        override var name = PROVIDER_NAME
    }
}

internal val AniListJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * One page of anime. Every filter argument is optional; the repository omits what the user has not
 * selected, and `isAdult` is always sent as false.
 */
internal val AniListBrowseQuery = """
    query AniListBrowse(
        ${'$'}page: Int,
        ${'$'}perPage: Int,
        ${'$'}search: String,
        ${'$'}genres: [String],
        ${'$'}tags: [String],
        ${'$'}genreNotIn: [String],
        ${'$'}tagNotIn: [String],
        ${'$'}seasonYear: Int,
        ${'$'}season: MediaSeason,
        ${'$'}format: MediaFormat,
        ${'$'}sort: [MediaSort],
        ${'$'}isAdult: Boolean
    ) {
        Page(page: ${'$'}page, perPage: ${'$'}perPage) {
            pageInfo {
                hasNextPage
            }
            media(
                type: ANIME,
                search: ${'$'}search,
                genre_in: ${'$'}genres,
                tag_in: ${'$'}tags,
                genre_not_in: ${'$'}genreNotIn,
                tag_not_in: ${'$'}tagNotIn,
                seasonYear: ${'$'}seasonYear,
                season: ${'$'}season,
                format: ${'$'}format,
                sort: ${'$'}sort,
                isAdult: ${'$'}isAdult
            ) {
                id
                title {
                    romaji
                    english
                    native
                }
                coverImage {
                    large
                    medium
                }
                format
                seasonYear
                averageScore
                isAdult
            }
        }
    }
""".trimIndent()

@Serializable
internal data class AniListBrowsePayload(
    @SerialName("data") val data: AniListBrowseData? = null,
    @SerialName("errors") val errors: List<AniListError>? = null,
)

@Serializable
internal data class AniListError(
    @SerialName("message") val message: String? = null,
)

@Serializable
internal data class AniListBrowseData(
    @JsonProperty("Page") @SerialName("Page") val page: AniListPage? = null,
)

@Serializable
internal data class AniListPage(
    @SerialName("pageInfo") val pageInfo: AniListPageInfo? = null,
    @SerialName("media") val media: List<AniListMedia>? = null,
)

@Serializable
internal data class AniListPageInfo(
    @SerialName("hasNextPage") val hasNextPage: Boolean? = null,
)

@Serializable
internal data class AniListMedia(
    @SerialName("id") val id: Int? = null,
    @SerialName("title") val title: AniListTitle? = null,
    @SerialName("coverImage") val coverImage: AniListCover? = null,
    @SerialName("format") val format: String? = null,
    @SerialName("seasonYear") val seasonYear: Int? = null,
    @SerialName("averageScore") val averageScore: Int? = null,
    @SerialName("isAdult") val isAdult: Boolean? = null,
)

@Serializable
internal data class AniListTitle(
    @SerialName("romaji") val romaji: String? = null,
    @SerialName("english") val english: String? = null,
    @SerialName("native") val native: String? = null,
)

@Serializable
internal data class AniListCover(
    @SerialName("large") val large: String? = null,
    @SerialName("medium") val medium: String? = null,
)

internal data class AniListParsedPage(
    val items: List<SearchResponse>,
    val hasNext: Boolean,
)

/**
 * Defensive TMDB-style mapping for AniList: malformed JSON, GraphQL errors, adult entries and rows
 * without an id or title all collapse to a dropped row rather than a crash. A page where every row
 * was dropped still parses, and [hasNext] is false so the caller cannot page forever on nothing.
 */
internal object AniListBrowseParser {
    fun parse(raw: String): AniListParsedPage? {
        val payload = try {
            AniListJson.decodeFromString<AniListBrowsePayload>(raw)
        } catch (_: Throwable) {
            return null
        }
        if (!payload.errors.isNullOrEmpty()) return null
        val page = payload.data?.page ?: return null
        val items = page.media.orEmpty()
            .mapNotNull { it.toCard() }
            .distinctBy { it.id ?: it.url }

        return AniListParsedPage(
            items = items,
            hasNext = page.pageInfo?.hasNextPage == true && items.isNotEmpty(),
        )
    }

    private fun AniListMedia.toCard(): AnimeSearchResponse? {
        val mediaId = id?.takeIf { it > 0 } ?: return null
        if (isAdult == true) return null
        val name = listOf(title?.english, title?.romaji, title?.native)
            .firstOrNull { !it.isNullOrBlank() }
            ?.trim()
            ?: return null
        val poster = listOf(coverImage?.large, coverImage?.medium)
            .firstOrNull { !it.isNullOrBlank() }
        val animeType = if (format == AniListFormat.MOVIE.api) TvType.AnimeMovie else TvType.Anime

        return AniListCatalog.cards.newAnimeSearchResponse(
            name = name,
            url = "${AniListCatalog.ANIME_URL}/$mediaId",
            type = animeType,
            fix = false,
        ) {
            this.id = mediaId
            posterUrl = poster
            score = Score.from100(averageScore)
            year = seasonYear
        }
    }
}
