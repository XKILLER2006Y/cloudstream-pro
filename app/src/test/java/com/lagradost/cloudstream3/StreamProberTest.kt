package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.StreamProbeResult
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.ProviderHealthHelper.HealthStatus
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamProberTest {

    @Before
    fun setUp() {
        GhostScanner.testClient = null
        GhostScanner.clearProbeCache()
        ProviderHealthHelper.clear()
    }

    @After
    fun tearDown() {
        GhostScanner.testClient = null
        GhostScanner.clearProbeCache()
        ProviderHealthHelper.clear()
    }

    private fun createDummyLink(
        source: String,
        name: String,
        url: String,
        quality: Int
    ): ExtractorLink = runBlocking {
        newExtractorLink(
            source = source,
            name = name,
            url = url,
            type = ExtractorLinkType.VIDEO
        ) {
            this.quality = quality
        }
    }

    // =========================================================================
    // 1. Composite Quality Score & Resolution Weight Tests
    // =========================================================================

    @Test
    fun score_calculation_rewards_high_resolution_and_low_latency() {
        // Formula: Score = Resolution Weight * 1000 - RTT (ms) - (HTTP Failure Penalty)
        // 4K (2160p): weight 8 -> 8000 - 100 = 7900
        val score4k = GhostScanner.calculateScore(Qualities.P2160.value, 100L, isDead = false, httpCode = 200)
        // 1080p: weight 6 -> 6000 - 100 = 5900
        val score1080Fast = GhostScanner.calculateScore(Qualities.P1080.value, 100L, isDead = false, httpCode = 200)
        // 1080p slow: 6000 - 700 = 5300
        val score1080Slow = GhostScanner.calculateScore(Qualities.P1080.value, 700L, isDead = false, httpCode = 200)
        // 720p: weight 5 -> 5000 - 80 = 4920
        val score720 = GhostScanner.calculateScore(Qualities.P720.value, 80L, isDead = false, httpCode = 200)

        assertEquals(7900, score4k)
        assertEquals(5900, score1080Fast)
        assertEquals(5300, score1080Slow)
        assertEquals(4920, score720)

        assertTrue("4K must outrank 1080p at same latency", score4k > score1080Fast)
        assertTrue("Fast 1080p must outrank slow 1080p", score1080Fast > score1080Slow)
        assertTrue("1080p must outrank 720p within standard latency delta", score1080Fast > score720)
    }

    // =========================================================================
    // 2. Dead Link Purge & Failure Penalty Tests
    // =========================================================================

    @Test
    fun dead_link_failure_penalty_shoves_link_to_bottom() {
        val scoreHealthy720 = GhostScanner.calculateScore(Qualities.P720.value, 150L, isDead = false, httpCode = 200)
        // Dead 4K (HTTP 404): 8000 - 1200 - 100000 = -93200
        val scoreDead4k = GhostScanner.calculateScore(Qualities.P2160.value, 1200L, isDead = true, httpCode = 404)

        assertTrue("Dead 4K score must be deeply negative", scoreDead4k < -90_000)
        assertTrue("Healthy 720p must vastly outrank dead 4K", scoreHealthy720 > scoreDead4k)
    }

    @Test
    fun purge_criteria_detects_terminal_failure_codes() {
        val deadCodes = listOf(401, 403, 404, 410, 415, 500, 502, 504)
        for (code in deadCodes) {
            val isDead = code in GhostScanner.DEAD_HTTP_CODES
            val score = GhostScanner.calculateScore(Qualities.P1080.value, 500L, isDead = isDead, httpCode = code)
            assertTrue("HTTP $code must trigger dead status", isDead)
            assertTrue("HTTP $code score must be penalized below 0", score < 0)
        }
        // HTTP 403, 401, 415 must be marked dead
        assertTrue("HTTP 403 must be marked dead", 403 in GhostScanner.DEAD_HTTP_CODES)
        assertTrue("HTTP 401 must be marked dead", 401 in GhostScanner.DEAD_HTTP_CODES)
        assertTrue("HTTP 415 must be marked dead", 415 in GhostScanner.DEAD_HTTP_CODES)
    }

    @Test
    fun timeout_exceeding_hard_cap_penalizes_score() {
        val rtt = 3200L // Exceeds HARD_TIMEOUT_MS (3000ms)
        val score = GhostScanner.calculateScore(Qualities.P1080.value, rtt, isDead = false, httpCode = 200)
        val normalScore = GhostScanner.calculateScore(Qualities.P1080.value, 200L, isDead = false, httpCode = 200)

        assertTrue("High RTT must reduce probe score", score < normalScore)
    }

    // =========================================================================
    // 3. Mirror Ranking & Promotion Tests
    // =========================================================================

    @Test
    fun rank_extractor_links_promotes_fastest_cdn_mirror() {
        val linkA = createDummyLink("Vidplay", "Vidplay Mirror 1", "https://cdn.vidplay.site/stream/v1.mp4", Qualities.P1080.value)
        val linkB = createDummyLink("Filemoon", "Filemoon Fast CDN", "https://fast.filemoon.sx/stream/v2.mp4", Qualities.P1080.value)
        val linkC = createDummyLink("DeadHoster", "Dead 404 Mirror", "https://dead.hoster.com/stream/v3.mp4", Qualities.P1080.value)
        val linkD = createDummyLink("Streamtape", "Streamtape 720p", "https://cdn.streamtape.com/stream/v4.mp4", Qualities.P720.value)

        // Seed probe results into cache:
        // linkA: 1080p, 650ms healthy
        GhostScanner.putProbeResult(
            linkA.url,
            StreamProbeResult(linkA.url, rttMs = 650L, httpCode = 200, isDead = false, failurePenalty = 0, score = 6000 - 650)
        )
        // linkB: 1080p, 110ms healthy (Fastest mirror!)
        GhostScanner.putProbeResult(
            linkB.url,
            StreamProbeResult(linkB.url, rttMs = 110L, httpCode = 200, isDead = false, failurePenalty = 0, score = 6000 - 110)
        )
        // linkC: 1080p, HTTP 404 dead
        GhostScanner.putProbeResult(
            linkC.url,
            StreamProbeResult(linkC.url, rttMs = 1200L, httpCode = 404, isDead = true, failurePenalty = 100_000, score = 6000 - 1200 - 100_000)
        )
        // linkD: 720p, 90ms healthy
        GhostScanner.putProbeResult(
            linkD.url,
            StreamProbeResult(linkD.url, rttMs = 90L, httpCode = 200, isDead = false, failurePenalty = 0, score = 5000 - 90)
        )

        val unranked = listOf(linkA, linkC, linkB, linkD)
        val ranked = GhostScanner.rankExtractorLinks(unranked)

        // Expected order:
        // #1: linkB (Filemoon 1080p @ 110ms, score 5890)
        // #2: linkA (Vidplay 1080p @ 650ms, score 5350)
        // #3: linkD (Streamtape 720p @ 90ms, score 4910)
        // #4: linkC (Dead 404, score -95200)
        assertEquals("Rank #1 must be fastest 1080p mirror", linkB.url, ranked[0].url)
        assertEquals("Rank #2 must be second 1080p mirror", linkA.url, ranked[1].url)
        assertEquals("Rank #3 must be healthy 720p mirror", linkD.url, ranked[2].url)
        assertEquals("Rank #4 must be dead 404 mirror purged to bottom", linkC.url, ranked[3].url)
        assertTrue("Dead link must be detected by isDead helper", GhostScanner.isDead(linkC.url))
        assertFalse("Healthy link must not be detected as dead", GhostScanner.isDead(linkB.url))
    }

    // =========================================================================
    // 4. In-Memory Cache TTL & Zero-Allocation Hygiene
    // =========================================================================

    @Test
    fun in_memory_probe_cache_returns_instant_cached_result() {
        val url = "https://cdn.example.com/test.mp4"
        val probe = StreamProbeResult(url, rttMs = 120L, httpCode = 200, isDead = false, failurePenalty = 0, score = 5880)

        GhostScanner.putProbeResult(url, probe)
        val cached = GhostScanner.getProbeResult(url)
        assertNotNull(cached)
        assertEquals(120L, cached?.rttMs)
        assertEquals(5880, cached?.score)

        // Expired record (> 5 minutes) must be evicted on retrieval
        GhostScanner.putProbeResult(url, probe, timestampMs = System.currentTimeMillis() - 400_000L)
        val expired = GhostScanner.getProbeResult(url)
        assertNull("Expired probe must be evicted and return null", expired)
    }

    // =========================================================================
    // 5. Provider Health Telemetry Integration
    // =========================================================================

    @Test
    fun provider_health_helper_telemetry_records_success_and_failure() {
        val provider = "TestLiveProvider"
        // Initially UNKNOWN
        assertEquals(ProviderHealthHelper.HealthStatus.UNKNOWN, ProviderHealthHelper.getHealth(provider))

        // Record 5 successes -> ONLINE (100% success rate)
        repeat(5) {
            ProviderHealthHelper.recordResult(provider, true)
        }
        assertEquals(ProviderHealthHelper.HealthStatus.ONLINE, ProviderHealthHelper.getHealth(provider))
        assertTrue(ProviderHealthHelper.isHealthy(provider))
        assertEquals("🟢", ProviderHealthHelper.getHealthBadge(provider))

        // Record 15 failures -> 5/20 = 25% success rate -> DEGRADED
        repeat(15) {
            ProviderHealthHelper.recordResult(provider, false)
        }
        assertEquals(ProviderHealthHelper.HealthStatus.DEGRADED, ProviderHealthHelper.getHealth(provider))
        assertTrue(ProviderHealthHelper.isHealthy(provider))
        assertEquals("🟡", ProviderHealthHelper.getHealthBadge(provider))

        // Record 10 more failures -> drops well below 20% -> OFFLINE
        repeat(10) {
            ProviderHealthHelper.recordResult(provider, false)
        }
        assertEquals(ProviderHealthHelper.HealthStatus.OFFLINE, ProviderHealthHelper.getHealth(provider))
        assertFalse(ProviderHealthHelper.isHealthy(provider))
        assertEquals("🔴", ProviderHealthHelper.getHealthBadge(provider))
    }

    // =========================================================================
    // 6. Source and Provider Indication Enhancements
    // =========================================================================

    @Test
    fun format_extractor_link_indicates_source_quality_protocol_and_latency() = runBlocking {
        // Link 1: Unprobed M3U8 link with distinct source hoster
        val link1 = newExtractorLink(
            source = "Vidplay",
            name = "Hindi",
            url = "https://vidplay.online/hls/1080.m3u8",
            type = ExtractorLinkType.M3U8
        ) {
            this.referer = "https://vidplay.online"
            this.quality = Qualities.P1080.value
        }
        val formattedUnprobed = GhostScanner.formatExtractorLink(link1)
        assertEquals("Vidplay • Hindi 1080p · HLS · Checking…", formattedUnprobed)

        // Put active probe result: 85ms (FAST)
        GhostScanner.putProbeResult(
            link1.url,
            StreamProbeResult(link1.url, 85L, 200, false, 0, 5915)
        )
        val formattedProbed = GhostScanner.formatExtractorLink(link1)
        assertEquals("Vidplay • Hindi 1080p · HLS · 85ms", formattedProbed)

        // Link 2: Dead progressive MP4 link where source == name
        val link2 = newExtractorLink(
            source = "Streamtape",
            name = "Streamtape",
            url = "https://streamtape.com/v/dead404",
            type = ExtractorLinkType.VIDEO
        ) {
            this.quality = Qualities.P720.value
        }
        GhostScanner.putProbeResult(
            link2.url,
            StreamProbeResult(link2.url, 1500L, 404, true, 100000, -96000)
        )
        val formattedDead = GhostScanner.formatExtractorLink(link2)
        assertEquals("Streamtape 720p · Offline", formattedDead)

        val forbiddenTokens = listOf("[", "]", "⚡", "🟢", "🟡", "🟠", "🔴", "⏳")
        listOf(formattedUnprobed, formattedProbed, formattedDead).forEach { rendered ->
            forbiddenTokens.forEach { token ->
                assertFalse("Formatted link must not contain '$token': $rendered", rendered.contains(token))
            }
        }
    }

    @Test
    fun provider_health_helper_falls_back_to_ghost_scanner() {
        val providerFast = "GhostFastProvider"
        val providerDead = "GhostDeadProvider"

        GhostScanner.recordSearchLatency(providerFast, 120L, isSuccess = true)
        GhostScanner.recordSearchLatency(providerDead, 5000L, isSuccess = false)

        assertEquals(ProviderHealthHelper.HealthStatus.ONLINE, ProviderHealthHelper.getHealth(providerFast))
        assertEquals(ProviderHealthHelper.HealthStatus.OFFLINE, ProviderHealthHelper.getHealth(providerDead))

        val fastFormatted = ProviderHealthHelper.getFormattedProviderName(providerFast)
        val deadFormatted = ProviderHealthHelper.getFormattedProviderName(providerDead)
        assertTrue(fastFormatted.contains(providerFast))
        assertTrue(deadFormatted.contains(providerDead))
        assertNotEquals(fastFormatted, deadFormatted)
    }

    // =========================================================================
    // 6. Deep Byte-Level Stream Validation & Playback Telemetry Tests
    // =========================================================================

    @Test
    fun direct_video_link_returning_403_evaluates_to_is_dead() = runBlocking {
        val testUrl = "https://cdn.upstream-video.org/video-720p.mp4"
        GhostScanner.testClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(403)
                    .message("Forbidden")
                    .body("Access Denied: Hotlinking Forbidden".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val link = createDummyLink("DirectHost", "Direct 720p", testUrl, Qualities.P720.value)
        val result = GhostScanner.probeUrl(link)

        assertTrue("HTTP 403 on direct video must be marked dead", result.isDead)
        assertEquals(403, result.httpCode)
        assertTrue("HTTP 403 must result in deeply penalized negative score", result.score < 0)
    }

    @Test
    fun direct_video_link_returning_200_with_html_cloudflare_body_evaluates_to_dead() = runBlocking {
        val testUrl = "https://cdn.turnstile-protected.io/stream.mp4"
        val htmlPayload = "<!DOCTYPE html><html><head><title>Just a moment...</title></head><body>Verify you are human</body></html>"
        GhostScanner.testClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html; charset=UTF-8")
                    .body(htmlPayload.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        val link = createDummyLink("FakeStreamHost", "Fake MP4", testUrl, Qualities.P1080.value)
        val result = GhostScanner.probeUrl(link)

        assertTrue("HTML payload returned for MP4 must be marked dead", result.isDead)
        assertEquals(415, result.httpCode)
        assertTrue("Sniffed fake stream must be deeply penalized below 0", result.score < 0)
    }

    @Test
    fun hls_master_playlist_with_dead_segment_evaluates_to_dead() = runBlocking {
        val masterUrl = "https://cdn.hls-host.com/master.m3u8"
        val childUrl = "https://cdn.hls-host.com/child_1080p.m3u8"
        val deadSegUrl = "https://cdn.hls-host.com/segment_001.ts"

        val masterContent = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            child_1080p.m3u8
        """.trimIndent()

        val childContent = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            segment_001.ts
        """.trimIndent()

        GhostScanner.testClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val reqUrl = chain.request().url.toString()
                when {
                    reqUrl == masterUrl -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/vnd.apple.mpegurl")
                            .body(masterContent.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                            .build()
                    }
                    reqUrl == childUrl -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/vnd.apple.mpegurl")
                            .body(childContent.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                            .build()
                    }
                    reqUrl == deadSegUrl -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Segment Not Found")
                            .body("404 Not Found".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        val link = createDummyLink("HlsProvider", "HLS 1080p", masterUrl, Qualities.P1080.value)
        val result = GhostScanner.probeUrl(link)

        assertTrue("HLS stream with 404 segments must be marked dead", result.isDead)
        assertTrue("HLS dead stream must be penalized below 0", result.score < 0)
    }

    @Test
    fun playback_failures_persist_across_search_sessions_without_erasure() {
        val provider = "SuperFlixProvider"
        ProviderHealthHelper.clear()

        // 1. Record 3 playback failures
        repeat(3) {
            ProviderHealthHelper.recordResult(provider, success = false, isPlayback = true)
        }

        // Playback failures should force status to OFFLINE (0 successes, 3 failures)
        assertEquals(HealthStatus.OFFLINE, ProviderHealthHelper.getHealth(provider))
        assertFalse(ProviderHealthHelper.isHealthy(provider))

        // 2. Start a new search session
        ProviderHealthHelper.onNewSearchStarted()

        // 3. Record 5 successful search metadata scrapes (isPlayback = false)
        repeat(5) {
            ProviderHealthHelper.recordResult(provider, success = true, isPlayback = false)
        }

        // 4. Assert: Playback failures must NOT be wiped by search hits!
        // Decoupled playback health gate must enforce OFFLINE or DEGRADED despite 5 search successes
        val healthAfterSearch = ProviderHealthHelper.getHealth(provider)
        assertTrue(
            "Provider with 3 playback failures must remain OFFLINE or DEGRADED despite search hits",
            healthAfterSearch == HealthStatus.OFFLINE || healthAfterSearch == HealthStatus.DEGRADED
        )
        assertFalse(
            "Provider must NOT be considered fully healthy while stream playback is broken",
            ProviderHealthHelper.isHealthy(provider)
        )
    }

    @Test
    fun probeCacheSeparatesHeaderAndRefererContexts() {
        val url = "https://cdn.context-cache.test/stream.mp4"
        val anonymous = StreamProbeResult(url, 120L, 200, false, 0, 5880)
        val authorized = StreamProbeResult(url, 240L, 200, false, 0, 5760)
        val referred = StreamProbeResult(url, 360L, 200, false, 0, 5640)

        GhostScanner.putProbeResult(url, anonymous, headers = emptyMap(), quality = Qualities.P1080.value)
        GhostScanner.putProbeResult(
            url,
            authorized,
            headers = mapOf("Authorization" to " Bearer token "),
            quality = Qualities.P1080.value,
        )
        GhostScanner.putProbeResult(
            url,
            referred,
            headers = mapOf("Referer" to "https://referrer.example/watch"),
            quality = Qualities.P1080.value,
        )

        assertEquals(
            anonymous,
            GhostScanner.getProbeResult(url, emptyMap(), null, Qualities.P1080.value),
        )
        assertEquals(
            authorized,
            GhostScanner.getProbeResult(
                url,
                mapOf("authorization" to "Bearer token"),
                null,
                Qualities.P1080.value,
            ),
        )
        assertEquals(
            referred,
            GhostScanner.getProbeResult(
                url,
                mapOf("referer" to "https://referrer.example/watch"),
                null,
                Qualities.P1080.value,
            ),
        )
        assertEquals(
            referred,
            GhostScanner.getProbeResult(
                url,
                emptyMap(),
                "https://referrer.example/watch",
                Qualities.P1080.value,
            ),
        )
        assertNull(
            GhostScanner.getProbeResult(
                url,
                mapOf("authorization" to "Bearer other"),
                null,
                Qualities.P1080.value,
            ),
        )
        assertNull(
            GhostScanner.getProbeResult(
                url,
                emptyMap(),
                "https://other-referrer.example/watch",
                Qualities.P1080.value,
            ),
        )
    }

    @Test
    fun probeCacheNormalizesHeaderOrderCaseAndWhitespace() {
        val url = "https://cdn.header-normalize.test/stream.mp4"
        val result = StreamProbeResult(url, 100L, 200, false, 0, 5900)

        GhostScanner.putProbeResult(
            url,
            result,
            headers = mapOf(
                "Authorization" to " Bearer token ",
                "X-Trace" to " abc ",
                "Referer" to " https://site.example/page ",
            ),
            quality = Qualities.P1080.value,
        )

        assertEquals(
            result,
            GhostScanner.getProbeResult(
                url,
                headers = mapOf(
                    "x-trace" to "abc",
                    "referer" to "https://site.example/page",
                    "authorization" to "Bearer token",
                ),
                quality = Qualities.P1080.value,
            ),
        )
    }

    @Test
    fun probeCacheSeparatesQueriesByQuality() {
        val url = "https://cdn.quality-cache.test/stream.mp4"
        val result480 = StreamProbeResult(url, 180L, 200, false, 0, 3820)
        val result1080 = StreamProbeResult(url, 180L, 200, false, 0, 5820)

        GhostScanner.putProbeResult(url, result480, quality = Qualities.P480.value)
        GhostScanner.putProbeResult(url, result1080, quality = Qualities.P1080.value)

        assertEquals(result480, GhostScanner.getProbeResult(url, quality = Qualities.P480.value))
        assertEquals(result1080, GhostScanner.getProbeResult(url, quality = Qualities.P1080.value))
        assertNull(GhostScanner.getProbeResult(url, quality = Qualities.P2160.value))
    }

    @Test
    fun qualitylessLegacyEntryFallsBackOnlyForHeaderlessRequests() {
        val url = "https://cdn.legacy-cache.test/stream.mp4"
        val legacy = StreamProbeResult(url, 110L, 200, false, 0, 5890)

        GhostScanner.putProbeResult(url, legacy)

        assertEquals(legacy, GhostScanner.getProbeResult(url))
        assertEquals(legacy, GhostScanner.getProbeResult(url, quality = Qualities.P1080.value))
        assertEquals(
            legacy,
            GhostScanner.getProbeResult(
                url,
                referer = "https://different.example/",
                quality = Qualities.P1080.value,
            ),
        )
        assertNull(
            GhostScanner.getProbeResult(
                url,
                headers = mapOf("Authorization" to "Bearer token"),
                quality = Qualities.P1080.value,
            ),
        )

        // Context-keyed referer entries remain isolated from other referers.
        val referredUrl = "https://cdn.referer-isolation.test/stream.mp4"
        val referred = StreamProbeResult(referredUrl, 130L, 200, false, 0, 5870)
        GhostScanner.putProbeResult(
            referredUrl,
            referred,
            referer = "https://ref-a.example/",
            quality = Qualities.P1080.value,
        )
        assertEquals(
            referred,
            GhostScanner.getProbeResult(
                referredUrl,
                referer = "https://ref-a.example/",
                quality = Qualities.P1080.value,
            ),
        )
        assertNull(
            GhostScanner.getProbeResult(
                referredUrl,
                referer = "https://ref-b.example/",
                quality = Qualities.P1080.value,
            ),
        )
    }

    @Test
    fun linkHealthAndScoreUseTheLinkContextAndClearUrlEvictsAllContexts() {
        val baseLink = createDummyLink(
            "ContextHost",
            "Context 1080p",
            "https://cdn.link-context.test/stream.mp4",
            Qualities.P1080.value,
        )
        val authLink = createDummyLink(
            "ContextHost",
            "Context 1080p auth",
            baseLink.url,
            Qualities.P1080.value,
        ).apply {
            headers = mapOf("Authorization" to "Bearer token")
            referer = "https://referrer.example/watch"
        }
        val publicLink = createDummyLink(
            "ContextHost",
            "Context 1080p public",
            baseLink.url,
            Qualities.P1080.value,
        )

        val dead = StreamProbeResult(baseLink.url, 1200L, 403, true, GhostScanner.HTTP_FAILURE_PENALTY, -95_000)
        val healthy = StreamProbeResult(baseLink.url, 90L, 200, false, 0, 5910)

        GhostScanner.putProbeResult(authLink, dead)
        GhostScanner.putProbeResult(publicLink, healthy)

        assertTrue(GhostScanner.isDead(authLink))
        assertFalse(GhostScanner.isDead(publicLink))
        assertEquals(dead.score, GhostScanner.getProbeScore(authLink))
        assertEquals(healthy.score, GhostScanner.getProbeScore(publicLink))

        GhostScanner.clearProbeResult(baseLink.url)
        assertNull(GhostScanner.getProbeResult(authLink))
        assertNull(GhostScanner.getProbeResult(publicLink))
        assertFalse(GhostScanner.isDead(authLink))
    }
}
