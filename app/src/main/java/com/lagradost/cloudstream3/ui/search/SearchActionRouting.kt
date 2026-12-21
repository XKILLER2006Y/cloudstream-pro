package com.lagradost.cloudstream3.ui.search

internal enum class SearchActionRoute {
    LOAD,
    PLAY_FILE,
    SHOW_METADATA,
    FOCUSED,
    NONE,
}

internal object SearchActionRouting {
    fun route(action: Int): SearchActionRoute = when (action) {
        SEARCH_ACTION_LOAD -> SearchActionRoute.LOAD
        SEARCH_ACTION_PLAY_FILE -> SearchActionRoute.PLAY_FILE
        SEARCH_ACTION_SHOW_METADATA -> SearchActionRoute.SHOW_METADATA
        SEARCH_ACTION_FOCUSED -> SearchActionRoute.FOCUSED
        else -> SearchActionRoute.NONE
    }

    /** Resume-watching UI must send the play action, never the metadata action. */
    fun resumePlaybackAction(): Int = SEARCH_ACTION_PLAY_FILE
}
