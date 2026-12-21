package com.lagradost.cloudstream3.utils

import android.os.Build
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Detects MIUI via `getprop` without ever blocking the UI thread for long.
 * The result is cached after the first lookup.
 */
object MiUiDetector {
    internal const val MIUI_PROPERTY = "ro.miui.ui.version.name"
    internal const val DEFAULT_TIMEOUT_MS = 300L

    @Volatile
    private var cachedIsMiUi: Boolean? = null

    fun isMiUi(): Boolean = cachedIsMiUi ?: synchronized(this) {
        cachedIsMiUi ?: detect().also { cachedIsMiUi = it }
    }

    internal fun resetCacheForTests() {
        synchronized(this) {
            cachedIsMiUi = null
        }
    }

    internal fun detect(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        startProcess: (String) -> Process = { prop ->
            ProcessBuilder("getprop", prop)
                .redirectErrorStream(true)
                .start()
        },
    ): Boolean = !readProperty(MIUI_PROPERTY, timeoutMs, startProcess).isNullOrEmpty()

    internal fun readProperty(
        propName: String,
        timeoutMs: Long,
        startProcess: (String) -> Process,
    ): String? {
        var process: Process? = null
        var finished = false
        return try {
            val started = startProcess(propName)
            process = started
            started.outputStream.close()
            finished = waitForWithTimeout(started, timeoutMs)
            if (!finished) {
                stopProcess(started)
                null
            } else {
                BufferedReader(InputStreamReader(started.inputStream), 1024).use { reader ->
                    reader.readLine()
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            if (process != null && !finished) {
                stopProcess(process)
                waitForWithTimeout(process, 100)
            }
        }
    }

    private fun waitForWithTimeout(process: Process, timeoutMs: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return try {
                process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        // Process.waitFor(timeout, unit) is API 26; poll exitValue on 24/25.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                // Still running.
            }
            if (System.nanoTime() >= deadline) return false
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    private fun stopProcess(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.destroyForcibly()
        } else {
            process.destroy()
        }
    }
}
