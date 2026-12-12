package com.lagradost.cloudstream3.ui.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLibraryIndexTest {

    private fun entry(
        name: String,
        folderPath: String = "",
        uri: String = "content://media/$folderPath/$name",
        sizeBytes: Long = 100L,
        lastModified: Long = 0L,
    ) = LocalVideoEntry(
        name = name,
        uri = uri,
        folderPath = folderPath,
        sizeBytes = sizeBytes,
        lastModified = lastModified,
    )

    @Test
    fun videoExtensions_acceptCommonFormatsCaseInsensitively() {
        listOf("movie.mp4", "movie.MKV", "show.webm", "old.avi", "episode.m2ts", "clip.3gp")
            .forEach { assertTrue("$it should be a video", LocalLibraryIndex.isVideoFileName(it)) }
    }

    @Test
    fun videoExtensions_rejectPartialHiddenAndNonVideoFiles() {
        listOf(
            "movie.mp4.part",
            "movie.mp4.tmp",
            ".hidden.mp4",
            "notes.txt",
            "subtitle.srt",
            "archive.zip",
            "noextension",
            "",
            null,
        ).forEach { assertFalse("$it should not be a video", LocalLibraryIndex.isVideoFileName(it)) }
    }

    @Test
    fun build_groupsByFolderAndLabelsRootAsDownloads() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("root.mp4"),
                entry("episode 1.mkv", folderPath = "Show/Season 1"),
                entry("episode 2.mkv", folderPath = "Show/Season 1"),
                entry("film.mp4", folderPath = "Movies"),
            )
        )

        assertEquals(listOf("Downloads", "Movies", "Season 1"), folders.map { it.name })
        assertEquals(1, folders.first { it.name == "Downloads" }.entries.size)
        assertEquals(2, folders.first { it.name == "Season 1" }.entries.size)
    }

    @Test
    fun build_sortsNaturallyWithinFolders() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("Episode 10.mp4", folderPath = "Show"),
                entry("Episode 2.mp4", folderPath = "Show"),
                entry("Episode 1.mp4", folderPath = "Show"),
            )
        )

        assertEquals(
            listOf("Episode 1.mp4", "Episode 2.mp4", "Episode 10.mp4"),
            folders.single().entries.map { it.name }
        )
    }

    @Test
    fun build_isCaseInsensitiveAcrossNames() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("zeta.mp4", folderPath = "b show"),
                entry("alpha.mp4", folderPath = "A Show"),
            )
        )

        assertEquals(listOf("A Show", "b show"), folders.map { it.name })
    }

    @Test
    fun build_dropsNonVideoEntriesAndEmptyFolders() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("movie.mp4", folderPath = "Movies"),
                entry("movie.mp4.part", folderPath = "Movies"),
                entry("notes.txt", folderPath = "Movies"),
                entry("README.txt", folderPath = "Docs"),
            )
        )

        assertEquals(1, folders.size)
        assertEquals("Movies", folders.single().name)
        assertEquals(listOf("movie.mp4"), folders.single().entries.map { it.name })
    }

    @Test
    fun build_deduplicatesIdenticalUris() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("movie.mp4", folderPath = "Movies", uri = "content://same"),
                entry("movie.mp4", folderPath = "Movies", uri = "content://same"),
            )
        )

        assertEquals(1, folders.single().entries.size)
    }

    @Test
    fun build_emptyInputProducesNoFolders() {
        assertTrue(LocalLibraryIndex.build(emptyList()).isEmpty())
    }

    @Test
    fun folderSummaries_sumSizesAndCounts() {
        val folder = LocalLibraryIndex.build(
            listOf(
                entry("a.mp4", folderPath = "Movies", sizeBytes = 100),
                entry("b.mp4", folderPath = "Movies", sizeBytes = 250),
            )
        ).single()

        assertEquals(2, folder.entries.size)
        assertEquals(350L, folder.totalBytes)
    }

    @Test
    fun filter_matchesFolderNameAndKeepsAllEntries() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("a.mp4", folderPath = "Breaking Bad"),
                entry("b.mp4", folderPath = "Breaking Bad"),
                entry("c.mp4", folderPath = "Other"),
            )
        )

        val filtered = LocalLibraryIndex.filter(folders, "breaking")

        assertEquals(1, filtered.size)
        assertEquals(2, filtered.single().entries.size)
    }

    @Test
    fun filter_matchesFileNamesAndTrimsEntries() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("S01E01.mkv", folderPath = "Show"),
                entry("S01E02.mkv", folderPath = "Show"),
                entry("S02E01.mkv", folderPath = "Show"),
            )
        )

        val filtered = LocalLibraryIndex.filter(folders, "s02")

        assertEquals(1, filtered.size)
        assertEquals(listOf("S02E01.mkv"), filtered.single().entries.map { it.name })
    }

    @Test
    fun filter_blankQueryReturnsEverything() {
        val folders = LocalLibraryIndex.build(
            listOf(
                entry("a.mp4", folderPath = "One"),
                entry("b.mp4", folderPath = "Two"),
            )
        )

        assertEquals(folders, LocalLibraryIndex.filter(folders, "   "))
    }

    @Test
    fun filter_withoutMatchesReturnsEmpty() {
        val folders = LocalLibraryIndex.build(listOf(entry("a.mp4", folderPath = "One")))

        assertTrue(LocalLibraryIndex.filter(folders, "zzz").isEmpty())
    }
}
