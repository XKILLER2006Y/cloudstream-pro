package com.lagradost.cloudstream3.ui.home

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import android.graphics.Color
import android.content.res.ColorStateList
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.utils.GlassHelper
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnLayout
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.lagradost.api.Log
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentHomeBinding
import com.lagradost.cloudstream3.databinding.HomeEpisodesExpandedBinding
import com.lagradost.cloudstream3.databinding.HomeSelectMainpageBinding
import com.lagradost.cloudstream3.databinding.TvtypesChipsBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.APIRepository.Companion.randomApi
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.account.AccountHelper.showAccountSelectLinear
import com.lagradost.cloudstream3.ui.account.AccountViewModel
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_LOAD
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_PLAY_FILE
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.search.SearchHelper.handleSearchClickCallback
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiProviderLangSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.isNetworkAvailable
import com.lagradost.cloudstream3.utils.AppContextUtils.isRecyclerScrollable
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.AppContextUtils.openBrowser
import com.lagradost.cloudstream3.utils.AppContextUtils.ownHide
import com.lagradost.cloudstream3.utils.AppContextUtils.ownShow
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.EmptyEvent
import com.lagradost.cloudstream3.utils.SubtitleHelper.getFlagFromIso
import com.lagradost.cloudstream3.utils.TvChannelUtils
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.core.graphics.toColorInt

private const val TAG = "HomeFragment"

