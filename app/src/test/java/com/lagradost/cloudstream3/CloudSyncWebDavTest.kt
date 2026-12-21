package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.CloudSyncAuthorizationException
import com.lagradost.cloudstream3.cloudsync.CloudSyncConflictException
import com.lagradost.cloudstream3.cloudsync.CloudSyncDocument
import com.lagradost.cloudstream3.cloudsync.CloudSyncJson
import com.lagradost.cloudstream3.cloudsync.CloudSyncPolicy
import com.lagradost.cloudstream3.cloudsync.CloudSyncRecord
import com.lagradost.cloudstream3.cloudsync.CloudSyncValue
import com.lagradost.cloudstream3.cloudsync.CloudSyncValueType
import com.lagradost.cloudstream3.cloudsync.WebDavCloudSyncStore
import com.lagradost.cloudstream3.cloudsync.WebDavSyncConfig
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress

class CloudSyncWebDavTest {

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private class TestServer(
        handler: (HttpExchange) -> Unit,
    ) : Closeable {
        val requests = mutableListOf<RecordedRequest>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        init {
            server.createContext("/") { exchange ->
                val recorded = RecordedRequest(
                    method = exchange.requestMethod,
                    path = exchange.requestURI.path,
                    headers = exchange.requestHeaders.entries.associate { (key, value) ->
                        key.lowercase() to value.joinToString(",")
                    },
                    body = exchange.requestBody.readBytes().toString(Charsets.UTF_8),
                )
                synchronized(requests) { requests.add(recorded) }
                try {
                    handler(exchange)
                } catch (error: Throwable) {
                    runCatching {
                        exchange.sendResponseHeaders(500, -1)
                    }
                    throw error
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }

        val baseUrl: String
            get() = "http://127.0.0.1:${server.address.port}"

        override fun close() {
            server.stop(0)
        }
    }

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun HttpExchange.respond(
        code: Int,
        body: String = "",
        contentType: String = "application/json; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
    ) {
        if (contentType.isNotEmpty()) {
            responseHeaders.add("Content-Type", contentType)
        }
        headers.forEach { (key, value) -> responseHeaders.add(key, value) }
        val bytes = body.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) {
            sendResponseHeaders(code, -1)
        } else {
            sendResponseHeaders(code, bytes.size.toLong())
            responseBody.use { it.write(bytes) }
        }
    }

    private fun store(baseUrl: String, path: String = "/dav") =
        WebDavCloudSyncStore(WebDavSyncConfig("$baseUrl$path"), client)

    @Test
    fun read404_returnsNull() = runBlocking {
        TestServer { it.respond(404) }.use { server ->
            assertNull(store(server.baseUrl).read())
            assertEquals("/dav/cloudstream-sync.json", server.requests.single().path)
        }
    }

    @Test
    fun readValidDocument_returnsDocumentAndEtag() = runBlocking {
        val document = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "library/a" to CloudSyncRecord(
                    CloudSyncValue(CloudSyncValueType.STRING, "show"),
                    10L,
                    "device-a",
                )
            ),
        )
        TestServer {
            it.respond(200, CloudSyncJson.encodeToString(document), headers = mapOf("ETag" to "\"abc\""))
        }.use { server ->
            val remote = store(server.baseUrl).read()
            assertEquals(document, remote?.document)
            assertEquals("\"abc\"", remote?.version)
            assertTrue(remote?.exists == true)
        }
    }

    @Test
    fun readRejectsLoginPageInsteadOfOverwritingIt() {
        runBlocking {
            TestServer {
                it.respond(200, "<html>login</html>", contentType = "text/html")
            }.use { server ->
                assertThrows(IOException::class.java) {
                    runBlocking { store(server.baseUrl).read() }
                }
            }
        }
    }

    @Test
    fun readMalformedFile_backsItUpAndReturnsEmptyDocument() = runBlocking {
        val corrupt = "{not json"
        TestServer { exchange ->
            when {
                exchange.requestMethod == "GET" -> exchange.respond(
                    200,
                    corrupt,
                    headers = mapOf("ETag" to "\"broken\""),
                )

                exchange.requestMethod == "PUT" -> exchange.respond(201)
                else -> exchange.respond(405)
            }
        }.use { server ->
            val remote = store(server.baseUrl).read()
            assertTrue(remote?.document?.records?.isEmpty() == true)
            assertEquals("\"broken\"", remote?.version)
            val backupName = remote?.recoveredBackupName
            assertTrue(backupName != null && backupName.startsWith("cloudstream-sync.json.corrupt-"))

            val backupRequest = server.requests.single { it.method == "PUT" }
            assertTrue(backupRequest.path.startsWith("/dav/cloudstream-sync.json.corrupt-"))
            assertEquals("*", backupRequest.headers["if-none-match"])
            assertEquals(corrupt, backupRequest.body)
        }
    }

    @Test
    fun writeNewFile_usesIfNoneMatch() = runBlocking {
        val document = CloudSyncDocument()
        TestServer {
            it.respond(201, headers = mapOf("ETag" to "\"new\""))
        }.use { server ->
            val version = store(server.baseUrl).write(document, expectedVersion = null, exists = false)
            assertEquals("\"new\"", version)
            val request = server.requests.single()
            assertEquals("PUT", request.method)
            assertEquals("*", request.headers["if-none-match"])
            assertNull(request.headers["if-match"])
            assertEquals(CloudSyncJson.encodeToString(document), request.body)
        }
    }

    @Test
    fun writeExistingFile_usesEtag() = runBlocking {
        TestServer { it.respond(204, contentType = "") }.use { server ->
            store(server.baseUrl).write(CloudSyncDocument(), expectedVersion = "\"abc\"", exists = true)
            val request = server.requests.single()
            assertEquals("\"abc\"", request.headers["if-match"])
            assertNull(request.headers["if-none-match"])
        }
    }

    @Test
    fun writeExistingFileWithoutEtag_usesExistencePrecondition() = runBlocking {
        TestServer { it.respond(204, contentType = "") }.use { server ->
            store(server.baseUrl).write(CloudSyncDocument(), expectedVersion = null, exists = true)
            assertEquals("*", server.requests.single().headers["if-match"])
        }
    }

    @Test
    fun writeConflict_isReported() {
        TestServer { it.respond(412) }.use { server ->
            assertThrows(CloudSyncConflictException::class.java) {
                runBlocking {
                    store(server.baseUrl).write(
                        CloudSyncDocument(),
                        expectedVersion = "\"abc\"",
                        exists = true,
                    )
                }
            }
        }
    }

    @Test
    fun readUnauthorized_isReportedAsAuthorizationFailure() {
        TestServer { it.respond(401) }.use { server ->
            assertThrows(CloudSyncAuthorizationException::class.java) {
                runBlocking { store(server.baseUrl).read() }
            }
        }
    }

    @Test
    fun readRedirect_isRefusedInsteadOfFollowing() {
        TestServer {
            it.respond(
                302,
                contentType = "",
                headers = mapOf("Location" to "https://other.example/sync.json"),
            )
        }.use { server ->
            assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).read() }
            }
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun jsonUrl_isUsedVerbatim() = runBlocking {
        TestServer { it.respond(404) }.use { server ->
            assertNull(
                store(server.baseUrl, "/custom/sync.json").read()
            )
            assertEquals("/custom/sync.json", server.requests.single().path)
        }
    }

    @Test
    fun configWithoutTrailingSlash_stillBuildsResourcePath() = runBlocking {
        TestServer { it.respond(404) }.use { server ->
            store(server.baseUrl, "/dav").read()
            assertEquals("/dav/cloudstream-sync.json", server.requests.single().path)
        }
    }

    @Test
    fun readCappedBytes_enforcesLimitExactly() {
        val exact = ByteArray(64) { it.toByte() }
        assertTrue(
            WebDavCloudSyncStore.readCappedBytes(Buffer().write(exact), 64).contentEquals(exact)
        )
        val error = assertThrows(IOException::class.java) {
            WebDavCloudSyncStore.readCappedBytes(Buffer().write(exact), 63)
        }
        assertTrue(error.message?.contains("63") == true)
    }

    @Test
    fun readRejectsOversizedContentLengthWithoutBackup() {
        TestServer { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(200, (CloudSyncPolicy.MAX_DOCUMENT_BYTES + 1).toLong())
            // Closing without writing the advertised body: the client must reject the
            // Content-Length before buffering or backing anything up.
            exchange.close()
        }.use { server ->
            val error = assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).read() }
            }
            assertTrue(error.message?.contains("too large") == true)
            assertTrue(server.requests.none { it.method == "PUT" })
        }
    }

    @Test
    fun readRejectsOversizedStreamedBodyWithoutBackup() {
        TestServer { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(200, 0) // chunked, no Content-Length
            val chunk = ByteArray(64 * 1024) { ' '.code.toByte() }
            try {
                var remaining = CloudSyncPolicy.MAX_DOCUMENT_BYTES + 64 * 1024
                while (remaining > 0) {
                    val count = minOf(chunk.size, remaining)
                    exchange.responseBody.write(chunk, 0, count)
                    remaining -= count
                }
            } catch (_: IOException) {
                // The client stops reading and closes once the cap is exceeded.
            }
        }.use { server ->
            val error = assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).read() }
            }
            assertTrue(error.message?.contains("limit") == true)
            assertTrue(server.requests.none { it.method == "PUT" })
        }
    }

    @Test
    fun readRejectsExcessiveRecordsWithoutBackup() {
        val records = (0..CloudSyncPolicy.MAX_RECORDS).associate { index ->
            "library/$index" to CloudSyncRecord(
                CloudSyncValue(CloudSyncValueType.STRING, "v$index"),
                1L,
                "device-a",
            )
        }
        val json = CloudSyncJson.encodeToString(
            CloudSyncDocument(initialized = true, records = records)
        )
        TestServer {
            it.respond(200, json, headers = mapOf("ETag" to "\"big\""))
        }.use { server ->
            val error = assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).read() }
            }
            assertTrue(error.message?.contains("records") == true)
            assertTrue(server.requests.none { it.method == "PUT" })
        }
    }

    @Test
    fun readRejectsOversizedValueWithoutBackup() {
        val json = CloudSyncJson.encodeToString(
            CloudSyncDocument(
                initialized = true,
                records = mapOf(
                    "library/a" to CloudSyncRecord(
                        CloudSyncValue(
                            CloudSyncValueType.STRING,
                            "x".repeat(CloudSyncPolicy.MAX_VALUE_LENGTH + 1),
                        ),
                        1L,
                        "device-a",
                    )
                ),
            )
        )
        TestServer { it.respond(200, json) }.use { server ->
            val error = assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).read() }
            }
            assertTrue(error.message?.contains("limit") == true)
            assertTrue(server.requests.none { it.method == "PUT" })
        }
    }

    @Test
    fun writeRejectsExcludedKeysAndOversizedDocumentsBeforeUpload() {
        TestServer { it.respond(201) }.use { server ->
            val excluded = CloudSyncDocument(
                initialized = true,
                records = mapOf(
                    "auth_tokens/MAL/0" to CloudSyncRecord(
                        CloudSyncValue(CloudSyncValueType.STRING, "secret"),
                        1L,
                        "device-a",
                    )
                ),
            )
            assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).write(excluded, null, false) }
            }

            val tooMany = CloudSyncDocument(
                initialized = true,
                records = (0..CloudSyncPolicy.MAX_RECORDS).associate { index ->
                    "library/$index" to CloudSyncRecord(
                        CloudSyncValue(CloudSyncValueType.STRING, "v"),
                        1L,
                        "device-a",
                    )
                },
            )
            assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).write(tooMany, null, false) }
            }

            val oversizedValue = CloudSyncDocument(
                initialized = true,
                records = mapOf(
                    "library/a" to CloudSyncRecord(
                        CloudSyncValue(
                            CloudSyncValueType.STRING,
                            "x".repeat(CloudSyncPolicy.MAX_VALUE_LENGTH + 1),
                        ),
                        1L,
                        "device-a",
                    )
                ),
            )
            assertThrows(IOException::class.java) {
                runBlocking { store(server.baseUrl).write(oversizedValue, null, false) }
            }

            assertTrue("Rejected documents must not reach the server", server.requests.isEmpty())
        }
    }
}
