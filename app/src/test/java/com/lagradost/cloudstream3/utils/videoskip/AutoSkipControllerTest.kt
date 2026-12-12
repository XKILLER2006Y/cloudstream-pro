package com.lagradost.cloudstream3.utils.videoskip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSkipControllerTest {
    private var now = 1_000L

    private fun controller() = AutoSkipController { now }

    private fun settings(
        enabled: Boolean = true,
        types: Set<SkipType> = SkipType.entries.toSet(),
        countdownSeconds: Int = 5,
    ) = AutoSkipSettings(enabled, types, countdownSeconds)

    private fun stamp(
        type: SkipType = SkipType.Opening,
        start: Long = 60_000L,
        end: Long = 150_000L,
        skipToNextEpisode: Boolean = false,
    ) = VideoSkipStamp(
        timestamp = SkipStamp(type, start, end),
        skipToNextEpisode = skipToNextEpisode,
        source = "test",
    )

    @Test
    fun `allowed type starts a countdown at the configured duration`() {
        val controller = controller()
        val state = controller.onTimestamp(stamp(), settings(), 60_000L, isPaused = false)

        assertEquals(stamp(), state.timestamp)
        assertEquals(5_000L, state.countdownRemainingMs)
        assertFalse(state.shouldSkip)
        assertTrue(state.isCountingDown)
    }

    @Test
    fun `button seconds round up and clamp at zero`() {
        fun seconds(remainingMs: Long?) =
            SkipUiState(countdownRemainingMs = remainingMs).countdownSecondsLeft

        assertEquals(5, seconds(5_000L))
        assertEquals(5, seconds(4_001L))
        assertEquals(2, seconds(1_500L))
        assertEquals(1, seconds(1L))
        assertEquals(1, seconds(999L))
        assertEquals(0, seconds(0L))
        assertEquals(0, seconds(-250L))
        assertNull(seconds(null))
    }

    @Test
    fun `countdown expires and asks for a skip until acknowledged`() {
        val controller = controller()
        controller.onTimestamp(stamp(), settings(), 60_000L, isPaused = false)
        now += 5_000L

        val expired = controller.onTick()
        assertTrue(expired.shouldSkip)
        assertEquals(0L, expired.countdownRemainingMs)

        // Repeating the signal is harmless until the player acknowledges it.
        assertTrue(controller.onTick().shouldSkip)

        val cleared = controller.onSkipped()
        assertNull(cleared.timestamp)
        assertFalse(cleared.shouldSkip)
    }

    @Test
    fun `re-reporting the visible timestamp does not restart the countdown`() {
        val controller = controller()
        val timestamp = stamp()
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        now += 3_000L
        assertEquals(2_000L, controller.onTick().countdownRemainingMs)

        val repeated = controller.onTimestamp(timestamp, settings(), 61_000L, isPaused = false)
        assertEquals(2_000L, repeated.countdownRemainingMs)
        assertFalse(repeated.shouldSkip)
    }

    @Test
    fun `re-reporting the timestamp after expiry keeps the pending skip`() {
        val controller = controller()
        val timestamp = stamp()
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        now += 5_000L
        assertTrue(controller.onTick().shouldSkip)

        val repeated = controller.onTimestamp(timestamp, settings(), 60_500L, isPaused = false)
        assertTrue(repeated.shouldSkip)

        controller.onSkipped()
        assertFalse(
            controller.onTimestamp(timestamp, settings(), 60_500L, isPaused = false).shouldSkip
        )
    }

    @Test
    fun `entering while paused shows a manual button`() {
        val state = controller().onTimestamp(stamp(), settings(), 60_000L, isPaused = true)

        assertEquals(stamp(), state.timestamp)
        assertNull(state.countdownRemainingMs)
        assertFalse(state.shouldSkip)
    }

    @Test
    fun `disabled auto skip shows a manual button`() {
        val state = controller().onTimestamp(
            stamp(),
            settings(enabled = false),
            60_000L,
            isPaused = false,
        )

        assertEquals(stamp(), state.timestamp)
        assertNull(state.countdownRemainingMs)
    }

    @Test
    fun `types outside the enabled set show a manual button`() {
        val state = controller().onTimestamp(
            stamp(type = SkipType.Credits),
            settings(types = setOf(SkipType.Opening, SkipType.Ending)),
            60_000L,
            isPaused = false,
        )

        assertEquals(stamp(type = SkipType.Credits), state.timestamp)
        assertNull(state.countdownRemainingMs)
    }

    @Test
    fun `pausing cancels the countdown and declines the window`() {
        val controller = controller()
        val timestamp = stamp()
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        now += 2_000L
        controller.onTick()

        val paused = controller.onPause()
        assertNull(paused.countdownRemainingMs)
        assertFalse(paused.shouldSkip)

        now += 10_000L
        assertFalse(controller.onTick().shouldSkip)

        // Re-entering the same window shows manual skip, not a fresh countdown.
        val reentered = controller.onTimestamp(timestamp, settings(), 61_000L, isPaused = false)
        assertNull(reentered.countdownRemainingMs)
        assertFalse(reentered.shouldSkip)
    }

    @Test
    fun `interaction cancels the countdown and declines the window`() {
        val controller = controller()
        val timestamp = stamp()
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        controller.onInteraction()

        now += 10_000L
        assertFalse(controller.onTick().shouldSkip)

        val reentered = controller.onTimestamp(timestamp, settings(), 60_500L, isPaused = false)
        assertNull(reentered.countdownRemainingMs)
    }

    @Test
    fun `leaving the window hides the button`() {
        val controller = controller()
        val timestamp = stamp(end = 150_000L)
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)

        val left = controller.onPosition(150_000L)
        assertNull(left.timestamp)
        assertNull(left.countdownRemainingMs)
        assertFalse(left.shouldSkip)

        assertNull(controller.onTimestamp(null, settings(), 150_000L, isPaused = false).timestamp)
    }

    @Test
    fun `position inside the window keeps the button`() {
        val controller = controller()
        controller.onTimestamp(stamp(), settings(), 60_000L, isPaused = false)
        now += 2_000L
        controller.onTick()

        val inside = controller.onPosition(90_000L)
        assertEquals(stamp(), inside.timestamp)
        assertTrue(inside.isCountingDown)
    }

    @Test
    fun `backward seek re-arms a declined window`() {
        val controller = controller()
        val timestamp = stamp(start = 60_000L, end = 150_000L)
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        controller.onInteraction()
        assertNull(
            controller.onTimestamp(timestamp, settings(), 61_000L, isPaused = false)
                .countdownRemainingMs
        )

        // Seek back before the window: the decline no longer applies.
        controller.onPosition(58_000L)
        val rearmed = controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        assertEquals(5_000L, rearmed.countdownRemainingMs)
    }

    @Test
    fun `backward seek clears a decline even after the window was left`() {
        val controller = controller()
        val timestamp = stamp(start = 60_000L, end = 150_000L)
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        controller.onInteraction()

        // Leave the window, then seek back before it; no timestamp is visible during the seek.
        assertNull(controller.onPosition(150_000L).timestamp)
        assertNull(controller.onPosition(50_000L).timestamp)

        val rearmed = controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        assertEquals(5_000L, rearmed.countdownRemainingMs)
    }

    @Test
    fun `zero countdown skips immediately`() {
        val state = controller().onTimestamp(
            stamp(),
            settings(countdownSeconds = 0),
            60_000L,
            isPaused = false,
        )

        assertTrue(state.shouldSkip)
        assertEquals(0L, state.countdownRemainingMs)
    }

    @Test
    fun `negative countdown behaves like zero`() {
        val state = controller().onTimestamp(
            stamp(),
            settings(countdownSeconds = -3),
            60_000L,
            isPaused = false,
        )

        assertTrue(state.shouldSkip)
    }

    @Test
    fun `a new timestamp replaces the previous countdown`() {
        val controller = controller()
        controller.onTimestamp(stamp(type = SkipType.Opening), settings(), 60_000L, false)
        now += 3_000L
        controller.onTick()

        val next = controller.onTimestamp(
            stamp(type = SkipType.Ending, start = 1_300_000L, end = 1_400_000L),
            settings(),
            1_300_000L,
            false,
        )

        assertEquals(SkipType.Ending, next.timestamp?.timestamp?.type)
        assertEquals(5_000L, next.countdownRemainingMs)
    }

    @Test
    fun `reset clears the declined marker`() {
        val controller = controller()
        val timestamp = stamp()
        controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        controller.onInteraction()
        controller.reset()

        val rearmed = controller.onTimestamp(timestamp, settings(), 60_000L, isPaused = false)
        assertEquals(5_000L, rearmed.countdownRemainingMs)
    }

    @Test
    fun `reset hides the current window`() {
        val controller = controller()
        controller.onTimestamp(stamp(), settings(), 60_000L, isPaused = false)
        controller.reset()

        val state = controller.currentState()
        assertNull(state.timestamp)
        assertFalse(state.shouldSkip)
    }
}
