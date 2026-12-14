// https://developer.android.com/build#settings-file
pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        if (providers.gradleProperty("enableMavenLocal").orNull == "true") {
            mavenLocal()
        }
        maven("https://jitpack.io")
        // Mirror of Maven Central. Central's CDN answered 404 for artifacts that
        // are demonstrably published (module + pom both 200) on the hosted
        // runners while older versions of the same coordinates resolved fine,
        // which blocked PR #89 twice on Compose 1.13.0 / Coil 3.7.0. This repo
        // is a Central mirror, not an alternative source, so a warm edge on
        // either one is enough and nothing here changes what gets resolved.
        maven("https://plugins.gradle.org/m2")
    }
}

rootProject.name = "CloudStream"
include(":app", ":shared", ":library", ":docs", ":desktopApp")

// Builds the pinned extension the instrumentation lanes load through the real
// plugin path. Test-only: :app does not depend on it.
include(":testplugin")
