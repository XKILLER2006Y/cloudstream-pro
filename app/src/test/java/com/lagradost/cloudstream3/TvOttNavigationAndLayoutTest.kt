package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.ui.search.SEARCH_HISTORY_CLEAR
import com.lagradost.cloudstream3.ui.search.SEARCH_HISTORY_OPEN
import com.lagradost.cloudstream3.ui.search.SEARCH_HISTORY_REMOVE
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * TV OTT Navigation, D-Pad Graph, Layout Integrity & Health Indicator Test Suite
 *
 * Verifies that TV layouts, focus chains, selectors, animations, and provider
 * drawer components satisfy tier-1 OTT (Netflix/Apple TV/Google TV) standards.
 */
class TvOttNavigationAndLayoutTest {

    private fun findResFile(folder: String, filename: String): File {
        val candidates = listOf(
            File("app/src/main/res/$folder", filename),
            File("src/main/res/$folder", filename),
            File("app/src/main/res/layout", filename),
            File("app/src/main/res/drawable", filename),
            File("app/src/main/res/values", filename),
            File("app/src/main/res/anim", filename)
        )
        return candidates.firstOrNull { it.exists() }
            ?: File("app/src/main/res/$folder", filename)
    }

    // =========================================================================
    // 1. Home Screen TV Focus Flow & No Dead Targets
    // =========================================================================

    @Test
    fun home_tv_layout_has_no_dead_focus_targets() {
        val file = findResFile("layout", "fragment_home_tv.xml")
        assertTrue("fragment_home_tv.xml must exist", file.exists())
        val content = file.readText()

        // Verify top bar buttons link down to home_preview_info_btt (hero banner exists inside fragment_home_head_tv.xml)
        val headTvContent = findResFile("layout", "fragment_home_head_tv.xml").readText()
        assertTrue(
            "fragment_home_head_tv.xml must declare home_preview_info_btt",
            headTvContent.contains("android:id=\"@+id/home_preview_info_btt\"")
        )
        assertTrue(
            "home_change_api must link nextFocusDown to home_preview_info_btt",
            content.contains("android:id=\"@+id/home_change_api\"") &&
                    content.contains("android:nextFocusDown=\"@id/home_preview_info_btt\"")
        )

        // Verify home_master_recycler links left to navigation_home and does not hardcode GONE bookmarks row
        assertTrue(
            "home_master_recycler must link nextFocusLeft to navigation_home",
            content.contains("android:id=\"@+id/home_master_recycler\"") &&
                    content.contains("android:nextFocusLeft=\"@id/navigation_home\"")
        )
        assertFalse(
            "home_master_recycler must not hardcode nextFocusUp to GONE home_bookmarked_child_recyclerview",
            content.contains("android:nextFocusUp=\"@id/home_bookmarked_child_recyclerview\"")
        )
    }

    // =========================================================================
    // 2. Search History TV Selectors & D-Pad Integrity
    // =========================================================================

    @Test
    fun search_history_item_has_bidirectional_dpad_links() {
        val itemFile = findResFile("layout", "search_history_item.xml")
        assertTrue("search_history_item.xml must exist", itemFile.exists())
        val itemContent = itemFile.readText()

        // home_history_tab links right to home_history_remove and left to navigation_search
        assertTrue(
            "home_history_tab must link nextFocusRight to home_history_remove",
            itemContent.contains("android:nextFocusRight=\"@id/home_history_remove\"")
        )
        assertTrue(
            "home_history_tab must link nextFocusLeft to navigation_search",
            itemContent.contains("android:nextFocusLeft=\"@id/navigation_search\"")
        )

        // home_history_remove links left back to home_history_tab
        assertTrue(
            "home_history_remove must link nextFocusLeft to home_history_tab",
            itemContent.contains("android:nextFocusLeft=\"@id/home_history_tab\"")
        )

        // Verify high-contrast selectors are assigned
        assertTrue(
            "home_history_tab must use search_history_item_selector",
            itemContent.contains("@drawable/search_history_item_selector")
        )
        assertTrue(
            "home_history_remove must use search_history_remove_selector",
            itemContent.contains("@drawable/search_history_remove_selector")
        )
    }

