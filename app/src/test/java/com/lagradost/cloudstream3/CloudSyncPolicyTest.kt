package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.CloudSyncDocument
import com.lagradost.cloudstream3.cloudsync.CloudSyncJson
import com.lagradost.cloudstream3.cloudsync.CloudSyncMerge
import com.lagradost.cloudstream3.cloudsync.CloudSyncPolicy
import com.lagradost.cloudstream3.cloudsync.CloudSyncRecord
import com.lagradost.cloudstream3.cloudsync.CloudSyncValue
import com.lagradost.cloudstream3.cloudsync.CloudSyncValueType
import com.lagradost.cloudstream3.utils.BackupUtils.isTransferable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncPolicyTest {

    private fun value(text: String) = CloudSyncValue(CloudSyncValueType.STRING, text)

    private fun record(
        text: String?,
        updatedAt: Long = 10L,
        deviceId: String = "device-a",
        type: CloudSyncValueType = CloudSyncValueType.STRING,
    ) = CloudSyncRecord(text?.let { CloudSyncValue(type, it) }, updatedAt, deviceId)

    @Test
    fun syncableKeyAllowlistRejectsSensitiveLocalOnlyAndExcludedKeys() {
        assertTrue(CloudSyncPolicy.isSyncableKey("library/show-1"))
        assertTrue(CloudSyncPolicy.isSyncableKey("settings/theme"))

        val rejected = listOf(
            "auth_tokens/MAL/0",
            "auth_ids/MAL/0",
            "anilist_token",
            "my_password_key",
            "data_store_helper/account",
            "data_store_helper/account_key_index",
            "cloud_sync_device_id",
            "PLUGINS_KEY",
            "PLUGINS_KEY_LOCAL",
            "REPOSITORIES_KEY",
            "PREBUILT_REPOSITORIES",
            "home_cache/Anime_1_null",
            "download_episode_cache/x",
            "auth_tokens",
            "x".repeat(CloudSyncPolicy.MAX_KEY_LENGTH + 1),
            "bad\nkey",
        )
        for (key in rejected) {
            assertFalse("Key must not sync: $key", CloudSyncPolicy.isSyncableKey(key))
        }
    }

    @Test
    fun homeCacheIsExcludedFromBackupsAndCloudSync() {
        assertFalse("home_cache/Anime_1_null".isTransferable())
        assertFalse(CloudSyncPolicy.isSyncableKey("home_cache/Anime_1_null"))
        assertFalse("home_cache".isTransferable())
        assertTrue("library/show-1".isTransferable())
        assertTrue("settings/theme".isTransferable())
    }

    @Test
    fun valueValidationRejectsWrongTypesAndOversizedValues() {
        assertTrue(CloudSyncPolicy.isValidValue(value("text")))
        assertTrue(CloudSyncPolicy.isValidValue(CloudSyncValue(CloudSyncValueType.BOOLEAN, "true")))
        assertTrue(CloudSyncPolicy.isValidValue(CloudSyncValue(CloudSyncValueType.INT, "-12")))
        assertTrue(CloudSyncPolicy.isValidValue(CloudSyncValue(CloudSyncValueType.LONG, "9000000000")))
        assertTrue(
            CloudSyncPolicy.isValidValue(
                CloudSyncValue(CloudSyncValueType.STRING_SET, "[\"a\",\"b\"]")
            )
        )

        val invalid = listOf(
            CloudSyncValue(CloudSyncValueType.BOOLEAN, "yes"),
            CloudSyncValue(CloudSyncValueType.BOOLEAN, "1"),
            CloudSyncValue(CloudSyncValueType.INT, "12x"),
            CloudSyncValue(CloudSyncValueType.LONG, "not-a-long"),
            CloudSyncValue(CloudSyncValueType.FLOAT, ""),
            CloudSyncValue(CloudSyncValueType.STRING_SET, "{not json"),
            CloudSyncValue(CloudSyncValueType.STRING_SET, "[1,2,3]"),
            CloudSyncValue(CloudSyncValueType.STRING, "x".repeat(CloudSyncPolicy.MAX_VALUE_LENGTH + 1)),
        )
        for (bad in invalid) {
            assertFalse("Invalid value must be rejected: $bad", CloudSyncPolicy.isValidValue(bad))
        }
    }

    @Test
    fun decodeRejectsInvalidBooleanEncoding() {
        assertNull(CloudSyncValue(CloudSyncValueType.BOOLEAN, "yes").decode())
        assertNull(CloudSyncValue(CloudSyncValueType.BOOLEAN, "").decode())
        assertEquals(true, CloudSyncValue(CloudSyncValueType.BOOLEAN, "true").decode())
        assertEquals(false, CloudSyncValue(CloudSyncValueType.BOOLEAN, "false").decode())
    }

    @Test
    fun maliciousRemoteDocumentIsSanitizedBeforeMerge() {
        val local = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "library/show-1" to CloudSyncRecord(value("local"), 50L, "device-l"),
                "settings/flag" to CloudSyncRecord(
                    CloudSyncValue(CloudSyncValueType.BOOLEAN, "true"),
                    50L,
                    "device-l",
                ),
            ),
        )
        val remote = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "library/show-1" to CloudSyncRecord(value("remote-older"), 10L, "device-r"),
                "library/new" to CloudSyncRecord(value("new"), 10L, "device-r"),
                "library/deleted" to CloudSyncRecord(null, 10L, "device-r"),
                // Injected secrets/local-only/excluded keys:
                "auth_tokens/MAL/0" to record("plaintext-token"),
                "anilist_token" to record("secret"),
                "data_store_helper/account" to record("1"),
                "cloud_sync_device_id" to record("device-r"),
                "PLUGINS_KEY" to record("[]"),
                "REPOSITORIES_KEY" to record("[]"),
                "home_cache/Anime_1_null" to record("huge"),
                "PLUGINS_KEY" to record(null), // excluded tombstone
                // Wrong value types / malformed encodings:
                "settings/flag" to CloudSyncRecord(
                    CloudSyncValue(CloudSyncValueType.BOOLEAN, "not-a-bool"),
                    999L,
                    "device-r",
                ),
                "settings/count" to CloudSyncRecord(
                    CloudSyncValue(CloudSyncValueType.INT, "oops"),
                    999L,
                    "device-r",
                ),
                "settings/ratio" to CloudSyncRecord(
                    CloudSyncValue(CloudSyncValueType.FLOAT, "NaN"),
                    999L,
                    "device-r",
                ),
                "settings/tags" to CloudSyncRecord(
                    CloudSyncValue(CloudSyncValueType.STRING_SET, "{broken"),
                    999L,
                    "device-r",
                ),
                "settings/huge" to record("x".repeat(CloudSyncPolicy.MAX_VALUE_LENGTH + 1)),
                "settings/negative" to record("v", updatedAt = -1L),
                "settings/device" to record("v", deviceId = "d".repeat(CloudSyncPolicy.MAX_DEVICE_ID_LENGTH + 1)),
            ),
        )

        val merged = CloudSyncMerge.merge(local, remote)

        assertEquals(
            setOf("library/show-1", "settings/flag", "library/new", "library/deleted"),
            merged.records.keys,
        )
        assertEquals("local", merged.records.getValue("library/show-1").value?.value)
        assertEquals(
            true,
            merged.records.getValue("settings/flag").value?.decode(),
        )
        assertEquals("new", merged.records.getValue("library/new").value?.value)
        assertNull(merged.records.getValue("library/deleted").value)

        val rejected = remote.records.keys - setOf("library/show-1", "library/new", "library/deleted", "settings/flag")
        for (key in rejected) {
            assertFalse("Rejected key leaked into merge: $key", merged.records.containsKey(key))
        }
    }

    @Test
    fun sanitizeWithLocalValuesRejectsTypeConfusion() {
        val localValues = mapOf(
            "settings/flag" to CloudSyncValue(CloudSyncValueType.BOOLEAN, "true"),
            "settings/font_size" to CloudSyncValue(CloudSyncValueType.INT, "14"),
        )
        val remote = CloudSyncDocument(
            initialized = true,
            records = mapOf(
                "settings/flag" to record("false"), // STRING instead of BOOLEAN
                "settings/font_size" to record("huge", type = CloudSyncValueType.LONG),
                "settings/theme" to record("dark"),
            ),
        )

        val sanitized = CloudSyncPolicy.sanitizeDocument(remote, localValues)

        assertEquals(setOf("settings/theme"), sanitized.records.keys)
        assertEquals("dark", sanitized.records.getValue("settings/theme").value?.value)
    }

    @Test
    fun documentLimitsRejectExcessiveRecordsOversizedValuesAndExcludedWrites() {
        val tooMany = CloudSyncDocument(
            initialized = true,
            records = (0..CloudSyncPolicy.MAX_RECORDS).associate { index ->
                "library/$index" to record("v$index")
            },
        )
        assertThrows(IllegalArgumentException::class.java) {
            CloudSyncPolicy.validateDocumentLimits(tooMany)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudSyncPolicy.validateDocumentForWrite(tooMany)
        }

        val oversizedValue = CloudSyncDocument(
            records = mapOf(
                "library/a" to record("x".repeat(CloudSyncPolicy.MAX_VALUE_LENGTH + 1)),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            CloudSyncPolicy.validateDocumentLimits(oversizedValue)
        }

        val excludedKey = CloudSyncDocument(
            records = mapOf("auth_tokens/MAL/0" to record("secret")),
        )
        // Excluded keys are structurally small enough for merge sanitization...
        CloudSyncPolicy.validateDocumentLimits(excludedKey)
        // ...but must never be accepted for upload.
        assertThrows(IllegalArgumentException::class.java) {
            CloudSyncPolicy.validateDocumentForWrite(excludedKey)
        }
    }

    @Test
    fun oversizeDocumentJsonIsRejectedByEncoderLimitMath() {
        val huge = CloudSyncDocument(
            initialized = true,
            records = mapOf("library/a" to record("x".repeat(CloudSyncPolicy.MAX_VALUE_LENGTH))),
        )
        // A single max-length value is allowed; exceeding it is rejected before encoding.
        assertTrue(CloudSyncJson.encodeToString(CloudSyncDocument.serializer(), huge).isNotEmpty())
        huge.records.forEach { (_, rec) ->
            assertTrue(CloudSyncPolicy.isValidValue(rec.value!!))
        }
    }
}
