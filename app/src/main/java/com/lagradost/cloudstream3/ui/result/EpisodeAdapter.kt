package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import coil3.dispose
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.actions.VideoClickActionHolder
import com.lagradost.cloudstream3.isLiveStream
import com.lagradost.cloudstream3.databinding.ResultEpisodeBinding
import com.lagradost.cloudstream3.databinding.ResultEpisodeLargeBinding
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.secondsToReadable
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_DOWNLOAD
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_LONG_CLICK
import com.lagradost.cloudstream3.ui.download.DownloadClickEvent
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.txt
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ids >= 1000 are reserved for VideoClickActions
 * @see VideoClickActionHolder
 */
const val ACTION_PLAY_EPISODE_IN_PLAYER = 1
const val ACTION_CHROME_CAST_EPISODE = 4
const val ACTION_CHROME_CAST_MIRROR = 5

const val ACTION_DOWNLOAD_EPISODE = 6
const val ACTION_DOWNLOAD_MIRROR = 7

const val ACTION_RELOAD_EPISODE = 8

const val ACTION_SHOW_OPTIONS = 10

const val ACTION_CLICK_DEFAULT = 11
const val ACTION_SHOW_TOAST = 12
const val ACTION_SHOW_DESCRIPTION = 15

const val ACTION_DOWNLOAD_EPISODE_SUBTITLE = 13
const val ACTION_DOWNLOAD_EPISODE_SUBTITLE_MIRROR = 14

const val ACTION_MARK_AS_WATCHED = 18

const val TV_EP_SIZE = 400
const val ACTION_MARK_WATCHED_UP_TO_THIS_EPISODE = 19

data class EpisodeClickEvent(val position: Int?, val action: Int, val data: ResultEpisode) {
    constructor(action: Int, data: ResultEpisode) : this(null, action, data)
}

/**
 * Live recents are shown with the same adapter as episodes, but they must not be
 * formatted as "0. Channel".
 */
private fun episodeDisplayName(item: ResultEpisode, context: Context): String {
    val name = item.name
    return when {
        item.tvType.isLiveStream() -> name?.takeIf { it.isNotBlank() } ?: item.headerName
        name == null -> "${context.getString(R.string.episode)} ${item.episode}"
        else -> "${item.episode}. $name"
    }
}

private fun setViewWidth(view: View, width: Int) {
    val params = view.layoutParams ?: return
    if (params.width != width) {
        params.width = width
        view.layoutParams = params
    }
}

private object EpisodeDateFormatter {
    private var cachedLocale: Locale? = null
    private var cachedFormat: DateFormat? = null
    private var cachedDate: Date? = null

    @Synchronized
    fun format(timestamp: Long): String {
        val locale = Locale.getDefault()
        val format = cachedFormat
        val date = cachedDate ?: Date().also { cachedDate = it }
        date.time = timestamp
        if (format == null || cachedLocale != locale) {
            val created = SimpleDateFormat.getDateInstance(DateFormat.LONG, locale)
            cachedFormat = created
            cachedLocale = locale
            return created.format(date)
        }
        return format.format(date)
    }
}

private class EpisodeViewHolder(val binding: ViewBinding) : ViewHolderState<Any>(binding) {
    var boundItem: ResultEpisode? = null
    var boundClickCallback: ((EpisodeClickEvent) -> Unit)? = null
    var boundDownloadClickCallback: ((DownloadClickEvent) -> Unit)? = null
    var cachedDownload: DownloadObjects.DownloadEpisodeCached? = null
    var boundPosterUrl: String? = null
    var descriptionExpanded: Boolean = false
    var appliedGlassStyle: Int = Int.MIN_VALUE

