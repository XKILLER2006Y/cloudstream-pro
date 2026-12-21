package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.AttrRes
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.core.widget.TextViewCompat
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.SearchHistoryFooterBinding
import com.lagradost.cloudstream3.databinding.SearchHistoryItemBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.GlassHelper
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import androidx.core.graphics.toColorInt

@Serializable
data class SearchHistoryItem(
    @JsonProperty("searchedAt") @SerialName("searchedAt") val searchedAt: Long,
    @JsonProperty("searchText") @SerialName("searchText") val searchText: String,
    @JsonProperty("type") @SerialName("type") val type: List<TvType>,
    @JsonProperty("key") @SerialName("key") val key: String,
)

data class SearchHistoryCallback(
    val item: SearchHistoryItem?,
    val clickAction: Int,
)

const val SEARCH_HISTORY_OPEN = 0
const val SEARCH_HISTORY_REMOVE = 1
const val SEARCH_HISTORY_CLEAR = 2

private class SearchHistoryViewHolder(val binding: SearchHistoryItemBinding) :
    ViewHolderState<Any>(binding) {
    var boundItem: SearchHistoryItem? = null
    var boundCallback: ((SearchHistoryCallback) -> Unit)? = null
    var appliedLightGlass: Boolean = false

    val clickListener = View.OnClickListener {
        val item = boundItem ?: return@OnClickListener
        boundCallback?.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_OPEN))
    }

    val longClickListener = View.OnLongClickListener {
        val item = boundItem ?: return@OnLongClickListener true
        boundCallback?.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_REMOVE))
        true
    }

    val removeClickListener = View.OnClickListener {
        val item = boundItem ?: return@OnClickListener
        boundCallback?.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_REMOVE))
    }

    val tabFocusListener = View.OnFocusChangeListener { v, hasFocus ->
        if (hasFocus) {
            v.animate().scaleX(1.02f).scaleY(1.02f).translationZ(6f).setDuration(120).start()
        } else {
            v.animate().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
        }
    }

    val removeFocusListener = View.OnFocusChangeListener { v, hasFocus ->
        if (hasFocus) {
            v.animate().scaleX(1.15f).scaleY(1.15f).translationZ(8f).setDuration(120).start()
        } else {
            v.animate().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
        }
    }
}

