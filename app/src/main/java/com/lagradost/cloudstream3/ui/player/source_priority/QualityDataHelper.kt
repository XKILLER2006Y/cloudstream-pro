package com.lagradost.cloudstream3.ui.player.source_priority

import androidx.annotation.StringRes
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import java.util.concurrent.ConcurrentHashMap
import kotlin.also
import kotlin.math.abs

object QualityDataHelper {
    private const val VIDEO_SOURCE_PRIORITY = "video_source_priority"
    private const val VIDEO_PROFILE_NAME = "video_profile_name"
    private const val VIDEO_QUALITY_PRIORITY = "video_quality_priority"
    const val VIDEO_PROFILE_SETTINGS = "video_profile_settings"

    // Old key only supporting one type per profile
    @Deprecated("Changed to support multiple types per profile")
    private const val VIDEO_PROFILE_TYPE = "video_profile_type"
    // New key supporting more than one type per profile

    private const val VIDEO_PROFILE_TYPES = "video_profile_types_2"
    internal const val VIDEO_TARGET_QUALITY = "video_target_quality"
    internal const val TARGET_QUALITY_KEY = "target_quality"
    private const val DEFAULT_SOURCE_PRIORITY = 1

    /** Selectable target qualities; Auto (0) is implicit and Qualities.Unknown (400) is excluded. */
    val TARGET_QUALITY_VALUES: List<Int> = listOf(
        Qualities.P2160.value,
        Qualities.P1440.value,
        Qualities.P1080.value,
        Qualities.P720.value,
        Qualities.P480.value,
        Qualities.P360.value,
        Qualities.P240.value,
        Qualities.P144.value,
    )

    /** Normalizes a stored/requested target to a valid selectable quality or 0 for Auto. */
    fun normalizeTargetQuality(qualityValue: Int?): Int {
        if (qualityValue == null) return 0
        return if (qualityValue in TARGET_QUALITY_VALUES) qualityValue else 0
    }

    internal fun targetQualityFolder(profile: Int, account: String = currentAccount): String {
        return "$account/$VIDEO_TARGET_QUALITY/$profile"
    }

    fun getTargetQuality(profile: Int): Int {
        val folder = targetQualityFolder(profile)
        return normalizeTargetQuality(getKey<Int>(folder, TARGET_QUALITY_KEY) ?: 0)
    }

    fun setTargetQuality(profile: Int, qualityValue: Int) {
        val folder = targetQualityFolder(profile)
        val normalized = normalizeTargetQuality(qualityValue)
        if (normalized == 0) {
            removeKey(folder, TARGET_QUALITY_KEY)
        } else {
            setKey(folder, TARGET_QUALITY_KEY, normalized)
        }
    }

    /**
     * Automatically skip loading links once this priority is reached (720p=6, 1080p=7, 4K=9)
     **/
    const val AUTO_SKIP_PRIORITY = 7

    /**
     * Must be higher than amount of QualityProfileTypes
     **/
    private const val PROFILE_COUNT = 7

    /**
     * Unique guarantees that there will always be one of this type in the profile list.
     **/
    enum class QualityProfileType(@StringRes val stringRes: Int, val unique: Boolean) {
        None(R.string.none, false),
        WiFi(R.string.wifi, true),
        Data(R.string.mobile_data, true),
        Download(R.string.download, true)
    }

    data class QualityProfile(
        val name: UiText,
        val id: Int,
        val types: Set<QualityProfileType>
    )

    // Map account, profile and name to priority
    val sourcePriorityCache: ConcurrentHashMap<String, ConcurrentHashMap<Int, ConcurrentHashMap<String, Int>>> = ConcurrentHashMap()

