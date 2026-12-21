package com.lagradost.cloudstream3.utils

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Android 17 (API 37) gates local-network access behind a runtime permission once the app targets
 * 37. The cast proxy needs it, so it is requested from the user action that
 * starts casting - before the first socket is opened.
 *
 * The permission string is used verbatim instead of `Manifest.permission.ACCESS_LOCAL_NETWORK`
 * so the class still loads on older runtimes, where that field does not exist.
 */
object LocalNetworkPermission {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    internal val launcherSlot =
        OwnerScopedSlot<Activity, ActivityResultLauncher<String>>()

    fun isRequired(deviceSdk: Int, targetSdk: Int): Boolean =
        deviceSdk >= 37 && targetSdk >= 37

    fun isRequiredNow(context: Context): Boolean = isRequired(
        deviceSdk = Build.VERSION.SDK_INT,
        targetSdk = context.applicationInfo.targetSdkVersion,
    )

    fun isGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun register(activity: ComponentActivity) {
        val launcher = activity.registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            val callback = launcherSlot.consumePending(activity)
            callback?.invoke(granted)
        }
        launcherSlot.bind(activity, launcher)
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                launcherSlot.clearIfOwner(activity)
            }
        })
    }

    /**
     * Resolves on the main thread. Returns false when the permission is required but cannot be
     * requested (no registered activity, so casting was started from the background, or the
     * Activity that registered the launcher is gone).
     */
    fun ensure(activity: Activity, onResult: (Boolean) -> Unit) {
        if (!isRequiredNow(activity) || isGranted(activity)) {
            onResult(true)
            return
        }
        if (activity.isDestroyed || activity.isFinishing) {
            onResult(false)
            return
        }
        val request = launcherSlot.valueFor(activity)
        if (request == null) {
            onResult(false)
            return
        }
        if (!launcherSlot.setPending(activity, onResult)) {
            onResult(false)
            return
        }
        try {
            request.launch(PERMISSION)
        } catch (_: Exception) {
            launcherSlot.clearPending(activity)
            onResult(false)
        }
    }
}
