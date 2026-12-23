package com.lagradost.cloudstream3.utils.downloader


import android.app.Notification
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.IDownloadableMinimum
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_NAVIGATE_TO
import com.lagradost.cloudstream3.ui.player.LOADTYPE_INAPP_DOWNLOAD
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper.getLinkPriority
import com.lagradost.cloudstream3.ui.result.ExtractorSubtitleLink
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragment
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.DataStore.getKey
import com.lagradost.cloudstream3.utils.DataStore.removeKey
import com.lagradost.cloudstream3.utils.Event
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.M3u8Helper2
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromTagToEnglishLanguageName
import com.lagradost.cloudstream3.utils.SubtitleUtils.deleteMatchingSubtitles
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getBasePath
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getDefaultDir
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getFileName
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getFolder
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.sanitizeFilename
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.toFile
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.CreateNotificationMetadata
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadEpisodeMetadata
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadItem
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadResumePackage
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadStatus
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadedFileInfo
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadedFileInfoResult
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.LazyStreamDownloadResponse
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.StreamData
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadQueueWrapper
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.appendAndDontOverride
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.cancel
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.downloadSubtitle
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.join
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.safefile.SafeFile
import com.lagradost.safefile.closeQuietly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream

const val DOWNLOAD_CHANNEL_ID = "cloudstream3.general"
const val DOWNLOAD_CHANNEL_NAME = "Downloads"
const val DOWNLOAD_CHANNEL_DESCRIPT = "The download notification channel"

object VideoDownloadManager {
    fun maxConcurrentDownloads(context: Context): Int =
        PreferenceManager.getDefaultSharedPreferences(context)
            ?.getInt(context.getString(R.string.download_parallel_key), 3) ?: 3

    private fun maxConcurrentConnections(context: Context): Int =
        PreferenceManager.getDefaultSharedPreferences(context)
            ?.getInt(context.getString(R.string.download_concurrent_key), 3) ?: 3

    private val _currentDownloads: MutableStateFlow<Set<Int>> = MutableStateFlow(emptySet())
    val currentDownloads: StateFlow<Set<Int>> = _currentDownloads

    const val TAG = "VDM"

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/116.0.0.0 Safari/537.36"

    @get:DrawableRes
    val imgDone get() = R.drawable.rddone

    @get:DrawableRes
    val imgDownloading get() = R.drawable.rdload

    @get:DrawableRes
    val imgPaused get() = R.drawable.rdpause

    @get:DrawableRes
    val imgStopped get() = R.drawable.rderror

    @get:DrawableRes
    val imgError get() = R.drawable.rderror

    @get:DrawableRes
    val pressToPauseIcon get() = R.drawable.ic_baseline_pause_24

    @get:DrawableRes
    val pressToResumeIcon get() = R.drawable.ic_baseline_play_arrow_24

    @get:DrawableRes
    val pressToStopIcon get() = R.drawable.baseline_stop_24

    enum class DownloadType {
        IsPaused,
        IsDownloading,
        IsDone,
        IsFailed,
        IsStopped,
        IsPending
    }

    enum class DownloadActionType {
        Pause,
        Resume,
        Stop,
    }


    /** Invalid input, just skip to the next one as the same args will give the same error */
    private val DOWNLOAD_INVALID_INPUT =
        DownloadStatus(retrySame = false, tryNext = true, success = false)

    /** no need to try any other mirror as we have downloaded the file */
    private val DOWNLOAD_SUCCESS =
        DownloadStatus(retrySame = false, tryNext = false, success = true)

    /** the user pressed stop, so no need to download anything else */
    private val DOWNLOAD_STOPPED =
        DownloadStatus(retrySame = false, tryNext = false, success = true)

    /** the process failed due to some reason, so we retry and also try the next mirror */
    private val DOWNLOAD_FAILED = DownloadStatus(retrySame = true, tryNext = true, success = false)

    /** The download only downloaded partial */
    private val DOWNLOAD_PARTIAL_SUCCESS =
        DownloadStatus(retrySame = true, tryNext = false, success = true)

    /** 50MB minimum size */
    const val DOWNLOAD_PARTIAL_MIN_SIZE = 1_048_576L * 50L

    /**
     * Consecutive failed playlist refreshes before an event recording gives
     * up. At one target duration per attempt this is about a minute of outage;
     * a shorter blip must not kill a recording.
     */
    private const val MAX_HLS_REFRESH_FAILURES = 10

    /** bad config, skip all mirrors as every call to download will have the same bad config */
    private val DOWNLOAD_BAD_CONFIG =
        DownloadStatus(retrySame = false, tryNext = false, success = false)

    const val KEY_RESUME_PACKAGES = "download_resume_2"
    const val KEY_DOWNLOAD_INFO = "download_info"

    /** A key to save all the downloads which have not yet started and those currently running, using [DownloadQueueWrapper]
     * [KEY_RESUME_PACKAGES] can store keys which should not be automatically queued, unlike this key.
     */
    const val KEY_RESUME_IN_QUEUE = "download_resume_queue_key"

    /** Persisted pause cause per download id, so a service/process recreation keeps
     * a user pause a user pause instead of treating it as a network pause. */
    const val KEY_PAUSE_CAUSES = "download_pause_causes"

    enum class DownloadPauseCause {
        User,
        Auto,
    }

    val downloadStatus: MutableMap<Int, DownloadType> = java.util.concurrent.ConcurrentHashMap<Int, DownloadType>()
    val downloadStatusEvent = Event<Pair<Int, DownloadType>>()
    val downloadDeleteEvent = Event<Int>()
    val downloadEvent = Event<Pair<Int, DownloadActionType>>()
    val downloadProgressEvent = Event<Triple<Int, Long, Long>>()

    fun cancelAllDownloadNotifications(context: Context) = DownloadNotificationHelper.cancelAll(context)


    @Throws(IOException::class)
    fun setupStream(
        context: Context,
        name: String,
        folder: String?,
        extension: String,
        tryResume: Boolean,
    ): StreamData {
        return setupStream(
            context.getBasePath().first ?: getDefaultDir(context)
            ?: throw IOException("Bad config"),
            name,
            folder,
            extension,
            tryResume
        )
    }

    /**
     * Sets up the appropriate file and creates a data stream from the file.
     * Used for initializing downloads and backups.
     * */
    @Throws(IOException::class)
    fun setupStream(
        baseFile: SafeFile,
        name: String,
        folder: String?,
        extension: String,
        tryResume: Boolean,
    ): StreamData {
        val displayName = getDisplayName(name, extension)

        val subDir = baseFile.gotoDirectory(folder, createMissingDirectories = true)
            ?: throw IOException("Cant create directory")
        val foundFile = subDir.findFile(displayName)

        val (file, fileLength) = if (foundFile == null || foundFile.exists() != true) {
            subDir.createFileOrThrow(displayName) to 0L
        } else {
            if (tryResume) {
                foundFile to foundFile.lengthOrThrow()
            } else {
                foundFile.deleteOrThrow()
                subDir.createFileOrThrow(displayName) to 0L
            }
        }

        return StreamData(fileLength, file)
    }

    /** A contiguous written position: the fragment count and its byte offset in one value. */
    private data class HlsWriteMark(val segment: Int, val bytes: Long)

