package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastMediaPolicyTest {
    @Test
    fun `subtitles force the media through the proxy`() {
        assertTrue(CastMediaPolicy.shouldProxyMedia(false, false, false, castableTrackCount = 1))
        assertTrue(CastMediaPolicy.shouldProxyMedia(false, true, false, 0))
        assertTrue(CastMediaPolicy.shouldProxyMedia(false, false, true, 0))
        assertTrue(CastMediaPolicy.shouldProxyMedia(true, false, false, 0))
        assertFalse(CastMediaPolicy.shouldProxyMedia(false, false, false, 0))
    }

    @Test
    fun `live streams use the live stream type`() {
        assertEquals(CastStreamType.LIVE, CastMediaPolicy.streamType(true))
        assertEquals(CastStreamType.BUFFERED, CastMediaPolicy.streamType(false))
    }

    @Test
    fun `every mirror gets one attempt because there is no handoff`() {
        assertEquals(6, CastMediaPolicy.MAX_ATTEMPTS)
    }

    @Test
    fun `direct mirrors retry once through the proxy before advancing`() {
        val retry = CastMediaPolicy.nextAttemptAfterFailure(
            linkIndex = 0,
            attemptsUsed = 0,
            linkCount = 3,
            triedProxyFallback = false,
            usedMediaProxy = false,
            isDash = false,
        )
        assertEquals(CastFailureDecision.RetrySameLink(1), retry)
    }

    @Test
    fun `proxied and dash mirrors advance to the next mirror`() {
        val alreadyProxied = CastMediaPolicy.nextAttemptAfterFailure(
            linkIndex = 0,
            attemptsUsed = 0,
            linkCount = 2,
            triedProxyFallback = true,
            usedMediaProxy = true,
            isDash = false,
        )
        assertEquals(CastFailureDecision.NextMirror(1, 1), alreadyProxied)

        val dash = CastMediaPolicy.nextAttemptAfterFailure(
            linkIndex = 0,
            attemptsUsed = 1,
            linkCount = 2,
            triedProxyFallback = false,
            usedMediaProxy = false,
            isDash = true,
        )
        assertEquals(CastFailureDecision.NextMirror(1, 2), dash)
    }

    @Test
    fun `the last mirror and the shared attempt cap both exhaust`() {
        val lastMirror = CastMediaPolicy.nextAttemptAfterFailure(
            linkIndex = 1,
            attemptsUsed = 1,
            linkCount = 2,
            triedProxyFallback = false,
            usedMediaProxy = true,
            isDash = false,
        )
        assertEquals(CastFailureDecision.Exhausted, lastMirror)

        val cap = CastMediaPolicy.nextAttemptAfterFailure(
            linkIndex = 2,
            attemptsUsed = CastMediaPolicy.MAX_ATTEMPTS - 1,
            linkCount = 10,
            triedProxyFallback = false,
            usedMediaProxy = true,
            isDash = false,
        )
        assertEquals(CastFailureDecision.Exhausted, cap)
    }

    @Test
    fun `receiver error policy ignores duplicates and waits out the load grace`() {
        assertEquals(
            CastReceiverErrorAction.NONE,
            CastReceiverErrorPolicy.action(
                isError = false,
                mediaKey = "a",
                lastFailedMediaKey = "a",
                nowMs = 100,
                loadRequestedAtMs = 100,
            ),
        )
        assertEquals(
            CastReceiverErrorAction.IGNORE_DUPLICATE,
            CastReceiverErrorPolicy.action(
                isError = true,
                mediaKey = "a",
                lastFailedMediaKey = "a",
                nowMs = 10_000,
                loadRequestedAtMs = 0,
            ),
        )
        assertEquals(
            CastReceiverErrorAction.IGNORE_GRACE,
            CastReceiverErrorPolicy.action(
                isError = true,
                mediaKey = "b",
                lastFailedMediaKey = "a",
                nowMs = 1_000,
                loadRequestedAtMs = 500,
            ),
        )
        assertEquals(
            CastReceiverErrorAction.HANDLE,
            CastReceiverErrorPolicy.action(
                isError = true,
                mediaKey = "b",
                lastFailedMediaKey = "a",
                nowMs = 2_000,
                loadRequestedAtMs = 500,
            ),
        )
        // A fresh receiver status without media info must never be mistaken for a duplicate.
        assertEquals(
            CastReceiverErrorAction.HANDLE,
            CastReceiverErrorPolicy.action(
                isError = true,
                mediaKey = "item:7",
                lastFailedMediaKey = "item:6",
                nowMs = 2_000,
                loadRequestedAtMs = 0,
            ),
        )
    }

    @Test
    fun `grace recheck delay ends when the grace window closes`() {
        assertEquals(
            1_000L,
            CastReceiverErrorPolicy.recheckDelayMs(
                nowMs = 1_000,
                loadRequestedAtMs = 500,
                graceMs = 1_500,
            ),
        )
        assertEquals(
            1L,
            CastReceiverErrorPolicy.recheckDelayMs(
                nowMs = 5_000,
                loadRequestedAtMs = 500,
                graceMs = 1_500,
            ),
        )
        assertEquals(1L, CastReceiverErrorPolicy.recheckDelayMs(nowMs = 1_000, loadRequestedAtMs = 0))
    }

    @Test
    fun `load plan carries the active track and stream type`() {
        val plan = CastTrackPlan.build(
            listOf(
                com.lagradost.cloudstream3.ui.player.SubtitleData(
                    originalName = "English",
                    nameSuffix = "",
                    url = "http://origin/en.srt",
                    origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.URL,
                    mimeType = "text/srt",
                    headers = emptyMap(),
                    languageCode = "en",
                )
            ),
            selectedIndex = 0,
        ) { "http://proxy/0.vtt" }

        val live = CastMediaPolicy.loadPlan(plan, isLive = true)
        assertEquals(CastStreamType.LIVE, live.streamType)
        assertEquals(listOf(0L), live.activeTrackIds?.toList())

        val noSubs = CastMediaPolicy.loadPlan(CastTrackPlan(emptyList(), null), isLive = false)
        assertNull(noSubs.activeTrackIds)
        assertEquals(CastStreamType.BUFFERED, noSubs.streamType)
    }
}
