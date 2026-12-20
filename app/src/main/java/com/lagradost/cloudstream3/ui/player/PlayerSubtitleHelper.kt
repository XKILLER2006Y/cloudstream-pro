package com.lagradost.cloudstream3.ui.player

import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import com.fasterxml.jackson.annotation.JsonIgnore
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.ui.subtitles.SaveCaptionStyle
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragment.Companion.setSubtitleViewStyle
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromLanguageToTagIETF
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class SubtitleStatus {
    IS_ACTIVE,
    REQUIRES_RELOAD,
    NOT_FOUND,
}

enum class SubtitleOrigin {
    URL,
    DOWNLOADED_FILE,
    EMBEDDED_IN_VIDEO
}

/**
 * @param originalName the start of the name to be displayed in the player
 * @param nameSuffix An extra suffix added to the subtitle to make sure it is unique
 * @param url Url for the subtitle, when EMBEDDED_IN_VIDEO this variable is used as the real backend id
 * @param headers if empty it will use the base onlineDataSource headers else only the specified headers
 * @param languageCode usually, tags such as "en", "es-mx", or "zh-hant-TW". But it could be something like "English 4"
 */
@Serializable
data class SubtitleData(
    @SerialName("originalName") val originalName: String,
    @SerialName("nameSuffix") val nameSuffix: String,
    @SerialName("url") val url: String,
    @SerialName("origin") val origin: SubtitleOrigin,
    @SerialName("mimeType") val mimeType: String,
    @SerialName("headers") val headers: Map<String, String>,
    @SerialName("languageCode") val languageCode: String?,
) {
    /** Internal ID for media3, unique for each link. */
    @JsonIgnore
    fun getId(): String {
        return if (origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) url
        else "$url|$name"
    }

    /** Returns true if langCode is the same as the IETF tag */
    fun matchesLanguageCode(langCode: String): Boolean {
        return getIETF_tag() == langCode
    }

    /** Tries hard to figure out a valid IETF tag based on language code and name. Will return null if not found. */
    @JsonIgnore
    fun getIETF_tag(): String? {
        return fromLanguageToTagIETF(this.languageCode) ?: fromLanguageToTagIETF(this.originalName, halfMatch = true)
    }

    @SerialName("name") val name = if (nameSuffix.isNotBlank()) "$originalName $nameSuffix" else originalName

    /**
     * Gets the URL, but tries to fix it if it is malformed.
     */
    @JsonIgnore
    fun getFixedUrl(): String {
        val trimmed = this.url.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("/") || trimmed.startsWith("content://", ignoreCase = true) || trimmed.startsWith("file://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
    }
}

@OptIn(UnstableApi::class)
class PlayerSubtitleHelper {
    private var activeSubtitles: Set<SubtitleData> = emptySet()
    private var allSubtitles: Set<SubtitleData> = emptySet()

    fun getAllSubtitles(): Set<SubtitleData> {
        return allSubtitles
    }

    fun setActiveSubtitles(list: Set<SubtitleData>) {
        activeSubtitles = list
    }

    fun setAllSubtitles(list: Set<SubtitleData>) {
        allSubtitles = list
    }

    var subtitleView: SubtitleView? = null

    companion object {
        /**
         * Sidecar subtitles are added to the player as extra text tracks. Media3 needs a
         * language value, so sidecar tracks carry a reserved prefix that the embedded-track
         * filter recognizes instead of reporting them again as in-container subtitles.
         */
        internal const val EXTERNAL_SUBTITLE_LANGUAGE_PREFIX = "-"

        /** Legacy sidecar tracks were tagged with a leading underscore. */
        private const val LEGACY_EXTERNAL_SUBTITLE_LANGUAGE_PREFIX = "_"

        fun externalSubtitleLanguage(name: String): String =
            "$EXTERNAL_SUBTITLE_LANGUAGE_PREFIX$name"

        fun isExternalSubtitleLanguage(language: String?): Boolean =
            language != null && (
                language.startsWith(EXTERNAL_SUBTITLE_LANGUAGE_PREFIX) ||
                    language.startsWith(LEGACY_EXTERNAL_SUBTITLE_LANGUAGE_PREFIX)
                )

        fun String.toSubtitleMimeType(): String {
            val clean = this.substringBefore('?').substringBefore('#').trim()
            return when {
                clean.endsWith("vtt", true) -> MimeTypes.TEXT_VTT
                clean.endsWith("srt", true) -> MimeTypes.APPLICATION_SUBRIP
                clean.endsWith("ass", true) || clean.endsWith("ssa", true) -> MimeTypes.TEXT_SSA
                clean.endsWith("xml", true) || clean.endsWith("ttml", true) -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.APPLICATION_SUBRIP
            }
        }

        fun languagesMatch(lang1: String?, lang2: String?): Boolean {
            if (lang1.isNullOrBlank() || lang2.isNullOrBlank()) return false
            if (lang1.equals(lang2, ignoreCase = true)) return true
            val clean1 = lang1.substringBefore('-').substringBefore('_').trim()
            val clean2 = lang2.substringBefore('-').substringBefore('_').trim()
            if (clean1.isNotBlank() && clean1.equals(clean2, ignoreCase = true)) return true

            val tag1 = com.lagradost.cloudstream3.utils.SubtitleHelper.fromCodeToLangTagIETF(clean1)
                ?: fromLanguageToTagIETF(clean1)
                ?: clean1
            val tag2 = com.lagradost.cloudstream3.utils.SubtitleHelper.fromCodeToLangTagIETF(clean2)
                ?: fromLanguageToTagIETF(clean2)
                ?: clean2

            return tag1.isNotBlank() && tag1.equals(tag2, ignoreCase = true)
        }

        fun getSubtitleData(subtitleFile: SubtitleFile): SubtitleData {
            return SubtitleData(
                originalName = subtitleFile.lang,
                nameSuffix = "",
                url = subtitleFile.url,
                origin = SubtitleOrigin.URL,
                mimeType = subtitleFile.url.toSubtitleMimeType(),
                headers = subtitleFile.headers ?: emptyMap(),
                languageCode = subtitleFile.langTag ?: subtitleFile.lang
            )
        }
    }

    fun subtitleStatus(sub: SubtitleData?): SubtitleStatus {
        if (sub?.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) {
            return SubtitleStatus.IS_ACTIVE
        }
        if (activeSubtitles.contains(sub)) {
            return SubtitleStatus.IS_ACTIVE
        }
        if (allSubtitles.contains(sub)) {
            return SubtitleStatus.REQUIRES_RELOAD
        }
        return SubtitleStatus.NOT_FOUND
    }

    fun setSubStyle(style: SaveCaptionStyle) {
        Log.i(TAG, "SET STYLE = $style")
        subtitleView?.translationY = -style.elevation.toPx.toFloat()
        setSubtitleViewStyle(subtitleView, style, true)
    }

    fun initSubtitles(subView: SubtitleView?, subHolder: FrameLayout?, style: SaveCaptionStyle?) {
        subtitleView = subView
        subView?.let { sView ->
            (sView.parent as ViewGroup?)?.removeView(sView)
            subHolder?.addView(sView)
        }
        style?.let {
            setSubStyle(it)
        }
    }
}
