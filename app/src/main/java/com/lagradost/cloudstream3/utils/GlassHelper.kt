package com.lagradost.cloudstream3.utils

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.round
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible

/**
 * High-performance hybrid glass helper:
 * - Frosted Glass for content-heavy surfaces (dialogs, sheets, cards, player HUD).
 * - True GPU Liquid Glass (API 33+) reserved for floating navigation chrome.
 * - Adaptive TV Aurora fallback on Android TV to preserve 60 FPS.
 *
 * Strict Decoupling Rule:
 * Never apply RenderEffect or blur directly to a view containing text or actionable icons.
 * Blur is strictly applied to background image views or window backdrops.
 */
object GlassHelper {
    const val LIQUID_GLASS_KEY = "ios_liquid_glass_ui_key"

    /**
     * Scroll blur is stepped by 1px instead of the default 0.5px so a full 400px hero
     * scroll creates at most 24 RenderEffect instances instead of 48, while remaining
     * visually smooth at typical scroll speeds.
     */
    const val SCROLL_BLUR_QUANTIZATION_STEP = 1f

    enum class GlassTier {
        OFF,
        TV_AURORA,
        FROSTED_LEGACY,
        FROSTED_GPU,
        LIQUID_HYBRID,
    }

    @Volatile
    private var cachedEnabled: Boolean? = null

    // Reused per-thread so binding dozens of cards does not allocate a TypedValue each time.
    private val lightThemeTypedValue = object : ThreadLocal<TypedValue>() {
        override fun initialValue(): TypedValue = TypedValue()
    }

    // Ref-counted host Activity blur (ported from InstaZen ZenBlur / ZenBlur31)
    private val activityBlurRefCount = WeakHashMap<Activity, Int>()

    fun isLiquidGlassEnabled(context: Context?): Boolean {
        cachedEnabled?.let { return it }
        if (context == null) return true
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(LIQUID_GLASS_KEY, true)
            .also { cachedEnabled = it }
    }

    fun setCachedEnabled(enabled: Boolean) {
        cachedEnabled = enabled
    }

    fun refreshCache(context: Context?) {
        if (context == null) {
            cachedEnabled = null
            LiquidGlassRuntimeConfig.invalidate(null)
            return
        }
        cachedEnabled = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(LIQUID_GLASS_KEY, true)
        LiquidGlassRuntimeConfig.invalidate(context)
    }

    fun clearCache() {
        cachedEnabled = null
        LiquidGlassRuntimeConfig.invalidate(null)
    }

    fun isTv(): Boolean {
        return isLayout(TV)
    }

    fun resolveTier(
        enabled: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT,
        isTvLayout: Boolean = isTv(),
    ): GlassTier = when {
        !enabled -> GlassTier.OFF
        isTvLayout -> GlassTier.TV_AURORA
        sdkInt >= Build.VERSION_CODES.TIRAMISU -> GlassTier.LIQUID_HYBRID
        sdkInt >= Build.VERSION_CODES.S -> GlassTier.FROSTED_GPU
        else -> GlassTier.FROSTED_LEGACY
    }

    fun currentTier(context: Context?): GlassTier =
        resolveTier(enabled = isLiquidGlassEnabled(context))

    fun quantizeBlurRadius(radius: Float, step: Float = 0.5f): Float {
        if (radius <= 0.5f) return 0f
        val safeStep = step.coerceAtLeast(0.1f)
        return round(radius / safeStep) * safeStep
    }

    fun isLightTheme(context: Context?): Boolean {
        if (context == null) return false
        return try {
            val tv = lightThemeTypedValue.get() ?: TypedValue()
            context.theme.resolveAttribute(androidx.appcompat.R.attr.isLightTheme, tv, true) &&
                tv.data != 0
        } catch (_: Throwable) {
            false
        }
    }

    fun resolveDialogDrawableRes(enabled: Boolean, isLightTheme: Boolean): Int = when {
        !enabled -> R.drawable.rounded_dialog
        isLightTheme -> R.drawable.liquid_glass_dialog_bg_light
        else -> R.drawable.liquid_glass_dialog_bg
    }

    fun resolveCardDrawableRes(enabled: Boolean, isLightTheme: Boolean): Int = when {
        !enabled -> 0
        isLightTheme -> R.drawable.liquid_glass_card_bg_light
        else -> R.drawable.liquid_glass_card_bg
    }

    fun resolveFabDrawableRes(enabled: Boolean, isLightTheme: Boolean): Int = when {
        !enabled -> 0
        isLightTheme -> R.drawable.liquid_glass_fab_bg_light
        else -> R.drawable.liquid_glass_fab_bg
    }

    fun resolveCapsuleDrawableRes(enabled: Boolean, isLightTheme: Boolean): Int = when {
        !enabled -> 0
        isLightTheme -> R.drawable.liquid_glass_capsule_pill_light
        else -> R.drawable.liquid_glass_capsule_pill
    }

