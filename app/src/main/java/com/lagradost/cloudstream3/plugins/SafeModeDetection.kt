package com.lagradost.cloudstream3.plugins

import java.io.File

/**
 * Safe-mode marker detection shared by startup and background workers.
 *
 * Historically the marker lived in the public `Cloudstream3/` folder. Since
 * local plugins moved to app-specific storage and all-files access was
 * removed, that public folder may be unreadable on modern Android, so the
 * app-specific external and internal roots are checked as well.
 */
object SafeModeDetection {
    private const val SAFE_FILE_NAME = "safe"

    /** Ordered locations where a user-created safe-mode marker is honoured. */
    fun candidateDirectories(
        publicFolder: File,
        appExternalFolder: File?,
        appInternalFolder: File?,
    ): List<File> = listOfNotNull(publicFolder, appExternalFolder, appInternalFolder)

    fun hasSafeFile(directories: List<File>): Boolean = directories.any { directory ->
        runCatching {
            if (!directory.exists()) return@runCatching false
            directory.listFiles { _, name ->
                name.equals(SAFE_FILE_NAME, ignoreCase = true)
            }?.isNotEmpty() == true
        }.getOrDefault(false)
    }
}
