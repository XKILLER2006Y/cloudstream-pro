package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Walks a fake multi-episode Cast session through the same policies the monitor uses, without a
 * receiver. Catches state-machine mistakes that a single policy assertion cannot: duplicate
 * queueing, lost auto-advance after the queued item becomes current, and progress save cadence.
 */
class CastSessionFlowSimulationTest {
    private class Session(
        val episodeIds: List<Int>,
        val episodeDurationMs: Long,
    ) {
        var currentIndex = 0
        var positionMs = 0L
        var lastSaveMs = 0L
        var savedPositions = mutableListOf<Long>()
        var queuedEpisodeId: Int? = null
        var queuedItemId: Int? = null
        val queueItemIds = linkedSetOf(episodeIds.first())
        var appends = 0

        fun tick(nowMs: Long, deltaMs: Long, playing: Boolean = true) {
            if (playing) positionMs += deltaMs

            if (CastAdvancePolicy.shouldSaveProgress(nowMs, lastSaveMs, playing, positionMs)) {
                savedPositions += positionMs
                lastSaveMs = nowMs
            }

            val nextId = episodeIds.getOrNull(currentIndex + 1) ?: return
            val alreadyQueued = queuedEpisodeId == nextId
            val queueHasNext = CastAdvancePolicy.isNextQueued(
                episodeId = nextId,
                trackedEpisodeId = queuedEpisodeId,
                trackedItemId = queuedItemId,
                queueItemIds = queueItemIds,
            )
            if (CastAdvancePolicy.shouldQueueNext(
                    positionMs = positionMs,
                    durationMs = episodeDurationMs,
                    hasNext = true,
                    alreadyQueued = alreadyQueued,
                    queueHasNext = queueHasNext,
                )
            ) {
                queuedEpisodeId = nextId
                queuedItemId = nextId
                queueItemIds += nextId
                appends++
            }
        }

        /** Receiver reaches the end of the current item and starts the queued next one. */
        fun autoAdvance() {
            currentIndex++
            positionMs = 0L
            lastSaveMs = 0L
        }
    }

    @Test
    fun `queues each next episode exactly once across an auto-advance`() {
        val session = Session(episodeIds = listOf(1, 2, 3), episodeDurationMs = 100_000)
        var now = 0L
        while (session.positionMs < 85_000) {
            now += 5_000
            session.tick(now, 5_000)
        }
        assertEquals(1, session.appends)
        assertTrue(session.queuedEpisodeId == 2)

        // The queued episode is now the current item, exactly as the receiver reports it.
        session.autoAdvance()
        assertEquals(2, session.episodeIds[session.currentIndex])

        // Episode 3 must still be queued; the old item id in the queue must not block it.
        while (session.positionMs < 85_000) {
            now += 5_000
            session.tick(now, 5_000)
        }
        assertEquals(2, session.appends)
        assertTrue(session.queuedEpisodeId == 3)
        assertEquals(setOf(1, 2, 3), session.queueItemIds)
    }

    @Test
    fun `does not append twice while the same episode plays`() {
        val session = Session(episodeIds = listOf(1, 2, 3), episodeDurationMs = 100_000)
        var now = 0L
        repeat(40) {
            now += 5_000
            session.tick(now, 5_000)
        }
        assertEquals(1, session.appends)
        assertFalse(
            CastAdvancePolicy.shouldQueueNext(
                positionMs = session.positionMs,
                durationMs = session.episodeDurationMs,
                hasNext = true,
                alreadyQueued = session.queuedEpisodeId == 2,
                queueHasNext = CastAdvancePolicy.isNextQueued(
                    episodeId = 2,
                    trackedEpisodeId = session.queuedEpisodeId,
                    trackedItemId = session.queuedItemId,
                    queueItemIds = session.queueItemIds,
                ),
            )
        )
    }

    @Test
    fun `saves progress every ten seconds while playing`() {
        val session = Session(episodeIds = listOf(1), episodeDurationMs = 100_000)
        var now = 0L
        repeat(6) {
            now += 5_000
            session.tick(now, 5_000)
        }
        // 30 s of playback at 10 s cadence: 10, 20, 30 -> 3 saves, never one per tick.
        assertEquals(listOf(10_000L, 20_000L, 30_000L), session.savedPositions)
    }

    @Test
    fun `unknown duration queues on the first status but only once`() {
        val session = Session(episodeIds = listOf(1, 2), episodeDurationMs = 0L)
        var now = 0L
        repeat(5) {
            now += 5_000
            session.tick(now, 5_000)
        }
        assertEquals(1, session.appends)
        assertEquals(setOf(1, 2), session.queueItemIds)
    }
}
