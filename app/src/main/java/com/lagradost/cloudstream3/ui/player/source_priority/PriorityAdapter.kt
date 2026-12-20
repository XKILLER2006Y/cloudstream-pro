package com.lagradost.cloudstream3.ui.player.source_priority

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.lagradost.cloudstream3.databinding.PlayerPrioritizeItemBinding
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import java.text.NumberFormat
import java.util.Locale

data class SourcePriority<T>(
    val data: T,
    val name: String,
    var priority: Int
)

class PriorityAdapter<T>() :
    NoStateAdapter<SourcePriority<T>>() {

    private var numberFormatLocale: Locale? = null
    private var numberFormat: NumberFormat? = null

    private fun formatPriority(value: Int): String {
        val locale = Locale.getDefault()
        val format = numberFormat
        if (format == null || numberFormatLocale != locale) {
            val created = NumberFormat.getIntegerInstance(locale)
            numberFormat = created
            numberFormatLocale = locale
            return created.format(value)
        }
        return format.format(value)
    }

    private class PriorityViewHolder(
        val binding: PlayerPrioritizeItemBinding,
        private val formatPriority: (Int) -> String,
    ) : ViewHolderState<Any>(binding) {
        var boundItem: SourcePriority<*>? = null

        val addClickListener = View.OnClickListener {
            val item = boundItem ?: return@OnClickListener
            item.priority++
            binding.priorityNumber.text = formatPriority(item.priority)
        }

        val subtractClickListener = View.OnClickListener {
            val item = boundItem ?: return@OnClickListener
            item.priority--
            binding.priorityNumber.text = formatPriority(item.priority)
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding = PlayerPrioritizeItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val holder = PriorityViewHolder(binding) { value -> formatPriority(value) }
        binding.addButton.setOnClickListener(holder.addClickListener)
        binding.subtractButton.setOnClickListener(holder.subtractClickListener)
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        (holder as? PriorityViewHolder)?.boundItem = null
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: SourcePriority<T>,
        position: Int
    ) {
        val holderState = holder as? PriorityViewHolder ?: return
        holderState.boundItem = item
        val binding = holderState.binding
        binding.priorityText.text = item.name
        binding.priorityNumber.text = formatPriority(item.priority)
    }
}