    /** This class handles the notifications, as well as the relevant key */
    data class DownloadMetaData(
        private val id: Int?,
        private val linkHash : Int,
        var bytesDownloaded: Long = 0,
        var bytesWritten: Long = 0,

        var totalBytes: Long? = null,

        // notification metadata
        private var lastUpdatedMs: Long = 0,
        private var lastDownloadedBytes: Long = 0,
        private val createNotificationCallback: (CreateNotificationMetadata) -> Unit,

        @Volatile
        private var internalType: DownloadType = DownloadType.IsPending,
        val isHLS : Boolean,
        /** Decided by the playlist parser; names the file and gates the header write. */
        var hlsFormat: M3u8Helper2.HlsSegmentFormat = M3u8Helper2.HlsSegmentFormat.MPEG_TS,
        // how many segments that we have downloaded
        var hlsProgress: Int = 0,
        // how many segments that exist
        var hlsTotal: Int? = null,
        // A hash per segment URL. updateFileInfo persists the hash of the next
        // segment so a refreshed playlist invalidates a stale resume. Grows
        // while an event feed is recorded, so it is swapped atomically.
        @Volatile
        var hlsSegmentKeys: List<String> = emptyList(),
        // Identity of the resource a direct (single-stream) download came from;
        // persisted so a resume cannot append bytes from a different file.
        var directResumeRecord: DirectResumeRecord? = null,
        // this is used for copy with metadata on how much we have downloaded for setKey
        private var downloadFileInfoTemplate: DownloadedFileInfo? = null
    ) : Closeable {
        // Read as a pair: a segment index and a byte offset taken at different
        // moments would place a resume after a fragment that was never fully
        // written, and appending there duplicates bytes on disk.
        @Volatile
        private var hlsWriteMark = HlsWriteMark(segment = 0, bytes = 0)

        // this is how many segments that has been written to the file
        // will always be <= hlsProgress as we may keep some in a buffer
        val hlsWrittenProgress: Int get() = hlsWriteMark.segment
        // how many contiguous bytes have been written, the init segment
        // included; this is the offset a resume must start at
        val hlsWrittenBytes: Long get() = hlsWriteMark.bytes
        fun setResumeLength(length: Long) {
            bytesDownloaded = length
            bytesWritten = length
            lastDownloadedBytes = length
        }

        /** Returns the appropriate failed status based on download progress */
        fun failedStatus() = if (this.bytesWritten > DOWNLOAD_PARTIAL_MIN_SIZE)
            DOWNLOAD_PARTIAL_SUCCESS
        else
            DOWNLOAD_FAILED

        val approxTotalBytes: Long
            get() = totalBytes ?: hlsTotal?.takeIf { hlsProgress > 0 }?.let { total ->
                (bytesDownloaded * (total.toFloat() / hlsProgress)).toLong()
            } ?: bytesDownloaded

        private var stopListener: (() -> Unit)? = null

        // All state transitions go through this lock. Stop/Pause arrive from
        // another thread while download workers write their own progress
        // states; checking and writing under one lock keeps a late Pending,
        // Downloading or Done write from erasing a stop or pause.
        private val stateLock = Any()

        // Wakes suspended waiters on every applied transition instead of polling.
        private val stateEvents = MutableStateFlow(internalType)

        suspend fun awaitStateChange(): DownloadType =
            stateEvents.first { it != DownloadType.IsPaused }

        /** on cancel button pressed or failed invoke this once and only once */
        fun setOnStop(callback: (() -> Unit)) {
            val invokeNow = synchronized(stateLock) {
                if (internalType == DownloadType.IsStopped ||
                    internalType == DownloadType.IsFailed
                ) {
                    true
                } else {
                    stopListener = callback
                    false
                }
            }
            if (invokeNow) callback()
        }

        fun removeStopListener() {
            synchronized(stateLock) {
                stopListener = null
            }
        }

        private fun transition(
            allow: (DownloadType) -> Boolean,
            target: DownloadType,
        ): Boolean {
            var listener: (() -> Unit)? = null
            val applied = synchronized(stateLock) {
                if (allow(internalType)) {
                    internalType = target
                    stateEvents.value = target
                    if (target == DownloadType.IsStopped || target == DownloadType.IsFailed) {
                        listener = stopListener
                        stopListener = null
                    }
                    true
                } else {
                    false
                }
            }
            if (applied) {
                listener?.invoke()
                notify()
            }
            return applied
        }

        /** Pending setup must not overwrite a stop or pause that already landed. */
        fun markPending(): Boolean =
            transition({ it == DownloadType.IsPending }, DownloadType.IsPending)

        /** Claims the running state from setup; held paused state is preserved. */
        fun beginDownloading(): Boolean = transition(
            { it == DownloadType.IsPending || it == DownloadType.IsDownloading },
            DownloadType.IsDownloading,
        )

        /** Resume action from the notification/UI; deliberately refuses terminal states. */
        fun resume(): Boolean = transition(
            {
                it == DownloadType.IsPaused ||
                    it == DownloadType.IsPending ||
                    it == DownloadType.IsDownloading
            },
            DownloadType.IsDownloading,
        )

        fun markPaused(): Boolean = transition(
            {
                it == DownloadType.IsPending ||
                    it == DownloadType.IsDownloading ||
                    it == DownloadType.IsPaused
            },
            DownloadType.IsPaused,
        )

        fun markStopped(): Boolean = transition(
            { it != DownloadType.IsDone && it != DownloadType.IsStopped },
            DownloadType.IsStopped,
        )

        fun markFailed(): Boolean = transition(
            {
                it != DownloadType.IsStopped &&
                    it != DownloadType.IsDone &&
                    it != DownloadType.IsFailed
            },
            DownloadType.IsFailed,
        )

        /** Completion only from pending/running; stopped, failed or paused never becomes done. */
        fun markDone(): Boolean = transition(
            { it == DownloadType.IsPending || it == DownloadType.IsDownloading },
            DownloadType.IsDone,
        )

        private val downloadEventListener = { event: Pair<Int, DownloadActionType> ->
            if (event.first == id) {
                when (event.second) {
                    DownloadActionType.Pause -> {
                        markPaused()
                    }

                    DownloadActionType.Stop -> {
                        markStopped()
                    }

                    DownloadActionType.Resume -> {
                        resume()
                    }
                }
            }
        }

        private fun updateFileInfo() {
            if (id == null) return
            // One read of the pair, so the persisted record describes a real
            // position on disk even when a write lands mid-update.
            val mark = hlsWriteMark
            downloadFileInfoTemplate?.let { template ->
                /** This looks strange, but fixes an issue where we do an instant retry, and it fails immediately,
                 * eg. by turning off wifi */
                val totalBytesValue = if (approxTotalBytes <= bytesDownloaded) {
                    val prevInfo = getKey<DownloadedFileInfo>(
                        KEY_DOWNLOAD_INFO,
                        id.toString()
                    )

                    /** If this link is the same as the last cached video link metadata */
                    if (prevInfo != null && prevInfo.linkHash == linkHash) {
                        /** Try to use totalBytes if it exists, otherwise the max of the prev data,
                         * and download size to ensure total >= downloaded */
                        totalBytes ?: maxOf(prevInfo.totalBytes, bytesDownloaded)
                    } else {
                        approxTotalBytes
                    }
                } else {
                    approxTotalBytes
                }

                setKey(
                    KEY_DOWNLOAD_INFO,
                    id.toString(),
                    template.copy(
                        linkHash = linkHash,
                        totalBytes = totalBytesValue,
                        // The segment index alone is not a resume point: the
                        // format and the byte offset are what tell the next run
                        // where the data on disk actually ends. v3 also carries
                        // the hash of the next segment's identity, so a
                        // refreshed playlist (or a shifted byte-range window)
                        // cannot append a different fragment at the saved index.
                        // The v2 form stays readable for partials written
                        // before the key was added. Direct downloads carry
                        // their resource identity instead, see d1: below.
                        extraInfo = if (isHLS) {
                            // The list holds keys, already hashed at parse time;
                            // hashing again here would never match the validator.
                            val nextKey = hlsSegmentKeys.getOrNull(mark.segment)
                            "v3:${hlsFormat.extension}:${mark.segment}:${mark.bytes}:${nextKey ?: "-"}"
                        } else directResumeRecord
                            ?.takeIf { it.totalLength != null || it.validator != null }
                            ?.let { "d1:${it.totalLength ?: "-"}:${it.validator ?: "-"}" }
                    )
                )
            }
        }

        fun setDownloadFileInfoTemplate(template: DownloadedFileInfo) {
            downloadFileInfoTemplate = template
            updateFileInfo()
        }

        init {
            if (id != null) {
                downloadEvent += downloadEventListener
            }
        }

        override fun close() {
            // as we may need to resume hls downloads, we save the current written index
            if ((isHLS || totalBytes == null) && internalType != DownloadType.IsStopped) {
                updateFileInfo()
            }
            if (id != null) {
                downloadEvent -= downloadEventListener
                downloadStatus -= id
            }
            removeStopListener()
        }

        var type
            get() = internalType
            set(value) {
                when (value) {
                    DownloadType.IsPending -> markPending()
                    DownloadType.IsDownloading -> resume()
                    DownloadType.IsPaused -> markPaused()
                    DownloadType.IsDone -> markDone()
                    DownloadType.IsFailed -> markFailed()
                    DownloadType.IsStopped -> markStopped()
                }
            }

        fun onDelete() {
            bytesDownloaded = 0
            hlsWriteMark = HlsWriteMark(segment = 0, bytes = 0)
            hlsProgress = 0
            if (id != null)
                downloadDeleteEvent(id)

            notify()
        }

        companion object {
            const val UPDATE_RATE_MS: Long = 1000L
        }

        @Synchronized
        @JvmName("DownloadMetaDataNotify")
        private fun notify() {
            // max 10 sec between notifications, min 0.1s, this is to stop div by zero
            val dt = (System.currentTimeMillis() - lastUpdatedMs).coerceIn(100, 10000)

            val bytesPerSecond =
                ((bytesDownloaded - lastDownloadedBytes) * 1000L) / dt

            lastDownloadedBytes = bytesDownloaded
            lastUpdatedMs = System.currentTimeMillis()
            try {
                val bytes = approxTotalBytes

                // notification creation
                if (isHLS) {
                    createNotificationCallback(
                        CreateNotificationMetadata(
                            internalType,
                            bytesDownloaded,
                            bytes,
                            hlsTotal = hlsTotal?.toLong(),
                            hlsProgress = hlsProgress.toLong(),
                            bytesPerSecond = bytesPerSecond
                        )
                    )
                } else {
                    createNotificationCallback(
                        CreateNotificationMetadata(
                            internalType,
                            bytesDownloaded,
                            bytes,
                            bytesPerSecond = bytesPerSecond
                        )
                    )
                }

                // as hls has an approx file size we want to update this metadata
                if (isHLS) {
                    updateFileInfo()
                }

                // stopListener is invoked by transition() outside stateLock.

                // push all events, this *should* not crash, TODO MUTEX?
                if (id != null) {
                    downloadStatus[id] = type
                    downloadProgressEvent(Triple(id, bytesDownloaded, bytes))
                    downloadStatusEvent(id to type)
                }
            } catch (t: Throwable) {
                logError(t)
                if (BuildConfig.DEBUG) {
                    throw t
                }
            }
        }

        private fun checkNotification() {
            if (lastUpdatedMs + UPDATE_RATE_MS > System.currentTimeMillis()) return
            notify()
        }


        /** adds the length and pushes a notification if necessary */
        fun addBytes(length: Long) {
            bytesDownloaded += length
            // we don't want to update the notification after it is paused,
            // download progress may not stop directly when we "pause" it
            if (type == DownloadType.IsDownloading) checkNotification()
        }

        /** called whenever bytes are written to the disk */
        fun addBytesWritten(length: Long) {
            bytesWritten += length
        }

        /** adds the length + hsl progress and pushes a notification if necessary */
        fun addSegment(length: Long) {
            hlsProgress += 1
            addBytes(length)
        }

        /**
         * Advances the resume mark after a contiguous region of `length` bytes
         * ending with fragment `segmentIndex` landed on disk. The fragment
         * count and the byte offset move in the same volatile write, so a
         * persisted record can never point past the bytes actually written.
         */
        fun markHlsWrite(length: Long, segmentIndex: Int) {
            hlsWriteMark = HlsWriteMark(
                segment = segmentIndex + 1,
                bytes = hlsWriteMark.bytes + length,
            )
            // Persist on every segment: the resume validator requires the saved
            // byte length to equal the file length exactly, so a lagging record
            // would make the next run distrust the file and restart from zero.
            updateFileInfo()
        }

        /**
         * Places the mark at a resumed file's real end: `segment` fragments and
         * `bytes` bytes are already there. Callers pass what they verified
         * against the file length, not what a saved record claimed.
         */
        fun resetHlsMark(segment: Int, bytes: Long) {
            hlsWriteMark = HlsWriteMark(segment = segment, bytes = bytes)
        }
    }


    data class LazyStreamDownloadData(
        private val url: String,
        private val headers: Map<String, String>,
        private val referer: String,
        /** This specifies where chunk i starts and ends,
         * bytes=${chuckStartByte[ i ]}-${chuckStartByte[ i+1 ] -1}
         * where out of bounds => bytes=${chuckStartByte[ i ]}- */
        private val chuckStartByte: LongArray,
        val totalLength: Long?,
        val downloadLength: Long?,
        val chuckSize: Long,
        val bufferSize: Int,
        val isResumed: Boolean,
        /** Hash of the resource's ETag or Last-Modified, when the server sent one. */
        val contentValidator: String? = null,
    ) {
        val size get() = chuckStartByte.size

        /** returns what byte it has downloaded,
         * so start at 10 and download 4 bytes = return 14
         *
         * the range is [startByte, endByte) to be able to do [a, b) [b, c) ect
         *
         * [a, null) will return inclusive to eof = [a, eof]
         *
         * throws an error if initial get request fails, can be specified as return startByte
         * */
        @Throws
        private suspend fun resolve(
            startByte: Long,
            endByte: Long?,
            buffer: ByteArray,
            progress: LongArray,
            callback: (suspend CoroutineScope.(LazyStreamDownloadResponse) -> Unit)
        ): Long = withContext(Dispatchers.IO) {
            var currentByte: Long = startByte
            progress[0] = currentByte
            val stopAt = DownloadRangePolicy.stopAt(endByte)
            if (!DownloadRangePolicy.shouldDispatch(currentByte, endByte)) return@withContext currentByte

            val request = app.get(
                url,
                headers = headers + mapOf(
                    // range header is inclusive so [startByte, endByte-1] = [startByte, endByte)
                    // if nothing at end the server will continue until eof
                    "Range" to DownloadRangePolicy.rangeHeader(startByte, endByte)
                ),
                referer = referer,
            )
            val requestBody = request.body
            if (!request.isSuccessful) {
                val code = request.code
                requestBody.closeQuietly()
                throw IOException("HTTP $code while downloading range $startByte-$endByte")
            }
            if (startByte > 0L && request.code != 206) {
                val code = request.code
                requestBody.closeQuietly()
                throw IOException("Expected HTTP 206 for Range request starting at $startByte, got HTTP $code")
            }
            val requestStream = requestBody.byteStream()

            var read: Int

            try {
                while (true) {
                    read = requestStream.read(buffer, 0, bufferSize)
                    if (read == -1) break
                    if (read == 0) continue
                    val start = currentByte
                    currentByte += read.toLong()

                    // this stops overflow
                    if (currentByte >= stopAt) {
                        callback(LazyStreamDownloadResponse(buffer, start, stopAt))
                        progress[0] = stopAt
                        break
                    } else {
                        callback(LazyStreamDownloadResponse(buffer, start, currentByte))
                        progress[0] = currentByte
                    }
                }
            } finally {
                requestStream.closeQuietly()
                requestBody.closeQuietly()
            }

            return@withContext progress[0]
        }

        /** retries the resolve n times and returns true if successful */
        suspend fun resolveSafe(
            index: Int,
            retries: Int = 3,
            buffer: ByteArray,
            callback: (suspend CoroutineScope.(LazyStreamDownloadResponse) -> Unit)
        ): Boolean {
            var start = chuckStartByte.getOrNull(index) ?: return false
            val end = chuckStartByte.getOrNull(index + 1)
            val progress = longArrayOf(start)

            for (i in 0 until retries) {
                try {
                    start = resolve(progress[0], end, buffer, progress, callback)
                    // no end defined, verify EOF matched expected totalLength when known
                    if (end == null) {
                        if (totalLength == null || start >= totalLength) {
                            return true
                        }
                        continue
                    }
                    // we have downloaded more or exactly what we needed
                    if (start >= end) return true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IllegalStateException) {
                    return false
                } catch (t: Throwable) {
                    start = progress[0]
                    logError(t)
                    continue
                }
            }
            return false
        }
    }

