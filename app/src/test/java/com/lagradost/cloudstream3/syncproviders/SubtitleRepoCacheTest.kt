package com.lagradost.cloudstream3.syncproviders

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleEntity
import com.lagradost.cloudstream3.subtitles.SubtitleResource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleRepoCacheTest {
    private sealed interface FakeResponse {
        data class Url(val value: String?) : FakeResponse
        data object Failure : FakeResponse
    }

    private class FakeSubtitleApi(
        override val idPrefix: String,
        private val responses: ArrayDeque<FakeResponse>,
    ) : SubtitleAPI() {
        var calls = 0
            private set

        override suspend fun SubtitleResource.getResources(
            auth: AuthData?,
            subtitle: SubtitleEntity
        ) {
            calls++
            when (val response = responses.removeFirstOrNull()) {
                is FakeResponse.Url -> response.value?.let { addUrl(it, "fake") }
                FakeResponse.Failure -> throw IllegalStateException("synthetic provider failure")
                null -> error("Unexpected provider call #$calls")
            }
        }
    }

    private fun entity(prefix: String, data: String) = SubtitleEntity(
        idPrefix = prefix,
        name = "Movie",
        lang = "en",
        data = data,
        type = TvType.Movie,
        source = "Fake",
    )

    @Test
    fun emptyResourceResponsesAreNotCached() = runBlocking {
        val prefix = "fake-empty-${System.nanoTime()}"
        val api = FakeSubtitleApi(
            prefix,
            ArrayDeque(listOf(
                FakeResponse.Url(null),
                FakeResponse.Url(null),
                FakeResponse.Url("https://example.com/subtitles.srt"),
                FakeResponse.Url("https://example.com/should-be-cached.srt"),
            ))
        )
        val repo = SubtitleRepo(api)
        val data = entity(prefix, "movie-1")

        val first = repo.resource(data)
        assertTrue(first.isSuccess)
        assertEquals(0, first.getOrThrow().getSubtitles().size)

        val second = repo.resource(data)
        assertTrue(second.isSuccess)
        assertEquals("An empty resource response must be retried", 2, api.calls)

        val third = repo.resource(data)
        assertTrue(third.isSuccess)
        assertEquals(1, third.getOrThrow().getSubtitles().size)
        assertEquals(3, api.calls)

        val fourth = repo.resource(data)
        assertTrue(fourth.isSuccess)
        assertEquals(1, fourth.getOrThrow().getSubtitles().size)
        assertEquals("A non-empty resource response should be cached", 3, api.calls)
    }

    @Test
    fun failedResourceResponseIsNotCachedAndIsRetried() = runBlocking {
        val prefix = "fake-fail-${System.nanoTime()}"
        val api = FakeSubtitleApi(
            prefix,
            ArrayDeque(listOf(
                FakeResponse.Failure,
                FakeResponse.Url("https://example.com/subtitles.srt"),
            ))
        )
        val repo = SubtitleRepo(api)
        val data = entity(prefix, "movie-2")

        val first = repo.resource(data)
        assertTrue("Provider failures should surface as Result.failure", first.isFailure)

        val second = repo.resource(data)
        assertTrue(second.isSuccess)
        assertEquals(1, second.getOrThrow().getSubtitles().size)
        assertEquals("Failed resource responses must be retried", 2, api.calls)

        val third = repo.resource(data)
        assertTrue(third.isSuccess)
        assertEquals("Successful resource response should then be cached", 2, api.calls)
    }
}
