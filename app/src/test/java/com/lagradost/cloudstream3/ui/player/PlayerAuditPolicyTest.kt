package com.lagradost.cloudstream3.ui.player

import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.HlsPlaylistParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the JVM-testable pieces of the player/cast audit batch: log redaction (PL-01),
 * device-side playback error classification (PL-04), link-type promotion copies (PL-03) and
 * malformed HLS attribute parsing (XC-17).
 */
class PlayerAuditPolicyTest {

    // PL-01: PlayerLogRedaction

    @Test
    fun redactUrl_strips_query_fragment_and_userinfo() {
        assertEquals(
            "https://cdn.example.com/show/ep1.m3u8",
            PlayerLogRedaction.redactUrl(
                "https://user:secret@cdn.example.com/show/ep1.m3u8?token=abc#frag"
            )
        )
        assertEquals(
            "https://example.com",
            PlayerLogRedaction.redactUrl("https://example.com/?token=abc")
        )
    }

    @Test
    fun redactUrl_handles_blank_and_opaque_values() {
        assertEquals("none", PlayerLogRedaction.redactUrl(null))
        assertEquals("none", PlayerLogRedaction.redactUrl("  "))
        val long = "not-a-url-" + "x".repeat(300)
        val redacted = PlayerLogRedaction.redactUrl(long)
        assertTrue(redacted.length <= 163)
        assertFalse(redacted.contains("x".repeat(200)))
    }

    @Test
    fun headerNames_never_include_header_values() {
        val headers = mapOf(
            "Authorization" to "Bearer super-secret",
            "Cookie" to "session=secret",
            "Referer" to "https://example.com/?token=secret",
        )
        val names = PlayerLogRedaction.headerNames(headers)
        assertEquals("Authorization,Cookie,Referer", names)
        assertFalse(names.contains("secret"))
        assertFalse(names.contains("Bearer"))
        assertEquals("none", PlayerLogRedaction.headerNames(null))
        assertEquals("none", PlayerLogRedaction.headerNames(mapOf(" " to "x")))
    }

    @Test
    fun describeLink_keeps_metadata_but_no_url() {
        assertEquals(
            "source/name/M3U8",
            PlayerLogRedaction.describeLink("source", "name", "M3U8")
        )
        assertEquals("none", PlayerLogRedaction.describeLink("", null, " "))
    }

    // PL-04: PlaybackErrorClassifier

    @Test
    fun deviceSideErrorCodes_cover_decoder_audio_and_drm() {
        assertTrue(PlaybackErrorClassifier.isDeviceSideErrorCode(4003))
        assertTrue(PlaybackErrorClassifier.isDeviceSideErrorCode(5001))
        assertTrue(PlaybackErrorClassifier.isDeviceSideErrorCode(6000))
    }

    @Test
    fun network_and_source_errorCodes_are_not_device_side() {
        assertFalse(PlaybackErrorClassifier.isDeviceSideErrorCode(1001))
        assertFalse(PlaybackErrorClassifier.isDeviceSideErrorCode(2001))
        assertFalse(PlaybackErrorClassifier.isDeviceSideErrorCode(3001))
    }

    @Test
    fun deviceCause_tokens_are_device_side_only() {
        assertTrue(
            PlaybackErrorClassifier.isDeviceSideErrorCode(1000, "android.media.MediaCodec\$CodecException")
        )
        assertTrue(
            PlaybackErrorClassifier.isDeviceSideErrorCode(1000, "androidx.media3.exoplayer.audio.AudioSink")
        )
        assertFalse(
            PlaybackErrorClassifier.isDeviceSideErrorCode(1000, "java.net.SocketTimeoutException")
        )
    }

    @Test
    fun playbackException_classification_uses_errorCode_and_cause() {
        val decodeFailure = PlaybackException("decode", null, 4003)
        assertTrue(PlaybackErrorClassifier.isDeviceSideError(decodeFailure))

        val networkFailure = PlaybackException("timeout", java.net.SocketTimeoutException(), 2001)
        assertFalse(PlaybackErrorClassifier.isDeviceSideError(networkFailure))
    }

