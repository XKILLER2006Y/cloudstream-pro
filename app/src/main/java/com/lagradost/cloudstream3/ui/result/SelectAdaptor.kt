package com.lagradost.cloudstream3.ui.result

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.databinding.ResultSelectionBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.setText

typealias SelectData = Pair<UiText?, Any>

class SelectAdaptor(val callback: (Any) -> Unit) :
    NoStateAdapter<SelectData>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
        a.second == b.second
    }, contentSame = { a, b ->
        a == b
    })) {
    private var selectedIndex: Int = -1

    private inner class SelectViewHolder(
        val binding: ResultSelectionBinding,
    ) : ViewHolderState<Any>(binding) {
        var boundValue: Any? = null
        val clickListener = View.OnClickListener {
            boundValue?.let { value -> callback.invoke(value) }
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding = ResultSelectionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val holder = SelectViewHolder(binding)
        binding.root.apply {
            if (isLayout(TV)) {
                isFocusable = true
                isFocusableInTouchMode = true
            }
            setOnClickListener(holder.clickListener)
        }
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        (holder as? SelectViewHolder)?.boundValue = null
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: SelectData, position: Int) {
        val holderState = holder as? SelectViewHolder ?: return
        holderState.boundValue = item.second
        holderState.binding.root.apply {
            isSelected = position == selectedIndex
            setText(item.first)
        }
    }

    override fun onViewDetachedFromWindow(holder: ViewHolderState<Any>) {
        if (holder.itemView.hasFocus()) {
            holder.itemView.clearFocus()
        }
    }

    fun select(newIndex: Int, recyclerView: RecyclerView?) {
        if (recyclerView == null) return
        if (newIndex == selectedIndex) return
        val oldIndex = selectedIndex
        selectedIndex = newIndex

        if (selectedIndex in 0 until itemCount) {
            notifyItemChanged(selectedIndex)
        }
        if (oldIndex in 0 until itemCount) {
            notifyItemChanged(oldIndex)
        }
    }
}
