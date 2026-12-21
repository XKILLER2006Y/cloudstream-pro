package com.lagradost.cloudstream3.ui.home

import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomepageParentBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.isRecyclerScrollable
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ProviderHealthHelper

class LoadClickCallback(
    val action: Int = 0,
    val view: View,
    val position: Int,
    val response: LoadResponse
)

open class ParentItemAdapter(
    id: Int,
    private val clickCallback: (SearchClickCallback) -> Unit,
    private val moreInfoClickCallback: (HomeViewModel.ExpandableHomepageList) -> Unit,
    private val expandCallback: ((String) -> Unit)? = null,
) : BaseAdapter<HomeViewModel.ExpandableHomepageList, Bundle>(
    id,
    diffCallback = BaseDiffCallback(
        itemSame = { a, b -> a.list.name == b.list.name },
        contentSame = { a, b ->
            a.list.list == b.list.list &&
                a.hasNext == b.hasNext &&
                a.currentPage == b.currentPage &&
                a.list.isHorizontalImages == b.list.isHorizontalImages &&
                a.originSectionIndex == b.originSectionIndex
        })
) {
    companion object {
        val sharedPool =
            newSharedPool { setMaxRecycledViews(CONTENT, 8) }
    }

    data class ParentItemHolder(val binding: ViewBinding) : ViewHolderState<Bundle>(binding) {
        var boundItem: HomeViewModel.ExpandableHomepageList? = null
        var boundExpandName: String? = null
        var expandCount: Int = 0
        var arrowDrawableRes: Int = 0
        var arrowDrawable: Drawable? = null
        var cachedLabelName: String? = null
        var cachedLabelRevision: Long = -1L
        var cachedLabel: CharSequence? = null
        var appliedLabel: CharSequence? = null

        override fun save(): Bundle = Bundle().apply {
            val recyclerView = (binding as? HomepageParentBinding)?.homeChildRecyclerview
            putParcelable(
                "value",
                recyclerView?.layoutManager?.onSaveInstanceState()
            )
            (recyclerView?.adapter as? BaseAdapter<*, *>)?.save(recyclerView)
        }

        override fun restore(state: Bundle) {
            (binding as? HomepageParentBinding)?.homeChildRecyclerview?.layoutManager?.onRestoreInstanceState(
                state.getSafeParcelable<Parcelable>("value")
            )
        }
    }

    override fun submitList(
        list: Collection<HomeViewModel.ExpandableHomepageList>?,
        commitCallback: Runnable?
    ) {
        super.submitList(list?.sortedBy { it.list.list.isEmpty() }, commitCallback)
    }

    override fun onUpdateContent(
        holder: ViewHolderState<Bundle>,
        item: HomeViewModel.ExpandableHomepageList,
        position: Int
    ) {
        val binding = holder.view
        if (binding !is HomepageParentBinding) return
        (holder as? ParentItemHolder)?.boundItem = item
        (binding.homeChildRecyclerview.adapter as? HomeChildItemAdapter)?.apply {
            isHorizontal = item.list.isHorizontalImages
            hasNext = item.hasNext
            submitListIfUnchanged(item.list.list)
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Bundle>,
        item: HomeViewModel.ExpandableHomepageList,
        position: Int
    ) {
        val binding = holder.view
        if (binding !is HomepageParentBinding) return
        val parentHolder = holder as? ParentItemHolder
        parentHolder?.boundItem = item
        val info = item.list
        binding.apply {
            val upId = if (isLayout(TV)) {
                null
            } else {
                homeChildRecyclerview.nextFocusUpId.takeIf { it != View.NO_ID && it != R.id.home_child_more_info }
            }
            val downId = homeChildRecyclerview.nextFocusDownId.takeIf { it != View.NO_ID }

            val currentAdapter = homeChildRecyclerview.adapter as? HomeChildItemAdapter
            if (currentAdapter == null) {
                homeChildRecyclerview.setRecycledViewPool(HomeChildItemAdapter.sharedPool)
                homeChildRecyclerview.setHasFixedSize(true)
                homeChildRecyclerview.setItemViewCacheSize(6)
                homeChildRecyclerview.adapter = HomeChildItemAdapter(
                    id = id + position + 100,
                    clickCallback = clickCallback,
                    nextFocusUp = upId,
                    nextFocusDown = downId,
                ).apply {
                    isHorizontal = info.isHorizontalImages
                    hasNext = item.hasNext
                    submitList(item.list.list)
                }
            } else {
                currentAdapter.apply {
                    isHorizontal = info.isHorizontalImages
                    hasNext = item.hasNext
                    this.clickCallback = this@ParentItemAdapter.clickCallback
                    nextFocusUp = upId
                    nextFocusDown = downId
                    submitListIfUnchanged(item.list.list)
                }
            }

            if (parentHolder != null) {
                if (parentHolder.boundExpandName != info.name) {
                    parentHolder.boundExpandName = info.name
                }
                // Mirrors the old per-bind scroll listener which started with expandCount = 0.
                parentHolder.expandCount = 0
                val labelRevision = ProviderHealthHelper.getHealthRevision()
                if (parentHolder.cachedLabelName != info.name ||
                    parentHolder.cachedLabelRevision != labelRevision ||
                    parentHolder.cachedLabel == null
                ) {
                    parentHolder.cachedLabel = ProviderHealthHelper.formatProviderLabel(
                        apiName = info.name,
                        displayName = info.name,
                        detailed = true,
                    )
                    parentHolder.cachedLabelName = info.name
                    parentHolder.cachedLabelRevision = labelRevision
                }
                val label = parentHolder.cachedLabel
                if (label != null && parentHolder.appliedLabel !== label) {
                    homeChildMoreInfo.text = label
                    parentHolder.appliedLabel = label
                }
                val arrowRes = if (GlassHelper.isLiquidGlassEnabled(holder.itemView.context)) {
                    R.drawable.ic_circle_arrow_forward_glass
                } else {
                    R.drawable.ic_baseline_arrow_forward_24
                }
                if (parentHolder.arrowDrawableRes != arrowRes) {
                    parentHolder.arrowDrawable = ContextCompat.getDrawable(
                        holder.itemView.context,
                        arrowRes
                    )
                    parentHolder.arrowDrawableRes = arrowRes
                }
                homeChildMoreInfo.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    null,
                    null,
                    parentHolder.arrowDrawable,
                    null
                )
            }
        }
    }

    override fun onCreateContent(parent: ViewGroup): ParentItemHolder {
        val layoutResId = when {
            isLayout(TV) -> R.layout.homepage_parent_tv
            isLayout(EMULATOR) -> R.layout.homepage_parent_emulator
            else -> R.layout.homepage_parent
        }

        val inflater = LayoutInflater.from(parent.context)
        val binding = try {
            HomepageParentBinding.bind(inflater.inflate(layoutResId, parent, false))
        } catch (t: Throwable) {
            logError(t)
            // just in case someone forgot we don't want to crash
            HomepageParentBinding.inflate(inflater)
        }

        val holder = ParentItemHolder(binding)
        binding.homeChildRecyclerview.setLinearListLayout(
            isHorizontal = true,
            nextLeft = R.id.nav_rail_view,
            nextRight = View.NO_ID,
        )
        if (isLayout(PHONE or EMULATOR)) {
            binding.homeChildMoreInfo.setOnClickListener {
                holder.boundItem?.let { moreInfoClickCallback.invoke(it) }
            }
        }
        binding.homeChildRecyclerview.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(
                recyclerView: RecyclerView,
                newState: Int
            ) {
                super.onScrollStateChanged(recyclerView, newState)

                val adapter = recyclerView.adapter
                if (adapter !is HomeChildItemAdapter) return

                val count = adapter.itemCount
                val hasNext = adapter.hasNext
                val name = holder.boundExpandName ?: return
                //!recyclerView.canScrollHorizontally(1)
                if (!recyclerView.isRecyclerScrollable() && hasNext && holder.expandCount != count) {
                    holder.expandCount = count
                    expandCallback?.invoke(name)
                }
            }
        })
        return holder
    }
}

@Suppress("DEPRECATION")
inline fun <reified T> Bundle.getSafeParcelable(key: String): T? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) getParcelable(key)
    else getParcelable(key, T::class.java)