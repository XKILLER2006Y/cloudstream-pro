package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentEncodingTest {

    @Test
    fun encodesEachPathSegmentAndPreservesSlashSeparators() {
        val encoded = Torrent.encodeTorrentPath("Season 1/Episode 01 [1080p].mkv")
        assertEquals("Season%201/Episode%2001%20%5B1080p%5D.mkv", encoded)
        assertFalse("Spaces must not be encoded as form '+'", encoded.contains("+"))
        assertFalse(encoded.contains("%2F"))
    }

    @Test
    fun encodesUnicodeAndReservedCharactersAsUtf8() {
        assertEquals("caf%C3%A9%20%26%20bar.mkv", Torrent.encodeTorrentPath("café & bar.mkv"))
        assertEquals("a%2Bb/c%23d.mkv", Torrent.encodeTorrentPath("a+b/c#d.mkv"))
    }

    @Test
    fun streamUrlUsesTheEncodedPathAndKeepsTheQuery() {
        val file = Torrent.TorrentFileStat(
            id = 2,
            path = "Season 1/Episode 01 [1080p].mkv",
            length = 100L,
        )
        val status = Torrent.TorrentStatus(
            title = "",
            poster = "",
            data = null,
            timestamp = 0L,
            name = null,
            hash = "abc123",
            stat = 0,
            statString = "",
            loadedSize = null,
            torrentSize = null,
            preloadedBytes = null,
            preloadSize = null,
            downloadSpeed = null,
            uploadSpeed = null,
            totalPeers = null,
            pendingPeers = null,
            activePeers = null,
            connectedSeeders = null,
            halfOpenPeers = null,
            bytesWritten = null,
            bytesWrittenData = null,
            bytesRead = null,
            bytesReadData = null,
            bytesReadUsefulData = null,
            chunksWritten = null,
            chunksRead = null,
            chunksReadUseful = null,
            chunksReadWasted = null,
            piecesDirtiedGood = null,
            piecesDirtiedBad = null,
            durationSeconds = null,
            bitRate = null,
            fileStats = listOf(file),
            trackers = null,
        )

        val url = status.streamUrl("http://old.example/stream?index=2")
        val suffix = url.substringAfter("/stream/")
        assertEquals(
            "Season%201/Episode%2001%20%5B1080p%5D.mkv?link=abc123&index=2&play",
            suffix,
        )
        assertTrue(url.contains("index=2"))
    }
}
