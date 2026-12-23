package com.lagradost.cloudstream3.plugins

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Pure file synchronisation for local plugins.
 *
 * Local plugins are loaded from app-specific external storage, but older
 * installs (and users who deploy over adb) also write to the public
 * `Cloudstream3/plugins` folder. Keeping both copies without a plan caused two
 * audit bugs: a same-length source update was ignored, and deleting the copied
 * file left the source to resurrect the plugin on the next launch.
 */
object LocalPluginSync {
    data class Plan(
        val copies: List<Pair<File, File>>,
        val prunes: List<File>,
        val mirroredNames: Set<String>,
    )

    /** Result of probing the legacy public plugin directory. */
    sealed class LegacyListing {
        data class Readable(val files: List<File>) : LegacyListing()
        object Absent : LegacyListing()
        object Unreadable : LegacyListing()
    }

    /**
     * Distinguishes a missing legacy directory from one that exists but cannot
     * be listed (for example under scoped storage). Unreadable must not be
     * treated as empty, or every mirrored plugin would be pruned.
     *
     * When [directoryExists] is false, [parentListing] is consulted: scoped
     * storage can make an existing directory appear absent while also hiding
     * the parent listing. Only a listable parent that proves the directory is
     * missing yields [LegacyListing.Absent].
     */
    fun classifyLegacyDirectory(
        directoryName: String,
        directoryExists: Boolean?,
        listFiles: () -> Array<File>?,
        parentListing: () -> Array<File>?,
    ): LegacyListing {
        if (directoryExists == null) return LegacyListing.Unreadable
        if (!directoryExists) {
            val siblings = runCatching(parentListing).getOrNull()
                ?: return LegacyListing.Unreadable
            if (siblings.none { it.name == directoryName }) return LegacyListing.Absent
        }
        val files = runCatching(listFiles).getOrNull() ?: return LegacyListing.Unreadable
        return LegacyListing.Readable(files.toList())
    }

    fun readLegacyDirectory(
        directory: File,
        legacyPublicStorageRestricted: Boolean = false,
    ): LegacyListing {
        val listing = classifyLegacyDirectory(
            directoryName = directory.name,
            directoryExists = runCatching { directory.exists() }.getOrNull(),
            listFiles = { runCatching { directory.listFiles() }.getOrNull() },
            parentListing = { runCatching { directory.parentFile?.listFiles() }.getOrNull() },
        )
        // Under scoped storage the public folder is hidden from direct path
        // access (and parent listings can be filtered), so a false "absent"
        // result must not prune previously mirrored app-specific plugins.
        return if (legacyPublicStorageRestricted && listing is LegacyListing.Absent) {
            LegacyListing.Unreadable
        } else {
            listing
        }
    }

