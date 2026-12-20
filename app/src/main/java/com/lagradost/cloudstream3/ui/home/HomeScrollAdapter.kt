package com.lagradost.cloudstream3.ui.home

import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isGone
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomeScrollViewBinding
import com.lagradost.cloudstream3.databinding.HomeScrollViewTvBinding
import com.lagradost.cloudstream3.ui.BaseDiffCallback
import com.lagradost.cloudstream3.ui.NoStateAdapter
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper
import androidx.core.graphics.drawable.toBitmap
import androidx.viewbinding.ViewBinding
import coil3.asDrawable
import coil3.request.crossfade

private val homeScrollTitleHtmlCache = LruCache<String, CharSequence>(32)

private fun cachedHomeScrollTitleHtml(raw: String): CharSequence {
    homeScrollTitleHtmlCache.get(raw)?.let { return it }
    return raw.html().also { homeScrollTitleHtmlCache.put(raw, it) }
}

private class HomeScrollViewHolder(val binding: ViewBinding) : ViewHolderState<Any>(binding) {
    var boundItem: LoadResponse? = null
    var boundPosition: Int = -1
    var boundCallback: ((View, Int, LoadResponse) -> Unit)? = null

    val clickListener = View.OnClickListener { view ->
        val item = boundItem ?: return@OnClickListener
        boundCallback?.invoke(view, boundPosition, item)
    }
}

class HomeScrollAdapter(
    val callback: ((View, Int, LoadResponse) -> Unit)
) : NoStateAdapter<LoadResponse>(diffCallback = BaseDiffCallback(itemSame = { a, b ->
    a.uniqueUrl == b.uniqueUrl && a.name == b.name
})) {
    var hasMoreItems: Boolean = false

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        val inflater = LayoutInflater.from(parent.context)
        val binding = if (isLayout(TV or EMULATOR)) {
            HomeScrollViewTvBinding.inflate(inflater, parent, false)
        } else {
            HomeScrollViewBinding.inflate(inflater, parent, false)
        }
        val holder = HomeScrollViewHolder(binding)
        if (binding is HomeScrollViewTvBinding) {
            binding.homeScrollPreview.setOnClickListener(holder.clickListener)
        }
        return holder
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        (holder as? HomeScrollViewHolder)?.apply {
            boundItem = null
            boundCallback = null
        }
        when (val binding = holder.view) {
            is HomeScrollViewBinding -> {
                binding.titleShadow.setBackgroundResource(R.drawable.background_shadow)
                binding.homeScrollPreview.setTag(R.id.home_hero_url_tag, null)
                clearImage(binding.homeScrollPreview)
            }

            is HomeScrollViewTvBinding -> {
                binding.homeScrollPreview.setTag(R.id.home_hero_url_tag, null)
                clearImage(binding.homeScrollPreview)
            }
        }
    }

    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: LoadResponse,
        position: Int,
    ) {
        val binding = holder.view
        (holder as? HomeScrollViewHolder)?.apply {
            boundItem = item
            boundPosition = position
            boundCallback = callback
        }

        val primaryUrl = item.backgroundPosterUrl?.takeIf { it.isNotBlank() }
            ?: item.posterUrl?.takeIf { it.isNotBlank() }
        val fallbackUrl = item.posterUrl?.takeIf { it.isNotBlank() && it != primaryUrl }

        when (binding) {
            is HomeScrollViewBinding -> {
                loadHeroImage(
                    binding = binding,
                    url = primaryUrl,
                    headers = item.posterHeaders,
                    fallbackUrl = fallbackUrl,
                )
                binding.homeScrollPreviewTags.apply {
                    text = item.tags?.joinToString(" • ") ?: ""
                    isGone = item.tags.isNullOrEmpty()
                    maxLines = 2
                }
                binding.homeScrollPreviewTitle.text = cachedHomeScrollTitleHtml(item.name)

                bindLogo(
                    url = item.logoUrl,
                    headers = item.posterHeaders,
                    titleView = binding.homeScrollPreviewTitle,
                    logoView = binding.homePreviewLogo
                )
            }

            is HomeScrollViewTvBinding -> {
                binding.homeScrollPreview.isFocusable = false
                loadTvHeroImage(
                    binding = binding,
                    url = primaryUrl,
                    headers = item.posterHeaders,
                    fallbackUrl = fallbackUrl,
                )
            }
        }
    }

    private fun loadTvHeroImage(
        binding: HomeScrollViewTvBinding,
        url: String?,
        headers: Map<String, String>?,
        fallbackUrl: String?,
    ) {
        val preview = binding.homeScrollPreview
        if (url != null && preview.getTag(R.id.home_hero_url_tag) == url && preview.drawable != null) {
            return
        }
        preview.setTag(R.id.home_hero_url_tag, url)
        preview.loadImage(url, headers) {
            crossfade(250)
            listener(
                onError = { _, _ ->
                    if (!fallbackUrl.isNullOrBlank() && fallbackUrl != url) {
                        preview.post {
                            if (preview.getTag(R.id.home_hero_url_tag) == url) {
                                loadTvHeroImage(binding, fallbackUrl, headers, fallbackUrl = null)
                            }
                        }
                    }
                }
            )
        }
    }

    private fun loadHeroImage(
        binding: HomeScrollViewBinding,
        url: String?,
        headers: Map<String, String>?,
        fallbackUrl: String?,
    ) {
        val preview = binding.homeScrollPreview
        if (url != null && preview.getTag(R.id.home_hero_url_tag) == url && preview.drawable != null) {
            return
        }
        if (preview.getTag(R.id.home_hero_url_tag) != url) {
            binding.titleShadow.setBackgroundResource(R.drawable.background_shadow)
            preview.setTag(R.id.home_hero_url_tag, url)
        }
        preview.loadImage(url, headers) {
            crossfade(250)
            listener(
                onError = { _, _ ->
                    if (!fallbackUrl.isNullOrBlank() && fallbackUrl != url) {
                        preview.post {
                            if (preview.getTag(R.id.home_hero_url_tag) == url) {
                                loadHeroImage(binding, fallbackUrl, headers, fallbackUrl = null)
                            }
                        }
                    }
                },
                onSuccess = { _, result ->
                    if (url == null || preview.getTag(R.id.home_hero_url_tag) != url) {
                        return@listener
                    }
                    try {
                        val res = preview.context.resources
                        UIHelper.createPaletteAsync(
                            url = url,
                            bitmapProvider = {
                                try {
                                    result.image.asDrawable(res).toBitmap()
                                } catch (_: Throwable) {
                                    null
                                }
                            }
                        ) { palette ->
                            preview.post {
                                if (preview.getTag(R.id.home_hero_url_tag) != url) {
                                    return@post
                                }
                                try {
                                    GlassHelper.applyBottomHeroScrim(binding.titleShadow, palette)
                                } catch (_: Throwable) {}
                            }
                        }
                    } catch (_: Throwable) {}
                }
            )
        }
    }
}
