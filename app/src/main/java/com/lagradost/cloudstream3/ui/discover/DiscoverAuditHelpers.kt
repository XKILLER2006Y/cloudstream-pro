package com.lagradost.cloudstream3.ui.discover

/**
 * Pagination state for [DiscoverFragment]. Kept free of Android types so the
 * failure/retry transitions are testable on the JVM.
 */
internal class DiscoverLoadState {
    var currentPage: Int = 0
        private set
    var hasNext: Boolean = false
        private set
    var hasLoaded: Boolean = false
        private set
    var isLoading: Boolean = false
        private set
    var loadFailed: Boolean = false
        private set
    var loadMoreFailed: Boolean = false
        private set

    fun reset() {
        currentPage = 0
        hasNext = false
        hasLoaded = false
        isLoading = false
        loadFailed = false
        loadMoreFailed = false
    }

    fun cancelInFlight() {
        isLoading = false
    }

    fun canLoadMore(): Boolean =
        !isLoading && hasNext && hasLoaded && !loadMoreFailed

    /**
     * Starts a load and returns the page to request, or null when another load
     * is already running. Starting a retry clears the previous error footer.
     */
    fun begin(reset: Boolean): Int? {
        if (isLoading) return null
        isLoading = true
        loadFailed = false
        loadMoreFailed = false
        return if (reset) 1 else currentPage + 1
    }

    fun onSuccess(page: Int, pageHasNext: Boolean) {
        currentPage = page
        hasNext = pageHasNext
        hasLoaded = true
        isLoading = false
        loadFailed = false
        loadMoreFailed = false
    }

    /**
     * Keeps `currentPage` and `hasNext` intact for load-more retries; only a
     * first-page load failure turns into the full-screen error state.
     */
    fun onFailure(hasItems: Boolean) {
        isLoading = false
        if (hasItems) {
            loadMoreFailed = true
        } else {
            loadFailed = true
        }
    }
}
