package com.lagradost.cloudstream3.utils

import android.net.Uri
import java.net.URLDecoder

/** A parsed `cloudstreamplayer:` deep link. */
data class PlayerDeepLink(
    val url: String,
    val name: String?,
)

/**
 * Parses `cloudstreamplayer://<url-encoded url>[?name=<title>]`.
 *
 * Opaque links such as `cloudstreamplayer:x` have no authority, and
 * [Uri.getQueryParameter] throws on them. Rejecting anything without a
 * non-blank authority keeps the malformed-link crash away from navigation.
 */
fun parsePlayerDeepLink(raw: String): PlayerDeepLink? {
    val uri = Uri.parse(raw)
    val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return null
    val name = runCatching { uri.getQueryParameter("name") }.getOrNull()
    val url = runCatching { URLDecoder.decode(authority, "UTF-8") }.getOrDefault(authority)
    return PlayerDeepLink(url = url, name = name)
}
