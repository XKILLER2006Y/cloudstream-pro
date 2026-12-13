package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.BackupUtils.isTransferable
import com.lagradost.cloudstream3.utils.DataStore
import com.lagradost.cloudstream3.utils.DataStore.getSharedPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.IOException

private const val CLOUD_SYNC_JOURNAL_PREFERENCES = "cloud_sync_journal"

/**
 * Bridges the app's `rebuild_preference` datastore to the sync engine.
 *
 * Only user data is synced: tokens, passwords, download bookkeeping, plugins and device-local
 * account selection are filtered out.
 */
class DataStoreCloudSyncLocalStore(
    context: Context,
    journalPreferencesName: String = CLOUD_SYNC_JOURNAL_PREFERENCES,
) : CloudSyncLocalStore {
    private val appContext = context.applicationContext
    private val journalPreferences: SharedPreferences =
        appContext.getSharedPreferences(journalPreferencesName, Context.MODE_PRIVATE)

    override suspend fun readCurrentValues(): Map<String, CloudSyncValue> = withContext(Dispatchers.IO) {
        snapshot()
    }

    override suspend fun readJournal(): CloudSyncDocument = withContext(Dispatchers.IO) {
        val raw = journalPreferences.getString(KEY_JOURNAL, null)
            ?: return@withContext CloudSyncDocument()
        try {
            val document = CloudSyncJson.decodeFromString<CloudSyncDocument>(raw)
            if (document.schemaVersion != CLOUD_SYNC_SCHEMA_VERSION) {
                throw IOException("Unsupported local sync journal version ${document.schemaVersion}")
            }
            document
        } catch (error: Throwable) {
            // Keep the unreadable journal for diagnosis, then start over. The engine treats a
            // missing journal as a first snapshot, which prefers the remote document on ties.
            logError(error)
            journalPreferences.edit(commit = true) {
                putString(KEY_CORRUPT_JOURNAL, raw)
                remove(KEY_JOURNAL)
            }
            CloudSyncDocument()
        }
    }

    // The journal is the sync baseline; a silently dropped write would resync from a stale
    // snapshot, so this one keeps the blocking commit and checks its result. KTX `edit` returns
    // Unit and cannot report that failure.
    @Suppress("UseKtx")
    override suspend fun saveJournal(document: CloudSyncDocument) = withContext(Dispatchers.IO) {
        val encoded = CloudSyncJson.encodeToString(document)
        if (!journalPreferences.edit().putString(KEY_JOURNAL, encoded).commit()) {
            throw IOException("Could not persist the cloud sync journal")
        }
    }

    override suspend fun apply(
        document: CloudSyncDocument,
        expectedCurrentValues: Map<String, CloudSyncValue>,
    ): Int = withContext(Dispatchers.IO) {
        val currentValues = snapshot()
        val desiredValues = document.records.mapValues { (_, record) -> record.value }
        val keysToApply = CloudSyncMerge.keysToApply(
            currentValues = currentValues,
            expectedCurrentValues = expectedCurrentValues,
            desiredValues = desiredValues,
        )
        if (keysToApply.isEmpty()) return@withContext 0

        val editor = DataStore.editor(appContext)
        var changed = 0
        for (key in keysToApply) {
            val record = document.records[key] ?: continue
            val value = record.value
            if (value == null) {
                editor.removeKeyRaw(key)
                changed++
            } else {
                val decoded = value.decode() ?: continue
                editor.setKeyRaw(key, decoded)
                changed++
            }
        }
        if (changed > 0) {
            editor.apply()
        }
        changed
    }

    private fun snapshot(): Map<String, CloudSyncValue> {
        return appContext.getSharedPrefs().all.asSequence()
            .filter { (key, _) -> key.isCloudSyncable() }
            .mapNotNull { (key, raw) ->
                CloudSyncValue.fromPreference(raw)?.let { value -> key to value }
            }
            .toMap()
    }

    private fun String.isCloudSyncable(): Boolean {
        return !DataStore.isSensitivePath(this) &&
            isTransferable() &&
            this !in LOCAL_ONLY_KEYS
    }

    companion object {
        private const val KEY_JOURNAL = "journal"
        private const val KEY_CORRUPT_JOURNAL = "journal_corrupt"

        /**
         * Device-local keys:
         * - the active profile must not change on other devices mid-sync
         * - the profile list itself holds lock PINs, so it never leaves the device
         * - sync bookkeeping keys are not user data
         */
        private val LOCAL_ONLY_KEYS = setOf(
            "data_store_helper/account",
            "data_store_helper/account_key_index",
            "cloud_sync_device_id",
        )
    }
}
