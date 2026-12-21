package com.lagradost.cloudstream3.cast

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.AppContextUtils.createNotificationChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service keeping [CastProxyServer] and the Wi-Fi socket alive while casting to a TV
 * even when the phone screen is turned off. Provides media notification controls (-10s, Play/Pause, +10s, Stop).
 */
class CastProxyService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var maintenanceJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    companion object {
        const val CHANNEL_ID = "cloudstream3.cast.playback"
        const val CHANNEL_NAME = "TV Casting"
        const val CHANNEL_DESC = "Direct Wi-Fi movie casting and remote controls."
        const val NOTIFICATION_ID = 917194288

        const val ACTION_TOGGLE_PLAY = "com.lagradost.cloudstream3.cast.ACTION_TOGGLE_PLAY"
        const val ACTION_REWIND_10 = "com.lagradost.cloudstream3.cast.ACTION_REWIND_10"
        const val ACTION_FORWARD_10 = "com.lagradost.cloudstream3.cast.ACTION_FORWARD_10"
        const val ACTION_STOP_CAST = "com.lagradost.cloudstream3.cast.ACTION_STOP_CAST"

        fun start(context: Context) {
            try {
                val intent = Intent(context, CastProxyService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                android.util.Log.w("CastProxyService", "Cannot start foreground service from background: ${e.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CastProxyService::class.java))
        }

        private fun castNeedsProxy(context: Context): Boolean =
            TvCastManager.state.value.activeDevice != null ||
                TvCastManager.isAnyCastConnected(context)

        fun stopIfIdle(context: Context) {
            if (CastProxySessionPolicy.shouldStopService(
                    castNeedsProxy = castNeedsProxy(context),
                    remainingSessions = CastProxyServer.sessionCount(),
                )
            ) {
                stop(context)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            CHANNEL_DESC
        )
        CastProxyServer.ensureStarted()
        acquireLocks()

        val initialNotification = buildNotification(TvCastManager.state.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        stateJob = serviceScope.launch {
            var lastNotifyKey: String? = null
            var lastNotifyAtMs = 0L
            TvCastManager.state.collectLatest { uiState ->
                safe {
                    val hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        ActivityCompat.checkSelfPermission(
                            this@CastProxyService,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                    if (!hasNotifPerm) return@safe
                    // Position polls land every ~2s. Only rebuild the notification when
                    // something visible changed, and never more than once per 5s for position
                    // alone; rebuilding + notify() on every poll wastes battery on the TV.
                    val key = listOf(
                        uiState.title,
                        uiState.subtitle,
                        uiState.activeDevice?.name,
                        uiState.isPlaying,
                        uiState.isBuffering,
                        uiState.errorMessage,
                        uiState.durationMs,
                        uiState.positionMs / 5_000L,
                    ).joinToString("|")
                    val now = System.currentTimeMillis()
                    if (key == lastNotifyKey && now - lastNotifyAtMs < 5_000L) return@safe
                    lastNotifyKey = key
                    lastNotifyAtMs = now
                    val manager = NotificationManagerCompat.from(this@CastProxyService)
                    manager.notify(NOTIFICATION_ID, buildNotification(uiState))
                }
            }
        }
        maintenanceJob = serviceScope.launch {
            while (isActive) {
                delay(CastProxySessionPolicy.SESSION_MAINTENANCE_INTERVAL_MS)
                withContext(Dispatchers.IO) {
                    CastProxyServer.expireIdleBrowserSessions()
                }
                if (CastProxySessionPolicy.shouldStopService(
                        castNeedsProxy = castNeedsProxy(applicationContext),
                        remainingSessions = CastProxyServer.sessionCount(),
                    )
                ) {
                    stopSelf()
                    return@launch
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_TOGGLE_PLAY -> TvCastManager.togglePlayPause()
            ACTION_REWIND_10 -> TvCastManager.seekBy(-10_000L)
            ACTION_FORWARD_10 -> TvCastManager.seekBy(10_000L)
            ACTION_STOP_CAST -> {
                TvCastManager.stopAndDisconnect(applicationContext)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        maintenanceJob?.cancel()
        maintenanceJob = null
        serviceScope.cancel()
        releaseLocks()
        // stopSelf()/stopService() does not reliably clear the foreground notification on all
        // OEM ROMs; the cast card would otherwise outlive the session.
        runCatching {
            @Suppress("DEPRECATION")
            stopForeground(true)
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        }
        if (CastProxySessionPolicy.shouldStopServerOnServiceDestroyed(
                castNeedsProxy = castNeedsProxy(applicationContext),
                hasSessions = CastProxyServer.sessionCount() > 0,
            )
        ) {
            CastProxyServer.stop()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        safe {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CloudStream:CastProxyWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L) // 6h safety cap
            }
        }
        safe {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "CloudStream:CastProxyWifiLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        safe {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            wakeLock = null
        }
        safe {
            if (wifiLock?.isHeld == true) wifiLock?.release()
            wifiLock = null
        }
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent? {
        val intent = Intent(this, CastProxyService::class.java).apply {
            this.action = action
        }
        // getService can return null on some OEM ROMs; a missing action must degrade to a
        // notification without that button instead of crashing the cast service.
        return runCatching {
            PendingIntentCompat.getService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT,
                false
            )
        }.getOrNull()
    }

    private fun buildNotification(ui: TvCastManager.CastStateUi): Notification {
        val openRemoteIntent = Intent(this, TvCastControllerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntentCompat.getActivity(
            this,
            100,
            openRemoteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false
        )

        val deviceLabel = ui.activeDevice?.name ?: "TV"
        val titleText = ui.title.ifBlank { "Casting to $deviceLabel" }
        val statusText = buildString {
            append(deviceLabel)
            if (ui.durationMs > 0L) {
                append(" • ")
                append(CastTimeFormat.format(ui.positionMs))
                append(" / ")
                append(CastTimeFormat.format(ui.durationMs))
            }
        }

        val playPauseIcon = if (ui.isPlaying) R.drawable.netflix_pause else R.drawable.ic_baseline_play_arrow_24
        val playPauseLabel = if (ui.isPlaying) "Pause" else "Play"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_baseline_tv_24)
            .setContentTitle(titleText)
            .setContentText(statusText)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        actionPendingIntent(ACTION_REWIND_10, 101)?.let {
            builder.addAction(R.drawable.go_back_10, "-10s", it)
        }
        actionPendingIntent(ACTION_TOGGLE_PLAY, 102)?.let {
            builder.addAction(playPauseIcon, playPauseLabel, it)
        }
        actionPendingIntent(ACTION_FORWARD_10, 103)?.let {
            builder.addAction(R.drawable.go_forward_10, "+10s", it)
        }
        actionPendingIntent(ACTION_STOP_CAST, 104)?.let {
            builder.addAction(R.drawable.ic_baseline_close_24, "Stop", it)
        }
        return builder.build()
    }
}
