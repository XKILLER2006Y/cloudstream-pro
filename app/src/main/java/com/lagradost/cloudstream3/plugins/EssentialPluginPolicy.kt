package com.lagradost.cloudstream3.plugins

/**
 * Product policy for the hard-coded "essential" plugin provisioning.
 *
 * Decision: automatic provisioning is **disabled by default**. It was a P1
 * finding because it installed third-party executable code on every normal
 * launch without consent, bypassing the normal repository/extension UI and
 * reinstalling plugins the user had deleted. Users can still install anything
 * through the existing repository flows; opting in only re-enables the old
 * convenience list.
 */
object EssentialPluginPolicy {
    const val OPT_IN_KEY = "essential_plugins_opt_in"
    const val DELETED_PLUGINS_KEY = "deleted_essential_plugins"

    val TARGETS = listOf(
        "SuperStream",
        "FourKHDHub",
        "UHDmoviesProvider",
        "Ultima",
        "ShowBox",
        "MovieBoxProvider",
        "AllWish",
        "AllMovieLandProvider",
        "AniKoto",
        "YTS",
    )

    fun isOptedIn(storedValue: Boolean?): Boolean = storedValue == true

    fun isEssential(name: String?): Boolean =
        name != null && TARGETS.any { it.equals(name, ignoreCase = true) }

    /**
     * Returns the targets that may be provisioned. Opt-in is checked first so
     * the default path never performs network or install work. Deleted targets
     * stay tombstoned until the user explicitly installs them again.
     */
    fun selectMissing(
        installed: Set<String>,
        deleted: Set<String>,
        optedIn: Boolean,
    ): List<String> {
        if (!optedIn) return emptyList()
        val installedLower = installed.mapTo(mutableSetOf()) { it.lowercase() }
        val deletedLower = deleted.mapTo(mutableSetOf()) { it.lowercase() }
        return TARGETS.filter { target ->
            target.lowercase() !in installedLower && target.lowercase() !in deletedLower
        }
    }
}
