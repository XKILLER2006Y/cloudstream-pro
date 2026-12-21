package com.lagradost.cloudstream3.ui.player

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Redacts link details before they are written to logcat. Playback errors used to log the full
 * URL, headers and referer, which commonly carry Authorization/Cookie/signed tokens.
 */
internal object PlayerLogRedaction {
    private const val MAX_OPAQUE_LENGTH = 160

    /** Returns scheme://host/path without query, fragment or userinfo. */
    fun redactUrl(raw: String?): String {
        if (raw.isNullOrBlank()) return "none"
        val parsed = raw.toHttpUrlOrNull()
        if (parsed != null) {
            val path = parsed.encodedPath.takeIf { it.isNotBlank() && it != "/" }.orEmpty()
            return "${parsed.scheme}://${parsed.host}$path"
        }
        val stripped = raw.substringBefore('?').substringBefore('#')
        return if (stripped.length > MAX_OPAQUE_LENGTH) {
            stripped.take(MAX_OPAQUE_LENGTH) + "..."
        } else {
            stripped
        }
    }

    /** Header names only; values may contain cookies, tokens or signatures. */
    fun headerNames(headers: Map<String, String>?): String {
        val names = headers?.keys?.filter { it.isNotBlank() }?.sorted().orEmpty()
        return names.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "none"
    }

    fun describeLink(source: String?, name: String?, type: String?): String =
        listOfNotNull(
            source?.takeIf { it.isNotBlank() },
            name?.takeIf { it.isNotBlank() },
            type?.takeIf { it.isNotBlank() },
        ).joinToString("/").ifBlank { "none" }
}
