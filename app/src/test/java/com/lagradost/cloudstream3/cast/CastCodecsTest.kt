package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastCodecsTest {
    private fun link(
        url: String,
        name: String = "source",
        type: ExtractorLinkType = ExtractorLinkType.VIDEO,
    ) = ExtractorLink(
        source = "test",
        name = name,
        url = url,
        referer = "",
        quality = 1080,
        type = type,
    )

    @Test
    fun `matroska links are known unsupported before the receiver sees them`() {
        assertEquals(false, CastCodecs.linkSupport(link("https://cdn.example/movie.mkv")))
        assertEquals(false, CastCodecs.linkSupport(link("https://cdn.example/play", name = "Movie MKV")))
        assertEquals(false, CastCodecs.linkSupport(link("https://cdn.example/movie.avi")))
    }

    @Test
    fun `streaming manifests are always attempted`() {
        assertEquals(
            true,
            CastCodecs.linkSupport(link("https://cdn.example/master.m3u8", type = ExtractorLinkType.M3U8)),
        )
        assertEquals(
            true,
            CastCodecs.linkSupport(link("https://cdn.example/manifest.mpd", type = ExtractorLinkType.DASH)),
        )
    }

    @Test
    fun `unknown containers stay undecided so the cast is still tried`() {
        assertNull(CastCodecs.linkSupport(link("https://cdn.example/play?id=42")))
        assertNull(CastCodecs.linkSupport(link("https://cdn.example/stream.ts")))
    }

    @Test
    fun `probed containers override an unknown url extension`() {
        val unknown = link("https://cdn.example/download/abc123")
        val mkv = CastProxyServer.StreamProbeResult(
            isPlayable = true,
            supportsRange = true,
            extension = "mkv",
            mimeType = "video/x-matroska",
        )
        val mp4 = mkv.copy(extension = "mp4", mimeType = "video/mp4")
        val hls = mkv.copy(extension = "m3u8", mimeType = "application/vnd.apple.mpegurl")
        assertEquals(false, CastCodecs.probedSupport(unknown, mkv))
        assertEquals(true, CastCodecs.probedSupport(unknown, mp4))
        assertEquals(true, CastCodecs.probedSupport(unknown, hls))
        // Missing probe metadata falls back to the link's declared extension.
        val blankProbe = mkv.copy(extension = "", mimeType = "")
        assertEquals(null, CastCodecs.probedSupport(unknown, blankProbe))
        assertEquals(
            false,
            CastCodecs.probedSupport(link("https://cdn.example/movie.mkv"), blankProbe),
        )
    }
}
