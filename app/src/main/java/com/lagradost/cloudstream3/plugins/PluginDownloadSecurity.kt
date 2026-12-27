package com.lagradost.cloudstream3.plugins

import java.net.URI
import java.util.Locale

/**
 * Download policy for executable plugin artifacts.
 *
 * Plugin files run in-process, so a cleartext redirect or a missing hash is a
 * code-execution boundary, not a warning. Every repository download must pass
 * through [requireHttpsUrl] and [requireSha256] before bytes are written and
 * [matches] before the atomic replace.
 */
object PluginDownloadSecurity {
    private const val SHA256_HEX_LENGTH = 64

    fun requireHttpsUrl(url: String?): String {
        val raw = url?.trim().orEmpty()
        require(raw.isNotEmpty()) { "Plugin URL is missing" }
        val uri = try {
            URI(raw)
        } catch (error: Exception) {
            throw IllegalArgumentException("Plugin URL is malformed", error)
        }
        require(uri.scheme.equals("https", ignoreCase = true)) {
            "Plugin and repository URLs must use HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "Plugin URL has no host" }
        require(uri.userInfo == null) { "Plugin URL must not contain credentials" }
        return raw
    }

    /**
     * Classifies a repository hash without throwing so UI callers can surface a
     * specific missing-vs-malformed reason before attempting a download.
     */
    fun classifySha256(expectedHash: String?): Sha256HashState {
        val raw = expectedHash?.trim().orEmpty()
        if (raw.isEmpty()) return Sha256HashState.Missing
        val hex = when {
            raw.startsWith("sha256-", ignoreCase = true) -> raw.substring(7)
            raw.startsWith("sha256:", ignoreCase = true) -> raw.substring(7)
            else -> raw
        }.trim().lowercase(Locale.ROOT)
        if (hex.length != SHA256_HEX_LENGTH) return Sha256HashState.Malformed
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' }) {
            return Sha256HashState.Malformed
        }
        return Sha256HashState.Valid("sha256-$hex")
    }

    /**
     * Returns the canonical `sha256-<hex>` form. Null, empty, non-SHA-256 and
     * malformed values are rejected; repositories without hashes must be
     * migrated before their plugins can be installed.
     */
    fun requireSha256(expectedHash: String?): String {
        return when (val state = classifySha256(expectedHash)) {
            Sha256HashState.Missing -> throw IllegalArgumentException("Plugin is missing a SHA-256 hash")
            Sha256HashState.Malformed -> throw IllegalArgumentException("Malformed SHA-256 plugin hash")
            is Sha256HashState.Valid -> state.canonicalHash
        }
    }

    fun matches(expectedHash: String?, actualHash: String?): Boolean {
        val expected = runCatching { requireSha256(expectedHash) }.getOrNull() ?: return false
        val actual = runCatching { requireSha256(actualHash) }.getOrNull() ?: return false
        return expected == actual
    }
}

sealed class Sha256HashState {
    object Missing : Sha256HashState()
    object Malformed : Sha256HashState()
    data class Valid(val canonicalHash: String) : Sha256HashState()
}
