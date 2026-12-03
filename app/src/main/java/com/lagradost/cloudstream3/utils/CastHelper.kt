package com.lagradost.cloudstream3.utils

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
import com.lagradost.cloudstream3.cast.CastProxyServer
import com.lagradost.cloudstream3.cast.CastProxyService
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.MetadataHolder
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.Coroutines.main
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

object CastHelper {
    fun getMediaInfo(
        epData: ResultEpisode,
        holder: MetadataHolder,
        index: Int,
        data: JSONObject?,
        subtitles: List<SubtitleData>,
        forceProxy: Boolean = false,
    ): MediaInfo {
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
        val needsProxy = forceProxy || link.referer.isNotBlank() || link.headers.isNotEmpty()
        val proxyEntry = if (ctx != null && (needsProxy || subtitles.isNotEmpty())) {
            CastProxyServer.registerStream(link, subtitles)
        } else null

        val mediaUrl = if (ctx != null && needsProxy && proxyEntry != null) {
            CastProxyServer.getMediaUrl(ctx, proxyEntry)?.also {
                CastProxyService.start(ctx)
            } ?: link.url
        } else {
            link.url
        }

        var subIndex = 0
        val tracks = subtitles.mapIndexed { i, it ->
            val subUrl = if (ctx != null && proxyEntry != null) {
                CastProxyServer.getSubtitleUrl(ctx, proxyEntry, i, format = "vtt") ?: it.url
            } else {
                it.url
            }
            MediaTrack.Builder(subIndex++.toLong(), MediaTrack.TYPE_TEXT)
                .setName(it.name)
                .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(subUrl)
                .setContentType("text/vtt")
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
                else -> MimeTypes.VIDEO_MP4
            }
        }

        val builder = MediaInfo.Builder(mediaUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(contentType)
            .setMetadata(movieMetadata)
            .setMediaTracks(tracks)
        data?.let {
            builder.setCustomData(data)
        }

        return builder.build()
    }

    fun awaitLinks(
        pending: PendingResult<RemoteMediaClient.MediaChannelResult>?,
        callback: (Boolean) -> Unit
    ) {
        if (pending == null) return
        main {
            val res = withContext(Dispatchers.IO) { pending.await() }
            when (res.status.statusCode) {
                CastStatusCodes.FAILED, CastStatusCodes.CANCELED -> {
                    callback.invoke(true)
                    Log.w("CastHelper", "Failed to load next item (code=${res.status.statusCode})")
                }
                else -> Unit
            }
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
    ): Boolean {
        try {
            if (this == null) return false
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

            val mediaItem =
                getMediaInfo(epData, holder, index, JSONObject(holder.toJson()), subtitles, forceProxy = triedProxyFallback)

            awaitLinks(
                this.remoteMediaClient?.load(
                    MediaLoadRequestData.Builder().setMediaInfo(mediaItem)
                        .setAutoplay(true)
                        .setCurrentTime(startTime ?: 0L).build()
                )
            ) {
                if (!triedProxyFallback) {
                    startCast(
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
                        triedProxyFallback = true
                    )
                } else if (currentLinks.size > index + 1) {
                    startCast(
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
                        triedProxyFallback = false
                    )
                } else {
                    showToast(
                        "Chromecast could not play this format. Try DLNA mode or another source.",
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
}