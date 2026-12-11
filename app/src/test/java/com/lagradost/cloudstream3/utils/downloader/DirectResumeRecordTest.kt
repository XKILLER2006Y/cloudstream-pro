package com.lagradost.cloudstream3.utils.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectResumeRecordTest {

    @Test
    fun parsesALengthAndValidator() {
        val record = VideoDownloadManager.parseDirectResumeRecord("d1:1234:abc123")

        assertEquals(1234L, record?.totalLength)
        assertEquals("abc123", record?.validator)
    }

    @Test
    fun parsesAMissingLength() {
        val record = VideoDownloadManager.parseDirectResumeRecord("d1:-:abc123")

        assertNull(record?.totalLength)
        assertEquals("abc123", record?.validator)
    }

    @Test
    fun parsesAMissingValidator() {
        val record = VideoDownloadManager.parseDirectResumeRecord("d1:1234:-")

        assertEquals(1234L, record?.totalLength)
        assertNull(record?.validator)
    }

    @Test
    fun rejectsMalformedAndUnknownRecords() {
        // Legacy records carry no direct identity; the caller resumes on file
        // length alone, exactly as before this format existed.
        assertNull(VideoDownloadManager.parseDirectResumeRecord("1234"))
        assertNull(VideoDownloadManager.parseDirectResumeRecord(""))
        assertNull(VideoDownloadManager.parseDirectResumeRecord("v3:mp4:1:2:x"))
        assertNull(VideoDownloadManager.parseDirectResumeRecord("d1:12"))
        assertNull(VideoDownloadManager.parseDirectResumeRecord("d1:12:ab:cd"))
        assertNull(VideoDownloadManager.parseDirectResumeRecord("d1:abc:def"))
        assertNull(VideoDownloadManager.parseDirectResumeRecord("d1:0:def"))
        assertNull(VideoDownloadManager.parseDirectResumeRecord("d1:-12:def"))
        // A record that holds neither half proves nothing.
        assertNull(VideoDownloadManager.parseDirectResumeRecord("d1:-:-"))
    }

    @Test
    fun legacyResumeIsTrustedOnTheFileLength() {
        assertTrue(
            VideoDownloadManager.isDirectResumeValid(
                record = null,
                contentLength = 500L,
                validator = "abc",
            ),
        )
    }

    @Test
    fun resumeIsValidWhenLengthAndValidatorMatch() {
        val record = VideoDownloadManager.DirectResumeRecord(
            totalLength = 500L,
            validator = "abc",
        )

        assertTrue(VideoDownloadManager.isDirectResumeValid(record, 500L, "abc"))
    }

    @Test
    fun resumeIsInvalidWhenTheLengthChanged() {
        val record = VideoDownloadManager.DirectResumeRecord(
            totalLength = 500L,
            validator = "abc",
        )

        assertFalse(VideoDownloadManager.isDirectResumeValid(record, 501L, "abc"))
    }

    @Test
    fun resumeIsInvalidWhenTheValidatorChanged() {
        val record = VideoDownloadManager.DirectResumeRecord(
            totalLength = 500L,
            validator = "abc",
        )

        assertFalse(VideoDownloadManager.isDirectResumeValid(record, 500L, "def"))
    }

    @Test
    fun resumeIsInvalidWhenTheServerStopsPresentingTheStoredValidator() {
        // Losing the validator removes the only proof of identity; a length
        // match is not enough, because two encodes can share a byte count.
        val record = VideoDownloadManager.DirectResumeRecord(
            totalLength = 500L,
            validator = "abc",
        )

        assertFalse(VideoDownloadManager.isDirectResumeValid(record, 500L, null))
    }

    @Test
    fun aRecordWithoutAValidatorFallsBackToLength() {
        val record = VideoDownloadManager.DirectResumeRecord(
            totalLength = 500L,
            validator = null,
        )

        assertTrue(VideoDownloadManager.isDirectResumeValid(record, 500L, "abc"))
        assertFalse(VideoDownloadManager.isDirectResumeValid(record, 501L, "abc"))
    }

    @Test
    fun aRecordWithoutALengthStillValidatesTheValidator() {
        val record = VideoDownloadManager.DirectResumeRecord(
            totalLength = null,
            validator = "abc",
        )

        assertTrue(VideoDownloadManager.isDirectResumeValid(record, 123L, "abc"))
        assertFalse(VideoDownloadManager.isDirectResumeValid(record, 123L, "def"))
    }

    @Test
    fun validatorPrefersTheEtagAndIgnoresTheWeakPrefix() {
        val strong = VideoDownloadManager.directContentValidator("\"abc\"", "yesterday")
        val weak = VideoDownloadManager.directContentValidator("W/\"abc\"", "yesterday")
        val lastModifiedOnly = VideoDownloadManager.directContentValidator(null, "yesterday")

        assertEquals(strong, weak)
        assertTrue(strong != lastModifiedOnly)
    }

    @Test
    fun validatorIsNullWhenTheServerSendsNeitherHeader() {
        assertNull(VideoDownloadManager.directContentValidator(null, null))
        assertNull(VideoDownloadManager.directContentValidator("  ", "  "))
    }
}
