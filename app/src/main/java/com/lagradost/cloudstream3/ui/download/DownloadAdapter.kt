package com.lagradost.cloudstream3.ui.download

import android.annotation.SuppressLint
import android.text.format.Formatter.formatShortFileSize
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import coil3.dispose
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.DownloadChildEpisodeBinding
import com.lagradost.cloudstream3.databinding.DownloadHeaderEpisodeBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.download.button.DownloadStatusTell
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout

const val DOWNLOAD_ACTION_PLAY_FILE = 0
const val DOWNLOAD_ACTION_DELETE_FILE = 1
const val DOWNLOAD_ACTION_RESUME_DOWNLOAD = 2
const val DOWNLOAD_ACTION_PAUSE_DOWNLOAD = 3
const val DOWNLOAD_ACTION_DOWNLOAD = 4
const val DOWNLOAD_ACTION_LONG_CLICK = 5
const val DOWNLOAD_ACTION_CANCEL_PENDING = 6

const val DOWNLOAD_ACTION_GO_TO_CHILD = 0
const val DOWNLOAD_ACTION_LOAD_RESULT = 1

sealed class VisualDownloadCached {
    abstract val currentBytes: Long
    abstract val totalBytes: Long
    abstract val data: DownloadObjects.DownloadCached
    abstract var isSelected: Boolean

    data class Child(
        override val currentBytes: Long,
        override val totalBytes: Long,
        override val data: DownloadObjects.DownloadEpisodeCached,
        override var isSelected: Boolean,
    ) : VisualDownloadCached()

    data class Header(
        override val currentBytes: Long,
        override val totalBytes: Long,
        override val data: DownloadObjects.DownloadHeaderCached,
        override var isSelected: Boolean,
        val child: DownloadObjects.DownloadEpisodeCached?,
        val currentOngoingDownloads: Int,
        val totalDownloads: Int,
    ) : VisualDownloadCached()
}

data class DownloadClickEvent(
    val action: Int,
    val data: DownloadObjects.DownloadEpisodeCached
)

data class DownloadHeaderClickEvent(
    val action: Int,
    val data: DownloadObjects.DownloadHeaderCached
)

private class DownloadHeaderViewHolder(val binding: DownloadHeaderEpisodeBinding) :
    ViewHolderState<Any>(binding) {
    var boundCard: VisualDownloadCached.Header? = null
    var boundChild: VisualDownloadCached.Child? = null
    var boundHeaderClickCallback: ((DownloadHeaderClickEvent) -> Unit)? = null
    var boundItemClickCallback: ((DownloadClickEvent) -> Unit)? = null
    var boundSelectionChangedCallback: ((Int, Boolean) -> Unit)? = null
    var multiDeleteState: Boolean = false
    var boundPosterUrl: String? = null
    var appliedGlassStyle: Int = Int.MIN_VALUE

    val headerClickListener = View.OnClickListener {
        val card = boundCard ?: return@OnClickListener
        if (multiDeleteState) {
            toggleIsChecked(binding.deleteCheckbox, card.data.id)
        } else {
            val child = boundChild
            if (child != null) {
                boundItemClickCallback?.invoke(
                    DownloadClickEvent(
                        DOWNLOAD_ACTION_PLAY_FILE,
                        child.data
                    )
                )
            } else {
                boundHeaderClickCallback?.invoke(
                    DownloadHeaderClickEvent(
                        DOWNLOAD_ACTION_GO_TO_CHILD,
                        card.data
                    )
                )
            }
        }
    }

    val headerLongClickListener = View.OnLongClickListener {
        val card = boundCard ?: return@OnLongClickListener true
        if (multiDeleteState) {
            toggleIsChecked(binding.deleteCheckbox, card.data.id)
        } else {
            boundSelectionChangedCallback?.invoke(card.data.id, true)
        }
        true
    }

    val posterClickListener = View.OnClickListener {
        val card = boundCard ?: return@OnClickListener
        if (multiDeleteState) {
            toggleIsChecked(binding.deleteCheckbox, card.data.id)
        } else {
            boundHeaderClickCallback?.invoke(
                DownloadHeaderClickEvent(
                    DOWNLOAD_ACTION_LOAD_RESULT,
                    card.data
                )
            )
        }
    }

    val posterLongClickListener = View.OnLongClickListener {
        val card = boundCard ?: return@OnLongClickListener true
        toggleIsChecked(binding.deleteCheckbox, card.data.id)
        true
    }

    val checkboxListener = android.widget.CompoundButton.OnCheckedChangeListener { _, isChecked ->
        val card = boundCard ?: return@OnCheckedChangeListener
        boundSelectionChangedCallback?.invoke(card.data.id, isChecked)
    }

    private fun toggleIsChecked(checkbox: CheckBox, itemId: Int) {
        val isChecked = !checkbox.isChecked
        checkbox.isChecked = isChecked
        if (!multiDeleteState) {
            boundSelectionChangedCallback?.invoke(itemId, isChecked)
        }
    }
}

