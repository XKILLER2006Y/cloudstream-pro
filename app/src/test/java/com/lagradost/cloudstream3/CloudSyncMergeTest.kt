package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.CLOUD_SYNC_SCHEMA_VERSION
import com.lagradost.cloudstream3.cloudsync.CloudSyncDocument
import com.lagradost.cloudstream3.cloudsync.CloudSyncJson
import com.lagradost.cloudstream3.cloudsync.CloudSyncMerge
import com.lagradost.cloudstream3.cloudsync.CloudSyncRecord
import com.lagradost.cloudstream3.cloudsync.CloudSyncValue
import com.lagradost.cloudstream3.cloudsync.CloudSyncValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class CloudSyncMergeTest {

    private fun value(text: String) = CloudSyncValue(CloudSyncValueType.STRING, text)

    private fun document(vararg records: Pair<String, CloudSyncRecord>) = CloudSyncDocument(
        initialized = true,
        records = records.toMap(),
    )

    @Test
    fun reconcileLocal_firstSnapshot_marksValuesAsPreExisting() {
        val reconciled = CloudSyncMerge.reconcileLocal(
            currentValues = mapOf("a" to value("one")),
            journal = CloudSyncDocument(),
            now = 500L,
            deviceId = "device-a",
        )

        val record = reconciled.records.getValue("a")
        assertEquals(value("one"), record.value)
        assertEquals("Pre-existing values must not look freshly edited", 0L, record.updatedAt)
        assertEquals("", record.deviceId)
        assertTrue(reconciled.initialized)
    }

    @Test
    fun reconcileLocal_onlyChangedValuesGetANewTimestamp() {
        val previous = document("a" to CloudSyncRecord(value("one"), 100L, "device-a"))
        val reconciled = CloudSyncMerge.reconcileLocal(
            currentValues = mapOf("a" to value("one"), "b" to value("two")),
            journal = previous,
            now = 500L,
            deviceId = "device-b",
        )

        assertEquals(previous.records.getValue("a"), reconciled.records.getValue("a"))
        val changed = reconciled.records.getValue("b")
        assertEquals(value("two"), changed.value)
        assertEquals(500L, changed.updatedAt)
        assertEquals("device-b", changed.deviceId)
    }

    @Test
    fun reconcileLocal_removedValueBecomesTombstone() {
        val previous = document("a" to CloudSyncRecord(value("one"), 100L, "device-a"))
        val reconciled = CloudSyncMerge.reconcileLocal(
            currentValues = emptyMap(),
            journal = previous,
            now = 500L,
            deviceId = "device-b",
        )

        val tombstone = reconciled.records.getValue("a")
        assertNull(tombstone.value)
        assertEquals(500L, tombstone.updatedAt)
    }

    @Test
    fun merge_newerRecordWinsRegardlessOfSide() {
        val local = document("a" to CloudSyncRecord(value("local"), 200L, "device-a"))
        val remote = document("a" to CloudSyncRecord(value("remote"), 100L, "device-b"))
        assertEquals(
            "local",
            CloudSyncMerge.merge(local, remote).records.getValue("a").value?.value,
        )

        val newerRemote = document("a" to CloudSyncRecord(value("remote"), 300L, "device-b"))
        assertEquals(
            "remote",
            CloudSyncMerge.merge(local, newerRemote).records.getValue("a").value?.value,
        )
    }

    @Test
    fun merge_unionKeepsKeysFromBothSides() {
        val local = document("local-only" to CloudSyncRecord(value("l"), 1L, "a"))
        val remote = document("remote-only" to CloudSyncRecord(value("r"), 1L, "b"))
        val merged = CloudSyncMerge.merge(local, remote)
        assertEquals(setOf("local-only", "remote-only"), merged.records.keys)
    }

    @Test
    fun merge_equalTimestamps_prefersRemoteOnFirstSync() {
        val local = document("a" to CloudSyncRecord(value("stale"), 0L, ""))
        val remote = document("a" to CloudSyncRecord(value("baseline"), 0L, ""))
        assertEquals(
            "baseline",
            CloudSyncMerge.merge(local, remote, preferRemoteOnTie = true)
                .records.getValue("a").value?.value,
        )
    }

    @Test
    fun merge_equalTimestamps_usesStableDeviceIdTieBreak() {
        val local = document("a" to CloudSyncRecord(value("from-a"), 0L, "device-a"))
        val remote = document("a" to CloudSyncRecord(value("from-b"), 0L, "device-b"))
        assertEquals(
            "Larger device id must win",
            "from-b",
            CloudSyncMerge.merge(local, remote).records.getValue("a").value?.value,
        )
    }

    @Test
    fun merge_rejectsUnknownSchema() {
        val local = CloudSyncDocument(schemaVersion = CLOUD_SYNC_SCHEMA_VERSION + 1)
        assertThrows(IllegalArgumentException::class.java) {
            CloudSyncMerge.merge(local, CloudSyncDocument())
        }
    }

    @Test
    fun keysToApply_skipsKeysEditedAfterTheSnapshot() {
        val expected = mapOf("a" to value("old"), "b" to value("same"))
        val current = mapOf("a" to value("user-edit"), "b" to value("same"))
        val desired = mapOf<String, CloudSyncValue?>(
            "a" to value("remote"),
            "b" to value("remote"),
        )

        assertEquals(setOf("b"), CloudSyncMerge.keysToApply(current, expected, desired))
    }

    @Test
    fun keysToApply_includesDeletionOnlyWhenLocalValueIsUnchanged() {
        val expected = mapOf("a" to value("old"))
        assertEquals(
            setOf("a"),
            CloudSyncMerge.keysToApply(expected, expected, mapOf("a" to null)),
        )
        assertEquals(
            emptySet<String>(),
            CloudSyncMerge.keysToApply(
                currentValues = mapOf("a" to value("edited")),
                expectedCurrentValues = expected,
                desiredValues = mapOf("a" to null),
            ),
        )
    }

    @Test
    fun value_fromPreference_roundTripsEverySupportedType() {
        val cases = listOf<Any>(
            "a JSON string",
            true,
            42,
            9_000_000_000L,
            1.2345678f,
            setOf("b", "a"),
        )

        for (raw in cases) {
            val encoded = CloudSyncValue.fromPreference(raw)
                ?: error("Unsupported test value $raw")
            assertEquals(raw, encoded.decode())
        }
    }

    @Test
    fun value_floatUsesRawBitsForExactRoundTrip() {
        val raw = 0.1f + 0.2f
        val encoded = CloudSyncValue.fromPreference(raw) ?: error("float must be supported")
        assertEquals(CloudSyncValueType.FLOAT, encoded.type)
        assertEquals(raw, encoded.decode())
    }

    @Test
    fun value_stringSetEncodingIsCanonical() {
        val first = CloudSyncValue.fromPreference(setOf("b", "a", "c"))
        val second = CloudSyncValue.fromPreference(linkedSetOf("c", "b", "a"))
        assertEquals(first, second)
        assertEquals(setOf("a", "b", "c"), first?.decode())
    }

    @Test
    fun value_unsupportedPreferenceIsRejected() {
        assertNull(CloudSyncValue.fromPreference(byteArrayOf(1, 2, 3)))
        assertNull(CloudSyncValue.fromPreference(setOf(1, 2, 3)))
    }

    @Test
    fun document_serializesWithSchemaVersionAndRecords() {
        val original = document("a" to CloudSyncRecord(value("one"), 10L, "device"))
        val decoded = CloudSyncJson.decodeFromString<CloudSyncDocument>(
            CloudSyncJson.encodeToString(original)
        )
        assertEquals(original, decoded)
        assertEquals(CLOUD_SYNC_SCHEMA_VERSION, decoded.schemaVersion)
    }
}
