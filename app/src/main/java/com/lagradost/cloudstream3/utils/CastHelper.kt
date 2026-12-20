package com.lagradost.cloudstream3.utils

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.core.net.toUri
import androidx.media3.common.MimeTypes
import com.google.android.gms.cast.*
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.images.WebImage
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.cast.CastCodecs
import com.lagradost.cloudstream3.cast.CastFailoverOutcome
import com.lagradost.cloudstream3.cast.CastFailureDecision
import com.lagradost.cloudstream3.cast.CastLoadStatus
import com.lagradost.cloudstream3.cast.CastMediaPayload
import com.lagradost.cloudstream3.cast.CastMediaPolicy
import com.lagradost.cloudstream3.cast.CastProxyServer
import com.lagradost.cloudstream3.cast.CastSessionMonitor
import com.lagradost.cloudstream3.cast.CastStreamType
import com.lagradost.cloudstream3.cast.CastTrackPlan
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.MetadataHolder
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.Coroutines.main
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object CastHelper {
    fun interface CastLoadFailover {
        fun run(): CastFailoverOutcome
    }

    private const val CAST_PROBE_CACHE_TTL_MS = 60_000L
    private data class CachedCastProbe(
        val result: CastProxyServer.StreamProbeResult,
        val timestampMs: Long,
    )

    private val castProbeCache = ConcurrentHashMap<String, CachedCastProbe>()
    private val castProbeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Unknown containers (typically extensionless CDN URLs) are sniffed before cast preflight. */
    internal fun needsCastProbe(link: ExtractorLink): Boolean =
        link.type == ExtractorLinkType.VIDEO && CastCodecs.linkSupport(link) == null

    private fun castProbeKey(link: ExtractorLink): String = buildString {
        append(link.url)
        append('|')
        append(link.referer)
        append('|')
        append(link.headers.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" })
    }

    private fun getCachedCastProbe(link: ExtractorLink): CastProxyServer.StreamProbeResult? {
        val key = castProbeKey(link)
        val cached = castProbeCache[key] ?: return null
        if (System.currentTimeMillis() - cached.timestampMs > CAST_PROBE_CACHE_TTL_MS) {
            castProbeCache.remove(key, cached)
            return null
        }
        return cached.result
    }

    private fun putCachedCastProbe(link: ExtractorLink, result: CastProxyServer.StreamProbeResult) {
        if (castProbeCache.size > 64) {
            val now = System.currentTimeMillis()
            castProbeCache.entries.removeIf { now - it.value.timestampMs > CAST_PROBE_CACHE_TTL_MS }
        }
        castProbeCache[castProbeKey(link)] = CachedCastProbe(result, System.currentTimeMillis())
    }

    /**
     * Blocking probe for callers already on an IO dispatcher. Returns null when the link's
     * extension is already known and needs no extra network round-trip.
     */
    internal fun probeCastLink(link: ExtractorLink): CastProxyServer.StreamProbeResult? {
        if (!needsCastProbe(link)) return null
        getCachedCastProbe(link)?.let { return it }
        val result = CastProxyServer.probeStream(link)
        putCachedCastProbe(link, result)
        return result
    }

    internal fun clearCastProbeCacheForTest() {
        castProbeCache.clear()
    }

    fun getMediaInfo(
        epData: ResultEpisode,
        holder: MetadataHolder,
        index: Int,
        data: JSONObject?,
        subtitles: List<SubtitleData>,
        forceProxy: Boolean = false,
        selectedSubtitleIndex: Int = -1,
        isLive: Boolean = false,
        knownDurationMs: Long? = null,
        probe: CastProxyServer.StreamProbeResult? = null,
    ): CastMediaPayload {
        val link = holder.currentLinks[index]
        val movieMetadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE)
        movieMetadata.putString(
            MediaMetadata.KEY_SUBTITLE,
            if (holder.isMovie)
                "${link.name} ${Qualities.getStringByInt(link.quality)}"
            else
                (epData.name ?: "Episode ${epData.episode}") + " - ${link.name} ${Qualities.getStringByInt(link.quality)}"
        )

        holder.title?.let {
            movieMetadata.putString(MediaMetadata.KEY_TITLE, it)
        }

        val srcPoster = epData.poster ?: holder.poster
        if (srcPoster != null) {
            movieMetadata.addImage(WebImage(srcPoster.toUri()))
        }

        val ctx = context
        val castableTrackCount = subtitles.count { it.origin != SubtitleOrigin.EMBEDDED_IN_VIDEO }
        // The receiver needs CORS on the media stream as well as every track, so attaching
        // subtitles is itself a reason to serve the media through the proxy.
        val needsProxy = CastMediaPolicy.shouldProxyMedia(
            forceProxy = forceProxy,
            hasReferer = link.referer.isNotBlank(),
            hasHeaders = link.headers.isNotEmpty(),
            castableTrackCount = castableTrackCount,
        ) || probe?.extension == "m3u8"
        val proxyEntry = if (ctx != null && needsProxy) {
            CastProxyServer.registerStream(link, subtitles, probe)
        } else null
        // DASH manifests are not rewritten by the LAN proxy, so relative segment URLs would
        // resolve against the phone and 404. Keep the media direct for DASH and use the proxy
        // only for its subtitle tracks.
        val mediaUrl = if (ctx != null && needsProxy && proxyEntry != null &&
            link.type != ExtractorLinkType.DASH
        ) {
            CastProxyServer.getMediaUrl(ctx, proxyEntry) ?: link.url
        } else {
            link.url
        }
        val usedMediaProxy = mediaUrl != link.url

        val trackPlan = CastTrackPlan.build(subtitles, selectedSubtitleIndex) { i ->
            val original = subtitles[i].url
            if (ctx != null && proxyEntry != null) {
                CastProxyServer.getSubtitleUrl(ctx, proxyEntry, i, format = "vtt") ?: original
            } else {
                original
            }
        }
        val tracks = trackPlan.tracks.map { track ->
            MediaTrack.Builder(track.id, MediaTrack.TYPE_TEXT)
                .setName(track.name)
                .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(track.url)
                .setContentType("text/vtt")
                .apply { track.language?.let { setLanguage(it) } }
                .build()
        }

        val ext = probe?.extension ?: CastProxyServer.inferExtension(link)
        val contentType = when {
            probe != null && probe.mimeType.isNotBlank() -> probe.mimeType
            link.type == ExtractorLinkType.M3U8 -> MimeTypes.APPLICATION_M3U8
            link.type == ExtractorLinkType.DASH -> MimeTypes.APPLICATION_MPD
            else -> when (ext) {
                "mkv" -> "video/x-matroska"
                "webm" -> MimeTypes.VIDEO_WEBM
                "ts" -> "video/mp2t"
                "m3u8" -> MimeTypes.APPLICATION_M3U8
                "mpd" -> MimeTypes.APPLICATION_MPD
                else -> MimeTypes.VIDEO_MP4
            }
        }

        val builder = MediaInfo.Builder(mediaUrl)
            .setStreamType(
                when (CastMediaPolicy.streamType(isLive)) {
                    CastStreamType.LIVE -> MediaInfo.STREAM_TYPE_LIVE
                    CastStreamType.BUFFERED -> MediaInfo.STREAM_TYPE_BUFFERED
                }
            )
            .setContentType(contentType)
            .setMetadata(movieMetadata)
            .setMediaTracks(tracks)
        data?.let {
            builder.setCustomData(it)
        }
        if (!isLive) {
            knownDurationMs?.takeIf { it > 0L }?.let { builder.setStreamDuration(it) }
        }

        return CastMediaPayload(builder.build(), trackPlan, usedMediaProxy)
    }

    fun awaitLinks(
        pending: PendingResult<RemoteMediaClient.MediaChannelResult>?,
        timeoutMs: Long = CastMediaPolicy.LOAD_TIMEOUT_MS,
        callback: (Boolean) -> Unit
    ) {
        if (pending == null) {
            // RemoteMediaClient.load()/queueAppendItem() return null when the request could not be
            // dispatched at all. That must take the same failure path as an async load error,
            // otherwise mirror fallback, queue cleanup and buffering state wait forever.
            invokeFailureCallback(callback)
            return
        }
        main {
            // Resolve the failure first, then invoke the callback outside the try block. A
            // fallback callback may itself throw (re-entrant load); keeping it inside the try
            // would run the callback a second time and start two competing cast sessions.
            val failed = try {
                val res = awaitPendingResult(pending, timeoutMs)
                if (res == null) {
                    Log.w("CastHelper", "Cast load timed out after ${timeoutMs}ms")
                    true
                } else if (CastLoadStatus.isFailure(res.status.statusCode)) {
                    Log.w(
                        "CastHelper",
                        "Cast load failed (code=${res.status.statusCode}, message=${res.status.statusMessage})"
                    )
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                // A dropped Cast connection must still trigger the mirror fallback.
                Log.w("CastHelper", "Cast load threw: ${e.message}")
                true
            }
            if (failed) {
                invokeFailureCallback(callback)
            }
        }
    }

    private fun invokeFailureCallback(callback: (Boolean) -> Unit) {
        runCatching { callback.invoke(true) }
            .onFailure { Log.w("CastHelper", "Cast fallback callback threw: ${it.message}") }
    }

    /**
     * Waits for a GMS request without blocking a coroutine thread in [PendingResult.await].
     * Blocking await is not cancellable, so a hung Cast load previously defeated the timeout.
     * The result callback completes [CompletableDeferred]; timeout/cancellation cancels the
     * pending request instead of leaving both the request and the caller stuck.
     */
    private suspend fun awaitPendingResult(
        pending: PendingResult<RemoteMediaClient.MediaChannelResult>,
        timeoutMs: Long,
    ): RemoteMediaClient.MediaChannelResult? = awaitCallbackOrTimeout<RemoteMediaClient.MediaChannelResult>(
        timeoutMs = timeoutMs,
        register = { onResult ->
            pending.setResultCallback { result -> onResult(result) }
        },
        cancel = { runCatching { pending.cancel() } },
    )

    /**
     * Bridges a callback API to a cancellable suspend wait. Kept separate from GMS types so the
     * timeout/cancel contract is JVM-testable.
     */
    internal suspend fun <T : Any> awaitCallbackOrTimeout(
        timeoutMs: Long,
        register: ((T?) -> Unit) -> Unit,
        cancel: () -> Unit,
    ): T? {
        val deferred = CompletableDeferred<T?>()
        register { result -> deferred.complete(result) }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            if (!deferred.isCompleted) {
                deferred.cancel()
                cancel()
            }
        }
    }

    /**
     * Builds Cast media info for a downloaded/local file already registered with the HTTP proxy.
     * Local files have no mirror list, so subtitles and the file itself are served by the same
     * loopback/LAN proxy used for online streams.
     */
    fun getLocalMediaInfo(
        context: Context,
        entry: CastProxyServer.StreamEntry,
        title: String?,
        subtitle: String?,
        poster: String?,
        selectedSubtitleIndex: Int = -1,
        durationMs: Long? = null,
    ): CastMediaPayload? {
        val mediaUrl = CastProxyServer.getMediaUrl(context, entry) ?: return null
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE)
        title?.takeIf { it.isNotBlank() }?.let {
            metadata.putString(MediaMetadata.KEY_TITLE, it)
        }
        subtitle?.takeIf { it.isNotBlank() }?.let {
            metadata.putString(MediaMetadata.KEY_SUBTITLE, it)
        }
        poster?.takeIf { it.isNotBlank() }?.let {
            metadata.addImage(WebImage(it.toUri()))
        }

        val trackPlan = CastTrackPlan.build(entry.subtitles, selectedSubtitleIndex) { i ->
            CastProxyServer.getSubtitleUrl(context, entry, i, format = "vtt") ?: entry.subtitles[i].url
        }
        val tracks = trackPlan.tracks.map { track ->
            MediaTrack.Builder(track.id, MediaTrack.TYPE_TEXT)
                .setName(track.name)
                .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(track.url)
                .setContentType("text/vtt")
                .apply { track.language?.let { setLanguage(it) } }
                .build()
        }

        val builder = MediaInfo.Builder(mediaUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(entry.mimeType)
            .setMetadata(metadata)
            .setMediaTracks(tracks)
        durationMs?.takeIf { it > 0L }?.let { builder.setStreamDuration(it) }

        return CastMediaPayload(builder.build(), trackPlan, usedMediaProxy = true)
    }

    fun CastSession?.startLocalCast(
        context: Context,
        entry: CastProxyServer.StreamEntry,
        title: String?,
        poster: String?,
        startTime: Long? = null,
        selectedSubtitleIndex: Int = -1,
        durationMs: Long? = null,
        onFailure: (() -> Boolean)? = null,
    ): Boolean {
        try {
            if (this == null) return false
            val client = this.remoteMediaClient ?: return false
            val subtitle = "Local file • ${entry.extension.uppercase()}"
            val payload = getLocalMediaInfo(
                context,
                entry,
                title,
                subtitle,
                poster,
                selectedSubtitleIndex,
                durationMs,
            ) ?: return false
            val request = MediaLoadRequestData.Builder()
                .setMediaInfo(payload.mediaInfo)
                .setAutoplay(true)
                .setCurrentTime(startTime ?: 0L)
            payload.trackPlan.activeTrackId?.let { request.setActiveTrackIds(longArrayOf(it)) }
            CastSessionMonitor.onNewCastLoad(payload.mediaInfo)
            awaitLinks(client.load(request.build())) {
                val handledByFallback = onFailure?.invoke() == true
                if (!handledByFallback) {
                    showToast(
                        "Chromecast could not play this file. Try another source.",
                        Toast.LENGTH_LONG
                    )
                }
            }
            return true
        } catch (e: Exception) {
            logError(e)
            return false
        }
    }

    fun CastSession?.startCast(
        apiName: String,
        isMovie: Boolean,
        title: String?,
        poster: String?,
        currentEpisodeIndex: Int,
        episodes: List<ResultEpisode>,
        currentLinks: List<ExtractorLink>,
        subtitles: List<SubtitleData>,
        startIndex: Int? = null,
        startTime: Long? = null,
        triedProxyFallback: Boolean = false,
        attemptCount: Int = 0,
        selectedSubtitleIndex: Int = -1,
        isLive: Boolean = false,
        knownDurationMs: Long? = null,
        isCurrentAttempt: () -> Boolean = { true },
        onAllLinksFailed: (() -> Boolean)? = null,
        onFailoverReady: ((CastLoadFailover) -> Unit)? = null,
        probe: CastProxyServer.StreamProbeResult? = null,
    ): Boolean {
        try {
            if (this == null) return false
            if (!isCurrentAttempt()) return false
            if (episodes.isEmpty()) return false
            if (currentLinks.isEmpty()) return false
            if (currentEpisodeIndex !in episodes.indices) return false

            val index = if (startIndex == null || startIndex < 0 || startIndex >= currentLinks.size) 0 else startIndex
            if (index !in currentLinks.indices) return false
            val link = currentLinks[index]

            // Extensionless CDN URLs (common on HubCloud/Pixeldrain) don't advertise whether they
            // are MP4, MKV or HLS. Sniff the first bytes off the main thread before preflight and
            // before building MediaInfo, otherwise an MKV gets mislabeled as MP4 and fails on TV.
            if (probe == null && needsCastProbe(link)) {
                castProbeScope.launch {
                    val resolvedProbe = try {
                        probeCastLink(link)
                    } catch (e: Exception) {
                        Log.w("CastHelper", "Cast probe failed for ${link.name}: ${e.message}")
                        null
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (!isCurrentAttempt()) return@withContext
                        val started = startCastResolved(
                            apiName = apiName,
                            isMovie = isMovie,
                            title = title,
                            poster = poster,
                            currentEpisodeIndex = currentEpisodeIndex,
                            episodes = episodes,
                            currentLinks = currentLinks,
                            subtitles = subtitles,
                            index = index,
                            startTime = startTime,
                            triedProxyFallback = triedProxyFallback,
                            attemptCount = attemptCount,
                            selectedSubtitleIndex = selectedSubtitleIndex,
                            isLive = isLive,
                            knownDurationMs = knownDurationMs,
                            isCurrentAttempt = isCurrentAttempt,
                            onAllLinksFailed = onAllLinksFailed,
                            onFailoverReady = onFailoverReady,
                            probe = resolvedProbe,
                        )
                        if (!started) {
                            // startCast already reported true to the caller before this probe
                            // ran, so finish the failure path here instead of leaving the UI
                            // buffering with no load in flight.
                            val handledByFallback = onAllLinksFailed?.invoke() == true
                            if (!handledByFallback) {
                                showToast(
                                    "Chromecast could not play this format. Try another source.",
                                    Toast.LENGTH_LONG
                                )
                            }
                        }
                    }
                }
                return true
            }

            return startCastResolved(
                apiName = apiName,
                isMovie = isMovie,
                title = title,
                poster = poster,
                currentEpisodeIndex = currentEpisodeIndex,
                episodes = episodes,
                currentLinks = currentLinks,
                subtitles = subtitles,
                index = index,
                startTime = startTime,
                triedProxyFallback = triedProxyFallback,
                attemptCount = attemptCount,
                selectedSubtitleIndex = selectedSubtitleIndex,
                isLive = isLive,
                knownDurationMs = knownDurationMs,
                isCurrentAttempt = isCurrentAttempt,
                onAllLinksFailed = onAllLinksFailed,
                onFailoverReady = onFailoverReady,
                probe = probe,
            )
        } catch (e: Exception) {
            logError(e)
            return false
        }
    }

    private fun CastSession?.startCastResolved(
        apiName: String,
        isMovie: Boolean,
        title: String?,
        poster: String?,
        currentEpisodeIndex: Int,
        episodes: List<ResultEpisode>,
        currentLinks: List<ExtractorLink>,
        subtitles: List<SubtitleData>,
        index: Int,
        startTime: Long?,
        triedProxyFallback: Boolean,
        attemptCount: Int,
        selectedSubtitleIndex: Int,
        isLive: Boolean,
        knownDurationMs: Long?,
        isCurrentAttempt: () -> Boolean,
        onAllLinksFailed: (() -> Boolean)?,
        onFailoverReady: ((CastLoadFailover) -> Unit)?,
        probe: CastProxyServer.StreamProbeResult?,
    ): Boolean {
        try {
            if (this == null) return false
            if (!isCurrentAttempt()) return false
            if (episodes.isEmpty() || currentLinks.isEmpty()) return false
            if (currentEpisodeIndex !in episodes.indices) return false
            if (index !in currentLinks.indices) return false

            val epData = episodes[currentEpisodeIndex]
            val link = currentLinks[index]

            // Matroska/AVI and friends have no decoder in the Default Media Receiver. Skip them
            // before a load attempt so the next mirror is tried in milliseconds, instead of after
            // a receiver timeout. Probe failures (dead/HTML links) are skipped the same way.
            val support = when {
                probe != null && !probe.isPlayable -> false
                probe != null -> CastCodecs.probedSupport(link, probe)
                else -> CastCodecs.linkSupport(link)
            }
            if (support == false) {
                val nextIndex = index + 1
                if (nextIndex < currentLinks.size) {
                    return startCast(
                        apiName,
                        isMovie,
                        title,
                        poster,
                        currentEpisodeIndex,
                        episodes,
                        currentLinks,
                        subtitles,
                        startIndex = nextIndex,
                        startTime = startTime,
                        triedProxyFallback = false,
                        attemptCount = attemptCount,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        isLive = isLive,
                        knownDurationMs = knownDurationMs,
                        isCurrentAttempt = isCurrentAttempt,
                        onAllLinksFailed = onAllLinksFailed,
                        onFailoverReady = onFailoverReady,
                    )
                }
                val handledByFallback = onAllLinksFailed?.invoke() == true
                if (!handledByFallback) {
                    showToast(
                        "Chromecast could not play this format. Try another source.",
                        Toast.LENGTH_LONG
                    )
                }
                return true
            }

            val client = this.remoteMediaClient ?: return false

            val holder =
                MetadataHolder(
                    apiName,
                    isMovie,
                    title,
                    poster,
                    currentEpisodeIndex,
                    episodes,
                    currentLinks,
                    subtitles
                )

            val payload = getMediaInfo(
                epData,
                holder,
                index,
                JSONObject(holder.toJson()),
                subtitles,
                forceProxy = triedProxyFallback,
                selectedSubtitleIndex = selectedSubtitleIndex,
                isLive = isLive,
                knownDurationMs = knownDurationMs,
                probe = probe,
            )

            val request = MediaLoadRequestData.Builder()
                .setMediaInfo(payload.mediaInfo)
                .setAutoplay(true)
                .setCurrentTime(startTime ?: 0L)
            payload.trackPlan.activeTrackId?.let { request.setActiveTrackIds(longArrayOf(it)) }

            // A load can fail either synchronously/asynchronously in its PendingResult or later on
            // the receiver as IDLE/ERROR after the SDK accepted the request. Both paths race to
            // handle the same attempt exactly once, then advance mirrors under the shared cap.
            val attemptSettled = AtomicBoolean(false)
            fun nextAttempt(): CastFailoverOutcome {
                val decision = CastMediaPolicy.nextAttemptAfterFailure(
                    linkIndex = index,
                    attemptsUsed = attemptCount,
                    linkCount = currentLinks.size,
                    triedProxyFallback = triedProxyFallback,
                    usedMediaProxy = payload.usedMediaProxy,
                    isDash = link.type == ExtractorLinkType.DASH,
                )
                val started = when (decision) {
                    is CastFailureDecision.RetrySameLink -> startCast(
                        apiName,
                        isMovie,
                        title,
                        poster,
                        currentEpisodeIndex,
                        episodes,
                        currentLinks,
                        subtitles,
                        startIndex = index,
                        startTime = startTime,
                        triedProxyFallback = true,
                        attemptCount = decision.nextAttemptCount,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        isLive = isLive,
                        knownDurationMs = knownDurationMs,
                        isCurrentAttempt = isCurrentAttempt,
                        onAllLinksFailed = onAllLinksFailed,
                        onFailoverReady = onFailoverReady,
                        probe = probe,
                    )

                    is CastFailureDecision.NextMirror -> startCast(
                        apiName,
                        isMovie,
                        title,
                        poster,
                        currentEpisodeIndex,
                        episodes,
                        currentLinks,
                        subtitles,
                        startIndex = decision.linkIndex,
                        startTime = startTime,
                        triedProxyFallback = false,
                        attemptCount = decision.nextAttemptCount,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        isLive = isLive,
                        knownDurationMs = knownDurationMs,
                        isCurrentAttempt = isCurrentAttempt,
                        onAllLinksFailed = onAllLinksFailed,
                        onFailoverReady = onFailoverReady,
                    )

                    CastFailureDecision.Exhausted -> {
                        val handledByFallback = onAllLinksFailed?.invoke() == true
                        if (!handledByFallback) {
                            showToast(
                                "Chromecast could not play this format. Try another source.",
                                Toast.LENGTH_LONG
                            )
                        }
                        return CastFailoverOutcome.EXHAUSTED
                    }
                }
                if (!started && isCurrentAttempt()) {
                    val handledByFallback = onAllLinksFailed?.invoke() == true
                    if (!handledByFallback) {
                        showToast(
                            "Chromecast could not play this format. Try another source.",
                            Toast.LENGTH_LONG
                        )
                    }
                    return CastFailoverOutcome.EXHAUSTED
                }
                return if (isCurrentAttempt()) CastFailoverOutcome.RETRYING else CastFailoverOutcome.IGNORED
            }

            // Start a fresh receiver error window at the real dispatch point (after any async
            // probe), so stale IDLE_ERROR statuses from the previous mirror cannot consume a retry.
            CastSessionMonitor.onNewCastLoad(payload.mediaInfo)
            val pending = client.load(request.build())
            if (pending != null) {
                onFailoverReady?.invoke(CastLoadFailover {
                    if (!isCurrentAttempt() || !attemptSettled.compareAndSet(false, true)) {
                        CastFailoverOutcome.IGNORED
                    } else {
                        nextAttempt()
                    }
                })
            }
            awaitLinks(pending) {
                if (!isCurrentAttempt()) return@awaitLinks
                if (!attemptSettled.compareAndSet(false, true)) return@awaitLinks
                nextAttempt()
            }
            return true
        } catch (e: Exception) {
            logError(e)
            return false
        }
    }
}
