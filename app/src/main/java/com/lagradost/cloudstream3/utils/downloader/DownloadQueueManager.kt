package com.lagradost.cloudstream3.utils.downloader

import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.services.DownloadQueueService
import com.lagradost.cloudstream3.services.DownloadQueueService.Companion.downloadInstances
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadQueueWrapper
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.KEY_RESUME_IN_QUEUE
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadStatus
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadStatusEvent
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.getDownloadFileInfo
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.getDownloadQueuePackage
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.getDownloadResumePackage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import java.util.concurrent.atomic.AtomicBoolean

// 1. Put a download on the queue
// 2. The queue manager starts a foreground service to handle the queue
// 3. The service starts work manager jobs to handle the downloads?
object DownloadQueueManager {
    private const val TAG = "DownloadQueueManager"
    const val QUEUE_KEY = "download_queue_key"

    /** Flow of all active queued download, no active downloads.
     * This flow may see many changes, do not place expensive observers.
     * downloadInstances is the flow keeping track of active downloads.
     * @see com.lagradost.cloudstream3.services.DownloadQueueService.Companion.downloadInstances
     */
    private val _queue: MutableStateFlow<Array<DownloadQueueWrapper>> by lazy {
        /** Persistent queue */
        val currentValue = getKey<Array<DownloadQueueWrapper>>(QUEUE_KEY) ?: emptyArray()
        MutableStateFlow(currentValue)
    }

    val queue: StateFlow<Array<DownloadQueueWrapper>> by lazy { _queue }

    private val hasInitializedCollector = AtomicBoolean(false)
    private val hasRecoveredResumeQueue = AtomicBoolean(false)
    private val popLock = Any()

    /** Start the queue, marks all queue objects as in progress.
     * Note that this may run twice without the service restarting
     * because MainActivity may be recreated. */
    fun init(context: Context) {
        if (hasInitializedCollector.compareAndSet(false, true)) {
            ioSafe {
                _queue.collect { queue ->
                    setKey(QUEUE_KEY, queue)
                }
            }
        }

        ioSafe startQueue@{
            // Do not automatically start the queue if safe mode is activated.
            if (PluginManager.isSafeMode()) {
                // Prevent misleading UI
                VideoDownloadManager.cancelAllDownloadNotifications(context)
                return@startQueue
            }

            if (hasRecoveredResumeQueue.compareAndSet(false, true)) {
                val activeInstanceIds = downloadInstances.value.map { it.downloadQueueWrapper.id }.toSet()
                val preResumeIds = getPreResumeIds().filterNot { id ->
                    VideoDownloadManager.currentDownloads.value.contains(id) || activeInstanceIds.contains(id)
                }
                val resumeQueue = preResumeIds.mapNotNull { id ->
                    getDownloadResumePackage(context, id)?.toWrapper()
                        ?: getDownloadQueuePackage(context, id)
                }

                _queue.updateAndGet { localQueue ->
                    // Add resume packages to the first part of the queue, since they may have been removed from the queue when they started
                    (resumeQueue + localQueue).distinctBy { it.id }.toTypedArray()
                }

                // Once added to the queue they can be safely removed individually
                preResumeIds.forEach { id ->
                    removeKey(KEY_RESUME_IN_QUEUE, id.toString())
                }
            }

            val newQueue = _queue.value
            // Make sure the download buttons display a pending status
            newQueue.forEach { obj ->
                setQueueStatus(obj.id, VideoDownloadManager.DownloadType.IsPending)
            }

            if (newQueue.any()) {
                startQueueService(context)
            }
        }
    }

    /** Downloads not yet started or in progress. */
    private fun getPreResumeIds(): Set<Int> {
        return getKeys(KEY_RESUME_IN_QUEUE)?.mapNotNull {
            it.substringAfter("$KEY_RESUME_IN_QUEUE/").toIntOrNull()
        }?.toSet()
            ?: emptySet()
    }

    /** Adds an object to the internal persistent queue. It does not re-add an existing item. @return true if successfully added  */
    private fun add(downloadQueueWrapper: DownloadQueueWrapper): Boolean {
        Log.d(TAG, "Download added to queue: $downloadQueueWrapper")
        val newQueue = _queue.updateAndGet { localQueue ->
            // Do not add the same episode twice
            if (downloadQueueWrapper.isCurrentlyDownloading() || localQueue.any { it.id == downloadQueueWrapper.id }) {
                return@updateAndGet localQueue
            }
            localQueue + downloadQueueWrapper
        }
        return newQueue.any { it.id == downloadQueueWrapper.id }
    }

    /** Removes all objects with the same id from the internal persistent queue */
    private fun remove(id: Int) {
        Log.d(TAG, "Download removed from the queue: $id")
        _queue.update { localQueue ->
            // The check is to prevent unnecessary updates
            if (!localQueue.any { it.id == id }) {
                return@update localQueue
            }

            localQueue.filter { it.id != id }.toTypedArray()
        }
    }

