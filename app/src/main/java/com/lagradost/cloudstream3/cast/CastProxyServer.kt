package com.lagradost.cloudstream3.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Lightweight local HTTP/1.1 streaming proxy bound on all interfaces (`0.0.0.0:<ephemeralPort>`).
 *
 * Bridges CloudStream [ExtractorLink] streams (which often require custom Referer, User-Agent,
 * cookies, or redirect resolution and lack CORS / DLNA headers) to smart TVs on the same Wi-Fi:
 * - Full HTTP `Range` (`206 Partial Content`, `Accept-Ranges: bytes`) for `-10s/+10s` seeking & resume
 * - `HEAD` and `OPTIONS` support for DLNA renderers & media probes
 * - `Access-Control-Allow-Origin: *` + `Access-Control-Allow-Private-Network: true`
 * - `transferMode.dlna.org: Streaming` + `contentFeatures.dlna.org` for Sony/Samsung/LG TVs
 * - On-the-fly HLS (`.m3u8`) playlist & key URI rewriting
 * - On-the-fly `.srt` <-> `.vtt` subtitle conversion
 */
object CastProxyServer {
    private const val TAG = "CastProxyServer"
    private const val BUFFER_SIZE = 64 * 1024

    data class StreamEntry(
        val token: String,
        val link: ExtractorLink,
        val subtitles: List<SubtitleData>,
        val mimeType: String,
        val extension: String,
        val supportsRange: Boolean = true,
    )

    data class StreamProbeResult(
        val isPlayable: Boolean,
        val supportsRange: Boolean,
        val extension: String,
        val mimeType: String,
        val speedBytesPerSec: Long = 0L,
    )

    private val streamClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .cache(null)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val probeClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .cache(null)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val sessions = ConcurrentHashMap<String, StreamEntry>()
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var clientExecutor: ExecutorService? = null

    @Volatile
    var port: Int = 0
        private set

