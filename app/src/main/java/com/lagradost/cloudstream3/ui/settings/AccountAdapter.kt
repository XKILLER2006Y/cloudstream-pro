package com.lagradost.cloudstream3.ui.settings

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.AccountSingleBinding
import com.lagradost.cloudstream3.syncproviders.AuthData
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage

class AccountClickCallback(val action: Int, val view: View, val card: AuthData)

class AccountAdapter(
    private val clickCallback: (AccountClickCallback) -> Unit
) :
    NoStateAdapter<AuthData>(
        diffCallback = BaseDiffCallback(itemSame = { a, b ->
            a.user.id == b.user.id
        })
    ) {

    private inner class AccountViewHolder(
        val binding: AccountSingleBinding,
    ) : ViewHolderState<Any>(binding) {
        var boundItem: AuthData? = null
        val clickListener = View.OnClickListener { view ->
            boundItem?.let { item ->
                clickCallback.invoke(AccountClickCallback(0, view, item))
            }
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val binding = AccountSingleBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val holder = AccountViewHolder(binding)
        binding.root.setOnClickListener(holder.clickListener)
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        val holderState = holder as? AccountViewHolder ?: return
        holderState.boundItem = null
        clearImage(holderState.binding.accountProfilePicture)
    }

    override fun onBindContent(holder: ViewHolderState<Any>, item: AuthData, position: Int) {
        val holderState = holder as? AccountViewHolder ?: return
        holderState.boundItem = item
        val binding = holderState.binding
        binding.apply {
            accountName.text = item.user.name
                ?: "${binding.accountName.context.getString(R.string.account)} ${position + 1}"
            accountProfilePicture.isVisible = true
            accountProfilePicture.loadImage(
                item.user.profilePicture,
                headers = item.user.profilePictureHeaders
            )
        }
    }
}