    @Test
    fun search_history_footer_has_clean_focus_and_selector() {
        val footerFile = findResFile("layout", "search_history_footer.xml")
        assertTrue("search_history_footer.xml must exist", footerFile.exists())
        val footerContent = footerFile.readText()

        assertTrue(
            "search_clear_call_history must be focusable",
            footerContent.contains("android:focusable=\"true\"")
        )
        assertTrue(
            "search_clear_call_history must link left to navigation_search",
            footerContent.contains("android:nextFocusLeft=\"@id/navigation_search\"")
        )
        assertTrue(
            "search_clear_call_history must use search_history_clear_selector",
            footerContent.contains("@drawable/search_history_clear_selector")
        )
    }

    @Test
    fun search_history_selector_has_high_contrast_white_border() {
        val selectorFile = findResFile("drawable", "search_history_item_selector.xml")
        assertTrue("search_history_item_selector.xml must exist", selectorFile.exists())
        val content = selectorFile.readText()

        // State focused must specify stroke with #FFFFFF and solid background
        assertTrue("Must declare state_focused", content.contains("android:state_focused=\"true\""))
        assertTrue("Must declare stroke color white", content.contains("android:color=\"#FFFFFF\""))
        assertTrue("Must declare corners", content.contains("<corners"))
    }

    // =========================================================================
    // 3. Provider Left Drawer (Slide In/Out & Title)
    // =========================================================================

    @Test
    fun provider_drawer_layout_has_title_and_weighted_listview() {
        val drawerFile = findResFile("layout", "home_select_mainpage.xml")
        assertTrue("home_select_mainpage.xml must exist", drawerFile.exists())
        val content = drawerFile.readText()

        // Title header exists
        assertTrue(
            "Must have provider_drawer_title TextView",
            content.contains("android:id=\"@+id/provider_drawer_title\"")
        )
        // ListView uses layout_weight="1" and height 0dp
        assertTrue(
            "ListView must use layout_height=\"0dp\" and layout_weight=\"1\"",
            content.contains("android:layout_height=\"0dp\"") &&
                    content.contains("android:layout_weight=\"1\"")
        )
        // ListView uses tv_provider_item_selector
        assertTrue(
            "ListView must use tv_provider_item_selector",
            content.contains("android:listSelector=\"@drawable/tv_provider_item_selector\"")
        )
    }

    @Test
    fun provider_drawer_animations_and_styles_exist() {
        val slideIn = findResFile("anim", "slide_in_left.xml")
        val slideOut = findResFile("anim", "slide_out_left.xml")
        assertTrue("slide_in_left.xml must exist", slideIn.exists())
        assertTrue("slide_out_left.xml must exist", slideOut.exists())

        val stylesFile = findResFile("values", "styles.xml")
        assertTrue("styles.xml must exist", stylesFile.exists())
        val content = stylesFile.readText()

        assertTrue(
            "styles.xml must define TvLeftDrawerAnimation",
            content.contains("<style name=\"TvLeftDrawerAnimation\"")
        )
        assertTrue(
            "styles.xml must define DialogTvLeftDrawer",
            content.contains("<style name=\"DialogTvLeftDrawer\"")
        )
        assertTrue(
            "DialogTvLeftDrawer must use TvLeftDrawerAnimation",
            content.contains("@style/TvLeftDrawerAnimation")
        )
    }

    // =========================================================================
    // 4. Provider Health Badges & Latency Formatting
    // =========================================================================

