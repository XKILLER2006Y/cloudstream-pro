package com.lagradost.cloudstream3.cast

import android.content.Context
import android.util.Log
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.lagradost.cloudstream3.ui.MetadataHolder
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.CastHelper
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Owns everything that must keep running while a Cast session is alive, independently of which
 * activity is on screen: receiver state mirrored into [TvCastManager]'s UI state, watch progress,
 * and pre-queueing the next episode.
 *
 * Before this existed, progress saving and queueing lived in the expanded controller activity, so
 * they silently stopped the moment the user left that screen.
 */
object CastSessionMonitor {
    private const val TAG = "CastSessionMonitor"
    private const val PAUSE_SAVE_THROTTLE_MS = 3_000L
    private const val TICK_MS = 1_000L

    private var appContext: Context? = null
    private var client: RemoteMediaClient? = null
    private var onPatch: ((CastUiPatch) -> Unit)? = null
    private var onItemChanged: ((MetadataHolder) -> Unit)? = null
    private var onLoadError: (() -> Boolean)? = null
    private var scope: CoroutineScope? = null
    private var lastItemId: Int? = null
    private var lastSaveMs = 0L
    private var lastSavedPositionMs = -1L
    // Link resolution and queue appends run on Dispatchers.IO while the status ticker reads these
    // on the main thread; volatile keeps the retry/backoff decisions consistent across threads.
    @Volatile private var queuedEpisodeId: Int? = null
    @Volatile private var queuedItemId: Int? = null
    private var enqueueJob: Job? = null
    private var tickerJob: Job? = null
    private var graceRecheckJob: Job? = null
    @Volatile private var failedQueueEpisodeId: Int? = null
    @Volatile private var queueFailures = 0
    @Volatile private var queueAllowedAtMs = 0L
    private var lastFailedMediaKey: String? = null
    private var lastLoadRequestedAtMs = 0L
    // Incremented whenever the loaded media changes so cancelled/old queue jobs cannot write state.
    @Volatile private var loadGeneration = 0L
    // Last known playback snapshot: stop()/session-end must still save progress after the
    // receiver has already cleared mediaInfo/mediaStatus.
    private var lastKnownHolder: MetadataHolder? = null
    private var lastKnownPositionMs = 0L
    private var lastKnownDurationMs = 0L
    private var lastKnownIsLive = false

