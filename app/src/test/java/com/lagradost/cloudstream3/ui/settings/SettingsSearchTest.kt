package com.lagradost.cloudstream3.ui.settings

import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SettingsData
import com.mihon.presentation.settings.filterSettingsSearch
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {

    private fun data(): List<SettingsData<Int>> = listOf(
        SettingsData(
            title = "General",
            navigation = 1,
            contents = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = "Enable glass",
                    subtitle = "Use frosted %s panels",
                ),
                Preference.PreferenceItem.TextPreference(
                    title = "Glass disabled",
                    enabled = false,
                ),
                Preference.PreferenceGroup(
                    title = "Appearance",
                    preferenceItems = listOf(
                        Preference.PreferenceItem.TextPreference(
                            title = "Blur strength",
                            subtitle = "Glass effect",
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = "Hidden glass",
                            enabled = false,
                        ),
                        Preference.PreferenceItem.InfoPreference(title = "Glass info"),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = "Disabled group",
                    enabled = false,
                    preferenceItems = listOf(
                        Preference.PreferenceItem.TextPreference(title = "Grouped glass"),
                    ),
                ),
            ),
        ),
        SettingsData(
            title = "Other",
            navigation = 2,
            contents = listOf(
                Preference.PreferenceItem.TextPreference(title = "Theme"),
            ),
        ),
    )

    @Test
    fun filterSettingsSearchFindsEnabledTitleAndSummaryMatchesWithBreadcrumbs() {
        val results = filterSettingsSearch(data(), searchKey = "glass", isLtr = true)

        assertEquals(listOf("Enable glass", "Blur strength"), results.map { it.title })
        assertEquals("General", results[0].breadcrumbs)
        assertEquals("General > Appearance", results[1].breadcrumbs)
        assertEquals(1, results[0].navigation)
        assertEquals(1, results[1].navigation)
        assertTrue(filterSettingsSearch(data(), searchKey = "", isLtr = true).isEmpty())
    }

    @Test
    fun filterSettingsSearchRespectsLimitAndRtlBreadcrumbs() {
        val results = filterSettingsSearch(data(), searchKey = "glass", isLtr = false, limit = 1)
        assertEquals(1, results.size)
        assertEquals("Enable glass", results.single().title)

        val rtlGrouped = filterSettingsSearch(data(), searchKey = "blur", isLtr = false)
        assertEquals("Appearance < General", rtlGrouped.single().breadcrumbs)
    }

    @Test
    fun settingsSearchIndexCacheOnlyRebuildsWhenRevisionChanges() {
        val cache = SettingsSearchIndexCache<Int>()
        assertTrue(cache.needsRebuild(1))
        assertTrue(cache.current().isEmpty())

        val first = persistentListOf(
            SettingsData(
                title = "General",
                navigation = 1,
                contents = emptyList(),
            )
        )
        cache.update(1, first)
        assertFalse(cache.needsRebuild(1))
        assertEquals(first, cache.current())
        assertTrue(cache.needsRebuild(2))

        cache.clear()
        assertTrue(cache.needsRebuild(1))
        assertTrue(cache.current().isEmpty())
    }
}
