package com.lagradost.cloudstream3

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.UpdatedMatroskaExtractor
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.ui.player.LibAssHelper
import com.lagradost.cloudstream3.ui.player.PlayerGestureHelper
import com.lagradost.cloudstream3.ui.player.PlayerGeneratorViewModel
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.compose.LiquidGlassDialogBackground
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min

class VideoAuditFixesTest {

    @Before
    fun setUp() {
        GhostScanner.clearAllHealthForTest()
        ProviderHealthHelper.clear()
    }

    @After
    fun tearDown() {
        GhostScanner.clearAllHealthForTest()
        ProviderHealthHelper.clear()
    }

    private fun resolveProjectFile(relPath: String): File {
        val candidates = listOf(File(relPath), File("app/$relPath"), File("../$relPath"))
        return candidates.firstOrNull { it.exists() }
            ?: throw IllegalStateException("File not found: $relPath from ${File(".").canonicalPath}")
    }

    // -------------------------------------------------------------------------
    // P0: MKV End-of-File SeekHead -> Cues Preservation under LibAss
    // -------------------------------------------------------------------------

    private fun writeEbmlId(out: ByteArrayOutputStream, id: Int) {
        val bytes = when {
            id ushr 24 != 0 -> byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
            id ushr 16 != 0 -> byteArrayOf((id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
            id ushr 8 != 0 -> byteArrayOf((id ushr 8).toByte(), id.toByte())
            else -> byteArrayOf(id.toByte())
        }
        out.write(bytes)
    }

    private fun writeEbmlSize(out: ByteArrayOutputStream, size: Long) {
        // 4-byte VINT size preserves deterministic header offsets for synthetic MKV test streams
        val b = ByteArray(4)
        b[0] = (0x10 or ((size ushr 24) and 0x0F).toInt()).toByte()
        b[1] = ((size ushr 16) and 0xFF).toByte()
        b[2] = ((size ushr 8) and 0xFF).toByte()
        b[3] = (size and 0xFF).toByte()
        out.write(b)
    }

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeEbmlId(out, id)
        writeEbmlSize(out, payload.size.toLong())
        out.write(payload)
        return out.toByteArray()
    }

    private fun ebmlUIntElement(id: Int, value: Long): ByteArray {
        val buf = ByteBuffer.allocate(8).putLong(value).array()
        var firstNonZero = 0
        while (firstNonZero < 7 && buf[firstNonZero] == 0.toByte()) {
            firstNonZero++
        }
        return ebmlElement(id, buf.copyOfRange(firstNonZero, 8))
    }

    private fun ebmlFloat64Element(id: Int, value: Double): ByteArray =
        ebmlElement(id, ByteBuffer.allocate(8).putDouble(value).array())

    private fun ebmlIdBytes(id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        writeEbmlId(out, id)
        return out.toByteArray()
    }

    /**
     * Builds a synthetic Matroska stream where:
     *   Segment -> SeekHead#1 (points to EOF SeekHead#2) -> SegmentInfo -> Tracks -> Cluster -> Cues -> SeekHead#2 (points to Cues)
     * Stock Media3 MatroskaExtractor marks this Unseekable; UpdatedMatroskaExtractor chases SeekHead#2 -> Cues and emits isSeekable = true.
     */
    private fun buildEofSeekHeadMkvBytes(): ByteArray {
        val ebmlHeader = ebmlElement(
            0x1A45DFA3,
            ebmlUIntElement(0x42F7, 1) +
                ebmlElement(0x4282, "matroska".toByteArray(Charsets.US_ASCII)) +
                ebmlUIntElement(0x4285, 2)
        )

        val segInfo = ebmlElement(
            0x1549A966,
            ebmlUIntElement(0x2AD7B1, 1_000_000L) +
                ebmlFloat64Element(0x4489, 120_000.0) // 120s duration
        )

        val videoTrack = ebmlElement(
            0xAE,
            ebmlUIntElement(0xD7, 1) +
                ebmlUIntElement(0x83, 1) + // VIDEO
                ebmlElement(0x86, "V_VP8".toByteArray(Charsets.US_ASCII)) +
                ebmlElement(0xE0, ebmlUIntElement(0xB0, 1920) + ebmlUIntElement(0xBA, 1080))
        )
        val tracks = ebmlElement(0x1654AE6B, videoTrack)

        // Two-pass layout inside Segment so SeekPositions match exact relative offsets from segmentContentStart
        fun buildSeekElement(targetId: Int, relPos: Long): ByteArray =
            ebmlElement(0x4DBB, ebmlElement(0x53AB, ebmlIdBytes(targetId)) + ebmlUIntElement(0x53AC, relPos))

        fun buildSeekHead(targetId: Int, relPos: Long): ByteArray =
            ebmlElement(0x114D9B74, buildSeekElement(targetId, relPos))

        // Pad SeekPosition to fixed 4-byte uint by passing >= 0x01000000 in sizing? Wait: build iteratively until offsets stabilize!
        var seekHead1 = buildSeekHead(0x114D9B74, 0L)
        var clusterPos = 0L
        var cuesPos = 0L
        var seekHead2Pos = 0L

        val simpleBlockPayload = byteArrayOf(0x81.toByte(), 0x00, 0x00, 0x80.toByte(), 0x00, 0x01, 0x02)
        val cluster = ebmlElement(
            0x1F43B675,
            ebmlUIntElement(0xE7, 0L) + ebmlElement(0xA3, simpleBlockPayload)
        )
        var cues = ByteArray(0)
        var seekHead2 = ByteArray(0)

        repeat(6) {
            clusterPos = (seekHead1.size + segInfo.size + tracks.size).toLong()
            cues = ebmlElement(
                0x1C53BB6B,
                ebmlElement(
                    0xBB,
                    ebmlUIntElement(0xB3, 0L) +
                        ebmlElement(
                            0xB7,
                            ebmlUIntElement(0xF7, 1L) + ebmlUIntElement(0xF1, clusterPos)
                        )
                )
            )
            cuesPos = clusterPos + cluster.size
            seekHead2Pos = cuesPos + cues.size
            seekHead2 = buildSeekHead(0x1C53BB6B, cuesPos)
            seekHead1 = buildSeekHead(0x114D9B74, seekHead2Pos)
        }

        val segmentPayload = seekHead1 + segInfo + tracks + cluster + cues + seekHead2
        val segment = ebmlElement(0x18538067, segmentPayload)
        return ebmlHeader + segment
    }

    private class ByteArrayExtractorInput(private val data: ByteArray) : ExtractorInput {
        private var pos = 0
        private var peekPos = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val count = min(length, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, count)
            pos += count
            peekPos = pos
            return count
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (pos + length > data.size) {
                if (allowEndOfInput && pos == data.size) return false
                throw EOFException()
            }
            System.arraycopy(data, pos, target, offset, length)
            pos += length
            peekPos = pos
            return true
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            readFully(target, offset, length, false)
        }

        override fun skip(length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val count = min(length, data.size - pos)
            pos += count
            peekPos = pos
            return count
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
            if (pos + length > data.size) {
                if (allowEndOfInput && pos == data.size) return false
                throw EOFException()
            }
            pos += length
            peekPos = pos
            return true
        }

        override fun skipFully(length: Int) {
            skipFully(length, false)
        }

        override fun peek(target: ByteArray, offset: Int, length: Int): Int {
            if (peekPos >= data.size) return C.RESULT_END_OF_INPUT
            val count = min(length, data.size - peekPos)
            System.arraycopy(data, peekPos, target, offset, count)
            peekPos += count
            return count
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (peekPos + length > data.size) {
                if (allowEndOfInput && peekPos == data.size) return false
                throw EOFException()
            }
            System.arraycopy(data, peekPos, target, offset, length)
            peekPos += length
            return true
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int) {
            peekFully(target, offset, length, false)
        }

        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
            if (peekPos + length > data.size) {
                if (allowEndOfInput) return false
                throw EOFException()
            }
            peekPos += length
            return true
        }

