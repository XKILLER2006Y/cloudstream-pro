package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.StreamProbeResult
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Issue #121: All Extensions device-aware provider concurrency and current-provider priority.
 * Current-provider wins only inside the live/exposed tier; dead, errored, or hidden links
 * never jump ahead of live links from other providers.
 */
class AllExtensionsCurrentProviderPriorityTest {

    private data class RankedLink(val id: String, val signals: StreamRankSignals)

    @Before
    fun setUp() {
        GhostScanner.clearProbeCache()
        GhostScanner.clearAllHealthForTest()
    }

    @After
    fun tearDown() {
        GhostScanner.clearProbeCache()
        GhostScanner.clearAllHealthForTest()
    }

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("../..", relativePath),
        )
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun link(
        source: String = "Provider",
        name: String,
        url: String = "https://cdn.example.com/${source.lowercase()}-${name.hashCode()}.mp4",
        qualityValue: Int = Qualities.P1080.value,
    ): ExtractorLink = runBlocking {
        newExtractorLink(
            source = source,
            name = name,
            url = url,
            type = ExtractorLinkType.VIDEO,
        ) {
            quality = qualityValue
        }
    }

    private fun aliveProbe(link: ExtractorLink, rttMs: Long): StreamProbeResult {
        return StreamProbeResult(
            url = link.url,
            rttMs = rttMs,
            httpCode = 200,
            isDead = false,
            failurePenalty = 0,
            score = GhostScanner.calculateScore(link.quality, rttMs, false, 200),
        )
    }

    private fun deadProbe(link: ExtractorLink): StreamProbeResult {
        return StreamProbeResult(
            url = link.url,
            rttMs = 500L,
            httpCode = 404,
            isDead = true,
            failurePenalty = GhostScanner.HTTP_FAILURE_PENALTY,
            score = -96000,
        )
    }

    private fun signals(
        link: ExtractorLink,
        priority: Int = 1,
        probe: StreamProbeResult? = null,
        isErrored: Boolean = false,
        shouldUseLink: Boolean = true,
        isCurrentProvider: Boolean = false,
    ): StreamRankSignals = StreamRankSignals(
        link = link,
        priority = priority,
        probe = probe,
        isErrored = isErrored,
        shouldUseLink = shouldUseLink,
        isCurrentProvider = isCurrentProvider,
    )

    private fun sortIds(
        config: StreamRankConfig,
        vararg items: Pair<String, StreamRankSignals>,
    ): List<String> {
        val ranked = items.map { (id, itemSignals) -> RankedLink(id, itemSignals) }
        return StreamRankingPolicy.sort(ranked, config) { it.signals }.map { it.id }
    }

    @Test
    fun currentProvider_ranksAboveOtherProviderWithAndWithoutTargetQuality() {
        val current720 = link(source = "Current", name = "Movie 720p", qualityValue = 720)
        val other1080 = link(source = "Other", name = "Movie 1080p", qualityValue = 1080)

        val withTarget = sortIds(
            StreamRankConfig(targetQuality = 1080, preferredLangs = emptySet()),
            "other1080" to signals(
                other1080,
                priority = 90,
                probe = aliveProbe(other1080, 20),
                isCurrentProvider = false,
            ),
            "current720" to signals(
                current720,
                priority = 1,
                probe = aliveProbe(current720, 900),
                isCurrentProvider = true,
            ),
        )
        assertEquals(listOf("current720", "other1080"), withTarget)

        val withoutTarget = sortIds(
            StreamRankConfig(targetQuality = 0, preferredLangs = emptySet()),
            "other1080" to signals(
                other1080,
                priority = 90,
                probe = aliveProbe(other1080, 20),
                isCurrentProvider = false,
            ),
            "current720" to signals(
                current720,
                priority = 1,
                probe = aliveProbe(current720, 900),
                isCurrentProvider = true,
            ),
        )
        assertEquals(listOf("current720", "other1080"), withoutTarget)
    }

    @Test
    fun currentProvider_ranksAbovePreferredLanguageAndPingTiers() {
        val currentEnglish = link(
            source = "Current",
            name = "Movie English 1080p",
            qualityValue = 1080,
        )
        val otherHindi = link(
            source = "Other",
            name = "Movie Hindi 1080p",
            qualityValue = 1080,
        )
        val sorted = sortIds(
            StreamRankConfig(targetQuality = 0, preferredLangs = setOf("hi")),
            "otherHindi" to signals(
                otherHindi,
                priority = 99,
                probe = aliveProbe(otherHindi, 10),
                isCurrentProvider = false,
            ),
            "currentEnglish" to signals(
                currentEnglish,
                priority = 1,
                probe = aliveProbe(currentEnglish, 1200),
                isCurrentProvider = true,
            ),
        )
        assertEquals(listOf("currentEnglish", "otherHindi"), sorted)
    }

    @Test
    fun deadErroredAndHiddenCurrentProvider_rankBelowLiveOtherProvider() {
        val liveOther = link(
            source = "Other",
            name = "Movie 480p",
            qualityValue = 480,
        )

        val deadCurrent = link(
            source = "Current",
            name = "Movie Hindi 1080p",
            qualityValue = 1080,
        )
        val deadSorted = sortIds(
            StreamRankConfig(targetQuality = 1080, preferredLangs = setOf("hi")),
            "deadCurrent" to signals(
                deadCurrent,
                priority = 99,
                probe = deadProbe(deadCurrent),
                isCurrentProvider = true,
            ),
            "liveOther" to signals(
                liveOther,
                priority = 1,
                probe = aliveProbe(liveOther, 950),
                isCurrentProvider = false,
            ),
        )
        assertEquals(listOf("liveOther", "deadCurrent"), deadSorted)

        val erroredCurrent = link(
            source = "Current",
            name = "Movie Hindi 1080p",
            qualityValue = 1080,
        )
        val erroredSorted = sortIds(
            StreamRankConfig(targetQuality = 1080, preferredLangs = setOf("hi")),
            "erroredCurrent" to signals(
                erroredCurrent,
                priority = 99,
                isErrored = true,
                isCurrentProvider = true,
            ),
            "liveOther" to signals(
                liveOther,
                priority = 1,
                probe = aliveProbe(liveOther, 950),
                isCurrentProvider = false,
            ),
        )
        assertEquals(listOf("liveOther", "erroredCurrent"), erroredSorted)

        val hiddenCurrent = link(
            source = "Current",
            name = "Movie Hindi 1080p",
            qualityValue = 1080,
        )
        val hiddenSorted = sortIds(
            StreamRankConfig(targetQuality = 1080, preferredLangs = setOf("hi")),
            "hiddenCurrent" to signals(
                hiddenCurrent,
                priority = 99,
                shouldUseLink = false,
                isCurrentProvider = true,
            ),
            "liveOther" to signals(
                liveOther,
                priority = 1,
                probe = aliveProbe(liveOther, 950),
                isCurrentProvider = false,
            ),
        )
        assertEquals(listOf("liveOther", "hiddenCurrent"), hiddenSorted)
    }

    @Test
    fun dedupeStreams_preservesCurrentProviderFlag() {
        val currentLink = link(
            source = "Current",
            name = "Current stream",
            url = "https://cdn.example.com/current.mp4",
            qualityValue = 1080,
        )
        val otherLink = link(
            source = "Other",
            name = "Other stream",
            url = "https://cdn.example.com/other.mp4",
            qualityValue = 1080,
        )
        val duplicateOtherFirst = link(
            source = "Other",
            name = "Other duplicate",
            url = "https://cdn.example.com/shared.mp4",
            qualityValue = 1080,
        )
        val duplicateCurrent = link(
            source = "Current",
            name = "Current duplicate",
            url = "https://cdn.example.com/shared.mp4",
            qualityValue = 1080,
        )

        val deduped = AllExtensionsHelper.dedupeStreams(
            listOf(
                AllExtensionsHelper.StreamCandidate(
                    link = currentLink,
                    providerApiName = "Current",
                    providerDisplayName = "Current",
                    isCurrentProvider = true,
                ),
                AllExtensionsHelper.StreamCandidate(
                    link = otherLink,
                    providerApiName = "Other",
                    providerDisplayName = "Other",
                ),
                AllExtensionsHelper.StreamCandidate(
                    link = duplicateOtherFirst,
                    providerApiName = "Other",
                    providerDisplayName = "Other",
                ),
                AllExtensionsHelper.StreamCandidate(
                    link = duplicateCurrent,
                    providerApiName = "Current",
                    providerDisplayName = "Current",
                    isCurrentProvider = true,
                ),
            )
        )

        assertEquals(3, deduped.size)
        val current = deduped.single { it.link.url == currentLink.url }
        val other = deduped.single { it.link.url == otherLink.url }
        val shared = deduped.single { it.link.url == duplicateCurrent.url }
        assertTrue(current.isCurrentProvider)
        assertFalse(other.isCurrentProvider)
        assertTrue(shared.isCurrentProvider)
        assertEquals("Current", shared.providerApiName)
    }

    @Test
    fun streamRankSignalsAndAggregatedStream_defaultCurrentProviderFlagToFalse() {
        val firstLink = link(source = "ProviderA", name = "Movie A 1080p", qualityValue = 1080)
        val secondLink = link(source = "ProviderB", name = "Movie B 1080p", qualityValue = 1080)

        val defaultSignals = StreamRankSignals(link = firstLink, priority = 1)
        assertFalse(defaultSignals.isCurrentProvider)
        assertFalse(StreamRankSignals(link = firstLink, priority = 1, isCurrentProvider = false).isCurrentProvider)

        val defaultAggregated = AllExtensionsHelper.AggregatedStream(
            link = firstLink,
            providerApiName = "ProviderA",
            providerDisplayName = "ProviderA",
        )
        assertFalse(defaultAggregated.isCurrentProvider)

        val legacyOrder = sortIds(
            StreamRankConfig(targetQuality = 0, preferredLangs = emptySet()),
            "first" to StreamRankSignals(link = firstLink, priority = 1),
            "second" to StreamRankSignals(link = secondLink, priority = 1),
        )
        assertEquals(listOf("first", "second"), legacyOrder)

        val explicitOtherOrder = sortIds(
            StreamRankConfig(targetQuality = 0, preferredLangs = emptySet()),
            "first" to signals(firstLink, isCurrentProvider = false),
            "second" to signals(secondLink, isCurrentProvider = true),
        )
        assertEquals(listOf("second", "first"), explicitOtherOrder)
    }

    @Test
    fun resolveProviderConcurrency_boundsDeviceSearchConcurrency() {
        assertEquals(4, AllExtensionsHelper.resolveProviderConcurrency(-1))
        assertEquals(4, AllExtensionsHelper.resolveProviderConcurrency(0))
        assertEquals(4, AllExtensionsHelper.resolveProviderConcurrency(3))
        assertEquals(4, AllExtensionsHelper.resolveProviderConcurrency(4))
        assertEquals(6, AllExtensionsHelper.resolveProviderConcurrency(6))
        assertEquals(8, AllExtensionsHelper.resolveProviderConcurrency(8))
        assertEquals(8, AllExtensionsHelper.resolveProviderConcurrency(12))
        assertEquals(8, AllExtensionsHelper.resolveProviderConcurrency(16))

        val lowRam = DeviceMemoryProfile.resolveBudget(
            totalMemMb = 1024L,
            availMemMb = 420L,
            isLowRamDevice = false,
            isTv = true,
        )
        val constrained = DeviceMemoryProfile.resolveBudget(
            totalMemMb = 2048L,
            availMemMb = 700L,
            isLowRamDevice = false,
            isTv = true,
        )
        val standardTv = DeviceMemoryProfile.resolveBudget(
            totalMemMb = 4096L,
            availMemMb = 1500L,
            isLowRamDevice = false,
            isTv = true,
        )
        val flagshipPhone = DeviceMemoryProfile.resolveBudget(
            totalMemMb = 12288L,
            availMemMb = 6400L,
            isLowRamDevice = false,
            isTv = false,
        )
        assertEquals(4, AllExtensionsHelper.resolveProviderConcurrency(lowRam.searchConcurrency))
        assertEquals(6, AllExtensionsHelper.resolveProviderConcurrency(constrained.searchConcurrency))
        assertEquals(8, AllExtensionsHelper.resolveProviderConcurrency(standardTv.searchConcurrency))
        assertEquals(8, AllExtensionsHelper.resolveProviderConcurrency(flagshipPhone.searchConcurrency))
    }

    @Test
    fun generatorPlayer_wiresDeviceBoundedConcurrencyAndCurrentProviderFlag() {
        val generator = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt"
        ).readText().replace("\r\n", "\n")

        assertTrue(generator.contains("AllExtensionsHelper.resolveProviderConcurrency("))
        assertTrue(generator.contains("DeviceMemoryProfile.inspect("))
        assertTrue(generator.contains("isLayout(TV or EMULATOR)"))
        assertTrue(generator.contains("ctx.isUsingMobileData()"))
        assertTrue(generator.contains("val providerSemaphore = Semaphore(providerConcurrencyLimit)"))
        assertFalse(generator.contains("val providerSemaphore = Semaphore(3)"))
        assertTrue(generator.contains("isCurrentProvider = stream.isCurrentProvider"))
        assertTrue(generator.contains("withTimeoutOrNull(7_000L)"))
        assertTrue(generator.contains("val acceptLinks = AtomicBoolean(true)"))
        assertTrue(generator.contains("runGeneration != aggregationGeneration"))

        val helpers = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/AllExtensionsHelper.kt"
        ).readText()
        assertTrue(helpers.contains("val isCurrentProvider: Boolean = false"))
        assertTrue(helpers.contains("isCurrentProvider = candidate.isCurrentProvider"))

        val policy = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/StreamRankingPolicy.kt"
        ).readText()
        assertTrue(policy.contains("val isCurrentProvider: Boolean = false"))
        assertTrue(policy.contains("val currentProviderRank: Int"))
    }

    @Test
    fun targetQualitySelectionStillOnlyRanksAndNeverFiltersRows() {
        val target480 = link(source = "A", name = "Movie 480p", qualityValue = 480)
        val other1080 = link(source = "B", name = "Movie 1080p", qualityValue = 1080)
        val ranked = sortIds(
            StreamRankConfig(targetQuality = 480, preferredLangs = emptySet()),
            "other1080" to signals(other1080, probe = aliveProbe(other1080, 20)),
            "target480" to signals(target480, probe = aliveProbe(target480, 900)),
        )
        assertEquals(setOf("target480", "other1080"), ranked.toSet())
        assertEquals(listOf("target480", "other1080"), ranked)
        assertEquals(480, QualityDataHelper.normalizeTargetQuality(480))
    }
}