    @Test
    fun provider_health_helper_formats_latency_and_handles_edge_cases() {
        // Unknown provider returns empty string
        val emptyBadge = ProviderHealthHelper.getHealthBadge("NonExistentProvider_${System.currentTimeMillis()}")
        assertEquals("Unknown provider should return empty badge", "", emptyBadge)

        // Simulate success responses
        ProviderHealthHelper.recordResult("TestProvider_Fast", success = true)
        val fastStatus = ProviderHealthHelper.getHealth("TestProvider_Fast")
        assertEquals(ProviderHealthHelper.HealthStatus.ONLINE, fastStatus)

        // Simulate failed responses
        ProviderHealthHelper.recordResult("TestProvider_Down", success = false)
        ProviderHealthHelper.recordResult("TestProvider_Down", success = false)
        val downStatus = ProviderHealthHelper.getHealth("TestProvider_Down")
        assertEquals(ProviderHealthHelper.HealthStatus.OFFLINE, downStatus)

        val downBadge = ProviderHealthHelper.getHealthBadge("TestProvider_Down")
        assertTrue("Down provider should contain red dot", downBadge.contains("🔴"))

        // Test recordResponse with exact latency
        ProviderHealthHelper.recordResponse("TestProvider_Scrape", 42L, success = true)
        val scrapeBadge = ProviderHealthHelper.getDetailedHealthBadge("TestProvider_Scrape")
        assertTrue("Detailed badge should include ms and lightning", scrapeBadge.contains("42ms") && scrapeBadge.contains("⚡"))
    }

    // =========================================================================
    // 5. Search History Callback Contract
    // =========================================================================

    @Test
    fun search_history_callback_constants_are_distinct() {
        assertNotNull(SEARCH_HISTORY_OPEN)
        assertNotNull(SEARCH_HISTORY_REMOVE)
        assertNotNull(SEARCH_HISTORY_CLEAR)

        assertTrue(
            "Constants must be distinct",
            SEARCH_HISTORY_OPEN != SEARCH_HISTORY_REMOVE &&
                    SEARCH_HISTORY_REMOVE != SEARCH_HISTORY_CLEAR
        )
    }

    // =========================================================================
    // 6. Phase 3 & 4: True Liquid Glass Badges, Floating Skip Capsule & Binge Card
    // =========================================================================

    @Test
    fun phase3_ott_player_binge_card_and_skip_capsule_exist() {
        val playerLayoutFile = findResFile("layout", "player_custom_layout.xml")
        assertTrue("player_custom_layout.xml must exist", playerLayoutFile.exists())
        val layoutContent = playerLayoutFile.readText()
        // The skip capsule is a MaterialButton with its own corner radius and hairline stroke;
        // the old bg_ott_skip_capsule drawable was removed with the unused resources.
        assertTrue("player_custom_layout must define skip_chapter_button", layoutContent.contains("@+id/skip_chapter_button"))
        assertTrue("skip_chapter_button must stay a rounded capsule", layoutContent.contains("app:cornerRadius=\"21dp\""))
        assertTrue("skip_chapter_button must keep its hairline stroke", layoutContent.contains("app:strokeWidth=\"1.2dp\""))
        assertTrue("player_custom_layout must define player_binge_card", layoutContent.contains("@+id/player_binge_card"))
        assertTrue("player_custom_layout must define player_binge_play_now", layoutContent.contains("@+id/player_binge_play_now"))
    }

    @Test
    fun phase4_liquid_glass_floating_dock_and_badges_exist() {
        // The floating dock is drawn at runtime by LiquidGlassNavBar, not by a static drawable.
        val dockWidget = listOf(
            File("app/src/main/java/com/lagradost/cloudstream3/ui/widget/LiquidGlassNavBar.kt"),
            File("src/main/java/com/lagradost/cloudstream3/ui/widget/LiquidGlassNavBar.kt"),
        ).firstOrNull { it.exists() } ?: File("app/src/main/java/com/lagradost/cloudstream3/ui/widget/LiquidGlassNavBar.kt")
        assertTrue("LiquidGlassNavBar.kt must exist", dockWidget.exists())
        val dockContent = dockWidget.readText()
        assertTrue("LiquidGlassNavBar must keep the backdrop pipeline", dockContent.contains("enum class BackdropPipeline"))
        assertTrue("LiquidGlassNavBar must round the dock pill", dockContent.contains("drawRoundRect"))

        val navBgFile = findResFile("drawable", "liquid_glass_nav_bg.xml")
        assertTrue("liquid_glass_nav_bg.xml must exist", navBgFile.exists())

        val badgeQualityFile = findResFile("drawable", "bg_ott_badge_quality.xml")
        assertTrue("bg_ott_badge_quality.xml must exist", badgeQualityFile.exists())
        val stylesContent = findResFile("values", "styles.xml").readText()
        assertTrue(
            "bg_ott_badge_quality must stay wired to a style",
            stylesContent.contains("@drawable/bg_ott_badge_quality"),
        )

        val heroScrimFile = findResFile("drawable", "bg_hero_scrim_netflix.xml")
        assertTrue("bg_hero_scrim_netflix.xml must exist", heroScrimFile.exists())
        val resultLayout = findResFile("layout", "fragment_result.xml").readText()
        assertTrue(
            "bg_hero_scrim_netflix must stay wired to the result hero",
            resultLayout.contains("@drawable/bg_hero_scrim_netflix"),
        )
    }

