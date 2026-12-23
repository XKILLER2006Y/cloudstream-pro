package com.lagradost.cloudstream3.cast

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.net.toUri
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context as appContext
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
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
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor

/**
 * Lightweight local HTTP/1.1 streaming proxy bound on all interfaces (`0.0.0.0:<ephemeralPort>`).
 *
 * Bridges CloudStream [ExtractorLink] streams (which often require custom Referer, User-Agent,
 * cookies, or redirect resolution and lack CORS / DLNA headers) to smart TVs on the same Wi-Fi:
 * - Full HTTP `Range` (`206 Partial Content`, `Accept-Ranges: bytes`) for `-10s/+10s` seeking & resume
 * - `HEAD` and `OPTIONS` support for TV players & media probes
 * - `Access-Control-Allow-Origin: *` + `Access-Control-Allow-Private-Network: true`
 * - `transferMode.dlna.org: Streaming` + `contentFeatures.dlna.org` for Sony/Samsung/LG TVs
 * - On-the-fly HLS (`.m3u8`) playlist & key URI rewriting
 * - On-the-fly `.srt` <-> `.vtt` subtitle conversion
 */
object CastProxyServer {
    private const val TAG = "CastProxyServer"
    private const val BUFFER_SIZE = 64 * 1024
    private const val MAX_HEADER_LINE = 16 * 1024
    private const val MAX_HEADER_COUNT = 64
    private const val MAX_HEADER_BYTES = 32 * 1024
    private const val MAX_CLIENT_THREADS = 32
    private const val MAX_SESSIONS = 12
    private const val SESSION_ACTIVE_GRACE_MS = 30_000L
    private const val MAX_PLAYLIST_BYTES = 4L * 1024 * 1024
    private const val MAX_SUBTITLE_BYTES = 8L * 1024 * 1024
    private const val MAX_TAIL_BYTES = 256L * 1024
    private const val TAIL_WARM_RETRY_MS = 60_000L
    private const val HEADER_READ_TIMEOUT_MS = 5_000
    private const val HEADER_DEADLINE_MS = 10_000L
    private const val MAX_UPSTREAM_REDIRECTS = 5
    private const val DEBUG_SECRET_HEADER = "x-cast-debug-secret"

    data class StreamEntry(
        val token: String,
        val link: ExtractorLink,
        val subtitles: List<SubtitleData>,
        val mimeType: String,
        val extension: String,
        val supportsRange: Boolean = true,
        val localUri: Uri? = null,
        @Volatile var resolvedUrl: String? = null,
        @Volatile var totalLength: Long = -1L,
        @Volatile var headerBytes: ByteArray? = null,
        @Volatile var tailBytes: ByteArray? = null,
        @Volatile var tailStartOffset: Long = -1L,
        val createdAtMs: Long = System.currentTimeMillis(),
        @Volatile var lastClientActivityMs: Long = 0L,
        @Volatile var lastGetActivityMs: Long = 0L,
        val browser: Boolean = false,
    ) {
        /**
         * Origins the proxy may contact for rewritten playlist/segment routes. Seeded from the
         * registered source and extended only by URLs parsed out of playlists this session fetched.
         * Pinning the full scheme/host/port prevents an untrusted `?u=` target from becoming an
         * open request or credential-forwarding endpoint for another host or scheme.
         */
        internal val allowedHlsOrigins: MutableSet<String> = java.util.Collections.newSetFromMap(
            ConcurrentHashMap<String, Boolean>()
        )
        internal val tailWarmInFlight: java.util.concurrent.atomic.AtomicBoolean =
            java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile var tailWarmFailedAtMs: Long = 0L
    }

    data class LocalMedia(
        val uri: Uri,
        val displayName: String,
        val mimeType: String,
        val extension: String,
        val length: Long,
        val supportsRange: Boolean,
    )

    data class StreamProbeResult(
        val isPlayable: Boolean,
        val supportsRange: Boolean,
        val extension: String,
        val mimeType: String,
        val speedBytesPerSec: Long = 0L,
        val resolvedUrl: String? = null,
        val contentLengthBytes: Long = -1L,
        val headerBytes: ByteArray? = null,
    )

