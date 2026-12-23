package com.lagradost.cloudstream3.services

import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadPauseCause
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType

/**
 * Pause-cause sets for DownloadQueueService. Collections.synchronizedSet only
 * synchronizes individual calls; every compound read, iteration and write must
 * hold this class's one monitor instead. All mutating helpers acquire it.
 *
 * The monitor is intentionally memory-only: callers must not hold it across
 * SharedPreferences, resume-package lookup, queue mutation or event dispatch.
 * Auto-resume dispatch is guarded by an epoch token, and network-pause event
 * dispatch is tagged on the dispatching thread, so concurrent user actions are
 * still detected without holding the monitor across callbacks.
 */
internal class DownloadPauseRegistry {
    private val lock = Any()
    private val autoPausedIds = mutableSetOf<Int>()
    private val userPausedIds = mutableSetOf<Int>()
    private val interventionEpochs = mutableMapOf<Int, Long>()
    private val userPauseEpochs = mutableMapOf<Int, Long>()
    private var epochCounter = 0L

    // Pause events marked here are dispatched by the service itself (network
    // auto-pause or repair of a race) and must not be re-recorded as new user
    // actions by the listener. A marker is per-thread and consumed once, so a
    // user Pause arriving on another thread always records the user action.
    private val networkPauseDispatchThread = ThreadLocal<MutableSet<Int>?>()

    // Same per-thread marker for an automatic Resume event, so its service
    // listener does not clear a user pause that raced with the auto-resume.
    private val autoResumeDispatchThread = ThreadLocal<MutableSet<Int>?>()

    fun <T> locked(block: () -> T): T = synchronized(lock, block)

    fun pauseCauseFor(id: Int): DownloadPauseCause? = locked {
        when {
            id in userPausedIds -> DownloadPauseCause.User
            id in autoPausedIds -> DownloadPauseCause.Auto
            else -> null
        }
    }

    fun hasPendingNetworkResume(
        statuses: Map<Int, DownloadType>,
    ): Boolean = locked {
        autoPausedIds.any { it !in userPausedIds } ||
            statuses.any { (id, status) ->
                status == DownloadType.IsPaused && id !in userPausedIds
            }
    }

    fun snapshotUserPaused(): Set<Int> = locked { userPausedIds.toSet() }

    fun hasAutoPaused(): Boolean = locked { autoPausedIds.isNotEmpty() }

    fun hasPendingAutoPause(): Boolean = locked {
        autoPausedIds.any { it !in userPausedIds }
    }

    fun restorePauseState(
        stored: Map<Int, DownloadPauseCause>,
        validIds: Set<Int>,
        applyUserPausedStatus: (Int) -> Unit,
    ): Set<Int> = locked {
        val staleIds = VideoDownloadManager.restorePauseState(
            stored = stored,
            validIds = validIds,
            userPausedIds = userPausedIds,
            autoPausedIds = autoPausedIds,
        )
        for (id in userPausedIds) {
            applyUserPausedStatus(id)
        }
        staleIds
    }

    fun beginNetworkPause(id: Int, status: DownloadType?): Long? = locked {
        val active = status == DownloadType.IsDownloading ||
            status == DownloadType.IsPending ||
            status == null
        if (active && id !in userPausedIds) {
            autoPausedIds.add(id)
            // Invalidate any auto-resume claim that was already in flight.
            bumpInterventionEpochLocked(id)
        } else {
            null
        }
    }

    fun tryBeginNetworkPause(id: Int, status: DownloadType?): Boolean =
        beginNetworkPause(id, status) != null

    /**
     * Marks the current thread as dispatching the automatic network Pause for
     * [id]. The marker is consumed exactly once by the service listener and is
     * removed in all cases when [block] returns.
     */
    fun <T> withNetworkPauseDispatch(id: Int, block: () -> T): T {
        val ids = networkPauseDispatchThread.get() ?: mutableSetOf<Int>().also {
            networkPauseDispatchThread.set(it)
        }
        ids.add(id)
        try {
            return block()
        } finally {
            ids.remove(id)
            if (ids.isEmpty()) networkPauseDispatchThread.remove()
        }
    }

    fun consumeNetworkPauseDispatch(id: Int): Boolean {
        return consumeThreadDispatch(networkPauseDispatchThread, id)
    }

    fun <T> withAutoResumeDispatch(id: Int, block: () -> T): T {
        val ids = autoResumeDispatchThread.get() ?: mutableSetOf<Int>().also {
            autoResumeDispatchThread.set(it)
        }
        ids.add(id)
        try {
            return block()
        } finally {
            ids.remove(id)
            if (ids.isEmpty()) autoResumeDispatchThread.remove()
        }
    }

    fun consumeAutoResumeDispatch(id: Int): Boolean {
        return consumeThreadDispatch(autoResumeDispatchThread, id)
    }

    private fun consumeThreadDispatch(marker: ThreadLocal<MutableSet<Int>?>, id: Int): Boolean {
        val ids = marker.get() ?: return false
        val removed = ids.remove(id)
        if (ids.isEmpty()) marker.remove()
        return removed
    }

    private fun bumpInterventionEpochLocked(id: Int): Long {
        val epoch = ++epochCounter
        interventionEpochs[id] = epoch
        return epoch
    }

    fun markUserPaused(id: Int): Long {
        return locked {
            autoPausedIds.remove(id)
            userPausedIds.add(id)
            val epoch = bumpInterventionEpochLocked(id)
            userPauseEpochs[id] = epoch
            epoch
        }
    }

