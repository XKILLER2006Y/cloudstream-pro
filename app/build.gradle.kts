import com.android.build.gradle.internal.cxx.configure.gradleLocalProperties
import java.util.zip.ZipFile
import org.gradle.api.tasks.Optional
import org.jetbrains.dokka.gradle.engine.parameters.KotlinPlatform
import org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.dokka)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

val javaTarget = JvmTarget.fromTarget(libs.versions.jvmTarget.get())

abstract class GenerateGitHashTask : DefaultTask() {

    @get:Input
    abstract val resolvedGitHash: Property<String>

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val headFile: RegularFileProperty

    @get:Optional
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val headsDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val fromGitCommand = resolvedGitHash.orNull
            ?.trim()
            ?.takeIf { it.matches(Regex("[0-9a-fA-F]{7,40}")) }

        val fromFiles = try {
            val head = headFile.get().asFile
            if (head.exists()) {
                // Read the commit hash from .git/HEAD
                val headContent = head.readText().trim()
                if (headContent.startsWith("ref:")) {
                    val refPath = headContent.substring(5).trim() // e.g., refs/heads/main
                    val commitFile = File(head.parentFile, refPath)
                    if (commitFile.exists()) {
                        commitFile.readText().trim()
                    } else {
                        // Packed refs keep branches in .git/packed-refs instead of loose files
                        val packedRefs = File(head.parentFile, "packed-refs")
                        if (packedRefs.exists()) {
                            packedRefs.readLines().firstNotNullOfOrNull { line ->
                                val trimmed = line.trim()
                                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("^")) {
                                    null
                                } else {
                                    val parts = trimmed.split(" ", limit = 2)
                                    if (parts.size == 2 && parts[1].trim() == refPath) parts[0] else null
                                }
                            } ?: ""
                        } else {
                            ""
                        }
                    }
                } else headContent // If it's a detached HEAD (commit hash directly)
            } else ""
        } catch (_: Throwable) {
            ""
        }

        val hash = (fromGitCommand ?: fromFiles.trim()).take(7)

        val outFile = outputDir.file("git-hash.txt").get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(hash)
    }
}