    // PL-03: PlayerLinkTypePolicy

    @Test
    fun promotion_uses_path_suffix_only() {
        assertEquals(
            ExtractorLinkType.M3U8,
            PlayerLinkTypePolicy.promotedType(
                ExtractorLinkType.VIDEO,
                "https://cdn.example.com/show/master.m3u8?redirect=other.mpd"
            )
        )
        assertEquals(
            ExtractorLinkType.DASH,
            PlayerLinkTypePolicy.promotedType(
                ExtractorLinkType.VIDEO,
                "https://cdn.example.com/show/manifest.mpd"
            )
        )
        // Query parameters must not promote a generic stream.
        assertEquals(
            ExtractorLinkType.VIDEO,
            PlayerLinkTypePolicy.promotedType(
                ExtractorLinkType.VIDEO,
                "https://cdn.example.com/video.mp4?token=abc.m3u8"
            )
        )
        assertEquals(
            ExtractorLinkType.M3U8,
            PlayerLinkTypePolicy.promotedType(
                ExtractorLinkType.M3U8,
                "https://cdn.example.com/show/manifest.mpd"
            )
        )
    }

    @Test
    fun copyWithPlaybackType_does_not_mutate_shared_link() {
        @Suppress("DEPRECATION")
        val original = ExtractorLink(
            source = "Provider",
            name = "1080p",
            url = "https://cdn.example.com/ep1",
            referer = "https://example.com",
            quality = 1080,
            headers = mapOf("Authorization" to "Bearer token"),
            type = ExtractorLinkType.VIDEO,
        )
        val copy = original.copyWithPlaybackType(ExtractorLinkType.M3U8)

        assertEquals(ExtractorLinkType.VIDEO, original.type)
        assertEquals(ExtractorLinkType.M3U8, copy.type)
        assertEquals(original.url, copy.url)
        assertEquals(original.headers, copy.headers)
        assertEquals(original.source, copy.source)
        assertEquals(original.quality, copy.quality)
        assertTrue(original !== copy)
    }

    // XC-17: HlsPlaylistParser malformed attributes

    @Test
    fun hls_parser_handles_overflowing_and_malformed_attributes() {
        val masterPlaylist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=99999999999999999999,AVERAGE-BANDWIDTH=99999999999999999999,RESOLUTION=1920x1080
            overflow-bandwidth.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1920x99999999999999
            overflow-resolution.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1920
            missing-x.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=0x0
            zero-resolution.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            healthy.m3u8
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse("https://example.com/master.m3u8", masterPlaylist)
        assertNotNull(parsed)
        val variants = parsed!!.variants
        assertEquals(5, variants.size)

        // Overflowing bitrate is rejected as NO_VALUE instead of throwing NumberFormatException.
        assertEquals(Format.NO_VALUE, variants[0].format.peakBitrate)
        assertEquals(Format.NO_VALUE, variants[0].format.averageBitrate)
        assertEquals(1920, variants[0].format.width)

        // Malformed/overflowing resolutions must not crash or produce bogus sizes.
        assertEquals(Format.NO_VALUE, variants[1].format.width)
        assertEquals(Format.NO_VALUE, variants[1].format.height)
        assertEquals(Format.NO_VALUE, variants[2].format.width)
        assertEquals(Format.NO_VALUE, variants[2].format.height)
        assertEquals(Format.NO_VALUE, variants[3].format.width)
        assertEquals(Format.NO_VALUE, variants[3].format.height)

        // Valid entries in the same playlist are unaffected.
        assertEquals(1280, variants[4].format.width)
        assertEquals(720, variants[4].format.height)
        assertEquals(2_000_000, variants[4].format.peakBitrate)
    }
}
