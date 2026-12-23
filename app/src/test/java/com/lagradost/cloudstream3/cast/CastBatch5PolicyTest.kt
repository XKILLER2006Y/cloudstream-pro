package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastBatch5PolicyTest {
    @Test
    fun `request tokens serialize dispatch and reject stale requests`() {
        assertTrue(CastRequestPolicy.isCurrentRequest(7L, 7L))
        assertFalse(CastRequestPolicy.isCurrentRequest(0L, 0L))
        assertFalse(CastRequestPolicy.isCurrentRequest(6L, 7L))
        assertTrue(CastRequestPolicy.shouldDispatchPending(7L, 7L))
        assertFalse(CastRequestPolicy.shouldDispatchPending(6L, 7L))
        assertFalse(CastRequestPolicy.shouldDispatchPending(0L, 0L))
    }

    @Test
    fun `watchdog ignores stale actions dispatches on session and fails only the latest`() {
        assertEquals(
            CastRequestPolicy.WatchdogAction.IGNORE,
            CastRequestPolicy.watchdogAction(
                stillPending = false,
                pendingToken = 5L,
                latestToken = 5L,
                sessionAvailable = true,
            ),
        )
        assertEquals(
            CastRequestPolicy.WatchdogAction.IGNORE,
            CastRequestPolicy.watchdogAction(
                stillPending = true,
                pendingToken = 4L,
                latestToken = 5L,
                sessionAvailable = true,
            ),
        )
        assertEquals(
            CastRequestPolicy.WatchdogAction.DISPATCH,
            CastRequestPolicy.watchdogAction(
                stillPending = true,
                pendingToken = 5L,
                latestToken = 5L,
                sessionAvailable = true,
            ),
        )
        assertEquals(
            CastRequestPolicy.WatchdogAction.FAIL,
            CastRequestPolicy.watchdogAction(
                stillPending = true,
                pendingToken = 5L,
                latestToken = 5L,
                sessionAvailable = false,
            ),
        )
    }

    @Test
    fun `controller stays open for a live device buffering or an error`() {
        assertFalse(
            CastControllerPolicy.shouldKeepOpen(
                activeDevicePresent = false,
                hasErrorMessage = false,
                isBuffering = false,
            )
        )
        assertTrue(
            CastControllerPolicy.shouldKeepOpen(
                activeDevicePresent = true,
                hasErrorMessage = false,
                isBuffering = false,
            )
        )
        assertTrue(
            CastControllerPolicy.shouldKeepOpen(
                activeDevicePresent = false,
                hasErrorMessage = true,
                isBuffering = false,
            )
        )
        assertTrue(
            CastControllerPolicy.shouldKeepOpen(
                activeDevicePresent = false,
                hasErrorMessage = false,
                isBuffering = true,
            )
        )
    }

    @Test
    fun `resume reconciliation cleans up only an initialized stale cast session`() {
        assertTrue(
            CastReconcilePolicy.shouldCleanupMissingSession(
                contextInitialized = true,
                stateThinksCastActive = true,
            )
        )
        assertFalse(
            CastReconcilePolicy.shouldCleanupMissingSession(
                contextInitialized = false,
                stateThinksCastActive = true,
            )
        )
        assertFalse(
            CastReconcilePolicy.shouldCleanupMissingSession(
                contextInitialized = true,
                stateThinksCastActive = false,
            )
        )
        assertTrue(
            CastReconcilePolicy.shouldReattach(
                sessionPresent = true,
                alreadyMonitoring = false,
            )
        )
        assertFalse(
            CastReconcilePolicy.shouldReattach(
                sessionPresent = true,
                alreadyMonitoring = true,
            )
        )
        assertFalse(
            CastReconcilePolicy.shouldReattach(
                sessionPresent = false,
                alreadyMonitoring = false,
            )
        )
    }

    @Test
    fun `browser proxy sessions expire after idle timeout while cast sessions stay`() {
        val fiveMinutes = CastProxySessionPolicy.BROWSER_IDLE_TIMEOUT_MS
        assertFalse(
            CastProxySessionPolicy.isBrowserSessionExpired(
                createdAtMs = 1_000L,
                lastClientActivityMs = 0L,
                nowMs = 1_000L + fiveMinutes - 1L,
            )
        )
        assertTrue(
            CastProxySessionPolicy.isBrowserSessionExpired(
                createdAtMs = 1_000L,
                lastClientActivityMs = 0L,
                nowMs = 1_000L + fiveMinutes,
            )
        )
        assertFalse(
            CastProxySessionPolicy.isBrowserSessionExpired(
                createdAtMs = 1_000L,
                lastClientActivityMs = 50_000L,
                nowMs = 50_000L + fiveMinutes - 1L,
            )
        )
        assertTrue(
            CastProxySessionPolicy.isBrowserSessionExpired(
                createdAtMs = 1_000L,
                lastClientActivityMs = 50_000L,
                nowMs = 50_000L + fiveMinutes,
            )
        )
        assertFalse(CastProxySessionPolicy.hasSeenRequest(0L))
        assertTrue(CastProxySessionPolicy.hasSeenRequest(1L))

        assertTrue(CastProxySessionPolicy.shouldStopService(castNeedsProxy = false, remainingSessions = 0))
        assertFalse(CastProxySessionPolicy.shouldStopService(castNeedsProxy = true, remainingSessions = 0))
        assertFalse(CastProxySessionPolicy.shouldStopService(castNeedsProxy = false, remainingSessions = 1))

        assertTrue(CastProxySessionPolicy.shouldStopServerOnServiceDestroyed(true, hasSessions = false))
        assertTrue(CastProxySessionPolicy.shouldStopServerOnServiceDestroyed(false, hasSessions = true))
        assertTrue(CastProxySessionPolicy.shouldStopServerOnServiceDestroyed(false, hasSessions = false))
        assertFalse(CastProxySessionPolicy.shouldStopServerOnServiceDestroyed(true, hasSessions = true))
    }

    @Test
    fun `upstream security policy pins origins and strips credentials cross origin`() {
        assertEquals(
            "https://cdn.example.com:443",
            CastProxyUpstreamPolicy.originOf("https://cdn.example.com/master.m3u8?token=1"),
        )
        assertEquals(
            "http://127.0.0.1:8080",
            CastProxyUpstreamPolicy.originOf("http://127.0.0.1:8080/seg.ts"),
        )
        assertNull(CastProxyUpstreamPolicy.originOf("ftp://cdn.example.com/file"))
        assertNull(CastProxyUpstreamPolicy.originOf("not a url"))

        assertFalse(
            CastProxyUpstreamPolicy.shouldStripCredentials(
                "https://cdn.example.com/a/master.m3u8",
                "https://cdn.example.com/a/seg.ts",
            )
        )
        assertTrue(
            CastProxyUpstreamPolicy.shouldStripCredentials(
                "https://cdn.example.com/a/master.m3u8",
                "https://cdn.example.com:8443/a/seg.ts",
            )
        )
        assertTrue(
            CastProxyUpstreamPolicy.shouldStripCredentials(
                "https://cdn.example.com/a/master.m3u8",
                "http://cdn.example.com/a/seg.ts",
            )
        )
        assertTrue(
            CastProxyUpstreamPolicy.shouldStripCredentials(
                "https://cdn.example.com/a/master.m3u8",
                "https://evil.example/a/seg.ts",
            )
        )

        val headers = listOf(
            "Cookie" to "sid=secret",
            "authorization" to "Bearer token",
            "Proxy-Authorization" to "Basic abc",
            "X-Keep" to "1",
            "User-Agent" to "Test",
        )
        assertEquals(
            headers,
            CastProxyUpstreamPolicy.filterHeaders(
                headers,
                originalUrl = "https://cdn.example.com/a",
                targetUrl = "https://cdn.example.com/b",
            ),
        )
        assertEquals(
            listOf("X-Keep" to "1", "User-Agent" to "Test"),
            CastProxyUpstreamPolicy.filterHeaders(
                headers,
                originalUrl = "https://cdn.example.com/a",
                targetUrl = "https://other.example/b",
            ),
        )
        assertTrue(CastProxyUpstreamPolicy.isCredentialHeader("COOKIE"))
        assertTrue(CastProxyUpstreamPolicy.isCredentialHeader("Authorization"))
        assertTrue(CastProxyUpstreamPolicy.isCredentialHeader("proxy-authorization"))
        assertFalse(CastProxyUpstreamPolicy.isCredentialHeader("Referer"))

        val subtitleHeaders = mapOf(
            "Cookie" to "sid=secret",
            "Authorization" to "Bearer token",
            "Proxy-Authorization" to "Basic abc",
            "X-Keep" to "1",
        )
        assertEquals(
            subtitleHeaders,
            CastProxyUpstreamPolicy.subtitleRequestHeaders(
                linkUrl = "https://cdn.example.com/video.mp4",
                subtitleUrl = "https://cdn.example.com/subs.srt",
                subtitleHeaders = subtitleHeaders,
            ),
        )
        assertEquals(
            mapOf("X-Keep" to "1"),
            CastProxyUpstreamPolicy.subtitleRequestHeaders(
                linkUrl = "https://cdn.example.com/video.mp4",
                subtitleUrl = "https://subs.example/subs.srt",
                subtitleHeaders = subtitleHeaders,
            ),
        )

        assertTrue(CastProxyUpstreamPolicy.isRedirectCode(301))
        assertTrue(CastProxyUpstreamPolicy.isRedirectCode(302))
        assertTrue(CastProxyUpstreamPolicy.isRedirectCode(303))
        assertTrue(CastProxyUpstreamPolicy.isRedirectCode(307))
        assertTrue(CastProxyUpstreamPolicy.isRedirectCode(308))
        assertFalse(CastProxyUpstreamPolicy.isRedirectCode(300))
        assertFalse(CastProxyUpstreamPolicy.isRedirectCode(304))
        assertFalse(CastProxyUpstreamPolicy.isRedirectCode(200))

        assertTrue(CastProxyUpstreamPolicy.isRedirectAllowed("https://other.example/seg.ts", null))
        assertFalse(CastProxyUpstreamPolicy.isRedirectAllowed("ftp://other.example/seg.ts", null))
        val pinned = setOf("https://cdn.example.com:443")
        assertTrue(CastProxyUpstreamPolicy.isRedirectAllowed("https://cdn.example.com/x", pinned))
        assertFalse(CastProxyUpstreamPolicy.isRedirectAllowed("http://cdn.example.com/x", pinned))
        assertFalse(CastProxyUpstreamPolicy.isRedirectAllowed("https://cdn.example.com:8443/x", pinned))
        assertFalse(CastProxyUpstreamPolicy.isRedirectAllowed("https://evil.example/x", pinned))
    }

    @Test
    fun `proxy tracing redacts route tokens and query strings`() {
        assertEquals("/play/<redacted>", CastProxyUpstreamPolicy.redactProxyPath("/play/abc123"))
        assertEquals("/stream/<redacted>", CastProxyUpstreamPolicy.redactProxyPath("/stream/abc123/video.mp4"))
        assertEquals("/hls/<redacted>", CastProxyUpstreamPolicy.redactProxyPath("/hls/abc123/playlist.m3u8?u=secret"))
        assertEquals("/sub/<redacted>", CastProxyUpstreamPolicy.redactProxyPath("/sub/abc123/0.vtt"))
        assertEquals("<other>", CastProxyUpstreamPolicy.redactProxyPath("/debug?token=abc"))
        assertEquals("/", CastProxyUpstreamPolicy.redactProxyPath("/"))
        assertEquals("", CastProxyUpstreamPolicy.redactToken(""))
        assertEquals("<redacted>", CastProxyUpstreamPolicy.redactToken("abc123"))
        assertEquals(
            "https://cdn.example.com:443/play/<redacted>",
            CastProxyUpstreamPolicy.redactUrl("https://cdn.example.com/play/abc123?token=secret"),
        )
        assertEquals("<redacted>", CastProxyUpstreamPolicy.redactUrl("not a url"))
    }

    @Test
    fun `header read budget enforces per-read timeouts and an overall deadline`() {
        var now = 1_000L
        val budget = HeaderReadBudget(
            deadlineMs = 11_000L,
            perReadTimeoutMs = 5_000,
            nowMs = { now },
        )
        assertEquals(5_000, budget.nextReadTimeoutMs())
        assertEquals(10_000L, budget.remainingMs())

        now = 9_500L
        assertEquals(1_500, budget.nextReadTimeoutMs())
        assertFalse(budget.isExpired())

        now = 10_999L
        assertEquals(1, budget.nextReadTimeoutMs())

        now = 11_000L
        assertNull(budget.nextReadTimeoutMs())
        assertTrue(budget.isExpired())
        assertEquals(0L, budget.remainingMs())

        now = 20_000L
        assertEquals(0L, budget.remainingMs())
    }
}
