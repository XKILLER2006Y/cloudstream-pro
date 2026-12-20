package com.lagradost.cloudstream3.ui.settings.extensions

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.RepositoryItemBinding
import com.lagradost.cloudstream3.databinding.RepositoryItemTvBinding
import com.lagradost.cloudstream3.plugins.RepositoryManager.PREBUILT_REPOSITORIES
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import com.lagradost.cloudstream3.utils.txt

private class RepoPhoneViewHolder(
    val binding: RepositoryItemBinding,
) : ViewHolderState<Any>(binding) {
    var boundItem: RepositoryData? = null
    val errorImage = getImageFromDrawable(binding.root.context, R.drawable.ic_github_logo)
}

private class RepoTvViewHolder(
    val binding: RepositoryItemTvBinding,
) : ViewHolderState<Any>(binding) {
    var boundItem: RepositoryData? = null
    val errorImage = getImageFromDrawable(binding.root.context, R.drawable.ic_github_logo)
}

class RepoAdapter(
    val isSetup: Boolean,
    val clickCallback: RepoAdapter.(RepositoryData) -> Unit,
    val imageClickCallback: RepoAdapter.(RepositoryData) -> Unit,
    /** In setup mode the trash icons will be replaced with download icons */
) :
    NoStateAdapter<RepositoryData>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
        a.url == b.url
    })) {

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        return if (isLayout(TV)) {
            val binding = RepositoryItemTvBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            val holder = RepoTvViewHolder(binding)
            binding.actionButton.setOnClickListener {
                holder.boundItem?.let { item -> imageClickCallback(item) }
            }
            binding.repositoryItemRoot.setOnClickListener {
                holder.boundItem?.let { item -> clickCallback(item) }
            }
            holder
        } else {
            val binding = RepositoryItemBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            val holder = RepoPhoneViewHolder(binding)
            binding.actionButton.setOnClickListener {
                holder.boundItem?.let { item -> imageClickCallback(item) }
            }
            binding.repositoryItemRoot.setOnClickListener {
                holder.boundItem?.let { item -> clickCallback(item) }
            }
            binding.repositoryItemRoot.setOnLongClickListener {
                val item = holder.boundItem ?: return@setOnLongClickListener false
                val shareableRepoData =
                    "${item.name}$SHAREABLE_REPO_SEPARATOR\n ${item.url}"
                clipboardHelper(txt(R.string.repo_copy_label), shareableRepoData)
                true
            }
            holder
        }
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        when (holder) {
            is RepoPhoneViewHolder -> {
                holder.boundItem = null
                clearImage(holder.binding.entryIcon)
            }
            is RepoTvViewHolder -> {
                holder.boundItem = null
                clearImage(holder.binding.entryIcon)
            }
        }
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: RepositoryData, position: Int) {
        val isPrebuilt = PREBUILT_REPOSITORIES.contains(item)
        val drawable =
            if (isSetup) R.drawable.netflix_download else R.drawable.ic_baseline_delete_outline_24
        when (holder) {
            is RepoTvViewHolder -> {
                holder.boundItem = item
                holder.binding.apply {
                    // Only shows icon if on setup or if it isn't a prebuilt repo.
                    // No delete buttons on prebuilt repos.
                    val shouldShowAction = !isPrebuilt || isSetup
                    actionButton.isVisible = shouldShowAction
                    if (shouldShowAction) {
                        actionButton.setImageResource(drawable)
                        actionButton.contentDescription = root.context.getString(
                            if (isSetup) R.string.download else R.string.delete_repository
                        )
                    }

                    mainText.text = item.name
                    subText.text = item.url
                    if (!item.iconUrl.isNullOrEmpty()) {
                        entryIcon.loadImage(item.iconUrl) {
                            error(holder.errorImage)
                        }
                    } else {
                        entryIcon.loadImage(R.drawable.ic_github_logo)
                    }
                }
            }

            is RepoPhoneViewHolder -> {
                holder.boundItem = item
                holder.binding.apply {
                    // Only shows icon if on setup or if it isn't a prebuilt repo.
                    // No delete buttons on prebuilt repos.
                    val shouldShowAction = !isPrebuilt || isSetup
                    actionButton.isVisible = shouldShowAction
                    if (shouldShowAction) {
                        actionButton.setImageResource(drawable)
                        actionButton.contentDescription = root.context.getString(
                            if (isSetup) R.string.download else R.string.delete_repository
                        )
                    }

                    mainText.text = item.name
                    subText.text = item.url
                    if (!item.iconUrl.isNullOrEmpty()) {
                        entryIcon.loadImage(item.iconUrl) {
                            error(holder.errorImage)
                        }
                    } else {
                        entryIcon.loadImage(R.drawable.ic_github_logo)
                    }
                }
            }
        }
    }

    companion object {
        const val SHAREABLE_REPO_SEPARATOR = " : "
    }
}
