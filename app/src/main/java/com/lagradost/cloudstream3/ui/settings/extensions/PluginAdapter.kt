package com.lagradost.cloudstream3.ui.settings.extensions

import android.annotation.SuppressLint
import android.text.format.Formatter.formatShortFileSize
import android.util.Log
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.viewbinding.ViewBinding
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.PROVIDER_STATUS_DOWN
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.RepositoryItemBinding
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.PluginWrapper
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.newSharedPool
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.SubtitleHelper.getNameNextToFlagEmoji
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.txt
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

data class PluginViewData(
    val pluginWrapper: PluginWrapper,
    val isDownloaded: Boolean,
)

class PluginAdapter(
    val showRepositoryNames: Boolean = false, val iconClickCallback: (PluginWrapper) -> Unit,
) : NoStateAdapter<PluginViewData>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
    a.pluginWrapper.plugin.internalName == b.pluginWrapper.plugin.internalName && a.pluginWrapper.repositoryData.url == b.pluginWrapper.repositoryData.url
})) {

    private inner class RepositoryViewHolderState(view: ViewBinding) : ViewHolderState<Any>(view) {
        // Store how many times this has called recycled, this is used to correctly sync text in jobs
        var recycleCount = 0
        var boundItem: PluginViewData? = null
        var boundDescription: String? = null
        var boundSettingsPlugin: Plugin? = null
        var boundSettingsName: String = ""

        val actionClickListener = View.OnClickListener {
            boundItem?.let { item -> iconClickCallback.invoke(item.pluginWrapper) }
        }

        val itemClickListener = View.OnClickListener { view ->
            val currentItem = boundItem ?: return@OnClickListener
            val isLocal = !currentItem.pluginWrapper.plugin.url.startsWith("http")
            if (isLocal) return@OnClickListener

            val sheet = PluginDetailsFragment(currentItem)
            val activity = (view.context.getActivity() as? AppCompatActivity) ?: return@OnClickListener
            if (!activity.supportFragmentManager.isStateSaved) {
                sheet.show(activity.supportFragmentManager, "PluginDetails")
            }
        }

        val settingsClickListener = View.OnClickListener { view ->
            val plugin = boundSettingsPlugin ?: return@OnClickListener
            try {
                plugin.openSettings?.invoke(view.context)
            } catch (e: Throwable) {
                Log.e(
                    "PluginAdapter",
                    "Failed to open $boundSettingsName settings: ${
                        Log.getStackTraceString(e)
                    }"
                )
            }
        }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val layout = if (isLayout(TV)) R.layout.repository_item_tv else R.layout.repository_item
        val inflated = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        val binding = RepositoryItemBinding.bind(inflated) // may crash
        val holder = RepositoryViewHolderState(binding)
        binding.actionButton.setOnClickListener(holder.actionClickListener)
        binding.root.setOnClickListener(holder.itemClickListener)
        binding.actionSettings.setOnClickListener(holder.settingsClickListener)
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        if (holder is RepositoryViewHolderState) {
            holder.recycleCount += 1
            holder.boundItem = null
            holder.boundSettingsPlugin = null
        }
        when (val binding = holder.view) {
            is RepositoryItemBinding -> {
                clearImage(binding.entryIcon)
            }
        }
    }

    @SuppressLint("SetTextI18n")
    override fun onBindContent(holder: ViewHolderState<Any>, item: PluginViewData, position: Int) {
        val holderState = holder as? RepositoryViewHolderState ?: return
        val binding = holderState.view as? RepositoryItemBinding ?: return
        val itemView = holder.itemView
        holderState.boundItem = item

        val metadata = item.pluginWrapper.plugin
        val disabled = metadata.status == PROVIDER_STATUS_DOWN
        val name = metadata.name.removeSuffix("Provider")
        val alpha = if (disabled) 0.6f else 1f
        binding.mainText.alpha = alpha
        binding.subText.alpha = alpha

        binding.repositoryNameText.isVisible = showRepositoryNames
        if (showRepositoryNames) {
            val name = item.pluginWrapper.repositoryData.name
            binding.repositoryNameText.text = name
        } else {
            binding.repositoryNameText.text = ""
        }

        val drawableInt = if (item.isDownloaded)
            R.drawable.ic_baseline_delete_outline_24
        else R.drawable.netflix_download

        binding.nsfwMarker.isVisible = metadata.tvTypes?.contains(TvType.NSFW.name) ?: false
        binding.actionButton.setImageResource(drawableInt)
        binding.actionButton.contentDescription = itemView.context.getString(
            if (item.isDownloaded) R.string.delete_plugin else R.string.download
        )

        if (item.isDownloaded) {
            // On local plugins page the filepath is provided instead of url.
            val plugin =
                (PluginManager.urlPlugins[metadata.url]
                    ?: (PluginManager.plugins[metadata.url])) as? Plugin

            if (plugin?.openSettings != null) {
                binding.actionSettings.isVisible = true
                holderState.boundSettingsPlugin = plugin
                holderState.boundSettingsName = name
            } else {
                binding.actionSettings.isVisible = false
                holderState.boundSettingsPlugin = null
                holderState.boundSettingsName = ""
            }
        } else {
            binding.actionSettings.isVisible = false
            holderState.boundSettingsPlugin = null
            holderState.boundSettingsName = ""
        }

        val url = resolveIconUrl(metadata.iconUrl)

        if (url.isNullOrBlank()) {
            binding.entryIcon.loadImage(R.drawable.ic_baseline_extension_24)
        } else {
            binding.entryIcon.loadImage(
                url
            ) { error(getImageFromDrawable(itemView.context, R.drawable.ic_baseline_extension_24)) }
        }

        binding.extVersion.isVisible = true
        binding.extVersion.text = "v${metadata.version}"

        if (metadata.language.isNullOrBlank()) {
            binding.langIcon.isVisible = false
        } else {
            binding.langIcon.isVisible = true
            binding.langIcon.text = getNameNextToFlagEmoji(metadata.language) ?: metadata.language
        }

        binding.extVotes.isVisible = false

        // Disable this for now as the vote api is down, this will also significantly improve the lag
        // from doing all these network requests

        if (metadata.fileSize != null) {
            binding.extFilesize.isVisible = true
            binding.extFilesize.text = formatShortFileSize(itemView.context, metadata.fileSize)
        } else {
            binding.extFilesize.isVisible = false
        }

        binding.mainText.setText(
            if (disabled) txt(
                R.string.single_plugin_disabled,
                name
            ) else txt(name)
        )

        val description = metadata.description
        if (description.isNullOrBlank()) {
            binding.subText.isGone = true
        } else {
            binding.subText.isGone = false
            if (holderState.boundDescription != description) {
                val parsed = descriptionCache.get(description)
                    ?: description.html().also { descriptionCache.put(description, it) }
                holderState.boundDescription = description
                binding.subText.text = parsed
            }
        }
    }

    companion object {
        // A high count as we can render in the entire list as the same time
        val sharedPool =
            newSharedPool { setMaxRecycledViews(CONTENT, 15) }

        private val descriptionCache = LruCache<String, CharSequence>(64)
        private val resolvedIconUrlCache = LruCache<String, String>(64)
        private val prettyCountLock = Any()
        private var prettyCountLocale: Locale? = null
        private val prettyCountDecimalFormat = DecimalFormat("#0.00")
        private val prettyCountIntegerFormat = DecimalFormat()

        private tailrec fun findClosestBase2(target: Int, current: Int = 16, max: Int = 512): Int {
            if (current >= max) return max
            if (current >= target) return current
            return findClosestBase2(target, current * 2, max)
        }

        // DO NOT MOVE, as running this test will result in ExceptionInInitializerError on prerelease due to static variables using Resources.getSystem()
        // this test function is only to show how the function works

        private val iconSizeExact = 32.toPx
        private val iconSize by lazy {
            findClosestBase2(iconSizeExact, 16, 512)
        }

        private fun resolveIconUrl(iconUrl: String?): String? {
            if (iconUrl.isNullOrBlank()) return iconUrl
            if (!iconUrl.contains("%size%") && !iconUrl.contains("%exact_size%")) return iconUrl
            resolvedIconUrlCache.get(iconUrl)?.let { return it }
            val resolved = iconUrl
                .replace("%size%", iconSize.toString())
                .replace("%exact_size%", iconSizeExact.toString())
            resolvedIconUrlCache.put(iconUrl, resolved)
            return resolved
        }

        fun prettyCount(number: Number): String? = synchronized(prettyCountLock) {
            val locale = Locale.getDefault()
            if (prettyCountLocale != locale) {
                val symbols = DecimalFormatSymbols.getInstance(locale)
                prettyCountDecimalFormat.decimalFormatSymbols = symbols
                prettyCountIntegerFormat.decimalFormatSymbols = symbols
                prettyCountLocale = locale
            }
            val suffix = charArrayOf(' ', 'k', 'M', 'B', 'T', 'P', 'E')
            val numValue = number.toLong()
            val value = floor(log10(numValue.toDouble())).toInt()
            val base = value / 3
            if (value >= 3 && base < suffix.size) {
                prettyCountDecimalFormat.format(
                    numValue / 10.0.pow((base * 3).toDouble())
                ) + suffix[base]
            } else {
                prettyCountIntegerFormat.format(numValue)
            }
        }
    }
}
