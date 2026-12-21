package com.lagradost.cloudstream3.network

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Strips IPv6 addresses from any DNS result, returning IPv4-only.
 * Android TV firmware often has a broken IPv6 stack — looks available but
 * connections silently fail or hang, causing ExoPlayer errors 2004/2001
 * while the same stream works fine on mobile over the same Wi-Fi.
 */
class IPv4OnlyDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        val ipv4Only = addresses.filterIsInstance<Inet4Address>()
        return ipv4Only.ifEmpty { addresses }
    }
}

class ResilientDns(
    private val primary: Dns,
    private val fallback: Dns = Dns.SYSTEM
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        return try {
            val addresses = primary.lookup(hostname)
            if (addresses.isNotEmpty()) addresses else fallback.lookup(hostname)
        } catch (_: Exception) {
            fallback.lookup(hostname)
        }
    }
}

/**
 * Cached DNS Record representation.
 * Hot-path lookup returns [addresses] directly with zero allocations.
 */
data class CachedDnsRecord(
    val addresses: List<InetAddress>,
    val expiryTimeMs: Long
)

/**
 * Enterprise-Grade Resilient DNS Resolver with:
 * 1. Multi-tier DoH upstream failover (Cloudflare -> Google -> AdGuard -> Quad9 -> Terminal System)
 * 2. Zero-allocation in-memory L1 cache (<1ms response on cache hits)
 * 3. ISP DNS poisoning & bogon/sinkhole IP rejection (0.0.0.0, 127.0.0.1, RFC 1918 private ranges)
 * 4. IPv4 prioritization for Android TV firmware resilience
 */