val generateGitHash = tasks.register<GenerateGitHashTask>("generateGitHash") {
    val gitDir = layout.projectDirectory.dir("../.git")

    resolvedGitHash.set(
        providers.exec {
            workingDir = rootDir
            commandLine("git", "rev-parse", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.map { it.trim() }
    )
    headFile.set(gitDir.file("HEAD"))
    headsDir.set(gitDir.dir("refs/heads"))

    outputDir.set(layout.buildDirectory.dir("generated/git"))
}

abstract class CopyFixturePluginTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val fixtureApk: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copyFixture() {
        val source = fixtureApk.get().asFile
        val hasRootManifest = ZipFile(source).use { zip ->
            zip.entries().asSequence().any { it.name == "manifest.json" }
        }
        if (!hasRootManifest) {
            throw GradleException(
                "Fixture plugin APK is missing manifest.json at its root: ${source.absolutePath}"
            )
        }
        val outDir = outputDir.get().asFile
        outDir.mkdirs()
        source.copyTo(File(outDir, "fixture-plugin.apk"), overwrite = true)
    }
}

val copyFixturePlugin = tasks.register<CopyFixturePluginTask>("copyFixturePlugin") {
    fixtureApk.set(
        rootProject.layout.projectDirectory.file(
            "testplugin/build/outputs/apk/debug/testplugin-debug.apk"
        )
    )
    outputDir.set(layout.buildDirectory.dir("generated/fixturePluginAssets"))
    dependsOn(":testplugin:assembleDebug")
}

android {
    @Suppress("UnstableApiUsage")
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // Looks like google likes to add metadata only they can read https://gitlab.com/IzzyOnDroid/repo/-/work_items/491
    dependenciesInfo {
        // Disables dependency metadata when building APKs.
        includeInApk = false
        // Disables dependency metadata when building Android App Bundles.
        includeInBundle = false
    }

    androidComponents {
        onVariants { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(
                generateGitHash,
                GenerateGitHashTask::outputDir
            )
            variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(
                copyFixturePlugin,
                CopyFixturePluginTask::outputDir
            )
        }
    }

    // Reads local.properties once for signing and BuildConfig keys
    val localProperties = gradleLocalProperties(rootDir, project.providers)

    signingConfigs {
        // We just use SIGNING_KEY_ALIAS here since it won't change
        // so won't kill the configuration cache.
        if (System.getenv("SIGNING_KEY_ALIAS") != null) {
            create("prerelease") {
                val tmpFilePath = System.getProperty("user.home") + "/work/_temp/keystore/"
                val prereleaseStoreFile: File? = File(tmpFilePath).listFiles()?.firstOrNull()

                storeFile = prereleaseStoreFile?.let { file(it) }
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }

        val releaseStoreFile = (System.getenv("RELEASE_STORE_FILE") ?: localProperties["release.storeFile"] ?: "").toString()
        val releaseStorePassword = (System.getenv("RELEASE_STORE_PASSWORD") ?: localProperties["release.storePassword"] ?: "").toString()
        val releaseKeyAlias = (System.getenv("RELEASE_KEY_ALIAS") ?: localProperties["release.keyAlias"] ?: "").toString()
        val releaseKeyPassword = (System.getenv("RELEASE_KEY_PASSWORD") ?: localProperties["release.keyPassword"] ?: "").toString()
        if (releaseStoreFile.isNotBlank() &&
            releaseStorePassword.isNotBlank() &&
            releaseKeyAlias.isNotBlank() &&
            releaseKeyPassword.isNotBlank()
        ) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    val gitCommitTimestamp = providers.exec {
        commandLine("git", "log", "-1", "--format=%ct")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { out ->
        out.trim().toLongOrNull()?.times(1000L) ?: 1700000000000L
    }

    val buildTimestamp = providers.environmentVariable("BUILD_TIMESTAMP")
        .map { it.toLong() }
        .orElse(providers.gradleProperty("buildTimestamp").map { it.toLong() })
        .orElse(gitCommitTimestamp)
        .get()

    defaultConfig {
        applicationId = "com.lagradost.cloudstream3"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = libs.versions.versionCode.get().toInt()
        versionName = libs.versions.versionName.get()

        manifestPlaceholders["target_sdk_version"] = libs.versions.targetSdk.get()

        // BUILD-03: values come from environment/local.properties and must not be able
        // to break out of the generated Java string literal.
        fun buildConfigString(value: String): String =
            "\"" + value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n") + "\""

        buildConfigField(
            "long",
            "BUILD_DATE",
            "${buildTimestamp}L"
        )
        val simklId = (System.getenv("SIMKL_CLIENT_ID") ?: localProperties["simkl.id"] ?: "").toString()
        buildConfigField(
            "String",
            "SIMKL_CLIENT_ID",
            buildConfigString(simklId)
        )
        // SEC-02: SIMKL_CLIENT_SECRET is deliberately not emitted. The APK is not
        // minified, so a compiled secret is trivially extractable; the device/PIN
        // flow is a public client and must not depend on one. Reject stale local
        // configurations instead of silently compiling a secret again later.
        val legacySimklSecret =
            (System.getenv("SIMKL_CLIENT_SECRET") ?: localProperties["simkl.secret"] ?: "").toString()
        if (legacySimklSecret.isNotBlank()) {
            throw GradleException(
                "SIMKL_CLIENT_SECRET/simkl.secret is no longer supported: client builds must not " +
                    "embed the Simkl OAuth secret. Remove it from the environment/local.properties " +
                    "and rotate the previously exposed secret."
            )
        }
        val malKey = (System.getenv("MAL_KEY") ?: localProperties["mal.key"] ?: "").toString()
        buildConfigField(
            "String",
            "MAL_KEY",
            buildConfigString(malKey)
        )
        val anilistKey = (System.getenv("ANILIST_KEY") ?: localProperties["anilist.key"] ?: "").toString()
        buildConfigField(
            "String",
            "ANILIST_KEY",
            buildConfigString(anilistKey)
        )
        val opensubtitlesKey = (System.getenv("OPENSUBTITLES_KEY") ?: localProperties["opensubtitles.key"] ?: "").toString()
        buildConfigField(
            "String",
            "OPEN_SUBTITLES_KEY",
            buildConfigString(opensubtitlesKey)
        )
        val tmdbKey = (System.getenv("TMDB_API_KEY") ?: localProperties["tmdb.key"] ?: "").toString()
        buildConfigField(
            "String",
            "TMDB_API_KEY",
            buildConfigString(tmdbKey)
        )
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isDebuggable = false
            if (signingConfigs.names.contains("release")) {
                signingConfig = signingConfigs.getByName("release")
            }
            // CloudStream hosts external .cs3 DexClassLoader plugins that resolve host Kotlin stdlib,
            // coroutine, and library symbols dynamically at runtime; R8 stripping breaks plugin loading.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
            // applicationIdSuffix = ".debug"
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions.add("state")
    productFlavors {
        create("stable") {
            dimension = "state"
        }
        create("prerelease") {
            dimension = "state"
            applicationIdSuffix = ".prerelease"
            if (signingConfigs.names.contains("prerelease")) {
                signingConfig = signingConfigs.getByName("prerelease")
            } else {
                logger.info("No prerelease signing config!")
            }
            versionNameSuffix = "-PRE"
            versionCode = providers.environmentVariable("VERSION_CODE")
                .map { it.toInt() }
                .orElse(providers.gradleProperty("versionCode").map { it.toInt() })
                .orElse((buildTimestamp / 60000).toInt()).get()
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.toVersion(javaTarget.target)
        targetCompatibility = JavaVersion.toVersion(javaTarget.target)
    }

    java {
        // Use Java 17 toolchain even if a higher JDK runs the build.
        // Targets JVM 11 bytecode (libs.versions.jvmTarget).
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(libs.versions.jdkToolchain.get()))
        }
    }

    lint {
        checkReleaseBuilds = false

        // Toolchain and dependency upgrades are filed by Dependabot (.github/dependabot.yml),
        // not by whoever touches a feature. They stay in the HTML report but out of the CI
        // warning count, which also removes their Maven-metadata-dependent variance from CI.
        informational += setOf(
            "GradleDependency",
            "NewerVersionAvailable",
            "AndroidGradlePluginVersion",
        )

        // Accepted and recorded in docs/verification-baseline.md.
        // - OldTargetApi: targetSdk stays on 36 until a release can be device-tested on 37.
        // - Aligned16KB: only the prebuilt conscrypt-android 2.5.2 and torrentserver arm64
        //   libraries are unaligned; both are pinned for compatibility and cannot be rebuilt here.
        // - The layout heuristics below fire on hand-tuned player/TV screens whose weights, ids and
        //   drawable hit areas are driven from code. Rewriting them without a device in CI is a
        //   visual regression risk for an advisory inflation count.
        disable += setOf(
            "OldTargetApi",
            "Aligned16KB",
            "NestedWeights",
            "TooManyViews",
            "TooDeepLayout",
            "MergeRootFrame",
            "UseCompoundDrawables",
            "UselessParent",
        )
    }

    bundle {
        language {
            // Every translation ships in the base APK and the in-app locale switcher relies on
            // all of them being present, so a bundle build must not split by language.
            enableSplit = false
        }
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.version",
                "META-INF/LICENSE*",
                "META-INF/**/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
            )
        }
        jniLibs {
            // Enables legacy JNI packaging to reduce APK size (similar to builds before minSdk 23).
            // Note: This may increase app startup time slightly.
            useLegacyPackaging = true
        }
    }

    namespace = "com.lagradost.cloudstream3"
}

dependencies {
    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.json)
    androidTestImplementation(libs.core)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.instancio.core)
    androidTestImplementation(libs.junit.ktx)
    androidTestImplementation(libs.kotlin.test)

    // Android Core & Lifecycle
    implementation(libs.core.ktx)
    implementation(libs.activity.ktx)
    implementation(libs.annotation)
    implementation(libs.appcompat)
    implementation(libs.fragment.ktx)
    implementation(libs.bundles.lifecycle)
    implementation(libs.bundles.navigation)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.serialization.json) // JSON Parser

    // Design & UI
    implementation(libs.preference.ktx)
    implementation(libs.material)
    implementation(libs.constraintlayout)

    // Coil Image Loading
    implementation(libs.bundles.coil)

    // Media 3 (ExoPlayer)
    implementation(libs.bundles.media3)
    implementation(libs.media3.transformer) // DASH downloads export to MP4
    implementation(libs.video)

    // FFmpeg Decoding
    implementation(libs.bundles.nextlib)

    // Anime-db for filler
    implementation(libs.anime.db)

    // PlayBack
    implementation(libs.colorpicker) // Subtitle Color Picker
    implementation(libs.newpipeextractor) // For Trailers
    implementation(libs.juniversalchardet) // Subtitle Decoding

    // UI Stuff
    implementation(libs.shimmer) // Shimmering Effect (Loading Skeleton)
    implementation(libs.palette.ktx) // Palette for Images -> Colors
    implementation(libs.tvprovider)
    implementation(libs.overlappingpanels) // Gestures
    implementation(libs.biometric) // Fingerprint Authentication
    implementation(libs.previewseekbar.media3) // SeekBar Preview
    implementation(libs.qrcode.kotlin) // QR Code for PIN Auth on TV

    // Extensions & Other Libs
    implementation(libs.jsoup) // HTML Parser
    implementation(libs.ksoup) // HTML Parser
    implementation(libs.rhino) // Run JavaScript
    implementation(libs.safefile) // To Prevent the URI File Fu*kery
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio) // NIO Flavor Needed for NewPipeExtractor
    implementation(libs.conscrypt.android) // To Fix SSL Fu*kery on Android 9
    implementation(libs.jackson.module.kotlin) // JSON Parser
    implementation(libs.zipline)

    // Temp/deprecated; will be removed once extensions have time to migrate from using it
    implementation(libs.gson)
    // Deprecated; will be removed once extensions have time to migrate from using it
    implementation(libs.fuzzywuzzy)

    // Torrent Support
    implementation(libs.torrentserver)

    // Downloading & Networking
    implementation(libs.work.runtime.ktx)
    implementation(libs.nicehttp) // HTTP Lib

    implementation(libs.bundles.compose)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.kotlinx.io.core) // Logcat parser
    implementation(libs.profileinstaller)
    implementation(libs.libass.media)

    implementation(project(":library"))
    implementation(project(":shared"))
}

