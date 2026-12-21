package com.lagradost.cloudstream3.services

/**
 * Safe-mode gate for background subscription work.
 *
 * A bad plugin that crashes at startup must not be retried from WorkManager in
 * the background, where the user cannot reach the safe-mode dialog.
 */
object SubscriptionWorkerPolicy {
    fun shouldSkipPluginWork(lastError: String?, safeModeFilePresent: Boolean): Boolean =
        lastError != null || safeModeFilePresent
}
