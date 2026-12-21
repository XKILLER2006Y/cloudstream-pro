package com.lagradost.cloudstream3.services

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build.VERSION.SDK_INT
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MainActivity.Companion.lastError
import com.lagradost.cloudstream3.MainActivity.Companion.setLastError
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.AppContextUtils.createNotificationChannel
import com.lagradost.cloudstream3.utils.AppContextUtils.isNetworkAvailable
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStore.getAllInFolderEntries
import com.lagradost.cloudstream3.utils.DataStore.removeKey as removeStoreKey
import com.lagradost.cloudstream3.utils.DataStore.setKey as setStoreKey
import com.lagradost.cloudstream3.utils.downloader.DownloadQueueManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadPauseCause
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_PAUSE_CAUSES
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_RESUME_IN_QUEUE
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_RESUME_PACKAGES
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadEvent
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadStatusEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.system.measureTimeMillis
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class DownloadQueueService : Service() {
    private var queueJob: kotlinx.coroutines.Job? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wakeLockJob: kotlinx.coroutines.Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var autoResumeJob: kotlinx.coroutines.Job? = null
    private val autoPausedIds = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    private val networkPauseDispatchIds = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    private val userPausedIds = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    @Volatile
    private var lastStartId: Int = -1
    @Volatile
    private var isNetworkConnected = true
    companion object {
        const val TAG = "DownloadQueueService"
        const val DOWNLOAD_QUEUE_CHANNEL_ID = "cloudstream3.download.queue"
        const val DOWNLOAD_QUEUE_CHANNEL_NAME = "Download queue service"
        const val DOWNLOAD_QUEUE_CHANNEL_DESCRIPTION = "App download queue notification."
        const val DOWNLOAD_QUEUE_NOTIFICATION_ID = 917194232 // Random unique
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val WAKE_LOCK_REFRESH_INTERVAL_MS = 5 * 60 * 1000L
        @Volatile
        var isRunning = false
        @Volatile
        var isLoopActive = false

        fun getIntent(
            context: Context,
        ): Intent {
            return Intent(context, DownloadQueueService::class.java)
        }

        private val _downloadInstances: MutableStateFlow<List<VideoDownloadManager.EpisodeDownloadInstance>> =
            MutableStateFlow(emptyList())

        /** Flow of all active downloads, not queued. May temporarily contain completed or failed EpisodeDownloadInstances.
         * Completed or failed instances are automatically removed by the download queue service.
         *
         */
        val downloadInstances: StateFlow<List<VideoDownloadManager.EpisodeDownloadInstance>> =
            _downloadInstances

        /**
         * Registers an instance before it starts. [DownloadQueueManager.popQueue]
         * calls this under its queue lock, so a cancel that races with the start
         * finds the instance instead of an empty queue and an untracked download.
         */
        fun registerDownloadInstance(instance: VideoDownloadManager.EpisodeDownloadInstance) {
            _downloadInstances.update { instances ->
                if (instances.any { it.downloadQueueWrapper.id == instance.downloadQueueWrapper.id }) {
                    instances
                } else {
                    instances + instance
                }
            }
        }

        private val totalDownloadFlow =
            downloadInstances.combine(DownloadQueueManager.queue) { instances, queue ->
                instances to queue
            }
                .combine(VideoDownloadManager.currentDownloads) { (instances, queue), currentDownloads ->
                    Triple(instances, queue, currentDownloads)
                }
    }


    private val baseNotification by lazy {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent =
            PendingIntentCompat.getActivity(this, 0, intent, 0, false)

        val activeDownloads = resources.getQuantityString(R.plurals.downloads_active, 0).format(0)
        val activeQueue = resources.getQuantityString(R.plurals.downloads_queued, 0).format(0)

        NotificationCompat.Builder(this, DOWNLOAD_QUEUE_CHANNEL_ID)
            .setOngoing(true) // Make it persistent
            .setAutoCancel(false)
            .setColorized(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            // If low priority then the notification might not show :(
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColor(ContextCompat.getColor(this, R.color.colorPrimary))
            .setContentText(activeDownloads)
            .setSubText(activeQueue)
            .setContentIntent(pendingIntent)
            .setSmallIcon(R.drawable.download_icon_load)
    }


    private fun hasPendingNetworkResume(): Boolean {
        return autoPausedIds.any { !userPausedIds.contains(it) } ||
                VideoDownloadManager.downloadStatus.any { it.value == VideoDownloadManager.DownloadType.IsPaused && !userPausedIds.contains(it.key) }
    }

    private fun persistPauseCause(id: Int, cause: DownloadPauseCause?) {
        if (cause == null) {
            this.removeStoreKey(KEY_PAUSE_CAUSES, id.toString())
        } else {
            this.setStoreKey(KEY_PAUSE_CAUSES, id.toString(), cause)
        }
    }

    private fun clearPauseCause(id: Int) = persistPauseCause(id, null)

    /**
     * Restores persisted pause causes before the queue loop starts. Only ids
     * that still have a live instance or a resumable package are kept; stale
     * entries (completed/stopped downloads) are deleted. A user pause must
     * survive recreation as a user pause, otherwise the network auto-resume
     * path would start it again.
     */
    private fun restorePauseCauses() {
        val stored = this.getAllInFolderEntries<DownloadPauseCause>(KEY_PAUSE_CAUSES)
            .mapNotNull { (path, cause) -> path.toIntOrNull()?.let { it to cause } }
            .toMap()
        if (stored.isEmpty()) return

        val activeIds = _downloadInstances.value.map { it.downloadQueueWrapper.id }.toSet()
        val validIds = stored.keys.filterTo(mutableSetOf()) { id ->
            id in activeIds ||
                    VideoDownloadManager.getDownloadQueuePackage(this, id) != null ||
                    VideoDownloadManager.getDownloadResumePackage(this, id) != null
        }

        val staleIds = VideoDownloadManager.restorePauseState(
            stored = stored,
            validIds = validIds,
            userPausedIds = userPausedIds,
            autoPausedIds = autoPausedIds,
        )
        for (id in staleIds) {
            this.removeStoreKey(KEY_PAUSE_CAUSES, id.toString())
        }

        // A restored user pause must be visible as paused; a fresh process has
        // no metadata instance to publish the status itself.
        for (id in userPausedIds) {
            val status = VideoDownloadManager.downloadStatus[id]
            if (status != VideoDownloadManager.DownloadType.IsDone &&
                status != VideoDownloadManager.DownloadType.IsStopped
            ) {
                VideoDownloadManager.downloadStatus[id] = VideoDownloadManager.DownloadType.IsPaused
            }
        }
    }

    private fun refreshWakeLock() {
        safe {
            val lock = wakeLock ?: return@safe
            if (lock.isHeld) {
                lock.release()
            }
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun handleNetworkLost() {
        isNetworkConnected = false
        autoResumeJob?.cancel()
        autoResumeJob = null
        ioSafe {
            val instances = _downloadInstances.value
            for (instance in instances) {
                val id = instance.downloadQueueWrapper.id
                val status = VideoDownloadManager.downloadStatus[id]
                if ((status == VideoDownloadManager.DownloadType.IsDownloading || status == VideoDownloadManager.DownloadType.IsPending || status == null) &&
                    !userPausedIds.contains(id)
                ) {
                    Log.d(TAG, "Network disconnected: auto-pausing active download $id to preserve progress")
                    autoPausedIds.add(id)
                    persistPauseCause(id, DownloadPauseCause.Auto)
                    networkPauseDispatchIds.add(id)
                    try {
                        VideoDownloadManager.downloadStatus[id] = VideoDownloadManager.DownloadType.IsPaused
                        VideoDownloadManager.downloadStatusEvent.invoke(id to VideoDownloadManager.DownloadType.IsPaused)
                        VideoDownloadManager.downloadEvent.invoke(id to VideoDownloadManager.DownloadActionType.Pause)
                    } finally {
                        networkPauseDispatchIds.remove(id)
                    }
                }
            }
            updateNotification(this@DownloadQueueService, 0, DownloadQueueManager.queue.value.size)
        }
    }

    private fun triggerAutoResume() {
        isNetworkConnected = true
        autoResumeJob?.cancel()
        autoResumeJob = ioSafe {
            // Debounce to allow network connection and DNS routing to settle
            delay(1500.milliseconds)
            if (!isRunning || !isNetworkConnected) return@ioSafe

            val context = this@DownloadQueueService
            refreshWakeLock()
            Log.d(TAG, "Network restored: initiating auto-resume for paused downloads")

            // 1. Resume active instances that are currently paused and not manually paused by the user
            val instances = _downloadInstances.value
            for (instance in instances) {
                val id = instance.downloadQueueWrapper.id
                val status = VideoDownloadManager.downloadStatus[id]
                if (!userPausedIds.contains(id) && (status == VideoDownloadManager.DownloadType.IsPaused || autoPausedIds.contains(id))) {
                    Log.d(TAG, "Auto-resuming active download instance $id")
                    autoPausedIds.remove(id)
                    clearPauseCause(id)
                    VideoDownloadManager.downloadStatus[id] = VideoDownloadManager.DownloadType.IsDownloading
                    VideoDownloadManager.downloadStatusEvent.invoke(id to VideoDownloadManager.DownloadType.IsDownloading)
                    VideoDownloadManager.downloadEvent.invoke(id to VideoDownloadManager.DownloadActionType.Resume)
                }
            }

            // 2. Resume any other registered paused downloads not in userPausedIds
            val pausedIds = VideoDownloadManager.downloadStatus.filter { (id, status) ->
                status == VideoDownloadManager.DownloadType.IsPaused && !userPausedIds.contains(id)
            }.keys.toList()

            for (id in pausedIds) {
                if (instances.none { it.downloadQueueWrapper.id == id }) {
                    Log.d(TAG, "Auto-resuming paused download id $id from queue/resume-package")
                    autoPausedIds.remove(id)
                    clearPauseCause(id)
                    val pkg = VideoDownloadManager.getDownloadResumePackage(context, id)
                    if (pkg != null) {
                        DownloadQueueManager.addToQueue(pkg.toWrapper())
                    } else {
                        VideoDownloadManager.downloadStatus[id] = VideoDownloadManager.DownloadType.IsDownloading
                        VideoDownloadManager.downloadStatusEvent.invoke(id to VideoDownloadManager.DownloadType.IsDownloading)
                        VideoDownloadManager.downloadEvent.invoke(id to VideoDownloadManager.DownloadActionType.Resume)
                    }
                }
            }

            // 3. Resume any lingering autoPausedIds
            for (id in autoPausedIds.toList()) {
                autoPausedIds.remove(id)
                if (userPausedIds.contains(id)) continue
                clearPauseCause(id)
                val pkg = VideoDownloadManager.getDownloadResumePackage(context, id)
                if (pkg != null) {
                    DownloadQueueManager.addToQueue(pkg.toWrapper())
                }
            }

            // 4. Force queue evaluation
            DownloadQueueManager.forceRefreshQueue()
        }
    }

    private fun updateNotification(context: Context, downloads: Int, queued: Int) {
        if (SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        val isWaitingNetwork = !isNetworkConnected && hasPendingNetworkResume()
        val activeDownloads = if (isWaitingNetwork) {
            getString(R.string.download_paused)
        } else {
            resources.getQuantityString(R.plurals.downloads_active, downloads).format(downloads)
        }
        val activeQueue = if (isWaitingNetwork) {
            getString(R.string.download_waiting_for_network)
        } else {
            resources.getQuantityString(R.plurals.downloads_queued, queued).format(queued)
        }

        val newNotification = baseNotification
            .setContentText(activeDownloads)
            .setSubText(activeQueue)
            .build()

        safe {
            NotificationManagerCompat.from(context)
                .notify(DOWNLOAD_QUEUE_NOTIFICATION_ID, newNotification)
        }
    }

    // We always need to listen to events, even before the download is launched.
    // Stopping link loading is an event which can trigger before downloading.
    val downloadEventListener: (Pair<Int, VideoDownloadManager.DownloadActionType>) -> Unit = { event ->
        when (event.second) {
            VideoDownloadManager.DownloadActionType.Stop -> {
                autoPausedIds.remove(event.first)
                userPausedIds.remove(event.first)
                clearPauseCause(event.first)
                removeKey(KEY_RESUME_PACKAGES, event.first.toString())
                removeKey(KEY_RESUME_IN_QUEUE, event.first.toString())
                DownloadQueueManager.cancelDownload(event.first)
            }

            VideoDownloadManager.DownloadActionType.Pause -> {
                // Pause events dispatched by handleNetworkLost are tagged before invoke,
                // so a manual pause of an already auto-paused download still sticks.
                if (networkPauseDispatchIds.remove(event.first)) {
                    // Auto-paused because connectivity was lost.
                } else {
                    autoPausedIds.remove(event.first)
                    userPausedIds.add(event.first)
                    persistPauseCause(event.first, DownloadPauseCause.User)
                }
            }

            VideoDownloadManager.DownloadActionType.Resume -> {
                userPausedIds.remove(event.first)
                autoPausedIds.remove(event.first)
                clearPauseCause(event.first)
                // The queue may still hold a download that was skipped while
                // user-paused; a refresh lets popQueue pick it up now.
                DownloadQueueManager.forceRefreshQueue()
            }
        }
    }

    val downloadStatusEventListener: (Pair<Int, VideoDownloadManager.DownloadType>) -> Unit = { event ->
        val id = event.first
        val status = event.second
        when {
            status == VideoDownloadManager.DownloadType.IsFailed && !isNetworkConnected -> {
                Log.d(TAG, "Download $id failed during network outage; flagged for auto-resume")
                autoPausedIds.add(id)
                persistPauseCause(id, DownloadPauseCause.Auto)
            }

            status == VideoDownloadManager.DownloadType.IsDone ||
                    status == VideoDownloadManager.DownloadType.IsStopped -> {
                autoPausedIds.remove(id)
                userPausedIds.remove(id)
                clearPauseCause(id)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    override fun onCreate() {
        isRunning = true
        val context: Context = this // To make code more readable

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "cloudstream3:download_queue")?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            logError(e)
        }

        Log.d(TAG, "Download queue service started.")
        this.createNotificationChannel(
            DOWNLOAD_QUEUE_CHANNEL_ID,
            DOWNLOAD_QUEUE_CHANNEL_NAME,
            DOWNLOAD_QUEUE_CHANNEL_DESCRIPTION
        )
        try {
            if (SDK_INT >= 29) {
                startForeground(
                    DOWNLOAD_QUEUE_NOTIFICATION_ID,
                    baseNotification.build(),
                    FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(DOWNLOAD_QUEUE_NOTIFICATION_ID, baseNotification.build())
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start foreground for DownloadQueueService", e)
            logError(e)
            try {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            } catch (e: Exception) {
                logError(e)
            }
            wakeLock = null
            isLoopActive = false
            isRunning = false
            stopSelf()
            return
        }

        downloadEvent += downloadEventListener
        downloadStatusEvent += downloadStatusEventListener

        // Restore persisted user/auto pause causes before the queue loop runs.
        restorePauseCauses()

        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                isNetworkConnected = context.isNetworkAvailable()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        super.onAvailable(network)
                        Log.d(TAG, "NetworkCallback onAvailable: connection established")
                        triggerAutoResume()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities
                    ) {
                        super.onCapabilitiesChanged(network, networkCapabilities)
                        val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        val isValidated = networkCapabilities
                            .hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (hasInternet && isValidated && (!isNetworkConnected || autoPausedIds.isNotEmpty())) {
                            Log.d(TAG, "NetworkCallback onCapabilitiesChanged: internet validated")
                            triggerAutoResume()
                        }
                    }

                    override fun onLost(network: Network) {
                        super.onLost(network)
                        Log.d(TAG, "NetworkCallback onLost: connection lost")
                        handleNetworkLost()
                    }
                }
                networkCallback = callback

                cm.registerDefaultNetworkCallback(callback)
            }
        } catch (e: Exception) {
            logError(e)
        }

        ensureQueueLoopRunning()
        if (isNetworkConnected && autoPausedIds.any { !userPausedIds.contains(it) }) {
            triggerAutoResume()
        }
        wakeLockJob = ioSafe {
            while (isRunning) {
                delay(WAKE_LOCK_REFRESH_INTERVAL_MS)
                if (!isRunning) break
                refreshWakeLock()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    @Synchronized
    private fun ensureQueueLoopRunning() {
        if (queueJob?.isActive == true) return
        val context: Context = this
        isLoopActive = true
        queueJob = ioSafe {
            // Ensure this is up to date to prevent race conditions with MainActivity launches
            setLastError(context)
            // Early return, to prevent waiting for plugins in safe mode
            if (lastError != null) return@ioSafe

            // Try to ensure all plugins are loaded before starting the downloader.
            // To prevent infinite stalls we use a timeout of 15 seconds, it is judged as long enough
            val timeout = 15.seconds
            val timeTaken = withTimeoutOrNull(timeout) {
                measureTimeMillis {
                    while (!(PluginManager.loadedOnlinePlugins && PluginManager.loadedLocalPlugins)) {
                        delay(100.milliseconds)
                    }
                }
            }

            debugWarning({ timeTaken == null || timeTaken > 3_000 }, {
                "Abnormally long downloader startup time of: ${timeTaken ?: timeout.inWholeMilliseconds}ms"
            })
            debugAssert({ timeTaken == null }, { "Downloader startup should not time out" })

            totalDownloadFlow
                .debounce { (instances, queue) ->
                    // Filter away incorrect transient queue states.
                    // For example when we pop the queue and add a download instance there exists a transient state where
                    // there is no queue and no download instances (leading to an early exit)
                    if (instances.isEmpty() && queue.isEmpty()) {
                        500.milliseconds
                    } else {
                        0.milliseconds
                    }
                }
                .takeWhile { (instances, queue) ->
                    // Stop if destroyed
                    isRunning
                            // Run as long as there is a queue to process or paused downloads waiting for network
                            && (instances.isNotEmpty() || queue.isNotEmpty() || hasPendingNetworkResume())
                            // Run as long as there are no app crashes
                            && lastError == null
                }
                .collect { (_, queue, currentDownloads) ->
                    // Remove completed or failed
                    val newInstances = _downloadInstances.updateAndGet { currentInstances ->
                        currentInstances.filterNot { it.isCompleted || it.isFailed || it.isCancelled }
                    }

                    val maxDownloads = VideoDownloadManager.maxConcurrentDownloads(context)
                    val currentInstanceCount = newInstances.size

                    val newDownloads = minOf(
                        // Cannot exceed the max downloads
                        maxOf(0, maxDownloads - currentInstanceCount),
                        // Cannot start more downloads than the queue size
                        queue.size
                    )

                    // Cant start multiple downloads at once. If this is rerun it may start too many downloads.
                    if (newDownloads > 0) {
                        // User-paused downloads stay in the queue untouched until
                        // the Resume event clears their persisted pause cause.
                        val pausedIds = synchronized(userPausedIds) { userPausedIds.toSet() }
                        val downloadInstance = DownloadQueueManager.popQueue(context, pausedIds)
                        if (downloadInstance != null) {
                            // popQueue registered the instance itself, before
                            // startDownload, so cancellation cannot miss it.
                            downloadInstance.startDownload()
                        }
                    }

                    // The downloads actually displayed to the user with a notification
                    val currentVisualDownloads =
                        currentDownloads.size + newInstances.count {
                            currentDownloads.contains(it.downloadQueueWrapper.id)
                                .not()
                        }
                    // Just the queue
                    val currentVisualQueue = queue.size

                    updateNotification(context, currentVisualDownloads, currentVisualQueue)
                }
        }

        // Stop self regardless of job outcome unless new work arrived concurrently
        queueJob?.invokeOnCompletion { throwable ->
            if (throwable != null) {
                logError(throwable)
            }
            if (!isRunning) {
                isLoopActive = false
                return@invokeOnCompletion
            }
            val hasWork = DownloadQueueManager.queue.value.isNotEmpty() ||
                _downloadInstances.value.isNotEmpty() ||
                hasPendingNetworkResume()
            if (hasWork && lastError == null) {
                ensureQueueLoopRunning()
            } else {
                isLoopActive = false
                safe {
                    val sid = lastStartId
                    if (sid != -1) stopSelfResult(sid) else stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        Log.d(TAG, "Download queue service stopped.")
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        } catch (e: Exception) {
            logError(e)
        }
        networkCallback = null
        autoResumeJob?.cancel()
        autoResumeJob = null
        wakeLockJob?.cancel()
        wakeLockJob = null
        autoPausedIds.clear()
        userPausedIds.clear()

        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            logError(e)
        }
        wakeLock = null
        queueJob?.cancel()
        queueJob = null
        downloadEvent -= downloadEventListener
        downloadStatusEvent -= downloadStatusEventListener
        // Keep active instances (they hold the application context and their
        // jobs live in the app-wide worker scope) so a recreated service
        // reattaches to them instead of dropping and restarting the downloads.
        // Persisted pause causes are restored in onCreate.
        isLoopActive = false
        isRunning = false
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ensureQueueLoopRunning()
        return START_STICKY // We want the service restarted if its killed
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(reason: Int) {
        stopSelf()
        Log.e(TAG, "Service stopped due to timeout: $reason")
    }

}