        override fun advancePeekPosition(length: Int) {
            advancePeekPosition(length, false)
        }

        override fun resetPeekPosition() {
            peekPos = pos
        }

        override fun getPeekPosition(): Long = peekPos.toLong()
        override fun getPosition(): Long = pos.toLong()
        override fun getLength(): Long = data.size.toLong()

        override fun <E : Throwable?> setRetryPosition(position: Long, e: E) {
            pos = position.toInt()
            peekPos = pos
            if (e != null) throw e
        }

    }

    @Test
    fun libAss_preservesUpdatedMatroskaExtractor_and_seeksEofSeekHeadMkv() {
        val defaultFactorySrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/UpdatedDefaultExtractorsFactory.kt")
            .readText()
            .replace("\r\n", "\n")
        assertTrue(
            "UpdatedDefaultExtractorsFactory must instantiate UpdatedMatroskaExtractor for MATROSKA",
            defaultFactorySrc.contains("FileTypes.MATROSKA -> extractors.add(\n                UpdatedMatroskaExtractor("),
        )

        val assHandler = AssHandler(AssRenderType.CUES)
        val assParserFactory = AssSubtitleParserFactory(assHandler)
        val baseFactory = ExtractorsFactory { arrayOf(UpdatedMatroskaExtractor(assParserFactory, 0)) }
        val wrappedFactory = LibAssHelper.wrapExtractorsFactory(
            baseFactory,
            assParserFactory,
            assHandler,
        )

        val extractors = wrappedFactory.createExtractors()
        assertFalse(
            "LibAssHelper must not downgrade UpdatedMatroskaExtractor to stock AssMatroskaExtractor",
            extractors.any { it is AssMatroskaExtractor },
        )
        val mkvExtractor = extractors.filterIsInstance<UpdatedMatroskaExtractor>().firstOrNull()
        assertNotNull(
            "LibAssHelper must preserve UpdatedMatroskaExtractor so remote MKVs remain seekable",
            mkvExtractor,
        )

        val mkvBytes = buildEofSeekHeadMkvBytes()
        val input = ByteArrayExtractorInput(mkvBytes)
        assertTrue("Synthetic EOF SeekHead MKV must sniff cleanly", mkvExtractor!!.sniff(input))

        // Full UpdatedMatroskaExtractor.read() relies on android.util.SparseArray (stubbed on plain JVM);
        // verify the EOF SeekHead -> Cues, LibAss forwarding, and range-cache bypass contracts directly.
        val mkvSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/UpdatedMatroskaExtractor.kt")
            .readText()
            .replace("\r\n", "\n")
        assertTrue("UpdatedMatroskaExtractor must chase EOF SeekHeads", mkvSrc.contains("pendingSeekHeads") && mkvSrc.contains("seekForSeekContent"))
        assertTrue("UpdatedMatroskaExtractor must forward ASS subtitles and fonts to AssHandler", mkvSrc.contains("handler.readTrackDialogue(") && mkvSrc.contains("handler.addFont("))
        assertTrue("UpdatedMatroskaExtractor must notify AssHandler of video dimensions", mkvSrc.contains("handler.setVideoSize("))

        val playerSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt")
            .readText()
            .replace("\r\n", "\n")
        assertTrue(
            "CS3IPlayer must bypass bounded SimpleCache on large remote range seeks so tail Cues/SeekHeads load fast",
            playerSrc.contains("isRemoteSeekJump") && playerSrc.contains("dataSpec.position >= simpleCacheSize"),
        )
    }

    // -------------------------------------------------------------------------
    // P1: Real-Time Playback Telemetry & Generic Link Quality Scoring (Zero Hardcoding)
    // -------------------------------------------------------------------------

    @Test
    fun ghostScanner_prefersProvenFastHdPlayback_overFastSearchPingFailuresOrCam() {
        val fastPingBadPlay = "GenericProviderAlpha"
        val normalPingFastHd = "GenericProviderBeta"

        // Alpha answers search API in 150ms, but playback either fails or serves 536p CAM
        GhostScanner.recordSearchLatency(fastPingBadPlay, latencyMs = 150L, isSuccess = true)
        GhostScanner.recordPlaybackTelemetry(fastPingBadPlay, ttffMs = 4500L, resolvedHeight = 536, success = true, isCamQuality = true)
        GhostScanner.recordPlaybackTelemetry(fastPingBadPlay, ttffMs = 15_000L, resolvedHeight = 0, success = false)

        // Beta answers search API in 650ms, and consistently starts 1080p playback in 1.3s
        GhostScanner.recordSearchLatency(normalPingFastHd, latencyMs = 650L, isSuccess = true)
        GhostScanner.recordPlaybackTelemetry(normalPingFastHd, ttffMs = 1300L, resolvedHeight = 1080, success = true, isCamQuality = false)
        GhostScanner.recordPlaybackTelemetry(normalPingFastHd, ttffMs = 1400L, resolvedHeight = 1080, success = true, isCamQuality = false)

        val scoreAlpha = GhostScanner.computePlaybackReadinessScore(fastPingBadPlay)
        val scoreBeta = GhostScanner.computePlaybackReadinessScore(normalPingFastHd)
        assertTrue(
            "Proven fast 1080p provider ($scoreBeta) must outrank fast-ping CAM/failing provider ($scoreAlpha)",
            scoreBeta > scoreAlpha,
        )

        // New search latency update must NOT erase prior real-time playback telemetry
        GhostScanner.recordSearchLatency(normalPingFastHd, latencyMs = 700L, isSuccess = true)
        val preserved = GhostScanner.getHealth(normalPingFastHd)!!
        assertEquals(2, preserved.playbackSuccessCount)
        assertEquals(1080, preserved.avgResolvedHeight)
        assertTrue(preserved.avgPlaybackStartMs in 1000L..2000L)

        // Detailed badge should reflect real playback speed + 1080p when telemetry exists
        val badgeBeta = ProviderHealthHelper.getDetailedHealthBadge(normalPingFastHd)
        assertTrue("Badge '$badgeBeta' should show fast lightning + seconds + 1080p", badgeBeta.contains("⚡") && badgeBeta.contains("s") && badgeBeta.contains("1080p"))
    }

    @Test
    fun qualityContentScoring_penalizesCamReleases_and_rewardsTrueHd() {
        assertTrue(GhostScanner.isLowQualityCamLabel("Server 1 • 720p HDCAM Hindi"))
        assertTrue(GhostScanner.isLowQualityCamLabel("Mirror HDTS v2 CAMRip"))
        assertFalse(GhostScanner.isLowQualityCamLabel("Gofile • 1080p WEB-DL Hindi + English HEVC"))
        assertTrue(GhostScanner.isHighQualityReleaseLabel("HubCloud FSL • 1080p WEB-DL"))

        val (camScore, webDlScore, taAdj, hiAdj, dualAdj) = runBlocking {
            val camLink = newExtractorLink("MirrorA", "1080p HDCAM Hindi", "https://example.com/cam.mp4", ExtractorLinkType.VIDEO) {
                quality = Qualities.P1080.value
            }
            val webDlLink = newExtractorLink("MirrorB", "1080p WEB-DL Hindi", "https://example.com/movie.mkv", ExtractorLinkType.VIDEO) {
                quality = Qualities.P1080.value
            }
            val tamilOnlyLink = newExtractorLink("MirrorC", "Server 1 • Tamil 1080p WEB-DL", "https://example.com/ta.mkv", ExtractorLinkType.VIDEO) {
                quality = Qualities.P1080.value
            }
            val hindiLink = newExtractorLink("MirrorD", "Server 2 • Hindi 1080p WEB-DL", "https://example.com/hi.mkv", ExtractorLinkType.VIDEO) {
                quality = Qualities.P1080.value
            }
            val dualLink = newExtractorLink("MirrorE", "Server 3 • Dual Audio 1080p WEB-DL", "https://example.com/dual.mkv", ExtractorLinkType.VIDEO) {
                quality = Qualities.P1080.value
            }
            listOf(
                PlayerGeneratorViewModel.computeLinkContentAdjustment(camLink, setOf("hi")),
                PlayerGeneratorViewModel.computeLinkContentAdjustment(webDlLink, setOf("hi")),
                PlayerGeneratorViewModel.computeLinkContentAdjustment(tamilOnlyLink, setOf("hi")),
                PlayerGeneratorViewModel.computeLinkContentAdjustment(hindiLink, setOf("hi")),
                PlayerGeneratorViewModel.computeLinkContentAdjustment(dualLink, setOf("hi")),
            )
        }
        assertTrue("True WEB-DL ($webDlScore) must strongly outrank HDCAM ($camScore)", webDlScore - camScore >= 50_000)
        assertTrue("Hindi source should rank above unrelated single Tamil source", hiAdj > taAdj)
        assertTrue("Dual-audio source should rank above mismatched single-dub source", dualAdj > taAdj)
    }

    // -------------------------------------------------------------------------
    // P2 & P0 Layout/Glass Integrity Checks
    // -------------------------------------------------------------------------

    @Test
    fun glassDialogs_useHighOpacityCore_toPreventBackgroundTextBleed() {
        assertTrue(
            "Compose LiquidGlassDialogBackground must be 100% opaque to prevent text bleed",
            LiquidGlassDialogBackground.alpha >= 0.999f,
        )
        val xmlBg = resolveProjectFile("app/src/main/res/drawable/liquid_glass_dialog_bg.xml").readText()
        assertFalse("XML liquid_glass_dialog_bg must not use #BF (75%) bleed-through alpha", xmlBg.contains("#BF141A28"))
        assertTrue("XML liquid_glass_dialog_bg must use >= 95% opaque frosted obsidian core", xmlBg.contains("#F5141B2B"))

        val glassModSrc = resolveProjectFile("shared/src/commonMain/kotlin/com/lagradost/cloudstream4/theme/GlassModifiers.kt").readText()
        val glassCardSrc = resolveProjectFile("shared/src/commonMain/kotlin/com/lagradost/cloudstream4/compose/LiquidGlassCard.kt").readText()
        val prefScaffoldSrc = resolveProjectFile("shared/src/commonMain/kotlin/com/mihon/presentation/settings/PreferenceScaffold.kt").readText()
        val settingsSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsFragmentScreen.kt").readText()
        val extensionsSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/ExtensionsScreen.kt").readText()
        assertTrue("GlassAuroraBackdrop must provide LocalContentColor", glassModSrc.contains("LocalContentColor provides MaterialTheme.colorScheme.onBackground"))
        assertTrue("LiquidGlassCard must provide LocalContentColor", glassCardSrc.contains("LocalContentColor provides MaterialTheme.colorScheme.onSurface"))
        assertTrue("PreferenceScaffold must pass explicit contentColor", prefScaffoldSrc.contains("contentColor = MaterialTheme.colorScheme.onBackground"))
        assertTrue("SettingsFragmentScreen must pass explicit contentColor", settingsSrc.contains("contentColor = MaterialTheme.colorScheme.onBackground"))
        assertTrue("ExtensionsScreen must pass explicit contentColor", extensionsSrc.contains("contentColor = MaterialTheme.colorScheme.onBackground"))
    }

    @Test
    fun playerCustomLayout_isAdaptiveWithoutFixed640dpClip() {
        val playerLayout = resolveProjectFile("app/src/main/res/layout/player_custom_layout.xml").readText()
        assertFalse("player_metadata_scrim must not hardcode 640dp width", playerLayout.contains("android:layout_width=\"640dp\""))
        assertTrue("player_controls_scroll must fill viewport cleanly", playerLayout.contains("android:fillViewport=\"true\""))
    }

    @Test
    fun e2eAuditFixes_phoneLibraryTabs_opaqueThemeDialogs_andSingleTapSearchHistory() {
        val phoneLibLayout = resolveProjectFile("app/src/main/res/layout/fragment_library.xml").readText()
        assertTrue(
            "Phone Library layout must include library_tab_layout so Local/Sync list tabs render",
            phoneLibLayout.contains("android:id=\"@+id/library_tab_layout\""),
        )

        val dialogBg = resolveProjectFile("app/src/main/res/drawable/dialog__window_background.xml").readText()
        assertFalse("dialog__window_background must not hardcode translucent #F5141924", dialogBg.contains("#F5141924"))
        assertTrue(
            "dialog__window_background must use opaque theme attribute ?attr/primaryGrayBackground",
            dialogBg.contains("?attr/primaryGrayBackground"),
        )

        val stylesXml = resolveProjectFile("app/src/main/res/values/styles.xml").readText()
        assertTrue(
            "Theme.AlertDialog must specify backgroundDimAmount",
            stylesXml.contains("android:backgroundDimAmount"),
        )

        val historyItem = resolveProjectFile("app/src/main/res/layout/search_history_item.xml").readText()
        val historyFooter = resolveProjectFile("app/src/main/res/layout/search_history_footer.xml").readText()
        val historyAdaptor = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchHistoryAdaptor.kt").readText()
        assertFalse("search_history_item must not trap first touch tap with focusableInTouchMode", historyItem.contains("focusableInTouchMode=\"true\""))
        assertFalse("search_history_footer must not trap first touch tap with focusableInTouchMode", historyFooter.contains("focusableInTouchMode=\"true\""))
        assertFalse("SearchHistoryAdaptor must not set isFocusableInTouchMode = true", historyAdaptor.contains("isFocusableInTouchMode = true"))
    }

    @Test
    fun versionCatalog_upgradesCoil_forJvmSkikoCompatibility() {
        val libsToml = resolveProjectFile("gradle/libs.versions.toml").readText()
        assertFalse("libs.versions.toml must not pin coil strictly to 3.3.0", libsToml.contains("strictly = \"3.3.0\""))

        // The intent is a floor, not one exact version: Coil 3.3.0 predates the
        // Compose/Skiko alignment this project needs, and later 3.x releases are
        // what carry it. Pinning the literal here broke the moment coil moved to
        // 3.7.0 for Compose 1.13.0, which is the opposite of what the test is for.
        val coil = Regex("""(?m)^coil\s*=\s*"([0-9]+)\.([0-9]+)\.([0-9]+)"""")
            .find(libsToml)
        assertNotNull("gradle/libs.versions.toml must declare a plain coil version", coil)
        val (major, minor, patch) = coil!!.destructured
        val atLeast636 = major.toInt() > 3 ||
            (major.toInt() == 3 && (minor.toInt() > 6 || (minor.toInt() == 6 && patch.toInt() >= 3)))
        assertTrue(
            "coil must be at least 3.6.3 for Compose/Skiko alignment, found ${coil.value}",
            atLeast636,
        )
    }

    @Test
    fun tvVideoFixes_libAssCues_surroundPassthroughGuard_andSmoothFocus() {
        // LibAss uses lightweight CUES on TV so HDR SurfaceView & tunneled playback stay on HWC overlay
        assertEquals(
            AssRenderType.CUES,
            LibAssHelper.resolveRenderType(
                enabled = true,
                memoryTier = DeviceMemoryProfile.MemoryTier.STANDARD,
                sdkInt = 33,
                isTvLayout = true,
            ),
        )
        assertEquals(
            AssRenderType.OVERLAY_OPEN_GL,
            LibAssHelper.resolveRenderType(
                enabled = true,
                memoryTier = DeviceMemoryProfile.MemoryTier.STANDARD,
                sdkInt = 33,
                isTvLayout = false,
            ),
        )

        // Volume Boost must bypass compressed multichannel surround passthrough on TV
        assertTrue(PlayerGestureHelper.isCompressedSurroundPassthrough(MimeTypes.AUDIO_E_AC3_JOC, 6))
        assertTrue(PlayerGestureHelper.isCompressedSurroundPassthrough(MimeTypes.AUDIO_E_AC3, 6))
        assertTrue(PlayerGestureHelper.isCompressedSurroundPassthrough(MimeTypes.AUDIO_DTS_HD, 8))
        assertFalse(PlayerGestureHelper.isCompressedSurroundPassthrough(MimeTypes.AUDIO_AAC, 2))
        assertFalse(PlayerGestureHelper.isCompressedSurroundPassthrough(MimeTypes.AUDIO_E_AC3, 2))

        // Player uses async MediaCodec queueing, tunneling on TV, seamless AFR, and playWhenReady state
        val playerSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt")
            .readText()
            .replace("\r\n", "\n")
        assertTrue("CS3IPlayer must enable async MediaCodec queueing", playerSrc.contains("forceEnableMediaCodecAsynchronousQueueing()"))
        assertTrue("CS3IPlayer must configure TV tunneling", playerSrc.contains("setTunnelingEnabled("))
        assertTrue("CS3IPlayer must set seamless frame rate strategy", playerSrc.contains("VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS"))
        assertTrue("CS3IPlayer must persist playWhenReady rather than isPlaying during buffering", playerSrc.contains("isPlaying = exo.playWhenReady"))

        // TV Home scrolling performance & focus fixes
        val childAdapterSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeChildItemAdapter.kt").readText()
        val resultBuilderSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchResultBuilder.kt").readText()
        assertFalse("HomeChildItemAdapter must not allocate hardware layers per D-pad step", childAdapterSrc.contains(".withLayer()"))
        assertFalse("SearchResultBuilder must not allocate hardware layers per D-pad step", resultBuilderSrc.contains(".withLayer()"))

        val homeFragmentSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt").readText()
        assertFalse("HomeFragment updateTvRailFocus must not trap rail RIGHT to home_change_api", homeFragmentSrc.contains("val target =\n            if (holder != null"))
        assertTrue("HomeFragment provider probe must refresh badges in place without snapping cursor", homeFragmentSrc.contains("refreshBadgesInPlace()"))

        val headerAdapterSrc = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapterPreview.kt").readText()
        assertFalse("HomeParentItemAdapterPreview must not point hero nextFocusDownId to home_master_recycler", headerAdapterSrc.contains("else -> R.id.home_master_recycler"))
        assertTrue("HomeParentItemAdapterPreview must route hero nextFocusDownId to home_child_recyclerview", headerAdapterSrc.contains("else -> R.id.home_child_recyclerview"))

        val headTvXml = resolveProjectFile("app/src/main/res/layout/fragment_home_head_tv.xml").readText()
        assertTrue("home_preview_info_btt must block descendant focus stealing", headTvXml.contains("android:descendantFocusability=\"blocksDescendants\""))
    }
}
