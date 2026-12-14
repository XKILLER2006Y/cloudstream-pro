package com.lagradost.cloudstream3.cast

enum class CastStreamType { BUFFERED, LIVE }

data class CastLoadPlan(
    val streamType: CastStreamType,
    val activeTrackIds: LongArray?,
)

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
}
