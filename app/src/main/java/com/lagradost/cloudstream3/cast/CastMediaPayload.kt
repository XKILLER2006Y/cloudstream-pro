package com.lagradost.cloudstream3.cast

import com.google.android.gms.cast.MediaInfo

/**
 * A built receiver payload plus the track map that produced it.
 *
 * The map is what lets the sender translate a receiver-reported `activeTrackIds` value back to
 * the index of the subtitle the user picked, and what makes the selected subtitle active on the
 * first frame instead of requiring a second track-selection round trip.
 */
data class CastMediaPayload(
    val mediaInfo: MediaInfo,
    val trackPlan: CastTrackPlan,
    /** True when [mediaInfo] points at the LAN proxy rather than the upstream URL. */
    val usedMediaProxy: Boolean = false,
)
