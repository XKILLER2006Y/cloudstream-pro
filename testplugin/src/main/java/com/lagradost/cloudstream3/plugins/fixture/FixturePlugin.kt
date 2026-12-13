package com.lagradost.cloudstream3.plugins.fixture

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

/**
 * Named in `manifest.json` at the APK root, which is how the loader finds it:
 * `PathClassLoader(pluginFile, host)` then
 * `getDeclaredConstructor().newInstance()` then `load()`.
 *
 * It extends [BasePlugin] rather than the app-side `Plugin` so the fixture
 * compiles against the cross-platform surface only: the fixture module has no
 * dependency on `:app` (an application module cannot be a compile dependency),
 * and this is the same `load()` path a library-only extension takes.
 */
@CloudstreamPlugin
class FixturePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(FixtureProvider())
    }
}
