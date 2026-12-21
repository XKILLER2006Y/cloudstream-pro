package com.lagradost.cloudstream3.utils

/**
 * Matches a URL against a provider's `mainUrl` using host boundaries instead
 * of string prefixes, so `example.com.evil.test` cannot select `example.com`.
 *
 * Scheme is ignored (http/https both match), hosts are compared
 * case-insensitively with a leading `www.` normalized away, and an optional
 * path prefix on the main URL is preserved (used by multi-path extractors).
 */
internal object MainUrlMatcher {
    private data class ParsedUrl(val host: String, val path: String)

    private fun parse(raw: String): ParsedUrl? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val schemeEnd = trimmed.indexOf("://")
        val afterScheme = when {
            schemeEnd >= 0 -> {
                val scheme = trimmed.substring(0, schemeEnd).lowercase()
                if (scheme != "http" && scheme != "https") return null
                trimmed.substring(schemeEnd + 3)
            }
            trimmed.startsWith("//") -> trimmed.substring(2)
            else -> trimmed
        }
        if (afterScheme.isEmpty()) return null

        val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) afterScheme.length else it }
        val authority = afterScheme.substring(0, authorityEnd).substringAfterLast('@')
        if (authority.isEmpty()) return null

        val host = if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close <= 1) return null
            authority.substring(1, close)
        } else {
            authority.substringBefore(':')
        }.trim().trimEnd('.').lowercase()
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null

        val remainder = afterScheme.substring(authorityEnd)
        val path = remainder.substringBefore('?').substringBefore('#')
        return ParsedUrl(host, path)
    }

    private fun normalizeHost(host: String): String {
        val lower = host.trim().trimEnd('.').lowercase()
        return if (lower.startsWith("www.")) lower.removePrefix("www.") else lower
    }

    private fun hostMatches(urlHost: String, mainHost: String): Boolean {
        val host = normalizeHost(urlHost)
        val rule = normalizeHost(mainHost)
        if (host.isEmpty() || rule.isEmpty()) return false
        if (rule.endsWith(".*")) {
            val prefix = rule.removeSuffix("*") // "hubcloud."
            if (!host.startsWith(prefix)) return false
            val suffix = host.removePrefix(prefix)
            return suffix.isNotEmpty() && '.' !in suffix
        }
        return host == rule || host.endsWith(".$rule")
    }

    fun matches(url: String, mainUrl: String): Boolean {
        val parsedUrl = parse(url) ?: return false
        val parsedMain = parse(mainUrl) ?: return false
        if (!hostMatches(parsedUrl.host, parsedMain.host)) return false

        val mainPath = parsedMain.path.trimEnd('/')
        if (mainPath.isEmpty()) return true
        val urlPath = parsedUrl.path
        return urlPath == mainPath || urlPath.startsWith("$mainPath/")
    }

    fun normalizedHost(url: String): String? = parse(url)?.host?.let(::normalizeHost)

    /** True when hosts are equal or one is a subdomain of the other. */
    fun isBoundaryRelated(hostA: String, hostB: String): Boolean {
        if (hostA == hostB) return true
        return hostA.endsWith(".$hostB") || hostB.endsWith(".$hostA")
    }

    /** Percent similarity between hosts that differ only in their top-level domain. */
    fun hostSimilarity(url: String, mainUrl: String): Int {
        val urlHost = normalizedHost(url) ?: return 0
        val mainHost = normalizedHost(mainUrl) ?: return 0
        if (urlHost.isEmpty() || mainHost.isEmpty()) return 0
        // Never treat a lookalike/subdomain prefix as a fuzzy mirror.
        if (isBoundaryRelated(urlHost, mainHost) ||
            urlHost.startsWith("$mainHost.") ||
            mainHost.startsWith("$urlHost.")
        ) return 0
        val urlLabels = urlHost.split('.')
        val mainLabels = mainHost.split('.')
        if (urlLabels.size < 2 || urlLabels.size != mainLabels.size) return 0
        return if (urlLabels.dropLast(1) == mainLabels.dropLast(1)) 100 else 0
    }
}
