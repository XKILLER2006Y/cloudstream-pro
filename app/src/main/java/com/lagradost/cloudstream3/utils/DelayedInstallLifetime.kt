package com.lagradost.cloudstream3.utils

/**
 * Identity + lifetime guard for the static delayed PackageInstaller session.
 *
 * The session is process-wide, so a recreated service must not close a newer
 * installer's session, and a session abandoned by an old service must expire
 * instead of staying open forever.
 */
class DelayedInstallLifetime(
    private val owner: Any,
    private val createdAtMs: Long = System.currentTimeMillis(),
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) {
    fun matches(candidate: Any?): Boolean = candidate === owner

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAtMs >= maxAgeMs

    companion object {
        const val DEFAULT_MAX_AGE_MS = 10 * 60 * 1000L
    }
}
