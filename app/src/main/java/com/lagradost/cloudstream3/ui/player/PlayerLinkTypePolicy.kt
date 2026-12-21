package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Stream-format promotion and retry snapshots.
 *
 * Only the URI path's manifest suffix may promote a generic VIDEO link. Query parameters often
 * contain signed tokens or unrelated mirrors (for example `?token=abc.m3u8.xyz`) and must not
 * change the MediaSource type. The caller's shared [ExtractorLink] is never mutated.
 */
internal object PlayerLinkTypePolicy {
    fun promotedType(type: ExtractorLinkType, rawUrl: String): ExtractorLinkType {
        if (type != ExtractorLinkType.VIDEO) return type
        val path = pathOf(rawUrl)
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> ExtractorLinkType.M3U8
            path.endsWith(".mpd") -> ExtractorLinkType.DASH
            else -> type
        }
    }

    private fun pathOf(rawUrl: String): String {
        rawUrl.toHttpUrlOrNull()?.encodedPath?.let { return it.lowercase() }
        return rawUrl.substringBefore('?').substringBefore('#')
            .substringAfter("://", rawUrl)
            .substringAfter('/', "")
            .lowercase()
    }
}

/** Returns a playback copy with a new format type without touching the shared model. */
internal fun ExtractorLink.copyWithPlaybackType(newType: ExtractorLinkType): ExtractorLink {
    // DRM links carry extra fields and are never reconstructed here.
    if (this is DrmExtractorLink || type == newType) return this
    return ExtractorLink(
        source = source,
        name = name,
        url = url,
        referer = referer,
        quality = quality,
        headers = headers,
        extractorData = extractorData,
        type = newType,
        audioTracks = audioTracks,
    )
}
