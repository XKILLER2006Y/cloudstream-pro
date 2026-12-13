package com.lagradost.cloudstream3.plugins

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException

/**
 * Proves the extension pipeline on a device end to end: `manifest.json` parse,
 * dex load through `PathClassLoader`, provider registration, an HTTP round trip
 * through the app's own client, and unload.
 *
 * Why it exists: the provider tests in `ExampleInstrumentedTest` used to pass
 * vacuously. A fresh CI install has no extensions, so `APIHolder.allProviders`
 * was empty and "every provider works" was true because there were no providers.
 * The fixture extension (`:testplugin`) plus a loopback server removes the
 * vacuity: at least one provider exists and its requests have to reach a socket.
 */
@RunWith(AndroidJUnit4::class)
class ExtensionLoadTest {

    private lateinit var testContext: Context
    private lateinit var targetContext: Context
    private lateinit var server: FixtureHttpServer
    private lateinit var pluginFile: File

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        testContext = instrumentation.context
        targetContext = instrumentation.targetContext

        server = FixtureHttpServer()
        System.setProperty(FIXTURE_BASE_URL_PROPERTY, server.baseUrl)

        // Deliberately outside filesDir and noBackupFilesDir: for those two the
        // loader uses the file in place and marks it read-only, which makes the
        // next test's copy fail with EACCES. From anywhere else it copies into
        // noBackupFilesDir/secure_plugins itself, so this file stays writable.
        pluginFile = File(targetContext.cacheDir, "fixture-extension/$PLUGIN_ASSET")
        pluginFile.parentFile?.mkdirs()
        pluginFile.delete()
        val source = try {
            testContext.assets.open(PLUGIN_ASSET)
        } catch (e: FileNotFoundException) {
            throw AssertionError(
                "The fixture extension APK is missing from the androidTest assets. " +
                    "Build it first: ./gradlew :testplugin:assembleDebug && " +
                    "cp testplugin/build/outputs/apk/debug/testplugin-debug.apk " +
                    "app/src/androidTest/assets/$PLUGIN_ASSET",
                e
            )
        }
        source.use { input ->
            pluginFile.outputStream().use { output -> input.copyTo(output) }
        }
    }

    @After
    fun tearDown() {
        if (::pluginFile.isInitialized) {
            PluginManager.unloadPlugin(pluginFile.absolutePath)
        }
        System.clearProperty(FIXTURE_BASE_URL_PROPERTY)
        if (::server.isInitialized) server.close()
    }

    @Test
    fun loadRegistersAProviderFromThePluginFile() {
        assertTrue("PluginManager.loadPlugin returned false", loadPlugin())

        val provider = requireProvider()
        assertEquals(
            "The provider was not attributed to the fixture file; a bundled " +
                "provider of the same name would make this test meaningless.",
            pluginFile.absolutePath,
            provider.sourcePlugin
        )
    }

    @Test
    fun providerSearchesLoadsAndResolvesLinks() {
        assertTrue("PluginManager.loadPlugin returned false", loadPlugin())
        val provider = requireProvider()

        runBlocking {
            val results = requireNotNull(provider.search("fixture")) {
                "search() returned null; the fixture server was not reached"
            }
            assertEquals(1, results.size)
            assertEquals("fixture", results.single().name)

            val loaded = provider.load(results.single().url)
            assertTrue(
                "load() returned ${loaded?.javaClass?.name}, expected MovieLoadResponse",
                loaded is MovieLoadResponse
            )
            loaded as MovieLoadResponse

            val links = mutableListOf<ExtractorLink>()
            val resolved = provider.loadLinks(loaded.dataUrl, false, {}, { links.add(it) })
            assertTrue("loadLinks() returned false", resolved)
            assertEquals(1, links.size)
            assertEquals("${server.baseUrl}/stream/fixture", links.single().url)
        }

        assertEquals(
            "The provider results did not come from real requests",
            listOf("/search?q=fixture", "/watch/fixture", "/stream/fixture"),
            server.requestPaths()
        )
    }

    @Test
    fun unloadRemovesTheProviderAgain() {
        assertTrue("PluginManager.loadPlugin returned false", loadPlugin())
        requireProvider()

        PluginManager.unloadPlugin(pluginFile.absolutePath)

        assertNull("The provider survived unloadPlugin", provider())
        assertTrue(
            "Another provider still points at the fixture file after unload",
            APIHolder.allProviders.toList().none { it.sourcePlugin == pluginFile.absolutePath }
        )
    }

    private fun loadPlugin(): Boolean = runBlocking {
        PluginManager.loadPlugin(
            targetContext,
            pluginFile,
            PluginData(
                internalName = FIXTURE_INTERNAL_NAME,
                url = null,
                isOnline = false,
                filePath = pluginFile.absolutePath
            )
        )
    }

    private fun provider(): MainAPI? =
        APIHolder.allProviders.toList().firstOrNull { it.name == FIXTURE_PROVIDER_NAME }

    private fun requireProvider(): MainAPI = requireNotNull(provider()) {
        "FixtureProvider is not registered; registered providers: " +
            APIHolder.allProviders.toList().map { it.name }
    }

    private companion object {
        const val PLUGIN_ASSET = "fixture-plugin.apk"
        const val FIXTURE_INTERNAL_NAME = "fixture-extension"
        const val FIXTURE_PROVIDER_NAME = "FixtureProvider"

        /** Must match `FixtureProvider.FIXTURE_BASE_URL_PROPERTY` in `:testplugin`. */
        const val FIXTURE_BASE_URL_PROPERTY = "cloudstream.fixture.baseUrl"
    }
}
