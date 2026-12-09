package com.lagradost.cloudstream3.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
    private const val CONNECTION_MANAGER_SERVICE = "urn:schemas-upnp-org:service:ConnectionManager:1"
    private const val PREFS_NAME = "cloudstream_dlna_cache"
    private const val PREF_CACHED_LOCATIONS = "cached_locations"

    private val soapLock = Any()

    private val localSoapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .retryOnConnectionFailure(false)
            .connectTimeout(2000, TimeUnit.MILLISECONDS)
            .readTimeout(4000, TimeUnit.MILLISECONDS)
            .writeTimeout(3500, TimeUnit.MILLISECONDS)
            .callTimeout(5000, TimeUnit.MILLISECONDS)
            .build()
    }

    private val capabilityClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .retryOnConnectionFailure(false)
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1200, TimeUnit.MILLISECONDS)
            .callTimeout(1500, TimeUnit.MILLISECONDS)
            .build()
    }

    private val probeXmlClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .retryOnConnectionFailure(false)
            .connectTimeout(900, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(2200, TimeUnit.MILLISECONDS)
            .build()
    }

    private val knownDmrPaths: List<Pair<Int, List<String>>> = listOf(
        52323 to listOf("/MediaRenderer.xml", "/dmr.xml"),
        7676 to listOf("/smp_7_", "/smp_15_", "/dmr/SamsungMRDesc.xml"),
        9197 to listOf("/dmr", "/MediaRenderer.xml"),
        49152 to listOf("/description.xml", "/MediaRenderer.xml", "/dmr.xml"),
        49153 to listOf("/description.xml", "/MediaRenderer.xml", "/dmr.xml"),
        55000 to listOf("/dmr.xml", "/MediaRenderer.xml"),
        2870 to listOf("/dmr.xml", "/MediaRenderer.xml"),
        1588 to listOf("/MediaRenderer.xml", "/description.xml"),
    )

    data class DlnaDevice(
        val udn: String,
        val friendlyName: String,
        val manufacturer: String,
        val modelName: String,
        val locationUrl: String,
        val host: String,
        val avTransportControlUrl: String,
        val renderingControlUrl: String?,
        val connectionManagerControlUrl: String? = null,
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

    suspend fun discoverDevices(context: Context, timeoutMs: Int = 2200): List<DlnaDevice> =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val wifiManager = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val multicastLock = try {
                wifiManager?.createMulticastLock("CloudStreamSSDP")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: Exception) {
                null
            }

            val locations: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
            val candidateHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
            val localIp = CastProxyServer.getLocalWifiIpAddress(appCtx)

            // 1. Seed cached locations from prior scans so TVs stay visible even if SSDP drops
            loadCachedLocations(appCtx).forEach { locations.add(it) }

            // 2. Run SSDP M-SEARCH + NsdManager (_googlecast._tcp / _dial._tcp) + ARP scan in parallel
            try {
                coroutineScope {
                    val ssdpJob = async(Dispatchers.IO) {
                        runSsdpSearch(localIp, locations, minOf(timeoutMs, 1600))
                    }
                    val nsdJob = async(Dispatchers.IO) {
                        discoverHostsViaNsd(appCtx, candidateHosts, minOf(timeoutMs, 1400))
                    }
                    val arpJob = async(Dispatchers.IO) {
                        readArpNeighborIps(localIp).forEach { candidateHosts.add(it) }
                    }
                    ssdpJob.await()
                    nsdJob.await()
                    arpJob.await()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Discovery phase error: ${e.message}")
            } finally {
                try {
                    if (multicastLock?.isHeld == true) multicastLock.release()
                } catch (_: Exception) {
                }
            }

            // 3. Probe HTTP DMR endpoints on discovered Cast/ARP hosts (handles silent SSDP TVs)
            val discoveredFromLocations = fetchAllLocations(locations)
            val knownHosts = discoveredFromLocations.map { it.host }.toSet()
            val extraHosts = candidateHosts.filter { it.isNotBlank() && it != localIp && it !in knownHosts }

            val extraDevices = if (extraHosts.isNotEmpty()) {
                probeHostsForDlna(extraHosts)
            } else {
                emptyList()
            }

            var merged = (discoveredFromLocations + extraDevices).distinctBy { it.udn }

            // 4. Last-resort fast parallel /24 subnet TCP port scan if nothing responded yet
            if (merged.isEmpty() && !localIp.isNullOrBlank()) {
                merged = scanSubnetForDlna(localIp, knownHosts + candidateHosts)
            }

            if (merged.isNotEmpty()) {
                saveCachedLocations(appCtx, merged.map { it.locationUrl })
            }
            merged
        }

    private fun runSsdpSearch(
        localIp: String?,
        locations: MutableSet<String>,
        ssdpTimeoutMs: Int,
    ) {
        try {
            val bindAddr = localIp?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
            val socket = if (bindAddr != null) {
                DatagramSocket(InetSocketAddress(bindAddr, 0))
            } else {
                DatagramSocket()
            }

            socket.use { sock ->
                sock.broadcast = true
                sock.soTimeout = 350
                val group = InetAddress.getByName(SSDP_ADDRESS)

                val targets = listOf(
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    AV_TRANSPORT_SERVICE,
                    "upnp:rootdevice",
                )

                repeat(2) {
                    for (st in targets) {
                        val msg = buildString {
                            append("M-SEARCH * HTTP/1.1\r\n")
                            append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
                            append("MAN: \"ssdp:discover\"\r\n")
                            append("MX: 1\r\n")
                            append("ST: $st\r\n")
                            append("\r\n")
                        }.toByteArray(Charsets.UTF_8)
                        try {
                            sock.send(DatagramPacket(msg, msg.size, group, SSDP_PORT))
                        } catch (e: Exception) {
                            Log.w(TAG, "SSDP send error: ${e.message}")
                        }
                    }
                    Thread.sleep(100)
                }

                val buf = ByteArray(4096)
                val deadline = System.currentTimeMillis() + ssdpTimeoutMs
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
        }
    }

    @Suppress("DEPRECATION")
    private fun discoverHostsViaNsd(
        context: Context,
        hosts: MutableSet<String>,
        waitMs: Int,
    ) {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val serviceTypes = listOf("_googlecast._tcp.", "_dial._tcp.")
        val resolveQueue = java.util.concurrent.ConcurrentLinkedQueue<NsdServiceInfo>()
        val isResolving = java.util.concurrent.atomic.AtomicBoolean(false)
        val isClosed = java.util.concurrent.atomic.AtomicBoolean(false)

        fun drainNext() {
            if (isClosed.get()) return
            if (!isResolving.compareAndSet(false, true)) return
            if (isClosed.get()) {
                isResolving.set(false)
                return
            }
            val next = resolveQueue.poll()
            if (next == null) {
                isResolving.set(false)
                return
            }
            try {
                nsd.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                        isResolving.set(false)
                        if (!isClosed.get()) drainNext()
                    }
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        try {
                            val addr = si.host
                            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                addr.hostAddress?.let { hosts.add(it) }
                            }
                        } finally {
                            isResolving.set(false)
                            if (!isClosed.get()) drainNext()
                        }
                    }
                })
            } catch (_: Exception) {
                isResolving.set(false)
                if (!isClosed.get()) drainNext()
            }
        }

        for (type in serviceTypes) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!isClosed.get()) {
                        resolveQueue.offer(serviceInfo)
                        drainNext()
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            try {
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                listeners.add(listener)
            } catch (_: Exception) {
            }
        }

        if (listeners.isNotEmpty()) {
            try {
                Thread.sleep(waitMs.toLong().coerceAtLeast(300L))
            } catch (_: InterruptedException) {
            }
            isClosed.set(true)
            resolveQueue.clear()
            for (l in listeners) {
                try {
                    nsd.stopServiceDiscovery(l)
                } catch (_: Exception) {
                }
            }
        } else {
            isClosed.set(true)
        }
    }

    private fun readArpNeighborIps(localIp: String?): List<String> {
        val subnetPrefix = localIp?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
        val result = mutableListOf<String>()
        try {
            val arpFile = File("/proc/net/arp")
            if (arpFile.canRead()) {
                arpFile.readLines().drop(1).forEach { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    val ip = cols.getOrNull(0).orEmpty()
                    val flags = cols.getOrNull(2).orEmpty()
                    if (ip.isNotBlank() && flags != "0x0" && ip != localIp &&
                        (subnetPrefix == null || ip.startsWith("$subnetPrefix."))
                    ) {
                        result.add(ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    private suspend fun fetchAllLocations(locations: Collection<String>): List<DlnaDevice> {
        if (locations.isEmpty()) return emptyList()
        return coroutineScope {
            locations.distinct().map { loc ->
                async(Dispatchers.IO) {
                    fetchDeviceDescription(loc)
                }
            }.awaitAll().filterNotNull().distinctBy { it.udn }
        }
    }

    suspend fun probeHostsForDlna(hosts: Collection<String>): List<DlnaDevice> = coroutineScope {
        val gate = Semaphore(16)
        val tasks = mutableListOf<kotlinx.coroutines.Deferred<DlnaDevice?>>()
        for (ip in hosts.distinct()) {
            for ((port, paths) in knownDmrPaths) {
                tasks += async(Dispatchers.IO) {
                    gate.withPermit {
                        if (!isTcpPortOpen(ip, port, timeoutMs = 180)) return@withPermit null
                        for (path in paths) {
                            val dev = fetchDeviceDescription("http://$ip:$port$path")
                            if (dev != null) return@withPermit dev
                        }
                        null
                    }
                }
            }
        }
        tasks.awaitAll().filterNotNull().distinctBy { it.udn }
    }

    private suspend fun scanSubnetForDlna(localIp: String, skipHosts: Set<String>): List<DlnaDevice> {
        val prefix = localIp.substringBeforeLast('.')
        if (prefix.count { it == '.' } != 2) return emptyList()
        val responsiveHosts: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
        val probePorts = listOf(52323, 7676, 9197, 49152, 49153, 55000)

        coroutineScope {
            val gate = Semaphore(64)
            val jobs = (1..254).mapNotNull { hostOctet ->
                val ip = "$prefix.$hostOctet"
                if (ip == localIp || ip in skipHosts) return@mapNotNull null
                async(Dispatchers.IO) {
                    gate.withPermit {
                        for (p in probePorts) {
                            if (isTcpPortOpen(ip, p, timeoutMs = 130)) {
                                responsiveHosts.add(ip)
                                break
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }

        if (responsiveHosts.isEmpty()) return emptyList()
        return probeHostsForDlna(responsiveHosts)
    }

    private fun isTcpPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun loadCachedLocations(context: Context): Set<String> {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getStringSet(PREF_CACHED_LOCATIONS, emptySet())?.toSet().orEmpty()
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun saveCachedLocations(context: Context, locations: List<String>) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ordered = LinkedHashSet<String>()
            ordered.addAll(loadCachedLocations(context))
            locations.forEach {
                ordered.remove(it)
                ordered.add(it)
            }
            val bounded = ordered.toList().takeLast(8).toSet()
            prefs.edit { putStringSet(PREF_CACHED_LOCATIONS, bounded) }
        } catch (_: Exception) {
        }
    }

    internal fun extractHeader(raw: String, headerName: String): String? {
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
            val resp = probeXmlClient.newCall(req).execute()
            resp.use { r ->
                if (!r.isSuccessful) return null
                // A malicious or broken LAN device must not be able to exhaust memory.
                val xml = r.peekBody(512 * 1024L).string()
                parseDeviceXml(locationUrl, xml)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Skip UPnP description $locationUrl: ${e.message}")
            null
        }
    }

    internal fun parseDeviceXml(locationUrl: String, xml: String): DlnaDevice? {
        if (xml.length > 512 * 1024) return null
        val doc = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isExpandEntityReferences = false
                // Android's Harmony parser throws UnsupportedOperationException for XInclude;
                // an unwrapped call here rejects every DLNA device description.
                runCatching { isXIncludeAware = false }
                // Device descriptions are untrusted LAN input; refuse DTDs and external entities.
                runCatching {
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                }
                runCatching {
                    setFeature("http://xml.org/sax/features/external-general-entities", false)
                }
                runCatching {
                    setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                }
                runCatching {
                    setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                }
            }
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> InputSource(StringReader("")) }
            }
            builder.parse(InputSource(StringReader(xml)))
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
        var connectionManagerUrl: String? = null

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
            } else if (serviceType.contains("ConnectionManager", ignoreCase = true) && controlUrl.isNotBlank()) {
                connectionManagerUrl = controlUrl
            }
        }

        val rawAvUrl = avTransportUrl ?: return null
        val base = urlBase?.takeIf { it.isNotBlank() }
            ?.let { if (it.endsWith("/")) it else "$it/" }
            ?: locationUrl
        val resolvedAvUrl = resolveUrl(base, rawAvUrl)
        val resolvedRcUrl = renderingControlUrl?.let { resolveUrl(base, it) }
        val resolvedCmUrl = connectionManagerUrl?.let { resolveUrl(base, it) }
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
            connectionManagerControlUrl = resolvedCmUrl,
        )
    }

    internal fun resolveUrl(base: String, relative: String): String {
        return try {
            val baseUri = URI(base)
            val safeBase = if (baseUri.path.isNullOrEmpty() && !base.endsWith("/")) {
                URI("$base/")
            } else {
                baseUri
            }
            safeBase.resolve(relative).toString()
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

    suspend fun getSinkProtocolInfo(device: DlnaDevice): String? = withContext(Dispatchers.IO) {
        val cmUrl = device.connectionManagerControlUrl ?: return@withContext null
        sendSoapAction(
            controlUrl = cmUrl,
            serviceType = CONNECTION_MANAGER_SERVICE,
            action = "GetProtocolInfo",
            bodyXml = "",
            client = capabilityClient,
        ).getOrNull()?.let { extractXmlTag(it, "SinkProtocolInfo") }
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
        client: OkHttpClient = localSoapClient,
    ): Result<String> {
        val envelope = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$serviceType">
      $bodyXml
    </u:$action>
  </s:Body>
</s:Envelope>"""

        return synchronized(soapLock) {
            try {
                val req = Request.Builder()
                    .url(controlUrl)
                    .header("Content-Type", "text/xml; charset=\"utf-8\"")
                    .header("SOAPACTION", "\"$serviceType#$action\"")
                    .header("Connection", "close")
                    .post(envelope.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                    .build()

                client.newCall(req).execute().use { resp ->
                    val text = resp.peekBody(512 * 1024L).string()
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
    }

    private fun buildDidlLite(
        mediaUrl: String,
        title: String,
        mimeType: String,
        subtitleUrl: String?,
        supportsRange: Boolean = true,
    ): String {
        val cleanedTitle = title.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(120)
        val safeTitle = escapeXml(cleanedTitle.ifBlank { "CloudStream Video" })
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
        val trimmed = raw.trim()
        if (trimmed.startsWith("-")) return 0L
        val clean = trimmed.substringBefore('.')
        val parts = clean.split(':')
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].toLongOrNull() ?: return 0L
        return (((h * 3600L) + (m * 60L) + s) * 1000L).coerceAtLeast(0L)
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
