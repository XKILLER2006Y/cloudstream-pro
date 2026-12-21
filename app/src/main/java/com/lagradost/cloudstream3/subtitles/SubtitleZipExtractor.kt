package com.lagradost.cloudstream3.subtitles

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

internal object SubtitleZipLimits {
    const val MAX_DOWNLOAD_BYTES: Long = 32L * 1024 * 1024
    const val MAX_ENTRIES: Int = 256
    const val MAX_ENTRY_BYTES: Long = 16L * 1024 * 1024
    const val MAX_TOTAL_BYTES: Long = 64L * 1024 * 1024
}

internal class SubtitleZipLimitException(message: String) : IOException(message)

internal object SubtitleZipExtractor {
    /**
     * Copies [source] into [sink] failing once more than [maxBytes] would be
     * written. Nothing beyond the limit is written to the sink.
     */
    fun copyBounded(
        source: InputStream,
        sink: OutputStream,
        maxBytes: Long,
        what: String = "Subtitle zip",
    ): Long {
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = source.read(buffer)
            if (read == -1) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) {
                throw SubtitleZipLimitException("$what exceeds $maxBytes bytes")
            }
            sink.write(buffer, 0, read)
        }
        return total
    }

    /**
     * Extracts regular files from [zipFile] into temp files with hard limits on
     * entry count, per-entry uncompressed bytes and total uncompressed bytes.
     * Any partially extracted temp files are deleted when a limit is exceeded
     * or extraction fails.
     */
    fun extract(
        zipFile: File,
        maxEntries: Int = SubtitleZipLimits.MAX_ENTRIES,
        maxEntryBytes: Long = SubtitleZipLimits.MAX_ENTRY_BYTES,
        maxTotalBytes: Long = SubtitleZipLimits.MAX_TOTAL_BYTES,
        createTempFile: () -> File = {
            File.createTempFile("unzipped-subtitle", ".tmp")
        },
        onTempFileCreated: (File) -> Unit = {},
    ): List<Pair<String, File>> {
        val extracted = mutableListOf<Pair<String, File>>()
        var entryCount = 0
        var totalBytes = 0L
        val buffer = ByteArray(8 * 1024)
        try {
            ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > maxEntries) {
                        throw SubtitleZipLimitException(
                            "Subtitle zip has more than $maxEntries entries"
                        )
                    }
                    if (!entry.isDirectory) {
                        val declaredSize = entry.size
                        if (declaredSize > maxEntryBytes) {
                            throw SubtitleZipLimitException(
                                "Subtitle zip entry '${entry.name}' exceeds $maxEntryBytes bytes"
                            )
                        }
                        val tempFile = createTempFile()
                        onTempFileCreated(tempFile)
                        var entryBytes = 0L
                        try {
                            tempFile.outputStream().buffered().use { out ->
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read == -1) break
                                    if (read == 0) continue
                                    entryBytes += read
                                    if (entryBytes > maxEntryBytes) {
                                        throw SubtitleZipLimitException(
                                            "Subtitle zip entry '${entry.name}' exceeds $maxEntryBytes bytes"
                                        )
                                    }
                                    totalBytes += read
                                    if (totalBytes > maxTotalBytes) {
                                        throw SubtitleZipLimitException(
                                            "Subtitle zip exceeds $maxTotalBytes uncompressed bytes"
                                        )
                                    }
                                    out.write(buffer, 0, read)
                                }
                            }
                        } catch (t: Throwable) {
                            tempFile.delete()
                            throw t
                        }
                        extracted.add(entry.name to tempFile)
                    }
                    entry = zip.nextEntry
                }
            }
            return extracted
        } catch (t: Throwable) {
            extracted.forEach { it.second.delete() }
            throw t
        }
    }
}
