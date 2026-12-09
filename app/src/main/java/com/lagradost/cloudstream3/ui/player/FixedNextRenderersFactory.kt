package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.media.MediaCodecList
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer

/**
 * Device-aware stream compatibility scoring and safe HTTP(S) URL sanitizer.
 */
object SmartStreamCompatibility {
    private val DOLBY_VISION_REGEX = Regex("""(?i)\b(dolby[\s._-]*vision|dolbyvision|dovi|dv)\b""")
    private val HEVC_10BIT_REGEX = Regex("""(?i)(10[\s._-]*bit|hdr10\+?|main10)""")
    private val SCHEME_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://""")

    private const val HEVC_PROFILE_MAIN_10 = 2
    private const val HEVC_PROFILE_MAIN_10_HDR10 = 4096
    private const val HEVC_PROFILE_MAIN_10_HDR10_PLUS = 8192

    private val codecCapabilityPair: Pair<Boolean, Boolean> by lazy {
        runCatching {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            var dvSupported = false
            var hevc10Supported = false
            for (info in infos) {
                if (info.isEncoder) continue
                for (type in info.supportedTypes) {
                    if (type.equals("video/dolby-vision", ignoreCase = true)) {
                        dvSupported = true
                    } else if (type.equals("video/hevc", ignoreCase = true)) {
                        val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull()
                        val profiles = caps?.profileLevels
                        if (profiles != null && profiles.any {
                                it.profile == HEVC_PROFILE_MAIN_10 ||
                                    it.profile == HEVC_PROFILE_MAIN_10_HDR10 ||
                                    it.profile == HEVC_PROFILE_MAIN_10_HDR10_PLUS
                            }
                        ) {
                            hevc10Supported = true
                        }
                    }
                }
            }
            dvSupported to hevc10Supported
        }.getOrElse {
            // Safe fallback outside Android runtime
            true to true
        }
    }

    val deviceSupportsDolbyVision: Boolean get() = codecCapabilityPair.first
    val deviceSupportsHevc10Bit: Boolean get() = codecCapabilityPair.second

    fun compatibilityAdjustment(
        linkName: String?,
        linkUrl: String?,
        supportsDolbyVision: Boolean,
        supportsHevc10Bit: Boolean,
    ): Int {
        val haystack = "${linkName.orEmpty()} ${linkUrl.orEmpty()}"
        if (!supportsDolbyVision && DOLBY_VISION_REGEX.containsMatchIn(haystack)) {
            return -25_000
        }
        if (!supportsHevc10Bit && HEVC_10BIT_REGEX.containsMatchIn(haystack)) {
            return -15_000
        }
        return 0
    }

    fun adjustmentForDevice(linkName: String?, linkUrl: String?): Int =
        compatibilityAdjustment(
            linkName = linkName,
            linkUrl = linkUrl,
            supportsDolbyVision = deviceSupportsDolbyVision,
            supportsHevc10Bit = deviceSupportsHevc10Bit,
        )

    fun sanitizeStreamUrl(url: String): String {
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return url
        }
        val schemeMatch = SCHEME_REGEX.find(url) ?: return url
        val afterScheme = schemeMatch.range.last + 1
        var pathStart = url.length
        for (i in afterScheme until url.length) {
            val ch = url[i]
            if (ch == '/' || ch == '?' || ch == '#') {
                pathStart = i
                break
            }
        }
        if (pathStart >= url.length) return url

        val authorityPart = url.substring(0, pathStart)
        val suffix = url.substring(pathStart)
        val sb = StringBuilder(suffix.length + 16)
        for (ch in suffix) {
            when (ch) {
                ' ' -> sb.append("%20")
                '[' -> sb.append("%5B")
                ']' -> sb.append("%5D")
                '{' -> sb.append("%7B")
                '}' -> sb.append("%7D")
                '|' -> sb.append("%7C")
                '^' -> sb.append("%5E")
                '`' -> sb.append("%60")
                else -> sb.append(ch)
            }
        }
        return authorityPart + sb.toString()
    }
}

/**
 * Pure, Android-free policy resolving user decoder preference, layout (Phone vs TV),
 * and track-targeted runtime fallback escalation tiers into explicit video/audio extension modes.
 */
object SmartDecoderPolicy {
    const val MODE_SMART_AUTO = -1
    const val MODE_LEGACY_BALANCED = 0
    const val MODE_HARDWARE_ONLY = 1
    const val MODE_COMPATIBILITY_SW = 2
    const val MODE_ENHANCED_AUDIO = 3
    const val MODE_LEGACY_HW_PLUS_AUDIO_ON = 4