    private val streamClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val probeClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val sessions = ConcurrentHashMap<String, StreamEntry>()
    // Collections.newSetFromMap keeps this working on minSdk 23; ConcurrentHashMap.newKeySet()
    // and KeySetView#clear are API 24 and would crash on the oldest supported devices.
    private val activeSockets: MutableSet<Socket> = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<Socket, Boolean>()
    )
    private val traceLog = java.util.concurrent.ConcurrentLinkedDeque<String>()
    private val debugAuthSecret: String by lazy {
        UUID.randomUUID().toString().replace("-", "") +
            UUID.randomUUID().toString().replace("-", "")
    }
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var clientExecutor: ExecutorService? = null

    internal fun debugSecretForTests(): String = debugAuthSecret

    private fun recordTrace(msg: String) {
        if (!BuildConfig.DEBUG) return
        val line = "${System.currentTimeMillis()} $msg"
        traceLog.addLast(line)
        while (traceLog.size > 120) {
            traceLog.pollFirst()
        }
    }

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
        // Bounded: a misbehaving renderer cannot spawn unbounded threads by opening sockets.
        clientExecutor = ThreadPoolExecutor(
            0,
            MAX_CLIENT_THREADS,
            60L,
            TimeUnit.SECONDS,
            SynchronousQueue(),
            ThreadFactory { runnable ->
                Thread(runnable, "CastProxyClient").apply { isDaemon = true }
            },
        )
        acceptThread = Thread({
            while (!sock.isClosed) {
                try {
                    val client = sock.accept()
                    client.soTimeout = HEADER_READ_TIMEOUT_MS
                    client.tcpNoDelay = true
                    activeSockets.add(client)
                    val exec = clientExecutor
                    if (exec == null || exec.isShutdown) {
                        activeSockets.remove(client)
                        runCatching { client.close() }
                    } else {
                        try {
                            exec.execute { handleClient(client) }
                        } catch (_: RejectedExecutionException) {
                            activeSockets.remove(client)
                            runCatching { client.close() }
                        }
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
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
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
            val httpUrl = link.url.toHttpUrlOrNull()
                ?: return StreamProbeResult(false, false, defaultExt, defaultMime)
            val resp = executeUpstreamRequest(
                client = probeClient,
                link = link,
                initialUrl = httpUrl.toString(),
                method = "GET",
                extraHeaders = mapOf("Range" to "bytes=0-65535"),
                allowedOrigins = null,
            )
            resp.use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return StreamProbeResult(false, false, defaultExt, defaultMime)
                }
                val respContentType = resp.header("Content-Type")?.lowercase().orEmpty()
                if (respContentType.contains("text/html")) {
                    return StreamProbeResult(false, false, defaultExt, defaultMime)
                }
                val maxProbeBytes = 65536
                val bytes = ByteArray(maxProbeBytes)
                val stream = resp.body.byteStream()
                var totalRead = 0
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
                val resolved = resp.request.url.toString()
                val totalLen = parseTotalLengthFromResponse(resp)
                val headerSlice = if (hasRange || totalRead < maxProbeBytes) {
                    bytes.copyOf(totalRead)
                } else null

                StreamProbeResult(
                    isPlayable = true,
                    supportsRange = hasRange,
                    extension = finalExt,
                    mimeType = finalMime,
                    speedBytesPerSec = speedBps,
                    resolvedUrl = resolved,
                    contentLengthBytes = totalLen,
                    headerBytes = headerSlice,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Stream probe failed for ${link.name}: ${e.message}")
            // Fail closed: a DNS/timeout/TLS error must skip this mirror instead of being cached
            // as playable and loaded on the TV.
            StreamProbeResult(false, false, defaultExt, defaultMime)
        }
    }

    private fun parseTotalLengthFromResponse(resp: Response): Long {
        val cr = resp.header("Content-Range")
        if (cr != null && cr.contains('/')) {
            val total = cr.substringAfter('/').trim()
            if (total != "*") {
                total.toLongOrNull()?.let { if (it > 0L) return it }
            }
        }
        if (resp.code == 200) {
            resp.header("Content-Length")?.toLongOrNull()?.let { if (it > 0L) return it }
        }
        return -1L
    }

    internal fun sniffContainer(bytes: ByteArray, len: Int): Pair<String, String>? {
        if (len >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
        ) {
            // EBML is shared by WebM and Matroska; the DocType string is the only difference.
            // The receiver plays WebM and rejects Matroska, so mislabelling WebM as MKV would
            // rank a supported mirror below an unsupported one (or hand the TV the wrong MIME).
            // DocType lives within the first ~40 bytes, inside the 64-byte probe window.
            val head = String(bytes, 0, minOf(len, 64), Charsets.ISO_8859_1)
            return if (head.contains("matroska", ignoreCase = true)) {
                "mkv" to "video/x-matroska"
            } else if (head.contains("webm", ignoreCase = true)) {
                "webm" to "video/webm"
            } else {
                // A truncated or exotic EBML head: stay conservative, MKV gets the fallback.
                "mkv" to "video/x-matroska"
            }
        }
        if (len >= 8 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        ) {
            return "mp4" to "video/mp4"
        }
        val hasUtf8Bom = len >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        val textOffset = if (hasUtf8Bom) 3 else 0
        if (len - textOffset >= 7) {
            val ascii = String(bytes, textOffset, len - textOffset, Charsets.US_ASCII)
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
        browser: Boolean = false,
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
            resolvedUrl = probe?.resolvedUrl,
            totalLength = probe?.contentLengthBytes ?: -1L,
            headerBytes = probe?.headerBytes,
            browser = browser,
        )
        entry.allowHlsUrl(link.url)
        entry.allowHlsUrl(probe?.resolvedUrl)
        // Keep up to MAX_SESSIONS recent sessions (oldest by creation time) so rapid source switching doesn't break in-flight requests
        storeSession(entry)
        return entry
    }

    private fun StreamEntry.allowHlsUrl(url: String?) {
        val origin = CastProxyUpstreamPolicy.originOf(url) ?: return
        allowedHlsOrigins.add(origin)
    }

    private fun StreamEntry.isHlsTargetAllowed(url: String): Boolean {
        val origin = CastProxyUpstreamPolicy.originOf(url) ?: return false
        return allowedHlsOrigins.contains(origin)
    }

    @Synchronized
    private fun storeSession(entry: StreamEntry) {
        while (sessions.size >= MAX_SESSIONS) {
            val victim = sessionEvictionVictim(
                sessions.entries.map {
                    Triple(it.key, it.value.lastClientActivityMs, it.value.createdAtMs)
                },
                System.currentTimeMillis(),
            ) ?: break
            sessions.remove(victim)
        }
        sessions[entry.token] = entry
    }

    /** Drops a registration that failed before the receiver could start fetching it. */
    internal fun removeSession(token: String) {
        sessions.remove(token)
    }

    /** Removes a session and stops the listener when nothing is left to serve. */
    @Synchronized
    internal fun discardSession(token: String) {
        sessions.remove(token)
        if (sessions.isEmpty()) stop()
    }

    internal fun sessionCount(): Int = sessions.size

    @Synchronized
    internal fun expireIdleBrowserSessions(nowMs: Long = System.currentTimeMillis()): Int {
        val expired = sessions.entries.filter { (_, entry) ->
            entry.browser && CastProxySessionPolicy.isBrowserSessionExpired(
                createdAtMs = entry.createdAtMs,
                lastClientActivityMs = entry.lastClientActivityMs,
                nowMs = nowMs,
            )
        }
        expired.forEach { sessions.remove(it.key) }
        if (sessions.isEmpty()) stop()
        return expired.size
    }

    /**
     * Keeps a session the TV is still reading even while the user zaps through mirrors. Idle
     * sessions are evicted first; if every session is active, the least recently used one goes.
     */
    internal fun sessionEvictionVictim(
        sessions: List<Triple<String, Long, Long>>,
        now: Long,
    ): String? {
        if (sessions.isEmpty()) return null
        // A session with no request yet has lastClientActivityMs == 0; use its creation time as
        // its effective activity so a just-registered session is not classified as idle and
        // evicted before the TV fetches it.
        fun effectiveActivity(entry: Triple<String, Long, Long>): Long = maxOf(entry.second, entry.third)
        val idle = sessions.filter { now - effectiveActivity(it) > SESSION_ACTIVE_GRACE_MS }
        val pool = idle.ifEmpty { sessions }
        return pool.minByOrNull { effectiveActivity(it) }?.first
    }

    internal fun exceedsHeaderBudget(count: Int, bytes: Int): Boolean =
        count > MAX_HEADER_COUNT || bytes > MAX_HEADER_BYTES

    /**
     * Resolves a downloaded/local file (content:// or file://) into the pieces the HTTP proxy
     * needs: a display name, a MIME type, an extension and a byte length for Range requests.
     */
    suspend fun describeLocalMedia(context: Context, uri: Uri): LocalMedia? =
        withContext(Dispatchers.IO) { describeLocalMediaBlocking(context, uri) }

    private fun describeLocalMediaBlocking(context: Context, uri: Uri): LocalMedia? {
        if (uri == Uri.EMPTY) return null
        val resolver = context.applicationContext.contentResolver
        var displayName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "video"
        var size = -1L

        if (uri.scheme == "content") {
            try {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let {
                                displayName = it
                            }
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (size <= 0L) {
            size = try {
                when (uri.scheme) {
                    "content" -> resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    "file" -> uri.path?.let { java.io.File(it).length() } ?: -1L
                    else -> -1L
                }
            } catch (_: Exception) {
                -1L
            }
        }

        val resolverMime = try {
            resolver.getType(uri)
        } catch (_: Exception) {
            null
        }?.takeIf { it.isNotBlank() && !it.equals("application/octet-stream", true) }

        val extension = localExtension(displayName, resolverMime.orEmpty())
        val mimeType = resolverMime ?: mimeFromExtension(extension)
        return LocalMedia(
            uri = uri,
            displayName = displayName,
            mimeType = mimeType,
            extension = extension,
            length = size,
            supportsRange = size > 0L,
        )
    }

    fun registerLocalStream(
        context: Context,
        uri: Uri,
        subtitles: List<SubtitleData>,
        media: LocalMedia,
        browser: Boolean = false,
    ): StreamEntry? {
        // Local HLS/DASH playlists point at sibling segment files the HTTP proxy cannot resolve
        // from a content:// URI. Reject them up front instead of serving a broken 502 to the TV.
        if (isLocalPlaylist(media.extension)) return null
        ensureStarted()
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        @Suppress("DEPRECATION")
        val link = ExtractorLink(
            source = "Local file",
            name = media.displayName,
            url = uri.toString(),
            referer = "",
            quality = Qualities.Unknown.value,
            type = ExtractorLinkType.VIDEO,
        )
        val entry = StreamEntry(
            token = token,
            link = link,
            subtitles = subtitles,
            mimeType = media.mimeType,
            extension = media.extension,
            supportsRange = media.supportsRange,
            localUri = media.uri,
            totalLength = media.length,
            browser = browser,
        )
        storeSession(entry)
        return entry
    }

    private fun localExtension(name: String, mime: String): String {
        val fromName = name.substringAfterLast('.', "").lowercase()
        if (fromName in setOf(
                "mkv", "mp4", "m4v", "webm", "ts", "m2ts", "mov", "avi", "flv", "mpg", "mpeg",
                "wmv", "3gp", "ogv", "m3u8", "m3u", "mpd",
            )
        ) {
            return fromName
        }
        return when {
            mime.contains("matroska", ignoreCase = true) -> "mkv"
            mime.contains("webm", ignoreCase = true) -> "webm"
            mime.contains("mp2t", ignoreCase = true) -> "ts"
            mime.contains("quicktime", ignoreCase = true) -> "mov"
            mime.contains("x-msvideo", ignoreCase = true) -> "avi"
            mime.contains("mpegurl", ignoreCase = true) -> "m3u8"
            mime.contains("dash+xml", ignoreCase = true) -> "mpd"
            mime.contains("mpeg", ignoreCase = true) -> "mpg"
            else -> "mp4"
        }
    }

    /**
     * Local playlist files reference sibling segment/key files, which an HTTP proxy cannot
     * resolve from a content:// URI. Detect them before registering a cast session so the UI
     * can explain the limitation instead of handing the TV a broken stream.
     */
    fun isLocalPlaylist(extension: String): Boolean {
        val ext = extension.substringAfterLast('.').lowercase()
        return ext == "m3u8" || ext == "m3u" || ext == "mpd"
    }

    private fun mimeFromExtension(extension: String): String = when (extension) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "ts", "m2ts" -> "video/mp2t"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "flv" -> "video/x-flv"
        "mpg", "mpeg" -> "video/mpeg"
        "wmv" -> "video/x-ms-wmv"
        "3gp" -> "video/3gpp"
        "ogv" -> "video/ogg"
        "m3u8" -> "application/vnd.apple.mpegurl"
        else -> "video/mp4"
    }

    fun getMediaUrl(context: Context, entry: StreamEntry): String? {
        val ip = getLocalWifiIpAddress(context) ?: return null
        val p = ensureStarted()
        return if (entry.link.type == ExtractorLinkType.M3U8 || entry.extension.equals("m3u8", ignoreCase = true)) {
            "http://$ip:$p/hls/${entry.token}/playlist.m3u8"
        } else {
            "http://$ip:$p/stream/${entry.token}/video.${entry.extension}"
        }
    }

    /**
     * The URL a TV browser opens: a small HTML page that points a `<video>` back at this proxy.
     * The page keeps the same session token, so subtitles, HLS segments and Range requests all
     * stay on the proxy and no extra route has to re-resolve the source.
     */
    fun getPlayUrl(context: Context, entry: StreamEntry): String? {
        val ip = getLocalWifiIpAddress(context) ?: return null
        val p = ensureStarted()
        return "http://$ip:$p${RemotePlayPage.playPath(entry.token)}"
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
            // Prefer local Wi-Fi / hotspot / Ethernet interfaces; never pick VPN/cellular tunnels.
            val ignoredPrefixes = listOf("tun", "tap", "ppp", "rmnet", "ccmni", "v4-", "dummy", "lo")
            val sorted = interfaces
                .filter { iface ->
                    val name = iface.name.lowercase()
                    iface.isUp && !iface.isLoopback && ignoredPrefixes.none { name.startsWith(it) }
                }
                .sortedByDescending { iface ->
                    val name = iface.name.lowercase()
                    when {
                        name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("wifi") -> 4
                        name.startsWith("ap") || name.startsWith("softap") -> 3
                        name.startsWith("eth") -> 2
                        else -> 1
                    }
                }
            for (iface in sorted) {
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
        try {
            socket.use { client ->
                try {
                    val input = BufferedInputStream(client.getInputStream())
                    val output = BufferedOutputStream(client.getOutputStream())
                    val headerBudget = HeaderReadBudget(
                        deadlineMs = System.currentTimeMillis() + HEADER_DEADLINE_MS,
                        perReadTimeoutMs = HEADER_READ_TIMEOUT_MS,
                    )

                    val requestLine = try {
                        readLine(input, client, headerBudget)
                    } catch (_: LineTooLongException) {
                        writeSimpleResponse(
                            output,
                            431,
                            "Request Header Fields Too Large",
                            "Request line too long",
                        )
                        return
                    } catch (_: HeaderTimeoutException) {
                        writeSimpleResponse(
                            output,
                            408,
                            "Request Timeout",
                            "Request header deadline exceeded",
                        )
                        return
                    } ?: return
                    val parts = requestLine.trim().split(Regex("\\s+"))
                    if (parts.size < 2) return
                    val method = parts[0].uppercase()
                    val rawTarget = parts[1]

                    val reqHeaders = mutableMapOf<String, String>()
                    var headerCount = 0
                    var headerBytes = 0
                    while (true) {
                        val line = try {
                            readLine(input, client, headerBudget)
                        } catch (_: LineTooLongException) {
                            writeSimpleResponse(
                                output,
                                431,
                                "Request Header Fields Too Large",
                                "Header line too long",
                            )
                            return
                        } catch (_: HeaderTimeoutException) {
                            writeSimpleResponse(
                                output,
                                408,
                                "Request Timeout",
                                "Request header deadline exceeded",
                            )
                            return
                        } ?: break
                        if (line.isEmpty()) break
                        headerCount++
                        headerBytes += line.length + 2
                        if (exceedsHeaderBudget(headerCount, headerBytes)) {
                            writeSimpleResponse(
                                output,
                                431,
                                "Request Header Fields Too Large",
                                "Too many request headers",
                            )
                            return
                        }
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val k = line.substring(0, colon).trim().lowercase()
                            val v = line.substring(colon + 1).trim()
                            reqHeaders[k] = v
                        }
                    }

                    val normalizedTarget = if (rawTarget.startsWith("http://", ignoreCase = true) ||
                        rawTarget.startsWith("https://", ignoreCase = true)
                    ) {
                        val slashAfterHost = rawTarget.indexOf('/', rawTarget.indexOf("://") + 3)
                        if (slashAfterHost >= 0) rawTarget.substring(slashAfterHost) else "/"
                    } else {
                        rawTarget
                    }
                    val pathOnly = normalizedTarget.substringBefore('?')
                    val query = normalizedTarget.substringAfter('?', "")

                    if (method == "OPTIONS") {
                        if (pathOnly == "/debug") {
                            writeSimpleResponse(
                                output,
                                404,
                                "Not Found",
                                "Unknown route",
                                includeCors = false,
                            )
                        } else {
                            writeCorsPreflight(output)
                        }
                        return
                    }

                    if (pathOnly != "/debug") {
                        recordTrace(
                            "REQ $method ${CastProxyUpstreamPolicy.redactProxyPath(pathOnly)} " +
                                "range=${reqHeaders["range"]} ua=${reqHeaders["user-agent"]?.take(40)}"
                        )
                    }

                    when {
                        pathOnly == "/debug" -> {
                            val allowed = BuildConfig.DEBUG &&
                                socket.inetAddress.isLoopbackAddress &&
                                constantTimeEquals(
                                    reqHeaders[DEBUG_SECRET_HEADER].orEmpty(),
                                    debugAuthSecret,
                                )
                            if (!allowed) {
                                writeSimpleResponse(
                                    output,
                                    404,
                                    "Not Found",
                                    "Unknown route",
                                    includeCors = false,
                                )
                                return
                            }
                            val dump = traceLog.joinToString("\n")
                            writeSimpleResponse(
                                output,
                                200,
                                "OK",
                                dump.ifBlank { "(empty)" },
                                includeCors = false,
                            )
                        }

                        pathOnly.startsWith("/play/") -> {
                            if (method != "GET" && method != "HEAD") {
                                writeSimpleResponse(output, 405, "Method Not Allowed", "Only GET and HEAD are supported")
                                return
                            }
                            val token = pathOnly.removePrefix("/play/").substringBefore('/')
                            val entry = sessions[token]
                            if (entry == null) {
                                writeSimpleResponse(output, 404, "Not Found", "Stream session expired")
                                return
                            }
                            entry.lastClientActivityMs = System.currentTimeMillis()
                            recordTrace("PAGE ${CastProxyUpstreamPolicy.redactToken(token)}")
                            writeHtmlResponse(output, method, buildPlayPage(entry))
                        }

                        pathOnly.startsWith("/stream/") -> {
                            val segments = pathOnly.removePrefix("/stream/").split("/")
                            val token = segments.firstOrNull().orEmpty()
                            val entry = sessions[token]
                            if (entry == null) {
                                writeSimpleResponse(output, 404, "Not Found", "Stream session expired")
                                return
                            }
                            val now = System.currentTimeMillis()
                            entry.lastClientActivityMs = now
                            if (method == "GET") entry.lastGetActivityMs = now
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
                            val now = System.currentTimeMillis()
                            entry.lastClientActivityMs = now
                            if (method == "GET") entry.lastGetActivityMs = now
                            if (subPath == "seg") {
                                val encodedUrl = parseQueryParam(query, "u")
                                val targetUrl = encodedUrl?.let { decodeBase64Url(it) }
                                if (targetUrl.isNullOrBlank()) {
                                    writeSimpleResponse(output, 400, "Bad Request", "Missing segment URL")
                                    return
                                }
                                if (!entry.isHlsTargetAllowed(targetUrl)) {
                                    writeSimpleResponse(output, 403, "Forbidden", "HLS target host is not allowed")
                                    return
                                }
                                proxyUpstreamBytes(
                                    method = method,
                                    targetUrl = targetUrl,
                                    link = entry.link,
                                    reqHeaders = reqHeaders,
                                    overrideContentType = null,
                                    supportsRangeHint = true,
                                    output = output,
                                    allowOriginalRetry = false,
                                    allowedOrigins = entry.allowedHlsOrigins,
                                )
                            } else {
                                val targetUrl = parseQueryParam(query, "u")?.let { decodeBase64Url(it) }
                                    ?: entry.link.url
                                if (!entry.isHlsTargetAllowed(targetUrl)) {
                                    writeSimpleResponse(output, 403, "Forbidden", "HLS target host is not allowed")
                                    return
                                }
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
                            entry?.let { it.lastClientActivityMs = System.currentTimeMillis() }
                            proxySubtitle(method, entry, sub, targetFormat, output)
                        }

                        else -> {
                            writeSimpleResponse(output, 404, "Not Found", "Unknown route")
                        }
                    }
                } catch (_: EOFException) {
                    recordTrace("EOF")
                } catch (e: SocketException) {
                    recordTrace("SOCK_END ${e.javaClass.simpleName}")
                } catch (e: Exception) {
                    recordTrace("ERR ${e.javaClass.simpleName}")
                    Log.w(TAG, "Client handler error: ${e.javaClass.simpleName}")
                }
            }
        } finally {
            activeSockets.remove(socket)
        }
    }

    private fun proxyDirectStream(
        method: String,
        entry: StreamEntry,
        reqHeaders: Map<String, String>,
        output: OutputStream,
    ) {
        if (entry.localUri != null) {
            proxyLocalStream(method, entry, reqHeaders, output)
            return
        }
        val totalLen = entry.totalLength
        if (totalLen > 0L && entry.supportsRange) {
            if (method == "HEAD") {
                val hdrs = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: ${entry.mimeType}\r\n")
                    append("Content-Length: $totalLen\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    appendCommonCastHeaders(supportsRange = true)
                    append("Connection: close\r\n")
                    append("\r\n")
                }
                output.write(hdrs.toByteArray(Charsets.US_ASCII))
                output.flush()
                recordTrace("CACHE HEAD 200 len=$totalLen")
                return
            }

            val rawRange = reqHeaders["range"]
            val parsed = parseByteRange(rawRange, totalLen)
            if (parsed == null && !rawRange.isNullOrBlank()) {
                writeRangeNotSatisfiable(output, totalLen)
                return
            }
            if (parsed != null) {
                val (reqStart, reqEnd) = parsed
                val isPartial = !rawRange.isNullOrBlank()
                val responseCode = if (isPartial) 206 else 200
                val responseReason = if (isPartial) "Partial Content" else "OK"
                val expectedLen = reqEnd - reqStart + 1L

                // Lazily warm up the last 128 KB tail slice for bounded Cues/SeekHead probes
                val tailWindowSize = 131_072L
                if (entry.tailBytes == null && totalLen > tailWindowSize * 2 && reqStart >= totalLen - tailWindowSize) {
                    warmTailCache(entry, totalLen, tailWindowSize)
                }

                val tail = entry.tailBytes
                val tailStart = entry.tailStartOffset
                if (tail != null && tailStart >= 0L && reqStart >= tailStart && reqEnd < totalLen &&
                    expectedLen in 1L..tail.size.toLong()
                ) {
                    val offsetInTail = (reqStart - tailStart).toInt()
                    if (offsetInTail >= 0 && offsetInTail + expectedLen.toInt() <= tail.size) {
                        val hdrs = buildCacheResponseHeaders(
                            responseCode, responseReason, entry.mimeType,
                            expectedLen, isPartial, reqStart, reqEnd, totalLen
                        )
                        output.write(hdrs)
                        output.write(tail, offsetInTail, expectedLen.toInt())
                        output.flush()
                        recordTrace("CACHE TAIL $responseCode bytes=$expectedLen range=$rawRange")
                        return
                    }
                }

                // Serve bounded header probes wholly contained in RAM cache (<1ms);
                // large / open-ended streams flow continuously through a single upstream GET.
                val head = entry.headerBytes
                if (head != null && reqStart >= 0L && reqEnd < head.size.toLong()) {
                    val hdrs = buildCacheResponseHeaders(
                        responseCode, responseReason, entry.mimeType,
                        expectedLen, isPartial, reqStart, reqEnd, totalLen
                    )
                    output.write(hdrs)
                    val headOffset = reqStart.toInt()
                    val headWriteLen = expectedLen.toInt()
                    output.write(head, headOffset, headWriteLen)
                    output.flush()
                    recordTrace("CACHE HEADHIT $responseCode wrote=$headWriteLen/$expectedLen range=$rawRange")
                    return
                }
            }
        }

        proxyUpstreamBytes(
            method = method,
            targetUrl = entry.resolvedUrl ?: entry.link.url,
            link = entry.link,
            reqHeaders = reqHeaders,
            overrideContentType = entry.mimeType,
            supportsRangeHint = entry.supportsRange,
            output = output,
            entryToPopulate = entry,
        )
    }

    private fun proxyLocalStream(
        method: String,
        entry: StreamEntry,
        reqHeaders: Map<String, String>,
        output: OutputStream,
    ) {
        val uri = entry.localUri ?: return
        val total = entry.totalLength
        val rawRange = reqHeaders["range"]
        var start = 0L
        var end = if (total > 0L) total - 1L else -1L
        var isPartial = false

        if (total > 0L && entry.supportsRange && !rawRange.isNullOrBlank()) {
            val parsed = parseByteRange(rawRange, total)
            if (parsed == null) {
                writeRangeNotSatisfiable(output, total)
                return
            }
            start = parsed.first
            end = parsed.second
            isPartial = true
        }

        val input = if (method == "HEAD") null else openLocalInput(uri)
        if (method != "HEAD" && input == null) {
            writeSimpleResponse(output, 404, "Not Found", "Local file is no longer readable")
            return
        }

        val responseLen = if (end >= start) end - start + 1L else -1L
        val headers = buildString {
            append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${entry.mimeType}\r\n")
            if (responseLen >= 0L) append("Content-Length: $responseLen\r\n")
            if (isPartial) append("Content-Range: bytes $start-$end/$total\r\n")
            if (entry.supportsRange) append("Accept-Ranges: bytes\r\n")
            appendCommonCastHeaders(supportsRange = entry.supportsRange)
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()

        if (method == "HEAD") {
            recordTrace("LOCAL HEAD 200 len=$total")
            return
        }

        input?.use { stream ->
            skipFully(stream, start)
            var remaining = responseLen
            val buffer = ByteArray(BUFFER_SIZE)
            while (remaining != 0L) {
                val toRead = if (remaining > 0L) {
                    minOf(BUFFER_SIZE.toLong(), remaining).toInt()
                } else {
                    BUFFER_SIZE
                }
                val n = stream.read(buffer, 0, toRead)
                if (n <= 0) break
                output.write(buffer, 0, n)
                if (remaining > 0L) remaining -= n
            }
            output.flush()
        }
        recordTrace("LOCAL GET ${if (isPartial) 206 else 200} range=$rawRange")
    }

    /**
     * InputStream.skip may return 0 without reaching EOF (content providers and pipe-backed
     * descriptors routinely do), so fall back to reading and discarding until the offset is met.
     */
    private fun skipFully(stream: InputStream, offset: Long) {
        var skipped = 0L
        val discard = ByteArray(BUFFER_SIZE)
        while (skipped < offset) {
            val want = minOf(BUFFER_SIZE.toLong(), offset - skipped).toInt()
            val n = stream.skip(offset - skipped)
            if (n > 0L) {
                skipped += n
                continue
            }
            val read = stream.read(discard, 0, want)
            if (read <= 0) return
            skipped += read
        }
    }

    private fun openLocalInput(uri: Uri): InputStream? = try {
        when (uri.scheme) {
            "content" -> appContext?.contentResolver?.openInputStream(uri)
            else -> uri.path?.let { java.io.FileInputStream(it) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to open local media ${uri.scheme}: ${e.message}")
        null
    }

    private fun parseByteRange(rangeHeader: String?, totalLength: Long): Pair<Long, Long>? {
        if (totalLength <= 0L) return null
        if (rangeHeader.isNullOrBlank()) return 0L to (totalLength - 1L)
        val clean = rangeHeader.trim()
        if (!clean.startsWith("bytes=", ignoreCase = true)) return null
        val spec = clean.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()
        if (startStr.isEmpty()) {
            val suffix = endStr.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val s = maxOf(0L, totalLength - suffix)
            return s to (totalLength - 1L)
        }
        val start = startStr.toLongOrNull() ?: return null
        val end = if (endStr.isEmpty()) totalLength - 1L else (endStr.toLongOrNull() ?: return null)
        if (start < 0L || start >= totalLength || start > end) return null
        return start to minOf(end, totalLength - 1L)
    }

    private fun writeRangeNotSatisfiable(output: OutputStream, totalLength: Long) {
        val headers = buildString {
            append("HTTP/1.1 416 Range Not Satisfiable\r\n")
            append("Content-Range: bytes */$totalLength\r\n")
            append("Content-Length: 0\r\n")
            append("Accept-Ranges: bytes\r\n")
            appendCommonCastHeaders(supportsRange = true)
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
        recordTrace("RANGE 416 total=$totalLength")
    }

    private fun buildCacheResponseHeaders(
        responseCode: Int,
        responseReason: String,
        mimeType: String,
        contentLength: Long,
        isPartial: Boolean,
        reqStart: Long,
        reqEnd: Long,
        totalLength: Long,
    ): ByteArray {
        return buildString {
            append("HTTP/1.1 $responseCode $responseReason\r\n")
            append("Content-Type: $mimeType\r\n")
            append("Content-Length: $contentLength\r\n")
            if (isPartial) {
                append("Content-Range: bytes $reqStart-$reqEnd/$totalLength\r\n")
            }
            append("Accept-Ranges: bytes\r\n")
            appendCommonCastHeaders(supportsRange = true)
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
    }

    private fun warmTailCache(entry: StreamEntry, totalLen: Long, windowSize: Long) {
        if (entry.tailBytes != null) return
        val now = System.currentTimeMillis()
        val lastFailure = entry.tailWarmFailedAtMs
        if (lastFailure > 0L && now - lastFailure < TAIL_WARM_RETRY_MS) return
        // Claim the warm-up with AtomicBoolean and perform the network fetch outside any lock:
        // holding an entry monitor across the 8-second call serialized concurrent tail requests
        // and could exhaust the fixed client thread pool.
        if (!entry.tailWarmInFlight.compareAndSet(false, true)) return
        try {
            val tailStart = (totalLen - windowSize).coerceAtLeast(0L)
            val target = entry.resolvedUrl ?: entry.link.url
            val httpUrl = target.toHttpUrlOrNull() ?: run {
                entry.tailWarmFailedAtMs = System.currentTimeMillis()
                return
            }
            try {
                val resp = executeUpstreamRequest(
                    client = probeClient,
                    link = entry.link,
                    initialUrl = httpUrl.toString(),
                    method = "GET",
                    extraHeaders = mapOf("Range" to "bytes=$tailStart-${totalLen - 1L}"),
                    allowedOrigins = null,
                )
                resp.use { resp ->
                    if (resp.code != 206) {
                        entry.tailWarmFailedAtMs = System.currentTimeMillis()
                        return
                    }
                    val declared = resp.body.contentLength()
                    if (declared > MAX_TAIL_BYTES) {
                        entry.tailWarmFailedAtMs = System.currentTimeMillis()
                        return
                    }
                    val data = resp.peekBody(MAX_TAIL_BYTES + 1L).bytes()
                    if (data.size.toLong() > MAX_TAIL_BYTES) {
                        entry.tailWarmFailedAtMs = System.currentTimeMillis()
                        return
                    }
                    if (data.isNotEmpty() && tailStart + data.size == totalLen) {
                        entry.tailStartOffset = tailStart
                        entry.tailBytes = data
                    } else {
                        entry.tailWarmFailedAtMs = System.currentTimeMillis()
                    }
                }
            } catch (_: Exception) {
                entry.tailWarmFailedAtMs = System.currentTimeMillis()
            }
        } finally {
            entry.tailWarmInFlight.set(false)
        }
    }

    private fun proxyUpstreamBytes(
        method: String,
        targetUrl: String,
        link: ExtractorLink,
        reqHeaders: Map<String, String>,
        overrideContentType: String?,
        supportsRangeHint: Boolean,
        output: OutputStream,
        entryToPopulate: StreamEntry? = null,
        allowOriginalRetry: Boolean = true,
        allowedOrigins: Set<String>? = null,
    ) {
        val httpUrl = targetUrl.toHttpUrlOrNull()
        if (httpUrl == null) {
            writeSimpleResponse(output, 400, "Bad Request", "Unsupported upstream URL")
            return
        }

        val rangeHeader = reqHeaders["range"]
        val extraHeaders = if (!rangeHeader.isNullOrBlank()) mapOf("Range" to rangeHeader) else emptyMap()
        val client = streamClient
        var activeUrl = targetUrl
        var response: Response = try {
            executeUpstreamRequest(
                client = client,
                link = link,
                initialUrl = activeUrl,
                method = method,
                extraHeaders = extraHeaders,
                allowedOrigins = allowedOrigins,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Upstream request failed for ${CastProxyUpstreamPolicy.redactUrl(activeUrl)}: ${e.javaClass.simpleName}")
            writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Upstream failure")
            return
        }

        // If a cached redirect URL expired (403/404/410), re-resolve once from the original link URL.
        // HLS segment/key URLs are not redirects of the link, so retrying the master playlist
        // there would serve playlist text as media bytes.
        if (allowOriginalRetry && activeUrl != link.url && response.code in listOf(403, 404, 410)) {
            response.close()
            entryToPopulate?.resolvedUrl = null
            activeUrl = link.url
            response = try {
                executeUpstreamRequest(
                    client = client,
                    link = link,
                    initialUrl = activeUrl,
                    method = method,
                    extraHeaders = extraHeaders,
                    allowedOrigins = allowedOrigins,
                )
            } catch (e: Exception) {
                writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Upstream retry failure")
                return
            }
        }

        // TVs probe with HEAD before playback. Many CDNs reject HEAD (403/405/501)
        // or answer it without Content-Length, which makes TVs abort immediately.
        // Synthesize a stable 200 response with the exact total length via GET Range: bytes=0-0.
        var headTotalLength = -1L
        if (method == "HEAD") {
            headTotalLength = parseTotalLengthFromResponse(response)
            if (headTotalLength <= 0L) {
                response.close()
                response = try {
                    executeUpstreamRequest(
                        client = client,
                        link = link,
                        initialUrl = activeUrl,
                        method = "GET",
                        extraHeaders = mapOf("Range" to "bytes=0-0"),
                        allowedOrigins = allowedOrigins,
                    )
                } catch (e: Exception) {
                    writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Upstream probe failure")
                    return
                }
                if (allowOriginalRetry && activeUrl != link.url && response.code in listOf(403, 404, 410)) {
                    response.close()
                    entryToPopulate?.resolvedUrl = null
                    activeUrl = link.url
                    response = try {
                        executeUpstreamRequest(
                            client = client,
                            link = link,
                            initialUrl = activeUrl,
                            method = "GET",
                            extraHeaders = mapOf("Range" to "bytes=0-0"),
                            allowedOrigins = allowedOrigins,
                        )
                    } catch (e: Exception) {
                        writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Upstream probe retry failure")
                        return
                    }
                }
                headTotalLength = parseTotalLengthFromResponse(response)
            }
        }

        response.use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                writeSimpleResponse(output, resp.code, resp.message.ifBlank { "Upstream Error" }, "")
                return
            }

            if (entryToPopulate != null) {
                if (entryToPopulate.resolvedUrl == null) {
                    entryToPopulate.resolvedUrl = resp.request.url.toString()
                }
                if (entryToPopulate.totalLength <= 0L) {
                    val len = parseTotalLengthFromResponse(resp)
                    if (len > 0L) entryToPopulate.totalLength = len
                }
            }

            val contentType = overrideContentType
                ?: resp.header("Content-Type")
                ?: "application/octet-stream"
            val contentLength = if (method == "HEAD" && headTotalLength > 0L) {
                headTotalLength.toString()
            } else {
                resp.header("Content-Length")
            }
            val contentRange = if (method == "HEAD") null else resp.header("Content-Range")
            val isRangeSupported = resp.code == 206 ||
                resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true ||
                (method == "HEAD" && supportsRangeHint)
            val acceptRanges = if (isRangeSupported) "bytes" else "none"
            val responseCode = if (method == "HEAD") 200 else resp.code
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
            var sentBytes = 0L
            recordTrace("RESP $responseCode len=$contentLength cr=$contentRange range=${reqHeaders["range"]}")
            while (true) {
                val read = bodyStream.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
                sentBytes += read
                entryToPopulate?.lastGetActivityMs = System.currentTimeMillis()
            }
            output.flush()
            recordTrace("DONE bytes=$sentBytes range=${reqHeaders["range"]}")
        }
    }

    private fun proxyHlsPlaylist(
        method: String,
        targetUrl: String,
        entry: StreamEntry,
        output: OutputStream,
    ) {
        val httpUrl = targetUrl.toHttpUrlOrNull()
        if (httpUrl == null) {
            writeSimpleResponse(output, 502, "Bad Gateway", "Unsupported HLS playlist URL")
            return
        }

        val resp = try {
            executeUpstreamRequest(
                client = streamClient,
                link = entry.link,
                initialUrl = targetUrl,
                method = "GET",
                allowedOrigins = entry.allowedHlsOrigins,
            )
        } catch (e: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "HLS fetch failed")
            return
        }

        resp.use { r ->
            if (!r.isSuccessful) {
                writeSimpleResponse(output, r.code, r.message.ifBlank { "Error" }, "")
                return
            }
            val declaredLength = r.body.contentLength()
            if (declaredLength > MAX_PLAYLIST_BYTES) {
                writeSimpleResponse(output, 502, "Bad Gateway", "HLS playlist too large")
                return
            }
            val finalUrl = r.request.url.toString()
            entry.allowHlsUrl(finalUrl)
            // +1 sentinel byte detects a chunked playlist that exceeds the cap even when the
            // server does not send Content-Length.
            val bodyBytes = r.peekBody(MAX_PLAYLIST_BYTES + 1L).bytes()
            if (bodyBytes.size.toLong() > MAX_PLAYLIST_BYTES) {
                writeSimpleResponse(output, 502, "Bad Gateway", "HLS playlist too large")
                return
            }
            val bodyText = bodyBytes.toString(Charsets.UTF_8)
            val isPlaylist = isHlsPlaylist(bodyText)
            val bytes: ByteArray
            val contentType: String
            if (isPlaylist) {
                bytes = rewriteM3u8(bodyText, finalUrl, entry.token) { resolved ->
                    entry.allowHlsUrl(resolved)
                }.toByteArray(Charsets.UTF_8)
                contentType = "application/vnd.apple.mpegurl; charset=utf-8"
            } else {
                // A successful status can still carry an HTML error, login or consent page from
                // a CDN. Rewriting that text would fabricate segment routes out of its lines and
                // hide the real failure; relay the upstream body and type unchanged instead.
                bytes = bodyBytes
                contentType = r.header("Content-Type") ?: "application/octet-stream"
            }

            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $contentType\r\n")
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

    internal fun isHlsPlaylist(body: String): Boolean =
        body.removePrefix("\uFEFF").trimStart().startsWith("#EXTM3U")

    internal fun rewriteM3u8(
        manifest: String,
        baseUrl: String,
        token: String,
        onResolvedUrl: ((String) -> Unit)? = null,
    ): String {
        val baseHttpUrl = baseUrl.toHttpUrlOrNull() ?: return manifest

        // Do not match URI= inside SERVER-URI= or X-ASSET-URI=; those are handled separately.
        val uriAttrRegex = Regex("""(?<![-A-Za-z])URI="([^"]+)"""")
        val serverUriRegex = Regex("""SERVER-URI="([^"]+)"""")
        val assetUriRegex = Regex("""X-ASSET-URI="([^"]+)"""")
        val lines = manifest.removePrefix("\uFEFF").lines()
        val out = StringBuilder(manifest.length + 512)
        var expectVariantPlaylistLine = false

        fun routed(isPlaylist: Boolean, resolved: String): String {
            onResolvedUrl?.invoke(resolved)
            return routeFor(isPlaylist, token, resolved)
        }

        for (rawLine in lines) {
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                out.append('\n')
                continue
            }
            if (line.startsWith("#")) {
                if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    expectVariantPlaylistLine = true
                }
                val tag = line.substringBefore(':')
                var replaced = uriAttrRegex.replace(line) { match ->
                    val rawUri = match.groupValues[1]
                    val resolved = baseHttpUrl.resolve(rawUri)?.toString() ?: rawUri
                    val route = routed(isPlaylistUri(tag, resolved), resolved)
                    "URI=\"$route\""
                }
                if (line.startsWith("#EXT-X-DATERANGE", ignoreCase = true)) {
                    replaced = assetUriRegex.replace(replaced) { match ->
                        val rawUri = match.groupValues[1]
                        val resolved = baseHttpUrl.resolve(rawUri)?.toString() ?: rawUri
                        "X-ASSET-URI=\"${routed(false, resolved)}\""
                    }
                }
                if (line.startsWith("#EXT-X-CONTENT-STEERING", ignoreCase = true)) {
                    // Steering JSON is fetched through the byte proxy, not parsed as a playlist.
                    replaced = serverUriRegex.replace(replaced) { match ->
                        val rawUri = match.groupValues[1]
                        val resolved = baseHttpUrl.resolve(rawUri)?.toString() ?: rawUri
                        "SERVER-URI=\"${routed(false, resolved)}\""
                    }
                }
                out.append(replaced).append('\n')
            } else {
                val resolved = baseHttpUrl.resolve(line)?.toString() ?: line
                val isPlaylist = expectVariantPlaylistLine || isPlaylistPath(resolved)
                expectVariantPlaylistLine = false
                out.append(routed(isPlaylist, resolved)).append('\n')
            }
        }
        return out.toString()
    }

    /**
     * URI attributes mean different things per tag: renditions and I-frame playlists are
     * playlists; keys, init maps, parts and preload hints are byte ranges. Extension sniffing
     * alone misroutes extensionless rendition URLs and query strings that merely contain "m3u8".
     */
    private fun isPlaylistUri(tag: String, resolved: String): Boolean = when {
        tag.startsWith("#EXT-X-MEDIA", ignoreCase = true) -> true
        tag.startsWith("#EXT-X-I-FRAME-STREAM-INF", ignoreCase = true) -> true
        tag.startsWith("#EXT-X-RENDITION-REPORT", ignoreCase = true) -> true
        else -> isPlaylistPath(resolved)
    }

    private fun isPlaylistPath(resolved: String): Boolean {
        val path = resolved.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".m3u")
    }

    private fun routeFor(isPlaylist: Boolean, token: String, resolved: String): String {
        val encoded = encodeBase64Url(resolved)
        return if (isPlaylist) {
            "/hls/$token/playlist.m3u8?u=$encoded"
        } else {
            "/hls/$token/seg?u=$encoded"
        }
    }

    private fun proxySubtitle(
        method: String,
        entry: StreamEntry?,
        sub: SubtitleData,
        targetFormat: String,
        output: OutputStream,
    ) {
        if (isLocalMediaUrl(sub.url)) {
            when (val local = readLocalSubtitle(sub.url)) {
                is BoundedRead.Data -> writeSubtitleText(
                    method,
                    SubtitleText.decode(local.bytes),
                    targetFormat,
                    output,
                )
                BoundedRead.TooLarge -> writeSimpleResponse(
                    output,
                    413,
                    "Payload Too Large",
                    "Subtitle file too large",
                )
                null -> writeSimpleResponse(
                    output,
                    404,
                    "Not Found",
                    "Local subtitle is no longer readable",
                )
            }
            return
        }

        val httpUrl = sub.url.toHttpUrlOrNull()
        if (httpUrl == null) {
            writeSimpleResponse(output, 502, "Bad Gateway", "Unsupported subtitle URL")
            return
        }
        val originalUrl = entry?.link?.url
        if (originalUrl == null) {
            writeSimpleResponse(output, 502, "Bad Gateway", "Subtitle session link missing")
            return
        }
        val filteredHeaders = CastProxyUpstreamPolicy.subtitleRequestHeaders(
            linkUrl = originalUrl,
            subtitleUrl = sub.url,
            subtitleHeaders = sub.headers,
        )
        val resp = try {
            executeUpstreamRequest(
                client = streamClient,
                link = entry.link,
                initialUrl = sub.url,
                method = "GET",
                sourceHeaders = filteredHeaders,
                allowedOrigins = null,
            )
        } catch (e: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway", e.message ?: "Subtitle fetch failed")
            return
        }

        resp.use { r ->
            if (!r.isSuccessful) {
                writeSimpleResponse(output, r.code, r.message.ifBlank { "Error" }, "")
                return
            }
            // Subtitle files are frequently CP1252/UTF-16 legacy encodings; r.body.string()
            // guesses from the header only and mangles accents on the TV.
            val declaredLength = r.body.contentLength()
            if (declaredLength > MAX_SUBTITLE_BYTES) {
                writeSimpleResponse(output, 413, "Payload Too Large", "Subtitle file too large")
                return
            }
            val bodyBytes = r.peekBody(MAX_SUBTITLE_BYTES + 1L).bytes()
            if (bodyBytes.size.toLong() > MAX_SUBTITLE_BYTES) {
                writeSimpleResponse(output, 413, "Payload Too Large", "Subtitle file too large")
                return
            }
            writeSubtitleText(
                method,
                SubtitleText.decode(bodyBytes, r.header("Content-Type")),
                targetFormat,
                output,
            )
        }
    }

    private fun writeSubtitleText(
        method: String,
        raw: String,
        targetFormat: String,
        output: OutputStream,
    ) {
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

    private fun isLocalMediaUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("content://") || lower.startsWith("file://")
    }

    private fun readLocalSubtitle(url: String): BoundedRead? = try {
        val uri = url.toUri()
        when (uri.scheme) {
            "content" -> appContext?.contentResolver?.openInputStream(uri)
                ?.use { readLimitedBytes(it, MAX_SUBTITLE_BYTES) }
            else -> uri.path?.let { path ->
                java.io.File(path).inputStream().use { readLimitedBytes(it, MAX_SUBTITLE_BYTES) }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to read local subtitle: ${e.message}")
        null
    }

    internal sealed interface BoundedRead {
        class Data(val bytes: ByteArray) : BoundedRead
        data object TooLarge : BoundedRead
    }

    /**
     * Reads at most [maxBytes] from [input]. A local subtitle can be any file the user picked,
     * so an unbounded read would let a huge or endless stream exhaust the cast service's heap.
     */
    internal fun readLimitedBytes(input: InputStream, maxBytes: Long): BoundedRead {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return BoundedRead.TooLarge
            out.write(buffer, 0, read)
        }
        return BoundedRead.Data(out.toByteArray())
    }

    private fun ensureWebVtt(raw: String): String {
        val cleaned = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        if (cleaned.trimStart().startsWith("WEBVTT")) return cleaned
        val timestampRegex = Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})""")
        return "WEBVTT\n\n" + timestampRegex.replace(cleaned, "$1.$2")
    }

    internal fun ensureSrt(raw: String): String {
        val cleaned = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        if (!cleaned.trimStart().startsWith("WEBVTT")) return cleaned

        val cueTimeRegex = Regex(
            """^\s*((?:\d{2}:)?\d{2}:\d{2}\.\d{3})\s+-->\s+((?:\d{2}:)?\d{2}:\d{2}\.\d{3}).*$"""
        )
        fun normalizeTs(ts: String): String {
            val withCommas = ts.replace('.', ',')
            return if (withCommas.count { it == ':' } == 1) "00:$withCommas" else withCommas
        }

        val blocks = cleaned.split(Regex("""\n(?:[ \t]*\n)+"""))
        val out = StringBuilder(cleaned.length)
        var cueNum = 1
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val first = lines.first().trimStart()
            if (first.startsWith("WEBVTT") || first.startsWith("NOTE") ||
                first.startsWith("STYLE") || first.startsWith("REGION")
            ) {
                continue
            }
            val arrowIdx = lines.indexOfFirst { cueTimeRegex.containsMatchIn(it) }
            if (arrowIdx < 0) continue
            val match = cueTimeRegex.find(lines[arrowIdx]) ?: continue
            val startTs = normalizeTs(match.groupValues[1])
            val endTs = normalizeTs(match.groupValues[2])
            val payload = lines.drop(arrowIdx + 1)
            if (payload.isEmpty()) continue

            out.append(cueNum++).append('\n')
            out.append(startTs).append(" --> ").append(endTs).append('\n')
            for (textLine in payload) {
                out.append(textLine).append('\n')
            }
            out.append('\n')
        }
        return out.toString().trimEnd().let { if (it.isEmpty()) "" else "$it\n" }
    }

    private fun buildUpstreamHeaders(
        link: ExtractorLink,
        targetUrl: String? = null,
        sourceHeaders: Map<String, String>? = null,
    ): Headers {
        val builder = Headers.Builder()
        val all = sourceHeaders ?: link.getAllHeaders()
        val target = targetUrl ?: link.url
        val stripCredentials = CastProxyUpstreamPolicy.shouldStripCredentials(link.url, target)
        var hasUa = false
        for ((k, v) in all) {
            if (k.equals("range", ignoreCase = true) || k.equals("host", ignoreCase = true)) continue
            if (stripCredentials && CastProxyUpstreamPolicy.isCredentialHeader(k)) continue
            if (k.equals("user-agent", ignoreCase = true)) hasUa = true
            builder.add(k, v)
        }
        if (!hasUa) {
            builder.add("User-Agent", USER_AGENT)
        }
        return builder.build()
    }

    /**
     * Executes one upstream request and follows redirects manually so credentials can be
     * stripped whenever a hop leaves the original link's origin, and so HLS routes can restrict
     * redirects to the session's pinned origin allowlist.
     */
    private fun executeUpstreamRequest(
        client: OkHttpClient,
        link: ExtractorLink,
        initialUrl: String,
        method: String,
        extraHeaders: Map<String, String> = emptyMap(),
        allowedOrigins: Set<String>? = null,
        sourceHeaders: Map<String, String>? = null,
    ): Response {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            val httpUrl = currentUrl.toHttpUrlOrNull()
                ?: throw java.io.IOException("Unsupported upstream URL")
            if (allowedOrigins != null &&
                CastProxyUpstreamPolicy.originOf(currentUrl) !in allowedOrigins
            ) {
                throw java.io.IOException("Upstream origin is not allowed")
            }
            val builder = Request.Builder()
                .url(httpUrl)
                .headers(buildUpstreamHeaders(link, currentUrl, sourceHeaders))
            extraHeaders.forEach { (name, value) -> builder.header(name, value) }
            if (method.equals("HEAD", ignoreCase = true)) {
                builder.head()
            } else {
                builder.get()
            }
            val response = client.newCall(builder.build()).execute()
            if (!CastProxyUpstreamPolicy.isRedirectCode(response.code)) {
                return response
            }
            val location = response.header("Location")
            if (location.isNullOrBlank()) return response
            val nextUrl = httpUrl.resolve(location)?.toString()
            if (nextUrl == null ||
                !CastProxyUpstreamPolicy.isRedirectAllowed(nextUrl, allowedOrigins)
            ) {
                response.close()
                throw java.io.IOException("Redirect target is not allowed")
            }
            response.close()
            redirects += 1
            if (redirects > MAX_UPSTREAM_REDIRECTS) {
                throw java.io.IOException("Too many upstream redirects")
            }
            currentUrl = nextUrl
        }
    }

    private fun constantTimeEquals(provided: String, expected: String): Boolean =
        MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )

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

    private fun buildPlayPage(entry: StreamEntry): String {
        val isHls = entry.link.type == ExtractorLinkType.M3U8 ||
            entry.extension.equals("m3u8", ignoreCase = true)
        val isDash = entry.link.type == ExtractorLinkType.DASH ||
            entry.extension.equals("mpd", ignoreCase = true)
        val mode = when {
            isDash -> RemotePlayPage.Mode.UNSUPPORTED
            isHls -> RemotePlayPage.Mode.HLS
            else -> RemotePlayPage.Mode.DIRECT
        }
        val streamPath = if (mode == RemotePlayPage.Mode.HLS) {
            RemotePlayPage.hlsPath(entry.token)
        } else {
            RemotePlayPage.streamPath(entry.token, entry.extension)
        }
        val subtitles = entry.subtitles.mapIndexedNotNull { index, sub ->
            // Embedded tracks live inside the container; only sidecar files have a URL to serve.
            if (sub.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) return@mapIndexedNotNull null
            RemotePlayPage.SubtitleTrack(
                label = sub.name.ifBlank { "Subtitle ${index + 1}" },
                language = sub.getIETF_tag(),
                path = RemotePlayPage.subtitlePath(entry.token, index),
            )
        }
        val source = listOf(entry.link.name.trim(), Qualities.getStringByInt(entry.link.quality))
            .filter { it.isNotBlank() }
            .joinToString(" \u2022 ")
            .takeIf { it != entry.link.name.trim() }
            .orEmpty()
        return RemotePlayPage.build(
            RemotePlayPage.PageSpec(
                title = entry.link.name,
                source = source,
                streamPath = streamPath,
                mimeType = entry.mimeType,
                mode = mode,
                subtitles = subtitles,
            )
        )
    }

    private fun writeHtmlResponse(output: OutputStream, method: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            appendCommonCastHeaders(supportsRange = false)
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (method != "HEAD") output.write(bytes)
        output.flush()
    }

    private fun writeSimpleResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        body: String,
        includeCors: Boolean = true,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            if (includeCors) {
                appendCommonCastHeaders()
            } else {
                append("Cache-Control: no-store\r\n")
            }
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private class LineTooLongException : Exception()
    private class HeaderTimeoutException : Exception()

    private fun readLine(
        input: InputStream,
        socket: Socket,
        budget: HeaderReadBudget,
    ): String? {
        val buf = ByteArrayOutputStream(128)
        while (true) {
            val timeoutMs = budget.nextReadTimeoutMs() ?: throw HeaderTimeoutException()
            try {
                socket.soTimeout = timeoutMs
            } catch (_: SocketException) {
                throw HeaderTimeoutException()
            }
            val b = try {
                input.read()
            } catch (_: SocketTimeoutException) {
                throw HeaderTimeoutException()
            }
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString("US-ASCII")
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (buf.size() >= MAX_HEADER_LINE) throw LineTooLongException()
                buf.write(b)
            }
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
        value.encodeUtf8().base64Url()

    private fun decodeBase64Url(value: String): String? = try {
        value.decodeBase64()?.utf8()
    } catch (_: Exception) {
        null
    }
}
