package com.lagradost.cloudstream3.ui.player

import kotlinx.coroutines.Job

/**
 * Gate for notification large-icon loading.
 *
 * Only one artwork job may be in flight at a time. A newer request or a player change invalidates
 * the previous generation and cancels its job, and the generation is checked atomically before a
 * bitmap is handed back so a slow poll cannot update a stale notification or player.
 */
internal class NotificationPreviewGate {
    private val lock = Any()
    private var generation = 0L
    private var activePlayer: Any? = null
    private var currentJob: Job? = null

    /** Starts a new request generation and cancels any previous in-flight job. */
    fun beginRequest(player: Any): Long = synchronized(lock) {
        activePlayer = player
        generation += 1L
        currentJob?.cancel()
        currentJob = null
        generation
    }

    /** Returns false and cancels [job] when [token] was already superseded. */
    fun attachJob(token: Long, job: Job): Boolean = synchronized(lock) {
        if (token != generation) {
            job.cancel()
            false
        } else {
            if (currentJob !== job) {
                currentJob?.cancel()
                currentJob = job
            }
            true
        }
    }

    fun isCurrent(token: Long, player: Any): Boolean = synchronized(lock) {
        token == generation && activePlayer === player
    }

    /**
     * Runs [deliver] only when [token] still belongs to the latest request for [player]. Keeping
     * the check and callback under the lock makes it impossible for a superseded job to deliver
     * after a newer request has started.
     */
    fun deliverIfCurrent(token: Long, player: Any, deliver: () -> Unit): Boolean =
        synchronized(lock) {
            if (token == generation && activePlayer === player) {
                deliver()
                true
            } else {
                false
            }
        }

    fun finish(token: Long) = synchronized(lock) {
        if (token == generation) {
            currentJob = null
        }
    }

    fun cancel() = synchronized(lock) {
        generation += 1L
        activePlayer = null
        currentJob?.cancel()
        currentJob = null
    }
}
