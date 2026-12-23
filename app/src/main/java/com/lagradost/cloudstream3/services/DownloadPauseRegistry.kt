package com.lagradost.cloudstream3.services

import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadPauseCause
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType

/**
 * Pause-cause sets for DownloadQueueService. Collections.synchronizedSet only
 * synchronizes individual calls; every compound read, iteration and write must
 * hold this class's one monitor instead. All mutating helpers acquire it.
 */
internal class DownloadPauseRegistry {
    private val lock = Any()
    private val autoPausedIds = mutableSetOf<Int>()
    private val networkPauseDispatchIds = mutableSetOf<Int>()
    private val userPausedIds = mutableSetOf<Int>()

    fun <T> locked(block: () -> T): T = synchronized(lock, block)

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

    fun tryBeginNetworkPause(id: Int, status: DownloadType?): Boolean = locked {
        val active = status == DownloadType.IsDownloading ||
            status == DownloadType.IsPending ||
            status == null
        if (active && id !in userPausedIds) {
            autoPausedIds.add(id)
            networkPauseDispatchIds.add(id)
            true
        } else {
            false
        }
    }

    fun finishNetworkPauseDispatch(id: Int) {
        locked { networkPauseDispatchIds.remove(id) }
    }

    fun consumeNetworkPauseDispatch(id: Int): Boolean = locked {
        networkPauseDispatchIds.remove(id)
    }

    fun markUserPaused(id: Int) {
        locked {
            autoPausedIds.remove(id)
            userPausedIds.add(id)
        }
    }

    fun markStopped(id: Int) {
        locked {
            autoPausedIds.remove(id)
            networkPauseDispatchIds.remove(id)
            userPausedIds.remove(id)
        }
    }

    fun markResumed(id: Int) {
        locked {
            autoPausedIds.remove(id)
            networkPauseDispatchIds.remove(id)
            userPausedIds.remove(id)
        }
    }

    fun markFailedOffline(id: Int) {
        locked {
            if (id !in userPausedIds) {
                autoPausedIds.add(id)
            }
        }
    }

    fun markTerminal(id: Int) {
        locked {
            autoPausedIds.remove(id)
            networkPauseDispatchIds.remove(id)
            userPausedIds.remove(id)
        }
    }

    fun isUserPaused(id: Int): Boolean = locked { id in userPausedIds }

    fun isAutoPaused(id: Int): Boolean = locked { id in autoPausedIds }

    fun isEligibleForAutoResume(id: Int, status: DownloadType?): Boolean = locked {
        id !in userPausedIds &&
            (status == DownloadType.IsPaused || id in autoPausedIds)
    }

    fun claimAutoResume(id: Int, status: DownloadType?): Boolean = locked {
        val eligible = id !in userPausedIds &&
            (status == DownloadType.IsPaused || id in autoPausedIds)
        if (eligible) {
            autoPausedIds.remove(id)
        }
        eligible
    }

    fun snapshotAutoPaused(): Set<Int> = locked { autoPausedIds.toSet() }

    fun claimLingeringAutoResume(id: Int): Boolean = locked {
        autoPausedIds.remove(id)
        id !in userPausedIds
    }

    fun clear() {
        locked {
            autoPausedIds.clear()
            networkPauseDispatchIds.clear()
            userPausedIds.clear()
        }
    }
}
