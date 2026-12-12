package com.lagradost.cloudstream3.utils

/**
 * Per-profile extension visibility.
 *
 * Profiles already isolate preferences, watch state and bookmarks through
 * `DataStoreHelper`'s `${currentAccount}/...` keys. This adds the missing discovery boundary:
 * an installed extension can be hidden in one profile without deleting the file, unloading the
 * provider or changing any other profile.
 *
 * The store keys on the plugin file name because [com.lagradost.cloudstream3.plugins.PluginManager]
 * sets `BasePlugin.filename` and `MainAPI.sourcePlugin` to the plugin's absolute path; the file
 * name is the stable part across repository folders. Bundled providers have no `sourcePlugin`
 * and can never be hidden. This is a visibility filter, not a sandbox: hidden code can still be
 * reached through existing library entries or direct API use.
 */
internal object ProfilePluginVisibility {
    /** Normalizes a plugin path to the file name used as the visibility key. */
    fun pluginRef(path: String?): String? {
        val clean = path?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val name = clean.substringAfterLast('/').substringAfterLast('\\').trim()
        return name.ifEmpty { null }
    }

    fun normalize(refs: List<String>): List<String> =
        refs.mapNotNull { pluginRef(it) }.distinct()

    fun isHidden(hidden: List<String>, path: String?): Boolean {
        val ref = pluginRef(path) ?: return false
        return ref in normalize(hidden)
    }

    /** Adds the plugin to the hidden set, or removes it when already hidden. */
    fun toggle(hidden: List<String>, path: String?): List<String> {
        val current = normalize(hidden)
        val ref = pluginRef(path) ?: return current
        return if (ref in current) current - ref else current + ref
    }

    /** A provider is hidden when its owning plugin is hidden; bundled providers stay visible. */
    fun isProviderHidden(hidden: List<String>, sourcePlugin: String?): Boolean {
        val ref = pluginRef(sourcePlugin) ?: return false
        return ref in normalize(hidden)
    }
}
