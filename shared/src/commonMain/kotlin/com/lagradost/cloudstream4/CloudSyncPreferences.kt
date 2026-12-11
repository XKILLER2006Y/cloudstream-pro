package com.lagradost.cloudstream4

import com.mihon.common.preference.PreferenceStore

/**
 * Keys shared between the settings UI and the Android cloud-sync runtime.
 *
 * App-state and private keys use the [com.mihon.common.preference.PreferenceData]
 * prefixes so they are kept out of generic settings backups.
 */
object CloudSyncKeys {
    const val ENABLED = "cloud_sync_enabled"
    const val WEBDAV_URL = "cloud_sync_webdav_url"
    const val WEBDAV_USERNAME = "cloud_sync_webdav_username"

    /** Encrypted with Android Keystore before it reaches the preference store. */
    const val WEBDAV_PASSWORD = "__PRIVATE_cloud_sync_webdav_password"

    const val INTERVAL_HOURS = "cloud_sync_interval_hours"

    const val DEVICE_ID = "__APP_STATE_cloud_sync_device_id"
    const val LAST_SYNC_AT = "__APP_STATE_cloud_sync_last_sync_at"
    const val LAST_CHANGED_KEYS = "__APP_STATE_cloud_sync_last_changed_keys"
    const val LAST_ERROR = "__APP_STATE_cloud_sync_last_error"

    /** Sentinel stored in [LAST_ERROR] when the server rejected the credentials. */
    const val ERROR_AUTHORIZATION = "AUTHORIZATION"
}

class CloudSyncPreferences(preferences: PreferenceStore) {
    val enabled = preferences.getBoolean(CloudSyncKeys.ENABLED, false)
    val webDavUrl = preferences.getString(CloudSyncKeys.WEBDAV_URL, "")
    val webDavUsername = preferences.getString(CloudSyncKeys.WEBDAV_USERNAME, "")
    val webDavPasswordEncrypted = preferences.getString(CloudSyncKeys.WEBDAV_PASSWORD, "")
    val intervalHours = preferences.getInt(CloudSyncKeys.INTERVAL_HOURS, 0)
    val lastSyncAt = preferences.getLong(CloudSyncKeys.LAST_SYNC_AT, 0L)
    val lastChangedKeys = preferences.getInt(CloudSyncKeys.LAST_CHANGED_KEYS, 0)
    val lastError = preferences.getString(CloudSyncKeys.LAST_ERROR, "")
}
