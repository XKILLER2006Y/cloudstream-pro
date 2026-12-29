package com.lagradost.cloudstream3.syncproviders

import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.syncproviders.providers.AniListApi
import com.lagradost.cloudstream3.syncproviders.providers.MALApi
import com.lagradost.cloudstream3.syncproviders.providers.OpenSubtitlesApi
import com.lagradost.cloudstream3.syncproviders.providers.SimklApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProviderAvailabilityTest {
    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("../..", relativePath),
        )
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun readProjectFile(relativePath: String): String {
        val file = resolveProjectFile(relativePath)
        assertTrue("Expected project file to exist: $relativePath (resolved $file)", file.exists())
        return file.readText().replace("\r\n", "\n")
    }

    @Test
    fun authApiDefaultsToConfigured() {
        val api = object : AuthAPI() {}
        assertTrue(api.isConfigured)
    }

    @Test
    fun plainAuthRepoDelegatesConfiguredState() {
        val configured = object : AuthAPI() {
            override val isConfigured: Boolean = true
        }
        val unconfigured = object : AuthAPI() {
            override val isConfigured: Boolean = false
        }

        assertTrue(PlainAuthRepo(configured).isConfigured)
        assertFalse(PlainAuthRepo(unconfigured).isConfigured)
    }

    @Test
    fun compiledKeyProvidersFollowBuildConfig() {
        assertEquals(BuildConfig.MAL_KEY.isNotBlank(), MALApi().isConfigured)
        assertEquals(BuildConfig.ANILIST_KEY.isNotBlank(), AniListApi().isConfigured)
        assertEquals(BuildConfig.SIMKL_CLIENT_ID.isNotBlank(), SimklApi().isConfigured)
        assertEquals(
            BuildConfig.OPEN_SUBTITLES_KEY.isNotBlank(),
            OpenSubtitlesApi().isConfigured,
        )
    }

    @Test
    fun accountManagerFiltersProviderListsByConfigured() {
        val source = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/syncproviders/AccountManager.kt"
        )

        listOf("syncApis", "subtitleProviders", "allApis").forEach { property ->
            val pattern = Regex(
                """val\s+$property\s*=\s*arrayOf\([\s\S]*?\)\s*\.filter\s*\{\s*it\.isConfigured\s*\}\s*\.toTypedArray\(\)"""
            )
            assertTrue(
                "AccountManager.$property must filter providers by isConfigured",
                pattern.containsMatchIn(source),
            )
        }
        assertFalse(
            "AccountManager must not index subtitleProviders",
            source.contains("subtitleProviders["),
        )
    }

    @Test
    fun accountSettingsFilterProvidersByConfigured() {
        val screen = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsAccountScreen.kt"
        )
        val screenPattern = Regex(
            """val\s+syncApis\s*=\s*persistentListOf\([\s\S]*?\)\s*\.filter\s*\{\s*it\.isConfigured\s*\}"""
        )
        assertTrue(
            "SettingsAccountScreen.syncApis must filter by isConfigured",
            screenPattern.containsMatchIn(screen),
        )

        val settings = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsAccount.kt"
        )
        assertTrue(
            "SettingsAccount syncApis must filter by isConfigured",
            settings.contains("val syncApis = allSyncApis.filter { it.second.isConfigured }"),
        )
        assertTrue(
            "SettingsAccount must hide preferences for unconfigured providers",
            settings.contains("getPref(key)?.isVisible = api.isConfigured"),
        )
    }
}
