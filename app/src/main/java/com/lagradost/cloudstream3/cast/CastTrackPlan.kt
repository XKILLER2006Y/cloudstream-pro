package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin

/** One external text track that can be attached to a Cast load. */
data class CastTextTrack(
    val id: Long,
    val sourceIndex: Int,
    val name: String,
    val language: String?,
    val url: String,
)

/**
 * The subtitle list as the receiver sees it.
 *
 * [sourceIndex] points back into the player's original subtitle list, so a track the receiver
 * reports as active can be mapped to the subtitle the user actually selected. [id] is what Cast
 * uses in `activeTrackIds`; embedded tracks are skipped because their "url" is a backend id and
 * not a fetchable track.
 */
data class CastTrackPlan(
    val tracks: List<CastTextTrack>,
    val activeTrackId: Long?,
) {
    companion object {
        fun build(
            subtitles: List<SubtitleData>,
            selectedIndex: Int,
            urlFor: (Int) -> String,
        ): CastTrackPlan {
            val tracks = ArrayList<CastTextTrack>(subtitles.size)
            subtitles.forEachIndexed { index, subtitle ->
                if (subtitle.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) return@forEachIndexed
                tracks += CastTextTrack(
                    id = tracks.size.toLong(),
                    sourceIndex = index,
                    name = subtitle.name,
                    language = subtitle.getIETF_tag(),
                    url = urlFor(index),
                )
            }
            val active = tracks.firstOrNull { it.sourceIndex == selectedIndex }
            return CastTrackPlan(tracks, active?.id)
        }
    }
}