    @Throws
    suspend fun streamLazy(
        url: String,
        headers: Map<String, String>,
        referer: String,
        startByte: Long,
        /** how many bytes every connection should be, by default it is 10 MiB */
        chuckSize: Long = (1 shl 20) * 10,
        /** maximum bytes in the buffer that responds (64KB default optimizes throughput on high-speed streams) */
        bufferSize: Int = 64 * 1024,
        /** how many bytes bytes it should require to use the parallel downloader instead,
         * if we download a very small file we don't want it parallel */
        maximumSmallSize: Long = chuckSize * 2,
        /** Identity of the partial on disk, when one is being resumed. */
        resumeRecord: DirectResumeRecord? = null,
    ): LazyStreamDownloadData {
        // we don't want to make a separate connection for every 1kb
        require(chuckSize > 1000)

        val headRequest = app.head(url = url, headers = headers, referer = referer)
        var contentLength: Long? = null
        var contentValidator: String? = null
        val hasRangeSupport: Boolean
        try {
            contentLength = headRequest.size
            if (contentLength != null && contentLength <= 0) contentLength = null
            contentValidator = directContentValidator(
                headRequest.headers["ETag"],
                headRequest.headers["Last-Modified"],
            )

            hasRangeSupport = when (headRequest.headers["Accept-Ranges"]?.lowercase()?.trim()) {
                // server has stated it has no support
                "none" -> false
                // server has stated it has support
                "bytes" -> true
                // if null or undefined (as bytes is the only range unit formally defined)
                // If the get request returns partial content we support range
                else -> {
                    headRequest.headers["Accept-Ranges"]?.let { range ->
                        Log.v(TAG, "Unknown Accept-Ranges tag: $range")
                    }
                    // as we don't poll the body this should be fine
                    val getRequest = app.get(
                        url,
                        headers = headers + mapOf(
                            // we don't want to request more than the actual file
                            // but also more than 0 bytes
                            "Range" to "bytes=0-${
                                contentLength?.let { max ->
                                    minOf(maxOf(max - 1L, 3L), 1023L)
                                } ?: 1023L
                            }"
                        ),
                        referer = referer,
                    )
                    try {
                        // if head request did not work then we can just look for the size here too
                        // https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Content-Range
                        if (contentLength == null) {
                            contentLength =
                                getRequest.headers["Content-Range"]?.trim()?.lowercase()?.let { range ->
                                    // we only support "bytes" unit
                                    if (range.startsWith("bytes")) {
                                        // may be '*' if unknown
                                        range.substringAfter("/").toLongOrNull()
                                    } else {
                                        Log.v(TAG, "Unknown Content-Range unit: $range")
                                        null
                                    }
                                }
                        }

                        getRequest.code == 206
                    } finally {
                        getRequest.body.closeQuietly()
                    }
                }
            }
        } finally {
            headRequest.body.closeQuietly()
        }

        Log.d(
            TAG,
            "Starting stream with url=$url, startByte=$startByte, contentLength=$contentLength, hasRangeSupport=$hasRangeSupport"
        )

        val identityMatches = isDirectResumeValid(resumeRecord, contentLength, contentValidator)
        val effectiveStartByte: Long
        val effectiveResumed: Boolean
        if (!identityMatches || (contentLength != null && startByte > contentLength)) {
            // The bytes on disk are not provably from this resource (or the file
            // is longer than the server's copy), so appending would splice two
            // files. downloadThing deletes and restarts when this is false.
            effectiveStartByte = 0L
            effectiveResumed = false
        } else {
            effectiveStartByte = startByte
            effectiveResumed = startByte > 0 && hasRangeSupport
        }

        var downloadLength: Long? = null

        val ranges = if (!hasRangeSupport) {
            // is the equivalent of [0..EOF] as we cant resume, nor can parallelize it
            downloadLength = contentLength
            LongArray(1)
        } else if (contentLength == null || contentLength < maximumSmallSize) {
            if (contentLength != null) {
                downloadLength = (contentLength - effectiveStartByte).coerceAtLeast(0L)
            }
            // is the equivalent of [startByte..EOF] as we don't know the size we can only do one
            // connection
            if (contentLength != null && effectiveStartByte >= contentLength) {
                LongArray(0)
            } else {
                LongArray(1) { effectiveStartByte }
            }
        } else {
            downloadLength = (contentLength - effectiveStartByte).coerceAtLeast(0L)
            val chunkCount = if (downloadLength == 0L) 0 else ((downloadLength + chuckSize - 1) / chuckSize).toInt()
            // div with ceiling as
            // this makes the last part "unknown ending" and it will break at EOF
            // so eg startByte = 0, downloadLength = 13, chuckSize = 10
            // = LongArray(2) { 0, 10 } = [0,10) + [10..EOF]
            LongArray(chunkCount) { idx ->
                effectiveStartByte + idx * chuckSize
            }
        }