    // Mirrors DefaultRenderersFactory.EXTENSION_RENDERER_MODE_* so pure JVM tests need no Android stubs.
    const val EXT_OFF = 0
    const val EXT_ON = 1
    const val EXT_PREFER = 2

    private const val ERROR_CODE_DECODER_INIT_FAILED = 4001
    private const val ERROR_CODE_DECODING_FORMAT_UNSUPPORTED = 4005

    enum class FailedTrack {
        VIDEO,
        AUDIO,
        UNKNOWN,
    }

    data class FallbackState(
        val videoTier: Int = 0,
        val audioTier: Int = 0,
    )

    data class DecoderConfig(
        val videoMode: Int,
        val audioMode: Int,
    )

    fun normalizePrefValue(prefValue: Int): Int = when (prefValue) {
        MODE_SMART_AUTO, MODE_HARDWARE_ONLY, MODE_COMPATIBILITY_SW, MODE_ENHANCED_AUDIO -> prefValue
        MODE_LEGACY_HW_PLUS_AUDIO_ON -> MODE_ENHANCED_AUDIO
        MODE_LEGACY_BALANCED -> MODE_SMART_AUTO
        else -> MODE_SMART_AUTO
    }

    private fun escalateTrack(baseMode: Int, tier: Int): Int {
        if (tier <= 0) return baseMode
        return when (baseMode) {
            EXT_OFF -> if (tier == 1) EXT_ON else EXT_PREFER
            EXT_ON -> EXT_PREFER
            else -> EXT_PREFER
        }
    }

    fun resolve(
        prefValue: Int,
        isTvLayout: Boolean,
        state: FallbackState = FallbackState(),
    ): DecoderConfig {
        val videoTier = state.videoTier.coerceAtLeast(0)
        val audioTier = state.audioTier.coerceAtLeast(0)
        return when (prefValue) {
            MODE_HARDWARE_ONLY -> DecoderConfig(videoMode = EXT_OFF, audioMode = EXT_OFF)
            MODE_COMPATIBILITY_SW -> DecoderConfig(videoMode = EXT_PREFER, audioMode = EXT_PREFER)
            MODE_ENHANCED_AUDIO, MODE_LEGACY_HW_PLUS_AUDIO_ON -> DecoderConfig(
                videoMode = escalateTrack(EXT_OFF, videoTier),
                audioMode = escalateTrack(EXT_ON, audioTier),
            )
            else -> { // MODE_SMART_AUTO (-1), MODE_LEGACY_BALANCED (0), or any unknown value
                val baseVideo = if (isTvLayout) EXT_OFF else EXT_ON
                DecoderConfig(
                    videoMode = escalateTrack(baseVideo, videoTier),
                    audioMode = escalateTrack(EXT_ON, audioTier),
                )
            }
        }
    }

    fun nextFallbackState(
        prefValue: Int,
        isTvLayout: Boolean,
        current: FallbackState,
        failedTrack: FailedTrack,
        isDrm: Boolean = false,
    ): FallbackState? {
        if (isDrm || prefValue == MODE_HARDWARE_ONLY || prefValue == MODE_COMPATIBILITY_SW) {
            return null
        }
        val currentConfig = resolve(prefValue, isTvLayout, current)
        val safeVideoTier = current.videoTier.coerceAtLeast(0)
        val safeAudioTier = current.audioTier.coerceAtLeast(0)

        val nextVideoTier = when (failedTrack) {
            FailedTrack.VIDEO, FailedTrack.UNKNOWN ->
                if (currentConfig.videoMode != EXT_PREFER) safeVideoTier + 1 else safeVideoTier
            FailedTrack.AUDIO -> safeVideoTier
        }
        val nextAudioTier = when (failedTrack) {
            FailedTrack.AUDIO, FailedTrack.UNKNOWN ->
                if (currentConfig.audioMode != EXT_PREFER) safeAudioTier + 1 else safeAudioTier
            FailedTrack.VIDEO -> safeAudioTier
        }

        if (nextVideoTier == safeVideoTier && nextAudioTier == safeAudioTier) {
            return null
        }
        return FallbackState(videoTier = nextVideoTier, audioTier = nextAudioTier)
    }