    val clickListener = View.OnClickListener {
        val item = boundItem ?: return@OnClickListener
        val pos = bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) {
            boundClickCallback?.invoke(EpisodeClickEvent(pos, ACTION_CLICK_DEFAULT, item))
        }
    }

    val longClickListener = View.OnLongClickListener {
        val item = boundItem ?: return@OnLongClickListener true
        val pos = bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) {
            boundClickCallback?.invoke(EpisodeClickEvent(pos, ACTION_SHOW_OPTIONS, item))
        }
        true
    }

    val posterClickListener = View.OnClickListener {
        val item = boundItem ?: return@OnClickListener
        val pos = bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) {
            boundClickCallback?.invoke(EpisodeClickEvent(pos, ACTION_CLICK_DEFAULT, item))
        }
    }

    val posterLongClickListener = View.OnLongClickListener {
        val item = boundItem ?: return@OnLongClickListener true
        val pos = bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) {
            boundClickCallback?.invoke(EpisodeClickEvent(pos, ACTION_SHOW_TOAST, item))
        }
        true
    }

    val descriptionClickListener = View.OnClickListener { v ->
        val item = boundItem ?: return@OnClickListener
        if (isLayout(TV)) {
            val pos = bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                boundClickCallback?.invoke(
                    EpisodeClickEvent(
                        pos,
                        ACTION_SHOW_DESCRIPTION,
                        item
                    )
                )
            }
        } else {
            descriptionExpanded = !descriptionExpanded
            (v as? android.widget.TextView)?.maxLines =
                if (descriptionExpanded) Integer.MAX_VALUE else 4
        }
    }

    val downloadListener: (DownloadClickEvent) -> Unit = { event ->
        val item = boundItem
        when (event.action) {
            DOWNLOAD_ACTION_DOWNLOAD -> {
                val pos = bindingAdapterPosition
                if (item != null && pos != RecyclerView.NO_POSITION) {
                    boundClickCallback?.invoke(
                        EpisodeClickEvent(
                            pos,
                            ACTION_DOWNLOAD_EPISODE,
                            item
                        )
                    )
                }
            }

            DOWNLOAD_ACTION_LONG_CLICK -> {
                val pos = bindingAdapterPosition
                if (item != null && pos != RecyclerView.NO_POSITION) {
                    boundClickCallback?.invoke(
                        EpisodeClickEvent(
                            pos,
                            ACTION_DOWNLOAD_MIRROR,
                            item
                        )
                    )
                }
            }

            else -> {
                boundDownloadClickCallback?.invoke(event)
            }
        }
    }

    fun clearBindings() {
        boundItem = null
        boundClickCallback = null
        boundDownloadClickCallback = null
        boundPosterUrl = null
    }
}

