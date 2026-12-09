package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.ui.MetadataHolder
import com.lagradost.cloudstream3.ui.player.LOADTYPE_CHROMECAST
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.getRealPosition
import com.lagradost.cloudstream3.utils.AppContextUtils.isCastApiAvailable
import com.lagradost.cloudstream3.utils.AppContextUtils.isConnectedToChromecast
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.CastHelper.startCast
import com.lagradost.cloudstream3.utils.CastHelper.startLocalCast
import com.lagradost.cloudstream3.utils.CastHelper
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.LocalNetworkPermission
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Unified TV casting manager supporting zero-app Wi-Fi streaming over:
 * 1. DLNA / UPnP MediaRenderer (native TV player: MKV, HEVC 10-bit, AC3/EAC3, native TV remote)
 * 2. Google Cast (Chromecast built-in / Android TV / Google TV)
 */
object TvCastManager {
    private const val TAG = "TvCastManager"
    private const val CAPABILITY_RETRY_MS = 60_000L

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
    )

    private data class PrefetchedNext(
        val episodeIndex: Int,
        val links: List<ExtractorLink>,
        val subtitles: List<SubtitleData>,
    )

    sealed class TvDevice {
        abstract val id: String
        abstract val name: String
        abstract val subtitle: String

        data class Dlna(
            val device: DlnaCastEngine.DlnaDevice,
            val isRecent: Boolean = false,
        ) : TvDevice() {
            override val id: String get() = "dlna:${device.udn}"
            override val name: String get() = device.friendlyName
            override val subtitle: String
                get() {
                    val model = device.modelName.takeIf { it.isNotBlank() && !it.equals(device.friendlyName, true) }
                    val detail = listOfNotNull(model, device.host.takeIf { it.isNotBlank() }).joinToString(" • ")
                    val mode = if (isRecent) "Last used • Native player" else "Other TVs • Native player"
                    return if (detail.isNotBlank()) {
                        "$mode ($detail)"
                    } else {
                        mode
                    }
                }
        }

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
    ) {
        val isDlnaConnected: Boolean get() = activeDevice is TvDevice.Dlna
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(CastStateUi())
    val state: StateFlow<CastStateUi> = _state.asStateFlow()

    private var appContext: Context? = null
    private var pollJob: Job? = null
    private var scanJob: Job? = null
    private val scanGeneration = AtomicLong(0L)
    private var loadJob: Job? = null
    private var stopJob: Job? = null
    private var pendingCastWatchdogJob: Job? = null
    private var lastSavedPosMs: Long = 0L
    private var lastSavedAtMs: Long = 0L
    private val pendingActionLock = Any()
    private val loadGeneration = AtomicLong(0L)
    private val castAttemptToken = AtomicLong(0L)
    private val capabilityCache = ConcurrentHashMap<String, DlnaCapabilities.Profile?>()
    private val capabilityRetryAfterMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var activeEntry: CastProxyServer.StreamEntry? = null

    @Volatile
    private var activeLocalEntry: CastProxyServer.StreamEntry? = null

    @Volatile
    private var autoAdvanceHandled = false

    @Volatile
    private var autoAdvanceInFlight = false

    @Volatile
    private var hasPlayedSinceLoad = false

    @Volatile
    private var lastPollPositionMs = 0L

    @Volatile
    private var nearEndPlayingPolls = 0

    @Volatile
    private var prefetchedNext: PrefetchedNext? = null

    @Volatile
    private var prefetchAttemptedIndex = -1

    private var prefetchJob: Job? = null

    @Volatile
    private var frozenRecoveryUsed = false

    @Volatile
    private var frozenZeroSinceMs = 0L

    @Volatile
    private var frozenRecoveryInFlight = false

    @Volatile
    private var pendingCastAction: (() -> Unit)? = null

    @Volatile
    private var lastCastRequest: PendingCastRequest? = null
    private var activeMediaRouterCallback: MediaRouter.Callback? = null

    @Volatile
    private var lastDlnaDevices: List<TvDevice.Dlna> = emptyList()

    @Volatile
    private var pendingChromecastConnectUntilMs: Long = 0L

    @Volatile
    private var pendingChromecastRouteName: String? = null

    @Volatile
    private var isInitialSeekPending: Boolean = false

    @Volatile
    private var isLoadingMedia: Boolean = false

    @Volatile
    private var suppressPositionPollUntilMs: Long = 0L

    @Volatile
    private var lastChromecastDisconnectAtMs: Long = 0L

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

    private fun currentCastClient(): RemoteMediaClient? =
        getCurrentCastSession(appContext)?.remoteMediaClient

    private fun isChromecastActive(): Boolean =
        _state.value.activeDevice is TvDevice.Chromecast

    fun onChromecastSessionStarted() {
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        pendingChromecastConnectUntilMs = 0L
        appContext?.let { ctx ->
            // The cast session can also start from the system route picker. If this phone was
            // driving a DLNA renderer, stop it first or two sessions fight over the TV.
            if (isDlnaConnected()) stopDlnaOnly(ctx)
            getConnectedDeviceName(ctx)?.let { CastDeviceMemory.rememberChromecastName(ctx, it) }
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
        val action = synchronized(pendingActionLock) {
            pendingCastAction.also { pendingCastAction = null }
        } ?: return
        runOnMain { action.invoke() }
    }

    /**
     * Re-attaches the shared state when a Cast session already exists but the process or
     * activity just came up. `onSessionResumed` is not replayed to listeners registered after
     * the session was resumed, so the icon and remote state would otherwise stay empty.
     */
    fun reattachChromecastSession(context: Context) {
        appContext = context.applicationContext
        if (!context.isCastApiAvailable()) return
        val session = getCurrentCastSession(context) ?: return
        if (CastSessionMonitor.isMonitoring(session)) return
        onChromecastSessionStarted()
    }

    fun onChromecastSessionStartFailed() {
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        pendingChromecastConnectUntilMs = 0L
        notifyChromecastStateChanged()
        val hadPending = synchronized(pendingActionLock) {
            (pendingCastAction != null).also { pendingCastAction = null }
        }
        if (hadPending) {
            fallbackChromecastToDlna()
        }
    }

    fun onChromecastSessionEnded(context: Context?) {
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        pendingChromecastConnectUntilMs = 0L
        synchronized(pendingActionLock) { pendingCastAction = null }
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
        if (!isDlnaConnected()) {
            val ctx = context?.applicationContext ?: appContext
            if (ctx != null) {
                try {
                    CastProxyService.stop(ctx)
                } catch (_: Exception) {
                }
            }
            CastProxyServer.stop()
        }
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
        if (_state.value.activeDevice is TvDevice.Dlna) return
        _state.update { current -> CastStateMerge.merge(current, patch) }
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
        val isLiveNow = currentCastClient()?.mediaInfo?.streamType ==
            com.google.android.gms.cast.MediaInfo.STREAM_TYPE_LIVE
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

    fun isDlnaConnected(): Boolean = _state.value.activeDevice is TvDevice.Dlna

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

    fun isAnyCastConnected(context: Context?): Boolean {
        if (isDlnaConnected()) return true
        return getCurrentCastSession(context) != null || context?.isConnectedToChromecast() == true
    }

    fun getConnectedDeviceName(context: Context?): String? {
        val dlna = _state.value.activeDevice as? TvDevice.Dlna
        if (dlna != null) return dlna.name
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
            LocalNetworkPermission.ensure(host) { performScan(appCtx) }
            return
        }
        performScan(appCtx)
    }

    private fun performScan(appCtx: Context) {
        startCastRouteScan(appCtx)
        // Surface the last successful TV immediately; a full scan can take several seconds.
        val remembered = CastDeviceMemory.lastDlna(appCtx)
        if (remembered != null) {
            val recent = TvDevice.Dlna(remembered.toDevice(), isRecent = true)
            _state.update { current ->
                current.copy(
                    discoveredDevices = listOf(recent) +
                        current.discoveredDevices.filterNot { it.id == recent.id },
                )
            }
        }
        scanJob?.cancel()
        val myGeneration = scanGeneration.incrementAndGet()
        scanJob = scope.launch {
            _state.update { it.copy(isScanning = true, errorMessage = null) }
            try {
                val discovered = DlnaCastEngine.discoverDevices(appCtx).map { TvDevice.Dlna(it) }
                val dlnaDevices = withRecentDlna(appCtx, discovered)
                lastDlnaDevices = dlnaDevices
                val castRoutes = readChromecastRoutes(appCtx)
                val lastCastName = CastDeviceMemory.lastChromecastName(appCtx)
                val orderedRoutes = if (lastCastName.isNullOrBlank()) {
                    castRoutes
                } else {
                    castRoutes
                        .map { route ->
                            if (route.name.equals(lastCastName, ignoreCase = true)) {
                                route.copy(isRecent = true)
                            } else {
                                route
                            }
                        }
                        .sortedByDescending { it.isRecent }
                }
                // The live router callback may have found a Cast route before this scan finished.
                // Keep those so a slow/empty DLNA pass cannot hide the TV from the picker.
                val callbackRoutes = _state.value.discoveredDevices
                    .filterIsInstance<TvDevice.Chromecast>()
                val allRoutes = (orderedRoutes + callbackRoutes)
                    .distinctBy { it.routeId }
                val merged = dlnaDevices + allRoutes

                if (scanGeneration.get() == myGeneration) {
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

    private fun withRecentDlna(
        context: Context,
        discovered: List<TvDevice.Dlna>,
    ): List<TvDevice.Dlna> {
        val remembered = CastDeviceMemory.lastDlna(context) ?: return discovered
        val liveMatch = discovered.firstOrNull { it.device.udn == remembered.udn }
        if (liveMatch != null) {
            return listOf(liveMatch.copy(isRecent = true)) +
                discovered.filterNot { it.device.udn == remembered.udn }
        }
        val recent = TvDevice.Dlna(remembered.toDevice(), isRecent = true)
        return listOf(recent) + discovered
    }

    private fun startCastRouteScan(context: Context) {
        if (!context.isCastApiAvailable()) return
        main {
            try {
                // Ensure CastContext is initialized so CastMediaRouteProvider is registered
                CastContext.getSharedInstance(context) { it.run() }
                val selector = MediaRouteSelector.Builder()
                    .addControlCategory(
                        CastMediaControlIntent.categoryForCast(
                            CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                        )
                    )
                    .build()
                val router = MediaRouter.getInstance(context)
                activeMediaRouterCallback?.let { router.removeCallback(it) }
                val cb = object : MediaRouter.Callback() {
                    private fun refresh() = publishCastRoutes(router, selector)
                    override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                    override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                    override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                }
                activeMediaRouterCallback = cb
                router.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
                // Routes already known when the callback registers are not guaranteed to be
                // re-delivered as onRouteAdded; publish them now so the TV appears immediately
                // instead of waiting for a route change.
                publishCastRoutes(router, selector)
            } catch (e: Exception) {
                Log.w(TAG, "Failed starting active Cast route scan: ${e.message}")
            }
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

    /** Publishes the router's current Cast routes while preserving already-discovered DLNA ones. */
    private fun publishCastRoutes(router: MediaRouter, selector: MediaRouteSelector) {
        val routes = extractRoutes(router, selector)
        val dlna = _state.value.discoveredDevices.filterIsInstance<TvDevice.Dlna>()
        _state.update { it.copy(discoveredDevices = dlna + routes) }
    }

    private fun extractRoutes(router: MediaRouter, selector: MediaRouteSelector): List<TvDevice.Chromecast> {        return router.routes
            .filter { route ->
                !route.isDefault && route.isEnabled && route.matchesSelector(selector)
            }
            .map { route ->
                TvDevice.Chromecast(
                    routeId = route.id,
                    name = route.name.orEmpty().ifBlank { "Google Cast TV" },
                    description = route.description,
                )
            }
            .distinctBy { it.name.trim().lowercase() }
    }

    private suspend fun readChromecastRoutes(context: Context): List<TvDevice.Chromecast> =
        withContext(Dispatchers.Main) {
            if (!context.isCastApiAvailable()) return@withContext emptyList()
            try {
                val selector = MediaRouteSelector.Builder()
                    .addControlCategory(
                        CastMediaControlIntent.categoryForCast(
                            CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                        )
                    )
                    .build()
                val router = MediaRouter.getInstance(context.applicationContext)
                extractRoutes(router, selector)
            } catch (e: Exception) {
                Log.w(TAG, "Failed reading Cast routes: ${e.message}")
                emptyList()
            }
        }

    fun connectDevice(context: Context, device: TvDevice) {
        val appCtx = context.applicationContext
        appContext = appCtx
        when (device) {
            is TvDevice.Dlna -> {
                pendingCastWatchdogJob?.cancel()
                pendingCastWatchdogJob = null
                pendingCastAction = null
                pendingChromecastConnectUntilMs = 0L
                pendingChromecastRouteName = null
                if (getCurrentCastSession(appCtx) != null) {
                    lastChromecastDisconnectAtMs = System.currentTimeMillis()
                }
                disconnectChromecastOnly(appCtx)

                val previous = (_state.value.activeDevice as? TvDevice.Dlna)?.device
                val deviceChanged = previous == null || previous.udn != device.device.udn
                if (deviceChanged) {
                    // A load started for the old renderer must not keep writing state or SOAP
                    // commands for the TV the user just switched away from.
                    loadGeneration.incrementAndGet()
                    loadJob?.cancel()
                    loadJob = null
                    pollJob?.cancel()
                    pollJob = null
                    isLoadingMedia = false
                    isInitialSeekPending = false
                    autoAdvanceHandled = false
                    autoAdvanceInFlight = false
                    hasPlayedSinceLoad = false
                    lastPollPositionMs = 0L
                    nearEndPlayingPolls = 0
                    frozenRecoveryUsed = false
                    frozenZeroSinceMs = 0L
                    frozenRecoveryInFlight = false
                    suppressPositionPollUntilMs = 0L
                    lastSavedPosMs = 0L
                    lastSavedAtMs = 0L
                    resetPrefetchState()
                    if (previous != null) {
                        stopJob?.cancel()
                        stopJob = scope.launch { DlnaCastEngine.stop(previous) }
                    }
                }

                _state.update {
                    it.copy(
                        activeDevice = device,
                        isMediaLoaded = if (deviceChanged) false else it.isMediaLoaded,
                        isPlaying = if (deviceChanged) false else it.isPlaying,
                        isBuffering = false,
                        positionMs = if (deviceChanged) 0L else it.positionMs,
                        durationMs = if (deviceChanged) 0L else it.durationMs,
                        episodeId = if (deviceChanged) null else it.episodeId,
                        hasNext = if (deviceChanged) false else it.hasNext,
                        volume = null,
                        errorMessage = null,
                    )
                }
                startDlnaPolling()
                showToast("Connected to ${device.name} (DLNA)", Toast.LENGTH_SHORT)
            }

            is TvDevice.Chromecast -> {
                stopDlnaOnly(appCtx)
                pendingChromecastRouteName = device.name
                pendingChromecastConnectUntilMs = System.currentTimeMillis() + 8_000L
                runOnMain {
                    try {
                        val router = MediaRouter.getInstance(appCtx)
                        val route = router.routes.firstOrNull { it.id == device.routeId }
                        if (route != null) {
                            if (route.isSelected && getCurrentCastSession(appCtx) != null) {
                                // Already connected to this Cast TV
                                pendingChromecastConnectUntilMs = 0L
                                onChromecastSessionStarted()
                            } else {
                                router.selectRoute(route)
                                showToast("Connecting to ${device.name}...", Toast.LENGTH_SHORT)
                            }
                        } else {
                            pendingChromecastConnectUntilMs = 0L
                            showToast("TV route no longer available, refresh scan", Toast.LENGTH_SHORT)
                        }
                    } catch (e: Exception) {
                        pendingChromecastConnectUntilMs = 0L
                        Log.w(TAG, "selectRoute failed: ${e.message}")
                        showToast("Failed to connect to ${device.name}", Toast.LENGTH_SHORT)
                    }
                }
            }
        }
    }

    /**
     * Casts a movie/episode to whichever TV session is active (DLNA or Google Cast).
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
        val ctx = activity?.applicationContext ?: appContext ?: return false
        appContext = ctx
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
        lastCastRequest = request
        activeLocalEntry = null
        resetPrefetchState()
        val host = activity ?: (ctx as? Activity)
        if (host != null && LocalNetworkPermission.isRequiredNow(ctx) &&
            !LocalNetworkPermission.isGranted(ctx)
        ) {
            LocalNetworkPermission.ensure(host) {
                dispatchOrQueue(ctx, activity ?: ctx, request)
            }
            return true
        }
        return dispatchOrQueue(ctx, activity ?: ctx, request)
    }

    /**
     * Casts a downloaded/local file (content:// or file://) by serving it through the same
     * LAN HTTP proxy used for online mirrors. Works on both DLNA and Google Cast.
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
        val ctx = activity?.applicationContext ?: appContext ?: return false
        appContext = ctx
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
        lastCastRequest = request
        activeLocalEntry = null
        resetPrefetchState()
        val host = activity ?: (ctx as? Activity)
        if (host != null && LocalNetworkPermission.isRequiredNow(ctx) &&
            !LocalNetworkPermission.isGranted(ctx)
        ) {
            LocalNetworkPermission.ensure(host) {
                dispatchOrQueue(ctx, activity ?: ctx, request)
            }
            return true
        }
        return dispatchOrQueue(ctx, activity ?: ctx, request)
    }

    private fun resetPrefetchState() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchedNext = null
        prefetchAttemptedIndex = -1
        nearEndPlayingPolls = 0
    }

    private fun dispatchOrQueue(
        ctx: Context,
        launchContext: Context,
        request: PendingCastRequest,
    ): Boolean {
        val dlnaDevice = (_state.value.activeDevice as? TvDevice.Dlna)?.device
        if (dlnaDevice != null) {
            return startDlnaRequest(ctx, launchContext, dlnaDevice, request)
        }

        // Google Cast path: connected right now OR connecting asynchronously after picker tap
        val currentSession = getCurrentCastSession(ctx)
        if (currentSession != null) {
            pendingChromecastConnectUntilMs = 0L
            return dispatchChromecastRequest(ctx, currentSession, request)
        }

        val castState = getActiveCastContext(ctx)?.castState
        val isConnecting = castState == CastState.CONNECTING ||
            System.currentTimeMillis() < pendingChromecastConnectUntilMs
        if (ctx.isCastApiAvailable() && isConnecting) {
            synchronized(pendingActionLock) {
                pendingCastAction = {
                    val liveSession = getCurrentCastSession(ctx)
                    if (liveSession != null) {
                        dispatchChromecastRequest(ctx, liveSession, request)
                    } else {
                        fallbackChromecastToDlna()
                    }
                }
            }
            pendingCastWatchdogJob?.cancel()
            pendingCastWatchdogJob = scope.launch {
                delay(7_000L)
                val shouldFallback = synchronized(pendingActionLock) {
                    (pendingCastAction != null).also { pendingCastAction = null }
                }
                if (shouldFallback) {
                    pendingChromecastConnectUntilMs = 0L
                    Log.w(TAG, "Chromecast session timed out; attempting DLNA handoff")
                    fallbackChromecastToDlna()
                }
            }
            return true
        }

        return false
    }

    private fun startDlnaRequest(
        appCtx: Context,
        launchContext: Context,
        dlnaDevice: DlnaCastEngine.DlnaDevice,
        req: PendingCastRequest,
    ): Boolean {
        val isLocal = req.localUri != null
        val ep = req.episodes.getOrNull(req.currentEpisodeIndex)
        val safeIndex = if (isLocal) 0 else req.startIndex.coerceIn(0, req.links.lastIndex)
        val resolvedTitle = if (isLocal) {
            req.localName?.takeIf { it.isNotBlank() } ?: "Local video"
        } else {
            buildMediaTitle(req.isMovie, req.title, ep)
        }
        val resolvedSubtitle = if (isLocal) "Local file" else buildSourceLabel(req.links[safeIndex])
        val initialPos = (req.startTimeMs ?: ep?.getRealPosition() ?: 0L).coerceAtLeast(0L)
        // Renderers often report 00:00:00 until the stream settles, and some never report a
        // duration at all. The player/result page already knows it, so seed the remote and
        // progress saving with that value instead of showing a dead seek bar.
        val initialDuration = req.knownDurationMs?.takeIf { it > 0L }
            ?: ep?.duration?.takeIf { it > 0L }
            ?: 0L

        val wasMediaLoaded = _state.value.isMediaLoaded
        isInitialSeekPending = initialPos > 5_000L
        _state.update {
            it.copy(
                isMediaLoaded = true,
                title = resolvedTitle,
                subtitle = resolvedSubtitle,
                posterUrl = if (isLocal) req.poster else ep?.poster ?: req.poster,
                episodeId = if (isLocal) null else ep?.id,
                isBuffering = true,
                isPlaying = false,
                positionMs = initialPos,
                durationMs = initialDuration,
                links = if (isLocal) emptyList() else req.links,
                currentLinkIndex = safeIndex,
                subtitles = req.subtitles,
                currentSubtitleIndex = req.selectedSubtitleIndex.takeIf { idx -> idx in req.subtitles.indices } ?: -1,
                hasNext = !isLocal && !req.isMovie &&
                    req.episodes.getOrNull(req.currentEpisodeIndex + 1) != null,
                errorMessage = null,
            )
        }

        CastProxyService.start(launchContext)
        if (req.openRemoteUi) {
            launchControllerActivity(launchContext)
        }

        val prevLoadJob = loadJob
        val myGen = loadGeneration.incrementAndGet()
        isLoadingMedia = true
        loadJob = scope.launch {
            try {
                prevLoadJob?.cancelAndJoin()
                stopJob?.join()
                stopJob = null
                val sinceCastDisconnect = System.currentTimeMillis() - lastChromecastDisconnectAtMs
                if (sinceCastDisconnect in 0L..450L) {
                    delay(450L - sinceCastDisconnect)
                }
                if (wasMediaLoaded) {
                    DlnaCastEngine.stop(dlnaDevice)
                    delay(250)
                }
                if (isLocal) {
                    val localUri = req.localUri
                    val localEntry = CastProxyServer.registerLocalStream(
                        appCtx,
                        localUri,
                        req.subtitles,
                    )
                    if (localEntry == null) {
                        val isPlaylist = CastProxyServer.describeLocalMedia(appCtx, localUri)
                            ?.let { CastProxyServer.isLocalPlaylist(it.extension) } == true
                        val msg = appCtx.getString(
                            if (isPlaylist) R.string.cast_error_local_playlist
                            else R.string.cast_error_local_unreadable
                        )
                        _state.update { it.copy(isBuffering = false, errorMessage = msg) }
                        main { showToast(msg, Toast.LENGTH_LONG) }
                        return@launch
                    }
                    val capabilities = loadCapabilities(dlnaDevice)
                    if (CastCodecs.dlnaRejects(capabilities, localEntry.mimeType)) {
                        val msg = appCtx.getString(R.string.cast_error_local_unsupported_tv)
                        _state.update { it.copy(isBuffering = false, errorMessage = msg) }
                        main { showToast(msg, Toast.LENGTH_LONG) }
                        return@launch
                    }
                    activeLocalEntry = localEntry
                    _state.update {
                        it.copy(
                            subtitle = "Local file • ${localEntry.extension.uppercase()}",
                            links = listOf(localEntry.link),
                        )
                    }
                    loadDlnaAtIndex(
                        appCtx,
                        dlnaDevice,
                        0,
                        initialPos,
                        allowAutoFallback = false,
                        preRegisteredEntry = localEntry,
                    )
                    return@launch
                }
                activeLocalEntry = null
                val capabilities = if (req.startIndex == 0) loadCapabilities(dlnaDevice) else null
                val (chosenIdx, initialProbe) = if (req.startIndex == 0 && req.links.size > 1) {
                    pickBestStreamableIndex(req.links, safeIndex, capabilities)
                } else {
                    safeIndex to null
                }
                loadDlnaAtIndex(
                    appCtx,
                    dlnaDevice,
                    chosenIdx,
                    initialPos,
                    allowAutoFallback = (req.startIndex == 0),
                    initialProbe = initialProbe,
                )
            } finally {
                if (loadGeneration.get() == myGen) {
                    isLoadingMedia = false
                    isInitialSeekPending = false
                }
            }
        }
        return true
    }

    private fun dispatchChromecastRequest(
        ctx: Context,
        session: CastSession,
        req: PendingCastRequest,
    ): Boolean {
        CastSessionMonitor.onNewCastLoad()
        val isLocalRequest = req.localUri != null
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
        if (req.localUri != null) {
            val localMedia = CastProxyServer.describeLocalMedia(ctx, req.localUri)
            if (localMedia == null) {
                val msg = ctx.getString(R.string.cast_error_local_unreadable)
                _state.update { it.copy(isBuffering = false, errorMessage = msg) }
                main { showToast(msg, Toast.LENGTH_LONG) }
                return false
            }

            // The Default Media Receiver has no Matroska/AVI/MPEG-PS decoders. Hand those files
            // to a DLNA renderer before the TV spends seconds failing, or fail with a clear reason.
            if (CastCodecs.chromecastSupport(localMedia.extension, localMedia.mimeType) == false) {
                val switched = switchLocalCastToDlna(
                    ctx,
                    req,
                    reason = ctx.getString(
                        R.string.cast_switch_local_dlna,
                        localMedia.extension.uppercase(),
                    ),
                )
                if (switched) return true
                val msg = ctx.getString(R.string.cast_error_local_unsupported)
                _state.update { it.copy(isBuffering = false, errorMessage = msg) }
                main { showToast(msg, Toast.LENGTH_LONG) }
                return false
            }

            val localEntry = CastProxyServer.registerLocalStream(ctx, req.localUri, req.subtitles)
            if (localEntry == null) {
                val msg = ctx.getString(
                    if (CastProxyServer.isLocalPlaylist(localMedia.extension)) {
                        R.string.cast_error_local_playlist
                    } else {
                        R.string.cast_error_local_unreadable
                    }
                )
                _state.update { it.copy(isBuffering = false, errorMessage = msg) }
                main { showToast(msg, Toast.LENGTH_LONG) }
                return false
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return session.startLocalCast(
                    context = ctx,
                    entry = localEntry,
                    title = req.localName ?: req.title,
                    poster = req.poster,
                    startTime = req.startTimeMs,
                    selectedSubtitleIndex = req.selectedSubtitleIndex,
                    durationMs = req.knownDurationMs,
                    onFailure = { fallbackChromecastToDlna() },
                )
            }
            main {
                session.startLocalCast(
                    context = ctx,
                    entry = localEntry,
                    title = req.localName ?: req.title,
                    poster = req.poster,
                    startTime = req.startTimeMs,
                    selectedSubtitleIndex = req.selectedSubtitleIndex,
                    durationMs = req.knownDurationMs,
                    onFailure = { fallbackChromecastToDlna() },
                )
            }
            return true
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return session.startCast(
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
                hasDlnaFallback = lastDlnaDevices.isNotEmpty() ||
                    CastDeviceMemory.lastDlna(ctx) != null,
                isCurrentAttempt = { castAttemptToken.get() == req.attemptToken },
                onAllLinksFailed = { fallbackChromecastToDlna() },
            )
        }
        main {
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
                hasDlnaFallback = lastDlnaDevices.isNotEmpty() ||
                    CastDeviceMemory.lastDlna(ctx) != null,
                isCurrentAttempt = { castAttemptToken.get() == req.attemptToken },
                onAllLinksFailed = { fallbackChromecastToDlna() },
            )
            if (!ok) fallbackChromecastToDlna()
        }
        return true
    }

    private fun findMatchingDlnaDevice(
        candidates: List<TvDevice.Dlna>,
        targetName: String?,
    ): TvDevice.Dlna? {
        if (candidates.isEmpty()) return null
        if (!targetName.isNullOrBlank()) {
            val norm = targetName.trim().lowercase()
            candidates.firstOrNull {
                val n = it.name.trim().lowercase()
                n == norm || n.contains(norm) || norm.contains(n)
            }?.let { return it }
        }
        return candidates.singleOrNull()
    }

    private fun fallbackChromecastToDlna(): Boolean {
        val ctx = appContext ?: return false
        val req = lastCastRequest ?: return false
        val castName = getConnectedDeviceName(ctx) ?: pendingChromecastRouteName

        val immediateMatch = findMatchingDlnaDevice(lastDlnaDevices, castName)
        if (immediateMatch != null) {
            switchChromecastToDlnaAndPlay(ctx, immediateMatch, req)
            return true
        }

        scope.launch {
            val discovered = DlnaCastEngine.discoverDevices(ctx, timeoutMs = 1600).map { TvDevice.Dlna(it) }
            if (discovered.isNotEmpty()) {
                lastDlnaDevices = discovered
            }
            val match = findMatchingDlnaDevice(discovered, castName)
            if (match != null) {
                switchChromecastToDlnaAndPlay(ctx, match, req)
            } else {
                main {
                    showToast(
                        "Chromecast could not play this format. Enable DLNA / Media Renderer on your TV.",
                        Toast.LENGTH_LONG
                    )
                }
            }
        }
        return true
    }

    /**
     * Picks the best DLNA target for a local file the Chromecast cannot decode: the active DLNA
     * device, a scanned device matching the Chromecast's room/name, or the last renderer that
     * actually played. Returns false when no renderer is known, so the caller can explain why.
     */
    private fun switchLocalCastToDlna(
        ctx: Context,
        req: PendingCastRequest,
        reason: String?,
    ): Boolean {
        val active = _state.value.activeDevice as? TvDevice.Dlna
        val castName = getConnectedDeviceName(ctx) ?: pendingChromecastRouteName
        val scanned = findMatchingDlnaDevice(lastDlnaDevices, castName)
        val remembered = CastDeviceMemory.lastDlna(ctx)?.toDevice()?.let {
            TvDevice.Dlna(it, isRecent = true)
        }
        val target = active ?: scanned ?: remembered ?: return false
        switchChromecastToDlnaAndPlay(ctx, target, req, reason)
        return true
    }

    private fun switchChromecastToDlnaAndPlay(
        ctx: Context,
        dlna: TvDevice.Dlna,
        req: PendingCastRequest,
        reason: String? = null,
    ) {
        lastChromecastDisconnectAtMs = System.currentTimeMillis()
        disconnectChromecastOnly(ctx)
        _state.update {
            it.copy(
                activeDevice = dlna,
                errorMessage = null,
            )
        }
        startDlnaPolling()
        main {
            showToast(
                reason ?: "Switched to Native TV Player (DLNA) on ${dlna.name}",
                if (reason != null) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
            )
        }
        startDlnaRequest(ctx, ctx, dlna.device, req.copy(openRemoteUi = true))
    }

    private suspend fun loadCapabilities(device: DlnaCastEngine.DlnaDevice): DlnaCapabilities.Profile? {
        capabilityCache[device.udn]?.let { return it }
        // A TV can be busy booting when the first cast starts. Remember a failed probe for a
        // short window instead of disabling codec filtering for the rest of the process.
        val retryAt = capabilityRetryAfterMs[device.udn] ?: 0L
        if (System.currentTimeMillis() < retryAt) return null
        if (device.connectionManagerControlUrl == null) return null
        // Local SOAP; hard cap so a silent renderer never delays cast startup.
        val raw = withTimeoutOrNull(1_500L) { DlnaCastEngine.getSinkProtocolInfo(device) }
        val profile = DlnaCapabilities.parseSinkProtocolInfo(raw)
        if (profile != null) {
            capabilityCache[device.udn] = profile
            capabilityRetryAfterMs.remove(device.udn)
        } else {
            capabilityRetryAfterMs[device.udn] = System.currentTimeMillis() + CAPABILITY_RETRY_MS
        }
        return profile
    }

    private suspend fun pickBestStreamableIndex(
        links: List<ExtractorLink>,
        preferredStart: Int,
        capabilities: DlnaCapabilities.Profile? = null,
    ): Pair<Int, CastProxyServer.StreamProbeResult?> {
        val maxModerateSizeBytes = 8_500_000_000L
        val limit = minOf(links.size, preferredStart + 5)
        if (preferredStart >= limit) return preferredStart to null

        // Fast path: check primary link first; if healthy, fast enough and not known to be
        // unsupported by the TV, return immediately (<1s).
        currentCoroutineContext().ensureActive()
        val firstProbe = CastProxyServer.probeStream(links[preferredStart])
        val firstIsModerate = firstProbe.contentLengthBytes <= 0L ||
            firstProbe.contentLengthBytes <= maxModerateSizeBytes
        val firstSupported = DlnaCapabilities.supportFor(capabilities, firstProbe.mimeType) != false
        if (firstProbe.isPlayable && firstProbe.supportsRange && firstIsModerate &&
            firstProbe.speedBytesPerSec >= 250_000L && firstSupported
        ) {
            return preferredStart to firstProbe
        }

        // Otherwise probe remaining candidates in parallel so worst-case startup never blocks 20+ seconds
        val probeResults = HashMap<Int, CastProxyServer.StreamProbeResult>()
        if (firstProbe.isPlayable) {
            probeResults[preferredStart] = firstProbe
        }
        val remainingIndices = ((preferredStart + 1) until limit).toList()
        if (remainingIndices.isNotEmpty()) {
            coroutineScope {
                remainingIndices.map { idx ->
                    async(Dispatchers.IO) {
                        idx to CastProxyServer.probeStream(links[idx])
                    }
                }.awaitAll()
            }.forEach { (idx, probe) ->
                if (probe.isPlayable) probeResults[idx] = probe
            }
        }

        fun mimeAt(idx: Int): String =
            probeResults[idx]?.mimeType ?: CastProxyServer.inferMimeType(links[idx])

        // Prefer a container/codec the renderer explicitly accepts, then throughput.
        fun best(indices: List<Int>): Int? = indices.maxWithOrNull(
            compareBy<Int> { DlnaCapabilities.supportRank(capabilities, mimeAt(it)) }
                .thenBy { probeResults.getValue(it).speedBytesPerSec }
        )

        val orderedIndices = (preferredStart until limit).filter { it in probeResults }
        val selected = best(orderedIndices.filter { idx ->
            val p = probeResults.getValue(idx)
            val isMod = p.contentLengthBytes <= 0L || p.contentLengthBytes <= maxModerateSizeBytes
            p.supportsRange && isMod && p.speedBytesPerSec >= 250_000L
        }) ?: best(orderedIndices.filter { idx ->
            val p = probeResults.getValue(idx)
            val isMod = p.contentLengthBytes <= 0L || p.contentLengthBytes <= maxModerateSizeBytes
            p.supportsRange && isMod
        }) ?: best(orderedIndices.filter { probeResults.getValue(it).supportsRange })
            ?: orderedIndices.firstOrNull()
            ?: preferredStart

        return selected to probeResults[selected]
    }

    private suspend fun loadDlnaAtIndex(
        ctx: Context,
        dlnaDevice: DlnaCastEngine.DlnaDevice,
        index: Int,
        seekPosMs: Long,
        allowAutoFallback: Boolean = true,
        initialProbe: CastProxyServer.StreamProbeResult? = null,
        fallbackAttemptsRemaining: Int = 3,
        probeSkipsRemaining: Int = 6,
        preRegisteredEntry: CastProxyServer.StreamEntry? = null,
    ) {
        currentCoroutineContext().ensureActive()
        frozenRecoveryUsed = false
        frozenZeroSinceMs = 0L
        autoAdvanceHandled = false
        hasPlayedSinceLoad = false
        lastPollPositionMs = 0L
        nearEndPlayingPolls = 0
        lastSavedPosMs = 0L
        lastSavedAtMs = 0L
        suppressPositionPollUntilMs = 0L
        val ui = _state.value
        val entry: CastProxyServer.StreamEntry
        if (preRegisteredEntry != null) {
            entry = preRegisteredEntry
        } else {
            val link = ui.links.getOrNull(index) ?: return
            val probe = initialProbe ?: CastProxyServer.probeStream(link)
            currentCoroutineContext().ensureActive()
            if (!probe.isPlayable && allowAutoFallback && probeSkipsRemaining > 0 && index + 1 < ui.links.size) {
                loadDlnaAtIndex(
                    ctx, dlnaDevice, index + 1, seekPosMs,
                    allowAutoFallback = true,
                    fallbackAttemptsRemaining = fallbackAttemptsRemaining,
                    probeSkipsRemaining = probeSkipsRemaining - 1,
                )
                return
            }
            entry = CastProxyServer.registerStream(link, ui.subtitles, probe)
        }
        val link = entry.link
        activeEntry = entry
        val mediaUrl = CastProxyServer.getMediaUrl(ctx, entry)
        if (mediaUrl == null) {
            val networkMsg = ctx.getString(R.string.cast_error_network)
            _state.update {
                it.copy(
                    isBuffering = false,
                    errorMessage = networkMsg
                )
            }
            main { showToast(networkMsg, Toast.LENGTH_LONG) }
            return
        }

        val subUrl = if (ui.currentSubtitleIndex in ui.subtitles.indices) {
            CastProxyServer.getSubtitleUrl(ctx, entry, ui.currentSubtitleIndex, format = "srt")
        } else {
            null
        }

        CastProxyService.start(ctx)

        _state.update {
            it.copy(
                currentLinkIndex = index,
                subtitle = if (entry.localUri != null) {
                    "Local file • ${entry.extension.uppercase()}"
                } else {
                    "${link.name} • ${Qualities.getStringByInt(link.quality)} • ${entry.extension.uppercase()}"
                },
                isBuffering = true,
                errorMessage = null,
            )
        }

        val setRes = DlnaCastEngine.setAvTransportUri(
            device = dlnaDevice,
            mediaUrl = mediaUrl,
            title = ui.title,
            mimeType = entry.mimeType,
            subtitleUrl = subUrl,
            supportsRange = entry.supportsRange
        )

        if (setRes.isFailure) {
            if (allowAutoFallback && fallbackAttemptsRemaining > 0 && index + 1 < ui.links.size) {
                loadDlnaAtIndex(
                    ctx, dlnaDevice, index + 1, seekPosMs,
                    allowAutoFallback = true,
                    fallbackAttemptsRemaining = fallbackAttemptsRemaining - 1,
                    probeSkipsRemaining = probeSkipsRemaining,
                )
            } else {
                val rejectedMsg = ctx.getString(R.string.cast_error_tv_rejected)
                _state.update { it.copy(isBuffering = false, errorMessage = rejectedMsg) }
                main { showToast(rejectedMsg, Toast.LENGTH_LONG) }
            }
            return
        }

        delay(250)
        var playRes = DlnaCastEngine.play(dlnaDevice)
        if (playRes.isFailure) {
            // Many renderers reject Play while SetAVTransportURI is still settling (UPnP 701);
            // one short retry avoids falling back to another mirror for a transient state.
            delay(500)
            playRes = DlnaCastEngine.play(dlnaDevice)
        }
        if (playRes.isFailure) {
            if (allowAutoFallback && fallbackAttemptsRemaining > 0 && index + 1 < ui.links.size) {
                loadDlnaAtIndex(
                    ctx, dlnaDevice, index + 1, seekPosMs,
                    allowAutoFallback = true,
                    fallbackAttemptsRemaining = fallbackAttemptsRemaining - 1,
                    probeSkipsRemaining = probeSkipsRemaining,
                )
                return
            }
        }

        // Verify the TV actually reaches PLAYING instead of aborting while TV is probing/buffering.
        // Sony Bravia DMR often reports STOPPED (OK) for 6-12s while PlayerActivity parses large MKVs.
        var reachedPlaying = false
        var attempt = 0
        while (attempt < 90) {
            currentCoroutineContext().ensureActive()
            delay(500)
            currentCoroutineContext().ensureActive()
            val info = DlnaCastEngine.getTransportInfo(dlnaDevice)
            if (info?.state == "PLAYING") {
                reachedPlaying = true
                break
            }
            val now = System.currentTimeMillis()
            val lastGet = entry.lastGetActivityMs
            val isActivelyReading = lastGet > 0L && (now - lastGet) < 8_000L
            val fatalError = info?.status == "ERROR_OCCURRED"
            val stalledWithNoGets = attempt >= 20 && info?.state == "STOPPED" && lastGet == 0L
            val abandonedAfterGets = attempt >= 28 && info?.state == "STOPPED" && lastGet > 0L && !isActivelyReading

            if (fatalError || stalledWithNoGets || abandonedAfterGets) {
                if (allowAutoFallback && fallbackAttemptsRemaining > 0 && index + 1 < ui.links.size) {
                    DlnaCastEngine.stop(dlnaDevice)
                    delay(350)
                    loadDlnaAtIndex(
                        ctx, dlnaDevice, index + 1, seekPosMs,
                        allowAutoFallback = true,
                        fallbackAttemptsRemaining = fallbackAttemptsRemaining - 1,
                        probeSkipsRemaining = probeSkipsRemaining,
                    )
                    return
                }
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = ctx.getString(R.string.cast_error_no_format)
                    )
                }
                return
            }
            // Do not time out past 35s unless TV is still actively streaming bytes
            if (attempt >= 69 && !isActivelyReading) {
                break
            }
            attempt++
        }

        if (!reachedPlaying && allowAutoFallback && fallbackAttemptsRemaining > 0 && index + 1 < ui.links.size) {
            DlnaCastEngine.stop(dlnaDevice)
            delay(350)
            loadDlnaAtIndex(
                ctx, dlnaDevice, index + 1, seekPosMs,
                allowAutoFallback = true,
                fallbackAttemptsRemaining = fallbackAttemptsRemaining - 1,
                probeSkipsRemaining = probeSkipsRemaining,
            )
            return
        }

        val timeoutMsg = ctx.getString(R.string.cast_error_timeout)
        _state.update {
            it.copy(
                isPlaying = reachedPlaying,
                isBuffering = false,
                errorMessage = if (reachedPlaying) null else timeoutMsg
            )
        }

        if (reachedPlaying) {
            CastDeviceMemory.rememberDlna(ctx, dlnaDevice)
        }

        if (seekPosMs > 5_000L && reachedPlaying) {
            suppressPositionPollUntilMs = System.currentTimeMillis() + 3_500L
            val firstSeek = DlnaCastEngine.seek(dlnaDevice, seekPosMs)
            val seeked = if (firstSeek.isFailure) {
                delay(700)
                DlnaCastEngine.seek(dlnaDevice, seekPosMs).isSuccess
            } else {
                true
            }
            // Only claim the resume position when the renderer accepted the seek; otherwise the
            // seek bar would show a position the TV never reached.
            if (seeked) {
                _state.update { it.copy(positionMs = seekPosMs) }
            }
        }
        isInitialSeekPending = false
        startDlnaPolling()
    }

    fun togglePlayPause() {
        val castClient = currentCastClient()
        if (castClient != null && isChromecastActive()) {
            val wasPlaying = _state.value.isPlaying
            castClient.togglePlayback()
            _state.update { it.copy(isPlaying = !wasPlaying) }
            return
        }
        val dlna = (_state.value.activeDevice as? TvDevice.Dlna)?.device ?: return
        scope.launch {
            val currentlyPlaying = _state.value.isPlaying
            val res = if (currentlyPlaying) DlnaCastEngine.pause(dlna) else DlnaCastEngine.play(dlna)
            if (res.isSuccess) {
                _state.update { it.copy(isPlaying = !currentlyPlaying) }
            }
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
                val seekOptions = com.google.android.gms.cast.MediaSeekOptions.Builder()
                    .setPosition(clamped)
                    .build()
                CastHelper.awaitLinks(castClient.seek(seekOptions)) {
                    Log.w(TAG, "Cast seek failed at $clamped")
                }
            }
            return
        }
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return
        val episodeId = ui.episodeId
        val durationMs = ui.durationMs
        suppressPositionPollUntilMs = System.currentTimeMillis() + 3_500L
        frozenZeroSinceMs = 0L
        nearEndPlayingPolls = 0
        _state.update { it.copy(positionMs = clamped) }
        scope.launch {
            val firstTry = DlnaCastEngine.seek(dlna, clamped)
            val seeked = if (firstTry.isFailure) {
                delay(600)
                DlnaCastEngine.seek(dlna, clamped).isSuccess
            } else {
                true
            }
            if (seeked) {
                _state.update { it.copy(positionMs = clamped) }
                saveWatchProgress(episodeId, clamped, durationMs)
            } else {
                // Do not persist a position the renderer never reached.
                _state.update { it.copy(positionMs = ui.positionMs) }
            }
        }
    }

    fun switchLink(index: Int) {
        val ui = _state.value
        val ctx = appContext ?: return
        val castRequest = lastCastRequest
        if (isChromecastActive() && castRequest != null) {
            if (index !in castRequest.links.indices) return
            val next = castRequest.copy(
                startIndex = index,
                startTimeMs = ui.positionMs.coerceAtLeast(0L),
                selectedSubtitleIndex = ui.currentSubtitleIndex,
                openRemoteUi = false,
                attemptToken = castAttemptToken.incrementAndGet(),
            )
            lastCastRequest = next
            _state.update {
                it.copy(currentLinkIndex = index, isBuffering = true, errorMessage = null)
            }
            main {
                val session = getCurrentCastSession(ctx) ?: return@main
                dispatchChromecastRequest(ctx, session, next)
            }
            return
        }
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return
        if (activeLocalEntry != null) return
        if (index !in ui.links.indices) return
        val resumeAt = ui.positionMs
        val prevLoadJob = loadJob
        val myGen = loadGeneration.incrementAndGet()
        isLoadingMedia = true
        loadJob = scope.launch {
            try {
                prevLoadJob?.cancelAndJoin()
                stopJob?.join()
                stopJob = null
                DlnaCastEngine.stop(dlna)
                delay(300)
                loadDlnaAtIndex(ctx, dlna, index, resumeAt, allowAutoFallback = false)
            } finally {
                if (loadGeneration.get() == myGen) {
                    isLoadingMedia = false
                    isInitialSeekPending = false
                }
            }
        }
    }

    fun switchSubtitle(subIndex: Int) {
        val ui = _state.value
        val ctx = appContext ?: return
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
            return
        }
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return
        val localEntry = activeLocalEntry
        _state.update { it.copy(currentSubtitleIndex = normalized) }
        val resumeAt = ui.positionMs
        val prevLoadJob = loadJob
        val myGen = loadGeneration.incrementAndGet()
        isLoadingMedia = true
        loadJob = scope.launch {
            try {
                prevLoadJob?.cancelAndJoin()
                stopJob?.join()
                stopJob = null
                DlnaCastEngine.stop(dlna)
                delay(300)
                loadDlnaAtIndex(
                    ctx,
                    dlna,
                    ui.currentLinkIndex,
                    resumeAt,
                    allowAutoFallback = false,
                    preRegisteredEntry = localEntry,
                )
            } finally {
                if (loadGeneration.get() == myGen) {
                    isLoadingMedia = false
                    isInitialSeekPending = false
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
            return
        }
        val dlna = (_state.value.activeDevice as? TvDevice.Dlna)?.device ?: return
        scope.launch {
            val current = _state.value.volume ?: DlnaCastEngine.getVolume(dlna) ?: 20
            val next = (current + delta).coerceIn(0, 100)
            if (DlnaCastEngine.setVolume(dlna, next).isSuccess) {
                _state.update { it.copy(volume = next) }
            }
        }
    }

    fun stopAndDisconnect(context: Context) {
        CastSessionMonitor.stop()
        stopDlnaOnly(context)
        disconnectChromecastOnly(context)
    }

    private fun stopDlnaOnly(context: Context) {
        val ui = _state.value
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device
        pendingCastWatchdogJob?.cancel()
        pendingCastWatchdogJob = null
        synchronized(pendingActionLock) { pendingCastAction = null }
        loadGeneration.incrementAndGet()
        loadJob?.cancel()
        loadJob = null
        isLoadingMedia = false
        isInitialSeekPending = false
        pollJob?.cancel()
        pollJob = null
        activeLocalEntry = null
        autoAdvanceHandled = false
        autoAdvanceInFlight = false
        hasPlayedSinceLoad = false
        lastPollPositionMs = 0L
        resetPrefetchState()
        if (dlna != null) {
            // Save before clearing the request so the current/next episode pair is still known.
            saveWatchProgress(ui.episodeId, ui.positionMs, ui.durationMs)
        }
        lastCastRequest = null
        activeEntry = null
        frozenRecoveryUsed = false
        frozenZeroSinceMs = 0L
        frozenRecoveryInFlight = false
        lastSavedPosMs = 0L
        lastSavedAtMs = 0L
        suppressPositionPollUntilMs = 0L
        lastPollPositionMs = 0L

        if (dlna != null) {
            stopJob?.cancel()
            stopJob = scope.launch {
                DlnaCastEngine.stop(dlna)
            }
        }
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

    private fun startDlnaPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            val vol = (_state.value.activeDevice as? TvDevice.Dlna)?.device?.let {
                DlnaCastEngine.getVolume(it)
            }
            if (vol != null) {
                _state.update { it.copy(volume = vol) }
            }

            while (isActive) {
                val ui = _state.value
                val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: break
                if (ui.isMediaLoaded && !isLoadingMedia && !isInitialSeekPending) {
                    val transport = DlnaCastEngine.getTransportInfo(dlna)
                    val pos = DlnaCastEngine.getPositionInfo(dlna)
                    val stateStr = transport?.state

                    _state.update { current ->
                        val playing = when (stateStr) {
                            "PLAYING" -> true
                            "PAUSED_PLAYBACK", "STOPPED", "NO_MEDIA_PRESENT" -> false
                            else -> current.isPlaying
                        }
                        val buffering = stateStr == "TRANSITIONING"
                        val pollPos = pos?.positionMs?.takeIf { it > 0L }
                        val allowPosUpdate = System.currentTimeMillis() >= suppressPositionPollUntilMs
                        val newPos = if (allowPosUpdate && pollPos != null) pollPos else current.positionMs
                        val newDur = pos?.durationMs?.takeIf { it > 0L } ?: current.durationMs
                        current.copy(
                            isPlaying = playing,
                            isBuffering = buffering,
                            positionMs = newPos,
                            durationMs = newDur,
                        )
                    }

                    val updated = _state.value

                    if (stateStr == "PLAYING" || updated.positionMs > 0L) {
                        hasPlayedSinceLoad = true
                    }

                    // Count consecutive polls where the renderer says PLAYING but the position
                    // is pinned at the end. Some TVs never emit STOPPED; a couple of pinned polls
                    // is enough to treat the episode as finished without racing a late buffer.
                    val atEndWindow = updated.durationMs > 0L &&
                        updated.positionMs >= updated.durationMs - CastAutoAdvance.END_WINDOW_MS
                    val positionPinned = updated.positionMs == lastPollPositionMs
                    if (stateStr == "PLAYING" && atEndWindow && positionPinned) {
                        nearEndPlayingPolls++
                    } else {
                        nearEndPlayingPolls = 0
                    }

                    // A renderer can report PLAYING while decoding fails and the picture stays
                    // black. If it keeps pulling bytes but position never leaves zero, treat it as
                    // a silent format failure and move to the next mirror once.
                    val now = System.currentTimeMillis()
                    val entry = activeEntry
                    val activelyFetching = entry?.lastGetActivityMs?.let {
                        it > 0L && now - it < 5_000L
                    } == true
                    val frozenFrame = activeLocalEntry == null &&
                        stateStr == "PLAYING" &&
                        updated.durationMs > 0L &&
                        updated.positionMs == 0L &&
                        activelyFetching
                    if (frozenFrame) {
                        if (frozenZeroSinceMs == 0L) frozenZeroSinceMs = now
                        if (!frozenRecoveryUsed && now - frozenZeroSinceMs >= 22_000L) {
                            frozenRecoveryUsed = true
                            recoverFrozenPlayback()
                        }
                    } else if (updated.positionMs > 0L || stateStr != "PLAYING") {
                        frozenZeroSinceMs = 0L
                    }

                    if (CastAutoAdvance.shouldAdvance(
                            transportState = stateStr,
                            positionMs = updated.positionMs,
                            durationMs = updated.durationMs,
                            lastPositionMs = lastPollPositionMs,
                            hasPlayed = hasPlayedSinceLoad,
                            alreadyAdvanced = autoAdvanceHandled,
                            nearEndPlayingPolls = nearEndPlayingPolls,
                        )
                    ) {
                        // Persist the finished episode before the next load replaces the state.
                        saveWatchProgress(updated.episodeId, updated.positionMs, updated.durationMs)
                        autoAdvanceHandled = true
                        autoAdvanceNextEpisode()
                    } else if (updated.durationMs > 0L && updated.positionMs > 0L) {
                        saveWatchProgress(updated.episodeId, updated.positionMs, updated.durationMs)
                    }
                    lastPollPositionMs = updated.positionMs

                    if (!autoAdvanceHandled && activeLocalEntry == null) {
                        maybePrefetchNextEpisode(updated.positionMs, updated.durationMs)
                    }

                    if (transport == null && pos == null) {
                        delay(4500L)
                        continue
                    }
                }
                delay(2200L)
            }
        }
    }

    private fun maybePrefetchNextEpisode(positionMs: Long, durationMs: Long) {
        val req = lastCastRequest ?: return
        if (req.localUri != null || req.isMovie) return
        val nextIndex = req.currentEpisodeIndex + 1
        if (req.episodes.getOrNull(nextIndex) == null) return
        if (prefetchedNext?.episodeIndex == nextIndex) return
        if (prefetchAttemptedIndex == nextIndex) return
        if (prefetchJob?.isActive == true) return
        if (!CastAutoAdvance.shouldPrefetchNext(
                positionMs = positionMs,
                durationMs = durationMs,
                hasNext = true,
                alreadyAttempted = false,
            )
        ) {
            return
        }

        prefetchAttemptedIndex = nextIndex
        val nextEpisode = req.episodes[nextIndex]
        prefetchJob = scope.launch {
            val resolved = resolveEpisodeLinks(nextEpisode) ?: return@launch
            if (lastCastRequest != req) return@launch
            if ((_state.value.activeDevice as? TvDevice.Dlna) == null) return@launch
            prefetchedNext = PrefetchedNext(nextIndex, resolved.first, resolved.second)
            Log.d(TAG, "Prefetched ${resolved.first.size} sources for ${nextEpisode.name}")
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
        val dlna = (_state.value.activeDevice as? TvDevice.Dlna)?.device
        val castActive = isChromecastActive()
        if (dlna == null && !castActive) return

        autoAdvanceInFlight = true
        scope.launch {
            try {
                val cached = prefetchedNext?.takeIf { it.episodeIndex == nextIndex }
                prefetchedNext = null
                val resolved = if (cached != null) {
                    cached.links to cached.subtitles
                } else {
                    resolveEpisodeLinks(nextEpisode)
                }
                if (resolved == null || resolved.first.isEmpty()) {
                    Log.w(TAG, "No playable next-episode sources for ${nextEpisode.name}")
                    val msg = ctx.getString(R.string.cast_error_next_no_sources)
                    main { showToast(msg, Toast.LENGTH_LONG) }
                    return@launch
                }
                val (sortedLinks, sortedSubs) = resolved
                if (lastCastRequest != req) return@launch
                if (dlna != null) {
                    val dlnaStillActive = (_state.value.activeDevice as? TvDevice.Dlna)?.device
                    if (dlnaStillActive?.udn != dlna.udn) return@launch
                } else if (!isChromecastActive()) {
                    return@launch
                }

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
                    attemptToken = castAttemptToken.incrementAndGet(),
                )
                lastCastRequest = nextRequest
                _state.update { it.copy(errorMessage = null) }
                if (dlna != null) {
                    startDlnaRequest(ctx, ctx, dlna, nextRequest)
                } else {
                    dispatchOrQueue(ctx, ctx, nextRequest)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Next-episode auto-advance failed: ${e.message}")
            } finally {
                autoAdvanceInFlight = false
            }
        }
    }

    private fun recoverFrozenPlayback() {
        if (frozenRecoveryInFlight) return
        frozenRecoveryInFlight = true
        isLoadingMedia = true
        scope.launch {
            try {
                val ui = _state.value
                val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return@launch
                val ctx = appContext ?: return@launch
                val nextIndex = ui.currentLinkIndex + 1
                if (nextIndex < ui.links.size) {
                    val msg = ctx.getString(R.string.cast_error_frozen)
                    _state.update {
                        it.copy(errorMessage = msg, isBuffering = true, isPlaying = false)
                    }
                    main { showToast(msg, Toast.LENGTH_LONG) }
                    DlnaCastEngine.stop(dlna)
                    delay(350)
                    loadDlnaAtIndex(
                        ctx = ctx,
                        dlnaDevice = dlna,
                        index = nextIndex,
                        seekPosMs = ui.positionMs,
                        allowAutoFallback = true,
                        fallbackAttemptsRemaining = 2,
                    )
                } else {
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            errorMessage = ctx.getString(R.string.cast_error_no_more_sources),
                        )
                    }
                }
            } finally {
                isLoadingMedia = false
                frozenRecoveryInFlight = false
            }
        }
    }

    private fun saveWatchProgress(episodeId: Int?, posMs: Long, durMs: Long) {
        val epId = episodeId ?: return
        if (posMs <= 0L) return
        // Resolve by id, not by the mutable request index: auto-advance may replace the request
        // while this poll's snapshot still describes the episode that just finished.
        val (currentEpisode, nextEpisode) = CastEpisodeResolver.progressPair(
            lastCastRequest?.episodes.orEmpty(),
            epId,
        )
        // Some renderers never publish TrackDuration. Fall back to the duration the player or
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

    private fun buildSourceLabel(link: ExtractorLink): String {
        val q = Qualities.getStringByInt(link.quality)
        val ext = CastProxyServer.inferExtension(link).uppercase()
        return listOf(link.name, q, ext).filter { it.isNotBlank() }.joinToString(" • ")
    }
}