    fun markStopped(id: Int) {
        locked {
            autoPausedIds.remove(id)
            userPausedIds.remove(id)
            bumpInterventionEpochLocked(id)
        }
    }

    /**
     * [automatic] is true when the Resume event came from auto-resume. That
     * listener must not clear a user Pause that landed concurrently; manual
     * Resume clears both the user-paused flag and its history.
     */
    fun markResumed(id: Int, automatic: Boolean = false) {
        locked {
            if (!automatic) {
                autoPausedIds.remove(id)
                userPausedIds.remove(id)
                userPauseEpochs.remove(id)
                bumpInterventionEpochLocked(id)
            }
            // Automatic Resume belongs to a claim that already removed the
            // pre-existing auto pause. A newer auto pause or user pause added
            // while dispatch was in flight must survive this listener, and a
            // manual Resume invalidates any in-flight auto-resume claim.
        }
    }

    fun markFailedOffline(id: Int) {
        locked {
            if (id !in userPausedIds) {
                autoPausedIds.add(id)
                bumpInterventionEpochLocked(id)
            }
        }
    }

    fun markTerminal(id: Int) {
        locked {
            autoPausedIds.remove(id)
            userPausedIds.remove(id)
            bumpInterventionEpochLocked(id)
        }
    }

    fun isUserPaused(id: Int): Boolean = locked { id in userPausedIds }

    fun isAutoPaused(id: Int): Boolean = locked { id in autoPausedIds }

    fun isEligibleForAutoResume(id: Int, status: DownloadType?): Boolean = locked {
        id !in userPausedIds &&
            (status == DownloadType.IsPaused || id in autoPausedIds)
    }

    /**
     * Claims an auto-resume for dispatch and returns the intervention epoch it
     * was granted under, or null when the download is no longer eligible.
     * A new claim bumps the epoch so any older in-flight claim is invalidated.
     * Callers re-check [isInterventionCurrent] after doing I/O and again
     * after dispatching events; a concurrent user Pause or Stop bumps the epoch
     * and makes the claim stale without blocking either thread.
     */
    fun beginAutoResumeDispatch(id: Int, status: DownloadType?): Long? = locked {
        val eligible = id !in userPausedIds &&
            (status == DownloadType.IsPaused || id in autoPausedIds)
        if (eligible) {
            autoPausedIds.remove(id)
            bumpInterventionEpochLocked(id)
        } else {
            null
        }
    }

    fun beginLingeringAutoResumeDispatch(id: Int): Long? = locked {
        val eligible = id in autoPausedIds && id !in userPausedIds
        if (eligible) {
            autoPausedIds.remove(id)
            bumpInterventionEpochLocked(id)
        } else {
            null
        }
    }

    fun isInterventionCurrent(id: Int, epoch: Long): Boolean = locked {
        (interventionEpochs[id] ?: 0L) == epoch && id !in userPausedIds
    }

    /**
     * Runs a memory-only status update under the epoch check. Returns null when
     * the claim went stale, otherwise the update's return value. Callers must
     * dispatch any status event after this returns so the monitor is never held
     * across a callback.
     */
    fun updateInterventionStatusIfCurrent(
        id: Int,
        epoch: Long,
        update: () -> Boolean,
    ): Boolean? = locked {
        if ((interventionEpochs[id] ?: 0L) == epoch && id !in userPausedIds) {
            update()
        } else {
            null
        }
    }

    /**
     * Claims a repair dispatch for a user Pause that landed after [autoResumeEpoch]
     * was granted, while it is still the latest recorded user action. Returns the
     * user-pause epoch token, or null if a later Resume/Stop superseded it.
     */
    fun beginUserPauseReassertion(id: Int, autoResumeEpoch: Long): Long? = locked {
        val userPauseEpoch = userPauseEpochs[id] ?: return@locked null
        val latestIntervention = interventionEpochs[id] ?: 0L
        if (id in userPausedIds &&
            userPauseEpoch > autoResumeEpoch &&
            latestIntervention == userPauseEpoch
        ) {
            userPauseEpoch
        } else {
            null
        }
    }

    fun isUserPauseReassertionCurrent(id: Int, userPauseEpoch: Long): Boolean = locked {
        id in userPausedIds &&
            userPauseEpochs[id] == userPauseEpoch &&
            (interventionEpochs[id] ?: 0L) == userPauseEpoch
    }

    /**
     * Conditional user-pause status repair used by the reassertion path. The
     * status map write is memory-only; its event is dispatched by the caller
     * after this returns.
     */
    fun updateUserPauseStatusIfCurrent(
        id: Int,
        userPauseEpoch: Long,
        update: () -> Boolean,
    ): Boolean? = locked {
        if (id in userPausedIds &&
            userPauseEpochs[id] == userPauseEpoch &&
            (interventionEpochs[id] ?: 0L) == userPauseEpoch
        ) {
            update()
        } else {
            null
        }
    }

    fun snapshotAutoPaused(): Set<Int> = locked { autoPausedIds.toSet() }

    fun clear() {
        locked {
            autoPausedIds.clear()
            userPausedIds.clear()
            interventionEpochs.clear()
            userPauseEpochs.clear()
            epochCounter = 0L
        }
        networkPauseDispatchThread.remove()
        autoResumeDispatchThread.remove()
    }
}
