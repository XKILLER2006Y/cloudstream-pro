package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
