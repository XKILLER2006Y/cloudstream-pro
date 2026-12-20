package com.lagradost.cloudstream3.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.LiquidGlassRuntimeConfig
import com.lagradost.cloudstream4.theme.LiquidGlassConfig
import kotlin.math.abs
import kotlin.math.min
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.core.graphics.withSave
import androidx.core.graphics.withClip
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible

class LiquidGlassNavBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr), LiquidGlassRuntimeConfig.Listener {

    enum class BackdropPipeline {
        DISABLED,
        GPU_LIQUID_RENDER_NODE,
        GPU_FROSTED_RENDER_NODE,
        CPU_FROSTED_BITMAP,
    }

    private val density = context.resources.displayMetrics.density
    private val defaultElevation = elevation
    private val windowBgColor: Int = resolveWindowBgColor(context)
    private val isLightTheme: Boolean = GlassHelper.isLightTheme(context)
    private val dockPalette: DockPalette = resolveDockPalette(isLightTheme)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var config: LiquidGlassConfig = LiquidGlassRuntimeConfig.get(context)

    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dockPalette.tintPaintColor
        style = Paint.Style.FILL
    }

    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }

    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }

    private val fallbackGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dockPalette.fallbackGlassColor
        style = Paint.Style.FILL
    }

    // Classic / fallback interactive floating pill lens paints
    private val lensFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val lensRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val lensSpecPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Pre-allocated geometry (Zero allocation in dispatchDraw)
    private val glassRect = RectF()
    private val specularRect = RectF()
    private val outerBorderRect = RectF()
    private val innerRimRect = RectF()
    private val lensRect = RectF()
    private val lensSpecRect = RectF()
    private val pillPath = Path()
    private var cornerRadius = 0f
    private var outerRadius = 0f
    private var innerRadius = 0f

    // Pre-allocated location arrays for CPU fallback
    private val myLoc = IntArray(2)
    private val parentLoc = IntArray(2)

    private var glassEnabled: Boolean = !GlassHelper.isTv() && config.enabled
    private var isPreDrawRegistered = false
    private var shaderFailed = false
    private var renderNodeFailed = false

    // InstaZen PillPhysics + Choreographer loop
    private val pillPhysics = LiquidPillPhysics().apply {
        configure(config)
    }
    private var tabCount: Int = 5
    private var activeTabIndex: Int = 0
    private var lastFrameNs: Long = 0L
    private var frameQueued: Boolean = false

    // Interactive touch/scrubbing state
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var isScrubbing: Boolean = false
    private var scrubTabIndex: Int = -1
    var onTabScrubSelected: ((Int) -> Unit)? = null

    private val choreographerCallback = Choreographer.FrameCallback { frameTimeNanos ->
        frameQueued = false
        val dt = if (lastFrameNs == 0L) 0.016f else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f)
        lastFrameNs = frameTimeNanos
        val stillMoving = pillPhysics.step(dt)
        refreshShaderAndRedraw()
        if (stillMoving && isAttachedToWindow && glassEnabled) {
            queuePhysicsFrame()
        } else {
            lastFrameNs = 0L
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class HardwareBackdropHolder {
        val renderNode = RenderNode("LiquidGlassNavBarBackdrop")
        var baseEffect: RenderEffect? = null
        var baseBlurRadiusPx: Float = -1f
        var baseSatFactor: Float = -1f
        var hasRecordedFrame: Boolean = false

        fun ensureBaseEffect(radiusPx: Float, satFactor: Float): RenderEffect {
            val safeRadius = radiusPx.coerceAtLeast(1f)
            val safeSat = satFactor.coerceIn(1f, 2f)
            val existing = baseEffect
            if (existing != null && abs(baseBlurRadiusPx - safeRadius) < 0.1f && abs(baseSatFactor - safeSat) < 0.01f) {
                return existing
            }
            val blur = RenderEffect.createBlurEffect(safeRadius, safeRadius, Shader.TileMode.CLAMP)
            val effect = if (safeSat > 1.01f) {
                val cm = ColorMatrix().apply { setSaturation(safeSat) }
                val satEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm))
                RenderEffect.createChainEffect(blur, satEffect)
            } else {
                blur
            }
            baseEffect = effect
            baseBlurRadiusPx = safeRadius
            baseSatFactor = safeSat
            return effect
        }

        fun discard() {
            renderNode.discardDisplayList()
            hasRecordedFrame = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class LiquidShaderHolder {
        val runtimeShader = RuntimeShader(LIQUID_GLASS_AGSL)

        fun buildChainedEffect(
            width: Float,
            height: Float,
            cornerRadius: Float,
            lensCx: Float,
            lensCy: Float,
            lensHx: Float,
            lensHy: Float,
            lensStrength: Float,
            palette: DockPalette,
            config: LiquidGlassConfig,
            isLightTheme: Boolean,
            baseEffect: RenderEffect,
        ): RenderEffect {
            runtimeShader.setFloatUniform("resolution", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
            runtimeShader.setFloatUniform("cornerRadius", cornerRadius.coerceAtLeast(1f))
            runtimeShader.setFloatUniform("lensCenter", lensCx, lensCy)
            runtimeShader.setFloatUniform("lensHalfSize", lensHx.coerceAtLeast(8f), lensHy.coerceAtLeast(8f))
            runtimeShader.setFloatUniform("lensStrength", lensStrength.coerceIn(0f, 1.35f))
            runtimeShader.setFloatUniform("refAmount", config.refractionAmountNormalized())
            runtimeShader.setFloatUniform("refHeight", config.refractionDepthNormalized())
            runtimeShader.setFloatUniform("chroma", config.chromaticNormalized())
            runtimeShader.setFloatUniform("rimIntensity", config.rimNormalized())
            runtimeShader.setFloatUniform("shadowDepth", config.shadowNormalized())
            runtimeShader.setFloatUniform("tintColor", palette.tintR, palette.tintG, palette.tintB)
            val dynamicTintAlpha = if (isLightTheme) {
                (config.tintAlphaNormalized() + 0.36f).coerceIn(0.60f, 0.90f)
            } else {
                (config.tintAlphaNormalized() + 0.18f).coerceIn(0.42f, 0.84f)
            }
            runtimeShader.setFloatUniform("tintAlpha", dynamicTintAlpha)
            runtimeShader.setFloatUniform("isLight", if (isLightTheme) 1f else 0f)
            val liquidEffect = RenderEffect.createRuntimeShaderEffect(runtimeShader, "backdrop")
            return RenderEffect.createChainEffect(liquidEffect, baseEffect)
        }
    }

    private var hardwareBackdropHolder: HardwareBackdropHolder? = null
    private var liquidShaderHolder: LiquidShaderHolder? = null

    // Legacy CPU fallback buffers (API < 31 or software canvas)
    private val cpuScaleFactor = 6f
    private var downscaleBitmap: Bitmap? = null
    private var downscaleCanvas: Canvas? = null
    private var blurredBitmap: Bitmap? = null
    private var pixelBuffer: IntArray? = null
    private var blurR: IntArray? = null
    private var blurG: IntArray? = null
    private var blurB: IntArray? = null
    private var blurA: IntArray? = null
    private var blurVmin: IntArray? = null

    private var isRenderingUnderlying = false
    private var isSelfInvalidating = false
    private var hasValidCpuBackdrop = false
    private var lastCaptureTime = 0L
    private var lastScrollChangeTime = 0L
    private var navFreezeUntilMs = 0L
    private val postSettleCaptureRunnable = Runnable {
        if (isAttachedToWindow && glassEnabled && !frameQueued) {
            lastCaptureTime = SystemClock.uptimeMillis()
            captureBackdrop(currentPipeline(isHardwareAccelerated))
        }
    }
    private val cpuScrollSettleRunnable = Runnable {
        if (isAttachedToWindow &&
            glassEnabled &&
            !frameQueued &&
            !isScrubbing &&
            SystemClock.uptimeMillis() >= navFreezeUntilMs
        ) {
            lastCaptureTime = SystemClock.uptimeMillis()
            captureBackdrop(BackdropPipeline.CPU_FROSTED_BITMAP)
        }
    }
    private val scrollChangedListener = ViewTreeObserver.OnScrollChangedListener {
        lastScrollChangeTime = SystemClock.uptimeMillis()
        if (currentPipeline(isHardwareAccelerated) == BackdropPipeline.CPU_FROSTED_BITMAP) {
            // The CPU fallback redraws the whole window into a bitmap and runs two box
            // blurs on the UI thread. Never do that mid-scroll; wait until scrolling settles.
            removeCallbacks(cpuScrollSettleRunnable)
            postDelayed(cpuScrollSettleRunnable, CPU_SCROLL_SETTLE_DELAY_MS)
        }
    }

    private val capsuleOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width
            val h = view.height
            if (w > 0 && h > 0) {
                val r = (h * 0.5f) * config.cornerScaleNormalized()
                outline.setRoundRect(0, 0, w, h, r)
            }
        }
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (isSelfInvalidating) {
            isSelfInvalidating = false
            return@OnPreDrawListener true
        }
        val pipeline = currentPipeline(isHardwareAccelerated)
        if (pipeline == BackdropPipeline.DISABLED) return@OnPreDrawListener true

        val now = SystemClock.uptimeMillis()
        if (frameQueued || isScrubbing || now < navFreezeUntilMs) {
            return@OnPreDrawListener true
        }

        val isCpuFallback = pipeline == BackdropPipeline.CPU_FROSTED_BITMAP
        if (isCpuFallback && now - lastScrollChangeTime < CPU_SCROLL_QUIET_MS) {
            return@OnPreDrawListener true
        }
        val intervalMs = if (isCpuFallback) CPU_CAPTURE_INTERVAL_MS else GPU_CAPTURE_INTERVAL_MS
        if (now - lastCaptureTime >= intervalMs && isShown && isVisible && alpha > 0.01f && width > 0 && height > 0) {
            lastCaptureTime = now
            captureBackdrop(pipeline)
        }
        true
    }

    init {
        setWillNotDraw(false)
        clipToOutline = false
        if (glassEnabled) {
            outlineProvider = capsuleOutlineProvider
        } else {
            elevation = 0f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hardwareBackdropHolder = HardwareBackdropHolder()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            initLiquidShader()
        }
        updateFallbackTintFromConfig()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun initLiquidShader() {
        try {
            liquidShaderHolder = LiquidShaderHolder()
        } catch (_: Throwable) {
            shaderFailed = true
            liquidShaderHolder = null
        }
    }

    private fun currentPipeline(hwAccelerated: Boolean): BackdropPipeline =
        resolveBackdropPipeline(
            glassEnabled = glassEnabled,
            sdkInt = Build.VERSION.SDK_INT,
            isHardwareAccelerated = hwAccelerated,
            shaderFailed = shaderFailed || !config.useShaderEngine,
            renderNodeFailed = renderNodeFailed,
        )

    private fun updateFallbackTintFromConfig() {
        val alphaByte = (config.tintAlphaNormalized() * 255f).toInt().coerceIn(24, 210)
        val base = dockPalette.tintPaintColor and 0x00FFFFFF
        tintPaint.color = (alphaByte shl 24) or base
        val rimAlpha = (config.rimNormalized() * 220f).toInt().coerceIn(40, 235)
        if (isLightTheme) {
            lensFillPaint.color = 0x16111318
            lensRimPaint.color = (rimAlpha shl 24) or 0xFFFFFF
            lensSpecPaint.color = 0x55FFFFFF
        } else {
            lensFillPaint.color = 0x24FFFFFF
            lensRimPaint.color = (rimAlpha shl 24) or 0xFFFFFF
            lensSpecPaint.color = 0x24FFFFFF
        }
    }

    override fun onLiquidGlassConfigChanged(config: LiquidGlassConfig) {
        this.config = config
        pillPhysics.configure(config)
        updateFallbackTintFromConfig()
        if (width > 0 && height > 0) {
            cornerRadius = (height * 0.5f) * config.cornerScaleNormalized()
            pillPath.reset()
            pillPath.addRoundRect(glassRect, cornerRadius, cornerRadius, Path.Direction.CW)
            invalidateOutline()
        }
        refreshShaderAndRedraw()
    }

    fun setGlassEnabled(enabled: Boolean) {
        val effective = enabled && !GlassHelper.isTv()
        if (glassEnabled == effective) return
        glassEnabled = effective

        if (!effective) {
            cancelPhysicsFrame()
            unregisterPreDrawListener()
            removeCallbacks(cpuScrollSettleRunnable)
            discardHardwareBackdrop()
            recycleCpuBitmaps()
            outlineProvider = ViewOutlineProvider.BACKGROUND
            elevation = 0f
            invalidate()
        } else {
            outlineProvider = capsuleOutlineProvider
            elevation = defaultElevation
            if (width > 0 && height > 0 && currentPipeline(isHardwareAccelerated) == BackdropPipeline.CPU_FROSTED_BITMAP) {
                allocateCpuBitmaps(width, height)
            }
            if (isAttachedToWindow) {
                registerPreDrawListener()
            }
            invalidate()
        }
    }

    fun setActiveTabFraction(fraction: Float, animate: Boolean = true) {
        val targetFrac = fraction.coerceIn(0f, 1f)
        if (tabCount > 0) {
            activeTabIndex = ((targetFrac * tabCount).toInt()).coerceIn(0, tabCount - 1)
        }
        val targetPx = if (width > 0) targetFrac * width.toFloat() else targetFrac
        if (!animate || !glassEnabled || !isAttachedToWindow) {
            if (width > 0) {
                pillPhysics.snapTo(targetPx)
            }
            if (glassEnabled) {
                refreshShaderAndRedraw()
            }
            return
        }
        if (width > 0) {
            if (pillPhysics.placed && abs(pillPhysics.tx - targetPx) < 1f) {
                return
            }
            lastFrameNs = 0L
            navFreezeUntilMs = SystemClock.uptimeMillis() + 260L
            pillPhysics.setTarget(targetPx)
            queuePhysicsFrame()
            removeCallbacks(postSettleCaptureRunnable)
            postDelayed(postSettleCaptureRunnable, 280L)
        }
    }

    private fun queuePhysicsFrame() {
        if (!frameQueued && isAttachedToWindow && glassEnabled) {
            frameQueued = true
            Choreographer.getInstance().postFrameCallback(choreographerCallback)
        }
    }

    private fun cancelPhysicsFrame() {
        if (frameQueued) {
            frameQueued = false
            Choreographer.getInstance().removeFrameCallback(choreographerCallback)
        }
        lastFrameNs = 0L
    }

    private fun refreshShaderAndRedraw() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            currentPipeline(isHardwareAccelerated) == BackdropPipeline.GPU_LIQUID_RENDER_NODE &&
            width > 0 && height > 0
        ) {
            try {
                applyHardwareRenderEffect(isLiquidTier = true)
            } catch (_: Throwable) {
                shaderFailed = true
                try {
                    applyHardwareRenderEffect(isLiquidTier = false)
                } catch (_: Throwable) {}
            }
        }
        isSelfInvalidating = true
        invalidate()
    }

    private fun tabIndexForX(x: Float): Int {
        if (width <= 0 || tabCount <= 0) return 0
        val tabW = width.toFloat() / tabCount.toFloat()
        return (x / tabW).toInt().coerceIn(0, tabCount - 1)
    }

    private fun centerXForTab(index: Int): Float {
        if (width <= 0) return 0f
        return tabFractionForIndex(index, tabCount) * width.toFloat()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!glassEnabled || width <= 0 || tabCount <= 0) {
            return super.onInterceptTouchEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isScrubbing = false
                scrubTabIndex = tabIndexForX(ev.x)
                pillPhysics.press()
                LiquidGlassHaptics.play(this, LiquidGlassHaptics.PRESS, config.hapticEnabled)
                queuePhysicsFrame()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                if (dx > touchSlop && dx > dy) {
                    isScrubbing = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isScrubbing) {
                    pillPhysics.release()
                    queuePhysicsFrame()
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!glassEnabled || width <= 0 || tabCount <= 0) {
            return super.onTouchEvent(event)
        }
        if (!isScrubbing) {
            return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val clampedX = event.x.coerceIn(width * 0.08f, width * 0.92f)
                pillPhysics.setTarget(clampedX)
                val hovered = tabIndexForX(clampedX)
                if (hovered != scrubTabIndex) {
                    scrubTabIndex = hovered
                    LiquidGlassHaptics.play(this, LiquidGlassHaptics.TICK, config.hapticEnabled)
                }
                queuePhysicsFrame()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isScrubbing = false
                parent?.requestDisallowInterceptTouchEvent(false)
                val finalIndex = tabIndexForX(event.x)
                activeTabIndex = finalIndex
                pillPhysics.setTarget(centerXForTab(finalIndex))
                pillPhysics.release()
                pillPhysics.pop(1f)
                LiquidGlassHaptics.play(this, LiquidGlassHaptics.PRESS, config.hapticEnabled)
                queuePhysicsFrame()
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    performClick()
                    onTabScrubSelected?.invoke(finalIndex)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun registerPreDrawListener() {
        if (!isPreDrawRegistered && viewTreeObserver.isAlive) {
            viewTreeObserver.addOnPreDrawListener(preDrawListener)
            viewTreeObserver.addOnScrollChangedListener(scrollChangedListener)
            isPreDrawRegistered = true
        }
    }

    private fun unregisterPreDrawListener() {
        if (isPreDrawRegistered && viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnPreDrawListener(preDrawListener)
            viewTreeObserver.removeOnScrollChangedListener(scrollChangedListener)
        }
        isPreDrawRegistered = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LiquidGlassRuntimeConfig.addListener(this)
        onLiquidGlassConfigChanged(LiquidGlassRuntimeConfig.get(context))
        if (glassEnabled) {
            if (width > 0 && height > 0 && currentPipeline(isHardwareAccelerated) == BackdropPipeline.CPU_FROSTED_BITMAP) {
                allocateCpuBitmaps(width, height)
            }
            registerPreDrawListener()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(postSettleCaptureRunnable)
        removeCallbacks(cpuScrollSettleRunnable)
        LiquidGlassRuntimeConfig.removeListener(this)
        cancelPhysicsFrame()
        unregisterPreDrawListener()
        discardHardwareBackdrop()
        recycleCpuBitmaps()
    }

    private fun discardHardwareBackdrop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hardwareBackdropHolder?.discard()
        }
    }

    private fun recycleCpuBitmaps() {
        hasValidCpuBackdrop = false
        downscaleBitmap?.recycle()
        downscaleBitmap = null
        downscaleCanvas = null
        blurredBitmap?.recycle()
        blurredBitmap = null
        pixelBuffer = null
        blurR = null
        blurG = null
        blurB = null
        blurA = null
        blurVmin = null
    }

    private fun allocateCpuBitmaps(w: Int, h: Int) {
        if (!glassEnabled || w <= 0 || h <= 0) return
        val dw = (w / cpuScaleFactor).toInt().coerceAtLeast(1)
        val dh = (h / cpuScaleFactor).toInt().coerceAtLeast(1)

        if (downscaleBitmap?.width != dw || downscaleBitmap?.height != dh) {
            recycleCpuBitmaps()
            try {
                val wh = dw * dh
                downscaleBitmap = createBitmap(dw, dh)
                downscaleCanvas = Canvas(downscaleBitmap!!)
                blurredBitmap = createBitmap(dw, dh)
                pixelBuffer = IntArray(wh)
                blurR = IntArray(wh)
                blurG = IntArray(wh)
                blurB = IntArray(wh)
                blurA = IntArray(wh)
                blurVmin = IntArray(maxOf(dw, dh))
            } catch (_: Throwable) {
                recycleCpuBitmaps()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        cornerRadius = (h * 0.5f) * config.cornerScaleNormalized()
        glassRect.set(0f, 0f, w.toFloat(), h.toFloat())
        specularRect.set(3f, 1f, w - 3f, h * 0.44f)

        val outerInset = outerBorderPaint.strokeWidth * 0.5f
        outerBorderRect.set(
            glassRect.left + outerInset,
            glassRect.top + outerInset,
            glassRect.right - outerInset,
            glassRect.bottom - outerInset
        )
        outerRadius = (cornerRadius - outerInset).coerceAtLeast(0f)

        val innerInset = outerBorderPaint.strokeWidth + innerRimPaint.strokeWidth * 0.5f
        innerRimRect.set(
            glassRect.left + innerInset,
            glassRect.top + innerInset,
            glassRect.right - innerInset,
            glassRect.bottom - innerInset
        )
        innerRadius = (cornerRadius - innerInset).coerceAtLeast(0f)

        pillPath.reset()
        pillPath.addRoundRect(glassRect, cornerRadius, cornerRadius, Path.Direction.CW)

        specularPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.44f,
            dockPalette.specularColors,
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        outerBorderPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            dockPalette.outerBorderColors,
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )

        innerRimPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            dockPalette.innerRimColors,
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        val targetX = centerXForTab(activeTabIndex)
        if (!pillPhysics.placed || oldw != w) {
            pillPhysics.snapTo(targetX)
        }

        if (glassEnabled) {
            invalidateOutline()
            if (currentPipeline(isHardwareAccelerated) == BackdropPipeline.CPU_FROSTED_BITMAP) {
                allocateCpuBitmaps(w, h)
            }
        }
    }

    override fun draw(canvas: Canvas) {
        if (isRenderingUnderlying) return
        super.draw(canvas)
    }

    private fun captureBackdrop(pipeline: BackdropPipeline) {
        if (!glassEnabled || !isShown || visibility != VISIBLE || alpha <= 0.01f || width <= 0 || height <= 0) {
            return
        }
        when (pipeline) {
            BackdropPipeline.DISABLED -> Unit
            BackdropPipeline.GPU_LIQUID_RENDER_NODE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    recordHardwareBackdrop(isLiquidTier = true)
                }
            }
            BackdropPipeline.GPU_FROSTED_RENDER_NODE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    recordHardwareBackdrop(isLiquidTier = false)
                }
            }
            BackdropPipeline.CPU_FROSTED_BITMAP -> captureCpuBackdrop()
        }
    }

    private fun computeLensGeometry(): FloatArray {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val tabW = w / tabCount.toFloat().coerceAtLeast(1f)
        val pressAmt = pillPhysics.pressClamped()
        val baseHx = min(tabW * 0.44f, h * 0.72f)
        val baseHy = h * 0.38f
        val scaleExpand = 1f + 0.14f * pressAmt
        val hx = (baseHx * pillPhysics.sx * scaleExpand).coerceIn(14f, tabW * 0.62f)
        val hy = (baseHy * pillPhysics.sy * scaleExpand).coerceIn(12f, h * 0.46f)
        val cx = (if (pillPhysics.placed) pillPhysics.x else centerXForTab(activeTabIndex))
            .coerceIn(hx + 4f * density, (w - hx - 4f * density).coerceAtLeast(hx + 4f * density))
        val cy = h * 0.5f
        val strength = (0.45f + 0.75f * pressAmt).coerceIn(0.35f, 1.35f)
        return floatArrayOf(cx, cy, hx, hy, strength)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyHardwareRenderEffect(isLiquidTier: Boolean) {
        val holder = hardwareBackdropHolder ?: return
        val baseBlurDp = config.blurRadiusNormalized()
        val blurRadiusPx = (if (isLiquidTier) baseBlurDp else baseBlurDp + 4f) * density
        val baseEffect = holder.ensureBaseEffect(blurRadiusPx, config.saturationFactor())
        val shaderHolder = liquidShaderHolder
        if (isLiquidTier && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shaderHolder != null) {
            val lens = computeLensGeometry()
            val effect = shaderHolder.buildChainedEffect(
                width = width.toFloat(),
                height = height.toFloat(),
                cornerRadius = cornerRadius,
                lensCx = lens[0],
                lensCy = lens[1],
                lensHx = lens[2],
                lensHy = lens[3],
                lensStrength = lens[4],
                palette = dockPalette,
                config = config,
                isLightTheme = isLightTheme,
                baseEffect = baseEffect,
            )
            holder.renderNode.setRenderEffect(effect)
        } else {
            holder.renderNode.setRenderEffect(baseEffect)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun recordHardwareBackdrop(isLiquidTier: Boolean) {
        val parentGroup = parent as? ViewGroup ?: return
        val holder = hardwareBackdropHolder ?: return

        isRenderingUnderlying = true
        try {
            holder.renderNode.setPosition(0, 0, width, height)
            holder.renderNode.setClipToBounds(true)

            val myLeft = left + translationX
            val myTop = top + translationY
            val myRight = myLeft + width
            val myBottom = myTop + height

            val recCanvas = holder.renderNode.beginRecording(width, height)
            try {
                recCanvas.clipRect(0, 0, width, height)
                recCanvas.drawColor(windowBgColor)
                parentGroup.background?.let { bg ->
                    recCanvas.withTranslation(-myLeft, -myTop) {
                        bg.draw(recCanvas)
                    }
                }

                for (i in 0 until parentGroup.childCount) {
                    val child = parentGroup.getChildAt(i)
                    if (child === this || child.visibility != VISIBLE || child.alpha <= 0f) continue
                    val cLeft = child.left + child.translationX
                    val cTop = child.top + child.translationY
                    val cRight = cLeft + child.width
                    val cBottom = cTop + child.height
                    if (cRight <= myLeft || cLeft >= myRight || cBottom <= myTop || cTop >= myBottom) continue

                    recCanvas.withTranslation(cLeft - myLeft, cTop - myTop) {
                        child.draw(recCanvas)
                    }
                }
            } finally {
                holder.renderNode.endRecording()
            }

            try {
                applyHardwareRenderEffect(isLiquidTier)
            } catch (_: Throwable) {
                if (isLiquidTier) {
                    shaderFailed = true
                    applyHardwareRenderEffect(isLiquidTier = false)
                } else {
                    throw IllegalStateException("Frosted RenderEffect failed")
                }
            }

            holder.hasRecordedFrame = true
            isSelfInvalidating = true
            invalidate()
        } catch (_: Throwable) {
            renderNodeFailed = true
            holder.discard()
            allocateCpuBitmaps(width, height)
        } finally {
            isRenderingUnderlying = false
        }
    }

    private fun captureCpuBackdrop() {
        val targetView = rootView ?: (parent as? ViewGroup) ?: return
        if (blurredBitmap == null) {
            allocateCpuBitmaps(width, height)
        }
        val dsBitmap = downscaleBitmap ?: return
        val dsCanvas = downscaleCanvas ?: return
        val outBitmap = blurredBitmap ?: return
        val buffer = pixelBuffer ?: return
        val dw = dsBitmap.width
        val dh = dsBitmap.height

        val saveCount = dsCanvas.save()
        isRenderingUnderlying = true
        try {
            dsCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            dsCanvas.scale(1f / cpuScaleFactor, 1f / cpuScaleFactor)
            getLocationInWindow(myLoc)
            targetView.getLocationInWindow(parentLoc)
            dsCanvas.translate(
                (parentLoc[0] - myLoc[0]).toFloat(),
                (parentLoc[1] - myLoc[1]).toFloat()
            )

            targetView.draw(dsCanvas)

            dsBitmap.getPixels(buffer, 0, dw, 0, 0, dw, dh)
            fastBoxBlur(buffer, dw, dh, 4)
            fastBoxBlur(buffer, dw, dh, 4)
            outBitmap.setPixels(buffer, 0, dw, 0, 0, dw, dh)

            hasValidCpuBackdrop = true
            isSelfInvalidating = true
            invalidate()
        } catch (_: Throwable) {
            hasValidCpuBackdrop = false
        } finally {
            dsCanvas.restoreToCount(saveCount)
            isRenderingUnderlying = false
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (isRenderingUnderlying) return
        if (!glassEnabled) {
            super.dispatchDraw(canvas)
            return
        }

        val pipeline = currentPipeline(canvas.isHardwareAccelerated)
        when (pipeline) {
            BackdropPipeline.DISABLED -> {
                super.dispatchDraw(canvas)
                return
            }

            BackdropPipeline.GPU_LIQUID_RENDER_NODE -> {
                val holder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) hardwareBackdropHolder else null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && holder != null && holder.hasRecordedFrame) {
                    canvas.drawRenderNode(holder.renderNode)
                } else {
                    drawFallbackPill(canvas)
                }
            }

            BackdropPipeline.GPU_FROSTED_RENDER_NODE -> {
                val holder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) hardwareBackdropHolder else null
                canvas.withSave {
                    clipPath(pillPath)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && holder != null && holder.hasRecordedFrame) {
                        drawRenderNode(holder.renderNode)
                    } else {
                        drawRoundRect(glassRect, cornerRadius, cornerRadius, fallbackGlassPaint)
                    }
                    drawRoundRect(glassRect, cornerRadius, cornerRadius, tintPaint)
                    drawRoundRect(specularRect, cornerRadius, cornerRadius * 0.4f, specularPaint)
                    drawClassicLensPill(this)
                }

                canvas.drawRoundRect(outerBorderRect, outerRadius, outerRadius, outerBorderPaint)
                canvas.drawRoundRect(innerRimRect, innerRadius, innerRadius, innerRimPaint)
            }

            BackdropPipeline.CPU_FROSTED_BITMAP -> {
                if (blurredBitmap == null && width > 0 && height > 0) {
                    allocateCpuBitmaps(width, height)
                }
                canvas.withSave {
                    clipPath(pillPath)
                    val blur = blurredBitmap
                    if (hasValidCpuBackdrop && blur != null && !blur.isRecycled) {
                        drawBitmap(blur, null, glassRect, backdropPaint)
                    } else {
                        drawRoundRect(glassRect, cornerRadius, cornerRadius, fallbackGlassPaint)
                    }
                    drawRoundRect(glassRect, cornerRadius, cornerRadius, tintPaint)
                    drawRoundRect(specularRect, cornerRadius, cornerRadius * 0.4f, specularPaint)
                    drawClassicLensPill(this)
                }

                canvas.drawRoundRect(outerBorderRect, outerRadius, outerRadius, outerBorderPaint)
                canvas.drawRoundRect(innerRimRect, innerRadius, innerRadius, innerRimPaint)
            }
        }

        super.dispatchDraw(canvas)
    }

    private fun drawClassicLensPill(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val lens = computeLensGeometry()
        val cx = lens[0]
        val cy = lens[1]
        val hx = lens[2]
        val hy = lens[3]
        lensRect.set(cx - hx, cy - hy, cx + hx, cy + hy)
        val r = hy
        canvas.drawRoundRect(lensRect, r, r, lensFillPaint)
        lensSpecRect.set(lensRect.left + 3f * density, lensRect.top + 1.5f * density, lensRect.right - 3f * density, cy)
        canvas.drawRoundRect(lensSpecRect, r * 0.7f, r * 0.7f, lensSpecPaint)
        canvas.drawRoundRect(lensRect, r, r, lensRimPaint)
    }

    private fun drawFallbackPill(canvas: Canvas) {
        canvas.withClip(pillPath) {
            drawRoundRect(glassRect, cornerRadius, cornerRadius, fallbackGlassPaint)
            drawRoundRect(glassRect, cornerRadius, cornerRadius, tintPaint)
            drawRoundRect(specularRect, cornerRadius, cornerRadius * 0.4f, specularPaint)
            drawClassicLensPill(this)
        }

        canvas.drawRoundRect(outerBorderRect, outerRadius, outerRadius, outerBorderPaint)
        canvas.drawRoundRect(innerRimRect, innerRadius, innerRadius, innerRimPaint)
    }

    private fun fastBoxBlur(pixels: IntArray, w: Int, h: Int, radius: Int) {
        if (radius < 1 || w <= 0 || h <= 0) return
        val r = blurR ?: return
        val g = blurG ?: return
        val b = blurB ?: return
        val a = blurA ?: return
        val vmin = blurVmin ?: return

        val wm = w - 1
        val hm = h - 1
        val div = radius + radius + 1

        var rsum: Int
        var gsum: Int
        var bsum: Int
        var asum: Int
        var p: Int
        var yi = 0
        var yw = 0

        for (y in 0 until h) {
            rsum = 0; gsum = 0; bsum = 0; asum = 0
            for (i in -radius..radius) {
                p = pixels[yi + i.coerceIn(0, wm)]
                asum += (p ushr 24) and 0xff
                rsum += (p ushr 16) and 0xff
                gsum += (p ushr 8) and 0xff
                bsum += p and 0xff
            }
            for (x in 0 until w) {
                a[yi] = asum / div
                r[yi] = rsum / div
                g[yi] = gsum / div
                b[yi] = bsum / div

                if (y == 0) vmin[x] = (x + radius + 1).coerceAtMost(wm)
                val p1 = pixels[yw + vmin[x]]
                val p2 = pixels[yw + (x - radius).coerceAtLeast(0)]

                asum += ((p1 ushr 24) and 0xff) - ((p2 ushr 24) and 0xff)
                rsum += ((p1 ushr 16) and 0xff) - ((p2 ushr 16) and 0xff)
                gsum += ((p1 ushr 8) and 0xff) - ((p2 ushr 8) and 0xff)
                bsum += (p1 and 0xff) - (p2 and 0xff)
                yi++
            }
            yw += w
        }

        for (x in 0 until w) {
            rsum = 0; gsum = 0; bsum = 0; asum = 0
            for (i in -radius..radius) {
                yi = x + i.coerceIn(0, hm) * w
                asum += a[yi]
                rsum += r[yi]
                gsum += g[yi]
                bsum += b[yi]
            }
            yi = x
            for (y in 0 until h) {
                pixels[yi] = ((asum / div).coerceIn(0, 255) shl 24) or
                    ((rsum / div).coerceIn(0, 255) shl 16) or
                    ((gsum / div).coerceIn(0, 255) shl 8) or
                    (bsum / div).coerceIn(0, 255)

                if (x == 0) vmin[y] = (y + radius + 1).coerceAtMost(hm) * w
                val p1 = x + vmin[y]
                val p2 = x + (y - radius).coerceAtLeast(0) * w

                asum += a[p1] - a[p2]
                rsum += r[p1] - r[p2]
                gsum += g[p1] - g[p2]
                bsum += b[p1] - b[p2]
                yi += w
            }
        }
    }

    companion object {
        // Scrolling redraws the whole underlying window into the dock's RenderNode.
        // ~21fps is plenty for a blurred backdrop and leaves more headroom for the list itself.
        private const val GPU_CAPTURE_INTERVAL_MS = 48L
        private const val CPU_CAPTURE_INTERVAL_MS = 120L
        private const val CPU_SCROLL_SETTLE_DELAY_MS = 180L
        private const val CPU_SCROLL_QUIET_MS = 160L

        data class DockPalette(
            val tintR: Float,
            val tintG: Float,
            val tintB: Float,
            val tintAlpha: Float,
            val tintPaintColor: Int,
            val fallbackGlassColor: Int,
            val specularColors: IntArray,
            val outerBorderColors: IntArray,
            val innerRimColors: IntArray,
            val activeIconColor: Int,
            val inactiveIconColor: Int,
            val activeIndicatorColor: Int,
            val rippleColor: Int,
        )

        fun resolveDockPalette(isLightTheme: Boolean): DockPalette = if (isLightTheme) {
            DockPalette(
                tintR = 0.968f,
                tintG = 0.972f,
                tintB = 0.980f,
                tintAlpha = 0.66f,
                tintPaintColor = 0xB3F7F8FA.toInt(),
                fallbackGlassColor = 0xF0F7F8FA.toInt(),
                specularColors = intArrayOf(0x70FFFFFF, 0x24FFFFFF, 0x00FFFFFF),
                outerBorderColors = intArrayOf(0xCCFFFFFF.toInt(), 0x220F1117, 0x1A0F1117),
                innerRimColors = intArrayOf(0x66FFFFFF, 0x18FFFFFF, 0x00000000),
                activeIconColor = 0xFF111318.toInt(),
                inactiveIconColor = 0x8A111318.toInt(),
                activeIndicatorColor = 0x18111318,
                rippleColor = 0x14111318,
            )
        } else {
            DockPalette(
                tintR = 0.055f,
                tintG = 0.058f,
                tintB = 0.070f,
                tintAlpha = 0.34f,
                tintPaintColor = 0x520D0E12,
                fallbackGlassColor = 0xE6101116.toInt(),
                specularColors = intArrayOf(0x24FFFFFF, 0x0AFFFFFF, 0x00FFFFFF),
                outerBorderColors = intArrayOf(0x4DFFFFFF, 0x1AFFFFFF, 0x12FFFFFF),
                innerRimColors = intArrayOf(0x1EFFFFFF, 0x08FFFFFF, 0x00000000),
                activeIconColor = 0xFFFFFFFF.toInt(),
                inactiveIconColor = 0x99FFFFFF.toInt(),
                activeIndicatorColor = 0x22FFFFFF,
                rippleColor = 0x1AFFFFFF,
            )
        }

        fun resolveBackdropPipeline(
            glassEnabled: Boolean,
            sdkInt: Int = Build.VERSION.SDK_INT,
            isHardwareAccelerated: Boolean = true,
            shaderFailed: Boolean = false,
            renderNodeFailed: Boolean = false,
        ): BackdropPipeline = when {
            !glassEnabled -> BackdropPipeline.DISABLED
            isHardwareAccelerated && !renderNodeFailed && sdkInt >= Build.VERSION_CODES.TIRAMISU && !shaderFailed ->
                BackdropPipeline.GPU_LIQUID_RENDER_NODE
            isHardwareAccelerated && !renderNodeFailed && sdkInt >= Build.VERSION_CODES.S ->
                BackdropPipeline.GPU_FROSTED_RENDER_NODE
            else -> BackdropPipeline.CPU_FROSTED_BITMAP
        }

        fun tabFractionForIndex(index: Int, count: Int): Float {
            if (count <= 0) return 0.5f
            val clamped = index.coerceIn(0, count - 1)
            return (clamped + 0.5f) / count.toFloat()
        }

        private fun resolveWindowBgColor(context: Context): Int {
            val tv = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.colorBackground, tv, true)) {
                if (tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
                    return tv.data
                }
            }
            return "#070709".toColorInt()
        }

        private const val LIQUID_GLASS_AGSL = """
            uniform shader backdrop;
            uniform float2 resolution;
            uniform float cornerRadius;
            uniform float2 lensCenter;
            uniform float2 lensHalfSize;
            uniform float lensStrength;
            uniform float refAmount;
            uniform float refHeight;
            uniform float chroma;
            uniform float rimIntensity;
            uniform float shadowDepth;
            uniform float3 tintColor;
            uniform float tintAlpha;
            uniform float isLight;

            float sdRoundRect(float2 p, float2 halfSize, float r) {
                float2 q = abs(p) - (halfSize - float2(r));
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            half4 sampleDisp(float2 coord, float2 disp, float2 maxCoord) {
                half rCh = backdrop.eval(clamp(coord + disp, float2(0.0), maxCoord)).r;
                half gCh = backdrop.eval(clamp(coord, float2(0.0), maxCoord)).g;
                half bCh = backdrop.eval(clamp(coord - disp, float2(0.0), maxCoord)).b;
                return half4(rCh, gCh, bCh, 1.0);
            }

            half4 main(float2 fragCoord) {
                float2 halfSize = resolution * 0.5;
                float2 p = fragCoord - halfSize;
                float sdf = sdRoundRect(p, halfSize, cornerRadius);
                float mask = clamp(0.5 - sdf, 0.0, 1.0);
                if (mask <= 0.001) {
                    return half4(0.0);
                }

                float2 maxCoord = max(resolution - float2(1.0), float2(1.0));

                // 1. Outer dock bezel refraction (InstaZen refHeight + refAmount + chroma)
                float edgeWidth = clamp(resolution.y * (0.18 + refHeight * 0.34), 6.0, resolution.y * 0.48);
                float distFromEdge = clamp(-sdf, 0.0, edgeWidth);
                float t = 1.0 - (distFromEdge / max(edgeWidth, 1.0));
                float bodyLens = t * t * (3.0 - 2.0 * t);

                float2 bodySample = fragCoord;
                float2 bodyDisp = float2(0.0);
                if (bodyLens > 0.01 && refAmount > 0.01) {
                    float eps = 1.5;
                    float gx = sdRoundRect(p + float2(eps, 0.0), halfSize, cornerRadius) - sdRoundRect(p - float2(eps, 0.0), halfSize, cornerRadius);
                    float gy = sdRoundRect(p + float2(0.0, eps), halfSize, cornerRadius) - sdRoundRect(p - float2(0.0, eps), halfSize, cornerRadius);
                    float2 grad = float2(gx, gy);
                    float2 n = grad / max(length(grad), 0.0001);
                    bodySample = fragCoord - n * (bodyLens * resolution.y * (0.04 + refAmount * 0.16));
                    bodyDisp = n * (bodyLens * resolution.y * (chroma * 0.028));
                }
                half3 glassRgb = sampleDisp(bodySample, bodyDisp, maxCoord).rgb;

                // Vibrancy & glass tint substrate
                half luma = dot(glassRgb, half3(0.299, 0.587, 0.114));
                glassRgb = mix(half3(luma), glassRgb, 1.16);
                glassRgb = mix(glassRgb, half3(tintColor), tintAlpha);

                // 2. Floating Interactive Liquid Lens Pill (InstaZen lensCx/Cy/Hx/Hy/St)
                float2 lp = fragCoord - lensCenter;
                float lensRadius = min(lensHalfSize.x, lensHalfSize.y);
                float lsdf = sdRoundRect(lp, lensHalfSize, lensRadius);
                float lensMask = clamp(0.5 - lsdf, 0.0, 1.0);

                // Subtle contact shadow cast around the elevated glass pill
                float pillShadow = smoothstep(10.0, 0.0, max(lsdf, 0.0)) * (1.0 - lensMask) * shadowDepth * 0.24;
                glassRgb *= (1.0 - pillShadow);

                if (lensMask > 0.001) {
                    float lEdge = clamp(min(lensHalfSize.x, lensHalfSize.y) * 0.55, 4.0, 22.0);
                    float lDist = clamp(-lsdf, 0.0, lEdge);
                    float lt = 1.0 - (lDist / max(lEdge, 1.0));
                    float lProfile = lt * lt * (3.0 - 2.0 * lt);

                    float eps = 1.25;
                    float lgx = sdRoundRect(lp + float2(eps, 0.0), lensHalfSize, lensRadius) - sdRoundRect(lp - float2(eps, 0.0), lensHalfSize, lensRadius);
                    float lgy = sdRoundRect(lp + float2(0.0, eps), lensHalfSize, lensRadius) - sdRoundRect(lp - float2(0.0, eps), lensHalfSize, lensRadius);
                    float2 lGrad = float2(lgx, lgy);
                    float2 lNormal = lGrad / max(length(lGrad), 0.0001);

                    // Convex optical magnification toward pill center + curved edge dispersion
                    float2 centerZoom = (lp / max(lensHalfSize, float2(1.0))) * (lensStrength * 4.2 * (1.0 - lProfile * 0.5));
                    float2 lSample = fragCoord - centerZoom - lNormal * (lProfile * resolution.y * (0.06 + refAmount * 0.14) * lensStrength);
                    float2 lDisp = lNormal * (lProfile * resolution.y * (0.008 + chroma * 0.036) * lensStrength);

                    half3 pillRgb = sampleDisp(lSample, lDisp, maxCoord).rgb;
                    half pillLuma = dot(pillRgb, half3(0.299, 0.587, 0.114));
                    pillRgb = mix(half3(pillLuma), pillRgb, 1.25);

                    float pillTop = clamp(1.0 - ((fragCoord.y - (lensCenter.y - lensHalfSize.y)) / max(lensHalfSize.y * 1.1, 1.0)), 0.0, 1.0);
                    float pillRim = smoothstep(2.2, 0.0, abs(lsdf + 0.7));
                    if (isLight > 0.5) {
                        pillRgb = mix(pillRgb, half3(1.0), 0.28 + pillTop * 0.22);
                        pillRgb = mix(pillRgb, half3(0.92, 0.93, 0.95), pillRim * (0.50 + rimIntensity * 0.30));
                    } else {
                        pillRgb = mix(pillRgb, half3(0.24, 0.25, 0.29), 0.20);
                        pillRgb += half3(0.18) * (pillTop * pillTop * 0.42);
                        pillRgb = mix(pillRgb, half3(0.95, 0.96, 0.98), pillRim * (0.36 + rimIntensity * 0.38));
                    }
                    glassRgb = mix(glassRgb, pillRgb, lensMask);
                }

                // 3. Dock top specular meniscus & Fresnel outer rim
                float topFactor = clamp(1.0 - (fragCoord.y / max(resolution.y * 0.42, 1.0)), 0.0, 1.0);
                float rimBand = smoothstep(2.2, 0.0, abs(sdf + 0.8));
                float verticalNorm = clamp(fragCoord.y / max(resolution.y, 1.0), 0.0, 1.0);

                if (isLight > 0.5) {
                    glassRgb = mix(glassRgb, half3(1.0), topFactor * topFactor * (0.12 + rimIntensity * 0.12));
                    half3 rimColor = mix(half3(1.0, 1.0, 1.0), half3(0.58, 0.60, 0.64), verticalNorm);
                    float rimAlpha = mix(0.76, 0.36, verticalNorm) * rimBand * (0.35 + rimIntensity * 0.55);
                    glassRgb = mix(glassRgb, rimColor, rimAlpha);
                } else {
                    glassRgb += half3(0.14) * (topFactor * topFactor * (0.28 + rimIntensity * 0.32));
                    half3 rimColor = mix(half3(0.95, 0.96, 0.98), half3(0.36, 0.38, 0.44), verticalNorm);
                    float rimAlpha = mix(0.58, 0.22, verticalNorm) * rimBand * (0.35 + rimIntensity * 0.55);
                    glassRgb = mix(glassRgb, rimColor, rimAlpha);
                }

                return half4(glassRgb * mask, mask);
            }
        """
    }
}
