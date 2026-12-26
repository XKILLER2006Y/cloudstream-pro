package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TargetQualitySettingsDialogTest {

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

    private fun readProjectFile(relativePath: String): String =
        resolveProjectFile(relativePath).readText().replace("\r\n", "\n")

    private fun nodeBlock(xml: String, idMarker: String): String {
        val idIndex = xml.indexOf(idMarker)
        assertTrue("Layout must contain $idMarker", idIndex >= 0)
        val start = xml.lastIndexOf("<", idIndex)
        val end = xml.indexOf("/>", idIndex).let { selfClosing ->
            if (selfClosing >= 0) selfClosing + 2 else xml.indexOf('>', idIndex) + 1
        }
        return xml.substring(start, end)
    }

    @Test
    fun layoutAddsTargetQualityRowAndDpadFocusChain() {
        val layout = readProjectFile("app/src/main/res/layout/source_profile_settings_dialog.xml")
        assertTrue(
            "Layout must define @+id/profile_target_quality",
            layout.contains("""android:id="@+id/profile_target_quality""""),
        )
        val targetRow = nodeBlock(layout, """android:id="@+id/profile_target_quality"""")
        assertTrue(
            "Target quality row must use the SettingsItem style",
            targetRow.contains("""style="@style/SettingsItem""""),
        )
        assertTrue(
            "Target quality row must use the target_quality_title placeholder",
            targetRow.contains("""android:text="@string/target_quality_title""""),
        )
        assertTrue(
            "Target quality row must link up to profile_max_file_size",
            targetRow.contains("""android:nextFocusUp="@id/profile_max_file_size""""),
        )
        assertTrue(
            "Target quality row must link down to apply_btt",
            targetRow.contains("""android:nextFocusDown="@id/apply_btt""""),
        )
        assertTrue(
            "Target quality row must link left to apply_btt",
            targetRow.contains("""android:nextFocusLeft="@id/apply_btt""""),
        )
        assertTrue(
            "Target quality row must link right to cancel_btt",
            targetRow.contains("""android:nextFocusRight="@id/cancel_btt""""),
        )

        val maxFileSizeRow = nodeBlock(layout, """android:id="@+id/profile_max_file_size"""")
        assertTrue(
            "profile_max_file_size must link down to profile_target_quality",
            maxFileSizeRow.contains("""android:nextFocusDown="@id/profile_target_quality""""),
        )
        val applyBlock = nodeBlock(layout, """android:id="@+id/apply_btt"""")
        assertTrue(
            "apply_btt must link up to profile_target_quality",
            applyBlock.contains("""android:nextFocusUp="@id/profile_target_quality""""),
        )
        val cancelBlock = nodeBlock(layout, """android:id="@+id/cancel_btt"""")
        assertTrue(
            "cancel_btt must link up to profile_target_quality",
            cancelBlock.contains("""android:nextFocusUp="@id/profile_target_quality""""),
        )
    }

    @Test
    fun dialogReusesSelectorLabelsAndPersistsOnApply() {
        val dialog = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/SourceProfileSettingsDialog.kt",
        )
        listOf(
            "QualityDataHelper.getTargetQuality(profile)",
            "TargetQualitySelector.labels(ctx)",
            "TargetQualitySelector.optionLabel(ctx, targetQuality)",
            "R.string.target_quality_title",
            "R.string.target_quality_format",
            "R.string.sort_cancel",
        ).forEach { token ->
            assertTrue("SourceProfileSettingsDialog.kt must contain $token", dialog.contains(token))
        }

        val applyStart = dialog.indexOf("applyBtt.setOnClickListener {")
        val cancelStart = dialog.indexOf("cancelBtt.setOnClickListener {", applyStart)
        assertTrue("applyBtt and cancelBtt handlers must exist", applyStart >= 0 && cancelStart > applyStart)
        val applyBlock = dialog.substring(applyStart, cancelStart)
        assertTrue(
            "applyBtt must persist QualityDataHelper.setTargetQuality(profile, targetQuality)",
            applyBlock.contains("QualityDataHelper.setTargetQuality(profile, targetQuality)"),
        )
        val cancelBlock = dialog.substring(cancelStart)
        assertTrue(
            "cancelBtt must discard target-quality edits",
            !cancelBlock.contains("setTargetQuality"),
        )
    }

    @Test
    fun dialogDoesNotHardcodeItsOwnQualityList() {
        val dialog = readProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/SourceProfileSettingsDialog.kt",
        )
        assertFalse(
            "SourceProfileSettingsDialog.kt must not hardcode Qualities.P options",
            dialog.contains("Qualities.P"),
        )
        assertFalse(
            "SourceProfileSettingsDialog.kt must not read TARGET_QUALITY_VALUES directly",
            dialog.contains("TARGET_QUALITY_VALUES"),
        )
        assertTrue(
            "Options must come from TargetQualitySelector.labels(ctx)",
            dialog.contains("TargetQualitySelector.labels(ctx)"),
        )
    }

    @Test
    fun stringsReuseTargetQualityResourcesAndAddNoKeyStrings() {
        val strings = readProjectFile("app/src/main/res/values/strings.xml")
        listOf(
            "target_quality_title",
            "target_quality_format",
            "target_quality_auto",
        ).forEach { name ->
            assertTrue("strings.xml must retain $name", strings.contains("""name="$name""""))
        }
        val keyRegex = Regex("""<string\s+name="[^"]*_key"""")
        assertFalse(
            "values/strings.xml must not contain any *_key strings (move to donottranslate-strings.xml)",
            keyRegex.containsMatchIn(strings),
        )
        assertFalse(
            "Target-quality settings must not add a target_quality_key resource",
            strings.contains("""name="target_quality_key""""),
        )
    }

    @Test
    fun existingRuntimeCoverageRemainsPresent() {
        val coverage = resolveProjectFile(
            "app/src/test/java/com/lagradost/cloudstream3/ui/player/Issue121AllExtensionsTargetQualityTest.kt",
        )
        assertTrue("Existing #121 target-quality runtime tests must remain", coverage.isFile)
    }
}
