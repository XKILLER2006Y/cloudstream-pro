package com.lagradost.cloudstream3

import androidx.media3.common.MimeTypes
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeAsync
import com.lagradost.cloudstream3.ui.player.PlaybackWarmupPolicy
import com.lagradost.cloudstream3.ui.player.PlayerSubtitleHelper.Companion.toSubtitleMimeType
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.PosDur
import com.lagradost.cloudstream3.utils.DataStoreHelper.fixVisual
import com.lagradost.cloudstream3.utils.HlsPlaylistParser
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.downloader.DownloadRangePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * Comprehensive Edge-Case Verification Suite:
 * Tests boundary conditions, failure modes, concurrency exceptions,
 * stream mathematics, and malformed inputs across all core subsystems.
 */
class EdgeCaseVerificationTest {

    // =========================================================================
    // 1. Downloader HTTP Range Boundary Mathematics
    // =========================================================================

    @Test
    fun downloader_range_boundary_open_ended_stream() {
        assertEquals("bytes=0-", DownloadRangePolicy.rangeHeader(0L, null))
        assertEquals("bytes=1048576-", DownloadRangePolicy.rangeHeader(1048576L, null))
        assertEquals("bytes=50000000-", DownloadRangePolicy.rangeHeader(50000000L, null))
    }

    @Test
    fun downloader_range_boundary_single_byte_chunk() {
        // [0, 1) byte -> exactly 1 byte requested at index 0
        assertEquals("bytes=0-0", DownloadRangePolicy.rangeHeader(0L, 1L))
        // [100, 101) byte -> exactly 1 byte requested at index 100
        assertEquals("bytes=100-100", DownloadRangePolicy.rangeHeader(100L, 101L))
    }

    @Test
    fun downloader_range_boundary_standard_chunks() {
        // 1MB chunk: [0, 1048576) -> bytes 0 to 1048575
        assertEquals("bytes=0-1048575", DownloadRangePolicy.rangeHeader(0L, 1048576L))
        // Next 1MB chunk: [1048576, 2097152) -> bytes 1048576 to 2097151
        assertEquals("bytes=1048576-2097151", DownloadRangePolicy.rangeHeader(1048576L, 2097152L))
        // Arbitrary boundary
        assertEquals("bytes=500-999", DownloadRangePolicy.rangeHeader(500L, 1000L))
    }

    @Test
    fun downloader_range_stop_at_guard_prevents_request_when_exhausted() {
        // Exhausted chunks must not dispatch
        assertFalse(DownloadRangePolicy.shouldDispatch(1000L, 1000L))
        assertFalse(DownloadRangePolicy.shouldDispatch(1050L, 1000L))
        // Active chunks must dispatch
        assertTrue(DownloadRangePolicy.shouldDispatch(999L, 1000L))
        assertTrue(DownloadRangePolicy.shouldDispatch(0L, 1000L))
        assertTrue(DownloadRangePolicy.shouldDispatch(5000L, null))
        // Open-ended range stops only at Long.MAX_VALUE
        assertEquals(Long.MAX_VALUE, DownloadRangePolicy.stopAt(null))
        assertFalse(DownloadRangePolicy.shouldDispatch(Long.MAX_VALUE, null))
    }

    // =========================================================================
    // 2. Next-Episode Pre-Buffer Stream Warmup Trigger Math & Idempotency
    // =========================================================================

    @Test
    fun next_episode_warmup_percentage_calculation_handles_zero_and_negative_duration() {
        assertEquals(0L, PlaybackWarmupPolicy.percentage(0L, 0L))
        assertEquals(0L, PlaybackWarmupPolicy.percentage(5000L, 0L))
        assertEquals(0L, PlaybackWarmupPolicy.percentage(5000L, -1000L))
        assertFalse(PlaybackWarmupPolicy.shouldWarmup(5000L, 0L, isTv = false))
        assertFalse(PlaybackWarmupPolicy.shouldWarmup(5000L, -1000L, isTv = true))
    }