class SearchHistoryAdaptor(
    private val clickCallback: (SearchHistoryCallback) -> Unit,
) : NoStateAdapter<SearchHistoryItem>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
    a.searchedAt == b.searchedAt && a.searchText == b.searchText
})) {

    // Add footer for all layouts
    override val footers = 1

    private val clearClickListener = View.OnClickListener {
        clickCallback.invoke(SearchHistoryCallback(null, SEARCH_HISTORY_CLEAR))
    }

    private val footerFocusListener = View.OnFocusChangeListener { v, hasFocus ->
        if (hasFocus) {
            v.animate().scaleX(1.03f).scaleY(1.03f).translationZ(6f).setDuration(120).start()
        } else {
            v.animate().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
        }
    }

    override fun submitList(list: Collection<SearchHistoryItem>?, commitCallback: Runnable?) {
        super.submitList(list) {
            if (footers > 0 && itemCount > 0) {
                notifyItemChanged(itemCount - 1)
            }
            commitCallback?.run()
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding = SearchHistoryItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val holder = SearchHistoryViewHolder(binding)
        binding.homeHistoryTab.setOnClickListener(holder.clickListener)
        binding.homeHistoryTab.setOnLongClickListener(holder.longClickListener)
        binding.homeHistoryRemove.setOnClickListener(holder.removeClickListener)
        if (isLayout(TV or EMULATOR)) {
            binding.homeHistoryTab.setOnFocusChangeListener(holder.tabFocusListener)
            binding.homeHistoryRemove.setOnFocusChangeListener(holder.removeFocusListener)
        }
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        (holder as? SearchHistoryViewHolder)?.apply {
            boundItem = null
            boundCallback = null
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: SearchHistoryItem,
        position: Int
    ) {
        val historyHolder = holder as? SearchHistoryViewHolder ?: return
        historyHolder.boundItem = item
        historyHolder.boundCallback = clickCallback
        val binding = historyHolder.binding
        binding.apply {
            homeHistoryTitle.text = item.searchText
            val ctx = homeHistoryTab.context
            val surface = SearchHistoryStylePolicy.surface(
                liquidGlassEnabled = GlassHelper.isLiquidGlassEnabled(ctx),
                lightTheme = GlassHelper.isLightTheme(ctx),
            )
            // Styling is applied on every bind; keep the last applied state in sync so recycled
            // holders are never assumed to already match the current theme.
            historyHolder.appliedLightGlass = surface == SearchHistorySurface.LIGHT_GLASS
            when (surface) {
                SearchHistorySurface.LIGHT_GLASS -> {
                    val ink = "#0F1117".toColorInt()
                    val slate = ColorStateList.valueOf("#474E5C".toColorInt())
                    homeHistoryTab.setBackgroundResource(R.drawable.search_history_item_glass_light)
                    homeHistoryTitle.setTextColor(ink)
                    TextViewCompat.setCompoundDrawableTintList(homeHistoryTitle, slate)
                    homeHistoryRemove.imageTintList = slate
                }

                SearchHistorySurface.DEFAULT -> {
                    // Reset every styled property so recycled holders and live theme switches never
                    // retain the light-glass colors.
                    homeHistoryTab.setBackgroundResource(R.drawable.search_history_item_selector)
                    val titleColors = ContextCompat.getColorStateList(
                        ctx,
                        R.color.search_history_text_color
                    ) ?: resolveThemeColor(android.R.attr.textColor, ctx)?.let {
                        ColorStateList.valueOf(it)
                    }
                    homeHistoryTitle.setTextColor(titleColors)
                    val defaultTint = resolveThemeColor(R.attr.grayTextColor, ctx)
                        ?.let { ColorStateList.valueOf(it) }
                    TextViewCompat.setCompoundDrawableTintList(homeHistoryTitle, defaultTint)
                    homeHistoryRemove.imageTintList = defaultTint
                }
            }

            if (isLayout(TV or EMULATOR)) {
                holder.itemView.isFocusable = false
                homeHistoryTab.isFocusable = true
                homeHistoryRemove.isFocusable = true
            }
        }
    }

    override fun onCreateFooter(parent: ViewGroup): ViewHolderState<Any> {
        return ViewHolderState(
            SearchHistoryFooterBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
    }

    override fun onBindFooter(holder: ViewHolderState<Any>) {
        val binding = holder.view as? SearchHistoryFooterBinding ?: return
        // Hide footer when list is empty
        binding.searchClearCallHistory.apply {
            isGone = immutableCurrentList.isEmpty()
            val ctx = context
            when (SearchHistoryStylePolicy.surface(
                liquidGlassEnabled = GlassHelper.isLiquidGlassEnabled(ctx),
                lightTheme = GlassHelper.isLightTheme(ctx),
            )) {
                SearchHistorySurface.LIGHT_GLASS -> {
                    val ink = "#0F1117".toColorInt()
                    setBackgroundResource(R.drawable.search_history_item_glass_light)
                    setTextColor(ink)
                    iconTint = ColorStateList.valueOf(ink)
                }

                SearchHistorySurface.DEFAULT -> {
                    setBackgroundResource(R.drawable.search_history_clear_selector)
                    val colors = ContextCompat.getColorStateList(
                        ctx,
                        R.color.search_history_text_color
                    ) ?: resolveThemeColor(android.R.attr.textColor, ctx)?.let {
                        ColorStateList.valueOf(it)
                    }
                    setTextColor(colors)
                    iconTint = colors
                }
            }
            if (isLayout(TV or EMULATOR)) {
                isFocusable = true
                setOnFocusChangeListener(footerFocusListener)
            }
            setOnClickListener(clearClickListener)
        }
    }

    private fun resolveThemeColor(@AttrRes attr: Int, context: Context): Int? {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) {
                ContextCompat.getColor(context, value.resourceId)
            } else {
                value.data
            }
        } else {
            null
        }
    }
}
