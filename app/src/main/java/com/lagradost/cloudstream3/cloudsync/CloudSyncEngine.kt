package com.lagradost.cloudstream3.cloudsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Orchestrates one sync pass over a [CloudSyncLocalStore] and a [CloudSyncRemoteStore].
 *
 * The engine is deliberately platform-free so the conflict, tombstone and concurrent-edit rules
 * can be tested with in-memory stores.
 */
class CloudSyncEngine(
    private val localStore: CloudSyncLocalStore,
    private val remoteStore: CloudSyncRemoteStore,
    private val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun sync(): CloudSyncResult = syncMutex.withLock {
        try {
            val initialJournal = localStore.readJournal()
            var pending = CloudSyncMerge.reconcileLocal(
                currentValues = localStore.readCurrentValues(),
                journal = initialJournal,
                now = clock(),
                deviceId = deviceId,
            )
            // Persist timestamps before touching the network so retries do not make an older edit
            // look newer every time the server is unavailable.
            localStore.saveJournal(pending)

            var lastConflict: CloudSyncConflictException? = null
            for (attempt in 0 until MAX_CONFLICT_ATTEMPTS) {
                val remote = remoteStore.read()

                // Remote reads can take seconds. Re-snapshot immediately before applying anything
                // so playback or library edits made in the meantime win normally.
                val currentValues = localStore.readCurrentValues()
                val latestLocal = CloudSyncMerge.reconcileLocal(
                    currentValues = currentValues,
                    journal = pending,
                    now = clock(),
                    deviceId = deviceId,
                )
                localStore.saveJournal(latestLocal)

                val merged = remote?.let {
                    CloudSyncMerge.merge(
                        local = latestLocal,
                        remote = it.document,
                        preferRemoteOnTie = !initialJournal.initialized && attempt == 0,
                    )
                } ?: latestLocal

                val changedLocalKeys = localStore.apply(merged, currentValues)
                localStore.saveJournal(merged)

                // Nothing to push and no corrupt remote file to repair: skip the PUT.
                if (remote != null &&
                    remote.recoveredBackupName == null &&
                    remote.document == merged
                ) {
                    return@withLock CloudSyncResult.Success(changedLocalKeys)
                }

                try {
                    remoteStore.write(
                        document = merged,
                        expectedVersion = remote?.version,
                        exists = remote?.exists ?: false,
                    )
                    return@withLock CloudSyncResult.Success(changedLocalKeys)
                } catch (conflict: CloudSyncConflictException) {
                    lastConflict = conflict
                    pending = merged
                }
            }

            return@withLock CloudSyncResult.Unavailable(
                lastConflict?.message ?: "The sync file kept changing on another device"
            )
        } catch (error: CloudSyncAuthorizationException) {
            CloudSyncResult.AuthorizationRequired
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            CloudSyncResult.Unavailable(error.message ?: error::class.java.simpleName)
        }
    }

    companion object {
        private const val MAX_CONFLICT_ATTEMPTS = 3
        private val syncMutex = Mutex()
    }
}
