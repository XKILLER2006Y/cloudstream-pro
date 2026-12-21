package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.CloudSyncDocument
import com.lagradost.cloudstream3.cloudsync.CloudSyncLocalApply
import com.lagradost.cloudstream3.cloudsync.CloudSyncLocalWriteLock
import com.lagradost.cloudstream3.cloudsync.CloudSyncRecord
import com.lagradost.cloudstream3.cloudsync.CloudSyncValue
import com.lagradost.cloudstream3.cloudsync.CloudSyncValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CloudSyncLocalApplyTest {

    private fun value(text: String) = CloudSyncValue(CloudSyncValueType.STRING, text)

    private fun record(text: String?, updatedAt: Long = 100L, deviceId: String = "device-a") =
        CloudSyncRecord(text?.let { value(it) }, updatedAt, deviceId)

    @Test
    fun reReadUnderLockSkipsAConcurrentLocalEdit() {
        val values = mutableMapOf(
            "library/a" to value("old"),
            "library/b" to value("old-b"),
        )
        val expected = values.toMap()
        val document = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "library/a" to record("remote"),
                "library/b" to record("remote-b"),
                "settings/new" to record("new-value"),
            ),
        )

        // Simulates a normal local write that lands after the snapshot but before apply.
        CloudSyncLocalWriteLock.withLock {
            values["library/a"] = value("user-edit")
        }

        val changed = CloudSyncLocalApply.apply(
            document = document,
            expectedCurrentValues = expected,
            readCurrentValues = { values.toMap() },
            commit = { changes ->
                for ((key, newValue) in changes) {
                    if (newValue == null) values.remove(key)
                    else values[key] = CloudSyncValue.fromPreference(newValue)!!
                }
            },
        )

        assertEquals(2, changed)
        assertEquals("user-edit", values.getValue("library/a").value)
        assertEquals("remote-b", values.getValue("library/b").value)
        assertEquals("new-value", values.getValue("settings/new").value)
    }

    @Test
    fun localWriteWaitsForInFlightApplyAndBothChangesSurvive() {
        val values = mutableMapOf("library/a" to value("old"))
        val expected = values.toMap()
        val document = CloudSyncDocument(
            initialized = true,
            records = mapOf("library/a" to record("remote")),
        )
        val commitEntered = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val editDone = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()

        val applyThread = Thread {
            try {
                CloudSyncLocalApply.apply(
                    document = document,
                    expectedCurrentValues = expected,
                    readCurrentValues = { values.toMap() },
                    commit = { changes ->
                        commitEntered.countDown()
                        assertTrue(releaseCommit.await(5, TimeUnit.SECONDS))
                        for ((key, newValue) in changes) {
                            if (newValue == null) values.remove(key)
                            else values[key] = CloudSyncValue.fromPreference(newValue)!!
                        }
                    },
                )
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.also { it.start() }

        assertTrue(commitEntered.await(5, TimeUnit.SECONDS))
        val editThread = Thread {
            try {
                CloudSyncLocalWriteLock.withLock {
                    values["library/b"] = value("user-edit")
                }
                editDone.countDown()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }.also { it.start() }

        // The normal write must block while the synchronous commit holds the shared lock.
        assertEquals(false, editDone.await(150, TimeUnit.MILLISECONDS))
        releaseCommit.countDown()
        applyThread.join(5_000)
        editThread.join(5_000)
        assertEquals(true, editDone.await(1, TimeUnit.SECONDS))

        assertEquals(null, failure.get())
        assertEquals("remote", values.getValue("library/a").value)
        assertEquals("user-edit", values.getValue("library/b").value)
    }

    @Test
    fun typeMismatchFromRemoteIsIgnoredDuringApply() {
        val flag = CloudSyncValue(CloudSyncValueType.BOOLEAN, "true")
        val values = mutableMapOf<String, CloudSyncValue>("settings/flag" to flag)
        val document = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "settings/flag" to CloudSyncRecord(value("false"), 999L, "device-a"),
                "settings/theme" to record("dark"),
            ),
        )

        val changed = CloudSyncLocalApply.apply(
            document = document,
            expectedCurrentValues = values.toMap(),
            readCurrentValues = { values.toMap() },
            commit = { changes ->
                for ((key, newValue) in changes) {
                    if (newValue == null) values.remove(key)
                    else values[key] = CloudSyncValue.fromPreference(newValue)!!
                }
            },
        )

        assertEquals(1, changed)
        assertEquals(flag, values.getValue("settings/flag"))
        assertEquals("dark", values.getValue("settings/theme").value)
    }
}
