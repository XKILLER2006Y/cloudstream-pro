package com.lagradost.cloudstream3.cast

/**
 * Timing rules for the window between picking a Google Cast route and the Cast SDK bringing up
 * the session.
 *
 * Some TVs (notably Sony/Google TV models waking from standby) take longer than the old 7-8 s
 * window. Parked cast requests must stay queued for the whole window so the media starts when
 * the session-start callback finally arrives, and the watchdog must use the same deadline
 * instead of dropping the request earlier.
 */
object CastConnectionPolicy {
    /** How long a freshly picked route may take to bring a Cast session up. */
    const val CONNECT_WINDOW_MS = 20_000L

    /** Never schedule a zero-delay watchdog if the deadline has already passed. */
    const val MIN_WATCHDOG_DELAY_MS = 1_000L

    fun connectDeadlineMs(nowMs: Long): Long = nowMs + CONNECT_WINDOW_MS

    /**
     * Deadline for a parked cast request, or null when the request must fail immediately
     * because no session is connected and none is on its way.
     *
     * An explicit picker deadline covers slow TVs regardless of what the SDK's CastState says.
     * A `CastState.CONNECTING` state without a picker deadline still gets one full window.
     * A stale `CastState.CONNECTED` with no attached session gets no window at all: waiting
     * only hides the failure and keeps hijacking later Play taps.
     */
    fun queueDeadlineMs(
        nowMs: Long,
        connectDeadlineMs: Long,
        castStateConnecting: Boolean,
    ): Long? = when {
        connectDeadlineMs > nowMs -> connectDeadlineMs
        castStateConnecting -> nowMs + CONNECT_WINDOW_MS
        else -> null
    }

    /** Watchdog delay must match the parked request's deadline, never a shorter hard-coded one. */
    fun watchdogDelayMs(nowMs: Long, deadlineMs: Long): Long =
        (deadlineMs - nowMs).coerceAtLeast(MIN_WATCHDOG_DELAY_MS)
}
