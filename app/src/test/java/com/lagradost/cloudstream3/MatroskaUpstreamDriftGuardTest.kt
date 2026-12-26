package com.lagradost.cloudstream3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MatroskaUpstreamDriftGuardTest {
    private companion object {
        const val EXPECTED_MEDIA3_VERSION = "1.9.3"
        const val EXPECTED_UPSTREAM_REPO = "androidx/media"
        const val EXPECTED_UPSTREAM_PATH =
            "libraries/extractor/src/main/java/androidx/media3/extractor/mkv/MatroskaExtractor.java"
        const val EXPECTED_UPSTREAM_SHA256 =
            "92aa85493939865957ac8ccb376d60feb6ec0d7b8009cebc95b1dc497e51f527"
        const val EXPECTED_UPSTREAM_BYTES = 124423
        const val BASELINE_PATH = "gradle/matroska-upstream-baseline.json"
        const val AUDIT_DOC_PATH = "docs/matroska-extractor-audit.md"
        const val CHECK_SCRIPT_PATH = ".github/scripts/check_matroska_upstream.py"
        const val CI_WORKFLOW_PATH = ".github/workflows/ci.yml"
        const val FORK_EXTRACTOR_PATH =
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/UpdatedMatroskaExtractor.kt"
        const val REPORT_GUIDANCE =
            "Re-port UpdatedMatroskaExtractor.kt and refresh gradle/matroska-upstream-baseline.json " +
                "per docs/matroska-extractor-audit.md."
        val MEDIA3_VERSION_REGEX =
            Regex("^\\s*media3\\s*=\\s*\"([^\"]+)\"", RegexOption.MULTILINE)
    }

    private fun resolveProjectFile(relativePath: String): File {
        var directory: File? = File(System.getProperty("user.dir"))
        while (directory != null) {
            if (File(directory, "gradle/libs.versions.toml").isFile) {
                return File(directory, relativePath)
            }
            directory = directory.parentFile
        }
        error("Could not locate repository root from ${System.getProperty("user.dir")}")
    }

    private fun catalogMedia3Version(): String {
        val toml = resolveProjectFile("gradle/libs.versions.toml").readText()
        val matches = MEDIA3_VERSION_REGEX.findAll(toml)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(
            "Expected exactly one media3 version entry in gradle/libs.versions.toml. $REPORT_GUIDANCE",
            1,
            matches.size
        )
        return matches.single()
    }

    private fun driftMessage(detail: String): String = "$detail. $REPORT_GUIDANCE"

    @Test
    fun media3VersionMatchesRecordedBaseline() {
        val catalogVersion = catalogMedia3Version()
        assertEquals(
            driftMessage("Catalog media3 version must match the verified baseline"),
            EXPECTED_MEDIA3_VERSION,
            catalogVersion
        )

        val baseline = JSONObject(resolveProjectFile(BASELINE_PATH).readText())
        assertEquals(
            driftMessage("Baseline media3Version must match the catalog media3 version"),
            catalogVersion,
            baseline.getString("media3Version")
        )
        assertEquals(
            driftMessage("Baseline upstreamTag must equal the catalog media3 version"),
            catalogVersion,
            baseline.getString("upstreamTag")
        )
        assertEquals(
            driftMessage("Baseline upstreamRepo drifted"),
            EXPECTED_UPSTREAM_REPO,
            baseline.getString("upstreamRepo")
        )
        assertEquals(
            driftMessage("Baseline upstreamPath drifted"),
            EXPECTED_UPSTREAM_PATH,
            baseline.getString("upstreamPath")
        )
        assertEquals(
            driftMessage("Baseline upstreamSha256 drifted"),
            EXPECTED_UPSTREAM_SHA256,
            baseline.getString("upstreamSha256")
        )
        assertEquals(
            driftMessage("Baseline upstreamBytes drifted"),
            EXPECTED_UPSTREAM_BYTES,
            baseline.getInt("upstreamBytes")
        )
    }

    @Test
    fun auditDocRecordsBaseline() {
        val auditDoc = resolveProjectFile(AUDIT_DOC_PATH).readText()
        listOf(
            EXPECTED_UPSTREAM_SHA256,
            "124,423",
            "1.9.3",
            BASELINE_PATH,
            CHECK_SCRIPT_PATH
        ).forEach { token ->
            assertTrue(
                driftMessage("$AUDIT_DOC_PATH is missing recorded baseline token '$token'"),
                auditDoc.contains(token)
            )
        }
    }

    @Test
    fun ciWorkflowRunsBaselineCheck() {
        val workflow = resolveProjectFile(CI_WORKFLOW_PATH).readText()
        assertTrue(
            driftMessage("$CI_WORKFLOW_PATH must run python3 $CHECK_SCRIPT_PATH"),
            workflow.contains("python3 $CHECK_SCRIPT_PATH")
        )
    }

    @Test
    fun forkStillCarriesDocumentedDeltas() {
        val fork = resolveProjectFile(FORK_EXTRACTOR_PATH).readText()
        listOf(
            "package androidx.media3.extractor.mkv",
            "class UpdatedMatroskaExtractor",
            "pendingSeekHeads",
            "visitedSeekHeads",
            "seekForSeekContent",
            "ID_ATTACHMENTS",
            "ID_ATTACHED_FILE",
            "ID_FILE_NAME",
            "ID_FILE_MIME_TYPE",
            "ID_FILE_DATA",
            "handler.readTrackDialogue(",
            "handler.addFont(",
            "handler.setVideoSize(",
            EXPECTED_UPSTREAM_SHA256,
            "Refresh $BASELINE_PATH",
            AUDIT_DOC_PATH
        ).forEach { token ->
            assertTrue(
                driftMessage("$FORK_EXTRACTOR_PATH is missing documented fork delta or upstream pointer '$token'"),
                fork.contains(token)
            )
        }
    }
}
