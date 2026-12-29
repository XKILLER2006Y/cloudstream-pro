package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.SourceHealthTier
import com.lagradost.cloudstream3.network.StreamProbeResult
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Issue #121: in-player All Extensions aggregation and target-quality ranking policy.
 * Pure JVM assertions only; Android UI pieces are pinned via layout/source invariants.
 */
class Issue121AllExtensionsTargetQualityTest {

    private data class RankedLink(val id: String, val signals: StreamRankSignals)

    @Before
    fun setUp() {
        GhostScanner.clearProbeCache()
        GhostScanner.clearAllHealthForTest()
        ProviderHealthHelper.clear()
    }

    @After
    fun tearDown() {
        GhostScanner.clearProbeCache()
        GhostScanner.clearAllHealthForTest()
        ProviderHealthHelper.clear()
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
        adaptiveBonus: Int = 0,
        compatibilityAdjustment: Int = 0,
        baseContentAdjustment: Int = 0,
        probeFallbackScore: Int = 0,
    ): StreamRankSignals = StreamRankSignals(
        link = link,
        priority = priority,
        probe = probe,
        isErrored = isErrored,
        shouldUseLink = shouldUseLink,
        adaptiveBonus = adaptiveBonus,
        compatibilityAdjustment = compatibilityAdjustment,
        baseContentAdjustment = baseContentAdjustment,
        probeFallbackScore = probeFallbackScore,
    )

    private fun sortIds(
        config: StreamRankConfig,
        vararg items: Pair<String, StreamRankSignals>,
    ): List<String> {
        val ranked = items.map { (id, itemSignals) -> RankedLink(id, itemSignals) }
        return StreamRankingPolicy.sort(ranked, config) { it.signals }.map { it.id }
    }

    // ---------------------------------------------------------------------
    // Target quality persistence helpers / normalization
    // ---------------------------------------------------------------------

    @Test
    fun targetQuality_valuesExcludeUnknownAndNormalizeInvalidStoredValuesToAuto() {
        assertEquals(
            listOf(2160, 1440, 1080, 720, 480, 360, 240, 144),
            QualityDataHelper.TARGET_QUALITY_VALUES,
        )
        assertFalse(QualityDataHelper.TARGET_QUALITY_VALUES.contains(Qualities.Unknown.value))
        assertFalse(QualityDataHelper.TARGET_QUALITY_VALUES.contains(0))

        assertEquals(0, QualityDataHelper.normalizeTargetQuality(null))
        assertEquals(0, QualityDataHelper.normalizeTargetQuality(0))
        assertEquals(0, QualityDataHelper.normalizeTargetQuality(Qualities.Unknown.value))
        assertEquals(0, QualityDataHelper.normalizeTargetQuality(-720))
        assertEquals(0, QualityDataHelper.normalizeTargetQuality(999))
        assertEquals(1080, QualityDataHelper.normalizeTargetQuality(Qualities.P1080.value))
        assertEquals(2160, QualityDataHelper.normalizeTargetQuality(Qualities.P2160.value))
    }

    @Test
    fun targetQuality_storageFolderIsScopedByAccountAndProfile() {
        assertEquals("acct-a/video_target_quality/3", QualityDataHelper.targetQualityFolder(3, "acct-a"))
        assertNotEquals(
            QualityDataHelper.targetQualityFolder(1, "acct-a"),
            QualityDataHelper.targetQualityFolder(2, "acct-a"),
        )
        assertNotEquals(
            QualityDataHelper.targetQualityFolder(1, "acct-a"),
            QualityDataHelper.targetQualityFolder(1, "acct-b"),
        )
    }

