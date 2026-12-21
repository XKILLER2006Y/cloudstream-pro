package com.lagradost.cloudstream3.cast

/** Pure policies for cast request serialization, watchdog, controller and proxy lifecycle. */
internal object CastRequestPolicy {
    enum class WatchdogAction { IGNORE, DISPATCH, FAIL }

    fun isCurrentRequest(requestToken: Long, latestToken: Long): Boolean =
        requestToken != 0L && requestToken == latestToken

    fun shouldDispatchPending(pendingToken: Long, latestToken: Long): Boolean =
        isCurrentRequest(pendingToken, latestToken)

    fun watchdogAction(
        stillPending: Boolean,
        pendingToken: Long,
        latestToken: Long,
        sessionAvailable: Boolean,
    ): WatchdogAction = when {
        !stillPending -> WatchdogAction.IGNORE
        !isCurrentRequest(pendingToken, latestToken) -> WatchdogAction.IGNORE
        sessionAvailable -> WatchdogAction.DISPATCH
        else -> WatchdogAction.FAIL
    }
}

/** Keeps the remote controller open for every live or errored cast state. */
internal object CastControllerPolicy {
    fun shouldKeepOpen(
        activeDevicePresent: Boolean,
        hasErrorMessage: Boolean,
        isBuffering: Boolean,
    ): Boolean = activeDevicePresent || hasErrorMessage || isBuffering
}

/** Decides when an activity resume must reconcile a Cast session that ended in the background. */
internal object CastReconcilePolicy {
    fun shouldCleanupMissingSession(
        contextInitialized: Boolean,
        stateThinksCastActive: Boolean,
    ): Boolean = contextInitialized && stateThinksCastActive

    fun shouldReattach(
        sessionPresent: Boolean,
        alreadyMonitoring: Boolean,
    ): Boolean = sessionPresent && !alreadyMonitoring
}

/** Lifetime rules for LAN proxy sessions and the foreground service that owns them. */
internal object CastProxySessionPolicy {
    const val BROWSER_IDLE_TIMEOUT_MS = 5 * 60_000L
    const val SESSION_MAINTENANCE_INTERVAL_MS = 15_000L

    fun effectiveActivityMs(createdAtMs: Long, lastClientActivityMs: Long): Long =
        maxOf(createdAtMs, lastClientActivityMs)

    fun isBrowserSessionExpired(
        createdAtMs: Long,
        lastClientActivityMs: Long,
        nowMs: Long,
        idleTimeoutMs: Long = BROWSER_IDLE_TIMEOUT_MS,
    ): Boolean = nowMs - effectiveActivityMs(createdAtMs, lastClientActivityMs) >= idleTimeoutMs

    /** Browser sessions that have already been fetched at least once. */
    fun hasSeenRequest(lastClientActivityMs: Long): Boolean = lastClientActivityMs > 0L

    fun shouldStopService(castNeedsProxy: Boolean, remainingSessions: Int): Boolean =
        !castNeedsProxy && remainingSessions <= 0

    fun shouldStopServerOnServiceDestroyed(
        castNeedsProxy: Boolean,
        hasSessions: Boolean,
    ): Boolean = !castNeedsProxy || !hasSessions
}
