package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.plugins.PluginDownloadSecurity
import com.lagradost.cloudstream3.plugins.Sha256HashState
import com.lagradost.cloudstream3.ui.settings.extensions.PluginsViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Issue #121: plugin downloads must surface a specific missing/malformed hash
 * reason in the extensions UI while DS-04 still rejects before any network call.
 */
class PluginHashDownloadUxTest {
    private val validHex = "0f".repeat(32)
    private val canonicalHash = "sha256-$validHex"

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("../..", relativePath),
        )
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun readProjectFile(relativePath: String): String =
        resolveProjectFile(relativePath).readText().replace("\r\n", "\n")

    @Test
    fun classifySha256_nullAndBlank_areMissing() {
        assertEquals(Sha256HashState.Missing, PluginDownloadSecurity.classifySha256(null))
        assertEquals(Sha256HashState.Missing, PluginDownloadSecurity.classifySha256(""))
        assertEquals(Sha256HashState.Missing, PluginDownloadSecurity.classifySha256("   "))
        assertEquals(Sha256HashState.Missing, PluginDownloadSecurity.classifySha256("\t\n"))
    }

    @Test
    fun classifySha256_malformedValues_areMalformed() {
        assertEquals(
            Sha256HashState.Malformed,
            PluginDownloadSecurity.classifySha256("sha256-1234"),
        )
        assertEquals(
            Sha256HashState.Malformed,
            PluginDownloadSecurity.classifySha256("sha256:${"0f".repeat(31)}"),
        )
        assertEquals(
            Sha256HashState.Malformed,
            PluginDownloadSecurity.classifySha256("sha256:${"0f".repeat(33)}"),
        )
        assertEquals(
            Sha256HashState.Malformed,
            PluginDownloadSecurity.classifySha256("sha256-${"gg".repeat(32)}"),
        )
        assertEquals(
            Sha256HashState.Malformed,
            PluginDownloadSecurity.classifySha256("md5-${"0f".repeat(32)}"),
        )
    }

    @Test
    fun classifySha256_validPrefixedAndRawForms_canonicalize() {
        val upperHex = "0F".repeat(32)
        assertEquals(
            Sha256HashState.Valid(canonicalHash),
            PluginDownloadSecurity.classifySha256("sha256-$upperHex"),
        )
        assertEquals(
            Sha256HashState.Valid(canonicalHash),
            PluginDownloadSecurity.classifySha256("sha256:${upperHex.lowercase()}"),
        )
        assertEquals(
            Sha256HashState.Valid(canonicalHash),
            PluginDownloadSecurity.classifySha256(upperHex),
        )
        assertEquals(
            Sha256HashState.Valid(canonicalHash),
            PluginDownloadSecurity.classifySha256("  SHA256:$upperHex  "),
        )
    }

    @Test
    fun requireSha256_preservesCanonicalAndRejectionBehavior() {
        assertEquals(canonicalHash, PluginDownloadSecurity.requireSha256(validHex))
        assertEquals(
            canonicalHash,
            PluginDownloadSecurity.requireSha256("sha256-${"0F".repeat(32)}"),
        )
        assertEquals(
            canonicalHash,
            PluginDownloadSecurity.requireSha256("sha256:$validHex"),
        )

        val missing = runCatching { PluginDownloadSecurity.requireSha256(null) }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        assertTrue(missing?.message?.contains("missing") == true)

        val blank = runCatching { PluginDownloadSecurity.requireSha256("  ") }.exceptionOrNull()
        assertTrue(blank is IllegalArgumentException)
        assertTrue(blank?.message?.contains("missing") == true)

        val malformed = runCatching {
            PluginDownloadSecurity.requireSha256("sha256-1234")
        }.exceptionOrNull()
        assertTrue(malformed is IllegalArgumentException)
        assertTrue(malformed?.message?.contains("Malformed") == true)
    }

    @Test
    fun hashErrorResource_mapsMissingAndMalformedToDistinctStrings() {
        assertNull(PluginsViewModel.hashErrorResource(canonicalHash))
        assertNull(PluginsViewModel.hashErrorResource("sha256:$validHex"))
        assertEquals(
            R.string.plugin_missing_hash,
            PluginsViewModel.hashErrorResource(null),
        )
        assertEquals(
            R.string.plugin_missing_hash,
            PluginsViewModel.hashErrorResource("   "),
        )
        assertEquals(
            R.string.plugin_invalid_hash,
            PluginsViewModel.hashErrorResource("sha256-1234"),
        )
        assertEquals(
            R.string.plugin_invalid_hash,
            PluginsViewModel.hashErrorResource("sha256-${"gg".repeat(32)}"),
        )
    }

    @Test
    fun preflightByHash_keepsValidEntriesAndReportsFirstBlockedReason() {
        val validColon = "sha256:${"Ab".repeat(32)}"
        val validDash = canonicalHash

        val withMissing = PluginsViewModel.preflightByHash(
            listOf(
                "valid1" to validColon,
                "blocked" to null,
                "valid2" to validDash,
                "bad" to "sha256-1234",
            )
        ) { it.second }
        assertEquals(listOf("valid1", "valid2"), withMissing.downloadable.map { it.first })
        assertEquals(R.string.plugin_missing_hash, withMissing.blockedErrorRes)

        val withMalformedFirst = PluginsViewModel.preflightByHash(
            listOf(
                "valid" to validDash,
                "bad" to "sha256-1234",
                "blank" to "  ",
            )
        ) { it.second }
        assertEquals(listOf("valid"), withMalformedFirst.downloadable.map { it.first })
        assertEquals(R.string.plugin_invalid_hash, withMalformedFirst.blockedErrorRes)

        val allValid = PluginsViewModel.preflightByHash(
            listOf("a" to validColon, "b" to validDash)
        ) { it.second }
        assertEquals(listOf("a", "b"), allValid.downloadable.map { it.first })
        assertNull(allValid.blockedErrorRes)
    }

    @Test
    fun extensionsUi_preflightsSingleInstallAndDownloadAllBeforeDownload() {
        val viewModel = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/PluginsViewModel.kt"
        )

        val singleStart = viewModel.indexOf("fun handlePluginAction(")
        val singleEnd = viewModel.indexOf("private suspend fun updatePluginListPrivate", singleStart)
        assertTrue(singleStart >= 0 && singleEnd > singleStart)
        val singleInstall = viewModel.substring(singleStart, singleEnd)
        assertTrue(singleInstall.contains("val hashError = if (exists) null else hashErrorResource(metadata.fileHash)"))
        assertTrue(singleInstall.contains("hashError != null -> false to hashError"))
        assertTrue(singleInstall.contains("hashError != null -> showToast(hashError, Toast.LENGTH_SHORT)"))
        assertTrue(singleInstall.contains("else -> showToast(R.string.error, Toast.LENGTH_SHORT)"))
        val singleHashIndex = singleInstall.indexOf("hashErrorResource(metadata.fileHash)")
        val singleDownloadIndex = singleInstall.indexOf("PluginManager.downloadPlugin(")
        assertTrue(singleHashIndex >= 0 && singleDownloadIndex > singleHashIndex)

        val batchStart = viewModel.indexOf("fun downloadAll(")
        val batchEnd = singleStart
        assertTrue(batchStart >= 0 && batchEnd > batchStart)
        val batchDownload = viewModel.substring(batchStart, batchEnd)
        assertTrue(batchDownload.contains("val preflight = preflightByHash(pending) { it.plugin.fileHash }"))
        assertTrue(batchDownload.contains("val downloadable = preflight.downloadable"))
        assertTrue(batchDownload.contains("downloadable.amap"))
        assertTrue(batchDownload.contains("showToast(hashFailureRes, Toast.LENGTH_SHORT)"))
        assertTrue(batchDownload.contains("hashFailureRes ?: R.string.download_failed"))
        val batchPreflightIndex = batchDownload.indexOf("preflightByHash(pending)")
        val batchDownloadIndex = batchDownload.indexOf("PluginManager.downloadPlugin(")
        assertTrue(batchPreflightIndex >= 0 && batchDownloadIndex > batchPreflightIndex)
    }

    @Test
    fun stringsAndDownloadPolicy_coverSpecificHashMessagesAndRejectBeforeNetwork() {
        val strings = readProjectFile("app/src/main/res/values/strings.xml")
        val missingString = Regex(
            """<string name="plugin_missing_hash">([^<]+)</string>"""
        ).find(strings)?.groupValues?.get(1)
        val invalidString = Regex(
            """<string name="plugin_invalid_hash">([^<]+)</string>"""
        ).find(strings)?.groupValues?.get(1)
        assertNotNull(missingString)
        assertNotNull(invalidString)
        assertTrue(missingString!!.contains("SHA-256"))
        assertTrue(missingString.contains("maintainer", ignoreCase = true))
        assertTrue(invalidString!!.contains("invalid", ignoreCase = true))
        assertTrue(invalidString.contains("SHA-256"))
        assertTrue(missingString != invalidString)

        val security = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/plugins/PluginDownloadSecurity.kt"
        )
        assertTrue(security.contains("fun classifySha256(expectedHash: String?): Sha256HashState"))
        assertTrue(security.contains("is Sha256HashState.Valid -> state.canonicalHash"))

        val repositoryManager = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/plugins/RepositoryManager.kt"
        )
        val repositoryDownloadStart = repositoryManager.indexOf("suspend fun downloadPluginToFile(")
        assertTrue(repositoryDownloadStart >= 0)
        val repositoryDownload = repositoryManager.substring(repositoryDownloadStart)
        val httpsIndex = repositoryDownload.indexOf(
            "PluginDownloadSecurity.requireHttpsUrl(convertRawGitUrl(pluginUrl))"
        )
        val hashIndex = repositoryDownload.indexOf(
            "PluginDownloadSecurity.requireSha256(expectedFileHash)"
        )
        val networkIndex = repositoryDownload.indexOf("app.get(secureUrl)")
        assertTrue(httpsIndex >= 0 && hashIndex > httpsIndex && networkIndex > hashIndex)

        val androidRepositoryManager = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/AndroidRepositoryManager.kt"
        )
        val androidDownloadStart = androidRepositoryManager.indexOf("override suspend fun downloadPlugin(")
        assertTrue(androidDownloadStart >= 0)
        val androidDownload = androidRepositoryManager.substring(androidDownloadStart)
        val androidHttpsIndex = androidDownload.indexOf(
            "PluginDownloadSecurity.requireHttpsUrl(convertRawGitUrl(source.pluginUrl))"
        )
        val androidHashIndex = androidDownload.indexOf(
            "PluginDownloadSecurity.classifySha256(source.rawHash)"
        )
        val androidNetworkIndex = androidDownload.indexOf("app.get(secureUrl)")
        assertTrue(androidHttpsIndex >= 0 && androidHashIndex > androidHttpsIndex)
        assertTrue(androidNetworkIndex > androidHashIndex)
        assertTrue(androidDownload.contains("R.string.plugin_missing_hash"))
        assertTrue(androidDownload.contains("R.string.plugin_invalid_hash"))
        assertTrue(androidDownload.contains("throw ErrorLoadingException(context.getString(hashErrorRes))"))
        assertTrue(!androidDownload.contains("MegaRepo"))
    }
}
