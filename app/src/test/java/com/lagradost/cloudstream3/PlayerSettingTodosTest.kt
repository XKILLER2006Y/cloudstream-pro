package com.lagradost.cloudstream3

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayerSettingTodosTest {

    private fun resolveProjectFile(relativePath: String): File {
        var directory: File? = File(System.getProperty("user.dir"))
        while (directory != null) {
            if (File(directory, "gradle/libs.versions.toml").isFile) {
                return File(directory, relativePath)
            }
            directory = directory.parentFile
        }
        error("Could not locate repository root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun preferenceStoreDefinesLiteralKeysAndPreservedDefaults() {
        val prefStore = resolveProjectFile(
            "shared/src/commonMain/kotlin/com/lagradost/cloudstream4/DevicePreferenceStore.kt",
        ).readText()
        assertTrue(
            "PlayerPreferences must default fullscreenNotch to true via fullscreen_notch_key",
            prefStore.contains("""preferences.getBoolean("fullscreen_notch_key", true)"""),
        )
        assertTrue(
            "PlayerPreferences must default watchedSyncPercentage to 80 via watched_sync_percentage_key",
            prefStore.contains("""preferences.getInt("watched_sync_percentage_key", 80)"""),
        )
    }

    @Test
    fun stringsDefineNewSettingsAndNoTranslatableKeys() {
        val strings = resolveProjectFile("app/src/main/res/values/strings.xml").readText()
        listOf(
            """<string name="fullscreen_notch_title">Fullscreen notch cutout</string>""",
            """<string name="fullscreen_notch_desc">Extend the player into the display cutout in fullscreen on Android 9+</string>""",
            """<string name="watched_sync_percentage_title">Update watch progress at</string>""",
            """<string name="watched_sync_percentage_desc">Episode progress is synced after this percentage of playback</string>""",
        ).forEach { entry ->
            assertTrue("values/strings.xml is missing $entry", strings.contains(entry))
        }
        val keyRegex = Regex("""<string\s+name="[^"]*_key"""")
        assertFalse(
            "values/strings.xml must not contain any *_key strings (move to donottranslate-strings.xml)",
            keyRegex.containsMatchIn(strings),
        )
    }

    @Test
    fun settingsPlayerScreenWiresBothPreferences() {
        val screen = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsPlayerScreen.kt",
        ).readText()
        assertTrue(
            "SettingsPlayerScreen must wire settings.player.fullscreenNotch",
            screen.contains("settings.player.fullscreenNotch"),
        )
        assertTrue(
            "SettingsPlayerScreen must wire settings.player.watchedSyncPercentage",
            screen.contains("settings.player.watchedSyncPercentage"),
        )
        assertTrue(
            "watched sync slider must use the 50..100 range",
            screen.contains("valueRange = 50..100"),
        )
    }

    @Test
    fun todoMarkersAndRemovedConstantAreGone() {
        val playerView = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerView.kt",
        ).readText()
        val abstractFragment = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/AbstractPlayerFragment.kt",
        ).readText()
        listOf("TODO SETTING", "TODO MAKE SETTING", "UPDATE_SYNC_PROGRESS_PERCENTAGE").forEach { marker ->
            assertFalse("PlayerView.kt still contains $marker", playerView.contains(marker))
            assertFalse("AbstractPlayerFragment.kt still contains $marker", abstractFragment.contains(marker))
        }
    }

    @Test
    fun playerViewAndGeneratorPlayerReadConfiguredValues() {
        val playerView = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerView.kt",
        ).readText()
        assertTrue(
            "PlayerView.kt must gate the cutout branch with AppSettings(...).player.fullscreenNotch",
            playerView.contains("AppSettings(context).player.fullscreenNotch.get()"),
        )
        val initializeStart = playerView.indexOf("fun initialize()")
        val initializeEnd = playerView.indexOf("val insetsTarget", initializeStart)
        assertTrue("PlayerView.kt initialize() not found", initializeStart >= 0 && initializeEnd > initializeStart)
        val initializeBody = playerView.substring(initializeStart, initializeEnd)
        assertTrue(
            "PlayerView.kt includes watchedSyncPercentage in initCallbacks",
            initializeBody.contains("initCallbacks") && initializeBody.contains("watchedSyncPercentage"),
        )
        assertTrue(
            "PlayerView.kt requested percentages must remain distinct and ascending",
            initializeBody.contains(".distinct().sorted()"),
        )

        val generatorPlayer = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt",
        ).readText()
        assertTrue(
            "GeneratorPlayer.kt must read watchedSyncPercentage via AppSettings(ctx) with 80 fallback",
            generatorPlayer.contains("AppSettings(ctx).player.watchedSyncPercentage.get()") &&
                generatorPlayer.contains("?: 80"),
        )
        assertTrue(
            "GeneratorPlayer.kt sync threshold must compare against watchedSyncPercentage",
            generatorPlayer.contains("percentage >= watchedSyncPercentage"),
        )
    }
}
