package com.lagradost.cloudstream3.cast

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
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
        onDeviceSelected: ((TvCastManager.TvDevice) -> Unit)? = null,
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_tv_cast_picker, null)
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(view)

        val scanningBar = view.findViewById<ProgressBar>(R.id.cast_picker_scanning)
        val refreshBtn = view.findViewById<ImageButton>(R.id.cast_picker_refresh)
        val connectedCard = view.findViewById<View>(R.id.cast_picker_connected_card)
        val connectedName = view.findViewById<TextView>(R.id.cast_picker_connected_name)
        val connectedMode = view.findViewById<TextView>(R.id.cast_picker_connected_mode)
        val openRemoteBtn = view.findViewById<MaterialButton>(R.id.cast_picker_open_remote)
        val disconnectBtn = view.findViewById<MaterialButton>(R.id.cast_picker_disconnect)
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

                adapter.submit(ui.discoveredDevices, ui.activeDevice?.id)
                emptyText.isVisible = !ui.isScanning && ui.discoveredDevices.isEmpty()

                val hasDlna = ui.discoveredDevices.any { it is TvCastManager.TvDevice.Dlna }
                tipText.isVisible = !hasDlna
            }
        }

        dialog.setOnDismissListener {
            job.cancel()
            TvCastManager.stopCastRouteScan(activity)
        }

        dialog.show()

        TvCastManager.scanDevices(activity)
    }

    private class DeviceAdapter(
        private val onClick: (TvCastManager.TvDevice) -> Unit,
    ) : RecyclerView.Adapter<DeviceAdapter.DeviceVH>() {
        private var items: List<TvCastManager.TvDevice> = emptyList()
        private var activeId: String? = null

        fun submit(newItems: List<TvCastManager.TvDevice>, currentActiveId: String?) {
            items = newItems
            activeId = currentActiveId
            notifyDataSetChanged()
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
                icon.setImageResource(
                    if (item is TvCastManager.TvDevice.Dlna) R.drawable.ic_baseline_tv_24
                    else R.drawable.ic_cast_24
                )
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }
}
