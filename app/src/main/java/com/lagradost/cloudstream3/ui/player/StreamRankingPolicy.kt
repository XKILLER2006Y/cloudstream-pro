package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.StreamProbeResult
import com.lagradost.cloudstream3.utils.ExtractorLink

/**
 * Classification of a stream's audio language relative to the active preferred languages.
 * Ordinal order is intentional: OTHER < NEUTRAL < PREFERRED.
 */
enum class LinkLanguageTier {
    OTHER,
    NEUTRAL,
    PREFERRED,
}

/**
 * Pure ranking signals for one stream. All Android-dependent values are resolved by the
 * caller so the sorting policy stays unit-testable on a plain JVM.
 */
data class StreamRankSignals(
    val link: ExtractorLink?,
    val priority: Int,
    val probe: StreamProbeResult? = null,
    val isErrored: Boolean = false,
    val shouldUseLink: Boolean = true,
    val adaptiveBonus: Int = 0,
    val compatibilityAdjustment: Int = 0,
    val baseContentAdjustment: Int = 0,
    val probeFallbackScore: Int = 0,
    val isCurrentProvider: Boolean = false,
)

data class StreamRankConfig(
    val targetQuality: Int,
    val preferredLangs: Set<String>,
    val sourceRegex: Regex? = null,
    val regexPriority: Int = 0,
)

/**
 * Single ranking policy shared by the player's target-quality sort and the All Extensions page.
 *
 * Tier order (best first):
 * 1. Available links before dead/errored/hidden links.
 * 2. Current provider links before other providers (when flagged).
 * 3. Preferred audio language, then neutral/untagged/multi-audio, then explicit other languages.
 * 4. Exact target quality match, when a target is set.
 * 5. Measured alive RTT ascending; unprobed/pending links follow measured links.
 * 6. Existing profile score tie-breakers.
 */
