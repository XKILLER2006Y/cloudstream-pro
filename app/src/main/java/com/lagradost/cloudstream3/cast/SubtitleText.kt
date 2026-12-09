package com.lagradost.cloudstream3.cast

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Decodes subtitle bytes the way real subtitle files are encoded, not the way HTTP libraries
 * usually guess: BOM-aware UTF-8/UTF-16, an explicit charset from the response header, strict
 * UTF-8, then a Windows-1252 fallback for legacy SRT files. Without the fallback, every accented
 * character in a CP1252 subtitle becomes a replacement glyph on the TV.
 */
internal object SubtitleText {
    private val WINDOWS_1252: Charset =
        runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

    fun decode(bytes: ByteArray, charsetHeader: String? = null): String {
        if (bytes.isEmpty()) return ""

        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8).removePrefix("\uFEFF")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }

        val declared = declaredCharset(charsetHeader)
        if (declared != null && declared != Charsets.UTF_8) {
            return String(bytes, declared).removePrefix("\uFEFF")
        }

        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: Exception) {
            String(bytes, WINDOWS_1252).removePrefix("\uFEFF")
        }
    }

    /**
     * `charset` is an HTTP parameter: case-insensitive, tolerant of spaces around `=` and of
     * quoted values. Servers write all four combinations (`Charset=`, `charset = "..."`), and a
     * missed declaration turns a legacy CP1250/CP1251/Shift_JIS subtitle into CP1252 mojibake.
     */
    private val CHARSET_PARAM = Regex("""(?i)charset\s*=\s*(?:"([^"]*)"|'([^']*)'|([^;\s]+))""")

    private fun declaredCharset(header: String?): Charset? {
        if (header.isNullOrBlank()) return null
        val match = CHARSET_PARAM.find(header) ?: return null
        val name = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim()
        if (name.isNullOrEmpty()) return null
        return runCatching { Charset.forName(name) }.getOrNull()
    }
}