    @Test
    fun next_episode_warmup_percentage_threshold_boundary() {
        val duration = 100_000L // 100 seconds

        // 84.999% -> 84% -> does NOT trigger
        val pos849 = 84_999L
        assertTrue(PlaybackWarmupPolicy.percentage(pos849, duration) < 85L)
        assertFalse(PlaybackWarmupPolicy.shouldWarmup(pos849, duration, isTv = false))

        // Exactly 85.000% -> 85% -> TRIGGERS
        val pos850 = 85_000L
        assertTrue(PlaybackWarmupPolicy.percentage(pos850, duration) >= 85L)
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(pos850, duration, isTv = false))

        // 85.001% -> 85% -> TRIGGERS
        val pos851 = 85_001L
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(pos851, duration, isTv = false))

        // 99.999% -> 99% -> TRIGGERS
        val pos999 = 99_999L
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(pos999, duration, isTv = false))

        // 100.000% -> 100% -> TRIGGERS
        val pos1000 = 100_000L
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(pos1000, duration, isTv = false))

        // Overseek past duration
        val pos1200 = 120_000L
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(pos1200, duration, isTv = false))
    }

    @Test
    fun next_episode_warmup_tv_thresholds_use_early_window() {
        val duration = 100_000L
        // 94% with 6s remaining: TV early-window triggers because >=80% and <=90s left.
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(94_000L, duration, isTv = true))
        // 94% with >90s remaining (long episode): TV requires 95%.
        val longDuration = 1_000_000L
        assertFalse(PlaybackWarmupPolicy.shouldWarmup(500_000L, longDuration, isTv = true))
        assertTrue(PlaybackWarmupPolicy.shouldWarmup(950_000L, longDuration, isTv = true))
        // 79% at the very end still does not trigger on TV.
        assertFalse(PlaybackWarmupPolicy.shouldWarmup(79_900L, duration, isTv = true))
        // Mobile ignores the TV early window and requires 85%.
        assertFalse(PlaybackWarmupPolicy.shouldWarmup(84_000L, duration, isTv = false))
    }

    @Test
    fun next_episode_warmup_idempotency_simulation() {
        var preloadedCount = 0
        var hasPreloadedNextEpisode = false
        val prebufferEnabled = true
        val hasNextEpisode = true
        val duration = 100_000L

        fun onPlaybackTick(position: Long) {
            val shouldWarmup = PlaybackWarmupPolicy.shouldWarmup(
                position = position,
                duration = duration,
                isTv = false,
            )
            if (PlaybackWarmupPolicy.shouldTrigger(
                    prebufferEnabled = prebufferEnabled,
                    shouldWarmup = shouldWarmup,
                    hasPreloadedNextEpisode = hasPreloadedNextEpisode,
                    hasNextEpisode = hasNextEpisode,
                )
            ) {
                hasPreloadedNextEpisode = true
                preloadedCount++
            }
        }

        // Simulating playback ticks advancing across the 85% boundary
        onPlaybackTick(80_000L) // 80% -> no trigger
        assertEquals(0, preloadedCount)

        onPlaybackTick(84_500L) // 84% -> no trigger
        assertEquals(0, preloadedCount)

        onPlaybackTick(85_000L) // 85% -> TRIGGERS ONCE
        assertEquals(1, preloadedCount)

        // Subsequent ticks must NOT fire again
        onPlaybackTick(86_000L)
        onPlaybackTick(90_000L)
        onPlaybackTick(95_000L)
        onPlaybackTick(99_000L)
        assertEquals(1, preloadedCount)

        // Seek backwards to 50% and forward again to 92% -> still 1 (no duplicate warmup in same episode)
        onPlaybackTick(50_000L)
        onPlaybackTick(92_000L)
        assertEquals(1, preloadedCount)

        // Episode transition resets the flag
        hasPreloadedNextEpisode = false
        onPlaybackTick(85_500L) // Triggers once for the new episode
        assertEquals(2, preloadedCount)
    }

    @Test
    fun next_episode_warmup_disabled_when_no_next_episode() {
        var preloadedCount = 0
        var hasPreloadedNextEpisode = false
        val hasNextEpisode = false // Last episode or movie
        val duration = 100_000L

        fun onPlaybackTick(position: Long) {
            val shouldWarmup = PlaybackWarmupPolicy.shouldWarmup(position, duration, isTv = false)
            if (PlaybackWarmupPolicy.shouldTrigger(
                    prebufferEnabled = true,
                    shouldWarmup = shouldWarmup,
                    hasPreloadedNextEpisode = hasPreloadedNextEpisode,
                    hasNextEpisode = hasNextEpisode,
                )
            ) {
                hasPreloadedNextEpisode = true
                preloadedCount++
            }
        }

        onPlaybackTick(90_000L)
        assertEquals(0, preloadedCount)
        assertFalse(
            PlaybackWarmupPolicy.shouldTrigger(
                prebufferEnabled = false,
                shouldWarmup = true,
                hasPreloadedNextEpisode = false,
                hasNextEpisode = true,
            )
        )
    }

    // =========================================================================
    // 3. Structured Coroutine Cancellation & Exception Propagation
    // =========================================================================

    @Test
    fun safe_rethrows_cancellation_exception() {
        var caughtCancellation = false
        try {
            safe {
                throw CancellationException("Simulated job cancellation")
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must be rethrown by safe {}", caughtCancellation)
    }

    @Test
    fun safe_catches_generic_exceptions_and_returns_null() {
        val resultNpe = safe<String> {
            val s: String? = null
            @Suppress("ALWAYS_NULL")
            s!!.length.toString()
        }
        assertNull(resultNpe)

        val resultIae = safe<Int> {
            throw IllegalArgumentException("Invalid state")
        }
        assertNull(resultIae)
    }

    @Test
    fun safeAsync_rethrows_cancellation_exception() = runBlocking {
        var caughtCancellation = false
        try {
            safeAsync {
                throw CancellationException("Simulated async job cancellation")
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must be rethrown by safeAsync {}", caughtCancellation)
    }

    @Test
    fun safeAsync_catches_generic_exceptions_and_returns_null() = runBlocking {
        val result = safeAsync<Int> {
            throw IllegalStateException("Async failure")
        }
        assertNull(result)
    }

    // =========================================================================
    // 4. HLS / M3U8 Master Playlist Parser Edge Cases
    // =========================================================================

    @Test
    fun hls_parser_handles_empty_or_whitespace_input_safely() {
        assertNull(HlsPlaylistParser.parse("https://example.com/master.m3u8", ""))
        assertNull(HlsPlaylistParser.parse("https://example.com/master.m3u8", "   \n\r\t "))
    }

    @Test
    fun hls_parser_handles_media_playlist_without_stream_inf_safely() {
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg0.ts
            #EXTINF:10.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        // HlsPlaylistParser.parse returns null for single media playlists (handled separately by segment loaders)
        assertNull(HlsPlaylistParser.parse("https://example.com/playlist.m3u8", mediaPlaylist))
    }

    @Test
    fun hls_parser_parses_multivariant_playlist_with_various_resolutions() {
        val masterPlaylist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=3840x2160,FRAME-RATE=60.000,CODECS="avc1.640033"
            4k.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,FRAME-RATE=23.976,CODECS="avc1.640028"
            1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2200000,RESOLUTION=1280x720,FRAME-RATE=23.976,CODECS="avc1.4d401f"
            720p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=854x480,FRAME-RATE=23.976,CODECS="avc1.4d401e"
            480p.m3u8
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse("https://example.com/video/master.m3u8", masterPlaylist)
        assertNotNull(parsed)
        val variants = parsed!!.variants
        assertEquals(4, variants.size)

        // Verify highest resolution (4K)
        assertEquals(3840, variants[0].format.width)
        assertEquals(2160, variants[0].format.height)
        assertEquals(8000000, variants[0].format.peakBitrate)

        // Verify 1080p
        assertEquals(1920, variants[1].format.width)
        assertEquals(1080, variants[1].format.height)

        // Verify 720p
        assertEquals(1280, variants[2].format.width)
        assertEquals(720, variants[2].format.height)

        // Verify 480p
        assertEquals(854, variants[3].format.width)
        assertEquals(480, variants[3].format.height)
    }

    @Test
    fun hls_parser_parses_cinematic_anamorphic_aspect_ratios() {
        val anamorphicPlaylist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x804,CODECS="avc1.640028"
            239_aspect.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x536,CODECS="avc1.4d401f"
            720_anamorphic.m3u8
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse("https://example.com/movie/master.m3u8", anamorphicPlaylist)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.variants.size)
        assertEquals(1920, parsed.variants[0].format.width)
        assertEquals(804, parsed.variants[0].format.height)
    }

    // =========================================================================
    // 5. Qualities & Priority Matching Edge Cases
    // =========================================================================

    @Test
    fun qualities_getStringByInt_comprehensive_cases() {
        assertEquals("Auto", Qualities.getStringByInt(0))
        assertEquals("", Qualities.getStringByInt(null))
        assertEquals("", Qualities.getStringByInt(Qualities.Unknown.value))
        assertEquals("4K", Qualities.getStringByInt(Qualities.P2160.value))
        assertEquals("1080p", Qualities.getStringByInt(1080))
        assertEquals("720p", Qualities.getStringByInt(720))
        assertEquals("480p", Qualities.getStringByInt(480))
        assertEquals("360p", Qualities.getStringByInt(360))
        assertEquals("240p", Qualities.getStringByInt(240))
        assertEquals("144p", Qualities.getStringByInt(144))
        assertEquals("1440p", Qualities.getStringByInt(1440))
    }

    @Test
    fun qualities_getStringByIntFull_comprehensive_cases() {
        assertEquals("Auto", Qualities.getStringByIntFull(0))
        assertEquals("Unknown", Qualities.getStringByIntFull(Qualities.Unknown.value))
        assertEquals("4K", Qualities.getStringByIntFull(Qualities.P2160.value))
        assertEquals("1080p", Qualities.getStringByIntFull(1080))
    }

    @Test
    fun closestQuality_boundary_resolution_matching() {
        // Null target
        assertEquals(Qualities.Unknown, QualityDataHelper.closestQuality(null))

        // Exact matches
        assertEquals(Qualities.P1080, QualityDataHelper.closestQuality(1080))
        assertEquals(Qualities.P720, QualityDataHelper.closestQuality(720))
        assertEquals(Qualities.P2160, QualityDataHelper.closestQuality(2160))

        // Slightly off targets (e.g. 1072p, 1088p anamorphic)
        assertEquals(Qualities.P1080, QualityDataHelper.closestQuality(1072))
        assertEquals(Qualities.P1080, QualityDataHelper.closestQuality(1088))

        // 800p is closer to 720p (diff 80) than 1080p (diff 280)
        assertEquals(Qualities.P720, QualityDataHelper.closestQuality(800))

        // 950p is closer to 1080p (diff 130) than 720p (diff 230)
        assertEquals(Qualities.P1080, QualityDataHelper.closestQuality(950))

        // Extreme 8K target snaps to P2160
        assertEquals(Qualities.P2160, QualityDataHelper.closestQuality(4320))
    }

    // =========================================================================
    // 6. DataStore PosDur & Visual Fix Boundary Cases
    // =========================================================================

    @Test
    fun datastore_fixVisual_handles_zero_duration() {
        // When duration is 0 or negative, fixVisual returns PosDur(0, 0) to avoid showing invalid visual state
        val pdZero = PosDur(position = 5000L, duration = 0L)
        val fixedZero = pdZero.fixVisual()
        assertEquals(0L, fixedZero.duration)
        assertEquals(0L, fixedZero.position)

        val pdNeg = PosDur(position = 5000L, duration = -100L)
        val fixedNeg = pdNeg.fixVisual()
        assertEquals(0L, fixedNeg.duration)
        assertEquals(0L, fixedNeg.position)
    }

    @Test
    fun datastore_fixVisual_percentage_snapping_thresholds() {
        // >= 95% snaps to full duration
        val pdNearEnd = PosDur(position = 96000L, duration = 100000L)
        assertEquals(100000L, pdNearEnd.fixVisual().position)

        // Between 1% and 5% snaps to 5% visual marker
        val pdEarly = PosDur(position = 3000L, duration = 100000L)
        assertEquals(5000L, pdEarly.fixVisual().position)

        // <= 1% snaps to 0
        val pdVeryEarly = PosDur(position = 800L, duration = 100000L)
        assertEquals(0L, pdVeryEarly.fixVisual().position)
    }

    @Test
    fun datastore_fixVisual_preserves_valid_duration() {
        val pd = PosDur(position = 3000L, duration = 60000L)
        val fixed = pd.fixVisual()
        assertEquals(60000L, fixed.duration)
        assertEquals(3000L, fixed.position)
    }

    // =========================================================================
    // 7. Subtitle MIME Type and Multi-Extension Edge Cases
    // =========================================================================

    @Test
    fun toSubtitleMimeType_handles_multi_extension_and_complex_urls() {
        val vttForced = "https://example.com/subs/movie.en.forced.vtt?auth=token#t=10"
        assertEquals(MimeTypes.TEXT_VTT, vttForced.toSubtitleMimeType())

        val srtZip = "https://example.com/subs/french.forced.srt?query=abc"
        assertEquals(MimeTypes.APPLICATION_SUBRIP, srtZip.toSubtitleMimeType())

        val assAnime = "https://example.com/anime/op.dialogue.ass?version=2"
        assertEquals(MimeTypes.TEXT_SSA, assAnime.toSubtitleMimeType())

        val unknownUrl = "https://example.com/media/stream.bin"
        assertEquals(MimeTypes.APPLICATION_SUBRIP, unknownUrl.toSubtitleMimeType()) // default fallback
    }

    @Test
    fun splitUrlParameters_handles_extreme_query_strings() {
        // Empty query
        assertTrue(splitUrlParameters("https://example.com/?").isEmpty())

        // Multiple empty ampersands
        val sparseUrl = "https://example.com/?a=1&&&b=2&&"
        val sparseResult = splitUrlParameters(sparseUrl)
        assertEquals("1", sparseResult["a"])
        assertEquals("2", sparseResult["b"])

        // Query with spaces and encoded characters
        val encodedUrl = "https://example.com/?title=My%20Hero%20Academia&season=1%2B2"
        val encodedResult = splitUrlParameters(encodedUrl)
        assertEquals("My Hero Academia", encodedResult["title"])
        assertEquals("1+2", encodedResult["season"])
    }

    // =========================================================================
    // 16. Source Size Parsing & External Player Verification
    // =========================================================================

    @Test
    fun parseSizeInMb_extracts_correct_megabytes() {
        assertEquals(1024, com.lagradost.cloudstream3.ui.player.parseSizeInMb("Torrent 1080p (1.0 GB)"))
        assertEquals(2560, com.lagradost.cloudstream3.ui.player.parseSizeInMb("[RD] 2.5GB 1080p HDR"))
        assertEquals(700, com.lagradost.cloudstream3.ui.player.parseSizeInMb("Movie.Rip.700MB.x264"))
        assertEquals(40960, com.lagradost.cloudstream3.ui.player.parseSizeInMb("40 GiB Remux 2160p"))
        assertNull(com.lagradost.cloudstream3.ui.player.parseSizeInMb("StreamTape 1080p"))
        assertNull(com.lagradost.cloudstream3.ui.player.parseSizeInMb(null))
        assertNull(com.lagradost.cloudstream3.ui.player.parseSizeInMb(""))
    }

    @Test
    fun rexPlayerPackage_metadata_is_correct() {
        val rex = com.lagradost.cloudstream3.actions.temp.RexPlayerPackage()
        assertEquals("xyz.mpv.rex", rex.packageName)
        assertEquals("REX-Player", rex.appName.toString())
    }
}
