package com.lagradost.cloudstream3.ui.search

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * API for fetching search suggestions from external sources.
 * Uses TheMovieDB API to provide movie/show/anime related suggestions.
 */
object SearchSuggestionApi {
    private const val TMDB_API_URL = "https://api.themoviedb.org/3/search/multi"
    private val TMDB_API_KEY = com.lagradost.cloudstream3.BuildConfig.TMDB_API_KEY

    @Serializable
    data class TmdbSearchResult(
        @JsonProperty("results") @SerialName("results") val results: List<TmdbSearchItem>?,
    )

    @Serializable
    data class TmdbSearchItem(
        @JsonProperty("media_type") @SerialName("media_type") val mediaType: String?,
        @JsonProperty("title") @SerialName("title") val title: String?,
        @JsonProperty("name") @SerialName("name") val name: String?,
        @JsonProperty("original_title") @SerialName("original_title") val originalTitle: String?,
        @JsonProperty("original_name") @SerialName("original_name") val originalName: String?,
    )

    internal fun isConfigured(apiKey: String = TMDB_API_KEY): Boolean = apiKey.isNotBlank()

    internal fun parseSuggestions(body: String): List<String> {
        val parsed = parseJson<TmdbSearchResult>(body)
        return parsed.results
            ?.filter { it.mediaType == "movie" || it.mediaType == "tv" }
            ?.mapNotNull { it.title ?: it.name }
            ?.distinct()
            ?.take(10)
            ?: emptyList()
    }

    /**
     * Injectable suggestion fetch used by tests to prove that a blank TMDB key makes zero
     * transport calls while configured keys still parse and filter results.
     */
    internal suspend fun getSuggestions(
        query: String,
        apiKey: String,
        request: suspend (params: Map<String, String>) -> String,
    ): List<String> {
        if (!isConfigured(apiKey) || query.isBlank() || query.length < 2) return emptyList()

        return try {
            val body = request(
                mapOf(
                    "api_key" to apiKey,
                    "query" to query,
                    "language" to "en-US",
                )
            )
            parseSuggestions(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(e)
            emptyList()
        }
    }

    /**
     * Fetches search suggestions from TheMovieDB multi search API.
     * Returns suggestions for movies, TV series, and anime.
     *
     * @param query The search query to get suggestions for
     * @return List of suggestion strings, empty list on failure
     */
    suspend fun getSuggestions(query: String): List<String> {
        if (!isConfigured() || query.isBlank() || query.length < 2) return emptyList()

        return getSuggestions(query, TMDB_API_KEY) { params ->
            app.get(
                TMDB_API_URL,
                params = params,
                cacheTime = 60 * 24, // Cache for 1 day (cacheUnit default is Minutes)
            ).text
        }
    }
}
