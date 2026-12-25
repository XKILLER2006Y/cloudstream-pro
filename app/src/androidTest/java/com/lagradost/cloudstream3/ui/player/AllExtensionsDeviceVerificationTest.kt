package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.AllExtensionsStreamItemBinding
import com.lagradost.cloudstream3.databinding.DialogAllExtensionsBinding
import com.lagradost.cloudstream3.databinding.PlayerSelectSourceAndSubsBinding
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.StreamProbeResult
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.ui.player.AllExtensionsHelper.AggregatedStream
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #121 follow-up: device-level coverage for the All Extensions page and target-quality
 * selector that the JVM checks could only pin statically.
 *
 * The tests are deterministic and offline: probes are injected into GhostScanner's cache and
 * provider health is cleared; target-quality keys and the selected account index are restored
 * after every test.
 */
@RunWith(AndroidJUnit4::class)
class AllExtensionsDeviceVerificationTest {

    private companion object {
        const val TARGET_QUALITY_KEY = "target_quality"
        const val TARGET_QUALITY_FOLDER = "video_target_quality"
        const val PROFILE_MAIN = 1
        const val PROFILE_SECONDARY = 2
        const val PROFILE_NORMALIZATION = 3
        val TEST_PROFILES = listOf(PROFILE_MAIN, PROFILE_SECONDARY, PROFILE_NORMALIZATION)
        val SYNTHETIC_ACCOUNTS = listOf(91_001, 91_002)
    }

