package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.services.PackageInstallerService
import com.lagradost.cloudstream3.utils.Coroutines.main
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.InputStream

const val INSTALL_ACTION = "ApkInstaller.INSTALL_ACTION"

class ApkInstaller(private val service: PackageInstallerService) {

    companion object {
        /**
         * Used for postponed installations
         **/
        var delayedInstaller: DelayedInstaller? = null
        private const val TAG = "ApkInstaller"

        /** Closes the pending session if it is owned by [owner] (or any owner when null). */
        fun closeDelayedInstaller(owner: Any? = null) {
            val current = delayedInstaller ?: return
            if (owner != null && current.owner !== owner) return
            current.close()
        }

        /** Releases a pending session only once its lifecycle timeout has elapsed. */
        fun releaseExpiredDelayedInstaller(owner: Any? = null) {
            val current = delayedInstaller ?: return
            if (owner != null && current.owner !== owner) return
            if (current.isExpired()) current.close()
        }

        private val expiryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Closes an abandoned session even if no service survives to clean it up. */
        private fun scheduleExpiry(installer: DelayedInstaller) {
            expiryScope.launch {
                delay(DelayedInstallLifetime.DEFAULT_MAX_AGE_MS)
                if (delayedInstaller === installer) installer.close()
            }
        }
    }

    private var isReceiverRegistered = false

    class DelayedInstaller(
        private val session: PackageInstaller.Session,
        private val intent: IntentSender,
        val owner: Any? = null,
        private val lifetime: DelayedInstallLifetime? = null,
    ) {
        fun startInstallation(): Boolean {
            // An abandoned session must not be committed minutes later.
            if (lifetime?.isExpired() == true) {
                close()
                return false
            }
            return try {
                session.commit(intent)
                true
            } catch (e: Exception) {
                logError(e)
                false
            } finally {
                close()
            }
        }

        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
            lifetime?.isExpired(nowMs) == true

        fun close() {
            try {
                session.close()
            } catch (_: Exception) {}
            if (delayedInstaller === this) {
                delayedInstaller = null
            }
        }
    }

    private val packageInstaller = service.packageManager.packageInstaller

    enum class InstallProgressStatus {
        Preparing,
        Downloading,
        Installing,
        Failed,
    }

    private val installActionReceiver = object : BroadcastReceiver() {
        @SuppressLint("UnsafeIntentLaunch")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(
                PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE
            )) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val userAction = intent.getSafeParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (userAction != null) {
                        try {
                            userAction.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(userAction)
                        } catch (t: Throwable) {
                            logError(t)
                        }
                    }
                }
            }
        }
    }

    fun installApk(
        context: Context,
        inputStream: InputStream,
        size: Long,
        installProgress: (bytesRead: Int) -> Unit,
        installProgressStatus: (InstallProgressStatus) -> Unit
    ) {
        installProgressStatus.invoke(InstallProgressStatus.Preparing)
        var activeSession: Int? = null
        var session: PackageInstaller.Session? = null

        try {
            val installParams =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                installParams.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            if (size > 0) {
                installParams.setSize(size)
            }

            activeSession = packageInstaller.createSession(installParams)
            val openedSession = packageInstaller.openSession(activeSession)
            session = openedSession
            installProgressStatus.invoke(InstallProgressStatus.Downloading)

            inputStream.use { stream ->
                openedSession.openWrite(context.packageName, 0, size)
                    .use { outputStream ->
                        val buffer = ByteArray(4 * 1024)
                        var bytesRead = stream.read(buffer)

                        while (bytesRead >= 0) {
                            outputStream.write(buffer, 0, bytesRead)
                            installProgress.invoke(bytesRead)
                            bytesRead = stream.read(buffer)
                        }

                        openedSession.fsync(outputStream)
                    }
            }

            // Explicit intent ensures delivery across Android 12 through Android 15+
            val installIntent = Intent(service, com.lagradost.cloudstream3.receivers.PackageInstallerStatusReceiver::class.java)
                .setAction(INSTALL_ACTION)

            // PackageInstaller session commits require FLAG_MUTABLE on API 31+ so the system can fill in EXTRA_STATUS
            val installFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val intentSender = PendingIntent.getBroadcast(
                service, activeSession, installIntent, installFlags
            ).intentSender

            // Use delayed installations on android 13 and only if "allow from unknown sources" is enabled
            // if the app lacks installation permission it cannot ask for the permission when it's closed.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                context.packageManager.canRequestPackageInstalls()
            ) {
                // Save for later installation since it's more jarring to have the app exit abruptly
                delayedInstaller?.close()
                delayedInstaller = DelayedInstaller(
                    session = openedSession,
                    intent = intentSender,
                    owner = service,
                    lifetime = DelayedInstallLifetime(service),
                )
                delayedInstaller?.let(::scheduleExpiry)
                main {
                    // Use real toast since it should show even if app is exited
                    Toast.makeText(context, R.string.delayed_update_notice, Toast.LENGTH_LONG)
                        .show()
                }
            } else {
                installProgressStatus.invoke(InstallProgressStatus.Installing)
                openedSession.commit(intentSender)
                try {
                    openedSession.close()
                } catch (_: Exception) {}
                session = null
            }
        } catch (e: Exception) {
            logError(e)

            try {
                session?.close()
            } catch (_: Exception) {}
            unregisterInstallActionReceiver()
            installProgressStatus.invoke(InstallProgressStatus.Failed)

            activeSession?.let { sessionId ->
                packageInstaller.abandonSession(sessionId)
            }
        }
    }

    init {
        // Might be dangerous
        registerInstallActionReceiver()
    }

    private fun registerInstallActionReceiver() {
        if (!isReceiverRegistered) {
            val intentFilter = IntentFilter().apply {
                addAction(INSTALL_ACTION)
            }
            Log.d(TAG, "Registering install action event receiver")
            val appContext = context
            if (appContext != null) {
                appContext.registerBroadcastReceiver(
                    installActionReceiver,
                    intentFilter,
                    "${appContext.packageName}.permission.RECEIVE_INSTALL_STATUS",
                )
                isReceiverRegistered = true
            }
        }
    }

    fun unregisterInstallActionReceiver() {
        if (isReceiverRegistered) {
            Log.d(TAG, "Unregistering install action event receiver")
            try {
                context?.unregisterReceiver(installActionReceiver)
            } catch (e: Exception) {
                logError(e)
            }
            isReceiverRegistered = false
        }
    }
}
