package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.ui.player.PlayerGestureGeometry
import com.lagradost.cloudstream3.ui.player.PlayerGestureInsets
import com.lagradost.cloudstream3.ui.player.PlayerGestureTargetKind
import com.lagradost.cloudstream3.ui.player.PlayerGestureZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Bottom-edge volume/brightness gesture usability: usable start geometry covers the
 * player surface up to system-bar inset boundaries, and vertical swipes work from
 * non-button bottom control backgrounds without stealing button/seek-bar taps.
 */
class PlayerBottomEdgeGestureTest {
    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("../..", relativePath),
        )
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun readProjectFile(relativePath: String): String =
        resolveProjectFile(relativePath).readText().replace("\r\n", "\n")

    @Test
    fun swipeStartSurface_usesFullPlayerBoundsUpToInsetBoundaries() {
        val portraitInsets = PlayerGestureInsets(left = 0, top = 72, right = 0, bottom = 120)
        assertTrue(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 540f, y = 72f, surfaceWidth = 1080, surfaceHeight = 2400, insets = portraitInsets
            )
        )
        assertFalse(
            "Top status-bar inset must not start a gesture",
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 540f, y = 71.9f, surfaceWidth = 1080, surfaceHeight = 2400, insets = portraitInsets
            )
        )
        assertTrue(
            "Bottom boundary just above the system navigation inset is usable",
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 540f, y = 2280f, surfaceWidth = 1080, surfaceHeight = 2400, insets = portraitInsets
            )
        )
        assertFalse(
            "Inside the mandatory bottom navigation inset must be rejected",
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 540f, y = 2280.1f, surfaceWidth = 1080, surfaceHeight = 2400, insets = portraitInsets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 540f, y = 2320f, surfaceWidth = 1080, surfaceHeight = 2400, insets = portraitInsets
            )
        )

        val landscapeInsets = PlayerGestureInsets(left = 0, top = 0, right = 96, bottom = 0)
        assertTrue(
            "Landscape gesture-nav side boundary remains usable right up to the inset",
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 1824f, y = 540f, surfaceWidth = 1920, surfaceHeight = 1080, insets = landscapeInsets
            )
        )
        assertFalse(
            "Landscape side inset must be rejected",
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 1824.1f, y = 540f, surfaceWidth = 1920, surfaceHeight = 1080, insets = landscapeInsets
            )
        )
        assertTrue(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 0f, y = 0f, surfaceWidth = 1920, surfaceHeight = 1080, insets = landscapeInsets
            )
        )
        assertTrue(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 1920f, y = 1080f, surfaceWidth = 1920, surfaceHeight = 1080
            )
        )
    }

    @Test
    fun swipeStartSurface_rejectsOutsideBoundsAndDegenerateGeometry() {
        val insets = PlayerGestureInsets(left = 28, top = 48, right = 28, bottom = 64)
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = -1f, y = 500f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 27f, y = 500f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertTrue(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 28f, y = 500f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 1053f, y = 500f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertTrue(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 1052f, y = 500f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 500f, y = 1857f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertTrue(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 500f, y = 1856f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 0f, y = 0f, surfaceWidth = 0, surfaceHeight = 1920, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 0f, y = 0f, surfaceWidth = 1080, surfaceHeight = 0, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = Float.NaN, y = 500f, surfaceWidth = 1080, surfaceHeight = 1920, insets = insets
            )
        )
        assertFalse(
            PlayerGestureGeometry.isSwipeStartInBounds(
                x = 500f, y = 500f, surfaceWidth = 100, surfaceHeight = 100,
                insets = PlayerGestureInsets(left = 60, right = 60)
            )
        )
    }

    @Test
    fun verticalSwipe_thresholdDirectionAndZones() {
        val width = 1000
        val height = 1000
        // Exactly 2% is not enough; the existing threshold is strictly greater than 2%.
        assertNull(
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 200f, startY = 500f, currentX = 200f, currentY = 480f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
        assertEquals(
            PlayerGestureZone.Brightness,
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 200f, startY = 500f, currentX = 200f, currentY = 479f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
        assertEquals(
            "Swiping down is also a vertical swipe and follows the left/right zone",
            PlayerGestureZone.Volume,
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 800f, startY = 500f, currentX = 800f, currentY = 521f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
        assertNull(
            "Horizontal-only movement must not become a brightness/volume gesture",
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 200f, startY = 500f, currentX = 800f, currentY = 490f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
        assertEquals(
            PlayerGestureZone.Brightness,
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 499f, startY = 100f, currentX = 499f, currentY = 140f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
        assertEquals(
            "Center belongs to the right (volume) half, matching startTouch.x >= width/2",
            PlayerGestureZone.Volume,
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 500f, startY = 100f, currentX = 500f, currentY = 140f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
        assertNull(
            "Disabled vertical swipes must not start",
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 200f, startY = 500f, currentX = 200f, currentY = 400f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = false, isLocked = false
            )
        )
        assertNull(
            "Locked controls must not adjust brightness or volume",
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 200f, startY = 500f, currentX = 200f, currentY = 400f,
                surfaceWidth = width, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = true
            )
        )
        assertNull(
            PlayerGestureGeometry.classifyVerticalSwipe(
                startX = 200f, startY = 500f, currentX = 200f, currentY = 400f,
                surfaceWidth = 0, surfaceHeight = height,
                swipeVerticalEnabled = true, isLocked = false
            )
        )
    }

    @Test
    fun insets_mergeToStrictestBoundaryPerEdge() {
        val bars = PlayerGestureInsets(left = 0, top = 72, right = 96, bottom = 24)
        val mandatoryGestures = PlayerGestureInsets(left = 16, top = 0, right = 0, bottom = 48)
        assertEquals(
            PlayerGestureInsets(left = 16, top = 72, right = 96, bottom = 48),
            PlayerGestureGeometry.strictestInsets(bars, mandatoryGestures),
        )
    }

    @Test
    fun gestureTargets_forwardNonClickableBackgroundOnly() {
        assertTrue(
            PlayerGestureGeometry.isGestureEligibleTarget(
                PlayerGestureTargetKind.PlayerSurface,
                isClickable = false,
            )
        )
        assertTrue(
            PlayerGestureGeometry.isGestureEligibleTarget(
                PlayerGestureTargetKind.BottomControlBackground,
                isClickable = false,
            )
        )
        assertFalse(
            "Clickable controls must keep their own touch handling",
            PlayerGestureGeometry.isGestureEligibleTarget(
                PlayerGestureTargetKind.BottomControlBackground,
                isClickable = true,
            )
        )
        assertFalse(
            PlayerGestureGeometry.isGestureEligibleTarget(
                PlayerGestureTargetKind.InteractiveControl,
                isClickable = false,
            )
        )
    }

    @Test
    fun gestureSource_wiresBackgroundTargetsAndPreservesControlsAndSettings() {
        val helper = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerGestureHelper.kt"
        )
        assertTrue(helper.contains("attachGestureListener(holder, holder)"))
        assertTrue(helper.contains("val controlsContent = controlsScroll?.getChildAt(0)"))
        assertTrue(helper.contains("playerView.bottomPlayerBar"))
        assertTrue(helper.contains("controlsContent,"))
        assertTrue(helper.contains("val eligible = target !== holder && PlayerGestureGeometry.isGestureEligibleTarget("))
        assertTrue(helper.contains("isClickable = target.isClickable"))
        assertTrue(helper.contains("WindowInsets.Type.mandatorySystemGestures()"))
        assertTrue(helper.contains("PlayerGestureGeometry.strictestInsets("))
        assertTrue(helper.contains("isValidTouch(event.x, event.y)"))
        assertTrue(helper.contains("PlayerGestureGeometry.isSwipeStartInBounds("))
        assertTrue(helper.contains("PlayerGestureGeometry.classifyVerticalSwipe("))
        assertTrue(helper.contains("swipeVerticalEnabled = swipeVerticalEnabled"))
        assertTrue(helper.contains("isLocked = isLocked"))
        assertTrue(helper.contains("PlayerGestureZone.Brightness -> TouchAction.Brightness"))
        assertTrue(helper.contains("PlayerGestureZone.Volume -> TouchAction.Volume"))
        assertTrue(helper.contains("offsetLocation("))
        assertTrue(helper.contains("event.rawX - surfaceLocation[0].toFloat()"))
        assertTrue(helper.contains("if (view.height <= 0) return true"))
        assertTrue(helper.contains("if (currentTouchAction == null && swipeHorizontalEnabled && !isLocked)"))
        assertFalse(helper.contains("dispatchTouchEvent"))
        assertFalse(helper.contains("onInterceptTouchEvent"))
        assertFalse(helper.contains("playerView.playerVideoBar"))

        // Interactive controls keep their own listeners/click handling; only
        // non-clickable background containers get the forwarded gesture listener.
        assertFalse(helper.contains("playerPausePlay?.setOnTouchListener"))
        assertFalse(helper.contains("playerLock?.setOnTouchListener"))
        assertFalse(helper.contains("exoProgress?.setOnTouchListener"))
        assertFalse(helper.contains("playerVideoTitleRez?.setOnTouchListener"))
        assertFalse(helper.contains("playerControlsScroll?.setOnTouchListener"))

        val playerView = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerView.kt"
        )
        assertTrue(
            playerView.contains(
                "playerControlsScroll = root.findViewById(R.id.player_controls_scroll)"
            )
        )
        assertTrue(playerView.contains("bottomPlayerBar = root.findViewById(R.id.bottom_player_bar)"))
    }
}
