package com.lagradost.cloudstream3.plugins

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loopback HTTP/1.1 server for the fixture extension.
 *
 * One request per connection, `Connection: close`, the echoed token as the body.
 * A real socket is the point: the test asserts on both the parsed result and the
 * paths that reached this server, so a request that never left the process can
 * not pass.
 */
class FixtureHttpServer : AutoCloseable {

    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    private val seen = Collections.synchronizedList(mutableListOf<String>())

    val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

    private val worker = Thread(::serve, "fixture-http-server").apply {
        isDaemon = true
        start()
    }

    fun requestPaths(): List<String> = seen.toList()

    private fun serve() {
        while (running.get()) {
            val connection = try {
                socket.accept()
            } catch (_: IOException) {
                return
            }
            connection.use { client ->
                val reader = BufferedReader(
                    InputStreamReader(client.getInputStream(), Charsets.UTF_8)
                )
                val requestLine = reader.readLine() ?: return@use
                // Drain the headers; the fixture never sends a body.
                while (true) {
                    val header = reader.readLine()
                    if (header.isNullOrEmpty()) break
                }

                val path = requestLine.split(' ').getOrNull(1) ?: "/"
                seen.add(path)

                val body = echoFor(path).toByteArray(Charsets.UTF_8)
                val head = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/plain; charset=utf-8\r\n")
                    append("Content-Length: ${body.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.UTF_8)

                client.getOutputStream().apply {
                    write(head)
                    write(body)
                    flush()
                }
            }
        }
    }

    /** `/search?q=<q>`, `/watch/<q>` and `/stream/<q>` all echo `<q>`. */
    private fun echoFor(path: String): String {
        val query = path.substringAfter('?', "").substringAfter("q=", "")
        if (query.isNotBlank()) return query
        return path.trimEnd('/').substringAfterLast('/').ifBlank { "missing" }
    }

    override fun close() {
        running.set(false)
        runCatching { socket.close() }
        worker.join(1_000)
    }
}
