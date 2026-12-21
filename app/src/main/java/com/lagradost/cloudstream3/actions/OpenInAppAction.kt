package com.lagradost.cloudstream3.actions

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.result.LinkLoadingResult
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.utils.AppContextUtils.isAppInstalled
import com.lagradost.cloudstream3.utils.AppFileLocations
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.txt
import java.io.File

fun updateDurationAndPosition(position: Long, duration: Long) {
    if (position <= 0 || duration <= 0) return
    val episode = getKey<ResultEpisode>("last_opened") ?: return
    DataStoreHelper.setViewPosAndResume(episode.id, position, duration, episode, null)
    ResultFragment.updateUI()
}

internal fun buildTempM3U8Content(links: List<ExtractorLink>): String = buildString {
    append("#EXTM3U\n#EXT-X-VERSION:3")
    links.forEach { link ->
        append("\n#EXTINF:0,").append(link.name)
        if (link.referer.isNotBlank()) {
            append("\n#EXTVLCOPT:http-referrer=").append(link.referer)
        }
        val userAgent = link.headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
        if (!userAgent.isNullOrBlank()) {
            append("\n#EXTVLCOPT:http-user-agent=").append(userAgent)
        }
        append('\n').append(link.url)
    }
    //With subtitles it doesn't work for no reason :(
    append("\n#EXT-X-ENDLIST")
}

/**
 * Util method that may be helpful for creating intents for apps that support m3u8 files.
 * All sources are written to a temporary m3u8 file, which is then sent to the app.
 */
fun makeTempM3U8Intent(
    context: Context,
    intent: Intent,
    result: LinkLoadingResult
) {
    if (result.links.isEmpty()) {
        throw ErrorLoadingException("No playable streams found")
    }

    if (result.links.size == 1) {
        val single = result.links.first()
        if (single.referer.isBlank() && single.headers.isEmpty()) {
            val mime = if (single.isM3u8) "application/x-mpegURL" else "video/*"
            intent.setDataAndType(single.url.toUri(), mime)
            return
        }
    }

    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    runCatching {
        val playlistsDir = AppFileLocations.playlistsDir(context)
        playlistsDir.listFiles { file -> file.name.startsWith("mirrorlist") && file.name.endsWith(".m3u8") }
            ?.forEach { it.delete() }
    }
    val outputFile = File.createTempFile(
        "mirrorlist",
        ".m3u8",
        AppFileLocations.playlistsDir(context)
    ).apply {
        deleteOnExit()
    }
    outputFile.writeText(buildTempM3U8Content(result.links))

    val uri = FileProvider.getUriForFile(
        context,
        context.applicationContext.packageName + ".provider",
        outputFile
    )
    intent.setDataAndType(uri, "application/x-mpegURL")
    intent.clipData = ClipData.newRawUri(null, uri)
}

abstract class OpenInAppAction(
    open val appName: UiText,
    open val packageName: String,
    private val intentClass: String? = null,
    private val action: String = Intent.ACTION_VIEW
) : VideoClickAction() {
    override val name: UiText
        get() = txt(R.string.episode_action_play_in_format, appName)

    override val isPlayer = true

    override fun shouldShow(context: Context?, video: ResultEpisode?) =
        context?.isAppInstalled(packageName) == true

    override suspend fun runAction(
        context: Context?,
        video: ResultEpisode,
        result: LinkLoadingResult,
        index: Int?
    ) {
        if (context == null) return
        if (result.links.isEmpty()) throw ErrorLoadingException("No playable streams found")
        val intent = Intent(action)
        intent.setPackage(packageName)
        if (intentClass != null) {
            intent.component = ComponentName(packageName, intentClass)
        }
        putExtra(context, intent, video, result, index)
        setKey("last_opened", video)
        launchResult(intent)
    }

    /**
     * Before intent is sent, this function is called to put extra data into the intent.
     * @see VideoClickAction.runAction
     * */
    @Throws
    abstract suspend fun putExtra(
        context: Context,
        intent: Intent,
        video: ResultEpisode,
        result: LinkLoadingResult,
        index: Int?
    )

    /**
     * This function is called when the app is opened again after the intent was sent.
     * You can use it to for example update duration and position.
     * @see updateDurationAndPosition
     */
    @Throws
    abstract fun onResult(activity: Activity, intent: Intent?)

    /** Safe version of onResult, we don't trust extension devs to not crash the app */
    fun onResultSafe(activity: Activity, intent: Intent?) {
        try {
            onResult(activity, intent)
        } catch (t: Throwable) {
            logError(t)
        }
    }
}