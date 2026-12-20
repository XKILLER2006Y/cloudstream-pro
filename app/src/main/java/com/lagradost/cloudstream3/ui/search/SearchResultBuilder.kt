package com.lagradost.cloudstream3.ui.search

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import androidx.palette.graphics.Palette
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LiveSearchResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsUIScreen.toStringRes
import com.lagradost.cloudstream3.utils.AppContextUtils.getShortSeasonText
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.fixVisual
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.getImageFromDrawable

private const val STYLE_UNSET = -1
private const val STYLE_LEGACY = 0
private const val STYLE_LIQUID_DARK = 1
private const val STYLE_LIQUID_LIGHT = 2

object SearchResultBuilder {
    private val showCache: MutableMap<String, Boolean> = mutableMapOf()

    private const val KEY_SHOW_SUB = "show_sub_key"
    private const val KEY_SHOW_DUB = "show_dub_key"
    private const val KEY_SHOW_TITLE = "show_title_key"
    private const val KEY_SHOW_EPISODE_TEXT = "show_episode_text_key"
    private const val KEY_SHOW_HD = "show_hd_key"
    private const val KEY_SHOW_RATING = "show_rating_key"
    private const val KEY_DIM_COMPLETED = "dim_completed_media_key"

    private val legacyPressDownInterpolator = DecelerateInterpolator()
    private val legacyPressUpInterpolator = OvershootInterpolator(1.2f)

