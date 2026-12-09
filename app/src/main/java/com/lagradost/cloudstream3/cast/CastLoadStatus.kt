package com.lagradost.cloudstream3.cast

/**
 * Pure mapping from a Cast media-load status code to "this load failed, try the fallback".
 *
 * Lives outside CastHelper so it can be unit tested without the Google Cast runtime on the JVM
 * classpath. The constants mirror com.google.android.gms.cast.CastStatusCodes (public, stable).
 */
internal object CastLoadStatus {
    private const val SUCCESS = 0
    private const val INTERRUPTED = 14
    private const val CANCELED = 2002
    private const val REPLACED = 2103

    /**
     * CANCELED, INTERRUPTED and REPLACED mean a newer request already owns the session; retrying
     * them would fight that request. Every other non-success code is a real load failure that
     * must trigger mirror fallback or DLNA handoff.
     */
    fun isFailure(statusCode: Int): Boolean = when (statusCode) {
        SUCCESS,
        CANCELED,
        INTERRUPTED,
        REPLACED -> false

        else -> true
    }
}
