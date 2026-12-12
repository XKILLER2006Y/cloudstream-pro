package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Unified "Cast to TV" picker dialog listing both:
 * - DLNA / UPnP Smart TVs (native TV video player, MKV/HEVC, native TV remote)
 * - Google Cast / Chromecast built-in devices
 */
object TvCastPickerSheet {
    fun show(
        activity: Activity,
        lifecycleOwner: LifecycleOwner,
        onBrowserPlay: (() -> Unit)? = null,
        onDeviceSelected: ((TvCastManager.TvDevice) -> Unit)? = null,
    ) {
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_tv_cast_picker, android.widget.FrameLayout(activity), false)
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(view)

        val surfaceBase = activity.colorFromAttribute(R.attr.primaryGrayBackground)
        val cornerRadius = 24.toPx.toFloat()
        val sheetBg = GradientDrawable().apply {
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
        view.background = sheetBg
        (view.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
        dialog.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setDimAmount(0.55f)
        }

        val scanningBar = view.findViewById<ProgressBar>(R.id.cast_picker_scanning)
        val refreshBtn = view.findViewById<ImageButton>(R.id.cast_picker_refresh)
        val connectedCard = view.findViewById<View>(R.id.cast_picker_connected_card)
        val connectedName = view.findViewById<TextView>(R.id.cast_picker_connected_name)
        val connectedMode = view.findViewById<TextView>(R.id.cast_picker_connected_mode)
        val openRemoteBtn = view.findViewById<MaterialButton>(R.id.cast_picker_open_remote)
        val disconnectBtn = view.findViewById<MaterialButton>(R.id.cast_picker_disconnect)
        val browserBtn = view.findViewById<MaterialButton>(R.id.cast_picker_browser)
        val recycler = view.findViewById<RecyclerView>(R.id.cast_picker_list)
        val emptyText = view.findViewById<TextView>(R.id.cast_picker_empty)
        val tipText = view.findViewById<TextView>(R.id.cast_picker_tip)

        val adapter = DeviceAdapter { device ->
            TvCastManager.connectDevice(activity, device)
            dialog.dismissSafe(activity)
            onDeviceSelected?.invoke(device)
        }

        recycler.layoutManager = LinearLayoutManager(activity)
        recycler.adapter = adapter

        refreshBtn.setOnClickListener {
            TvCastManager.scanDevices(activity)
        }

        openRemoteBtn.setOnClickListener {
            dialog.dismissSafe(activity)
            if (TvCastManager.isDlnaConnected()) {
                TvCastManager.launchControllerActivity(activity)
            } else {
                activity.startActivity(
                    android.content.Intent(activity, com.lagradost.cloudstream3.ui.ControllerActivity::class.java)
                )
            }
        }

        disconnectBtn.setOnClickListener {
            TvCastManager.stopAndDisconnect(activity)
            dialog.dismissSafe(activity)
        }

        // A TV with no DLNA/Chromecast can still open the LAN page in its own browser, so the
        // caller supplies the stream registration; without one the row stays hidden.
        browserBtn.isVisible = onBrowserPlay != null
        browserBtn.setOnClickListener {
            val open = onBrowserPlay ?: return@setOnClickListener
            dialog.dismissSafe(activity)
            open()
        }

        val job = lifecycleOwner.lifecycleScope.launch {
            TvCastManager.state.collectLatest { ui ->
                scanningBar.isVisible = ui.isScanning
                refreshBtn.isEnabled = !ui.isScanning

                val connectedNameStr = TvCastManager.getConnectedDeviceName(activity)
                if (connectedNameStr != null) {
                    connectedCard.isVisible = true
                    connectedName.text = activity.getString(R.string.cast_connected_to, connectedNameStr)
                    connectedMode.text = if (ui.isDlnaConnected) {
                        "DLNA • Native TV Player"
                    } else {
                        "Google Cast • Built-in"
                    }
                    openRemoteBtn.isVisible = ui.isMediaLoaded || !ui.isDlnaConnected
                } else {
                    connectedCard.isVisible = false
                }

                adapter.submit(
                    ui.discoveredDevices.sortedBy { it is TvCastManager.TvDevice.Dlna },
                    TvCastManager.getActiveDeviceId(activity)
                )
                emptyText.isVisible = !ui.isScanning && ui.discoveredDevices.isEmpty()

                val hasDlna = ui.discoveredDevices.any { it is TvCastManager.TvDevice.Dlna }
                tipText.isVisible = !hasDlna
            }
        }

        dialog.setOnDismissListener {
            job.cancel()
            // Cancel the in-flight SSDP/NSD scan too; a dismissed sheet must not keep scanning.
            TvCastManager.stopScan(activity)
        }

        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()

        TvCastManager.scanDevices(activity)
    }

    private class DeviceAdapter(
        private val onClick: (TvCastManager.TvDevice) -> Unit,
    ) : RecyclerView.Adapter<DeviceAdapter.DeviceVH>() {
        private var items: List<TvCastManager.TvDevice> = emptyList()
        private var activeId: String? = null

        fun submit(newItems: List<TvCastManager.TvDevice>, currentActiveId: String?) {
            val previousIds = items.map { it.id }
            val newIds = newItems.map { it.id }
            items = newItems
            activeId = currentActiveId
            if (previousIds == newIds) {
                notifyItemRangeChanged(0, newItems.size)
            } else {
                notifyItemRangeRemoved(0, previousIds.size)
                notifyItemRangeInserted(0, newIds.size)
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceVH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_tv_cast_device, parent, false)
            return DeviceVH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: DeviceVH, position: Int) {
            holder.bind(items[position], items[position].id == activeId, onClick)
        }

        class DeviceVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val card: MaterialCardView? = itemView as? MaterialCardView
            private val icon: ImageView = itemView.findViewById(R.id.cast_device_icon)
            private val name: TextView = itemView.findViewById(R.id.cast_device_name)
            private val subtitle: TextView = itemView.findViewById(R.id.cast_device_subtitle)
            private val check: ImageView = itemView.findViewById(R.id.cast_device_active_check)

            fun bind(
                item: TvCastManager.TvDevice,
                isActive: Boolean,
                onClick: (TvCastManager.TvDevice) -> Unit,
            ) {
                name.text = item.name
                subtitle.text = item.subtitle
                check.isVisible = isActive
                val ctx = itemView.context
                val primary = ctx.colorFromAttribute(R.attr.colorPrimary)
                val defaultIconTint = ctx.colorFromAttribute(R.attr.textColor)
                if (isActive) {
                    card?.strokeColor = primary
                    card?.strokeWidth = 2.toPx
                    card?.setCardBackgroundColor(ColorUtils.setAlphaComponent(primary, 32))
                    icon.setColorFilter(primary)
                } else {
                    card?.strokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 34)
                    card?.strokeWidth = 1.toPx
                    card?.setCardBackgroundColor(ColorUtils.setAlphaComponent(Color.WHITE, 18))
                    icon.setColorFilter(defaultIconTint)
                }
                icon.setImageResource(
                    if (item is TvCastManager.TvDevice.Dlna) R.drawable.ic_baseline_tv_24
                    else R.drawable.ic_cast_24
                )
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }
}
