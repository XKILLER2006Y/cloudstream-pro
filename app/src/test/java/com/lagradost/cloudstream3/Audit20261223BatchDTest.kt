package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.plugins.RepositoryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class Audit20261223BatchDTest {

    private fun tempDir(): File =
        Files.createTempDirectory("cs-batchd-test").toFile().apply { deleteOnExit() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun streamPluginBodyAcceptsExactByteCapAndHashesIncrementally() {
        val root = tempDir()
        try {
            val payload = ByteArray(1024) { (it * 7).toByte() }
            val out = File(root, "plugin.tmp")

            val hash = RepositoryManager.streamPluginBody(
                ByteArrayInputStream(payload),
                out,
                maxBytes = payload.size.toLong(),
            )

            assertTrue(out.readBytes().contentEquals(payload))
            assertEquals("sha256-${sha256(payload)}", hash)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun streamPluginBodyStopsAtCapWithoutWritingPastIt() {
        val root = tempDir()
        try {
            val out = File(root, "plugin.tmp")
            val cap = 20_000L
            val payload = ByteArray(25_000) { it.toByte() }

            val failure = assertThrows(IllegalStateException::class.java) {
                RepositoryManager.streamPluginBody(
                    ByteArrayInputStream(payload),
                    out,
                    maxBytes = cap,
                )
            }

            assertTrue(failure.message.orEmpty().contains("exceeds"))
            assertTrue("staged bytes ${out.length()} exceeded cap $cap", out.length() <= cap)
            assertTrue("oversized body should be cut before completion", out.length() < payload.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stagePluginDownloadCleansTempFileWhenOversized() {
        val root = tempDir()
        try {
            val staging = File(root, "staging")
            val target = File(root, "plugin.cs3")
            val payload = ByteArray(10_000) { it.toByte() }

            assertThrows(IllegalStateException::class.java) {
                RepositoryManager.stagePluginDownload(
                    ByteArrayInputStream(payload),
                    target,
                    staging,
                    maxBytes = 4096L,
                )
            }

            assertTrue(staging.isDirectory)
            assertEquals(0, staging.listFiles()?.size ?: 0)
            assertFalse(target.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadPluginToFileStreamsIntoBoundedStagingDirectory() {
        val source = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/plugins/RepositoryManager.kt"
        ).readText()

        assertTrue(source.contains("File(context.cacheDir, \"plugin_staging\")"))
        assertTrue(source.contains("stagePluginDownload(httpResponse.body.byteStream(), file, stagingDir)"))
        assertTrue(source.contains("if (total > maxBytes - read.toLong())"))
        assertFalse(source.contains("bodyStream.copyTo(fileSteam)"))
        assertTrue(RepositoryManager.MAX_PLUGIN_DOWNLOAD_BYTES > 0L)
    }

    private fun resolveProjectFile(path: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        throw IllegalStateException("Unable to resolve $path")
    }
}
