package com.lagradost.cloudstream3.utils

import com.lagradost.api.Log
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.InternalAPI
import com.lagradost.cloudstream3.app
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.pow

/**
 * Parses an HLS attribute list (`KEY=VALUE,KEY="quoted,value"`).
 *
 * Quoted values may contain commas and escaped characters; unquoted values end
 * at the next comma. Names are trimmed and uppercased, values are trimmed and
 * surrounding quotes are stripped. The first occurrence of a duplicate name
 * wins, matching RFC 8216's attribute-list rules.
 */
internal fun parseAttributeList(input: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    var index = 0
    val length = input.length
    while (index < length) {
        while (index < length && (input[index].isWhitespace() || input[index] == ',')) index++
        if (index >= length) break

        val keyStart = index
        while (index < length && input[index] != '=' && input[index] != ',') index++
        val key = input.substring(keyStart, index).trim().uppercase()
        if (index >= length || input[index] == ',') {
            if (index < length) index++
            continue
        }

        index++ // '='
        while (index < length && input[index].isWhitespace()) index++
        val value: String
        if (index < length && input[index] == '"') {
            index++ // opening quote
            val builder = StringBuilder()
            while (index < length) {
                val c = input[index]
                if (c == '\\' && index + 1 < length) {
                    builder.append(input[index + 1])
                    index += 2
                } else if (c == '"') {
                    index++
                    break
                } else {
                    builder.append(c)
                    index++
                }
            }
            value = builder.toString().trim()
            while (index < length && input[index] != ',') index++
            if (index < length) index++
        } else {
            val valueStart = index
            while (index < length && input[index] != ',') index++
            value = input.substring(valueStart, index).trim()
            if (index < length) index++
        }

        if (key.isNotEmpty() && !result.containsKey(key)) {
            result[key] = value
        }
    }
    return result
}

/** backwards api surface */
class M3u8Helper {
    companion object {
        suspend fun generateM3u8(
            source: String,
            streamUrl: String,
            referer: String,
            quality: Int? = null,
            headers: Map<String, String> = mapOf(),
            name: String = source
        ): List<ExtractorLink> {
            return M3u8Helper2.generateM3u8(source, streamUrl, referer, quality, headers, name)
        }
    }


    data class M3u8Stream(
        val streamUrl: String,
        val quality: Int? = null,
        val headers: Map<String, String> = mapOf()
    )

    suspend fun m3u8Generation(m3u8: M3u8Stream, returnThis: Boolean? = true): List<M3u8Stream> {
        return M3u8Helper2.m3u8Generation(m3u8, returnThis ?: true)
    }
}


object M3u8Helper2 {
    private val TAG = "M3u8Helper"

    private val aesCbc = CryptographyProvider.Default.get(AES.CBC)

    suspend fun generateM3u8(
        source: String,
        streamUrl: String,
        referer: String,
        quality: Int? = null,
        headers: Map<String, String> = mapOf(),
        name: String = source
    ): List<ExtractorLink> {
        val effectiveHeaders = if (referer.isNotBlank() && headers.keys.none { it.equals("referer", ignoreCase = true) }) {
            headers + ("referer" to referer)
        } else {
            headers
        }
        return m3u8Generation(
            M3u8Helper.M3u8Stream(
                streamUrl = streamUrl,
                quality = quality,
                headers = effectiveHeaders,
            ), true
        )
            .map { stream ->
                newExtractorLink(
                    source,
                    name = name,
                    stream.streamUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = referer
                    this.quality = stream.quality ?: Qualities.Unknown.value
                    this.headers = stream.headers
                }
            }
    }

    private val TS_EXTENSION_REGEX =
        Regex("""#EXTINF:(([0-9]*[.])?[0-9]+|).*\n(.+?\n)""") // fuck it we ball, who cares about the type anyways

    private fun absoluteExtensionDetermination(url: String): String? {
        val split = url.split("/")
        val gg: String = split[split.size - 1].split("?")[0]
        return if (gg.contains(".")) {
            gg.split(".").ifEmpty { null }?.last()
        } else null
    }

    internal fun toBytes16Big(n: Int): ByteArray {
        return ByteArray(16) {
            val fixed = n / 256.0.pow((15 - it))
            (maxOf(0, fixed.toInt()) % 256).toByte()
        }
    }

    private fun defaultIv(index: Int): ByteArray {
        return toBytes16Big(index + 1)
    }