internal object StreamRankingPolicy {
    /**
     * Preferred audio languages derived from the active provider language and the explicit
     * preferred audio track language. Shared by the source picker sort and All Extensions.
     */
    fun resolvePreferredLanguages(
        providerLang: String?,
        preferredAudioTrackLanguage: String?,
    ): Set<String> = buildSet {
        providerLang
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() && it != "uni" }
            ?.let { add(it) }
        preferredAudioTrackLanguage
            ?.substringBefore('-')
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?.let { add(it) }
    }

    /** True when a parsed MB file size is known and exceeds the profile's max size. */
    fun isOverMaxFileSize(linkName: String?, maxFileSizeMb: Int): Boolean {
        if (maxFileSizeMb <= 0) return false
        val parsedSizeMb = parseSizeInMb(linkName) ?: return false
        return parsedSizeMb > maxFileSizeMb
    }

    /** Profile priority with the legacy max-size penalty applied. */
    fun adjustedPriority(priority: Int, isOverSize: Boolean): Int {
        return if (isOverSize) priority - 500_000 else priority
    }

    /** Shared hide contract for the source picker sort and All Extensions rows. */
    fun shouldHideLink(
        priority: Int,
        isErrored: Boolean,
        isDead: Boolean,
        isOverSize: Boolean,
        hideNegativeSources: Boolean,
        hideErrorSources: Boolean,
    ): Boolean {
        return (hideNegativeSources && priority < 0) ||
            (hideErrorSources && (isErrored || isDead)) ||
            isOverSize
    }

    /**
     * Cache key for [VideoState.sortLinks]. Includes the target quality so changing the
     * target invalidates cached ordering even before the explicit cache clear runs.
     */
    fun buildSortCacheKey(
        qualityProfile: Int,
        maxFileSizeMb: Int,
        preferredLangs: Set<String>,
        targetQuality: Int,
        sourceRegex: String,
        regex: Regex?,
        regexPriority: Int,
    ): String {
        val preferredLangsKey = preferredLangs.sorted().joinToString(",")
        return buildString {
            append(qualityProfile).append('|').append(maxFileSizeMb).append('|')
                .append(preferredLangsKey).append('|').append(targetQuality)
            if (regex != null) append('|').append(sourceRegex.trim()).append('|').append(regexPriority)
        }
    }

    /** Parses a comma-separated source regex profile setting. Invalid patterns disable the boost. */
    fun parseSourceRegex(sourceRegex: String): Regex? {
        val pattern = sourceRegex.trim().takeIf { it.isNotEmpty() } ?: return null
        val joined = pattern.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("|")
            .takeIf { it.isNotEmpty() }
            ?: return null
        return runCatching { Regex(joined, RegexOption.IGNORE_CASE) }.getOrNull()
    }

    private val REGIONAL_DUB_REGEXES = mapOf(
        "hi" to Regex("""(?<![a-z])(hindi|hin)(?![a-z])""", RegexOption.IGNORE_CASE),
        "en" to Regex("""(?<![a-z])(english|eng)(?![a-z])""", RegexOption.IGNORE_CASE),
        "ta" to Regex("""(?<![a-z])(tamil|tam)(?![a-z])""", RegexOption.IGNORE_CASE),
        "te" to Regex("""(?<![a-z])(telugu|tel)(?![a-z])""", RegexOption.IGNORE_CASE),
        "ml" to Regex("""(?<![a-z])(malayalam|mal)(?![a-z])""", RegexOption.IGNORE_CASE),
        "kn" to Regex("""(?<![a-z])(kannada|kan)(?![a-z])""", RegexOption.IGNORE_CASE),
        "bn" to Regex("""(?<![a-z])(bengali|bangla|ben)(?![a-z])""", RegexOption.IGNORE_CASE),
        "mr" to Regex("""(?<![a-z])(marathi|mar)(?![a-z])""", RegexOption.IGNORE_CASE),
        "pa" to Regex("""(?<![a-z])(punjabi|pan)(?![a-z])""", RegexOption.IGNORE_CASE),
    )

    private val MULTI_AUDIO_REGEX = Regex(
        """(?<![a-z])(dual[\s._-]?audio|multi[\s._-]?audio|multi[\s._-]?sub)(?![a-z])""",
        RegexOption.IGNORE_CASE
    )

    private data class RankKey(
        val excluded: Int,
        val currentProviderRank: Int,
        val languageRank: Int,
        val targetRank: Int,
        val pingClass: Int,
        val rttMs: Long,
        val tieScore: Int,
    )

    /**
     * Returns the audio-language tier for [link].
     * Neutral when no preferred languages are configured, when the link is multi-audio,
     * or when no explicit regional language is tagged.
     */
    fun classifyLanguage(
        link: ExtractorLink?,
        preferredLangs: Set<String>,
    ): LinkLanguageTier {
        if (link == null || preferredLangs.isEmpty()) return LinkLanguageTier.NEUTRAL
        val label = "${link.name} ${link.source}"
        if (MULTI_AUDIO_REGEX.containsMatchIn(label)) return LinkLanguageTier.NEUTRAL

        val matchedPreferred = preferredLangs.any { code ->
            REGIONAL_DUB_REGEXES[code]?.containsMatchIn(label) == true
        }
        if (matchedPreferred) return LinkLanguageTier.PREFERRED

        val hasOtherSpecificLang = REGIONAL_DUB_REGEXES.entries.any { (code, regex) ->
            code !in preferredLangs && regex.containsMatchIn(label)
        }
        return if (hasOtherSpecificLang) LinkLanguageTier.OTHER else LinkLanguageTier.NEUTRAL
    }

    /** Cam/release content adjustment without language. Keeps legacy numeric magnitudes. */
    fun computeBaseContentAdjustment(link: ExtractorLink?): Int {
        if (link == null) return 0
        val label = "${link.name} ${link.source}"
        return when {
            GhostScanner.isLowQualityCamLabel(label, link.url) -> -60_000
            GhostScanner.isHighQualityReleaseLabel(label) -> 2_500
            else -> 0
        }
    }

    /** Legacy language adjustment preserving original numeric values. */
    fun computeLanguageAdjustment(link: ExtractorLink?, preferredLangs: Set<String>): Int {
        if (preferredLangs.isEmpty()) return 0
        return when (classifyLanguage(link, preferredLangs)) {
            LinkLanguageTier.PREFERRED -> 12_000
            LinkLanguageTier.OTHER -> -10_000
            LinkLanguageTier.NEUTRAL -> 0
        }
    }

    /** Legacy combined adjustment retained for existing callers and tests. */
    fun computeLinkContentAdjustment(
        link: ExtractorLink?,
        preferredLangs: Set<String>,
    ): Int = computeBaseContentAdjustment(link) + computeLanguageAdjustment(link, preferredLangs)

    private fun hasMeasuredAliveRtt(probe: StreamProbeResult?): Boolean {
        return probe != null && !probe.isDead && probe.rttMs >= 0L
    }

    private fun rankKey(signals: StreamRankSignals, config: StreamRankConfig): RankKey {
        val dead = signals.probe?.isDead == true || signals.isErrored
        val excluded = if (dead || !signals.shouldUseLink) 1 else 0
        val currentProviderRank = if (signals.isCurrentProvider) 1 else 0
        val languageRank = classifyLanguage(signals.link, config.preferredLangs).ordinal
        val targetRank = if (
            config.targetQuality != 0 &&
            !dead &&
            signals.link?.quality == config.targetQuality
        ) 1 else 0
        val measuredPing = hasMeasuredAliveRtt(signals.probe) && !dead
        val pingClass = if (measuredPing) 0 else 1
        val rtt = if (measuredPing) signals.probe!!.rttMs else Long.MAX_VALUE

        val probeScore = signals.probe?.score ?: signals.probeFallbackScore
        val regexBoost = if (
            config.sourceRegex != null &&
            config.regexPriority > 0 &&
            signals.shouldUseLink &&
            config.sourceRegex.containsMatchIn(signals.link?.name ?: "")
        ) {
            config.regexPriority * 1000
        } else {
            0
        }
        val tieScore = signals.priority * 10_000 +
            probeScore +
            signals.adaptiveBonus +
            signals.compatibilityAdjustment +
            signals.baseContentAdjustment +
            regexBoost

        return RankKey(
            excluded = excluded,
            currentProviderRank = currentProviderRank,
            languageRank = languageRank,
            targetRank = targetRank,
            pingClass = pingClass,
            rttMs = rtt,
            tieScore = tieScore,
        )
    }

    private fun compareKeys(a: RankKey, b: RankKey): Int {
        var cmp = a.excluded.compareTo(b.excluded)
        if (cmp != 0) return cmp
        cmp = b.currentProviderRank.compareTo(a.currentProviderRank)
        if (cmp != 0) return cmp
        cmp = b.languageRank.compareTo(a.languageRank)
        if (cmp != 0) return cmp
        cmp = b.targetRank.compareTo(a.targetRank)
        if (cmp != 0) return cmp
        cmp = a.pingClass.compareTo(b.pingClass)
        if (cmp != 0) return cmp
        cmp = a.rttMs.compareTo(b.rttMs)
        if (cmp != 0) return cmp
        return b.tieScore.compareTo(a.tieScore)
    }

    fun <T> sort(
        items: List<T>,
        config: StreamRankConfig,
        signalsOf: (T) -> StreamRankSignals,
    ): List<T> {
        if (items.size <= 1) return items
        val keyed = items.map { item -> item to rankKey(signalsOf(item), config) }
        return keyed.sortedWith { left, right -> compareKeys(left.second, right.second) }
            .map { it.first }
    }
}
