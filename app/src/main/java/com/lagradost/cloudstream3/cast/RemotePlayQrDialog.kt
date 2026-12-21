package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import qrcode.QRCode

/**
 * QR hand-off for TVs without Chromecast built-in: the code opens the LAN proxy's `/play/<token>`
 * page in the TV's own browser, and that page plays the same stream the cast proxy serves.
 *
 * The QR is always dark-on-white regardless of theme. Inverted codes still scan on some phones,
 * but TV browsers are often opened by older scanner apps that expect the standard polarity.
 */
object RemotePlayQrDialog {
    fun show(
        activity: Activity,
        url: String,
        title: String,
        onDismissWithoutRequest: (() -> Unit)? = null,
    ) {
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_remote_play_qr, android.widget.FrameLayout(activity), false)
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(view)
        dialog.setOnDismissListener { onDismissWithoutRequest?.invoke() }

        val surfaceBase = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val cornerRadius = 24.toPx.toFloat()
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(ColorUtils.setAlphaComponent(surfaceBase, 248))
            cornerRadii = floatArrayOf(
                cornerRadius, cornerRadius,
                cornerRadius, cornerRadius,
                0f, 0f,
                0f, 0f
            )
            setStroke(1.toPx, ColorUtils.setAlphaComponent(Color.WHITE, 36))
        }
        (view.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
        dialog.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setDimAmount(0.55f)
        }

        val titleView = view.findViewById<TextView>(R.id.remote_play_title)
        val urlView = view.findViewById<TextView>(R.id.remote_play_url)
        val qrView = view.findViewById<ImageView>(R.id.remote_play_qr)
        val copyBtn = view.findViewById<MaterialButton>(R.id.remote_play_copy)
        val closeBtn = view.findViewById<MaterialButton>(R.id.remote_play_close)

        titleView.text = title.trim().ifBlank { activity.getString(R.string.cast_browser_title) }
        urlView.text = url
        val qr = renderQr(url)
        if (qr != null) {
            qrView.setImageBitmap(qr)
        } else {
            // A failed render must still leave the hand-typed URL usable.
            qrView.isVisible = false
        }

        copyBtn.setOnClickListener {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("CloudStream remote play", url))
            // Android 13 shows its own clipboard confirmation; a second toast would stack.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                showToast(activity, R.string.cast_browser_copied, Toast.LENGTH_SHORT)
            }
        }
        closeBtn.setOnClickListener { dialog.dismissSafe(activity) }

        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    internal fun renderQr(url: String): Bitmap? = try {
        QRCode.ofRoundedSquares()
            .withColor(Color.BLACK)
            .withBackgroundColor(Color.WHITE)
            .build(url)
            .render()
            .nativeImage() as? Bitmap
    } catch (_: Exception) {
        null
    }
}