        return LazyStreamDownloadData(
            url = url,
            headers = headers,
            referer = referer,
            chuckStartByte = ranges,
            downloadLength = downloadLength,
            totalLength = contentLength,
            chuckSize = chuckSize,
            bufferSize = bufferSize,
            // we have only resumed if we had a downloaded file and we can resume
            isResumed = effectiveResumed,
            contentValidator = contentValidator,
        )
    }

    /**
     * Serializes the pending -> downloading transition with Stop/Pause. While
     * the user holds the download paused this waits; a stop or failure ends the
     * wait with that state so the caller can clean up its files.
     */
    private suspend fun awaitDownloadStart(metadata: DownloadMetaData): DownloadType {
        while (true) {
            if (metadata.beginDownloading()) return DownloadType.IsDownloading
            val current = metadata.type
            if (current == DownloadType.IsPaused) {
                metadata.awaitStateChange()
            } else {
                return current
            }
        }
    }

    /**
     * Serializes the final transition to IsDone with Stop/Pause. Returns null
     * when the download became done, otherwise the state that won.
     */
    private suspend fun awaitDownloadCompletion(metadata: DownloadMetaData): DownloadType? {
        while (true) {
            if (metadata.markDone()) return null
            when (val current = metadata.type) {
                DownloadType.IsPaused -> metadata.awaitStateChange()
                DownloadType.IsStopped, DownloadType.IsFailed -> return current
                DownloadType.IsDone -> return null
                else -> delay(10)
            }
        }
    }

    /** download a file that consist of a single stream of data*/
    suspend fun downloadThing(
        context: Context,
        link: IDownloadableMinimum,
        name: String,
        folder: String,
        extension: String,
        tryResume: Boolean,
        parentId: Int?,
        createNotificationCallback: (CreateNotificationMetadata) -> Unit,
        parallelConnections: Int = 3,
        /** how many bytes a valid file must be in bytes,
         * this should be different for subtitles and video */
        minimumSize: Long = 100,
        /** Identity of the partial on disk, when one is being resumed. */
        resumeRecord: DirectResumeRecord? = null,
    ): DownloadStatus = withContext(Dispatchers.IO) {
        if (parallelConnections < 1) {
            return@withContext DOWNLOAD_INVALID_INPUT
        }

        var fileStream: OutputStream? = null
        val metadata = DownloadMetaData(
            totalBytes = 0,
            bytesDownloaded = 0,
            createNotificationCallback = createNotificationCallback,
            id = parentId,
            linkHash = link.url.hashCode(),
            isHLS = false
        )
        try {
            // get the file path
            val (baseFile, basePath) = context.getBasePath()
            val displayName = getDisplayName(name, extension)
            if (baseFile == null) {
                main { showToast(R.string.storage_error, Toast.LENGTH_LONG) }
                return@withContext DOWNLOAD_BAD_CONFIG
            }
            if (DownloadFileManagement.getAvailableStorageBytes(context) < DOWNLOAD_PARTIAL_MIN_SIZE) {
                main { showToast(R.string.storage_error, Toast.LENGTH_LONG) }
                return@withContext DOWNLOAD_BAD_CONFIG
            }

            // set up the download file
            var stream = setupStream(baseFile, name, folder, extension, tryResume)

            fileStream = stream.open()

            metadata.setResumeLength(stream.startAt)
            metadata.markPending()

            val items = streamLazy(
                url = link.url.replace(" ", "%20"),
                referer = link.referer,
                startByte = stream.startAt,
                headers = link.headers.appendAndDontOverride(
                    mapOf(
                        "user-agent" to USER_AGENT,
                    )
                ),
                resumeRecord = resumeRecord,
            )

            // Persist the resource identity before any byte is trusted as a
            // resume point; a later run compares it against the server.
            metadata.directResumeRecord = DirectResumeRecord(
                totalLength = items.totalLength,
                validator = items.contentValidator,
            )

            // too short file, treat it as a invalid link
            if (items.totalLength != null && items.totalLength < minimumSize) {
                fileStream.closeQuietly()
                if (!stream.resume && stream.startAt == 0L) {
                    metadata.onDelete()
                    stream.delete()
                }
                return@withContext DOWNLOAD_INVALID_INPUT
            }

            // if we have an output stream that cant be resumed then we delete the entire file
            // and set up the stream again
            if (!items.isResumed && stream.startAt > 0) {
                fileStream.closeQuietly()
                stream.delete()
                metadata.setResumeLength(0)
                stream = setupStream(baseFile, name, folder, extension, false)
                fileStream = stream.open()
            }

            if (metadata.type == DownloadType.IsStopped) {
                fileStream.closeQuietly()
                metadata.onDelete()
                stream.delete()
                return@withContext DOWNLOAD_STOPPED
            }

            metadata.totalBytes = items.totalLength
            when (awaitDownloadStart(metadata)) {
                DownloadType.IsDownloading -> Unit
                DownloadType.IsStopped -> {
                    fileStream.closeQuietly()
                    metadata.onDelete()
                    stream.delete()
                    return@withContext DOWNLOAD_STOPPED
                }
                DownloadType.IsFailed -> return@withContext metadata.failedStatus()
                DownloadType.IsDone -> return@withContext DOWNLOAD_SUCCESS
                else -> Unit
            }
            metadata.setDownloadFileInfoTemplate(
                DownloadedFileInfo(
                    totalBytes = metadata.approxTotalBytes,
                    relativePath = folder,
                    displayName = displayName,
                    basePath = basePath
                )
            )

            val currentMutex = Mutex()
            val current = (0 until items.size).iterator()

            val fileMutex = Mutex()
            // start to data
            val pendingData: HashMap<Long, LazyStreamDownloadResponse> =
                hashMapOf()

            val fileChecker = launch(Dispatchers.IO) {
                while (isActive) {
                    if (stream.exists) {
                        delay(5000)
                        continue
                    }
                    fileMutex.withLock {
                        metadata.markStopped()
                    }
                    break
                }
            }

            val jobs = (0 until parallelConnections).map {
                launch(Dispatchers.IO) {

                    // @downloadexplanation
                    // this may seem a bit complex but it more or less acts as a queue system
                    // imagine we do the downloading [0,3] and it response in the order 0,2,3,1
                    // file: [_,_,_,_] queue: [_,_,_,_] Initial condition
                    // file: [X,_,_,_] queue: [_,_,_,_] + added 0 directly to file
                    // file: [X,_,_,_] queue: [_,_,X,_] + added 2 to queue
                    // file: [X,_,_,_] queue: [_,_,X,X] + added 3 to queue
                    // file: [X,X,_,_] queue: [_,_,X,X] + added 1 directly to file
                    // file: [X,X,X,X] queue: [_,_,_,_] write the queue and remove from it

                    // note that this is a bit more complex compared to hsl as ever segment
                    // will return several bytearrays, and is therefore chained by the byte
                    // so every request has a front and back byte instead of an index
                    // this *requires* that no gap exist due because of resolve
                    val callback: (suspend CoroutineScope.(LazyStreamDownloadResponse) -> Unit) =
                        callback@{ response ->
                            if (!isActive) return@callback
                            // wait until not paused outside the lock to prevent deadlock
                            while (metadata.type == DownloadType.IsPaused) {
                                if (!isActive) return@callback
                                delay(100)
                            }
                            fileMutex.withLock {
                                // if stopped then throw
                                if (metadata.type == DownloadType.IsStopped || metadata.type == DownloadType.IsFailed || !isActive) {
                                    this.cancel()
                                    return@callback
                                }

                                if (response.endByte <= metadata.bytesWritten) {
                                    return@withLock
                                }

                                if (response.startByte == metadata.bytesWritten) {
                                    val responseSize = response.size
                                    metadata.addBytes(responseSize)
                                    // if we are first in the queue then write it directly
                                    fileStream.write(
                                        response.bytes,
                                        0,
                                        responseSize.toInt()
                                    )
                                    metadata.addBytesWritten(responseSize)
                                } else if (response.startByte < metadata.bytesWritten) {
                                    val offset = (metadata.bytesWritten - response.startByte).toInt()
                                    val tailSize = (response.endByte - metadata.bytesWritten).toInt()
                                    if (tailSize > 0) {
                                        metadata.addBytes(tailSize.toLong())
                                        fileStream.write(response.bytes, offset, tailSize)
                                        metadata.addBytesWritten(tailSize.toLong())
                                    }
                                } else {
                                    metadata.addBytes(response.size)
                                    // otherwise append to queue, we need to clone the bytes as they will be overridden otherwise
                                    pendingData[response.startByte] =
                                        response.copy(bytes = response.bytes.clone())
                                }

                                while (true) {
                                    // remove the current queue start, so no possibility of
                                    // while(true) { continue } in case size = 0, and removed extra
                                    // garbage
                                    val pending = pendingData.remove(metadata.bytesWritten) ?: break

                                    val size = pending.size

                                    fileStream.write(
                                        pending.bytes,
                                        0,
                                        size.toInt()
                                    )
                                    metadata.addBytesWritten(size)
                                }
                            }
                        }

                    // Reuse a download buffer to decrease unnecessary alloc
                    val buffer = ByteArray(items.bufferSize)

                    // This will take up the first available job and resolve
                    while (true) {
                        if (!isActive) return@launch

                        var isTooFarAhead = false
                        fileMutex.withLock {
                            if (metadata.type == DownloadType.IsStopped
                                || metadata.type == DownloadType.IsFailed
                            ) return@launch

                            // Limit RAM usage by throttling if too much data is downloaded but not yet written to disk
                            // 50MB limit
                            if (metadata.bytesDownloaded - metadata.bytesWritten > 50_000_000) {
                                isTooFarAhead = true
                            }
                        }

                        if (isTooFarAhead) {
                            delay(500)
                            continue
                        }

                        // mutex just in case, we never want this to fail due to multithreading
                        val index = currentMutex.withLock {
                            if (!current.hasNext()) return@launch
                            current.nextInt()
                        }

                        // in case something has gone wrong set to failed if the fail is not caused by
                        // user cancellation
                        if (!items.resolveSafe(index, buffer = buffer, callback = callback)) {
                            fileMutex.withLock {
                                metadata.markFailed()
                            }
                            return@launch
                        }
                    }
                }
            }

            // fast stop as the jobs may be in a slow request
            metadata.setOnStop {
                jobs.cancel()
            }

            jobs.join()
            fileChecker.cancelAndJoin()

            // jobs are finished so we don't want to stop them anymore
            metadata.removeStopListener()
            if (!stream.exists) metadata.markStopped()

            if (metadata.type == DownloadType.IsFailed) {
                return@withContext metadata.failedStatus()
            }

            if (metadata.type == DownloadType.IsStopped) {
                fileStream.closeQuietly()
                metadata.onDelete()
                stream.delete()
                return@withContext DOWNLOAD_STOPPED
            }

            if (pendingData.isNotEmpty()) {
                Log.e(TAG, "Download finished with ${pendingData.size} unwritten buffered chunks")
                metadata.markFailed()
                return@withContext metadata.failedStatus()
            }

            // in case the head request lies about content-size,
            // then we don't want shit output
            if (metadata.bytesWritten < minimumSize) {
                // we need to close before delete
                fileStream.closeQuietly()
                metadata.onDelete()
                stream.delete()
                return@withContext DOWNLOAD_INVALID_INPUT
            }

            when (awaitDownloadCompletion(metadata)) {
                null -> Unit
                DownloadType.IsStopped -> {
                    fileStream.closeQuietly()
                    metadata.onDelete()
                    stream.delete()
                    return@withContext DOWNLOAD_STOPPED
                }
                else -> return@withContext metadata.failedStatus()
            }
            return@withContext DOWNLOAD_SUCCESS
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            // some sort of IO error, this usually happens when storage access is revoked
            // we just rethrow it
            main { showToast(R.string.error_file_io_toast) }
            logError(e)
            throw e
        } catch (t: Throwable) {
            // some sort of network error, will error
            logError(t)
            main { showToast(R.string.error_file_unknown_toast) }
            // note that when failing we don't want to delete the file,
            // only user interaction has that power
            metadata.markFailed()
            return@withContext metadata.failedStatus()
        } finally {
            fileStream?.closeQuietly()
            //requestStream?.closeQuietly()
            metadata.close()
        }
    }

    private suspend fun downloadHLS(
        context: Context,
        link: ExtractorLink,
        name: String,
        folder: String,
        parentId: Int?,
        record: HlsResumeRecord?,
        createNotificationCallback: (CreateNotificationMetadata) -> Unit,
        parallelConnections: Int = 3
    ): DownloadStatus = withContext(Dispatchers.IO) {
        if (parallelConnections < 1) return@withContext DOWNLOAD_INVALID_INPUT

        val metadata = DownloadMetaData(
            createNotificationCallback = createNotificationCallback,
            id = parentId,
            linkHash = link.url.hashCode(),
            isHLS = true
        )
        var fileStream: OutputStream? = null
        try {
            // the start segment index; reset below if the record does not
            // describe the playlist that was just fetched
            var startAt = record?.segment ?: 0

            // set up the file data
            val (baseFile, basePath) = context.getBasePath()
            if (baseFile == null) {
                main { showToast(R.string.storage_error, Toast.LENGTH_LONG) }
                return@withContext DOWNLOAD_BAD_CONFIG
            }
            if (DownloadFileManagement.getAvailableStorageBytes(context) < DOWNLOAD_PARTIAL_MIN_SIZE) {
                main { showToast(R.string.storage_error, Toast.LENGTH_LONG) }
                return@withContext DOWNLOAD_BAD_CONFIG
            }

            // The playlist is parsed before the file is created, because the
            // container the segments form decides the extension. An fMP4
            // playlist only becomes an mp4 once its init segment is written in
            // front of it, and a TS concatenation named .mp4 opens nowhere.
            val m3u8 = M3u8Helper.M3u8Stream(
                link.url, link.quality, link.headers.appendAndDontOverride(
                    mapOf(
                        "user-agent" to USER_AGENT,
                    ) + if (link.referer.isNotBlank()) mapOf("referer" to link.referer) else emptyMap()
                )
            )

            // The recorder accepts a live edge with no completed segment yet:
            // the feed loop waits for the first one instead of failing.
            val items = M3u8Helper2.hslLazyForRecording(
                m3u8,
                selectBest = true,
                requireAudio = true,
            )
            // A sliding window has no end; writing the current snapshot and
            // reporting success would silently truncate the stream.
            val feedKind = M3u8Helper2.feedKind(items)
            if (feedKind == M3u8Helper2.HlsFeedKind.LIVE) {
                throw IllegalStateException(
                    "HLS playlist is a live stream without #EXT-X-PLAYLIST-TYPE:EVENT " +
                        "or #EXT-X-ENDLIST; downloading its current window would " +
                        "silently truncate the stream"
                )
            }
            metadata.hlsFormat = items.segmentFormat()
            // The identity carries the byte range for sub-range segments; a URL
            // alone would make every window of one resource hash the same.
            val segmentKeys = items.allTsLinks.indices.map {
                hlsUrlKey(items.segmentIdentity(it))
            }
            metadata.hlsSegmentKeys = segmentKeys

            // A v2/v3 record only places a resume when it still describes this
            // playlist: the container must match, the segment must exist and,
            // for v3, the next segment's identity must match the one the writer
            // saw. Anything else restarts.
            val extension = items.segmentFormat().extension
            val resumeRecord = record
                ?.takeIf { it.extension == null || it.extension == extension }
                ?.takeIf { isHlsResumeRecordValid(it, segmentKeys) }
            if (resumeRecord == null) startAt = 0

            val displayName = getDisplayName(name, extension)
            // Existing partials from builds that named every HLS container
            // ".mp4" are intentionally not adopted: their v1 record has no byte
            // length, so appending would splice at an unknown offset. They are
            // left on disk rather than deleted, because the same path may hold
            // a completed download.
            val hasRecord = resumeRecord != null
            var stream = setupStream(baseFile, name, folder, extension, tryResume = hasRecord)

            // A record that claims a different length than the file holds is
            // not describing this file; appending would splice two byte
            // streams at a boundary that never existed.
            if (stream.resume && stream.startAt != resumeRecord?.bytes) {
                stream.delete()
                stream = setupStream(baseFile, name, folder, extension, false)
            }

            if (!stream.resume) startAt = 0
            val output = stream.open()
            fileStream = output

            // push the metadata
            metadata.setResumeLength(stream.startAt)
            metadata.resetHlsMark(segment = startAt, bytes = stream.startAt)
            metadata.hlsProgress = startAt
            metadata.markPending()
            metadata.setDownloadFileInfoTemplate(
                DownloadedFileInfo(
                    totalBytes = 0,
                    relativePath = folder,
                    displayName = displayName,
                    basePath = basePath
                )
            )

            if (metadata.type == DownloadType.IsStopped) {
                fileStream.closeQuietly()
                metadata.onDelete()
                stream.delete()
                return@withContext DOWNLOAD_STOPPED
            }

            metadata.hlsTotal = items.size

            // ftyp and moov live in the init segment; fragments without it
            // open in no player. A fresh fMP4 download without one is refused
            // rather than written as a file that cannot play. Gated on the
            // mark, not the segment index: a resume whose file holds only the
            // header has segment zero next but the header already in place.
            if (metadata.hlsWrittenBytes == 0L) {
                val header = items.resolveInitialization()
                if (header == null && items.segmentFormat() == M3u8Helper2.HlsSegmentFormat.FMP4) {
                    throw IllegalStateException("fMP4 playlist without #EXT-X-MAP")
                }
                if (header != null) {
                    output.write(header)
                    metadata.addBytesWritten(header.size.toLong())
                    metadata.markHlsWrite(length = header.size.toLong(), segmentIndex = -1)
                }
            }

            when (awaitDownloadStart(metadata)) {
                DownloadType.IsDownloading -> Unit
                DownloadType.IsStopped -> {
                    fileStream.closeQuietly()
                    metadata.onDelete()
                    stream.delete()
                    return@withContext DOWNLOAD_STOPPED
                }
                DownloadType.IsFailed -> return@withContext metadata.failedStatus()
                DownloadType.IsDone -> return@withContext DOWNLOAD_SUCCESS
                else -> Unit
            }

            val currentMutex = Mutex()
            // The snapshot can grow while the workers drain it. An EVENT feed
            // only appends, so an index taken against one snapshot still names
            // the same segment in every later one.
            val feed = HlsFeedState(
                snapshot = items,
                next = startAt,
                complete = feedKind == M3u8Helper2.HlsFeedKind.FINAL,
            )

            val fileMutex = Mutex()
            val pendingData: HashMap<Int, ByteArray> = hashMapOf()

            val fileChecker = launch(Dispatchers.IO) {
                while (isActive) {
                    if (stream.exists) {
                        delay(5000)
                        continue
                    }
                    fileMutex.withLock {
                        metadata.markStopped()
                    }
                    break
                }
            }

            // see @downloadexplanation for explanation of this download strategy,
            // this keeps all jobs working at all times,
            // does several connections in parallel instead of a regular for loop to improve
            // download speed
            val jobs = (0 until parallelConnections).map {
                launch(Dispatchers.IO) {
                    while (true) {
                        if (!isActive) return@launch

                        var isTooFarAhead = false
                        fileMutex.withLock {
                            if (metadata.type == DownloadType.IsStopped
                                || metadata.type == DownloadType.IsFailed
                            ) return@launch

                            // Limit RAM usage by throttling if too much data is downloaded but not yet written to disk
                            // 50MB limit
                            if (metadata.bytesDownloaded - metadata.bytesWritten > 50_000_000) {
                                isTooFarAhead = true
                            }
                        }

                        if (isTooFarAhead) {
                            delay(500)
                            continue
                        }

                        // mutex just in case, we never want this to fail due to multithreading
                        var index = -1
                        var work: M3u8Helper2.LazyHlsDownloadData? = null
                        var drained = false
                        currentMutex.withLock {
                            if (feed.next < feed.snapshot.size) {
                                index = feed.next
                                work = feed.snapshot
                                feed.next += 1
                            } else if (feed.complete) {
                                drained = true
                            }
                        }
                        if (drained) return@launch
                        if (index < 0) {
                            // The feed is still being written; stay alive until
                            // it ends or the user stops the download.
                            if (metadata.type == DownloadType.IsStopped ||
                                metadata.type == DownloadType.IsFailed
                            ) return@launch
                            delay(250)
                            continue
                        }
                        val snapshot = work ?: return@launch

                        // in case something has gone wrong set to failed if the fail is not caused by
                        // user cancellation
                        val bytes = snapshot.resolveLinkSafe(index) ?: run {
                            fileMutex.withLock {
                                metadata.markFailed()
                            }
                            return@launch
                        }

                        // user pause outside the lock to prevent deadlock
                        while (metadata.type == DownloadType.IsPaused) {
                            if (!isActive) return@launch
                            delay(100)
                        }
                        fileMutex.withLock {
                            try {
                                // if stopped then break to delete
                                if (metadata.type == DownloadType.IsStopped || metadata.type == DownloadType.IsFailed || !isActive) return@launch

                                val segmentLength = bytes.size.toLong()
                                // send notification, no matter the actual write order
                                metadata.addSegment(segmentLength)

                                // directly write the bytes if you are first
                                if (metadata.hlsWrittenProgress == index) {
                                    output.write(bytes)

                                    metadata.addBytesWritten(segmentLength)
                                    metadata.markHlsWrite(length = segmentLength, segmentIndex = index)
                                } else {
                                    // no need to clone as there will be no modification of this bytearray
                                    pendingData[index] = bytes
                                }

                                // write the cached bytes submitted by other threads
                                while (true) {
                                    val next = metadata.hlsWrittenProgress
                                    val cache = pendingData.remove(next) ?: break
                                    val cacheLength = cache.size.toLong()

                                    output.write(cache)

                                    metadata.addBytesWritten(cacheLength)
                                    metadata.markHlsWrite(length = cacheLength, segmentIndex = next)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (t: Throwable) {
                                // this is in case of write fail
                                logError(t)
                                metadata.markFailed()
                            }
                        }
                    }
                }
            }

            // An EVENT playlist only appends; poll it and let the queue grow.
            // A snapshot that rewrites or drops listed segments is refused:
            // appending it would splice two versions of the stream into one
            // file. Only an ENDLIST ends the recording.
            val refresher = if (feedKind == M3u8Helper2.HlsFeedKind.APPEND_ONLY) {
                launch(Dispatchers.IO) {
                    var consecutiveFailures = 0
                    while (isActive) {
                        val state = currentMutex.withLock {
                            if (feed.complete) null else feed.snapshot
                        }
                        if (state == null) break
                        delay(M3u8Helper2.pollDelayMillis(state))
                        val playlistUrl = state.mediaPlaylistUrl() ?: run {
                            // Without a URL the feed can never grow; failing is
                            // the only honest outcome, and it unblocks the jobs.
                            logError(
                                IllegalStateException(
                                    "HLS event playlist has no known media playlist URL"
                                )
                            )
                            metadata.markFailed()
                            break
                        }
                        val refreshed = try {
                            M3u8Helper2.hslLazyForRecording(
                                M3u8Helper.M3u8Stream(playlistUrl, headers = state.headers),
                                selectBest = true,
                                requireAudio = true,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            // A format refusal (SAMPLE-AES, key format, part-only
                            // edge) will never recover; only network-shaped
                            // failures deserve the retry budget.
                            val terminal = t is UnsupportedOperationException ||
                                t is IllegalStateException ||
                                t is IllegalArgumentException
                            consecutiveFailures += 1
                            Log.w(
                                TAG,
                                "HLS event refresh failed ($consecutiveFailures): ${t.message}"
                            )
                            if (terminal || consecutiveFailures >= MAX_HLS_REFRESH_FAILURES) {
                                logError(t)
                                metadata.markFailed()
                                break
                            }
                            continue
                        }
                        consecutiveFailures = 0
                        try {
                            currentMutex.withLock {
                                M3u8Helper2.verifyAppendOnly(state, refreshed)
                                if (!refreshed.hasEndlist() &&
                                    refreshed.playlistType() !=
                                    M3u8Helper2.HlsPlaylistType.EVENT
                                ) {
                                    throw IllegalStateException(
                                        "HLS event playlist dropped " +
                                            "#EXT-X-PLAYLIST-TYPE:EVENT while recording"
                                    )
                                }
                                // The persisted resume record hashes the segment
                                // after the last written one, which may only
                                // exist in a refreshed snapshot.
                                if (refreshed.size > state.size) {
                                    val appended = (state.size until refreshed.size).map {
                                        hlsUrlKey(refreshed.segmentIdentity(it))
                                    }
                                    metadata.hlsSegmentKeys =
                                        metadata.hlsSegmentKeys + appended
                                }
                                feed.snapshot = refreshed
                                metadata.hlsTotal = refreshed.size
                                if (refreshed.hasEndlist()) feed.complete = true
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            // Whatever was appended still belongs to the file, so
                            // the partial is kept and marked failed with a resume
                            // point rather than deleted.
                            logError(t)
                            metadata.markFailed()
                            break
                        }
                    }
                }
            } else null

            // fast stop as the jobs may be in a slow request
            metadata.setOnStop {
                jobs.cancel()
                refresher?.cancel()
            }

            awaitHlsTasksBeforeFinalization(jobs, refresher, fileChecker)

            metadata.removeStopListener()

            if (!stream.exists) metadata.markStopped()

            if (metadata.type == DownloadType.IsFailed) {
                return@withContext metadata.failedStatus()
            }

            if (metadata.type == DownloadType.IsStopped) {
                fileStream.closeQuietly()
                metadata.onDelete()
                stream.delete()
                return@withContext DOWNLOAD_STOPPED
            }

            when (awaitDownloadCompletion(metadata)) {
                null -> Unit
                DownloadType.IsStopped -> {
                    fileStream.closeQuietly()
                    metadata.onDelete()
                    stream.delete()
                    return@withContext DOWNLOAD_STOPPED
                }
                else -> return@withContext metadata.failedStatus()
            }
            return@withContext DOWNLOAD_SUCCESS
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            metadata.markFailed()
            return@withContext metadata.failedStatus()
        } finally {
            fileStream?.closeQuietly()
            metadata.close()
        }
    }

    /**
     * Waits for every HLS worker and for the refresher/file checker to finish
     * cancelling before final status checks mutate shared metadata or files.
     */
    internal suspend fun awaitHlsTasksBeforeFinalization(
        jobs: List<Job>,
        refresher: Job?,
        fileChecker: Job,
    ) {
        jobs.join()
        refresher?.cancelAndJoin()
        fileChecker.cancelAndJoin()
    }

    /**
     * Builds the SAF display name for a download. Sanitizing here (rather than
     * trusting every caller) keeps path separators, reserved characters and
     * control characters out of file creation, and guarantees a usable stem
     * and extension for empty or dot-only names.
     */
    internal fun getDisplayName(name: String, extension: String): String {
        val safeName = sanitizeFilename(name.filterNot { it.isISOControl() })
            .replace(Regex("\\.{2,}"), " ")
            .trim()
            .trim('.')
            .trim()
            .ifBlank { "download" }
        val safeExtension = extension
            .filter { it.isLetterOrDigit() }
            .take(16)
            .ifBlank { "bin" }
        return "$safeName.$safeExtension"
    }

    /** The persisted position of an HLS partial. */
    internal data class HlsResumeRecord(
        val segment: Int,
        val bytes: Long,
        /** Hash of the next segment's identity; absent in v2 records. */
        val nextSegmentKey: String? = null,
        /** Container named by the record; null when it was not persisted. */
        val extension: String? = null,
    )

    /**
     * Mutable position in a growing HLS feed. Guarded by the recording's
     * mutex: a worker takes its next index and the snapshot that index belongs
     * to in one step, and the refresher swaps the snapshot only after the
     * appends are verified.
     */
    private class HlsFeedState(
        var snapshot: M3u8Helper2.LazyHlsDownloadData,
        var next: Int,
        var complete: Boolean,
    )

    /**
     * Only a record written by a writer that tracked both the container and the
     * byte length can place a resume. v3 adds the hash of the next segment's
     * identity (URL plus byte range), so a refreshed playlist that reorders
     * content, or a shifted sub-range window, invalidates the resume instead of
     * appending the wrong fragment.
     */
    internal fun parseHlsResumeRecord(extraInfo: String): HlsResumeRecord? {
        val parts = extraInfo.split(':')
        val version = parts.getOrNull(0)
        val expectedSize = when (version) {
            "v2" -> 4
            "v3" -> 5
            else -> return null
        }
        if (parts.size != expectedSize) return null
        val knownFormat = M3u8Helper2.HlsSegmentFormat.entries.any { it.extension == parts[1] }
        if (!knownFormat) return null
        val segment = parts[2].toIntOrNull() ?: return null
        val bytes = parts[3].toLongOrNull() ?: return null
        if (segment < 0 || bytes < 0) return null
        val nextSegmentKey = if (version == "v3") {
            parts[4].takeUnless { it == "-" || it.isBlank() }
        } else null
        return HlsResumeRecord(
            segment = segment,
            bytes = bytes,
            nextSegmentKey = nextSegmentKey,
            extension = parts[1],
        )
    }

    /**
     * A stable key for a segment URL. Query strings carry expiring tokens, so
     * they are stripped; a token in the path is rare enough that this still
     * catches playlist reordering.
     */
    internal fun hlsUrlKey(url: String): String {
        val normalized = url.substringBefore('?').substringBefore('#')
        return fnv1a(normalized)
    }

    /** 64-bit FNV-1a; compact, stable across processes, no dependency. */
    private fun fnv1a(value: String): String {
        var hash = 14695981039346656037uL
        for (ch in value) {
            hash = (hash xor ch.code.toULong()) * 1099511628211uL
        }
        return hash.toString(16)
    }

    /**
     * The identity of a direct (single-stream) partial: the resource length and
     * a hash of its ETag or Last-Modified. The byte offset is the file length,
     * so it does not need to be stored.
     */
    data class DirectResumeRecord(
        val totalLength: Long? = null,
        val validator: String? = null,
    )

    /**
     * Parses the `d1:` record written for direct downloads. Anything else -
     * including legacy partials with no record - returns null and resumes on
     * the file length alone, as before.
     */
    internal fun parseDirectResumeRecord(extraInfo: String): DirectResumeRecord? {
        val parts = extraInfo.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "d1") return null
        val length = if (parts[1] == "-") {
            null
        } else {
            parts[1].toLongOrNull()?.takeIf { it > 0L } ?: return null
        }
        // The validator is the lowercase hex FNV output; anything else is a
        // malformed record, not a value to compare against.
        val rawValidator = parts[2]
        val validator = when {
            rawValidator == "-" -> null
            rawValidator.isEmpty() -> return null
            !rawValidator.all { it in '0'..'9' || it in 'a'..'f' } -> return null
            else -> rawValidator
        }
        if (length == null && validator == null) return null
        return DirectResumeRecord(totalLength = length, validator = validator)
    }

    /**
     * A stored validator is only trusted when the server still presents the
     * same one. A server that stops sending a validator cannot prove identity,
     * so the resume restarts instead of splicing. A record with no validator
     * (legacy, or a server that never sent one) falls back to length alone.
     */
    internal fun isDirectResumeValid(
        record: DirectResumeRecord?,
        contentLength: Long?,
        validator: String?,
    ): Boolean {
        if (record == null) return true
        if (record.totalLength != null && contentLength != null && record.totalLength != contentLength) {
            return false
        }
        if (record.validator != null) {
            if (validator == null) return false
            if (record.validator != validator) return false
        }
        return true
    }

    /**
     * Hashes a resource validator. ETag is preferred; the weak `W/` prefix is
     * not part of the value. Last-Modified is the fallback.
     */
    internal fun directContentValidator(etag: String?, lastModified: String?): String? {
        val value = etag?.trim()?.removePrefix("W/")?.takeIf { it.isNotEmpty() }
            ?: lastModified?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        return fnv1a(value)
    }

    /**
     * A resume is valid only when the record points inside the playlist and
     * the next segment still matches the one the writer saw. Keys are hashes of
     * each segment's identity (URL plus byte range), so reordering or a changed
     * window invalidates the resume. v2 records carry no key and are trusted on
     * the segment index alone.
     */
    internal fun isHlsResumeRecordValid(
        record: HlsResumeRecord,
        segmentKeys: List<String>,
    ): Boolean {
        if (record.segment < 0 || record.bytes < 0) return false
        if (record.segment > segmentKeys.size) return false
        if (record.nextSegmentKey == null) return true
        val expected = segmentKeys.getOrNull(record.segment) ?: return false
        return record.nextSegmentKey == expected
    }

    /**
     * DASH links are exported, not copied: the URL is a manifest that names
     * separate video and audio streams. [DashExport] runs media3 Transformer
     * against it with the link's own headers and writes one MP4, which is then
     * copied into the download folder.
     *
     * Exports cannot resume and cannot pause - media3 has no pause for them -
     * so Stop cancels and a retry starts clean. A paused row is folded back
     * into downloading instead of freezing while bytes still land.
     */
    private suspend fun downloadDash(
        context: Context,
        link: ExtractorLink,
        name: String,
        folder: String,
        parentId: Int?,
        notificationCallback: (CreateNotificationMetadata) -> Unit,
    ): DownloadStatus = withContext(Dispatchers.IO) {
        val (baseFile, basePath) = context.getBasePath()
        if (baseFile == null) {
            main { showToast(R.string.storage_error, Toast.LENGTH_LONG) }
            return@withContext DOWNLOAD_BAD_CONFIG
        }
        if (DownloadFileManagement.getAvailableStorageBytes(context) < DOWNLOAD_PARTIAL_MIN_SIZE) {
            main { showToast(R.string.storage_error, Toast.LENGTH_LONG) }
            return@withContext DOWNLOAD_BAD_CONFIG
        }

        val displayName = getDisplayName(name, "mp4")
        val metadata = DownloadMetaData(
            totalBytes = null,
            bytesDownloaded = 0,
            createNotificationCallback = notificationCallback,
            id = parentId,
            linkHash = link.url.hashCode(),
            isHLS = false,
        )
        val fileInfoTemplate = DownloadedFileInfo(
            totalBytes = 0,
            relativePath = folder,
            displayName = displayName,
            basePath = basePath,
        )
        val tempFile = File(
            context.cacheDir,
            DashExport.tempFileName(parentId, link.url.hashCode()),
        )
        // A stale export from an earlier attempt would look like progress and
        // may make the muxer fail; every attempt starts from an empty file.
        tempFile.delete()
        var stream: StreamData? = null
        var fileStream: OutputStream? = null
        var pollJob: Job? = null
        var succeeded = false
        try {
            // Only a manifest URL is probed; fetching a direct media URL here
            // would pull the whole stream twice.
            if (DashExport.isManifestUrl(link.url)) {
                val estimate = runCatching {
                    val response = app.get(link.url, headers = link.getAllHeaders())
                    if (response.isSuccessful) DashExport.estimateTotalBytes(response.text) else null
                }.getOrNull()
                if (estimate != null) metadata.totalBytes = estimate
            }

            val target = setupStream(baseFile, name, folder, "mp4", false)
            stream = target
            metadata.setDownloadFileInfoTemplate(fileInfoTemplate)
            // Stop or Pause can land while the manifest estimate is being
            // fetched. Wait out a pause; bail before the export on stop.
            when (awaitDownloadStart(metadata)) {
                DownloadType.IsDownloading -> Unit
                DownloadType.IsStopped -> {
                    metadata.onDelete()
                    target.delete()
                    return@withContext DOWNLOAD_STOPPED
                }
                DownloadType.IsFailed -> {
                    metadata.onDelete()
                    target.delete()
                    return@withContext metadata.failedStatus()
                }
                DownloadType.IsDone -> return@withContext DOWNLOAD_SUCCESS
                else -> Unit
            }

            pollJob = launch(Dispatchers.IO) {
                var last = 0L
                while (isActive) {
                    val length = if (tempFile.exists()) tempFile.length() else 0L
                    if (length > last) {
                        val delta = length - last
                        metadata.addBytes(delta)
                        metadata.addBytesWritten(delta)
                        last = length
                    }
                    if ((metadata.totalBytes ?: 0L) < length) metadata.totalBytes = length
                    // Pause is user intent; progress reporting never overrides it.
                    delay(700)
                }
            }

            val exportFailure = try {
                DashExport.export(context, link, tempFile, USER_AGENT) { cancel ->
                    metadata.setOnStop { cancel() }
                }
            } finally {
                pollJob?.cancel()
                metadata.removeStopListener()
            }

            if (metadata.type == DownloadType.IsStopped) {
                metadata.onDelete()
                target.delete()
                return@withContext DOWNLOAD_STOPPED
            }
            if (exportFailure != null || !tempFile.exists() || tempFile.length() <= 0L) {
                Log.e(TAG, "DASH export failed for ${link.url}: $exportFailure")
                metadata.markFailed()
                metadata.onDelete()
                target.delete()
                return@withContext DOWNLOAD_FAILED
            }

            val output = target.open()
            fileStream = output
            tempFile.inputStream().use { input ->
                input.copyTo(output, DEFAULT_BUFFER_SIZE * 128)
            }
            output.flush()

            if (metadata.type == DownloadType.IsStopped) {
                output.closeQuietly()
                metadata.onDelete()
                target.delete()
                return@withContext DOWNLOAD_STOPPED
            }

            // The export streamed into cache, so report the real final size
            // and persist it; otherwise a finished export stays at
            // totalBytes = 0 and never shows up in Downloads.
            val size = tempFile.length()
            if (metadata.bytesDownloaded < size) metadata.addBytes(size - metadata.bytesDownloaded)
            if (metadata.bytesWritten < size) metadata.addBytesWritten(size - metadata.bytesWritten)
            metadata.setDownloadFileInfoTemplate(fileInfoTemplate.copy(totalBytes = size))
            metadata.totalBytes = size
            when (awaitDownloadCompletion(metadata)) {
                null -> Unit
                DownloadType.IsStopped -> {
                    output.closeQuietly()
                    metadata.onDelete()
                    target.delete()
                    return@withContext DOWNLOAD_STOPPED
                }
                else -> {
                    output.closeQuietly()
                    metadata.onDelete()
                    target.delete()
                    return@withContext metadata.failedStatus()
                }
            }
            succeeded = true
            DOWNLOAD_SUCCESS
        } catch (e: CancellationException) {
            metadata.markFailed()
            runCatching {
                metadata.onDelete()
                stream?.delete()
            }
            throw e
        } catch (t: Throwable) {
            logError(t)
            main { showToast(R.string.error_file_unknown_toast) }
            metadata.markFailed()
            runCatching {
                metadata.onDelete()
                stream?.delete()
            }
            DOWNLOAD_FAILED
        } finally {
            pollJob?.cancel()
            fileStream?.closeQuietly()
            metadata.close()
            // A failed or stopped export must not leave a file entry behind:
            // it would point at an empty placeholder in the download folder.
            if (!succeeded) {
                parentId?.let { context.removeKey(KEY_DOWNLOAD_INFO, it.toString()) }
            }
            tempFile.delete()
        }
    }

    private suspend fun downloadSingleEpisode(
        context: Context,
        source: String?,
        folder: String?,
        ep: DownloadEpisodeMetadata,
        link: ExtractorLink,
        notificationCallback: (Int, Notification) -> Unit,
        tryResume: Boolean = false,
    ): DownloadStatus {
        // no support for these file formats
        if (link.type == ExtractorLinkType.MAGNET || link.type == ExtractorLinkType.TORRENT) {
            return DOWNLOAD_INVALID_INPUT
        }

        val name = getFileName(context, ep)

        // Make sure this is cancelled when download is done or cancelled.
        val extractorJob = ioSafe {
            if (link.extractorData != null) {
                getApiFromNameNull(link.source)?.extractorVerifierJob(link.extractorData)
            }
        }

        var lastNotificationTime = 0L
        val callback: (CreateNotificationMetadata) -> Unit = { meta ->
            val now = System.currentTimeMillis()
            val isTerminal = meta.type == DownloadType.IsDone ||
                             meta.type == DownloadType.IsFailed ||
                             meta.type == DownloadType.IsStopped ||
                             meta.type == DownloadType.IsPaused
            if (isTerminal || now - lastNotificationTime >= 500L) {
                lastNotificationTime = now
                ioSafe {
                    DownloadNotificationHelper.createDownloadNotification(
                        context,
                        source,
                        link.name,
                        ep,
                        meta.type,
                        meta.bytesDownloaded,
                        meta.bytesTotal,
                        notificationCallback,
                        meta.hlsProgress,
                        meta.hlsTotal,
                        meta.bytesPerSecond
                    )
                }
            }
        }

        try {
            when (link.type) {
                ExtractorLinkType.DASH -> {
                    return downloadDash(
                        context,
                        link,
                        name,
                        folder ?: "",
                        ep.id,
                        callback,
                    )
                }

                ExtractorLinkType.M3U8 -> {
                    val record = if (tryResume) {
                        context.getKey<DownloadedFileInfo>(
                            KEY_DOWNLOAD_INFO,
                            ep.id.toString(),
                            null
                        )?.extraInfo?.let(::parseHlsResumeRecord)
                    } else null

                    return downloadHLS(
                        context,
                        link,
                        name,
                        folder ?: "",
                        ep.id,
                        record,
                        callback, parallelConnections = maxConcurrentConnections(context)
                    )
                }

                ExtractorLinkType.VIDEO -> {
                    val directRecord = if (tryResume) {
                        context.getKey<DownloadedFileInfo>(
                            KEY_DOWNLOAD_INFO,
                            ep.id.toString(),
                            null
                        )?.extraInfo?.let(::parseDirectResumeRecord)
                    } else null

                    return downloadThing(
                        context,
                        link,
                        name,
                        folder ?: "",
                        "mp4",
                        tryResume,
                        ep.id,
                        callback,
                        parallelConnections = maxConcurrentConnections(context),
                        /** We require at least 10 MB video files */
                        minimumSize = (1 shl 20) * 10,
                        resumeRecord = directRecord,
                    )
                }

                else -> throw IllegalArgumentException("Unsupported download type")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            return DOWNLOAD_FAILED
        } finally {
            extractorJob.cancel()
        }
    }


    fun getDownloadFileInfo(
        context: Context,
        id: Int,
    ): DownloadedFileInfoResult? {
        try {
            val info =
                context.getKey<DownloadedFileInfo>(KEY_DOWNLOAD_INFO, id.toString()) ?: return null
            val file = info.toFile(context)

            // only delete the key if the file is not found
            if (file == null || file.exists() == false) {
                return null
            }

            return DownloadedFileInfoResult(
                file.lengthOrThrow(),
                info.totalBytes,
                file.uriOrThrow()
            )
        } catch (e: Exception) {
            logError(e)
            return null
        }
    }

    fun deleteFilesAndUpdateSettings(
        context: Context,
        ids: Set<Int>,
        scope: CoroutineScope,
        onComplete: (Set<Int>) -> Unit = {}
    ) {
        scope.launchSafe(Dispatchers.IO) {
            val deleteJobs = ids.map { id ->
                async {
                    id to deleteFileAndUpdateSettings(context, id)
                }
            }
            val results = deleteJobs.awaitAll()

            val (successfulResults, failedResults) = results.partition { it.second }
            val successfulIds = successfulResults.map { it.first }.toSet()

            if (failedResults.isNotEmpty()) {
                failedResults.forEach { (id, _) ->
                    // TODO show a toast if some failed?
                    Log.e("FileDeletion", "Failed to delete file with ID: $id")
                }
            } else {
                Log.i("FileDeletion", "All files deleted successfully")
            }

            onComplete.invoke(successfulIds)
        }
    }

    private fun deleteFileAndUpdateSettings(context: Context, id: Int): Boolean {
        val success = deleteFile(context, id)
        if (success) context.removeKey(KEY_DOWNLOAD_INFO, id.toString())
        return success
    }

    private fun deleteFile(context: Context, id: Int): Boolean {
        val info =
            context.getKey<DownloadedFileInfo>(KEY_DOWNLOAD_INFO, id.toString()) ?: return false
        val file = info.toFile(context)

        val isFileDeleted = file?.delete() == true || file?.exists() == false

        if (isFileDeleted) {
            deleteMatchingSubtitles(context, info)
            downloadEvent.invoke(id to DownloadActionType.Stop)
            downloadProgressEvent.invoke(Triple(id, 0, 0))
            downloadStatusEvent.invoke(id to DownloadType.IsStopped)
            downloadDeleteEvent.invoke(id)
        }

        return isFileDeleted
    }

    fun getDownloadResumePackage(context: Context, id: Int): DownloadResumePackage? {
        return context.getKey<DownloadResumePackage>(KEY_RESUME_PACKAGES, id.toString())
    }

    fun getDownloadQueuePackage(context: Context, id: Int): DownloadQueueWrapper? {
        return context.getKey<DownloadQueueWrapper>(KEY_RESUME_IN_QUEUE, id.toString())
    }

    /**
     * Applies the persisted pause causes to the in-memory sets used by the queue
     * service. Entries without a live instance or a resumable package are stale
     * and are returned so the caller can delete them.
     */
    internal fun restorePauseState(
        stored: Map<Int, DownloadPauseCause>,
        validIds: Set<Int>,
        userPausedIds: MutableSet<Int>,
        autoPausedIds: MutableSet<Int>,
    ): Set<Int> {
        val staleIds = mutableSetOf<Int>()
        for ((id, cause) in stored) {
            if (id !in validIds) {
                staleIds.add(id)
                continue
            }
            when (cause) {
                DownloadPauseCause.User -> {
                    autoPausedIds.remove(id)
                    userPausedIds.add(id)
                }

                DownloadPauseCause.Auto -> {
                    userPausedIds.remove(id)
                    autoPausedIds.add(id)
                }
            }
        }
        return staleIds
    }

    fun getDownloadEpisodeMetadata(
        episode: ResultEpisode,
        titleName: String,
        apiName: String,
        currentPoster: String?,
        currentIsMovie: Boolean,
        tvType: TvType,
    ): DownloadEpisodeMetadata {
        return DownloadEpisodeMetadata(
            episode.id,
            episode.parentId,
            sanitizeFilename(titleName),
            apiName,
            episode.poster ?: currentPoster,
            episode.name,
            if (currentIsMovie) null else episode.season,
            if (currentIsMovie) null else episode.episode,
            tvType,
        )
    }

    class EpisodeDownloadInstance(
        val context: Context,
        val downloadQueueWrapper: DownloadQueueWrapper
    ) {
        private val TAG = "EpisodeDownloadInstance"
        private var subtitleDownloadJob: Job? = null
        private var downloadJob: Job? = null
        private var linkLoadingJob: Job? = null

        /** isCompleted just means the download should not be retried.
         * It includes stopped by user AND completion of file download.
         * */
        var isCompleted = false
            set(value) {
                field = value
                if (value) {
                    removeKey(KEY_RESUME_IN_QUEUE, downloadQueueWrapper.id.toString())
                    // Do not emit events when completed as it may also trigger on cancellation.


                    // Force refresh the queue when completed.
                    // May lead to some redundant calls, but ensures that the queue is always up to date.
                    DownloadQueueManager.forceRefreshQueue()
                }
            }

        @Volatile
        private var isExplicitlyCancelled = false

        /**
         * Serializes the cancelled check with the resume-key write in
         * [startDownload]. Without it a cancel that lands between the check and
         * the write leaves the download queued for a later service.
         */
        private val startLock = Any()

        /**
         * Claim/cancel handshake for the popQueue -> startDownload window.
         * The queue registers this instance first, so a cancel either wins
         * before the start is claimed or is observed by the post-claim checks.
         */
        private val startGate = DownloadStartGate()

        /** Cancels all active jobs and sets instance to failed. */
        fun cancelDownload() {
            val cause = "Cancel call from cancelDownload"
            isExplicitlyCancelled = true
            startGate.cancel()
            this.subtitleDownloadJob?.cancel(cause)
            this.linkLoadingJob?.cancel(cause)

            // Should not cancel the download job, it may need to clean up itself.
            // Better to send a status event using isStopped and let it cancel itself.
            synchronized(startLock) {
                isCancelled = true
            }
        }

        // Run to cancel ongoing work, delete partial work and refresh queue
        private fun cleanup(status: DownloadType) {
            removeKey(KEY_RESUME_IN_QUEUE, downloadQueueWrapper.id.toString())
            val id = downloadQueueWrapper.id

            if (status == DownloadType.IsStopped) {
                // Delete subtitles only on explicit cancel, not transient failure
                safe {
                    val info = context.getKey<DownloadedFileInfo>(KEY_DOWNLOAD_INFO, id.toString())
                    if (info != null) {
                        deleteMatchingSubtitles(context, info)
                    }
                }
            }

            downloadStatusEvent.invoke(Pair(id, status))
            downloadStatus[id] = status
            if (status == DownloadType.IsStopped) {
                downloadEvent.invoke(Pair(id, DownloadActionType.Stop))
            }

            // Force refresh the queue when failed.
            // May lead to some redundant calls, but ensures that the queue is always up to date.
            DownloadQueueManager.forceRefreshQueue()
        }

        @Volatile
        var isCancelled = false
            set(value) {
                val oldField = field
                field = value

                // Clean up cancelled work, but only once
                if (value && !oldField) {
                    cleanup(DownloadType.IsStopped)
                }
            }


        /** This failure can be both downloader and user initiated.
         * Do not automatically retry in case of failure. */
        var isFailed = false
            set(value) {
                val oldField = field
                field = value

                // Clean up failed work, but only once
                if (value && !oldField) {
                    cleanup(DownloadType.IsFailed)
                }
            }

        companion object {
            private fun displayNotification(context: Context, id: Int, notification: Notification) =
                DownloadNotificationHelper.displayNotification(context, id, notification)
        }

        private suspend fun downloadFromResume(
            downloadResumePackage: DownloadResumePackage,
            notificationCallback: (Int, Notification) -> Unit,
        ) {
            val item = downloadResumePackage.item
            val id = item.ep.id
            if (isCancelled || isExplicitlyCancelled) return
            if (currentDownloads.value.contains(id)) { // IF IT IS ALREADY DOWNLOADING, RESUME IT
                downloadEvent.invoke(id to DownloadActionType.Resume)
                isCompleted = true
                return
            }

            _currentDownloads.update { downloads ->
                downloads + id
            }
            // A cancel may have landed between the check above and the state
            // write. Do not create a file or emit failure telemetry for it.
            if (isCancelled || isExplicitlyCancelled) {
                _currentDownloads.update { downloads -> downloads - id }
                return
            }

            try {
                for (index in (downloadResumePackage.linkIndex ?: 0) until item.links.size) {
                    if (isCancelled || isExplicitlyCancelled) break
                    val link = item.links[index]
                    val resume = downloadResumePackage.linkIndex == index

                    setKey(
                        KEY_RESUME_PACKAGES,
                        id.toString(),
                        DownloadResumePackage(item, index)
                    )

                    var connectionResult =
                        downloadSingleEpisode(
                            context,
                            item.source,
                            item.folder,
                            item.ep,
                            link,
                            notificationCallback,
                            resume
                        )

                    if (isCancelled || isExplicitlyCancelled) break

                    if (connectionResult.retrySame) {
                        connectionResult = downloadSingleEpisode(
                            context,
                            item.source,
                            item.folder,
                            item.ep,
                            link,
                            notificationCallback,
                            true
                        )
                    }

                    if (isCancelled || isExplicitlyCancelled) break

                    if (connectionResult.success) { // SUCCESS
                        isCompleted = true
                        break
                    } else if (!connectionResult.tryNext || index >= item.links.lastIndex) {
                        when (connectionResult) {
                            DOWNLOAD_INVALID_INPUT -> main { showToast(R.string.error_file_invalid_toast) }
                            DOWNLOAD_BAD_CONFIG -> main { showToast(R.string.error_settings_invalid_toast) }
                            DOWNLOAD_FAILED -> main { showToast(R.string.error_file_unknown_toast) }
                        }
                        isFailed = true
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (isExplicitlyCancelled) {
                    isCancelled = true
                }
                throw e
            } catch (e: Exception) {
                isFailed = true
                logError(e)
            } finally {
                if (!isCancelled && !isCompleted && !isFailed) {
                    isFailed = true
                }
                _currentDownloads.update { downloads ->
                    downloads - id
                }
            }
        }

        private suspend fun startDownload(
            info: DownloadItem?,
            pkg: DownloadResumePackage?
        ) {
            try {
                if (info != null) {
                    getDownloadResumePackage(context, info.ep.id)?.let { dpkg ->
                        downloadFromResume(dpkg) { id, notification ->
                            displayNotification(context, id, notification)
                        }
                    } ?: run {
                        if (info.links.isEmpty()) {
                            isFailed = true
                            return
                        }
                        downloadFromResume(
                            DownloadResumePackage(info, null)
                        ) { id, notification ->
                            displayNotification(context, id, notification)
                        }
                    }
                } else if (pkg != null) {
                    downloadFromResume(pkg) { id, notification ->
                        displayNotification(context, id, notification)
                    }
                }
                return
            } catch (e: CancellationException) {
                // Cancellation is a lifecycle signal, not a download failure.
                if (isExplicitlyCancelled) {
                    isCancelled = true
                }
                throw e
            } catch (e: Exception) {
                isFailed = true
                logError(e)
                return
            }
        }

        private suspend fun downloadFromResume() {
            val resumePackage = downloadQueueWrapper.resumePackage ?: run {
                isFailed = true
                return
            }
            downloadFromResume(resumePackage) { id, notification ->
                displayNotification(context, id, notification)
            }
        }

        fun startDownload() {
            Log.d(TAG, "Starting download ${downloadQueueWrapper.id}")
            // The queue registers the instance before calling this, so a cancel
            // can arrive at any point. The gate makes the claim atomic with
            // cancelDownload: either the cancel wins and no resume key is
            // written, or the start is claimed and the checks below observe a
            // cancel before any file/network work.
            if (!startGate.tryStart()) return
            synchronized(startLock) {
                if (isCancelled || startGate.isCancelled) return
                setKey(KEY_RESUME_IN_QUEUE, downloadQueueWrapper.id.toString(), downloadQueueWrapper)
            }

            ioSafe {
                if (isCancelled || startGate.isCancelled) return@ioSafe
                if (downloadQueueWrapper.resumePackage != null) {
                    downloadFromResume()
                    // Load links if they are not already loaded
                } else if (downloadQueueWrapper.downloadItem != null && downloadQueueWrapper.downloadItem.links.isNullOrEmpty()) {
                    downloadEpisodeWithoutLinks()
                } else if (downloadQueueWrapper.downloadItem?.links != null) {
                    downloadEpisodeWithLinks(
                        sortUrls(downloadQueueWrapper.downloadItem.links.toSet()),
                        downloadQueueWrapper.downloadItem.subs
                    )
                }
            }
        }

        private fun downloadEpisodeWithLinks(
            links: List<ExtractorLink>,
            subs: List<SubtitleData>?
        ) {
            if (isCancelled || isExplicitlyCancelled || startGate.isCancelled) return
            val downloadItem = downloadQueueWrapper.downloadItem ?: run {
                isFailed = true
                return
            }
            try {
                // Prepare visual keys
                setKey(
                    DOWNLOAD_HEADER_CACHE,
                    downloadItem.resultId.toString(),
                    DownloadObjects.DownloadHeaderCached(
                        apiName = downloadItem.apiName,
                        url = downloadItem.resultUrl,
                        type = downloadItem.resultType,
                        name = downloadItem.resultName,
                        poster = downloadItem.resultPoster,
                        id = downloadItem.resultId,
                        cacheTime = System.currentTimeMillis(),
                    )
                )
                setKey(
                    getFolderName(
                        DOWNLOAD_EPISODE_CACHE,
                        downloadItem.resultId.toString()
                    ), // 3 deep folder for faster access
                    downloadItem.episode.id.toString(),
                    DownloadObjects.DownloadEpisodeCached(
                        name = downloadItem.episode.name,
                        poster = downloadItem.episode.poster,
                        episode = downloadItem.episode.episode,
                        season = downloadItem.episode.season,
                        id = downloadItem.episode.id,
                        parentId = downloadItem.resultId,
                        score = downloadItem.episode.score,
                        description = downloadItem.episode.description,
                        cacheTime = System.currentTimeMillis(),
                    )
                )

                val meta =
                    getDownloadEpisodeMetadata(
                        downloadItem.episode,
                        downloadItem.resultName,
                        downloadItem.apiName,
                        downloadItem.resultPoster,
                        downloadItem.isMovie,
                        downloadItem.resultType
                    )

                val folder =
                    getFolder(downloadItem.resultType, downloadItem.resultName)
                val src = "$DOWNLOAD_NAVIGATE_TO/${downloadItem.resultId}"

                // DOWNLOAD VIDEO
                val info = DownloadItem(src, folder, meta, links)

                this.downloadJob = ioSafe {
                    startDownload(info, null)
                }

                // 1. Checks if the lang should be downloaded
                // 2. Makes it into the download format
                // 3. Downloads it as a .vtt file
                this.subtitleDownloadJob = ioSafe {
                    try {
                        val downloadList = SubtitlesFragment.getDownloadSubsLanguageTagIETF()

                        subs?.filter { subtitle ->
                            downloadList.any { langTagIETF ->
                                subtitle.languageCode == langTagIETF ||
                                        subtitle.originalName.contains(
                                            fromTagToEnglishLanguageName(
                                                langTagIETF
                                            ) ?: langTagIETF
                                        )
                            }
                        }
                            ?.map { ExtractorSubtitleLink(it.name, it.url, "", it.headers) }
                            ?.take(3) // max subtitles download hardcoded (?_?)
                            ?.forEach { link ->
                                val fileName = getFileName(context, meta)
                                downloadSubtitle(context, link, fileName, folder)
                            }

                    } catch (_: CancellationException) {
                        val fileName = getFileName(context, meta)

                        val info = DownloadedFileInfo(
                            totalBytes = 0,
                            relativePath = folder,
                            displayName = fileName,
                            basePath = context.getBasePath().second
                        )

                        deleteMatchingSubtitles(context, info)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The work is only failed if the job did not get started
                if (this.downloadJob == null) {
                    isFailed = true
                }
                logError(e)
            }
        }

        private suspend fun downloadEpisodeWithoutLinks() {
            if (isCancelled || isExplicitlyCancelled || startGate.isCancelled) return
            val downloadItem = downloadQueueWrapper.downloadItem ?: run {
                isFailed = true
                return
            }

            val generator = RepoLinkGenerator(listOf(downloadItem.episode))
            val currentLinks: MutableSet<ExtractorLink> =
                java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
            val currentSubs: MutableSet<SubtitleData> =
                java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
            val meta =
                getDownloadEpisodeMetadata(
                    downloadItem.episode,
                    downloadItem.resultName,
                    downloadItem.apiName,
                    downloadItem.resultPoster,
                    downloadItem.isMovie,
                    downloadItem.resultType
                )

            DownloadNotificationHelper.createDownloadNotification(
                context,
                downloadItem.apiName,
                txt(R.string.loading).asString(context),
                meta,
                DownloadType.IsPending,
                0,
                1,
                { _, _ -> },
                null,
                null,
                0
            )?.let { linkLoadingNotification ->
                displayNotification(context, downloadItem.episode.id, linkLoadingNotification)
            }

            linkLoadingJob = ioSafe {
                generator.generateLinks(
                    offset = 0,
                    isCasting = false,
                    clearCache = false,
                    sourceTypes = LOADTYPE_INAPP_DOWNLOAD,
                    callback = {
                        it.first?.let { link ->
                            currentLinks.add(link)
                        }
                    },
                    subtitleCallback = { sub ->
                        currentSubs.add(sub)
                    })
            }

            // Wait for link loading completion
            linkLoadingJob?.join()

            // Remove link loading notification
            DownloadNotificationHelper.cancelById(context, downloadItem.episode.id)

            if (linkLoadingJob?.isCancelled == true) {
                // Same as if no links, but no toast.
                // Cancelled link loading is presumed to be user initiated
                isCancelled = true
                return
            } else if (currentLinks.isEmpty()) {
                main {
                    showToast(
                        R.string.no_links_found_toast,
                        Toast.LENGTH_SHORT
                    )
                }
                isFailed = true
                return
            } else {
                main {
                    showToast(
                        R.string.download_started,
                        Toast.LENGTH_SHORT
                    )
                }
            }

            val profiles = QualityDataHelper.getProfiles()
            val profile = profiles.firstOrNull {
                it.types.contains(
                    QualityDataHelper.QualityProfileType.Download
                )
            } ?: profiles.firstOrNull()

            val sortedLinks = currentLinks.toList().sortedBy { link ->
                // Negative, because the highest priority should be first
                profile?.let { -getLinkPriority(it.id, link) } ?: 0
            }

            downloadEpisodeWithLinks(
                sortedLinks,
                sortSubs(currentSubs.toSet()),
            )
        }
    }
}
