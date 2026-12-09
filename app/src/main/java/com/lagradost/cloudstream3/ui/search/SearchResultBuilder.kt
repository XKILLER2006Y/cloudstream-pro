package com.lagradost.cloudstream3.ui.search

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.cardview.widget.CardView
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
import androidx.core.content.ContextCompat
import android.graphics.Color
import androidx.core.graphics.toColorInt

object SearchResultBuilder {
    private val showCache: MutableMap<String, Boolean> = mutableMapOf()

    private const val KEY_SHOW_SUB = "show_sub_key"
    private const val KEY_SHOW_DUB = "show_dub_key"
    private const val KEY_SHOW_TITLE = "show_title_key"
    private const val KEY_SHOW_EPISODE_TEXT = "show_episode_text_key"
    private const val KEY_SHOW_HD = "show_hd_key"
    private const val KEY_SHOW_RATING = "show_rating_key"
    private const val KEY_DIM_COMPLETED = "dim_completed_media_key"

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

    class SearchResultViewHolder(view: View) {
        val cardView: ImageView = view.findViewById(R.id.imageView)
        val cardText: TextView? = view.findViewById(R.id.imageText)
        val textIsDub: TextView? = view.findViewById(R.id.text_is_dub)
        val textIsSub: TextView? = view.findViewById(R.id.text_is_sub)
        val textFlag: TextView? = view.findViewById(R.id.text_flag)
        val rating: TextView? = view.findViewById(R.id.text_rating)
        val textQuality: TextView? = view.findViewById(R.id.text_quality)
        val shadow: View? = view.findViewById(R.id.title_shadow)
        val bg: CardView = view.findViewById(R.id.background_card)
        val bar: ProgressBar? = view.findViewById(R.id.watchProgress)
        val playImg: ImageView? = view.findViewById(R.id.search_item_download_play)
        val episodeText: TextView? = view.findViewById(R.id.episode_text)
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
        if (isLiquidGlass) {
            try {
                val isLight = GlassHelper.isLightTheme(itemView.context)
                bg.radius = 16.toPx.toFloat()
                bg.cardElevation = 6.toPx.toFloat()
                bg.foreground = ContextCompat.getDrawable(itemView.context, R.drawable.liquid_glass_card_rim)
                val pillBase = ContextCompat.getDrawable(
                    itemView.context,
                    if (isLight) R.drawable.liquid_glass_capsule_pill_light else R.drawable.liquid_glass_capsule_pill
                )
                val pillColor = if (isLight) "#0F1117".toColorInt() else "#F5F6FA".toColorInt()
                val getPill = { pillBase?.constantState?.newDrawable(itemView.context.resources)?.mutate() }
                rating?.let {
                    it.background = getPill()
                    it.setTextColor(pillColor)
                }
                textQuality?.let {
                    it.background = getPill()
                    it.setTextColor(pillColor)
                }
                textIsDub?.let {
                    it.background = getPill()
                    it.setTextColor(pillColor)
                }
                textIsSub?.let {
                    it.background = getPill()
                    it.setTextColor(pillColor)
                }
                episodeText?.let {
                    it.background = getPill()
                    it.setTextColor(pillColor)
                }
            } catch (_: Throwable) {}
        } else {
            bg.radius = itemView.context.resources.getDimension(R.dimen.rounded_image_radius)
            bg.cardElevation = 10.toPx.toFloat()
            bg.foreground = ContextCompat.getDrawable(itemView.context, R.drawable.outline_drawable)
            textIsDub?.setTextColor(ContextCompat.getColor(itemView.context, R.color.dubColorText))
            textIsSub?.setTextColor(ContextCompat.getColor(itemView.context, R.color.subColorText))
            val defaultTextColor = ContextCompat.getColor(itemView.context, R.color.textColor)
            rating?.setTextColor(defaultTextColor)
            textQuality?.setTextColor(defaultTextColor)
            episodeText?.setTextColor(defaultTextColor)
        }

        val dimCompleted = showCache["dim_completed_media_key"] ?: false
        val targetId = card.id ?: (card.apiName + card.url).hashCode()
        val isCompleted = DataStoreHelper.getResultWatchState(targetId) == WatchType.COMPLETED ||
            (card as? DataStoreHelper.ResumeWatchingResult)?.let { rw ->
                val pos = rw.watchPos?.fixVisual()
                pos != null && pos.duration > 0 && (pos.position * 100 / pos.duration >= 90)
            } == true
        cardView.alpha = if (dimCompleted && isCompleted) 0.5f else 1.0f

