package com.lagradost.cloudstream3.ui.download

import android.app.Activity
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.os.Build
import android.text.format.Formatter.formatShortFileSize
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.activityViewModels
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentDownloadsBinding
import com.lagradost.cloudstream3.databinding.StreamInputBinding
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup.handleDownloadClick
import com.lagradost.cloudstream3.ui.download.queue.DownloadQueueViewModel
import com.lagradost.cloudstream3.ui.local.LocalLibrarySheet
import com.lagradost.cloudstream3.ui.player.BasicLink
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer
import com.lagradost.cloudstream3.ui.player.LinkGenerator
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.playUri
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen.launchSafe
import com.lagradost.cloudstream3.utils.AppContextUtils.loadResult
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.setAppBarNoScrollFlagsOnTV
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.net.URI
import androidx.core.graphics.toColorInt

const val DOWNLOAD_NAVIGATE_TO = "downloadpage"

class DownloadFragment : BaseFragment<FragmentDownloadsBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentDownloadsBinding::inflate)
) {

    private val downloadViewModel: DownloadViewModel by activityViewModels()
    private val downloadQueueViewModel: DownloadQueueViewModel by activityViewModels()
    private var streamInputDialog: Dialog? = null

    private fun View.setLayoutWidth(weight: Long) {
        val param = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            maxOf((weight / 1000000000f), 0.1f) // 100mb
        )
        this.layoutParams = param
    }

    override fun onDestroyView() {
        streamInputDialog?.dismissSafe(activity)
        streamInputDialog = null
        activity?.detachBackPressedCallback("DownloadsParent")
        super.onDestroyView()
    }

    private fun updateFabBottomMargin(ctx: Context) {
        val isFloatingDock = !isLandscape() && GlassHelper.isLiquidGlassEnabled(ctx)
        val queueBottomMargin = if (isFloatingDock) 84.toPx else 0
        binding?.downloadQueueButton?.let { queueBtn ->
            val qlp = queueBtn.layoutParams as? ViewGroup.MarginLayoutParams
            if (qlp != null && qlp.bottomMargin != queueBottomMargin) {
                qlp.bottomMargin = queueBottomMargin
                queueBtn.layoutParams = qlp
            }
        }

        val fabBottomMargin = if (isFloatingDock) 144.toPx else 60.toPx
        val holder = binding?.downloadFabHolder ?: return
        val lp = holder.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (lp.bottomMargin != fabBottomMargin) {
            lp.bottomMargin = fabBottomMargin
            holder.layoutParams = lp
        }
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = true,
            padLeft = isLayout(TV or EMULATOR)
        )
        updateFabBottomMargin(view.context)
    }

    override fun onBindingCreated(binding: FragmentDownloadsBinding) {
        val ctx = binding.root.context
        if (GlassHelper.isLiquidGlassEnabled(ctx) && !isLayout(TV)) {
            val isLight = GlassHelper.isLightTheme(ctx)
            try {
                binding.downloadRoot.setBackgroundResource(
                    if (isLight) R.drawable.bg_ambient_aurora_mesh_light else R.drawable.bg_ambient_aurora_mesh
                )
                val toolbarBg = if (isLight) R.drawable.liquid_glass_toolbar_bg_light else R.drawable.liquid_glass_toolbar_bg
                (binding.downloadAppbar.parent as? View)?.apply {
                    setBackgroundResource(toolbarBg)
                    elevation = 0f
                }
                binding.downloadAppbar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                binding.downloadDeleteAppbar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                (binding.downloadList.parent as? View)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)

                val pillBg = GlassHelper.resolveCapsuleDrawableRes(enabled = true, isLightTheme = isLight)
                if (pillBg != 0) {
                    binding.downloadQueueButton.setBackgroundResource(pillBg)
                }
                (binding.downloadQueueButton.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    val marginH = 20.toPx
                    lp.leftMargin = marginH
                    lp.rightMargin = marginH
                    binding.downloadQueueButton.layoutParams = lp
                }

                val fabBg = GlassHelper.resolveFabDrawableRes(enabled = true, isLightTheme = isLight)
                if (fabBg != 0) {
                    binding.downloadStreamButton.setBackgroundResource(fabBg)
                }
                val monochromeColor = (if (isLight) "#111318" else "#F5F6F8").toColorInt()
                val accentTint = android.content.res.ColorStateList.valueOf(monochromeColor)
                binding.downloadStreamButton.iconTint = accentTint
                binding.downloadStreamButton.setTextColor(monochromeColor)
                binding.openLocalVideoButton.backgroundTintList = android.content.res.ColorStateList.valueOf(
                    (if (isLight) "#F2FFFFFF" else "#E014151A").toColorInt()
                )
                binding.localLibraryButton.backgroundTintList = android.content.res.ColorStateList.valueOf(
                    (if (isLight) "#F2FFFFFF" else "#E014151A").toColorInt()
                )
            } catch (_: Throwable) {}
        }
        updateFabBottomMargin(ctx)
        hideKeyboard()
        binding.downloadAppbar.setAppBarNoScrollFlagsOnTV()
        binding.downloadDeleteAppbar.setAppBarNoScrollFlagsOnTV()
        if (isLayout(TV)) {
            binding.downloadQueueButton.nextFocusUpId = R.id.download_stream_button_tv
            binding.downloadStreamButtonTv.nextFocusDownId = R.id.download_queue_button
            binding.downloadAppbar.nextFocusDownId = R.id.download_queue_button
        }

        val adapter = DownloadAdapter(
            { click -> handleItemClick(click) },
            { click ->
                if (click.action == DOWNLOAD_ACTION_DELETE_FILE) {
                    context?.let { ctx ->
                        downloadViewModel.handleSingleDelete(ctx, click.data.id)
                    }
                } else handleDownloadClick(click)
            },
            { itemId, isChecked ->
                if (isChecked) {
                    downloadViewModel.addSelected(itemId)
                } else downloadViewModel.removeSelected(itemId)
            }
        )

        binding.downloadList.apply {
            setHasFixedSize(true)
            setItemViewCacheSize(20)
            this.adapter = adapter
            setLinearListLayout(
                isHorizontal = false,
                nextRight = FOCUS_SELF,
                nextDown = R.id.download_queue_button,
            )
        }

        observe(downloadViewModel.headerCards) { cards ->
            when (cards) {
                is Resource.Success -> {
                    (binding.downloadList.adapter as? DownloadAdapter)?.submitList(cards.value)
                    val isEmpty = cards.value.isEmpty()
                    binding.textNoDownloads.isVisible = isEmpty
                    binding.downloadLoading.isVisible = false
                    binding.downloadList.isVisible = true

                    if (isLayout(TV)) {
                        if (isEmpty) {
                            binding.downloadQueueButton.nextFocusUpId = R.id.download_stream_button_tv
                            binding.downloadStreamButtonTv.nextFocusDownId = R.id.download_queue_button
                            binding.downloadAppbar.nextFocusDownId = R.id.download_queue_button
                        } else {
                            binding.downloadQueueButton.nextFocusUpId = R.id.download_list
                            binding.downloadStreamButtonTv.nextFocusDownId = R.id.download_list
                            binding.downloadAppbar.nextFocusDownId = R.id.download_list
                        }
                    }
                }

                is Resource.Loading -> {
                    binding.downloadList.isVisible = false
                    binding.downloadLoading.isVisible = true
                    if (isLayout(TV)) {
                        binding.downloadQueueButton.nextFocusUpId = R.id.download_stream_button_tv
                        binding.downloadStreamButtonTv.nextFocusDownId = R.id.download_queue_button
                        binding.downloadAppbar.nextFocusDownId = R.id.download_queue_button
                    }
                }

                is Resource.Failure -> {
                    binding.downloadList.isVisible = true
                    binding.downloadLoading.isVisible = false
                    if (isLayout(TV)) {
                        binding.downloadQueueButton.nextFocusUpId = R.id.download_stream_button_tv
                        binding.downloadStreamButtonTv.nextFocusDownId = R.id.download_queue_button
                        binding.downloadAppbar.nextFocusDownId = R.id.download_queue_button
                    }
                }
            }
        }

        observe(downloadViewModel.availableBytes) {
            updateStorageInfo(
                binding.root.context,
                it,
                R.string.free_storage,
                binding.downloadFreeTxt,
                binding.downloadFree
            )
        }
        observe(downloadViewModel.usedBytes) {
            updateStorageInfo(
                binding.root.context,
                it,
                R.string.used_storage,
                binding.downloadUsedTxt,
                binding.downloadUsed
            )

            val hasBytes = it > 0
            if (hasBytes) {
                binding.downloadLoadingBytes.stopShimmer()
            } else binding.downloadLoadingBytes.startShimmer()

            binding.downloadBytesBar.isVisible = hasBytes
            binding.downloadLoadingBytes.isGone = hasBytes
        }
        observe(downloadViewModel.downloadBytes) {
            updateStorageInfo(
                binding.root.context,
                it,
                R.string.app_storage,
                binding.downloadAppTxt,
                binding.downloadApp
            )
        }
        observe(downloadQueueViewModel.childCards) { cards ->
            val size = cards.currentDownloads.size + cards.queue.size
            val context = binding.root.context
            val baseText = context.getString(R.string.download_queue)
            binding.downloadQueueText.text = if (size > 0) {
                "$baseText (${cards.currentDownloads.size}/$size)"
            } else {
                baseText
            }
        }

        observe(downloadViewModel.selectedBytes) {
            updateDeleteButton(downloadViewModel.selectedItemIds.value?.count() ?: 0, it)
        }

        binding.apply {
            btnDelete.setOnClickListener { view ->
                downloadViewModel.handleMultiDelete(view.context ?: return@setOnClickListener)
            }

            btnCancel.setOnClickListener {
                downloadViewModel.cancelSelection()
            }

            btnToggleAll.setOnClickListener {
                val allSelected = downloadViewModel.isAllHeadersSelected()
                if (allSelected) {
                    downloadViewModel.clearSelectedItems()
                } else {
                    downloadViewModel.selectAllHeaders()
                }
            }
        }

        observeNullable(downloadViewModel.selectedItemIds) { selection ->
            val isMultiDeleteState = selection != null
            val adapter = binding.downloadList.adapter as? DownloadAdapter
            adapter?.setIsMultiDeleteState(isMultiDeleteState)
            binding.downloadDeleteAppbar.isVisible = isMultiDeleteState
            binding.downloadAppbar.isGone = isMultiDeleteState

            if (selection == null) {
                activity?.detachBackPressedCallback("DownloadsParent")
                return@observeNullable
            }
            activity?.attachBackPressedCallback("DownloadsParent") {
                downloadViewModel.cancelSelection()
            }
            updateDeleteButton(selection.count(), downloadViewModel.selectedBytes.value ?: 0L)

            binding.btnDelete.isVisible = selection.isNotEmpty()
            binding.selectItemsText.isVisible = selection.isEmpty()

            val allSelected = downloadViewModel.isAllHeadersSelected()
            if (allSelected) {
                binding.btnToggleAll.setText(R.string.deselect_all)
            } else binding.btnToggleAll.setText(R.string.select_all)
        }

        binding.apply {
            localLibraryButton.setOnClickListener {
                LocalLibrarySheet.show(parentFragmentManager)
            }
            openLocalVideoButton.apply {
                isGone = isLayout(TV)
                setOnClickListener { openLocalVideo() }
            }
            downloadStreamButton.apply {
                isGone = isLayout(TV)
                setOnClickListener { showStreamInputDialog(it.context) }
            }

            downloadQueueButton.setOnClickListener {
                activity?.navigate(R.id.action_navigation_global_to_navigation_download_queue)
            }

            downloadStreamButtonTv.isFocusableInTouchMode = isLayout(TV)
            downloadAppbar.isFocusableInTouchMode = isLayout(TV)

            downloadStreamButtonTv.setOnClickListener { showStreamInputDialog(it.context) }
            steamImageviewHolder.isVisible = isLayout(TV)
        }

        binding.downloadList.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            handleScroll(scrollY - oldScrollY)
        }

        context?.let { downloadViewModel.updateHeaderList(it) }
    }

    private fun handleItemClick(click: DownloadHeaderClickEvent) {
        when (click.action) {
            DOWNLOAD_ACTION_GO_TO_CHILD -> {
                if (click.data.type.isEpisodeBased()) {
                    val folder =
                        getFolderName(DOWNLOAD_EPISODE_CACHE, click.data.id.toString())
                    activity?.navigate(
                        R.id.action_navigation_downloads_to_navigation_download_child,
                        DownloadChildFragment.newInstance(click.data.name, folder)
                    )
                }
            }

            DOWNLOAD_ACTION_LOAD_RESULT -> {
                activity?.loadResult(click.data.url, click.data.apiName, click.data.name)
            }
        }
    }

    private fun updateDeleteButton(count: Int, selectedBytes: Long) {
        val formattedSize = formatShortFileSize(context, selectedBytes)
        binding?.btnDelete?.text =
            getString(R.string.delete_format).format(count, formattedSize)
    }

    private fun updateStorageInfo(
        context: Context,
        bytes: Long,
        @StringRes stringRes: Int,
        textView: TextView?,
        view: View?
    ) {
        textView?.text = getString(R.string.storage_size_format).format(
            getString(stringRes),
            formatShortFileSize(context, bytes)
        )
        view?.setLayoutWidth(bytes)
    }

    private fun openLocalVideo() {
        val intent = Intent()
            .setAction(Intent.ACTION_GET_CONTENT)
            .setType("video/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(FLAG_GRANT_READ_URI_PERMISSION) // Request temporary access
        safe {
            videoResultLauncher.launchSafe(
                Intent.createChooser(
                    intent,
                    getString(R.string.open_local_video)
                )
            )
        }
    }

    private fun showStreamInputDialog(context: Context) {
        streamInputDialog?.dismissSafe(activity)
        val dialog = Dialog(context, R.style.AlertDialogCustom)
        streamInputDialog = dialog
        val binding = StreamInputBinding.inflate(dialog.layoutInflater)
        dialog.setContentView(binding.root)
        dialog.setOnDismissListener {
            if (streamInputDialog === dialog) {
                streamInputDialog = null
            }
        }
        dialog.show()

        var preventAutoSwitching = false
        binding.hlsSwitch.setOnClickListener { preventAutoSwitching = true }

        binding.streamUrl.doOnTextChanged { text, _, _, _ ->
            if (!preventAutoSwitching) activateSwitchOnHls(text?.toString(), binding)
        }

        val primaryClip = (activity?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
        if (primaryClip != null && primaryClip.itemCount > 0) {
            primaryClip.getItemAt(0)?.text?.toString()?.let { copy ->
                val fixedText = copy.trim()
                binding.streamUrl.setText(fixedText)
                activateSwitchOnHls(fixedText, binding)
            }
        }

        binding.applyBtt.setOnClickListener {
            val url = binding.streamUrl.text?.toString()
            if (url.isNullOrEmpty()) {
                showToast(R.string.error_invalid_url, Toast.LENGTH_SHORT)
            } else {
                val referer = binding.streamReferer.text?.toString()
                val forceHls = binding.hlsSwitch.isChecked
                activity?.navigate(
                    R.id.global_to_navigation_player,
                    GeneratorPlayer.newInstance(
                        LinkGenerator(
                            listOf(BasicLink(url)),
                            extract = !forceHls,
                            refererUrl = referer,
                            id = url.hashCode(),
                            forceType = if (forceHls) ExtractorLinkType.M3U8 else null
                        ), 0
                    )
                )
                dialog.dismissSafe(activity)
            }
        }

        binding.cancelBtt.setOnClickListener {
            dialog.dismissSafe(activity)
        }
    }

    private fun activateSwitchOnHls(text: String?, binding: StreamInputBinding) {
        binding.hlsSwitch.isChecked = safe {
            URI(text).path?.substringAfterLast(".")?.contains("m3u")
        } == true
    }

    private fun handleScroll(dy: Int) {
        if (dy > 0) {
            binding?.downloadStreamButton?.shrink()
        } else if (dy < -5) {
            binding?.downloadStreamButton?.extend()
        }
    }

    // Open local video from files using content provider x safeFile
    private val videoResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val selectedVideoUri = result.data?.data ?: return@registerForActivityResult
        playUri(activity ?: return@registerForActivityResult, selectedVideoUri)
    }
}