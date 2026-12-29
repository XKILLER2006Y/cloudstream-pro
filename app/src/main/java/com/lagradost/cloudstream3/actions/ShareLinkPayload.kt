package com.lagradost.cloudstream3.actions

data class ShareLinkPayload(val url: String, val subject: String?)

object ShareLinkPayloadFactory {
    fun create(url: String?, title: String?): ShareLinkPayload? {
        val trimmedUrl = url?.trim()
        if (trimmedUrl.isNullOrBlank()) return null
        val trimmedTitle = title?.trim()
        val subject = trimmedTitle?.takeIf { it.isNotBlank() }
        return ShareLinkPayload(trimmedUrl, subject)
    }
}
