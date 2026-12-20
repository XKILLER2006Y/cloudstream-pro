package com.lagradost.cloudstream3.ui.search

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isGone
import com.lagradost.cloudstream3.databinding.SearchSuggestionFooterBinding
import com.lagradost.cloudstream3.databinding.SearchSuggestionItemBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout

const val SEARCH_SUGGESTION_CLICK = 0
const val SEARCH_SUGGESTION_FILL = 1
const val SEARCH_SUGGESTION_CLEAR = 2

data class SearchSuggestionCallback(
    val suggestion: String,
    val clickAction: Int,
)

private class SearchSuggestionViewHolder(val binding: SearchSuggestionItemBinding) :
    ViewHolderState<Any>(binding) {
    var boundSuggestion: String? = null
    var boundCallback: ((SearchSuggestionCallback) -> Unit)? = null

    val itemClickListener = View.OnClickListener {
        val suggestion = boundSuggestion ?: return@OnClickListener
        boundCallback?.invoke(SearchSuggestionCallback(suggestion, SEARCH_SUGGESTION_CLICK))
    }

    val fillClickListener = View.OnClickListener {
        val suggestion = boundSuggestion ?: return@OnClickListener
        boundCallback?.invoke(SearchSuggestionCallback(suggestion, SEARCH_SUGGESTION_FILL))
    }
}

class SearchSuggestionAdapter(
    private val clickCallback: (SearchSuggestionCallback) -> Unit,
) : NoStateAdapter<String>(diffCallback = BaseDiffCallback(itemSame = { a, b -> a == b })) {

    // Add footer for all layouts
    override val footers = 1

    private val clearClickListener = View.OnClickListener {
        clickCallback.invoke(SearchSuggestionCallback("", SEARCH_SUGGESTION_CLEAR))
    }

    override fun submitList(list: Collection<String>?, commitCallback: Runnable?) {
        super.submitList(list) {
            // Rebind footer only after DiffUtil commits to eliminate ItemAnimator row overlap
            if (footers > 0 && itemCount > 0) {
                notifyItemChanged(itemCount - 1)
            }
            commitCallback?.run()
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding = SearchSuggestionItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val holder = SearchSuggestionViewHolder(binding)
        binding.suggestionItem.setOnClickListener(holder.itemClickListener)
        binding.suggestionFill.setOnClickListener(holder.fillClickListener)
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        (holder as? SearchSuggestionViewHolder)?.apply {
            boundSuggestion = null
            boundCallback = null
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: String,
        position: Int
    ) {
        val suggestionHolder = holder as? SearchSuggestionViewHolder ?: return
        suggestionHolder.boundSuggestion = item
        suggestionHolder.boundCallback = clickCallback
        suggestionHolder.binding.suggestionText.text = item
    }

    override fun onCreateFooter(parent: ViewGroup): ViewHolderState<Any> {
        return ViewHolderState(
            SearchSuggestionFooterBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
    }

    override fun onBindFooter(holder: ViewHolderState<Any>) {
        val binding = holder.view as? SearchSuggestionFooterBinding ?: return
        binding.clearSuggestionsButton.apply {
            isGone = immutableCurrentList.isEmpty()
            if (isLayout(TV or EMULATOR)) {
                isFocusable = true
                isFocusableInTouchMode = true
            }
            setOnClickListener(clearClickListener)
        }
    }
}
