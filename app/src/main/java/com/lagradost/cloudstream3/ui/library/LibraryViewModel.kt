package com.lagradost.cloudstream3.ui.library

import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.throwAbleToResource
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

enum class ListSorting(@StringRes val stringRes: Int) {
    Query(R.string.none),
    RatingHigh(R.string.sort_rating_desc),
    RatingLow(R.string.sort_rating_asc),
    UpdatedNew(R.string.sort_updated_new),
    UpdatedOld(R.string.sort_updated_old),
    AlphabeticalA(R.string.sort_alphabetical_a),
    AlphabeticalZ(R.string.sort_alphabetical_z),
    ReleaseDateNew(R.string.sort_release_date_new),
    ReleaseDateOld(R.string.sort_release_date_old),
}

const val LAST_SYNC_API_KEY = "last_sync_api"

class LibraryViewModel : ViewModel() {
    fun switchPage(page: Int) {
        _currentPage.postValue(page)
    }

    private val _currentPage: MutableLiveData<Int> = MutableLiveData(0)
    val currentPage: LiveData<Int> = _currentPage

    private val _pages: MutableLiveData<Resource<List<SyncAPI.Page>>> = MutableLiveData(null)
    val pages: LiveData<Resource<List<SyncAPI.Page>>> = _pages

    private val _currentApiName: MutableLiveData<String> = MutableLiveData("")
    val currentApiName: LiveData<String> = _currentApiName

    private val availableSyncApis
        get() = AccountManager.syncApis.filter { it.isAvailable }

    private fun resolveCurrentSyncApi() = LibrarySyncPolicy.resolve(
        availableApis = availableSyncApis,
        lastSelection = getKey<String>("$currentAccount/$LAST_SYNC_API_KEY"),
    )

    var currentSyncApi = resolveCurrentSyncApi()
        private set(value) {
            field = value
            setKey("$currentAccount/$LAST_SYNC_API_KEY", field?.name)
        }

    val availableApiNames: List<String>
        get() = availableSyncApis.map { it.name }

    var sortingMethods = emptyList<ListSorting>()
        private set

    var currentSortingMethod: ListSorting? = sortingMethods.firstOrNull()
        private set

    private val reloadMutex = Mutex()
    private var reloadJob: Job? = null
    private var sortJob: Job? = null
    private val sortGeneration = AtomicLong(0L)
    @Volatile
    private var pendingSort: LibrarySortDecision? = null

    fun switchList(name: String) {
        val target = availableSyncApis.firstOrNull { it.name == name }
        val changed = if (target != null) {
            val diff = target != currentSyncApi
            currentSyncApi = target
            diff
        } else {
            false
        }
        _currentApiName.postValue(currentSyncApi?.name ?: "")
        if (changed) {
            _currentPage.postValue(0)
        }
        reloadPages(true)
    }

    fun sort(method: ListSorting, query: String? = null) {
        val decision = LibrarySortPolicy.onRequest(
            requested = method,
            query = query,
            persistedMode = DataStoreHelper.librarySortingMode,
            supported = sortingMethods,
        )
        decision.persistMode?.let { DataStoreHelper.librarySortingMode = it }
        currentSortingMethod = decision.currentMethod
        pendingSort = decision

        val generation = sortGeneration.incrementAndGet()
        sortJob?.cancel()
        sortJob = ioSafe {
            val value = _pages.value ?: return@ioSafe
            if (value is Resource.Success && sortGeneration.get() == generation) {
                if (pendingSort === decision) pendingSort = null
                sort(decision, value.value)
            }
        }
    }

    private fun sort(decision: LibrarySortDecision, items: List<SyncAPI.Page>) {
        val method = decision.method
        val query = decision.query
        currentSortingMethod = decision.currentMethod
        decision.persistMode?.let { DataStoreHelper.librarySortingMode = it }

        val sortedPages = items.map { page ->
            SyncAPI.Page(page.title, page.items.toList()).apply {
                sort(method, query)
            }
        }
        _pages.postValue(Resource.Success(sortedPages))
    }

    fun reloadPages(forceReload: Boolean) {
        // Only skip loading if its not forced and pages is not empty
        if (!forceReload && (pages.value as? Resource.Success)?.value?.isNotEmpty() == true &&
            currentSyncApi?.requireLibraryRefresh != true
        ) return

        val previousReload = reloadJob
        previousReload?.cancel()
        reloadJob = ioSafe {
            previousReload?.join()
            reloadMutex.withLock {
                val repo = resolveCurrentSyncApi()
                currentSyncApi = repo
                if (repo == null) {
                    _currentApiName.postValue("")
                    _pages.postValue(Resource.Failure(false, "No sync provider available"))
                    return@withLock
                }
                _currentApiName.postValue(repo.name)
                _pages.postValue(Resource.Loading())
                val libraryResource = repo.library()
                val err = libraryResource.exceptionOrNull()
                if (err != null) {
                    _pages.postValue(throwAbleToResource(err))
                    return@withLock
                }
                val library = libraryResource.getOrNull()
                if (library == null) {
                    _pages.postValue(Resource.Failure(false, "Unable to fetch library"))
                    return@withLock
                }

                sortingMethods = library.supportedListSorting.toList()
                repo.requireLibraryRefresh = false

                val pages = library.allLibraryLists.map {
                    SyncAPI.Page(
                        it.name,
                        it.items
                    )
                }

                val pending = pendingSort
                val decision = LibrarySortPolicy.onReload(
                    persistedMode = DataStoreHelper.librarySortingMode,
                    supported = sortingMethods,
                    pending = pending,
                )
                if (pending != null) {
                    pending.persistMode?.let { DataStoreHelper.librarySortingMode = it }
                    pendingSort = null
                }
                sort(decision, pages)
            }
        }
    }

    init {
        MainActivity.reloadLibraryEvent += ::reloadPages
    }

    override fun onCleared() {
        reloadJob?.cancel()
        reloadJob = null
        sortJob?.cancel()
        sortJob = null
        MainActivity.reloadLibraryEvent -= ::reloadPages
    }
}
