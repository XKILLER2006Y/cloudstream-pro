package com.lagradost.cloudstream3.extractors

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.workerDispatcher
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import java.net.HttpURLConnection
import java.net.URL

actual open class YoutubeExtractor actual constructor() : ExtractorApi() {

    private companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/116.0.0.0 Safari/537.36"
        private val newPipeInitLock = Any()

        private fun ensureNewPipeInitialized() {
            if (NewPipe.getDownloader() != null) return
            synchronized(newPipeInitLock) {
                if (NewPipe.getDownloader() == null) {
                    NewPipe.init(DefaultNewPipeDownloader)
                }
            }
        }

        private object DefaultNewPipeDownloader : Downloader() {
            override fun execute(request: Request): Response {
                val connection = URL(request.url()).openConnection() as HttpURLConnection
                return try {
                    connection.requestMethod = request.httpMethod()
                    connection.connectTimeout = 30_000
                    connection.readTimeout = 30_000
                    connection.instanceFollowRedirects = true
                    connection.setRequestProperty("User-Agent", USER_AGENT)
                    for ((headerName, headerValues) in request.headers()) {
                        if (headerValues.isNotEmpty()) {
                            connection.setRequestProperty(headerName, headerValues.joinToString(", "))
                        }
                    }
                    val dataToSend = request.dataToSend()
                    if (dataToSend != null) {
                        connection.doOutput = true
                        connection.outputStream.use { it.write(dataToSend) }
                    }
                    val code = connection.responseCode
                    if (code == 429) {
                        throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                    }
                    val stream = if (code >= 400) connection.errorStream else connection.inputStream
                    val responseBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val responseHeaders = connection.headerFields.filterKeys { it != null }
                    Response(
                        code,
                        connection.responseMessage.orEmpty(),
                        responseHeaders,
                        responseBody,
                        connection.url.toString(),
                    )
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    actual override val mainUrl = "https://www.youtube.com"
    actual override val name = "YouTube"
    actual override val requiresReferer = false

    actual override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val videoId = extractYouTubeId(url)
        val watchUrl = "$mainUrl/watch?v=$videoId"

        val info = withContext(workerDispatcher) {
            ensureNewPipeInitialized()
            StreamInfo.getInfo(watchUrl)
        }
        val isLive = info.streamType == StreamType.LIVE_STREAM
            || info.streamType == StreamType.AUDIO_LIVE_STREAM
            || info.streamType == StreamType.POST_LIVE_STREAM
            || info.streamType == StreamType.POST_LIVE_AUDIO_STREAM

        if (isLive && info.hlsUrl != null) {
            callback(
                newExtractorLink(
                    source = name,
                    name = "YouTube Live",
                    url = info.hlsUrl
                ) {
                    type = ExtractorLinkType.M3U8
                }
            )
        } else {
            processVideo(info, subtitleCallback, callback)
        }
    }

    private suspend fun processVideo(
        info: StreamInfo,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val videoOnlyStreams = info.videoOnlyStreams.orEmpty()
        val muxedStreams = info.videoStreams.orEmpty()
        val audioStreams = info.audioStreams.orEmpty()

        videoOnlyStreams.forEach { video ->
            callback(
                newExtractorLink(
                    source = name,
                    name = "YouTube ${normalizeCodec(video.codec)}",
                    url = video.content
                ) {
                    quality = video.height
                    audioTracks = audioStreams.map { newAudioFile(it.content) }
                }
            )
        }

        if (videoOnlyStreams.isEmpty()) {
            muxedStreams.forEach { video ->
                callback(
                    newExtractorLink(
                        source = name,
                        name = "YouTube ${normalizeCodec(video.codec)}",
                        url = video.content
                    ) {
                        quality = video.height
                    }
                )
            }
        }

        info.subtitles.orEmpty().forEach { subtitle ->
            subtitleCallback(
                newSubtitleFile(
                    lang = subtitle.displayLanguageName
                        ?: subtitle.languageTag
                        ?: "Unknown",
                    url = subtitle.content
                )
            )
        }

        return videoOnlyStreams.isNotEmpty() || muxedStreams.isNotEmpty()
    }

    private fun extractYouTubeId(url: String): String {
        val regex = Regex(
            "(?:youtu\\.be/|youtube(?:-nocookie)?\\.com/(?:[^#]*?[?&]v=|v/|u/\\w/|embed/|shorts/|live/))([\\w-]{11})"
        )

        return regex.find(url)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("Invalid YouTube URL: $url")
    }

    private fun normalizeCodec(codec: String?): String {
        if (codec.isNullOrBlank()) return ""
        val c = codec.lowercase()
        return when {
            c.startsWith("av01") -> "AV1"
            c.startsWith("vp9") -> "VP9"
            c.startsWith("avc1") || c.startsWith("h264") -> "H264"
            c.startsWith("hev1") || c.startsWith("hvc1") || c.startsWith("hevc") -> "H265"
            else -> codec.substringBefore('.').uppercase()
        }
    }
}
