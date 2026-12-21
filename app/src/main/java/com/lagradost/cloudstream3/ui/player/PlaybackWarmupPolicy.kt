package com.lagradost.cloudstream3.ui.player

/**
 * Pure playback thresholds for Next-Episode pre-buffer warmup.
 *
 * Kept separate from the Compose player so the boundary math can be exercised on a plain JVM.
 */
object PlaybackWarmupPolicy {
    const val MOBILE_PERCENTAGE = 85L
    const val TV_PERCENTAGE = 95L
    const val TV_EARLY_PERCENTAGE = 80L
    const val TV_EARLY_WINDOW_MS = 90_000L

    /** Integer playback percentage; zero for missing/invalid durations instead of dividing by zero. */
    fun percentage(position: Long, duration: Long): Long {
        if (duration <= 0L) return 0L
        return position * 100L / duration
    }

    /**
     * Mobile triggers at [MOBILE_PERCENTAGE]. TV triggers at [TV_PERCENTAGE], or at
     * [TV_EARLY_PERCENTAGE] when at most [TV_EARLY_WINDOW_MS] remain, so short episodes still warm
     * up in time.
     */
    fun shouldWarmup(
        position: Long,
        duration: Long,
        isTv: Boolean,
        percentage: Long = percentage(position, duration),
    ): Boolean {
        if (duration <= 0L) return false
        return if (isTv) {
            percentage >= TV_PERCENTAGE ||
                (duration - position <= TV_EARLY_WINDOW_MS && percentage >= TV_EARLY_PERCENTAGE)
        } else {
            percentage >= MOBILE_PERCENTAGE
        }
    }

    /** Guards the warmup side effect so it fires at most once per episode. */
    fun shouldTrigger(
        prebufferEnabled: Boolean,
        shouldWarmup: Boolean,
        hasPreloadedNextEpisode: Boolean,
        hasNextEpisode: Boolean,
    ): Boolean = prebufferEnabled && shouldWarmup && !hasPreloadedNextEpisode && hasNextEpisode
}
