package com.lagradost.cloudstream3.utils

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Reads at most [maxBytes] bytes from [input] and decodes them as UTF-8.
 * Throws when the payload exceeds the limit instead of allocating without bound.
 */
internal fun readBoundedText(
    input: InputStream,
    maxBytes: Int = BackupUtils.MAX_BACKUP_BYTES,
): String {
    require(maxBytes > 0) { "maxBytes must be positive" }
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) {
            throw IOException("Backup file exceeds the ${maxBytes}-byte limit")
        }
        output.write(buffer, 0, read)
    }
    return output.toByteArray().toString(Charsets.UTF_8)
}
