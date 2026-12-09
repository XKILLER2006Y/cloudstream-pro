package com.lagradost.cloudstream3.cast

/**
 * When the sender should queue the next episode and persist watch progress while a Cast session
 * runs in the background.
 */
object CastAdvancePolicy {
    const val PREFETCH_FRACTION = 0.85
    const val PROGRESS_SAVE_INTERVAL_MS = 10_000L
    private const val QUEUE_RETRY_BASE_MS = 15_000L
    private const val QUEUE_MAX_ATTEMPTS = 4

    /**
     * A next episode is worth queueing once per episode, only when the receiver does not already
     * have one behind the current item. A movie, or a series at its last episode, never queues.
     * Unknown duration counts as "now", because a live/edge stream would otherwise never prefetch.
     */
    fun shouldQueueNext(
        positionMs: Long,
        durationMs: Long,
        hasNext: Boolean,
        alreadyQueued: Boolean,
        queueHasNext: Boolean,
    ): Boolean {
        if (!hasNext || alreadyQueued || queueHasNext) return false
        if (durationMs <= 0L) return true
        return positionMs >= (durationMs * PREFETCH_FRACTION).toLong()
    }

    fun shouldSaveProgress(
        nowMs: Long,
        lastSaveMs: Long,
        isPlaying: Boolean,
        positionMs: Long,
    ): Boolean = isPlaying &&
        positionMs > 0L &&
        nowMs - lastSaveMs >= PROGRESS_SAVE_INTERVAL_MS

    /**
     * Bounds queue-append retries. A receiver that cannot queue must not make the sender
     * re-resolve extractor links once per second for the rest of the episode.
     */
    fun shouldRetryQueueAttempt(failures: Int): Boolean = failures < QUEUE_MAX_ATTEMPTS

    /** Linear backoff for queue appends: 15 s, 30 s, 45 s, then the attempt cap stops it. */
    fun queueRetryDelayMs(failures: Int): Long =
        QUEUE_RETRY_BASE_MS * failures.coerceIn(1, QUEUE_MAX_ATTEMPTS)

    /**
     * True when this exact next episode is already behind the current item.
     *
     * The queue keeps played items, so after an auto-advance the previously queued item is the
     * current one. A naive "any tracked item is in the queue" check would then report the *next*
     * episode as queued forever and auto-next would silently stop working.
     */
    fun isNextQueued(
        episodeId: Int,
        trackedEpisodeId: Int?,
        trackedItemId: Int?,
        queueItemIds: Set<Int>,
    ): Boolean {
        if (episodeId > 0 && episodeId in queueItemIds) return true
        if (trackedEpisodeId == null || trackedItemId == null) return false
        return trackedEpisodeId == episodeId && trackedItemId in queueItemIds
    }
}
