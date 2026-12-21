package com.lagradost.cloudstream3.utils.downloader

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsFinalizationWaitTest {

    @Test
    fun awaitsWorkersAndCancelledHelpersBeforeReturning() = runBlocking {
        val cleanup = mutableListOf<String>()

        val workers = listOf(
            launch {
                delay(25)
                cleanup += "worker0"
            },
            launch {
                delay(10)
                cleanup += "worker1"
            },
        )
        val refresher = launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    delay(30)
                    cleanup += "refresher"
                }
            }
        }
        val fileChecker = launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    delay(30)
                    cleanup += "fileChecker"
                }
            }
        }

        yield()
        delay(2)
        assertTrue("helpers should be suspended before finalization", cleanup.isEmpty())
        assertTrue("helpers should still be running before finalization", refresher.isActive && fileChecker.isActive)

        VideoDownloadManager.awaitHlsTasksBeforeFinalization(workers, refresher, fileChecker)

        assertTrue(workers.all { it.isCompleted })
        assertTrue(refresher.isCancelled && refresher.isCompleted)
        assertTrue(fileChecker.isCancelled && fileChecker.isCompleted)
        assertEquals(4, cleanup.size)
        assertTrue(cleanup.containsAll(listOf("worker0", "worker1", "refresher", "fileChecker")))
        assertFalse(refresher.isActive)
    }

    @Test
    fun acceptsMissingRefresherAndEmptyWorkerList() = runBlocking {
        val cleanup = mutableListOf<String>()
        val fileChecker = launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    delay(10)
                    cleanup += "fileChecker"
                }
            }
        }
        yield()

        VideoDownloadManager.awaitHlsTasksBeforeFinalization(emptyList(), null, fileChecker)

        assertTrue(fileChecker.isCancelled && fileChecker.isCompleted)
        assertEquals(listOf("fileChecker"), cleanup)
    }
}
