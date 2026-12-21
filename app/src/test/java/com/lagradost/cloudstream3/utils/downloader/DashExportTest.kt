package com.lagradost.cloudstream3.utils.downloader

import com.lagradost.cloudstream3.ui.player.LOADTYPE_INAPP_DOWNLOAD
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashExportTest {

    @Test
    fun downloadLinkFilterAdmitsDashLinks() {
        assertTrue(LOADTYPE_INAPP_DOWNLOAD.contains(ExtractorLinkType.DASH))
    }

    @Test
    fun manifestUrl_isOnlyTrueForAnActualMpdTarget() {
        assertTrue(DashExport.isManifestUrl("https://cdn.example.com/movie/manifest.mpd"))
        assertTrue(DashExport.isManifestUrl("https://cdn.example.com/movie/manifest.MPD"))
        assertTrue(DashExport.isManifestUrl("https://cdn.example.com/manifest.mpd?token=abc"))
        assertTrue(DashExport.isManifestUrl("https://cdn.example.com/manifest.mpd#t=10"))

        assertFalse(DashExport.isManifestUrl("https://cdn.example.com/movie.mp4"))
        assertFalse(DashExport.isManifestUrl("https://cdn.example.com/playlist.m3u8"))
        assertFalse(DashExport.isManifestUrl("https://cdn.example.com/manifest.mpd/seg.mp4"))
        assertFalse(DashExport.isManifestUrl(""))
    }

    @Test
    fun tempFileName_isPerEpisodeAndFallsBackToTheUrlHash() {
        assertEquals("dash_export_42.mp4", DashExport.tempFileName(42, 1234))
        assertEquals("dash_export_1234.mp4", DashExport.tempFileName(null, 1234))
        assertTrue(DashExport.tempFileName(null, 7).endsWith(".mp4"))
    }

    @Test
    fun duration_parsesTheShapesManifestsUse() {
        assertEquals(3723.5, DashExport.parseIso8601DurationSeconds("PT1H2M3.5S")!!, 0.0001)
        assertEquals(30.0, DashExport.parseIso8601DurationSeconds("PT30S")!!, 0.0001)
        assertEquals(93_600.0, DashExport.parseIso8601DurationSeconds("P1DT2H")!!, 0.0001)
        assertEquals(60.0, DashExport.parseIso8601DurationSeconds(" pt1m ")!!, 0.0001)
        assertEquals(3600.0, DashExport.parseIso8601DurationSeconds("P0DT1H")!!, 0.0001)
    }

    @Test
    fun duration_rejectsAnythingThatIsNotACompleteDuration() {
        assertNull(DashExport.parseIso8601DurationSeconds(""))
        assertNull(DashExport.parseIso8601DurationSeconds("P"))
        assertNull(DashExport.parseIso8601DurationSeconds("PT"))
        assertNull(DashExport.parseIso8601DurationSeconds("1H"))
        assertNull(DashExport.parseIso8601DurationSeconds("PT1H2"))
        assertNull(DashExport.parseIso8601DurationSeconds("PT1H2M3S extra"))
    }

    @Test
    fun estimate_usesDurationTimesTheTopBandwidth() {
        val mpd = """
            <MPD mediaPresentationDuration="PT1H" type="static">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="1" bandwidth="1000" width="320" height="180"/>
                  <Representation id="2" bandwidth="8000000" width="1920" height="1080"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4">
                  <Representation id="3" bandwidth="128000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        // 8 Mbps for one hour, with the 15 % container/audio allowance.
        assertEquals(4_140_000_000L, DashExport.estimateTotalBytes(mpd))
    }

    @Test
    fun estimate_acceptsSingleQuotedAttributes() {
        val mpd = "<MPD mediaPresentationDuration='PT10M'><Representation bandwidth='1000000'/></MPD>"
        assertEquals(86_250_000L, DashExport.estimateTotalBytes(mpd))
    }

    @Test
    fun estimate_returnsNullWhenTheManifestLacksWhatItNeeds() {
        assertNull(
            "no duration",
            DashExport.estimateTotalBytes("""<MPD><Representation bandwidth="8000000"/></MPD>""")
        )
        assertNull(
            "no bandwidth",
            DashExport.estimateTotalBytes("""<MPD mediaPresentationDuration="PT1H"/>""")
        )
        assertNull(
            "zero bandwidth",
            DashExport.estimateTotalBytes(
                """<MPD mediaPresentationDuration="PT1H"><Representation bandwidth="0"/></MPD>"""
            )
        )
        assertNull(
            "zero duration",
            DashExport.estimateTotalBytes(
                """<MPD mediaPresentationDuration="PT0S"><Representation bandwidth="8000000"/></MPD>"""
            )
        )
        assertNull(
            "unparseable duration",
            DashExport.estimateTotalBytes(
                """<MPD mediaPresentationDuration="1 hour"><Representation bandwidth="8000000"/></MPD>"""
            )
        )
    }

    @Test
    fun estimate_refusesAnOversizedDocument() {
        val padding = "x".repeat(4_000_001)
        assertNull(
            DashExport.estimateTotalBytes(
                """<MPD mediaPresentationDuration="PT1H"><Representation bandwidth="8000000"/>$padding</MPD>"""
            )
        )
    }

    @Test
    fun cancellationBeforeTransformerStartSkipsStart() {
        val gate = DashExportCancellation<String>()

        gate.markCancelled()
        assertFalse(gate.completeStart("late"))
        assertTrue(gate.isCancelled())
        assertNull(gate.takeActiveForCancel())
    }

    @Test
    fun cancellationAfterStartHandsTheActiveTransformerToCancelOnce() {
        val gate = DashExportCancellation<String>()

        assertTrue(gate.completeStart("active"))
        assertFalse(gate.isCancelled())
        assertTrue(gate.markCancelled())
        assertEquals("active", gate.takeActiveForCancel())
        assertNull(gate.takeActiveForCancel())
    }

    @Test
    fun cancelledExportCancelsTransformerBeforeCompletingResult() {
        val order = mutableListOf<String>()

        finishCancelledDashExport(
            transformer = "transformer",
            cancel = { order += "cancel:$it" },
        ) {
            order += "complete"
        }

        assertEquals(listOf("cancel:transformer", "complete"), order)
    }

    @Test
    fun failingTransformerCancelStillCompletesResultAndNullTransformerIsAllowed() {
        var completed = false
        finishCancelledDashExport(
            transformer = "transformer",
            cancel = { throw IllegalStateException("cancel failed") },
        ) {
            completed = true
        }
        assertTrue(completed)

        val order = mutableListOf<String>()
        finishCancelledDashExport(
            transformer = null,
            cancel = { order += "unexpected" },
        ) {
            order += "complete"
        }
        assertEquals(listOf("complete"), order)
    }
}
