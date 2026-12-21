package com.lagradost.cloudstream3.cloudsync

/**
 * Pure merge logic for cloud sync. No Android or network dependencies, so every rule here is
 * covered by JVM tests.
 *
 * Conflict policy is last-writer-wins per key, with a stable device-id tie-breaker. Clock skew
 * between devices can therefore pick the older edit; the journal keeps the local edit alive as a
 * new record on the next sync, so nothing is lost silently, but convergence may take one extra
 * pass.
 */
object CloudSyncMerge {

    /**
     * Turns local differences into timestamped records while keeping tombstones from the previous
     * journal.
     *
     * The first snapshot ever taken gets timestamp 0 and an empty device id. That marks those
     * values as "pre-existing" rather than "edited now", so a second device cannot win every key
     * simply because cloud sync was enabled there later.
     */
    fun reconcileLocal(
        currentValues: Map<String, CloudSyncValue>,
        journal: CloudSyncDocument,
        now: Long,
        deviceId: String,
    ): CloudSyncDocument {
        val isInitialSnapshot = !journal.initialized
        val keys = currentValues.keys + journal.records.keys
        val records = keys.associateWith { key ->
            val currentValue = currentValues[key]
            val previous = journal.records[key]
            if (previous != null && previous.value == currentValue) {
                previous
            } else {
                CloudSyncRecord(
                    value = currentValue,
                    updatedAt = if (isInitialSnapshot) 0L else now,
                    deviceId = if (isInitialSnapshot) "" else deviceId,
                )
            }
        }
        return CloudSyncDocument(initialized = true, records = records)
    }

    /**
     * Per-key newest record wins.
     *
     * When [preferRemoteOnTie] is true, remote records win equal timestamps. This is used on a
     * device's very first sync against an existing remote document: its local data predates cloud
     * sync and must not silently override the established baseline.
     */
    fun merge(
        local: CloudSyncDocument,
        remote: CloudSyncDocument,
        preferRemoteOnTie: Boolean = false,
    ): CloudSyncDocument {
        require(local.schemaVersion == CLOUD_SYNC_SCHEMA_VERSION) {
            "Unsupported local sync schema ${local.schemaVersion}"
        }
        require(remote.schemaVersion == CLOUD_SYNC_SCHEMA_VERSION) {
            "Unsupported remote sync schema ${remote.schemaVersion}"
        }

        val safeLocal = CloudSyncPolicy.sanitizeDocument(local)
        val safeRemote = CloudSyncPolicy.sanitizeDocument(remote)
        val keys = safeLocal.records.keys + safeRemote.records.keys
        return CloudSyncDocument(
            initialized = true,
            records = keys.associateWith { key ->
                newest(safeLocal.records[key], safeRemote.records[key], preferRemoteOnTie)
                    ?: error("A merged key must exist in at least one document")
            },
        )
    }

    /**
     * Keys that can be applied without overwriting a concurrent local edit.
     *
     * [currentValues] is read immediately before applying, [expectedCurrentValues] is the snapshot
     * used to build [desiredValues].
     */
    fun keysToApply(
        currentValues: Map<String, CloudSyncValue>,
        expectedCurrentValues: Map<String, CloudSyncValue>,
        desiredValues: Map<String, CloudSyncValue?>,
    ): Set<String> {
        return (currentValues.keys + desiredValues.keys).filterTo(mutableSetOf()) { key ->
            currentValues[key] == expectedCurrentValues[key] &&
                currentValues[key] != desiredValues[key]
        }
    }

    private fun newest(
        first: CloudSyncRecord?,
        second: CloudSyncRecord?,
        preferSecondOnTie: Boolean,
    ): CloudSyncRecord? {
        if (first == null) return second
        if (second == null) return first
        if (first.updatedAt != second.updatedAt) {
            return if (first.updatedAt > second.updatedAt) first else second
        }
        if (preferSecondOnTie) return second
        // A stable tie-breaker prevents devices from alternating values when clocks match.
        return if (first.deviceId >= second.deviceId) first else second
    }
}
