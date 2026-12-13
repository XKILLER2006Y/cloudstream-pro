package com.lagradost.cloudstream3.ui.search

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.GenreCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * TMDB Discover client used as a fallback and multi-genre enrichment source
 * when installed extensions lack matching genre rows or return sparse results.
 */
object GenreDiscoverApi {
    const val DISCOVER_PROVIDER_NAME = "Discover (TMDB)"
    private const val TMDB_BASE_URL = "https://api.themoviedb.org/3"
    private val TMDB_API_KEY = BuildConfig.TMDB_API_KEY

    fun isConfigured(): Boolean = TMDB_API_KEY.isNotBlank()

    data class DiscoverQuery(
        val endpointPath: String,
        val isTv: Boolean,
        val isAnime: Boolean,
        val responseType: TvType,
        val params: Map<String, String>,
    )

    data class DiscoverPage(
        val items: List<SearchResponse>,
        val hasNext: Boolean,
    )

    @Serializable
    private data class TmdbDiscoverResponse(
        @JsonProperty("results") @SerialName("results") val results: List<TmdbDiscoverItem>? = null,
        @JsonProperty("total_pages") @SerialName("total_pages") val totalPages: Int? = null,
    )

    @Serializable
    private data class TmdbDiscoverItem(
        @JsonProperty("id") @SerialName("id") val id: Int? = null,
        @JsonProperty("title") @SerialName("title") val title: String? = null,
        @JsonProperty("original_title") @SerialName("original_title") val originalTitle: String? = null,
        @JsonProperty("name") @SerialName("name") val name: String? = null,
        @JsonProperty("original_name") @SerialName("original_name") val originalName: String? = null,
        @JsonProperty("poster_path") @SerialName("poster_path") val posterPath: String? = null,
        @JsonProperty("vote_average") @SerialName("vote_average") val voteAverage: Double? = null,
        @JsonProperty("release_date") @SerialName("release_date") val releaseDate: String? = null,
        @JsonProperty("first_air_date") @SerialName("first_air_date") val firstAirDate: String? = null,
    ) {
        @get:JsonIgnore
        val displayTitle: String
            get() = title ?: originalTitle ?: name ?: originalName ?: ""

        @get:JsonIgnore
        val releaseYear: Int?
            get() = (releaseDate ?: firstAirDate)?.take(4)?.toIntOrNull()
    }

    private val discoverApi = object : MainAPI() {
        override var name = DISCOVER_PROVIDER_NAME
        override var mainUrl = "https://www.themoviedb.org"
    }

    internal fun buildDiscoverQueries(
        genres: List<GenreCatalog.Genre>,
        selectedTypes: Set<TvType>,
        allowNsfw: Boolean,
        page: Int,
    ): List<DiscoverQuery> {
        if (genres.isEmpty() || page < 1) return emptyList()

        val wantsAnime = genres.any { it.id == "anime" } ||
            (selectedTypes.isNotEmpty() && selectedTypes.all {
                it == TvType.Anime || it == TvType.AnimeMovie || it == TvType.OVA
            })

        val allowMovies = selectedTypes.isEmpty() || selectedTypes.any {
            it == TvType.Movie || it == TvType.AnimeMovie || it == TvType.Documentary || it == TvType.AsianDrama
        }
        val allowTv = selectedTypes.isEmpty() || selectedTypes.any {
            it == TvType.TvSeries || it == TvType.Anime || it == TvType.OVA ||
                it == TvType.Cartoon || it == TvType.AsianDrama || it == TvType.Documentary
        }

        val keywordIds = genres.mapNotNull { it.tmdbKeywordId }.distinct()
        val origLang = genres.firstNotNullOfOrNull { it.tmdbOriginalLanguage }
        val movieGenreIds = genres.mapNotNull { it.tmdbMovieGenreId }.distinct()
        val tvGenreIds = genres.mapNotNull { it.tmdbTvGenreId }.distinct()

        val allGenresSupportedOnMovie = genres.all { it.tmdbMovieGenreId != null || it.tmdbKeywordId != null }
        val allGenresSupportedOnTv = genres.all { it.tmdbTvGenreId != null || it.tmdbKeywordId != null }

        val queries = ArrayList<DiscoverQuery>(2)

        val movieResponseType = when {
            wantsAnime && (selectedTypes.isEmpty() || TvType.AnimeMovie in selectedTypes) -> TvType.AnimeMovie
            TvType.Movie in selectedTypes -> TvType.Movie
            TvType.Documentary in selectedTypes -> TvType.Documentary
            else -> TvType.Movie
        }
        val tvResponseType = when {
            wantsAnime && (selectedTypes.isEmpty() || TvType.Anime in selectedTypes) -> TvType.Anime
            TvType.TvSeries in selectedTypes -> TvType.TvSeries
            TvType.Cartoon in selectedTypes -> TvType.Cartoon
            TvType.AsianDrama in selectedTypes -> TvType.AsianDrama
            TvType.Documentary in selectedTypes -> TvType.Documentary
            else -> TvType.TvSeries
        }

        if (allowMovies &&
            (allGenresSupportedOnMovie || !allGenresSupportedOnTv) &&
            (movieGenreIds.isNotEmpty() || keywordIds.isNotEmpty())
        ) {
            val params = buildMap {
                put("sort_by", "popularity.desc")
                put("include_adult", allowNsfw.toString())
                put("page", page.toString())
                put("language", "en-US")
                if (movieGenreIds.isNotEmpty()) put("with_genres", movieGenreIds.joinToString(","))
                if (keywordIds.isNotEmpty()) put("with_keywords", keywordIds.joinToString(","))
                if (origLang != null) put("with_original_language", origLang)
            }
            queries.add(
                DiscoverQuery(
                    endpointPath = "/discover/movie",
                    isTv = false,
                    isAnime = wantsAnime,
                    responseType = movieResponseType,
                    params = params,
                )
            )
        }

        if (allowTv &&
            allGenresSupportedOnTv &&
            (tvGenreIds.isNotEmpty() || keywordIds.isNotEmpty())
        ) {
            val params = buildMap {
                put("sort_by", "popularity.desc")
                put("include_adult", allowNsfw.toString())
                put("page", page.toString())
                put("language", "en-US")
                if (tvGenreIds.isNotEmpty()) put("with_genres", tvGenreIds.joinToString(","))
                if (keywordIds.isNotEmpty()) put("with_keywords", keywordIds.joinToString(","))
                if (origLang != null) put("with_original_language", origLang)
            }
            queries.add(
                DiscoverQuery(
                    endpointPath = "/discover/tv",
                    isTv = true,
                    isAnime = wantsAnime,
                    responseType = tvResponseType,
                    params = params,
                )
            )
        }

        return queries
    }

