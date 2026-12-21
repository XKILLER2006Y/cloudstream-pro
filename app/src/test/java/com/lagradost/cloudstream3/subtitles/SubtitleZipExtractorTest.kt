package com.lagradost.cloudstream3.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubtitleZipExtractorTest {

    @Test
    fun copyBoundedWritesUpToTheLimitAndRejectsOverflow() {
        val sink = ByteArrayOutputStream()
        val written = SubtitleZipExtractor.copyBounded(
            source = ByteArrayInputStream(ByteArray(100) { 1 }),
            sink = sink,
            maxBytes = 100,
        )
        assertEquals(100L, written)
        assertEquals(100, sink.size())

        val partialSink = ByteArrayOutputStream()
        try {
            SubtitleZipExtractor.copyBounded(
                source = ByteArrayInputStream(ByteArray(101) { 1 }),
                sink = partialSink,
                maxBytes = 100,
            )
            fail("Expected overflow to be rejected")
        } catch (expected: SubtitleZipLimitException) {
            assertTrue(expected.message.orEmpty().contains("100"))
        }
        assertTrue(partialSink.size() <= 100)
    }

    @Test
    fun extractRejectsTooManyEntriesAndDeletesPartialFiles() {
        val directory = createTempDir()
        val zip = File(directory, "many.zip")
        createZip(zip, listOf("a.srt" to ByteArray(4), "b.srt" to ByteArray(4), "c.srt" to ByteArray(4)))
        val created = mutableListOf<File>()
        try {
            SubtitleZipExtractor.extract(
                zipFile = zip,
                maxEntries = 2,
                maxEntryBytes = 1024,
                maxTotalBytes = 4096,
                createTempFile = {
                    File.createTempFile("subtitle-test", ".tmp", directory).also { created += it }
                },
            )
            fail("Expected the entry count limit to be enforced")
        } catch (expected: SubtitleZipLimitException) {
            assertTrue(expected.message.orEmpty().contains("2 entries"))
        }
        assertEquals(2, created.size)
        assertTrue(created.all { !it.exists() })
    }

    @Test
    fun extractRejectsAnOversizedEntryAndDeletesPartialFiles() {
        val directory = createTempDir()
        val zip = File(directory, "large-entry.zip")
        createZip(zip, listOf("large.srt" to ByteArray(100)))
        val created = mutableListOf<File>()
        try {
            SubtitleZipExtractor.extract(
                zipFile = zip,
                maxEntries = 10,
                maxEntryBytes = 50,
                maxTotalBytes = 4096,
                createTempFile = {
                    File.createTempFile("subtitle-test", ".tmp", directory).also { created += it }
                },
            )
            fail("Expected the per-entry limit to be enforced")
        } catch (expected: SubtitleZipLimitException) {
            assertTrue(expected.message.orEmpty().contains("50"))
        }
        assertTrue(created.all { !it.exists() })
    }

    @Test
    fun extractRejectsTheTotalLimitAndDeletesEveryPartialFile() {
        val directory = createTempDir()
        val zip = File(directory, "total.zip")
        createZip(zip, listOf("a.srt" to ByteArray(40), "b.srt" to ByteArray(40)))
        val created = mutableListOf<File>()
        try {
            SubtitleZipExtractor.extract(
                zipFile = zip,
                maxEntries = 10,
                maxEntryBytes = 1024,
                maxTotalBytes = 60,
                createTempFile = {
                    File.createTempFile("subtitle-test", ".tmp", directory).also { created += it }
                },
            )
            fail("Expected the total size limit to be enforced")
        } catch (expected: SubtitleZipLimitException) {
            assertTrue(expected.message.orEmpty().contains("60"))
        }
        assertEquals(2, created.size)
        assertTrue(created.all { !it.exists() })
    }

    @Test
    fun extractReturnsRegularEntriesAndSkipsDirectories() {
        val directory = createTempDir()
        val zip = File(directory, "normal.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            out.putNextEntry(ZipEntry("folder/"))
            out.closeEntry()
            out.putNextEntry(ZipEntry("folder/movie.srt"))
            out.write("subtitle".toByteArray())
            out.closeEntry()
        }
        val created = mutableListOf<File>()
        try {
            val entries = SubtitleZipExtractor.extract(
                zipFile = zip,
                createTempFile = {
                    File.createTempFile("subtitle-test", ".tmp", directory).also { created += it }
                },
            )
            assertEquals(1, entries.size)
            assertEquals("folder/movie.srt", entries.single().first)
            assertEquals("subtitle", entries.single().second.readText())
        } finally {
            created.forEach { it.delete() }
            directory.deleteRecursively()
        }
    }

    private fun createTempDir(): File =
        File.createTempFile("subtitle-zip-test", "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }

    private fun createZip(file: File, entries: List<Pair<String, ByteArray>>) {
        ZipOutputStream(file.outputStream().buffered()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }
}