    /** Byte-for-byte comparison; length alone misses same-size source updates. */
    fun sameContent(first: File, second: File): Boolean {
        if (!first.isFile || !second.isFile) return false
        if (first.length() != second.length()) return false
        return runCatching {
            first.inputStream().use { a ->
                second.inputStream().use { b ->
                    val firstBuffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    val secondBuffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val firstRead = a.read(firstBuffer)
                        val secondRead = b.read(secondBuffer)
                        if (firstRead != secondRead) return@runCatching false
                        if (firstRead < 0) return@runCatching true
                        for (index in 0 until firstRead) {
                            if (firstBuffer[index] != secondBuffer[index]) return@runCatching false
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    true
                }
            }
        }.getOrDefault(false)
    }

    /**
     * Builds the copy/prune plan. Only files previously mirrored from the
     * legacy folder are pruned when the legacy source disappears; files the
     * user placed directly in app-specific storage are never touched.
     */
    fun plan(
        primaryDirectory: File,
        legacyFiles: List<File>,
        previouslyMirrored: Set<String>,
    ): Plan {
        if (primaryDirectory.absoluteFile == legacyFiles.firstOrNull()?.parentFile?.absoluteFile) {
            return Plan(emptyList(), emptyList(), legacyFiles.map { it.name }.toSet())
        }

        val legacyByName = legacyFiles.filter { it.isFile }.associateBy { it.name }
        val copies = legacyByName.mapNotNull { (name, source) ->
            val destination = File(primaryDirectory, name)
            if (!destination.isFile || !sameContent(source, destination)) {
                source to destination
            } else {
                null
            }
        }

        val prunes = previouslyMirrored
            .filterNot { legacyByName.containsKey(it) }
            .map { File(primaryDirectory, it) }
            .filter { it.isFile }

        return Plan(copies, prunes, legacyByName.keys)
    }

    /**
     * Plan from a probed legacy listing: an unreadable legacy directory keeps
     * existing mirrors and tracking untouched, while an absent directory is
     * treated as "no legacy sources" and prunes previously mirrored copies.
     */
    fun plan(
        primaryDirectory: File,
        legacyListing: LegacyListing,
        previouslyMirrored: Set<String>,
    ): Plan {
        val legacyFiles = when (legacyListing) {
            LegacyListing.Absent -> emptyList()
            LegacyListing.Unreadable -> return Plan(
                copies = emptyList(),
                prunes = emptyList(),
                mirroredNames = previouslyMirrored,
            )
            is LegacyListing.Readable -> legacyListing.files
        }
        return plan(primaryDirectory, legacyFiles, previouslyMirrored)
    }

    /**
     * Deletes both copies of a local plugin. Returns true only when neither
     * copy remains, so a failed source deletion cannot let it resurrect.
     *
     * Both files are backed up in their own directories before either delete.
     * Source is removed first; if destination deletion then fails, source is
     * restored from its backup so a partial failure never loses a copy.
     */
    fun deleteBoth(destination: File, source: File?): Boolean {
        return deleteBothWith(destination, source) { it.delete() }
    }

    internal fun deleteBothWith(
        destination: File,
        source: File?,
        delete: (File) -> Boolean,
    ): Boolean {
        val sourceFile = source?.takeIf { it.absoluteFile != destination.absoluteFile }
        val targets = buildList {
            if (destination.exists()) add(destination)
            if (sourceFile != null && sourceFile.exists()) add(sourceFile)
        }
        if (targets.isEmpty()) return true
        if (targets.size == 1) return deleteAndConfirm(targets.single(), delete)
        if (!destination.isFile || sourceFile == null || !sourceFile.isFile) {
            // Plugin entries are files; refuse rather than risk a partial recursive delete.
            return false
        }

        val destinationBackup = runCatching { backupFile(destination) }.getOrNull() ?: return false
        val sourceBackup = runCatching { backupFile(sourceFile) }.getOrNull() ?: run {
            runCatching { destinationBackup.delete() }
            return false
        }
        var keepSourceBackup = false
        try {
            if (!deleteAndConfirm(sourceFile, delete)) return false
            if (!deleteAndConfirm(destination, delete)) {
                if (!restoreBackup(sourceBackup, sourceFile)) {
                    keepSourceBackup = true
                }
                return false
            }
            return true
        } finally {
            runCatching { destinationBackup.delete() }
            if (!keepSourceBackup) {
                runCatching { sourceBackup.delete() }
            }
        }
    }

    private fun deleteAndConfirm(target: File, delete: (File) -> Boolean): Boolean {
        if (!target.exists()) return true
        runCatching { delete(target) }
        return !target.exists()
    }

    private fun backupFile(target: File): File {
        val parent = target.absoluteFile.parentFile
            ?: throw IOException("No parent directory for ${target.path}")
        if (!parent.isDirectory) throw IOException("Parent directory is unavailable: ${parent.path}")
        val backup = File.createTempFile(".${target.name}.", ".delete-backup", parent)
        try {
            target.copyTo(backup, overwrite = true)
            backup.setLastModified(target.lastModified())
        } catch (t: Throwable) {
            runCatching { backup.delete() }
            throw t
        }
        return backup
    }

    private fun restoreBackup(backup: File, target: File): Boolean {
        return runCatching {
            Files.move(
                backup.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return "sha256-" + digest.digest().joinToString("") { "%02x".format(it) }
    }
}