    fun classifyFailedTrack(rendererMimeType: String?, cause: Throwable?): FailedTrack {
        if (rendererMimeType != null) {
            if (rendererMimeType.startsWith("video/", ignoreCase = true)) return FailedTrack.VIDEO
            if (rendererMimeType.startsWith("audio/", ignoreCase = true)) return FailedTrack.AUDIO
        }
        var current: Throwable? = cause
        var depth = 0
        while (current != null && depth < 8) {
            val className = current::class.java.name
            val message = current.message.orEmpty()
            if (message.contains("video/", ignoreCase = true) ||
                className.contains("MediaCodecVideoRenderer", ignoreCase = true)
            ) {
                return FailedTrack.VIDEO
            }
            if (message.contains("audio/", ignoreCase = true) ||
                className.contains("MediaCodecAudioRenderer", ignoreCase = true) ||
                className.contains("AudioSink", ignoreCase = true)
            ) {
                return FailedTrack.AUDIO
            }
            current = current.cause
            depth++
        }
        return FailedTrack.UNKNOWN
    }

    fun isDecoderError(errorCode: Int, cause: Throwable?): Boolean {
        if (errorCode in ERROR_CODE_DECODER_INIT_FAILED..ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) {
            return true
        }
        var current: Throwable? = cause
        var depth = 0
        while (current != null && depth < 8) {
            val name = current::class.java.name
            if (name.endsWith("DecoderInitializationException") ||
                name.endsWith("MediaCodecDecoderException")
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }
}

/**
 * Unified Media3 RenderersFactory independently controlling FFmpeg video and audio renderers,
 * preserving Media3 TextRenderer (avoiding NextLib ERROR_CODE_FAILED_RUNTIME_CHECK) and optional
 * DynamicRangeCompressor AudioSink.
 */
@UnstableApi
open class SmartRenderersFactory(
    context: Context,
    private val compressor: DynamicRangeCompressor? = null,
    private val videoDecoding: @ExtensionRendererMode Int,
    private val audioDecoding: @ExtensionRendererMode Int,
) : DefaultRenderersFactory(context) {

    init {
        forceEnableMediaCodecAsynchronousQueueing()
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        val startIndex = out.size
        super.buildVideoRenderers(
            context,
            videoDecoding,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out
        )

        if (videoDecoding == EXTENSION_RENDERER_MODE_OFF) return

        val targetIndex = if (videoDecoding == EXTENSION_RENDERER_MODE_PREFER) {
            startIndex
        } else {
            out.size
        }

        try {
            val renderer = FfmpegVideoRenderer(
                allowedVideoJoiningTimeMs,
                eventHandler,
                eventListener,
                MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
            )
            out.add(targetIndex, renderer)
            Log.i(TAG, "Loaded FfmpegVideoRenderer (mode=$videoDecoding).")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load FfmpegVideoRenderer, continuing with hardware decoders.", t)
        }
    }

    /** Somehow the nextlib authors decided that we need a text renderer that causes
     * "ERROR_CODE_FAILED_RUNTIME_CHECK".
     *
     * Core issue: https://github.com/anilbeesetti/nextlib/pull/158
     * Comment: https://github.com/recloudstream/cloudstream/pull/2342#issuecomment-3917751718
     * */
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        out.add(TextRenderer(output, outputLooper))
    }

    /**
     * Only builds a custom [DefaultAudioSink] when a compressor is actually supplied.
     * When [compressor] is null (the setting is off, or unsupported on this device) we
     * fall through to the completely unmodified default sink from the parent factory,
     * so playback behaves exactly as it did before this feature existed.
     */
    @OptIn(UnstableApi::class)
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? {
        val activeCompressor = compressor
            ?: return super.buildAudioSink(
                context,
                enableFloatOutput,
                enableAudioTrackPlaybackParams
            )

        return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf<AudioProcessor>(activeCompressor))
            .build()
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        val startIndex = out.size
        super.buildAudioRenderers(
            context,
            audioDecoding,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )

        if (audioDecoding == EXTENSION_RENDERER_MODE_OFF) return

        val targetIndex = if (audioDecoding == EXTENSION_RENDERER_MODE_PREFER) {
            startIndex
        } else {
            out.size
        }

        try {
            val renderer = FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
            out.add(targetIndex, renderer)
            Log.i(TAG, "Loaded FfmpegAudioRenderer (mode=$audioDecoding).")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load FfmpegAudioRenderer, continuing with hardware decoders.", t)
        }
    }

    companion object {
        const val TAG = "SmartRenderersFactory"
    }
}
