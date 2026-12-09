package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.ui.settings.Globals
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

object AutoFrameRateHelper {
    private const val TAG = "AutoFrameRateHelper"
    const val MATCH_FRAME_RATE_KEY = "player_match_frame_rate"

    private val originalModes = WeakHashMap<Activity, Pair<Int, Float>>()

    /**
     * Pure cadence selector for display refresh-rate matching:
     * - For cinema 23.976/24fps: picks exact 1x (23.976/24 Hz) or clean >=2x multiples (48/72/96/120 Hz),
     *   never picking 50 Hz (which caused severe stutter under modulo scoring).
     * - For 25/29.97/30+ fps: prefers exact >=50 Hz multiples first (e.g. 59.94/60/120 Hz) over 30 Hz
     *   so UI stays fluid while keeping zero judder, else exact 1x match.
     */
    internal fun selectBestRefreshRate(frameRate: Float, availableRates: List<Float>): Float? {
        if (frameRate < 15.0f || frameRate > 144.0f || availableRates.isEmpty()) return null

        val isCinema24p = frameRate in 23.5f..24.5f
        val exactMatch = availableRates
            .filter { abs(it - frameRate) < 0.08f }
            .minByOrNull { abs(it - frameRate) }

        val cleanMultiples = availableRates
            .mapNotNull { rate ->
                val mult = (rate / frameRate).roundToInt()
                if (mult >= 2 && rate >= 47.0f) {
                    val error = abs(rate - frameRate * mult)
                    if (error < 0.20f) Triple(rate, error, mult) else null
                } else null
            }

        if (isCinema24p) {
            if (exactMatch != null) return exactMatch
            return cleanMultiples
                .minWithOrNull(compareBy<Triple<Float, Float, Int>> { it.second }.thenByDescending { it.first })
                ?.first
        }

        // For 25/29.97/30fps+, prefer fluid >=50Hz integer multiples first (e.g. 50/59.94/60/120Hz)
        val highFluidMultiple = cleanMultiples
            .minWithOrNull(compareBy<Triple<Float, Float, Int>> { it.second }.thenByDescending { it.first })
            ?.first
        return highFluidMultiple ?: exactMatch
    }

    /**
     * Matches the display refresh rate to the video's frame rate on Android TV and compatible displays
     * to eliminate 3:2 pulldown judder during 23.976fps/24fps movie playback.
     */
    fun matchFrameRate(activity: Activity?, frameRate: Float) {
        if (activity == null || frameRate < 15.0f || frameRate > 144.0f) return

        // Read the same default SharedPreferences store written by SettingsPlayerScreen / DevicePreferenceStore
        val isAfrEnabled = PreferenceManager.getDefaultSharedPreferences(activity)
            .getBoolean(MATCH_FRAME_RATE_KEY, true)
        if (!isAfrEnabled) return

        val window = activity.window ?: return

        // Android 6.0+ (API 23+) Display.Mode selection
        try {
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display ?: window.context.display
            } else {
                @Suppress("DEPRECATION")
                window.windowManager.defaultDisplay
            } ?: return

            val currentMode = display.mode
            val modes = display.supportedModes ?: return
            val currentWidth = currentMode.physicalWidth
            val currentHeight = currentMode.physicalHeight

            // Match modes that share the current resolution
            val sameResModes = modes.filter {
                it.physicalWidth == currentWidth && it.physicalHeight == currentHeight
            }.ifEmpty { modes.toList() }

            val targetRate = selectBestRefreshRate(frameRate, sameResModes.map { it.refreshRate }) ?: return
            val bestMode = sameResModes.minByOrNull { abs(it.refreshRate - targetRate) } ?: return

            if (bestMode.modeId != currentMode.modeId) {
                if (!originalModes.containsKey(activity)) {
                    originalModes[activity] =
                        window.attributes.preferredDisplayModeId to window.attributes.preferredRefreshRate
                }
                Log.i(TAG, "Switching display mode from ${currentMode.refreshRate}Hz to ${bestMode.refreshRate}Hz for ${frameRate}fps video")
                val params = window.attributes
                params.preferredDisplayModeId = bestMode.modeId
                params.preferredRefreshRate = bestMode.refreshRate
                window.attributes = params
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Display mode matching failed: ${t.message}")
        }
    }

    /**
     * Resets the display mode back to system default upon exiting player (only if AFR changed it).
     */
    fun resetFrameRate(activity: Activity?) {
        if (activity == null) return
        val savedOriginal = originalModes.remove(activity) ?: return
        val window = activity.window ?: return

        try {
            val params = window.attributes
            var changed = false

            val (origModeId, origRate) = savedOriginal
            if (params.preferredDisplayModeId != origModeId) {
                params.preferredDisplayModeId = origModeId
                changed = true
            }

            if (params.preferredRefreshRate != origRate) {
                params.preferredRefreshRate = origRate
                changed = true
            }

            if (changed) {
                window.attributes = params
            }
        } catch (_: Throwable) {}
    }
}