class ResilientDnsResolver(
    private val upstreams: List<Dns>,
    private val fallback: Dns = Dns.SYSTEM,
    private val ttlMs: Long = 300_000L // 5 minutes default
) : Dns {

    companion object {
        private const val TAG = "ResilientDns"
        const val MIN_TTL_MS = 60_000L       // 1 minute min
        const val MAX_TTL_MS = 3_600_000L   // 1 hour max
        private const val MAX_CACHE_ENTRIES = 512

        // Known streaming hoster domains that should never accept poisoned ISP bogons
        val STREAMING_HOST_KEYWORDS = listOf(
            "vidplay", "filemoon", "streamwish", "streamtape", "dood", "mixdrop",
            "mp4upload", "superstream", "megacloud", "rabbitstream", "cutt.ly",
            "upcloud", "dokicloud", "embed", "stream", "cloudstream", "hubcloud"
        )

        private val IPV4_LITERAL_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

        /**
         * Shared private/local range check used both for DNS-poisoning
         * rejection and for the local-hostname exemption so the two can never
         * disagree about which networks are private.
         *
         * Covers loopback, RFC 1918 (10/8, 172.16/12, 192.168/16), link-local
         * (169.254/16, fe80::/10), site-local and IPv6 unique local (fc00::/7),
         * including IPv4-mapped IPv6 forms.
         */
        fun isPrivateRangeAddress(address: InetAddress): Boolean {
            if (address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress
            ) return true

            val bytes = address.address
            if (address is Inet4Address && bytes.size == 4) {
                val first = bytes[0].toInt() and 0xFF
                val second = bytes[1].toInt() and 0xFF
                return first == 10 ||
                    first == 127 ||
                    (first == 172 && second in 16..31) ||
                    (first == 192 && second == 168) ||
                    (first == 169 && second == 254)
            }
            if (address is Inet6Address && bytes.size == 16) {
                // IPv6 Unique Local Address (fc00::/7)
                if ((bytes[0].toInt() and 0xFE) == 0xFC) return true
                // IPv4-mapped IPv6 (::ffff:a.b.c.d) -> unwrap to IPv4 checks
                val isV4Mapped = (0 until 10).all { bytes[it] == 0.toByte() } &&
                    bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
                if (isV4Mapped) {
                    val v4 = runCatching {
                        InetAddress.getByAddress(bytes.copyOfRange(12, 16))
                    }.getOrNull()
                    if (v4 != null && isPrivateRangeAddress(v4)) return true
                }
            }
            return false
        }

        /**
         * Checks whether an IP address is an ISP sinkhole, loopback, or unauthorized private range bogon.
         */
        fun isPoisonedAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress ||
                address.isMulticastAddress ||
                isPrivateRangeAddress(address)
            ) return true

            val bytes = address.address
            if (address is Inet4Address && bytes.size == 4) {
                // ISP benchmark / sinkhole space (198.18.0.0/15)
                val first = bytes[0].toInt() and 0xFF
                val second = bytes[1].toInt() and 0xFF
                if (first == 198 && (second == 18 || second == 19)) return true
            }

            val hostAddress = address.hostAddress ?: return false

            // 0.0.0.0 or 127.x.x.x loopback
            if (hostAddress == "0.0.0.0" || hostAddress.startsWith("127.")) return true

            // ISP benchmark / sinkhole space (198.18.0.0/15)
            if (hostAddress.startsWith("198.18.") || hostAddress.startsWith("198.19.")) return true

            // Link-local (169.254.0.0/16)
            if (hostAddress.startsWith("169.254.")) return true

            // RFC 1918 private IP ranges on public domain resolutions
            if (hostAddress.startsWith("10.") || hostAddress.startsWith("192.168.")) return true
            if (hostAddress.startsWith("172.")) {
                val secondOctet = hostAddress.substringAfter('.').substringBefore('.').toIntOrNull()
                if (secondOctet != null && secondOctet in 16..31) return true
            }

            return false
        }

        private fun parseIpLiteral(hostname: String): InetAddress? {
            val candidate = hostname.removePrefix("[").removeSuffix("]")
            val isV4 = IPV4_LITERAL_REGEX.matches(candidate)
            val isV6 = ':' in candidate && candidate.all {
                it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' || it == '%'
            }
            if (!isV4 && !isV6) return null
            return runCatching { InetAddress.getByName(candidate) }.getOrNull()
        }

        internal fun isLocalHostname(hostname: String): Boolean {
            val normalized = hostname.trim().trimEnd('.').lowercase()
            if (normalized.isEmpty()) return false
            if (normalized == "localhost" ||
                normalized.endsWith(".local") ||
                normalized.endsWith(".lan") ||
                normalized.endsWith(".internal")
            ) return true

            val literal = parseIpLiteral(normalized) ?: return false
            return isPrivateRangeAddress(literal)
        }
    }

    private val cache = ConcurrentHashMap<String, CachedDnsRecord>()
    val clampedTtlMs = ttlMs.coerceIn(MIN_TTL_MS, MAX_TTL_MS)

    fun clearCache() {
        cache.clear()
    }

    fun getCacheSize(): Int = cache.size

    fun getCachedRecord(hostname: String): CachedDnsRecord? = cache[hostname.lowercase()]

    fun putCachedRecord(hostname: String, addresses: List<InetAddress>, expiryMs: Long) {
        cache[hostname.lowercase()] = CachedDnsRecord(addresses, expiryMs)
    }

    internal fun filterAndSanitize(hostname: String, addresses: List<InetAddress>): List<InetAddress> {
        val unpoisoned = if (isLocalHostname(hostname)) {
            addresses
        } else {
            addresses.filterNot(::isPoisonedAddress)
        }
        val ipv4Only = unpoisoned.filterIsInstance<Inet4Address>()
        return if (ipv4Only.isNotEmpty()) ipv4Only else unpoisoned
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val lowerHost = hostname.lowercase()

        // 1. Hot-Path L1 Cache (Zero temporary wrapper allocations on hit)
        val cached = cache[lowerHost]
        val now = System.currentTimeMillis()
        if (cached != null && now < cached.expiryTimeMs) {
            return cached.addresses
        }

        // Bounded cache maintenance (evict expired first, then oldest entries if still over capacity)
        if (cache.size > MAX_CACHE_ENTRIES) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (now >= entry.value.expiryTimeMs) {
                    iterator.remove()
                }
            }
            if (cache.size > MAX_CACHE_ENTRIES) {
                val targetSize = (MAX_CACHE_ENTRIES * 3) / 4
                val toRemove = (cache.size - targetSize).coerceAtLeast(1)
                cache.entries
                    .sortedBy { it.value.expiryTimeMs }
                    .take(toRemove)
                    .forEach { cache.remove(it.key, it.value) }
            }
        }

        var lastException: Exception? = null

        // 2. Query Multi-Tier Upstream Providers
        for (upstream in upstreams) {
            try {
                val resolved = upstream.lookup(hostname)
                val sanitized = filterAndSanitize(hostname, resolved)
                if (sanitized.isNotEmpty()) {
                    cache[lowerHost] = CachedDnsRecord(sanitized, now + clampedTtlMs)
                    return sanitized
                }
            } catch (e: InterruptedIOException) {
                if (Thread.currentThread().isInterrupted) throw e
                lastException = e
            } catch (e: Exception) {
                lastException = e
            }
        }

        // 3. Terminal Fallback to System DNS
        try {
            val systemResolved = fallback.lookup(hostname)
            val sanitized = filterAndSanitize(hostname, systemResolved)
            if (sanitized.isNotEmpty()) {
                cache[lowerHost] = CachedDnsRecord(sanitized, now + clampedTtlMs)
                return sanitized
            }
        } catch (e: Exception) {
            lastException = e
        }

        throw lastException ?: UnknownHostException("ResilientDns: Unable to resolve hostname $hostname across all DoH tiers")
    }
}

