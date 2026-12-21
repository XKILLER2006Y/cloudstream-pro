package com.lagradost.cloudstream3.ui.library

import com.lagradost.cloudstream3.syncproviders.SyncRepo

internal data class LibrarySortDecision(
    val method: ListSorting,
    val query: String?,
    /** Null when the mode must not be persisted (transient search ranking). */
    val persistMode: Int?,
    val currentMethod: ListSorting,
)

internal object LibrarySortPolicy {
    fun onRequest(
        requested: ListSorting,
        query: String?,
        persistedMode: Int,
        supported: List<ListSorting>,
    ): LibrarySortDecision {
        val normalizedQuery = query?.takeIf { it.isNotBlank() }
        if (requested == ListSorting.Query) {
            if (normalizedQuery != null) {
                // Search ranking is transient and must never overwrite the saved sort.
                return LibrarySortDecision(
                    method = ListSorting.Query,
                    query = normalizedQuery,
                    persistMode = null,
                    currentMethod = ListSorting.Query,
                )
            }
            val restored = ListSorting.entries.getOrNull(persistedMode)
                ?.takeIf { it != ListSorting.Query && (supported.isEmpty() || it in supported) }
                ?: ListSorting.Query
            return LibrarySortDecision(
                method = restored,
                query = null,
                persistMode = null,
                currentMethod = restored,
            )
        }

        return LibrarySortDecision(
            method = requested,
            query = null,
            persistMode = requested.ordinal,
            currentMethod = requested,
        )
    }

    fun onReload(
        persistedMode: Int,
        supported: List<ListSorting>,
        pending: LibrarySortDecision?,
    ): LibrarySortDecision {
        if (pending != null) return pending
        val desired = ListSorting.entries.getOrNull(persistedMode)
        val method = if (
            desired != null &&
            desired != ListSorting.Query &&
            (supported.isEmpty() || desired in supported)
        ) {
            desired
        } else {
            ListSorting.Query
        }
        return LibrarySortDecision(
            method = method,
            query = null,
            persistMode = null,
            currentMethod = method,
        )
    }
}

internal object LibrarySyncPolicy {
    fun resolve(availableApis: List<SyncRepo>, lastSelection: String?): SyncRepo? {
        return availableApis.firstOrNull { it.name == lastSelection } ?: availableApis.firstOrNull()
    }
}
