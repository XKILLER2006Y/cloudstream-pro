package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastStateMergeTest {
    private val castDevice = TvCastManager.TvDevice.Chromecast("cast:1", "Sony", "Built-in")

    private fun base() = TvCastManager.CastStateUi(
        title = "Old title",
        subtitle = "Old subtitle",
        posterUrl = "https://img/old.jpg",
        episodeId = 5,
        activeDevice = castDevice,
        isPlaying = false,
        positionMs = 0,
        volume = 40,
        currentSubtitleIndex = 0,
        hasNext = false,
        errorMessage = "previous error",
    )

    @Test
    fun `patch copies playback fields and keeps metadata the receiver did not report`() {
        val merged = CastStateMerge.merge(
            base(),
            CastUiPatch(
                title = "Episode 1",
                isPlaying = true,
                isBuffering = false,
                positionMs = 42_000,
                durationMs = 1_200_000,
                volume = 55,
                currentSubtitleIndex = 1,
                hasNext = true,
            ),
        )

        assertEquals("Episode 1", merged.title)
        assertEquals("Old subtitle", merged.subtitle)
        assertEquals("https://img/old.jpg", merged.posterUrl)
        assertEquals(5, merged.episodeId)
        assertEquals(castDevice, merged.activeDevice)
        assertTrue(merged.isPlaying)
        assertEquals(42_000, merged.positionMs)
        assertEquals(1_200_000, merged.durationMs)
        assertEquals(55, merged.volume)
        assertEquals(1, merged.currentSubtitleIndex)
        assertTrue(merged.hasNext)
        assertNull(merged.errorMessage)
    }

    @Test
    fun `missing volume keeps the last known value and an error replaces the old one`() {
        val merged = CastStateMerge.merge(
            base(),
            CastUiPatch(
                isPlaying = false,
                positionMs = 10_000,
                durationMs = 600_000,
                volume = null,
                errorMessage = "TV could not play this source",
            ),
        )

        assertEquals(40, merged.volume)
        assertEquals("TV could not play this source", merged.errorMessage)
        assertEquals(-1, merged.currentSubtitleIndex)
    }

    @Test
    fun `idle error clears media loaded but keeps the active device`() {
        val merged = CastStateMerge.merge(
            base().copy(isMediaLoaded = true),
            CastUiPatch(
                isMediaLoaded = false,
                isPlaying = false,
                positionMs = 0,
                durationMs = 0,
                errorMessage = "TV could not play this source",
            ),
        )

        assertEquals(false, merged.isMediaLoaded)
        assertEquals(castDevice, merged.activeDevice)
    }
}
