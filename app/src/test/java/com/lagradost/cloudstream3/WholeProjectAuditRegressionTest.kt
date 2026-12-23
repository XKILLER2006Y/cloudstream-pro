package com.lagradost.cloudstream3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source-level regression checks for the whole-project audit fixes that live in
 * Android UI/services or build/CI configuration, where plain JVM tests cannot
 * instantiate the Android runtime.
 */
class WholeProjectAuditRegressionTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun read(relativePath: String): String {
        val file = resolveProjectFile(relativePath)
        assertTrue("Expected project file to exist: $relativePath (resolved $file)", file.exists())
        return file.readText().replace("\r\n", "\n")
    }

    @Test
    fun accountSelectionLocksAndExportHardening_verified() {
        val activity = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountSelectActivity2.kt"
        )
        assertTrue(activity.contains("private const val INTERNAL_LAUNCH_TOKEN"))
        assertTrue(activity.contains("pendingInternalTokens = ConcurrentHashMap.newKeySet<String>()"))
        assertTrue(activity.contains("fun internalLaunchArgs(editingFromMain: Boolean = false): Bundle"))
        assertTrue(activity.contains("private fun consumeInternalLaunch(intent: Intent?): Boolean"))
        assertTrue(activity.contains("val isInternalLaunch = consumeInternalLaunch(intent)"))
        assertTrue(activity.contains("val isEditingFromMainActivity = isInternalLaunch &&"))
        assertTrue(activity.contains("val isFromMainActivity = isInternalLaunch"))
        assertFalse(
            "Exported activity must not trust caller-supplied boolean extras without an internal token",
            activity.contains("val isFromMainActivity = intent.getBooleanExtra(IS_FROM_MAIN_ACTIVITY, false)")
        )
        assertFalse(
            "sanitizeIntentForMainActivity must not forward untrusted extras into MainActivity",
            activity.contains("target.putExtras(extras)")
        )

        val accountHelper = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountHelper.kt"
        )
        assertTrue(accountHelper.contains("AccountSelectActivity2.internalLaunchArgs()"))
        assertFalse(accountHelper.contains("putBoolean(AccountSelectActivity2.IS_FROM_MAIN_ACTIVITY, true)"))

        val settings = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsFragmentScreen.kt"
        )
        assertTrue(settings.contains("AccountSelectActivity2.internalLaunchArgs()"))
        assertFalse(settings.contains("putBoolean(\"isFromMainActivity\", true)"))

        val screen = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountScreen.kt"
        )
        assertTrue(screen.contains("DeleteAccountPin,"))
        assertTrue(screen.contains("WaitForDialogType.DeleteAccountPin ->"))
        assertTrue(screen.contains("onSetDialog(WaitForDialogType.DeleteAccountPin)"))
        assertTrue(screen.contains("onSetDialog: (WaitForDialogType) -> Unit = {}"))
        assertTrue(screen.contains("private enum class PendingPinAction"))
        assertTrue(screen.contains("PendingPinAction.Login ->"))
        assertTrue(screen.contains("PendingPinAction.Edit ->"))
        assertEquals(
            "Both edit-button click and long-click must gate locked accounts behind the PIN dialog",
            2,
            Regex("pendingPinAction = PendingPinAction\\.Edit").findAll(screen).count()
        )
        assertTrue(
            "Deleting a locked account must not immediately dispatch DeleteAccount",
            screen.contains(
                "if (account.lockPin == null) {\n" +
                    "                            onAction(AccountAction.DeleteAccount(account.keyIndex))"
            )
        )
    }

    @Test
    fun deepLinkActivityResultAndFcastLifecycle_verified() {
        val main = read(
            "app/src/main/java/com/lagradost/cloudstream3/MainActivity.kt"
        )
        assertTrue(main.contains("if (savedInstanceState == null) {\n            handleAppIntent(intent)\n        }"))
        assertTrue(
            main.contains(
                "override fun onNewIntent(intent: Intent) {\n" +
                    "        super.onNewIntent(intent)\n" +
                    "        setIntent(intent)\n" +
                    "        handleAppIntent(intent)\n" +
                    "    }"
            )
        )
        assertTrue(main.contains("fcastManager?.stop()\n        fcastManager = null"))
        assertTrue(main.contains("fcastManager = FcastManager().also { it.init(this, false) }"))
        assertTrue(main.contains("onBeforeHandle: (() -> Unit)? = null,"))
        assertTrue(
            "Every deep-link action branch must invoke onBeforeHandle before navigating/loading",
            Regex("onBeforeHandle\\?\\.invoke\\(\\)").findAll(main).count() >= 10
        )

        val fcast = read(
            "app/src/main/java/com/lagradost/cloudstream3/actions/temp/fcast/FcastManager.kt"
        )
        assertTrue(fcast.contains("private var initJob: kotlinx.coroutines.Job? = null"))
        assertTrue(fcast.contains("private val lifecycleLock = Any()"))
        assertTrue(fcast.contains("initJob?.cancel()"))
        assertTrue(fcast.contains("if (!isActive) return@ioSafe"))
        assertTrue(fcast.contains("synchronized(lifecycleLock)"))
        assertTrue(fcast.contains("nsdManager?.unregisterService(registrationListenerTcp)"))
        assertTrue(fcast.contains("nsdManager?.stopServiceDiscovery(it)"))
        assertTrue(fcast.contains("nsdManager?.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)"))
        assertTrue(fcast.contains("resolveQueue.clear()"))
        assertTrue(fcast.contains("nsdManager = null"))

        val common = read(
            "app/src/main/java/com/lagradost/cloudstream3/CommonActivity.kt"
        )
        assertFalse(
            "Activity result listener must not early-return before clearing pending action markers",
            common.contains("return@registerForActivityResult")
        )
        val okBranch = common.indexOf("if (result.resultCode == AppCompatActivity.RESULT_OK)")
        val clearClick = common.indexOf("removeKey(\"last_click_action\")")
        val clearOpened = common.indexOf("removeKey(\"last_opened\")")
        assertTrue(okBranch in 0 until clearClick)
        assertTrue(clearClick in 0 until clearOpened)

        val webview = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/WebviewFragment.kt"
        )
        assertFalse(
            "Webview must pop before navigating, not after handleAppIntentUrl returns",
            webview.contains("if (performedAction) {\n                    findNavController().popBackStack()")
        )
        assertTrue(webview.contains("val navController = findNavController()"))
        assertTrue(webview.contains("MainActivity.handleAppIntentUrl(activity, requestUrl, true) {"))
        assertTrue(webview.contains("navController.currentDestination?.id == R.id.navigation_webview"))
        assertTrue(webview.contains("navController.popBackStack()"))
    }

    @Test
    fun pluginDownloadExtensionsCancellationAndDownloadService_verified() {
        val pluginManager = read(
            "app/src/main/java/com/lagradost/cloudstream3/plugins/PluginManager.kt"
        )
        val loadIndex = pluginManager.indexOf("pluginInstance.load()")
        val setDataIndex = pluginManager.indexOf("setPluginData(data.copy(version = version))")
        assertTrue(loadIndex in 0 until setDataIndex)
        assertTrue(pluginManager.contains("} finally {\n            currentlyLoading = null\n        }"))

        val downloadStart = pluginManager.indexOf(
            "suspend fun downloadPlugin(\n" +
                "        context: Context,\n" +
                "        pluginUrl: String,\n" +
                "        pluginHash: String?,\n" +
                "        internalName: String,\n" +
                "        file: File,"
        )
        assertTrue(downloadStart >= 0)
        val downloadSection = pluginManager.substring(downloadStart)
        val fetchIndex = downloadSection.indexOf("downloadPluginToFile(context, pluginUrl, file, pluginHash)")
        val unloadIndex = downloadSection.indexOf("unloadPlugin(file.absolutePath)")
        assertTrue(fetchIndex in 0 until unloadIndex)

        val extensions = read(
            "shared/src/commonMain/kotlin/com/lagradost/cloudstream4/viewmodels/ExtensionsViewModel2.kt"
        )
        assertTrue(extensions.contains("private inline fun <T> runCatchingCancellable(block: () -> T): Result<T>"))
        assertTrue(extensions.contains("catch (e: CancellationException) {\n            throw e\n        }"))
        assertFalse("Cancellation-safe helper must replace raw runCatching calls", extensions.contains("runCatching {"))
        assertTrue(extensions.contains("val ids = updateAllPluginIds"))
        assertTrue(extensions.contains("updatePluginsDispatcher.cancel()"))
        assertTrue(extensions.contains("ids.forEach { downloadDispatcher.cancelOne(it) }"))
        assertTrue(extensions.contains("updateAllPluginIds = plugins.map { it.uuid }.toSet()"))
        assertTrue(extensions.contains("} finally {\n            updateAllPluginIds = emptySet()\n        }"))

        val service = read(
            "app/src/main/java/com/lagradost/cloudstream3/services/DownloadQueueService.kt"
        )
        assertTrue(service.contains("private var wakeLockJob: kotlinx.coroutines.Job? = null"))
        assertTrue(service.contains("WAKE_LOCK_REFRESH_INTERVAL_MS = 5 * 60 * 1000L"))
        assertTrue(service.contains("delay(WAKE_LOCK_REFRESH_INTERVAL_MS)"))
        assertTrue(service.contains("wakeLockJob = ioSafe {"))
        assertTrue(service.contains("wakeLockJob?.cancel()"))
        assertTrue(
            service.contains(
                "val lock = wakeLock ?: return@safe\n" +
                    "            if (lock.isHeld) {\n" +
                    "                lock.release()\n" +
                    "            }\n" +
                    "            lock.acquire(WAKE_LOCK_TIMEOUT_MS)"
            )
        )
        assertTrue(service.contains("private val pauseRegistry = DownloadPauseRegistry()"))
        assertTrue(service.contains("if (!pauseRegistry.consumeNetworkPauseDispatch(event.first))"))
        assertTrue(service.contains("val automatic = pauseRegistry.consumeAutoResumeDispatch(event.first)"))
        assertTrue(service.contains("pauseRegistry.markResumed(event.first, automatic = automatic)"))
        assertTrue(service.contains("pauseRegistry.hasPendingNetworkResume(VideoDownloadManager.downloadStatus)"))
        assertTrue(service.contains("if (!isRunning || !isNetworkConnected) return@ioSafe"))
        assertTrue(service.contains("val epoch = pauseRegistry.beginLingeringAutoResumeDispatch(id) ?: continue"))
        assertTrue(service.contains("pauseRegistry.withAutoResumeDispatch(id)"))
        assertTrue(service.contains("pauseRegistry.updateInterventionStatusIfCurrent(id, epoch)"))
        assertTrue(service.contains("pauseRegistry.updateUserPauseStatusIfCurrent(id, userPauseEpoch)"))
        val networkLost = service.indexOf("private fun handleNetworkLost()")
        val autoResume = service.indexOf("private fun triggerAutoResume()")
        assertTrue(networkLost >= 0 && autoResume > networkLost)
        assertTrue(
            service.substring(networkLost, autoResume).contains("autoResumeJob?.cancel()")
        )

        val youtube = read(
            "library/src/jvmCommonMain/kotlin/com/lagradost/cloudstream3/extractors/YoutubeExtractor.jvmCommon.kt"
        )
        assertTrue(youtube.contains("val connection = URL(request.url()).openConnection() as HttpURLConnection"))
        assertTrue(youtube.contains("} finally {\n                    connection.disconnect()\n                }"))
    }

    @Test
    fun buildCiConfigAndDocsHardening_verified() {
        val release = read(".github/workflows/release.yml")
        assertFalse(release.contains("HAS_SIGNING"))
        assertFalse(release.contains("app-prerelease-debug.apk"))
        assertFalse(release.contains("Unsigned Fallback"))
        assertTrue(release.contains("for name in SIGNING_KEYSTORE_BASE64 RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD"))
        assertTrue(release.contains("Refusing to build or publish an unsigned release"))
        assertTrue(release.contains("if [ ! -s \"\${RUNNER_TEMP}/release.jks\" ]"))
        assertTrue(release.contains("if ! printf '%s' \"\$RELEASE_TAG_INPUT\" | grep -Eq '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\$'"))
        assertTrue(release.contains("does not match GITHUB_SHA"))
        assertTrue(release.contains("--target \"\$GITHUB_SHA\""))
        val dryRunGate = "if: \${{ !(github.event_name == 'workflow_dispatch' && inputs.dry_run) }}"
        assertEquals(
            "Artifact upload and the publish job (attestation + release) must skip on dry_run",
            2,
            release.split(dryRunGate).size - 1
        )
        assertTrue(release.substringAfter("\n  publish:").contains(dryRunGate))

        val ci = read(".github/workflows/ci.yml")
        assertTrue(ci.contains("id: abi"))
        assertTrue(ci.contains("id: compile"))
        assertTrue(ci.contains("id: unit-tests"))
        assertTrue(ci.contains("id: lint"))
        assertTrue(ci.contains("id: assemble"))
        assertTrue(ci.contains("ABI_OUTCOME:"))
        assertTrue(ci.contains("steps.abi.outcome"))
        assertTrue(ci.contains("COMPILE_OUTCOME:"))
        assertTrue(ci.contains("steps.compile.outcome"))
        assertTrue(ci.contains("LINT_OUTCOME:"))
        assertTrue(ci.contains("steps.lint.outcome"))
        assertTrue(ci.contains("ASSEMBLE_OUTCOME:"))
        assertTrue(ci.contains("steps.assemble.outcome"))
        assertTrue(ci.contains("outcome_label(lint_outcome)"))
        assertFalse("CI summary must not hardcode 'Verified' for checks that may be skipped/failed", ci.contains("| Verified |"))

        val pages = read(".github/workflows/pages.yml")
        val pagesTopPermissions = pages.substringBefore("jobs:")
        assertTrue(pagesTopPermissions.contains("contents: read"))
        assertFalse(pagesTopPermissions.contains("pages: write"))
        assertFalse(pagesTopPermissions.contains("id-token: write"))
        val deployJob = pages.substringAfter("\n  deploy:")
        assertTrue(deployJob.contains("pages: write"))
        assertTrue(deployJob.contains("id-token: write"))

        val nightly = read(".github/workflows/android-nightly.yml")
        assertFalse(nightly.substringBefore("jobs:").contains("issues: write"))
        val nightlyJob = nightly.substringAfter("jobs:\n  nightly:").substringBefore("\n  report:")
        assertFalse("Nightly device-test steps must not receive issues: write", nightlyJob.contains("issues: write"))
        val reportJob = nightly.substringAfter("\n  report:")
        assertTrue(reportJob.contains("issues: write"))

        val versions = read("gradle/libs.versions.toml")
        val composeBundle = versions.substringAfter("compose = [").substringBefore("]")
            .split(",").map { it.trim().trim('"') }
        assertFalse(composeBundle.contains("compose-ui-tooling"))
        assertTrue(composeBundle.contains("compose-ui-tooling-preview"))
        val sharedGradle = read("shared/build.gradle.kts")
        assertFalse(sharedGradle.contains("compose.ui.tooling"))
        val appGradle = read("app/build.gradle.kts")
        assertTrue(appGradle.contains("debugImplementation(libs.compose.ui.tooling)"))

        val manifest = read("app/src/main/AndroidManifest.xml")
        assertEquals(1, Regex("android:allowBackup=\"false\"").findAll(manifest).count())
        assertEquals(1, Regex("android:fullBackupContent=\"@xml/backup_descriptor\"").findAll(manifest).count())
        assertEquals(1, Regex("android:dataExtractionRules=\"@xml/data_extraction_rules\"").findAll(manifest).count())

        val backup = read("app/src/main/res/xml/backup_descriptor.xml")
        for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
            assertTrue("Full backup must exclude $domain", backup.contains("<exclude domain=\"$domain\" path=\".\" />"))
        }
        val extraction = read("app/src/main/res/xml/data_extraction_rules.xml")
        assertTrue(extraction.contains("<cloud-backup>"))
        assertTrue(extraction.contains("<device-transfer>"))
        for (domain in listOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref")) {
            assertTrue(
                "Extraction rules must exclude $domain from backup and transfer",
                Regex("<exclude domain=\"$domain\" path=\"\\.\" />").findAll(extraction).count() == 2
            )
        }

        val networkSecurity = read("app/src/main/res/xml/network_security_config.xml")
        for (domain in listOf("themoviedb.org", "mydramalist.com", "aniskip.com", "theintrodb.org", "introdb.app")) {
            assertTrue("TLS metadata domain $domain must be pinned", networkSecurity.contains("<domain includeSubdomains=\"true\">$domain</domain>"))
        }

        val contributing = read("CONTRIBUTING.md")
        assertTrue(contributing.contains("`minSdk 24`"))
        assertFalse(contributing.contains("`minSdk 23`"))
        assertTrue(contributing.contains(":library:compileKotlinJvm"))
        assertTrue(contributing.contains(":desktopApp:compileKotlinJvm"))
        assertTrue(contributing.contains(":app:compilePrereleaseDebugAndroidTestKotlin"))
        assertTrue(contributing.contains(":library:jvmTest"))

        val baseline = read("docs/verification-baseline.md")
        assertFalse(baseline.contains("`github/codeql-action@v3` needs no bump"))
        assertTrue(baseline.contains("codeql.yml` uses the pinned"))

        val documentation = read("DOCUMENTATION.md")
        assertFalse(documentation.contains("100% clean, verified, and signed"))
        assertFalse(documentation.contains("signed with release and debug keystores"))
        val buildSection = documentation
            .substringAfter("## 5. Build, Signing & Deployment Instructions")
            .substringBefore("## 6.")
        assertFalse(buildSection.contains("--offline"))
        assertFalse(buildSection.contains("--ks \$keystore --ks-pass pass:android"))
        assertFalse(buildSection.contains("debug.keystore"))
        assertTrue(buildSection.contains(".github/workflows/release.yml"))
        assertTrue(buildSection.contains("RELEASE_STORE_PASSWORD"))
        assertTrue(buildSection.contains("minSdk 24"))
    }
}
