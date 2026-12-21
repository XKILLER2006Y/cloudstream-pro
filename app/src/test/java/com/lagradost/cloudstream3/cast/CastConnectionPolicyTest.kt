package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastConnectionPolicyTest {
    @Test
    fun `picker connection window covers slow tv bring-up and aligns the watchdog`() {
        val pickedAt = 1_000L
        assertEquals(20_000L, CastConnectionPolicy.CONNECT_WINDOW_MS)
        val deadline = CastConnectionPolicy.connectDeadlineMs(pickedAt)
        assertEquals(pickedAt + 20_000L, deadline)

        val queuedAt = 4_000L
        assertEquals(
            deadline,
            CastConnectionPolicy.queueDeadlineMs(
                nowMs = queuedAt,
                connectDeadlineMs = deadline,
                castStateConnecting = false,
            ),
        )
        assertEquals(17_000L, CastConnectionPolicy.watchdogDelayMs(queuedAt, deadline))

        // A Sony TV that takes ~12 s to come up used to lose its request when the 7 s watchdog
        // fired. With the shared window it is still queued and dispatches on session start.
        val tvSessionArrivesAt = 12_000L
        assertTrue(tvSessionArrivesAt < deadline)
        assertEquals(deadline, CastConnectionPolicy.queueDeadlineMs(queuedAt, deadline, false))
    }

    @Test
    fun `connecting state without a picker deadline gets a full window`() {
        val now = 5_000L
        val deadline = CastConnectionPolicy.queueDeadlineMs(
            nowMs = now,
            connectDeadlineMs = 0L,
            castStateConnecting = true,
        )!!
        assertEquals(25_000L, deadline)
        assertEquals(20_000L, CastConnectionPolicy.watchdogDelayMs(now, deadline))
    }

    @Test
    fun `stale connected cast state without a session is not queued`() {
        // No explicit picker deadline and no CONNECTING state: CastState.CONNECTED alone must
        // fail immediately instead of parking the request for a session that does not exist.
        assertNull(
            CastConnectionPolicy.queueDeadlineMs(
                nowMs = 10_000L,
                connectDeadlineMs = 0L,
                castStateConnecting = false,
            ),
        )
        // Even a deadline from an older attempt no longer queues once it has expired.
        assertNull(
            CastConnectionPolicy.queueDeadlineMs(
                nowMs = 10_000L,
                connectDeadlineMs = 9_000L,
                castStateConnecting = false,
            ),
        )
    }

    @Test
    fun `expired picker deadline only extends while the sdk is genuinely connecting`() {
        val deadline = 20_000L
        assertNull(
            CastConnectionPolicy.queueDeadlineMs(
                nowMs = deadline,
                connectDeadlineMs = deadline,
                castStateConnecting = false,
            ),
        )
        assertNull(
            CastConnectionPolicy.queueDeadlineMs(
                nowMs = deadline + 5_000L,
                connectDeadlineMs = deadline,
                castStateConnecting = false,
            ),
        )
        assertEquals(
            deadline + 5_000L + CastConnectionPolicy.CONNECT_WINDOW_MS,
            CastConnectionPolicy.queueDeadlineMs(
                nowMs = deadline + 5_000L,
                connectDeadlineMs = deadline,
                castStateConnecting = true,
            )!!,
        )
    }

    @Test
    fun `watchdog delay never busy-loops on an expired deadline`() {
        assertEquals(
            CastConnectionPolicy.MIN_WATCHDOG_DELAY_MS,
            CastConnectionPolicy.watchdogDelayMs(nowMs = 30_000L, deadlineMs = 20_000L),
        )
        assertEquals(
            CastConnectionPolicy.MIN_WATCHDOG_DELAY_MS,
            CastConnectionPolicy.watchdogDelayMs(nowMs = 20_000L, deadlineMs = 20_000L),
        )
    }
}