    private val listener = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = dispatchStatus()
        override fun onMetadataUpdated() = dispatchStatus()
        override fun onQueueStatusUpdated() = dispatchStatus()
        override fun onPreloadStatusUpdated() = Unit
        override fun onSendingRemoteMediaRequest() = Unit
        override fun onAdBreakStatusUpdated() = Unit
    }

    fun start(
        context: Context,
        session: CastSession,
        onPatch: (CastUiPatch) -> Unit,
        onItemChanged: ((MetadataHolder) -> Unit)? = null,
        onLoadError: (() -> Boolean)? = null,
    ) {
        val remote = session.remoteMediaClient
        if (remote == null) {
            Log.w(TAG, "Session has no RemoteMediaClient")
            return
        }
        // Activity resumes re-report the same session; keep the existing monitor instead of
        // saving progress, unregistering and re-registering on every resume.
        if (client === remote && scope != null) {
            this.onPatch = onPatch
            this.onItemChanged = onItemChanged
            this.onLoadError = onLoadError
            return
        }
        stop()
        appContext = context.applicationContext
        client = remote
        this.onPatch = onPatch
        this.onItemChanged = onItemChanged
        this.onLoadError = onLoadError
        val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = monitorScope
        lastItemId = null
        lastSaveMs = 0L
        lastSavedPositionMs = -1L
        loadGeneration += 1
        lastKnownHolder = null
        lastKnownPositionMs = 0L
        lastKnownDurationMs = 0L
        lastKnownIsLive = false
        queuedEpisodeId = null
        queuedItemId = null
        failedQueueEpisodeId = null
        queueFailures = 0
        queueAllowedAtMs = 0L
        lastFailedMediaKey = null
        lastLoadRequestedAtMs = 0L
        main { remote.registerCallback(listener) }
        // A resumed session may already be playing; ask for one fresh status so the UI is not
        // stranded on an empty patch until the receiver happens to push an update.
        if (remote.mediaInfo != null) {
            runCatching { remote.requestStatus() }
        }
        // Receiver callbacks only fire on state changes, so without a local tick the phone's
        // position freezes, 10 s resume saves stop, and the 85 % queue check never runs.
        tickerJob?.cancel()
        tickerJob = monitorScope.launch(Dispatchers.Main) {
            while (true) {
                delay(TICK_MS)
                dispatchStatus()
            }
        }
        Log.d(TAG, "Monitoring Cast session")
    }

    fun stop() {
        loadGeneration += 1
        val remote = client
        if (remote != null) {
            saveProgress(remote, force = true)
            main { runCatching { remote.unregisterCallback(listener) } }
        }
        enqueueJob?.cancel()
        enqueueJob = null
        tickerJob?.cancel()
        tickerJob = null
        graceRecheckJob?.cancel()
        graceRecheckJob = null
        scope?.cancel()
        scope = null
        client = null
        onPatch = null
        onItemChanged = null
        onLoadError = null
        appContext = null
        lastItemId = null
        queuedEpisodeId = null
        queuedItemId = null
        failedQueueEpisodeId = null
        queueFailures = 0
        queueAllowedAtMs = 0L
        lastFailedMediaKey = null
        lastLoadRequestedAtMs = 0L
        lastSavedPositionMs = -1L
        lastKnownHolder = null
        lastKnownPositionMs = 0L
        lastKnownDurationMs = 0L
        lastKnownIsLive = false
    }

    fun isMonitoring(): Boolean = client != null

    /** True when the attached client is exactly this session's media client. */
    fun isMonitoring(session: CastSession): Boolean {
        val remote = session.remoteMediaClient ?: return false
        return client != null && client === remote
    }

    /** Forces the next status update to be treated as a new error window. */
    fun resetErrorState() {
        lastFailedMediaKey = null
        graceRecheckJob?.cancel()
        graceRecheckJob = null
    }

    /**
     * The current media is being replaced by a new load. A Cast LOAD discards the receiver
     * queue, so any tracked next-episode item (and its failure backoff) no longer applies.
     *
     * When the new [mediaInfo] is the exact media that just failed, its failed key is cleared so
     * a deliberate retry can report failure again. When the media differs (mirror/proxy failover),
     * the old key stays so stale IDLE_ERROR statuses from the previous media keep being ignored.
     */
    fun onNewCastLoad(mediaInfo: MediaInfo? = null) {
        val nextKey = mediaKeyFromInfo(mediaInfo)
        if (nextKey != null && nextKey == lastFailedMediaKey) {
            lastFailedMediaKey = null
        }
        lastLoadRequestedAtMs = System.currentTimeMillis()
        loadGeneration += 1
        lastKnownHolder = null
        lastKnownPositionMs = 0L
        lastKnownDurationMs = 0L
        lastKnownIsLive = false
        graceRecheckJob?.cancel()
        graceRecheckJob = null
        lastItemId = null
        queuedEpisodeId = null
        queuedItemId = null
        failedQueueEpisodeId = null
        queueFailures = 0
        queueAllowedAtMs = 0L
        enqueueJob?.cancel()
        enqueueJob = null
    }

    private fun mediaKeyFromInfo(mediaInfo: MediaInfo?): String? = mediaInfo?.let { info ->
        buildString {
            append(info.contentId.orEmpty())
            append('|')
            append(info.metadata?.getString(MediaMetadata.KEY_SUBTITLE).orEmpty())
        }.takeIf { it != "|" }
    }

    private fun scheduleGraceRecheck() {
        if (graceRecheckJob?.isActive == true) return
        val monitorScope = scope ?: return
        val delayMs = CastReceiverErrorPolicy.recheckDelayMs(
            nowMs = System.currentTimeMillis(),
            loadRequestedAtMs = lastLoadRequestedAtMs,
        )
        graceRecheckJob = monitorScope.launch(Dispatchers.Main) {
            delay(delayMs)
            graceRecheckJob = null
            if (client != null) dispatchStatus()
        }
    }

    private fun dispatchStatus() {
        // A throw here would kill the ticker coroutine or escape into a GMS callback, silently
        // ending progress saves and auto-next for the rest of the session.
        runCatching { dispatchStatusInner() }
            .onFailure { Log.w(TAG, "Status dispatch failed: ${it.message}") }
    }

    private fun dispatchStatusInner() {
        val remote = client ?: return
        val status = remote.mediaStatus ?: return
        val holder = parseHolder(remote)

        // The receiver advances through the pre-queued items on its own. Keep the manager's
        // request in sync with the episode actually playing, or a later "next episode" tap and
        // every source/subtitle switch would still operate on the previous episode.
        val currentItemId = status.currentItemId
        if (currentItemId != lastItemId) {
            lastItemId = currentItemId
            if (holder != null) onItemChanged?.invoke(holder)
        }

        val trackPlan = holder?.currentSubtitles?.let { subtitles ->
            CastTrackPlan.build(subtitles, selectedIndex = -1) { "" }
        }
        val hasNext = holder != null && !holder.isMovie &&
            holder.episodes.getOrNull(holder.currentEpisodeIndex + 1) != null

        val isLive = remote.mediaInfo?.streamType == com.google.android.gms.cast.MediaInfo.STREAM_TYPE_LIVE
        val snapshot = CastStatusSnapshot(
            playerState = mapPlayerState(status.playerState),
            idleReason = mapIdleReason(status.idleReason),
            positionMs = remote.approximateStreamPosition.takeIf { it >= 0L } ?: 0L,
            // A live HLS window must not render as a seekable duration on the phone.
            durationMs = if (isLive) 0L else remote.streamDuration.takeIf { it > 0L } ?: 0L,
            streamVolume = status.streamVolume,
            activeTrackIds = status.activeTrackIds?.toList().orEmpty(),
        )
        val base = CastStateMapper.toUiPatch(snapshot, trackPlan, hasNext)

        lastKnownIsLive = isLive
        if (holder != null) {
            lastKnownHolder = holder
            holder.episodes.getOrNull(holder.currentEpisodeIndex)?.duration?.let { epDuration ->
                if (epDuration > 0L) lastKnownDurationMs = epDuration
            }
        }
        if (!isLive) {
            if (snapshot.durationMs > 0L) lastKnownDurationMs = snapshot.durationMs
            if (snapshot.positionMs > 0L) lastKnownPositionMs = snapshot.positionMs
        }

        val metadata = remote.mediaInfo?.metadata
        val currentEpisode = holder?.episodes?.getOrNull(holder.currentEpisodeIndex)
        val patch = base.copy(
            title = metadata?.getString(MediaMetadata.KEY_TITLE),
            subtitle = metadata?.getString(MediaMetadata.KEY_SUBTITLE),
            posterUrl = metadata?.images?.firstOrNull()?.url?.toString(),
            episodeId = currentEpisode?.id,
        )

        val mediaKey = mediaKeyFromInfo(remote.mediaInfo) ?: "item:${status.currentItemId}"

        val errorAction = CastReceiverErrorPolicy.action(
            isError = base.errorMessage != null,
            mediaKey = mediaKey,
            lastFailedMediaKey = lastFailedMediaKey,
            nowMs = System.currentTimeMillis(),
            loadRequestedAtMs = lastLoadRequestedAtMs,
        )
        when (errorAction) {
            CastReceiverErrorAction.NONE -> {
                lastFailedMediaKey = null
                graceRecheckJob?.cancel()
                graceRecheckJob = null
                onPatch?.invoke(patch)
            }
            CastReceiverErrorAction.IGNORE_GRACE -> scheduleGraceRecheck()
            CastReceiverErrorAction.IGNORE_DUPLICATE -> Unit
            CastReceiverErrorAction.HANDLE -> {
                graceRecheckJob?.cancel()
                graceRecheckJob = null
                lastFailedMediaKey = mediaKey
                val handled = onLoadError?.invoke() == true
                if (!handled) onPatch?.invoke(patch)
            }
        }

        saveProgress(remote, force = false)

        if (holder != null) {
            val nextEpisode = holder.episodes.getOrNull(holder.currentEpisodeIndex + 1)
            if (nextEpisode != null) {
                if (failedQueueEpisodeId != null && failedQueueEpisodeId != nextEpisode.id) {
                    failedQueueEpisodeId = null
                    queueFailures = 0
                    queueAllowedAtMs = 0L
                }
                val nowMs = System.currentTimeMillis()
                val retryAllowed = failedQueueEpisodeId != nextEpisode.id ||
                    CastAdvancePolicy.shouldRetryQueueAttempt(queueFailures)
                if (retryAllowed && nowMs >= queueAllowedAtMs && CastAdvancePolicy.shouldQueueNext(
                        positionMs = base.positionMs,
                        durationMs = base.durationMs,
                        hasNext = hasNext,
                        alreadyQueued = queuedEpisodeId == nextEpisode.id,
                        queueHasNext = queueContainsItem(remote, nextEpisode.id),
                    )
                ) {
                    queuedEpisodeId = nextEpisode.id
                    enqueueNext(remote, holder, nextEpisode)
                }
            }
        }
    }

    private fun parseHolder(remote: RemoteMediaClient): MetadataHolder? {
        return try {
            val data = remote.mediaInfo?.customData?.toString() ?: return null
            parseJson<MetadataHolder>(data)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveProgress(remote: RemoteMediaClient, force: Boolean) {
        // Live streams have no resume point; saving one would make the next open seek into a
        // window that no longer exists.
        val mediaInfo = remote.mediaInfo
        if (mediaInfo?.streamType == com.google.android.gms.cast.MediaInfo.STREAM_TYPE_LIVE) return
        if (mediaInfo == null && lastKnownIsLive) return
        // The receiver clears mediaInfo/mediaStatus on session end; fall back to the last
        // snapshot so a TV-initiated disconnect does not lose the resume position.
        val holder = parseHolder(remote) ?: lastKnownHolder ?: return
        val status = remote.mediaStatus
        val position = remote.approximateStreamPosition.takeIf { it > 0L } ?: lastKnownPositionMs
        if (position <= 0L) return
        val duration = remote.streamDuration.takeIf { it > 0L }
            ?: holder.episodes.getOrNull(holder.currentEpisodeIndex)?.duration?.takeIf { it > 0L }
            ?: lastKnownDurationMs.takeIf { it > 0L }
            ?: return

        val now = System.currentTimeMillis()
        val playing = status?.playerState == MediaStatus.PLAYER_STATE_PLAYING
        val due = if (playing) {
            CastAdvancePolicy.shouldSaveProgress(now, lastSaveMs, true, position)
        } else {
            force || (now - lastSaveMs >= PAUSE_SAVE_THROTTLE_MS &&
                kotlin.math.abs(position - lastSavedPositionMs) >= 1_000L)
        }
        if (!due) return

        val currentEpisode = holder.episodes.getOrNull(holder.currentEpisodeIndex) ?: return
        val nextEpisode = holder.episodes.getOrNull(holder.currentEpisodeIndex + 1)
        // DataStore failures must not take down the ticker that also drives auto-next.
        runCatching {
            DataStoreHelper.setViewPosAndResume(
                currentEpisode.id,
                position,
                duration,
                currentEpisode,
                nextEpisode,
            )
        }.onFailure { Log.w(TAG, "Progress save failed: ${it.message}") }
        lastSaveMs = now
        lastSavedPositionMs = position
    }

    private fun enqueueNext(
        remote: RemoteMediaClient,
        holder: MetadataHolder,
        nextEpisode: com.lagradost.cloudstream3.ui.result.ResultEpisode,
    ) {
        val monitorScope = scope ?: return
        val generation = loadGeneration
        enqueueJob?.cancel()
        enqueueJob = monitorScope.launch(Dispatchers.IO) {
            try {
                val resolved = CastLinkResolver.resolve(nextEpisode) ?: run {
                    if (generation == loadGeneration) {
                        queuedEpisodeId = null
                        queuedItemId = null
                        noteQueueFailure(nextEpisode.id)
                    }
                    return@launch
                }
                val (links, subtitles) = resolved
                if (generation != loadGeneration) return@launch
                val nextHolder = holder.copy(
                    currentEpisodeIndex = holder.currentEpisodeIndex + 1,
                    currentLinks = links,
                    currentSubtitles = subtitles,
                )
                val payload = CastHelper.getMediaInfo(
                    nextEpisode,
                    nextHolder,
                    0,
                    JSONObject(nextHolder.toJson()),
                    subtitles,
                    selectedSubtitleIndex = -1,
                    isLive = false,
                    knownDurationMs = nextEpisode.duration.takeIf { it > 0L },
                )

                withContext(Dispatchers.Main) {
                    if (generation != loadGeneration) return@withContext
                    val active = client ?: return@withContext
                    // The item may have changed while links were resolving; never append a stale next.
                    if (!stillPlaying(active, holder, nextEpisode)) {
                        queuedEpisodeId = null
                        return@withContext
                    }
                    // Explicit item ids: the builder defaults every appended item to id 0, which
                    // would collide with the current item and hide the real queue position.
                    val itemId = nextQueueItemId(active, nextEpisode.id)
                    val queuedItem = MediaQueueItem.Builder(payload.mediaInfo)
                        .setItemId(itemId)
                        .setAutoplay(true)
                        .build()
                    queuedItemId = itemId
                    CastHelper.awaitLinks(
                        active.queueAppendItem(queuedItem, JSONObject())
                    ) { failed ->
                        if (failed) {
                            // A slow receiver can apply the append after our timeout; keep the
                            // queued state when the item is demonstrably in the queue.
                            val landed = runCatching {
                                active.mediaQueue.itemIds.contains(itemId)
                            }.getOrDefault(false)
                            if (!landed && generation == loadGeneration) {
                                queuedEpisodeId = null
                                queuedItemId = null
                                noteQueueFailure(nextEpisode.id)
                                Log.w(TAG, "Queue append failed for ${nextEpisode.name}")
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                // Cancellation is normal (new load / newer enqueue); never count it as a failure.
                throw e
            } catch (e: Exception) {
                if (generation == loadGeneration) {
                    queuedEpisodeId = null
                    queuedItemId = null
                    noteQueueFailure(nextEpisode.id)
                }
                Log.w(TAG, "Next-episode preparation failed: ${e.message}")
            }
        }
    }

    /** Records a failed queue attempt for [episodeId] and schedules the next allowed retry. */
    private fun noteQueueFailure(episodeId: Int) {
        failedQueueEpisodeId = episodeId
        queueFailures += 1
        queueAllowedAtMs = System.currentTimeMillis() +
            CastAdvancePolicy.queueRetryDelayMs(queueFailures)
    }

    private fun stillPlaying(
        remote: RemoteMediaClient,
        holder: MetadataHolder,
        nextEpisode: com.lagradost.cloudstream3.ui.result.ResultEpisode,
    ): Boolean {
        val current = parseHolder(remote) ?: return false
        val expectedId = holder.episodes.getOrNull(holder.currentEpisodeIndex)?.id
        val actualId = current.episodes.getOrNull(current.currentEpisodeIndex)?.id
        if (expectedId != actualId) return false
        return current.episodes.getOrNull(current.currentEpisodeIndex + 1)?.id == nextEpisode.id
    }

    private fun queueContainsItem(remote: RemoteMediaClient, episodeId: Int): Boolean {
        return try {
            CastAdvancePolicy.isNextQueued(
                episodeId = episodeId,
                trackedEpisodeId = queuedEpisodeId,
                trackedItemId = queuedItemId,
                queueItemIds = remote.mediaQueue.itemIds.toSet(),
            )
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Stable, collision-free item id for an appended episode. Episode ids are already unique per
     * show, so they are used directly when free; otherwise the next unused positive id.
     */
    private fun nextQueueItemId(remote: RemoteMediaClient, episodeId: Int): Int {
        val ids = try {
            remote.mediaQueue.itemIds.toSet()
        } catch (_: Exception) {
            emptySet()
        }
        if (episodeId > 0 && episodeId !in ids) return episodeId
        var candidate = (ids.maxOrNull() ?: 0) + 1
        while (candidate in ids || candidate <= 0) candidate++
        return candidate
    }

    private fun mapPlayerState(state: Int): CastPlayerState = when (state) {
        MediaStatus.PLAYER_STATE_IDLE -> CastPlayerState.IDLE
        MediaStatus.PLAYER_STATE_PLAYING -> CastPlayerState.PLAYING
        MediaStatus.PLAYER_STATE_PAUSED -> CastPlayerState.PAUSED
        MediaStatus.PLAYER_STATE_BUFFERING -> CastPlayerState.BUFFERING
        MediaStatus.PLAYER_STATE_LOADING -> CastPlayerState.LOADING
        else -> CastPlayerState.UNKNOWN
    }

    private fun mapIdleReason(reason: Int): CastIdleReason = when (reason) {
        MediaStatus.IDLE_REASON_FINISHED -> CastIdleReason.FINISHED
        MediaStatus.IDLE_REASON_CANCELED -> CastIdleReason.CANCELED
        MediaStatus.IDLE_REASON_INTERRUPTED -> CastIdleReason.INTERRUPTED
        MediaStatus.IDLE_REASON_ERROR -> CastIdleReason.ERROR
        else -> CastIdleReason.NONE
    }
}


