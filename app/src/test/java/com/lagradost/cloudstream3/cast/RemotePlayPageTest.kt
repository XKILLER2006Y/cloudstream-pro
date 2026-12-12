package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePlayPageTest {

    private val direct = RemotePlayPage.PageSpec(
        title = "Cowboy Bebop",
        source = "Server 1 \u2022 1080p",
        streamPath = RemotePlayPage.streamPath("abc123", "mkv"),
        mimeType = "video/x-matroska",
        mode = RemotePlayPage.Mode.DIRECT,
    )

    // --- route builders ---

    @Test
    fun `route builders keep the token in place`() {
        assertEquals("/play/abc123", RemotePlayPage.playPath("abc123"))
        assertEquals("/stream/abc123/video.mp4", RemotePlayPage.streamPath("abc123", "mp4"))
        assertEquals("/hls/abc123/playlist.m3u8", RemotePlayPage.hlsPath("abc123"))
        assertEquals("/sub/abc123/2.vtt", RemotePlayPage.subtitlePath("abc123", 2))
        assertEquals("/sub/abc123/0.srt", RemotePlayPage.subtitlePath("abc123", 0, "srt"))
    }

    @Test
    fun `unknown or hostile extensions fall back to mp4`() {
        assertEquals("/stream/t/video.mp4", RemotePlayPage.streamPath("t", "../etc/passwd"))
        assertEquals("/stream/t/video.mp4", RemotePlayPage.streamPath("t", ""))
        assertEquals("/stream/t/video.mkv", RemotePlayPage.streamPath("t", "MKV"))
    }

    // --- direct playback ---

    @Test
    fun `direct page embeds the proxied stream`() {
        val html = RemotePlayPage.build(direct)

        assertTrue(html.startsWith("<!doctype html>"))
        assertTrue(html.contains("<video id=\"v\" controls playsinline autoplay"))
        assertTrue(html.contains("src=\"/stream/abc123/video.mkv\""))
        assertTrue(html.contains("type=\"video/x-matroska\""))
        assertTrue(html.contains("data-hls=\"0\""))
        assertTrue(html.contains("data-unsupported=\"0\""))
        assertFalse(html.contains("class=\"show\""))
    }

    @Test
    fun `title and source are rendered in the header`() {
        val html = RemotePlayPage.build(direct)

        assertTrue(html.contains("<title>Cowboy Bebop - CloudStream</title>"))
        assertTrue(html.contains("<h1>Cowboy Bebop</h1>"))
        assertTrue(html.contains("<span>Server 1 \u2022 1080p</span>"))
    }

    @Test
    fun `blank title falls back to the product name`() {
        val html = RemotePlayPage.build(direct.copy(title = "   ", source = ""))

        assertTrue(html.contains("<title>CloudStream - CloudStream</title>"))
        assertTrue(html.contains("<h1>CloudStream</h1>"))
        assertFalse(html.contains("<span>"))
    }

    // --- HLS and unsupported sources ---

    @Test
    fun `hls page points at the rewritten playlist`() {
        val html = RemotePlayPage.build(
            direct.copy(
                streamPath = RemotePlayPage.hlsPath("token"),
                mimeType = "application/vnd.apple.mpegurl",
                mode = RemotePlayPage.Mode.HLS,
            )
        )

        assertTrue(html.contains("src=\"/hls/token/playlist.m3u8\""))
        assertTrue(html.contains("type=\"application/vnd.apple.mpegurl\""))
        assertTrue(html.contains("data-hls=\"1\""))
        assertTrue(html.contains("data-unsupported=\"0\""))
        assertTrue(html.contains("This browser cannot play HLS directly"))
    }

    @Test
    fun `unsupported page shows the notice and emits no source`() {
        val html = RemotePlayPage.build(
            direct.copy(
                streamPath = RemotePlayPage.streamPath("token", "mpd"),
                mode = RemotePlayPage.Mode.UNSUPPORTED,
            )
        )

        assertFalse(html.contains("<source"))
        assertTrue(html.contains("class=\"show\""))
        assertTrue(html.contains("data-unsupported=\"1\""))
        assertTrue(html.contains("DASH manifest"))
        assertFalse(html.contains("/stream/token/video.mp4"))
    }

    // --- subtitles ---

    @Test
    fun `subtitle tracks carry label language and sidecar path`() {
        val html = RemotePlayPage.build(
            direct.copy(
                subtitles = listOf(
                    RemotePlayPage.SubtitleTrack("English", "en", "/sub/abc123/0.vtt"),
                    RemotePlayPage.SubtitleTrack("Signs", null, "/sub/abc123/1.vtt"),
                )
            )
        )

        assertTrue(html.contains("kind=\"subtitles\" label=\"English\" srclang=\"en\" src=\"/sub/abc123/0.vtt\""))
        assertTrue(html.contains("kind=\"subtitles\" label=\"Signs\" src=\"/sub/abc123/1.vtt\""))
        assertFalse(html.contains("srclang=\"\""))
    }

    @Test
    fun `blank subtitle labels and languages are cleaned`() {
        val html = RemotePlayPage.build(
            direct.copy(
                subtitles = listOf(RemotePlayPage.SubtitleTrack("  ", "  ", "/sub/abc123/0.vtt"))
            )
        )

        assertTrue(html.contains("label=\"Subtitle\""))
        assertFalse(html.contains("srclang"))
    }

    // --- escaping ---

    @Test
    fun `markup in titles and labels is escaped`() {
        val html = RemotePlayPage.build(
            direct.copy(
                title = "Tom & \"Jerry\" <script>alert('x')</script>",
                source = "a < b",
                subtitles = listOf(
                    RemotePlayPage.SubtitleTrack("<b>Bold</b>", "en", "/sub/abc123/0.vtt")
                ),
            )
        )

        assertFalse(html.contains("<script>alert"))
        assertTrue(html.contains("Tom &amp; &quot;Jerry&quot; &lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;"))
        assertTrue(html.contains("<span>a &lt; b</span>"))
        assertTrue(html.contains("label=\"&lt;b&gt;Bold&lt;/b&gt;\""))
    }

    @Test
    fun `attribute quoting is escaped in the stream path`() {
        val html = RemotePlayPage.build(
            direct.copy(streamPath = "/stream/t/video.mp4?x=\"><img src=x>")
        )

        assertTrue(html.contains("src=\"/stream/t/video.mp4?x=&quot;&gt;&lt;img src=x&gt;\""))
        assertFalse(html.contains("<img src=x>"))
    }

    @Test
    fun `escapeHtml handles every reserved character`() {
        assertEquals(
            "&amp;&lt;&gt;&quot;&#39;",
            RemotePlayPage.escapeHtml("&<>\"'"),
        )
        assertEquals("plain text", RemotePlayPage.escapeHtml("plain text"))
    }

    @Test
    fun `page declares a dark color scheme and viewport`() {
        val html = RemotePlayPage.build(direct)

        assertTrue(html.contains("name=\"viewport\""))
        assertTrue(html.contains("color-scheme:dark"))
        assertTrue(html.contains("playsinline"))
    }
}
