package com.lagradost.cloudstream3.ui.search

import kotlinx.coroutines.delay

internal object SearchHistoryKey {
    private const val HEX = "0123456789abcdef"

    /**
     * Collision-free storage key for a search query. Query strings such as "Aa" and "BB"
     * share a Java hash code, which used to make one overwrite the other in history.
     */
    fun encode(query: String): String {
        val bytes = query.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out.append(HEX[value ushr 4])
            out.append(HEX[value and 0x0F])
        }
        return out.toString()
    }
}

internal object SearchRequestGuard {
    fun nextGeneration(current: Int): Int = current + 1

    fun isActive(current: Int, expected: Int): Boolean = current == expected
}

internal data class SuggestionRequest(
    val query: String,
    val debounceMs: Long,
)

internal object SearchHistoryStylePolicy {
    fun surface(liquidGlassEnabled: Boolean, lightTheme: Boolean): SearchHistorySurface {
        return if (liquidGlassEnabled && lightTheme) {
            SearchHistorySurface.LIGHT_GLASS
        } else {
            SearchHistorySurface.DEFAULT
        }
    }
}

internal enum class SearchHistorySurface {
    LIGHT_GLASS,
    DEFAULT,
}

internal object SearchSuggestionPolicy {
    const val DEBOUNCE_MS = 300L

    fun shouldFetch(query: String): Boolean = query.isNotBlank() && query.length >= 2

    /**
     * Called at the start of every new query: stale suggestions are cleared
     * synchronously before the debounce/network window, even if the query is too short.
     */
    fun start(
        query: String,
        clear: () -> Unit,
        debounceMs: Long = DEBOUNCE_MS,
    ): SuggestionRequest? {
        clear()
        return if (shouldFetch(query)) SuggestionRequest(query, debounceMs) else null
    }

    suspend fun suggestions(
        request: SuggestionRequest,
        fetch: suspend (String) -> List<String>,
    ): List<String> {
        delay(request.debounceMs)
        return fetch(request.query)
    }
}
