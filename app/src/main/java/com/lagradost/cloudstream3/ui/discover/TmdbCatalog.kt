package com.lagradost.cloudstream3.ui.discover

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.ui.search.GenreDiscoverApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** TMDB transport and card mapping shared by discovery and actor filmography. */
internal object TmdbCatalog {
    const val API_URL = "https://api.themoviedb.org/3"
    const val IMAGE_URL = "https://image.tmdb.org/t/p/w500"

    private val apiKey get() = BuildConfig.TMDB_API_KEY

    fun isConfigured(): Boolean = apiKey.isNotBlank()

    /** TMDB cards route to installed providers through this provider name. */
    val cards = object : MainAPI() {
        override var name = GenreDiscoverApi.DISCOVER_PROVIDER_NAME
    }

    suspend fun request(path: String, params: Map<String, String>): String {
        val key = apiKey
        check(key.isNotBlank()) { "TMDB API key is not configured" }
        val response = app.get(
            url = API_URL + path,
            params = params + ("api_key" to key),
            cacheTime = 60,
        )
        check(response.isSuccessful) { "TMDB request failed (${response.code})" }
        return response.text
    }
}

internal val TmdbJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

@Serializable
internal data class TmdbTitle(
    @JsonProperty("id") @SerialName("id") val id: Int? = null,
    @JsonProperty("title") @SerialName("title") val title: String? = null,
    @JsonProperty("original_title") @SerialName("original_title") val originalTitle: String? = null,
    @JsonProperty("name") @SerialName("name") val name: String? = null,
    @JsonProperty("original_name") @SerialName("original_name") val originalName: String? = null,
    @JsonProperty("poster_path") @SerialName("poster_path") val posterPath: String? = null,
    @JsonProperty("vote_average") @SerialName("vote_average") val voteAverage: Double? = null,
    @JsonProperty("vote_count") @SerialName("vote_count") val voteCount: Int? = null,
    @JsonProperty("release_date") @SerialName("release_date") val releaseDate: String? = null,
    @JsonProperty("first_air_date") @SerialName("first_air_date") val firstAirDate: String? = null,
    @JsonProperty("media_type") @SerialName("media_type") val mediaType: String? = null,
    @JsonProperty("popularity") @SerialName("popularity") val popularity: Double? = null,
    @JsonProperty("adult") @SerialName("adult") val adult: Boolean? = null,
    @JsonProperty("genre_ids") @SerialName("genre_ids") val genreIds: List<Int>? = null,
    @JsonProperty("original_language") @SerialName("original_language") val originalLanguage: String? = null,
) {
    @get:JsonIgnore
    val displayTitle: String
        get() = listOf(title, name, originalTitle, originalName)
            .firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    @get:JsonIgnore
    val year: Int?
        get() = (releaseDate?.takeIf { it.isNotBlank() } ?: firstAirDate)
            ?.take(4)?.toIntOrNull()

    @get:JsonIgnore
    val usable: Boolean
        get() = adult != true && (id ?: 0) > 0 && displayTitle.isNotBlank()

    /**
     * A title is TV when TMDB says so, or when the caller asks for the TV catalogue. Discover
     * passes it explicitly because `/discover` responses omit media_type.
     */
    fun isTv(catalogue: String? = null): Boolean = (catalogue ?: mediaType) == "tv"

    fun toSearchResponse(catalogue: String? = null): SearchResponse? {
        if (!usable) return null
        val itemId = id ?: return null
        val isSeries = isTv(catalogue)
        val poster = posterPath?.takeIf { it.isNotBlank() }?.let { path ->
            if (path.startsWith("/")) TmdbCatalog.IMAGE_URL + path else path
        }
        val rating = voteAverage
            ?.takeIf { it.isFinite() && it > 0 && it <= 10 }
            ?.takeIf { voteCount == null || voteCount > 0 }
            ?.let { Score.from10(it) }
        val itemYear = year
        // TMDB uses the same numeric id for a movie and an unrelated series. Signing the TV id
        // keeps grid adapters from treating them as the same card.
        val cardId = if (isSeries) -itemId else itemId

        return if (isSeries) {
            TmdbCatalog.cards.newTvSeriesSearchResponse(
                name = displayTitle,
                url = "https://www.themoviedb.org/tv/$itemId",
                type = TvType.TvSeries,
                fix = false,
            ) {
                this.id = cardId
                posterUrl = poster
                score = rating
                year = itemYear
            }
        } else {
            TmdbCatalog.cards.newMovieSearchResponse(
                name = displayTitle,
                url = "https://www.themoviedb.org/movie/$itemId",
                type = TvType.Movie,
                fix = false,
            ) {
                this.id = cardId
                posterUrl = poster
                score = rating
                year = itemYear
            }
        }
    }
}
