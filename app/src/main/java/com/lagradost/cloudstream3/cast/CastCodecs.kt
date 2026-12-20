package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType

/**
 * Conservative container preflight for Google Cast's Default Media Receiver.
 *
 * The receiver documents MP4, WebM, MP3, AAC, FLAC, WAV, HLS and DASH. It does not play
 * Matroska, AVI, WMV, FLV or MPEG-PS. Rather than fail on the TV after a timeout, callers can
 * skip those files with a clear error instead of letting the receiver time out on them.
 *
 * Matching is tri-state so uncertainty never blocks a legitimate cast:
 *  - `true`  known to be in the receiver's container set
 *  - `false` known not to be
 *  - `null`  unknown, attempt it and let the existing failure fallback decide
 */
object CastCodecs {
    private val CHROMECAST_CONTAINERS = setOf(
        "mp4", "m4v", "webm", "m3u8", "mpd",
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga",
    )

    private val NOT_CHROMECAST_CONTAINERS = setOf(
        "mkv", "avi", "wmv", "flv", "mpg", "mpeg", "vob", "rmvb", "divx",
    )

    private val CHROMECAST_MIME_TYPES = setOf(
        "video/mp4", "video/webm", "audio/mp4", "audio/mpeg", "audio/webm",
        "audio/flac", "audio/wav", "audio/ogg", "application/vnd.apple.mpegurl",
        "application/x-mpegurl", "application/dash+xml",
    )

    private val NOT_CHROMECAST_MIME_TYPES = setOf(
        "video/x-matroska", "video/x-msvideo", "video/x-ms-wmv", "video/x-flv",
        "video/mpeg", "video/mp2p",
    )

    fun chromecastSupport(extension: String?, mimeType: String? = null): Boolean? {
        val ext = extension?.trim()?.lowercase().orEmpty()
        if (ext in CHROMECAST_CONTAINERS) return true
        if (ext in NOT_CHROMECAST_CONTAINERS) return false

        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mime.isEmpty() || !mime.contains('/')) return null
        if (mime in CHROMECAST_MIME_TYPES) return true
        if (mime in NOT_CHROMECAST_MIME_TYPES) return false
        return null
    }

    /**
     * Preflight for an online mirror, using only what the link itself declares.
     *
     * The URL extension is authoritative; the display name is the fallback. Anything genuinely
     * unknown returns null so the receiver still gets a chance, because a missing extension on a
     * CDN URL says nothing about the container.
     */
    fun linkSupport(link: ExtractorLink): Boolean? {
        when (link.type) {
            ExtractorLinkType.M3U8, ExtractorLinkType.DASH -> return true
            else -> Unit
        }
        val path = link.url.substringBefore('?').substringBefore('#').lowercase()
        val fromPath = KNOWN_EXTENSIONS.firstOrNull { path.endsWith(".$it") }
        val ext = fromPath ?: if (link.name.contains("mkv", ignoreCase = true)) "mkv" else null
        val mime = when (ext) {
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "wmv" -> "video/x-ms-wmv"
            "flv" -> "video/x-flv"
            "mpg", "mpeg", "vob" -> "video/mpeg"
            "webm" -> "video/webm"
            "mp4", "m4v", "mov" -> "video/mp4"
            "ts" -> "video/mp2t"
            else -> null
        }
        return chromecastSupport(ext, mime)
    }

    /**
     * Combines a live probe result with the link metadata. The sniffed bytes are authoritative
     * for extensionless/redirected URLs, with the URL/name declaration as fallback.
     */
    fun probedSupport(link: ExtractorLink, probe: CastProxyServer.StreamProbeResult): Boolean? =
        chromecastSupport(probe.extension, probe.mimeType) ?: linkSupport(link)

    private val KNOWN_EXTENSIONS = listOf(
        "mkv", "avi", "wmv", "flv", "mpg", "mpeg", "vob", "rmvb", "divx",
        "mp4", "m4v", "mov", "webm", "ts", "m3u8", "mpd",
    )
}
