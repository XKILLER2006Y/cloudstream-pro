package com.lagradost.cloudstream3.utils

import kotlinx.coroutines.CancellationException

/** Runs a best-effort suspend cleanup, logging failures while preserving cancellation. */
internal suspend fun runCleanupSafely(
    onError: (Throwable) -> Unit,
    block: suspend () -> Unit,
) {
    try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        onError(error)
    }
}
