package com.lagradost.cloudstream3.ui.account

import com.lagradost.cloudstream3.utils.DataStoreHelper

internal object AccountDeletionPolicy {
    const val DEFAULT_KEY_INDEX = 0

    /** The default account is always injected into state and must never be removable. */
    fun canDelete(
        accountKeyIndex: Int,
        defaultKeyIndex: Int = DEFAULT_KEY_INDEX,
    ): Boolean = accountKeyIndex != defaultKeyIndex

    fun shouldShowDeleteButton(
        account: DataStoreHelper.Account,
        exists: Boolean,
        defaultKeyIndex: Int = DEFAULT_KEY_INDEX,
    ): Boolean = exists && canDelete(account.keyIndex, defaultKeyIndex)
}
