package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mkv.UpdatedMatroskaExtractor
import androidx.media3.ui.SubtitleView
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import io.github.peerless2012.ass.media.widget.AssSubtitleView

/**
 * Native libass subtitle bridge with automatic render-mode adaptation:
 * - CUES on critically low-RAM / legacy Android (< API 28) TVs (Mi TV 4A)
 * - OVERLAY_OPEN_GL on Android 9+ phones/TVs for full animated anime typesetting + HDR safety
 */
@OptIn(UnstableApi::class)
object LibAssHelper {
    const val LIBASS_ENABLED_KEY = "libass_subtitles_enabled_key"

    fun isEnabled(context: Context?): Boolean {
        if (context == null) return true
        return try {
            PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(LIBASS_ENABLED_KEY, true)
        } catch (_: Throwable) {
            true
        }
    }

    fun buildConfig(memoryTier: DeviceMemoryProfile.MemoryTier): AssHandlerConfig = when (memoryTier) {
        DeviceMemoryProfile.MemoryTier.CRITICAL_LOW_RAM ->
            AssHandlerConfig(glyphSize = 2000, cacheSize = 16, maxRenderPixels = 1280 * 720)
        DeviceMemoryProfile.MemoryTier.CONSTRAINED_RAM ->
            AssHandlerConfig(glyphSize = 4000, cacheSize = 32, maxRenderPixels = 1920 * 1080)
        DeviceMemoryProfile.MemoryTier.STANDARD ->
            AssHandlerConfig(glyphSize = 6000, cacheSize = 64, maxRenderPixels = 1920 * 1080)
        DeviceMemoryProfile.MemoryTier.FLAGSHIP ->
            AssHandlerConfig()
    }

    fun resolveRenderType(
        enabled: Boolean,
        memoryTier: DeviceMemoryProfile.MemoryTier,
        sdkInt: Int = Build.VERSION.SDK_INT,
        isTvLayout: Boolean = false,
    ): AssRenderType? = when {
        !enabled -> null
        isTvLayout ||
            memoryTier == DeviceMemoryProfile.MemoryTier.CRITICAL_LOW_RAM ||
            sdkInt < Build.VERSION_CODES.P -> AssRenderType.CUES
        else -> AssRenderType.OVERLAY_OPEN_GL
    }

    fun attachAssOverlay(subtitleView: SubtitleView?, assHandler: AssHandler) {
        if (subtitleView == null) return
        detachAssOverlays(subtitleView)
        if (assHandler.renderType == AssRenderType.OVERLAY_OPEN_GL ||
            assHandler.renderType == AssRenderType.OVERLAY_CANVAS
        ) {
            subtitleView.withAssSupport(assHandler)
        }
    }

    fun detachAssOverlays(subtitleView: SubtitleView?) {
        if (subtitleView == null) return
        for (i in subtitleView.childCount - 1 downTo 0) {
            if (subtitleView.getChildAt(i) is AssSubtitleView) {
                subtitleView.removeViewAt(i)
            }
        }
    }

    fun wrapExtractorsFactory(
        baseFactory: ExtractorsFactory,
        assParserFactory: AssSubtitleParserFactory,
        assHandler: AssHandler,
    ): ExtractorsFactory {
        fun wrap(extractors: Array<Extractor>): Array<Extractor> {
            extractors.forEachIndexed { index, extractor ->
                when (extractor) {
                    // Preserve UpdatedMatroskaExtractor (recursive SeekHead traversal and
                    // embedded font attachments - both absent upstream) while feeding ASS fonts,
                    // video size, and dialogues to AssHandler. See docs/matroska-extractor-audit.md.
                    is UpdatedMatroskaExtractor -> {
                        extractors[index] = UpdatedMatroskaExtractor(assParserFactory, 0, assHandler)
                    }
                    is MatroskaExtractor -> {
                        extractors[index] = AssMatroskaExtractor(assParserFactory, assHandler)
                    }
                }
            }
            return extractors
        }

        return object : ExtractorsFactory {
            override fun createExtractors(): Array<Extractor> =
                wrap(baseFactory.createExtractors())

            override fun createExtractors(
                uri: Uri,
                responseHeaders: Map<String, List<String>>,
            ): Array<Extractor> =
                wrap(baseFactory.createExtractors(uri, responseHeaders))
        }
    }
}
