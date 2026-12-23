package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.utils.SecureStore
import com.lagradost.cloudstream4.CloudSyncKeys
import java.util.UUID

/** Result of deciding how the WebDAV password field should be persisted. */
sealed class WebDavPasswordAction {
    /** Persist [cipherText] as the new stored value. */
    data class Save(val cipherText: String) : WebDavPasswordAction()

    /** Leave the existing stored ciphertext untouched. */
    data class KeepStored(val cipherText: String) : WebDavPasswordAction()

    /** Encryption failed; the save must be refused and nothing written. */
    object EncryptionFailed : WebDavPasswordAction()
}

/**
 * Pure save policy for the WebDAV password dialog.
 *
 * A password that failed to decrypt must never be replaced by a blank field
 * the user did not edit, and an encryption failure must abort the whole save.
 */
object WebDavPasswordPolicy {
    fun planSave(
        storedCipher: String,
        decryptSucceeded: Boolean,
        passwordEdited: Boolean,
        newPassword: String,
        encrypt: (String) -> String?,
    ): WebDavPasswordAction {
        val storedUnreadable = storedCipher.isNotEmpty() && !decryptSucceeded
        if (storedUnreadable && !passwordEdited) {
            return WebDavPasswordAction.KeepStored(storedCipher)
        }
        if (newPassword.isEmpty()) {
            return WebDavPasswordAction.Save("")
        }
        val encrypted = encrypt(newPassword)
            ?: return WebDavPasswordAction.EncryptionFailed
        return WebDavPasswordAction.Save(encrypted)
    }
}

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

    /**
     * Returns null only when the server URL is not configured. A stored
     * password that cannot be decrypted throws instead of syncing with a blank
     * password and overwriting the remote document.
     */
    fun webDavConfig(context: Context): WebDavSyncConfig? {
        val prefs = preferences(context)
        val url = prefs.getString(CloudSyncKeys.WEBDAV_URL, "")?.trim().orEmpty()
        if (url.isBlank()) return null
        val storedPassword = prefs.getString(CloudSyncKeys.WEBDAV_PASSWORD, "").orEmpty()
        val password = if (storedPassword.isEmpty()) {
            ""
        } else {
            SecureStore.decryptOrNull(storedPassword)
                ?: throw IllegalStateException("Stored WebDAV password could not be decrypted")
        }
        return WebDavSyncConfig(
            url = url,
            username = prefs.getString(CloudSyncKeys.WEBDAV_USERNAME, "").orEmpty(),
            password = password,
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