    @SuppressLint("ClickableViewAccessibility")
    private val legacyPressTouchListener = View.OnTouchListener { v, event ->
        try {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(120)
                        .setInterpolator(legacyPressDownInterpolator)
                        .start()
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(180)
                        .setInterpolator(legacyPressUpInterpolator)
                        .start()
                }
            }
        } catch (_: Throwable) {}
        false
    }

    fun updateCache(context: Context?) {
        if (context == null) return
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)

        for (k in context.resources.getStringArray(R.array.poster_ui_options_values)) {
            showCache[k] = settingsManager.getBoolean(k, showCache[k] ?: true)
        }
        showCache[KEY_SHOW_SUB] = settingsManager.getBoolean(context.getString(R.string.show_sub_key), showCache[KEY_SHOW_SUB] ?: false)
        showCache[KEY_SHOW_DUB] = settingsManager.getBoolean(context.getString(R.string.show_dub_key), showCache[KEY_SHOW_DUB] ?: false)
        showCache[KEY_SHOW_TITLE] = settingsManager.getBoolean(context.getString(R.string.show_title_key), showCache[KEY_SHOW_TITLE] ?: false)
        showCache[KEY_SHOW_EPISODE_TEXT] = settingsManager.getBoolean(context.getString(R.string.show_episode_text_key), showCache[KEY_SHOW_EPISODE_TEXT] ?: false)
        showCache[KEY_SHOW_HD] = settingsManager.getBoolean(context.getString(R.string.show_hd_key), showCache[KEY_SHOW_HD] ?: false)
        showCache[KEY_SHOW_RATING] = settingsManager.getBoolean(context.getString(R.string.show_rating_key), showCache[KEY_SHOW_RATING] ?: false)
        showCache[KEY_DIM_COMPLETED] = settingsManager.getBoolean(KEY_DIM_COMPLETED, false)
    }

    class SearchResultViewHolder(val itemView: View) {
        val cardView: ImageView = itemView.findViewById(R.id.imageView)
        val cardText: TextView? = itemView.findViewById(R.id.imageText)
        val textIsDub: TextView? = itemView.findViewById(R.id.text_is_dub)
        val textIsSub: TextView? = itemView.findViewById(R.id.text_is_sub)
        val textFlag: TextView? = itemView.findViewById(R.id.text_flag)
        val rating: TextView? = itemView.findViewById(R.id.text_rating)
        val textQuality: TextView? = itemView.findViewById(R.id.text_quality)
        val shadow: View? = itemView.findViewById(R.id.title_shadow)
        val bg: CardView = itemView.findViewById(R.id.background_card)
        val bar: ProgressBar? = itemView.findViewById(R.id.watchProgress)
        val playImg: ImageView? = itemView.findViewById(R.id.search_item_download_play)
        val episodeText: TextView? = itemView.findViewById(R.id.episode_text)

        var boundCard: SearchResponse? = null
        var boundPosition: Int = -1
        var boundClickCallback: ((SearchClickCallback) -> Unit)? = null
        var boundPosterUrl: String? = null
        var appliedStyle: Int = STYLE_UNSET
        val visibleBoxes = arrayOfNulls<TextView>(3)

        val clickListener = View.OnClickListener {
            val card = boundCard ?: return@OnClickListener
            val callback = boundClickCallback ?: return@OnClickListener
            callback.invoke(
                SearchClickCallback(
                    if (card is DataStoreHelper.ResumeWatchingResult) SEARCH_ACTION_PLAY_FILE else SEARCH_ACTION_LOAD,
                    cardView,
                    boundPosition,
                    card
                )
            )
        }

        val longClickListener = View.OnLongClickListener { view ->
            val card = boundCard ?: return@OnLongClickListener false
            val callback = boundClickCallback ?: return@OnLongClickListener false
            callback.invoke(
                SearchClickCallback(
                    SEARCH_ACTION_SHOW_METADATA,
                    view,
                    boundPosition,
                    card
                )
            )
            true
        }

        val focusListener = View.OnFocusChangeListener { view, hasFocus ->
            val card = boundCard
            val callback = boundClickCallback
            if (hasFocus && card != null && callback != null) {
                callback.invoke(
                    SearchClickCallback(
                        SEARCH_ACTION_FOCUSED,
                        view,
                        boundPosition,
                        card
                    )
                )
            }
            if (isLayout(TV)) {
                val targetScale = if (hasFocus) 1.06f else 1.0f
                view.animate().cancel()
                view.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(80)
                    .setInterpolator(tvFocusInterpolator)
                    .start()
            }
        }

        companion object {
            private val tvFocusInterpolator = DecelerateInterpolator()
        }
    }

    fun clear(itemView: View?) {
        val holder = itemView?.getTag(R.id.imageView) as? SearchResultViewHolder ?: return
        holder.boundCard = null
        holder.boundClickCallback = null
        holder.boundPosterUrl = null
    }

    private fun applySurfaceStyle(
        holder: SearchResultViewHolder,
        style: Int,
        isLight: Boolean,
        context: Context,
    ) {
        val bg = holder.bg
        if (style == STYLE_LEGACY) {
            bg.radius = context.resources.getDimension(R.dimen.rounded_image_radius)
            bg.cardElevation = 10.toPx.toFloat()
            bg.foreground = ContextCompat.getDrawable(context, R.drawable.outline_drawable)
            holder.textIsDub?.setTextColor(ContextCompat.getColor(context, R.color.dubColorText))
            holder.textIsSub?.setTextColor(ContextCompat.getColor(context, R.color.subColorText))
            val defaultTextColor = ContextCompat.getColor(context, R.color.textColor)
            holder.rating?.setTextColor(defaultTextColor)
            holder.textQuality?.setTextColor(defaultTextColor)
            holder.episodeText?.setTextColor(defaultTextColor)
            holder.textIsDub?.backgroundTintList = null
            return
        }

        try {
            bg.radius = 16.toPx.toFloat()
            bg.cardElevation = 6.toPx.toFloat()
            bg.foreground = ContextCompat.getDrawable(context, R.drawable.liquid_glass_card_rim)
            val pillBase = ContextCompat.getDrawable(
                context,
                if (isLight) R.drawable.liquid_glass_capsule_pill_light else R.drawable.liquid_glass_capsule_pill
            )
            val pillColor = if (isLight) "#0F1117".toColorInt() else "#F5F6FA".toColorInt()
            val getPill = { pillBase?.constantState?.newDrawable(context.resources)?.mutate() }
            holder.rating?.let {
                it.background = getPill()
                it.setTextColor(pillColor)
            }
            holder.textQuality?.let {
                it.background = getPill()
                it.setTextColor(pillColor)
            }
            holder.textIsDub?.let {
                it.background = getPill()
                it.setTextColor(pillColor)
            }
            holder.textIsSub?.let {
                it.background = getPill()
                it.setTextColor(pillColor)
            }
            holder.episodeText?.let {
                it.background = getPill()
                it.setTextColor(pillColor)
            }
            holder.textIsDub?.backgroundTintList = null
        } catch (_: Throwable) {}
    }

    // The listener only animates scale and returns false so the item's own OnClickListener
    // still receives the tap; calling performClick here would fire every card twice.
    @SuppressLint("StringFormatInvalid", "ClickableViewAccessibility")
    fun bind(
        clickCallback: (SearchClickCallback) -> Unit,
        card: SearchResponse,
        position: Int,
        itemView: View,
        nextFocusUp: Int? = null,
        nextFocusDown: Int? = null,
        colorCallback: ((Palette) -> Unit)? = null
    ) {
        val holder = (itemView.getTag(R.id.imageView) as? SearchResultViewHolder)
            ?: SearchResultViewHolder(itemView).also { itemView.setTag(R.id.imageView, it) }

        holder.boundCard = card
        holder.boundPosition = position
        holder.boundClickCallback = clickCallback

        val cardView = holder.cardView
        val cardText = holder.cardText
        val textIsDub = holder.textIsDub
        val textIsSub = holder.textIsSub
        val textFlag = holder.textFlag
        val rating = holder.rating
        val textQuality = holder.textQuality
        val shadow = holder.shadow
        val bg = holder.bg
        val bar = holder.bar
        val playImg = holder.playImg
        val episodeText = holder.episodeText

        // Do logic

        bar?.isVisible = false
        playImg?.isVisible = false
        textIsDub?.isVisible = false
        textIsSub?.isVisible = false
        textFlag?.isVisible = false
        rating?.isVisible = false
        episodeText?.isVisible = false

        val showSub = showCache[KEY_SHOW_SUB] ?: false
        val showDub = showCache[KEY_SHOW_DUB] ?: false
        val showTitle = showCache[KEY_SHOW_TITLE] ?: false
        val showEpisodeText = showCache[KEY_SHOW_EPISODE_TEXT] ?: false
        val showHd = showCache[KEY_SHOW_HD] ?: false
        val showRatingView = showCache[KEY_SHOW_RATING] ?: false
        if (card is SyncAPI.LibraryItem) {
            val ratingText = card.personalRating?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        } else if (showRatingView) {
            val ratingText = card.score?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        }

        shadow?.isVisible = showTitle

        card.quality?.toStringRes()?.let { textRes ->
            textQuality?.setText(textRes)
            textQuality?.isVisible = showHd
        } ?: run {
            textQuality?.isVisible = false
        }

        val cardYear = when (card) {
            is com.lagradost.cloudstream3.MovieSearchResponse -> card.year
            is com.lagradost.cloudstream3.TvSeriesSearchResponse -> card.year
            is com.lagradost.cloudstream3.AnimeSearchResponse -> card.year
            else -> null
        }
        cardText?.text = if (cardYear != null && !card.name.contains(cardYear.toString())) {
            "${card.name} ($cardYear)"
        } else {
            card.name
        }
        cardText?.isVisible = showTitle
        cardView.isVisible = true

        val isLiquidGlass = GlassHelper.isLiquidGlassEnabled(itemView.context)
        val isLight = if (isLiquidGlass) GlassHelper.isLightTheme(itemView.context) else false
        val style = when {
            !isLiquidGlass -> STYLE_LEGACY
            isLight -> STYLE_LIQUID_LIGHT
            else -> STYLE_LIQUID_DARK
        }
        if (holder.appliedStyle != style) {
            applySurfaceStyle(holder, style, isLight, itemView.context)
            holder.appliedStyle = style
        }

        val dimCompleted = showCache[KEY_DIM_COMPLETED] ?: false
        val targetId = card.id ?: (card.apiName + card.url).hashCode()
        val isCompleted = DataStoreHelper.getResultWatchState(targetId) == WatchType.COMPLETED ||
            (card as? DataStoreHelper.ResumeWatchingResult)?.let { rw ->
                val pos = rw.watchPos?.fixVisual()
                pos != null && pos.duration > 0 && (pos.position * 100 / pos.duration >= 90)
            } == true
        cardView.alpha = if (dimCompleted && isCompleted) 0.5f else 1.0f

        val posterUrl = card.posterUrl
        if (!posterUrl.isNullOrEmpty()) {
            if (holder.boundPosterUrl != posterUrl || cardView.drawable == null) {
                holder.boundPosterUrl = posterUrl
                cardView.loadImage(posterUrl, card.posterHeaders) {
                    error { getImageFromDrawable(itemView.context, R.drawable.default_cover) }
                }
            }
        } else {
            holder.boundPosterUrl = null
            cardView.loadImage(R.drawable.default_cover)
        }

        bg.isFocusable = false
        bg.isFocusableInTouchMode = false
        if (!isLayout(TV)) {
            bg.setOnClickListener(holder.clickListener)
            bg.setOnLongClickListener(holder.longClickListener)
        }

        itemView.setOnClickListener(holder.clickListener)
        if (nextFocusUp != null) {
            itemView.nextFocusUpId = nextFocusUp
        }

        if (nextFocusDown != null) {
            itemView.nextFocusDownId = nextFocusDown
        }

        if (isLayout(TV)) {
            itemView.isFocusableInTouchMode = true
            itemView.isFocusable = true
        }

        if (!isLayout(TV)) {
            if (isLiquidGlass) {
                GlassHelper.attachTactilePressPhysics(itemView)
            } else {
                itemView.setOnTouchListener(legacyPressTouchListener)
            }
        }

        itemView.setOnLongClickListener(holder.longClickListener)
        itemView.setOnFocusChangeListener(holder.focusListener)

        when (card) {
            is LiveSearchResponse -> {
                SubtitleHelper.getFlagFromIso(card.lang)?.let { flagEmoji ->
                    textFlag?.apply {
                        isVisible = true
                        text = flagEmoji
                    }
                }
            }

            is DataStoreHelper.ResumeWatchingResult -> {
                val pos = card.watchPos?.fixVisual()
                if (pos != null && pos.duration > 0) {
                    bar?.max = (pos.duration / 1000).toInt()
                    bar?.progress = (pos.position / 1000).toInt()
                    bar?.visibility = View.VISIBLE
                } else {
                    bar?.visibility = View.GONE
                }
                playImg?.visibility = View.VISIBLE
                if (card.type?.isMovieType() == false && showEpisodeText) {
                    episodeText?.context?.getShortSeasonText(card.episode, card.season)?.let { text ->
                        episodeText.text = text
                        episodeText.isVisible = true
                    }
                }
            }

            is AnimeSearchResponse -> {
                val dubStatus = card.dubStatus
                if (!dubStatus.isNullOrEmpty()) {
                    if (dubStatus.contains(DubStatus.Dubbed)) {
                        textIsDub?.isVisible = showDub
                    }
                    if (dubStatus.contains(DubStatus.Subbed)) {
                        textIsSub?.isVisible = showSub
                    }
                }

                val dubEpisodes = card.episodes[DubStatus.Dubbed]
                val subEpisodes = card.episodes[DubStatus.Subbed]

                textIsDub?.apply {
                    val dubText = context.getString(R.string.app_dubbed_text)
                    text = if (dubEpisodes != null && dubEpisodes > 0) {
                        context.getString(R.string.app_dub_sub_episode_text_format)
                            .format(dubText, dubEpisodes)
                    } else {
                        dubText
                    }
                }

                textIsSub?.apply {
                    val subText = context.getString(R.string.app_subbed_text)
                    text = if (subEpisodes != null && subEpisodes > 0) {
                        context.getString(R.string.app_dub_sub_episode_text_format)
                            .format(subText, subEpisodes)
                    } else {
                        subText
                    }
                }
            }
        }

        // This is the logic for making the rounded corners more round on the top and bottom element.
        // Reuse the holder's small array instead of allocating a list and array on every bind.
        var boxCount = 0
        if (textIsDub?.isVisible == true) {
            holder.visibleBoxes[boxCount++] = textIsDub
        }
        if (textIsSub?.isVisible == true) {
            holder.visibleBoxes[boxCount++] = textIsSub
        }
        if (rating?.isVisible == true) {
            holder.visibleBoxes[boxCount++] = rating
        }
        if (!isLiquidGlass) {
            when {
                boxCount == 1 -> {
                    holder.visibleBoxes[0]?.setBackgroundResource(R.drawable.bg_color_both)
                }
                boxCount > 1 -> {
                    holder.visibleBoxes[0]?.setBackgroundResource(R.drawable.bg_color_top)
                    for (i in 1 until boxCount - 1) {
                        holder.visibleBoxes[i]?.setBackgroundResource(R.drawable.bg_color_center)
                    }
                    holder.visibleBoxes[boxCount - 1]?.setBackgroundResource(R.drawable.bg_color_bottom)
                }
            }
        }
    }
}