    @Test
    fun targetQuality_persistenceWiringUsesSharedKeyAndNormalizesOnReadAndWrite() {
        val src = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/QualityDataHelper.kt"
        ).readText()
        assertTrue(src.contains("internal const val VIDEO_TARGET_QUALITY"))
        assertTrue(src.contains("internal const val TARGET_QUALITY_KEY"))
        assertTrue(src.contains("normalizeTargetQuality(getKey<Int>(folder, TARGET_QUALITY_KEY) ?: 0)"))
        assertTrue(src.contains("if (normalized == 0)"))
        assertTrue(src.contains("removeKey(folder, TARGET_QUALITY_KEY)"))
        assertTrue(src.contains("setKey(folder, TARGET_QUALITY_KEY, normalized)"))
    }

    // ---------------------------------------------------------------------
    // Preferred-language classification and legacy adjustments
    // ---------------------------------------------------------------------

    @Test
    fun resolvePreferredLanguages_normalizesProviderAndAudioPreference() {
        assertEquals(
            setOf("hi", "en"),
            StreamRankingPolicy.resolvePreferredLanguages("HI", "en-US"),
        )
        assertEquals(
            setOf("en"),
            StreamRankingPolicy.resolvePreferredLanguages("uni", "en"),
        )
        assertEquals(
            setOf("hi"),
            StreamRankingPolicy.resolvePreferredLanguages(null, "hi"),
        )
        assertEquals(emptySet<String>(), StreamRankingPolicy.resolvePreferredLanguages(" ", " "))
        assertEquals(emptySet<String>(), StreamRankingPolicy.resolvePreferredLanguages("uni", null))
    }

    @Test
    fun classifyLanguage_separatesPreferredOtherAndNeutralMultiAudio() {
        val hindi = link(name = "Movie Hindi 1080p")
        val english = link(name = "Movie English 1080p")
        val untagged = link(name = "Movie 1080p")
        val dual = link(name = "Movie Dual Audio 1080p")
        val multiHindi = link(name = "Movie Multi Audio Hindi 1080p")

        assertEquals(LinkLanguageTier.PREFERRED, StreamRankingPolicy.classifyLanguage(hindi, setOf("hi")))
        assertEquals(LinkLanguageTier.OTHER, StreamRankingPolicy.classifyLanguage(english, setOf("hi")))
        assertEquals(LinkLanguageTier.NEUTRAL, StreamRankingPolicy.classifyLanguage(untagged, setOf("hi")))
        assertEquals(LinkLanguageTier.NEUTRAL, StreamRankingPolicy.classifyLanguage(dual, setOf("hi")))
        assertEquals(LinkLanguageTier.NEUTRAL, StreamRankingPolicy.classifyLanguage(multiHindi, setOf("hi")))
        assertEquals(LinkLanguageTier.NEUTRAL, StreamRankingPolicy.classifyLanguage(hindi, emptySet()))
    }

    @Test
    fun legacyLanguageAdjustments_preserveMagpitudesAndContentPenalties() {
        val hindi = link(name = "Movie Hindi 1080p")
        val tamil = link(name = "Movie Tamil 1080p")
        val neutral = link(name = "Movie 1080p")
        val camHindi = link(name = "Movie HDCAM Hindi")
        val webDlHindi = link(name = "Movie WEB-DL Hindi")

        assertEquals(12_000, StreamRankingPolicy.computeLanguageAdjustment(hindi, setOf("hi")))
        assertEquals(-10_000, StreamRankingPolicy.computeLanguageAdjustment(tamil, setOf("hi")))
        assertEquals(0, StreamRankingPolicy.computeLanguageAdjustment(neutral, setOf("hi")))
        assertEquals(0, StreamRankingPolicy.computeLanguageAdjustment(hindi, emptySet()))

        assertEquals(-48_000, StreamRankingPolicy.computeLinkContentAdjustment(camHindi, setOf("hi")))
        assertEquals(14_500, StreamRankingPolicy.computeLinkContentAdjustment(webDlHindi, setOf("hi")))
        assertEquals(
            StreamRankingPolicy.computeLinkContentAdjustment(hindi, setOf("hi")),
            PlayerGeneratorViewModel.computeLinkContentAdjustment(hindi, setOf("hi")),
        )
    }

    // ---------------------------------------------------------------------
    // Ranking tiers
    // ---------------------------------------------------------------------

    @Test
    fun ranking_preferredLanguageOutranksTargetQualityPingAndPriority() {
        val hindi720 = link(name = "Movie Hindi 720p", qualityValue = 720)
        val english1080 = link(name = "Movie English 1080p", qualityValue = 1080)
        val config = StreamRankConfig(
            targetQuality = 1080,
            preferredLangs = setOf("hi"),
        )
        val sorted = sortIds(
            config,
            "english1080" to signals(english1080, priority = 90, probe = aliveProbe(english1080, 20)),
            "hindi720" to signals(hindi720, priority = 1, probe = aliveProbe(hindi720, 600)),
        )
        assertEquals(listOf("hindi720", "english1080"), sorted)
    }

    @Test
    fun ranking_neutralUntaggedAndMultiAudioOutrankExplicitOtherLanguage() {
        val english1080 = link(name = "Movie English 1080p", qualityValue = 1080)
        val untagged480 = link(name = "Movie 480p", qualityValue = 480)
        val dual720 = link(name = "Movie Dual Audio 720p", qualityValue = 720)
        val hindi720 = link(name = "Movie Hindi 720p", qualityValue = 720)
        val config = StreamRankConfig(
            targetQuality = 1080,
            preferredLangs = setOf("hi"),
        )

        val neutralFirst = sortIds(
            config,
            "english1080" to signals(english1080, priority = 80, probe = aliveProbe(english1080, 10)),
            "untagged480" to signals(untagged480, priority = 1, probe = aliveProbe(untagged480, 900)),
        )
        assertEquals(listOf("untagged480", "english1080"), neutralFirst)

        val dualBeatsOther = sortIds(
            config,
            "english1080" to signals(english1080, priority = 70, probe = aliveProbe(english1080, 10)),
            "dual720" to signals(dual720, priority = 1, probe = aliveProbe(dual720, 900)),
        )
        assertEquals(listOf("dual720", "english1080"), dualBeatsOther)

        val preferredBeatsNeutral = sortIds(
            config,
            "dual720" to signals(dual720, priority = 70, probe = aliveProbe(dual720, 10)),
            "hindi720" to signals(hindi720, priority = 1, probe = aliveProbe(hindi720, 900)),
        )
        assertEquals(listOf("hindi720", "dual720"), preferredBeatsNeutral)
    }

    @Test
    fun ranking_exactTargetQualityOutranksNonTargetPingAndPriority() {
        val target1080 = link(name = "Movie A 1080p", qualityValue = 1080)
        val fast720 = link(name = "Movie B 720p", qualityValue = 720)
        val config = StreamRankConfig(
            targetQuality = 1080,
            preferredLangs = emptySet(),
        )
        val sorted = sortIds(
            config,
            "fast720" to signals(fast720, priority = 50, probe = aliveProbe(fast720, 20)),
            "target1080" to signals(target1080, priority = 1, probe = aliveProbe(target1080, 950)),
        )
        assertEquals(listOf("target1080", "fast720"), sorted)
    }

    @Test
    fun ranking_withoutExactTargetFallsThroughToPingFirst() {
        val first720 = link(name = "Movie A 720p", qualityValue = 720)
        val second480 = link(name = "Movie B 480p", qualityValue = 480)
        val config = StreamRankConfig(
            targetQuality = 1080,
            preferredLangs = emptySet(),
        )
        val sorted = sortIds(
            config,
            "first720" to signals(first720, priority = 50, probe = aliveProbe(first720, 320)),
            "second480" to signals(second480, priority = 1, probe = aliveProbe(second480, 80)),
        )
        assertEquals(listOf("second480", "first720"), sorted)
    }

    @Test
    fun ranking_unprobedAndPendingLinksAreNotTreatedAsZeroLatency() {
        val measuredSlow = link(name = "Movie A 720p", qualityValue = 720)
        val unprobed = link(name = "Movie B 720p", qualityValue = 720)
        val pending = link(name = "Movie C 720p", qualityValue = 720)
        val config = StreamRankConfig(
            targetQuality = 0,
            preferredLangs = emptySet(),
        )
        val pendingProbe = StreamProbeResult(
            url = pending.url,
            rttMs = -1L,
            httpCode = 0,
            isDead = false,
            failurePenalty = 0,
            score = 10_000,
        )
        val sorted = sortIds(
            config,
            "unprobed" to signals(unprobed, priority = 90, probe = null),
            "pending" to signals(pending, priority = 80, probe = pendingProbe),
            "measuredSlow" to signals(
                measuredSlow,
                priority = 1,
                probe = aliveProbe(measuredSlow, 2000),
            ),
        )
        assertEquals("measuredSlow", sorted.first())
        assertEquals(setOf("unprobed", "pending"), sorted.drop(1).toSet())
    }

    @Test
    fun ranking_deadErroredAndHiddenLinksSortLastEvenWithPreferredLanguageAndTarget() {
        val alive = link(name = "Movie 480p", qualityValue = 480)
        val dead = link(name = "Movie Hindi 1080p", qualityValue = 1080)
        val errored = link(name = "Movie Hindi 1080p", qualityValue = 1080)
        val hidden = link(name = "Movie Hindi 1080p", qualityValue = 1080)
        val config = StreamRankConfig(
            targetQuality = 1080,
            preferredLangs = setOf("hi"),
        )
        val sorted = sortIds(
            config,
            "alive" to signals(alive, priority = 1, probe = aliveProbe(alive, 950)),
            "dead" to signals(dead, priority = 90, probe = deadProbe(dead)),
            "errored" to signals(errored, priority = 80, isErrored = true),
            "hidden" to signals(hidden, priority = 70, shouldUseLink = false),
        )
        assertEquals("alive", sorted.first())
        assertEquals(setOf("dead", "errored", "hidden"), sorted.drop(1).toSet())
    }

    @Test
    fun ranking_regexBoostAndPriorityNeverOverrideLanguageOrTargetTiers() {
        val preferred = link(name = "Movie Beta Hindi 720p", qualityValue = 720)
        val other = link(name = "Movie Alpha English 720p", qualityValue = 720)
        val config = StreamRankConfig(
            targetQuality = 0,
            preferredLangs = setOf("hi"),
            sourceRegex = StreamRankingPolicy.parseSourceRegex("alpha"),
            regexPriority = 10,
        )
        val languageWins = sortIds(
            config,
            "otherAlpha" to signals(other, priority = 50, probe = aliveProbe(other, 20)),
            "preferredBeta" to signals(preferred, priority = 1, probe = aliveProbe(preferred, 900)),
        )
        assertEquals(listOf("preferredBeta", "otherAlpha"), languageWins)

        val target1080 = link(name = "Movie Beta 1080p", qualityValue = 1080)
        val regex720 = link(name = "Movie Alpha 720p", qualityValue = 720)
        val targetConfig = StreamRankConfig(
            targetQuality = 1080,
            preferredLangs = emptySet(),
            sourceRegex = StreamRankingPolicy.parseSourceRegex("alpha"),
            regexPriority = 10,
        )
        val targetWins = sortIds(
            targetConfig,
            "regex720" to signals(regex720, priority = 50, probe = aliveProbe(regex720, 10)),
            "target1080" to signals(target1080, priority = 1, probe = aliveProbe(target1080, 900)),
        )
        assertEquals(listOf("target1080", "regex720"), targetWins)
    }

    @Test
    fun ranking_regexBreaksTiesOnlyForAllowedLinksAndInvalidRegexIsNull() {
        val alpha = link(name = "Alpha Mirror", qualityValue = 1080)
        val beta = link(name = "Beta Mirror", qualityValue = 1080)
        val noRegex = StreamRankConfig(
            targetQuality = 0,
            preferredLangs = emptySet(),
        )
        val stable = sortIds(
            noRegex,
            "beta" to signals(beta, priority = 1),
            "alpha" to signals(alpha, priority = 1),
        )
        assertEquals(listOf("beta", "alpha"), stable)

        val regexConfig = StreamRankConfig(
            targetQuality = 0,
            preferredLangs = emptySet(),
            sourceRegex = StreamRankingPolicy.parseSourceRegex("alpha"),
            regexPriority = 2,
        )
        val alphaFirst = sortIds(
            regexConfig,
            "beta" to signals(beta, priority = 1),
            "alpha" to signals(alpha, priority = 1),
        )
        assertEquals(listOf("alpha", "beta"), alphaFirst)

        val hiddenAlpha = sortIds(
            StreamRankConfig(
                targetQuality = 0,
                preferredLangs = emptySet(),
                sourceRegex = StreamRankingPolicy.parseSourceRegex("alpha"),
                regexPriority = 10,
            ),
            "alphaHidden" to signals(alpha, priority = 99, shouldUseLink = false),
            "betaAllowed" to signals(beta, priority = 1),
        )
        assertEquals(listOf("betaAllowed", "alphaHidden"), hiddenAlpha)

        assertNull(StreamRankingPolicy.parseSourceRegex(""))
        assertNull(StreamRankingPolicy.parseSourceRegex(" , "))
        assertNull(StreamRankingPolicy.parseSourceRegex("("))
        assertTrue(StreamRankingPolicy.parseSourceRegex("alpha, beta")!!.containsMatchIn("Beta Release"))
    }

    // ---------------------------------------------------------------------
    // Shared hide / max-size contract and cache key
    // ---------------------------------------------------------------------

    @Test
    fun hideAndMaxSizeHelpers_keepSourcePickerAndAllExtensionsContractShared() {
        assertTrue(
            StreamRankingPolicy.shouldHideLink(
                priority = -1,
                isErrored = false,
                isDead = false,
                isOverSize = false,
                hideNegativeSources = true,
                hideErrorSources = false,
            )
        )
        assertFalse(
            StreamRankingPolicy.shouldHideLink(
                priority = -1,
                isErrored = false,
                isDead = false,
                isOverSize = false,
                hideNegativeSources = false,
                hideErrorSources = false,
            )
        )
        assertTrue(
            StreamRankingPolicy.shouldHideLink(
                priority = 5,
                isErrored = true,
                isDead = false,
                isOverSize = false,
                hideNegativeSources = false,
                hideErrorSources = true,
            )
        )
        assertTrue(
            StreamRankingPolicy.shouldHideLink(
                priority = 5,
                isErrored = false,
                isDead = true,
                isOverSize = false,
                hideNegativeSources = false,
                hideErrorSources = true,
            )
        )
        assertFalse(
            StreamRankingPolicy.shouldHideLink(
                priority = 5,
                isErrored = true,
                isDead = false,
                isOverSize = false,
                hideNegativeSources = false,
                hideErrorSources = false,
            )
        )
        assertTrue(
            StreamRankingPolicy.shouldHideLink(
                priority = 500_000,
                isErrored = false,
                isDead = false,
                isOverSize = true,
                hideNegativeSources = false,
                hideErrorSources = false,
            )
        )

        assertEquals(20, StreamRankingPolicy.adjustedPriority(20, isOverSize = false))
        assertEquals(20 - 500_000, StreamRankingPolicy.adjustedPriority(20, isOverSize = true))

        assertEquals(1536, parseSizeInMb("Server 1.5 GB"))
        assertTrue(StreamRankingPolicy.isOverMaxFileSize("Server 1.5 GB", 1000))
        assertFalse(StreamRankingPolicy.isOverMaxFileSize("Server 700 MB", 1000))
        assertFalse(StreamRankingPolicy.isOverMaxFileSize("Server 1.5 GB", 0))
        assertFalse(StreamRankingPolicy.isOverMaxFileSize("Server", 1000))
    }

    @Test
    fun sortCacheKey_changesWithTargetQualityAndRegexPriority() {
        val base = StreamRankingPolicy.buildSortCacheKey(
            qualityProfile = 1,
            maxFileSizeMb = 0,
            preferredLangs = setOf("hi", "en"),
            targetQuality = 1080,
            sourceRegex = "",
            regex = null,
            regexPriority = 0,
        )
        assertEquals(
            base,
            StreamRankingPolicy.buildSortCacheKey(
                qualityProfile = 1,
                maxFileSizeMb = 0,
                preferredLangs = setOf("en", "hi"),
                targetQuality = 1080,
                sourceRegex = "",
                regex = null,
                regexPriority = 0,
            ),
        )
        assertNotEquals(
            base,
            StreamRankingPolicy.buildSortCacheKey(
                qualityProfile = 1,
                maxFileSizeMb = 0,
                preferredLangs = setOf("hi", "en"),
                targetQuality = 0,
                sourceRegex = "",
                regex = null,
                regexPriority = 0,
            ),
        )
        assertNotEquals(
            base,
            StreamRankingPolicy.buildSortCacheKey(
                qualityProfile = 1,
                maxFileSizeMb = 0,
                preferredLangs = setOf("hi", "en"),
                targetQuality = 720,
                sourceRegex = "",
                regex = null,
                regexPriority = 0,
            ),
        )
        assertNotEquals(
            base,
            StreamRankingPolicy.buildSortCacheKey(
                qualityProfile = 2,
                maxFileSizeMb = 0,
                preferredLangs = setOf("hi", "en"),
                targetQuality = 1080,
                sourceRegex = "",
                regex = null,
                regexPriority = 0,
            ),
        )
        assertNotEquals(
            base,
            StreamRankingPolicy.buildSortCacheKey(
                qualityProfile = 1,
                maxFileSizeMb = 500,
                preferredLangs = setOf("hi", "en"),
                targetQuality = 1080,
                sourceRegex = "",
                regex = null,
                regexPriority = 0,
            ),
        )
        val regex = Regex("alpha", RegexOption.IGNORE_CASE)
        val withRegex = StreamRankingPolicy.buildSortCacheKey(
            qualityProfile = 1,
            maxFileSizeMb = 0,
            preferredLangs = setOf("hi", "en"),
            targetQuality = 1080,
            sourceRegex = "alpha",
            regex = regex,
            regexPriority = 2,
        )
        assertNotEquals(base, withRegex)
        assertNotEquals(
            withRegex,
            StreamRankingPolicy.buildSortCacheKey(
                qualityProfile = 1,
                maxFileSizeMb = 0,
                preferredLangs = setOf("hi", "en"),
                targetQuality = 1080,
                sourceRegex = "alpha",
                regex = regex,
                regexPriority = 3,
            ),
        )
    }

    @Test
    fun autoTarget_sortLinksKeepsLegacyOrderingWhileAllExtensionsUsesNewPolicy() {
        val slowHd = link(
            source = "AutoLegacySourceA",
            name = "Auto Legacy A",
            url = "https://cdn.example.com/auto-legacy-a.mp4",
            qualityValue = Qualities.P1080.value,
        )
        val fast720 = link(
            source = "AutoLegacySourceB",
            name = "Auto Legacy B",
            url = "https://cdn.example.com/auto-legacy-b.mp4",
            qualityValue = Qualities.P720.value,
        )
        GhostScanner.putProbeResult(
            fast720,
            aliveProbe(fast720, 50L),
        )

        val state = VideoState(
            links = persistentSetOf<VideoLink>(slowHd to null, fast720 to null),
            instance = 0,
        )
        // No account context is available in unit tests, so the target resolves to Auto (0)
        // and sortLinks must follow the legacy scoring path (higher quality tier/priority first).
        assertEquals(0, QualityDataHelper.getTargetQuality(91))
        val legacySorted = state.sortLinks(91)
        assertEquals(listOf(slowHd.url, fast720.url), legacySorted.map { it.link.first?.url })

        // Both the All Extensions Auto path (target 0) and an explicit target use the new
        // policy, where measured ping outranks the legacy quality fallback score.
        val allExtensionsAuto = sortIds(
            StreamRankConfig(targetQuality = 0, preferredLangs = emptySet()),
            "slowUnprobed" to signals(slowHd, priority = 7, probe = null),
            "fastMeasured" to signals(fast720, priority = 6, probe = aliveProbe(fast720, 50L)),
        )
        assertEquals(listOf("fastMeasured", "slowUnprobed"), allExtensionsAuto)

        val explicitTarget = sortIds(
            StreamRankConfig(targetQuality = 720, preferredLangs = emptySet()),
            "slowUnprobed" to signals(slowHd, priority = 7, probe = null),
            "fastMeasured" to signals(fast720, priority = 6, probe = aliveProbe(fast720, 50L)),
        )
        assertEquals(listOf("fastMeasured", "slowUnprobed"), explicitTarget)
    }

    // ---------------------------------------------------------------------
    // Provider selection and stream dedupe helpers
    // ---------------------------------------------------------------------

    @Test
    fun dedupeStreams_prefersCurrentThenHealthyThenValidProbeAndNeverMergesDistinctUrls() {
        fun candidate(
            provider: String,
            url: String,
            qualityValue: Int = 1080,
            current: Boolean = false,
            healthy: Boolean = true,
            probe: StreamProbeResult? = null,
        ): AllExtensionsHelper.StreamCandidate {
            val streamLink = link(
                source = provider,
                name = "$provider stream",
                url = url,
                qualityValue = qualityValue,
            )
            return AllExtensionsHelper.StreamCandidate(
                link = streamLink,
                providerApiName = provider,
                providerDisplayName = provider,
                isCurrentProvider = current,
                providerHealthy = healthy,
                probe = probe,
            )
        }

        val sharedUrl = "https://cdn.example.com/shared.mp4"
        val currentWins = AllExtensionsHelper.dedupeStreams(
            listOf(
                candidate("ProviderB", sharedUrl, healthy = true),
                candidate("ProviderA", sharedUrl, current = true, healthy = false),
            )
        )
        assertEquals(1, currentWins.size)
        assertEquals("ProviderA", currentWins.first().providerApiName)

        val healthyWins = AllExtensionsHelper.dedupeStreams(
            listOf(
                candidate("Unhealthy", sharedUrl, healthy = false),
                candidate("Healthy", sharedUrl, healthy = true),
            )
        )
        assertEquals(1, healthyWins.size)
        assertEquals("Healthy", healthyWins.first().providerApiName)

        val probeUrl = "https://cdn.example.com/probed.mp4"
        val probeCandidateLink = link(
            source = "Probed",
            name = "Probed stream",
            url = probeUrl,
            qualityValue = 1080,
        )
        val probedWins = AllExtensionsHelper.dedupeStreams(
            listOf(
                candidate("Unprobed", probeUrl),
                candidate(
                    "Probed",
                    probeUrl,
                    probe = aliveProbe(probeCandidateLink, 90L),
                ),
            )
        )
        assertEquals(1, probedWins.size)
        assertEquals("Probed", probedWins.first().providerApiName)

        val distinct = AllExtensionsHelper.dedupeStreams(
            listOf(
                candidate("A", "https://cdn.example.com/one.mp4", qualityValue = 1080),
                candidate("B", "https://cdn.example.com/two.mp4", qualityValue = 1080),
                candidate("C", "https://cdn.example.com/one.mp4", qualityValue = 720),
            )
        )
        assertEquals(3, distinct.size)

        val trimmed = AllExtensionsHelper.dedupeStreams(
            listOf(
                candidate("TrimA", " https://cdn.example.com/trim.mp4 "),
                candidate("TrimB", "https://cdn.example.com/trim.mp4"),
            )
        )
        assertEquals(1, trimmed.size)
        assertEquals("TrimA", trimmed.first().providerApiName)
    }

    @Test
    fun candidateProviders_filterByTypeOfflineCurrentAndOrderHealthyPingableReadiness() {
        fun entry(
            apiName: String,
            types: Set<TvType>,
            health: ProviderHealthHelper.HealthStatus,
            readiness: Int,
            pingable: Boolean,
        ): AllExtensionsHelper.ProviderEntry<String> = AllExtensionsHelper.ProviderEntry(
            api = apiName,
            descriptor = AllExtensionsHelper.ProviderDescriptor(
                apiName = apiName,
                supportedTypes = types,
                healthStatus = health,
                readinessScore = readiness,
                isPingable = pingable,
            ),
        )

        val entries = listOf(
            entry("Current", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.ONLINE, 1000, true),
            entry("Offline", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.OFFLINE, 1000, true),
            entry("SeriesOnly", setOf(TvType.TvSeries), ProviderHealthHelper.HealthStatus.ONLINE, 1000, true),
            entry("UnknownPingable", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.UNKNOWN, 10, true),
            entry("UnknownBlind", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.UNKNOWN, 90, false),
            entry("DegradedLow", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.DEGRADED, 1, false),
            entry("OnlineHigh", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.ONLINE, 800, true),
            entry("OnlineLow", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.ONLINE, 200, true),
            entry("OnlineBlindHigh", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.ONLINE, 900, false),
            entry("OnlineNameA", setOf(TvType.Movie), ProviderHealthHelper.HealthStatus.ONLINE, 200, true),
        )

        val ordered = AllExtensionsHelper.selectAndOrderCandidates(
            entries = entries,
            currentApiName = "Current",
            requiredType = TvType.Movie,
        )
        assertEquals(
            listOf(
                "OnlineHigh",
                "OnlineLow",
                "OnlineNameA",
                "OnlineBlindHigh",
                "DegradedLow",
                "UnknownPingable",
                "UnknownBlind",
            ),
            ordered,
        )
        assertFalse(ordered.contains("Current"))
        assertFalse(ordered.contains("Offline"))
        assertFalse(ordered.contains("SeriesOnly"))
    }

    // ---------------------------------------------------------------------
    // Real ping display contract
    // ---------------------------------------------------------------------

    @Test
    fun describeExtractorLink_showsProbingUntilRealProbeAndOnlyMeasuredRttAsLatency() {
        val unprobed = link(
            source = "ProbeProvider",
            name = "Probe stream",
            url = "https://cdn.example.com/probe-display.mp4",
            qualityValue = Qualities.P1080.value,
        )
        val pendingInfo = GhostScanner.describeExtractorLink(unprobed, null)
        assertEquals(SourceHealthTier.PROBING, pendingInfo.healthTier)
        assertNull(pendingInfo.latencyMs)
        assertFalse(pendingInfo.healthLabel().orEmpty().contains("ms"))

        GhostScanner.putProbeResult(unprobed, aliveProbe(unprobed, 142L))
        val measuredInfo = GhostScanner.describeExtractorLink(unprobed, null)
        assertEquals(SourceHealthTier.FAST, measuredInfo.healthTier)
        assertEquals(142L, measuredInfo.latencyMs)
        assertTrue(measuredInfo.healthLabel().orEmpty().contains("142"))

        GhostScanner.putProbeResult(unprobed, deadProbe(unprobed))
        val deadInfo = GhostScanner.describeExtractorLink(unprobed, null)
        assertEquals(SourceHealthTier.DEAD, deadInfo.healthTier)
        assertNull(deadInfo.latencyMs)
    }

    // ---------------------------------------------------------------------
    // UI / layout / wiring invariants
    // ---------------------------------------------------------------------

    @Test
    fun sourcePickerLayouts_mirrorAllExtensionsAndQualityControlsWithFocusWiring() {
        val land = resolveProjectFile("app/src/main/res/layout/player_select_source_and_subs.xml").readText()
        val port = resolveProjectFile("app/src/main/res/layout-port/player_select_source_and_subs.xml").readText()

        val idRegex = Regex("@\\+id/([a-zA-Z0-9_]+)")
        fun idsOf(xml: String): Set<String> = idRegex.findAll(
            xml.replace(Regex("(?s)<!--.*?-->"), "")
        ).map { it.groupValues[1] }.toSet()

        assertEquals(idsOf(land), idsOf(port))

        listOf(land, port).forEach { xml ->
            assertTrue(xml.contains("android:id=\"@+id/source_header_controls\""))
            assertTrue(xml.contains("android:id=\"@+id/target_quality_scroll\""))
            assertTrue(xml.contains("android:id=\"@+id/target_quality_chips\""))
            assertTrue(xml.contains("android:id=\"@+id/all_extensions_btt\""))
            assertTrue(xml.contains("android:text=\"@string/all_extensions_title\""))
            assertTrue(xml.contains("android:nextFocusUp=\"@id/all_extensions_btt\""))
            val headerStart = xml.indexOf("android:id=\"@+id/profiles_click_settings\"")
            val headerEnd = xml.indexOf("android:id=\"@+id/source_header_controls\"")
            assertTrue(headerStart in 1 until headerEnd)
            val headerBlock = xml.substring(headerStart, headerEnd)
            assertTrue(headerBlock.contains("android:nextFocusDown=\"@id/all_extensions_btt\""))
            val cancelIdx = xml.indexOf("android:id=\"@+id/cancel_btt\"")
            val applyIdx = xml.indexOf("android:id=\"@+id/apply_btt\"")
            assertTrue(cancelIdx in 1 until applyIdx)
        }
    }

    @Test
    fun allExtensionsLayouts_useStringResourcesAndExposeRequiredControls() {
        val dialog = resolveProjectFile("app/src/main/res/layout/dialog_all_extensions.xml").readText()
        listOf(
            "all_extensions_header",
            "all_extensions_title_text",
            "all_extensions_subtitle",
            "all_extensions_refresh_btt",
            "all_extensions_refresh_progress",
            "all_extensions_close_btt",
            "all_extensions_quality_scroll",
            "all_extensions_target_quality_chips",
            "all_extensions_status",
            "all_extensions_list",
            "all_extensions_empty_state",
            "all_extensions_empty_text",
            "all_extensions_retry_btt",
        ).forEach { id ->
            assertTrue("dialog_all_extensions.xml must define $id", dialog.contains("android:id=\"@+id/$id\""))
        }

        val hardcodedText = Regex("android:text=\"(?!@string/)([^\"]+)\"").find(dialog)
        assertNull("dialog_all_extensions.xml must not hardcode visible strings", hardcodedText)

        val row = resolveProjectFile("app/src/main/res/layout/all_extensions_stream_item.xml").readText()
        listOf(
            "all_extensions_stream_title",
            "all_extensions_provider_label",
            "all_extensions_meta_row",
            "all_extensions_quality_badge",
            "all_extensions_protocol_badge",
            "all_extensions_audio_badge",
            "all_extensions_health_pill",
            "all_extensions_health_dot",
            "all_extensions_health_text",
        ).forEach { id ->
            assertTrue("all_extensions_stream_item.xml must define $id", row.contains("android:id=\"@+id/$id\""))
        }

        val strings = resolveProjectFile("app/src/main/res/values/strings.xml").readText()
        listOf(
            "all_extensions_title",
            "all_extensions_searching",
            "all_extensions_progress",
            "all_extensions_empty",
            "all_extensions_error",
            "all_extensions_no_enabled_providers",
            "all_extensions_retry",
            "target_quality_title",
            "target_quality_format",
            "target_quality_auto",
        ).forEach { name ->
            assertTrue("strings.xml must define $name", strings.contains("name=\"$name\""))
        }
    }

    @Test
    fun generatorPlayer_andHelpers_keepSharedPipelineProbeRefreshAndTargetWiring() {
        val generator = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt"
        ).readText().replace("\r\n", "\n")
        assertTrue(generator.contains("fun showAllExtensionsDialog"))
        assertTrue(generator.contains("DialogAllExtensionsBinding.inflate"))
        assertTrue(generator.contains("ctx.getApiSettings()"))
        assertTrue(generator.contains("ctx.filterProviderByPreferredMedia(false)"))
        assertTrue(generator.contains("AllExtensionsHelper.candidateProviders("))
        assertTrue(generator.contains("AllExtensionsHelper.resolveProviderConcurrency("))
        assertTrue(generator.contains("DeviceMemoryProfile.inspect("))
        assertTrue(generator.contains("Semaphore(providerConcurrencyLimit)"))
        assertFalse(generator.contains("val providerSemaphore = Semaphore(3)"))
        assertTrue(generator.contains("isCurrentProvider = stream.isCurrentProvider"))
        assertTrue(generator.contains("val failoverSemaphore = kotlinx.coroutines.sync.Semaphore(3)"))
        assertTrue(generator.contains("CrossProviderResolver.DEFAULT_PROVIDER_TIMEOUT_MS"))
        assertTrue(generator.contains("timeoutMs = null"))
        assertTrue(generator.contains("sourceTypes = LOADTYPE_INAPP"))
        assertTrue(generator.contains("GhostScanner.probeLinkAsync(link, forceRefresh = false)"))
        assertTrue(generator.contains("GhostScanner.probeLinkAsync(link, forceRefresh = true)"))
        assertTrue(generator.contains("GhostScanner.clearProbeResult(stream.link.url)"))
        assertTrue(generator.contains("GhostScanner.recordStreamProbeSample("))
        assertTrue(generator.contains("StreamRankingPolicy.sort(streams, config)"))
        assertTrue(generator.contains("AllExtensionsHelper.dedupeStreams("))
        assertTrue(generator.contains("viewModel.clearSortedLinksCache()"))
        assertTrue(generator.contains("refreshLinks(currentQualityProfile)"))
        assertTrue(generator.contains("loadLink(Pair(link, null), true)"))
        assertTrue(generator.contains("onTargetQualityChanged"))
        assertTrue(generator.contains("allExtensionsJob?.cancel()"))
        assertTrue(generator.contains("allExtensionsDialog?.dismissSafe()"))

        // Existing cross-provider failover remains wired to the shared resolver pipeline.
        assertTrue(generator.contains("getBoolean(\"cross_provider_failover_key\", true)"))
        assertTrue(generator.contains("private fun attemptCrossProviderFailover"))
        assertTrue(generator.contains("attemptCrossProviderFailover(movieName, currentLoad)"))
        val resolveCalls = Regex("CrossProviderResolver\\.resolveProviderEpisode").findAll(generator).count()
        assertTrue("failover and All Extensions must both use the shared resolver", resolveCalls >= 2)

        val resolver = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/CrossProviderResolver.kt"
        ).readText()
        assertTrue(resolver.contains("const val MIN_MATCH_SCORE = 75"))
        assertTrue(resolver.contains("const val DEFAULT_PROVIDER_TIMEOUT_MS = 7_000L"))
        assertTrue(resolver.contains("PlayerTitleMatcher.sanitizeSearchQuery(title)"))
        assertTrue(resolver.contains("APIRepository(api)"))
        assertTrue(resolver.contains("repo.search(searchQuery, 1)"))
        assertTrue(resolver.contains("PlayerTitleMatcher.scoreCandidateMatch"))
        assertTrue(resolver.contains("it.second >= MIN_MATCH_SCORE"))
        assertTrue(resolver.contains("repo.load(bestMatch.url)"))
        assertTrue(resolver.contains("PlayerTitleMatcher.buildFailoverEpisodes(data, api.name)"))
        assertTrue(resolver.contains("PlayerTitleMatcher.findMatchingEpisodeIndex("))

        val viewModel = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerGeneratorViewModel.kt"
        ).readText()
        assertTrue(viewModel.contains("StreamRankingPolicy.buildSortCacheKey("))
        assertTrue(viewModel.contains("val targetQuality = QualityDataHelper.getTargetQuality(qualityProfile)"))
        assertTrue(viewModel.contains("if (targetQuality != 0)"))
        assertTrue(viewModel.contains("StreamRankingPolicy.sort(displayLinks, config)"))
        assertTrue(viewModel.contains("computeLinkContentAdjustment(firstLink, preferredLangs)"))

        val adapter = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/AllExtensionsAdapter.kt"
        ).readText()
        assertTrue(adapter.contains("GhostScanner.describeExtractorLink(link, null)"))
        assertTrue(adapter.contains("ProviderHealthHelper.formatProviderLabel("))
        assertTrue(adapter.contains("R.string.source_audio_badge"))

        val selector = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/TargetQualitySelector.kt"
        ).readText()
        assertTrue(selector.contains("Qualities.getStringByInt(qualityValue)"))
        assertTrue(selector.contains("QualityDataHelper.TARGET_QUALITY_VALUES"))
        assertTrue(selector.contains("QualityDataHelper.getTargetQuality(profile)"))
        assertTrue(selector.contains("QualityDataHelper.setTargetQuality(profile"))
        assertTrue(selector.contains("nextFocusUpId"))
        assertTrue(selector.contains("nextFocusDownId"))
    }
}