    // =========================================================================
    // 7. TV Rail -> Compose Settings Focus Transfer & FocusOutline Order
    // =========================================================================

    @Test
    fun tv_settings_dpad_focus_wiring_supports_compose_and_resets_stale_targets() {
        fun findSourceFile(relPath: String): File {
            val candidates = listOf(File(relPath), File("app/$relPath"))
            return candidates.firstOrNull { it.exists() }
                ?: throw IllegalStateException("Source file not found: $relPath")
        }

        val mainActivityContent = findSourceFile("src/main/java/com/lagradost/cloudstream3/MainActivity.kt").readText()
        assertTrue(
            "MainActivity must map navigation_settings right focus to R.id.nav_host_fragment",
            mainActivityContent.contains("R.id.navigation_settings") &&
                mainActivityContent.contains("R.id.nav_host_fragment") &&
                mainActivityContent.contains("else -> View.NO_ID")
        )
        assertTrue(
            "MainActivity.updateNavBar must keep nav rail right focus updated",
            mainActivityContent.contains("updateNavRailRightFocus(destination.id)")
        )

        val commonActivityContent = findSourceFile("src/main/java/com/lagradost/cloudstream3/CommonActivity.kt").readText()
        assertTrue(
            "CommonActivity must let Compose handle D-pad navigation natively",
            commonActivityContent.contains("isComposeView(currentFocus)")
        )
        assertFalse(
            "CommonActivity must not hijack D-pad events with FocusFinder.getInstance().findNextFocus",
            commonActivityContent.contains("FocusFinder.getInstance().findNextFocus")
        )
    }

    // =========================================================================
    // 8. Setup Wizard, Result Root, Search History & TV Player D-Pad Guards
    // =========================================================================

    @Test
    fun setup_and_result_roots_do_not_trap_dpad_focus() {
        val setupLayouts = listOf(
            "fragment_setup_language.xml",
            "fragment_setup_extensions.xml",
            "fragment_setup_provider_languages.xml",
            "fragment_setup_media.xml",
            "fragment_setup_layout.xml",
        )
        for (layoutName in setupLayouts) {
            val content = findResFile("layout", layoutName).readText()
            val rootHeader = content.lines().take(12).joinToString("\n")
            assertFalse(
                "$layoutName root must not be focusable (traps D-pad focus)",
                rootHeader.contains("""android:focusable="true"""")
            )
            assertTrue(
                "$layoutName must wire nextFocusUp on bottom buttons",
                content.contains("""android:nextFocusUp=""")
            )
        }

        val langXml = findResFile("layout", "fragment_setup_language.xml").readText()
        val skipBlock = langXml.substringAfter("""android:id="@+id/skip_btt"""").substringBefore("</LinearLayout>")
        assertFalse(
            "fragment_setup_language.xml must not default-focus skip_btt",
            skipBlock.contains("<requestFocus")
        )

        val resultHeader = findResFile("layout", "fragment_result.xml").readText().lines().take(12).joinToString("\n")
        assertFalse(
            "fragment_result.xml root must not be focusable (traps D-pad focus)",
            resultHeader.contains("""android:focusable="true"""")
        )

        val searchFooterXml = findResFile("layout", "search_history_footer.xml").readText()
        assertTrue(
            "search_history_footer.xml must contain DOWN focus inside history list",
            searchFooterXml.contains("""android:nextFocusDown="@id/search_clear_call_history"""")
        )
    }
}
