package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.plugins.EssentialPluginPolicy
import com.lagradost.cloudstream3.plugins.LocalPluginSync
import com.lagradost.cloudstream3.plugins.LocalPluginSync.LegacyListing
import com.lagradost.cloudstream3.plugins.PluginDownloadSecurity
import com.lagradost.cloudstream3.plugins.RepositoryManager
import com.lagradost.cloudstream3.plugins.SafeModeDetection
import com.lagradost.cloudstream3.services.SubscriptionWorkerPolicy
import com.lagradost.cloudstream3.syncproviders.providers.SimklApi
import com.lagradost.cloudstream3.ui.player.DownloadedPlaybackPolicy
import com.lagradost.cloudstream3.utils.AppFileLocations
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.DelayedInstallLifetime
import com.lagradost.cloudstream3.utils.SecureStoreCipher
import com.lagradost.cloudstream3.utils.SecureStoreException
import com.lagradost.cloudstream3.utils.UpdateVerification
import com.lagradost.cloudstream3.utils.downloader.DownloadStartGate
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.DigestParseResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * JVM unit coverage for the batch 5 downloads/plugins/security hardening.
 * Pure helpers are tested behaviorally; no source-text assertions are used.
 */
class Batch5DownloadsPluginsSecurityTest {

    // ---- NET-04 / NET-06 / NET-07: start/cancel gate ----

    @Test
    fun startGate_cancelBeforeStart_winsAndBlocksStart() {
        val gate = DownloadStartGate()
        assertTrue(gate.cancel())
        assertTrue(gate.isCancelled)
        assertFalse(gate.tryStart())
    }

    @Test
    fun startGate_startBeforeCancel_claimsStartAndObserverSeesCancel() {
        val gate = DownloadStartGate()
        assertTrue(gate.tryStart())
        assertFalse(gate.cancel())
        assertTrue(gate.isCancelled)
    }

    @Test
    fun startGate_concurrentCancelAndStart_exactlyOneOrderingHolds() {
        repeat(200) {
            val gate = DownloadStartGate()
            val startResult = booleanArrayOf(true)
            val cancelResult = booleanArrayOf(true)
            val starter = Thread { startResult[0] = gate.tryStart() }
            val canceller = Thread { cancelResult[0] = gate.cancel() }
            starter.start()
            canceller.start()
            starter.join()
            canceller.join()
            // Either cancel won first (start false, cancel true, cancelled)
            // or start won first (start true, cancel false, still cancelled after).
            assertTrue(gate.isCancelled || cancelResult[0])
            assertFalse(startResult[0] && cancelResult[0])
        }
    }

    // ---- DS-03: update verification policy ----

    @Test
    fun requireHttps_acceptsHttpsAndRejectsCleartextOrMalformed() {
        assertEquals(
            "https://example.com/app.apk",
            UpdateVerification.requireHttps("https://example.com/app.apk")
        )
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.requireHttps("http://example.com/app.apk")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.requireHttps("https://user:pass@example.com/app.apk")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.requireHttps("https://")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.requireHttps(null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.requireHttps("not a url")
        }
    }

    @Test
    fun canonicalSha256_rejectsMissingUnsupportedAndWrongLength() {
        val bytes = ByteArray(32) { it.toByte() }
        val normalized = UpdateVerification.canonicalSha256(DigestPair("SHA-256", bytes))
        assertEquals("sha256", normalized.algorithm)
        assertArrayEquals(bytes, normalized.digest)

        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.canonicalSha256(null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.canonicalSha256(DigestPair("md5", bytes))
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.canonicalSha256(DigestPair("sha256", ByteArray(31)))
        }
    }

