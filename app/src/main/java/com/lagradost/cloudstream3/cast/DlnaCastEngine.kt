package com.lagradost.cloudstream3.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-Kotlin UPnP / DLNA MediaRenderer discovery & SOAP AVTransport controller.
 *
 * Works with zero app installed on Smart TVs (Sony Bravia, LG webOS, Samsung Tizen,
 * Hisense, TCL, Xiaomi TV, etc.) over the local Wi-Fi network.
 */
object DlnaCastEngine {
    private const val TAG = "DlnaCastEngine"
    private const val SSDP_ADDRESS = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val AV_TRANSPORT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RENDERING_CONTROL_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"

    data class DlnaDevice(
        val udn: String,
        val friendlyName: String,
        val manufacturer: String,
        val modelName: String,
        val locationUrl: String,
        val host: String,
        val avTransportControlUrl: String,
        val renderingControlUrl: String?,
    )

    data class TransportInfo(
        val state: String, // PLAYING, PAUSED_PLAYBACK, TRANSITIONING, STOPPED, NO_MEDIA_PRESENT
        val status: String,
    )

    data class PositionInfo(
        val positionMs: Long,
        val durationMs: Long,
        val trackUri: String?,
    )

    suspend fun discoverDevices(context: Context, timeoutMs: Int = 2600): List<DlnaDevice> =
        withContext(Dispatchers.IO) {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val multicastLock = try {
                wifiManager?.createMulticastLock("CloudStreamSSDP")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: Exception) {
                null
            }

            val locations = ConcurrentHashMap.newKeySet<String>()
            try {
                val localIp = CastProxyServer.getLocalWifiIpAddress(context)
                val bindAddr = localIp?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
                val socket = if (bindAddr != null) {
                    DatagramSocket(InetSocketAddress(bindAddr, 0))
                } else {
                    DatagramSocket()
                }

                socket.use { sock ->
                    sock.broadcast = true
                    sock.soTimeout = 400
                    val group = InetAddress.getByName(SSDP_ADDRESS)

                    val targets = listOf(
                        "urn:schemas-upnp-org:device:MediaRenderer:1",
                        AV_TRANSPORT_SERVICE,
                    )

                    // Send twice to mitigate UDP packet loss on Wi-Fi
                    repeat(2) {
                        for (st in targets) {
                            val msg = buildString {
                                append("M-SEARCH * HTTP/1.1\r\n")
                                append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
                                append("MAN: \"ssdp:discover\"\r\n")
                                append("MX: 2\r\n")
                                append("ST: $st\r\n")
                                append("\r\n")
                            }.toByteArray(Charsets.UTF_8)
                            try {
                                sock.send(DatagramPacket(msg, msg.size, group, SSDP_PORT))
                            } catch (e: Exception) {
                                Log.w(TAG, "SSDP send error: ${e.message}")
                            }
                        }
                        Thread.sleep(120)
                    }

                    val buf = ByteArray(4096)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val packet = DatagramPacket(buf, buf.size)
                            sock.receive(packet)
                            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val loc = extractHeader(text, "LOCATION")
                            if (!loc.isNullOrBlank()) {
                                locations.add(loc.trim())
                            }
                        } catch (_: SocketTimeoutException) {
                            // Continue until overall deadline
                        } catch (e: Exception) {
                            Log.w(TAG, "SSDP receive error: ${e.message}")
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "SSDP discovery failed: ${e.message}")
            } finally {
                try {
                    if (multicastLock?.isHeld == true) multicastLock.release()
                } catch (_: Exception) {
                }
            }

            if (locations.isEmpty()) return@withContext emptyList()

            coroutineScope {
                locations.map { loc ->
                    async(Dispatchers.IO) {
                        fetchDeviceDescription(loc)
                    }
                }.awaitAll().filterNotNull().distinctBy { it.udn }
            }
        }

