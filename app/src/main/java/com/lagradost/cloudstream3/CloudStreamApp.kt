package com.lagradost.cloudstream3

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.lagradost.api.setContext
import com.lagradost.cloudstream3.cloudsync.CloudSyncScheduler
import com.lagradost.cloudstream3.cloudsync.CloudSyncSettings
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.openBrowser
import com.lagradost.cloudstream3.utils.AppDebug
import com.lagradost.cloudstream3.utils.DataStore.getAllInFolder
import com.lagradost.cloudstream3.utils.DataStore.getAllInFolderEntries
import com.lagradost.cloudstream3.utils.DataStore.getKey
import com.lagradost.cloudstream3.utils.DataStore.getKeys
import com.lagradost.cloudstream3.utils.DataStore.removeKey
import com.lagradost.cloudstream3.utils.DataStore.removeKeyForResult
import com.lagradost.cloudstream3.utils.DataStore.removeKeys
import com.lagradost.cloudstream3.utils.DataStore.setKey
import com.lagradost.cloudstream3.utils.DataStore.setKeyForResult
import com.lagradost.cloudstream3.utils.ImageLoader.buildImageLoader
import java.io.File
import java.io.PrintStream
import java.lang.ref.WeakReference
import kotlin.concurrent.thread
import kotlin.system.exitProcess

class ExceptionHandler(
    val errorFile: File,
    private val defaultHandler: Thread.UncaughtExceptionHandler? = null,
    val onError: (() -> Boolean)
) : Thread.UncaughtExceptionHandler {
    private val handlingCrash = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun uncaughtException(thread: Thread, error: Throwable) {
        if (!handlingCrash.compareAndSet(false, true)) {
            return
        }
        try {
            val threadId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                thread.threadId()
            } else {
                @Suppress("DEPRECATION")
                thread.id
            }

            errorFile.parentFile?.mkdirs()
            PrintStream(errorFile).use { ps ->
                ps.println("Currently loading extension: ${PluginManager.currentlyLoading ?: "none"}")
                ps.println("Fatal exception on thread ${thread.name} ($threadId)")
                error.printStackTrace(ps)
            }
        } catch (_: Throwable) {
        }
        val restarted = try {
            onError()
        } catch (_: Exception) {
            false
        }
        if (!restarted && defaultHandler != null && defaultHandler !== this) {
            defaultHandler.uncaughtException(thread, error)
            return
        }
        exitProcess(1)
    }
}

class CloudStreamApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        context = this
        // If we want to initialize Coil as early as possible, maybe when
        // loading an image or GIF in a splash screen activity.
        // buildImageLoader(applicationContext)

        val ctx = this
        val priorHandler = Thread.getDefaultUncaughtExceptionHandler()
        ExceptionHandler(filesDir.resolve("last_error"), priorHandler) {
            val lastCrashFile = ctx.filesDir.resolve("last_crash_timestamp")
            val now = System.currentTimeMillis()
            val prevTime = try { lastCrashFile.readText().trim().toLongOrNull() ?: 0L } catch (_: Exception) { 0L }
            val isCrashLoop = (now - prevTime) < 5000L
            try { lastCrashFile.writeText(now.toString()) } catch (_: Exception) {}

            var launched = false
            if (!isCrashLoop) {
                val launchIntent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
                launchIntent?.component?.let { comp ->
                    ctx.startActivity(Intent.makeRestartActivityTask(comp))
                    launched = true
                }
            }
            launched
        }.also {
            exceptionHandler = it
            Thread.setDefaultUncaughtExceptionHandler(it)
        }

        AppDebug.isDebug = BuildConfig.DEBUG

        // Periodic sync is opt-in; this only touches WorkManager when the user enabled it.
        if (CloudSyncSettings.isEnabled(this)) {
            CloudSyncScheduler.ensureScheduled(this)
        }
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        context = base
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        // Coil module will be initialized globally when first loadImage() is invoked.
        return buildImageLoader(applicationContext)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            try {
                SingletonImageLoader.get(this).memoryCache?.clear()
            } catch (_: Throwable) {}
        }
    }

    companion object {
        var exceptionHandler: ExceptionHandler? = null

        /** Use to get Activity from Context. */
        tailrec fun Context.getActivity(): Activity? {
            return when (this) {
                is Activity -> this
                is ContextWrapper -> baseContext.getActivity()
                else -> null
            }
        }

        private var _context: WeakReference<Context>? = null
        var context
            get() = _context?.get()
            private set(value) {
                _context = WeakReference(value)
                setContext(value)
            }

        fun <T : Any> getKeyClass(path: String, valueType: Class<T>): T? {
            return context?.getKey(path, valueType)
        }

        fun <T : Any> setKeyClass(path: String, value: T) {
            context?.setKey(path, value)
        }

        internal fun <T : Any> setKeyClassForResult(path: String, value: T): Boolean {
            val ctx = context ?: return true
            return ctx.setKeyForResult(path, value)
        }

        internal fun removeKeyForResult(path: String): Boolean {
            val ctx = context ?: return true
            return ctx.removeKeyForResult(path)
        }

        fun removeKeys(folder: String): Int? {
            return context?.removeKeys(folder)
        }

        fun <T> setKey(path: String, value: T) {
            context?.setKey(path, value)
        }

        fun <T> setKey(folder: String, path: String, value: T) {
            context?.setKey(folder, path, value)
        }

        inline fun <reified T : Any> getKey(path: String, defVal: T?): T? {
            return context?.getKey(path, defVal) ?: defVal
        }

        inline fun <reified T : Any> getKey(path: String): T? {
            return context?.getKey(path)
        }

        inline fun <reified T : Any> getKey(folder: String, path: String): T? {
            return context?.getKey(folder, path)
        }

        inline fun <reified T : Any> getKey(folder: String, path: String, defVal: T?): T? {
            return context?.getKey(folder, path, defVal) ?: defVal
        }

        fun getKeys(folder: String): List<String>? {
            return context?.getKeys(folder)
        }

        inline fun <reified T : Any> getAllInFolder(folder: String): List<T> {
            return context?.getAllInFolder<T>(folder) ?: emptyList()
        }

        inline fun <reified T : Any> getAllInFolderEntries(folder: String): Map<String, T> {
            return context?.getAllInFolderEntries<T>(folder) ?: emptyMap()
        }

        fun removeKey(folder: String, path: String) {
            context?.removeKey(folder, path)
        }

        fun removeKey(path: String) {
            context?.removeKey(path)
        }

        /** If fallbackWebView is true and a fragment is supplied then it will open a WebView with the URL if the browser fails. */
        fun openBrowser(url: String, fallbackWebView: Boolean = false, fragment: Fragment? = null) {
            context?.openBrowser(url, fallbackWebView, fragment)
        }

        /** Will fall back to WebView if in TV or emulator layout. */
        fun openBrowser(url: String, activity: Activity?) {
            openBrowser(
                url,
                isLayout(TV or EMULATOR),
                (activity as? FragmentActivity)?.supportFragmentManager?.fragments?.lastOrNull()
            )
        }
    }
}
