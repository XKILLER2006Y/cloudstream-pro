package com.lagradost.cloudstream3.network

/**
 * The MIME type and optional charset of a `Content-Type` header.
 */
internal data class WebResourceContentType(
    val mimeType: String,
    val charset: String?,
)

private val MIME_TYPE_REGEX = Regex("""^[!#$%&'*+\-.^_`|~0-9A-Za-z]+/[!#$%&'*+\-.^_`|~0-9A-Za-z]+$""")
private val CHARSET_TOKEN_REGEX = Regex("""^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$""")

/**
 * Parses a `Content-Type` header without splitting inside quoted parameters.
 *
 * Values such as `text/html; charset=utf-8; boundary="a;b"` keep their MIME
 * type and charset. Empty or malformed headers fall back to
 * `application/octet-stream` with no charset.
 */
internal fun parseWebResourceContentType(header: String?): WebResourceContentType {
    if (header.isNullOrBlank()) {
        return WebResourceContentType("application/octet-stream", null)
    }

    val segments = splitHeaderParameters(header)
    val mimeType = segments.firstOrNull()
        ?.trim()
        ?.takeIf { MIME_TYPE_REGEX.matches(it) }
        ?: "application/octet-stream"

    var charset: String? = null
    for (segment in segments.drop(1)) {
        val equals = segment.indexOf('=')
        if (equals <= 0) continue
        val name = segment.substring(0, equals).trim()
        if (!name.equals("charset", ignoreCase = true)) continue
        val value = unquoteHeaderValue(segment.substring(equals + 1).trim())
        if (value != null && CHARSET_TOKEN_REGEX.matches(value)) {
            charset = value
            break
        }
    }

    return WebResourceContentType(mimeType, charset)
}

private fun splitHeaderParameters(header: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var quoted = false
    var index = 0
    while (index < header.length) {
        val ch = header[index]
        if (quoted && ch == '\\' && index + 1 < header.length) {
            current.append(ch)
            current.append(header[index + 1])
            index += 2
            continue
        }
        if (ch == '"') {
            quoted = !quoted
        }
        if (ch == ';' && !quoted) {
            result.add(current.toString())
            current.setLength(0)
        } else {
            current.append(ch)
        }
        index++
    }
    result.add(current.toString())
    return result
}

private fun unquoteHeaderValue(value: String): String? {
    if (value.isEmpty()) return null
    val startsQuoted = value.startsWith("\"")
    val endsQuoted = value.endsWith("\"")
    if (startsQuoted != endsQuoted) return null
    if (startsQuoted) {
        if (value.length < 2) return null
        val inner = value.substring(1, value.length - 1)
        val builder = StringBuilder()
        var index = 0
        while (index < inner.length) {
            val ch = inner[index]
            if (ch == '\\' && index + 1 < inner.length) {
                builder.append(inner[index + 1])
                index += 2
            } else {
                builder.append(ch)
                index++
            }
        }
        return builder.toString().trim().takeIf { it.isNotEmpty() }
    }
    return value
}
