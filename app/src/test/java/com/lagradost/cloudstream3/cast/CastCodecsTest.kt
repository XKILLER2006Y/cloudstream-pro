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
}