    private lateinit var context: Context
    private var originalAccountIndex = 0
    private val originalTargetQualityKeys = mutableMapOf<Int, Int?>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        originalAccountIndex = DataStoreHelper.selectedKeyIndex
        originalTargetQualityKeys.clear()
        for (profile in TEST_PROFILES) {
            originalTargetQualityKeys[profile] = rawTargetQuality(originalAccountIndex, profile)
            setRawTargetQuality(originalAccountIndex, profile, null)
        }
        for (account in SYNTHETIC_ACCOUNTS) {
            for (profile in TEST_PROFILES) {
                setRawTargetQuality(account, profile, null)
            }
        }
        GhostScanner.clearAllHealthForTest()
        GhostScanner.clearProbeCache()
        ProviderHealthHelper.clear()
    }

    @After
    fun tearDown() {
        DataStoreHelper.selectedKeyIndex = originalAccountIndex
        for (profile in TEST_PROFILES) {
            setRawTargetQuality(originalAccountIndex, profile, originalTargetQualityKeys[profile])
        }
        for (account in SYNTHETIC_ACCOUNTS) {
            for (profile in TEST_PROFILES) {
                setRawTargetQuality(account, profile, null)
            }
        }
        GhostScanner.clearAllHealthForTest()
        GhostScanner.clearProbeCache()
        ProviderHealthHelper.clear()
    }

    private fun targetQualityFolder(accountIndex: Int, profile: Int): String =
        "${accountIndex}/$TARGET_QUALITY_FOLDER/$profile"

    private fun rawTargetQuality(accountIndex: Int, profile: Int): Int? =
        CloudStreamApp.getKey<Int>(targetQualityFolder(accountIndex, profile), TARGET_QUALITY_KEY)

    private fun setRawTargetQuality(accountIndex: Int, profile: Int, value: Int?) {
        val folder = targetQualityFolder(accountIndex, profile)
        if (value == null) {
            CloudStreamApp.removeKey(folder, TARGET_QUALITY_KEY)
        } else {
            CloudStreamApp.setKey(folder, TARGET_QUALITY_KEY, value)
        }
    }

    private fun bindSelectedTag(activity: Activity, profile: Int): Int {
        val container = LinearLayout(activity)
        TargetQualitySelector.bind(activity, container, profile)
        val selected = (0 until container.childCount)
            .map { container.getChildAt(it) as TextView }
            .single { it.isSelected }
        return selected.tag as Int
    }

    private fun inflateSourcePicker(
        activity: Activity,
        targetOrientation: Int,
    ): PlayerSelectSourceAndSubsBinding {
        val config = Configuration(activity.resources.configuration).apply {
            orientation = targetOrientation
        }
        val configuredContext = activity.createConfigurationContext(config)
        val themedContext = ContextThemeWrapper(configuredContext, R.style.AppTheme)
        return PlayerSelectSourceAndSubsBinding.inflate(
            LayoutInflater.from(themedContext),
            null,
            false,
        )
    }

    private fun newLink(
        source: String,
        name: String,
        url: String,
        quality: Int,
        type: ExtractorLinkType,
        audioTrackCount: Int = 0,
    ): ExtractorLink = runBlocking {
        newExtractorLink(
            source = source,
            name = name,
            url = url,
            type = type,
        ) {
            this.quality = quality
            if (audioTrackCount > 0) {
                audioTracks = (1..audioTrackCount).map { index ->
                    newAudioFile("https://cdn.example.com/audio-$index.m4a")
                }
            }
        }
    }

    private fun aliveProbe(link: ExtractorLink, rttMs: Long): StreamProbeResult =
        StreamProbeResult(
            url = link.url,
            rttMs = rttMs,
            httpCode = 200,
            isDead = false,
            failurePenalty = 0,
            score = GhostScanner.calculateScore(link.quality, rttMs, false, 200),
        )

    private fun deadProbe(link: ExtractorLink): StreamProbeResult =
        StreamProbeResult(
            url = link.url,
            rttMs = 500L,
            httpCode = 404,
            isDead = true,
            failurePenalty = GhostScanner.HTTP_FAILURE_PENALTY,
            score = GhostScanner.calculateScore(link.quality, 500L, true, 404),
        )

    @Test
    fun allExtensionsDialog_inflatesInThemedActivityWithRequiredSections() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val binding = DialogAllExtensionsBinding.inflate(
                    LayoutInflater.from(activity),
                    null,
                    false,
                )

                assertNotNull(binding.root)
                assertEquals(R.id.all_extensions_header, binding.allExtensionsHeader.id)
                assertEquals(R.id.all_extensions_title_text, binding.allExtensionsTitleText.id)
                assertEquals(R.id.all_extensions_subtitle, binding.allExtensionsSubtitle.id)
                assertEquals(R.id.all_extensions_refresh_btt, binding.allExtensionsRefreshBtt.id)
                assertEquals(R.id.all_extensions_close_btt, binding.allExtensionsCloseBtt.id)
                assertEquals(R.id.all_extensions_quality_scroll, binding.allExtensionsQualityScroll.id)
                assertEquals(
                    R.id.all_extensions_target_quality_chips,
                    binding.allExtensionsTargetQualityChips.id,
                )
                assertEquals(R.id.all_extensions_status, binding.allExtensionsStatus.id)
                assertEquals(R.id.all_extensions_list, binding.allExtensionsList.id)
                assertEquals(R.id.all_extensions_empty_state, binding.allExtensionsEmptyState.id)
                assertEquals(R.id.all_extensions_empty_text, binding.allExtensionsEmptyText.id)
                assertEquals(R.id.all_extensions_retry_btt, binding.allExtensionsRetryBtt.id)

                assertTrue(binding.allExtensionsRefreshBtt.isFocusable)
                assertTrue(binding.allExtensionsRefreshBtt.isClickable)
                assertTrue(binding.allExtensionsCloseBtt.isFocusable)
                assertTrue(binding.allExtensionsCloseBtt.isClickable)
                assertTrue(binding.allExtensionsRetryBtt.isFocusable)
                assertFalse(binding.allExtensionsQualityScroll.isFocusable)
                assertFalse(binding.allExtensionsQualityScroll.isFocusableInTouchMode)
                assertTrue(binding.allExtensionsList.isFocusable)
                assertEquals(
                    activity.getString(R.string.all_extensions_retry),
                    binding.allExtensionsRetryBtt.text.toString(),
                )
                assertEquals(View.GONE, binding.allExtensionsEmptyState.visibility)
                assertEquals(View.GONE, binding.allExtensionsStatus.visibility)

                val firstChipId = TargetQualitySelector.bind(
                    context = activity,
                    container = binding.allExtensionsTargetQualityChips,
                    profile = PROFILE_NORMALIZATION,
                    focusUpId = binding.allExtensionsRefreshBtt.id,
                    focusDownId = binding.allExtensionsList.id,
                )
                assertEquals(9, binding.allExtensionsTargetQualityChips.childCount)
                assertNotEquals(View.NO_ID, firstChipId)
                (0 until binding.allExtensionsTargetQualityChips.childCount).forEach { index ->
                    val chip = binding.allExtensionsTargetQualityChips.getChildAt(index)
                    assertTrue(chip.isFocusable)
                    assertTrue(chip.isClickable)
                }
            }
        }
    }

    @Test
    fun sourcePickerLandscapeAndPortraitLayoutsExposeTargetQualityAndAllExtensionsControls() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val landscape = inflateSourcePicker(activity, Configuration.ORIENTATION_LANDSCAPE)
                val portrait = inflateSourcePicker(activity, Configuration.ORIENTATION_PORTRAIT)

                // The two orientation variants have different root padding; assert both were
                // actually resolved so the ID checks below do not pass on one layout twice.
                assertEquals(0, landscape.root.paddingLeft)
                assertTrue(portrait.root.paddingLeft > 0)

                listOf(landscape, portrait).forEach { binding ->
                    assertEquals(R.id.target_quality_scroll, binding.targetQualityScroll.id)
                    assertEquals(R.id.target_quality_chips, binding.targetQualityChips.id)
                    assertEquals(R.id.all_extensions_btt, binding.allExtensionsBtt.id)
                    assertNotNull(binding.targetQualityScroll)
                    assertNotNull(binding.targetQualityChips)
                    assertNotNull(binding.allExtensionsBtt)
                    assertFalse(binding.targetQualityScroll.isFocusable)
                    assertFalse(binding.targetQualityScroll.isFocusableInTouchMode)
                    assertTrue(binding.allExtensionsBtt.isFocusable)
                    assertTrue(binding.allExtensionsBtt.isClickable)
                    TargetQualitySelector.bind(
                        context = activity,
                        container = binding.targetQualityChips,
                        profile = PROFILE_NORMALIZATION,
                    )
                    assertEquals(9, binding.targetQualityChips.childCount)
                    (0 until binding.targetQualityChips.childCount).forEach { index ->
                        val chip = binding.targetQualityChips.getChildAt(index)
                        assertTrue(chip.isFocusable)
                        assertTrue(chip.isClickable)
                    }
                    assertEquals(
                        activity.getString(R.string.all_extensions_title),
                        binding.allExtensionsBtt.text.toString(),
                    )
                }
            }
        }
    }

    @Test
    fun targetQualitySelector_bindsNineChipsWithSelectedChipAndDpadFocus() {
        QualityDataHelper.setTargetQuality(PROFILE_MAIN, Qualities.P1080.value)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val container = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                val focusUp = R.id.all_extensions_refresh_btt
                val focusDown = R.id.all_extensions_list
                val returnedId = TargetQualitySelector.bind(
                    context = activity,
                    container = container,
                    profile = PROFILE_MAIN,
                    focusUpId = focusUp,
                    focusDownId = focusDown,
                )

                assertEquals(9, container.childCount)
                val expectedValues = listOf(0) + QualityDataHelper.TARGET_QUALITY_VALUES
                val expectedLabels = TargetQualitySelector.labels(activity).map { it.second.toString() }
                assertEquals(
                    listOf("Auto", "4K", "1440p", "1080p", "720p", "480p", "360p", "240p", "144p"),
                    expectedLabels,
                )
                val chips = (0 until container.childCount).map {
                    container.getChildAt(it) as TextView
                }
                assertEquals(expectedValues, chips.map { it.tag as Int })
                assertEquals(expectedLabels, chips.map { it.text.toString() })
                chips.forEach { chip ->
                    assertTrue(chip.isFocusable)
                    assertTrue(chip.isClickable)
                    assertEquals(
                        activity.getString(R.string.target_quality_format, chip.text),
                        chip.contentDescription.toString(),
                    )
                    assertEquals(focusUp, chip.nextFocusUpId)
                    assertEquals(focusDown, chip.nextFocusDownId)
                }

                val selected = chips.single { it.isSelected }
                assertEquals(
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                    selected.tag as Int,
                )
                assertEquals(Qualities.P1080.value, selected.tag as Int)
                assertEquals(returnedId, selected.id)
                assertNotEquals(View.NO_ID, returnedId)

                val defaultContainer = LinearLayout(activity)
                val defaultReturnedId = TargetQualitySelector.bind(
                    context = activity,
                    container = defaultContainer,
                    profile = PROFILE_MAIN,
                )
                val defaultChips = (0 until defaultContainer.childCount).map {
                    defaultContainer.getChildAt(it) as TextView
                }
                assertEquals(selected.id != View.NO_ID, defaultReturnedId != View.NO_ID)
                assertEquals(
                    defaultChips.single { it.isSelected }.id,
                    defaultReturnedId,
                )
                defaultChips.forEach { chip ->
                    assertEquals(View.NO_ID, chip.nextFocusUpId)
                    assertEquals(View.NO_ID, chip.nextFocusDownId)
                }
            }
        }
    }

    @Test
    fun targetQualitySelector_clickPersistsUpdatesInPlaceAndKeepsIdsAndFocusStable() {
        QualityDataHelper.setTargetQuality(PROFILE_MAIN, Qualities.P1080.value)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val container = LinearLayout(activity)
                val changed = mutableListOf<Int>()
                val focusUp = R.id.profiles_click_settings
                val focusDown = R.id.sort_providers
                val returnedId = TargetQualitySelector.bind(
                    context = activity,
                    container = container,
                    profile = PROFILE_MAIN,
                    focusUpId = focusUp,
                    focusDownId = focusDown,
                    onChanged = { changed.add(it) },
                )

                val chipsBefore = (0 until container.childCount).map {
                    container.getChildAt(it) as TextView
                }
                val idsBefore = chipsBefore.map { it.id }
                val focusUpBefore = chipsBefore.map { it.nextFocusUpId }
                val focusDownBefore = chipsBefore.map { it.nextFocusDownId }
                val selectedIdBefore = chipsBefore.single { it.isSelected }.id
                assertEquals(returnedId, selectedIdBefore)

                val chip720 = chipsBefore.single { it.tag as Int == Qualities.P720.value }
                assertTrue(chip720.performClick())

                assertEquals(listOf(Qualities.P720.value), changed)
                assertEquals(
                    Qualities.P720.value,
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                )
                val chipsAfter = (0 until container.childCount).map {
                    container.getChildAt(it) as TextView
                }
                assertEquals(9, chipsAfter.size)
                assertEquals(idsBefore, chipsAfter.map { it.id })
                assertEquals(focusUpBefore, chipsAfter.map { it.nextFocusUpId })
                assertEquals(focusDownBefore, chipsAfter.map { it.nextFocusDownId })
                assertTrue(chipsAfter.any { it.id == returnedId })
                assertEquals(1, chipsAfter.count { it.isSelected })
                assertEquals(
                    Qualities.P720.value,
                    chipsAfter.single { it.isSelected }.tag as Int,
                )
                assertFalse(
                    chipsAfter.single { it.tag as Int == Qualities.P1080.value }.isSelected,
                )
                chipsAfter.forEach { chip ->
                    assertEquals(focusUp, chip.nextFocusUpId)
                    assertEquals(focusDown, chip.nextFocusDownId)
                }

                val autoChip = chipsAfter.single { it.tag as Int == 0 }
                assertTrue(autoChip.performClick())
                assertEquals(listOf(Qualities.P720.value, 0), changed)
                assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_MAIN))
                val chipsAfterAuto = (0 until container.childCount).map {
                    container.getChildAt(it) as TextView
                }
                assertEquals(idsBefore, chipsAfterAuto.map { it.id })
                assertEquals(1, chipsAfterAuto.count { it.isSelected })
                assertEquals(0, chipsAfterAuto.single { it.isSelected }.tag as Int)
                chipsAfterAuto.forEach { chip ->
                    assertEquals(focusUp, chip.nextFocusUpId)
                    assertEquals(focusDown, chip.nextFocusDownId)
                }
            }
        }
    }

    @Test
    fun targetQualitySelector_persistsPerProfileAndAccountAndIsolatesThem() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val originalIndex = DataStoreHelper.selectedKeyIndex

                QualityDataHelper.setTargetQuality(PROFILE_MAIN, Qualities.P1080.value)
                QualityDataHelper.setTargetQuality(PROFILE_SECONDARY, Qualities.P720.value)
                assertEquals(
                    Qualities.P1080.value,
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                )
                assertEquals(
                    Qualities.P720.value,
                    QualityDataHelper.getTargetQuality(PROFILE_SECONDARY),
                )
                assertEquals(Qualities.P1080.value, bindSelectedTag(activity, PROFILE_MAIN))
                assertEquals(Qualities.P720.value, bindSelectedTag(activity, PROFILE_SECONDARY))

                DataStoreHelper.selectedKeyIndex = SYNTHETIC_ACCOUNTS[0]
                assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_MAIN))
                assertEquals(0, bindSelectedTag(activity, PROFILE_MAIN))
                QualityDataHelper.setTargetQuality(PROFILE_MAIN, Qualities.P480.value)
                QualityDataHelper.setTargetQuality(PROFILE_SECONDARY, Qualities.P360.value)
                assertEquals(
                    Qualities.P480.value,
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                )
                assertEquals(
                    Qualities.P360.value,
                    QualityDataHelper.getTargetQuality(PROFILE_SECONDARY),
                )
                assertEquals(Qualities.P480.value, bindSelectedTag(activity, PROFILE_MAIN))
                assertEquals(Qualities.P360.value, bindSelectedTag(activity, PROFILE_SECONDARY))

                DataStoreHelper.selectedKeyIndex = SYNTHETIC_ACCOUNTS[1]
                assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_MAIN))
                assertEquals(0, bindSelectedTag(activity, PROFILE_MAIN))
                QualityDataHelper.setTargetQuality(PROFILE_MAIN, Qualities.P2160.value)
                assertEquals(
                    Qualities.P2160.value,
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                )
                assertEquals(Qualities.P2160.value, bindSelectedTag(activity, PROFILE_MAIN))

                DataStoreHelper.selectedKeyIndex = originalIndex
                assertEquals(
                    Qualities.P1080.value,
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                )
                assertEquals(
                    Qualities.P720.value,
                    QualityDataHelper.getTargetQuality(PROFILE_SECONDARY),
                )
                assertEquals(Qualities.P1080.value, bindSelectedTag(activity, PROFILE_MAIN))
                assertEquals(Qualities.P720.value, bindSelectedTag(activity, PROFILE_SECONDARY))

                DataStoreHelper.selectedKeyIndex = SYNTHETIC_ACCOUNTS[0]
                assertEquals(
                    Qualities.P480.value,
                    QualityDataHelper.getTargetQuality(PROFILE_MAIN),
                )
                assertEquals(
                    Qualities.P360.value,
                    QualityDataHelper.getTargetQuality(PROFILE_SECONDARY),
                )
            }
        }
    }

    @Test
    fun targetQualitySelector_normalizesUnknownAndInvalidValuesToAuto() {
        QualityDataHelper.setTargetQuality(PROFILE_NORMALIZATION, Qualities.Unknown.value)
        assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_NORMALIZATION))
        assertNull(rawTargetQuality(originalAccountIndex, PROFILE_NORMALIZATION))

        setRawTargetQuality(originalAccountIndex, PROFILE_NORMALIZATION, Qualities.Unknown.value)
        assertEquals(
            Qualities.Unknown.value,
            rawTargetQuality(originalAccountIndex, PROFILE_NORMALIZATION),
        )
        assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_NORMALIZATION))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(0, bindSelectedTag(activity, PROFILE_NORMALIZATION))

                setRawTargetQuality(originalAccountIndex, PROFILE_NORMALIZATION, 999)
                assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_NORMALIZATION))
                assertEquals(0, bindSelectedTag(activity, PROFILE_NORMALIZATION))

                setRawTargetQuality(originalAccountIndex, PROFILE_NORMALIZATION, -720)
                assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_NORMALIZATION))
                assertEquals(0, bindSelectedTag(activity, PROFILE_NORMALIZATION))

                QualityDataHelper.setTargetQuality(PROFILE_NORMALIZATION, 999)
                assertEquals(0, QualityDataHelper.getTargetQuality(PROFILE_NORMALIZATION))
                assertNull(rawTargetQuality(originalAccountIndex, PROFILE_NORMALIZATION))

                QualityDataHelper.setTargetQuality(
                    PROFILE_NORMALIZATION,
                    Qualities.P720.value,
                )
                assertEquals(
                    Qualities.P720.value,
                    QualityDataHelper.getTargetQuality(PROFILE_NORMALIZATION),
                )
                assertEquals(
                    Qualities.P720.value,
                    bindSelectedTag(activity, PROFILE_NORMALIZATION),
                )
            }
        }
    }

    @Test
    fun allExtensionsAdapter_rendersStreamMetadataAndCachedProbeHealth() {
        val healthyLink = newLink(
            source = "MovieBox",
            name = "MovieBox Stream",
            url = "https://cdn.example.com/all-extensions-moviebox-1080.m3u8",
            quality = Qualities.P1080.value,
            type = ExtractorLinkType.M3U8,
            audioTrackCount = 2,
        )
        val deadLink = newLink(
            source = "MovieBox",
            name = "MovieBox Dead Stream",
            url = "https://cdn.example.com/all-extensions-moviebox-dead.mp4",
            quality = Qualities.P720.value,
            type = ExtractorLinkType.VIDEO,
        )
        GhostScanner.putProbeResult(healthyLink, aliveProbe(healthyLink, 240L))
        GhostScanner.putProbeResult(deadLink, deadProbe(deadLink))

        val themedContext = ContextThemeWrapper(context, R.style.AppTheme)
        val adapter = AllExtensionsAdapter(themedContext)
        adapter.updateItems(
            listOf(
                AggregatedStream(
                    link = healthyLink,
                    providerApiName = "DeviceVerifyHealthyProvider",
                    providerDisplayName = "MovieBox",
                ),
                AggregatedStream(
                    link = deadLink,
                    providerApiName = "DeviceVerifyDeadProvider",
                    providerDisplayName = "MovieBox",
                ),
            ),
        )
        assertEquals(2, adapter.count)

        val parent = FrameLayout(themedContext)
        val healthyView = adapter.getView(0, null, parent)
        val healthy = AllExtensionsStreamItemBinding.bind(healthyView)
        assertEquals("MovieBox Stream", healthy.allExtensionsStreamTitle.text.toString())
        assertEquals("MovieBox", healthy.allExtensionsProviderLabel.text.toString())
        assertEquals(1.0f, healthy.allExtensionsStreamTitle.alpha, 0.001f)
        assertEquals(1.0f, healthy.allExtensionsProviderLabel.alpha, 0.001f)
        assertEquals(View.VISIBLE, healthy.allExtensionsMetaRow.visibility)
        assertEquals(View.VISIBLE, healthy.allExtensionsQualityBadge.visibility)
        assertEquals("1080p", healthy.allExtensionsQualityBadge.text.toString())
        assertEquals(1.0f, healthy.allExtensionsQualityBadge.alpha, 0.001f)
        assertEquals(View.VISIBLE, healthy.allExtensionsProtocolBadge.visibility)
        assertEquals("HLS", healthy.allExtensionsProtocolBadge.text.toString())
        assertEquals(View.VISIBLE, healthy.allExtensionsAudioBadge.visibility)
        assertEquals(
            context.getString(R.string.source_audio_badge, 2),
            healthy.allExtensionsAudioBadge.text.toString(),
        )
        assertEquals(View.VISIBLE, healthy.allExtensionsHealthPill.visibility)
        assertEquals("240ms", healthy.allExtensionsHealthText.text.toString())

        val deadView = adapter.getView(1, null, parent)
        val dead = AllExtensionsStreamItemBinding.bind(deadView)
        assertEquals("MovieBox Dead Stream", dead.allExtensionsStreamTitle.text.toString())
        assertEquals("MovieBox", dead.allExtensionsProviderLabel.text.toString())
        assertEquals(0.50f, dead.allExtensionsStreamTitle.alpha, 0.001f)
        assertEquals(0.72f, dead.allExtensionsProviderLabel.alpha, 0.001f)
        assertEquals(View.VISIBLE, dead.allExtensionsMetaRow.visibility)
        assertEquals(View.VISIBLE, dead.allExtensionsQualityBadge.visibility)
        assertEquals("720p", dead.allExtensionsQualityBadge.text.toString())
        assertEquals(0.55f, dead.allExtensionsQualityBadge.alpha, 0.001f)
        assertEquals(View.GONE, dead.allExtensionsProtocolBadge.visibility)
        assertEquals(View.GONE, dead.allExtensionsAudioBadge.visibility)
        assertEquals(View.VISIBLE, dead.allExtensionsHealthPill.visibility)
        assertEquals("Offline", dead.allExtensionsHealthText.text.toString())
    }
}