    private fun extractHeader(raw: String, headerName: String): String? {
        val prefix = "$headerName:"
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith(prefix, ignoreCase = true)) {
                return trimmed.substring(prefix.length).trim()
            }
        }
        return null
    }

    private fun fetchDeviceDescription(locationUrl: String): DlnaDevice? {
        return try {
            val req = Request.Builder().url(locationUrl).get().build()
            val resp = app.baseClient.newCall(req).execute()
            resp.use { r ->
                if (!r.isSuccessful) return null
                val xml = r.body.string()
                parseDeviceXml(locationUrl, xml)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Skip UPnP description $locationUrl: ${e.message}")
            null
        }
    }

    internal fun parseDeviceXml(locationUrl: String, xml: String): DlnaDevice? {
        val doc = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
            }
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        } catch (e: Exception) {
            Log.d(TAG, "XML parse error for $locationUrl: ${e.message}")
            return null
        }

        fun firstText(tag: String): String {
            val nodes = doc.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val text = nodes.item(i)?.textContent?.trim().orEmpty()
                if (text.isNotEmpty()) return text
            }
            return ""
        }

        val urlBase = firstText("URLBase").ifBlank { null }
        val friendlyName = firstText("friendlyName")
        val manufacturer = firstText("manufacturer")
        val modelName = firstText("modelName")
        val udn = firstText("UDN")

        var avTransportUrl: String? = null
        var renderingControlUrl: String? = null

        val serviceNodes = doc.getElementsByTagName("service")
        for (i in 0 until serviceNodes.length) {
            val children = serviceNodes.item(i)?.childNodes ?: continue
            var serviceType = ""
            var controlUrl = ""
            for (j in 0 until children.length) {
                val child = children.item(j) ?: continue
                when {
                    child.nodeName.equals("serviceType", ignoreCase = true) ->
                        serviceType = child.textContent?.trim().orEmpty()
                    child.nodeName.equals("controlURL", ignoreCase = true) ->
                        controlUrl = child.textContent?.trim().orEmpty()
                }
            }
            if (serviceType.contains("AVTransport", ignoreCase = true) && controlUrl.isNotBlank()) {
                avTransportUrl = controlUrl
            } else if (serviceType.contains("RenderingControl", ignoreCase = true) && controlUrl.isNotBlank()) {
                renderingControlUrl = controlUrl
            }
        }

        val rawAvUrl = avTransportUrl ?: return null
        val base = urlBase?.takeIf { it.isNotBlank() } ?: locationUrl
        val resolvedAvUrl = resolveUrl(base, rawAvUrl)
        val resolvedRcUrl = renderingControlUrl?.let { resolveUrl(base, it) }
        val host = runCatching { URI(locationUrl).host }.getOrNull().orEmpty()

        return DlnaDevice(
            udn = udn.ifBlank { locationUrl },
            friendlyName = friendlyName.ifBlank { modelName.ifBlank { host.ifBlank { "Smart TV" } } },
            manufacturer = manufacturer,
            modelName = modelName,
            locationUrl = locationUrl,
            host = host,
            avTransportControlUrl = resolvedAvUrl,
            renderingControlUrl = resolvedRcUrl,
        )
    }

    private fun resolveUrl(base: String, relative: String): String {
        return try {
            URI(base).resolve(relative).toString()
        } catch (_: Exception) {
            relative
        }
    }

    suspend fun setAvTransportUri(
        device: DlnaDevice,
        mediaUrl: String,
        title: String,
        mimeType: String,
        subtitleUrl: String? = null,
        supportsRange: Boolean = true,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val didl = buildDidlLite(mediaUrl, title, mimeType, subtitleUrl, supportsRange)
        val firstTry = sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "SetAVTransportURI",
            bodyXml = """
                <InstanceID>0</InstanceID>
                <CurrentURI>${escapeXml(mediaUrl)}</CurrentURI>
                <CurrentURIMetaData>${escapeXml(didl)}</CurrentURIMetaData>
            """.trimIndent()
        )
        if (firstTry.isSuccess) return@withContext Result.success(Unit)

        // Fallback: some strict TV renderers reject DIDL subtitle tags or extended metadata
        val fallback = sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "SetAVTransportURI",
            bodyXml = """
                <InstanceID>0</InstanceID>
                <CurrentURI>${escapeXml(mediaUrl)}</CurrentURI>
                <CurrentURIMetaData></CurrentURIMetaData>
            """.trimIndent()
        )
        fallback.map { Unit }
    }

    suspend fun play(device: DlnaDevice): Result<Unit> = withContext(Dispatchers.IO) {
        sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "Play",
            bodyXml = "<InstanceID>0</InstanceID><Speed>1</Speed>"
        ).map { Unit }
    }

    suspend fun pause(device: DlnaDevice): Result<Unit> = withContext(Dispatchers.IO) {
        sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "Pause",
            bodyXml = "<InstanceID>0</InstanceID>"
        ).map { Unit }
    }

    suspend fun stop(device: DlnaDevice): Result<Unit> = withContext(Dispatchers.IO) {
        sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "Stop",
            bodyXml = "<InstanceID>0</InstanceID>"
        ).map { Unit }
    }

    suspend fun seek(device: DlnaDevice, positionMs: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val target = formatDlnaTime(positionMs.coerceAtLeast(0L))
        sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "Seek",
            bodyXml = """
                <InstanceID>0</InstanceID>
                <Unit>REL_TIME</Unit>
                <Target>$target</Target>
            """.trimIndent()
        ).map { Unit }
    }

    suspend fun getTransportInfo(device: DlnaDevice): TransportInfo? = withContext(Dispatchers.IO) {
        val xml = sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "GetTransportInfo",
            bodyXml = "<InstanceID>0</InstanceID>"
        ).getOrNull() ?: return@withContext null

        val state = extractXmlTag(xml, "CurrentTransportState") ?: return@withContext null
        val status = extractXmlTag(xml, "CurrentTransportStatus").orEmpty()
        TransportInfo(state = state, status = status)
    }

    suspend fun getPositionInfo(device: DlnaDevice): PositionInfo? = withContext(Dispatchers.IO) {
        val xml = sendSoapAction(
            controlUrl = device.avTransportControlUrl,
            serviceType = AV_TRANSPORT_SERVICE,
            action = "GetPositionInfo",
            bodyXml = "<InstanceID>0</InstanceID>"
        ).getOrNull() ?: return@withContext null

        val relTime = extractXmlTag(xml, "RelTime")
        val duration = extractXmlTag(xml, "TrackDuration")
        val trackUri = extractXmlTag(xml, "TrackURI")
        PositionInfo(
            positionMs = parseDlnaTimeMs(relTime),
            durationMs = parseDlnaTimeMs(duration),
            trackUri = trackUri
        )
    }

    suspend fun getVolume(device: DlnaDevice): Int? = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl ?: return@withContext null
        val xml = sendSoapAction(
            controlUrl = rcUrl,
            serviceType = RENDERING_CONTROL_SERVICE,
            action = "GetVolume",
            bodyXml = "<InstanceID>0</InstanceID><Channel>Master</Channel>"
        ).getOrNull() ?: return@withContext null
        extractXmlTag(xml, "CurrentVolume")?.toIntOrNull()
    }

    suspend fun setVolume(device: DlnaDevice, volumePercent: Int): Result<Unit> = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl
            ?: return@withContext Result.failure(IllegalStateException("RenderingControl unsupported"))
        val clamped = volumePercent.coerceIn(0, 100)
        sendSoapAction(
            controlUrl = rcUrl,
            serviceType = RENDERING_CONTROL_SERVICE,
            action = "SetVolume",
            bodyXml = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$clamped</DesiredVolume>"
        ).map { Unit }
    }

    private fun sendSoapAction(
        controlUrl: String,
        serviceType: String,
        action: String,
        bodyXml: String,
    ): Result<String> {
        val envelope = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$serviceType">
      $bodyXml
    </u:$action>
  </s:Body>
</s:Envelope>"""

        return try {
            val req = Request.Builder()
                .url(controlUrl)
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .header("SOAPACTION", "\"$serviceType#$action\"")
                .post(envelope.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                .build()

            app.baseClient.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (resp.isSuccessful) {
                    Result.success(text)
                } else {
                    Log.w(TAG, "SOAP $action failed (${resp.code}): $text")
                    Result.failure(IllegalStateException("UPnP $action error ${resp.code}"))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SOAP $action exception: ${e.message}")
            Result.failure(e)
        }
    }

    private fun buildDidlLite(
        mediaUrl: String,
        title: String,
        mimeType: String,
        subtitleUrl: String?,
        supportsRange: Boolean = true,
    ): String {
        val safeTitle = escapeXml(title.ifBlank { "CloudStream Video" })
        val safeUrl = escapeXml(mediaUrl)
        val safeMime = escapeXml(mimeType)
        val opFlag = if (supportsRange) "01" else "00"
        val subTag = if (!subtitleUrl.isNullOrBlank()) {
            val safeSub = escapeXml(subtitleUrl)
            """
            <res protocolInfo="http-get:*:text/srt:*">$safeSub</res>
            <sec:CaptionInfoEx sec:type="srt">$safeSub</sec:CaptionInfoEx>
            """.trimIndent()
        } else {
            ""
        }

        return """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:sec="http://www.sec.co.kr/">
  <item id="0" parentID="-1" restricted="1">
    <dc:title>$safeTitle</dc:title>
    <upnp:class>object.item.videoItem.movie</upnp:class>
    <res protocolInfo="http-get:*:$safeMime:DLNA.ORG_OP=$opFlag;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000">$safeUrl</res>
    $subTag
  </item>
</DIDL-Lite>"""
    }

    internal fun formatDlnaTime(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    internal fun parseDlnaTimeMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val clean = raw.trim().substringBefore('.')
        val parts = clean.split(':')
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].toLongOrNull() ?: return 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L
    }

    private fun extractXmlTag(xml: String, tagName: String): String? {
        val regex = Regex("""<(?:[\w-]+:)?$tagName(?:\s[^>]*)?>([^<]*)</(?:[\w-]+:)?$tagName>""")
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
