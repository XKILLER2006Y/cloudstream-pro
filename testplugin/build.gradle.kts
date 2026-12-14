import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

// A pinned extension that exists only for the instrumentation lanes.
//
// A fresh CI install has zero extensions, so every provider test used to pass
// without opening a socket: APIHolder.allProviders was empty. This module is
// built into an APK in the nightly workflow, copied into the androidTest assets
// and loaded through the same PathClassLoader path a real .cs3 goes through.
//
// The extension's provider talks to a loopback server the test starts, which
// makes the whole provider pipeline deterministic: no site, no extension
// repository, no network access outside the emulator.
//
// Nothing here ships. :app does not depend on this module.
plugins {
    alias(libs.plugins.android.application)
}

val javaTarget = JvmTarget.fromTarget(libs.versions.jvmTarget.get())

android {
    namespace = "com.lagradost.cloudstream3.plugins.fixture"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(javaTarget.target)
        targetCompatibility = JavaVersion.toVersion(javaTarget.target)
    }

    java {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(libs.versions.jdkToolchain.get()))
        }
    }
}

dependencies {
    // The host app supplies every library symbol at runtime, so the fixture
    // compiles against the ABI instead of bundling it. A bundled copy would be
    // shadowed by the parent classloader anyway, since a plugin APK is loaded as
    // PathClassLoader(plugin, host).
    compileOnly(project(":library"))
    // Response/Requests live in NiceHttp, which the host provides as well.
    compileOnly(libs.nicehttp)
}

tasks.withType<KotlinJvmCompile> {
    compilerOptions {
        jvmTarget.set(javaTarget)
    }
}
