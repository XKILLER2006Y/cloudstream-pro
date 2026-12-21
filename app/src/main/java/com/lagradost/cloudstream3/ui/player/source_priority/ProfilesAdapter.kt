package com.lagradost.cloudstream3.ui.player.source_priority

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.palette.graphics.Palette
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.PlayerQualityProfileItemBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.drawableToBitmap
import com.lagradost.cloudstream3.utils.setText
import java.util.concurrent.ConcurrentHashMap

class ProfilesAdapter(
    val usedProfile: Int?,
    val clickCallback: (oldIndex: Int?, newIndex: Int) -> Unit,
) :
    NoStateAdapter<QualityDataHelper.QualityProfile>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
        a.id == b.id
    })) {

    companion object {
        private val art = arrayOf(
            R.drawable.profile_bg_teal,
            R.drawable.profile_bg_blue,
            R.drawable.profile_bg_dark_blue,
            R.drawable.profile_bg_purple,
            R.drawable.profile_bg_pink,
            R.drawable.profile_bg_red,
            R.drawable.profile_bg_orange,
        )
        private val paletteTints = ConcurrentHashMap<Int, ColorStateList>()
        private val generatingPalettes = ConcurrentHashMap.newKeySet<Int>()

        private fun applyProfileTint(
            wifiText: TextView,
            dataText: TextView,
            downloadText: TextView,
            tint: ColorStateList,
        ) {
            wifiText.backgroundTintList = tint
            dataText.backgroundTintList = tint
            downloadText.backgroundTintList = tint
        }
    }

    private inner class ProfileViewHolder(
        val binding: PlayerQualityProfileItemBinding,
    ) : ViewHolderState<Any>(binding) {
        val clickListener = View.OnClickListener {
            val adapterPos = bindingAdapterPosition
            if (adapterPos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                return@OnClickListener
            }
            val prevIndex = selectedIndex()
            // Prevent UI bug when re-selecting the item quickly
            if (prevIndex == adapterPos) {
                return@OnClickListener
            }
            userSelectedIndex = adapterPos
            clickCallback.invoke(prevIndex, adapterPos)
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val holder = ProfileViewHolder(
            PlayerQualityProfileItemBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )
        holder.binding.cardView.setOnClickListener(holder.clickListener)
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        when (holder) {
            is ProfileViewHolder -> clearImage(holder.binding.profileImageBackground)
            else -> when (val binding = holder.view) {
                is PlayerQualityProfileItemBinding -> clearImage(binding.profileImageBackground)
            }
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: QualityDataHelper.QualityProfile,
        position: Int
    ) {
        val holderState = holder as? ProfileViewHolder ?: return
        val binding = holderState.binding

        val priorityText: TextView = binding.profileText
        val profileBg: ImageView = binding.profileImageBackground
        val wifiText: TextView = binding.textIsWifi
        val dataText: TextView = binding.textIsMobileData
        val downloadText: TextView = binding.textIsDownloadData
        val outline: View = binding.outline
        val itemView = holder.itemView

        priorityText.setText(item.name)
        dataText.isVisible = item.types.contains(QualityDataHelper.QualityProfileType.Data)
        wifiText.isVisible = item.types.contains(QualityDataHelper.QualityProfileType.WiFi)
        downloadText.isVisible = item.types.contains(QualityDataHelper.QualityProfileType.Download)

        outline.isVisible = selectedIndex() == position
        val drawableResId = art[position % art.size]
        profileBg.loadImage(drawableResId)

        val fallbackColor = ContextCompat.getColor(itemView.context, R.color.dubColorBg)
        val cachedTint = paletteTints[drawableResId]
        if (cachedTint != null) {
            applyProfileTint(wifiText, dataText, downloadText, cachedTint)
        } else {
            applyProfileTint(
                wifiText,
                dataText,
                downloadText,
                ColorStateList.valueOf(fallbackColor)
            )
            requestPalette(itemView.context, drawableResId, fallbackColor)
        }

        val textStyle =
            if (item.id == usedProfile) {
                Typeface.BOLD
            } else {
                Typeface.NORMAL
            }

        priorityText.setTypeface(null, textStyle)
        binding.cardView.setOnClickListener(holderState.clickListener)
    }

    private fun requestPalette(context: Context, drawableResId: Int, fallbackColor: Int) {
        if (!generatingPalettes.add(drawableResId)) return
        val bitmap = ContextCompat.getDrawable(context, drawableResId)?.let {
            drawableToBitmap(it)
        }
        if (bitmap == null) {
            generatingPalettes.remove(drawableResId)
            return
        }
        Palette.from(bitmap).generate { palette ->
            val color = palette?.getDarkVibrantColor(fallbackColor) ?: fallbackColor
            paletteTints[drawableResId] = ColorStateList.valueOf(color)
            generatingPalettes.remove(drawableResId)
            if (color != fallbackColor) {
                immutableCurrentList.forEachIndexed { index, _ ->
                    if (art[index % art.size] == drawableResId) {
                        notifyItemChanged(index)
                    }
                }
            }
        }
    }

    private var userSelectedIndex: Int? = null

    /** Selected adapter index, falling back to the profile that is currently in use. */
    private fun selectedIndex(): Int? {
        val list = immutableCurrentList
        val selected = userSelectedIndex
        if (selected != null && selected in list.indices) return selected
        val usedId = usedProfile ?: return null
        return list.indexOfFirst { it.id == usedId }.takeIf { it >= 0 }
    }

    fun getCurrentProfile(): QualityDataHelper.QualityProfile? {
        val index = selectedIndex() ?: return null
        return immutableCurrentList.getOrNull(index)
    }
}