    @OptIn(DelicateCryptographyApi::class)
    fun getDecrypted(
        secretKey: ByteArray,
        data: ByteArray,
        iv: ByteArray = byteArrayOf(),
        index: Int,
    ): ByteArray {
        val ivKey = if (iv.isEmpty()) defaultIv(index) else iv
        val aesKey = aesCbc.keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, secretKey)
        return aesKey.cipher(padding = true).decryptWithIvBlocking(ivKey, data)
    }

    private fun getParentLink(url: String): String {
        val split = url.split("/").toMutableList()
        split.removeAt(split.lastIndex)
        return split.joinToString("/")
    }

    private fun isNotCompleteUrl(url: String): Boolean {
        return !url.startsWith("https://") && !url.startsWith("http://")
    }

    /** Resolves a playlist entry against the playlist url, as done for variants in [HlsPlaylistParser] */
    private fun resolveUrl(playlistUrl: String, url: String): String {
        return if (isNotCompleteUrl(url)) {
            HlsPlaylistParser.UrlUtil.resolveToUrl(playlistUrl, url).toString()
        } else {
            url
        }
    }

    @Throws
    suspend fun m3u8Generation(
        m3u8: M3u8Helper.M3u8Stream,
        returnThis: Boolean = true
    ): List<M3u8Helper.M3u8Stream> {
        val list = mutableListOf<M3u8Helper.M3u8Stream>()
        val response = app.get(m3u8.streamUrl, headers = m3u8.headers).text
        val parsed = HlsPlaylistParser.parse(m3u8.streamUrl, response)

        var anyFound = false
        if (parsed != null) {
            for (video in parsed.variants) {
                // The m3u8 should not be split it that causes a loss of audio, however this can not be done reliably
                // Therefore that should be figured out on the extension level, so only "trick play" is checked for
                if (video.isTrickPlay()) {
                    //println("Denied m3u8Generation, isTrickPlay = ${video.isTrickPlay()} containsAudio = ${video.containsAudio()}, codec = ${video.format.codecs}, url = ${video.url}")
                    continue
                }

                anyFound = true
                val quality = video.format.height
                list.add(
                    M3u8Helper.M3u8Stream(
                        streamUrl = video.url.toString(),
                        quality = if (quality > 0) quality else null,
                        headers = m3u8.headers
                    )
                )
            }
        }

        // If it is not a "Master Playlist", or if it does not contain any playable "Media Playlist" or if it should return itself
        if (parsed == null || !anyFound || returnThis) {
            // Only include it if is a "Media Playlist" (any TS files are found), or if it is a "Master Playlist" (parsing is non null)
            if (parsed != null || TS_EXTENSION_REGEX.containsMatchIn(response)) {
                list += m3u8
            } else {
                Log.i(TAG, "M3u8 Playlist is not a \"Master Playlist\" nor a \"Media Playlist\". Removing this link as it is invalid and will not open in player: ${m3u8.streamUrl}")
            }
        }

        return list
    }

    data class TsLink(
        val url: String,
        val time: Double?,
    )

    /**
     * The container the concatenated segments of a media playlist form.
     *
     * The name matters: a concatenation of MPEG-TS segments is a valid .ts and
     * no player opens it as .mp4, and a concatenation of fMP4 fragments is only
     * an .mp4 once its init segment is written in front of it.
     */
    @InternalAPI
    enum class HlsSegmentFormat(val extension: String) {
        MPEG_TS("ts"),
        FMP4("mp4"),
    }

    /** `#EXT-X-PLAYLIST-TYPE`; null when the tag is absent. */
    @InternalAPI
    enum class HlsPlaylistType {
        VOD,
        EVENT,
    }

    /**
     * How a parsed snapshot can be turned into a file. A sliding window cannot
     * be captured one-shot without silently truncating it, so the writer
     * refuses it instead of reporting success.
     */
    @InternalAPI
    enum class HlsFeedKind {
        /** `#EXT-X-ENDLIST`, or `PLAYLIST-TYPE:VOD`, makes this the whole stream. */
        FINAL,

        /** `PLAYLIST-TYPE:EVENT`: the server may only append, so polling extends it. */
        APPEND_ONLY,

        /** A sliding live window with no end; a snapshot is not the stream. */
        LIVE,
    }

    /** `BYTERANGE="<length>[@<offset>]"`; the offset defaults to the previous range's end. */
    @InternalAPI
    data class ByteRange(val length: Long, val offset: Long? = null)

    /**
     * The `#EXT-X-MAP` header of an fMP4 playlist. Holds everything that makes
     * the fragments decodable (ftyp, moov), so it is fetched once and written
     * before segment 0.
     */
    @InternalAPI
    data class InitializationSegment(
        val url: String,
        val byteRange: ByteRange? = null,
    )

    /**
     * The `#EXT-X-KEY` in effect for a run of segments. HLS keys rotate by
     * placing a new key tag in the playlist, so the key is a per-segment
     * property, not a per-download one. The key bytes are fetched lazily and
     * cached by URL when a segment is resolved.
     */
    internal data class SegmentKeySpec(
        val url: String,
        /** Explicit IV from the key tag; null means the media sequence number. */
        val iv: ByteArray?,
        val headers: Map<String, String>,
        /** True for METHOD=SAMPLE-AES; the segment decrypts per media sample. */
        val sampleAes: Boolean = false,
    )

    data class LazyHlsDownloadData(
        private val encryptionData: ByteArray,
        private val encryptionIv: ByteArray,
        val isEncrypted: Boolean,
        val allTsLinks: List<TsLink>,
        val relativeUrl: String,
        val headers: Map<String, String>,
    ) {
        /**
         * Decided while parsing; the writer names the file from this.
         *
         * The download plan is exposed as functions, not properties, so its
         * public surface is a single @InternalAPI declaration per value. The
         * ABI validator excludes those, keeping the plugin SDK unchanged.
         */
        private var detectedFormat: HlsSegmentFormat = HlsSegmentFormat.MPEG_TS
        private var initSegment: InitializationSegment? = null
        private var mediaSequence: Long = 0L
        private var segmentByteRanges: List<ByteRange?> = emptyList()
        // Playlist position of each stored segment; the default IV source.
        private var segmentMediaSequences: List<Long> = emptyList()
        private var segmentKeySpecs: List<SegmentKeySpec?> = emptyList()
        private var initKeySpec: SegmentKeySpec? = null
        private var initMediaSequence: Long = 0L
        // Snapshot state used to decide whether a playlist is finished and how
        // long a recorder must wait before refreshing it.
        private var hasEndlist: Boolean = false
        private var playlistType: HlsPlaylistType? = null
        private var targetDurationSeconds: Double = 0.0
        private var mediaPlaylistUrl: String? = null
        // Key bytes are shared by every segment under the same key tag; a
        // mutex keeps parallel resolvers from fetching the same URI twice.
        private val keyBytesByUrl = mutableMapOf<String, ByteArray>()
        private val keyMutex = Mutex()
        // The init section is the same for every segment; sample-AES
        // decryption needs it per segment, so it is fetched once and shared.
        private var cachedInitBytes: ByteArray? = null
        private val initMutex = Mutex()

        @InternalAPI
        fun segmentFormat(): HlsSegmentFormat = detectedFormat

        @InternalAPI
        fun initializationSegment(): InitializationSegment? = initSegment

        /** True when the snapshot carried `#EXT-X-ENDLIST`. */
        @InternalAPI
        fun hasEndlist(): Boolean = hasEndlist

        @InternalAPI
        fun playlistType(): HlsPlaylistType? = playlistType

        /** `#EXT-X-TARGETDURATION` in seconds, 0 when absent. */
        @InternalAPI
        fun targetDurationSeconds(): Double = targetDurationSeconds

        /** The media playlist URL after resolving a master playlist. */
        @InternalAPI
        fun mediaPlaylistUrl(): String? = mediaPlaylistUrl

        /**
         * A stable identity for one segment: its URL plus, when it is a
         * sub-range, the range itself. Two windows of one resource would
         * otherwise hash identically, and a resume could append the wrong one.
         */
        @InternalAPI
        fun segmentIdentity(index: Int): String {
            val ts = allTsLinks.getOrNull(index)
                ?: throw IllegalArgumentException("index must be in the bounds of the ts")
            val range = segmentByteRanges.getOrNull(index) ?: return ts.url
            return "${ts.url}@${range.offset ?: 0L}:${range.length}"
        }

        internal fun configure(
            format: HlsSegmentFormat,
            initSegment: InitializationSegment?,
            byteRanges: List<ByteRange?>,
            firstMediaSequence: Long,
            segmentKeys: List<SegmentKeySpec?> = emptyList(),
            initializationKey: SegmentKeySpec? = null,
            initializationMediaSequence: Long = firstMediaSequence,
            segmentMediaSequences: List<Long> = emptyList(),
            hasEndlist: Boolean = false,
            playlistType: HlsPlaylistType? = null,
            targetDurationSeconds: Double = 0.0,
            mediaPlaylistUrl: String? = null,
        ) {
            detectedFormat = format
            this.initSegment = initSegment
            segmentByteRanges = byteRanges
            mediaSequence = firstMediaSequence
            segmentKeySpecs = segmentKeys
            initKeySpec = initializationKey
            initMediaSequence = initializationMediaSequence
            this.segmentMediaSequences = segmentMediaSequences
            this.hasEndlist = hasEndlist
            this.playlistType = playlistType
            this.targetDurationSeconds = targetDurationSeconds
            this.mediaPlaylistUrl = mediaPlaylistUrl
        }

        private suspend fun fetchKey(spec: SegmentKeySpec): ByteArray = keyMutex.withLock {
            keyBytesByUrl[spec.url] ?: run {
                val response = app.get(spec.url, headers = spec.headers)
                validateResponse(
                    code = response.code,
                    contentRange = response.headers["Content-Range"],
                    range = null,
                    what = "HLS key",
                )
                val bytes = response.body.use { body -> body.bytes() }
                if (bytes.size != 16) {
                    throw ErrorLoadingException(
                        "Invalid HLS key (code=${response.code}, bytes=${bytes.size}) for ${spec.url}"
                    )
                }
                keyBytesByUrl[spec.url] = bytes
                bytes
            }
        }

        val size get() = allTsLinks.size

        private class TerminalHttpException(val code: Int) : Exception("Terminal HTTP error $code")

        /**
         * Rejects responses that are not usable media. 401/403/404/410 are
         * terminal so retry loops give up on a dead mirror; every other
         * non-2xx (including 429 and 5xx) is a retryable ErrorLoadingException.
         * A 206 answer to a ranged request must carry a Content-Range matching
         * the requested window, otherwise the body cannot be placed safely.
         * A 200 answer to a ranged request is still accepted as the full
         * resource; callers slice the requested window out of it.
         */
        private fun validateResponse(
            code: Int,
            contentRange: String?,
            range: ByteRange?,
            what: String,
        ) {
            if (code == 401 || code == 403 || code == 404 || code == 410) {
                throw TerminalHttpException(code)
            }
            if (code !in 200..299) {
                throw ErrorLoadingException("HTTP $code for $what")
            }
            if (range != null) {
                if (code == 206) {
                    if (!matchesRequestedRange(contentRange, range)) {
                        throw ErrorLoadingException(
                            "Invalid Content-Range '$contentRange' for $what"
                        )
                    }
                } else if (code != 200) {
                    throw ErrorLoadingException("HTTP $code for ranged $what")
                }
            }
        }

        private fun matchesRequestedRange(contentRange: String?, range: ByteRange): Boolean {
            val header = contentRange?.trim() ?: return false
            if (!header.startsWith("bytes ", ignoreCase = true)) return false
            val spec = header.substring(6).trim()
            val rangePart = spec.substringBefore('/', "")
            val totalPart = spec.substringAfter('/', "")
            if (rangePart.isEmpty() || totalPart.isEmpty()) return false
            val dash = rangePart.indexOf('-')
            if (dash <= 0 || dash == rangePart.lastIndex) return false
            val start = rangePart.substring(0, dash).trim().toLongOrNull() ?: return false
            val end = rangePart.substring(dash + 1).trim().toLongOrNull() ?: return false
            if (start < 0 || end < start) return false
            val expectedStart = (range.offset ?: 0L).coerceAtLeast(0L)
            val expectedEnd = expectedStart + range.length - 1
            if (start != expectedStart || end < expectedEnd) return false
            if (totalPart != "*") {
                val total = totalPart.trim().toLongOrNull() ?: return false
                if (total < 0 || end >= total) return false
            }
            return true
        }

        suspend fun resolveLinkWhileSafe(
            index: Int,
            tries: Int = 3,
            failDelay: Long = 3000,
            condition: (() -> Boolean)
        ): ByteArray? {
            for (i in 0 until tries) {
                if (!condition()) return null

                try {
                    val out = resolveLink(index)
                    return if (condition()) out else null
                } catch (e: IllegalArgumentException) {
                    return null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TerminalHttpException) {
                    return null
                } catch (t: Throwable) {
                    delay(failDelay)
                }
            }
            return null
        }

        suspend fun resolveLinkSafe(
            index: Int,
            tries: Int = 3,
            failDelay: Long = 3000
        ): ByteArray? {
            for (i in 0 until tries) {
                try {
                    return resolveLink(index)
                } catch (e: IllegalArgumentException) {
                    return null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TerminalHttpException) {
                    return null
                } catch (t: Throwable) {
                    delay(failDelay)
                }
            }
            return null
        }

        @Throws
        suspend fun resolveLink(index: Int): ByteArray {
            if (index < 0 || index >= size) throw IllegalArgumentException("index must be in the bounds of the ts")
            val ts = allTsLinks[index]
            val range = segmentByteRanges.getOrNull(index)
            val targetHeaders = headersForTarget(headers, mediaPlaylistUrl ?: relativeUrl, ts.url)
            val requestHeaders = if (range == null) {
                targetHeaders
            } else {
                val start = range.offset ?: 0L
                targetHeaders + ("Range" to "bytes=$start-${start + range.length - 1}")
            }

            val tsResponse = app.get(ts.url, headers = requestHeaders)
            var tsData = tsResponse.body.use { body ->
                validateResponse(
                    code = tsResponse.code,
                    contentRange = tsResponse.headers["Content-Range"],
                    range = range,
                    what = "HLS media segment",
                )
                body.bytes()
            }
            if (tsData.isEmpty()) throw ErrorLoadingException("no data")

            if (range != null) {
                if (range.length > Int.MAX_VALUE) throw ErrorLoadingException("byte range too large")
                val start = (range.offset ?: 0L).coerceAtLeast(0L)
                // A 206 means the body is already the window; a 200 means the
                // server ignored Range and sent the whole resource.
                val honoredRange = tsResponse.code == 206
                if (honoredRange) {
                    // Only trim if the server returned more than asked for.
                    if (tsData.size > range.length) {
                        tsData = tsData.copyOfRange(0, range.length.toInt())
                    }
                } else {
                    if (start >= tsData.size) throw ErrorLoadingException("byte range outside response")
                    val end = (start + range.length).coerceAtMost(tsData.size.toLong())
                    tsData = tsData.copyOfRange(start.toInt(), end.toInt())
                }
                if (tsData.size.toLong() != range.length) {
                    throw ErrorLoadingException("short byte range ${tsData.size}/${range.length}")
                }
            }

            // Some sources respond with "error 404" or similar, this checks for small responses that
            // looks like ASCII. A 206 window is the segment itself and may be small,
            // so only the full-body case is checked.
            val rangeHonored = range != null && tsResponse.code == 206
            if (!rangeHonored && tsData.size < 128 && tsData.all { it >= 0 }) {
                throw ErrorLoadingException("ASCII found instead of data")
            }

            val keySpec = segmentKeySpecs.getOrNull(index)
            val key = when {
                keySpec != null -> fetchKey(keySpec)
                segmentKeySpecs.isEmpty() && isEncrypted && encryptionData.isNotEmpty() -> encryptionData
                else -> null
            }
            if (key == null) return tsData

            // SAMPLE-AES fMP4 protects media samples (cbcs), not the whole
            // segment: the fragment is decrypted in place using the init
            // section's tenc and the fragment's senc. The init section itself
            // stays plain, so it is fetched raw.
            if (keySpec?.sampleAes == true) {
                val init = fetchInitializationRaw()
                    ?: throw UnsupportedOperationException(
                        "SAMPLE-AES fMP4 segment has no #EXT-X-MAP initialization segment"
                    )
                return Fmp4Cbcs.decrypt(tsData, init, key)
            }

            // RFC 8216 4.3.2.4: without an IV attribute the media sequence
            // number of the segment is the IV. The parser records the real
            // playlist position, so a skipped gap segment does not shift it;
            // getDecrypted keeps its legacy index+1 default for plugin callers.
            val iv = keySpec?.iv
                ?: if (keySpec != null) {
                    val sequence = segmentMediaSequences.getOrNull(index)
                        ?: (mediaSequence + index)
                    toBytes16Big(sequence.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                } else {
                    encryptionIv
                }
            return getDecrypted(key, tsData, iv, index)
        }

        /**
         * Fetches the init segment that has to be written before segment 0.
         * Returns null for a playlist without one, so the caller handles
         * MPEG-TS and a missing header the same way.
         *
         * An init section under SAMPLE-AES is plain: RFC 8216 4.3.2.5 only
         * requires the IV attribute when it is encrypted with AES-128, and
         * media samples are what SAMPLE-AES protects.
         */
        @InternalAPI
        suspend fun resolveInitialization(): ByteArray? {
            val data = fetchInitializationRaw() ?: return null
            val keySpec = initKeySpec
            if (keySpec?.sampleAes == true) return data
            val key = when {
                keySpec != null -> fetchKey(keySpec)
                segmentKeySpecs.isEmpty() && isEncrypted && encryptionData.isNotEmpty() -> encryptionData
                else -> null
            } ?: return data

            val iv = keySpec?.iv
                ?: if (keySpec != null) {
                    toBytes16Big(initMediaSequence.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                } else {
                    encryptionIv
                }
            return getDecrypted(key, data, iv, 0)
        }

        /** The raw init section, cached across segments. */
        private suspend fun fetchInitializationRaw(): ByteArray? = initMutex.withLock {
            cachedInitBytes?.let { return@withLock it }
            val header = initSegment ?: return@withLock null
            val range = header.byteRange
            val targetHeaders = headersForTarget(headers, mediaPlaylistUrl ?: relativeUrl, header.url)
            val requestHeaders = if (range == null) {
                targetHeaders
            } else {
                val start = range.offset ?: 0L
                targetHeaders + ("Range" to "bytes=$start-${start + range.length - 1}")
            }

            val response = app.get(header.url, headers = requestHeaders)
            var data = response.body.use { body ->
                validateResponse(
                    code = response.code,
                    contentRange = response.headers["Content-Range"],
                    range = range,
                    what = "HLS init segment",
                )
                body.bytes()
            }

            if (data.isEmpty()) throw ErrorLoadingException("no init segment data")
            // Same guard as segments: an error page is small and printable. A 206
            // body is already the requested window, so it is trusted as binary;
            // the full-body case is checked before any slicing because the window
            // of a legitimate binary header can be all positive bytes on its own.
            val honoredRange = response.code == 206
            if (!honoredRange && data.size < 128 && data.all { it >= 0 }) {
                throw ErrorLoadingException("ASCII found instead of init segment data")
            }

            if (range != null) {
                if (range.length > Int.MAX_VALUE) throw ErrorLoadingException("init segment byte range too large")
                val start = (range.offset ?: 0L).coerceAtLeast(0L)
                if (honoredRange) {
                    if (data.size > range.length) {
                        data = data.copyOfRange(0, range.length.toInt())
                    }
                } else {
                    if (start >= data.size) throw ErrorLoadingException("init segment byte range outside response")
                    val end = (start + range.length).coerceAtMost(data.size.toLong())
                    data = data.copyOfRange(start.toInt(), end.toInt())
                }
                if (data.isEmpty() || data.size.toLong() != range.length) {
                    throw ErrorLoadingException("empty init segment byte range")
                }
            }

            cachedInitBytes = data
            data
        }
    }

    private fun extractOrigin(url: String?): String? {
        val raw = url?.trim().orEmpty()
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = raw.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null
        val authority = raw.substring(schemeEnd + 3)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
        if (authority.isEmpty()) return null
        val host: String
        val port: Int
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close <= 1) return null
            host = authority.substring(0, close + 1).lowercase()
            val tail = authority.substring(close + 1)
            port = when {
                tail.isEmpty() -> if (scheme == "https") 443 else 80
                tail.startsWith(":") -> tail.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
        } else {
            val colon = authority.lastIndexOf(':')
            if (colon >= 0) {
                if (authority.indexOf(':') != colon) return null
                host = authority.substring(0, colon).lowercase()
                port = authority.substring(colon + 1).toIntOrNull() ?: return null
            } else {
                host = authority.lowercase()
                port = if (scheme == "https") 443 else 80
            }
        }
        if (host.isBlank() || port !in 1..65535) return null
        return "$scheme://$host:$port"
    }

    private fun isCredentialHeader(name: String): Boolean =
        name.equals("authorization", ignoreCase = true) ||
            name.equals("cookie", ignoreCase = true) ||
            name.equals("proxy-authorization", ignoreCase = true)

    /**
     * Credentials never leave the origin they were configured for. A malformed
     * source or target URL is treated as a different origin so the filter fails
     * closed instead of forwarding headers to an unknown host.
     */
    internal fun headersForTarget(
        headers: Map<String, String>,
        originalUrl: String?,
        targetUrl: String?,
    ): Map<String, String> {
        val originalOrigin = extractOrigin(originalUrl)
        val targetOrigin = extractOrigin(targetUrl)
        if (originalOrigin != null && targetOrigin != null && originalOrigin == targetOrigin) {
            return headers
        }
        return headers.filterKeys { !isCredentialHeader(it) }
    }

    private fun parseHlsIv(ivString: String): ByteArray? {
        val clean = ivString.trim().removePrefix("0x").removePrefix("0X")
        if (clean.isEmpty() || clean.length > 32) return null
        // String.toInt(radix) accepts a leading sign, so a chunk like "-1" or
        // "+f" would parse. Require hex digits before interpreting anything.
        if (!clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        val padded = clean.padStart(32, '0')
        return try {
            ByteArray(16) { i ->
                padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * `#EXT-X-BYTERANGE:<length>[@<offset>]`; a missing offset chains from the
     * previous range. An explicitly present but unparsable offset is rejected
     * instead of being treated as an omitted offset.
     */
    private fun parseByteRange(value: String): ByteRange? {
        val parts = value.trim().split('@', limit = 2)
        val length = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: return null
        if (length <= 0L) return null
        if (parts.size == 1) return ByteRange(length = length, offset = null)
        val offset = parts[1].trim().toLongOrNull() ?: return null
        if (offset < 0L || length > Long.MAX_VALUE - offset) return null
        return ByteRange(length = length, offset = offset)
    }

    /** Key requests keep credentials only when the key lives on the playlist origin. */
    private fun keyHeadersFor(
        playlistStream: M3u8Helper.M3u8Stream,
        keyUrl: String,
    ): Map<String, String> =
        headersForTarget(playlistStream.headers, playlistStream.streamUrl, keyUrl)

    /**
     * Parses one `#EXT-X-KEY` tag into the key that applies to the segments
     * after it. `METHOD=NONE` clears the key. Identity `AES-128` and
     * `SAMPLE-AES` are accepted; the latter is decrypted per media sample and
     * only for fMP4 (`cbcs`), which the parser verifies once the container is
     * known. Anything that is not an identity key is refused here: DRM key
     * formats cannot be decrypted by this pipeline, and pretending otherwise
     * writes a corrupt file.
     */
    private fun parseKeyLine(
        line: String,
        playlistStream: M3u8Helper.M3u8Stream,
    ): SegmentKeySpec? {
        val attributeList = parseAttributeList(line.substringAfter("#EXT-X-KEY:").trimStart())
        val method = attributeList["METHOD"]?.trim()
        if (method.isNullOrBlank()) throw ErrorLoadingException("EXT-X-KEY without METHOD")
        if (method.equals("NONE", ignoreCase = true)) return null
        val sampleAes = method.equals("SAMPLE-AES", ignoreCase = true)
        if (!sampleAes && !method.equals("AES-128", ignoreCase = true)) {
            throw UnsupportedOperationException(
                "HLS encryption method $method cannot be downloaded; " +
                    "only AES-128 and SAMPLE-AES are supported"
            )
        }

        val keyFormat = attributeList["KEYFORMAT"]?.trim()
        if (!keyFormat.isNullOrBlank() && !keyFormat.equals("identity", ignoreCase = true)) {
            throw UnsupportedOperationException(
                "HLS KEYFORMAT $keyFormat is not supported; only identity keys can be downloaded"
            )
        }

        val uri = attributeList["URI"]?.trim()
        if (uri.isNullOrBlank()) throw ErrorLoadingException("EXT-X-KEY without URI")

        val rawIv = attributeList["IV"]?.trim()
        val iv = if (rawIv.isNullOrBlank()) {
            null
        } else {
            // parseHlsIv only returns a full 128-bit IV; anything else is a
            // tag error, not a value to decrypt with.
            parseHlsIv(rawIv)
                ?: throw ErrorLoadingException("Invalid HLS IV in EXT-X-KEY")
        }

        val keyUrl = resolveUrl(playlistStream.streamUrl, uri)
        return SegmentKeySpec(
            url = keyUrl,
            iv = iv,
            headers = keyHeadersFor(playlistStream, keyUrl),
            sampleAes = sampleAes,
        )
    }

    /** `#EXT-X-MAP` header; null when the tag has no URI and cannot be fetched. */
    private fun parseMapLine(
        line: String,
        playlistUrl: String,
    ): InitializationSegment? {
        val attributeList = parseAttributeList(line.substringAfter("#EXT-X-MAP:").trimStart())
        val uri = attributeList["URI"]?.trim()?.takeIf { it.isNotBlank() }
        val rawRange = attributeList["BYTERANGE"]
        val range = if (rawRange == null) {
            null
        } else {
            parseByteRange(rawRange)
                ?: throw ErrorLoadingException("Invalid EXT-X-MAP BYTERANGE: $rawRange")
        }

        if (uri == null) {
            // A map without a URI cannot be fetched, and keeping it would name
            // an fMP4 file that has no header to write.
            Log.w(TAG, "Ignoring #EXT-X-MAP without a URI in $playlistUrl")
            return null
        }
        return InitializationSegment(
            url = resolveUrl(playlistUrl, uri),
            byteRange = range,
        )
    }

    @Throws
    suspend fun hslLazy(
        playlistStream: M3u8Helper.M3u8Stream,
        selectBest: Boolean = true,
        requireAudio: Boolean,
        depth: Int = 3,
    ): LazyHlsDownloadData =
        hslLazyInternal(playlistStream, selectBest, requireAudio, depth, allowEmptyLiveEdge = false)

    /**
     * The recorder entry point. Unlike [hslLazy], a low-latency live edge that
     * has parts but no completed segment returns an empty waitable snapshot
     * instead of failing; the recorder polls until a segment exists or the
     * playlist ends.
     */
    @InternalAPI
    @Throws
    suspend fun hslLazyForRecording(
        playlistStream: M3u8Helper.M3u8Stream,
        selectBest: Boolean = true,
        requireAudio: Boolean,
        depth: Int = 3,
    ): LazyHlsDownloadData =
        hslLazyInternal(playlistStream, selectBest, requireAudio, depth, allowEmptyLiveEdge = true)

    private suspend fun hslLazyInternal(
        playlistStream: M3u8Helper.M3u8Stream,
        selectBest: Boolean,
        requireAudio: Boolean,
        depth: Int,
        allowEmptyLiveEdge: Boolean,
    ): LazyHlsDownloadData {
        // Allow nesting, but not too much:
        // Master Playlist (different videos)
        // -> Media Playlist (different qualities of the same video)
        // -> Media Segments (ts files of a single video)
        if (depth < 0) {
            throw IllegalArgumentException()
        }

        val playlistResponse =
            app.get(
                playlistStream.streamUrl,
                headers = playlistStream.headers,
                ).text

        val parsed = HlsPlaylistParser.parse(playlistStream.streamUrl, playlistResponse)
        if (parsed != null) {
            // find first with no audio group if audio is required, as otherwise muxing is required
            // as m3u8 files can include separate tracks for dubs/subs
            val variants = if (requireAudio) {
                parsed.variants.filter { it.isPlayableStandalone(parsed) }
            } else {
                parsed.variants.filter { !it.isTrickPlay() }
            }

            if (variants.isEmpty()) {
                throw IllegalStateException(
                    if (requireAudio) "M3u8 contains no video with audio"
                    else "M3u8 contains no video"
                )
            }

            // M3u8 can also include different camera angles (parsed.videos) for the same quality
            // but here the default is used
            val bestVideo = if (selectBest) {
                variants.maxBy { variant ->
                    val w = variant.format.width
                    val h = variant.format.height
                    val bitrate = when {
                        variant.format.averageBitrate > 0 -> variant.format.averageBitrate.toLong()
                        variant.format.bitrate > 0 -> variant.format.bitrate.toLong()
                        else -> 0L
                    }
                    if (w > 0 && h > 0) {
                        (w.toLong() * h.toLong()) * 1000L + bitrate
                    } else {
                        // When resolution is omitted (optional per RFC 8216), score proportionally
                        // from bitrate so high-bitrate streams aren't ranked below low-res 360p streams
                        bitrate * 500L
                    }
                }
            } else {
                variants.minBy { variant ->
                    val w = variant.format.width
                    val h = variant.format.height
                    val bitrate = when {
                        variant.format.averageBitrate > 0 -> variant.format.averageBitrate.toLong()
                        variant.format.bitrate > 0 -> variant.format.bitrate.toLong()
                        else -> 0L
                    }
                    if (w > 0 && h > 0) {
                        (w.toLong() * h.toLong()) * 1000L + bitrate
                    } else {
                        bitrate * 500L
                    }
                }
            }

            val quality = bestVideo.format.height
            return hslLazyInternal(
                playlistStream = M3u8Helper.M3u8Stream(
                    bestVideo.url.toString(),
                    if (quality > 0) quality else null,
                    playlistStream.headers
                ),
                selectBest = selectBest,
                requireAudio = requireAudio,
                depth = depth - 1,
                allowEmptyLiveEdge = allowEmptyLiveEdge,
            )
        }

        // This is already a "Media Segments" file

        // Keys rotate by adding a new #EXT-X-KEY tag; each segment carries the
        // key in effect when it was listed. A single pass collects segments,
        // byte ranges, and key tags in playlist order so rotation cannot be
        // flattened into "the first key applies to everything".
        val relativeUrl = getParentLink(playlistStream.streamUrl)
        val mediaSequence = playlistResponse.lineSequence()
            .firstOrNull { it.trim().startsWith("#EXT-X-MEDIA-SEQUENCE:") }
            ?.substringAfter(':')
            ?.trim()
            ?.toLongOrNull()
            ?: 0L

        val allTsList = mutableListOf<TsLink>()
        val byteRanges = mutableListOf<ByteRange?>()
        val segmentKeys = mutableListOf<SegmentKeySpec?>()
        // Playlist position of each stored segment, used as the default IV. A
        // skipped gap segment still advances the number, so later IVs stay
        // aligned with what the packager encrypted.
        val segmentSequences = mutableListOf<Long>()
        // A range without an offset continues where the previous sub-range of
        // the same resource ended; track it per URL per RFC 8216 4.4.4.2.
        val rangeEndByUrl = mutableMapOf<String, Long>()
        var pendingByteRange: ByteRange? = null
        var pendingDuration: Double? = null
        var pendingGap = false
        var currentKey: SegmentKeySpec? = null
        var currentMap: InitializationSegment? = null
        // The writer emits exactly one header, before the first written
        // segment, so the only map that can be honoured is that segment's. Its
        // key may be declared after the map tag, so the key and the media
        // sequence are captured when the segment is listed.
        var firstMap: InitializationSegment? = null
        var firstMapKey: SegmentKeySpec? = null
        var firstMapMediaSequence: Long = 0L
        var changedInitialization = false
        var sawLowLatencyPart = false
        var sawGap = false
        // Counts media segments, not only the written ones.
        var playlistIndex = 0L
        var hasEndlist = false
        var playlistType: HlsPlaylistType? = null
        var targetDurationSeconds = 0.0

        for (rawLine in playlistResponse.lines()) {
            val line = rawLine.trim()
            when {
                line.isEmpty() -> Unit
                line == "#EXT-X-ENDLIST" -> hasEndlist = true
                line.startsWith("#EXT-X-PLAYLIST-TYPE:") -> {
                    playlistType = when (line.substringAfter(':').trim().uppercase()) {
                        "VOD" -> HlsPlaylistType.VOD
                        "EVENT" -> HlsPlaylistType.EVENT
                        else -> null
                    }
                }
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDurationSeconds = line.substringAfter(':').trim().toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#EXT-X-KEY:") -> currentKey = parseKeyLine(line, playlistStream)
                line.startsWith("#EXT-X-MAP:") ->
                    currentMap = parseMapLine(line, playlistStream.streamUrl)
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val rawRange = line.substringAfter(':')
                    pendingByteRange = parseByteRange(rawRange)
                        ?: throw ErrorLoadingException("Invalid EXT-X-BYTERANGE: $rawRange")
                }
                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line.substringAfter("#EXTINF:")
                        .substringBefore(',')
                        .trim()
                        .toDoubleOrNull()
                }
                line.startsWith("#EXT-X-PART:") ||
                    line.startsWith("#EXT-X-PART-INF:") ||
                    line.startsWith("#EXT-X-PRELOAD-HINT:") -> {
                    // Parts are redundant once the full segment is listed; a
                    // part-only playlist has no stable media to write to a
                    // file, which the empty-playlist check below reports.
                    sawLowLatencyPart = true
                }
                line.startsWith("#EXT-X-GAP") -> pendingGap = true
                line.startsWith("#") -> Unit
                else -> {
                    val time = pendingDuration
                    if (time != null) {
                        val sequence = mediaSequence + playlistIndex
                        // Resolve even for a gap segment: it can occupy a
                        // window of a shared resource, and the next implicit
                        // offset has to continue after that window.
                        val url = resolveUrl(playlistStream.streamUrl, line)
                        val range = pendingByteRange?.let { raw ->
                            val offset = raw.offset ?: (rangeEndByUrl[url] ?: 0L)
                            if (offset < 0L || raw.length > Long.MAX_VALUE - offset) {
                                throw ErrorLoadingException(
                                    "EXT-X-BYTERANGE overflows for $url"
                                )
                            }
                            val resolved = ByteRange(length = raw.length, offset = offset)
                            rangeEndByUrl[url] = offset + raw.length
                            resolved
                        }
                        if (pendingGap) {
                            // The segment is listed but has no media (RFC 8216bis
                            // 4.4.2.7); writing nothing is correct, and the
                            // playlist position still moves the IV base.
                            sawGap = true
                        } else {
                            if (allTsList.isEmpty()) {
                                firstMap = currentMap
                                firstMapKey = currentKey
                                firstMapMediaSequence = sequence
                            } else if (currentMap != firstMap) {
                                // A different map means the segments do not share a
                                // header, and one output file cannot carry two.
                                changedInitialization = true
                            }
                            allTsList.add(TsLink(url = url, time = time))
                            byteRanges.add(range)
                            segmentKeys.add(currentKey)
                            segmentSequences.add(sequence)
                        }
                        playlistIndex += 1
                    }
                    // A URI consumes every pending tag even when it is not a
                    // media segment, so none can leak onto the next one.
                    pendingDuration = null
                    pendingByteRange = null
                    pendingGap = false
                }
            }
        }

        if (allTsList.isEmpty()) {
            if (allowEmptyLiveEdge && sawLowLatencyPart && !hasEndlist) {
                // A live edge can have parts but no completed segment yet. The
                // recorder waits and refreshes; the player path still refuses,
                // because it has nothing to render.
                //
                // The map and key in effect at the edge are carried even with
                // no segment listed: the recorder writes the header before it
                // waits, and an fMP4 file whose init section arrives one poll
                // late starts with a fragment no player can decode.
                val edgeMap = currentMap
                if (edgeMap == null && currentKey?.sampleAes == true) {
                    throw UnsupportedOperationException(
                        "SAMPLE-AES in MPEG-TS segments is not decrypted yet; " +
                            "only fMP4 (cbcs) SAMPLE-AES streams can be downloaded"
                    )
                }
                return LazyHlsDownloadData(
                    encryptionData = byteArrayOf(),
                    encryptionIv = byteArrayOf(),
                    isEncrypted = currentKey != null,
                    allTsLinks = emptyList(),
                    relativeUrl = relativeUrl,
                    headers = playlistStream.headers,
                ).also {
                    it.configure(
                        format = if (edgeMap != null) HlsSegmentFormat.FMP4
                        else HlsSegmentFormat.MPEG_TS,
                        initSegment = edgeMap,
                        byteRanges = emptyList(),
                        firstMediaSequence = mediaSequence,
                        initializationKey = currentKey,
                        // The map precedes the segment that is still being
                        // packaged; its IV defaults to that segment's number,
                        // which is the next position in the playlist.
                        initializationMediaSequence = mediaSequence + playlistIndex,
                        hasEndlist = hasEndlist,
                        playlistType = playlistType,
                        targetDurationSeconds = targetDurationSeconds,
                        mediaPlaylistUrl = playlistStream.streamUrl,
                    )
                }
            }
            if (sawLowLatencyPart) {
                throw UnsupportedOperationException(
                    "Low-latency HLS playlist has no complete segments to download; " +
                        "wait for the stream to finish or use a source with a VOD playlist"
                )
            }
            if (sawGap) {
                throw UnsupportedOperationException(
                    "HLS playlist lists only gap segments; there is no media to download"
                )
            }
            throw IllegalStateException("M3u8 must contains TS files")
        }

        if (changedInitialization) {
            throw UnsupportedOperationException(
                "HLS playlist changes #EXT-X-MAP mid-stream; a single output file " +
                    "cannot carry more than one initialization section"
            )
        }

        // The map that makes the first written segment decodable. RFC 8216
        // §4.3.2.5: a map applies to every segment that follows it, so the one
        // in effect before that segment is the header of the file.
        val initSegment = firstMap
        val detectedFormat =
            if (initSegment != null) HlsSegmentFormat.FMP4 else HlsSegmentFormat.MPEG_TS
        // SAMPLE-AES is defined per container: fMP4 uses cbcs, which is
        // decrypted per sample. MPEG-TS needs NAL/frame-level decryption that
        // is not implemented, so it is refused at parse time rather than
        // written encrypted and reported as a finished download.
        if (detectedFormat == HlsSegmentFormat.MPEG_TS &&
            segmentKeys.any { it?.sampleAes == true }
        ) {
            throw UnsupportedOperationException(
                "SAMPLE-AES in MPEG-TS segments is not decrypted yet; " +
                    "only fMP4 (cbcs) SAMPLE-AES streams can be downloaded"
            )
        }
        val initKey = if (initSegment != null) firstMapKey else null
        val encryptionState = segmentKeys.any { it != null } || initKey != null

        return LazyHlsDownloadData(
            // Key bytes are fetched per segment from the parsed specs; the
            // constructor fields remain for hand-built instances and ABI.
            encryptionData = byteArrayOf(),
            encryptionIv = byteArrayOf(),
            isEncrypted = encryptionState,
            allTsLinks = allTsList,
            relativeUrl = relativeUrl,
            headers = playlistStream.headers,
        ).also {
            it.configure(
                format = detectedFormat,
                initSegment = initSegment,
                byteRanges = byteRanges,
                firstMediaSequence = mediaSequence,
                segmentKeys = segmentKeys,
                initializationKey = initKey,
                initializationMediaSequence = firstMapMediaSequence,
                segmentMediaSequences = segmentSequences,
                hasEndlist = hasEndlist,
                playlistType = playlistType,
                targetDurationSeconds = targetDurationSeconds,
                mediaPlaylistUrl = playlistStream.streamUrl,
            )
        }
    }

    /** How long a recorder waits before refreshing an unfinished playlist. */
    @InternalAPI
    fun feedKind(data: LazyHlsDownloadData): HlsFeedKind = when {
        data.hasEndlist() || data.playlistType() == HlsPlaylistType.VOD -> HlsFeedKind.FINAL
        data.playlistType() == HlsPlaylistType.EVENT -> HlsFeedKind.APPEND_ONLY
        else -> HlsFeedKind.LIVE
    }

    /**
     * The refresh interval in milliseconds. RFC 8216 6.3.4 requires at least
     * one target duration between reloads; the clamp keeps a lying server from
     * turning the recorder into a hot loop or a stall.
     */
    @InternalAPI
    fun pollDelayMillis(data: LazyHlsDownloadData): Long {
        val target = data.targetDurationSeconds().takeIf { it > 0.0 } ?: DEFAULT_POLL_SECONDS
        return (target * 1000.0).toLong().coerceIn(MIN_POLL_MS, MAX_POLL_MS)
    }

    /**
     * A refreshed snapshot must extend the previous one, not rewrite it. Only
     * an EVENT playlist is guaranteed append-only (RFC 8216 4.3.3.4); any
     * overlap mismatch means the file on disk would splice two versions of the
     * stream, so the writer fails instead of appending the wrong bytes.
     */
    @InternalAPI
    fun verifyAppendOnly(
        previous: LazyHlsDownloadData,
        refreshed: LazyHlsDownloadData,
    ) {
        if (refreshed.segmentFormat() != previous.segmentFormat()) {
            throw IllegalStateException(
                "HLS playlist changed segment format while recording: " +
                    "${previous.segmentFormat().extension} -> " +
                    "${refreshed.segmentFormat().extension}"
            )
        }
        if (refreshed.initializationSegment() != previous.initializationSegment()) {
            throw IllegalStateException(
                "HLS playlist changed #EXT-X-MAP while recording; a single output " +
                    "file cannot carry more than one initialization section"
            )
        }
        if (refreshed.size < previous.size) {
            throw IllegalStateException(
                "HLS playlist lost ${previous.size - refreshed.size} segments while " +
                    "recording; an event playlist may only append"
            )
        }
        for (i in 0 until previous.size) {
            if (refreshed.segmentIdentity(i) != previous.segmentIdentity(i)) {
                throw IllegalStateException(
                    "HLS playlist rewrote segment $i while recording; " +
                        "an event playlist may only append"
                )
            }
        }
    }

    private const val DEFAULT_POLL_SECONDS = 6.0
    private const val MIN_POLL_MS = 1_000L
    private const val MAX_POLL_MS = 30_000L
}