    fun getSourcePriority(profile: Int, name: String?): Int {
        if (name == null) return DEFAULT_SOURCE_PRIORITY
        val accountKey = currentAccount

        return sourcePriorityCache[accountKey]?.get(profile)?.get(name) ?: (getKey<Int>(
            "$accountKey/$VIDEO_SOURCE_PRIORITY/$profile",
            name,
            DEFAULT_SOURCE_PRIORITY
        ) ?: DEFAULT_SOURCE_PRIORITY).also {
            val accountMap = sourcePriorityCache.getOrPut(accountKey) { ConcurrentHashMap() }
            val map = accountMap.getOrPut(profile) { ConcurrentHashMap() }
            map[name] = it
        }
    }

    fun getAllSourcePriorityNames(profile: Int): List<String> {
        val folder = "$currentAccount/$VIDEO_SOURCE_PRIORITY/$profile"
        return getKeys(folder)?.map { key ->
            key.substringAfter("$folder/")
        } ?: emptyList()
    }

    fun setSourcePriority(profile: Int, name: String, priority: Int) {
        val accountKey = currentAccount
        val folder = "$accountKey/$VIDEO_SOURCE_PRIORITY/$profile"
        // Prevent unnecessary keys
        if (priority == DEFAULT_SOURCE_PRIORITY) {
            removeKey(folder, name)
        } else {
            setKey(folder, name, priority)
        }

        sourcePriorityCache
            .getOrPut(accountKey) { ConcurrentHashMap() }
            .getOrPut(profile) { ConcurrentHashMap() }[name] = priority
    }

    fun setProfileName(profile: Int, name: String?) {
        val path = "$currentAccount/$VIDEO_PROFILE_NAME/$profile"
        if (name == null) {
            removeKey(path)
        } else {
            setKey(path, name.trim())
        }
    }

    fun getProfileName(profile: Int): UiText {
        return getKey<String>("$currentAccount/$VIDEO_PROFILE_NAME/$profile")?.let { txt(it) }
            ?: txt(R.string.profile_number, profile)
    }

    // Map account, profile and quality to priority
    val qualityPriorityCache: ConcurrentHashMap<String, ConcurrentHashMap<Int, ConcurrentHashMap<Qualities, Int>>> = ConcurrentHashMap()
    fun getQualityPriority(profile: Int, quality: Qualities): Int {
        val accountKey = currentAccount
        return qualityPriorityCache[accountKey]?.get(profile)?.get(quality) ?: (getKey<Int>(
            "$accountKey/$VIDEO_QUALITY_PRIORITY/$profile",
            quality.value.toString(),
            quality.defaultPriority
        )?.also {
            val accountMap = qualityPriorityCache.getOrPut(accountKey) { ConcurrentHashMap() }
            val map = accountMap.getOrPut(profile) { ConcurrentHashMap() }
            map[quality] = it
        }) ?: quality.defaultPriority
    }

    fun setQualityPriority(profile: Int, quality: Qualities, priority: Int) {
        val accountKey = currentAccount
        setKey(
            "$accountKey/$VIDEO_QUALITY_PRIORITY/$profile",
            quality.value.toString(),
            priority
        )
        qualityPriorityCache
            .getOrPut(accountKey) { ConcurrentHashMap() }
            .getOrPut(profile) { ConcurrentHashMap() }[quality] = priority
    }

    fun <T> setProfileSetting(profile: Int, setting: ProfileSettings<T>, value: T) {
        val folder = "$currentAccount/$VIDEO_PROFILE_SETTINGS/$profile"
        // Prevent unnecessary keys
        if (value == setting.defaultValue) {
            removeKey(folder, setting.key)
        } else {
            setKey(folder, setting.key, value)
        }
    }

    inline fun <reified T : Any> getProfileSetting(profile: Int, setting: ProfileSettings<T>): T {
        val folder = "$currentAccount/$VIDEO_PROFILE_SETTINGS/$profile"
        val value = getKey<T>(folder, setting.key)
        return value ?: setting.defaultValue
    }

