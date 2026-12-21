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
     * Returns the canonical `sha256-<hex>` form. Null, empty, non-SHA-256 and
     * malformed values are rejected; repositories without hashes must be
     * migrated before their plugins can be installed.
     */
    fun requireSha256(expectedHash: String?): String {
        val raw = expectedHash?.trim().orEmpty()
        require(raw.isNotEmpty()) { "Plugin is missing a SHA-256 hash" }
        val hex = when {
            raw.startsWith("sha256-", ignoreCase = true) -> raw.substring(7)
            raw.startsWith("sha256:", ignoreCase = true) -> raw.substring(7)
            else -> raw
        }.trim().lowercase(Locale.ROOT)
        require(hex.length == SHA256_HEX_LENGTH) { "Malformed SHA-256 plugin hash" }
        require(hex.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Malformed SHA-256 plugin hash"
        }
        return "sha256-$hex"
    }

    fun matches(expectedHash: String?, actualHash: String?): Boolean {
        val expected = runCatching { requireSha256(expectedHash) }.getOrNull() ?: return false
        val actual = runCatching { requireSha256(actualHash) }.getOrNull() ?: return false
        return expected == actual
    }
}