        if (!card.posterUrl.isNullOrEmpty()) {
            cardView.loadImage(card.posterUrl, card.posterHeaders) {
                error { getImageFromDrawable(itemView.context, R.drawable.default_cover) }
            }
        } else cardView.loadImage(R.drawable.default_cover)

        fun click(view: View?) {
            clickCallback.invoke(
                SearchClickCallback(
                    if (card is DataStoreHelper.ResumeWatchingResult) SEARCH_ACTION_PLAY_FILE else SEARCH_ACTION_LOAD,
                    cardView,
                    position,
                    card
                )
            )
        }

        fun longClick(view: View?) {
            clickCallback.invoke(
                SearchClickCallback(
                    SEARCH_ACTION_SHOW_METADATA,
                    view ?: return,
                    position,
                    card
                )
            )
        }

        fun focus(view: View?, focus: Boolean) {
            if (focus) {
                clickCallback.invoke(
                    SearchClickCallback(
                        SEARCH_ACTION_FOCUSED,
                        view ?: return,
                        position,
                        card
                    )
                )
            }
        }

        bg.isFocusable = false
        bg.isFocusableInTouchMode = false
        if (!isLayout(TV)) {
            bg.setOnClickListener {
                click(it)
            }
            bg.setOnLongClickListener {
                longClick(it)
                return@setOnLongClickListener true
            }
        }
        //
        //
        //

        itemView.setOnClickListener {
            click(it)
        }
        if (nextFocusUp != null) {
            itemView.nextFocusUpId = nextFocusUp
        }

        if (nextFocusDown != null) {
            itemView.nextFocusDownId = nextFocusDown
        }

        /*when (nextFocusBehavior) {
            true -> itemView.nextFocusLeftId = bg.id
            false -> itemView.nextFocusRightId = bg.id
            null -> {
                bg.nextFocusRightId = -1
                bg.nextFocusLeftId = -1
            }
        }*/

        if (isLayout(TV)) {
            // bg.isFocusable = true
            // bg.isFocusableInTouchMode = true
            // bg.touchscreenBlocksFocus = false
            itemView.isFocusableInTouchMode = true
            itemView.isFocusable = true
        }

        /**/

        if (!isLayout(TV)) {
            if (GlassHelper.isLiquidGlassEnabled(itemView.context)) {
                GlassHelper.attachTactilePressPhysics(itemView)
            } else {
                itemView.setOnTouchListener { v, event ->
                    try {
                        when (event.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                v.animate()
                                    .scaleX(0.96f)
                                    .scaleY(0.96f)
                                    .setDuration(120)
                                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                                    .start()
                            }
                            android.view.MotionEvent.ACTION_UP,
                            android.view.MotionEvent.ACTION_CANCEL -> {
                                v.animate()
                                    .scaleX(1.0f)
                                    .scaleY(1.0f)
                                    .setDuration(180)
                                    .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
                                    .start()
                            }
                        }
                    } catch (_: Throwable) {}
                    false
                }
            }
        }

        itemView.setOnLongClickListener {
            longClick(it)
            return@setOnLongClickListener true
        }

        /*bg.setOnFocusChangeListener { view, b ->
            focus(view, b)
        }*/

        itemView.setOnFocusChangeListener { view, b ->
            focus(view, b)
            if (isLayout(TV)) {
                val targetScale = if (b) 1.06f else 1.0f
                view.animate().cancel()
                view.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(80)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .start()
            }
        }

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
                    episodeText?.context?.getShortSeasonText(card.episode, card.season)?.let {text->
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

        // This is the logic for making the rounded corners more round on the top and bottom element
        // a bit dirty to do memory allocation, but it makes it more extensible and is easier to reason about
        // then a large if statement

        // Requires that the ordering here is the same as in the xml
        val boxes = arrayListOf<TextView>()
        for (view in arrayOf(textIsDub, textIsSub, rating)) {
            if (view?.isVisible == true) {
                boxes.add(view)
            }
        }
        if (!isLiquidGlass) {
            if (boxes.size == 1) {
                boxes[0].setBackgroundResource(R.drawable.bg_color_both)
            } else if (boxes.size > 1) {
                boxes[0].setBackgroundResource(R.drawable.bg_color_top)
                for (i in 1 until boxes.size) {
                    boxes[i].setBackgroundResource(R.drawable.bg_color_center)
                }
                boxes[boxes.size - 1].setBackgroundResource(R.drawable.bg_color_bottom)
            }
        }
        textIsDub?.apply {
            backgroundTintList = null
        }
    }
}
