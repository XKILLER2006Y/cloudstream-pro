package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastTrackPlanTest {
    private fun sub(
        name: String,
        url: String,
        language: String? = null,
        origin: SubtitleOrigin = SubtitleOrigin.URL,
    ) = SubtitleData(
        originalName = name,
        nameSuffix = "",
        url = url,
        origin = origin,
        mimeType = "text/srt",
        headers = emptyMap(),
        languageCode = language,
    )

    @Test
    fun `embedded tracks are skipped and ids stay contiguous`() {
        val subs = listOf(
            sub("Embedded", "backend-id", origin = SubtitleOrigin.EMBEDDED_IN_VIDEO),
            sub("English", "http://origin/en.srt", "en"),
            sub("Hindi", "http://origin/hi.srt", "hi"),
        )

        val plan = CastTrackPlan.build(subs, selectedIndex = 2) { "http://proxy/$it.vtt" }

        assertEquals(listOf(1, 2), plan.tracks.map { it.sourceIndex })
        assertEquals(listOf(0L, 1L), plan.tracks.map { it.id })
        assertEquals("en", plan.tracks[0].language)
        assertEquals("http://proxy/1.vtt", plan.tracks[0].url)
        assertEquals(1L, plan.activeTrackId)
    }

    @Test
    fun `selecting an embedded or out of range subtitle activates nothing`() {
        val subs = listOf(
            sub("Embedded", "backend-id", origin = SubtitleOrigin.EMBEDDED_IN_VIDEO),
            sub("English", "http://origin/en.srt", "en"),
        )

        assertNull(CastTrackPlan.build(subs, selectedIndex = 0) { "http://proxy/$it.vtt" }.activeTrackId)
        assertNull(CastTrackPlan.build(subs, selectedIndex = 9) { "http://proxy/$it.vtt" }.activeTrackId)
    }

    @Test
    fun `plan keeps the source order when the proxy url is unavailable`() {
        val subs = listOf(
            sub("English", "http://origin/en.srt", "en"),
            sub("Hindi", "http://origin/hi.srt", "hi"),
        )

        val plan = CastTrackPlan.build(subs, selectedIndex = 0) { it.toString() }

        assertEquals(listOf(0, 1), plan.tracks.map { it.sourceIndex })
        assertEquals(0L, plan.activeTrackId)
    }
}
