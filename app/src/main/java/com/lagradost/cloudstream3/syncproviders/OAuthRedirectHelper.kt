package com.lagradost.cloudstream3.syncproviders

import com.lagradost.cloudstream3.splitUrlParameters
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.APP_STRING
import java.net.URI
import java.security.MessageDigest

/**
 * Pure helpers for validating OAuth redirect deep links and extracting their
 * query/fragment parameters. Kept free of Android APIs so it can be covered by JVM tests.
 */
object OAuthRedirectHelper {

    /**
     * Accepts only `cloudstreamapp://<identifier>` (optionally with a single trailing slash)
     * and rejects userinfo/port/host tricks.
     */
    fun isValidRedirectUrl(url: String, identifier: String?): Boolean {
        if (identifier.isNullOrBlank()) return false
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        if (!APP_STRING.equals(uri.scheme, ignoreCase = true)) return false
        if (uri.rawUserInfo != null || uri.port != -1) return false
        if (uri.rawAuthority != identifier) return false
        val path = uri.rawPath
        return path.isNullOrEmpty() || path == "/"
    }

    /**
     * Returns parameters from either the query component or the fragment. This covers both
     * authorization-code (`?code=...&state=...`) and implicit (`#access_token=...`) flows.
     */
    fun parseParams(url: String): Map<String, String> {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return emptyMap()
        }

        val parts = mutableListOf<String>()
        uri.rawQuery?.takeIf { it.isNotBlank() }?.let { parts += it.trimStart('?') }

        val rawFragment = uri.rawFragment
        if (!rawFragment.isNullOrBlank()) {
            var fragment = rawFragment.trimStart('/')
            if (fragment.startsWith("?")) fragment = fragment.substring(1)
            if (fragment.contains("?")) fragment = fragment.substringAfter("?")
            if (fragment.isNotBlank()) parts += fragment
        }

        if (parts.isEmpty()) return emptyMap()
        val query = parts.joinToString("&")
        return splitUrlParameters("https://oauth-redirect.invalid/?$query")
    }

    /** Constant-time comparison of a generated OAuth state and the redirect's state. */
    fun statesMatch(expected: String?, actual: String?): Boolean {
        if (expected.isNullOrBlank() || actual.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )
    }
}
