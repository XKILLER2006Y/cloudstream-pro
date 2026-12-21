package com.lagradost.cloudstream3.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.navigation.fragment.findNavController
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.databinding.FragmentWebviewBinding
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import androidx.core.net.toUri

class WebviewFragment : BaseFragment<FragmentWebviewBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentWebviewBinding::inflate)
) {

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)
    }

    // Cloudflare and extension login pages need script; the WebView has file and content access
    // disabled and only loads URLs handed to it by the plugin resolver.
    @SuppressLint("SetJavaScriptEnabled")
    override fun onBindingCreated(binding: FragmentWebviewBinding) {
        val url = arguments?.getString(WEBVIEW_URL) ?: run {
            findNavController().popBackStack()
            return
        }
        val scheme = url.toUri().scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            findNavController().popBackStack()
            return
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?
            ): Boolean {
                view?.destroy()
                return true
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val requestUrl = request?.url?.toString()
                    ?: return super.shouldOverrideUrlLoading(view, request)
                val navController = findNavController()
                val requestScheme = requestUrl.toUri().scheme?.lowercase()
                val performedAction = if (requestScheme != "http" && requestScheme != "https") {
                    MainActivity.handleAppIntentUrl(activity, requestUrl, true) {
                        // Pop this webview before the action navigates so a new destination is not
                        // immediately removed by a delayed popBackStack().
                        if (navController.currentDestination?.id == R.id.navigation_webview) {
                            navController.popBackStack()
                        }
                    }
                } else {
                    false
                }
                if (performedAction) {
                    return true
                }

                return super.shouldOverrideUrlLoading(view, request)
            }
        }

        binding.webView.apply {
            WebViewResolver.webViewUserAgent = settings.userAgentString

            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString = USER_AGENT
            settings.domStorageEnabled = true

            loadUrl(url)
        }
    }

    override fun onDestroyView() {
        binding?.webView?.apply {
            onPause()
            stopLoading()
            webViewClient = WebViewClient()
            (parent as? android.view.ViewGroup)?.removeView(this)
            loadUrl("about:blank")
            removeAllViews()
            destroy()
        }
        super.onDestroyView()
    }

    companion object {
        private const val WEBVIEW_URL = "webview_url"
        fun newInstance(webViewUrl: String) =
            Bundle().apply {
                putString(WEBVIEW_URL, webViewUrl)
            }
    }
}
