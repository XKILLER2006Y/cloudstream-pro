package com.lagradost.cloudstream3.cast

import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Full-screen Remote Controller for DLNA Wi-Fi TV casting.
 * Provides Play/Pause, -10s/+10s seek, live SeekBar synced with TV remote,
 * Source/Mirror switching, Subtitle switching, and TV Volume control.
 */
class TvCastControllerActivity : AppCompatActivity() {
    private var isUserSeeking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tv_cast_controller)

        val rootView = findViewById<View>(R.id.tv_cast_root)
        val basePad = 20.toPx
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                basePad + sys.left,
                basePad + sys.top,
                basePad + sys.right,
                basePad + sys.bottom
            )
            insets
        }

        val backBtn = findViewById<ImageButton>(R.id.tv_cast_back)
        val deviceNameView = findViewById<TextView>(R.id.tv_cast_device_name)
        val protocolBadgeView = findViewById<TextView>(R.id.tv_cast_protocol_badge)
        val disconnectBtn = findViewById<MaterialButton>(R.id.tv_cast_disconnect)
        val posterView = findViewById<ImageView>(R.id.tv_cast_poster)
        val titleView = findViewById<TextView>(R.id.tv_cast_title)
        val sourceLabelView = findViewById<TextView>(R.id.tv_cast_source_label)
        val errorView = findViewById<TextView>(R.id.tv_cast_error)
        val seekBar = findViewById<SeekBar>(R.id.tv_cast_seekbar)
        val posView = findViewById<TextView>(R.id.tv_cast_position)
        val durView = findViewById<TextView>(R.id.tv_cast_duration)
        val rew10Btn = findViewById<ImageButton>(R.id.tv_cast_rew_10)
        val playPauseBtn = findViewById<FloatingActionButton>(R.id.tv_cast_play_pause)
        val bufferingBar = findViewById<ProgressBar>(R.id.tv_cast_buffering)
        val fwd10Btn = findViewById<ImageButton>(R.id.tv_cast_fwd_10)
        val sourcesBtn = findViewById<MaterialButton>(R.id.tv_cast_sources)
        val subsBtn = findViewById<MaterialButton>(R.id.tv_cast_subtitles)
        val volDownBtn = findViewById<ImageButton>(R.id.tv_cast_vol_down)
        val volUpBtn = findViewById<ImageButton>(R.id.tv_cast_vol_up)

        backBtn.setOnClickListener { finish() }

        disconnectBtn.setOnClickListener {
            TvCastManager.stopAndDisconnect(this)
            finish()
        }

        rew10Btn.setOnClickListener { TvCastManager.seekBy(-10_000L) }
        fwd10Btn.setOnClickListener { TvCastManager.seekBy(10_000L) }
        playPauseBtn.setOnClickListener { TvCastManager.togglePlayPause() }
        volDownBtn.setOnClickListener { TvCastManager.adjustVolume(-5) }
        volUpBtn.setOnClickListener { TvCastManager.adjustVolume(5) }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    posView.text = DlnaCastEngine.formatDlnaTime(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                isUserSeeking = false
                bar?.progress?.toLong()?.let { TvCastManager.seekTo(it) }
            }
        })

        sourcesBtn.setOnClickListener {
            val ui = TvCastManager.state.value
            if (ui.links.isEmpty()) return@setOnClickListener
            val labels = ui.links.map { link ->
                val q = Qualities.getStringByInt(link.quality)
                val ext = CastProxyServer.inferExtension(link).uppercase()
                listOf(link.name, q, ext).filter { it.isNotBlank() }.joinToString(" • ")
            }
            showBottomDialog(
                labels,
                ui.currentLinkIndex,
                getString(R.string.video_source),
                false,
                {}
            ) { selected ->
                TvCastManager.switchLink(selected)
            }
        }

        subsBtn.setOnClickListener {
            val ui = TvCastManager.state.value
            val labels = listOf(getString(R.string.no_subtitles)) + ui.subtitles.map { it.name }
            val currentIdx = if (ui.currentSubtitleIndex < 0) 0 else ui.currentSubtitleIndex + 1
            showBottomDialog(
                labels,
                currentIdx,
                getString(R.string.pick_subtitle),
                false,
                {}
            ) { selected ->
                TvCastManager.switchSubtitle(selected - 1)
            }
        }

        var lastLoadedPoster: String? = null

        lifecycleScope.launch {
            TvCastManager.state.collectLatest { ui ->
                if (!ui.isDlnaConnected && !ui.isMediaLoaded) {
                    finish()
                    return@collectLatest
                }

                deviceNameView.text = getString(
                    R.string.cast_casting_to,
                    ui.activeDevice?.name ?: "TV"
                )
                protocolBadgeView.text = ui.activeDevice?.subtitle ?: "DLNA • Native TV Player"
                titleView.text = ui.title
                sourceLabelView.text = ui.subtitle

                if (ui.posterUrl != lastLoadedPoster) {
                    lastLoadedPoster = ui.posterUrl
                    posterView.loadImage(ui.posterUrl)
                }

                errorView.isVisible = !ui.errorMessage.isNullOrBlank()
                errorView.text = ui.errorMessage.orEmpty()

                bufferingBar.isVisible = ui.isBuffering
                playPauseBtn.setImageResource(
                    if (ui.isPlaying) R.drawable.ic_baseline_pause_24
                    else R.drawable.ic_baseline_play_arrow_24
                )

                val dur = ui.durationMs.coerceAtLeast(0L)
                val pos = ui.positionMs.coerceIn(0L, dur.takeIf { it > 0L } ?: Long.MAX_VALUE)
                if (!isUserSeeking) {
                    seekBar.max = dur.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
                    seekBar.progress = pos.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    posView.text = DlnaCastEngine.formatDlnaTime(pos)
                }
                durView.text = DlnaCastEngine.formatDlnaTime(dur)

                sourcesBtn.isVisible = ui.links.size > 1
                subsBtn.isVisible = ui.subtitles.isNotEmpty()
                val hasVolumeControl = (ui.activeDevice as? TvCastManager.TvDevice.Dlna)
                    ?.device?.renderingControlUrl != null
                volDownBtn.isVisible = hasVolumeControl
                volUpBtn.isVisible = hasVolumeControl
            }
        }
    }
}