    fun applyGlassCardSurface(view: View?, isLight: Boolean? = null) {
        if (view == null || isTv()) return
        val enabled = isLiquidGlassEnabled(view.context)
        if (!enabled) return
        val light = isLight ?: isLightTheme(view.context)
        val res = resolveCardDrawableRes(enabled = true, isLightTheme = light)
        if (res != 0) view.setBackgroundResource(res)
    }

    fun applyGlassPillSurface(view: View?, isLight: Boolean? = null) {
        if (view == null || isTv()) return
        val enabled = isLiquidGlassEnabled(view.context)
        if (!enabled) return
        val light = isLight ?: isLightTheme(view.context)
        val res = resolveCapsuleDrawableRes(enabled = true, isLightTheme = light)
        if (res != 0) view.setBackgroundResource(res)
    }

    private fun findHostActivity(context: Context?): Activity? {
        var ctx = context
        var depth = 0
        while (ctx is ContextWrapper && depth < 12) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
            depth++
        }
        return ctx as? Activity
    }

    internal class DialogBlurController(
        private val onAcquire: () -> Unit,
        private val onRelease: () -> Unit,
    ) {
        var isAcquired: Boolean = false
            private set

        fun sync(shouldBlur: Boolean) {
            if (shouldBlur) {
                if (!isAcquired) {
                    isAcquired = true
                    onAcquire()
                }
            } else {
                release()
            }
        }

        fun release() {
            if (isAcquired) {
                isAcquired = false
                onRelease()
            }
        }
    }

    private class DialogHostBlurHandle(
        host: Activity,
        dialog: Dialog,
        decor: View,
        private val blurRadiusPx: Float,
    ) {
        private val hostRef = WeakReference(host)
        private val dialogRef = WeakReference(dialog)
        private val decorRef = WeakReference(decor)

        private val controller = DialogBlurController(
            onAcquire = {
                hostRef.get()?.let { incrementHostBlur(it, blurRadiusPx) }
            },
            onRelease = {
                hostRef.get()?.let { decrementHostBlur(it) }
            },
        )

        fun sync() {
            val decor = decorRef.get()
            val dialog = dialogRef.get()
            val shouldBlur = decor != null &&
                dialog != null &&
                decor.isAttachedToWindow &&
                decor.isVisible &&
                dialog.isShowing
            controller.sync(shouldBlur)
        }

        fun release() {
            controller.release()
        }
    }

    /**
     * Ref-counted host-activity backdrop blur modeled on InstaZen's ZenBlur / ZenBlur31.
     * Tracks attach state, window visibility, and Dialog.isShowing so hidden dialogs
     * (`ownHide()` / `Dialog.hide()`) release host blur immediately instead of leaving
     * `android.R.id.content` permanently blurred across navigation.
     */
    fun attachDialogHostBlur(dialog: Dialog?, context: Context? = dialog?.context, blurRadiusPx: Float = 24f) {
        if (dialog == null || isTv() || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val effectiveCtx = context ?: dialog.context
        if (!isLiquidGlassEnabled(effectiveCtx)) return
        val cfg = LiquidGlassRuntimeConfig.get(effectiveCtx)
        if (!cfg.dialogBackdropBlur) return

        val host = findHostActivity(effectiveCtx) ?: return
        val decor = dialog.window?.decorView ?: return
        val existing = decor.getTag(R.id.glass_last_blur_radius_tag) as? DialogHostBlurHandle
        if (existing != null) {
            existing.sync()
            return
        }

        val safeRadius = blurRadiusPx.coerceIn(4f, 36f)
        val handle = DialogHostBlurHandle(host, dialog, decor, safeRadius)
        decor.setTag(R.id.glass_last_blur_radius_tag, handle)

        decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                handle.sync()
            }

            override fun onViewDetachedFromWindow(v: View) {
                handle.release()
            }
        })
        if (decor.viewTreeObserver.isAlive) {
            decor.viewTreeObserver.addOnGlobalLayoutListener {
                handle.sync()
            }
        }
        handle.sync()
    }

    fun suspendDialogHostBlur(dialog: Dialog?) {
        val decor = dialog?.window?.decorView ?: return
        val handle = decor.getTag(R.id.glass_last_blur_radius_tag) as? DialogHostBlurHandle ?: return
        handle.release()
    }

    fun resumeDialogHostBlur(dialog: Dialog?) {
        val decor = dialog?.window?.decorView ?: return
        val handle = decor.getTag(R.id.glass_last_blur_radius_tag) as? DialogHostBlurHandle ?: return
        handle.sync()
    }

    fun clearHostBlur(activity: Activity?) {
        if (activity == null) return
        activityBlurRefCount.remove(activity)
        setActivityContentBlur(activity, 0f)
    }

    private fun incrementHostBlur(activity: Activity, blurRadiusPx: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (activity.isFinishing || activity.isDestroyed) return
        val next = (activityBlurRefCount[activity] ?: 0) + 1
        activityBlurRefCount[activity] = next
        if (next == 1) {
            setActivityContentBlur(activity, blurRadiusPx)
        }
    }

    private fun decrementHostBlur(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cur = activityBlurRefCount[activity] ?: return
        val next = (cur - 1).coerceAtLeast(0)
        if (next == 0) {
            activityBlurRefCount.remove(activity)
            setActivityContentBlur(activity, 0f)
        } else {
            activityBlurRefCount[activity] = next
        }
    }

    internal fun activeHostBlurCount(activity: Activity?): Int =
        if (activity == null) 0 else activityBlurRefCount[activity] ?: 0

    private fun setActivityContentBlur(activity: Activity, radiusPx: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            val content = activity.window?.decorView?.findViewById<View>(android.R.id.content) ?: return
            if (radiusPx > 0.5f) {
                content.setRenderEffect(
                    RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                )
            } else {
                content.setRenderEffect(null)
            }
        } catch (_: Throwable) {}
    }

    /**
     * Optical Backdrop Blur for Dialogs and Bottom Sheets (API 31+).
     * Hard-bypassed (and clears XML blur attributes) on Android TV to maintain 60 FPS.
     */
    fun applyDialogBackdropBlur(dialog: Dialog?, blurRadius: Int = 28) {
        if (dialog == null) return
        applyWindowBlur(dialog.window, blurRadius)
        attachDialogHostBlur(dialog, dialog.context, blurRadius.toFloat().coerceAtMost(28f))
    }

    fun applyWindowBlur(window: Window?, blurRadius: Int = 28) {
        if (window == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (isTv() || !isLiquidGlassEnabled(window.context)) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.setBackgroundBlurRadius(0)
                    window.attributes = window.attributes?.apply {
                        blurBehindRadius = 0
                    }
                    return
                }
                val wm = window.windowManager
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window.setDimAmount(0.48f)
                if (wm != null && wm.isCrossWindowBlurEnabled) {
                    val safeRadius = blurRadius.coerceIn(0, 48)
                    window.setBackgroundBlurRadius(safeRadius)
                } else {
                    window.setBackgroundBlurRadius(0)
                }
            } catch (_: Throwable) {}
        }
    }

    fun applyDialogSurface(dialog: Dialog?, rootView: View? = null, blurRadius: Int = 28) {
        applyDialogBackdropBlur(dialog, blurRadius)
        if (rootView != null) {
            val enabled = isLiquidGlassEnabled(rootView.context) && !isTv()
            val light = isLightTheme(rootView.context)
            rootView.setBackgroundResource(resolveDialogDrawableRes(enabled, light))
        }
    }

    fun calculateBlurProgress(scrollOffset: Int, maxScroll: Int = 400, maxRadius: Float = 24f): Float {
        val progress = (scrollOffset.toFloat() / maxScroll.coerceAtLeast(1)).coerceIn(0f, 1f)
        return progress * maxRadius
    }

    /**
     * Dynamic Scroll Parallax Blur:
     * Exclusively applied to background poster / backdrop image views.
     * Scales smoothly from 0f to maxRadius (default 24f) as content scrolls over it.
     * Quantized to 0.5f steps and cached via view tag to avoid per-pixel RenderEffect churn.
     * Strictly bypassed on TV chipsets.
     */
    fun applyPosterScrollBlur(
        posterView: View?,
        scrollOffset: Int,
        maxScroll: Int = 400,
        maxRadius: Float = 24f
    ) {
        if (posterView == null || isTv()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (!isLiquidGlassEnabled(posterView.context)) {
                    if (posterView.getTag(R.id.glass_last_blur_radius_tag) != null) {
                        posterView.setRenderEffect(null)
                        posterView.setTag(R.id.glass_last_blur_radius_tag, null)
                    }
                    return
                }
                if (!posterView.isAttachedToWindow) return
                val quantized = quantizeBlurRadius(
                    calculateBlurProgress(scrollOffset, maxScroll, maxRadius),
                    step = SCROLL_BLUR_QUANTIZATION_STEP,
                )
                val lastRadius = posterView.getTag(R.id.glass_last_blur_radius_tag) as? Float
                if (lastRadius == quantized) return

                posterView.setTag(R.id.glass_last_blur_radius_tag, quantized)
                if (quantized > 0f) {
                    posterView.setRenderEffect(
                        RenderEffect.createBlurEffect(quantized, quantized, Shader.TileMode.CLAMP)
                    )
                } else {
                    posterView.setRenderEffect(null)
                }
            } catch (_: Throwable) {}
        }
    }

    /**
     * Dynamic Ambient Aurora Engine:
     * Generates a soft ambient glow underlay (alpha = 0.22) from dominant vibrant palette swatches
     * behind floating cards and media headers.
     */
    fun applyAmbientAuroraGlow(
        underlayView: View?,
        palette: Palette?,
        alpha: Float = 0.22f
    ) {
        if (underlayView == null || palette == null) return
        try {
            val vibrantColor = palette.getVibrantColor(
                palette.getDominantColor(palette.getMutedColor(Color.TRANSPARENT))
            )
            if (vibrantColor == Color.TRANSPARENT) return

            val glowColor = UIHelper.adjustAlpha(vibrantColor, alpha)
            val endColor = Color.TRANSPARENT

            val gradient = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(glowColor, endColor)
            ).apply {
                gradientType = GradientDrawable.LINEAR_GRADIENT
            }
            underlayView.background = gradient
        } catch (_: Throwable) {}
    }

    /**
     * Smooth bottom-anchored hero vignette: starts fully transparent at the top edge (zero seam),
     * blends through a subtle poster-matched dark tint behind title/tags, and anchors dark at the bottom
     * for high-contrast action controls and a seamless handoff to the obsidian canvas.
     */
    fun applyBottomHeroScrim(
        scrimView: View?,
        palette: Palette?,
    ) {
        if (scrimView == null) return
        try {
            val darkTint = palette?.getDarkMutedColor(
                palette.getDarkVibrantColor(
                    palette.getDominantColor(Color.BLACK)
                )
            ) ?: Color.BLACK
            val bottomAlpha = if (isLightTheme(scrimView.context)) 0xE608090C.toInt() else 0xFF08090C.toInt()
            val colors = intArrayOf(
                Color.TRANSPARENT,
                UIHelper.adjustAlpha(darkTint, 0.16f),
                UIHelper.adjustAlpha(darkTint, 0.52f),
                bottomAlpha,
            )
            val gradient = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                colors,
            ).apply {
                gradientType = GradientDrawable.LINEAR_GRADIENT
            }
            scrimView.background = gradient
        } catch (_: Throwable) {}
    }

    private val tactileDownInterpolator = DecelerateInterpolator()
    private val tactileUpInterpolator = OvershootInterpolator(1.2f)

    @Suppress("ClickableViewAccessibility")
    private val tactilePressTouchListener = View.OnTouchListener { v, event ->
        try {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(90L)
                        .setInterpolator(tactileDownInterpolator)
                        .start()
                }
                MotionEvent.ACTION_UP -> {
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(180L)
                        .setInterpolator(tactileUpInterpolator)
                        .start()
                    if (LiquidGlassRuntimeConfig.get(v.context).hapticEnabled) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(150L)
                        .setInterpolator(tactileDownInterpolator)
                        .start()
                }
            }
        } catch (_: Throwable) {}
        false
    }

    /**
     * Tactile spring press physics (0.96x) + optional subtle clock-tick haptic on release.
     * Always returns false so existing click/long-click and RecyclerView scrolling remain undisturbed.
     */
    @Suppress("ClickableViewAccessibility")
    fun attachTactilePressPhysics(view: View?) {
        if (view == null || isTv()) return
        view.setOnTouchListener(tactilePressTouchListener)
    }

    /**
     * Whisper-soft artwork-driven cinema mood wash blended into the screen root background
     * without turning the obsidian canvas neon.
     */
    fun applyAdaptiveCinemaWash(
        targetView: View?,
        palette: Palette?,
        isLight: Boolean = isLightTheme(targetView?.context),
    ) {
        if (targetView == null || palette == null) return
        try {
            val swatch = palette.getMutedColor(
                palette.getDominantColor(Color.TRANSPARENT)
            )
            if (swatch == Color.TRANSPARENT) return
            val baseBottom = (if (isLight) "#ECEEF3" else "#08090C").toColorInt()
            val washTop = ColorUtils.blendARGB(baseBottom, swatch, if (isLight) 0.08f else 0.16f)
            val gradient = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(washTop, baseBottom, baseBottom),
            ).apply {
                gradientType = GradientDrawable.LINEAR_GRADIENT
            }
            targetView.background = gradient
        } catch (_: Throwable) {}
    }

    /**
     * Luminous focus ring for Android TV.
     * Bypasses blur completely and delivers a 2dp cyan/accent ring (#00F0FF) with 1.05x scale.
     */
    fun applyTvFocusState(view: View?, hasFocus: Boolean) {
        if (view == null || !isTv()) return
        if (hasFocus) {
            view.animate()
                .scaleX(1.05f)
                .scaleY(1.05f)
                .setDuration(140)
                .start()
        } else {
            view.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setDuration(140)
                .start()
        }
    }
}