tasks.register<Jar>("androidSourcesJar") {
    archiveClassifier.set("sources")
    from(android.sourceSets.getByName("main").java.directories) // Full Sources
}

tasks.register<Copy>("copyJar") {
    dependsOn("bundlePrereleaseDebugClassesToCompileJar", ":library:jvmJar")
    from(
        "build/intermediates/compile_app_classes_jar/prereleaseDebug/bundlePrereleaseDebugClassesToCompileJar",
        "../library/build/libs"
    )
    into("build/app-classes")
    include("classes.jar", "library-jvm*.jar")
    // Remove the version
    rename("library-jvm.*.jar", "library-jvm.jar")
}

// Merge the app classes and the library classes into classes.jar
tasks.register<Jar>("makeJar") {
    // Duplicates cause hard to catch errors, better to fail at compile time.
    duplicatesStrategy = DuplicatesStrategy.FAIL
    dependsOn(tasks.getByName("copyJar"))
    from(
        zipTree("build/app-classes/classes.jar"),
        zipTree("build/app-classes/library-jvm.jar")
    )
    destinationDirectory.set(layout.buildDirectory)
    archiveBaseName = "classes"
}

tasks.withType<KotlinJvmCompile> {
    compilerOptions {
        jvmTarget.set(javaTarget)
        jvmDefault.set(JvmDefaultMode.ENABLE)
        optIn.addAll(
            "com.lagradost.cloudstream3.InternalAPI",
            "com.lagradost.cloudstream3.Prerelease",
        )
    }
}

dokka {
    moduleName = "App"
    dokkaSourceSets {
        configureEach {
            suppress = name != "prereleaseDebug"
            analysisPlatform = KotlinPlatform.JVM
            displayName = "JVM"
            documentedVisibilities(
                VisibilityModifier.Public,
                VisibilityModifier.Protected
            )

            sourceLink {
                localDirectory = file("..")
                remoteUrl("https://github.com/recloudstream/cloudstream/tree/master")
                remoteLineSuffix = "#L"
            }
        }
    }
}
