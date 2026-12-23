package com.lagradost.cloudstream3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Executes .github/scripts/release-assets.sh helpers against an in-process fake
 * `gh` (the harness defines a shell function) so staging, verification, swap
 * and rollback behavior is covered beyond source-text assertions.
 */
class Audit20261223ReleaseAssetScriptTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun findBash(): String? {
        val onWindows = System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true)
        val candidates = mutableListOf<String>()
        System.getenv("BASH")?.takeIf { it.isNotBlank() }?.let(candidates::add)
        if (onWindows) {
            val roots = listOfNotNull(
                System.getenv("ProgramFiles"),
                System.getenv("ProgramFiles(x86)"),
                System.getenv("LOCALAPPDATA")?.let { File(it, "Programs").absolutePath },
            )
            for (root in roots) {
                candidates += File(root, "Git/bin/bash.exe").absolutePath
                candidates += File(root, "Git/usr/bin/bash.exe").absolutePath
            }
        } else {
            candidates += listOf("/bin/bash", "/usr/bin/bash", "/usr/local/bin/bash")
        }
        return candidates.firstOrNull { File(it).isFile }
    }

    @Test
    fun releaseAssetHelpersExecuteStagingVerificationAndRollbackScenarios() {
        val bash = findBash()
        assumeTrue("bash is required to execute release-assets.sh helpers", bash != null)

        val scriptFile = resolveProjectFile(".github/scripts/release-assets.sh")
        assertTrue("Expected ${scriptFile.absolutePath} to exist", scriptFile.isFile)
        val repoRoot = scriptFile.absoluteFile.parentFile?.parentFile?.parentFile
            ?: error("Unable to resolve repository root from ${scriptFile.absolutePath}")
        val harness = javaClass.getResourceAsStream("/release-assets-harness.sh")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?.replace("\r\n", "\n")
            ?: error("Missing release-assets-harness.sh test resource")

        val process = ProcessBuilder(
            bash!!,
            "-s",
            "--",
            ".github/scripts/release-assets.sh",
        )
            .directory(repoRoot)
            .redirectErrorStream(true)
            .start()

        process.outputStream.use { input ->
            input.write(harness.toByteArray(Charsets.UTF_8))
        }
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue(
            "release-assets.sh harness timed out:\n$output",
            process.waitFor(120, TimeUnit.SECONDS),
        )
        assertEquals(
            "release-assets.sh harness failed:\n$output",
            0,
            process.exitValue(),
        )
        assertTrue(
            "release-assets.sh harness did not report success:\n$output",
            output.contains("ALL RELEASE-ASSET SCRIPT TESTS PASSED"),
        )
    }
}
