package com.lagradost.cloudstream3.ui.library

import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.AuthData
import com.lagradost.cloudstream3.syncproviders.AuthToken
import com.lagradost.cloudstream3.syncproviders.AuthUser
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.syncproviders.SyncRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAuditHelpersTest {

    private val supported = listOf(
        ListSorting.Query,
        ListSorting.AlphabeticalA,
        ListSorting.AlphabeticalZ,
        ListSorting.RatingHigh,
    )

    @Test
    fun searchQuerySortIsTransientAndDoesNotPersistQuery() {
        val decision = LibrarySortPolicy.onRequest(
            requested = ListSorting.Query,
            query = "dragon",
            persistedMode = ListSorting.AlphabeticalZ.ordinal,
            supported = supported,
        )

        assertEquals(ListSorting.Query, decision.method)
        assertEquals("dragon", decision.query)
        assertNull(decision.persistMode)
        assertEquals(ListSorting.Query, decision.currentMethod)
    }

    @Test
    fun clearingSearchRestoresPreviouslySavedSort() {
        val decision = LibrarySortPolicy.onRequest(
            requested = ListSorting.Query,
            query = "   ",
            persistedMode = ListSorting.AlphabeticalZ.ordinal,
            supported = supported,
        )

        assertEquals(ListSorting.AlphabeticalZ, decision.method)
        assertNull(decision.query)
        assertNull(decision.persistMode)
        assertEquals(ListSorting.AlphabeticalZ, decision.currentMethod)
    }

    @Test
    fun clearingSearchFallsBackWhenSavedSortWasQueryOrUnsupported() {
        val legacyQuery = LibrarySortPolicy.onRequest(
            requested = ListSorting.Query,
            query = "",
            persistedMode = ListSorting.Query.ordinal,
            supported = supported,
        )
        assertEquals(ListSorting.Query, legacyQuery.method)

        val unsupported = LibrarySortPolicy.onRequest(
            requested = ListSorting.Query,
            query = null,
            persistedMode = ListSorting.RatingLow.ordinal,
            supported = supported,
        )
        assertEquals(ListSorting.Query, unsupported.method)
    }

    @Test
    fun choosingRealSortPersistsImmediatelyAndQueuesWhileLoading() {
        val decision = LibrarySortPolicy.onRequest(
            requested = ListSorting.RatingHigh,
            query = "ignored",
            persistedMode = ListSorting.AlphabeticalA.ordinal,
            supported = supported,
        )

        assertEquals(ListSorting.RatingHigh, decision.method)
        assertNull(decision.query)
        assertEquals(ListSorting.RatingHigh.ordinal, decision.persistMode)
        assertEquals(ListSorting.RatingHigh, decision.currentMethod)

        val reload = LibrarySortPolicy.onReload(
            persistedMode = decision.persistMode!!,
            supported = supported,
            pending = decision,
        )
        assertEquals(ListSorting.RatingHigh, reload.method)
    }

    @Test
    fun reloadUsesSavedSortOrTransientNoSortWithoutPersistingQuery() {
        val saved = LibrarySortPolicy.onReload(
            persistedMode = ListSorting.AlphabeticalA.ordinal,
            supported = supported,
            pending = null,
        )
        assertEquals(ListSorting.AlphabeticalA, saved.method)
        assertNull(saved.persistMode)

        val unsupported = LibrarySortPolicy.onReload(
            persistedMode = ListSorting.RatingLow.ordinal,
            supported = supported,
            pending = null,
        )
        assertEquals(ListSorting.Query, unsupported.method)
        assertNull(unsupported.persistMode)

        val legacy = LibrarySortPolicy.onReload(
            persistedMode = ListSorting.Query.ordinal,
            supported = supported,
            pending = null,
        )
        assertEquals(ListSorting.Query, legacy.method)
        assertNull(legacy.persistMode)
    }

    private class FakeSyncApi(
        override val name: String,
        override val idPrefix: String,
        override val requiresLogin: Boolean = true,
    ) : SyncAPI()

    private fun authData(id: Int): AuthData = AuthData(
        user = AuthUser(
            id = id,
            name = "user$id",
            profilePicture = null,
        ),
        token = AuthToken(payload = ""),
    )

    @Test
    fun syncApiReResolvesWhenAvailableAccountsChange() {
        val apiA = FakeSyncApi("Provider A", "prefixA")
        val apiB = FakeSyncApi("Provider B", "prefixB")
        val apiLocal = FakeSyncApi("Local", "prefixLocal", requiresLogin = false)
        val repos = listOf(SyncRepo(apiA), SyncRepo(apiB), SyncRepo(apiLocal))

        synchronized(AccountManager.cachedAccounts) {
            synchronized(AccountManager.cachedAccountIds) {
                val originalAccounts = AccountManager.cachedAccounts.toMap()
                val originalIds = AccountManager.cachedAccountIds.toMap()
                try {
                    AccountManager.cachedAccounts.clear()
                    AccountManager.cachedAccountIds.clear()
                    for (api in AccountManager.allApis) {
                        AccountManager.cachedAccounts[api.idPrefix] = emptyArray()
                        AccountManager.cachedAccountIds[api.idPrefix] = AccountManager.NONE_ID
                    }
                    val availableBefore = repos.filter { it.isAvailable }
                    assertFalse(availableBefore.any { it.name == "Provider A" })
                    assertEquals("Local", LibrarySyncPolicy.resolve(availableBefore, "Provider A")?.name)

                    // Switch to account where provider A is logged in.
                    AccountManager.cachedAccounts["prefixA"] = arrayOf(authData(1))
                    AccountManager.cachedAccountIds["prefixA"] = 1
                    val availableAfter = repos.filter { it.isAvailable }
                    assertTrue(availableAfter.any { it.name == "Provider A" })
                    assertEquals("Provider A", LibrarySyncPolicy.resolve(availableAfter, "Provider A")?.name)

                    // Account switch with no prior selection falls back to first available provider.
                    assertEquals("Provider A", LibrarySyncPolicy.resolve(availableAfter, "Unknown")?.name)
                    assertEquals("Local", LibrarySyncPolicy.resolve(repos.filter { it.isAvailable && it.name == "Local" }, null)?.name)
                } finally {
                    AccountManager.cachedAccounts.clear()
                    AccountManager.cachedAccounts.putAll(originalAccounts)
                    AccountManager.cachedAccountIds.clear()
                    AccountManager.cachedAccountIds.putAll(originalIds)
                }
            }
        }
    }
}
