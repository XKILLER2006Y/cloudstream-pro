package com.lagradost.cloudstream3.ui.search

import com.lagradost.cloudstream3.ui.result.START_ACTION_LOAD_EP
import com.lagradost.cloudstream3.ui.result.START_ACTION_RESUME_LATEST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SearchActionRoutingTest {

    @Test
    fun resumePlaybackActionRoutesToPlayFileNotMetadata() {
        val action = SearchActionRouting.resumePlaybackAction()

        assertEquals(SEARCH_ACTION_PLAY_FILE, action)
        assertEquals(SearchActionRoute.PLAY_FILE, SearchActionRouting.route(action))
        assertNotEquals(SearchActionRoute.SHOW_METADATA, SearchActionRouting.route(action))
    }

    @Test
    fun resultStartActionsDoNotCollideWithSearchActions() {
        val searchActions = listOf(
            SEARCH_ACTION_LOAD,
            SEARCH_ACTION_SHOW_METADATA,
            SEARCH_ACTION_PLAY_FILE,
            SEARCH_ACTION_FOCUSED,
        )

        assertFalse(searchActions.contains(START_ACTION_RESUME_LATEST))
        assertFalse(searchActions.contains(START_ACTION_LOAD_EP))
        assertNotEquals(START_ACTION_RESUME_LATEST, START_ACTION_LOAD_EP)
        assertEquals(SearchActionRoute.NONE, SearchActionRouting.route(START_ACTION_RESUME_LATEST))
        assertEquals(SearchActionRoute.NONE, SearchActionRouting.route(START_ACTION_LOAD_EP))
    }

    @Test
    fun searchActionsMapToDistinctRoutes() {
        assertEquals(SearchActionRoute.LOAD, SearchActionRouting.route(SEARCH_ACTION_LOAD))
        assertEquals(
            SearchActionRoute.SHOW_METADATA,
            SearchActionRouting.route(SEARCH_ACTION_SHOW_METADATA)
        )
        assertEquals(
            SearchActionRoute.PLAY_FILE,
            SearchActionRouting.route(SEARCH_ACTION_PLAY_FILE)
        )
        assertEquals(
            SearchActionRoute.FOCUSED,
            SearchActionRouting.route(SEARCH_ACTION_FOCUSED)
        )
        assertEquals(SearchActionRoute.NONE, SearchActionRouting.route(99))
    }
}
