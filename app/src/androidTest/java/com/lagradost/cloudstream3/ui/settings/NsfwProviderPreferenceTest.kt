package com.lagradost.cloudstream3.ui.settings

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream4.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NsfwProviderPreferenceTest {

    @Test
    fun defaultIsOff() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = context.getString(R.string.enable_nsfw_on_providers_key)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val previous = prefs.getBoolean(key, false)
        try {
            prefs.edit().remove(key).commit()
            assertFalse(AppSettings(context).provider.enableNsfwOnProviders.get())
        } finally {
            prefs.edit().putBoolean(key, previous).commit()
        }
    }

    @Test
    fun switchWritesTheKeyMainActivityReads() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = context.getString(R.string.enable_nsfw_on_providers_key)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val previous = prefs.getBoolean(key, false)
        try {
            // The settings screen writes through AppSettings; MainActivity reads the raw key.
            AppSettings(context).provider.enableNsfwOnProviders.set(true)
            assertTrue("switch must persist $key", prefs.getBoolean(key, false))
            assertEquals(
                key,
                AppSettings(context).provider.enableNsfwOnProviders.key()
            )
        } finally {
            prefs.edit().putBoolean(key, previous).commit()
        }
    }
}
