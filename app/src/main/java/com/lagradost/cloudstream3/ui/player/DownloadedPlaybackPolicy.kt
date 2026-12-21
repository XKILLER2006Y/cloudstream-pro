package com.lagradost.cloudstream3.ui.player

/**
 * Scheme policy for the exported DownloadedPlayerActivity and for links shared
 * into it.
 *
 * `file://` is deliberately absent from external playback: it let any app force
 * playback of private local files with the app's own privileges. Internal calls
 * (same calling package or the process-local internal token) may still pass
 * local/content URIs. Externally supplied `content://` URIs require a read grant.
 */
object DownloadedPlaybackPolicy {
    private val LINK_SCHEMES = setOf(
        "http",
        "https",
        "magnet",
        "rtsp",
        "rtmp",
        "udp",
    )

    private fun schemeOf(raw: String?): String {
        val value = raw?.trim().orEmpty()
        val separator = value.indexOf(':')
        if (separator <= 0) return ""
        return value.substring(0, separator).lowercase()
    }

    fun isPlayableUrl(raw: String?): Boolean {
        val scheme = schemeOf(raw)
        return scheme in LINK_SCHEMES || scheme == "content"
    }

    fun isAllowedViewScheme(
        scheme: String?,
        isInternalCall: Boolean,
        hasReadGrant: Boolean,
    ): Boolean = scheme.equals("content", ignoreCase = true) && (isInternalCall || hasReadGrant)

    /** Content URI delivered via EXTRA_STREAM / ClipData / SEND etc. */
    fun isAllowedSharedScheme(scheme: String?): Boolean =
        scheme.equals("content", ignoreCase = true)

    /** Text/JSON link shared into the player; file:// only for internal callers. */
    fun isAllowedSharedLink(
        raw: String?,
        isInternalCall: Boolean,
        hasReadGrant: Boolean,
    ): Boolean {
        val scheme = schemeOf(raw)
        return when (scheme) {
            in LINK_SCHEMES -> true
            "content" -> isInternalCall || hasReadGrant
            "file" -> isInternalCall
            else -> false
        }
    }

    /**
     * A playlist entry may carry a URI, a URL or both. Every component that is
     * present must pass the shared-link policy; otherwise a valid URL could
     * smuggle an ungranted content:// or file:// URI alongside it.
     */
    fun isAllowedLink(
        uri: String?,
        url: String?,
        isInternalCall: Boolean,
        hasReadGrant: Boolean,
    ): Boolean {
        val components = listOfNotNull(
            uri?.takeIf { it.isNotBlank() },
            url?.takeIf { it.isNotBlank() },
        )
        return components.isNotEmpty() && components.all {
            isAllowedSharedLink(it, isInternalCall, hasReadGrant)
        }
    }
}
