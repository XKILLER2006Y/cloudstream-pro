package com.lagradost.cloudstream3.ui.local

/**
 * A video file discovered under the download folder.
 *
 * [folderPath] is slash separated and relative to the scanned root, "" for files in the root.
 * Android types are deliberately absent so the index is testable on the JVM.
 */
data class LocalVideoEntry(
    val name: String,
    val uri: String,
    val folderPath: String,
    val sizeBytes: Long,
    val lastModified: Long,
)

data class LocalLibraryFolder(
    val path: String,
    val name: String,
    val entries: List<LocalVideoEntry>,
) {
    val totalBytes: Long get() = entries.sumOf { it.sizeBytes }
}

/**
 * Turns raw file entries into the folder list shown by [LocalLibrarySheet].
 *
 * The download folder mixes real videos with partial files (.part/.tmp), hidden files and
 * whatever else the user dropped there, so everything that is not a playable video extension
 * gets dropped before grouping.
 */
object LocalLibraryIndex {
    val VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "wmv", "flv",
        "ts", "m2ts", "mts", "mpg", "mpeg", "3gp", "ogv", "rmvb",
    )

    private const val ROOT_FOLDER_NAME = "Downloads"

    /**
     * Natural ordering so "Episode 2" sorts before "Episode 10". Comparison is case insensitive
     * and falls back to length when one name is a prefix of the other.
     */
    val naturalNameComparator: Comparator<String> =
        Comparator { first, second -> compareNaturally(first, second) }

    private fun compareNaturally(first: String, second: String): Int {
        var a = 0
        var b = 0
        while (a < first.length && b < second.length) {
            val charA = first[a]
            val charB = second[b]
            if (charA.isDigit() && charB.isDigit()) {
                val startA = a
                val startB = b
                while (a < first.length && first[a].isDigit()) a++
                while (b < second.length && second[b].isDigit()) b++
                val numberA = first.substring(startA, a).trimStart('0')
                val numberB = second.substring(startB, b).trimStart('0')
                if (numberA.length != numberB.length) return numberA.length - numberB.length
                val byValue = numberA.compareTo(numberB)
                if (byValue != 0) return byValue
            } else {
                val byChar = charA.lowercaseChar().compareTo(charB.lowercaseChar())
                if (byChar != 0) return byChar
                a++
                b++
            }
        }
        return (first.length - a) - (second.length - b)
    }

    fun isVideoFileName(name: String?): Boolean {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        if (trimmed.endsWith(".part", ignoreCase = true)) return false
        if (trimmed.endsWith(".tmp", ignoreCase = true)) return false
        val extension = trimmed.substringAfterLast('.', "").lowercase()
        return extension in VIDEO_EXTENSIONS
    }

    fun folderDisplayName(folderPath: String): String {
        val segment = folderPath.trim('/').substringAfterLast('/')
        return segment.ifBlank { ROOT_FOLDER_NAME }
    }

    fun build(entries: List<LocalVideoEntry>): List<LocalLibraryFolder> =
        entries
            .asSequence()
            .filter { isVideoFileName(it.name) }
            .distinctBy { it.uri }
            .groupBy { it.folderPath.trim('/') }
            .map { (path, files) ->
                LocalLibraryFolder(
                    path = path,
                    name = folderDisplayName(path),
                    entries = files.sortedWith(compareBy(naturalNameComparator) { it.name }),
                )
            }
            .sortedWith(compareBy(naturalNameComparator) { it.name })

    /** Keeps whole folders whose name matches and trims file lists to the matching entries. */
    fun filter(folders: List<LocalLibraryFolder>, query: String): List<LocalLibraryFolder> {
        val needle = query.trim()
        if (needle.isEmpty()) return folders
        return folders.mapNotNull { folder ->
            if (folder.name.contains(needle, ignoreCase = true)) return@mapNotNull folder
            val matches = folder.entries.filter { it.name.contains(needle, ignoreCase = true) }
            if (matches.isEmpty()) null else folder.copy(entries = matches)
        }
    }
}
