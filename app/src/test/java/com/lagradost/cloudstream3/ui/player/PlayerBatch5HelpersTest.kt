package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBatch5HelpersTest {
    private fun link(name: String, url: String) = ExtractorLink(
        source = "source",
        name = name,
        url = url,
        referer = "",
        quality = 720,
        type = ExtractorLinkType.VIDEO,
    )

    @Test
    fun `explicit missing track keeps current selection while null id applies size cap`() {
        assertEquals(VideoTrackSelectionMode.APPLY_SIZE_CAP, VideoTrackSelectionPolicy.modeFor(null, false))
        assertEquals(VideoTrackSelectionMode.APPLY_SIZE_CAP, VideoTrackSelectionPolicy.modeFor(null, true))
        assertEquals(VideoTrackSelectionMode.APPLY_EXPLICIT_TRACK, VideoTrackSelectionPolicy.modeFor("2", true))
        assertEquals(VideoTrackSelectionMode.KEEP_CURRENT_SELECTION, VideoTrackSelectionPolicy.modeFor("2", false))
    }

    @Test
    fun `next episode preload picks the top ranked non blank link`() {
        val low = link("low", "https://cdn.example.com/low.mp4")
        val blankHigh = link("blank", "   ")
        val high = link("high", "https://cdn.example.com/high.mp4")
        val medium = link("medium", "https://cdn.example.com/medium.mp4")
        val ranking = mapOf(low to 10, blankHigh to 1_000, high to 90, medium to 50)

        val selected = NextEpisodePreloadPolicy.selectTopRankedLink(
            listOf(low, blankHigh, high, medium),
        ) { link -> ranking.getValue(link) }

        assertSame(high, selected)
        assertNull(NextEpisodePreloadPolicy.selectTopRankedLink(emptyList()) { 0 })
        assertNull(NextEpisodePreloadPolicy.selectTopRankedLink(listOf(blankHigh)) { 100 })
    }

    @Test
    fun `next episode preload tie keeps the first callback link`() {
        val first = link("first", "https://cdn.example.com/first.mp4")
        val second = link("second", "https://cdn.example.com/second.mp4")
        val selected = NextEpisodePreloadPolicy.selectTopRankedLink(listOf(first, second)) { 42 }
        assertSame(first, selected)
    }

    @Test
    fun `notification preview gate allows one live job and drops stale callbacks`() {
        val gate = NotificationPreviewGate()
        val playerA = Any()
        val playerB = Any()
        val jobA = Job()
        var delivered = 0

        val tokenA = gate.beginRequest(playerA)
        assertTrue(gate.isCurrent(tokenA, playerA))
        assertFalse(gate.isCurrent(tokenA, playerB))
        assertTrue(gate.attachJob(tokenA, jobA))
        assertTrue(gate.deliverIfCurrent(tokenA, playerA) { delivered += 1 })
        assertEquals(1, delivered)
        assertFalse(gate.deliverIfCurrent(tokenA, playerB) { delivered += 1 })
        assertEquals(1, delivered)

        val tokenB = gate.beginRequest(playerB)
        assertTrue(jobA.isCancelled)
        assertFalse(gate.isCurrent(tokenA, playerA))
        assertFalse(gate.deliverIfCurrent(tokenA, playerA) { delivered += 1 })
        assertEquals(1, delivered)

        val staleJob = Job()
        assertFalse(gate.attachJob(tokenA, staleJob))
        assertTrue(staleJob.isCancelled)

        val jobB = Job()
        assertTrue(gate.attachJob(tokenB, jobB))
        gate.finish(tokenA)
        val tokenC = gate.beginRequest(playerA)
        assertTrue(jobB.isCancelled)
        assertTrue(gate.isCurrent(tokenC, playerA))

        val jobC = Job()
        assertTrue(gate.attachJob(tokenC, jobC))
        gate.cancel()
        assertTrue(jobC.isCancelled)
        assertFalse(gate.isCurrent(tokenC, playerA))
        assertFalse(gate.deliverIfCurrent(tokenC, playerA) { delivered += 1 })
        assertEquals(1, delivered)
    }
}
