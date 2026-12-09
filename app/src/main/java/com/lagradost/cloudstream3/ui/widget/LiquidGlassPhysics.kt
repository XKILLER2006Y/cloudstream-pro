package com.lagradost.cloudstream3.ui.widget

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import com.lagradost.cloudstream4.theme.LiquidGlassConfig
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Multi-axis spring physics for the interactive iOS 26 Liquid Glass lens pill,
 * faithfully modeled on InstaZen's PillPhysics spring architecture:
 * - K_POS = 1000f (horizontal tab tracking)
 * - K_PRESS = 1000f (lens inflation/clarity on touch)
 * - K_SX / K_SY = 250f (elastic jelly squash-and-stretch)
 * - K_VEL = 300f (velocity-driven optical tilt)
 * - K_OFF = 300f (panel parallax offset)
 */
class LiquidPillPhysics {
    var x: Float = 0f
    var vx: Float = 0f
    var tx: Float = 0f

    var p: Float = 0f
    var vp: Float = 0f
    var pT: Float = 0f

    var sx: Float = 1f
    var vsx: Float = 0f
    var sxT: Float = 1f

    var sy: Float = 1f
    var vsy: Float = 0f
    var syT: Float = 1f

    var vel: Float = 0f
    var vvel: Float = 0f

    var off: Float = 0f
    var voff: Float = 0f
    var offT: Float = 0f

    var placed: Boolean = false
    var wobble: Boolean = true
    var stretchStrength: Float = 0.25f
    var pressedScaleX: Float = 1.08f
    var pressedScaleY: Float = 1.06f

    private var releasePending: Boolean = false
    private var releaseBand: Float = 0f

    fun configure(config: LiquidGlassConfig) {
        wobble = config.wobbleEnabled
        stretchStrength = config.stretchNormalized()
    }

    fun configure(wobbleEnabled: Boolean, stretchPct: Int) {
        wobble = wobbleEnabled
        stretchStrength = (stretchPct.coerceIn(0, 100) / 100f)
    }

    fun snapTo(targetX: Float) {
        tx = targetX
        x = targetX
        vx = 0f
        vel = 0f
        vvel = 0f
        sx = 1f
        vsx = 0f
        sxT = 1f
        sy = 1f
        vsy = 0f
        syT = 1f
        p = 0f
        vp = 0f
        pT = 0f
        placed = true
        releasePending = false
    }

    fun setTarget(targetX: Float) {
        if (!placed) {
            snapTo(targetX)
            return
        }
        val delta = targetX - tx
        tx = targetX
        if (wobble && abs(delta) > 1f) {
            val impulse = (delta * 0.010f).coerceIn(-0.28f, 0.28f) * (0.4f + stretchStrength)
            vsx += abs(impulse) * 3.2f
            vsy -= abs(impulse) * 2.0f
        }
    }

    fun press() {
        pT = 1f
        releasePending = false
        if (wobble) {
            sxT = 1f + 0.08f * (0.4f + stretchStrength)
            syT = 1f + 0.06f * (0.4f + stretchStrength)
        } else {
            sxT = 1.03f
            syT = 1.03f
        }
    }

    fun release() {
        pT = 0f
        sxT = 1f
        syT = 1f
        releasePending = true
        releaseBand = abs(vx)
        if (wobble && releaseBand > 20f) {
            val squish = (releaseBand * 0.00025f).coerceAtMost(0.18f) * (0.5f + stretchStrength)
            vsx -= squish * 14f
            vsy += squish * 10f
        }
    }

    fun pop(impulse: Float = 1f) {
        if (!wobble) return
        val s = (0.4f + stretchStrength) * impulse
        vsx += 2.2f * s
        vsy -= 1.4f * s
    }

    fun panelTarget(dx: Float) {
        offT = dx
    }

    fun pressClamped(): Float = p.coerceIn(0f, 1.35f)