class EpisodeAdapter(
    private var hasDownloadSupport: Boolean,
    private val clickCallback: (EpisodeClickEvent) -> Unit,
    private val downloadClickCallback: (DownloadClickEvent) -> Unit,
) : NoStateAdapter<ResultEpisode>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
    a.id == b.id
}, contentSame = { a, b ->
    a == b
})) {
    fun updateDownloadSupport(enabled: Boolean) {
        if (hasDownloadSupport == enabled) return
        hasDownloadSupport = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    companion object {
        const val HAS_POSTER: Int = 0
        const val HAS_NO_POSTER: Int = 1
        fun getPlayerAction(context: Context): Int {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
            val playerPref =
                settingsManager.getString(context.getString(R.string.player_default_key), "")

            return VideoClickActionHolder.uniqueIdToId(playerPref) ?: ACTION_PLAY_EPISODE_IN_PLAYER
        }

        val sharedPool =
            newSharedPool {
                setMaxRecycledViews(HAS_POSTER or CONTENT, 10)
                setMaxRecycledViews(HAS_NO_POSTER or CONTENT, 10)
            }

        private val descriptionHtmlCache = LruCache<String, CharSequence>(64)

        private fun cachedDescriptionHtml(description: String?): CharSequence {
            if (description == null) return ""
            descriptionHtmlCache.get(description)?.let { return it }
            return description.html().also { descriptionHtmlCache.put(description, it) }
        }
    }

    private fun resolveDownloadCard(
        holder: EpisodeViewHolder,
        item: ResultEpisode
    ): DownloadObjects.DownloadEpisodeCached {
        val cached = holder.cachedDownload
        if (cached != null &&
            cached.name == item.name &&
            cached.poster == item.poster &&
            cached.episode == item.episode &&
            cached.season == item.season &&
            cached.id == item.id &&
            cached.parentId == item.parentId &&
            cached.score == item.score &&
            cached.description == item.description
        ) {
            return cached
        }
        return DownloadObjects.DownloadEpisodeCached(
            name = item.name,
            poster = item.poster,
            episode = item.episode,
            season = item.season,
            id = item.id,
            parentId = item.parentId,
            score = item.score,
            description = item.description,
            cacheTime = System.currentTimeMillis(),
        ).also { holder.cachedDownload = it }
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        if (holder.itemView.hasFocus()) {
            holder.itemView.clearFocus()
        }
        (holder as? EpisodeViewHolder)?.clearBindings()

        when (val binding = holder.view) {
            is ResultEpisodeLargeBinding -> {
                clearImage(binding.episodePoster)
            }
        }
        super.onClearView(holder)
    }

    override fun customContentViewType(item: ResultEpisode): Int =
        if (item.poster.isNullOrBlank() && item.description.isNullOrBlank()) HAS_NO_POSTER else HAS_POSTER

    override fun onCreateCustomContent(parent: ViewGroup, viewType: Int): ViewHolderState<Any> {
        return when (viewType) {
            HAS_NO_POSTER -> {
                EpisodeViewHolder(
                    ResultEpisodeBinding.inflate(
                        LayoutInflater.from(parent.context),
                        parent,
                        false
                    )
                )
            }

            HAS_POSTER -> {
                EpisodeViewHolder(
                    ResultEpisodeLargeBinding.inflate(
                        LayoutInflater.from(parent.context),
                        parent,
                        false
                    )
                )
            }

            else -> throw NotImplementedError()
        }
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: ResultEpisode, position: Int) {
        val itemView = holder.itemView
        val epHolder = holder as? EpisodeViewHolder ?: return
        epHolder.boundItem = item
        epHolder.boundClickCallback = clickCallback
        epHolder.boundDownloadClickCallback = downloadClickCallback
        epHolder.descriptionExpanded = false

        when (val binding = holder.view) {
            is ResultEpisodeLargeBinding -> {
                val setWidth =
                    if (isLayout(TV or EMULATOR)) TV_EP_SIZE.toPx else ViewGroup.LayoutParams.MATCH_PARENT

                binding.apply {
                    setViewWidth(episodeLinHolder, setWidth)
                    setViewWidth(episodeHolderLarge, setWidth)
                    setViewWidth(episodeHolder, setWidth)

                    val epCtx = itemView.context
                    val isLiquidGlass = GlassHelper.isLiquidGlassEnabled(epCtx) && !isLayout(TV)
                    val glassStyle = when {
                        isLiquidGlass -> if (GlassHelper.isLightTheme(epCtx)) 2 else 1
                        isLayout(PHONE or EMULATOR) && CommonActivity.appliedTheme == R.style.AmoledMode -> 3
                        else -> 0
                    }
                    if (epHolder.appliedGlassStyle != glassStyle) {
                        epHolder.appliedGlassStyle = glassStyle
                        when (glassStyle) {
                            1, 2 -> {
                                val isLight = glassStyle == 2
                                episodeHolderLarge.setCardBackgroundColor(android.graphics.Color.TRANSPARENT)
                                episodeHolderLarge.cardElevation = 0f
                                episodeHolder.setBackgroundResource(
                                    if (isLight) R.drawable.liquid_glass_card_bg_light else R.drawable.liquid_glass_card_bg
                                )
                                val pad = 12.toPx
                                episodeHolder.setPadding(pad, pad, pad, pad)
                            }

                            3 -> {
                                episodeHolderLarge.radius = 0.0f
                                episodeHolder.setPadding(0)
                            }
                        }
                    }

                    downloadButton.isVisible = hasDownloadSupport
                    downloadButton.setDefaultClickListener(
                        resolveDownloadCard(epHolder, item),
                        null,
                        epHolder.downloadListener
                    )

                    val status = VideoDownloadManager.downloadStatus[item.id]
                    downloadButton.resetView()
                    downloadButton.setPersistentId(item.id)
                    downloadButton.setStatus(status)

                    val name = episodeDisplayName(item, episodeText.context)
                    episodeFiller.isVisible = item.isFiller == true
                    episodeText.text =
                        name//if(card.isFiller == true) episodeText.context.getString(R.string.filler).format(name) else name
                    episodeText.isSelected = true // is needed for text repeating

                    if (item.videoWatchState == VideoWatchState.Watched) {
                        // This cannot be done in getDisplayPosition() as when you have not watched something
                        // the duration and position is 0
                        //episodeProgress.max = 1
                        //episodeProgress.progress = 1
                        episodePlayIcon.setImageResource(R.drawable.ic_baseline_check_24)
                        episodeProgress.isVisible = false
                    } else {
                        val displayPos = item.getDisplayPosition()
                        val durationSec = (item.duration / 1000).toInt()
                        val progressSec = (displayPos / 1000).toInt()

                        if (displayPos >= item.duration && displayPos > 0) {
                            episodePlayIcon.setImageResource(R.drawable.ic_baseline_check_24)
                            episodeProgress.isVisible = false
                        } else {
                            episodePlayIcon.setImageResource(R.drawable.netflix_play)
                            episodeProgress.apply {
                                max = durationSec
                                progress = progressSec
                                isVisible = displayPos > 0L
                            }
                        }
                    }

                    val targetEpisodeId = item.id
                    val posterUrl = item.poster?.takeIf { it.isNotBlank() }
                    val posterVisible = posterUrl != null
                    episodeUpcomingIcon.tag = targetEpisodeId
                    if (posterUrl != null) {
                        if (epHolder.boundPosterUrl != posterUrl || episodePoster.drawable == null) {
                            epHolder.boundPosterUrl = posterUrl
                            val isUpcoming = item.airDate != null && unixTimeMS < item.airDate
                            episodePoster.loadImage(posterUrl) {
                                if (isUpcoming) {
                                    error {
                                        // If the poster has an url, but it is faulty then
                                        // we use the episodeUpcomingIcon if it is an upcoming episode
                                        main {
                                            // Make sure it is on the main thread and still bound to this episode
                                            if (episodeUpcomingIcon.tag == targetEpisodeId) {
                                                episodeUpcomingIcon.isVisible = true
                                            }
                                        }

                                        null // We only care about the runnable
                                    }
                                }
                            }
                        }
                    } else {
                        // Clear the image
                        epHolder.boundPosterUrl = null
                        episodePoster.dispose()
                    }
                    episodePoster.isVisible = posterVisible

                    val rating10p = item.score?.toFloat(10)
                    if (rating10p != null && rating10p > 0.1) {
                        episodeRating.text = episodeRating.context?.getString(R.string.rated_format)
                            ?.format(rating10p) // TODO Change rated_format to use card.score.toString()
                    } else {
                        episodeRating.text = ""
                    }

                    episodeRating.isGone = episodeRating.text.isNullOrBlank()

                    episodeDescript.apply {
                        text = cachedDescriptionHtml(item.description)
                        isGone = text.isNullOrBlank()
                        maxLines = 4
                        setOnClickListener(epHolder.descriptionClickListener)
                    }

                    if (item.airDate != null) {
                        val isUpcoming = unixTimeMS < item.airDate

                        if (isUpcoming) {
                            episodeProgress.isVisible = false
                            episodePlayIcon.isVisible = false
                            episodeUpcomingIcon.isVisible = !posterVisible
                            episodeDate.isVisible = true
                            episodeDate.setText(
                                txt(
                                    R.string.episode_upcoming_format,
                                    secondsToReadable(
                                        item.airDate.minus(unixTimeMS).div(1000).toInt(),
                                        ""
                                    )
                                )
                            )
                        } else {
                            episodePlayIcon.isVisible = true
                            episodeUpcomingIcon.isVisible = false

                            val formattedAirDate = EpisodeDateFormatter.format(item.airDate)
                            episodeDate.isVisible = true
                            episodeDate.setText(txt(formattedAirDate))
                        }
                    } else {
                        episodeUpcomingIcon.isVisible = false
                        episodePlayIcon.isVisible = true
                        episodeDate.isVisible = false
                    }

                    episodeRuntime.setText(
                        txt(
                            item.runTime?.times(60L)?.toInt()?.let { secondsToReadable(it, "") }
                        )
                    )

                    if (isLayout(EMULATOR or PHONE)) {
                        episodePoster.setOnClickListener(epHolder.posterClickListener)
                        episodePoster.setOnLongClickListener(epHolder.posterLongClickListener)
                    }
                }

                itemView.setOnClickListener(epHolder.clickListener)

                if (isLayout(TV)) {
                    itemView.isFocusable = true
                    itemView.isFocusableInTouchMode = true
                    //itemView.touchscreenBlocksFocus = false
                }

                itemView.setOnLongClickListener(epHolder.longClickListener)
            }

            is ResultEpisodeBinding -> {
                setViewWidth(
                    binding.episodeHolder,
                    if (isLayout(TV or EMULATOR)) TV_EP_SIZE.toPx else ViewGroup.LayoutParams.MATCH_PARENT
                )

                binding.apply {
                    val epCtx = itemView.context
                    val isLiquidGlass = GlassHelper.isLiquidGlassEnabled(epCtx) && !isLayout(TV)
                    val glassStyle = if (isLiquidGlass) {
                        if (GlassHelper.isLightTheme(epCtx)) 2 else 1
                    } else {
                        0
                    }
                    if (epHolder.appliedGlassStyle != glassStyle) {
                        epHolder.appliedGlassStyle = glassStyle
                        if (isLiquidGlass) {
                            val isLight = glassStyle == 2
                            episodeHolder.setCardBackgroundColor(android.graphics.Color.TRANSPARENT)
                            episodeHolder.cardElevation = 0f
                            episodeHolder.getChildAt(0)?.apply {
                                setBackgroundResource(
                                    if (isLight) R.drawable.liquid_glass_card_bg_light else R.drawable.liquid_glass_card_bg
                                )
                                setPadding(10.toPx, 0, 6.toPx, 0)
                            }
                        }
                    }
                    downloadButton.isVisible = hasDownloadSupport
                    downloadButton.setDefaultClickListener(
                        resolveDownloadCard(epHolder, item),
                        null,
                        epHolder.downloadListener
                    )

                    val status = VideoDownloadManager.downloadStatus[item.id]
                    downloadButton.resetView()
                    downloadButton.setPersistentId(item.id)
                    downloadButton.setStatus(status)

                    val name = episodeDisplayName(item, episodeText.context)
                    episodeFiller.isVisible = item.isFiller == true
                    episodeText.text =
                        name//if(card.isFiller == true) episodeText.context.getString(R.string.filler).format(name) else name
                    episodeText.isSelected = true // is needed for text repeating

                    if (item.videoWatchState == VideoWatchState.Watched) {
                        episodePlayIcon.setImageResource(R.drawable.ic_baseline_check_24)
                        episodeProgress.isVisible = false
                    } else {
                        val displayPos = item.getDisplayPosition()
                        val durationSec = (item.duration / 1000).toInt()
                        val progressSec = (displayPos / 1000).toInt()

                        if (displayPos >= item.duration && displayPos > 0) {
                            episodePlayIcon.setImageResource(R.drawable.ic_baseline_check_24)
                            episodeProgress.isVisible = false
                        } else {
                            episodePlayIcon.setImageResource(R.drawable.play_button_transparent)
                            episodeProgress.apply {
                                max = durationSec
                                progress = progressSec
                                isVisible = displayPos > 0L
                            }
                        }
                    }

                    itemView.setOnClickListener(epHolder.clickListener)

                    if (isLayout(TV)) {
                        itemView.isFocusable = true
                        itemView.isFocusableInTouchMode = true
                        //itemView.touchscreenBlocksFocus = false
                    }

                    itemView.setOnLongClickListener(epHolder.longClickListener)

                    //binding.resultEpisodeDownload.isVisible = hasDownloadSupport
                    //binding.resultEpisodeProgressDownloaded.isVisible = hasDownloadSupport
                }
            }
        }
    }
}
