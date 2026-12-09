package com.lagradost.cloudstream3.cast

import kotlin.math.roundToInt

enum class CastPlayerState { IDLE, PLAYING, PAUSED, BUFFERING, LOADING, UNKNOWN }

enum class CastIdleReason { NONE, FINISHED, CANCELED, INTERRUPTED, ERROR }

/** The receiver fields the UI actually consumes, independent of the Cast SDK classes. */
data class CastStatusSnapshot(
    val playerState: CastPlayerState,
    val idleReason: CastIdleReason,
    val positionMs: Long,
    val durationMs: Long,
    val streamVolume: Double?,
    val activeTrackIds: List<Long>,
)

/**
 * A partial update for [TvCastManager.CastStateUi]. Null metadata fields mean "not known from
 * this status", so the manager keeps what it already shows.
 */
data class CastUiPatch(
    val title: String? = null,
    val subtitle: String? = null,
    val posterUrl: String? = null,
    val episodeId: Int? = null,
    val isMediaLoaded: Boolean = true,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int? = null,
    val currentSubtitleIndex: Int = -1,
    val hasNext: Boolean = false,
    val errorMessage: String? = null,
)

/** Merges a receiver patch into the shared UI state without erasing unreported metadata. */
object CastStateMerge {
    fun merge(
        current: TvCastManager.CastStateUi,
        patch: CastUiPatch,
    ): TvCastManager.CastStateUi = current.copy(
        title = patch.title ?: current.title,
        subtitle = patch.subtitle ?: current.subtitle,
        posterUrl = patch.posterUrl ?: current.posterUrl,
        episodeId = patch.episodeId ?: current.episodeId,
        isMediaLoaded = patch.isMediaLoaded,
        isPlaying = patch.isPlaying,
        isBuffering = patch.isBuffering,
        positionMs = patch.positionMs,
        durationMs = patch.durationMs,
        volume = patch.volume ?: current.volume,
        currentSubtitleIndex = patch.currentSubtitleIndex,
        hasNext = patch.hasNext,
        errorMessage = patch.errorMessage,
    )
}

object CastStateMapper {
    fun toUiPatch(
        snapshot: CastStatusSnapshot,
        trackPlan: CastTrackPlan?,
        hasNext: Boolean,
    ): CastUiPatch {
        val idleError = snapshot.playerState == CastPlayerState.IDLE &&
            snapshot.idleReason == CastIdleReason.ERROR
        return CastUiPatch(
            isMediaLoaded = snapshot.playerState != CastPlayerState.IDLE ||
                snapshot.positionMs > 0L ||
                snapshot.durationMs > 0L,
            isPlaying = snapshot.playerState == CastPlayerState.PLAYING,
            isBuffering = snapshot.playerState == CastPlayerState.BUFFERING ||
                snapshot.playerState == CastPlayerState.LOADING,
            positionMs = snapshot.positionMs.coerceAtLeast(0L),
            durationMs = snapshot.durationMs.coerceAtLeast(0L),
            volume = snapshot.streamVolume
                ?.times(100)
                ?.roundToInt()
                ?.coerceIn(0, 100),
            currentSubtitleIndex = trackPlan?.tracks
                ?.firstOrNull { it.id in snapshot.activeTrackIds }
                ?.sourceIndex
                ?: -1,
            hasNext = hasNext,
            errorMessage = if (idleError) "TV could not play this source" else null,
        )
    }
}
