package com.lagradost.cloudstream3.cloudsync

import com.lagradost.cloudstream3.utils.BackupUtils.isTransferable
import com.lagradost.cloudstream3.utils.DataStore
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.locks.ReentrantLock

/**
 * Pure, platform-free rules shared by the local and remote sides of cloud sync.
 *
 * Both [DataStoreCloudSyncLocalStore] and every remote document read by the engine go through
 * this object, so a malicious or stale sync file cannot bypass the local allowlist or inject
 * values the local store would never have produced.
 */
object CloudSyncPolicy {
    /** Hard cap on the serialized sync document, enforced while reading and before writing. */
    const val MAX_DOCUMENT_BYTES = 8 * 1024 * 1024
    const val MAX_RECORDS = 10_000
    const val MAX_KEY_LENGTH = 512
    const val MAX_VALUE_LENGTH = 256 * 1024
    const val MAX_STRING_SET_ENTRIES = 4096
    const val MAX_DEVICE_ID_LENGTH = 256

    /**
     * Device-local keys:
     * - the active profile must not change on other devices mid-sync
     * - the profile list itself holds lock PINs, so it never leaves the device
     * - sync bookkeeping keys are not user data
     */
    val LOCAL_ONLY_KEYS = setOf(
        "data_store_helper/account",
        "data_store_helper/account_key_index",
        "cloud_sync_device_id",
    )

    fun isSensitiveKey(key: String): Boolean = DataStore.isSensitivePath(key)

    /**
     * Same allowlist used by the local snapshot. Sensitive keys, device-local keys, keys excluded
     * by [isTransferable] (plugins, repositories, account tokens, caches like home_cache) and
     * malformed keys never sync.
     */
    fun isSyncableKey(key: String): Boolean {
        if (key.isEmpty() || key.length > MAX_KEY_LENGTH) return false
        if (key.any { it == '\u0000' || it == '\n' || it == '\r' }) return false
        if (isSensitiveKey(key)) return false
        if (key in LOCAL_ONLY_KEYS) return false
        if (!key.isTransferable()) return false
        return true
    }

    fun isValidValue(value: CloudSyncValue): Boolean {
        if (value.value.length > MAX_VALUE_LENGTH) return false
        return when (value.type) {
            CloudSyncValueType.STRING -> true
            CloudSyncValueType.BOOLEAN -> value.value == "true" || value.value == "false"
            CloudSyncValueType.INT -> value.value.toIntOrNull() != null
            CloudSyncValueType.LONG -> value.value.toLongOrNull() != null
            CloudSyncValueType.FLOAT -> value.value.toIntOrNull() != null
            CloudSyncValueType.STRING_SET -> decodeStringSet(value.value)
                ?.let { it.size <= MAX_STRING_SET_ENTRIES } == true
        }
    }

    private fun decodeStringSet(raw: String): Set<String>? = runCatching {
        CloudSyncJson.decodeFromString(ListSerializer(String.serializer()), raw).toSet()
    }.getOrNull()

    /**
     * Drops records that must never be merged or applied: non-syncable keys, tombstones for
     * excluded keys, malformed value encodings, oversized strings and records whose value type
     * contradicts the current local value for that key. Tombstones for valid syncable keys are
     * preserved.
     */
    fun sanitizeDocument(
        document: CloudSyncDocument,
        localValues: Map<String, CloudSyncValue>? = null,
    ): CloudSyncDocument {
        var changed = false
        val sanitized = LinkedHashMap<String, CloudSyncRecord>(document.records.size)
        for ((key, record) in document.records) {
            if (!isSyncableKey(key)) {
                changed = true
                continue
            }
            if (record.updatedAt < 0L || record.deviceId.length > MAX_DEVICE_ID_LENGTH) {
                changed = true
                continue
            }
            val value = record.value
            if (value != null) {
                if (!isValidValue(value)) {
                    changed = true
                    continue
                }
                val local = localValues?.get(key)
                if (local != null && local.type != value.type) {
                    changed = true
                    continue
                }
            }
            sanitized[key] = record
        }
        return if (changed) document.copy(records = sanitized) else document
    }

