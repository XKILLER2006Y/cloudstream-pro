package com.lagradost.cloudstream3.plugins.fixture

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * Set by the instrumentation test before the extension is loaded. A system
 * property is process-global, so it crosses the plugin classloader boundary
 * without the fixture needing a host API that only exists for tests.
 */
const val FIXTURE_BASE_URL_PROPERTY = "cloudstream.fixture.baseUrl"

/**
 * Talks to the loopback server the instrumentation test starts.
 *
 * The wire format is plain text on purpose - this is a fixture, not a scraper.
 * `/search?q=<q>`, `/watch/<q>` and `/stream/<q>` each echo `<q>`, so a round
 * trip that silently lost the query shows up as a wrong name instead of passing.
 */
class FixtureProvider : MainAPI() {
    override var name = "FixtureProvider"

    override var mainUrl = System.getProperty(FIXTURE_BASE_URL_PROPERTY) ?: "http://127.0.0.1:1"

    override suspend fun search(query: String): List<SearchResponse> {
        val echo = fetch("/search", params = mapOf("q" to query))
        return listOf(newMovieSearchResponse(echo, "/watch/$echo"))
    }

    override suspend fun load(url: String): LoadResponse? {
        // fixUrl() already made this absolute before it reached us.
        val echo = fetch(url.removePrefix(mainUrl))
        return newMovieLoadResponse(echo, url, TvType.Movie, dataUrl = "/stream/$echo")
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val echo = fetch(data)
        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = "$mainUrl/stream/$echo",
                type = ExtractorLinkType.VIDEO,
            )
        )
        return true
    }

    private suspend fun fetch(path: String, params: Map<String, String> = emptyMap()): String =
        app.get(mainUrl + path, params = params).text.trim()
}
