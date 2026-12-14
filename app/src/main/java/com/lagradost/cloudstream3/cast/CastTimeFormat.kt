package com.lagradost.cloudstream3.cast

import java.util.Locale

/**
 * One clock for every cast surface: the mini controller, the full remote and the notification.
 * Hours are always shown so a position never changes width under the seek bar mid-playback.
 */
object CastTimeFormat {
    fun format(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }
}