    /** Enforces structural and size limits on an untrusted document before merging or storing. */
    fun validateDocumentLimits(document: CloudSyncDocument) {
        require(document.records.size <= MAX_RECORDS) {
            "Sync document has ${document.records.size} records (limit $MAX_RECORDS)"
        }
        for ((key, record) in document.records) {
            require(key.isNotEmpty() && key.length <= MAX_KEY_LENGTH) {
                "Sync key is empty or longer than $MAX_KEY_LENGTH characters"
            }
            require(key.none { it == '\u0000' || it == '\n' || it == '\r' }) {
                "Sync key contains control characters"
            }
            require(record.updatedAt >= 0L) { "Sync record for '$key' has a negative timestamp" }
            require(record.deviceId.length <= MAX_DEVICE_ID_LENGTH) {
                "Sync record for '$key' has an oversized device id"
            }
            record.value?.let { value ->
                require(value.value.length <= MAX_VALUE_LENGTH) {
                    "Sync value for '$key' is ${value.value.length} characters (limit $MAX_VALUE_LENGTH)"
                }
            }
        }
    }

    /**
     * Validates a document before upload. Refuses excluded keys and invalid values so a local
     * store bug can never leak tokens/plugins or push a document other devices will reject.
     */
    fun validateDocumentForWrite(document: CloudSyncDocument) {
        validateDocumentLimits(document)
        for ((key, record) in document.records) {
            require(isSyncableKey(key)) { "Refusing to sync excluded key '$key'" }
            record.value?.let { value ->
                require(isValidValue(value)) { "Invalid sync value for '$key'" }
            }
        }
    }
}

/**
 * Process-wide lock shared by cloud-sync application and normal datastore writes.
 *
 * `DataStore.setKey`/`removeKey`/`removeKeys` and `Editor.apply` wrap their mutations in
 * [withLock] so a local edit cannot interleave between the re-read and the synchronous commit
 * in [CloudSyncLocalApply]. The lock is reentrant because `DataStore` helpers call each other.
 */
object CloudSyncLocalWriteLock {
    private val lock = ReentrantLock()

    fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

/**
 * Read-modify-write primitive for applying a sync document to the local datastore.
 *
 * The current values are re-read under [CloudSyncLocalWriteLock] so an edit committed just before
 * the apply starts is never overwritten; [commit] must persist synchronously (checked commit)
 * before this returns, so the caller can then record the merged journal without the journal
 * getting ahead of disk.
 */
object CloudSyncLocalApply {
    fun apply(
        document: CloudSyncDocument,
        expectedCurrentValues: Map<String, CloudSyncValue>,
        readCurrentValues: () -> Map<String, CloudSyncValue>,
        commit: (Map<String, Any?>) -> Unit,
    ): Int = CloudSyncLocalWriteLock.withLock {
        val currentValues = readCurrentValues()
        val sanitized = CloudSyncPolicy.sanitizeDocument(document, currentValues)
        val desiredValues = sanitized.records.mapValues { (_, record) -> record.value }
        val keysToApply = CloudSyncMerge.keysToApply(
            currentValues = currentValues,
            expectedCurrentValues = expectedCurrentValues,
            desiredValues = desiredValues,
        )
        val changes = LinkedHashMap<String, Any?>()
        for (key in keysToApply) {
            val record = sanitized.records[key] ?: continue
            val value = record.value
            if (value == null) {
                // `null` marks a removal; valid values always decode to non-null.
                changes[key] = null
            } else {
                val decoded = value.decode() ?: continue
                changes[key] = decoded
            }
        }
        if (changes.isNotEmpty()) commit(changes)
        changes.size
    }
}