class HomeFragment : BaseFragment<FragmentHomeBinding>(
    BindingCreator.Bind(FragmentHomeBinding::bind)
) {
    companion object {
        // Used for configuration changed events to fix any popups that are not attached to a fragment
        val configEvent = EmptyEvent()
        var currentSpan = 1

        private val errorProfilePics = listOf(
            R.drawable.monke_benene,
            R.drawable.monke_burrito,
            R.drawable.monke_coco,
            R.drawable.monke_cookie,
            R.drawable.monke_flusdered,
            R.drawable.monke_funny,
            R.drawable.monke_like,
            R.drawable.monke_party,
            R.drawable.monke_sob,
            R.drawable.monke_drink,
        )

        val errorProfilePic = errorProfilePics.random()

        fun Context.getDisplayName(apiName: String?): String? {
            return when (apiName) {
                noneApi.name -> getString(R.string.none)
                randomApi.name -> getString(R.string.home_random)
                else -> apiName
            }
        }

        //fun Activity.loadHomepageList(
        //    item: HomePageList,
        //    deleteCallback: (() -> Unit)? = null,
        //) {
        //    loadHomepageList(
        //        expand = HomeViewModel.ExpandableHomepageList(item, 1, false),
        //        deleteCallback = deleteCallback,
        //        expandCallback = null
        //    )
        //}

        // returns a BottomSheetDialog that will be hidden with OwnHidden upon hide, and must be saved to be able call ownShow in onCreateView

        fun Activity.loadHomepageList(
            expand: HomeViewModel.ExpandableHomepageList,
            deleteCallback: (() -> Unit)? = null,
            expandCallback: (suspend (String) -> HomeViewModel.ExpandableHomepageList?)? = null,
            dismissCallback: (() -> Unit),
        ): BottomSheetDialog {
            val context = this
            val bottomSheetDialogBuilder = BottomSheetDialog(context)
            val binding: HomeEpisodesExpandedBinding = HomeEpisodesExpandedBinding.inflate(
                bottomSheetDialogBuilder.layoutInflater,
                null,
                false
            )
            bottomSheetDialogBuilder.setContentView(binding.root)
            GlassHelper.applyDialogSurface(bottomSheetDialogBuilder, binding.root, 28)
            //val title = bottomSheetDialogBuilder.findViewById<TextView>(R.id.home_expanded_text)!!

            //title.findViewTreeLifecycleOwner().lifecycle.addObserver()

            val item = expand.list
            binding.homeExpandedText.text = item.name
            // val recycle =
            //    bottomSheetDialogBuilder.findViewById<AutofitRecyclerView>(R.id.home_expanded_recycler)!!
            //val titleHolder =
            //    bottomSheetDialogBuilder.findViewById<FrameLayout>(R.id.home_expanded_drag_down)!!

            // main {
            //(bottomSheetDialogBuilder.ownerActivity as androidx.fragment.app.FragmentActivity?)?.supportFragmentManager?.fragments?.lastOrNull()?.viewLifecycleOwner?.apply {
            //    println("GOT LIFE: lifecycle $this")
            //    this.lifecycle.addObserver(object : DefaultLifecycleObserver {
            //        override fun onResume(owner: LifecycleOwner) {
            //            super.onResume(owner)
            //            println("onResume!!!!")
            //            bottomSheetDialogBuilder?.ownShow()
            //        }

            //        override fun onStop(owner: LifecycleOwner) {
            //            super.onStop(owner)
            //            bottomSheetDialogBuilder?.ownHide()
            //        }
            //    })
            //}
            // }
            //val delete = bottomSheetDialogBuilder.home_expanded_delete
            binding.homeExpandedDelete.isGone = deleteCallback == null
            if (deleteCallback != null) {
                binding.homeExpandedDelete.setOnClickListener {
                    try {
                        val builder: AlertDialog.Builder = AlertDialog.Builder(context)
                        val dialogClickListener =
                            DialogInterface.OnClickListener { _, which ->
                                when (which) {
                                    DialogInterface.BUTTON_POSITIVE -> {
                                        deleteCallback.invoke()
                                        bottomSheetDialogBuilder.dismissSafe(this)
                                    }

                                    DialogInterface.BUTTON_NEGATIVE -> {}
                                }
                            }

                        builder.setTitle(R.string.clear_history)
                            .setMessage(
                                context.getString(R.string.delete_message).format(
                                    item.name
                                )
                            )
                            .setPositiveButton(R.string.delete, dialogClickListener)
                            .setNegativeButton(R.string.cancel, dialogClickListener)
                            .show().setDefaultFocus()
                    } catch (e: Exception) {
                        logError(e)
                        // ye you somehow fucked up formatting did you?
                    }
                }
            }
            binding.homeExpandedDragDown.setOnClickListener {
                bottomSheetDialogBuilder.dismissSafe(this)
            }

            // Span settings
            binding.homeExpandedRecycler.spanCount = context.getSpanCount(item.isHorizontalImages)
            binding.homeExpandedRecycler.setRecycledViewPool(SearchAdapter.sharedPool)
            binding.homeExpandedRecycler.adapter =
                SearchAdapter(binding.homeExpandedRecycler,item.isHorizontalImages) { callback ->
                    handleSearchClickCallback(callback)
                    if (callback.action == SEARCH_ACTION_LOAD || callback.action == SEARCH_ACTION_PLAY_FILE) {
                        bottomSheetDialogBuilder.ownHide() // we hide here because we want to resume it later
                        //bottomSheetDialogBuilder.dismissSafe(this)
                    }
                }.apply {
                    submitList(item.list)
                    hasNext = expand.hasNext
                }

            binding.homeExpandedRecycler.addOnScrollListener(object :
                RecyclerView.OnScrollListener() {
                var expandCount = 0
                val name = expand.list.name

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    super.onScrollStateChanged(recyclerView, newState)

                    val adapter = recyclerView.adapter
                    if (adapter !is SearchAdapter) return

                    val count = adapter.itemCount
                    val currentHasNext = adapter.hasNext
                    //!recyclerView.canScrollVertically(1)
                    if (!recyclerView.isRecyclerScrollable() && currentHasNext && expandCount != count) {
                        expandCount = count
                        main {
                            val newExpand = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                expandCallback?.invoke(name)
                            }
                            newExpand?.let {
                                (recyclerView.adapter as? SearchAdapter?)?.apply {
                                    hasNext = it.hasNext
                                    submitList(it.list.list)
                                }
                            }
                        }
                    }
                }
            })

            val spanListener = Runnable {
                binding.homeExpandedRecycler.spanCount = context.getSpanCount(item.isHorizontalImages)
                // We want to rebind everything to update the UI, however we also want to avoid
                // any animations ect, this is the easiest way to do this, and the most correct
                @SuppressLint("NotifyDataSetChanged")
                binding.homeExpandedRecycler.adapter?.notifyDataSetChanged()
            }

            configEvent += spanListener

            bottomSheetDialogBuilder.setOnDismissListener {
                dismissCallback.invoke()
                configEvent -= spanListener
            }

            //(recycle.adapter as SearchAdapter).notifyDataSetChanged()

            bottomSheetDialogBuilder.show()
            return bottomSheetDialogBuilder
        }

        private fun getPairList(
            anime: Chip?,
            cartoons: Chip?,
            tvs: Chip?,
            docs: Chip?,
            movies: Chip?,
            asian: Chip?,
            livestream: Chip?,
            torrent: Chip?,
            nsfw: Chip?,
            others: Chip?,
        ): List<Pair<Chip?, List<TvType>>> {
            // This list should be same order as home screen to aid navigation
            return listOf(
                Pair(movies, listOf(TvType.Movie)),
                Pair(tvs, listOf(TvType.TvSeries)),
                Pair(anime, listOf(TvType.Anime, TvType.OVA, TvType.AnimeMovie)),
                Pair(asian, listOf(TvType.AsianDrama)),
                Pair(cartoons, listOf(TvType.Cartoon)),
                Pair(docs, listOf(TvType.Documentary)),
                Pair(livestream, listOf(TvType.Live)),
                Pair(torrent, listOf(TvType.Torrent)),
                Pair(nsfw, listOf(TvType.NSFW)),
                Pair(others, listOf(TvType.Others)),
            )
        }

        fun getPairList(header: TvtypesChipsBinding) = getPairList(
            header.homeSelectAnime,
            header.homeSelectCartoons,
            header.homeSelectTvSeries,
            header.homeSelectDocumentaries,
            header.homeSelectMovies,
            header.homeSelectAsian,
            header.homeSelectLivestreams,
            header.homeSelectTorrents,
            header.homeSelectNsfw,
            header.homeSelectOthers
        )

        fun validateChips(header: TvtypesChipsBinding?, validTypes: List<TvType>) {
            if (header == null) return
            val pairList = getPairList(header)
            for ((button, types) in pairList) {
                val isValid = validTypes.any { types.contains(it) }
                button?.isVisible = isValid
            }
        }

        fun updateChips(header: TvtypesChipsBinding?, selectedTypes: List<TvType>) {
            if (header == null) return
            val pairList = getPairList(header)
            for ((button, types) in pairList) {
                button?.isChecked =
                    button.isVisible && selectedTypes.any { types.contains(it) }
            }
        }

        fun bindChips(
            header: TvtypesChipsBinding?,
            selectedTypes: List<TvType>,
            validTypes: List<TvType>,
            callback: (List<TvType>) -> Unit
        ) {
            bindChips(header, selectedTypes, validTypes, callback, null, null)
        }

        fun bindChips(
            header: TvtypesChipsBinding?,
            selectedTypes: List<TvType>,
            validTypes: List<TvType>,
            callback: (List<TvType>) -> Unit,
            nextFocusDown: Int?,
            nextFocusUp: Int?
        ) {
            if (header == null) return
            val pairList = getPairList(header)
            for ((button, types) in pairList) {
                val isValid = validTypes.any { types.contains(it) }
                button?.isVisible = isValid
                button?.isChecked = isValid && selectedTypes.any { types.contains(it) }
                button?.isFocusable = true
                if (isLayout(TV)) {
                    button?.isFocusableInTouchMode = true
                    button?.setOnFocusChangeListener { v, hasFocus ->
                        if (hasFocus) {
                            v.animate().scaleX(1.08f).scaleY(1.08f).translationZ(6f).setDuration(120).start()
                        } else {
                            v.animate().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
                        }
                    }
                }

                if (nextFocusDown != null)
                    button?.nextFocusDownId = nextFocusDown

                if (nextFocusUp != null)
                    button?.nextFocusUpId = nextFocusUp

                button?.setOnCheckedChangeListener { _, _ ->
                    val list = ArrayList<TvType>()
                    for ((sbutton, vvalidTypes) in pairList) {
                        if (sbutton?.isChecked == true)
                            list.addAll(vvalidTypes)
                    }
                    callback(list)
                }
            }
        }

        fun Context.selectHomepage(selectedApiName: String?, callback: (String) -> Unit) {
            val validAPIs = filterProviderByPreferredMedia().toMutableList()

            validAPIs.add(0, randomApi)
            validAPIs.add(0, noneApi)

            val binding: HomeSelectMainpageBinding = HomeSelectMainpageBinding.inflate(
                LayoutInflater.from(this),
                null,
                false
            )

            val dialog: Dialog = if (isLayout(TV)) {
                Dialog(this, R.style.DialogTvLeftDrawer).apply {
                    setContentView(binding.root)
                    window?.setGravity(Gravity.START or Gravity.TOP)
                    val width = (resources.displayMetrics.widthPixels * 0.42).toInt().coerceIn(460.toPx, 580.toPx)
                    window?.setLayout(width, ViewGroup.LayoutParams.MATCH_PARENT)
                    window?.setBackgroundDrawableResource(R.color.primaryBlackBackground)
                }
            } else {
                BottomSheetDialog(this).apply {
                    behavior.state = BottomSheetBehavior.STATE_EXPANDED
                    setOnShowListener {
                        findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                            if (GlassHelper.isLiquidGlassEnabled(this@apply.context)) {
                                sheet.setBackgroundColor(Color.TRANSPARENT)
                            } else {
                                sheet.setBackgroundResource(R.color.primaryBlackBackground)
                            }
                        }
                    }
                    setContentView(binding.root)
                    GlassHelper.applyDialogSurface(this, binding.root, 28)
                }
            }

            dialog.show()
            dialog.let {
                val isMultiLang = getApiProviderLangSettings().let { set ->
                    set.size > 1 || set.contains(AllLanguagesName)
                }
                //dialog.window?.setGravity(Gravity.BOTTOM)

                var currentApiName = selectedApiName

                var currentValidApis: MutableList<MainAPI> = mutableListOf()
                val preSelectedTypes = DataStoreHelper.homePreference.toMutableList()

                binding.cancelBtt.setOnClickListener {
                    dialog.dismissSafe()
                }

                binding.applyBtt.setOnClickListener {
                    if (currentApiName != selectedApiName) {
                        currentApiName?.let(callback)
                    }
                    dialog.dismissSafe()
                }

                var pinnedphashset = DataStoreHelper.pinnedProviders.toHashSet()

                val listView = dialog.findViewById<ListView>(R.id.listview1)

                val arrayAdapter = object : ArrayAdapter<CharSequence>(
                    this, R.layout.sort_bottom_single_provider_choice,
                    mutableListOf()
                ) {
                    override fun getView(
                        position: Int,
                        convertView: View?,
                        parent: ViewGroup
                    ): View {
                        val view = convertView ?: LayoutInflater.from(context)
                            .inflate(R.layout.sort_bottom_single_provider_choice, parent, false)
                        val titleText = view.findViewById<TextView>(R.id.text1)
                        val pinIcon = view.findViewById<ImageView>(R.id.pinicon)
                        val settingsIcon = view.findViewById<ImageView>(R.id.action_settings)

                        val name = getItem(position)
                        titleText?.text = name
                        val providerApi = currentValidApis[position]
                        val isPinned =
                            pinnedphashset.contains(providerApi.name)
                        pinIcon.visibility = if (isPinned) View.VISIBLE else View.GONE

                        val pluginInstance = providerApi.sourcePlugin?.let { PluginManager.plugins[it] } as? Plugin
                        val isDownloadedPluginWithSettings = pluginInstance?.openSettings != null && !isLayout(TV)

                        settingsIcon.visibility = if (isDownloadedPluginWithSettings) View.VISIBLE else View.GONE
                        if (isDownloadedPluginWithSettings) {
                            settingsIcon.setOnClickListener {
                                try {
                                    val activityContext = it.context.getActivity() ?: it.context
                                    pluginInstance.openSettings?.invoke(activityContext)
                                } catch (e: Throwable) {
                                    logError(e)
                                }
                            }
                        }

                        val isCurrentSelected = position == listView?.selectedItemPosition
                        val isCurrentChecked = listView?.isItemChecked(position) == true
                        view.isSelected = isCurrentSelected
                        view.isActivated = isCurrentChecked

                        view.isFocusable = false
                        view.isFocusableInTouchMode = false

                        val targetScale = if (isCurrentSelected && isLayout(TV)) 1.02f else 1.0f
                        view.scaleX = targetScale
                        view.scaleY = targetScale

                        return view
                    }
                }
                listView?.itemsCanFocus = false
                listView?.adapter = arrayAdapter
                listView?.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                listView?.setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        for (idx in 0 until listView.childCount) {
                            val child = listView.getChildAt(idx)
                            val childPos = listView.firstVisiblePosition + idx
                            val isSel = (childPos == position)
                            child?.isSelected = isSel
                            if (isLayout(TV)) {
                                if (isSel) {
                                    child?.animate()?.scaleX(1.02f)?.scaleY(1.02f)?.setDuration(100)?.start()
                                } else {
                                    child?.animate()?.scaleX(1.0f)?.scaleY(1.0f)?.setDuration(100)?.start()
                                }
                            }
                        }
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                })

                listView?.setOnItemClickListener { _, _, i, _ ->
                    if (currentValidApis.isNotEmpty()) {
                        currentApiName = currentValidApis[i].name
                        //to switch to apply simply remove this
                        currentApiName.let(callback)
                        dialog.dismissSafe()
                    }
                }

                var searchQuery = ""
                var hasInitializedFocus = false
                binding.providerTvPinHint.isVisible = isLayout(TV)

                fun formatProviderLabel(api: MainAPI): CharSequence {
                    val displayName = getDisplayName(api.name)
                    val prefix = if (isMultiLang) getFlagFromIso(api.lang)?.plus(" ") ?: "" else ""
                    return com.lagradost.cloudstream3.utils.ProviderHealthHelper.formatProviderLabel(
                        apiName = api.name,
                        displayName = displayName,
                        detailed = true,
                        prefix = prefix,
                    )
                }

                fun updateList(preserveSelection: Boolean = false) {
                    val prevSelectedPos = if (preserveSelection) listView?.selectedItemPosition ?: AdapterView.INVALID_POSITION else AdapterView.INVALID_POSITION
                    val prevFirstVisible = if (preserveSelection) listView?.firstVisiblePosition ?: 0 else 0
                    val prevTopOffset = if (preserveSelection) listView?.getChildAt(0)?.top ?: 0 else 0

                    DataStoreHelper.homePreference = preSelectedTypes
                    val pinnedp = DataStoreHelper.pinnedProviders.toList()
                    pinnedphashset = pinnedp.toHashSet()
                    arrayAdapter.clear()
                    val sortedApis = com.lagradost.cloudstream3.network.GhostScanner.sortApis(
                        validAPIs.filter {
                            val isPinned = pinnedphashset.contains(it.name)

                            // Hide pinned NSFW when NSFW not selected. NSFW is distracting when not chosen.
                            if (isPinned && !preSelectedTypes.contains(TvType.NSFW)) {
                                if (it.supportedTypes.all { type -> type == TvType.NSFW }) return@filter false
                            }

                            it.hasMainPage && (isPinned || it.supportedTypes.any(
                                preSelectedTypes::contains
                            ))
                        }
                    )

                    val sortedApiMap = LinkedHashMap<String, MainAPI>().apply {
                        sortedApis.forEach { put(it.name, it) }
                    }

                    val pinnedApis = pinnedp.asReversed().mapNotNull { name ->
                        sortedApiMap[name]
                    }

                    val remainingApis = sortedApis.filterNot { pinnedphashset.contains(it.name) }

                    val combinedApis = mutableListOf<MainAPI>().apply {
                        addAll(validAPIs.take(2))
                        addAll(pinnedApis)
                        addAll(remainingApis)
                    }

                    currentValidApis = if (searchQuery.isNotBlank()) {
                        combinedApis.filter {
                            it.name.contains(searchQuery, ignoreCase = true) ||
                                getDisplayName(it.name)?.contains(searchQuery, ignoreCase = true) == true
                        }.toMutableList()
                    } else {
                        combinedApis
                    }

                    val names = currentValidApis.map(::formatProviderLabel)
                    val checkedIndex = currentValidApis.map { it.name }.indexOf(currentApiName)
                    arrayAdapter.addAll(names)
                    arrayAdapter.notifyDataSetChanged()
                    if (checkedIndex >= 0) {
                        listView?.setItemChecked(checkedIndex, true)
                    }
                    if (preserveSelection && prevSelectedPos in currentValidApis.indices) {
                        listView?.setSelectionFromTop(prevSelectedPos, prevTopOffset)
                    } else if (!preserveSelection && checkedIndex >= 0 && searchQuery.isBlank()) {
                        listView?.setSelection(checkedIndex)
                    } else if (preserveSelection && prevFirstVisible in currentValidApis.indices) {
                        listView?.setSelectionFromTop(prevFirstVisible, prevTopOffset)
                    }
                    if (isLayout(TV) && !hasInitializedFocus) {
                        hasInitializedFocus = true
                        listView?.post {
                            listView.requestFocus()
                        }
                    }
                }

                var badgeRefreshPending = false
                var lastBadgeRefreshMs = 0L
                fun refreshBadgesInPlace() {
                    val lv = listView ?: return
                    if (badgeRefreshPending) return
                    val now = android.os.SystemClock.uptimeMillis()
                    val delayMs = (350L - (now - lastBadgeRefreshMs)).coerceAtLeast(0L)
                    badgeRefreshPending = true
                    lv.postDelayed({
                        badgeRefreshPending = false
                        lastBadgeRefreshMs = android.os.SystemClock.uptimeMillis()
                        if (!dialog.isShowing) return@postDelayed
                        val count = currentValidApis.size
                        for (pos in 0 until count) {
                            val label = formatProviderLabel(currentValidApis[pos])
                            val visibleIdx = pos - lv.firstVisiblePosition
                            if (visibleIdx in 0 until lv.childCount) {
                                lv.getChildAt(visibleIdx)?.findViewById<TextView>(R.id.text1)?.text = label
                            }
                        }
                    }, delayMs)
                }

                binding.providerSearchInput.doOnTextChanged { text, _, _, _ ->
                    searchQuery = text?.toString()?.trim().orEmpty()
                    updateList(preserveSelection = true)
                }
                // pin provider on hold
                listView?.setOnItemLongClickListener { _, _, i, _ ->
                    if (currentValidApis.isNotEmpty()) {
                        val thisapi = currentValidApis[i].name
                        if (thisapi != noneApi.name && thisapi != randomApi.name) {
                            val pinnedp = DataStoreHelper.pinnedProviders.toMutableList()
                            if (pinnedp.contains(thisapi)) {
                                pinnedp.remove(thisapi)
                            } else {
                                pinnedp.add(thisapi)
                            }
                            DataStoreHelper.pinnedProviders = pinnedp.toTypedArray()
                            updateList(preserveSelection = true)
                        }
                    }
                    true
                }

                bindChips(
                    binding.tvtypesChipsScroll.tvtypesChips,
                    preSelectedTypes,
                    validAPIs.flatMap { it.supportedTypes }.distinct()
                ) { list ->
                    preSelectedTypes.clear()
                    preSelectedTypes.addAll(list)
                    updateList(preserveSelection = true)
                }
                updateList(preserveSelection = false)

                binding.providerPingRefreshBtt.setOnClickListener {
                    val targets = currentValidApis.filter {
                        com.lagradost.cloudstream3.network.GhostScanner.isPingableProviderUrl(it.mainUrl)
                    }
                    binding.providerPingRefreshBtt.visibility = View.GONE
                    binding.providerPingProgress.visibility = View.VISIBLE
                    com.lagradost.cloudstream3.utils.ProviderHealthHelper.probeViewportProviders(
                        apis = targets,
                        limit = targets.size.coerceAtLeast(1),
                        forceRefresh = true,
                        onUpdate = { refreshBadgesInPlace() },
                        onComplete = {
                            if (dialog.isShowing) {
                                binding.providerPingProgress.visibility = View.GONE
                                binding.providerPingRefreshBtt.visibility = View.VISIBLE
                                updateList(preserveSelection = true)
                            }
                        }
                    )
                }

                com.lagradost.cloudstream3.utils.ProviderHealthHelper.probeViewportProviders(
                    currentValidApis.filter {
                        com.lagradost.cloudstream3.network.GhostScanner.isPingableProviderUrl(it.mainUrl)
                    },
                    limit = 20,
                    onUpdate = { refreshBadgesInPlace() }
                )
            }
        }
    }

    private val homeViewModel: HomeViewModel by activityViewModels()
    private val accountViewModel: AccountViewModel by activityViewModels()

    fun addMovies(cards: List<SearchResponse>) {
        val ctx = context ?: run {
            Log.e(TAG, "Context is null, aborting addMovies")
            return
        }

        try {
            val existingId = TvChannelUtils.getChannelId(ctx, getString(R.string.app_name))
            if (existingId != null) {
                Log.d(TAG, "Channel ID: $existingId")

                val programCards = cards

                TvChannelUtils.addPrograms(
                    context = ctx,
                    channelId = existingId,
                    items = programCards
                )
            } else {
                Log.d(TAG, "Channel does not exist")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error adding movies: $e")
        }
    }

    private fun deleteAll() {
        val ctx = context ?: run {
            Log.e(TAG, "Context is null, aborting deleteAll")
            return
        }

        try {
            val existingId = TvChannelUtils.getChannelId(ctx, getString(R.string.app_name))
            if (existingId != null) {
                Log.d(TAG, "Channel ID: $existingId")
                TvChannelUtils.deleteStoredPrograms(ctx)
            } else {
                Log.d(TAG, "Channel does not exist")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting programs: ${e.message}")
        }
    }

    override fun pickLayout(): Int? =
        if (isLayout(PHONE)) R.layout.fragment_home else R.layout.fragment_home_tv

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        bottomSheetDialog?.ownShow()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override fun onDestroyView() {
        (activity as? ComponentActivity)?.detachBackPressedCallback("HomeFragment_BackPress")
        bottomSheetDialog?.ownHide()
        super.onDestroyView()
    }

    override fun onDestroy() {
        bottomSheetDialog?.dismissSafe(activity)
        bottomSheetDialog = null
        super.onDestroy()
    }

    private val apiChangeClickListener = View.OnClickListener { view ->
        view.context.selectHomepage(currentApiName) { api ->
            homeViewModel.loadAndCancel(api, forceReload = false, fromUI = true)
        }
    }

    private var currentApiName: String? = null
    private var toggleRandomButton = false
    private var randomCandidatesSource: Map<String, HomeViewModel.ExpandableHomepageList>? = null
    private var randomCandidates: List<SearchResponse> = emptyList()
    private val randomHomeClickListener = View.OnClickListener {
        randomCandidates.randomOrNull()?.let { card ->
            activity?.loadSearchResult(card)
        }
    }
    private var isFabHidden = false

    private var bottomSheetDialog: BottomSheetDialog? = null

    var lastSavedHomepage: String? = null
    private var lastSavedHomepageContent: List<SearchResponse>? = null
    private val tvChannelMutex = Mutex()

    fun saveHomepageToTV(page: Collection<HomeViewModel.ExpandableHomepageList>) {
        // No need to update for phone
        if (isLayout(PHONE)) {
            return
        }
        val rows = TvHomeChannelPolicy.orderedRows(page)
        val data = TvHomeChannelPolicy.firstNonEmpty(rows) ?: return
        val name = data.list.name
        // Modifying homepage is an expensive operation, and therefore we avoid it at all cost.
        // Compare the list identity too: an expanded/reloaded row keeps the same name but has
        // new content that must reach the TV channel.
        if (!TvHomeChannelPolicy.shouldPersist(
                lastSavedHomepage,
                lastSavedHomepageContent,
                name,
                data.list.list,
            )
        ) {
            return
        }
        Log.i(TAG, "Adding programs $name to TV")
        lastSavedHomepage = name
        lastSavedHomepageContent = data.list.list
        ioSafe {
            tvChannelMutex.withLock {
                // empty the channel
                deleteAll()
                // insert the program from first non-empty array
                addMovies(data.list.list)
            }
        }
    }

    private fun updateFabBottomMargins(ctx: Context) {
        val fabBottomMargin = if (!isLandscape() && GlassHelper.isLiquidGlassEnabled(ctx)) {
            96.toPx
        } else {
            16.toPx
        }
        listOfNotNull(binding?.homeApiFab, binding?.homeRandom).forEach { fab ->
            val lp = fab.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
            if (lp.bottomMargin != fabBottomMargin) {
                lp.bottomMargin = fabBottomMargin
                fab.layoutParams = lp
            }
        }
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padTop = false,
            padBottom = true,
            padLeft = isLayout(TV or EMULATOR)
        )
        updateFabBottomMargins(view.context)

        // Fix grid
        configEvent.invoke()
    }

    @SuppressLint("SetTextI18n")
    override fun onBindingCreated(binding: FragmentHomeBinding) {
        isFabHidden = false
        context?.let { HomeChildItemAdapter.updatePosterSize(it) }
        (activity as? ComponentActivity)?.attachBackPressedCallback("HomeFragment_BackPress") {
            handleTvBackPress(this)
        }
        binding.apply {
            //homeChangeApiLoading.setOnClickListener(apiChangeClickListener)
            //homeChangeApiLoading.setOnClickListener(apiChangeClickListener)
            homeApiFab.setOnClickListener(apiChangeClickListener)
            homeApiFab.setOnLongClickListener {
                if (currentApiName == noneApi.name) return@setOnLongClickListener false
                homeViewModel.loadAndCancel(currentApiName, forceReload = true, fromUI = true)
                showToast(R.string.action_reload, Toast.LENGTH_SHORT)
                true
            }
            homeChangeApi.setOnClickListener(apiChangeClickListener)
            homeSwitchAccount.setOnClickListener {
                activity?.showAccountSelectLinear()
            }
            homeRandom.setOnClickListener(randomHomeClickListener)
            homeRandomButtonTv.setOnClickListener(randomHomeClickListener)

            val homeMasterAdapter = HomeParentItemAdapterPreview(
                homeViewModel, accountViewModel
            )
            homeMasterRecycler.setRecycledViewPool(ParentItemAdapter.sharedPool)
            homeMasterRecycler.setHasFixedSize(true)
            homeMasterRecycler.setItemViewCacheSize(6)
            homeMasterRecycler.adapter = homeMasterAdapter

            homeApiFab.isVisible = isLayout(PHONE)
            val isLiquidGlass = GlassHelper.isLiquidGlassEnabled(requireContext())
            val isLight = GlassHelper.isLightTheme(requireContext())
            if (isLiquidGlass) {
                try {
                    val fabBgRes = GlassHelper.resolveFabDrawableRes(enabled = true, isLightTheme = isLight)
                    if (fabBgRes != 0) {
                        homeApiFab.background = ContextCompat.getDrawable(requireContext(), fabBgRes)
                        homeRandom.background = ContextCompat.getDrawable(requireContext(), fabBgRes)
                    }
                    val fabTextColor = if (isLight) "#111318".toColorInt() else "#F5F6F8".toColorInt()
                    val fabAccent = ColorStateList.valueOf(fabTextColor)
                    homeApiFab.setTextColor(fabTextColor)
                    homeRandom.setTextColor(fabTextColor)
                    homeApiFab.iconTint = fabAccent
                    homeRandom.iconTint = fabAccent
                    if (isLight) {
                        homeAuroraLightField.setBackgroundResource(R.drawable.bg_ambient_aurora_mesh_light)
                    }
                } catch (_: Throwable) {}
            } else if (!isLayout(TV)) {
                homeAuroraLightField.visibility = View.GONE
            }
            updateFabBottomMargins(requireContext())

            homePreviewReloadProvider.setOnClickListener {
                homeViewModel.loadAndCancel(
                    homeViewModel.apiName.value ?: noneApi.name,
                    forceReload = true,
                    fromUI = true
                )
                showToast(R.string.action_reload, Toast.LENGTH_SHORT)
            }

            homePreviewSearchButton.setOnClickListener { _ ->
                // Open blank screen.
                homeViewModel.queryTextSubmit("")
            }

            homePreviewSettingsButton.setOnClickListener { view ->
                val apiName = homeViewModel.apiName.value
                val plugin = APIHolder.getApiFromNameNull(apiName)
                    ?.sourcePlugin?.let { PluginManager.plugins[it] } as? Plugin
                val openSettings = plugin?.openSettings
                if (openSettings != null) {
                    try {
                        val activityContext = view.context.getActivity() ?: view.context
                        openSettings.invoke(activityContext)
                    } catch (e: Throwable) {
                        logError(e)
                    }
                }
            }

            // Load value for toggling Tv layout real time clock. Hide by default at startup
            // set visibility first, to apply a scroll effect later
            context?.let {
                if (isLayout(TV)) {
                    val settingsManager = PreferenceManager.getDefaultSharedPreferences(it)
                    val toggleClock =
                        settingsManager.getBoolean(
                            getString(R.string.tv_layout_clock_key),
                            false
                        )
                    binding.homeClock.isVisible = toggleClock
                } else {
                    binding.homeClock.isVisible = false
                }
            }

            homeMasterRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                private val windowLocation = IntArray(2)

                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (isLayout(PHONE)) {
                        // Fab is only relevant to Phone: auto-hide on scroll down to keep movie browsing clean.
                        // Only start the animation when visibility state changes; starting a fresh
                        // 200ms animator on every scroll frame churns the animator/layout pipeline.
                        if (dy > 2 && !isFabHidden) {
                            isFabHidden = true
                            homeApiFab.animate().translationY(200.toPx.toFloat()).alpha(0f).setDuration(200).start()
                            homeRandom.animate().translationY(200.toPx.toFloat()).alpha(0f).setDuration(200).start()
                        } else if ((dy < -20 || !recyclerView.canScrollVertically(-1)) && isFabHidden) {
                            isFabHidden = false
                            homeApiFab.animate().translationY(0f).alpha(1f).setDuration(200).start()
                            homeRandom.animate().translationY(0f).alpha(1f).setDuration(200).start()
                        }
                    } else {
                        // Header scrolling is only relevant to TV/Emulator

                        val currentBinding = binding
                        val view = recyclerView.findViewHolderForAdapterPosition(0)?.itemView
                        val scrollParent = currentBinding.homeApiHolder

                        if (view == null) {
                            // The first view is not visible, so we can assume we have scrolled past it
                            scrollParent.isVisible = false
                        } else {
                            view.getLocationInWindow(windowLocation)
                            val targetY = windowLocation[1].toFloat() - 60.toPx
                            scrollParent.isVisible = true
                            scrollParent.translationY = targetY

                            // Move the TV layout real time clock out of the way too
                            // We check if we have the correct layout and if the clock is enabled
                            if (isLayout(TV) && currentBinding.homeClock.isVisible) {
                                val clockParent = currentBinding.homeClock
                                clockParent.isVisible = true
                                clockParent.translationY = targetY
                            }
                        }
                    }
                    super.onScrolled(recyclerView, dx, dy)
                }
            })

            homeMasterRecycler.doOnLayout { updateTvRailFocus() }

        }

        //Load value for toggling Random button. Hide at startup
        context?.let {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(it)
            toggleRandomButton =
                settingsManager.getBoolean(
                    getString(R.string.random_button_key),
                    false
                )
            binding.homeRandom.visibility = View.GONE
            binding.homeRandomButtonTv.visibility = View.GONE
        }

        observe(homeViewModel.apiName) { apiName ->
            currentApiName = apiName
            val displayApiName = context?.getDisplayName(apiName) ?: apiName
            val formattedDisplayName = com.lagradost.cloudstream3.utils.ProviderHealthHelper.formatProviderLabel(
                apiName = apiName,
                displayName = displayApiName,
                detailed = false,
            )
            binding.apply {
                homeApiFab.text = formattedDisplayName
                homeChangeApi.text = formattedDisplayName
                homePreviewReloadProvider.isGone = (apiName == noneApi.name)
                homePreviewSearchButton.isGone = (apiName == noneApi.name)
            }
            updateTvRailFocus()
        }

        observe(homeViewModel.page) { data ->
            binding.apply {
                if (isLayout(TV or EMULATOR)) {
                    val plugin = APIHolder.getApiFromNameNull(homeViewModel.apiName.value)
                        ?.sourcePlugin?.let { PluginManager.plugins[it] } as? Plugin
                    homePreviewSettingsButton.isGone = plugin?.openSettings == null
                }

                when (data) {
                    is Resource.Success -> {
                        // Keep map entry keys aligned with the displayed adapter order so the
                        // channel selection and adapter list cannot disagree.
                        val d = TvHomeChannelPolicy.orderedPage(data.value)
                        // HomeViewModel publishes copied entries with new list instances on
                        // expansion, so the adapter can diff them without deep-copying every
                        // row and poster list on the main thread for each page.
                        (homeMasterRecycler.adapter as? ParentItemAdapter)?.submitList(d.values)

                        saveHomepageToTV(d.values)

                        homeLoading.isVisible = false
                        homeLoadingError.isVisible = false
                        homeMasterRecycler.isVisible = true
                        homeLoadingShimmer.stopShimmer()

                        //home_loaded?.isVisible = true
                        if (toggleRandomButton) {
                            if (randomCandidatesSource !== d) {
                                randomCandidatesSource = d
                                randomCandidates = d.values
                                    .flatMap { it.list.list }
                                    .distinctBy { it.url }
                            }
                            val hasItems = randomCandidates.isNotEmpty()
                            val isPhone = isLayout(PHONE)

                            homeRandom.isVisible = isPhone && hasItems
                            homeRandomButtonTv.isVisible = !isPhone && hasItems
                        } else {
                            homeRandom.isGone = true
                            homeRandomButtonTv.isGone = true
                        }
                    }
                    //Open browser directly, without a menu.
                    is Resource.Failure -> {
                        homeLoadingShimmer.stopShimmer()
                        homeReloadConnectionerror.setOnClickListener(apiChangeClickListener)
                        homeReloadConnectionOpenInBrowser.setOnClickListener {
                            val currentApi = currentApiName?.let { getApiFromNameNull(it) }
                                ?: homeViewModel.apiName.value?.let { getApiFromNameNull(it) }
                            val mainUrl = currentApi?.mainUrl
                            if (!mainUrl.isNullOrBlank()) {
                                context?.openBrowser(mainUrl)
                            }
                        }

                        homeLoading.isVisible = false
                        homeLoadingError.isVisible = true
                        homeMasterRecycler.isInvisible = true

                        // Based on https://github.com/recloudstream/cloudstream/pull/1438
                        val hasNoNetworkConnection = context?.isNetworkAvailable() == false
                        val isNetworkError = data.isNetworkError

                        // Show the downloads button if we have any sort of network shenanigans
                        homeReloadConnectionGoToDownloads.isVisible =
                            hasNoNetworkConnection || isNetworkError

                        // Only hide the open in browser button if we know this is not network shenanigans related to cs3
                        homeReloadConnectionOpenInBrowser.isGone = hasNoNetworkConnection

                        resultErrorText.text = if (hasNoNetworkConnection) {
                            getString(R.string.no_internet_connection)
                        } else {
                            data.errorString
                        }

                        homeReloadConnectionGoToDownloads.setOnClickListener {
                            activity.navigate(R.id.navigation_downloads)
                        }

                        (homeMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                            submitList(null)
                            clearState()
                        }
                    }

                    is Resource.Loading -> {
                        homeLoadingShimmer.startShimmer()
                        homeLoading.isVisible = true
                        homeLoadingError.isVisible = false
                        homeMasterRecycler.isInvisible = true
                        (homeMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                            submitList(null)
                            clearState()
                        }
                        //home_loaded?.isVisible = false
                    }
                }
            }
        }

        observeNullable(homeViewModel.popup) { item ->
            if (item == null) {
                bottomSheetDialog?.dismissSafe()
                bottomSheetDialog = null
                return@observeNullable
            }

            // don't recreate
            if (bottomSheetDialog != null) {
                return@observeNullable
            }

            val (items, delete) = item

            bottomSheetDialog = activity?.loadHomepageList(items, expandCallback = {
                homeViewModel.expandAndReturn(it)
            }, dismissCallback = {
                homeViewModel.popup(null)
                bottomSheetDialog = null
            }, deleteCallback = delete)
        }

        homeViewModel.reloadStored()
        homeViewModel.loadAndCancel(DataStoreHelper.currentHomePage, false)
        //loadHomePage(false)

        if (getKey<Boolean>(com.lagradost.cloudstream3.ui.tutorial.AppTutorialDialogFragment.HAS_SEEN_APP_TUTORIAL_KEY, false) != true) {
            binding.root.post {
                if (isAdded && view != null && !parentFragmentManager.isStateSaved) {
                    com.lagradost.cloudstream3.ui.tutorial.AppTutorialDialogFragment.show(parentFragmentManager)
                }
            }
        }

        // nice profile pic on homepage
        //home_profile_picture_holder?.isVisible = false
        // just in case

        //TODO READD THIS
    }

    private fun updateTvRailFocus() {
        if (!isLayout(TV or EMULATOR)) return
        val rail = activity?.findViewById<View>(R.id.nav_rail_view) ?: return
        val isEmptyHomepage = currentApiName.isNullOrBlank() || currentApiName == noneApi.name
        // When homepage is empty (None), allow pressing RIGHT from Home rail item straight to the provider button.
        // Once a real provider is active, leave nextFocusRightId unset so RIGHT enters Hero/content directly.
        rail.nextFocusRightId = if (isEmptyHomepage) R.id.home_change_api else View.NO_ID
        for (focusView in arrayOf(
            R.id.navigation_downloads,
            R.id.navigation_home,
            R.id.navigation_search,
            R.id.navigation_library,
            R.id.navigation_settings,
        )) {
            rail.findViewById<View>(focusView)?.nextFocusRightId =
                if (isEmptyHomepage && focusView == R.id.navigation_home) R.id.home_change_api else View.NO_ID
        }
    }

    private fun handleTvBackPress(helper: BackPressedCallbackHelper.CallbackHelper) {
        // Only apply custom behavior on TV interface
        if (!isLayout(TV)) {
            helper.runDefault()
            return
        }
        val currentFocus = activity?.currentFocus ?: run {
            helper.runDefault()
            return
        }
        // isInsideRecycle is true when focus is inside home_master_recycler
        var parent = currentFocus.parent
        var isInsideRecycler = false
        while (parent != null) {
            if (parent is View && parent.id == R.id.home_master_recycler) {
                isInsideRecycler = true
                break
            }
            parent = parent.parent
        }
        when {
            // 1-press Back from content or header controls straight back to the TV nav rail
            isInsideRecycler ||
            currentFocus.id == R.id.home_change_api ||
            currentFocus.id == R.id.home_preview_reload_provider ||
            currentFocus.id == R.id.home_preview_settings_button ||
            currentFocus.id == R.id.home_random_button_tv ||
            currentFocus.id == R.id.home_switch_account ||
            currentFocus.id == R.id.home_preview_search_button -> {
                if (isInsideRecycler) {
                    binding?.homeMasterRecycler?.scrollToPosition(0)
                }
                val navTarget = activity?.findViewById<View>(R.id.navigation_home)
                if (navTarget != null) {
                    navTarget.requestFocus()
                } else {
                    helper.runDefault()
                }
            }
            // Already on nav rail or root -> default back / exit confirmation in 1 press
            else -> helper.runDefault()
        }
    }
}