/**
 * Lazy factory for bootstrap DoH clients and upstream resolvers.
 */
object UpstreamDnsFactory {
    val bootstrapClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .writeTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(3000, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    val cloudflare: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                listOf("1.1.1.1", "1.0.0.1").map { InetAddress.getByName(it) }
            )
            .build()
    }

    val google: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                listOf("8.8.8.8", "8.8.4.4").map { InetAddress.getByName(it) }
            )
            .build()
    }

    val adguard: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns.adguard-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                listOf("94.140.14.140", "94.140.14.141").map { InetAddress.getByName(it) }
            )
            .build()
    }

    val quad9: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns.quad9.net/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                listOf("9.9.9.9", "149.112.112.112").map { InetAddress.getByName(it) }
            )
            .build()
    }

    private val resolverCache = ConcurrentHashMap<String, ResilientDnsResolver>()

    private fun builtInForUrl(url: String): Dns? = when (url) {
        "https://cloudflare-dns.com/dns-query" -> cloudflare
        "https://dns.google/dns-query" -> google
        "https://dns.adguard-dns.com/dns-query" -> adguard
        "https://dns.quad9.net/dns-query" -> quad9
        else -> null
    }

    /**
     * Builds a default multi-tier resilient resolver (Cloudflare -> Google -> AdGuard -> Quad9).
     */
    fun createDefaultResolver(): ResilientDnsResolver {
        return resolverCache.getOrPut("default") {
            ResilientDnsResolver(
                upstreams = listOf(cloudflare, google, adguard, quad9),
                fallback = Dns.SYSTEM
            )
        }
    }

    fun createResolverForPrimary(primary: Dns): ResilientDnsResolver {
        val others = listOf(cloudflare, google, adguard, quad9).filter { it !== primary }
        return ResilientDnsResolver(
            upstreams = listOf(primary) + others,
            fallback = Dns.SYSTEM
        )
    }

    fun createResolverForUrl(url: String, ips: List<String>): ResilientDnsResolver {
        val key = "$url|${ips.joinToString(",")}"
        return resolverCache.getOrPut(key) {
            val primary = builtInForUrl(url) ?: DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url(url.toHttpUrl())
                .bootstrapDnsHosts(ips.map { InetAddress.getByName(it) })
                .build()
            createResolverForPrimary(primary)
        }
    }
}

/**
 * Smart Auto-DNS: tries resilient multi-tier DoH first, falling back across Cloudflare, Google, AdGuard, Quad9, and System.
 */
class AutoFallbackDns(
    private val dohDns: Dns = UpstreamDnsFactory.cloudflare
) : Dns {
    private val resolver by lazy {
        UpstreamDnsFactory.createResolverForPrimary(dohDns)
    }

    override fun lookup(hostname: String): List<InetAddress> {
        return resolver.lookup(hostname)
    }
}

fun OkHttpClient.Builder.addGenericDns(url: String, ips: List<String>): OkHttpClient.Builder {
    return dns(UpstreamDnsFactory.createResolverForUrl(url, ips))
}

fun OkHttpClient.Builder.addSmartAutoDns(): OkHttpClient.Builder {
    return dns(UpstreamDnsFactory.createDefaultResolver())
}

fun OkHttpClient.Builder.addGoogleDns() = (
    addGenericDns(
        "https://dns.google/dns-query",
        listOf(
            "8.8.4.4",
            "8.8.8.8"
        )
    ))

fun OkHttpClient.Builder.addCloudFlareDns() = (
    addGenericDns(
        "https://cloudflare-dns.com/dns-query",
        listOf(
            "1.1.1.1",
            "1.0.0.1"
        )
    ))

fun OkHttpClient.Builder.addAdGuardDns() = (
    addGenericDns(
        "https://dns.adguard-dns.com/dns-query",
        listOf(
            "94.140.14.140",
            "94.140.14.141"
        )
    ))

fun OkHttpClient.Builder.addDNSWatchDns() = (
    addGenericDns(
        "https://resolver2.dns.watch/dns-query",
        listOf(
            "84.200.69.80",
            "84.200.70.40"
        )
    ))

fun OkHttpClient.Builder.addQuad9Dns() = (
    addGenericDns(
        "https://dns.quad9.net/dns-query",
        listOf(
            "9.9.9.9",
            "149.112.112.112"
        )
    ))

fun OkHttpClient.Builder.addDnsSbDns() = (
    addGenericDns(
        "https://doh.dns.sb/dns-query",
        listOf(
            "185.222.222.222",
            "45.11.45.11"
        )
    ))

fun OkHttpClient.Builder.addCanadianShieldDns() = (
    addGenericDns(
        "https://private.canadianshield.cira.ca/dns-query",
        listOf(
            "149.112.121.10",
            "149.112.122.10"
        )
    ))
