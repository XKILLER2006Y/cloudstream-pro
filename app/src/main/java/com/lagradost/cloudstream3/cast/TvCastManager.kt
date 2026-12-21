package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.Session
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.MetadataHolder
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.AppContextUtils.isCastApiAvailable
import com.lagradost.cloudstream3.utils.CastHelper
import com.lagradost.cloudstream3.utils.CastHelper.startCast
import com.lagradost.cloudstream3.utils.CastHelper.startLocalCast
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.LocalNetworkPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Google Cast (Chromecast built-in) session manager.
 *
 * Discovery is MediaRouter only, every transport action goes through `RemoteMediaClient`, and the
 * LAN proxy exists because the receiver cannot send headers, cookies or range requests on its own.
 *
 * DLNA/UPnP renderers are gone on purpose: they needed SSDP multicast, NSD, ARP and subnet probing
 * to find, per-vendor SOAP quirks to control, and still failed on most TVs, while this receiver
 * path is the one that is written and tested here. Nothing in this file knows about a renderer.
 */
object TvCastManager {
    private const val TAG = "TvCastManager"

    private data class PendingCastRequest(
        val apiName: String,
        val isMovie: Boolean,
        val title: String?,
        val poster: String?,
        val currentEpisodeIndex: Int,
        val episodes: List<ResultEpisode>,
        val links: List<ExtractorLink>,
        val subtitles: List<SubtitleData>,
        val startIndex: Int,
        val startTimeMs: Long?,
        val knownDurationMs: Long? = null,
        val selectedSubtitleIndex: Int,
        val openRemoteUi: Boolean,
        val isLive: Boolean = false,
        val attemptToken: Long = 0L,
        val localUri: Uri? = null,
        val localName: String? = null,
        val localMedia: CastProxyServer.LocalMedia? = null,
        val localEntry: CastProxyServer.StreamEntry? = null,
    )

    sealed class TvDevice {
        abstract val id: String
        abstract val name: String
        abstract val subtitle: String

        data class Chromecast(
            val routeId: String,
            override val name: String,
            val description: String?,
            val isRecent: Boolean = false,
        ) : TvDevice() {
            override val id: String get() = "cast:$routeId"
            override val subtitle: String
                get() {
                    val base = description?.takeIf { it.isNotBlank() }
                        ?.let { "Google Cast • $it" }
                        ?: "Google Cast • Built-in"
                    return if (isRecent) "Last used • $base" else base
                }
        }
    }

