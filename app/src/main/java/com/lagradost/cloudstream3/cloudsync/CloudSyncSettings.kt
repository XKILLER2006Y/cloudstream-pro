package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.utils.SecureStore
import com.lagradost.cloudstream4.CloudSyncKeys
import java.util.UUID

/** Android-side configuration and status storage for cloud sync. */
object CloudSyncSettings {
    private val deviceIdLock = Any()

    private fun preferences(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    fun isEnabled(context: Context): Boolean {
        return preferences(context).getBoolean(CloudSyncKeys.ENABLED, false)
    }

    fun intervalHours(context: Context): Int {
        return preferences(context).getInt(CloudSyncKeys.INTERVAL_HOURS, 0)
    }

    fun webDavConfig(context: Context): WebDavSyncConfig? {
        val prefs = preferences(context)
        val url = prefs.getString(CloudSyncKeys.WEBDAV_URL, "")?.trim().orEmpty()
        if (url.isBlank()) return null
        return WebDavSyncConfig(
            url = url,
            username = prefs.getString(CloudSyncKeys.WEBDAV_USERNAME, "").orEmpty(),
            password = SecureStore.decrypt(
                prefs.getString(CloudSyncKeys.WEBDAV_PASSWORD, "").orEmpty()
            ),
        )
    }

    fun deviceId(context: Context): String {
        return synchronized(deviceIdLock) {
            val prefs = preferences(context)
            val existing = prefs.getString(CloudSyncKeys.DEVICE_ID, null)
                ?.takeIf { it.isNotBlank() }
            if (existing != null) {
                existing
            } else {
                val generated = UUID.randomUUID().toString()
                prefs.edit { putString(CloudSyncKeys.DEVICE_ID, generated) }
                generated
            }
        }
    }

    internal fun recordResult(context: Context, result: CloudSyncResult) {
        if (result is CloudSyncResult.Disabled) return
        preferences(context).edit {
            when (result) {
                is CloudSyncResult.Success -> putLong(
                    CloudSyncKeys.LAST_SYNC_AT,
                    System.currentTimeMillis()
                )
                    .putInt(CloudSyncKeys.LAST_CHANGED_KEYS, result.changedKeys)
                    .putString(CloudSyncKeys.LAST_ERROR, "")

                CloudSyncResult.AuthorizationRequired -> putString(
                    CloudSyncKeys.LAST_ERROR,
                    CloudSyncKeys.ERROR_AUTHORIZATION
                )

                is CloudSyncResult.Unavailable -> putString(
                    CloudSyncKeys.LAST_ERROR,
                    result.message
                )

                CloudSyncResult.Disabled -> Unit
            }
        }
    }
}
