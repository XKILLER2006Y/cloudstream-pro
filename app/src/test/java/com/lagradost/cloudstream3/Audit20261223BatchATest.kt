package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.cloudsync.WebDavPasswordAction
import com.lagradost.cloudstream3.cloudsync.WebDavPasswordPolicy
import com.lagradost.cloudstream3.plugins.LocalPluginSync
import com.lagradost.cloudstream3.utils.PreferenceDelegate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class Audit20261223BatchATest {

    private fun tempDir(): File =
        Files.createTempDirectory("cs-audit-batch-a").toFile().apply { deleteOnExit() }

    private class PreferenceHolder(private val delegate: PreferenceDelegate<String>) {
        var value: String by delegate

        fun clear() {
            delegate.setValue(this, this::value, null)
        }
    }

    @Test
    fun preferenceDelegateDoesNotCacheValueWhenPersistenceReturnsFalse() {
        val storage = mutableMapOf("key" to "old")
        var allowStore = true
        val reads = mutableListOf<String>()
        val delegate = PreferenceDelegate(
            key = "key",
            default = "default",
            load = {
                reads += it
                storage[it]
            },
            store = { path, value ->
                if (!allowStore) {
                    false
                } else {
                    if (value == null) storage.remove(path) else storage[path] = value
                    true
                }
            },
        )
        val holder = PreferenceHolder(delegate)

        assertEquals("old", holder.value)
        allowStore = false
        holder.value = "new"
        assertEquals("old", holder.value)
        assertEquals("old", storage["key"])

        allowStore = true
        holder.value = "new"
        assertEquals("new", holder.value)
        assertEquals("new", storage["key"])
        assertTrue(reads.isNotEmpty())
    }

    @Test
    fun preferenceDelegateDoesNotCacheValueWhenPersistenceThrows() {
        val storage = mutableMapOf("key" to "old")
        var throwOnStore = false
        val delegate = PreferenceDelegate(
            key = "key",
            default = "default",
            load = { storage[it] },
            store = { path, value ->
                if (throwOnStore) throw IllegalStateException("keystore unavailable")
                if (value == null) storage.remove(path) else storage[path] = value
                true
            },
        )
        val holder = PreferenceHolder(delegate)

        assertEquals("old", holder.value)
        throwOnStore = true
        holder.value = "new"
        assertEquals("old", holder.value)
        assertEquals("old", storage["key"])

        holder.clear()
        assertEquals("old", holder.value)
        assertEquals("old", storage["key"])

        throwOnStore = false
        holder.clear()
        assertEquals("default", holder.value)
        assertFalse(storage.containsKey("key"))
    }

    @Test
    fun webDavPasswordPolicyNeverBlanksUnreadableStoredCipher() {
        var encryptCalls = 0
        val action = WebDavPasswordPolicy.planSave(
            storedCipher = "enc::corrupt",
            decryptSucceeded = false,
            passwordEdited = false,
            newPassword = "",
            encrypt = {
                encryptCalls += 1
                "enc::new"
            },
        )
        assertEquals(WebDavPasswordAction.KeepStored("enc::corrupt"), action)
        assertEquals(0, encryptCalls)

        val edited = WebDavPasswordPolicy.planSave(
            storedCipher = "enc::corrupt",
            decryptSucceeded = false,
            passwordEdited = true,
            newPassword = "replacement",
            encrypt = {
                encryptCalls += 1
                "enc::new"
            },
        )
        assertEquals(WebDavPasswordAction.Save("enc::new"), edited)
        assertEquals(1, encryptCalls)
    }

    @Test
    fun webDavPasswordPolicyRefusesSaveWhenEncryptionFails() {
        val action = WebDavPasswordPolicy.planSave(
            storedCipher = "enc::corrupt",
            decryptSucceeded = false,
            passwordEdited = true,
            newPassword = "new-password",
            encrypt = { null },
        )
        assertEquals(WebDavPasswordAction.EncryptionFailed, action)

        val cleared = WebDavPasswordPolicy.planSave(
            storedCipher = "enc::corrupt",
            decryptSucceeded = false,
            passwordEdited = true,
            newPassword = "",
            encrypt = { error("must not encrypt empty password") },
        )
        assertEquals(WebDavPasswordAction.Save(""), cleared)
    }

    @Test
    fun localPluginSyncDeleteBothRestoresSourceWhenDestinationDeleteFails() {
        val root = tempDir()
        val destination = File(root, "plugin.cs3").apply { writeText("dest") }
        val source = File(root, "source.cs3").apply { writeText("source") }
        val deleted = mutableListOf<String>()

        val result = LocalPluginSync.deleteBothWith(destination, source) { file ->
            if (file.absoluteFile == destination.absoluteFile) {
                false
            } else {
                deleted += file.name
                file.delete()
            }
        }

        assertFalse(result)
        assertEquals(listOf("source.cs3"), deleted)
        assertTrue(destination.exists())
        assertEquals("dest", destination.readText())
        assertTrue(source.exists())
        assertEquals("source", source.readText())
        assertTrue(
            root.listFiles().orEmpty().none { it.name.endsWith(".delete-backup") }
        )
    }

    @Test
    fun localPluginSyncDeleteBothLeavesDestinationWhenSourceDeleteFails() {
        val root = tempDir()
        val destination = File(root, "plugin.cs3").apply { writeText("dest") }
        val source = File(root, "source.cs3").apply { writeText("source") }

        val result = LocalPluginSync.deleteBothWith(destination, source) { file ->
            if (file.absoluteFile == source.absoluteFile) {
                throw IOException("source locked")
            }
            file.delete()
        }

        assertFalse(result)
        assertTrue(destination.exists())
        assertEquals("dest", destination.readText())
        assertTrue(source.exists())
        assertEquals("source", source.readText())
        assertTrue(
            root.listFiles().orEmpty().none { it.name.endsWith(".delete-backup") }
        )
    }

    @Test
    fun secureStoreLegacyEmptyStringWrappersAreGone() {
        val secureStore = projectFile(
            "app/src/main/java/com/lagradost/cloudstream3/utils/SecureStore.kt"
        ).readText()
        assertFalse(secureStore.contains("fun encrypt(plainText: String)"))
        assertFalse(secureStore.contains("fun decrypt(cipherText: String)"))
        assertFalse(secureStore.contains(".orEmpty()"))

        val settings = projectFile(
            "app/src/main/java/com/lagradost/cloudstream3/cloudsync/CloudSyncSettings.kt"
        ).readText()
        assertTrue(settings.contains("SecureStore.decryptOrNull(storedPassword)"))
        assertTrue(settings.contains("Stored WebDAV password could not be decrypted"))

        val screen = projectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsUpdatesScreen.kt"
        ).readText()
        assertTrue(screen.contains("SecureStore.decryptOrNull(storedPasswordCipher)"))
        assertTrue(screen.contains("SecureStore::encryptOrNull"))
        assertTrue(screen.contains("WebDavPasswordPolicy.planSave"))
    }

    @Test
    fun releaseWorkflowUsesVerifiedStagingForExistingReleases() {
        val workflow = projectFile(".github/workflows/release.yml").readText()
        val script = projectFile(".github/scripts/release-assets.sh").readText()
        assertTrue(workflow.contains("source .github/scripts/release-assets.sh"))
        assertTrue(workflow.contains("replace_existing_release_assets \"\$RELEASE_TAG\" asset-dir"))
        assertFalse(workflow.contains("delete-asset \"\$RELEASE_TAG\" \"\$asset\" --yes"))
        assertTrue(script.contains("_delete_staged_assets"))
        assertTrue(script.contains("verify_uploaded_assets \"\$tag\" \"\$stage_dir\""))
        val replaceBody = script.substringAfter("replace_existing_release_assets() {")
        val verifyPos = replaceBody.indexOf("verify_uploaded_assets \"\$tag\" \"\$stage_dir\"")
        val swapPos = replaceBody.indexOf("# Swap phase:")
        assertTrue("Replace must verify staged assets before the swap phase", verifyPos in 1 until swapPos)
        assertFalse(
            "Existing live assets must not be deleted before staged verification",
            replaceBody.substring(0, swapPos).contains("delete-asset"),
        )
        assertTrue(script.contains("existing assets for \${tag} were left untouched"))
    }

    private fun projectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }
}
