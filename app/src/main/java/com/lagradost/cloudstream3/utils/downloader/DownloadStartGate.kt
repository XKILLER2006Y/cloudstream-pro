package com.lagradost.cloudstream3.utils.downloader

/**
 * Serializes the cancel/start handshake for one queued download.
 *
 * The queue registers an [VideoDownloadManager.EpisodeDownloadInstance] before
 * calling `startDownload()`. A cancel can therefore arrive before the download
 * claims its start slot, between claiming it and publishing the resume key, or
 * after the network job has been created. [tryStart] and [cancel] share one
 * lock so at most one of the two wins:
 *
 * - cancel first: [tryStart] returns false and no resume key/file/network work is
 *   created;
 * - start first: [tryStart] returns true and the caller must re-check
 *   [isCancelled] before every observable side effect (key write, job launch).
 *
 * This class is intentionally free of Android APIs so the latch window can be
 * tested on the JVM.
 */
internal class DownloadStartGate {
    private val lock = Any()
    private var cancelled = false
    private var startClaimed = false

    /** Marks the download cancelled. Returns true when no start has been claimed yet. */
    fun cancel(): Boolean = synchronized(lock) {
        cancelled = true
        !startClaimed
    }

    /**
     * Claims the start slot. Returns false when a cancel already won; the caller
     * must not write resume state or start any network work in that case.
     */
    fun tryStart(): Boolean = synchronized(lock) {
        if (cancelled) return false
        startClaimed = true
        true
    }

    val isCancelled: Boolean
        get() = synchronized(lock) { cancelled }
}
