package com.lagradost.cloudstream3.ui.player

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.updateLocale
import com.lagradost.cloudstream3.DownloaderTestImpl
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.playLink
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.playUri
import com.lagradost.cloudstream3.ui.settings.Globals.updateTv
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.UIHelper.enableEdgeToEdgeCompat
import org.schabi.newpipe.extractor.NewPipe

class DownloadedPlayerActivity : AppCompatActivity() {
    companion object {
        const val TAG = "DownloadedPlayerActivity"
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        CommonActivity.dispatchKeyEvent(this, event) ?: super.dispatchKeyEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        CommonActivity.onKeyDown(this, keyCode, event) ?: super.onKeyDown(keyCode, event)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        CommonActivity.onUserLeaveHint(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Ignore same intent so the player doesnt totally
        // reload if you are playing the same thing.
        if (isSameIntent(intent)) return
        setIntent(intent)
        Log.i(TAG, "onNewIntent")
        handleIntent(intent, finishOnInvalid = false)
    }

    private fun isPlayableUrl(raw: String): Boolean =
        DownloadedPlaybackPolicy.isPlayableUrl(raw)

    private fun isSameIntent(newIntent: Intent): Boolean {
        val old = intent ?: return false
        // Compare URIs first
        val oldUri = old.data ?: old.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        val newUri = newIntent.data ?: newIntent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (oldUri != null && oldUri == newUri) return true
        // Fall back to comparing EXTRA_TEXT links
        val oldText = safe { old.getStringExtra(Intent.EXTRA_TEXT) }
        val newText = safe { newIntent.getStringExtra(Intent.EXTRA_TEXT) }
        return oldText != null && oldText == newText
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CommonActivity.loadThemes(this)
        CommonActivity.setActivityInstance(this)
        updateLocale()
        updateTv()
        AccountManager.initMainAPI()
        NewPipe.init(DownloaderTestImpl.getInstance())
        enableEdgeToEdgeCompat()
        setContentView(R.layout.empty_layout)
        Log.i(TAG, "onCreate")
        handleIntent(intent, finishOnInvalid = true)

        // Finish and remove this single-task activity on back press.
        attachBackPressedCallback("DownloadedPlayerActivity") { finishAndRemoveTask() }
    }

    private fun handleIntent(intent: Intent, finishOnInvalid: Boolean = true) {
        val data = intent.data
        if (OfflinePlaybackHelper.playIntent(activity = this, intent = intent)) {
            return
        }

        val extraStream = androidx.core.content.IntentCompat.getParcelableExtra(
            intent,
            Intent.EXTRA_STREAM,
            android.net.Uri::class.java
        )
        if (
            intent.action == Intent.ACTION_SEND ||
            intent.action == Intent.ACTION_OPEN_DOCUMENT ||
            intent.action == Intent.ACTION_VIEW
        ) {
            val isInternalCall = callingPackage == packageName
            val hasReadGrant = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
            // Same scheme policy as text links: network links and internal file
            // URIs are allowed, external content:// needs a read grant and
            // external file:// is rejected (private local-file disclosure).
            fun allowedUri(uri: android.net.Uri): Boolean =
                DownloadedPlaybackPolicy.isAllowedSharedLink(
                    uri.toString(),
                    isInternalCall,
                    hasReadGrant
                )

            fun allowedTextLink(raw: String): Boolean =
                isPlayableUrl(raw) &&
                    DownloadedPlaybackPolicy.isAllowedSharedLink(raw, isInternalCall, hasReadGrant)

            val extraText = safe { intent.getStringExtra(Intent.EXTRA_TEXT) }
            val cd = intent.clipData
            val item = if (cd != null && cd.itemCount > 0) cd.getItemAt(0) else null
            val url = item?.text?.toString()
            when {
                item?.uri != null && allowedUri(item.uri) -> playUri(this, item.uri)
                extraStream != null && allowedUri(extraStream) -> playUri(this, extraStream)
                data != null && allowedUri(data) -> playUri(this, data)
                url != null && allowedTextLink(url) -> playLink(this, url)
                extraText != null && allowedTextLink(extraText) -> playLink(this, extraText)
                else -> if (finishOnInvalid) finishAndRemoveTask()
            }
        } else if (data?.scheme == "content" || extraStream?.scheme == "content") {
            val isInternalCall = callingPackage == packageName
            val hasReadGrant = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
            val uri = data ?: extraStream!!
            if (DownloadedPlaybackPolicy.isAllowedViewScheme(uri.scheme, isInternalCall, hasReadGrant)) {
                playUri(this, uri)
            } else if (finishOnInvalid) {
                finishAndRemoveTask()
            }
        } else if (finishOnInvalid) {
            finishAndRemoveTask()
        }
    }

    override fun onResume() {
        super.onResume()
        CommonActivity.setActivityInstance(this)
    }
}
