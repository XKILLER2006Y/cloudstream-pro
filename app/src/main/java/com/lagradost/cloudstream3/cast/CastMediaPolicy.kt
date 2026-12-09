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
    private const val ATTEMPTS_WITH_DLNA = 4
    private const val ATTEMPTS_WITHOUT_DLNA = 6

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
     * With a DLNA renderer waiting, Cast gets four mirrors before the handoff. Without one, every
     * mirror is worth a try instead of stopping at the old two-link limit.
     */
    fun maxAttempts(hasDlnaFallback: Boolean): Int =
        if (hasDlnaFallback) ATTEMPTS_WITH_DLNA else ATTEMPTS_WITHOUT_DLNA

    fun loadPlan(trackPlan: CastTrackPlan, isLive: Boolean): CastLoadPlan =
        CastLoadPlan(
            streamType = streamType(isLive),
            activeTrackIds = trackPlan.activeTrackId?.let { longArrayOf(it) },
        )
}
