package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastStateMapperTest {
    @Test
    fun `playing status maps position duration and volume`() {
        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.PLAYING,
                idleReason = CastIdleReason.NONE,
                positionMs = 42_000,
                durationMs = 1_200_000,
                streamVolume = 0.55,
                activeTrackIds = listOf(1L),
            ),
            trackPlan = null,
            hasNext = true,
        )

        assertTrue(patch.isPlaying)
        assertEquals(42_000, patch.positionMs)
        assertEquals(1_200_000, patch.durationMs)
        assertEquals(55, patch.volume)
        assertTrue(patch.hasNext)
    }

    @Test
    fun `buffering status maps buffering and not playing`() {
        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.BUFFERING,
                idleReason = CastIdleReason.NONE,
                positionMs = 0,
                durationMs = 0,
                streamVolume = null,
                activeTrackIds = emptyList(),
            ),
            trackPlan = null,
            hasNext = false,
        )

        assertTrue(patch.isBuffering)
        assertEquals(false, patch.isPlaying)
    }

    @Test
    fun `idle error surfaces a message`() {
        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.IDLE,
                idleReason = CastIdleReason.ERROR,
                positionMs = 10_000,
                durationMs = 600_000,
                streamVolume = null,
                activeTrackIds = emptyList(),
            ),
            trackPlan = null,
            hasNext = false,
        )

        assertTrue(patch.errorMessage?.isNotBlank() == true)
    }

    @Test
    fun `active cast track maps back to the original subtitle index`() {
        val subs = listOf(
            com.lagradost.cloudstream3.ui.player.SubtitleData(
                originalName = "Embedded", nameSuffix = "", url = "backend",
                origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.EMBEDDED_IN_VIDEO,
                mimeType = "text/srt", headers = emptyMap(), languageCode = null,
            ),
            com.lagradost.cloudstream3.ui.player.SubtitleData(
                originalName = "English", nameSuffix = "", url = "http://origin/en.srt",
                origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.URL,
                mimeType = "text/srt", headers = emptyMap(), languageCode = "en",
            ),
        )
        val plan = CastTrackPlan.build(subs, selectedIndex = 1) { "http://proxy/1.vtt" }

        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.PLAYING,
                idleReason = CastIdleReason.NONE,
                positionMs = 0,
                durationMs = 0,
                streamVolume = null,
                activeTrackIds = listOf(0L),
            ),
            trackPlan = plan,
            hasNext = false,
        )

        assertEquals(1, patch.currentSubtitleIndex)
    }

    @Test
    fun `volume is clamped to zero through hundred`() {
        fun volume(v: Double?) = CastStateMapper.toUiPatch(
            CastStatusSnapshot(CastPlayerState.PLAYING, CastIdleReason.NONE, 0, 0, v, emptyList()),
            null,
            false,
        ).volume

        assertEquals(0, volume(-0.2))
        assertEquals(100, volume(1.4))
        assertNull(volume(null))
    }
}
