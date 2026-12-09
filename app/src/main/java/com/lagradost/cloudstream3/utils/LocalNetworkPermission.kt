package com.lagradost.cloudstream3.utils

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * Android 17 (API 37) gates local-network access behind a runtime permission once the app targets
 * 37. The cast proxy and DLNA discovery both need it, so it is requested from the user action that
 * starts casting — before the first socket is opened.
 *
 * The permission string is used verbatim instead of `Manifest.permission.ACCESS_LOCAL_NETWORK`
 * so the class still loads on older runtimes, where that field does not exist.
 */
object LocalNetworkPermission {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    private var launcher: ActivityResultLauncher<String>? = null
    private var pending: ((Boolean) -> Unit)? = null

    fun isRequired(deviceSdk: Int, targetSdk: Int): Boolean =
        deviceSdk >= 37 && targetSdk >= 37

    fun isRequiredNow(context: Context): Boolean = isRequired(
        deviceSdk = Build.VERSION.SDK_INT,
        targetSdk = context.applicationInfo.targetSdkVersion,
    )

    fun isGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun register(activity: ComponentActivity) {
        launcher = activity.registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            val callback = pending
            pending = null
            callback?.invoke(granted)
        }
    }

    /**
     * Resolves on the main thread. Returns false when the permission is required but cannot be
     * requested (no registered activity, so casting was started from the background).
     */
    fun ensure(activity: Activity, onResult: (Boolean) -> Unit) {
        if (!isRequiredNow(activity) || isGranted(activity)) {
            onResult(true)
            return
        }
        val request = launcher
        if (request == null) {
            onResult(false)
            return
        }
        pending = onResult
        try {
            request.launch(PERMISSION)
        } catch (_: Exception) {
            pending = null
            onResult(false)
        }
    }
}