    @Synchronized
    fun ensureStarted(): Int {
        val existing = serverSocket
        if (existing != null && !existing.isClosed && port > 0) {
            return port
        }
        val sock = ServerSocket(0)
        sock.reuseAddress = true
        serverSocket = sock
        port = sock.localPort
        clientExecutor = Executors.newCachedThreadPool()
        acceptThread = Thread({
            while (!sock.isClosed) {
                try {
                    val client = sock.accept()
                    client.soTimeout = 60_000
                    client.tcpNoDelay = true
                    clientExecutor?.execute {
                        handleClient(client)
                    }
                } catch (_: SocketException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "Accept error: ${e.message}")
                }
            }
        }, "CastProxyAccept").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "Started CastProxyServer on port $port")
        return port
    }

    @Synchronized
    fun stop() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        port = 0
        acceptThread = null
        clientExecutor?.shutdownNow()
        clientExecutor = null
        sessions.clear()
    }

    fun probeStream(link: ExtractorLink): StreamProbeResult {
        val defaultExt = inferExtension(link)
        val defaultMime = inferMimeType(link, defaultExt)
        if (link.type == ExtractorLinkType.M3U8 || link.type == ExtractorLinkType.DASH) {
            return StreamProbeResult(
                isPlayable = true,
                supportsRange = false,
                extension = defaultExt,
                mimeType = defaultMime,
            )
        }
        return try {
            val startNs = System.nanoTime()
            val req = Request.Builder()
                .url(link.url)
                .headers(buildUpstreamHeaders(link))
                .header("Range", "bytes=0-65535")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return StreamProbeResult(false, false, defaultExt, defaultMime)
                }
                val respContentType = resp.header("Content-Type")?.lowercase().orEmpty()
                if (respContentType.contains("text/html")) {
                    return StreamProbeResult(false, false, defaultExt, defaultMime)
                }
                val bytes = ByteArray(65536)
                val stream = resp.body.byteStream()
                var totalRead = 0
                val maxProbeBytes = 65536
                while (totalRead < maxProbeBytes) {
                    val n = stream.read(bytes, totalRead, maxProbeBytes - totalRead)
                    if (n <= 0) break
                    totalRead += n
                }
                if (totalRead <= 0) {
                    return StreamProbeResult(false, false, defaultExt, defaultMime)
                }
                val headCheckLen = minOf(totalRead, 64)
                val headText = String(bytes, 0, headCheckLen, Charsets.US_ASCII).trimStart().lowercase()
                if (headText.startsWith("<!doctype") || headText.startsWith("<html")) {
                    return StreamProbeResult(false, false, defaultExt, defaultMime)
                }

                val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(1_000_000L)
                val speedBps = (totalRead * 1_000_000_000L) / elapsedNs

                val sniffed = sniffContainer(bytes, headCheckLen)
                val finalExt = sniffed?.first ?: defaultExt
                val finalMime = sniffed?.second ?: defaultMime
                val hasRange = resp.code == 206 ||
                    resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                StreamProbeResult(
                    isPlayable = true,
                    supportsRange = hasRange,
                    extension = finalExt,
                    mimeType = finalMime,
                    speedBytesPerSec = speedBps,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Stream probe failed for ${link.name}: ${e.message}")
            StreamProbeResult(true, false, defaultExt, defaultMime)
        }
    }

    internal fun sniffContainer(bytes: ByteArray, len: Int): Pair<String, String>? {
        if (len >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
        ) {
            return "mkv" to "video/x-matroska"
        }
        if (len >= 8 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        ) {
            return "mp4" to "video/mp4"
        }
        if (len >= 7) {
            val ascii = String(bytes, 0, len, Charsets.US_ASCII)
            if (ascii.trimStart().startsWith("#EXTM3U")) {
                return "m3u8" to "application/vnd.apple.mpegurl"
            }
        }
        return null
    }

    fun registerStream(
        link: ExtractorLink,
        subtitles: List<SubtitleData>,
        probe: StreamProbeResult? = null,
    ): StreamEntry {
        ensureStarted()
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        val ext = probe?.extension ?: inferExtension(link)
        val mime = probe?.mimeType ?: inferMimeType(link, ext)
        val supportsRange = probe?.supportsRange ?: true
        val entry = StreamEntry(
            token = token,
            link = link,
            subtitles = subtitles,
            mimeType = mime,
            extension = ext,
            supportsRange = supportsRange,
        )
        // Keep up to last 8 sessions so rapid source switching doesn't break in-flight requests
        if (sessions.size > 8) {
            val oldest = sessions.keys.firstOrNull()
            if (oldest != null) sessions.remove(oldest)
        }
        sessions[token] = entry
        return entry
    }

    fun getMediaUrl(context: Context, entry: StreamEntry): String? {
        val ip = getLocalWifiIpAddress(context) ?: return null
        val p = ensureStarted()
        return when (entry.link.type) {
            ExtractorLinkType.M3U8 -> "http://$ip:$p/hls/${entry.token}/playlist.m3u8"
            else -> "http://$ip:$p/stream/${entry.token}/video.${entry.extension}"
        }
    }

    fun getSubtitleUrl(context: Context, entry: StreamEntry, subIndex: Int, format: String = "vtt"): String? {
        if (subIndex !in entry.subtitles.indices) return null
        val ip = getLocalWifiIpAddress(context) ?: return null
        val p = ensureStarted()
        val ext = if (format.equals("srt", ignoreCase = true)) "srt" else "vtt"
        return "http://$ip:$p/sub/${entry.token}/$subIndex.$ext"
    }

    fun inferExtension(link: ExtractorLink): String {
        if (link.type == ExtractorLinkType.M3U8) return "m3u8"
        if (link.type == ExtractorLinkType.DASH) return "mpd"
        val cleanPath = link.url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            cleanPath.endsWith(".mkv") -> "mkv"
            cleanPath.endsWith(".webm") -> "webm"
            cleanPath.endsWith(".ts") -> "ts"
            cleanPath.endsWith(".mov") -> "mov"
            cleanPath.endsWith(".avi") -> "avi"
            cleanPath.endsWith(".flv") -> "flv"
            cleanPath.endsWith(".mp4") || cleanPath.endsWith(".m4v") -> "mp4"
            link.name.contains("mkv", ignoreCase = true) -> "mkv"
            else -> "mp4"
        }
    }

    fun inferMimeType(link: ExtractorLink, ext: String = inferExtension(link)): String {
        return when (link.type) {
            ExtractorLinkType.M3U8 -> "application/vnd.apple.mpegurl"
            ExtractorLinkType.DASH -> "application/dash+xml"
            else -> when (ext) {
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "ts" -> "video/mp2t"
                "mov" -> "video/quicktime"
                "avi" -> "video/x-msvideo"
                else -> "video/mp4"
            }
        }
    }

    @Suppress("DEPRECATION")
    fun getLocalWifiIpAddress(context: Context): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            // Prefer wlan / wifi interfaces first
            val sorted = interfaces.sortedByDescending { iface ->
                val name = iface.name.lowercase()
                when {
                    name.startsWith("wlan") -> 3
                    name.startsWith("ap") || name.startsWith("eth") -> 2
                    else -> 1
                }
            }
            for (iface in sorted) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        addr.hostAddress?.let { return it }
                    }
                }
            }
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wifiManager?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                return "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}.${ipInt shr 24 and 0xff}"
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve local IP: ${e.message}")
        }
        return null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                val input = BufferedInputStream(client.getInputStream())
                val output = BufferedOutputStream(client.getOutputStream())

                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawTarget = parts[1]

                val reqHeaders = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim().lowercase()
                        val v = line.substring(colon + 1).trim()
                        reqHeaders[k] = v
                    }
                }

                if (method == "OPTIONS") {
                    writeCorsPreflight(output)
                    return
                }

                val pathOnly = rawTarget.substringBefore('?')
                val query = rawTarget.substringAfter('?', "")

                when {
                    pathOnly.startsWith("/stream/") -> {
                        val segments = pathOnly.removePrefix("/stream/").split("/")
                        val token = segments.firstOrNull().orEmpty()
                        val entry = sessions[token]
                        if (entry == null) {
                            writeSimpleResponse(output, 404, "Not Found", "Stream session expired")
                            return
                        }
                        proxyDirectStream(method, entry, reqHeaders, output)
                    }

                    pathOnly.startsWith("/hls/") -> {
                        val segments = pathOnly.removePrefix("/hls/").split("/")
                        val token = segments.firstOrNull().orEmpty()
                        val subPath = segments.drop(1).joinToString("/")
                        val entry = sessions[token]
                        if (entry == null) {
                            writeSimpleResponse(output, 404, "Not Found", "HLS session expired")
                            return
                        }
                        if (subPath == "seg") {
                            val encodedUrl = parseQueryParam(query, "u")
                            val targetUrl = encodedUrl?.let { decodeBase64Url(it) }
                            if (targetUrl.isNullOrBlank()) {
                                writeSimpleResponse(output, 400, "Bad Request", "Missing segment URL")
                                return
                            }
                            proxyUpstreamBytes(method, targetUrl, entry.link, reqHeaders, null, true, output)
                        } else {
                            val targetUrl = parseQueryParam(query, "u")?.let { decodeBase64Url(it) }
                                ?: entry.link.url
                            proxyHlsPlaylist(method, targetUrl, entry, output)
                        }
                    }

                    pathOnly.startsWith("/sub/") -> {
                        val segments = pathOnly.removePrefix("/sub/").split("/")
                        val token = segments.getOrNull(0).orEmpty()
                        val filePart = segments.getOrNull(1).orEmpty()
                        val index = filePart.substringBefore('.').toIntOrNull()
                        val targetFormat = filePart.substringAfter('.', "vtt").lowercase()
                        val entry = sessions[token]
                        val sub = if (entry != null && index != null) entry.subtitles.getOrNull(index) else null
                        if (sub == null) {
                            writeSimpleResponse(output, 404, "Not Found", "Subtitle not found")
                            return
                        }
                        proxySubtitle(method, sub, targetFormat, output)
                    }

                    else -> {
                        writeSimpleResponse(output, 404, "Not Found", "Unknown route")
                    }
                }
            } catch (_: EOFException) {
            } catch (_: SocketException) {
            } catch (e: Exception) {
                Log.w(TAG, "Client handler error: ${e.message}")
            }
        }
    }

    private fun proxyDirectStream(
        method: String,
        entry: StreamEntry,
        reqHeaders: Map<String, String>,
        output: OutputStream,
    ) {
        proxyUpstreamBytes(
            method = method,
            targetUrl = entry.link.url,
            link = entry.link,
            reqHeaders = reqHeaders,
            overrideContentType = entry.mimeType,
            supportsRangeHint = entry.supportsRange,
            output = output
        )
    }

    private fun proxyUpstreamBytes(
        method: String,
        targetUrl: String,
        link: ExtractorLink,
        reqHeaders: Map<String, String>,
        overrideContentType: String?,
        supportsRangeHint: Boolean,
        output: OutputStream,
    ) {
        val upstreamHeaders = buildUpstreamHeaders(link)
        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .headers(upstreamHeaders)

        val rangeHeader = reqHeaders["range"]
        if (!rangeHeader.isNullOrBlank()) {
            reqBuilder.header("Range", rangeHeader)
        }

        if (method == "HEAD") {
            reqBuilder.head()
        } else {
            reqBuilder.get()
        }

        val client = streamClient
        var response: Response = try {
            client.newCall(reqBuilder.build()).execute()
        } catch (e: Exception) {
            Log.e(TAG, "Upstream request failed for $targetUrl: ${e.message}")
            writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Upstream failure")
            return
        }

        // Many CDNs reject HEAD (403/405/501) even though DLNA TVs probe with HEAD first.
        // Fall back to GET Range: bytes=0-0 to extract exact Content-Length & Content-Type.
        var synthesizedHeadTotalLength: String? = null
        if (method == "HEAD" && !response.isSuccessful) {
            response.close()
            val probeReq = Request.Builder()
                .url(targetUrl)
                .headers(upstreamHeaders)
                .header("Range", "bytes=0-0")
                .get()
                .build()
            response = try {
                client.newCall(probeReq).execute()
            } catch (e: Exception) {
                writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Upstream probe failure")
                return
            }
            val cr = response.header("Content-Range")
            if (cr != null && cr.contains('/')) {
                val total = cr.substringAfter('/').trim()
                if (total != "*" && total.toLongOrNull() != null) {
                    synthesizedHeadTotalLength = total
                }
            }
        }

        response.use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                writeSimpleResponse(output, resp.code, resp.message.ifBlank { "Upstream Error" }, "")
                return
            }

            val contentType = overrideContentType
                ?: resp.header("Content-Type")
                ?: "application/octet-stream"
            val contentLength = if (method == "HEAD" && synthesizedHeadTotalLength != null) {
                synthesizedHeadTotalLength
            } else {
                resp.header("Content-Length")
            }
            val contentRange = if (method == "HEAD" && synthesizedHeadTotalLength != null) null else resp.header("Content-Range")
            val isRangeSupported = resp.code == 206 ||
                resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true ||
                (method == "HEAD" && supportsRangeHint)
            val acceptRanges = if (isRangeSupported) "bytes" else "none"
            val responseCode = if (method == "HEAD" && synthesizedHeadTotalLength != null) 200 else resp.code
            val responseReason = if (responseCode == 206) "Partial Content" else "OK"

            val statusLine = "HTTP/1.1 $responseCode $responseReason\r\n"
            val headers = buildString {
                append(statusLine)
                append("Content-Type: $contentType\r\n")
                if (!contentLength.isNullOrBlank()) append("Content-Length: $contentLength\r\n")
                if (!contentRange.isNullOrBlank()) append("Content-Range: $contentRange\r\n")
                append("Accept-Ranges: $acceptRanges\r\n")
                appendCommonCastHeaders(isRangeSupported)
                append("Connection: close\r\n")
                append("\r\n")
            }

            output.write(headers.toByteArray(Charsets.US_ASCII))
            output.flush()

            if (method == "HEAD") return

            val bodyStream = resp.body.byteStream()
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = bodyStream.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
            }
            output.flush()
        }
    }

    private fun proxyHlsPlaylist(
        method: String,
        targetUrl: String,
        entry: StreamEntry,
        output: OutputStream,
    ) {
        val req = Request.Builder()
            .url(targetUrl)
            .headers(buildUpstreamHeaders(entry.link))
            .get()
            .build()

        val resp = try {
            app.baseClient.newCall(req).execute()
        } catch (e: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "HLS fetch failed")
            return
        }

        resp.use { r ->
            if (!r.isSuccessful) {
                writeSimpleResponse(output, r.code, r.message.ifBlank { "Error" }, "")
                return
            }
            val finalUrl = r.request.url.toString()
            val bodyText = r.body.string()
            val rewritten = rewriteM3u8(bodyText, finalUrl, entry.token)
            val bytes = rewritten.toByteArray(Charsets.UTF_8)

            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                appendCommonCastHeaders()
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            output.write(headers.toByteArray(Charsets.US_ASCII))
            if (method != "HEAD") {
                output.write(bytes)
            }
            output.flush()
        }
    }

    private fun rewriteM3u8(manifest: String, baseUrl: String, token: String): String {
        val baseHttpUrl = baseUrl.toHttpUrlOrNull() ?: return manifest

        val uriAttrRegex = Regex("""URI="([^"]+)"""")
        val lines = manifest.lines()
        val out = StringBuilder(manifest.length + 512)

        for (rawLine in lines) {
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                out.append('\n')
                continue
            }
            if (line.startsWith("#")) {
                val replaced = uriAttrRegex.replace(line) { match ->
                    val rawUri = match.groupValues[1]
                    val resolved = baseHttpUrl.resolve(rawUri)?.toString() ?: rawUri
                    val isPlaylist = resolved.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
                    val route = if (isPlaylist) "/hls/$token/playlist.m3u8?u=${encodeBase64Url(resolved)}"
                    else "/hls/$token/seg?u=${encodeBase64Url(resolved)}"
                    "URI=\"$route\""
                }
                out.append(replaced).append('\n')
            } else {
                val resolved = baseHttpUrl.resolve(line)?.toString() ?: line
                val isPlaylist = resolved.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
                    line.contains("m3u8", ignoreCase = true)
                val route = if (isPlaylist) {
                    "/hls/$token/playlist.m3u8?u=${encodeBase64Url(resolved)}"
                } else {
                    "/hls/$token/seg?u=${encodeBase64Url(resolved)}"
                }
                out.append(route).append('\n')
            }
        }
        return out.toString()
    }

    private fun proxySubtitle(
        method: String,
        sub: SubtitleData,
        targetFormat: String,
        output: OutputStream,
    ) {
        val reqBuilder = Request.Builder().url(sub.url)
        sub.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (sub.headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
            reqBuilder.header("User-Agent", USER_AGENT)
        }

        val resp = try {
            app.baseClient.newCall(reqBuilder.get().build()).execute()
        } catch (e: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Subtitle fetch failed")
            return
        }

        resp.use { r ->
            if (!r.isSuccessful) {
                writeSimpleResponse(output, r.code, r.message.ifBlank { "Error" }, "")
                return
            }
            val raw = r.body.string()
            val isVttTarget = targetFormat == "vtt"
            val body = if (isVttTarget) ensureWebVtt(raw) else ensureSrt(raw)
            val bytes = body.toByteArray(Charsets.UTF_8)
            val contentType = if (isVttTarget) "text/vtt; charset=utf-8" else "text/srt; charset=utf-8"

            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                appendCommonCastHeaders()
                append("Connection: close\r\n")
                append("\r\n")
            }
            output.write(headers.toByteArray(Charsets.US_ASCII))
            if (method != "HEAD") {
                output.write(bytes)
            }
            output.flush()
        }
    }

    private fun ensureWebVtt(raw: String): String {
        val cleaned = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        if (cleaned.trimStart().startsWith("WEBVTT")) return cleaned
        val timestampRegex = Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})""")
        return "WEBVTT\n\n" + timestampRegex.replace(cleaned, "$1.$2")
    }

    private fun ensureSrt(raw: String): String {
        val cleaned = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        if (!cleaned.trimStart().startsWith("WEBVTT")) return cleaned
        val withoutHeader = cleaned.replaceFirst(Regex("""^WEBVTT[^\n]*\n+"""), "")
        val timestampRegex = Regex("""(\d{2}:\d{2}:\d{2})\.(\d{3})""")
        return timestampRegex.replace(withoutHeader, "$1,$2")
    }

    private fun buildUpstreamHeaders(link: ExtractorLink): Headers {
        val builder = Headers.Builder()
        val all = link.getAllHeaders()
        var hasUa = false
        for ((k, v) in all) {
            if (k.equals("range", ignoreCase = true) || k.equals("host", ignoreCase = true)) continue
            if (k.equals("user-agent", ignoreCase = true)) hasUa = true
            builder.add(k, v)
        }
        if (!hasUa) {
            builder.add("User-Agent", USER_AGENT)
        }
        return builder.build()
    }

    private fun StringBuilder.appendCommonCastHeaders(supportsRange: Boolean = true) {
        append("Access-Control-Allow-Origin: *\r\n")
        append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
        append("Access-Control-Allow-Headers: *\r\n")
        append("Access-Control-Expose-Headers: Content-Range, Content-Length, Accept-Ranges\r\n")
        append("Access-Control-Allow-Private-Network: true\r\n")
        append("transferMode.dlna.org: Streaming\r\n")
        val op = if (supportsRange) "01" else "00"
        append("contentFeatures.dlna.org: DLNA.ORG_OP=$op;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n")
    }

    private fun writeCorsPreflight(output: OutputStream) {
        val headers = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            appendCommonCastHeaders()
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun writeSimpleResponse(output: OutputStream, code: Int, reason: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            appendCommonCastHeaders()
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString("US-ASCII")
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        return buf.toString("US-ASCII")
    }

    private fun parseQueryParam(query: String, key: String): String? {
        if (query.isBlank()) return null
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = pair.substring(0, idx)
            if (k == key) {
                return URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            }
        }
        return null
    }

    private fun encodeBase64Url(value: String): String =
        Base64.encodeToString(value.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun decodeBase64Url(value: String): String? = try {
        String(Base64.decode(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }
}
