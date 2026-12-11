package com.lagradost.cloudstream3.utils.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsResumeRecordTest {

    @Test
    fun parsesTheV2FormWrittenBeforeTheSegmentKey() {
        val record = VideoDownloadManager.parseHlsResumeRecord("v2:mp4:12:34567")

        assertEquals(12, record?.segment)
        assertEquals(34_567L, record?.bytes)
        assertNull(record?.nextSegmentKey)
        assertEquals("mp4", record?.extension)
    }

    @Test
    fun parsesAZeroPosition() {
        val record = VideoDownloadManager.parseHlsResumeRecord("v2:ts:0:0")

        assertEquals(0, record?.segment)
        assertEquals(0L, record?.bytes)
        assertEquals("ts", record?.extension)
    }

    @Test
    fun parsesV3WithTheNextSegmentKey() {
        val record = VideoDownloadManager.parseHlsResumeRecord("v3:mp4:12:34567:abc123")

        assertEquals(12, record?.segment)
        assertEquals(34_567L, record?.bytes)
        assertEquals("abc123", record?.nextSegmentKey)
        assertEquals("mp4", record?.extension)
    }

    @Test
    fun parsesV3AtTheEndOfThePlaylist() {
        val record = VideoDownloadManager.parseHlsResumeRecord("v3:mp4:2:100:-")

        assertEquals(2, record?.segment)
        assertEquals(100L, record?.bytes)
        assertNull(record?.nextSegmentKey)
    }

    @Test
    fun rejectsAPreFixRecordBecauseItHasNoByteLength() {
        // Written by builds that persisted only the segment index; resuming on
        // it would append after a fragment-only file that still cannot open.
        assertNull(VideoDownloadManager.parseHlsResumeRecord("12"))
    }

    @Test
    fun rejectsAnUnknownContainer() {
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:webm:3:100"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v3:webm:3:100:abc"))
    }

    @Test
    fun rejectsMalformedRecords() {
        assertNull(VideoDownloadManager.parseHlsResumeRecord(""))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:mp4:abc:100"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:mp4:3:abc"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:mp4:3"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:mp4:3:4:5"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v3:mp4:3:4"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v3:mp4:3:4:5:6"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v4:mp4:3:4:x"))
    }

    @Test
    fun rejectsNegativePositions() {
        // toIntOrNull accepts a leading minus; a resume behind the start of the
        // file is not a position the writer can produce.
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:mp4:-1:100"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v2:mp4:1:-100"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v3:mp4:-1:100:abc"))
        assertNull(VideoDownloadManager.parseHlsResumeRecord("v3:mp4:1:-100:abc"))
    }

    @Test
    fun urlKeyIgnoresExpiringQueryAndFragment() {
        assertEquals(
            VideoDownloadManager.hlsUrlKey("https://cdn.example/seg1.m4s"),
            VideoDownloadManager.hlsUrlKey("https://cdn.example/seg1.m4s?token=expiring#frag"),
        )
    }

    @Test
    fun urlKeyChangesForDifferentSegments() {
        assertFalse(
            VideoDownloadManager.hlsUrlKey("https://cdn.example/seg1.m4s") ==
                VideoDownloadManager.hlsUrlKey("https://cdn.example/seg2.m4s"),
        )
    }

    @Test
    fun resumeIsValidWhenTheNextSegmentStillMatches() {
        val urls = listOf(
            "https://cdn.example/seg0.m4s",
            "https://cdn.example/seg1.m4s",
        )
        val keys = urls.map { VideoDownloadManager.hlsUrlKey(it) }
        val record = VideoDownloadManager.HlsResumeRecord(
            segment = 1,
            bytes = 1_234L,
            nextSegmentKey = keys[1],
        )

        assertTrue(VideoDownloadManager.isHlsResumeRecordValid(record, keys))
    }

    @Test
    fun resumeIsInvalidWhenThePlaylistReordered() {
        val urls = listOf(
            "https://cdn.example/seg0.m4s",
            "https://cdn.example/seg1.m4s",
        )
        val keys = urls.map { VideoDownloadManager.hlsUrlKey(it) }
        val record = VideoDownloadManager.HlsResumeRecord(
            segment = 1,
            bytes = 1_234L,
            nextSegmentKey = VideoDownloadManager.hlsUrlKey("https://cdn.example/other.m4s"),
        )

        assertFalse(VideoDownloadManager.isHlsResumeRecordValid(record, keys))
    }

    @Test
    fun resumeIsInvalidWhenAByteRangeWindowChanges() {
        // Several segments of a ranged playlist share one URL, so the identity
        // has to include the window; otherwise a resume validates against a
        // different sub-range and appends the wrong bytes.
        val oldWindow = listOf("@0:100", "@100:100").map {
            VideoDownloadManager.hlsUrlKey("https://cdn.example/media.bin$it")
        }
        val shiftedWindow = listOf("@0:50", "@50:150").map {
            VideoDownloadManager.hlsUrlKey("https://cdn.example/media.bin$it")
        }
        val record = VideoDownloadManager.HlsResumeRecord(
            segment = 1,
            bytes = 100L,
            nextSegmentKey = oldWindow[1],
        )

        assertTrue(VideoDownloadManager.isHlsResumeRecordValid(record, oldWindow))
        assertFalse(VideoDownloadManager.isHlsResumeRecordValid(record, shiftedWindow))
    }

    @Test
    fun resumeIsInvalidOutsideThePlaylist() {
        val keys = listOf(VideoDownloadManager.hlsUrlKey("https://cdn.example/seg0.m4s"))

        assertFalse(
            VideoDownloadManager.isHlsResumeRecordValid(
                VideoDownloadManager.HlsResumeRecord(segment = 3, bytes = 100L),
                keys,
            ),
        )
        // At the end of the playlist there is no next segment to key against.
        assertFalse(
            VideoDownloadManager.isHlsResumeRecordValid(
                VideoDownloadManager.HlsResumeRecord(
                    segment = 1,
                    bytes = 100L,
                    nextSegmentKey = "abc",
                ),
                keys,
            ),
        )
    }

    @Test
    fun resumeWithoutAKeyFallsBackToTheSegmentIndex() {
        val keys = listOf(VideoDownloadManager.hlsUrlKey("https://cdn.example/seg0.m4s"))

        assertTrue(
            VideoDownloadManager.isHlsResumeRecordValid(
                VideoDownloadManager.HlsResumeRecord(segment = 0, bytes = 0L),
                keys,
            ),
        )
        assertTrue(
            VideoDownloadManager.isHlsResumeRecordValid(
                VideoDownloadManager.HlsResumeRecord(segment = 1, bytes = 100L),
                keys,
            ),
        )
    }

    @Test
    fun writeMarkAdvancesHeaderAndSegmentsTogether() {
        val metadata = VideoDownloadManager.DownloadMetaData(
            id = null,
            linkHash = 1,
            createNotificationCallback = {},
            isHLS = true,
        )

        // The header advances the segment count to zero while counting bytes.
        metadata.markHlsWrite(length = 700L, segmentIndex = -1)
        assertEquals(0, metadata.hlsWrittenProgress)
        assertEquals(700L, metadata.hlsWrittenBytes)

        metadata.markHlsWrite(length = 100L, segmentIndex = 0)
        assertEquals(1, metadata.hlsWrittenProgress)
        assertEquals(800L, metadata.hlsWrittenBytes)
    }

    @Test
    fun writeMarkCanBeResetToAVerifiedFileEnd() {
        val metadata = VideoDownloadManager.DownloadMetaData(
            id = null,
            linkHash = 1,
            createNotificationCallback = {},
            isHLS = true,
        )

        metadata.markHlsWrite(length = 700L, segmentIndex = -1)
        metadata.resetHlsMark(segment = 5, bytes = 4_000L)

        assertEquals(5, metadata.hlsWrittenProgress)
        assertEquals(4_000L, metadata.hlsWrittenBytes)
    }
}
