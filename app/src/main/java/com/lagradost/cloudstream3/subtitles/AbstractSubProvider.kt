package com.lagradost.cloudstream3.subtitles

import androidx.core.net.toUri
import com.lagradost.cloudstream3.MainActivity.Companion.deleteFileOnExit
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import okio.BufferedSource
import java.io.File

/**
 * A builder for subtitle files.
 * @see addUrl
 * @see addFile
 */
class SubtitleResource {
    fun downloadFile(source: BufferedSource): File {
        val file = File.createTempFile("temp-subtitle", ".tmp")
        deleteFileOnExit(file)
        try {
            source.use { src ->
                file.outputStream().buffered().use { sink ->
                    src.inputStream().use { input ->
                        SubtitleZipExtractor.copyBounded(
                            source = input,
                            sink = sink,
                            maxBytes = SubtitleZipLimits.MAX_DOWNLOAD_BYTES,
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            file.delete()
            throw t
        }

        return file
    }

    private fun unzip(file: File): List<Pair<String, File>> =
        SubtitleZipExtractor.extract(
            zipFile = file,
            maxEntries = SubtitleZipLimits.MAX_ENTRIES,
            maxEntryBytes = SubtitleZipLimits.MAX_ENTRY_BYTES,
            maxTotalBytes = SubtitleZipLimits.MAX_TOTAL_BYTES,
            createTempFile = { File.createTempFile("unzipped-subtitle", ".tmp") },
            onTempFileCreated = { deleteFileOnExit(it) },
        )

    data class SingleSubtitleResource(
        val name: String?,
        val url: String,
        val origin: SubtitleOrigin
    )

    private var resources: MutableList<SingleSubtitleResource> = mutableListOf()

    fun getSubtitles(): List<SingleSubtitleResource> {
        return resources.toList()
    }

    fun addUrl(url: String?, name: String? = null) {
        if (url == null) return
        this.resources.add(
            SingleSubtitleResource(name, url, SubtitleOrigin.URL)
        )
    }

    fun addFile(file: File, name: String? = null) {
        this.resources.add(
            SingleSubtitleResource(name, file.toUri().toString(), SubtitleOrigin.DOWNLOADED_FILE)
        )
        deleteFileOnExit(file)
    }

    suspend fun addZipUrl(
        url: String,
        nameGenerator: (String, File) -> String? = { _, _ -> null }
    ) {
        var zip: File? = null
        try {
            zip = app.get(url).okhttpResponse.use { okResponse ->
                if (!okResponse.isSuccessful) {
                    throw IllegalStateException("Failed to download subtitle zip from $url: HTTP ${okResponse.code}")
                }
                downloadFile(okResponse.body.source())
            }
            val realFiles = unzip(zip)
            zip.deleteRecursively()
            zip = null
            realFiles.forEach { (name, subtitleFile) ->
                addFile(subtitleFile, nameGenerator(name, subtitleFile))
            }
        } finally {
            zip?.deleteRecursively()
        }
    }
}

