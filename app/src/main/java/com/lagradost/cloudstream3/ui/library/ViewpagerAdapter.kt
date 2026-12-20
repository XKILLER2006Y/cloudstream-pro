package com.lagradost.cloudstream3.ui.library

import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.LibraryViewpagerPageBinding
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.home.getSafeParcelable
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount

class ViewpagerAdapterViewHolderState(val binding: LibraryViewpagerPageBinding) :
    ViewHolderState<Bundle>(binding) {
    var pendingItems: List<SyncAPI.LibraryItem>? = null
    var attachListener: View.OnAttachStateChangeListener? = null
    var scrollListener: RecyclerView.OnScrollListener? = null
    var cachedRootView: View? = null
    var cachedSearchBar: AppBarLayout? = null
    var isTvLayout: Boolean = false

    fun resolveSearchBar(): AppBarLayout? {
        val root = binding.root.rootView
        if (cachedRootView !== root || cachedSearchBar == null) {
            cachedRootView = root
            cachedSearchBar = root.findViewById(R.id.search_bar)
        }
        return cachedSearchBar
    }

    override fun save(): Bundle =
        Bundle().apply {
            putParcelable(
                "pageRecyclerview",
                binding.pageRecyclerview.layoutManager?.onSaveInstanceState()
            )
        }

    override fun restore(state: Bundle) {
        state.getSafeParcelable<Parcelable>("pageRecyclerview")?.let { recycle ->
            binding.pageRecyclerview.layoutManager?.onRestoreInstanceState(recycle)
        }
    }
}

class ViewpagerAdapter(
    val scrollCallback: (isScrollingDown: Boolean) -> Unit,
    val clickCallback: (SearchClickCallback) -> Unit
) : BaseAdapter<SyncAPI.Page, Bundle>(
    id = "ViewpagerAdapter".hashCode(),
    diffCallback = BaseDiffCallback(
        itemSame = { a, b ->
            a.title == b.title
        },
        contentSame = { a, b ->
            a.items == b.items && a.title == b.title
        }
    )) {

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Bundle> {
        val binding = LibraryViewpagerPageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        val stateHolder = ViewpagerAdapterViewHolderState(binding)
        stateHolder.isTvLayout = isLayout(TV or EMULATOR)
        val listener = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (stateHolder.isTvLayout) {
                    stateHolder.resolveSearchBar()?.apply {
                        if (dy <= 0)
                            setExpanded(true)
                        else
                            setExpanded(false)
                    }
                }
                if (dy != 0) {
                    scrollCallback.invoke(dy > 0)
                }
            }
        }
        stateHolder.scrollListener = listener
        binding.pageRecyclerview.addOnScrollListener(listener)
        return stateHolder
    }

    override fun onUpdateContent(
        holder: ViewHolderState<Bundle>,
        item: SyncAPI.Page,
        position: Int
    ) {
        val binding = holder.view
        if (binding !is LibraryViewpagerPageBinding) return
        val stateHolder = holder as? ViewpagerAdapterViewHolderState
        stateHolder?.pendingItems = item.items
        (binding.pageRecyclerview.adapter as? PageAdapter)?.submitListIfUnchanged(item.items)
        binding.pageRecyclerview.scrollToPosition(0)
    }

    override fun onBindContent(holder: ViewHolderState<Bundle>, item: SyncAPI.Page, position: Int) {
        val binding = holder.view
        if (binding !is LibraryViewpagerPageBinding) return
        val stateHolder = holder as? ViewpagerAdapterViewHolderState
        stateHolder?.pendingItems = item.items

        binding.pageRecyclerview.tag = position
        binding.pageRecyclerview.apply {
            spanCount = binding.root.context.getSpanCount()
            val existingAdapter = adapter as? PageAdapter
            if (existingAdapter == null) {
                val createdAdapter = PageAdapter(
                    this,
                    clickCallback
                ).apply {
                    submitList(stateHolder?.pendingItems ?: item.items)
                }
                if (isAttachedToWindow) {
                    adapter = createdAdapter
                } else {
                    stateHolder?.attachListener?.let { removeOnAttachStateChangeListener(it) }
                    val listener = object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            removeOnAttachStateChangeListener(this)
                            if (stateHolder?.attachListener === this) {
                                stateHolder.attachListener = null
                            }
                            val latestItems = stateHolder?.pendingItems ?: item.items
                            if (adapter == null) {
                                adapter = PageAdapter(
                                    this@apply,
                                    clickCallback
                                ).apply {
                                    submitList(latestItems)
                                }
                            } else {
                                (adapter as? PageAdapter)?.submitList(latestItems)
                            }
                        }

                        override fun onViewDetachedFromWindow(v: View) = Unit
                    }
                    stateHolder?.attachListener = listener
                    addOnAttachStateChangeListener(listener)
                }
            } else {
                existingAdapter.submitListIfUnchanged(stateHolder?.pendingItems ?: item.items)
            }
        }
    }
}