    /** Removes all items and returns the previous queue */
    private fun removeAll(): Array<DownloadQueueWrapper> {
        Log.d(TAG, "Removed everything from queue")
        return _queue.getAndUpdate {
            emptyArray()
        }
    }

    private fun reorder(downloadQueueWrapper: DownloadQueueWrapper, newPosition: Int) {
        _queue.update { localQueue ->
            val id = downloadQueueWrapper.id
            val filtered = localQueue.filter { it.id != id }.toMutableList()
            val newIndex = newPosition.coerceIn(0, filtered.size)
            filtered.add(newIndex, downloadQueueWrapper)
            filtered.toTypedArray()
        }
    }

    /**
     * Start a real download from the first queue item whose id is not in
     * [skipIds] (downloads the user explicitly paused). The instance is
     * registered in [downloadInstances] before this returns, under [popLock],
     * so a concurrent [cancelDownload] can always find it.
     */
    fun popQueue(
        context: Context,
        skipIds: Set<Int> = emptySet(),
    ): VideoDownloadManager.EpisodeDownloadInstance? {
        return synchronized(popLock) {
            val first = queue.value.firstOrNull { it.id !in skipIds } ?: return null
            remove(first.id)
            val downloadInstance = VideoDownloadManager.EpisodeDownloadInstance(
                context.applicationContext ?: context,
                first
            )
            DownloadQueueService.registerDownloadInstance(downloadInstance)
            downloadInstance
        }
    }

    /** Marks the item as in queue for the download button */
    private fun setQueueStatus(id: Int, status: VideoDownloadManager.DownloadType) {
        downloadStatusEvent.invoke(
            Pair(
                id,
                status
            )
        )
        downloadStatus[id] = status
    }

    private fun startQueueService(context: Context?) {
        if (context == null) {
            Log.d(TAG, "Cannot start download queue service, null context.")
            return
        }
        // Do not redundantly restart if both service and queue loop are actively running
        if (DownloadQueueService.isRunning && DownloadQueueService.isLoopActive) {
            return
        }
        ioSafe {
            try {
                val intent = DownloadQueueService.getIntent(context)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                com.lagradost.cloudstream3.mvvm.logError(e)
            }
        }
    }

    /** Cancels an active download or removes it from queue depending on where it is. */
    fun cancelDownload(id: Int) {
        Log.d(TAG, "Cancelling download: $id")

        // Synchronize with popQueue: either the item is still in the queue and
        // removed here, or popQueue registered its instance first and we cancel
        // that instance. There is no unowned window between the two.
        synchronized(popLock) {
            val currentInstance = downloadInstances.value.find { it.downloadQueueWrapper.id == id }

            if (currentInstance != null) {
                currentInstance.cancelDownload()
            } else {
                removeFromQueueNow(id)
            }
        }
    }

    private fun removeFromQueueNow(id: Int) {
        remove(id)
        setQueueStatus(id, VideoDownloadManager.DownloadType.IsStopped)
    }

    /** Cancel and remove all inactive downloads */
    fun removeAllFromQueue() {
        downloadInstances.value
            .filter {
                val status = downloadStatus[it.downloadQueueWrapper.id]
                status != VideoDownloadManager.DownloadType.IsDownloading && status != VideoDownloadManager.DownloadType.IsPaused
            }
            .forEach { it.cancelDownload() }

        removeAll().forEach { wrapper ->
            setQueueStatus(wrapper.id, VideoDownloadManager.DownloadType.IsStopped)
        }
    }

    /** Removes all objects with the same id from the internal persistent queue  */
    fun removeFromQueue(id: Int) {
        ioSafe {
            removeFromQueueNow(id)
        }
    }

    /** Will move the download queue wrapper to a new position in the queue.
     * If the item does not exist it will also insert it. */
    fun reorderItem(downloadQueueWrapper: DownloadQueueWrapper, newPosition: Int) {
        ioSafe {
            reorder(downloadQueueWrapper, newPosition)
        }
    }

    /** Add a new object to the queue. Will not queue completed downloads or current downloads. */
    fun addToQueue(downloadQueueWrapper: DownloadQueueWrapper) = safe {
        val context = CloudStreamApp.context ?: return@safe
        val fileInfo = getDownloadFileInfo(context, downloadQueueWrapper.id)
        val isComplete = fileInfo != null &&
                // Assure no division by 0
                fileInfo.totalBytes > 0 &&
                // If more than 98% downloaded then do not add to queue
                (fileInfo.fileLength.toFloat() / fileInfo.totalBytes.toFloat()) > 0.98f
        // Do not queue completed files!
        if (isComplete) return@safe

        if (add(downloadQueueWrapper)) {
            setQueueStatus(downloadQueueWrapper.id, VideoDownloadManager.DownloadType.IsPending)
            startQueueService(context)
        }
    }

    /** Refreshes the queue flow with the same value, but copied.
     * Good to run if the downloads are affected by some outside value change. */
    fun forceRefreshQueue() {
        _queue.update { localQueue ->
            localQueue.copyOf()
        }
    }
}