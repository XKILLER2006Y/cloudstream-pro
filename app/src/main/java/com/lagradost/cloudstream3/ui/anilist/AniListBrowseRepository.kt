package com.lagradost.cloudstream3.ui.anilist

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class AniListBrowsePage(
    val items: List<SearchResponse>,
    val hasNext: Boolean,
)

/**
 * Fetches one page of AniList anime and maps it to provider-search cards.
 *
 * The transport is injected so the request shape and the failure contract are JVM-tested. The real
 * transport is bounded at 10 seconds: the reference fork's browse hung on unbounded GraphQL calls,
 * and a browse surface must fail into its retry state instead of spinning forever.
 */
internal class AniListBrowseRepository(
    private val transport: suspend (body: Map<String, String>) -> String = { body ->
        anilistTransport(body)
    },
) {
    suspend fun load(filters: AniListBrowseFilters, page: Int): AniListBrowsePage =
        withContext(Dispatchers.IO) {
            val safePage = page.coerceIn(1, AniListBrowseFilters.MAX_PAGE)
            val body = mapOf(
                "query" to AniListBrowseQuery,
                "variables" to filters.buildVariables(safePage).toString(),
            )
            val raw = transport(body)
            val parsed = AniListBrowseParser.parse(raw)
                ?: error("AniList returned no usable page")

            AniListBrowsePage(
                items = parsed.items,
                hasNext = parsed.hasNext,
            )
        }
}

private suspend fun anilistTransport(body: Map<String, String>): String {
    val response = app.post(
        AniListCatalog.API_URL,
        data = body,
        timeout = 10_000L,
    )
    check(response.isSuccessful) { "AniList request failed (${response.code})" }
    return response.text
}
