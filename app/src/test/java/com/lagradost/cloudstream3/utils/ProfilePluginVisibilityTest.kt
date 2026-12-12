package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePluginVisibilityTest {

    @Test
    fun `pluginRef keeps only the file name`() {
        assertEquals(
            "MyProvider.cs3",
            ProfilePluginVisibility.pluginRef("/data/user/0/app/plugins/repo/MyProvider.cs3"),
        )
        assertEquals("MyProvider.cs3", ProfilePluginVisibility.pluginRef("MyProvider.cs3"))
    }

    @Test
    fun `pluginRef handles windows separators and blanks`() {
        assertEquals(
            "MyProvider.cs3",
            ProfilePluginVisibility.pluginRef("C:\\plugins\\repo\\MyProvider.cs3"),
        )
        assertNull(ProfilePluginVisibility.pluginRef(null))
        assertNull(ProfilePluginVisibility.pluginRef(""))
        assertNull(ProfilePluginVisibility.pluginRef("   "))
        assertNull(ProfilePluginVisibility.pluginRef("/dir/"))
    }

    @Test
    fun `normalize trims dedupes and drops blanks`() {
        assertEquals(
            listOf("a.cs3", "b.cs3"),
            ProfilePluginVisibility.normalize(
                listOf(" a.cs3 ", "a.cs3", "", "  ", "/x/b.cs3")
            ),
        )
        assertEquals(emptyList<String>(), ProfilePluginVisibility.normalize(emptyList()))
    }

    @Test
    fun `toggle adds then removes the same plugin`() {
        val first = ProfilePluginVisibility.toggle(emptyList(), "/plugins/p.cs3")
        assertEquals(listOf("p.cs3"), first)

        val second = ProfilePluginVisibility.toggle(first, "/other/folder/p.cs3")
        assertEquals(emptyList<String>(), second)
    }

    @Test
    fun `toggle with a missing path keeps the normalized set`() {
        val hidden = listOf(" a.cs3 ", "a.cs3")
        assertEquals(
            listOf("a.cs3"),
            ProfilePluginVisibility.toggle(hidden, null),
        )
    }

    @Test
    fun `toggling twice restores the original set`() {
        val original = listOf("a.cs3", "b.cs3")
        val added = ProfilePluginVisibility.toggle(original, "/plugins/c.cs3")
        assertEquals(listOf("a.cs3", "b.cs3", "c.cs3"), added)
        assertEquals(original, ProfilePluginVisibility.toggle(added, "/plugins/c.cs3"))
    }

    @Test
    fun `isHidden matches by file name regardless of folder`() {
        val hidden = listOf("p.cs3")
        assertTrue(ProfilePluginVisibility.isHidden(hidden, "/data/plugins/repo/p.cs3"))
        assertTrue(ProfilePluginVisibility.isHidden(hidden, "C:\\plugins\\p.cs3"))
        assertFalse(ProfilePluginVisibility.isHidden(hidden, "/data/plugins/repo/other.cs3"))
    }

    @Test
    fun `isHidden is case sensitive and tolerates junk entries`() {
        val hidden = listOf(" p.cs3 ", "")
        assertTrue(ProfilePluginVisibility.isHidden(hidden, "/plugins/p.cs3"))
        assertFalse(ProfilePluginVisibility.isHidden(hidden, "/plugins/P.cs3"))
        assertFalse(ProfilePluginVisibility.isHidden(emptyList(), "/plugins/p.cs3"))
    }

    @Test
    fun `provider is hidden when its plugin is hidden`() {
        val hidden = listOf("p.cs3")
        assertTrue(ProfilePluginVisibility.isProviderHidden(hidden, "/data/plugins/p.cs3"))
        assertFalse(ProfilePluginVisibility.isProviderHidden(hidden, "/data/plugins/q.cs3"))
    }

    @Test
    fun `bundled providers are never hidden`() {
        assertFalse(ProfilePluginVisibility.isProviderHidden(listOf("p.cs3"), null))
        assertFalse(ProfilePluginVisibility.isProviderHidden(emptyList(), null))
    }
}