private class DownloadChildViewHolder(val binding: DownloadChildEpisodeBinding) :
    ViewHolderState<Any>(binding) {
    var boundCard: VisualDownloadCached.Child? = null
    var boundItemClickCallback: ((DownloadClickEvent) -> Unit)? = null
    var boundSelectionChangedCallback: ((Int, Boolean) -> Unit)? = null
    var multiDeleteState: Boolean = false

    val holderClickListener = View.OnClickListener {
        val card = boundCard ?: return@OnClickListener
        if (multiDeleteState) {
            toggleIsChecked(binding.deleteCheckbox, card.data.id)
        } else {
            boundItemClickCallback?.invoke(
                DownloadClickEvent(
                    DOWNLOAD_ACTION_PLAY_FILE,
                    card.data
                )
            )
        }
    }

    val holderLongClickListener = View.OnLongClickListener {
        val card = boundCard ?: return@OnLongClickListener true
        if (multiDeleteState) {
            toggleIsChecked(binding.deleteCheckbox, card.data.id)
        } else {
            boundSelectionChangedCallback?.invoke(card.data.id, true)
        }
        true
    }

    val checkboxListener = android.widget.CompoundButton.OnCheckedChangeListener { _, isChecked ->
        val card = boundCard ?: return@OnCheckedChangeListener
        boundSelectionChangedCallback?.invoke(card.data.id, isChecked)
    }

    private fun toggleIsChecked(checkbox: CheckBox, itemId: Int) {
        val isChecked = !checkbox.isChecked
        checkbox.isChecked = isChecked
        if (!multiDeleteState) {
            boundSelectionChangedCallback?.invoke(itemId, isChecked)
        }
    }
}

