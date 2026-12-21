package com.lagradost.cloudstream3.utils.downloader

/**
 * Pure HTTP byte-range math shared by [DownloadManager] and JVM tests.
 *
 * Ranges are half-open `[startByte, endByte)`; HTTP `Range` is inclusive, so the end sent to the
 * server is `endByte - 1`. A null [endByte] means "until end of file" and produces an open range.
 */
object DownloadRangePolicy {
    fun stopAt(endByte: Long?): Long = endByte ?: Long.MAX_VALUE

    /** Whether a request still needs to be issued for [currentByte] given an optional [endByte]. */
    fun shouldDispatch(currentByte: Long, endByte: Long?): Boolean =
        currentByte < stopAt(endByte)

    fun rangeHeader(startByte: Long, endByte: Long?): String =
        "bytes=$startByte-${endByte?.minus(1)?.toString() ?: ""}"
}
