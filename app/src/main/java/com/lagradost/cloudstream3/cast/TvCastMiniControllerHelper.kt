package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Binds [R.layout.view_tv_cast_mini_controller] to [TvCastManager.state] so DLNA cast sessions
 * have the same mini-player bar & -10s/Play/+10s controls across MainActivity and Result pages.
 */
object TvCastMiniControllerHelper {
    fun bind(
        rootView: View?,
        activity: Activity,
        lifecycleOwner: LifecycleOwner,
    ): Job? {
        if (rootView == null) return null
        val poster = rootView.findViewById<ImageView>(R.id.dlna_mini_poster)
        val title = rootView.findViewById<TextView>(R.id.dlna_mini_title)
        val subtitle = rootView.findViewById<TextView>(R.id.dlna_mini_subtitle)
        val progress = rootView.findViewById<ProgressBar>(R.id.dlna_mini_progress)
        val rew10 = rootView.findViewById<ImageButton>(R.id.dlna_mini_rew_10)
        val playPause = rootView.findViewById<ImageButton>(R.id.dlna_mini_play_pause)
        val fwd10 = rootView.findViewById<ImageButton>(R.id.dlna_mini_fwd_10)
        val close = rootView.findViewById<ImageButton>(R.id.dlna_mini_close)

        rootView.setOnClickListener {
            TvCastManager.launchControllerActivity(activity)
        }
        rew10.setOnClickListener { TvCastManager.seekBy(-10_000L) }
        playPause.setOnClickListener { TvCastManager.togglePlayPause() }
        fwd10.setOnClickListener { TvCastManager.seekBy(10_000L) }
        close.setOnClickListener { TvCastManager.stopAndDisconnect(activity) }

        var lastPoster: String? = null

        return lifecycleOwner.lifecycleScope.launch {
            TvCastManager.state.collectLatest { ui ->
                val show = ui.isDlnaConnected && ui.isMediaLoaded
                rootView.isVisible = show
                if (!show) return@collectLatest

                title.text = ui.title
                val devName = ui.activeDevice?.name ?: "TV"
                subtitle.text = when {
                    !ui.errorMessage.isNullOrBlank() -> "Source error • Tap for options"
                    ui.isBuffering -> "Connecting • $devName"
                    ui.durationMs > 0L -> "$devName • ${DlnaCastEngine.formatDlnaTime(ui.positionMs)} / ${DlnaCastEngine.formatDlnaTime(ui.durationMs)}"
                    !ui.isPlaying -> "Paused • $devName"
                    else -> activity.getString(R.string.cast_casting_to, devName)
                }
                if (ui.posterUrl != lastPoster) {
                    lastPoster = ui.posterUrl
                    if (ui.posterUrl.isNullOrBlank()) {
                        poster.setImageResource(R.drawable.ic_baseline_tv_24)
                    } else {
                        poster.loadImage(ui.posterUrl)
                    }
                }
                playPause.alpha = if (ui.isBuffering) 0.6f else 1f
                playPause.setImageResource(
                    if (ui.isPlaying) R.drawable.ic_baseline_pause_24
                    else R.drawable.ic_baseline_play_arrow_24
                )
                val dur = ui.durationMs
                progress.progress = if (dur > 0L) {
                    ((ui.positionMs * 1000L) / dur).toInt().coerceIn(0, 1000)
                } else 0
            }
        }
    }
}
