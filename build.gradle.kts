plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.android.multiplatform.library) apply false
    alias(libs.plugins.buildkonfig) apply false // Universal build config
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

allprojects {
    // BUILD-02: lock every resolved configuration; pair with gradle/verification-metadata.xml.
    dependencyLocking {
        lockAllConfigurations()
        // Platform-specific Compose/Skiko artifacts differ between Windows developers and
        // Linux CI, and Gradle rejects lock entries that are not resolved on the current OS.
        // Keep one complete lock state per supported OS so default (strict) validation stays on.
        val lockName = if (System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            "gradle.lockfile"
        } else {
            "gradle-linux.lockfile"
        }
        lockFile = file(lockName)
    }
}
