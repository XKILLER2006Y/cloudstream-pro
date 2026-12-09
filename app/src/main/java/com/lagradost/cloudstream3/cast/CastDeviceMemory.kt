package com.lagradost.cloudstream3.cast

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Remembers the last TV a cast actually played on so the picker can offer it instantly instead
 * of making the user wait for a full SSDP/NSD/subnet scan every time.
 *
 * Only the last successful DLNA renderer is kept. The values needed to reconnect (control URLs)
 * live on the TV's description document, so a remembered device can be used directly even if a
 * fresh scan has not finished yet.
 */
object CastDeviceMemory {
    private const val PREFS_NAME = "cloudstream_cast_memory"
    private const val KEY_LAST_DLNA = "last_dlna_device"
    private const val KEY_LAST_CAST_NAME = "last_chromecast_name"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    data class RememberedDlna(
        val udn: String,
        val name: String,
        val manufacturer: String = "",
        val modelName: String = "",
        val locationUrl: String = "",
        val host: String = "",
        val avTransportUrl: String = "",
        val renderingControlUrl: String? = null,
        val connectionManagerUrl: String? = null,
        val lastUsedAtMs: Long = 0L,
    ) {
        fun toDevice() = DlnaCastEngine.DlnaDevice(
            udn = udn,
            friendlyName = name,
            manufacturer = manufacturer,
            modelName = modelName,
            locationUrl = locationUrl,
            host = host,
            avTransportControlUrl = avTransportUrl,
            renderingControlUrl = renderingControlUrl,
            connectionManagerControlUrl = connectionManagerUrl,
        )
    }

    fun encode(device: RememberedDlna): String = json.encodeToString(RememberedDlna.serializer(), device)

    fun decode(raw: String?): RememberedDlna? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(RememberedDlna.serializer(), raw) }.getOrNull()
    }

    fun rememberDlna(context: Context, device: DlnaCastEngine.DlnaDevice) {
        runCatching {
            val remembered = RememberedDlna(
                udn = device.udn,
                name = device.friendlyName,
                manufacturer = device.manufacturer,
                modelName = device.modelName,
                locationUrl = device.locationUrl,
                host = device.host,
                avTransportUrl = device.avTransportControlUrl,
                renderingControlUrl = device.renderingControlUrl,
                connectionManagerUrl = device.connectionManagerControlUrl,
                lastUsedAtMs = System.currentTimeMillis(),
            )
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
                putString(KEY_LAST_DLNA, encode(remembered))
            }
        }
    }

    fun lastDlna(context: Context): RememberedDlna? = runCatching {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        decode(prefs.getString(KEY_LAST_DLNA, null))
    }.getOrNull()

    fun rememberChromecastName(context: Context, name: String?) {
        if (name.isNullOrBlank()) return
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
                putString(KEY_LAST_CAST_NAME, name)
            }
        }
    }

    fun lastChromecastName(context: Context): String? = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CAST_NAME, null)
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun clear(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit { clear() }
        }
    }
}
