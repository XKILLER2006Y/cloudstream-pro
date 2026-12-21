package com.lagradost.cloudstream3.ui.player

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerNotificationManager
import androidx.media3.ui.PlayerNotificationManager.EXTRA_INSTANCE_ID
import androidx.media3.ui.PlayerNotificationManager.MediaDescriptionAdapter
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.getImageBitmapFromUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.core.net.toUri

/**
 * Builds the Media3 playback notification for [GeneratorPlayer].
 */
@OptIn(UnstableApi::class)
internal object PlayerNotificationFactory {
    fun buildMediaMetadata(
        meta: Any?,
        fallbackLink: com.lagradost.cloudstream3.utils.ExtractorLink? = null,
    ): androidx.media3.common.MediaMetadata {
        var title: String? = null
        var subtitle: String? = null
        var artist: String? = null
        var artworkUrl: String? = null

        when (meta) {
            is ResultEpisode -> {
                title = meta.headerName.takeIf { it.isNotBlank() }
                    ?: meta.name?.takeIf { it.isNotBlank() }
                    ?: fallbackLink?.name?.takeIf { it.isNotBlank() }
                subtitle = meta.name?.takeIf { it.isNotBlank() && it != title }
                    ?: meta.apiName.takeIf { it.isNotBlank() }
                artist = meta.apiName.takeIf { it.isNotBlank() }
                    ?: fallbackLink?.source?.takeIf { it.isNotBlank() }
                artworkUrl = meta.poster?.trim()?.takeIf {
                    it.startsWith("http://") || it.startsWith("https://")
                }
            }
            is ExtractorUri -> {
                title = (meta.headerName ?: meta.name).takeIf { it.isNotBlank() }
                subtitle = if (!meta.headerName.isNullOrBlank() && meta.name != meta.headerName) {
                    meta.name.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
            else -> {
                title = fallbackLink?.name?.takeIf { it.isNotBlank() }
                    ?: fallbackLink?.source?.takeIf { it.isNotBlank() }
                artist = fallbackLink?.source?.takeIf { it.isNotBlank() }
            }
        }

        val builder = androidx.media3.common.MediaMetadata.Builder()
            .setMediaType(androidx.media3.common.MediaMetadata.MEDIA_TYPE_VIDEO)
        if (!title.isNullOrBlank()) {
            builder.setTitle(title).setDisplayTitle(title)
        }
        if (!subtitle.isNullOrBlank()) {
            builder.setSubtitle(subtitle)
        }
        if (!artist.isNullOrBlank()) {
            builder.setArtist(artist)
        }
        if (!artworkUrl.isNullOrBlank()) {
            runCatching { artworkUrl.toUri() }.getOrNull()?.let { uri ->
                builder.setArtworkUri(uri)
            }
        }
        return builder.build()
    }

    // https://github.com/androidx/media/blob/main/libraries/ui/src/main/java/androidx/media3/ui/PlayerNotificationManager.java#L1517
    private fun createBroadcastIntent(
        action: String,
        context: Context,
        instanceId: Int
    ): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        intent.putExtra(EXTRA_INSTANCE_ID, instanceId)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        return PendingIntent.getBroadcast(context, instanceId, intent, pendingFlags)
    }

    fun create(
        context: Context,
        notificationId: Int,
        channelId: Int,
        stopAction: String,
        currentMetaProvider: () -> Any?,
        previewProvider: (Float) -> Bitmap?,
        onStop: () -> Unit,
    ): PlayerNotificationManager {
        val previewGate = NotificationPreviewGate()
        return PlayerNotificationManager.Builder(
            context,
            notificationId,
            channelId.toString()
        )
            .setChannelNameResourceId(R.string.player_notification_channel_name)
            .setChannelDescriptionResourceId(R.string.player_notification_channel_description)
            .setMediaDescriptionAdapter(object : MediaDescriptionAdapter {
                override fun getCurrentContentTitle(player: Player): CharSequence {
                    return when (val meta = currentMetaProvider()) {
                        is ResultEpisode -> meta.headerName
                        is ExtractorUri -> meta.headerName ?: meta.name
                        else -> null
                    } ?: "Unknown"
                }

                override fun createCurrentContentIntent(player: Player): PendingIntent? {
                    // Open the app without creating a new task to resume playback seamlessly
                    return PendingIntentCompat.getActivity(
                        context,
                        0,
                        Intent(context, MainActivity::class.java),
                        0,
                        false
                    )
                }

                override fun getCurrentContentText(player: Player): CharSequence? {
                    return when (val meta = currentMetaProvider()) {
                        is ResultEpisode -> meta.name
                        is ExtractorUri -> if (meta.headerName == null) null else meta.name
                        else -> null
                    }
                }

                override fun getCurrentLargeIcon(
                    player: Player,
                    callback: PlayerNotificationManager.BitmapCallback
                ): Bitmap? {
                    val appCtx = context.applicationContext
                    val token = previewGate.beginRequest(player)
                    val job = ioSafe {
                        try {
                            val url = when (val meta = currentMetaProvider()) {
                                is ResultEpisode -> meta.poster
                                else -> null
                            }
                            // if we have a poster url try with it first
                            if (url != null) {
                                val urlBitmap = appCtx.getImageBitmapFromUrl(url)
                                if (urlBitmap != null) {
                                    previewGate.deliverIfCurrent(token, player) {
                                        callback.onBitmap(urlBitmap)
                                    }
                                    return@ioSafe
                                }
                            }

                            // retry several times with a preview in case the preview generator is slow
                            repeat(10) {
                                if (!isActive) return@ioSafe
                                val preview = previewProvider(0.5f)
                                if (preview != null) {
                                    previewGate.deliverIfCurrent(token, player) {
                                        callback.onBitmap(preview)
                                    }
                                    return@ioSafe
                                }
                                delay(1000L)
                            }
                        } finally {
                            previewGate.finish(token)
                        }
                    }
                    previewGate.attachJob(token, job)

                    // return null as we want to use the callback
                    return null
                }
            }).setCustomActionReceiver(object : PlayerNotificationManager.CustomActionReceiver {
                // we have to use a custom action for stop if we want to exit the player instead of just stopping playback
                override fun createCustomActions(
                    context: Context,
                    instanceId: Int
                ): MutableMap<String, NotificationCompat.Action> {
                    return mutableMapOf(
                        stopAction to NotificationCompat.Action(
                            R.drawable.baseline_stop_24,
                            @SuppressLint("PrivateResource")
                            context.getString(androidx.media3.ui.R.string.exo_controls_stop_description),
                            createBroadcastIntent(stopAction, context, instanceId)
                        )
                    )
                }

                override fun getCustomActions(player: Player): MutableList<String> {
                    return mutableListOf(stopAction)
                }

                override fun onCustomAction(player: Player, action: String, intent: Intent) {
                    if (action == stopAction) {
                        onStop()
                    }
                }
            })
            .setPlayActionIconResourceId(R.drawable.ic_baseline_play_arrow_24)
            .setPauseActionIconResourceId(R.drawable.netflix_pause)
            .setSmallIconResourceId(R.drawable.baseline_headphones_24)
            .setStopActionIconResourceId(R.drawable.baseline_stop_24)
            .setRewindActionIconResourceId(R.drawable.go_back_30)
            .setFastForwardActionIconResourceId(R.drawable.go_forward_30)
            .setNextActionIconResourceId(R.drawable.ic_baseline_skip_next_24)
            .setPreviousActionIconResourceId(R.drawable.baseline_skip_previous_24)
            .build().apply {
                setColorized(true)
                setUseChronometer(true)

                // Don't show the prev episode button
                setUsePreviousAction(false)
                setUsePreviousActionInCompactView(false)

                // Don't show the next episode button
                setUseNextAction(false)
                setUseNextActionInCompactView(false)

                // Show the skip 30s in both modes
                setUseFastForwardAction(true)
                setUseFastForwardActionInCompactView(true)

                // Only show rewind in expanded
                setUseRewindAction(true)
                setUseRewindActionInCompactView(false)

                // Use custom stop action
                setUseStopAction(false)
            }
    }
}
