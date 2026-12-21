package com.lagradost.cloudstream3.ui.settings

import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.DigestParseResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.DigestException
import java.security.MessageDigest

class ApkUpdaterDigestTest {

    private val content = "verified update payload".toByteArray()
    private val validDigest = MessageDigest.getInstance("SHA-256").digest(content)
    private val validHex = validDigest.joinToString("") { "%02x".format(it) }

    @Test
    fun parseResultDistinguishesMissingMalformedUnsupportedAndValid() {
        assertTrue(DigestPair.parseResult(null) is DigestParseResult.Missing)
        assertTrue(DigestPair.parseResult("   ") is DigestParseResult.Missing)
        assertTrue(
            DigestPair.parseResult("noseparator") is DigestParseResult.Malformed
        )
        assertTrue(DigestPair.parseResult("sha256-") is DigestParseResult.Malformed)
        assertTrue(DigestPair.parseResult("sha256-xyz") is DigestParseResult.Malformed)
        assertTrue(
            DigestPair.parseResult("md5-${"00".repeat(16)}")
                is DigestParseResult.UnsupportedAlgorithm
        )

        val colon = DigestPair.parseResult("SHA256:$validHex")
        assertTrue(colon is DigestParseResult.Valid)
        assertEquals("sha256", (colon as DigestParseResult.Valid).digest.algorithm)
        assertArrayEquals(validDigest, colon.digest.digest)

        val dash = DigestPair.parseResult("sha256-$validHex")
        assertTrue(dash is DigestParseResult.Valid)
        assertArrayEquals(validDigest, (dash as DigestParseResult.Valid).digest.digest)
    }

    @Test
    fun parseStillReturnsNullForAnythingNotVerifiable() {
        assertNull(DigestPair.parse(null))
        assertNotNull(DigestPair.parse("sha256-$validHex"))
        assertNull(DigestPair.parse("md5-${"00".repeat(16)}"))
        assertNull(DigestPair.parse("sha256-abc"))
        assertNull(DigestPair.parse("noseparator"))
        assertNotNull(DigestPair.parse("sha256:$validHex"))
    }

    @Test
    fun transferWritesAndVerifiesAValidDigest() = runBlocking {
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        ApkUpdater.transfer(
            writeStream = output,
            readStream = ByteArrayInputStream(content),
            length = content.size.toLong(),
            downloadProgress = { done, _ -> progress += done },
            digest = DigestPair("sha256", validDigest),
        )

        assertArrayEquals(content, output.toByteArray())
        assertEquals(content.size.toLong(), progress.last())
    }

    @Test
    fun transferFailsClosedForMissingUnsupportedOrMalformedDigests() = runBlocking {
        val missingOutput = ByteArrayOutputStream()
        assertTrue(
            transferFailure {
                ApkUpdater.transfer(
                    missingOutput,
                    ByteArrayInputStream(content),
                    content.size.toLong(),
                    { _, _ -> },
                    null,
                )
            } is DigestException
        )
        assertEquals(0, missingOutput.size())

        assertTrue(
            transferFailure {
                ApkUpdater.transfer(
                    ByteArrayOutputStream(),
                    ByteArrayInputStream(content),
                    content.size.toLong(),
                    { _, _ -> },
                    DigestPair("md5", ByteArray(32)),
                )
            } is DigestException
        )

        assertTrue(
            transferFailure {
                ApkUpdater.transfer(
                    ByteArrayOutputStream(),
                    ByteArrayInputStream(content),
                    content.size.toLong(),
                    { _, _ -> },
                    DigestPair("sha256", ByteArray(16)),
                )
            } is DigestException
        )
    }

    @Test
    fun transferRejectsAMismatchedDigest() = runBlocking {
        val wrongDigest = MessageDigest.getInstance("SHA-256").digest("other".toByteArray())
        assertTrue(
            transferFailure {
                ApkUpdater.transfer(
                    ByteArrayOutputStream(),
                    ByteArrayInputStream(content),
                    content.size.toLong(),
                    { _, _ -> },
                    DigestPair("sha256", wrongDigest),
                )
            } is DigestException
        )
    }

    private suspend fun transferFailure(block: suspend () -> Unit): Throwable? =
        try {
            block()
            null
        } catch (error: Throwable) {
            error
        }
}
