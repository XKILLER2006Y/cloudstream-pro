package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.runCleanupSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Entry point used by the settings screen and the periodic worker.
 */
object CloudSyncManager {
    /**
     * Snapshots the current datastore as the journal baseline when sync is enabled.
     *
     * Without this, edits made after enabling sync but before the first network sync look
     * pre-existing and lose timestamp ties against another device's baseline.
     */
    suspend fun primeLocalJournal(context: Context?) {
        val appContext = context?.applicationContext ?: return
        withContext(Dispatchers.IO) {
            runCleanupSafely(onError = { logError(it) }) {
                val localStore = DataStoreCloudSyncLocalStore(appContext)
                val journal = localStore.readJournal()
                if (!journal.initialized) {
                    localStore.saveJournal(
                        CloudSyncMerge.reconcileLocal(
                            currentValues = localStore.readCurrentValues(),
                            journal = journal,
                            now = System.currentTimeMillis(),
                            deviceId = CloudSyncSettings.deviceId(appContext),
                        )
                    )
                }
            }
        }
    }

    suspend fun sync(context: Context?): CloudSyncResult = withContext(Dispatchers.IO) {
        val appContext = context?.applicationContext
            ?: return@withContext CloudSyncResult.Unavailable("No application context")

        if (!CloudSyncSettings.isEnabled(appContext)) {
            return@withContext CloudSyncResult.Disabled
        }

        val config = CloudSyncSettings.webDavConfig(appContext)
            ?: return@withContext CloudSyncResult.Unavailable("WebDAV is not configured")

        val result = try {
            val engine = CloudSyncEngine(
                localStore = DataStoreCloudSyncLocalStore(appContext),
                remoteStore = WebDavCloudSyncStore(appContext, config),
                deviceId = CloudSyncSettings.deviceId(appContext),
            )
            engine.sync()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Throwable) {
            logError(error)
            CloudSyncResult.Unavailable(error.message ?: error::class.java.simpleName)
        }

        CloudSyncSettings.recordResult(appContext, result)
        result
    }
}
