package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.CloudSyncAuthorizationException
import com.lagradost.cloudstream3.cloudsync.CloudSyncConflictException
import com.lagradost.cloudstream3.cloudsync.CloudSyncDocument
import com.lagradost.cloudstream3.cloudsync.CloudSyncEngine
import com.lagradost.cloudstream3.cloudsync.CloudSyncLocalStore
import com.lagradost.cloudstream3.cloudsync.CloudSyncMerge
import com.lagradost.cloudstream3.cloudsync.CloudSyncRecord
import com.lagradost.cloudstream3.cloudsync.CloudSyncRemoteStore
import com.lagradost.cloudstream3.cloudsync.CloudSyncResult
import com.lagradost.cloudstream3.cloudsync.CloudSyncValue
import com.lagradost.cloudstream3.cloudsync.CloudSyncValueType
import com.lagradost.cloudstream3.cloudsync.RemoteCloudSyncDocument
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CloudSyncEngineTest {

    private fun value(text: String) = CloudSyncValue(CloudSyncValueType.STRING, text)

    private fun record(text: String?, updatedAt: Long = 0L, deviceId: String = "") =
        CloudSyncRecord(text?.let { value(it) }, updatedAt, deviceId)

    private class FakeLocalStore(
        val values: MutableMap<String, CloudSyncValue> = mutableMapOf(),
        var journal: CloudSyncDocument = CloudSyncDocument(),
    ) : CloudSyncLocalStore {
        var beforeApply: (() -> Unit)? = null

        override suspend fun readCurrentValues(): Map<String, CloudSyncValue> = values.toMap()

        override suspend fun readJournal(): CloudSyncDocument = journal

        override suspend fun saveJournal(document: CloudSyncDocument) {
            journal = document
        }

        override suspend fun apply(
            document: CloudSyncDocument,
            expectedCurrentValues: Map<String, CloudSyncValue>,
        ): Int {
            beforeApply?.invoke()
            val desired = document.records.mapValues { (_, record) -> record.value }
            val keys = CloudSyncMerge.keysToApply(values, expectedCurrentValues, desired)
            var changed = 0
            for (key in keys) {
                val newValue = document.records[key]?.value
                if (newValue == null) values.remove(key) else values[key] = newValue
                changed++
            }
            return changed
        }
    }

    private class FakeRemoteStore(
        var document: CloudSyncDocument? = null,
        var version: String? = null,
        var conflictWrites: Int = 0,
    ) : CloudSyncRemoteStore {
        var writeCount = 0
        var readError: Throwable? = null

        override suspend fun read(): RemoteCloudSyncDocument? {
            readError?.let { throw it }
            return document?.let {
                RemoteCloudSyncDocument(
                    document = it,
                    version = version,
                    exists = true,
                )
            }
        }

        override suspend fun write(
            document: CloudSyncDocument,
            expectedVersion: String?,
            exists: Boolean,
        ): String? {
            writeCount++
            if (conflictWrites > 0) {
                conflictWrites--
                throw CloudSyncConflictException()
            }
            this.document = document
            version = "v$writeCount"
            return version
        }
    }

    private fun engine(
        local: FakeLocalStore,
        remote: FakeRemoteStore,
        deviceId: String = "device-b",
        now: () -> Long = { 500L },
    ) = CloudSyncEngine(local, remote, deviceId, now)

    @Test
    fun firstSync_uploadsLocalSnapshot() = runBlocking {
        val local = FakeLocalStore(mutableMapOf("library/a" to value("show")))
        val remote = FakeRemoteStore()

        val result = engine(local, remote).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(0, (result as CloudSyncResult.Success).changedKeys)
        val uploaded = assertNotNullRemoteRecord(remote, "library/a")
        assertEquals("show", uploaded.value?.value)
        assertEquals(0L, uploaded.updatedAt)
        assertTrue(local.journal.initialized)
    }

    @Test
    fun firstSyncOnSecondDevice_prefersExistingRemoteBaseline() = runBlocking {
        val remoteDocument = CloudSyncDocument(
            initialized = true,
            records = mapOf("library/a" to record("baseline", 0L, "device-a")),
        )
        val remote = FakeRemoteStore(remoteDocument, "etag-1")
        val local = FakeLocalStore(mutableMapOf("library/a" to value("stale")))

        val result = engine(local, remote).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(1, (result as CloudSyncResult.Success).changedKeys)
        assertEquals("baseline", local.values.getValue("library/a").value)
        assertEquals("baseline", remote.document?.records?.getValue("library/a")?.value?.value)
    }

    @Test
    fun localEditAfterJournal_winsAndIsPushed() = runBlocking {
        val local = FakeLocalStore(
            values = mutableMapOf("library/a" to value("new")),
            journal = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("old", 100L, "device-a")),
            ),
        )
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("remote", 200L, "device-a")),
            ),
            version = "etag-1",
        )

        val result = engine(local, remote, now = { 300L }).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(
            "Newer local edit must reach the server",
            "new",
            remote.document?.records?.getValue("library/a")?.value?.value,
        )
    }

    @Test
    fun deletedLocalKey_isPushedAsTombstone() = runBlocking {
        val local = FakeLocalStore(
            values = mutableMapOf(),
            journal = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("old", 100L, "device-a")),
            ),
        )
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("old", 100L, "device-a")),
            ),
            version = "etag-1",
        )

        val result = engine(local, remote, now = { 200L }).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertNull(remote.document?.records?.getValue("library/a")?.value)
        assertTrue(local.values.isEmpty())
    }

    @Test
    fun concurrentLocalEdit_isNotOverwrittenByRemoteValue() = runBlocking {
        val local = FakeLocalStore(mutableMapOf("library/a" to value("old")))
        local.beforeApply = {
            local.values["library/a"] = value("user-edit")
        }
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("remote", 100L, "device-a")),
            ),
            version = "etag-1",
        )

        val result = engine(local, remote).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(0, (result as CloudSyncResult.Success).changedKeys)
        assertEquals("user-edit", local.values.getValue("library/a").value)
    }

    @Test
    fun conflictOnWrite_retriesAndSucceeds() = runBlocking {
        val local = FakeLocalStore(
            values = mutableMapOf("library/a" to value("local-edit")),
            journal = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("old", 100L, "device-b")),
            ),
        )
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("remote", 100L, "device-a")),
            ),
            version = "etag-1",
            conflictWrites = 1,
        )

        val result = engine(local, remote, now = { 200L }).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(2, remote.writeCount)
    }

    @Test
    fun persistentConflict_returnsUnavailableWithoutLosingJournal() = runBlocking {
        val local = FakeLocalStore(
            values = mutableMapOf("library/a" to value("local-edit")),
            journal = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("old", 100L, "device-b")),
            ),
        )
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("remote", 100L, "device-a")),
            ),
            version = "etag-1",
            conflictWrites = 3,
        )

        val result = engine(local, remote, now = { 200L }).sync()

        assertTrue(result is CloudSyncResult.Unavailable)
        assertTrue(local.journal.initialized)
        assertNotNull(local.journal.records["library/a"])
    }

    @Test
    fun authorizationFailure_isReportedSeparately() = runBlocking {
        val local = FakeLocalStore(mutableMapOf("library/a" to value("one")))
        val remote = FakeRemoteStore().apply {
            readError = CloudSyncAuthorizationException("HTTP 401")
        }

        val result = engine(local, remote).sync()

        assertEquals(CloudSyncResult.AuthorizationRequired, result)
    }

    @Test
    fun networkFailure_keepsLocalJournalForRetry() = runBlocking {
        val local = FakeLocalStore(mutableMapOf("library/a" to value("one")))
        val remote = FakeRemoteStore().apply {
            readError = IOException("offline")
        }

        val result = engine(local, remote).sync()

        assertTrue(result is CloudSyncResult.Unavailable)
        assertTrue("Journal must survive a failed network pass", local.journal.initialized)
        assertEquals("one", local.journal.records.getValue("library/a").value?.value)
    }

    private fun assertNotNullRemoteRecord(
        remote: FakeRemoteStore,
        key: String,
    ): CloudSyncRecord {
        val document = remote.document ?: error("Remote document was not written")
        return document.records[key] ?: error("Missing remote record $key")
    }
}
