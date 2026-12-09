package com.lagradost.cloudstream3.cast

/**
 * Codec/container awareness for DLNA renderers, sourced from UPnP ConnectionManager
 * `GetProtocolInfo`. A TV that cannot decode HEVC or Matroska should not be handed an MKV
 * mirror while an H.264 MP4 mirror is available.
 *
 * Matching is intentionally tri-state:
 *  - `true`  the renderer explicitly lists the MIME type
 *  - `false` the renderer lists video types but not this one
 *  - `null`  the renderer gave no usable list, so callers must not filter on it
 */
object DlnaCapabilities {
    data class Profile(
        val mimeTypes: Set<String>,
        val acceptsAll: Boolean,
        val videoTypeCount: Int,
    )

    fun parseSinkProtocolInfo(rawCsv: String?): Profile? {
        if (rawCsv.isNullOrBlank()) return null
        val mimeTypes = LinkedHashSet<String>()
        var acceptsAll = false
        var videoCount = 0

        rawCsv.split(',').forEach { rawEntry ->
            val entry = rawEntry.trim()
            if (entry.isEmpty()) return@forEach
            val parts = entry.split(':')
            if (parts.size < 3) return@forEach
            val contentType = parts[2].substringBefore(';').trim().lowercase()
            if (contentType.isEmpty()) return@forEach
            if (contentType == "*" || contentType == "*/*") {
                acceptsAll = true
                return@forEach
            }
            if (contentType.startsWith("video/")) videoCount++
            mimeTypes += contentType
        }

        if (mimeTypes.isEmpty() && !acceptsAll) return null
        return Profile(
            mimeTypes = mimeTypes,
            acceptsAll = acceptsAll,
            videoTypeCount = videoCount,
        )
    }

    fun supportFor(profile: Profile?, mime: String?): Boolean? {
        if (profile == null) return null
        val normalized = normalizeMime(mime) ?: return null
        if (profile.acceptsAll) return true
        if (normalized in profile.mimeTypes) return true
        val family = normalized.substringBefore('/')
        if ("$family/*" in profile.mimeTypes) return true
        // A renderer that lists no video types is not evidence that video is unsupported.
        if (profile.videoTypeCount == 0 && family == "video") return null
        return false
    }

    /** Higher is better: explicitly supported > unknown > explicitly unsupported. */
    fun supportRank(profile: Profile?, mime: String?): Int = when (supportFor(profile, mime)) {
        true -> 2
        null -> 1
        false -> 0
    }

    private fun normalizeMime(mime: String?): String? {
        val cleaned = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (cleaned.isEmpty() || !cleaned.contains('/')) return null
        return cleaned
    }
}
