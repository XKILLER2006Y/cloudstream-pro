package com.lagradost.cloudstream3.ui.account

import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.AccountListItemAddBinding
import com.lagradost.cloudstream3.databinding.AccountListItemBinding
import com.lagradost.cloudstream3.databinding.AccountListItemEditBinding
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.account.AccountHelper.showAccountEditDialog
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage

class AccountAdapter(
    private val accountSelectCallback: (DataStoreHelper.Account) -> Unit,
    private val accountCreateCallback: (DataStoreHelper.Account) -> Unit,
    private val accountEditCallback: (DataStoreHelper.Account) -> Unit,
    private val accountDeleteCallback: (DataStoreHelper.Account) -> Unit
) : NoStateAdapter<DataStoreHelper.Account>() {

    companion object {
        const val VIEW_TYPE_SELECT_ACCOUNT = 0
        const val VIEW_TYPE_EDIT_ACCOUNT = 2

        private val rippleTagId = View.generateViewId()

        fun View.setRippleForeground() {
            if (getTag(rippleTagId) == true) return
            val outValue = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            foreground = AppCompatResources.getDrawable(context, outValue.resourceId)
            setTag(rippleTagId, true)
        }
    }

    private inner class SelectAccountViewHolder(
        val binding: AccountListItemBinding,
    ) : ViewHolderState<Any>(binding) {
        var boundItem: DataStoreHelper.Account? = null

        val clickListener = View.OnClickListener {
            boundItem?.let { item -> accountSelectCallback.invoke(item) }
        }

        val longClickListener = View.OnLongClickListener { view ->
            val item = boundItem ?: return@OnLongClickListener false
            showAccountEditDialog(
                context = view.context,
                account = item,
                isNewAccount = false,
                accountEditCallback = { account -> accountEditCallback.invoke(account) },
                accountDeleteCallback = { account -> accountDeleteCallback.invoke(account) }
            )
            true
        }
    }

    private inner class EditAccountViewHolder(
        val binding: AccountListItemEditBinding,
    ) : ViewHolderState<Any>(binding) {
        var boundItem: DataStoreHelper.Account? = null

        val clickListener = View.OnClickListener { view ->
            val item = boundItem ?: return@OnClickListener
            showAccountEditDialog(
                context = view.context,
                account = item,
                isNewAccount = false,
                accountEditCallback = { account -> accountEditCallback.invoke(account) },
                accountDeleteCallback = { account -> accountDeleteCallback.invoke(account) }
            )
        }
    }

    private inner class AddAccountViewHolder(
        val binding: AccountListItemAddBinding,
    ) : ViewHolderState<Any>(binding) {
        val clickListener = View.OnClickListener { view ->
            val accounts = this@AccountAdapter.immutableCurrentList

            val remainingImages =
                DataStoreHelper.profileImages.toSet() - accounts.filter { it.customImage == null }
                    .mapNotNull { DataStoreHelper.profileImages.getOrNull(it.defaultImageIndex) }
                    .toSet()

            val image =
                DataStoreHelper.profileImages.indexOf(
                    remainingImages.randomOrNull()
                        ?: DataStoreHelper.profileImages.random()
                )
            val keyIndex = (accounts.maxOfOrNull { it.keyIndex } ?: 0) + 1

            val accountName = view.context.getString(R.string.account)

            showAccountEditDialog(
                view.context,
                DataStoreHelper.Account(
                    keyIndex = keyIndex,
                    name = "$accountName $keyIndex",
                    customImage = null,
                    defaultImageIndex = image
                ),
                isNewAccount = true,
                accountEditCallback = { account -> accountCreateCallback.invoke(account) },
                accountDeleteCallback = {}
            )
        }
    }

    override val footers: Int = 1
    var viewType = VIEW_TYPE_SELECT_ACCOUNT

    override fun customContentViewType(item: DataStoreHelper.Account): Int {
        return viewType
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: DataStoreHelper.Account,
        position: Int
    ) {
        when (holder) {
            is SelectAccountViewHolder -> holder.binding.apply {
                holder.boundItem = item
                val isTv = isLayout(TV or EMULATOR) || !root.isInTouchMode
                val isLastUsedAccount = item.keyIndex == DataStoreHelper.selectedKeyIndex

                accountName.text = item.name
                accountImage.loadImage(item.image)
                lockIcon.isVisible = item.lockPin != null
                root.isSelected = isLastUsedAccount
                cardView.isSelected = isLastUsedAccount

                if (!isTv) cardView.setRippleForeground()
                root.setOnLongClickListener(if (!isTv) holder.longClickListener else null)
            }

            is EditAccountViewHolder -> holder.binding.apply {
                holder.boundItem = item
                val isTv = isLayout(TV or EMULATOR) || !root.isInTouchMode
                val isLastUsedAccount = item.keyIndex == DataStoreHelper.selectedKeyIndex

                accountName.text = item.name
                accountImage.loadImage(item.image)
                lockIcon.isVisible = item.lockPin != null
                root.isSelected = isLastUsedAccount
                cardView.isSelected = isLastUsedAccount

                if (!isTv) cardView.setRippleForeground()
            }
        }
    }

    override fun onBindFooter(holder: ViewHolderState<Any>) {
        val holderState = holder as? AddAccountViewHolder ?: return
        holderState.binding.apply {
            val isTv = isLayout(TV or EMULATOR) || !root.isInTouchMode
            if (!isTv) cardView.setRippleForeground()
        }
    }

    override fun onCreateFooter(parent: ViewGroup): ViewHolderState<Any> {
        val binding = AccountListItemAddBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val holder = AddAccountViewHolder(binding)
        binding.root.setOnClickListener(holder.clickListener)
        return holder
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        return when (viewType) {
            VIEW_TYPE_SELECT_ACCOUNT -> {
                val binding = AccountListItemBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                val holder = SelectAccountViewHolder(binding)
                binding.root.setOnClickListener(holder.clickListener)
                holder
            }

            VIEW_TYPE_EDIT_ACCOUNT -> {
                val binding = AccountListItemEditBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                val holder = EditAccountViewHolder(binding)
                binding.root.setOnClickListener(holder.clickListener)
                holder
            }

            else -> throw IllegalArgumentException("Invalid view type")
        }
    }
}
