package com.lagradost.cloudstream3.ui.account

import com.lagradost.cloudstream3.utils.DataStoreHelper.Account
import com.lagradost.cloudstream4.state.SearchableData
import com.lagradost.cloudstream4.state.sortByInt
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountAuditHelpersTest {

    private val defaultAccount = Account(
        keyIndex = 0,
        name = "Default",
        defaultImageIndex = 0,
    )

    private val secondAccount = Account(
        keyIndex = 1,
        name = "Second",
        defaultImageIndex = 1,
    )

    @Test
    fun defaultAccountDeleteButtonIsHiddenWhileExistingOthersShowIt() {
        assertFalse(AccountDeletionPolicy.shouldShowDeleteButton(defaultAccount, exists = true))
        assertTrue(AccountDeletionPolicy.shouldShowDeleteButton(secondAccount, exists = true))
        assertFalse(AccountDeletionPolicy.shouldShowDeleteButton(secondAccount, exists = false))
        assertFalse(AccountDeletionPolicy.canDelete(defaultAccount.keyIndex, defaultAccount.keyIndex))
        assertTrue(AccountDeletionPolicy.canDelete(secondAccount.keyIndex, defaultAccount.keyIndex))
    }

    @Test
    fun deletingDefaultAccountActionIsIgnoredByViewModel() {
        val initial = AccountState(
            lastLoginKeyIndex = defaultAccount.keyIndex,
            accounts = SearchableData.from(
                data = persistentMapOf(
                    defaultAccount.keyIndex to defaultAccount,
                    secondAccount.keyIndex to secondAccount,
                ),
                sortedBy = sortByInt { it.keyIndex },
            ),
        )
        val viewModel = AccountViewModel2(defaultAccount, initial)

        viewModel.onAction(AccountAction.DeleteAccount(defaultAccount.keyIndex))

        assertEquals(initial, viewModel.state.value)
        assertTrue(viewModel.state.value.accounts.data.containsKey(defaultAccount.keyIndex))
        assertTrue(viewModel.state.value.accounts.data.containsKey(secondAccount.keyIndex))
    }
}
