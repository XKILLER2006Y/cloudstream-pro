package com.lagradost.cloudstream3.ui.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAuditHelpersTest {

    @Test
    fun historyKeyDoesNotCollideForSameHashCodeQueries() {
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val keyA = SearchHistoryKey.encode("Aa")
        val keyB = SearchHistoryKey.encode("BB")
        assertNotEquals(keyA, keyB)
        assertEquals(keyA, SearchHistoryKey.encode("Aa"))
        assertNotEquals(SearchHistoryKey.encode("a/b"), SearchHistoryKey.encode("a_b"))
        assertTrue(keyA.matches(Regex("[0-9a-f]+")))
    }

    @Test
    fun historyStylePolicyAppliesLightGlassOnlyWhenGlassAndLightThemeAreBothActive() {
        assertEquals(SearchHistorySurface.LIGHT_GLASS, SearchHistoryStylePolicy.surface(true, true))
        assertEquals(SearchHistorySurface.DEFAULT, SearchHistoryStylePolicy.surface(true, false))
        assertEquals(SearchHistorySurface.DEFAULT, SearchHistoryStylePolicy.surface(false, true))
        assertEquals(SearchHistorySurface.DEFAULT, SearchHistoryStylePolicy.surface(false, false))
    }

    @Test
    fun suggestionPolicyRequiresTwoNonNullCharacters() {
        assertFalse(SearchSuggestionPolicy.shouldFetch(""))
        assertFalse(SearchSuggestionPolicy.shouldFetch("   "))
        assertFalse(SearchSuggestionPolicy.shouldFetch("a"))
        assertTrue(SearchSuggestionPolicy.shouldFetch("ab"))
        assertTrue(SearchSuggestionPolicy.shouldFetch(" movie "))
    }

    @Test
    fun suggestionsAreDebouncedAndClearedBeforeFetch() = runBlocking {
        val events = mutableListOf<String>()
        val request = SearchSuggestionPolicy.start(
            query = "batman",
            clear = { events += "clear" },
            debounceMs = 1L,
        )
        assertNotNull(request)
        val suggestions = SearchSuggestionPolicy.suggestions(request!!) { query ->
            events += "fetch:$query"
            listOf("Batman", "Batman Begins")
        }

        assertEquals(listOf("clear", "fetch:batman"), events)
        assertEquals(listOf("Batman", "Batman Begins"), suggestions)
    }

    @Test
    fun newQueryClearsStaleSuggestionsBeforeDebounceAndCancelsPreviousJob() = runBlocking {
        var visible: List<String>? = listOf("Previous suggestion")
        var calls = 0
        val request = SearchSuggestionPolicy.start("movie", clear = {
            visible = emptyList()
            calls++
        }, debounceMs = 10_000L)
        assertNotNull(request)
        assertEquals(1, calls)
        assertEquals(emptyList<String>(), visible)

        val job = launch {
            SearchSuggestionPolicy.suggestions(request!!) {
                calls++
                listOf("unexpected")
            }
        }
        delay(20)
        job.cancelAndJoin()

        assertEquals("Cleared before debounce; fetch must not run before debounce elapses", 1, calls)
        assertEquals(emptyList<String>(), visible)
        assertTrue(job.isCancelled)

        // Invalid queries still clear stale suggestions but do not create a request.
        assertNull(SearchSuggestionPolicy.start("a", clear = { visible = emptyList() }))
    }

    @Test
    fun clearingSearchInvalidatesAndCancelsInFlightSuspendingProvider() = runBlocking {
        var currentSearchIndex = 0
        var onGoingSearch: Job? = null
        val posted = mutableListOf<String>()
        val providerStarted = CompletableDeferred<Unit>()
        val providerResult = CompletableDeferred<String>()

        currentSearchIndex = SearchRequestGuard.nextGeneration(currentSearchIndex)
        val oldTicket = currentSearchIndex
        onGoingSearch = launch {
            providerStarted.complete(Unit)
            val result = providerResult.await()
            if (SearchRequestGuard.isActive(currentSearchIndex, oldTicket)) {
                posted += result
            }
        }
        providerStarted.await()

        // Mirrors SearchViewModel.clearSearch().
        currentSearchIndex = SearchRequestGuard.nextGeneration(currentSearchIndex)
        val cancelledJob = onGoingSearch
        cancelledJob.cancel()
        onGoingSearch = null
        cancelledJob.join()

        assertTrue(cancelledJob.isCancelled)
        assertFalse(SearchRequestGuard.isActive(currentSearchIndex, oldTicket))
        // Even if a provider produced a late value, the generation guard drops it.
        if (SearchRequestGuard.isActive(currentSearchIndex, oldTicket)) {
            posted += "late"
        }
        assertTrue(posted.isEmpty())
    }

    @Test
    fun tmdbSuggestionsWithBlankKeyMakeZeroTransportCalls() = runBlocking {
        var transportCalls = 0
        val suggestions = SearchSuggestionApi.getSuggestions(
            query = "batman",
            apiKey = "   ",
            request = {
                transportCalls++
                """{"results":[]}"""
            },
        )

        assertTrue(suggestions.isEmpty())
        assertEquals(0, transportCalls)
    }

    @Test
    fun tmdbSuggestionsWithConfiguredKeyParseAndFilterResults() = runBlocking {
        var transportCalls = 0
        var seenParams: Map<String, String>? = null
        val json =
            """{"results":[
                {"media_type":"movie","title":"The Batman"},
                {"media_type":"tv","name":"Batman: TAS"},
                {"media_type":"person","name":"Batman Actor"},
                {"media_type":"movie","title":"The Batman"}
            ]}"""

        val suggestions = SearchSuggestionApi.getSuggestions(
            query = "batman",
            apiKey = "key",
            request = { params ->
                transportCalls++
                seenParams = params
                json
            },
        )

        assertEquals(1, transportCalls)
        assertEquals("key", seenParams?.get("api_key"))
        assertEquals("batman", seenParams?.get("query"))
        assertEquals(listOf("The Batman", "Batman: TAS"), suggestions)
    }
}
