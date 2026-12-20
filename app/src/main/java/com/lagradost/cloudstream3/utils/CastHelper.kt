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
import com.lagradost.cloudstream3.cast.CastLoadStatus
import com.lagradost.cloudstream3.cast.CastMediaPayload
import com.lagradost.cloudstream3.cast.CastMediaPolicy
import com.lagradost.cloudstream3.cast.CastProxyServer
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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

object CastHelper {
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
        )
        val proxyEntry = if (ctx != null && needsProxy) {
            CastProxyServer.registerStream(link, subtitles)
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

        val ext = CastProxyServer.inferExtension(link)
        val contentType = when (link.type) {
            ExtractorLinkType.M3U8 -> MimeTypes.APPLICATION_M3U8
            ExtractorLinkType.DASH -> MimeTypes.APPLICATION_MPD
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
    ): Boolean {
        try {
            if (this == null) return false
            if (!isCurrentAttempt()) return false
            if (episodes.isEmpty()) return false
            if (currentLinks.isEmpty()) return false
            if (currentEpisodeIndex !in episodes.indices) return false

            val epData = episodes[currentEpisodeIndex]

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

            val index = if (startIndex == null || startIndex < 0 || startIndex >= currentLinks.size) 0 else startIndex
            if (index !in currentLinks.indices) return false

            // Matroska/AVI and friends have no decoder in the Default Media Receiver. Skip them
            // before a load attempt so the next mirror is tried in milliseconds, instead of after
            // a receiver timeout.
            if (CastCodecs.linkSupport(currentLinks[index]) == false) {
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
                        nextIndex,
                        startTime,
                        triedProxyFallback = false,
                        attemptCount = attemptCount,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        isLive = isLive,
                        knownDurationMs = knownDurationMs,
                        isCurrentAttempt = isCurrentAttempt,
                        onAllLinksFailed = onAllLinksFailed,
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
            )

            val nextAttempt = attemptCount + 1
            // No second protocol to hand off to, so every mirror gets one try.
            val attemptCapReached =
                nextAttempt >= CastMediaPolicy.MAX_ATTEMPTS

            val request = MediaLoadRequestData.Builder()
                .setMediaInfo(payload.mediaInfo)
                .setAutoplay(true)
                .setCurrentTime(startTime ?: 0L)
            payload.trackPlan.activeTrackId?.let { request.setActiveTrackIds(longArrayOf(it)) }

            awaitLinks(client.load(request.build())) {
                if (!isCurrentAttempt()) return@awaitLinks
                when {
                    // Only worth a second attempt on the same link when the first one went
                    // direct: the proxy retry is a no-op when it was already proxied, and DASH
                    // manifests cannot be served through the proxy at all.
                    !attemptCapReached && !triedProxyFallback && !payload.usedMediaProxy &&
                        currentLinks[index].type != ExtractorLinkType.DASH -> startCast(
                        apiName,
                        isMovie,
                        title,
                        poster,
                        currentEpisodeIndex,
                        episodes,
                        currentLinks,
                        subtitles,
                        index,
                        startTime,
                        triedProxyFallback = true,
                        attemptCount = nextAttempt,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        isLive = isLive,
                        knownDurationMs = knownDurationMs,
                        isCurrentAttempt = isCurrentAttempt,
                        onAllLinksFailed = onAllLinksFailed,
                    )

                    !attemptCapReached && currentLinks.size > index + 1 -> startCast(
                        apiName,
                        isMovie,
                        title,
                        poster,
                        currentEpisodeIndex,
                        episodes,
                        currentLinks,
                        subtitles,
                        index + 1,
                        startTime,
                        triedProxyFallback = false,
                        attemptCount = nextAttempt,
                        selectedSubtitleIndex = selectedSubtitleIndex,
                        isLive = isLive,
                        knownDurationMs = knownDurationMs,
                        isCurrentAttempt = isCurrentAttempt,
                        onAllLinksFailed = onAllLinksFailed,
                    )

                    else -> {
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
        } catch (e: Exception) {
            logError(e)
            return false
        }
    }
}
