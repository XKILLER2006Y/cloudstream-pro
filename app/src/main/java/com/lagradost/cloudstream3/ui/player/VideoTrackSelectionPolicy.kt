package com.lagradost.cloudstream3.ui.player

/** What `setMaxVideoSize` should do for the requested explicit track id. */
enum class VideoTrackSelectionMode {
    /** No explicit track id was requested: apply the max video size cap. */
    APPLY_SIZE_CAP,
    /** An explicit track id was requested and found: override that track. */
    APPLY_EXPLICIT_TRACK,
    /** An explicit track id was requested but is missing: keep the current selection. */
    KEEP_CURRENT_SELECTION,
}

internal object VideoTrackSelectionPolicy {
    fun modeFor(id: String?, trackFound: Boolean): VideoTrackSelectionMode = when {
        id == null -> VideoTrackSelectionMode.APPLY_SIZE_CAP
        trackFound -> VideoTrackSelectionMode.APPLY_EXPLICIT_TRACK
        else -> VideoTrackSelectionMode.KEEP_CURRENT_SELECTION
    }
}