    @Test
    fun parseSha256Hex_requiresValidSha256Hex() {
        val hex = "ab".repeat(32)
        assertArrayEquals(
            ByteArray(32) { 0xab.toByte() },
            UpdateVerification.parseSha256Hex("sha256:$hex")
        )
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.parseSha256Hex(null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.parseSha256Hex("sha256:${"zz".repeat(32)}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.parseSha256Hex("md5:$hex")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateVerification.parseSha256Hex("sha256:abcd")
        }
    }

    @Test
    fun packageAndSignerMatching_failsClosed() {
        assertTrue(UpdateVerification.packageNamesMatch("com.example.app", "com.example.app"))
        assertFalse(UpdateVerification.packageNamesMatch("com.example.app", "com.evil.app"))
        assertFalse(UpdateVerification.packageNamesMatch("", ""))

        val a = byteArrayOf(1, 2, 3)
        val b = byteArrayOf(4, 5, 6)
        val c = byteArrayOf(7, 8, 9)
        assertTrue(UpdateVerification.signingCertificatesMatch(a, a))
        assertFalse(UpdateVerification.signingCertificatesMatch(a, b))
        assertFalse(UpdateVerification.signingCertificatesMatch(null, a))
        assertFalse(UpdateVerification.signingCertificatesMatch(a, null))
        assertTrue(UpdateVerification.signingCertificatesMatch(listOf(a, b), listOf(b, a)))
        assertFalse(UpdateVerification.signingCertificatesMatch(listOf(a), listOf(a, b)))
        assertFalse(UpdateVerification.signingCertificatesMatch(emptyList(), emptyList()))
        assertFalse(
            UpdateVerification.signingCertificatesMatch(listOf(a, a), listOf(a, c))
        )
    }

    // ---- DS-04: plugin download policy ----

    @Test
    fun pluginSecurity_requiresHttpsAndValidSha256() {
        val hex = "0F".repeat(32)
        assertEquals(
            "sha256-${"0f".repeat(32)}",
            PluginDownloadSecurity.requireSha256(hex)
        )
        assertEquals(
            "sha256-${"0f".repeat(32)}",
            PluginDownloadSecurity.requireSha256("sha256-$hex")
        )
        assertTrue(
            PluginDownloadSecurity.matches("sha256-$hex", "sha256:${hex.lowercase()}")
        )
        assertFalse(PluginDownloadSecurity.matches("sha256-$hex", "sha256-${"00".repeat(32)}"))
        assertFalse(PluginDownloadSecurity.matches(null, "sha256-$hex"))

        assertThrows(IllegalArgumentException::class.java) {
            PluginDownloadSecurity.requireSha256(null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginDownloadSecurity.requireSha256("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginDownloadSecurity.requireSha256("sha256-1234")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginDownloadSecurity.requireSha256("sha256-${"gg".repeat(32)}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginDownloadSecurity.requireHttpsUrl("http://example.com/plugin.cs3")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginDownloadSecurity.requireHttpsUrl("https://user:pass@example.com/plugin.cs3")
        }
        assertEquals(
            "https://example.com/plugin.cs3",
            PluginDownloadSecurity.requireHttpsUrl("https://example.com/plugin.cs3")
        )
    }

    @Test
    fun repositoryUrl_cleartextHttpRejectedBeforeNetwork() = runBlocking {
        assertNull(RepositoryManager.parseRepoUrl("http://example.com/repo.json"))
        assertNull(RepositoryManager.parseRepoUrl("http://raw.githubusercontent.com/a/b/main/repo.json"))
        assertNull(RepositoryManager.parseRepository("http://example.com/repo.json"))
        assertEquals(
            "https://example.com/repo.json",
            RepositoryManager.parseRepoUrl("example.com/repo.json")
        )
    }

    // ---- DS-09: local plugin sync/delete/prune ----

    private fun tempDir(): File =
        Files.createTempDirectory("cs-batch5-test").toFile().apply { deleteOnExit() }

    @Test
    fun localPluginSync_sameContentDetectsSameLengthChange() {
        val dir = tempDir()
        val first = File(dir, "first.cs3").apply { writeText("abcd") }
        val second = File(dir, "second.cs3").apply { writeText("abcd") }
        val third = File(dir, "third.cs3").apply { writeText("wxyz") }

        assertTrue(LocalPluginSync.sameContent(first, second))
        assertFalse(LocalPluginSync.sameContent(first, third))
        assertFalse(LocalPluginSync.sameContent(first, File(dir, "missing.cs3")))
    }

    @Test
    fun localPluginSync_planCopiesMissingUpdatedAndPrunesStaleMirrorsOnly() {
        val root = tempDir()
        val primary = File(root, "primary").apply { mkdirs() }
        val legacy = File(root, "legacy").apply { mkdirs() }

        val missing = File(legacy, "missing.cs3").apply { writeText("new") }
        val sameLength = File(legacy, "updated.cs3").apply { writeText("abcd") }
        val identical = File(legacy, "identical.cs3").apply { writeText("same") }

        File(primary, "updated.cs3").writeText("wxyz")
        File(primary, "identical.cs3").writeText("same")
        File(primary, "stale.cs3").writeText("old")
        File(primary, "untracked.cs3").writeText("user")

        val plan = LocalPluginSync.plan(
            primaryDirectory = primary,
            legacyFiles = listOf(missing, sameLength, identical),
            previouslyMirrored = setOf("stale.cs3", "identical.cs3"),
        )

        val copyNames = plan.copies.map { it.second.name }.toSet()
        assertEquals(setOf("missing.cs3", "updated.cs3"), copyNames)
        assertEquals(listOf("stale.cs3"), plan.prunes.map { it.name })
        assertEquals(setOf("missing.cs3", "updated.cs3", "identical.cs3"), plan.mirroredNames)
        assertFalse(plan.prunes.any { it.name == "untracked.cs3" })
        assertFalse(plan.prunes.any { it.name == "identical.cs3" })
    }

    @Test
    fun localPluginSync_deleteBothRemovesDestinationAndLegacySource() {
        val root = tempDir()
        val dest = File(root, "primary.cs3").apply { writeText("dest") }
        val source = File(root, "legacy.cs3").apply { writeText("source") }

        assertTrue(LocalPluginSync.deleteBoth(dest, source))
        assertFalse(dest.exists())
        assertFalse(source.exists())
        assertTrue(LocalPluginSync.deleteBoth(dest, source))

        val onlyDest = File(root, "only.cs3").apply { writeText("dest") }
        assertTrue(LocalPluginSync.deleteBoth(onlyDest, null))
        assertFalse(onlyDest.exists())
    }

    @Test
    fun localPluginSync_sha256UsesCanonicalPrefix() {
        val file = File(tempDir(), "hash.cs3").apply { writeText("payload") }
        val hash = LocalPluginSync.sha256(file)
        assertTrue(hash.matches(Regex("^sha256-[0-9a-f]{64}$")))
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("payload".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals("sha256-$expected", hash)
    }

    @Test
    fun localPluginSync_unreadableLegacyListingPreservesMirroredCopies() {
        val primary = tempDir()
        val mirrored = File(primary, "mirrored.cs3").apply { writeText("plugin") }
        val plan = LocalPluginSync.plan(
            primaryDirectory = primary,
            legacyListing = LegacyListing.Unreadable,
            previouslyMirrored = setOf("mirrored.cs3"),
        )

        assertTrue(plan.copies.isEmpty())
        assertTrue(plan.prunes.isEmpty())
        assertEquals(setOf("mirrored.cs3"), plan.mirroredNames)
        assertTrue(mirrored.exists())
    }

    @Test
    fun localPluginSync_absentLegacyDirectoryPrunesPreviouslyMirroredCopies() {
        val primary = tempDir()
        val mirrored = File(primary, "mirrored.cs3").apply { writeText("plugin") }
        val plan = LocalPluginSync.plan(
            primaryDirectory = primary,
            legacyListing = LegacyListing.Absent,
            previouslyMirrored = setOf("mirrored.cs3"),
        )

        assertTrue(plan.copies.isEmpty())
        assertEquals(listOf(mirrored), plan.prunes)
        assertTrue(plan.mirroredNames.isEmpty())
    }

    @Test
    fun localPluginSync_classifiesLegacyDirectoryAsReadableAbsentOrUnreadable() {
        val files = arrayOf(File("a.cs3"))
        assertEquals(
            LegacyListing.Readable(files.toList()),
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = true,
                listFiles = { files },
                parentListing = { error("parent must not be listed when directory exists") },
            )
        )
        assertEquals(
            LegacyListing.Absent,
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = false,
                listFiles = { error("must not list absent dir") },
                parentListing = { emptyArray() },
            )
        )
        assertEquals(
            LegacyListing.Unreadable,
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = true,
                listFiles = { null },
                parentListing = { emptyArray() },
            )
        )
        assertEquals(
            LegacyListing.Unreadable,
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = true,
                listFiles = { throw SecurityException("scoped storage") },
                parentListing = { emptyArray() },
            )
        )
        // Scoped storage can hide both exists() and the parent listing.
        assertEquals(
            LegacyListing.Unreadable,
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = false,
                listFiles = { null },
                parentListing = { null },
            )
        )
        assertEquals(
            LegacyListing.Unreadable,
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = null,
                listFiles = { null },
                parentListing = { emptyArray() },
            )
        )
        // The parent lists the directory even though exists() returned false;
        // do not prune based on an unreliable absence result.
        assertEquals(
            LegacyListing.Unreadable,
            LocalPluginSync.classifyLegacyDirectory(
                directoryName = "plugins",
                directoryExists = false,
                listFiles = { null },
                parentListing = { arrayOf(File("plugins")) },
            )
        )

        val missing = File(tempDir(), "does-not-exist")
        assertEquals(LegacyListing.Absent, LocalPluginSync.readLegacyDirectory(missing))
        // On scoped storage, a missing-looking public folder cannot prune mirrors.
        assertEquals(
            LegacyListing.Unreadable,
            LocalPluginSync.readLegacyDirectory(missing, legacyPublicStorageRestricted = true)
        )

        val readable = tempDir()
        File(readable, "x.cs3").writeText("x")
        val listing = LocalPluginSync.readLegacyDirectory(readable)
        assertTrue(listing is LegacyListing.Readable)
        assertEquals(listOf("x.cs3"), (listing as LegacyListing.Readable).files.map { it.name })
    }

    @Test
    fun localPluginSync_deleteBothRefusesPartialDeleteWhenSourceIsNotAFile() {
        val root = tempDir()
        val destination = File(root, "plugin.cs3").apply { writeText("dest") }
        val source = File(root, "source.cs3").apply { mkdirs() }
        val nested = File(source, "keep").apply { writeText("x") }

        assertFalse(LocalPluginSync.deleteBoth(destination, source))
        assertTrue(destination.exists())
        assertTrue(source.exists())

        nested.delete()
        source.delete()
    }

    @Test
    fun localPluginSync_deleteBothRefusesPartialDeleteWhenDestinationIsNotAFile() {
        val root = tempDir()
        val destination = File(root, "plugin.cs3").apply { mkdirs() }
        val nested = File(destination, "keep").apply { writeText("x") }
        val source = File(root, "source.cs3").apply { writeText("source") }

        assertFalse(LocalPluginSync.deleteBoth(destination, source))
        assertTrue(destination.exists())
        assertTrue(source.exists())

        nested.delete()
        destination.delete()
        source.delete()
    }

    // ---- DS-02: essential plugin provisioning is opt-in and respects deletion ----

    @Test
    fun essentialPolicy_defaultOffAndRespectsInstalledAndDeleted() {
        assertFalse(EssentialPluginPolicy.isOptedIn(null))
        assertFalse(EssentialPluginPolicy.isOptedIn(false))
        assertTrue(EssentialPluginPolicy.isOptedIn(true))

        assertTrue(
            EssentialPluginPolicy.selectMissing(emptySet(), emptySet(), optedIn = false).isEmpty()
        )

        val installed = setOf("superstream", "YTS")
        val deleted = setOf("fourkhdHub")
        val missing = EssentialPluginPolicy.selectMissing(installed, deleted, optedIn = true)
        assertFalse(missing.any { it.equals("SuperStream", ignoreCase = true) })
        assertFalse(missing.any { it.equals("YTS", ignoreCase = true) })
        assertFalse(missing.any { it.equals("FourKHDHub", ignoreCase = true) })
        assertEquals(EssentialPluginPolicy.TARGETS.size - installed.size - 1, missing.size)
        assertTrue(missing.contains("Ultima"))
    }

    // ---- DS-14: subscription worker safe-mode gate ----

    @Test
    fun subscriptionWorkerPolicy_skipsOnLastErrorOrSafeModeFile() {
        assertFalse(SubscriptionWorkerPolicy.shouldSkipPluginWork(null, false))
        assertTrue(SubscriptionWorkerPolicy.shouldSkipPluginWork("boom", false))
        assertTrue(SubscriptionWorkerPolicy.shouldSkipPluginWork(null, true))
        assertTrue(SubscriptionWorkerPolicy.shouldSkipPluginWork("boom", true))
    }

    @Test
    fun safeModeDetection_checksPublicAndAppSpecificLocations() {
        val publicFolder = tempDir()
        val appExternalFolder = tempDir()
        val appInternalFolder = tempDir()
        val folders = listOf(publicFolder, appExternalFolder, appInternalFolder)

        assertFalse(SafeModeDetection.hasSafeFile(folders))

        val externalMarker = File(appExternalFolder, "SAFE").apply { writeText("") }
        assertTrue(SafeModeDetection.hasSafeFile(folders))
        externalMarker.delete()

        val internalMarker = File(appInternalFolder, "safe").apply { mkdirs() }
        assertTrue(SafeModeDetection.hasSafeFile(folders))
        internalMarker.delete()

        assertFalse(
            SafeModeDetection.hasSafeFile(listOf(File(publicFolder, "missing"), appExternalFolder))
        )
        val publicMarker = File(publicFolder, "safe").apply { writeText("") }
        assertTrue(SafeModeDetection.hasSafeFile(folders))
        publicMarker.delete()
        assertFalse(SafeModeDetection.hasSafeFile(folders))

        val candidates = SafeModeDetection.candidateDirectories(
            publicFolder = publicFolder,
            appExternalFolder = appExternalFolder,
            appInternalFolder = appInternalFolder,
        )
        assertEquals(listOf(publicFolder, appExternalFolder, appInternalFolder), candidates)
        assertEquals(
            listOf(publicFolder, appExternalFolder),
            SafeModeDetection.candidateDirectories(publicFolder, appExternalFolder, null)
        )
    }

    // ---- MAN-01: downloaded playback scheme policy ----

    @Test
    fun playbackPolicy_rejectsFileLinksFromExternalCallers() {
        assertFalse(DownloadedPlaybackPolicy.isPlayableUrl("file:///data/data/secret.mp4"))
        assertFalse(DownloadedPlaybackPolicy.isPlayableUrl("FILE:///tmp/a.mp4"))
        assertFalse(DownloadedPlaybackPolicy.isPlayableUrl("javascript:alert(1)"))
        assertTrue(DownloadedPlaybackPolicy.isPlayableUrl("https://example.com/a.mp4"))
        assertTrue(DownloadedPlaybackPolicy.isPlayableUrl("magnet:?xt=urn:btih:abc"))
        assertTrue(DownloadedPlaybackPolicy.isPlayableUrl("content://media/1"))

        assertTrue(DownloadedPlaybackPolicy.isAllowedSharedLink("https://x/y", false, false))
        assertFalse(DownloadedPlaybackPolicy.isAllowedSharedLink("file:///secret", false, false))
        assertTrue(DownloadedPlaybackPolicy.isAllowedSharedLink("file:///own", true, false))
        assertFalse(
            DownloadedPlaybackPolicy.isAllowedSharedLink("content://x", false, false)
        )
        assertTrue(DownloadedPlaybackPolicy.isAllowedSharedLink("content://x", false, true))
        assertTrue(DownloadedPlaybackPolicy.isAllowedSharedLink("content://x", true, false))
        assertFalse(DownloadedPlaybackPolicy.isAllowedSharedLink("", true, true))

        assertTrue(
            DownloadedPlaybackPolicy.isAllowedViewScheme("content", false, true)
        )
        assertFalse(
            DownloadedPlaybackPolicy.isAllowedViewScheme("content", false, false)
        )
        assertTrue(
            DownloadedPlaybackPolicy.isAllowedViewScheme("content", true, false)
        )
        assertFalse(
            DownloadedPlaybackPolicy.isAllowedViewScheme("file", true, true)
        )

        // Playlist entries must validate both components and handle empty URIs.
        assertTrue(
            DownloadedPlaybackPolicy.isAllowedLink(null, "https://x/y.mp4", false, false)
        )
        assertFalse(DownloadedPlaybackPolicy.isAllowedLink(null, null, true, true))
        assertFalse(DownloadedPlaybackPolicy.isAllowedLink("", " ", false, false))
        assertFalse(
            DownloadedPlaybackPolicy.isAllowedLink(
                "file:///data/data/secret.mp4",
                "https://x/y.mp4",
                false,
                false
            )
        )
        assertTrue(
            DownloadedPlaybackPolicy.isAllowedLink(
                "file:///data/data/secret.mp4",
                "https://x/y.mp4",
                true,
                false
            )
        )
        assertFalse(
            DownloadedPlaybackPolicy.isAllowedLink(
                "content://media/1",
                "https://x/y.mp4",
                false,
                false
            )
        )
        assertTrue(
            DownloadedPlaybackPolicy.isAllowedLink(
                "content://media/1",
                "https://x/y.mp4",
                false,
                true
            )
        )
    }

    // ---- XC-13: delayed installer lifetime/identity ----

    @Test
    fun delayedInstallLifetime_matchesOwnerAndExpiresAtDeadline() {
        val owner = Any()
        val other = Any()
        val lifetime = DelayedInstallLifetime(owner, createdAtMs = 1_000L, maxAgeMs = 500L)
        assertTrue(lifetime.matches(owner))
        assertFalse(lifetime.matches(other))
        assertFalse(lifetime.matches(null))
        assertFalse(lifetime.isExpired(1_499L))
        assertTrue(lifetime.isExpired(1_500L))
        assertTrue(lifetime.isExpired(9_999L))
        assertTrue(DelayedInstallLifetime.DEFAULT_MAX_AGE_MS > 0L)
    }

    // ---- DS-10: SecureStore codec fail-closed behavior ----

    private fun jvmKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun decodeOrNull(raw: String): ByteArray? =
        runCatching { Base64.getDecoder().decode(raw) }.getOrNull()

    @Test
    fun secureStoreCipher_roundTripsAndUsesRandomIv() {
        val key = jvmKey()
        val first = SecureStoreCipher.encrypt("top secret", { key }, ::encode)
        val second = SecureStoreCipher.encrypt("top secret", { key }, ::encode)
        assertTrue(first.startsWith("enc::"))
        assertTrue(second.startsWith("enc::"))
        assertTrue(first != second)
        assertEquals(
            "top secret",
            SecureStoreCipher.decrypt(first, { key }, ::decodeOrNull)
        )
        assertEquals(
            "top secret",
            SecureStoreCipher.decrypt(second, { key }, ::decodeOrNull)
        )
    }

    @Test
    fun secureStoreCipher_legacyPlaintextStillReadable() {
        val legacy = "{\"token\":\"plain\"}"
        assertEquals(
            legacy,
            SecureStoreCipher.decrypt(legacy, { null }, ::decodeOrNull)
        )
    }

    @Test
    fun secureStoreCipher_missingKeyFailsAutoEncryption() {
        assertThrows(SecureStoreException.KeystoreUnavailable::class.java) {
            SecureStoreCipher.encrypt("secret", { null }, ::encode)
        }
        assertThrows(SecureStoreException.KeystoreUnavailable::class.java) {
            SecureStoreCipher.decrypt("enc::AAAA", { null }, ::decodeOrNull)
        }
    }

    @Test
    fun secureStoreCipher_corruptCiphertextNeverReturnedAsPlaintext() {
        val key = jvmKey()
        val encrypted = SecureStoreCipher.encrypt("secret value", { key }, ::encode)
        val payload = decodeOrNull(encrypted.removePrefix("enc::"))!!
        payload[payload.lastIndex] = (payload.last().toInt() xor 0xFF).toByte()
        val tampered = "enc::" + encode(payload)

        assertThrows(SecureStoreException.CorruptCiphertext::class.java) {
            SecureStoreCipher.decrypt(tampered, { key }, ::decodeOrNull)
        }
        assertThrows(SecureStoreException.CorruptCiphertext::class.java) {
            SecureStoreCipher.decrypt("enc::%%%not-base64%%%", { key }, ::decodeOrNull)
        }
        assertThrows(SecureStoreException.CorruptCiphertext::class.java) {
            SecureStoreCipher.decrypt("enc::AAAA", { key }, ::decodeOrNull)
        }

        val wrongKey = jvmKey()
        assertThrows(SecureStoreException.CorruptCiphertext::class.java) {
            SecureStoreCipher.decrypt(encrypted, { wrongKey }, ::decodeOrNull)
        }
    }

    // ---- SEC-06: dedicated FileProvider directories ----

    @Test
    fun appFileLocations_createsDedicatedSubdirectories() {
        val root = tempDir()
        val updates = AppFileLocations.updatesDir(root)
        assertEquals(File(root, "updates").absoluteFile, updates.absoluteFile)
        assertTrue(updates.isDirectory)
        assertEquals("updates", AppFileLocations.UPDATES)
        assertEquals("playlists", AppFileLocations.PLAYLISTS)
        assertEquals("shared", AppFileLocations.SHARED)
    }

    // ---- SEC-02: Simkl token exchange must not ship a client secret ----

    @Test
    fun simklTokenRequest_neverSerializesClientSecret() {
        val json = SimklApi.Companion.TokenRequest(
            code = "auth-code",
            clientId = "test-client",
        ).toJson()
        assertFalse(json.contains("client_secret", ignoreCase = true))
        assertFalse(json.contains("clientSecret", ignoreCase = true))
        assertTrue(json.contains("auth-code"))
        assertTrue(json.contains("client_id"))

        // The generated BuildConfig must not carry the secret at all.
        assertTrue(
            BuildConfig::class.java.declaredFields.none {
                it.name.equals("SIMKL_CLIENT_SECRET", ignoreCase = true)
            }
        )
    }
}
