package com.lagradost.cloudstream3.cast

import android.content.Context
import androidx.core.content.edit

/**
 * Remembers the Cast TV that last played something, so the picker can mark it as recent before a
 * fresh MediaRouter scan has answered. Nothing here is needed to reconnect: the route id and the
 * session are owned by the Cast SDK, this is display-only.
 */
object CastDeviceMemory {
    private const val PREFS_NAME = "cloudstream_cast_memory"
    private const val KEY_LAST_CAST_NAME = "last_chromecast_name"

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
