package com.lagradost.cloudstream3.utils.videoskip

/** Preference snapshot the controller needs, so the state machine has no Android dependency. */
internal data class AutoSkipSettings(
    val enabled: Boolean,
    val types: Set<SkipType>,
    val countdownSeconds: Int,
) {
    val countdownMs: Long get() = countdownSeconds.coerceAtLeast(0) * 1000L

    fun allows(type: SkipType): Boolean = enabled && type in types

    companion object {
        val DEFAULT = AutoSkipSettings(
            enabled = true,
            types = SkipType.entries.toSet(),
            countdownSeconds = 5,
        )
    }
}

/** What the player UI should do. A null [timestamp] hides the skip button. */
internal data class SkipUiState(
    val timestamp: VideoSkipStamp? = null,
    /** Milliseconds left on the countdown, or null when the button is manual. */
    val countdownRemainingMs: Long? = null,
    /** The caller should skip [timestamp] now. */
    val shouldSkip: Boolean = false,
) {
    val isCountingDown: Boolean get() = countdownRemainingMs != null
}

/**
 * Whole seconds shown on the button. Rounded up so the label never reads 0 while the skip is still
 * pending, and clamped because a late tick can report a negative remainder.
 */
internal val SkipUiState.countdownSecondsLeft: Int?
    get() = countdownRemainingMs?.let { remaining ->
        ((remaining + 999L) / 1000L).toInt().coerceAtLeast(0)
    }

/**
 * Cancellable auto-skip countdown. Pure and clock-injected so the behavior the reference fork had
 * to debug on devices (restarts on buffering, countdown surviving seeks, declined windows coming
 * back) is covered by JVM tests.
 *
 * The player drives it from three signals: timestamp enter/exit, pause, and user interaction.
 */
internal class AutoSkipController(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /** A jump this far back counts as a seek, which re-arms a declined window. */
        const val SEEK_BACK_TOLERANCE_MS = 1000L
    }

    private var active: VideoSkipStamp? = null
    private var deadlineMs: Long? = null
    private var pendingSkip: VideoSkipStamp? = null
    private var declined: VideoSkipStamp? = null
    private var lastPositionMs: Long = 0
    private var remainingMs: Long? = null

    val visibleTimestamp: VideoSkipStamp? get() = active

    fun currentState(): SkipUiState = state()

    /**
     * Called when the player reports the timestamp at the current position, or null when none is
     * active. Re-reporting the visible timestamp while its countdown runs is a no-op, otherwise
     * buffering transitions would restart the countdown.
     */
    fun onTimestamp(
        timestamp: VideoSkipStamp?,
        settings: AutoSkipSettings,
        positionMs: Long,
        isPaused: Boolean,
    ): SkipUiState {
        if (timestamp == null) {
            clearActive()
            return state()
        }

        if (timestamp == active && (deadlineMs != null || pendingSkip != null)) {
            return state()
        }

        // Keep the previous playback position for the same window so a backward seek is still
        // detected after the event that re-reports it.
        if (timestamp != active) {
            lastPositionMs = positionMs
            active = timestamp
        }
        deadlineMs = null
        pendingSkip = null
        remainingMs = null

        if (isPaused || timestamp == declined || !settings.allows(timestamp.timestamp.type)) {
            return state()
        }

        val countdown = settings.countdownMs
        if (countdown <= 0L) {
            pendingSkip = timestamp
            remainingMs = 0L
            return state()
        }

        deadlineMs = clock() + countdown
        remainingMs = countdown
        return state()
    }

    /** Called on a UI tick while a timestamp is visible. */
    fun onTick(): SkipUiState {
        val timestamp = active ?: return state()
        if (pendingSkip != null) return state()

        val deadline = deadlineMs ?: return state()
        val left = deadline - clock()
        if (left <= 0L) {
            deadlineMs = null
            pendingSkip = timestamp
            remainingMs = 0L
            return state()
        }

        remainingMs = left
        return state()
    }

    /** Pausing cancels the countdown and declines the window; the button stays for manual skip. */
    fun onPause(): SkipUiState {
        if (deadlineMs != null) {
            declined = active
            deadlineMs = null
            remainingMs = null
        }
        return state()
    }

    /** Any deliberate user interaction cancels the countdown, same as pausing. */
    fun onInteraction(): SkipUiState = onPause()

    /**
     * Called on playback position updates. Leaving the window hides the button; a backward seek
     * re-arms a previously declined window so re-entering it can auto-skip again.
     */
    fun onPosition(positionMs: Long): SkipUiState {
        // Track backward seeks even when no window is visible: a seek back before a declined
        // window must re-arm it for the next entry.
        if (positionMs < lastPositionMs - SEEK_BACK_TOLERANCE_MS) {
            declined = null
        }

        val timestamp = active
        if (timestamp != null &&
            (positionMs < timestamp.timestamp.startMs ||
                positionMs >= timestamp.timestamp.endMs)
        ) {
            clearActive()
        }

        lastPositionMs = positionMs
        return state()
    }

    /** The player performed the skip; clears the window and lets the next one re-arm. */
    fun onSkipped(): SkipUiState {
        clearActive()
        declined = null
        return state()
    }

    /** New episode or new player. Clears the declined marker too. */
    fun reset() {
        clearActive()
        declined = null
        lastPositionMs = 0
    }

    private fun clearActive() {
        active = null
        deadlineMs = null
        pendingSkip = null
        remainingMs = null
    }

    private fun state(): SkipUiState = SkipUiState(
        timestamp = active,
        countdownRemainingMs = remainingMs,
        shouldSkip = pendingSkip != null && active != null,
    )
}
