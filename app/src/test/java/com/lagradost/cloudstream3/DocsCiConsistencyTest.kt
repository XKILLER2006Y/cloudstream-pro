package com.lagradost.cloudstream3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * JVM consistency checks between the current-state documentation, workflows,
 * release metadata and fastlane store metadata (DOC-01..03, CI-01..03,
 * REL-01..04, FAST-01).
 */
class DocsCiConsistencyTest {

    private fun root(): File {
        val candidates = listOf(File("."), File(".."), File("../.."))
        return candidates.firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root from ${File(".").absolutePath}")
    }

    private fun read(relativePath: String): String =
        File(root(), relativePath).readText().replace("\r\n", "\n")

    @Test
    fun workflowActionsArePinnedToCommitShas() {
        val workflowDir = File(root(), ".github/workflows")
        val workflows = workflowDir.listFiles { file -> file.extension == "yml" }.orEmpty().sortedBy { it.name }
        assertTrue("Expected workflow files under $workflowDir", workflows.size >= 7)

        val usesPattern = Regex("""^\s*(?:-\s*)?uses:\s+(\S+)""")
        val pinPattern = Regex("""^\s*(?:-\s*)?uses:\s+[^\s@]+@[0-9a-f]{40}\s+#\s+v\S+\s*$""")
        var pinnedCount = 0
        for (workflow in workflows) {
            workflow.readLines().forEachIndexed { index, line ->
                val match = usesPattern.find(line) ?: return@forEachIndexed
                val target = match.groupValues[1]
                if (target.startsWith("./")) return@forEachIndexed
                pinnedCount++
                assertTrue(
                    "Action must be pinned to a full commit SHA with a version comment: " +
                        "${workflow.name}:${index + 1}: $line",
                    pinPattern.matches(line)
                )
            }
        }
        assertTrue("Expected pinned action usages, found $pinnedCount", pinnedCount >= 20)

        val allWorkflows = workflows.joinToString("\n") { it.readText() }
        for (action in listOf(
            "actions/checkout@",
            "actions/setup-java@",
            "gradle/actions/setup-gradle@",
            "actions/upload-artifact@",
            "actions/attest-build-provenance@",
            "actions/configure-pages@",
            "actions/upload-pages-artifact@",
            "actions/deploy-pages@",
            "github/codeql-action/init@",
            "github/codeql-action/analyze@",
            "actions/dependency-review-action@",
            "actions/labeler@",
            "reactivecircus/android-emulator-runner@",
        )) {
            assertTrue("Expected a pinned usage of $action", allWorkflows.contains(action))
        }

        val ci = read(".github/workflows/ci.yml")
        assertTrue(ci.contains("Verify workflow action pins"))
        assertTrue(ci.contains("All workflow actions are SHA-pinned."))
    }

    @Test
    fun releaseWorkflowHardeningAndDocsAgree() {
        val release = read(".github/workflows/release.yml")
        val ci = read(".github/workflows/ci.yml")
        val nightly = read(".github/workflows/android-nightly.yml")
        val baseline = read("docs/verification-baseline.md")

        assertTrue(release.contains("cloudstream-pro-\${VERSION_NAME}.apk"))
        assertFalse(release.contains("app-stable-release.apk"))
        assertFalse(release.contains("HAS_SIGNING"))
        assertTrue(baseline.contains("no `HAS_SIGNING` gate"))
        assertFalse(baseline.contains("HAS_SIGNING == 'true'"))

        // CI-02: split jobs and protected release environment, no persisted credentials.
        assertTrue(release.contains("\n  verify:\n"))
        assertTrue(release.contains("\n  build:\n    needs: verify"))
        assertTrue(release.contains("\n  publish:\n    needs: build"))
        assertEquals(2, Regex("""^\s*environment: release\s*$""", RegexOption.MULTILINE).findAll(release).count())
        assertTrue(Regex("""^\s*persist-credentials: false\s*$""", RegexOption.MULTILINE).findAll(release).count() >= 3)

        // REL-01/REL-04: tag/version/main-ancestry validation and prerelease derivation.
        assertTrue(release.contains("v\${VERSION_NAME}"))
        assertTrue(release.contains("git merge-base --is-ancestor"))
        assertTrue(release.contains("must be greater than latest release"))
        assertTrue(release.contains("PUBLISH_FLAGS=(--prerelease)"))
        assertTrue(release.contains("PUBLISH_FLAGS=(--latest)"))
        assertTrue(release.contains("--target \"\$GITHUB_SHA\""))
        assertFalse(
            "Release uploads must not use --clobber",
            Regex("""gh\s+release\s+\S+[^\n]*--clobber""").containsMatchIn(release)
        )

        // REL-02: every configured BuildConfig key is passed to the release build.
        // SIMKL_CLIENT_SECRET is intentionally absent: SEC-02 removed the client secret from
        // BuildConfig and the build guard rejects it if present.
        for (secret in listOf(
            "SIMKL_CLIENT_ID",
            "MAL_KEY",
            "ANILIST_KEY",
            "TMDB_API_KEY",
            "OPENSUBTITLES_KEY",
            "MDL_API_KEY",
            "TRAKT_CLIENT_ID",
        )) {
            assertTrue("Release workflow must pass $secret", release.contains("$secret: \${{ secrets.$secret }}"))
        }
        assertFalse(
            "Release workflow must not pass the removed Simkl client secret",
            release.contains("SIMKL_CLIENT_SECRET: \${{ secrets.SIMKL_CLIENT_SECRET }}")
        )
        assertTrue(release.contains("Unconfigured provider integrations"))

        // CI-01/CI-03: required CI lane builds testplugin and lints stable release.
        assertTrue(ci.contains(":testplugin:assembleDebug"))
        assertTrue(ci.contains(":app:lintStableRelease"))
        assertTrue(ci.contains(":app:testPrereleaseDebugUnitTest"))
        assertTrue(ci.contains(":library:jvmTest"))
        assertTrue(release.contains("Run app and library JVM tests"))
        assertTrue(release.contains(":app:lintStableRelease"))
        assertTrue(release.contains(":library:checkKotlinAbi"))

        // F-11: PRs touching app/library/shared/gradle sources run the device lane.
        for (path in listOf(
            "'app/src/main/**'",
            "'library/**'",
            "'shared/**'",
            "'gradle/**'",
            "'settings.gradle.kts'",
        )) {
            assertTrue("android-nightly PR path filter must include $path", nightly.contains(path))
        }
    }

