package com.lagradost.cloudstream3.ui.search

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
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

class SearchHistoryAdaptor(
    private val clickCallback: (SearchHistoryCallback) -> Unit,
) : NoStateAdapter<SearchHistoryItem>(diffCallback = BaseDiffCallback(itemSame = { a,b ->
    a.searchedAt == b.searchedAt && a.searchText == b.searchText
})) {

    // Add footer for all layouts
    override val footers = 1

    override fun submitList(list: Collection<SearchHistoryItem>?, commitCallback: Runnable?) {
        super.submitList(list) {
            if (footers > 0 && itemCount > 0) {
                notifyItemChanged(itemCount - 1)
            }
            commitCallback?.run()
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        return ViewHolderState(
            SearchHistoryItemBinding.inflate(LayoutInflater.from(parent.context), parent, false),
        )
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: SearchHistoryItem,
        position: Int
    ) {
        val binding = holder.view as? SearchHistoryItemBinding ?: return
        binding.apply {
            homeHistoryTitle.text = item.searchText
            val ctx = homeHistoryTab.context
            if (GlassHelper.isLiquidGlassEnabled(ctx) && GlassHelper.isLightTheme(ctx)) {
                homeHistoryTab.setBackgroundResource(R.drawable.search_history_item_glass_light)
                val ink = "#0F1117".toColorInt()
                val slate = ColorStateList.valueOf("#474E5C".toColorInt())
                homeHistoryTitle.setTextColor(ink)
                TextViewCompat.setCompoundDrawableTintList(homeHistoryTitle, slate)
                homeHistoryRemove.imageTintList = slate
            }

            if (isLayout(TV or EMULATOR)) {
                holder.itemView.isFocusable = false
                homeHistoryTab.isFocusable = true
                homeHistoryRemove.isFocusable = true

                homeHistoryTab.setOnFocusChangeListener { v, hasFocus ->
                    if (hasFocus) {
                        v.animate().withLayer().scaleX(1.02f).scaleY(1.02f).translationZ(6f).setDuration(120).start()
                    } else {
                        v.animate().withLayer().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
                    }
                }

                homeHistoryRemove.setOnFocusChangeListener { v, hasFocus ->
                    if (hasFocus) {
                        v.animate().withLayer().scaleX(1.15f).scaleY(1.15f).translationZ(8f).setDuration(120).start()
                    } else {
                        v.animate().withLayer().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
                    }
                }
            }

            homeHistoryTab.setOnLongClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_REMOVE))
                true
            }

            homeHistoryRemove.setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_REMOVE))
            }
            homeHistoryTab.setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(item, SEARCH_HISTORY_OPEN))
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
            if (GlassHelper.isLiquidGlassEnabled(context) && GlassHelper.isLightTheme(context)) {
                val ink = "#0F1117".toColorInt()
                setBackgroundResource(R.drawable.search_history_item_glass_light)
                setTextColor(ink)
                iconTint = ColorStateList.valueOf(ink)
            }
            if (isLayout(TV or EMULATOR)) {
                isFocusable = true
                setOnFocusChangeListener { v, hasFocus ->
                    if (hasFocus) {
                        v.animate().withLayer().scaleX(1.03f).scaleY(1.03f).translationZ(6f).setDuration(120).start()
                    } else {
                        v.animate().withLayer().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
                    }
                }
            }
            setOnClickListener {
                clickCallback.invoke(SearchHistoryCallback(null, SEARCH_HISTORY_CLEAR))
            }
        }
    }
}
