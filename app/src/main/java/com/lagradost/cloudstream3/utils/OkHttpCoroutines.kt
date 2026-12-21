package com.lagradost.cloudstream3.utils

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Runs an OkHttp call asynchronously so coroutine cancellation cancels the underlying socket
 * instead of leaving a blocking `execute()` call running on an IO thread.
 */
internal suspend fun OkHttpClient.awaitCall(request: Request): Response =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response) { _, _, _ ->
                        response.close()
                    }
                } else {
                    response.close()
                }
            }
        })
    }

/**
 * Reads up to [maxBytes] from an enqueued response body and returns the sampled byte count.
 * Keeping the whole response/body read inside the callback means cancelling the coroutine
 * cancels the OkHttp call and unblocks a stalled body read instead of leaving a thread stuck.
 */
internal suspend fun OkHttpClient.awaitBodySample(
    request: Request,
    maxBytes: Int = 65_536,
): Int = suspendCancellableCoroutine { continuation ->
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
                continuation.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                response.use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) {
                        if (continuation.isActive) continuation.resume(0)
                        return
                    }
                    resp.body.byteStream().use { stream ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (total < maxBytes && continuation.isActive) {
                            val read = stream.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                            if (read <= 0) break
                            total += read
                        }
                        if (continuation.isActive) {
                            continuation.resume(total)
                        }
                    }
                }
            } catch (e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            } catch (t: Throwable) {
                if (continuation.isActive) {
                    continuation.resumeWithException(t)
                }
            }
        }
    })
}
