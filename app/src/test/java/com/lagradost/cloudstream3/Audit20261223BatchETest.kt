package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.actions.temp.fcast.FcastManager
import com.lagradost.cloudstream3.ui.result.ComingSoonUiPolicy
import com.lagradost.cloudstream3.ui.settings.testing.FilterTestResults
import com.lagradost.cloudstream3.ui.settings.testing.ImmutableTestResult
import com.lagradost.cloudstream3.ui.settings.testing.TestLogLevelFilterPolicy
import com.lagradost.cloudstream3.utils.InAppUpdater
import com.lagradost.cloudstream4.state.LogLevel
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.uuid.Uuid

class Audit20261223BatchETest {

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
    fun trailerPlayerForwardsDimensionsToParentBeforeSizing() {
        val trailer = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultTrailerPlayer.kt"
        )
        val superCall = trailer.indexOf("super.playerDimensionsLoaded(width, height)")
        val assignment = trailer.indexOf("playerWidthHeight = width to height")
        assertTrue("ResultTrailerPlayer must call super.playerDimensionsLoaded", superCall >= 0)
        assertTrue("super.playerDimensionsLoaded must run before player sizing", assignment > superCall)

        val phone = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt"
        )
        assertTrue(phone.contains("hasTrailerVideoReady = true"))
        assertTrue(phone.contains("updateTrailerVisibility(showTrailer = true)"))
    }

    @Test
    fun cs3iPlayerUsesSharedCacheFactoryWithoutStaticCacheReference() {
        val player = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt"
        )
        assertFalse("CS3IPlayer must not retain a static SimpleCache", player.contains("private var simpleCache"))
        assertFalse(player.contains("setCache(simpleCache!!)"))
        assertFalse(player.contains("import androidx.media3.datasource.cache.SimpleCache"))
        assertEquals(
            "CS3IPlayer must resolve the current cache from PlayerDataSourceFactory on each creation",
            1,
            Regex(Regex.escape("PlayerDataSourceFactory.getCache(context, simpleCacheSize)")).findAll(player).count()
        )
        assertTrue(player.contains("val activeCache = if (simpleCacheSize > 0L)"))
        assertTrue(player.contains("setCache(activeCache)"))

        val factory = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerDataSourceFactory.kt"
        )
        assertTrue(factory.contains("if (sharedCache != null && sharedCacheSize == cacheSize)"))
        assertTrue(factory.contains("releaseSharedCacheLocked()"))
    }

    @Test
    fun fcastStopClearsStaticDeviceList() {
        val source = read(
            "app/src/main/java/com/lagradost/cloudstream3/actions/temp/fcast/FcastManager.kt"
        )
        val stopStart = source.indexOf("fun stop()")
        val stopEnd = source.indexOf("private val resolveQueue", stopStart)
        assertTrue(stopStart >= 0 && stopEnd > stopStart)
        val stopBody = source.substring(stopStart, stopEnd)
        assertTrue(stopBody.contains("synchronized(_currentDevices)"))
        assertTrue(stopBody.contains("_currentDevices.clear()"))
        assertTrue(stopBody.indexOf("_currentDevices.clear()") < stopBody.indexOf("nsdManager = null"))

        val devicesField = FcastManager::class.java.getDeclaredField("_currentDevices").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val devices = devicesField.get(null) as MutableList<Any>
        devices.clear()
        devices.add(Any())
        assertEquals(1, FcastManager.currentDevices.size)

        FcastManager().stop()

        assertTrue("stop() must clear the static devices list", devices.isEmpty())
        assertTrue(FcastManager.currentDevices.isEmpty())
    }

    @Test
    fun legacyAccountDeletionReusesDefaultAccountPolicy() {
        val helper = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountHelper.kt"
        )
        assertTrue(helper.contains("AccountDeletionPolicy.shouldShowDeleteButton("))
        assertTrue(helper.contains("exists = !isNewAccount"))
        assertTrue(helper.contains("binding.deleteBtt.isGone = !showDeleteButton"))
        assertTrue(helper.contains("if (!showDeleteButton) return@setOnClickListener"))

        val viewModel = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountViewModel.kt"
        )
        val deleteStart = viewModel.indexOf("fun handleAccountDelete(")
        val removeKeys = viewModel.indexOf("removeKeys(account.keyIndex.toString())", deleteStart)
        val guard = viewModel.indexOf("if (!AccountDeletionPolicy.canDelete(account.keyIndex)) return", deleteStart)
        assertTrue("handleAccountDelete must guard deletion", guard > deleteStart)
        assertTrue("guard must run before keys are removed", guard < removeKeys)

        val composeViewModel = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountViewModel2.kt"
        )
        assertTrue(
            composeViewModel.contains(
                "if (!AccountDeletionPolicy.canDelete(action.accountKeyIndex, defaultAccount.keyIndex))"
            )
        )
    }

    @Test
    fun tvNullResumeResetsResumeUiAndRestoresPlayControls() {
        val tv = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentTv.kt"
        )
        val observerStart = tv.indexOf("observeNullable(viewModel.resumeWatching)")
        val nullBranchStart = tv.indexOf("if (resume == null) {", observerStart)
        val nonNullStart = tv.indexOf("resultResumeSeries.isVisible = true", nullBranchStart)
        assertTrue(observerStart >= 0 && nullBranchStart > observerStart && nonNullStart > nullBranchStart)
        val nullBranch = tv.substring(nullBranchStart, nonNullStart)

        assertTrue(nullBranch.contains("resultResumeSeries.isVisible = false"))
        assertTrue(nullBranch.contains("resultResumeProgressHolder.isVisible = false"))
        assertTrue(nullBranch.contains("resultResumeSeriesButton.setOnClickListener(null)"))
        assertTrue(nullBranch.contains("resultResumeSeriesButton.setOnLongClickListener(null)"))
        assertTrue(nullBranch.contains("applyComingSoonVisibility(isComingSoon())"))
        assertTrue(nullBranch.contains("resultPlayMovieButton.requestFocus()"))
        assertTrue(nullBranch.contains("resultPlaySeriesButton.requestFocus()"))

        val visibility = ComingSoonUiPolicy.resolve(
            comingSoon = false,
            movieAvailable = true,
            episodesAvailable = true,
            resumeVisible = false,
        )
        assertEquals(true, visibility.playMovieVisible)
        assertEquals(true, visibility.playSeriesVisible)
        assertEquals(true, visibility.episodesVisible)
        assertFalse(visibility.focusBookmark)
    }

    @Test
    fun actorWebSearchIsDeclaredAndHandlesMissingHandler() {
        val manifest = read("app/src/main/AndroidManifest.xml")
        val queries = manifest.substringAfter("<queries>").substringBefore("</queries>")
        assertTrue(
            "Manifest <queries> must declare ACTION_WEB_SEARCH for package visibility",
            queries.contains("<action android:name=\"android.intent.action.WEB_SEARCH\" />")
        )

        val sheet = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/result/ActorFilmographySheet.kt"
        )
        assertTrue(sheet.contains("Intent(Intent.ACTION_WEB_SEARCH)"))
        assertTrue(sheet.contains("context.startActivity(intent)"))
        assertTrue(sheet.contains("catch (_: ActivityNotFoundException)"))
        assertFalse(sheet.contains("intent.resolveActivity(context.packageManager)"))
    }

    private fun release(
        tagName: String,
        prerelease: Boolean,
        publishedAt: String? = null,
        createdAt: String? = null,
        nodeId: String = tagName,
    ): InAppUpdater.GithubRelease = InAppUpdater.GithubRelease(
        tagName = tagName,
        body = "",
        assets = listOf(
            InAppUpdater.GithubAsset(
                name = "app-prerelease.apk",
                size = 1,
                browserDownloadUrl = "https://example.test/$tagName.apk",
                contentType = "application/vnd.android.package-archive",
            )
        ),
        targetCommitish = "main",
        prerelease = prerelease,
        nodeId = nodeId,
        createdAt = createdAt,
        publishedAt = publishedAt,
    )

    @Test
    fun prereleaseSelectionChoosesNewestMatchingReleaseByPublishTime() {
        val oldest = release("v4.9.0-beta", prerelease = true, publishedAt = "2026-01-01T00:00:00Z")
        val newest = release("v4.9.17-beta", prerelease = true, publishedAt = "2026-03-01T12:30:00Z")
        val stable = release("v4.9.18", prerelease = false, publishedAt = "2026-04-01T00:00:00Z")
        val middle = release("pre-release", prerelease = true, publishedAt = "2026-02-01T00:00:00Z")

        val selected = InAppUpdater.selectPreRelease(listOf(oldest, middle, newest, stable))

        assertSame(newest, selected)
        assertSame(newest, InAppUpdater.selectPreRelease(listOf(newest, stable, middle, oldest)))
    }

    @Test
    fun prereleaseSelectionFallsBackToCreatedAtAndTagName() {
        val byCreated = release(
            tagName = "v4.9.20-beta",
            prerelease = true,
            createdAt = "2026-05-02T00:00:00Z",
        )
        val legacyTag = release(
            tagName = "pre-release",
            prerelease = false,
            publishedAt = "2026-05-01T00:00:00Z",
        )
        val stable = release("v4.9.21", prerelease = false, publishedAt = "2026-06-01T00:00:00Z")

        assertSame(byCreated, InAppUpdater.selectPreRelease(listOf(legacyTag, byCreated, stable)))
        assertSame(legacyTag, InAppUpdater.selectPreRelease(listOf(legacyTag, stable)))
        assertNull(InAppUpdater.selectPreRelease(listOf(stable)))
        assertNull(InAppUpdater.selectPreRelease(emptyList()))
    }

    @Test
    fun prereleaseUpdaterUsesTimestampAwareSelection() {
        val updater = read(
            "app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt"
        )
        assertTrue(updater.contains("val found = selectPreRelease(response)"))
        assertFalse(updater.contains("response.lastOrNull { rel ->"))
        assertTrue(updater.contains("@JsonProperty(\"published_at\") @SerialName(\"published_at\") val publishedAt: String? = null"))
        assertTrue(updater.contains("@JsonProperty(\"created_at\") @SerialName(\"created_at\") val createdAt: String? = null"))
    }

    private fun testResult(level: LogLevel): ImmutableTestResult = ImmutableTestResult(
        name = "result-${level.name}",
        language = "en",
        plugin = null,
        uuid = Uuid.random(),
        highestLogLevel = level,
    )

    @Test
    fun failedFilterMatchesBothErrorAndFatalResults() {
        val fatal = testResult(LogLevel.Fatal)
        val error = testResult(LogLevel.Error)
        val warning = testResult(LogLevel.Warning)

        val defaultFilter = FilterTestResults()
        assertTrue(defaultFilter(fatal))
        assertTrue(defaultFilter(error))
        assertTrue(defaultFilter(warning))

        val failedOnly = defaultFilter.setLevel(persistentSetOf(LogLevel.Error))
        assertTrue("Failed/Error filter must include Fatal results", failedOnly(fatal))
        assertTrue(failedOnly(error))
        assertFalse(failedOnly(warning))
        assertFalse(failedOnly(testResult(LogLevel.Info)))
        assertFalse(failedOnly(testResult(LogLevel.Verbose)))
        assertFalse(failedOnly(testResult(LogLevel.Debug)))

        val withoutFailed = defaultFilter.setLevel(
            persistentSetOf(
                LogLevel.Fatal,
                LogLevel.Warning,
                LogLevel.Info,
                LogLevel.Debug,
                LogLevel.Verbose,
            )
        )
        assertFalse("Deselecting Failed must hide Fatal results", withoutFailed(fatal))
        assertFalse(withoutFailed(error))
        assertTrue(withoutFailed(warning))

        assertEquals(
            "Failed chip count must include Fatal and Error",
            3,
            TestLogLevelFilterPolicy.count(
                LogLevel.Error,
                mapOf(LogLevel.Error to 2, LogLevel.Fatal to 1, LogLevel.Warning to 4),
            ),
        )
        assertEquals(1, TestLogLevelFilterPolicy.count(LogLevel.Fatal, mapOf(LogLevel.Fatal to 1)))
        assertEquals(4, TestLogLevelFilterPolicy.count(LogLevel.Warning, mapOf(LogLevel.Warning to 4)))
    }

    @Test
    fun failedFilterWiringUsesSharedPolicy() {
        val viewModel = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/testing/TestViewModel2.kt"
        )
        assertTrue(
            viewModel.contains(
                "TestLogLevelFilterPolicy.matches(result.highestLogLevel, levelFilter) && searchFilter(result)"
            )
        )
        val screen = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/testing/TestScreen.kt"
        )
        assertTrue(
            screen.contains(
                "label = \"\${stringResource(name)} \${TestLogLevelFilterPolicy.count(level, highestLogLevelCount)}\""
            )
        )
        assertTrue(screen.contains("LogLevel.Fatal, LogLevel.Error -> R.string.test_failed"))
    }
}
