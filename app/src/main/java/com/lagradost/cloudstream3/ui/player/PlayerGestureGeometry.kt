package com.lagradost.cloudstream3.ui.player

import kotlin.math.abs
import kotlin.math.max

/** Window insets that a gesture must not start inside (system bars / mandatory navigation area). */
data class PlayerGestureInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
)

enum class PlayerGestureZone { Brightness, Volume }

enum class PlayerGestureTargetKind { PlayerSurface, BottomControlBackground, InteractiveControl }

/**
 * Pure geometry/policy for player touch gestures. Kept free of Android types so the
 * inset bounds and vertical swipe classification are directly unit-testable on the JVM.
 */
object PlayerGestureGeometry {
    const val MINIMUM_VERTICAL_SWIPE = 2.0f // % of surface height
    const val MINIMUM_HORIZONTAL_SWIPE = 2.0f // % of surface width

    /** Combines inset sources edge-by-edge so every reserved system area is respected. */
    fun strictestInsets(a: PlayerGestureInsets, b: PlayerGestureInsets): PlayerGestureInsets =
        PlayerGestureInsets(
            left = max(a.left, b.left),
            top = max(a.top, b.top),
            right = max(a.right, b.right),
            bottom = max(a.bottom, b.bottom),
        )

    /**
     * True when [x],[y] (in player-surface coordinates) fall inside the player surface
     * but outside the system-bar / mandatory gesture insets at each edge. Points on the
     * inset boundary remain usable, so the start area reaches the full playable surface.
     */
    fun isSwipeStartInBounds(
        x: Float,
        y: Float,
        surfaceWidth: Int,
        surfaceHeight: Int,
        insets: PlayerGestureInsets = PlayerGestureInsets(),
    ): Boolean {
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return false
        if (!x.isFinite() || !y.isFinite()) return false

        val left = insets.left.coerceAtLeast(0).coerceAtMost(surfaceWidth)
        val right = surfaceWidth - insets.right.coerceAtLeast(0).coerceAtMost(surfaceWidth)
        val top = insets.top.coerceAtLeast(0).coerceAtMost(surfaceHeight)
        val bottom = surfaceHeight - insets.bottom.coerceAtLeast(0).coerceAtMost(surfaceHeight)
        if (left > right || top > bottom) return false

        return x >= left && x <= right && y >= top && y <= bottom
    }

    /**
     * Classifies a vertical swipe once it crosses [MINIMUM_VERTICAL_SWIPE] of the surface
     * height. Left half is brightness, right half is volume; disabled/locked gestures and
     * horizontal-only movement produce no action.
     */
    fun classifyVerticalSwipe(
        startX: Float,
        startY: Float,
        currentX: Float,
        currentY: Float,
        surfaceWidth: Int,
        surfaceHeight: Int,
        swipeVerticalEnabled: Boolean,
        isLocked: Boolean,
    ): PlayerGestureZone? {
        if (!swipeVerticalEnabled || isLocked) return null
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return null
        if (!startX.isFinite() || !startY.isFinite()) return null
        if (!currentX.isFinite() || !currentY.isFinite()) return null
        val verticalPercent = abs((startY - currentY) * 100f / surfaceHeight)
        if (verticalPercent <= MINIMUM_VERTICAL_SWIPE) return null
        return if (startX >= surfaceWidth / 2f) {
            PlayerGestureZone.Volume
        } else {
            PlayerGestureZone.Brightness
        }
    }

    /**
     * Background containers forward touches to the player gesture handler; clickable
     * controls and buttons keep their own touch targets so taps, focus, dragging and
     * seeking stay untouched.
     */
    fun isGestureEligibleTarget(kind: PlayerGestureTargetKind, isClickable: Boolean): Boolean =
        !isClickable && kind != PlayerGestureTargetKind.InteractiveControl
}
