package com.lagradost.cloudstream3.actions.temp

import android.content.Context
import android.content.Intent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.actions.ShareLinkPayloadFactory
import com.lagradost.cloudstream3.actions.VideoClickAction
import com.lagradost.cloudstream3.ui.result.LinkLoadingResult
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.txt

class ShareLinkAction : VideoClickAction() {
    override val name = txt(R.string.episode_action_share_link)

    override val oneSource = true

    override fun shouldShow(context: Context?, video: ResultEpisode?) = true

    override suspend fun runAction(
        context: Context?,
        video: ResultEpisode,
        result: LinkLoadingResult,
        index: Int?
    ) {
        if (context == null) return
        val link = (if (index != null) result.links.getOrNull(index) else result.links.firstOrNull())
            ?: return
        val title = video.name?.takeIf { it.isNotBlank() } ?: video.headerName
        val payload = ShareLinkPayloadFactory.create(link.url, title) ?: return
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, payload.url)
            payload.subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        launch(Intent.createChooser(sendIntent, name.asString(context)))
    }
}
