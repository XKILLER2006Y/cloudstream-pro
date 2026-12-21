package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.network.buildDefaultClient
import com.lagradost.cloudstream3.utils.awaitCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.Credentials
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class WebDavSyncConfig(
    val url: String,
    val username: String = "",
    val password: String = "",
)

/**
 * Minimal WebDAV store: one JSON document read with GET and replaced with PUT.
 *
 * Correctness details that matter more than the happy path:
 * - redirects are refused, because a followed PUT can turn into a silent GET and drop auth
 * - the app-wide HTTP cache is disabled, so a stale document and ETag are never served
 * - conditional writes use ETag (`If-Match`) or existence (`If-None-Match: *`)
 * - an unreadable document is copied next to the original before being replaced
 * - HTML/XML login or error pages are rejected instead of being "repaired" overwritten
 */
class WebDavCloudSyncStore internal constructor(
    private val config: WebDavSyncConfig,
    private val client: OkHttpClient,
) : CloudSyncRemoteStore {
    constructor(context: Context, config: WebDavSyncConfig) : this(
        config,
        webDavClient(buildDefaultClient(context)),
    )

    private val resourceUrl: String = run {
        val trimmed = WebDavUrlValidator.validateOrThrow(config.url)
        if (trimmed.endsWith(".json", ignoreCase = true)) {
            trimmed
        } else {
            "${trimmed.trimEnd('/')}/$CLOUD_SYNC_FILE_NAME"
        }
    }

    override suspend fun read(): RemoteCloudSyncDocument? = withContext(Dispatchers.IO) {
        client.awaitCall(requestBuilder(resourceUrl).get().build()).use { response ->
            when {
                response.code == 404 -> return@use null
                response.code == 401 || response.code == 403 -> {
                    throw CloudSyncAuthorizationException(
                        "WebDAV authentication failed (${response.code})"
                    )
                }

                response.isRedirect -> throw redirectError(response)
                // Some servers answer GET for a zero-byte file with 204.
                response.code == 204 -> return@use emptyDocument(response)
                response.code != 200 -> throw IOException("WebDAV read failed (${response.code})")
            }

            val body = response.body
            val contentLength = body.contentLength()
            if (contentLength > CloudSyncPolicy.MAX_DOCUMENT_BYTES) {
                throw IOException(
                    "WebDAV sync file is too large ($contentLength bytes, limit " +
                        "${CloudSyncPolicy.MAX_DOCUMENT_BYTES})"
                )
            }
            val contentType = body.contentType()
            if (contentType != null && !isPlausibleFileType(contentType)) {
                throw IOException(
                    "WebDAV server returned ${contentType.type}/${contentType.subtype} " +
                        "instead of the sync file"
                )
            }

            val bytes = readCappedBytes(body.source(), CloudSyncPolicy.MAX_DOCUMENT_BYTES)
            val text = bytes.toString(contentType?.charset() ?: Charsets.UTF_8)
                .removePrefix("\uFEFF")
            // An interrupted upload can leave an empty file behind. There is nothing to lose, so
            // let the next write replace it.
            if (text.isBlank()) return@use emptyDocument(response)

            val document = try {
                CloudSyncJson.decodeFromString<CloudSyncDocument>(text)
            } catch (error: IllegalArgumentException) {
                // The file is truncated or unreadable for every device. Keep a copy, then let the
                // caller replace it; If-Match on the following write still protects a concurrent
                // repair.
                val backupName = backUpUnreadableFile(bytes)
                logError(
                    IOException(
                        "WebDAV sync file is unreadable (HTTP ${response.code}, " +
                            "${bytes.size} bytes); backed up as $backupName",
                        error,
                    )
                )
                return@use RemoteCloudSyncDocument(
                    document = CloudSyncDocument(),
                    version = versionOf(response),
                    exists = true,
                    recoveredBackupName = backupName,
                )
            }

            if (document.schemaVersion != CLOUD_SYNC_SCHEMA_VERSION) {
                throw IOException("Unsupported sync file version ${document.schemaVersion}")
            }
            try {
                CloudSyncPolicy.validateDocumentLimits(document)
            } catch (error: IllegalArgumentException) {
                throw IOException(error.message ?: "Invalid sync file", error)
            }

            RemoteCloudSyncDocument(
                document = document,
                version = versionOf(response),
                exists = true,
            )
        }
    }

    override suspend fun write(
        document: CloudSyncDocument,
        expectedVersion: String?,
        exists: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        try {
            CloudSyncPolicy.validateDocumentForWrite(document)
        } catch (error: IllegalArgumentException) {
            throw IOException(error.message ?: "Refusing to upload an invalid sync document", error)
        }
        val encoded = CloudSyncJson.encodeToString(document).encodeToByteArray()
        if (encoded.size > CloudSyncPolicy.MAX_DOCUMENT_BYTES) {
            throw IOException(
                "Sync document is ${encoded.size} bytes (limit " +
                    "${CloudSyncPolicy.MAX_DOCUMENT_BYTES})"
            )
        }
        val body = encoded.toRequestBody(JSON_MEDIA_TYPE)
        val request = requestBuilder(resourceUrl)
            .put(body)
            .apply {
                when {
                    !exists -> header("If-None-Match", "*")
                    expectedVersion != null -> header("If-Match", expectedVersion)
                    // The file exists but the server gave no ETag; require it to still exist.
                    else -> header("If-Match", "*")
                }
            }
            .build()

        client.awaitCall(request).use { response ->
            when {
                response.code == 409 || response.code == 412 -> throw CloudSyncConflictException()
                response.code == 401 || response.code == 403 -> {
                    throw CloudSyncAuthorizationException(
                        "WebDAV authentication failed (${response.code})"
                    )
                }

                response.isRedirect -> throw redirectError(response)
                !response.isSuccessful -> throw IOException("WebDAV write failed (${response.code})")
                else -> versionOf(response)
            }
        }
    }

    /**
     * Saves unreadable bytes next to the sync file. The name is derived from the content, so
     * retries after a failed replacement reuse one backup instead of uploading another copy.
     */
    private suspend fun backUpUnreadableFile(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .take(8)
            .joinToString("") { "%02x".format(it) }
        val backupUrl = "$resourceUrl.corrupt-$digest"
        val request = requestBuilder(backupUrl)
            .put(bytes.toRequestBody(OCTET_STREAM_MEDIA_TYPE))
            .header("If-None-Match", "*")
            .build()
        client.awaitCall(request).use { response ->
            // 412: a backup of exactly these bytes already exists from an earlier attempt.
            if (!response.isSuccessful && response.code != 412) {
                throw IOException(
                    "WebDAV sync file is unreadable and could not be backed up (${response.code})"
                )
            }
        }
        return backupUrl.substringAfterLast('/')
    }

    private fun emptyDocument(response: Response) = RemoteCloudSyncDocument(
        document = CloudSyncDocument(),
        version = versionOf(response),
        exists = true,
    )

    private fun versionOf(response: Response): String? = response.header("ETag")

    private fun redirectError(response: Response): IOException {
        val target = response.header("Location")
            ?.let { response.request.url.resolve(it)?.host }
            ?: "another location"
        return IOException(
            "WebDAV server redirected to $target (${response.code}); check the sync URL"
        )
    }

    private fun requestBuilder(url: String): Request.Builder {
        WebDavUrlValidator.validateOrThrow(url)
        return Request.Builder()
            .url(WebDavUrlValidator.validateOrThrow(url))
            .header("Accept", "application/json")
            .apply {
                if (config.username.isNotEmpty() || config.password.isNotEmpty()) {
                    header("Authorization", Credentials.basic(config.username, config.password))
                }
            }
    }

    companion object {
        const val CLOUD_SYNC_FILE_NAME = "cloudstream-sync.json"

        /** Applies the WebDAV-specific client settings. Tests supply their own base client. */
        internal fun webDavClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
            .cache(null)
            // Followed redirects turn PUT into GET and drop Authorization across hosts.
            .followRedirects(false)
            .followSslRedirects(false)
            // Aborting a slow upload midway is what leaves a truncated file behind on servers
            // without atomic PUT. Stalled connections still time out.
            .callTimeout(0, TimeUnit.SECONDS)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        private fun isPlausibleFileType(type: MediaType): Boolean {
            val subtype = type.subtype.lowercase()
            return subtype != "html" && subtype != "xhtml+xml" && !subtype.endsWith("xml")
        }

        /**
         * Reads at most [maxBytes] from [source], throwing as soon as the body exceeds the cap.
         * The buffer is one byte larger than the limit, so oversized bodies are detected without
         * ever buffering more than the hard cap.
         */
        internal fun readCappedBytes(source: okio.BufferedSource, maxBytes: Int): ByteArray {
            require(maxBytes > 0) { "maxBytes must be positive" }
            val buffer = ByteArray(maxBytes + 1)
            var total = 0
            while (total <= maxBytes) {
                val read = source.read(buffer, total, buffer.size - total)
                if (read == -1) break
                total += read
            }
            if (total > maxBytes) {
                throw IOException("WebDAV sync file exceeds the $maxBytes byte limit")
            }
            return buffer.copyOf(total)
        }

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}
