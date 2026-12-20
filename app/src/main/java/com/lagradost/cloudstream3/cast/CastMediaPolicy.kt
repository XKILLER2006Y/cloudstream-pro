package com.lagradost.cloudstream3.cast

enum class CastStreamType { BUFFERED, LIVE }

enum class CastFailoverOutcome { RETRYING, EXHAUSTED, IGNORED }

data class CastLoadPlan(
    val streamType: CastStreamType,
    val activeTrackIds: LongArray?,
)

sealed class CastFailureDecision {
    data class RetrySameLink(val nextAttemptCount: Int) : CastFailureDecision()
    data class NextMirror(val linkIndex: Int, val nextAttemptCount: Int) : CastFailureDecision()
    object Exhausted : CastFailureDecision()
}

enum class CastReceiverErrorAction { NONE, IGNORE_GRACE, IGNORE_DUPLICATE, HANDLE }

/**
 * Decides whether a repeated receiver IDLE_ERROR is a stale status from the previous load or a
 * genuine failure of the newly dispatched one.
 */
object CastReceiverErrorPolicy {
    const val LOAD_ERROR_GRACE_MS = 1_500L

    fun action(
        isError: Boolean,
        mediaKey: String?,
        lastFailedMediaKey: String?,
        nowMs: Long,
        loadRequestedAtMs: Long,
        graceMs: Long = LOAD_ERROR_GRACE_MS,
    ): CastReceiverErrorAction {
        if (!isError) return CastReceiverErrorAction.NONE
        if (!mediaKey.isNullOrBlank() && mediaKey == lastFailedMediaKey) {
            return CastReceiverErrorAction.IGNORE_DUPLICATE
        }
        if (loadRequestedAtMs > 0L && nowMs - loadRequestedAtMs < graceMs) {
            return CastReceiverErrorAction.IGNORE_GRACE
        }
        return CastReceiverErrorAction.HANDLE
    }

    /** Time to wait before re-reading receiver state when an error arrived inside the grace window. */
    fun recheckDelayMs(
        nowMs: Long,
        loadRequestedAtMs: Long,
        graceMs: Long = LOAD_ERROR_GRACE_MS,
    ): Long {
        if (loadRequestedAtMs <= 0L) return 1L
        return (loadRequestedAtMs + graceMs - nowMs).coerceAtLeast(1L)
    }
}

/**
 * Decisions that shape a Cast load. Kept out of the Android classes so each rule is provable.
 */
object CastMediaPolicy {
    const val LOAD_TIMEOUT_MS = 12_000L

    /**
     * Every mirror in the list is worth one attempt: there is no second protocol to hand off to,
     * so stopping early only loses sources that would have played.
     */
    const val MAX_ATTEMPTS = 6

    /**
     * The Default Media Receiver requires CORS on the media stream as well as every track, so the
     * media must go through the proxy whenever tracks are attached, not only when the origin needs
     * headers.
     */
    fun shouldProxyMedia(
        forceProxy: Boolean,
        hasReferer: Boolean,
        hasHeaders: Boolean,
        castableTrackCount: Int,
    ): Boolean = forceProxy || hasReferer || hasHeaders || castableTrackCount > 0

    fun streamType(isLive: Boolean): CastStreamType =
        if (isLive) CastStreamType.LIVE else CastStreamType.BUFFERED

    /**
     * One load plan for a Cast load: the stream type plus the track ids to activate.
     */
    fun loadPlan(trackPlan: CastTrackPlan, isLive: Boolean): CastLoadPlan =
        CastLoadPlan(
            streamType = streamType(isLive),
            activeTrackIds = trackPlan.activeTrackId?.let { longArrayOf(it) },
        )

    /**
     * Picks the next mirror after a load fails either in the load result or later on the receiver.
     * Direct streams get one same-link proxy retry first; everything else advances to the next
     * mirror until the shared attempt cap is reached.
     */
    fun nextAttemptAfterFailure(
        linkIndex: Int,
        attemptsUsed: Int,
        linkCount: Int,
        triedProxyFallback: Boolean,
        usedMediaProxy: Boolean,
        isDash: Boolean,
    ): CastFailureDecision {
        val nextAttempt = attemptsUsed + 1
        if (nextAttempt >= MAX_ATTEMPTS) return CastFailureDecision.Exhausted
        if (!triedProxyFallback && !usedMediaProxy && !isDash) {
            return CastFailureDecision.RetrySameLink(nextAttempt)
        }
        val nextIndex = linkIndex + 1
        return if (nextIndex in 0 until linkCount) {
            CastFailureDecision.NextMirror(nextIndex, nextAttempt)
        } else {
            CastFailureDecision.Exhausted
        }
    }
}
