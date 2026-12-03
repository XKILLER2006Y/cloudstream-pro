package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastState
import com.lagradost.cloudstream3.CommonActivity.getCastSession
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.getRealPosition
import com.lagradost.cloudstream3.utils.AppContextUtils.isCastApiAvailable
import com.lagradost.cloudstream3.utils.AppContextUtils.isConnectedToChromecast
import com.lagradost.cloudstream3.utils.CastHelper.startCast
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified TV casting manager supporting zero-app Wi-Fi streaming over:
 * 1. DLNA / UPnP MediaRenderer (native TV player: MKV, HEVC 10-bit, AC3/EAC3, native TV remote)
 * 2. Google Cast (Chromecast built-in / Android TV / Google TV)
 */
object TvCastManager {
    private const val TAG = "TvCastManager"

    sealed class TvDevice {
        abstract val id: String
        abstract val name: String
        abstract val subtitle: String

        data class Dlna(val device: DlnaCastEngine.DlnaDevice) : TvDevice() {
            override val id: String get() = "dlna:${device.udn}"
            override val name: String get() = device.friendlyName
            override val subtitle: String
                get() {
                    val model = device.modelName.takeIf { it.isNotBlank() && !it.equals(device.friendlyName, true) }
                    val detail = listOfNotNull(model, device.host.takeIf { it.isNotBlank() }).joinToString(" • ")
                    return if (detail.isNotBlank()) "DLNA • Native TV Player ($detail)" else "DLNA • Native TV Player"
                }
        }