class DownloadAdapter(
    private val onHeaderClickEvent: (DownloadHeaderClickEvent) -> Unit,
    private val onItemClickEvent: (DownloadClickEvent) -> Unit,
    private val onItemSelectionChanged: (Int, Boolean) -> Unit,
) : NoStateAdapter<VisualDownloadCached>(DiffCallback()) {

    private var isMultiDeleteState: Boolean = false

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CHILD = 1
    }


    private fun bindHeader(holder: DownloadHeaderViewHolder, card: VisualDownloadCached.Header?) {
        val binding = holder.binding
        holder.boundCard = card
        holder.boundChild = card?.child
        if (card == null) return
        holder.boundHeaderClickCallback = onHeaderClickEvent
        holder.boundItemClickCallback = onItemClickEvent
        holder.boundSelectionChangedCallback = onItemSelectionChanged
        holder.multiDeleteState = isMultiDeleteState

        val data = card.data
        binding.apply {
            val ctx = binding.root.context
            val isLiquid = GlassHelper.isLiquidGlassEnabled(ctx) && !isLayout(TV)
            val glassStyle = if (isLiquid) {
                if (GlassHelper.isLightTheme(ctx)) 2 else 1
            } else {
                0
            }
            if (holder.appliedGlassStyle != glassStyle) {
                holder.appliedGlassStyle = glassStyle
                if (isLiquid) {
                    val isLight = glassStyle == 2
                    episodeHolder.setCardBackgroundColor(android.graphics.Color.TRANSPARENT)
                    episodeHolder.cardElevation = 0f
                    episodeHolder.getChildAt(0)?.setBackgroundResource(
                        if (isLight) R.drawable.liquid_glass_card_bg_light else R.drawable.liquid_glass_card_bg
                    )
                    GlassHelper.attachTactilePressPhysics(episodeHolder)
                }
            }

            val posterUrl = data.poster
            if (posterUrl.isNullOrBlank()) {
                holder.boundPosterUrl = null
                downloadHeaderPoster.dispose()
            } else if (holder.boundPosterUrl != posterUrl || downloadHeaderPoster.drawable == null) {
                holder.boundPosterUrl = posterUrl
                downloadHeaderPoster.loadImage(posterUrl)
            }
            downloadHeaderTitle.text = data.name
            val formattedSize = formatShortFileSize(binding.root.context, card.totalBytes)

            if (card.child != null) {
                handleChildDownload(card, formattedSize)
            } else handleParentDownload(card, formattedSize)

            deleteCheckbox.setOnCheckedChangeListener(null)
            deleteCheckbox.apply {
                isVisible = isMultiDeleteState
                isChecked = card.isSelected
            }

            if (isMultiDeleteState) {
                deleteCheckbox.setOnCheckedChangeListener(holder.checkboxListener)
            }
        }
    }

    private fun DownloadHeaderEpisodeBinding.handleChildDownload(
        card: VisualDownloadCached.Header,
        formattedSize: String
    ) {
        card.child ?: return
        downloadHeaderGotoChild.isVisible = false

        val posDur = getViewPos(card.data.id)
        watchProgressContainer.isVisible = true
        downloadHeaderEpisodeProgress.apply {
            isVisible = posDur != null
            posDur?.let {
                val max = (it.duration / 1000).toInt()
                val progress = (it.position / 1000).toInt()

                if (max > 0 && progress >= (0.95 * max).toInt()) {
                    playIcon.setImageResource(R.drawable.ic_baseline_check_24)
                    isVisible = false
                } else {
                    playIcon.setImageResource(R.drawable.netflix_play)
                    this.max = max
                    this.progress = progress
                    isVisible = true
                }
            }
        }

        downloadButton.resetView()
        val status = downloadButton.getStatus(card.child.id, card.currentBytes, card.totalBytes)
        if (status == DownloadStatusTell.IsDone) {
            // We do this here instead if we are finished downloading
            // so that we can use the value from the view model
            // rather than extra unneeded disk operations and to prevent a
            // delay in updating download icon state.
            downloadButton.setProgress(card.currentBytes, card.totalBytes)
            downloadButton.applyMetaData(card.child.id, card.currentBytes, card.totalBytes)
            // We will let the view model handle this
            downloadButton.doSetProgress = false
            downloadButton.progressBar.progressDrawable =
                downloadButton.getDrawableFromStatus(status)
                    ?.let { ContextCompat.getDrawable(downloadButton.context, it) }
            downloadHeaderInfo.text = formattedSize
        } else {
            // We need to make sure we restore the correct progress
            // when we refresh data in the adapter.
            val drawable = downloadButton.getDrawableFromStatus(status)?.let {
                ContextCompat.getDrawable(downloadButton.context, it)
            }
            downloadButton.statusView.setImageDrawable(drawable)
            downloadButton.progressBar.progressDrawable =
                ContextCompat.getDrawable(
                    downloadButton.context,
                    downloadButton.progressDrawable
                )
        }

        downloadHeaderInfo.isVisible = true
        downloadButton.setDefaultClickListener(card.child, downloadHeaderInfo, onItemClickEvent)
        downloadButton.isVisible = !isMultiDeleteState
    }

    private fun DownloadHeaderEpisodeBinding.handleParentDownload(
        card: VisualDownloadCached.Header,
        formattedSize: String
    ) {
        downloadButton.resetViewData()
        watchProgressContainer.isVisible = false
        downloadButton.isVisible = false
        downloadHeaderEpisodeProgress.isVisible = false
        downloadHeaderGotoChild.isVisible = !isMultiDeleteState

        try {
            downloadHeaderInfo.isVisible = true
            downloadHeaderInfo.text =
                downloadHeaderInfo.context.getString(R.string.extra_info_format).format(
                    card.totalDownloads,
                    downloadHeaderInfo.context.resources.getQuantityString(
                        R.plurals.episodes,
                        card.totalDownloads
                    ),
                    formattedSize
                )
        } catch (e: Exception) {
            downloadHeaderInfo.text = null
            logError(e)
        }
    }

    private fun bindChild(holder: DownloadChildViewHolder, card: VisualDownloadCached.Child?) {
        val binding = holder.binding
        holder.boundCard = card
        if (card == null) return
        holder.boundItemClickCallback = onItemClickEvent
        holder.boundSelectionChangedCallback = onItemSelectionChanged
        holder.multiDeleteState = isMultiDeleteState

        val data = card.data
        binding.apply {
            val posDur = getViewPos(data.id)
            downloadChildEpisodeProgress.apply {
                isVisible = posDur != null
                posDur?.let {
                    val max = (it.duration / 1000).toInt()
                    val progress = (it.position / 1000).toInt()

                    if (max > 0 && progress >= (0.95 * max).toInt()) {
                        downloadChildEpisodePlay.setImageResource(R.drawable.ic_baseline_check_24)
                        isVisible = false
                    } else {
                        downloadChildEpisodePlay.setImageResource(R.drawable.play_button_transparent)
                        this.max = max
                        this.progress = progress
                        isVisible = true
                    }
                }
            }

            downloadButton.resetView()
            val status = downloadButton.getStatus(data.id, card.currentBytes, card.totalBytes)
            if (status == DownloadStatusTell.IsDone) {
                // We do this here instead if we are finished downloading
                // so that we can use the value from the view model
                // rather than extra unneeded disk operations and to prevent a
                // delay in updating download icon state.
                downloadButton.setProgress(card.currentBytes, card.totalBytes)
                downloadButton.applyMetaData(data.id, card.currentBytes, card.totalBytes)
                // We will let the view model handle this
                downloadButton.doSetProgress = false
                downloadButton.progressBar.progressDrawable =
                    downloadButton.getDrawableFromStatus(status)
                        ?.let { ContextCompat.getDrawable(downloadButton.context, it) }
                downloadChildEpisodeTextExtra.text =
                    formatShortFileSize(downloadChildEpisodeTextExtra.context, card.totalBytes)
            } else {
                // We need to make sure we restore the correct progress
                // when we refresh data in the adapter.
                val drawable = downloadButton.getDrawableFromStatus(status)?.let {
                    ContextCompat.getDrawable(downloadButton.context, it)
                }
                downloadButton.statusView.setImageDrawable(drawable)
                downloadButton.progressBar.progressDrawable =
                    ContextCompat.getDrawable(
                        downloadButton.context,
                        downloadButton.progressDrawable
                    )
            }

            downloadButton.setDefaultClickListener(
                data,
                downloadChildEpisodeTextExtra,
                onItemClickEvent
            )
            downloadButton.isVisible = !isMultiDeleteState

            downloadChildEpisodeText.apply {
                text = context.getNameFull(data.name, data.episode, data.season)
                isSelected = true // Needed for text repeating
            }

            deleteCheckbox.setOnCheckedChangeListener(null)
            deleteCheckbox.apply {
                isVisible = isMultiDeleteState
                isChecked = card.isSelected
            }

            if (isMultiDeleteState) {
                deleteCheckbox.setOnCheckedChangeListener(holder.checkboxListener)
            }
        }
    }

    override fun onCreateCustomContent(parent: ViewGroup, viewType: Int): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> {
                val binding = DownloadHeaderEpisodeBinding.inflate(inflater, parent, false)
                val holder = DownloadHeaderViewHolder(binding)
                binding.episodeHolder.setOnClickListener(holder.headerClickListener)
                binding.episodeHolder.setOnLongClickListener(holder.headerLongClickListener)
                binding.downloadHeaderPoster.setOnClickListener(holder.posterClickListener)
                binding.downloadHeaderPoster.setOnLongClickListener(holder.posterLongClickListener)
                holder
            }

            VIEW_TYPE_CHILD -> {
                val binding = DownloadChildEpisodeBinding.inflate(inflater, parent, false)
                val holder = DownloadChildViewHolder(binding)
                binding.downloadChildEpisodeHolder.setOnClickListener(holder.holderClickListener)
                binding.downloadChildEpisodeHolder.setOnLongClickListener(holder.holderLongClickListener)
                holder
            }

            else -> throw IllegalArgumentException("Invalid view type")
        }
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        when (holder) {
            is DownloadHeaderViewHolder -> {
                holder.boundCard = null
                holder.boundChild = null
                holder.boundHeaderClickCallback = null
                holder.boundItemClickCallback = null
                holder.boundSelectionChangedCallback = null
                holder.boundPosterUrl = null
                holder.binding.downloadHeaderPoster.dispose()
            }

            is DownloadChildViewHolder -> {
                holder.boundCard = null
                holder.boundItemClickCallback = null
                holder.boundSelectionChangedCallback = null
            }
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: VisualDownloadCached,
        position: Int
    ) {
        when (holder) {
            is DownloadHeaderViewHolder -> bindHeader(
                holder,
                item as? VisualDownloadCached.Header
            )

            is DownloadChildViewHolder -> bindChild(
                holder,
                item as? VisualDownloadCached.Child
            )
        }
    }

    override fun customContentViewType(item: VisualDownloadCached): Int {
        return when (item) {
            is VisualDownloadCached.Child -> VIEW_TYPE_CHILD
            is VisualDownloadCached.Header -> VIEW_TYPE_HEADER
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun setIsMultiDeleteState(value: Boolean) {
        if (isMultiDeleteState == value) return
        isMultiDeleteState = value
        notifyDataSetChanged() // This is shit, but what can you do?
    }

    class DiffCallback : DiffUtil.ItemCallback<VisualDownloadCached>() {
        override fun areItemsTheSame(
            oldItem: VisualDownloadCached,
            newItem: VisualDownloadCached
        ): Boolean {
            return oldItem.data.id == newItem.data.id
        }

        override fun areContentsTheSame(
            oldItem: VisualDownloadCached,
            newItem: VisualDownloadCached
        ): Boolean {
            return oldItem == newItem
        }
    }
}