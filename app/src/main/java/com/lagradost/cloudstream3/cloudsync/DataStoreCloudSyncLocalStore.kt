package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.lagradost.cloudstream3.mvvm.logError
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
 * Only user data is synced: tokens, passwords, download bookkeeping, plugins, device-local
 * account selection and caches like home_cache are filtered out through [CloudSyncPolicy], both
 * for the local snapshot and for anything arriving from a remote document.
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
            CloudSyncPolicy.sanitizeDocument(document)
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
        try {
            CloudSyncPolicy.validateDocumentLimits(document)
        } catch (error: IllegalArgumentException) {
            throw IOException(error.message ?: "Invalid sync journal", error)
        }
        val encoded = CloudSyncJson.encodeToString(document)
        if (encoded.encodeToByteArray().size > CloudSyncPolicy.MAX_DOCUMENT_BYTES) {
            throw IOException("Cloud sync journal exceeds ${CloudSyncPolicy.MAX_DOCUMENT_BYTES} bytes")
        }
        if (!journalPreferences.edit().putString(KEY_JOURNAL, encoded).commit()) {
            throw IOException("Could not persist the cloud sync journal")
        }
    }

    override suspend fun apply(
        document: CloudSyncDocument,
        expectedCurrentValues: Map<String, CloudSyncValue>,
    ): Int = withContext(Dispatchers.IO) {
        CloudSyncLocalApply.apply(
            document = document,
            expectedCurrentValues = expectedCurrentValues,
            readCurrentValues = { snapshot() },
            commit = { changes -> commitChanges(changes) },
        )
    }

    /**
     * Writes synced preferences synchronously and checks the result. The caller records the
     * merged journal only after this returns, so a crash cannot leave the journal ahead of disk.
     */
    @Suppress("UseKtx")
    private fun commitChanges(changes: Map<String, Any?>) {
        val editor = appContext.getSharedPrefs().edit()
        var writes = 0
        for ((key, value) in changes) {
            if (!CloudSyncPolicy.isSyncableKey(key)) continue
            if (value == null) {
                editor.remove(key)
            } else {
                putRawPreference(editor, key, value)
            }
            writes++
        }
        if (writes == 0) return
        if (!editor.commit()) {
            throw IOException("Could not persist synced preferences")
        }
        DataStore.invalidateKeyCache()
    }

    private fun putRawPreference(editor: SharedPreferences.Editor, key: String, value: Any) {
        when (value) {
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            is Collection<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is String -> editor.putString(key, value)
            is Float -> editor.putFloat(key, value)
            is Long -> editor.putLong(key, value)
            is Double -> editor.putFloat(key, value.toFloat())
            is Number -> editor.putLong(key, value.toLong())
        }
    }

    private fun snapshot(): Map<String, CloudSyncValue> {
        return appContext.getSharedPrefs().all.asSequence()
            .filter { (key, _) -> CloudSyncPolicy.isSyncableKey(key) }
            .mapNotNull { (key, raw) ->
                CloudSyncValue.fromPreference(raw)
                    ?.takeIf { CloudSyncPolicy.isValidValue(it) }
                    ?.let { value -> key to value }
            }
            .toMap()
    }

    companion object {
        private const val KEY_JOURNAL = "journal"
        private const val KEY_CORRUPT_JOURNAL = "journal_corrupt"
    }
}
