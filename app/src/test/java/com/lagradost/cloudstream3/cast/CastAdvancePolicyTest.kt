package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastAdvancePolicyTest {
    @Test
    fun `queues the next episode at eighty five percent`() {
        assertFalse(CastAdvancePolicy.shouldQueueNext(50_000, 100_000, true, false, false))
        assertTrue(CastAdvancePolicy.shouldQueueNext(85_000, 100_000, true, false, false))
    }

    @Test
    fun `never queues without a next episode a queued item or a duplicate`() {
        assertFalse(CastAdvancePolicy.shouldQueueNext(90_000, 100_000, false, false, false))
        assertFalse(CastAdvancePolicy.shouldQueueNext(90_000, 100_000, true, true, false))
        assertFalse(CastAdvancePolicy.shouldQueueNext(90_000, 100_000, true, false, true))
    }

    @Test
    fun `unknown duration queues immediately`() {
        assertTrue(CastAdvancePolicy.shouldQueueNext(0, 0, true, false, false))
    }

    @Test
    fun `progress saves every ten seconds while playing`() {
        assertFalse(CastAdvancePolicy.shouldSaveProgress(9_999, 0, true, 1_000))
        assertTrue(CastAdvancePolicy.shouldSaveProgress(10_000, 0, true, 1_000))
        assertTrue(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, true, 1_000))
        assertFalse(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, false, 1_000))
        assertFalse(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, true, 0))
    }

    @Test
    fun `queue retries back off and stop after four failures`() {
        assertEquals(15_000L, CastAdvancePolicy.queueRetryDelayMs(1))
        assertEquals(30_000L, CastAdvancePolicy.queueRetryDelayMs(2))
        assertEquals(45_000L, CastAdvancePolicy.queueRetryDelayMs(3))
        assertEquals(60_000L, CastAdvancePolicy.queueRetryDelayMs(4))
        assertTrue(CastAdvancePolicy.shouldRetryQueueAttempt(0))
        assertTrue(CastAdvancePolicy.shouldRetryQueueAttempt(3))
        assertFalse(CastAdvancePolicy.shouldRetryQueueAttempt(4))
    }

    @Test
    fun `next episode counts as queued when its id is in the queue`() {
        assertTrue(
            CastAdvancePolicy.isNextQueued(
                episodeId = 42,
                trackedEpisodeId = null,
                trackedItemId = null,
                queueItemIds = setOf(41, 42, 43),
            )
        )
    }

    @Test
    fun `an auto-advanced current item does not hide the real next episode`() {
        // Episode 2 was queued while watching 1; the TV is now on 2, so 3 still needs queueing.
        assertFalse(
            CastAdvancePolicy.isNextQueued(
                episodeId = 3,
                trackedEpisodeId = 2,
                trackedItemId = 2,
                queueItemIds = setOf(1, 2),
            )
        )
    }

    @Test
    fun `tracked id covers episodes without a usable id`() {
        assertTrue(
            CastAdvancePolicy.isNextQueued(
                episodeId = 0,
                trackedEpisodeId = 0,
                trackedItemId = 9001,
                queueItemIds = setOf(9001),
            )
        )
        assertFalse(
            CastAdvancePolicy.isNextQueued(
                episodeId = 0,
                trackedEpisodeId = 0,
                trackedItemId = 9001,
                queueItemIds = setOf(9002),
            )
        )
    }
}
