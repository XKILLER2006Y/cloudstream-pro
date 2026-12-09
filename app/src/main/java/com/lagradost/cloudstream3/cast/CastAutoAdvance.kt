package com.lagradost.cloudstream3.cast

/**
 * Decides when a DLNA renderer has finished the current episode and the next one should start.
 *
 * Renderers are inconsistent at end-of-stream:
 *  - most report STOPPED with the final position,
 *  - some reset the position to zero or drop to NO_MEDIA_PRESENT,
 *  - some hold the last frame and keep reporting PLAYING forever.
 *
 * Remembering the previous poll position covers the reset case. Requiring that playback actually
 * started stops the initial STOPPED (while the TV is still probing) from triggering an advance.
 * The stalled-PLAYING case needs a few consecutive polls pinned at the end so a buffering hiccup
 * during the final seconds is not mistaken for the end.
 */
object CastAutoAdvance {
    /** A stop this close to the end is a completion, not a user pressing stop. */
    const val END_WINDOW_MS = 4_000L

    /** The previous poll may have been a few seconds earlier, so this window is wider. */
    private const val PREVIOUS_NEAR_END_TOLERANCE_MS = 8_000L

    /** Consecutive PLAYING polls pinned at the end before assuming the renderer will never stop. */
    private const val REQUIRED_NEAR_END_POLLS = 2

    /** Start resolving the next episode early so the hand-off feels instant. */
    private const val PREFETCH_FRACTION = 0.85

    private val TERMINAL_STATES = setOf("STOPPED", "NO_MEDIA_PRESENT")

    fun shouldAdvance(
        transportState: String?,
        positionMs: Long,
        durationMs: Long,
        lastPositionMs: Long,
        hasPlayed: Boolean,
        alreadyAdvanced: Boolean,
        nearEndPlayingPolls: Int = 0,
    ): Boolean {
        if (alreadyAdvanced || !hasPlayed || durationMs <= 0L) return false

        val nearEndNow = positionMs >= durationMs - END_WINDOW_MS
        val wasNearEnd = lastPositionMs >= durationMs - PREVIOUS_NEAR_END_TOLERANCE_MS

        if (transportState in TERMINAL_STATES) {
            return nearEndNow || wasNearEnd
        }

        // Renderers that never emit STOPPED: position frozen at the end while nominally playing.
        return transportState == "PLAYING" &&
            nearEndNow &&
            nearEndPlayingPolls >= REQUIRED_NEAR_END_POLLS
    }

    /**
     * True once the current episode is far enough along that resolving the next one in the
     * background will not race the end of playback. The caller still owns the one-shot guard.
     */
    fun shouldPrefetchNext(
        positionMs: Long,
        durationMs: Long,
        hasNext: Boolean,
        alreadyAttempted: Boolean,
    ): Boolean {
        if (!hasNext || alreadyAttempted || durationMs <= 0L) return false
        return positionMs >= (durationMs * PREFETCH_FRACTION).toLong()
    }
}
