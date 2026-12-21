package com.lagradost.cloudstream3.cloudsync

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * WebDAV credentials and sync data must never be sent over cleartext HTTP, except to an
 * explicitly loopback server on the same device.
 */
object WebDavUrlValidator {
    fun isAllowed(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        if (parsed.scheme == "https") return true
        if (parsed.scheme == "http") return isLoopbackHost(parsed.host)
        return false
    }

    fun isLoopbackHost(host: String): Boolean {
        val normalized = host.lowercase().trimEnd('.')
        return normalized == "localhost" ||
            normalized == "127.0.0.1" ||
            normalized == "::1" ||
            normalized == "[::1]" ||
            normalized == "0:0:0:0:0:0:0:1"
    }

    fun validateOrThrow(url: String): String {
        val trimmed = url.trim()
        require(isAllowed(trimmed)) {
            "WebDAV URL must use HTTPS (plain HTTP is only allowed for localhost)"
        }
        return trimmed
    }
}
