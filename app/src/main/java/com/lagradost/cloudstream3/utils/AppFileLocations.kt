package com.lagradost.cloudstream3.utils

import android.content.Context
import java.io.File

/**
 * Dedicated directories exposed through the app FileProvider.
 *
 * The audit found the provider exposing the whole cache / external-files /
 * external-cache roots, which let any `getUriForFile` caller read unrelated
 * app data. Only these subdirectories are declared in provider_paths.xml.
 */
object AppFileLocations {
    const val UPDATES = "updates"
    const val PLAYLISTS = "playlists"
    const val SHARED = "shared"

    fun updatesDir(context: Context): File = updatesDir(context.cacheDir)

    fun updatesDir(cacheDir: File): File =
        File(cacheDir, UPDATES).apply { mkdirs() }

    fun playlistsDir(context: Context): File =
        File(context.cacheDir, PLAYLISTS).apply { mkdirs() }

    fun sharedDir(context: Context): File =
        File(context.filesDir, SHARED).apply { mkdirs() }
}
