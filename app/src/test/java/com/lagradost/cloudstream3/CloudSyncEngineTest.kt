package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.CloudSyncAuthorizationException
import com.lagradost.cloudstream3.cloudsync.CloudSyncConflictException
import com.lagradost.cloudstream3.cloudsync.CloudSyncDocument
import com.lagradost.cloudstream3.cloudsync.CloudSyncEngine
import com.lagradost.cloudstream3.cloudsync.CloudSyncLocalApply
import com.lagradost.cloudstream3.cloudsync.CloudSyncLocalStore
import com.lagradost.cloudstream3.cloudsync.CloudSyncMerge
import com.lagradost.cloudstream3.cloudsync.CloudSyncRecord
import com.lagradost.cloudstream3.cloudsync.CloudSyncRemoteStore
import com.lagradost.cloudstream3.cloudsync.CloudSyncResult
import com.lagradost.cloudstream3.cloudsync.CloudSyncValue
import com.lagradost.cloudstream3.cloudsync.CloudSyncValueType
import com.lagradost.cloudstream3.cloudsync.RemoteCloudSyncDocument
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        var beforeReadCurrentValues: (suspend () -> Unit)? = null
        var journalReads: Int = 0

        override suspend fun readCurrentValues(): Map<String, CloudSyncValue> {
            beforeReadCurrentValues?.invoke()
            return values.toMap()
        }

        override suspend fun readJournal(): CloudSyncDocument {
            journalReads++
            return journal
        }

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
        var beforeConflictWrite: (() -> Unit)? = null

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
                beforeConflictWrite?.invoke()
                throw CloudSyncConflictException()
            }
            this.document = document
            version = "v$writeCount"
            return version
        }
    }

    private fun engine(
        local: CloudSyncLocalStore,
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

    @Test
    fun maliciousRemoteDocument_cannotInjectExcludedKeysOrWrongTypes() = runBlocking {
        val local = FakeLocalStore(
            values = mutableMapOf(
                "library/a" to value("local"),
                "settings/flag" to CloudSyncValue(CloudSyncValueType.BOOLEAN, "true"),
            ),
            journal = CloudSyncDocument(
                initialized = true,
                records = mapOf(
                    "library/a" to record("local", 1L, "device-b"),
                    "settings/flag" to CloudSyncRecord(
                        CloudSyncValue(CloudSyncValueType.BOOLEAN, "true"),
                        1L,
                        "device-b",
                    ),
                ),
            ),
        )
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf(
                    "library/a" to record("remote", 100L, "device-a"),
                    "auth_tokens/MAL/0" to record("plaintext-token", 100L, "device-a"),
                    "anilist_token" to record("secret", 100L, "device-a"),
                    "data_store_helper/account" to record("1", 100L, "device-a"),
                    "PLUGINS_KEY" to record("[]", 100L, "device-a"),
                    "home_cache/Anime_1_null" to record("cached", 100L, "device-a"),
                    "settings/broken" to CloudSyncRecord(
                        CloudSyncValue(CloudSyncValueType.INT, "not-an-int"),
                        100L,
                        "device-a",
                    ),
                    "settings/flag" to record("false", 1_000L, "device-a"),
                ),
            ),
            version = "etag-1",
        )

        val result = engine(local, remote, now = { 200L }).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(setOf("library/a", "settings/flag"), local.values.keys)
        assertEquals("remote", local.values.getValue("library/a").value)
        assertEquals(CloudSyncValueType.BOOLEAN, local.values.getValue("settings/flag").type)
        assertEquals("true", local.values.getValue("settings/flag").value)

        val pushed = remote.document ?: error("Remote document was not repaired")
        assertEquals(setOf("library/a", "settings/flag"), pushed.records.keys)
        for (injected in listOf(
            "auth_tokens/MAL/0",
            "anilist_token",
            "data_store_helper/account",
            "PLUGINS_KEY",
            "home_cache/Anime_1_null",
            "settings/broken",
        )) {
            assertNull("Injected key $injected reached remote", pushed.records[injected])
        }
    }

    @Test
    fun firstSyncConflictRetry_keepsRemoteTiePreference() = runBlocking {
        val local = FakeLocalStore(
            values = mutableMapOf(
                "library/a" to value("stale"),
                "library/b" to value("local-b"),
            ),
        )
        val firstRemote = CloudSyncDocument(
            initialized = true,
            records = mapOf("library/a" to record("baseline-A", 0L, "")),
        )
        val updatedRemote = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "library/a" to record("baseline-B", 0L, ""),
                "library/b" to record("local-b", 0L, ""),
            ),
        )
        val remote = FakeRemoteStore(
            document = firstRemote,
            version = "etag-1",
            conflictWrites = 1,
        ).apply {
            beforeConflictWrite = { document = updatedRemote }
        }

        val result = engine(local, remote, now = { 500L }).sync()

        assertTrue(result is CloudSyncResult.Success)
        assertEquals(
            "Equal-timestamp remote tie preference must survive a conflict retry",
            "baseline-B",
            local.values.getValue("library/a").value,
        )
        assertEquals(
            "baseline-B",
            remote.document?.records?.getValue("library/a")?.value?.value,
        )
        assertEquals("local-b", local.values.getValue("library/b").value)
    }

    @Test
    fun primeJournal_serializesWithInFlightSync() = runBlocking {
        val local = FakeLocalStore(mutableMapOf("library/a" to value("show")))
        val remote = FakeRemoteStore()
        val syncEntered = CompletableDeferred<Unit>()
        val releaseSync = CompletableDeferred<Unit>()
        var holdFirstRead = true
        local.beforeReadCurrentValues = {
            if (holdFirstRead) {
                holdFirstRead = false
                syncEntered.complete(Unit)
                releaseSync.await()
            }
        }

        val syncJob = launch { engine(local, remote, now = { 500L }).sync() }
        syncEntered.await()
        val primeJob = launch {
            CloudSyncEngine.primeJournal(local, deviceId = "device-b", now = 999L)
        }
        delay(50)
        assertEquals(
            "Prime must wait for the in-flight sync mutex before reading the journal",
            1,
            local.journalReads,
        )

        releaseSync.complete(Unit)
        syncJob.join()
        primeJob.join()

        assertEquals(2, local.journalReads)
        val journal = local.journal
        assertTrue(journal.initialized)
        assertEquals(
            "Priming after sync must not re-timestamp the synced snapshot",
            0L,
            journal.records.getValue("library/a").updatedAt,
        )
        assertEquals("", journal.records.getValue("library/a").deviceId)
    }

    @Test
    fun applyCommitsPreferencesBeforeRecordingMergedJournal() = runBlocking {
        val values = mutableMapOf("library/a" to value("local"))
        var journal = CloudSyncDocument(
            initialized = true,
            records = mapOf("library/a" to record("local", 1L, "device-b")),
        )
        val events = mutableListOf<String>()
        val local = object : CloudSyncLocalStore {
            override suspend fun readCurrentValues(): Map<String, CloudSyncValue> = values.toMap()

            override suspend fun readJournal(): CloudSyncDocument = journal

            override suspend fun saveJournal(document: CloudSyncDocument) {
                journal = document
                events.add("save:${document.records["library/a"]?.value?.value}")
            }

            override suspend fun apply(
                document: CloudSyncDocument,
                expectedCurrentValues: Map<String, CloudSyncValue>,
            ): Int = CloudSyncLocalApply.apply(
                document = document,
                expectedCurrentValues = expectedCurrentValues,
                readCurrentValues = { values.toMap() },
                commit = { changes ->
                    events.add("commit")
                    for ((key, newValue) in changes) {
                        if (newValue == null) values.remove(key)
                        else values[key] = CloudSyncValue.fromPreference(newValue)!!
                    }
                },
            )
        }
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("remote", 100L, "device-a")),
            ),
            version = "etag-1",
        )

        val result = engine(local, remote, now = { 200L }).sync()

        assertTrue(result is CloudSyncResult.Success)
        val commitIndex = events.indexOf("commit")
        val mergedSaveIndex = events.indexOfLast { it == "save:remote" }
        assertTrue("Expected commit before merged journal save: $events", commitIndex in 0 until mergedSaveIndex)
        assertTrue(
            "No journal save before commit may contain the merged remote value: $events",
            events.take(commitIndex).none { it == "save:remote" },
        )
        assertEquals("remote", values.getValue("library/a").value)
        assertEquals("remote", journal.records.getValue("library/a").value?.value)
    }

    @Test
    fun applyCommitFailure_doesNotAdvanceJournalToMerged() = runBlocking {
        val values = mutableMapOf("library/a" to value("local"))
        var journal = CloudSyncDocument(
            initialized = true,
            records = mapOf("library/a" to record("local", 1L, "device-b")),
        )
        val savedJournals = mutableListOf<CloudSyncDocument>()
        val local = object : CloudSyncLocalStore {
            override suspend fun readCurrentValues(): Map<String, CloudSyncValue> = values.toMap()

            override suspend fun readJournal(): CloudSyncDocument = journal

            override suspend fun saveJournal(document: CloudSyncDocument) {
                journal = document
                savedJournals.add(document)
            }

            override suspend fun apply(
                document: CloudSyncDocument,
                expectedCurrentValues: Map<String, CloudSyncValue>,
            ): Int = CloudSyncLocalApply.apply(
                document = document,
                expectedCurrentValues = expectedCurrentValues,
                readCurrentValues = { values.toMap() },
                commit = { throw IOException("disk full") },
            )
        }
        val remote = FakeRemoteStore(
            document = CloudSyncDocument(
                initialized = true,
                records = mapOf("library/a" to record("remote", 100L, "device-a")),
            ),
            version = "etag-1",
        )

        val result = engine(local, remote, now = { 200L }).sync()

        assertTrue(result is CloudSyncResult.Unavailable)
        assertEquals("local", values.getValue("library/a").value)
        assertEquals("local", journal.records.getValue("library/a").value?.value)
        assertTrue(
            "Merged journal must not be written when preference commit fails",
            savedJournals.none { it.records["library/a"]?.value?.value == "remote" },
        )
        assertEquals(0, remote.writeCount)
        assertEquals("remote", remote.document?.records?.getValue("library/a")?.value?.value)
    }

    private fun assertNotNullRemoteRecord(
        remote: FakeRemoteStore,
        key: String,
    ): CloudSyncRecord {
        val document = remote.document ?: error("Remote document was not written")
        return document.records[key] ?: error("Missing remote record $key")
    }
}
