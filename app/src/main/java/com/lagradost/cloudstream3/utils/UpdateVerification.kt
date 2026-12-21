package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.DigestParseResult
import java.net.URI

/**
 * Fail-closed validation shared by every updater/installer path.
 *
 * The audit found several paths that downloaded an APK and committed it to a
 * PackageInstaller session without checking the digest, package name or signer.
 * These helpers keep that policy in one testable place: absent or malformed
 * input is an error, never a reason to skip verification.
 */
object UpdateVerification {
    private const val SHA256_HEX_LENGTH = 64

    /** Requires an absolute HTTPS URL with a host and no embedded credentials. */
    fun requireHttps(url: String?): String {
        val raw = url?.trim().orEmpty()
        require(raw.isNotEmpty()) { "Update URL is missing" }
        val uri = try {
            URI(raw)
        } catch (error: Exception) {
            throw IllegalArgumentException("Update URL is malformed", error)
        }
        require(uri.scheme.equals("https", ignoreCase = true)) {
            "Update URL must use HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "Update URL has no host" }
        require(uri.userInfo == null) { "Update URL must not contain credentials" }
        return raw
    }

    /**
     * Returns a canonical SHA-256 [DigestPair], throwing for null, unsupported
     * algorithms and malformed byte lengths. Callers must use this before
     * creating an installer session or writing a file.
     */
    fun canonicalSha256(digest: DigestPair?): DigestPair {
        val value = digest ?: throw IllegalArgumentException("Missing update digest")
        val algorithm = value.algorithm.trim().lowercase().replace("-", "")
        require(algorithm == "sha256") {
            "Unsupported update digest algorithm: ${value.algorithm}"
        }
        require(value.digest.size == 32) {
            "Malformed SHA-256 digest length: ${value.digest.size} bytes"
        }
        return DigestPair("sha256", value.digest)
    }

    /** Parses the `sha256:<hex>` form carried in intents / release metadata. */
    fun parseSha256Hex(raw: String?): ByteArray {
        val value = raw?.trim().orEmpty()
        require(value.isNotEmpty()) { "Missing update digest" }
        val result = when (val parsed = DigestPair.parseResult(value)) {
            is DigestParseResult.Valid -> parsed.digest
            DigestParseResult.Missing -> throw IllegalArgumentException("Missing update digest")
            DigestParseResult.Malformed -> throw IllegalArgumentException("Malformed update digest")
            is DigestParseResult.UnsupportedAlgorithm ->
                throw IllegalArgumentException("Unsupported update digest algorithm: ${parsed.algorithm}")
        }
        require(result.digest.size == 32) { "Malformed SHA-256 digest length" }
        require(result.digest.joinToString("") { "%02x".format(it) }.length == SHA256_HEX_LENGTH) {
            "Malformed SHA-256 digest"
        }
        return result.digest
    }

    fun packageNamesMatch(expected: String?, actual: String?): Boolean {
        val expectedName = expected?.trim().orEmpty()
        return expectedName.isNotEmpty() && expectedName == actual?.trim()
    }

    /** Constant-time-ish comparison for one signer certificate. */
    fun signingCertificatesMatch(expected: ByteArray?, actual: ByteArray?): Boolean =
        expected != null && actual != null && expected.contentEquals(actual)

    /**
     * Compares complete signer sets. An empty or partially matching set fails:
     * accepting any one matching certificate would let a multi-signer APK
     * smuggle an unexpected signer into an update.
     */
    fun signingCertificatesMatch(expected: List<ByteArray>, actual: List<ByteArray>): Boolean {
        if (expected.isEmpty() || actual.isEmpty() || expected.size != actual.size) return false
        fun subset(first: List<ByteArray>, second: List<ByteArray>): Boolean =
            first.all { firstCert ->
                second.any { secondCert -> firstCert.contentEquals(secondCert) }
            }
        return subset(expected, actual) && subset(actual, expected)
    }
}
