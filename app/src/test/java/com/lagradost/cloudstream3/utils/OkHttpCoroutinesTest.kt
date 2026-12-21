package com.lagradost.cloudstream3.utils

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OkHttpCoroutinesTest {

    @Test
    fun awaitCallCancelsTheUnderlyingCallInsteadOfBlocking() {
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/slow") { exchange ->
            requestStarted.countDown()
            try {
                while (!releaseServer.await(10, TimeUnit.MILLISECONDS)) {
                    // Wait for the test to cancel the call.
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            try {
                val body = "ok".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } catch (_: Exception) {
                // The client cancelled before the response was written.
            }
        }
        server.start()

        val client = OkHttpClient.Builder()
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

        try {
            runBlocking {
                val request = Request.Builder()
                    .url("http://127.0.0.1:${server.address.port}/slow")
                    .build()
                val response = async(Dispatchers.Default) { client.awaitCall(request) }
                assertTrue(
                    "Server did not receive the request",
                    requestStarted.await(5, TimeUnit.SECONDS),
                )

                val startedAt = System.nanoTime()
                response.cancel()
                val failure = try {
                    response.await()
                    null
                } catch (error: CancellationException) {
                    error
                }
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

                assertTrue("expected cancellation, got $failure", failure is CancellationException)
                assertTrue("cancellation took $elapsedMs ms", elapsedMs < 2_000)
            }
        } finally {
            releaseServer.countDown()
            server.stop(0)
            executor.shutdownNow()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun awaitBodySampleCancelsAStalledBodyRead() {
        val responseStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/stalled-body") { exchange ->
            try {
                exchange.sendResponseHeaders(200, 1_024L)
                exchange.responseBody.write('x'.code)
                exchange.responseBody.flush()
                responseStarted.countDown()
                releaseServer.await(10, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                // The client cancelled the stalled body before the server finished.
            }
        }
        server.start()

        val client = OkHttpClient.Builder()
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

        try {
            runBlocking {
                val request = Request.Builder()
                    .url("http://127.0.0.1:${server.address.port}/stalled-body")
                    .build()
                val sample = async(Dispatchers.Default) { client.awaitBodySample(request, 1_024) }
                assertTrue(
                    "Server did not send the first body byte",
                    responseStarted.await(5, TimeUnit.SECONDS),
                )
                Thread.sleep(100)

                val startedAt = System.nanoTime()
                sample.cancel()
                val failure = try {
                    sample.await()
                    null
                } catch (error: CancellationException) {
                    error
                }
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

                assertTrue("expected cancellation, got $failure", failure is CancellationException)
                assertTrue("cancellation took $elapsedMs ms", elapsedMs < 2_000)
            }
        } finally {
            releaseServer.countDown()
            server.stop(0)
            executor.shutdownNow()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