    data class CastStateUi(
        val discoveredDevices: List<TvDevice> = emptyList(),
        val isScanning: Boolean = false,
        val activeDevice: TvDevice? = null,
        val isMediaLoaded: Boolean = false,
        val title: String = "",
        val subtitle: String = "",
        val posterUrl: String? = null,
        val episodeId: Int? = null,
        val isPlaying: Boolean = false,
        val isBuffering: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val links: List<ExtractorLink> = emptyList(),
        val currentLinkIndex: Int = 0,
        val subtitles: List<SubtitleData> = emptyList(),
        val currentSubtitleIndex: Int = -1,
        val volume: Int? = null,
        val hasNext: Boolean = false,
        val errorMessage: String? = null,
        val castStateVersion: Int = 0,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(CastStateUi())
    val state: StateFlow<CastStateUi> = _state.asStateFlow()

    private var appContext: Context? = null
    private var scanJob: Job? = null
    private val scanGeneration = AtomicLong(0L)

    @Volatile
    private var pendingCastWatchdogJob: Job? = null
    private var lastSavedPosMs: Long = 0L
    private var lastSavedAtMs: Long = 0L
    private val pendingActionLock = Any()
    private val castAttemptToken = AtomicLong(0L)
    private val sessionListenerLock = Any()

    @Volatile
    private var autoAdvanceInFlight = false

    @Volatile
    private var pendingCastAction: (() -> Unit)? = null
    private var pendingCastActionToken: Long = 0L
    @Volatile
    private var registeredSessionManager: SessionManager? = null

    private val appSessionListener = object : SessionManagerListener<Session> {
        override fun onSessionStarting(session: Session) = Unit

        override fun onSessionStarted(session: Session, sessionId: String) {
            main {
                CommonActivity.activity?.invalidateOptionsMenu()
                onChromecastSessionStarted()
            }
        }

        override fun onSessionStartFailed(session: Session, error: Int) {
            onChromecastSessionStartFailed()
        }

        override fun onSessionEnding(session: Session) = Unit

        override fun onSessionResumed(session: Session, wasSuspended: Boolean) {
            main {
                CommonActivity.activity?.invalidateOptionsMenu()
                onChromecastSessionStarted()
            }
        }

        override fun onSessionResumeFailed(session: Session, error: Int) = Unit

        override fun onSessionSuspended(session: Session, reason: Int) = Unit

        override fun onSessionEnded(session: Session, error: Int) {
            onChromecastSessionEnded(appContext)
        }

        override fun onSessionResuming(session: Session, sessionId: String) = Unit
    }

    @Volatile
    private var lastCastRequest: PendingCastRequest? = null
    private var activeMediaRouterCallback: MediaRouter.Callback? = null

    /** Last armed online retry for a receiver IDLE_ERROR, kept until the load changes. */
    @Volatile
    private var receiverFailover: CastHelper.CastLoadFailover? = null

    /**
     * True while the latest online cast request still owns the receiver: through probe/load and
     * afterward until it fails, stops, or the receiver advances to another episode. Used to ignore
     * stale receiver errors while a replacement attempt is being prepared.
     */
    @Volatile
    private var receiverRetryPending = false

    @Volatile
    private var lastKnownCastName: String? = null

    @Volatile
    private var pendingChromecastConnectUntilMs: Long = 0L

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            main { block() }
        }
    }

    private fun getActiveCastContext(context: Context?): CastContext? {
        val ctx = context?.applicationContext ?: appContext ?: return null
        if (!ctx.isCastApiAvailable()) return null
        return try {
            CastContext.getSharedInstance(ctx) { it.run() }.takeIf { it.isSuccessful }?.result
        } catch (_: Exception) {
            null
        }
    }

    private fun getCurrentCastSession(context: Context?): CastSession? {
        val session = getActiveCastContext(context)?.sessionManager?.currentCastSession
        return session?.takeIf { it.isConnected }
    }

    /** True once CastContext initialization has completed, so a missing session is authoritative. */
    private fun isCastContextInitialized(context: Context?): Boolean {
        val ctx = context?.applicationContext ?: appContext ?: return false
        if (!ctx.isCastApiAvailable()) return false
        return try {
            CastContext.getSharedInstance(ctx) { it.run() }.isComplete
        } catch (_: Exception) {
            false
        }
    }

    private fun currentCastClient(): RemoteMediaClient? =
        getCurrentCastSession(appContext)?.remoteMediaClient

    /** Current Cast session, exposed for app-wide callers that used to hold a SessionManager. */
    fun currentCastSession(context: Context?): CastSession? = getCurrentCastSession(context)

    /**
     * Registers one app-scoped Cast session listener. The listener must outlive any single
     * Activity so a TV disconnecting while the app is backgrounded still runs session-end cleanup.
     */
    fun ensureCastSessionListener(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (!appCtx.isCastApiAvailable()) return
        try {
            CastContext.getSharedInstance(appCtx) { it.run() }
                .addOnSuccessListener { castCtx ->
                    val sm = castCtx.sessionManager
                    synchronized(sessionListenerLock) {
                        if (registeredSessionManager === sm) return@addOnSuccessListener
                        registeredSessionManager?.let { old ->
                            runCatching { old.removeSessionManagerListener(appSessionListener) }
                        }
                        runCatching {
                            sm.removeSessionManagerListener(appSessionListener)
                            sm.addSessionManagerListener(appSessionListener)
                        }
                        registeredSessionManager = sm
                    }
                }
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering Cast session listener: ${e.message}")
        }
    }

    private fun isChromecastActive(): Boolean =
        _state.value.activeDevice is TvDevice.Chromecast

    private fun clearLastCastRequest(request: PendingCastRequest) {
        if (lastCastRequest?.attemptToken == request.attemptToken) {
            lastCastRequest = null
        }
    }

    private fun supersedePendingCastAction() {
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        synchronized(pendingActionLock) {
            pendingCastAction = null
            pendingCastActionToken = 0L
        }
    }

    private fun rejectCastRequest(ctx: Context, request: PendingCastRequest): Boolean {
        if (!CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
            return false
        }
        clearLastCastRequest(request)
        val message = "Could not open a Cast session. Reconnect to the TV and try again."
        _state.update { it.copy(isBuffering = false, errorMessage = message) }
        main { showToast(message, Toast.LENGTH_LONG) }
        return false
    }

    fun onChromecastSessionStarted() {
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        pendingChromecastConnectUntilMs = 0L
        appContext?.let { ctx ->
            getConnectedDeviceName(ctx)?.let {
                CastDeviceMemory.rememberChromecastName(ctx, it)
                lastKnownCastName = it
            }
            // The monitor owns progress, auto-next and state mirroring for the whole session,
            // so none of it depends on an activity staying alive.
            getCurrentCastSession(ctx)?.let { session ->
                val device = buildChromecastDevice(ctx, session)
                // Resume and re-tap of an already-selected route both land here. Only blank the
                // playback state for a genuinely new session; otherwise the phone UI would lose
                // the current episode until the next receiver status arrives.
                val attached = CastSessionMonitor.isMonitoring(session)
                _state.update {
                    if (attached) {
                        it.copy(activeDevice = device, errorMessage = null)
                    } else {
                        it.copy(
                            activeDevice = device,
                            isMediaLoaded = false,
                            isPlaying = false,
                            isBuffering = false,
                            positionMs = 0L,
                            durationMs = 0L,
                            hasNext = false,
                            errorMessage = null,
                        )
                    }
                }
                CastSessionMonitor.resetErrorState()
                CastSessionMonitor.start(
                    ctx,
                    session,
                    onPatch = { patch -> applyCastPatch(patch) },
                    onItemChanged = { holder -> onCastItemChanged(holder) },
                    onLoadError = { handleReceiverLoadError() },
                )
                // Process/activity recreation while the receiver is already playing: bring the
                // single cast notification (and the Wi-Fi/wake locks the LAN proxy needs) back.
                // A session that is merely connected with no media is left alone.
                if (session.remoteMediaClient?.mediaInfo != null) {
                    CastProxyService.start(ctx)
                }
            }
        }
        _state.update { it.copy(castStateVersion = it.castStateVersion + 1) }
        val (action, pendingToken) = synchronized(pendingActionLock) {
            val pending = pendingCastAction.also { pendingCastAction = null }
            val token = pendingCastActionToken
            pendingCastActionToken = 0L
            pending to token
        }
        if (action == null) return
        if (!CastRequestPolicy.shouldDispatchPending(pendingToken, castAttemptToken.get())) {
            return
        }
        runOnMain { action.invoke() }
    }

    /**
     * Re-attaches the shared state when a Cast session already exists but the process or
     * activity just came up, and reconciles a session that ended while the app was paused.
     * `onSessionResumed` is not replayed to listeners registered after the session was resumed,
     * so the icon and remote state would otherwise stay empty.
     */
    fun reattachChromecastSession(context: Context) {
        appContext = context.applicationContext
        if (!context.isCastApiAvailable()) return
        ensureCastSessionListener(context)
        val session = getCurrentCastSession(context)
        if (session == null) {
            if (CastReconcilePolicy.shouldCleanupMissingSession(
                    contextInitialized = isCastContextInitialized(context),
                    stateThinksCastActive = isChromecastActive() || CastSessionMonitor.isMonitoring(),
                )
            ) {
                onChromecastSessionEnded(context.applicationContext)
            }
            return
        }
        if (CastReconcilePolicy.shouldReattach(
                sessionPresent = true,
                alreadyMonitoring = CastSessionMonitor.isMonitoring(session),
            )
        ) {
            onChromecastSessionStarted()
        }
    }

    fun onChromecastSessionStartFailed() {
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        pendingChromecastConnectUntilMs = 0L
        receiverFailover = null
        receiverRetryPending = false
        notifyChromecastStateChanged()
        val (pendingToken, hadPending) = synchronized(pendingActionLock) {
            val token = pendingCastActionToken
            pendingCastActionToken = 0L
            val had = (pendingCastAction != null).also { pendingCastAction = null }
            token to had
        }
        if (hadPending) {
            if (!CastRequestPolicy.isCurrentRequest(pendingToken, castAttemptToken.get())) return
            lastCastRequest = null
            _state.update {
                it.copy(
                    isBuffering = false,
                    errorMessage = "Could not start the Cast session.",
                )
            }
            showToast(
                "Could not start the Cast session. Connect to the TV again and retry.",
                Toast.LENGTH_LONG,
            )
        }
    }

    fun onChromecastSessionEnded(context: Context?) {
        val ui = _state.value
        if (ui.episodeId != null && ui.positionMs > 0L) {
            // Save from the last snapshot before clearing: the receiver may already have dropped
            // mediaInfo/mediaStatus by the time session end fires.
            saveWatchProgress(ui.episodeId, ui.positionMs, ui.durationMs)
        }
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        pendingChromecastConnectUntilMs = 0L
        synchronized(pendingActionLock) {
            pendingCastAction = null
            pendingCastActionToken = 0L
        }
        // The session is gone, so the per-session request must not survive into a later
        // connection (manual next/source/subtitle actions would otherwise target old media).
        castAttemptToken.incrementAndGet()
        lastCastRequest = null
        receiverFailover = null
        receiverRetryPending = false
        lastSavedPosMs = 0L
        lastSavedAtMs = 0L
        CastSessionMonitor.stop()
        notifyChromecastStateChanged()
        if (_state.value.activeDevice is TvDevice.Chromecast) {
            _state.update {
                it.copy(
                    activeDevice = null,
                    isMediaLoaded = false,
                    isPlaying = false,
                    isBuffering = false,
                    positionMs = 0L,
                    durationMs = 0L,
                    episodeId = null,
                    hasNext = false,
                    volume = null,
                    errorMessage = null,
                )
            }
        }
        // Nothing else is playing once the Cast session is gone, so the proxy that fed the
        // receiver has no reason to keep a socket and a wake lock.
        val ctx = context?.applicationContext ?: appContext
        if (ctx != null) {
            try {
                CastProxyService.stop(ctx)
            } catch (_: Exception) {
            }
        }
        CastProxyServer.stop()
    }

    fun notifyChromecastStateChanged() {
        _state.update { it.copy(castStateVersion = it.castStateVersion + 1) }
    }

    private fun buildChromecastDevice(ctx: Context, session: CastSession): TvDevice.Chromecast {
        val route = try {
            MediaRouter.getInstance(ctx).routes.firstOrNull { it.isSelected }
        } catch (_: Exception) {
            null
        }
        val castDevice = session.castDevice
        val name = route?.name?.takeIf { it.isNotBlank() }
            ?: castDevice?.friendlyName?.takeIf { it.isNotBlank() }
            ?: "Chromecast"
        return TvDevice.Chromecast(
            routeId = route?.id ?: castDevice?.deviceId ?: name,
            name = name,
            description = castDevice?.deviceVersion?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Copies receiver state into the shared UI state. Patch metadata fields are optional: a null
     * means the receiver did not report it, not that the value should be cleared.
     */
    fun applyCastPatch(patch: CastUiPatch) {
        _state.update { current -> CastStateMerge.merge(current, patch) }
    }

    /**
     * Receiver reached IDLE/ERROR after a load was accepted. If the current load still has a
     * mirror/proxy retry left, start it and suppress the generic error patch; otherwise let the
     * failover report the final exhausted error once.
     */
    private fun handleReceiverLoadError(): Boolean {
        val pending = receiverRetryPending
        val failover = receiverFailover
        receiverFailover = null
        if (failover == null) {
            // A probe or load dispatch is still pending: ignore stale receiver status so it
            // cannot overwrite the state while the next attempt is being prepared.
            return pending
        }
        return when (failover.run()) {
            CastFailoverOutcome.RETRYING -> {
                if (receiverRetryPending) {
                    _state.update { it.copy(isBuffering = true, errorMessage = null) }
                }
                true
            }
            CastFailoverOutcome.EXHAUSTED -> true
            CastFailoverOutcome.IGNORED -> true
        }
    }

    /**
     * The receiver moved to another pre-queued item by itself. Re-point the request and the
     * per-episode lists at the item that is actually playing, so manual next/source/subtitle
     * actions after an auto-advance target the current episode instead of the previous one.
     */
    private fun onCastItemChanged(holder: MetadataHolder) {
        if (!isChromecastActive()) return
        val playingEpisode = holder.episodes.getOrNull(holder.currentEpisodeIndex)
        val req = lastCastRequest
        val isLiveNow = currentCastClient()?.mediaInfo?.streamType == MediaInfo.STREAM_TYPE_LIVE
        if (req == null) {
            // Process death reattach: the receiver still holds the custom data, so rebuild the
            // request instead of showing working next/source/subtitle buttons with no target.
            lastCastRequest = PendingCastRequest(
                apiName = holder.apiName,
                isMovie = holder.isMovie,
                title = holder.title,
                poster = holder.poster,
                currentEpisodeIndex = holder.currentEpisodeIndex,
                episodes = holder.episodes,
                links = holder.currentLinks,
                subtitles = holder.currentSubtitles,
                startIndex = 0,
                startTimeMs = 0L,
                knownDurationMs = playingEpisode?.duration?.takeIf { it > 0L },
                selectedSubtitleIndex = -1,
                openRemoteUi = false,
                isLive = isLiveNow,
                attemptToken = castAttemptToken.incrementAndGet(),
            )
        } else {
            val requestEpisode = req.episodes.getOrNull(req.currentEpisodeIndex)
            if (playingEpisode?.id == requestEpisode?.id) return
            lastCastRequest = req.copy(
                currentEpisodeIndex = holder.currentEpisodeIndex,
                episodes = holder.episodes,
                links = holder.currentLinks,
                subtitles = holder.currentSubtitles,
                startIndex = 0,
                startTimeMs = 0L,
                knownDurationMs = playingEpisode?.duration?.takeIf { it > 0L },
                selectedSubtitleIndex = -1,
                localUri = null,
                localName = null,
            )
            // The armed failover closure belongs to the episode we just left; the receiver
            // auto-advanced to a queued item, so never let a later receiver error retry the old
            // episode's mirrors over the item that is actually playing.
            receiverFailover = null
            receiverRetryPending = false
        }
        _state.update {
            it.copy(
                episodeId = playingEpisode?.id,
                subtitles = holder.currentSubtitles,
                currentSubtitleIndex = -1,
                links = holder.currentLinks,
                currentLinkIndex = 0,
                hasNext = holder.episodes.getOrNull(holder.currentEpisodeIndex + 1) != null,
            )
        }
    }

    fun getActiveDeviceId(context: Context?): String? {
        _state.value.activeDevice?.id?.let { return it }
        val ctx = context?.applicationContext ?: appContext ?: return null
        if (!ctx.isCastApiAvailable()) return null
        return try {
            val session = getCurrentCastSession(ctx) ?: return null
            val route = MediaRouter.getInstance(ctx).routes.firstOrNull { it.isSelected }
            if (route != null) {
                "cast:${route.id}"
            } else {
                val name = session.castDevice?.friendlyName?.trim()?.lowercase()
                _state.value.discoveredDevices
                    .filterIsInstance<TvDevice.Chromecast>()
                    .firstOrNull { it.name.trim().lowercase() == name }
                    ?.id
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * True only while a real, connected Cast session is attached. `CastState.CONNECTED` on its
     * own can outlive the session; treating it as connected reroutes Play taps into a cast
     * request that has no session to dispatch to and fails.
     */
    fun isAnyCastConnected(context: Context?): Boolean =
        getCurrentCastSession(context) != null

    fun getConnectedDeviceName(context: Context?): String? {
        val session = getCurrentCastSession(context)
        if (session != null) {
            return session.castDevice?.friendlyName ?: "Chromecast"
        }
        return null
    }

    fun scanDevices(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val host = context as? Activity
        if (host != null && LocalNetworkPermission.isRequiredNow(context) &&
            !LocalNetworkPermission.isGranted(context)
        ) {
            // The proxy the receiver streams from needs ACCESS_LOCAL_NETWORK on API 37, and the
            // scan is the first user action that leads to it. Ask once, here.
            LocalNetworkPermission.ensure(host) { granted ->
                if (granted) {
                    performScan(appCtx)
                } else {
                    val msg = appCtx.getString(R.string.cast_error_local_network_permission)
                    _state.update { it.copy(isScanning = false, errorMessage = msg) }
                    showToast(msg, Toast.LENGTH_LONG)
                }
            }
            return
        }
        performScan(appCtx)
    }

    private suspend fun awaitCastContext(context: Context): CastContext? =
        withContext(Dispatchers.Main.immediate) {
            if (!context.isCastApiAvailable()) return@withContext null
            try {
                val executor = ContextCompat.getMainExecutor(context)
                val task = CastContext.getSharedInstance(context.applicationContext, executor)
                if (task.isComplete) {
                    if (task.isSuccessful) task.result else null
                } else {
                    suspendCancellableCoroutine { cont ->
                        task.addOnCompleteListener(executor) { completed ->
                            if (cont.isActive) {
                                val result = if (completed.isSuccessful) completed.result else null
                                cont.resume(result)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cast context initialization failed: ${e.message}")
                null
            }
        }

    private fun performScan(appCtx: Context) {
        scanJob?.cancel()
        val myGeneration = scanGeneration.incrementAndGet()
        scanJob = scope.launch {
            _state.update { it.copy(isScanning = true, errorMessage = null) }
            try {
                // CastContext.getSharedInstance is asynchronous. Registering the MediaRouter
                // callback or reading routes before it completes returns an empty route list and
                // the scan then stops with "No TVs found" even though the TV is on the same Wi-Fi.
                val castContext = awaitCastContext(appCtx)
                if (castContext == null || scanGeneration.get() != myGeneration) return@launch

                val lastCastName = withContext(Dispatchers.IO) {
                    CastDeviceMemory.lastChromecastName(appCtx)
                }
                lastKnownCastName = lastCastName
                val registered = withContext(Dispatchers.Main.immediate) {
                    if (scanGeneration.get() != myGeneration) false
                    else registerCastRouteScanOnMain(appCtx, myGeneration)
                }
                if (!registered) return@launch

                // Read and publish atomically on the main thread so a route callback cannot
                // interleave between the router read and the state update. The snapshot keeps
                // routes the live callback already reported while the scan was running.
                withContext(Dispatchers.Main.immediate) {
                    if (scanGeneration.get() != myGeneration) return@withContext
                    val routerRoutes = readChromecastRouteEntries(appCtx)
                    val callbackRoutes = _state.value.discoveredDevices
                        .filterIsInstance<TvDevice.Chromecast>()
                        .map { it.toRouteEntry() }
                    val merged = CastDiscoveryPolicy.mergeRoutes(routerRoutes, callbackRoutes, lastCastName)
                        .map { it.toChromecast() }
                    _state.update { it.copy(discoveredDevices = merged) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Device scan failed: ${e.message}")
            } finally {
                if (scanGeneration.get() == myGeneration) {
                    _state.update { it.copy(isScanning = false) }
                }
            }
        }
    }

    /** Cancels an in-flight picker scan so a dismissed sheet stops consuming battery. */
    fun stopScan(context: Context) {
        scanGeneration.incrementAndGet()
        scanJob?.cancel()
        scanJob = null
        _state.update { it.copy(isScanning = false) }
        stopCastRouteScan(context)
    }

    private fun castRouteSelector(): MediaRouteSelector =
        MediaRouteSelector.Builder()
            .addControlCategory(
                CastMediaControlIntent.categoryForCast(
                    CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                )
            )
            .build()

    private fun registerCastRouteScanOnMain(context: Context, generation: Long): Boolean {
        if (!context.isCastApiAvailable()) return false
        return try {
            val selector = castRouteSelector()
            val router = MediaRouter.getInstance(context.applicationContext)
            activeMediaRouterCallback?.let { runCatching { router.removeCallback(it) } }
            val cb = object : MediaRouter.Callback() {
                private fun refresh() {
                    if (scanGeneration.get() == generation) {
                        publishCastRoutes(router, selector)
                    }
                }
                override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            }
            activeMediaRouterCallback = cb
            router.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
            // Routes already known when the callback registers are not guaranteed to be
            // re-delivered as onRouteAdded; publish them now.
            publishCastRoutes(router, selector)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed starting active Cast route scan: ${e.message}")
            false
        }
    }

    fun stopCastRouteScan(context: Context) {
        val cb = activeMediaRouterCallback ?: return
        activeMediaRouterCallback = null
        main {
            try {
                MediaRouter.getInstance(context.applicationContext).removeCallback(cb)
            } catch (_: Exception) {
            }
        }
    }

    /** Publishes the router's current Cast routes, preserving last-used ordering. */
    private fun publishCastRoutes(router: MediaRouter, selector: MediaRouteSelector) {
        val routes = CastDiscoveryPolicy.orderRoutes(
            extractRouteEntries(router, selector),
            lastKnownCastName,
        ).map { it.toChromecast() }
        _state.update { it.copy(discoveredDevices = routes) }
    }

    private fun extractRouteEntries(
        router: MediaRouter,
        selector: MediaRouteSelector,
    ): List<CastRouteEntry> {
        return router.routes
            .filter { route ->
                !route.isDefault && route.isEnabled && route.matchesSelector(selector)
            }
            .map { route ->
                CastRouteEntry(
                    routeId = route.id,
                    name = route.name.orEmpty().ifBlank { "Google Cast TV" },
                    description = route.description,
                )
            }
            .distinctBy { it.name.trim().lowercase() }
    }

    private fun readChromecastRouteEntries(context: Context): List<CastRouteEntry> {
        if (!context.isCastApiAvailable()) return emptyList()
        return try {
            val router = MediaRouter.getInstance(context.applicationContext)
            extractRouteEntries(router, castRouteSelector())
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading Cast routes: ${e.message}")
            emptyList()
        }
    }

    private fun CastRouteEntry.toChromecast(): TvDevice.Chromecast =
        TvDevice.Chromecast(
            routeId = routeId,
            name = name.ifBlank { "Google Cast TV" },
            description = description,
            isRecent = isRecent,
        )

    private fun TvDevice.Chromecast.toRouteEntry(): CastRouteEntry =
        CastRouteEntry(
            routeId = routeId,
            name = name,
            description = description,
            isRecent = isRecent,
        )

    fun connectDevice(context: Context, device: TvDevice): Boolean {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main { connectDevice(appCtx, device) }
            return true
        }
        return when (device) {
            is TvDevice.Chromecast -> {
                pendingChromecastConnectUntilMs =
                    CastConnectionPolicy.connectDeadlineMs(System.currentTimeMillis())
                try {
                    val router = MediaRouter.getInstance(appCtx)
                    val route = router.routes.firstOrNull { it.id == device.routeId }
                    if (route == null) {
                        pendingChromecastConnectUntilMs = 0L
                        showToast("TV route no longer available, refresh scan", Toast.LENGTH_SHORT)
                        return false
                    }
                    val currentSession = getCurrentCastSession(appCtx)
                    if (route.isSelected && currentSession != null) {
                        // Already connected to this Cast TV.
                        pendingChromecastConnectUntilMs = 0L
                        onChromecastSessionStarted()
                        return true
                    }
                    if (route.isSelected && isCastContextInitialized(appCtx)) {
                        // The Cast SDK is ready, this route is selected, yet no session is
                        // attached: the selection is stale. selectRoute() on an already
                        // selected route is a no-op, so reset it before reconnecting. Skip
                        // this while CastContext is still initializing so an active session
                        // is not torn down merely because initialization finished late.
                        runCatching { router.unselect(MediaRouter.UNSELECT_REASON_UNKNOWN) }
                    }
                    router.selectRoute(route)
                    showToast("Connecting to ${device.name}...", Toast.LENGTH_SHORT)
                    true
                } catch (e: Exception) {
                    pendingChromecastConnectUntilMs = 0L
                    Log.w(TAG, "selectRoute failed: ${e.message}")
                    showToast("Failed to connect to ${device.name}", Toast.LENGTH_SHORT)
                    false
                }
            }
        }
    }

    /**
     * Casts a movie/episode to the connected Cast session.
     */
    fun castMedia(
        activity: Activity?,
        apiName: String,
        isMovie: Boolean,
        title: String?,
        poster: String?,
        currentEpisodeIndex: Int,
        episodes: List<ResultEpisode>,
        links: List<ExtractorLink>,
        subtitles: List<SubtitleData>,
        startIndex: Int = 0,
        startTimeMs: Long? = null,
        durationMs: Long? = null,
        selectedSubtitleIndex: Int = -1,
        openRemoteUi: Boolean = true,
        isLive: Boolean = false,
    ): Boolean {
        // Clear any previous attempt's error so callers can tell an early rejection apart from
        // a specific failure reported by the dispatch path below.
        _state.update { it.copy(errorMessage = null) }
        val ctx = activity?.applicationContext ?: appContext ?: return false
        appContext = ctx
        ensureCastSessionListener(ctx)
        if (links.isEmpty()) return false

        val request = PendingCastRequest(
            apiName = apiName,
            isMovie = isMovie,
            title = title,
            poster = poster,
            currentEpisodeIndex = currentEpisodeIndex,
            episodes = episodes,
            links = links,
            subtitles = subtitles,
            startIndex = startIndex,
            startTimeMs = startTimeMs,
            knownDurationMs = durationMs?.takeIf { it > 0L },
            selectedSubtitleIndex = selectedSubtitleIndex,
            openRemoteUi = openRemoteUi,
            isLive = isLive,
            attemptToken = castAttemptToken.incrementAndGet(),
        )
        supersedePendingCastAction()
        val host = activity ?: (ctx as? Activity)
        if (host != null && LocalNetworkPermission.isRequiredNow(ctx) &&
            !LocalNetworkPermission.isGranted(ctx)
        ) {
            LocalNetworkPermission.ensure(host) { granted ->
                if (granted) {
                    dispatchOrQueue(ctx, request)
                } else {
                    if (CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
                        clearLastCastRequest(request)
                        reportUnplayable(ctx, R.string.cast_error_local_network_permission)
                    }
                }
            }
            return true
        }
        return dispatchOrQueue(ctx, request)
    }

    /**
     * Casts a downloaded/local file (content:// or file://) by serving it through the same
     * LAN HTTP proxy used for online mirrors.
     */
    fun castLocalMedia(
        activity: Activity?,
        uri: Uri,
        title: String?,
        poster: String? = null,
        subtitles: List<SubtitleData> = emptyList(),
        startTimeMs: Long? = null,
        durationMs: Long? = null,
        openRemoteUi: Boolean = true,
        selectedSubtitleIndex: Int = -1,
    ): Boolean {
        _state.update { it.copy(errorMessage = null) }
        val ctx = activity?.applicationContext ?: appContext ?: return false
        appContext = ctx
        ensureCastSessionListener(ctx)
        if (uri == Uri.EMPTY) return false

        val request = PendingCastRequest(
            apiName = "",
            isMovie = true,
            title = title,
            poster = poster,
            currentEpisodeIndex = 0,
            episodes = emptyList(),
            links = emptyList(),
            subtitles = subtitles,
            startIndex = 0,
            startTimeMs = startTimeMs,
            knownDurationMs = durationMs?.takeIf { it > 0L },
            selectedSubtitleIndex = selectedSubtitleIndex,
            openRemoteUi = openRemoteUi,
            attemptToken = castAttemptToken.incrementAndGet(),
            localUri = uri,
            localName = title?.takeIf { it.isNotBlank() } ?: "Local video",
        )
        supersedePendingCastAction()
        // ContentResolver queries for SAF/content:// URIs can block; resolve and register the
        // local file off the main thread, then dispatch to the Cast SDK on main.
        fun prepareAndDispatch() {
            scope.launch {
                if (!CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
                    return@launch
                }
                val media = CastProxyServer.describeLocalMedia(ctx, uri)
                val entry = media?.let {
                    CastProxyServer.registerLocalStream(ctx, uri, subtitles, it)
                }
                withContext(Dispatchers.Main.immediate) {
                    // A newer cast request superseded this async local preparation.
                    if (!CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
                        entry?.let { CastProxyServer.removeSession(it.token) }
                        return@withContext
                    }
                    val prepared = request.copy(
                        localMedia = media,
                        localEntry = entry,
                    )
                    dispatchOrQueue(ctx, prepared)
                }
            }
        }
        val host = activity ?: (ctx as? Activity)
        if (host != null && LocalNetworkPermission.isRequiredNow(ctx) &&
            !LocalNetworkPermission.isGranted(ctx)
        ) {
            LocalNetworkPermission.ensure(host) { granted ->
                if (granted) {
                    prepareAndDispatch()
                } else {
                    if (CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
                        clearLastCastRequest(request)
                        reportUnplayable(ctx, R.string.cast_error_local_network_permission)
                    }
                }
            }
            return true
        }
        prepareAndDispatch()
        return true
    }

    private fun dispatchOrQueue(
        ctx: Context,
        request: PendingCastRequest,
    ): Boolean {
        if (!CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
            return false
        }
        val currentSession = getCurrentCastSession(ctx)
        if (currentSession != null) {
            pendingChromecastConnectUntilMs = 0L
            return dispatchChromecastRequest(ctx, currentSession, request)
        }

        // Connecting asynchronously after the picker tap: park the request and fire it when the
        // session actually comes up. The watchdog shares the same deadline as the connection
        // window so slow TVs are not cut off early, and turns a silent failure into a message.
        if (!ctx.isCastApiAvailable()) return rejectCastRequest(ctx, request)
        val castState = getActiveCastContext(ctx)?.castState
        val now = System.currentTimeMillis()
        val deadline = CastConnectionPolicy.queueDeadlineMs(
            nowMs = now,
            connectDeadlineMs = pendingChromecastConnectUntilMs,
            castStateConnecting = castState == CastState.CONNECTING,
        ) ?: return rejectCastRequest(ctx, request)

        val action: () -> Unit = {
            if (CastRequestPolicy.isCurrentRequest(request.attemptToken, castAttemptToken.get())) {
                val liveSession = getCurrentCastSession(ctx)
                if (liveSession != null) {
                    dispatchChromecastRequest(ctx, liveSession, request)
                } else {
                    rejectCastRequest(ctx, request)
                }
            }
        }
        supersedePendingCastAction()
        synchronized(pendingActionLock) {
            pendingCastActionToken = request.attemptToken
            pendingCastAction = action
        }
        // Close the race where the session comes up between the check above and parking the
        // action: onChromecastSessionStarted may already have fired, so accept it here.
        val sessionAfterPark = getCurrentCastSession(ctx)
        if (sessionAfterPark != null) {
            val dispatchNow = synchronized(pendingActionLock) {
                if (pendingCastAction === action) {
                    pendingCastAction = null
                    pendingCastActionToken = 0L
                    true
                } else {
                    false
                }
            }
            if (dispatchNow) {
                pendingCastWatchdogJob?.cancel()
                pendingCastWatchdogJob = null
                pendingChromecastConnectUntilMs = 0L
                return dispatchChromecastRequest(ctx, sessionAfterPark, request)
            }
            // onChromecastSessionStarted already took this action; nothing left to watch.
            return true
        }
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = scope.launch {
            delay(CastConnectionPolicy.watchdogDelayMs(System.currentTimeMillis(), deadline))
            withContext(Dispatchers.Main.immediate) {
                // A session may have come up without the listener callback (for example the
                // activity was paused during the transition). Dispatch it instead of failing.
                if (getCurrentCastSession(ctx) != null) {
                    val stillPending = synchronized(pendingActionLock) {
                        if (pendingCastAction === action) {
                            pendingCastAction = null
                            pendingCastActionToken = 0L
                            true
                        } else {
                            false
                        }
                    }
                    if (!stillPending) return@withContext
                    pendingChromecastConnectUntilMs = 0L
                    action.invoke()
                    return@withContext
                }
                val failedToken = synchronized(pendingActionLock) {
                    if (pendingCastAction === action) {
                        pendingCastAction = null
                        val token = pendingCastActionToken
                        pendingCastActionToken = 0L
                        token
                    } else {
                        -1L
                    }
                }
                if (failedToken == -1L) return@withContext
                val watchdogAction = CastRequestPolicy.watchdogAction(
                    stillPending = true,
                    pendingToken = failedToken,
                    latestToken = castAttemptToken.get(),
                    sessionAvailable = false,
                )
                if (watchdogAction != CastRequestPolicy.WatchdogAction.FAIL) return@withContext
                pendingChromecastConnectUntilMs = 0L
                clearLastCastRequest(request)
                val message = "The TV did not accept the connection. Check it is on and on the same Wi-Fi."
                Log.w(TAG, "Cast session did not come up within the connection window")
                _state.update { it.copy(isBuffering = false, errorMessage = message) }
                showToast(message, Toast.LENGTH_LONG)
            }
        }
        return true
    }

    private fun dispatchChromecastRequest(
        ctx: Context,
        session: CastSession,
        req: PendingCastRequest,
    ): Boolean {
        if (!CastRequestPolicy.isCurrentRequest(req.attemptToken, castAttemptToken.get())) {
            return false
        }
        val localUri = req.localUri
        val isLocalRequest = localUri != null
        // Whether the receiver already has media. A failed replacement must not tear down the
        // proxy/service that is still feeding the previous stream.
        val hadMedia = session.remoteMediaClient?.mediaInfo != null

        // Local media was resolved and registered off the main thread before dispatch. Validate
        // before any side effect: a rejected file must not reset the queue, start a foreground
        // service or blank the current cast UI.
        val localMedia = req.localMedia
        if (localUri != null && localMedia == null) {
            clearLastCastRequest(req)
            reportUnplayable(ctx, R.string.cast_error_local_unreadable)
            return false
        }
        // The Default Media Receiver has no Matroska/AVI/MPEG-PS decoders. Fail here with a
        // clear reason instead of letting the TV time out on it.
        if (localMedia != null &&
            CastCodecs.chromecastSupport(localMedia.extension, localMedia.mimeType) == false
        ) {
            clearLastCastRequest(req)
            req.localEntry?.let { CastProxyServer.removeSession(it.token) }
            reportUnplayable(ctx, R.string.cast_error_local_unsupported)
            return false
        }
        val localEntry = req.localEntry
        if (localUri != null && localEntry == null) {
            clearLastCastRequest(req)
            val message = if (localMedia != null && CastProxyServer.isLocalPlaylist(localMedia.extension)) {
                R.string.cast_error_local_playlist
            } else {
                R.string.cast_error_local_unreadable
            }
            reportUnplayable(ctx, message)
            return false
        }

        // Validation passed: this request is now the accepted session target.
        lastCastRequest = req
        CastSessionMonitor.onNewCastLoad()
        // One foreground notification for every Cast session: the SDK's own notification is
        // disabled in CastOptionsProvider, and this service also holds the Wi-Fi/wake locks the
        // LAN proxy needs while the screen is off.
        CastProxyService.start(ctx)
        val requestEpisode = req.episodes.getOrNull(req.currentEpisodeIndex)
        _state.update {
            it.copy(
                isBuffering = true,
                errorMessage = null,
                title = if (isLocalRequest) {
                    req.localName ?: req.title ?: ""
                } else {
                    buildMediaTitle(req.isMovie, req.title, requestEpisode)
                },
                subtitles = req.subtitles,
                currentSubtitleIndex = req.selectedSubtitleIndex,
                links = if (isLocalRequest) emptyList() else req.links,
                currentLinkIndex = req.startIndex,
                hasNext = !isLocalRequest && !req.isMovie &&
                    req.episodes.getOrNull(req.currentEpisodeIndex + 1) != null,
            )
        }
        if (localUri != null) {
            receiverFailover = null
            receiverRetryPending = false
            val entry = localEntry ?: return false
            val start = {
                session.startLocalCast(
                    context = ctx,
                    entry = entry,
                    title = req.localName ?: req.title,
                    poster = req.poster,
                    startTime = req.startTimeMs,
                    selectedSubtitleIndex = req.selectedSubtitleIndex,
                    durationMs = req.knownDurationMs,
                    onFailure = { reportUnplayable(ctx, R.string.cast_error_no_format) },
                )
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!start()) {
                    if (castAttemptToken.get() == req.attemptToken) {
                        clearLastCastRequest(req)
                        cleanupFailedCast(ctx, entry, hadMedia)
                        reportUnplayable(ctx, R.string.cast_error_no_format)
                    }
                    return false
                }
                return true
            }
            main {
                if (!start() && castAttemptToken.get() == req.attemptToken) {
                    clearLastCastRequest(req)
                    cleanupFailedCast(ctx, entry, hadMedia)
                    reportUnplayable(ctx, R.string.cast_error_no_format)
                }
            }
            return true
        }

        val isCurrentAttempt = { castAttemptToken.get() == req.attemptToken }
        fun startOnlineOnMain(): Boolean {
            if (!isCurrentAttempt()) return false
            receiverFailover = null
            receiverRetryPending = true
            val ok = session.startCast(
                apiName = req.apiName,
                isMovie = req.isMovie,
                title = req.title,
                poster = req.poster,
                currentEpisodeIndex = req.currentEpisodeIndex,
                episodes = req.episodes,
                currentLinks = req.links,
                subtitles = req.subtitles,
                startIndex = req.startIndex,
                startTime = req.startTimeMs,
                selectedSubtitleIndex = req.selectedSubtitleIndex,
                isLive = req.isLive,
                knownDurationMs = req.knownDurationMs,
                isCurrentAttempt = isCurrentAttempt,
                onFailoverReady = { failover ->
                    if (isCurrentAttempt()) receiverFailover = failover
                },
                onAllLinksFailed = {
                    if (isCurrentAttempt()) {
                        clearLastCastRequest(req)
                        receiverFailover = null
                        receiverRetryPending = false
                        cleanupFailedCast(ctx, null, hadMedia)
                        reportUnplayable(ctx, R.string.cast_error_no_more_sources)
                    } else {
                        false
                    }
                },
            )
            if (!ok && isCurrentAttempt()) {
                clearLastCastRequest(req)
                receiverFailover = null
                receiverRetryPending = false
                cleanupFailedCast(ctx, null, hadMedia)
                reportUnplayable(ctx, R.string.cast_error_no_more_sources)
            }
            return ok
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return startOnlineOnMain()
        }
        main { startOnlineOnMain() }
        return true
    }

    /**
     * Removes the failed local registration and, when this was the only cast, the foreground
     * service and LAN proxy that were started for it.
     */
    private fun cleanupFailedCast(
        ctx: Context,
        localEntry: CastProxyServer.StreamEntry?,
        hadMedia: Boolean,
    ) {
        localEntry?.let { CastProxyServer.removeSession(it.token) }
        if (hadMedia) return
        try {
            CastProxyService.stop(ctx)
        } catch (_: Exception) {
        }
        CastProxyServer.stop()
    }

    /**
     * Ends a failed load with one message instead of leaving the picker spinning. Returns true so
     * [CastHelper] does not stack a second toast on top of it.
     */
    private fun reportUnplayable(ctx: Context, messageRes: Int): Boolean {
        val msg = ctx.getString(messageRes)
        _state.update { it.copy(isBuffering = false, errorMessage = msg) }
        main { showToast(msg, Toast.LENGTH_LONG) }
        return true
    }

    fun togglePlayPause() {
        val castClient = currentCastClient()
        if (castClient != null && isChromecastActive()) {
            val wasPlaying = _state.value.isPlaying
            castClient.togglePlayback()
            _state.update { it.copy(isPlaying = !wasPlaying) }
        }
    }

    fun seekBy(deltaMs: Long) {
        val ui = _state.value
        val maxDur = ui.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (ui.positionMs + deltaMs).coerceIn(0L, maxDur)
        seekTo(target)
    }

    fun seekTo(positionMs: Long) {
        val ui = _state.value
        val maxDuration = ui.durationMs.takeIf { it > 0L }
        val clamped = if (maxDuration != null) {
            positionMs.coerceIn(0L, maxDuration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        val castClient = currentCastClient()
        if (castClient != null && isChromecastActive()) {
            _state.update { it.copy(positionMs = clamped) }
            main {
                val seekOptions = MediaSeekOptions.Builder()
                    .setPosition(clamped)
                    .build()
                CastHelper.awaitLinks(castClient.seek(seekOptions)) {
                    Log.w(TAG, "Cast seek failed at $clamped")
                }
            }
        }
    }

    fun switchLink(index: Int) {
        val ui = _state.value
        val ctx = appContext ?: return
        val castRequest = lastCastRequest ?: return
        if (!isChromecastActive()) return
        if (index !in castRequest.links.indices) return
        val next = castRequest.copy(
            startIndex = index,
            startTimeMs = ui.positionMs.coerceAtLeast(0L),
            selectedSubtitleIndex = ui.currentSubtitleIndex,
            openRemoteUi = false,
            attemptToken = castAttemptToken.incrementAndGet(),
        )
        // The displayed link index is changing, so the previously accepted request no longer
        // matches the UI; reject it here and only restore lastCastRequest after acceptance.
        clearLastCastRequest(castRequest)
        _state.update {
            it.copy(currentLinkIndex = index, isBuffering = true, errorMessage = null)
        }
        main {
            val session = getCurrentCastSession(ctx)
            if (session == null) {
                if (CastRequestPolicy.isCurrentRequest(next.attemptToken, castAttemptToken.get())) {
                    clearLastCastRequest(next)
                    reportUnplayable(ctx, R.string.cast_error_no_more_sources)
                }
                return@main
            }
            dispatchChromecastRequest(ctx, session, next)
        }
    }

    fun switchSubtitle(subIndex: Int) {
        val ui = _state.value
        val normalized = if (subIndex in ui.subtitles.indices) subIndex else -1
        val castClient = currentCastClient()
        if (castClient != null && isChromecastActive()) {
            val plan = CastTrackPlan.build(ui.subtitles, normalized) { "" }
            val ids = plan.activeTrackId?.let { longArrayOf(it) } ?: longArrayOf()
            _state.update { it.copy(currentSubtitleIndex = normalized) }
            main {
                CastHelper.awaitLinks(castClient.setActiveMediaTracks(ids)) {
                    Log.w(TAG, "Cast subtitle switch failed for index $normalized")
                }
            }
        }
    }

    fun adjustVolume(delta: Int) {
        val castClient = currentCastClient()
        if (castClient != null && isChromecastActive()) {
            val current = _state.value.volume ?: 50
            val next = (current + delta).coerceIn(0, 100)
            _state.update { it.copy(volume = next) }
            main {
                runCatching { castClient.setStreamVolume(next / 100.0) }
                    .onFailure { Log.w(TAG, "Cast volume change failed: ${it.message}") }
            }
        }
    }

    fun stopAndDisconnect(context: Context) {
        CastSessionMonitor.stop()
        // Save and clear while the state still describes the episode that is playing; ending the
        // session first would zero the position and lose the resume point.
        resetSessionState(context)
        disconnectChromecastOnly(context)
    }

    /**
     * Clears everything a session owns: the pending action, the watchdog, the proxy, and the UI
     * state the notification and the remote read from.
     */
    private fun resetSessionState(context: Context) {
        val ui = _state.value
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        synchronized(pendingActionLock) {
            pendingCastAction = null
            pendingCastActionToken = 0L
        }
        if (ui.episodeId != null && ui.positionMs > 0L) {
            // Save before clearing the request so the current/next episode pair is still known.
            saveWatchProgress(ui.episodeId, ui.positionMs, ui.durationMs)
        }
        castAttemptToken.incrementAndGet()
        lastCastRequest = null
        receiverFailover = null
        receiverRetryPending = false
        lastSavedPosMs = 0L
        lastSavedAtMs = 0L
        try {
            CastProxyService.stop(context.applicationContext)
        } catch (_: Exception) {
        }
        CastProxyServer.stop()
        _state.update {
            it.copy(
                activeDevice = null,
                isMediaLoaded = false,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                episodeId = null,
                hasNext = false,
                volume = null,
                errorMessage = null,
            )
        }
    }

    private fun disconnectChromecastOnly(context: Context) {
        if (!context.isCastApiAvailable()) return
        runOnMain {
            try {
                val task = CastContext.getSharedInstance(context.applicationContext) { it.run() }
                if (task.isSuccessful) {
                    val castCtx = task.result
                    if (castCtx?.castState == CastState.CONNECTED || castCtx?.castState == CastState.CONNECTING) {
                        castCtx.sessionManager.endCurrentSession(true)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun resolveEpisodeLinks(
        episode: ResultEpisode,
    ): Pair<List<ExtractorLink>, List<SubtitleData>>? = CastLinkResolver.resolve(episode)

    /**
     * Manual "next episode" from the remote/notification. Uses the same guarded path as
     * end-of-episode autoplay so a double tap cannot start two loads.
     */
    fun playNextEpisode() {
        val req = lastCastRequest ?: return
        if (req.localUri != null || req.isMovie) return
        if (req.episodes.getOrNull(req.currentEpisodeIndex + 1) == null) return
        autoAdvanceNextEpisode()
    }

    private fun autoAdvanceNextEpisode() {
        if (autoAdvanceInFlight) return
        val req = lastCastRequest ?: return
        if (req.localUri != null || req.isMovie) return
        val nextIndex = req.currentEpisodeIndex + 1
        val nextEpisode = req.episodes.getOrNull(nextIndex) ?: return
        val ctx = appContext ?: return
        if (!isChromecastActive()) return

        autoAdvanceInFlight = true
        scope.launch {
            try {
                val resolved = resolveEpisodeLinks(nextEpisode)
                if (resolved == null || resolved.first.isEmpty()) {
                    Log.w(TAG, "No playable next-episode sources for ${nextEpisode.name}")
                    val msg = ctx.getString(R.string.cast_error_next_no_sources)
                    main { showToast(msg, Toast.LENGTH_LONG) }
                    return@launch
                }
                val (sortedLinks, sortedSubs) = resolved
                withContext(Dispatchers.Main.immediate) {
                    if (lastCastRequest != req) return@withContext
                    if (!isChromecastActive()) return@withContext

                    val nextRequest = req.copy(
                        currentEpisodeIndex = nextIndex,
                        links = sortedLinks,
                        subtitles = sortedSubs,
                        startIndex = 0,
                        startTimeMs = 0L,
                        knownDurationMs = nextEpisode.duration.takeIf { it > 0L },
                        selectedSubtitleIndex = -1,
                        openRemoteUi = false,
                        localUri = null,
                        localName = null,
                        localMedia = null,
                        localEntry = null,
                        attemptToken = castAttemptToken.incrementAndGet(),
                    )
                    _state.update { it.copy(errorMessage = null) }
                    dispatchOrQueue(ctx, nextRequest)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Next-episode auto-advance failed: ${e.message}")
            } finally {
                autoAdvanceInFlight = false
            }
        }
    }

    private fun saveWatchProgress(episodeId: Int?, posMs: Long, durMs: Long) {
        val epId = episodeId ?: return
        if (posMs <= 0L) return
        // Resolve by id, not by the mutable request index: auto-advance may replace the request
        // while this snapshot still describes the episode that just finished.
        val (currentEpisode, nextEpisode) = CastEpisodeResolver.progressPair(
            lastCastRequest?.episodes.orEmpty(),
            epId,
        )
        // The receiver may never publish a duration. Fall back to the duration the player or
        // the watch history already knows so progress is still saved and resume still works.
        val effectiveDuration = durMs.takeIf { it > 0L }
            ?: currentEpisode?.duration?.takeIf { it > 0L }
            ?: lastCastRequest?.knownDurationMs?.takeIf { it > 0L }
            ?: return
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(posMs - lastSavedPosMs) < 1500L && now - lastSavedAtMs < 3000L) return
        lastSavedPosMs = posMs
        lastSavedAtMs = now
        DataStoreHelper.setViewPosAndResume(epId, posMs, effectiveDuration, currentEpisode, nextEpisode)
    }

    fun launchControllerActivity(context: Context) {
        val intent = Intent(context, TvCastControllerActivity::class.java).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
    }

    private fun buildMediaTitle(isMovie: Boolean, title: String?, ep: ResultEpisode?): String {
        val base = title?.takeIf { it.isNotBlank() } ?: ep?.headerName ?: "Movie"
        if (isMovie || ep == null) return base
        val epLabel = if (ep.season != null) "S${ep.season} E${ep.episode}" else "E${ep.episode}"
        val epName = ep.name?.takeIf { it.isNotBlank() }?.let { " - $it" }.orEmpty()
        return "$base • $epLabel$epName"
    }
}
