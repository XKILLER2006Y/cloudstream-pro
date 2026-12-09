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
    fun `dlna fallback allows four attempts and no dlna allows six`() {
        assertEquals(4, CastMediaPolicy.maxAttempts(hasDlnaFallback = true))
        assertEquals(6, CastMediaPolicy.maxAttempts(hasDlnaFallback = false))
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
