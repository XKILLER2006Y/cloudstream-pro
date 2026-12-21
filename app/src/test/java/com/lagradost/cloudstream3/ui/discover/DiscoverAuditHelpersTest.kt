package com.lagradost.cloudstream3.ui.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverAuditHelpersTest {

    @Test
    fun loadMoreFailureKeepsPageAndHasNextThenRetryRequestsSameNextPage() {
        val state = DiscoverLoadState()

        // First page succeeds.
        assertEquals(1, state.begin(reset = true))
        state.onSuccess(page = 1, pageHasNext = true)
        assertEquals(1, state.currentPage)
        assertTrue(state.hasNext)
        assertTrue(state.hasLoaded)
        assertTrue(state.canLoadMore())
        assertFalse(state.loadFailed)
        assertFalse(state.loadMoreFailed)

        // Second page fails: still hasNext/page 1, with error footer possible.
        assertEquals(2, state.begin(reset = false))
        state.onFailure(hasItems = true)
        assertFalse(state.isLoading)
        assertEquals(1, state.currentPage)
        assertTrue(state.hasNext)
        assertTrue(state.loadMoreFailed)
        assertFalse(state.loadFailed)
        assertFalse("Scroll should not hammer the failing endpoint", state.canLoadMore())

        // Retry requests the same next page and clears the footer.
        assertEquals(2, state.begin(reset = false))
        assertTrue(state.isLoading)
        assertFalse(state.loadMoreFailed)
        state.onSuccess(page = 2, pageHasNext = false)
        assertEquals(2, state.currentPage)
        assertFalse(state.hasNext)
        assertFalse(state.loadMoreFailed)
    }

    @Test
    fun firstPageFailureUsesFullScreenErrorAndRetryResetsToPageOne() {
        val state = DiscoverLoadState()

        assertEquals(1, state.begin(reset = true))
        state.onFailure(hasItems = false)
        assertTrue(state.loadFailed)
        assertFalse(state.loadMoreFailed)
        assertFalse(state.isLoading)
        assertEquals(0, state.currentPage)

        assertEquals(1, state.begin(reset = true))
        assertFalse(state.loadFailed)
        state.onSuccess(page = 1, pageHasNext = false)
        assertTrue(state.hasLoaded)
        assertFalse(state.canLoadMore())
    }

    @Test
    fun beginIgnoresOverlappingLoadAndFullResetClearsDividerState() {
        val state = DiscoverLoadState()
        assertEquals(1, state.begin(reset = true))
        assertNull("Already loading", state.begin(reset = false))

        state.onSuccess(page = 1, pageHasNext = true)
        assertEquals(2, state.begin(reset = false))
        state.onFailure(hasItems = true)
        assertTrue(state.loadMoreFailed)

        state.reset()
        assertFalse(state.isLoading)
        assertFalse(state.loadFailed)
        assertFalse(state.loadMoreFailed)
        assertFalse(state.hasLoaded)
        assertFalse(state.hasNext)
        assertEquals(0, state.currentPage)
    }
}