    @Suppress("DEPRECATION")
    fun getQualityProfileTypes(profile: Int): Set<QualityProfileType> {
        val newKey = "$currentAccount/$VIDEO_PROFILE_TYPES/$profile"
        // Use arrays for to make with work with setKey properly (weird crashes otherwise)
        val newProfiles = getKey<Array<QualityProfileType>>(newKey)?.toSet()

        // Migrate to new profile key
        if (newProfiles == null) {
            val oldProfile =
                getKey<QualityProfileType>("$currentAccount/$VIDEO_PROFILE_TYPE/$profile")
            val newSet = oldProfile?.let { arrayOf(it) } ?: arrayOf()
            setKey(newKey, newSet)
            return newSet.toSet()
        } else {
            return newProfiles
        }
    }

    fun addQualityProfileType(profile: Int, type: QualityProfileType) {
        val path = "$currentAccount/$VIDEO_PROFILE_TYPES/$profile"
        val currentTypes = getQualityProfileTypes(profile)

        if (type != QualityProfileType.None) {
            setKey(path, (currentTypes + type).toTypedArray())
        }
    }

    fun removeQualityProfileType(profile: Int, type: QualityProfileType) {
        val path = "$currentAccount/$VIDEO_PROFILE_TYPES/$profile"
        val currentTypes = getQualityProfileTypes(profile)

        if (type != QualityProfileType.None) {
            setKey(path, (currentTypes - type).toTypedArray())
        }
    }

    /**
     * Gets all quality profiles, always includes one profile with WiFi and Data
     * Must under all circumstances at least return one profile
     **/
    fun getProfiles(): List<QualityProfile> {
        val availableTypes = QualityProfileType.entries.toMutableList()
        val profiles = (1..PROFILE_COUNT).map { profileNumber ->
            // Get the real type
            val types = getQualityProfileTypes(profileNumber)

            val uniqueTypes = types.mapNotNull { type ->
                // This makes it impossible to get more than one of each type
                if (type.unique && !availableTypes.remove(type)) {
                    null
                } else {
                    type
                }
            }.toSet()

            QualityProfile(
                getProfileName(profileNumber),
                profileNumber,
                uniqueTypes
            )
        }.toMutableList()

        /**
         * If no profile of this type exists: insert it on the earliest profile
         **/
        fun insertType(
            list: MutableList<QualityProfile>,
            type: QualityProfileType
        ) {
            if (list.any { it.types.contains(type) }) return

            synchronized(list) {
                val firstItem = list.firstOrNull() ?: return
                val fixedTypes = firstItem.types + type
                val fixedItem = firstItem.copy(types = fixedTypes)
                list.set(0, fixedItem)
            }
        }

        QualityProfileType.entries.forEach {
            if (it.unique) insertType(profiles, it)
        }

        debugAssert({
            !QualityProfileType.entries.all { type ->
                !type.unique || profiles.any { it.types.contains(type) }
            }
        }, { "All unique quality types do not exist" })

        debugAssert({
            profiles.isEmpty()
        }, { "No profiles!" })

        return profiles
    }

    fun getLinkPriority(
        qualityProfile: Int,
        linkData: ExtractorLink?
    ): Int {
        val qualityPriority = getQualityPriority(
            qualityProfile,
            closestQuality(linkData?.quality)
        )
        val sourcePriority = getSourcePriority(qualityProfile, linkData?.source)

        return qualityPriority + sourcePriority
    }

    fun closestQuality(target: Int?): Qualities {
        if (target == null) return Qualities.Unknown
        return Qualities.entries.minBy { abs(it.value - target) }
    }
}

sealed class ProfileSettings<T>(val key: String, val defaultValue: T) {
    object HideErrorSources : ProfileSettings<Boolean>("hide_error_sources", false)
    object HideNegativeSources : ProfileSettings<Boolean>("hide_negative_sources", false)
    object SourceRegex : ProfileSettings<String>("source_regex", "")
    object SourceRegexPriority : ProfileSettings<Int>("source_regex_priority", 0)
    object MaxFileSizeMb : ProfileSettings<Int>("max_file_size_mb", 0)
}
