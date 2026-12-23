package com.lagradost.cloudstream3.cast

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Pure request/security rules for [CastProxyServer] upstream and debug routes.
 */
internal object CastProxyUpstreamPolicy {
    private val CREDENTIAL_HEADERS = setOf("cookie", "authorization", "proxy-authorization")
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val TOKENIZED_ROUTES = setOf("play", "stream", "hls", "sub")

    fun originOf(url: String?): String? {
        val parsed = url?.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return "${parsed.scheme}://${parsed.host}:${parsed.port}"
    }

    fun shouldStripCredentials(originalUrl: String?, targetUrl: String?): Boolean {
        if (targetUrl == null) return false
        val original = originalUrl?.toHttpUrlOrNull() ?: return true
        val target = targetUrl.toHttpUrlOrNull() ?: return true
        return original.scheme != target.scheme ||
            original.host != target.host ||
            original.port != target.port
    }

    fun isCredentialHeader(name: String): Boolean =
        name.lowercase() in CREDENTIAL_HEADERS

    fun filterHeaders(
        headers: List<Pair<String, String>>,
        originalUrl: String?,
        targetUrl: String?,
    ): List<Pair<String, String>> =
        if (!shouldStripCredentials(originalUrl, targetUrl)) {
            headers
        } else {
            headers.filterNot { (name, _) -> isCredentialHeader(name) }
        }

    fun isRedirectCode(code: Int): Boolean = code in REDIRECT_CODES

    /**
     * Redirect allowlist check. A null [allowedOrigins] means the direct-stream path, where any
     * http(s) redirect is followed but credentials are stripped on every cross-origin hop.
     */
    fun isRedirectAllowed(nextUrl: String?, allowedOrigins: Set<String>?): Boolean {
        val origin = originOf(nextUrl) ?: return false
        return allowedOrigins == null || allowedOrigins.contains(origin)
    }

    fun subtitleRequestHeaders(
        linkUrl: String?,
        subtitleUrl: String?,
        subtitleHeaders: Map<String, String>,
    ): Map<String, String> = filterHeaders(
        headers = subtitleHeaders.map { it.key to it.value },
        originalUrl = linkUrl,
        targetUrl = subtitleUrl,
    ).toMap()

    /**
     * Redacts session tokens and arbitrary paths before they can enter the debug trace.
     * Returns only route categories for proxy routes and "<other>" for everything else.
     */
    fun redactProxyPath(path: String): String {
        val clean = path.substringBefore('?').substringBefore('#')
        val segments = clean.split('/').filter { it.isNotEmpty() }
        val route = segments.firstOrNull()?.lowercase() ?: return "/"
        return if (route in TOKENIZED_ROUTES) "/$route/<redacted>" else "<other>"
    }

    fun redactToken(token: String): String = if (token.isEmpty()) "" else "<redacted>"

    fun redactUrl(url: String?): String {
        val parsed = url?.toHttpUrlOrNull() ?: return "<redacted>"
        val path = redactProxyPath(parsed.encodedPath)
        return "${parsed.scheme}://${parsed.host}:${parsed.port}$path"
    }
}

/**
 * Per-request header read budget. Each individual socket read is bounded by [perReadTimeoutMs],
 * while the whole request line + header block must finish before the overall deadline so a client
 * cannot trickle bytes forever and starve the fixed proxy worker pool.
 */
internal class HeaderReadBudget(
    private val deadlineMs: Long,
    private val perReadTimeoutMs: Int = 5_000,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    fun remainingMs(): Long = (deadlineMs - nowMs()).coerceAtLeast(0L)

    /** Timeout for the next socket read, or null once the overall deadline has expired. */
    fun nextReadTimeoutMs(): Int? {
        val remaining = deadlineMs - nowMs()
        if (remaining <= 0L) return null
        return minOf(perReadTimeoutMs.toLong(), remaining).coerceAtLeast(1L).toInt()
    }

    fun isExpired(): Boolean = nextReadTimeoutMs() == null
}
