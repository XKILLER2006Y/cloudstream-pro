package com.lagradost.cloudstream3.ui.discover

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.SearchResponse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

@Serializable
private data class TmdbDiscoverPayload(
    @JsonProperty("page") @SerialName("page") val page: Int? = null,
    @JsonProperty("total_pages") @SerialName("total_pages") val totalPages: Int? = null,
    @JsonProperty("results") @SerialName("results") val results: List<TmdbTitle>? = null,
)

internal data class DiscoverPage(
    val items: List<SearchResponse>,
    val hasNext: Boolean,
)

/**
 * Fetches one page of a TMDB discover query and maps it to provider-search cards. `/discover`
 * responses omit `media_type`, so the catalogue decides whether a result is a movie or a series.
 */
internal class DiscoverRepository(
    private val transport: suspend (path: String, params: Map<String, String>) -> String =
        { path, params -> TmdbCatalog.request(path, params) },
) {
    suspend fun load(filters: DiscoverFilters, page: Int): DiscoverPage {
        val safePage = page.coerceIn(1, DiscoverFilters.MAX_PAGE)
        val raw = transport(filters.catalogue.path, filters.buildParams(safePage))
        val payload = TmdbJson.decodeFromString<TmdbDiscoverPayload>(raw)
        val catalogue = if (filters.catalogue.isTv) "tv" else "movie"
        val items = payload.results.orEmpty()
            .mapNotNull { it.toSearchResponse(catalogue) }
            .distinctBy { it.id ?: it.url }
        val totalPages = payload.totalPages?.coerceAtLeast(1) ?: 1

        return DiscoverPage(
            items = items,
            hasNext = safePage < totalPages && items.isNotEmpty(),
        )
    }
}