        data class Chromecast(
            val routeId: String,
            override val name: String,
            val description: String?,
        ) : TvDevice() {
            override val id: String get() = "cast:$routeId"
            override val subtitle: String
                get() = description?.takeIf { it.isNotBlank() }?.let { "Google Cast • $it" } ?: "Google Cast • Built-in"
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
    private var lastSavedPosMs: Long = 0L
    private var lastSavedAtMs: Long = 0L
    private var pendingCastAction: (() -> Unit)? = null
    private var activeMediaRouterCallback: MediaRouter.Callback? = null
    private var lastDlnaDevices: List<TvDevice.Dlna> = emptyList()

    fun onChromecastSessionStarted() {
        _state.update { it.copy(castStateVersion = it.castStateVersion + 1) }
        val action = pendingCastAction ?: return
        pendingCastAction = null
        main { action.invoke() }
    }

    fun notifyChromecastStateChanged() {
        _state.update { it.copy(castStateVersion = it.castStateVersion + 1) }
    }

    fun isDlnaConnected(): Boolean = _state.value.activeDevice is TvDevice.Dlna

    fun isAnyCastConnected(context: Context?): Boolean {
        if (isDlnaConnected()) return true
        return context?.isConnectedToChromecast() == true
    }

    fun getConnectedDeviceName(context: Context?): String? {
        val dlna = _state.value.activeDevice as? TvDevice.Dlna
        if (dlna != null) return dlna.name
        if (context?.isCastApiAvailable() == true) {
            try {
                val task = CastContext.getSharedInstance(context.applicationContext) { it.run() }
                if (task.isSuccessful) {
                    val session = task.result?.sessionManager?.currentCastSession
                    if (session?.isConnected == true) {
                        return session.castDevice?.friendlyName ?: "Chromecast"
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun scanDevices(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        startCastRouteScan(appCtx)
        scope.launch {
            _state.update { it.copy(isScanning = true, errorMessage = null) }

            val dlnaDevices = DlnaCastEngine.discoverDevices(appCtx).map { TvDevice.Dlna(it) }
            lastDlnaDevices = dlnaDevices
            val castRoutes = readChromecastRoutes(appCtx)
            val merged = dlnaDevices + castRoutes

            _state.update {
                it.copy(
                    discoveredDevices = merged,
                    isScanning = false,
                )
            }
        }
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
                    private fun refresh() {
                        val routes = extractRoutes(router, selector)
                        _state.update { it.copy(discoveredDevices = lastDlnaDevices + routes) }
                    }
                    override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                    override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                    override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
                }
                activeMediaRouterCallback = cb
                router.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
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

    private fun extractRoutes(router: MediaRouter, selector: MediaRouteSelector): List<TvDevice.Chromecast> {
        return router.routes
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
        appContext = context.applicationContext
        when (device) {
            is TvDevice.Dlna -> {
                disconnectChromecastOnly(context)
                _state.update {
                    it.copy(
                        activeDevice = device,
                        errorMessage = null,
                    )
                }
                startDlnaPolling()
                showToast("Connected to ${device.name} (DLNA)", Toast.LENGTH_SHORT)
            }

            is TvDevice.Chromecast -> {
                stopDlnaOnly(context)
                main {
                    try {
                        val router = MediaRouter.getInstance(context.applicationContext)
                        val route = router.routes.firstOrNull { it.id == device.routeId }
                        if (route != null) {
                            router.selectRoute(route)
                            showToast("Connecting to ${device.name}...", Toast.LENGTH_SHORT)
                        } else {
                            showToast("TV route no longer available, refresh scan", Toast.LENGTH_SHORT)
                        }
                    } catch (e: Exception) {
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
        selectedSubtitleIndex: Int = -1,
        openRemoteUi: Boolean = true,
    ): Boolean {
        val ctx = activity?.applicationContext ?: appContext ?: return false
        appContext = ctx
        if (links.isEmpty()) return false
        val ep = episodes.getOrNull(currentEpisodeIndex)

        val dlnaDevice = (_state.value.activeDevice as? TvDevice.Dlna)?.device
        if (dlnaDevice != null) {
            val safeIndex = startIndex.coerceIn(0, links.lastIndex)
            val resolvedTitle = buildMediaTitle(isMovie, title, ep)
            val resolvedSubtitle = buildSourceLabel(links[safeIndex])
            val initialPos = (startTimeMs ?: ep?.getRealPosition() ?: 0L).coerceAtLeast(0L)

            _state.update {
                it.copy(
                    isMediaLoaded = true,
                    title = resolvedTitle,
                    subtitle = resolvedSubtitle,
                    posterUrl = ep?.poster ?: poster,
                    episodeId = ep?.id,
                    isBuffering = true,
                    isPlaying = false,
                    positionMs = initialPos,
                    durationMs = 0L,
                    links = links,
                    currentLinkIndex = safeIndex,
                    subtitles = subtitles,
                    currentSubtitleIndex = selectedSubtitleIndex.takeIf { idx -> idx in subtitles.indices } ?: -1,
                    errorMessage = null,
                )
            }

            if (openRemoteUi) {
                launchControllerActivity(activity ?: ctx)
            }

            scope.launch {
                val chosenIdx = if (startIndex == 0 && links.size > 1) {
                    pickBestStreamableIndex(links, safeIndex)
                } else {
                    safeIndex
                }
                loadDlnaAtIndex(ctx, dlnaDevice, chosenIdx, initialPos, allowAutoFallback = (startIndex == 0))
            }
            return true
        }

        // Google Cast path
        if (activity != null) {
            if (activity.isConnectedToChromecast()) {
                var started = false
                main {
                    started = activity.getCastSession()?.startCast(
                        apiName = apiName,
                        isMovie = isMovie,
                        title = title,
                        poster = poster,
                        currentEpisodeIndex = currentEpisodeIndex,
                        episodes = episodes,
                        currentLinks = links,
                        subtitles = subtitles,
                        startIndex = startIndex,
                        startTime = startTimeMs,
                    ) == true
                }
                return started
            } else if (activity.isCastApiAvailable()) {
                // If Chromecast session is still connecting right after route selection, queue it
                val castState = runCatching {
                    CastContext.getSharedInstance(activity.applicationContext) { it.run() }
                        .takeIf { it.isSuccessful }?.result?.castState
                }.getOrNull()
                if (castState == CastState.CONNECTING) {
                    pendingCastAction = {
                        activity.getCastSession()?.startCast(
                            apiName = apiName,
                            isMovie = isMovie,
                            title = title,
                            poster = poster,
                            currentEpisodeIndex = currentEpisodeIndex,
                            episodes = episodes,
                            currentLinks = links,
                            subtitles = subtitles,
                            startIndex = startIndex,
                            startTime = startTimeMs,
                        )
                    }
                    return true
                }
            }
        }

        return false
    }

    private fun pickBestStreamableIndex(links: List<ExtractorLink>, preferredStart: Int): Int {
        var firstPlayable: Int? = null
        var firstRangeIdx: Int? = null
        var fastestRangeIdx: Int? = null
        var fastestSpeed = -1L

        val limit = minOf(links.size, preferredStart + 6)
        for (i in preferredStart until limit) {
            val probe = CastProxyServer.probeStream(links[i])
            if (!probe.isPlayable) continue
            if (firstPlayable == null) firstPlayable = i
            if (probe.supportsRange) {
                if (firstRangeIdx == null) firstRangeIdx = i
                // Prefer mirrors that support Range and aren't throttled; break early on fast (>= 500 KB/s) mirror
                if (probe.speedBytesPerSec > fastestSpeed) {
                    fastestSpeed = probe.speedBytesPerSec
                    fastestRangeIdx = i
                }
                if (probe.speedBytesPerSec >= 512_000L) {
                    return i
                }
            }
        }
        return fastestRangeIdx ?: firstRangeIdx ?: firstPlayable ?: preferredStart
    }

    private suspend fun loadDlnaAtIndex(
        ctx: Context,
        dlnaDevice: DlnaCastEngine.DlnaDevice,
        index: Int,
        seekPosMs: Long,
        allowAutoFallback: Boolean = true,
    ) {
        val ui = _state.value
        val link = ui.links.getOrNull(index) ?: return
        val probe = CastProxyServer.probeStream(link)
        if (!probe.isPlayable && allowAutoFallback && index + 1 < ui.links.size) {
            loadDlnaAtIndex(ctx, dlnaDevice, index + 1, seekPosMs, allowAutoFallback = true)
            return
        }
        val entry = CastProxyServer.registerStream(link, ui.subtitles, probe)
        val mediaUrl = CastProxyServer.getMediaUrl(ctx, entry)
        if (mediaUrl == null) {
            _state.update {
                it.copy(
                    isBuffering = false,
                    errorMessage = "Connect phone and TV to the same Wi-Fi network"
                )
            }
            main { showToast("Connect phone and TV to the same Wi-Fi", Toast.LENGTH_LONG) }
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
                subtitle = "${link.name} • ${Qualities.getStringByInt(link.quality)} • ${entry.extension.uppercase()}",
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
            if (allowAutoFallback && index + 1 < ui.links.size) {
                loadDlnaAtIndex(ctx, dlnaDevice, index + 1, seekPosMs, allowAutoFallback = true)
            } else {
                val msg = setRes.exceptionOrNull()?.message ?: "TV rejected media stream"
                _state.update { it.copy(isBuffering = false, errorMessage = msg) }
                main { showToast("Cast failed: $msg", Toast.LENGTH_LONG) }
            }
            return
        }

        delay(250)
        val playRes = DlnaCastEngine.play(dlnaDevice)
        if (playRes.isFailure) {
            if (allowAutoFallback && index + 1 < ui.links.size) {
                loadDlnaAtIndex(ctx, dlnaDevice, index + 1, seekPosMs, allowAutoFallback = true)
                return
            }
        }

        // Verify the TV actually reaches PLAYING instead of stalling/erroring
        var reachedPlaying = false
        for (attempt in 0 until 24) {
            delay(500)
            val info = DlnaCastEngine.getTransportInfo(dlnaDevice)
            if (info?.state == "PLAYING") {
                reachedPlaying = true
                break
            }
            if (info?.status == "ERROR_OCCURRED" || (attempt >= 4 && info?.state == "STOPPED")) {
                if (allowAutoFallback && index + 1 < ui.links.size) {
                    loadDlnaAtIndex(ctx, dlnaDevice, index + 1, seekPosMs, allowAutoFallback = true)
                    return
                }
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = "TV could not play this mirror — tap Sources & Subs to switch"
                    )
                }
                return
            }
        }

        _state.update { it.copy(isPlaying = reachedPlaying, isBuffering = !reachedPlaying) }
        startDlnaPolling()

        if (seekPosMs > 5_000L && reachedPlaying) {
            DlnaCastEngine.seek(dlnaDevice, seekPosMs)
            _state.update { it.copy(positionMs = seekPosMs) }
        }
    }

    fun togglePlayPause() {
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
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return
        val maxDur = ui.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (ui.positionMs + deltaMs).coerceIn(0L, maxDur)
        seekTo(target)
    }

    fun seekTo(positionMs: Long) {
        val dlna = (_state.value.activeDevice as? TvDevice.Dlna)?.device ?: return
        val clamped = positionMs.coerceAtLeast(0L)
        _state.update { it.copy(positionMs = clamped) }
        scope.launch {
            val res = DlnaCastEngine.seek(dlna, clamped)
            if (res.isFailure) {
                delay(600)
                DlnaCastEngine.seek(dlna, clamped)
            }
            saveWatchProgress(clamped, _state.value.durationMs)
        }
    }

    fun switchLink(index: Int) {
        val ui = _state.value
        val ctx = appContext ?: return
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return
        if (index !in ui.links.indices) return
        val resumeAt = ui.positionMs
        scope.launch {
            loadDlnaAtIndex(ctx, dlna, index, resumeAt, allowAutoFallback = false)
        }
    }

    fun switchSubtitle(subIndex: Int) {
        val ui = _state.value
        val ctx = appContext ?: return
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device ?: return
        val normalized = if (subIndex in ui.subtitles.indices) subIndex else -1
        _state.update { it.copy(currentSubtitleIndex = normalized) }
        val resumeAt = ui.positionMs
        scope.launch {
            loadDlnaAtIndex(ctx, dlna, ui.currentLinkIndex, resumeAt, allowAutoFallback = false)
        }
    }

    fun adjustVolume(delta: Int) {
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
        stopDlnaOnly(context)
        disconnectChromecastOnly(context)
    }

    private fun stopDlnaOnly(context: Context) {
        val ui = _state.value
        val dlna = (ui.activeDevice as? TvDevice.Dlna)?.device
        pollJob?.cancel()
        pollJob = null

        if (dlna != null) {
            saveWatchProgress(ui.positionMs, ui.durationMs)
            scope.launch {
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
                errorMessage = null,
            )
        }
    }

    private fun disconnectChromecastOnly(context: Context) {
        if (!context.isCastApiAvailable()) return
        main {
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
                if (ui.isMediaLoaded) {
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
                        val newPos = pos?.positionMs?.takeIf { it > 0L } ?: current.positionMs
                        val newDur = pos?.durationMs?.takeIf { it > 0L } ?: current.durationMs
                        current.copy(
                            isPlaying = playing,
                            isBuffering = buffering,
                            positionMs = newPos,
                            durationMs = newDur,
                        )
                    }

                    val updated = _state.value
                    if (updated.durationMs > 0L && updated.positionMs > 0L) {
                        saveWatchProgress(updated.positionMs, updated.durationMs)
                    }
                }
                delay(1000L)
            }
        }
    }

    private fun saveWatchProgress(posMs: Long, durMs: Long) {
        val epId = _state.value.episodeId ?: return
        if (durMs <= 0L || posMs <= 0L) return
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(posMs - lastSavedPosMs) < 1500L && now - lastSavedAtMs < 3000L) return
        lastSavedPosMs = posMs
        lastSavedAtMs = now
        DataStoreHelper.setViewPos(epId, posMs, durMs)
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
