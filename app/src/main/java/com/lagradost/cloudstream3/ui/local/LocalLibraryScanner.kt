package com.lagradost.cloudstream3.ui.local

import android.content.Context
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getBasePath
import com.lagradost.safefile.SafeFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the configured download folder (SAF tree or plain path) into [LocalLibraryFolder]s.
 *
 * Downloads land in `<base>/<show>/<folder>/<file>`, so the walk is recursive with a depth and
 * file cap to keep slow SAF providers from hanging the screen. Read failures are swallowed:
 * partial results beat an empty screen.
 */
object LocalLibraryScanner {
    const val MAX_DEPTH = 6
    const val MAX_FILES = 2000

    data class ScanResult(
        val folders: List<LocalLibraryFolder>,
        val truncated: Boolean,
    )

    suspend fun scan(context: Context, maxDepth: Int = MAX_DEPTH): ScanResult =
        withContext(Dispatchers.IO) {
            val root = context.getBasePath().first
                ?: return@withContext ScanResult(emptyList(), false)

            val entries = ArrayList<LocalVideoEntry>()
            var truncated = false
            var visitedEntries = 0

            fun walk(directory: SafeFile, folderPath: String, depth: Int) {
                if (truncated) return
                val files = directory.listFiles() ?: return
                for (file in files) {
                    // Count every visited entry, not only videos: a folder with thousands of
                    // non-video files or nested directories must not scan unbounded.
                    if (visitedEntries >= MAX_FILES) {
                        truncated = true
                        return
                    }
                    visitedEntries++
                    val name = file.name() ?: continue
                    if (name.startsWith(".")) continue
                    if (file.isDirectory() == true) {
                        if (depth < maxDepth) {
                            walk(file, joinPath(folderPath, name), depth + 1)
                        }
                        continue
                    }
                    if (!LocalLibraryIndex.isVideoFileName(name)) continue
                    val uri = file.uri() ?: continue
                    entries.add(
                        LocalVideoEntry(
                            name = name,
                            uri = uri.toString(),
                            folderPath = folderPath,
                            sizeBytes = file.length() ?: 0L,
                            lastModified = file.lastModified() ?: 0L,
                        )
                    )
                }
            }

            try {
                walk(root, "", 0)
            } catch (_: Throwable) {
                // A flaky provider should still surface what was indexed so far.
            }
            ScanResult(LocalLibraryIndex.build(entries), truncated)
        }

    private fun joinPath(parent: String, name: String): String =
        if (parent.isEmpty()) name else "$parent/$name"
}