    suspend fun discover(
        genres: List<GenreCatalog.Genre>,
        selectedTypes: Set<TvType>,
        allowNsfw: Boolean,
        page: Int = 1,
    ): DiscoverPage {
        if (!isConfigured()) return DiscoverPage(emptyList(), false)
        val queries = buildDiscoverQueries(genres, selectedTypes, allowNsfw, page)
        if (queries.isEmpty()) return DiscoverPage(emptyList(), false)

        val fetchedLists = coroutineScope {
            queries.map { query ->
                async {
                    try {
                        val response = app.get(
                            url = "$TMDB_BASE_URL${query.endpointPath}",
                            params = query.params + ("api_key" to TMDB_API_KEY),
                            cacheTime = 60,
                        )
                        val parsed = response.parsed<TmdbDiscoverResponse>()
                        val mapped = parsed.results.orEmpty().mapNotNull { item ->
                            item.toSearchResponse(isTv = query.isTv, responseType = query.responseType)
                        }
                        mapped to (parsed.totalPages ?: 1)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        logError(e)
                        emptyList<SearchResponse>() to 1
                    }
                }
            }.awaitAll()
        }

        val maxTotalPages = fetchedLists.maxOfOrNull { it.second } ?: 1
        val itemLists = fetchedLists.map { it.first }.filter { it.isNotEmpty() }
        val interleaved = ArrayList<SearchResponse>()
        var idx = 0
        while (true) {
            var added = 0
            for (list in itemLists) {
                if (idx < list.size) {
                    interleaved.add(list[idx])
                    added++
                }
            }
            if (added == 0) break
            idx++
        }

        val deduped = SearchRelevanceHelper.deduplicateItems(interleaved)
        return DiscoverPage(
            items = deduped,
            hasNext = deduped.isNotEmpty() && maxTotalPages > page,
        )
    }

    private fun TmdbDiscoverItem.toSearchResponse(isTv: Boolean, responseType: TvType): SearchResponse? {
        val itemId = id ?: return null
        val titleText = displayTitle.trim()
        if (titleText.isBlank()) return null

        val poster = posterPath?.takeIf { it.isNotBlank() }?.let { path ->
            if (path.startsWith("/")) "https://image.tmdb.org/t/p/w500$path" else path
        }
        val itemScore = Score.from10(voteAverage)
        val itemYear = releaseYear

        return when {
            responseType == TvType.Anime || responseType == TvType.AnimeMovie || responseType == TvType.OVA ->
                discoverApi.newAnimeSearchResponse(
                    name = titleText,
                    url = "https://www.themoviedb.org/${if (isTv) "tv" else "movie"}/$itemId",
                    type = responseType,
                    fix = false,
                ) {
                    this.id = itemId
                    this.posterUrl = poster
                    this.score = itemScore
                    this.year = itemYear
                }
            isTv -> discoverApi.newTvSeriesSearchResponse(
                name = titleText,
                url = "https://www.themoviedb.org/tv/$itemId",
                type = responseType,
                fix = false,
            ) {
                this.id = itemId
                this.posterUrl = poster
                this.score = itemScore
                this.year = itemYear
            }
            else -> discoverApi.newMovieSearchResponse(
                name = titleText,
                url = "https://www.themoviedb.org/movie/$itemId",
                type = responseType,
                fix = false,
            ) {
                this.id = itemId
                this.posterUrl = poster
                this.score = itemScore
                this.year = itemYear
            }
        }
    }
}