    @Test
    fun verificationBaselineMatchesConfigAndVersions() {
        val baseline = read("docs/verification-baseline.md")
        val documentation = read("DOCUMENTATION.md")
        val versions = read("gradle/libs.versions.toml")
        val network = read("app/src/main/res/xml/network_security_config.xml")
        val release = read(".github/workflows/release.yml")
        val codeql = read(".github/workflows/codeql.yml")

        val versionName = Regex("""^versionName\s*=\s*"([^"]+)"""", RegexOption.MULTILINE)
            .find(versions)?.groupValues?.get(1) ?: error("versionName not found")
        val versionCode = Regex("""^versionCode\s*=\s*"([^"]+)"""", RegexOption.MULTILINE)
            .find(versions)?.groupValues?.get(1) ?: error("versionCode not found")

        val domainCount = Regex("""<domain includeSubdomains="true">""").findAll(network).count()
        assertEquals("network_security_config.xml domain count", 18, domainCount)
        assertTrue(baseline.contains("18 auth and metadata domains"))
        assertFalse(baseline.contains("13 auth and metadata domains"))

        assertTrue(baseline.contains("cloudstream-pro-$versionName.apk"))
        assertTrue(release.contains("cloudstream-pro-\${VERSION_NAME}.apk"))
        assertTrue(documentation.contains("cloudstream-pro-$versionName.apk"))
        assertTrue(documentation.contains("versionCode $versionCode"))

        assertTrue(baseline.contains("counts are printed by the CI summary"))
        assertFalse(baseline.contains("testPrereleaseDebugUnitTest` (564)"))
        assertFalse(baseline.contains("jvmTest` (581)"))

        val codeqlPin = "536ab0cf61cdc964bbc218ac93b5274e7c297b2c"
        assertTrue(codeql.contains("github/codeql-action/init@$codeqlPin # v4"))
        assertTrue(codeql.contains("github/codeql-action/analyze@$codeqlPin # v4"))
        assertTrue(baseline.contains("codeql.yml` uses the pinned"))
        assertTrue("CodeQL build must bypass Gradle build cache", codeql.contains("--no-build-cache"))
        assertTrue("CodeQL build must force Kotlin compile task execution", codeql.contains("--rerun-tasks"))
    }

    @Test
    fun buildIntegrityVerificationAndLockingAreConfigured() {
        val verification = read("gradle/verification-metadata.xml")
        assertTrue(verification.contains("<sha256 value="))
        assertTrue(verification.contains("aapt2-9.5.3-16666295-linux.jar"))
        assertTrue(verification.contains("aapt2-9.5.3-16666295-windows.jar"))

        val rootBuild = read("build.gradle.kts")
        assertTrue(rootBuild.contains("dependencyLocking"))
        assertTrue(rootBuild.contains("lockAllConfigurations()"))
        assertTrue(rootBuild.contains("lockFile ="))
        assertTrue(rootBuild.contains("gradle-linux.lockfile"))

        val modules = listOf("app", "library", "shared", "desktopApp", "docs", "testplugin")
        for (module in modules) {
            for (lockName in listOf("gradle.lockfile", "gradle-linux.lockfile")) {
                val lockPath = "$module/$lockName"
                val lock = read(lockPath)
                assertTrue("Expected non-empty lockfile $lockPath", lock.contains("="))
            }
        }
        val settingsLock = read("settings-gradle.lockfile")
        assertTrue("Expected settings lockfile to contain lock state", settingsLock.contains("="))

        for (module in listOf("shared", "desktopApp")) {
            val windowsLock = read("$module/gradle.lockfile")
            assertTrue("$module Windows lock should contain Windows desktop runtime", windowsLock.contains("desktop-jvm-windows-x64"))
            assertTrue("$module Windows lock should contain Windows Skiko runtime", windowsLock.contains("skiko-awt-runtime-windows-x64"))
            assertFalse("$module Windows lock must not carry Linux-only entries", windowsLock.contains("desktop-jvm-linux-x64"))
            assertFalse("$module Windows lock must not carry Linux-only Skiko entries", windowsLock.contains("skiko-awt-runtime-linux-x64"))

            val linuxLock = read("$module/gradle-linux.lockfile")
            assertTrue("$module Linux lock should contain Linux desktop runtime", linuxLock.contains("desktop-jvm-linux-x64"))
            assertTrue("$module Linux lock should contain Linux Skiko runtime", linuxLock.contains("skiko-awt-runtime-linux-x64"))
            assertFalse("$module Linux lock must not carry Windows-only entries", linuxLock.contains("desktop-jvm-windows-x64"))
            assertFalse("$module Linux lock must not carry Windows-only Skiko entries", linuxLock.contains("skiko-awt-runtime-windows-x64"))
        }

        val settings = read("settings.gradle.kts")
        assertTrue(settings.contains("maven(\"https://jitpack.io\")"))
        assertTrue(settings.contains("includeGroupByRegex(\"com\\\\.github\\\\..*\")"))
        assertTrue(settings.contains("excludeGroupByRegex(\"androidx\\\\..*\")"))
        assertTrue(settings.contains("excludeGroupByRegex(\"com\\\\.android(\\\\..*)?\")"))
        assertTrue(read("docs/verification-baseline.md").contains("Dependency integrity (BUILD-02)"))
    }

    @Test
    fun docsAndMetadataMatchCurrentState() {
        val root = root()
        val docsToScan = mutableListOf(
            File(root, "DOCUMENTATION.md"),
            File(root, "FEATURES.md"),
            File(root, "COMPATIBILITY.md"),
            File(root, "README.md"),
            File(root, "CONTRIBUTING.md"),
        )
        val docsDir = File(root, "docs")
        if (docsDir.exists()) {
            docsDir.walkTopDown()
                .filter { it.isFile && it.extension == "md" }
                // The audit report is a point-in-time artifact that may quote old paths;
                // current-state docs must not contain local operator paths.
                .filterNot { it.name.startsWith("full-audit-") }
                .forEach { docsToScan += it }
        }
        for (doc in docsToScan) {
            if (!doc.exists()) continue
            val text = doc.readText()
            assertFalse(
                "Documentation must not contain local operator paths: ${doc.relativeTo(root)}",
                text.contains("himanshu yadav", ignoreCase = true) ||
                    text.contains("C:\\Users\\", ignoreCase = true) ||
                    text.contains("C:/Users/", ignoreCase = true)
            )
        }

        val features = read("FEATURES.md")
        assertFalse(features.contains("LibVLC"))
        assertFalse(features.contains("MPV bindings"))
        val compatibility = read("COMPATIBILITY.md")
        assertTrue(compatibility.contains("Haze 2.2.0"))
        assertFalse(compatibility.contains("Haze 2.1"))

        assertTrue(read("discoverium.yml").contains("XKILLER2006Y/cloudstream-pro"))
        val libraryGradle = read("library/build.gradle.kts")
        assertTrue(libraryGradle.contains("https://github.com/XKILLER2006Y/cloudstream-pro/tree/main"))
        assertFalse(libraryGradle.contains("recloudstream/cloudstream"))

        val versions = read("gradle/libs.versions.toml")
        val versionCode = Regex("""^versionCode\s*=\s*"([^"]+)"""", RegexOption.MULTILINE)
            .find(versions)?.groupValues?.get(1) ?: error("versionCode not found")
        val fastlaneDir = File(root, "fastlane/metadata/android")
        val locales = fastlaneDir.listFiles { file -> file.isDirectory }.orEmpty()
        assertTrue("Expected fastlane locales", locales.size >= 40)
        assertEquals("CloudStream Pro", File(fastlaneDir, "en-US/title.txt").readText().trim())
        for (locale in locales) {
            for (required in listOf("title.txt", "short_description.txt", "full_description.txt", "changelogs/$versionCode.txt")) {
                val file = File(locale, required)
                assertTrue("Missing fastlane metadata ${locale.name}/$required", file.exists())
                assertTrue("Empty fastlane metadata ${locale.name}/$required", file.readText().isNotBlank())
            }
        }
        val fastfile = File(root, "fastlane/Fastfile")
        assertTrue("Expected fastlane/Fastfile", fastfile.exists())
        assertTrue(fastfile.readText().contains("fastlane/metadata/android"))
    }
}
