package com.lagradost.cloudstream3

import android.os.Build
import com.lagradost.cloudstream3.ui.widget.LiquidGlassNavBar
import com.lagradost.cloudstream3.ui.widget.LiquidPillPhysics
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream4.theme.LiquidGlassConfig
import com.lagradost.cloudstream4.theme.LiquidGlassPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LiquidGlassTest {

    @Before
    fun resetCache() {
        GlassHelper.clearCache()
    }

    @Test
    fun isLiquidGlassEnabled_nullContext_defaultsToTrue() {
        val enabled = GlassHelper.isLiquidGlassEnabled(null)
        assertTrue(enabled)
    }

    @Test
    fun setCachedEnabled_andClearCache_updatesState() {
        GlassHelper.setCachedEnabled(false)
        assertFalse(GlassHelper.isLiquidGlassEnabled(null))

        GlassHelper.setCachedEnabled(true)
        assertTrue(GlassHelper.isLiquidGlassEnabled(null))

        GlassHelper.clearCache()
        assertTrue(GlassHelper.isLiquidGlassEnabled(null))
    }

    @Test
    fun resolveTier_mapsApiAndTvConstraints() {
        assertEquals(
            GlassHelper.GlassTier.OFF,
            GlassHelper.resolveTier(enabled = false, sdkInt = Build.VERSION_CODES.TIRAMISU, isTvLayout = false),
        )
        assertEquals(
            GlassHelper.GlassTier.TV_AURORA,
            GlassHelper.resolveTier(enabled = true, sdkInt = Build.VERSION_CODES.TIRAMISU, isTvLayout = true),
        )
        assertEquals(
            GlassHelper.GlassTier.FROSTED_LEGACY,
            GlassHelper.resolveTier(enabled = true, sdkInt = Build.VERSION_CODES.M, isTvLayout = false),
        )
        assertEquals(
            GlassHelper.GlassTier.FROSTED_LEGACY,
            GlassHelper.resolveTier(enabled = true, sdkInt = Build.VERSION_CODES.R, isTvLayout = false),
        )
        assertEquals(
            GlassHelper.GlassTier.FROSTED_GPU,
            GlassHelper.resolveTier(enabled = true, sdkInt = Build.VERSION_CODES.S, isTvLayout = false),
        )
        assertEquals(
            GlassHelper.GlassTier.FROSTED_GPU,
            GlassHelper.resolveTier(enabled = true, sdkInt = Build.VERSION_CODES.S_V2, isTvLayout = false),
        )
        assertEquals(
            GlassHelper.GlassTier.LIQUID_HYBRID,
            GlassHelper.resolveTier(enabled = true, sdkInt = Build.VERSION_CODES.TIRAMISU, isTvLayout = false),
        )
        assertEquals(
            GlassHelper.GlassTier.LIQUID_HYBRID,
            GlassHelper.resolveTier(enabled = true, sdkInt = 36, isTvLayout = false),
        )
    }

    @Test
    fun quantizeBlurRadius_snapsToHalfStepsAndZeroThreshold() {
        assertEquals(0f, GlassHelper.quantizeBlurRadius(0f), 0.001f)
        assertEquals(0f, GlassHelper.quantizeBlurRadius(0.5f), 0.001f)
        assertEquals(0.5f, GlassHelper.quantizeBlurRadius(0.6f), 0.001f)
        assertEquals(1.5f, GlassHelper.quantizeBlurRadius(1.3f), 0.001f)
        assertEquals(12.0f, GlassHelper.quantizeBlurRadius(12.2f), 0.001f)
        assertEquals(24.0f, GlassHelper.quantizeBlurRadius(24.0f), 0.001f)
    }

    @Test
    fun tabFractionForIndex_computesMidpointsAndClampsBounds() {
        assertEquals(0.1f, LiquidGlassNavBar.tabFractionForIndex(0, 5), 0.001f)
        assertEquals(0.5f, LiquidGlassNavBar.tabFractionForIndex(2, 5), 0.001f)
        assertEquals(0.9f, LiquidGlassNavBar.tabFractionForIndex(4, 5), 0.001f)
        assertEquals(0.1f, LiquidGlassNavBar.tabFractionForIndex(-2, 5), 0.001f)
        assertEquals(0.9f, LiquidGlassNavBar.tabFractionForIndex(99, 5), 0.001f)
        assertEquals(0.5f, LiquidGlassNavBar.tabFractionForIndex(0, 0), 0.001f)
    }

    @Test
    fun resolveBackdropPipeline_selectsOptimalHardwareAndFallbackPaths() {
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.DISABLED,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = false,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isHardwareAccelerated = true,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.GPU_LIQUID_RENDER_NODE,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isHardwareAccelerated = true,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.GPU_FROSTED_RENDER_NODE,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isHardwareAccelerated = true,
                shaderFailed = true,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.GPU_FROSTED_RENDER_NODE,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.S,
                isHardwareAccelerated = true,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.CPU_FROSTED_BITMAP,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isHardwareAccelerated = true,
                renderNodeFailed = true,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.CPU_FROSTED_BITMAP,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isHardwareAccelerated = false,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.CPU_FROSTED_BITMAP,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.R,
                isHardwareAccelerated = true,
            ),
        )
        assertEquals(
            LiquidGlassNavBar.BackdropPipeline.CPU_FROSTED_BITMAP,
            LiquidGlassNavBar.resolveBackdropPipeline(
                glassEnabled = true,
                sdkInt = Build.VERSION_CODES.M,
                isHardwareAccelerated = true,
            ),
        )
    }

    @Test
    fun calculateBlurProgress_zeroScroll_returnsZero() {
        val radius = GlassHelper.calculateBlurProgress(0, maxScroll = 400, maxRadius = 24f)
        assertEquals(0f, radius, 0.001f)
    }

    @Test
    fun calculateBlurProgress_halfScroll_returnsHalfRadius() {
        val radius = GlassHelper.calculateBlurProgress(200, maxScroll = 400, maxRadius = 24f)
        assertEquals(12f, radius, 0.001f)
    }

    @Test
    fun calculateBlurProgress_maxScroll_clampsToMaxRadius() {
        val radius = GlassHelper.calculateBlurProgress(400, maxScroll = 400, maxRadius = 24f)
        assertEquals(24f, radius, 0.001f)

        // Overscroll must remain clamped to 24f
        val overscrollRadius = GlassHelper.calculateBlurProgress(1000, maxScroll = 400, maxRadius = 24f)
        assertEquals(24f, overscrollRadius, 0.001f)
    }

    @Test
    fun calculateBlurProgress_negativeScroll_clampsToZero() {
        val radius = GlassHelper.calculateBlurProgress(-50, maxScroll = 400, maxRadius = 24f)
        assertEquals(0f, radius, 0.001f)
    }

    @Test
    fun calculateBlurProgress_zeroMaxScroll_doesNotDivideByZero() {
        val radius = GlassHelper.calculateBlurProgress(100, maxScroll = 0, maxRadius = 24f)
        // Coerced to at least 1, so 100 / 1 -> clamped to 1f -> 24f
        assertEquals(24f, radius, 0.001f)
    }

    @Test
    fun resolveDialogDrawableRes_respectsGlassToggleAndLightTheme() {
        assertEquals(
            R.drawable.rounded_dialog,
            GlassHelper.resolveDialogDrawableRes(enabled = false, isLightTheme = false),
        )
        assertEquals(
            R.drawable.rounded_dialog,
            GlassHelper.resolveDialogDrawableRes(enabled = false, isLightTheme = true),
        )
        assertEquals(
            R.drawable.liquid_glass_dialog_bg_light,
            GlassHelper.resolveDialogDrawableRes(enabled = true, isLightTheme = true),
        )
        assertEquals(
            R.drawable.liquid_glass_dialog_bg,
            GlassHelper.resolveDialogDrawableRes(enabled = true, isLightTheme = false),
        )
    }

    @Test
    fun applyPosterScrollBlur_nullView_handlesSafelyWithoutException() {
        GlassHelper.applyPosterScrollBlur(null, 100)
    }

    @Test
    fun applyAmbientAuroraGlow_nullInputs_handlesSafelyWithoutException() {
        GlassHelper.applyAmbientAuroraGlow(null, null)
    }

    @Test
    fun applyTvFocusState_nullView_handlesSafelyWithoutException() {
        GlassHelper.applyTvFocusState(null, true)
    }

    @Test
    fun applyDialogBackdropBlur_nullInputs_handlesSafelyWithoutException() {
        GlassHelper.applyDialogBackdropBlur(null)
        GlassHelper.applyWindowBlur(null)
    }

    @Test
    fun resolveDockPalette_adaptsContrastForLightAndDarkThemes() {
        val dark = LiquidGlassNavBar.resolveDockPalette(isLightTheme = false)
        val light = LiquidGlassNavBar.resolveDockPalette(isLightTheme = true)

        assertTrue(dark.tintR < 0.2f && dark.tintB < 0.3f)
        assertEquals(0.34f, dark.tintAlpha, 0.001f)
        assertEquals(0xFFFFFFFF.toInt(), dark.activeIconColor)
        assertEquals(0x99FFFFFF.toInt(), dark.inactiveIconColor)
        assertEquals(0x22FFFFFF, dark.activeIndicatorColor)
        assertEquals(0x1AFFFFFF, dark.rippleColor)

        assertTrue(light.tintR > 0.9f && light.tintG > 0.9f && light.tintB > 0.9f)
        assertEquals(0.66f, light.tintAlpha, 0.001f)
        assertEquals(0xFF111318.toInt(), light.activeIconColor)
        assertEquals(0x8A111318.toInt(), light.inactiveIconColor)
        assertEquals(0x18111318, light.activeIndicatorColor)
        assertEquals(0x14111318, light.rippleColor)
        assertTrue(light.inactiveIconColor != dark.inactiveIconColor)
    }

    @Test
    fun liquidGlassConfig_defaultsMatchInstaZenConstantsAndPresetsMatch() {
        val def = LiquidGlassConfig()
        assertEquals(60, def.rimIntensity)
        assertEquals(25, def.saturationBoost)
        assertEquals(60, def.shadowDepth)
        assertEquals(25, def.jellyStretch)
        assertTrue(LiquidGlassPreset.LIQUID_CLEAR.matches(def))

        for (preset in LiquidGlassPreset.entries) {
            val cfg = preset.toConfig()
            assertTrue(preset.matches(cfg))
            assertTrue(cfg.blurRadius in 4..36)
            assertTrue(cfg.tintOpacity in 5..85)
            assertTrue(cfg.cornerRadiusPct in 35..100)
        }
        assertFalse(LiquidGlassPreset.IOS_FROSTED.toConfig().useShaderEngine)
        assertTrue(LiquidGlassPreset.VIBRANT_PRISM.toConfig().chromaticAberration > def.chromaticAberration)
    }

    @Test
    fun liquidPillPhysics_convergesToTargetAndInflatesOnPress() {
        val physics = LiquidPillPhysics()
        physics.configure(wobbleEnabled = true, stretchPct = 25)
        physics.snapTo(100f)
        assertEquals(100f, physics.x, 0.001f)
        assertFalse(physics.moving())

        physics.press()
        for (i in 0 until 20) {
            physics.step(0.016f)
        }
        assertTrue(physics.pressClamped() > 0.7f)
        assertTrue(physics.sx > 1f)

        physics.setTarget(420f)
        var stillMoving = true
        for (i in 0 until 120) {
            stillMoving = physics.step(0.016f)
            if (!stillMoving) break
        }
        assertEquals(420f, physics.x, 1.0f)

        physics.release()
        for (i in 0 until 80) {
            physics.step(0.016f)
        }
        assertEquals(0f, physics.pressClamped(), 0.05f)
        assertEquals(1f, physics.sx, 0.05f)
    }

    @Test
    fun liquidPillPhysics_clampsLargeDeltaTimeAndHonorsWobbleOff() {
        val physics = LiquidPillPhysics()
        physics.configure(wobbleEnabled = false, stretchPct = 0)
        physics.snapTo(50f)
        physics.setTarget(300f)
        // Huge dt must clamp to 0.033s cleanly without exploding NaN or diverging past 2x target span
        val moving = physics.step(5.0f)
        assertTrue(physics.x.isFinite())
        assertTrue(physics.x > 50f && physics.x < 500f)
        assertTrue(moving || kotlin.math.abs(physics.x - 300f) < 1f)
    }

    @Test
    fun glassHelper_attachDialogHostBlur_nullSafeAndRefCountZero() {
        GlassHelper.attachDialogHostBlur(null)
        GlassHelper.suspendDialogHostBlur(null)
        GlassHelper.resumeDialogHostBlur(null)
        GlassHelper.clearHostBlur(null)
        assertEquals(0, GlassHelper.activeHostBlurCount(null))
    }

    @Test
    fun dialogBlurController_releasesOnHideAndDoesNotDoubleReleaseOnDismiss() {
        var refCount = 0
        val controller = GlassHelper.DialogBlurController(
            onAcquire = { refCount++ },
            onRelease = { refCount-- },
        )

        // Show dialog -> acquired once
        controller.sync(shouldBlur = true)
        assertEquals(1, refCount)
        assertTrue(controller.isAcquired)

        // Repeated layout pass while visible -> idempotent
        controller.sync(shouldBlur = true)
        assertEquals(1, refCount)

        // ownHide() -> releases immediately even while still attached
        controller.sync(shouldBlur = false)
        assertEquals(0, refCount)
        assertFalse(controller.isAcquired)

        // Later dismiss / detach -> must NOT decrement below zero
        controller.release()
        assertEquals(0, refCount)
    }

    @Test
    fun dialogBlurController_reacquiresOnOwnShowAndHandlesOverlappingDialogs() {
        var refCount = 0
        val dialog1 = GlassHelper.DialogBlurController(
            onAcquire = { refCount++ },
            onRelease = { refCount-- },
        )
        val dialog2 = GlassHelper.DialogBlurController(
            onAcquire = { refCount++ },
            onRelease = { refCount-- },
        )

        dialog1.sync(shouldBlur = true)
        dialog2.sync(shouldBlur = true)
        assertEquals(2, refCount)

        // Hide dialog 1 -> dialog 2 still keeps blur active
        dialog1.sync(shouldBlur = false)
        assertEquals(1, refCount)

        // Show dialog 1 again via ownShow -> re-acquires cleanly
        dialog1.sync(shouldBlur = true)
        assertEquals(2, refCount)

        // Dismiss both -> refCount cleanly returns to 0
        dialog1.release()
        dialog2.release()
        assertEquals(0, refCount)
    }
}