    fun step(dtSec: Float): Boolean {
        val totalDt = dtSec.coerceIn(0.001f, 0.033f)
        val steps = kotlin.math.ceil(totalDt / 0.004f).toInt().coerceIn(1, 9)
        val dt = totalDt / steps.toFloat()

        val posDamp = damp(K_POS, if (wobble) 0.88f else 0.98f)
        val velDamp = damp(K_VEL, 0.90f)
        val pressDamp = damp(K_PRESS, 0.88f)
        val sxDamp = damp(K_SX, if (wobble) 0.82f else 0.96f)
        val syDamp = damp(K_SY, if (wobble) 0.82f else 0.96f)
        val offDamp = damp(K_OFF, 0.90f)

        repeat(steps) {
            // Position spring (critically-underdamped for fluid iOS 26 glide without jitter)
            val ax = K_POS * (tx - x) - posDamp * vx
            vx += ax * dt
            x += vx * dt

            // Velocity tracker spring (drives subtle directional stretch)
            val velTarget = (vx * 0.0018f).coerceIn(-0.28f, 0.28f)
            val avel = K_VEL * (velTarget - vel) - velDamp * vvel
            vvel += avel * dt
            vel += vvel * dt

            // Press lens inflation spring
            val ap = K_PRESS * (pT - p) - pressDamp * vp
            vp += ap * dt
            p += vp * dt

            // Elastic squash & stretch springs
            val velStretch = if (wobble) abs(vel) * (0.28f + stretchStrength * 0.65f) else 0f
            val targetSx = (sxT + velStretch).coerceIn(0.88f, 1.28f)
            val targetSy = (syT - velStretch * 0.40f).coerceIn(0.86f, 1.18f)

            val asx = K_SX * (targetSx - sx) - sxDamp * vsx
            vsx += asx * dt
            sx += vsx * dt

            val asy = K_SY * (targetSy - sy) - syDamp * vsy
            vsy += asy * dt
            sy += vsy * dt

            // Panel parallax spring
            val aoff = K_OFF * (offT - off) - offDamp * voff
            voff += aoff * dt
            off += voff * dt
        }

        if (!moving()) {
            x = tx
            vx = 0f
            p = pT
            vp = 0f
            sx = sxT
            vsx = 0f
            sy = syT
            vsy = 0f
            vel = 0f
            vvel = 0f
            off = offT
            voff = 0f
            releasePending = false
            return false
        }
        return true
    }

    fun moving(): Boolean =
        abs(tx - x) > 0.25f || abs(vx) > 0.5f ||
            abs(pT - p) > 0.004f || abs(vp) > 0.01f ||
            abs(sxT - sx) > 0.003f || abs(vsx) > 0.01f ||
            abs(syT - sy) > 0.003f || abs(vsy) > 0.01f ||
            abs(offT - off) > 0.25f || abs(voff) > 0.5f

    companion object {
        private const val K_POS = 480f
        private const val K_PRESS = 820f
        private const val K_SX = 240f
        private const val K_SY = 240f
        private const val K_VEL = 280f
        private const val K_OFF = 280f
        const val PILL_REF = 1.35f

        private fun damp(k: Float, zeta: Float): Float = 2f * zeta * sqrt(k)
    }
}

/**
 * Tactile glass haptics modeled on InstaZen's GlassHaptics (PRESS = 0, TICK = 1, LONG = 2)
 * with 28ms tick debouncing for smooth scrubbing across nav items.
 */
object LiquidGlassHaptics {
    const val PRESS = 0
    const val TICK = 1
    const val LONG = 2

    private var lastTickMs: Long = 0L

    fun play(view: View?, kind: Int, enabled: Boolean = true) {
        if (view == null || !enabled) return
        val now = SystemClock.uptimeMillis()
        if (kind == TICK && now - lastTickMs < 28L) return
        if (kind == TICK) {
            lastTickMs = now
        }

        val constant = when (kind) {
            PRESS -> HapticFeedbackConstants.CONTEXT_CLICK
            LONG -> HapticFeedbackConstants.LONG_PRESS
            else -> HapticFeedbackConstants.CLOCK_TICK
        }
        val performed = try {
            view.performHapticFeedback(constant)
        } catch (_: Throwable) {
            false
        }

        if (!performed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val vib = getVibrator(view.context) ?: return
                if (!vib.hasVibrator()) return
                val effectId = when (kind) {
                    PRESS -> VibrationEffect.EFFECT_CLICK
                    LONG -> VibrationEffect.EFFECT_HEAVY_CLICK
                    else -> VibrationEffect.EFFECT_TICK
                }
                vib.vibrate(VibrationEffect.createPredefined(effectId))
            } catch (_: Throwable) {}
        }
    }

    private fun getVibrator(context: Context): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
    }
}
