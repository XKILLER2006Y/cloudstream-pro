package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaAndProxyUnitTest {
    @Test
    fun `formatDlnaTime and parseDlnaTimeMs roundtrip cleanly`() {
        val ms = ((1 * 3600L) + (52 * 60L) + 9L) * 1000L
        val formatted = DlnaCastEngine.formatDlnaTime(ms)
        assertEquals("01:52:09", formatted)
        assertEquals(ms, DlnaCastEngine.parseDlnaTimeMs(formatted))
        assertEquals(ms, DlnaCastEngine.parseDlnaTimeMs("01:52:09.420"))
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs(null))
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs("-0:00:00.001"))
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs("NOT_IMPLEMENTED"))
    }

    @Test
    fun `resolveUrl handles URLBase without trailing slash cleanly`() {
        assertEquals(
            "http://192.168.1.50:49152/upnp/control/AVTransport",
            DlnaCastEngine.resolveUrl("http://192.168.1.50:49152", "upnp/control/AVTransport")
        )
        assertEquals(
            "http://192.168.1.50:52323/upnp/control/AVTransport",
            DlnaCastEngine.resolveUrl("http://192.168.1.50:52323/MediaRenderer.xml", "/upnp/control/AVTransport")
        )
    }

    @Test
    fun `parseDeviceXml extracts Sony Bravia AVTransport and RenderingControl`() {
        val sampleXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>SONY KD-65X80K</friendlyName>
                <manufacturer>Sony Corporation</manufacturer>
                <modelName>KD-65X80K</modelName>
                <UDN>uuid:1234-5678-sony</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/upnp/control/RenderingControl</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val device = DlnaCastEngine.parseDeviceXml("http://192.168.1.50:52323/dmr.xml", sampleXml)
        assertNotNull(device)
        assertEquals("SONY KD-65X80K", device?.friendlyName)
        assertEquals("KD-65X80K", device?.modelName)
        assertEquals("192.168.1.50", device?.host)
        assertEquals("http://192.168.1.50:52323/upnp/control/AVTransport", device?.avTransportControlUrl)
        assertEquals("http://192.168.1.50:52323/upnp/control/RenderingControl", device?.renderingControlUrl)
    }

    @Test
    fun `parseDeviceXml returns null when AVTransport is missing`() {
        val nonRendererXml = """
            <root><device><friendlyName>Router</friendlyName></device></root>
        """.trimIndent()
        assertNull(DlnaCastEngine.parseDeviceXml("http://192.168.1.1/root.xml", nonRendererXml))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `CastProxyServer infers MKV and M3U8 mime types accurately`() {
        val mkvLink = ExtractorLink(
            source = "HubCloud",
            name = "HubCloud [FSLv2] 1080p",
            url = "https://cdn.example.com/movie.HEVC.10Bit.mkv?token=abc",
            referer = "https://hubcloud.example/",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )
        assertEquals("mkv", CastProxyServer.inferExtension(mkvLink))
        assertEquals("video/x-matroska", CastProxyServer.inferMimeType(mkvLink))

        val hlsLink = ExtractorLink(
            source = "Stream",
            name = "HLS 1080p",
            url = "https://cdn.example.com/master.m3u8",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.M3U8
        )
        assertEquals("m3u8", CastProxyServer.inferExtension(hlsLink))
        assertEquals("application/vnd.apple.mpegurl", CastProxyServer.inferMimeType(hlsLink))
    }

    @Test
    fun `CastProxyServer sniffs MKV and MP4 magic bytes accurately`() {
        val mkvBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42)
        val mkvResult = CastProxyServer.sniffContainer(mkvBytes, mkvBytes.size)
        assertEquals("mkv" to "video/x-matroska", mkvResult)

        val mp4Bytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val mp4Result = CastProxyServer.sniffContainer(mp4Bytes, mp4Bytes.size)
        assertEquals("mp4" to "video/mp4", mp4Result)
    }

    @Test
    fun `CastProxyServer converts WebVTT with MM-SS and NOTE blocks to valid SRT`() {
        val vtt = """
            WEBVTT

            NOTE ignore this comment

            01:23.450 --> 01:25.900 align:start position:10%
            Hello world
        """.trimIndent()

        val expected = "1\n00:01:23,450 --> 00:01:25,900\nHello world\n"
        assertEquals(expected, CastProxyServer.ensureSrt(vtt))
    }

    @Test
    fun `SubtitleText honours BOMs declared charsets and CP1252 fallback`() {
        val cp1252 = java.nio.charset.Charset.forName("windows-1252")

        // Legacy SRT files are often CP1252 with no charset header; strict UTF-8 must not win.
        val legacy = "Café déjà vu".toByteArray(cp1252)
        assertEquals("Café déjà vu", SubtitleText.decode(legacy))
        assertEquals(
            "Café déjà vu",
            SubtitleText.decode(legacy, "text/srt; charset=windows-1252"),
        )

        // UTF-8 BOM, UTF-16LE BOM and plain UTF-8 all decode without a stray BOM glyph.
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "héllo".toByteArray(Charsets.UTF_8)
        assertEquals("héllo", SubtitleText.decode(utf8Bom))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "héllo".toByteArray(Charsets.UTF_16LE)
        assertEquals("héllo", SubtitleText.decode(utf16Le))

        assertEquals("Привет", SubtitleText.decode("Привет".toByteArray(Charsets.UTF_8)))
        assertEquals(
            "Привет",
            SubtitleText.decode(
                "Привет".toByteArray(Charsets.UTF_16BE),
                "text/srt; charset=\"utf-16be\"",
            ),
        )
        assertEquals("", SubtitleText.decode(ByteArray(0)))
    }

    @Test
    fun `SubtitleText accepts charset parameters in any case and spacing`() {
        val cp1250 = java.nio.charset.Charset.forName("windows-1250")
        val text = "Příliš žluťoučký kůň úpěl ďábelské ódy"
        val bytes = text.toByteArray(cp1250)

        // Sanity: without the declared charset the CP1250 bytes are not valid UTF-8 and the
        // CP1252 fallback mangles the accents, so these assertions only pass when the header
        // parameter was actually parsed.
        org.junit.Assert.assertNotEquals(text, SubtitleText.decode(bytes))

        assertEquals(text, SubtitleText.decode(bytes, "text/srt; Charset=windows-1250"))
        assertEquals(text, SubtitleText.decode(bytes, "text/srt; CHARSET = \"windows-1250\""))
        assertEquals(text, SubtitleText.decode(bytes, "text/srt;charset = windows-1250; boundary=x"))
        assertEquals(text, SubtitleText.decode(bytes, "text/srt; charset='windows-1250'"))
    }

    @Test
    fun `CastProxyServer separates WebM from Matroska inside a shared EBML header`() {
        fun ebmlHeader(docType: String): ByteArray {
            val prefix = byteArrayOf(
                0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(),
                0x42, 0x86.toByte(), 0x81.toByte(), 0x01,
                0x42, 0xF7.toByte(), 0x81.toByte(), 0x01,
                0x42, 0xF2.toByte(), 0x81.toByte(), 0x04,
                0x42, 0xF3.toByte(), 0x81.toByte(), 0x08,
                0x42, 0x82.toByte(), (0x80 or docType.length).toByte(),
            )
            return prefix + docType.toByteArray(Charsets.US_ASCII)
        }

        val webm = ebmlHeader("webm")
        assertEquals("webm" to "video/webm", CastProxyServer.sniffContainer(webm, webm.size))

        val matroska = ebmlHeader("matroska")
        assertEquals("mkv" to "video/x-matroska", CastProxyServer.sniffContainer(matroska, matroska.size))

        // A truncated head that only carries the shared EBML magic must stay conservative.
        val magicOnly = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte())
        assertEquals("mkv" to "video/x-matroska", CastProxyServer.sniffContainer(magicOnly, magicOnly.size))
    }

    @Test
    fun `rewriteM3u8 tolerates a BOM and CRLF and rewrites every relative route`() {
        val manifest = "\uFEFF#EXTM3U\r\n" +
            "#EXT-X-TARGETDURATION:4\r\n" +
            "#EXTINF:4.0,\r\n" +
            "seg1.ts\r\n" +
            "#EXT-X-ENDLIST\r\n"

        val out = CastProxyServer.rewriteM3u8(manifest, "https://cdn.example.com/hls/live.m3u8", "tok")

        assertTrue(out.startsWith("#EXTM3U"))
        assertTrue(out.contains("/hls/tok/seg?u="))
        assertFalse(out.contains("\r"))
        assertFalse(out.contains("\uFEFF"))
    }

    @Test
    fun `ensureSrt drops WebVTT header blocks and renumbers cues after identifiers`() {
        val webvtt = "\uFEFFWEBVTT - demo\r\n\r\n" +
            "STYLE\r\n::cue { color: red }\r\n\r\n" +
            "REGION\r\nid:fred\r\n\r\n" +
            "NOTE a comment\r\n\r\n" +
            "intro\r\n00:01.000 --> 00:02.500 align:start\r\nHello\r\n\r\n" +
            "00:00:03.000 --> 00:00:04.000\r\nWorld\r\n"

        val srt = CastProxyServer.ensureSrt(webvtt)

        assertTrue(srt.startsWith("1\n00:00:01,000 --> 00:00:02,500\nHello\n"))
        assertTrue(srt.contains("2\n00:00:03,000 --> 00:00:04,000\nWorld"))
        assertFalse(srt.contains("WEBVTT"))
        assertFalse(srt.contains("STYLE"))
        assertFalse(srt.contains("NOTE"))
        assertFalse(srt.contains("intro"))
            // The cue identifier line is not spoken text.
    }

    @Test
    fun `CastLoadStatus treats superseded loads as non failures`() {
        // SUCCESS
        assertFalse(CastLoadStatus.isFailure(0))
        // CANCELED / INTERRUPTED / REPLACED: a newer request owns the session.
        assertFalse(CastLoadStatus.isFailure(2002))
        assertFalse(CastLoadStatus.isFailure(14))
        assertFalse(CastLoadStatus.isFailure(2103))

        // TIMEOUT / NETWORK_ERROR / FAILED / UNKNOWN_ERROR must trigger fallback.
        assertTrue(CastLoadStatus.isFailure(15))
        assertTrue(CastLoadStatus.isFailure(7))
        assertTrue(CastLoadStatus.isFailure(2100))
        assertTrue(CastLoadStatus.isFailure(13))
    }

    @Test
    fun `session eviction prefers idle sessions and keeps active TV reads alive`() {
        val now = 1_000_000L
        // Two sessions: one still being read, one idle for over a minute.
        val mixed = listOf(
            Triple("active", now - 1_000L, now - 60_000L),
            Triple("idle", now - 90_000L, now - 120_000L),
        )
        assertEquals("idle", CastProxyServer.sessionEvictionVictim(mixed, now))

        // All sessions active: evict the least recently used one, never a null.
        val allActive = listOf(
            Triple("oldest-read", now - 20_000L, now - 10_000L),
            Triple("newest-read", now - 1_000L, now - 30_000L),
        )
        assertEquals("oldest-read", CastProxyServer.sessionEvictionVictim(allActive, now))

        // Empty store has nothing to evict.
        assertNull(CastProxyServer.sessionEvictionVictim(emptyList(), now))
    }

    @Test
    fun `header budget rejects oversized counts and byte totals`() {
        assertFalse(CastProxyServer.exceedsHeaderBudget(10, 4_096))
        assertFalse(CastProxyServer.exceedsHeaderBudget(64, 32 * 1024))
        assertTrue(CastProxyServer.exceedsHeaderBudget(65, 1_024))
        assertTrue(CastProxyServer.exceedsHeaderBudget(3, 32 * 1024 + 1))
    }

    @Test
    fun `local playlist detection catches HLS and DASH but not video files`() {
        assertTrue(CastProxyServer.isLocalPlaylist("m3u8"))
        assertTrue(CastProxyServer.isLocalPlaylist("M3U8"))
        assertTrue(CastProxyServer.isLocalPlaylist("m3u"))
        assertTrue(CastProxyServer.isLocalPlaylist("mpd"))
        assertTrue(CastProxyServer.isLocalPlaylist("video.MPD"))
        assertFalse(CastProxyServer.isLocalPlaylist("mp4"))
        assertFalse(CastProxyServer.isLocalPlaylist("mkv"))
        assertFalse(CastProxyServer.isLocalPlaylist(""))
    }
}
