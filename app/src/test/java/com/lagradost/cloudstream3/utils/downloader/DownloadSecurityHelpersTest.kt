package com.lagradost.cloudstream3.utils.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSecurityHelpersTest {

    @Test
    fun displayNameSanitizesPathSeparatorsReservedAndEmptyNames() {
        assertEquals("secret.mp4", VideoDownloadManager.getDisplayName("../secret", "mp4"))
        assertEquals("a b.mkv", VideoDownloadManager.getDisplayName("a/b", "mkv"))
        assertEquals("a b.mp4", VideoDownloadManager.getDisplayName("a:b", "mp4"))
        assertEquals("download.mp4", VideoDownloadManager.getDisplayName("", "mp4"))
        assertEquals("download.mp4", VideoDownloadManager.getDisplayName("..", "mp4"))
        assertEquals("download.mp4", VideoDownloadManager.getDisplayName(".", "mp4"))
        assertEquals("name.bin", VideoDownloadManager.getDisplayName("name", ""))
        assertEquals("name.mp4", VideoDownloadManager.getDisplayName("name", "../mp4"))
    }

    @Test
    fun displayNameStripsControlCharactersAndKeepsAUsableStem() {
        val name = VideoDownloadManager.getDisplayName("bad\u0000name\u0007", "mp4")
        assertFalse(name.any { it.isISOControl() })
        assertTrue(name.startsWith("bad"))
        assertTrue(name.endsWith(".mp4"))
    }

    @Test
    fun restorePauseStateRestoresUserAndAutoCausesAndReportsStaleIds() {
        val userPaused = mutableSetOf<Int>()
        val autoPaused = mutableSetOf<Int>()
        val stale = VideoDownloadManager.restorePauseState(
            stored = mapOf(
                1 to VideoDownloadManager.DownloadPauseCause.User,
                2 to VideoDownloadManager.DownloadPauseCause.Auto,
                3 to VideoDownloadManager.DownloadPauseCause.User,
            ),
            validIds = setOf(1, 2),
            userPausedIds = userPaused,
            autoPausedIds = autoPaused,
        )

        assertEquals(setOf(1), userPaused)
        assertEquals(setOf(2), autoPaused)
        assertEquals(setOf(3), stale)
    }

    @Test
    fun restorePauseStateReplacesAConflictingCauseForTheSameId() {
        val userPaused = mutableSetOf(1, 2)
        val autoPaused = mutableSetOf(1, 2)
        val stale = VideoDownloadManager.restorePauseState(
            stored = mapOf(
                1 to VideoDownloadManager.DownloadPauseCause.Auto,
                2 to VideoDownloadManager.DownloadPauseCause.User,
            ),
            validIds = setOf(1, 2),
            userPausedIds = userPaused,
            autoPausedIds = autoPaused,
        )

        assertTrue(stale.isEmpty())
        assertEquals(setOf(2), userPaused)
        assertEquals(setOf(1), autoPaused)
    }
}
