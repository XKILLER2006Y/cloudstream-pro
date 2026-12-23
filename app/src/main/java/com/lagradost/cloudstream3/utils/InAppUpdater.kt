package com.lagradost.cloudstream3.utils

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager.NameNotFoundException
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.services.PackageInstallerService
import com.lagradost.cloudstream3.ui.settings.ApkUpdater
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.GitInfo.currentCommitHash
import com.lagradost.cloudstream4.viewmodels.DigestPair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object InAppUpdater {
    private const val GITHUB_USER_NAME = "XKILLER2006Y"
    private const val GITHUB_REPO = "cloudstream-pro"

    private const val PRERELEASE_PACKAGE_NAME = "com.lagradost.cloudstream3.prerelease"
    private const val LOG_TAG = "InAppUpdater"
    private val RELEASE_VERSION_REGEX = Regex("""(.*?((\d+)\.(\d+)\.(\d+))\.apk)$""")
    private val LOCAL_VERSION_REGEX = Regex("""(.*?((\d+)\.(\d+)\.(\d+)).*)""")
    private val CHANGELOG_LINK_REGEX = Regex("\\[(.*?)]\\((.*?)\\)")

    private fun selectStableAsset(assets: List<GithubAsset>): GithubAsset? {
        val apkAssets = assets.filter {
            it.contentType == "application/vnd.android.package-archive" ||
                it.name.endsWith(".apk", ignoreCase = true)
        }
        return apkAssets.firstOrNull {
            !it.name.contains("prerelease", ignoreCase = true) &&
                RELEASE_VERSION_REGEX.containsMatchIn(it.name)
        }
            ?: apkAssets.firstOrNull { !it.name.contains("prerelease", ignoreCase = true) }
            ?: apkAssets.firstOrNull()
    }

    @Serializable
    internal data class GithubAsset(
        @JsonProperty("name") @SerialName("name") val name: String,
        @JsonProperty("size") @SerialName("size") val size: Int, // Size in bytes
        @JsonProperty("browser_download_url") @SerialName("browser_download_url") val browserDownloadUrl: String,
        @JsonProperty("content_type") @SerialName("content_type") val contentType: String, // application/vnd.android.package-archive
        @JsonProperty("digest") @SerialName("digest") val digest: String? = null, // sha256:..., may be null
    )

    @Serializable
    internal data class GithubRelease(
        @JsonProperty("tag_name") @SerialName("tag_name") val tagName: String, // Version code
        @JsonProperty("body") @SerialName("body") val body: String, // Description
        @JsonProperty("assets") @SerialName("assets") val assets: List<GithubAsset>,
        @JsonProperty("target_commitish") @SerialName("target_commitish") val targetCommitish: String, // Branch
        @JsonProperty("prerelease") @SerialName("prerelease") val prerelease: Boolean,
        @JsonProperty("node_id") @SerialName("node_id") val nodeId: String,
        @JsonProperty("created_at") @SerialName("created_at") val createdAt: String? = null,
        @JsonProperty("published_at") @SerialName("published_at") val publishedAt: String? = null,
    )

    @Serializable
    private data class GithubObject(
        @JsonProperty("sha") @SerialName("sha") val sha: String, // SHA-256 hash
        @JsonProperty("type") @SerialName("type") val type: String,
        @JsonProperty("url") @SerialName("url") val url: String,
    )

    @Serializable
    private data class GithubTag(
        @JsonProperty("object") @SerialName("object") val githubObject: GithubObject,
    )

    private fun GithubRelease.effectiveTimestamp(): String =
        publishedAt?.takeIf { it.isNotBlank() }
            ?: createdAt?.takeIf { it.isNotBlank() }
            ?: ""

    internal fun selectPreRelease(releases: List<GithubRelease>): GithubRelease? =
        releases.withIndex()
            .filter { (_, rel) -> rel.prerelease || rel.tagName == "pre-release" }
            .maxWithOrNull(
                compareBy<IndexedValue<GithubRelease>>(
                    { it.value.effectiveTimestamp() },
                    { -it.index },
                )
            )?.value

    @Serializable
    private data class Update(
        @JsonProperty("shouldUpdate") @SerialName("shouldUpdate") val shouldUpdate: Boolean,
        @JsonProperty("updateURL") @SerialName("updateURL") val updateURL: String?,
        @JsonProperty("updateVersion") @SerialName("updateVersion") val updateVersion: String?,
        @JsonProperty("changelog") @SerialName("changelog") val changelog: String?,
        @JsonProperty("updateNodeId") @SerialName("updateNodeId") val updateNodeId: String?,
        @JsonProperty("updateDigest") @SerialName("updateDigest") val updateDigest: String? = null,
    )

    private suspend fun Activity.getAppUpdate(installPrerelease: Boolean): Update {
        return try {
            when {
                // No updates on debug version
                BuildConfig.DEBUG -> Update(false, null, null, null, null)
                BuildConfig.FLAVOR == "prerelease" || installPrerelease -> getPreReleaseUpdate()
                else -> getReleaseUpdate()
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(LOG_TAG, Log.getStackTraceString(e))
            Update(false, null, null, null, null)
        }
    }

    private suspend fun Activity.getReleaseUpdate(): Update {
        val url = "https://api.github.com/repos/$GITHUB_USER_NAME/$GITHUB_REPO/releases"
        val headers = mapOf("Accept" to "application/vnd.github.v3+json")
        val req = app.get(url, headers = headers)
        if (!req.isSuccessful) {
            req.okhttpResponse.close()
            return Update(false, null, null, null, null)
        }
        val response = tryParseJson<Array<GithubRelease>>(req.text)?.toList()
            ?: return Update(false, null, null, null, null)

        val foundList = response.filter { rel ->
            !rel.prerelease
        }.sortedWith(compareBy { release ->
            selectStableAsset(release.assets)?.name?.let { assetName ->
                RELEASE_VERSION_REGEX.find(assetName)?.groupValues?.let {
                    (it.getOrNull(3)?.toIntOrNull() ?: 0) * 100_000_000 +
                    (it.getOrNull(4)?.toIntOrNull() ?: 0) * 10_000 +
                    (it.getOrNull(5)?.toIntOrNull() ?: 0)
                }
            }
        }).toList()

        val found = foundList.lastOrNull()
        val foundAsset = found?.assets?.let(::selectStableAsset)
        val foundVersion = foundAsset?.name?.let { RELEASE_VERSION_REGEX.find(it) }

        if (foundVersion == null) {
            return Update(false, null, null, null, null)
        }

        val currentVersion = packageName?.let {
            packageManager.getPackageInfo(it, 0)
        }

        val shouldUpdate = if (foundAsset.browserDownloadUrl.isBlank()) {
            false
        } else {
            val localScore = currentVersion?.versionName?.let { versionName ->
                LOCAL_VERSION_REGEX.find(versionName)?.groupValues?.let {
                    (it.getOrNull(3)?.toIntOrNull() ?: 0) * 100_000_000 +
                    (it.getOrNull(4)?.toIntOrNull() ?: 0) * 10_000 +
                    (it.getOrNull(5)?.toIntOrNull() ?: 0)
                }
            }
            val remoteScore = foundVersion.groupValues.let {
                (it.getOrNull(3)?.toIntOrNull() ?: 0) * 100_000_000 +
                (it.getOrNull(4)?.toIntOrNull() ?: 0) * 10_000 +
                (it.getOrNull(5)?.toIntOrNull() ?: 0)
            }
            if (localScore != null) {
                localScore < remoteScore
            } else false
        }

        return Update(
            shouldUpdate,
            foundAsset.browserDownloadUrl,
            foundVersion.groupValues.getOrNull(2) ?: "",
            found.body,
            found.nodeId,
            foundAsset.digest,
        )
    }

    private suspend fun Activity.getPreReleaseUpdate(): Update {
        val tagUrl =
            "https://api.github.com/repos/$GITHUB_USER_NAME/$GITHUB_REPO/git/ref/tags/pre-release"
        val releaseUrl = "https://api.github.com/repos/$GITHUB_USER_NAME/$GITHUB_REPO/releases"
        val headers = mapOf("Accept" to "application/vnd.github.v3+json")
        val req = app.get(releaseUrl, headers = headers)
        if (!req.isSuccessful) {
            req.okhttpResponse.close()
            return Update(false, null, null, null, null)
        }
        val response = tryParseJson<Array<GithubRelease>>(req.text)?.toList()
            ?: return Update(false, null, null, null, null)

        val found = selectPreRelease(response)
            ?: return Update(false, null, null, null, null)

        val preAssets = found.assets.filter {
            it.contentType == "application/vnd.android.package-archive" ||
                it.name.endsWith(".apk", ignoreCase = true)
        }
        val foundAsset = preAssets.firstOrNull { it.name.contains("prerelease", ignoreCase = true) }
            ?: preAssets.firstOrNull()
            ?: return Update(false, null, null, null, null)

        val tagReq = app.get(tagUrl, headers = headers)
        if (!tagReq.isSuccessful) {
            tagReq.okhttpResponse.close()
            return Update(false, null, null, null, null)
        }
        val tagResponse = tryParseJson<GithubTag>(tagReq.text)
            ?: return Update(false, null, null, null, null)
        val updateCommitHash = tagResponse.githubObject.sha.trim().take(7)
        Log.d(LOG_TAG, "Fetched GitHub tag: $updateCommitHash")

        return Update(
            currentCommitHash() != updateCommitHash,
            foundAsset.browserDownloadUrl,
            updateCommitHash,
            found.body,
            found.nodeId,
            foundAsset.digest,
        )
    }

    private val updateLock = Mutex()

    private suspend fun Activity.downloadUpdate(
        url: String,
        expectedPackageName: String = packageName,
        digestHex: String,
    ): Boolean {
        var downloadedFile: File? = null
        try {
            val secureUrl = UpdateVerification.requireHttps(url)
            val expectedDigest = UpdateVerification.parseSha256Hex(digestHex)
            Log.d(LOG_TAG, "Downloading update: $secureUrl")
            val appUpdateName = "CloudStream"
            val appUpdateSuffix = "apk"

            // Delete all old updates
            AppFileLocations.updatesDir(this).listFiles()?.forEach { stale ->
                stale.delete()
            }

            val targetFile = File.createTempFile(
                appUpdateName,
                ".$appUpdateSuffix",
                AppFileLocations.updatesDir(this)
            )
            downloadedFile = targetFile

            updateLock.withLock {
                val response = app.get(secureUrl)
                if (!response.isSuccessful) {
                    response.okhttpResponse.close()
                    targetFile.delete()
                    Log.e(LOG_TAG, "Download update failed with HTTP ${response.code}")
                    return false
                }
                response.body.use { body ->
                    targetFile.outputStream().use { outputStream ->
                        ApkUpdater.transfer(
                            writeStream = outputStream,
                            readStream = body.byteStream(),
                            length = response.size ?: body.contentLength(),
                            downloadProgress = { _, _ -> },
                            digest = DigestPair("sha256", expectedDigest),
                        )
                    }
                }

                // Digest is verified by transfer; package name and signer are
                // checked before the APK is handed to the system installer.
                ApkVerification.requireValidUpdate(this, targetFile, expectedPackageName)

                openApk(this, Uri.fromFile(targetFile))
            }

            return true
        } catch (e: CancellationException) {
            downloadedFile?.delete()
            throw e
        } catch (e: Exception) {
            downloadedFile?.delete()
            logError(e)
            return false
        }
    }

    private fun openApk(context: Context, uri: Uri) = safe {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri()
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(settingsIntent)
            return@safe
        }
        val path = uri.path ?: return@safe
        val contentUri = FileProvider.getUriForFile(
            context, BuildConfig.APPLICATION_ID + ".provider", File(path)
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            data = contentUri
        }
        context.startActivity(installIntent)
    }

    fun Activity.installPreReleaseIfNeeded() = ioSafe {
        val isInstalled = try {
            packageManager.getPackageInfo(PRERELEASE_PACKAGE_NAME, 0)
            true
        } catch (_: NameNotFoundException) {
            false
        }

        if (isInstalled) {
            showToast(R.string.prerelease_already_installed)
        } else if (!runAutoUpdate(checkAutoUpdate = false, installPrerelease = true)) {
            showToast(R.string.prerelease_install_failed)
        }
    }

    /**
     * @param checkAutoUpdate if the update check was launched automatically
     * @param installPrerelease if we want to install the pre-release version
     */
    suspend fun Activity.runAutoUpdate(
        checkAutoUpdate: Boolean = true, installPrerelease: Boolean = false
    ): Boolean {
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(this)
        val autoUpdateEnabled =
            settingsManager.getBoolean(getString(R.string.auto_update_key), false)
        if (checkAutoUpdate && !autoUpdateEnabled) {
            return false
        }

        val update = getAppUpdate(installPrerelease)
        if (!update.shouldUpdate || update.updateURL == null) {
            return false
        }
        val updateDigest = update.updateDigest?.takeIf { it.isNotBlank() }
        if (updateDigest == null) {
            // Fail closed: without a digest an updater cannot distinguish the
            // signed release from a tampered download.
            Log.e(LOG_TAG, "Refusing update without a verification digest")
            return false
        }

        // Check if update should be skipped
        val updateNodeId = settingsManager.getString(
            getString(R.string.skip_update_key), ""
        )

        // Skips the update if its an automatic update and the update is skipped
        // This allows updating manually
        if (update.updateNodeId.equals(updateNodeId) && checkAutoUpdate) {
            return false
        }

        // Resolve MIUI off the main thread before showing the dialog; the installer
        // preference is read when the user confirms and must not spawn getprop on the UI thread.
        val isMiUiDevice = if (settingsManager.getInt(
                getString(R.string.apk_installer_key), -1
            ) == -1
        ) {
            withContext(Dispatchers.IO) { MiUiDetector.isMiUi() }
        } else {
            false
        }

        runOnUiThread {
            safe {
                val currentVersion = packageName?.let {
                    packageManager.getPackageInfo(it, 0)
                }

                val builder = AlertDialog.Builder(this, R.style.AlertDialogCustom)
                builder.setTitle(
                    getString(R.string.new_update_format).format(
                        currentVersion?.versionName, update.updateVersion
                    )
                )

                val sanitizedChangelog = update.changelog?.replace(CHANGELOG_LINK_REGEX) { matchResult ->
                    matchResult.groupValues[1]
                } // Sanitized because it looks cluttered

                builder.setMessage(sanitizedChangelog)
                builder.apply {
                    setPositiveButton(R.string.update) { _, _ ->
                        // Forcefully start any delayed installations
                        if (ApkInstaller.delayedInstaller?.startInstallation() == true) return@setPositiveButton

                        showToast(R.string.download_started, Toast.LENGTH_LONG)

                        // Check if the setting hasn't been changed
                        if (settingsManager.getInt(
                                getString(R.string.apk_installer_key), -1
                            ) == -1
                        ) {
                            // Set to legacy installer if using MIUI
                            if (isMiUiDevice) {
                                settingsManager.edit {
                                    putInt(getString(R.string.apk_installer_key), 1)
                                }
                            }
                        }

                        val currentInstaller = settingsManager.getInt(
                            getString(R.string.apk_installer_key), 1
                        )
                        val expectedPackageName =
                            if (installPrerelease) PRERELEASE_PACKAGE_NAME else packageName

                        when (currentInstaller) {
                            // New method
                            0 -> {
                                val intent = PackageInstallerService.Companion.getIntent(
                                    this@runAutoUpdate,
                                    update.updateURL,
                                    updateDigest,
                                    expectedPackageName,
                                )
                                try {
                                    ContextCompat.startForegroundService(
                                        this@runAutoUpdate, intent
                                    )
                                } catch (e: Exception) {
                                    logError(e)
                                    ioSafe {
                                        if (!downloadUpdate(
                                                update.updateURL,
                                                expectedPackageName,
                                                updateDigest,
                                            )
                                        ) {
                                            runOnUiThread {
                                                showToast(
                                                    R.string.download_failed, Toast.LENGTH_LONG
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            // Legacy
                            1 -> {
                                ioSafe {
                                    if (!downloadUpdate(
                                            update.updateURL,
                                            expectedPackageName,
                                            updateDigest,
                                        )
                                    ) {
                                        runOnUiThread {
                                            showToast(
                                                R.string.download_failed, Toast.LENGTH_LONG
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    setNegativeButton(R.string.cancel) { _, _ -> }

                    if (checkAutoUpdate) {
                        setNeutralButton(R.string.skip_update) { _, _ ->
                            settingsManager.edit {
                                putString(
                                    getString(R.string.skip_update_key), update.updateNodeId ?: ""
                                )
                            }
                        }
                    }
                }
                builder.show().setDefaultFocus(DialogInterface.BUTTON_POSITIVE)
            }
        }
        return true
    }
}
