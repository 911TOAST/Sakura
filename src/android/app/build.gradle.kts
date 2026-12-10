// SPDX-FileCopyrightText: Copyright 2026 Eden Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright yuzu/Citra Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

// import android.annotation.SuppressLint
import com.android.build.gradle.api.ApplicationVariant
import kotlin.collections.setOf
import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
import com.github.triplet.gradle.androidpublisher.ReleaseStatus
import org.gradle.api.tasks.Copy

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-parcelize")
    kotlin("plugin.serialization") version "1.9.20"
    id("androidx.navigation.safeargs.kotlin")
    id("org.jlleitschuh.gradle.ktlint") version "11.4.0"
    id("com.github.triplet.play") version "3.8.6"
    id("idea")
}

/**
 * Use the number of seconds/10 since Jan 1 2016 as the versionCode.
 * This lets us upload a new build at most every 10 seconds for the
 * next 680 years.
 */
val autoVersion = (((System.currentTimeMillis() / 1000) - 1451606400) / 10).toInt()

val edenDir = project(":suyu").projectDir

@Suppress("UnstableApiUsage")
android {
    namespace = "org.yuzu.yuzu_emu"

    compileSdkVersion = "android-36"
    ndkVersion = "28.2.13676358"

    val isNightly =
        providers.gradleProperty("nightly").orNull?.toBooleanStrictOrNull() ?: false

    buildFeatures {
        viewBinding = true
        compose = true
    }

    composeOptions {
        // Gradle resolves the Kotlin compiler to 1.9.24 here, and the extension version is
        // checked against it at build time: 1.5.14 is the pair for 1.9.24.
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        // This is necessary for libadrenotools custom driver loading
        jniLibs.useLegacyPackaging = true
    }

    androidResources {
        generateLocaleConfig = true
        // Slim build: ship English only. The 23 other translations are a large share of
        // resources.arsc, which Android stores uncompressed in the APK.
        localeFilters += listOf("en")
    }

    defaultConfig {
        applicationId = "com.sakura.emulator"
        minSdk = 26
        targetSdk = 36
        versionName = getGitVersion()
        versionCode = autoVersion

        externalNativeBuild {
            cmake {
                val extraCMakeArgs =
                    (project.findProperty("YUZU_ANDROID_ARGS") as String?)?.split("\\s+".toRegex())
                        ?: emptyList()

                arguments.addAll(
                    listOf(
                        "-DENABLE_QT=0", // Don't use QT
                        // Android ships the Vulkan backend plus the Malikan profile only. Leaving
                        // OpenGL on compiled the entire GL renderer (~60 sources, its own blit
                        // screen, pipeline and texture caches) into libyuzu-android.so for code
                        // no APK path can ever select.
                        "-DENABLE_OPENGL=0",
                        // The Khronos validation layer is a ~24 MB diagnostic payload that shipped
                        // in every release APK and is only used when a developer turns it on in
                        // Quick tweaks. Debug builds can still fetch it with
                        // -PYUZU_ANDROID_ARGS=-DYUZU_DOWNLOAD_ANDROID_VVL=ON (it is appended after
                        // this list, so it wins).
                        "-DYUZU_DOWNLOAD_ANDROID_VVL=OFF",
                        "-DENABLE_WEB_SERVICE=1", // Enable web service
                        "-DANDROID_ARM_NEON=true", // cryptopp requires Neon to work
                        "-DYUZU_USE_CPM=ON",
                        "-DCPMUTIL_FORCE_BUNDLED=ON",
                        "-DYUZU_USE_BUNDLED_FFMPEG=ON",
                        "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON",
                        "-DBUILD_TESTING=OFF",
                        "-DYUZU_TESTS=OFF",
                        "-DDYNARMIC_TESTS=OFF",
                        "-DYUZU_CMD=OFF",
                        "-DENABLE_SDL2=OFF",
                        "-DCMAKE_BUILD_TYPE=Release",
                        *extraCMakeArgs.toTypedArray()
                    )
                )

                providers.environmentVariable("GLSLANGVALIDATOR").orNull?.let {
                    if (file(it).isFile) {
                        arguments.add("-DGLSLANGVALIDATOR=$it")
                    }
                }

                // CI-only compiler cache: the workflow sets USE_CCACHE=1 and restores
                // CCACHE_DIR from the Actions cache, so unchanged TUs are reused across
                // runs instead of recompiling all ~1800 sources on a fresh runner.
                // AGP builds in a random .cxx/<hash> dir whose absolute path leaks into
                // linemarkers/__FILE__/debug info and changes ccache's hash every run
                // (run 8: 355 MB restored, 1.3% hits), so map the repo root to a fixed
                // prefix; the workflow also sets CCACHE_BASEDIR for the same reason.
                providers.environmentVariable("USE_CCACHE").orNull?.let {
                    if (it == "1") {
                        val repoRoot = rootDir.parentFile.parentFile.absolutePath
                        arguments.addAll(listOf(
                            "-DCMAKE_C_COMPILER_LAUNCHER=ccache",
                            "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache",
                            "-DCMAKE_C_FLAGS=-ffile-prefix-map=$repoRoot=/sakura",
                        ))
                        cppFlags.add("-ffile-prefix-map=$repoRoot=/sakura")
                    }
                }

                cppFlags.addAll(
                    listOf(
                        "-O3",
                        "-flto=thin",
                        "-fvisibility=hidden",
                        "-fvisibility-inlines-hidden",
                        "-fomit-frame-pointer",
                        "-fno-math-errno",
                        "-fstrict-aliasing",
                        "-funroll-loops",
                        "-fvectorize",
                        "-fslp-vectorize"
                    )
                )

                if (isNightly) {
                    arguments.addAll(listOf(
                        "-DENABLE_UPDATE_CHECKER=ON",
                        "-DNIGHTLY_BUILD=ON",
                    ))
                }

                abiFilters("arm64-v8a")
            }
        }
    }

    val keystoreFile = System.getenv("ANDROID_KEYSTORE_FILE")
    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASS")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEYSTORE_PASS")
            }
        }
        create("default") {
            // Local builds sign with ~/.secret, which lives OUTSIDE the repo so it can
            // never be committed or uploaded by accident. CI restores/generates
            // debug.keystore in the workspace instead, which takes precedence there.
            val ciKeystore = file("$projectDir/debug.keystore")
            storeFile = if (ciKeystore.exists()) ciKeystore else file("$projectDir/../../../../.secret")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // The app name is constructed with the appNameSuffix and appNameBase manifest placeholders
    // suffix is used for build type--remember to include a space beforehand

    // Define build types, which are orthogonal to product flavors.
    buildTypes {
        // Signed by release key, allowing for upload to Play Store.
        release {
            signingConfig = if (keystoreFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("default")
            }

            if (isNightly) {
                applicationIdSuffix = ".nightly"
                manifestPlaceholders += mapOf("appNameSuffix" to " Nightly")
            } else {
                manifestPlaceholders += mapOf("appNameSuffix" to "")
            }

            isMinifyEnabled = true
            // R8 already knows which code survives; let the resource shrinker drop every
            // drawable, layout, string and style that no surviving reference reaches. Nothing in
            // this APK looks resources up by name at runtime (the only getIdentifier call targets
            // a framework integer), so this is pure dead weight removal.
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }

        // builds a release build that doesn't need signing
        // Attaches 'debug' suffix to version and package name, allowing installation alongside the release build.
        register("relWithDebInfo") {
            isDefault = true
            signingConfig = signingConfigs.getByName("default")
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            manifestPlaceholders += mapOf("appNameSuffix" to " Debug Release")

            versionNameSuffix = "-relWithDebInfo"
            applicationIdSuffix = ".relWithDebInfo"
            isJniDebuggable = false
        }

        // Signed by debug key disallowing distribution on Play Store.
        // Attaches 'debug' suffix to version and package name, allowing installation alongside the release build.
        debug {
            signingConfig = signingConfigs.getByName("default")
            isDebuggable = true
            isJniDebuggable = true
            versionNameSuffix = "-debug"
            applicationIdSuffix = ".debug"

            manifestPlaceholders += mapOf("appNameSuffix" to " Debug")
        }
    }

    // appNameBase is used for the primary identifier
    // this should be "Sakura <flavorName>"
    flavorDimensions.add("version")
    productFlavors {
        create("mainline") {
            dimension = "version"
            isDefault = true

            manifestPlaceholders += mapOf("appNameBase" to "Sakura")
            resValue("string", "app_name_suffixed", "Sakura")

            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }

        create("optimized") {
            dimension = "version"
            manifestPlaceholders += mapOf("appNameBase" to "Sakura Optimized")
            resValue("string", "app_name_suffixed", "Sakura Optimized")
            applicationId = "com.sakura.emulator.optimized"

            externalNativeBuild {
                cmake {
                    arguments.add("-DSAKURA_OPTIMIZED=ON")
                    // Tune for the Cortex-A78/A55 cluster used by the MT6878 while
                    // keeping the -march floor at the armv8-a baseline: -mtune only
                    // changes scheduling, never the ISA, so this flavor stays safe
                    // on ARMv8.0-only hardware and on little clusters without the
                    // optional ARMv8.2 extensions. The previous armv8.2 preset
                    // (+dotprod+fp16+lse) is still selectable by hand for builds
                    // targeting known hardware, but ARMv8.2-A alone does not
                    // guarantee FEAT_LSE/FEAT_DotProd/FEAT_FP16, so it must not be
                    // the distributable default. Runtime-dispatched code checks
                    // Common::g_arm64_caps (AT_HWCAP) before using those extensions.
                    arguments.add("-DYUZU_BUILD_PRESET=a78-tuned")
                    // Drop stack canaries only in the aggressive flavor. The mainline, legacy
                    // and debug builds keep the NDK's default stack protector.
                    cppFlags.add("-fno-stack-protector")
                    // The optimized flavor exports no symbol a later object could
                    // legally preempt (all internals are hidden-visibility), so
                    // skipping ELF semantic-interposition checks removes a loader
                    // indirection the default NDK flags would otherwise keep.
                    cppFlags.add("-fno-semantic-interposition")
                    // Allow Clang to fuse FP multiply+add into single-cycle FMADD/FMLA.
                    cppFlags.add("-ffp-contract=fast")
                    // Replace Bionic's scudo allocator with mimalloc for the whole native
                    // library: the emulator's hot paths (IR nodes, scheduler command lambdas,
                    // small_vector overflows, cache interval sets) allocate/free heavily across
                    // many threads, and mimalloc's per-thread arenas cut CPU frame time and
                    // tighten 1% lows relative to scudo.
                    arguments.add("-DYUZU_ENABLE_MIMALLOC=ON")
                }
            }

            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }

        create("legacy") {
            dimension = "version"
            manifestPlaceholders += mapOf("appNameBase" to "Sakura Legacy")
            resValue("string", "app_name_suffixed", "Sakura Legacy")
            applicationId = "com.sakura.emulator.legacy"

            externalNativeBuild {
                cmake {
                    arguments.add("-DYUZU_LEGACY=ON")
                }
            }

            sourceSets {
                getByName("legacy") {
                    res.srcDirs("src/main/legacy")
                }
            }

            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    externalNativeBuild {
        cmake {
            version = "3.31.6"
            path = file("${edenDir}/CMakeLists.txt")
        }
    }

    productFlavors.all {
        val currentName = manifestPlaceholders["appNameBase"] as? String ?: "Sakura"
        val suffix = if (isNightly) " Nightly" else ""

        // apply nightly suffix I/A
        resValue("string", "app_name_suffixed", "$currentName$suffix")
        resValue("string", "app_name", "$currentName$suffix")
    }
}

idea {
    module {
        // Inclusion to exclude build/ dir from non-Android
        excludeDirs.add(file("${edenDir}/build"))

        // also exclude CPM cache from automatic indexing
        excludeDirs.add(file("${edenDir}/.cache"))
    }
}

tasks.register<Delete>("ktlintReset", fun Delete.() {
    delete(File(layout.buildDirectory.toString() + File.separator + "intermediates/ktLint"))
})

val showFormatHelp = {
    logger.lifecycle(
        "If this check fails, please try running \"gradlew ktlintFormat\" for automatic " +
                "codestyle fixes"
    )
}
tasks.getByPath("ktlintKotlinScriptCheck").doFirst { showFormatHelp.invoke() }
tasks.getByPath("ktlintMainSourceSetCheck").doFirst { showFormatHelp.invoke() }
tasks.getByPath("loadKtlintReporters").dependsOn("ktlintReset")

ktlint {
    version.set("0.47.1")
    android.set(true)
    ignoreFailures.set(false)
    disabledRules.set(
        setOf(
            "no-wildcard-imports",
            "package-name",
            "import-ordering"
        )
    )
    reporters {
        reporter(ReporterType.CHECKSTYLE)
    }
}

play {
    val keyPath = System.getenv("SERVICE_ACCOUNT_KEY_PATH")
    if (keyPath != null) {
        serviceAccountCredentials.set(File(keyPath))
    }
    track.set(System.getenv("STORE_TRACK") ?: "internal")
    releaseStatus.set(ReleaseStatus.COMPLETED)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.fragment:fragment-ktx:1.8.6")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil:2.2.2")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.17.2")
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("org.commonmark:commonmark:0.22.0")
    implementation("androidx.navigation:navigation-fragment-ktx:2.8.9")
    implementation("androidx.navigation:navigation-ui-ktx:2.8.9")
    implementation("info.debatty:java-string-similarity:2.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation(platform("androidx.compose:compose-bom:2024.02.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-text")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.activity:activity-compose:1.8.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("net.swiftzer.semver:semver:2.0.0")
    // Wallpaper tuning/search logic is plain Kotlin; these cover it without an emulator.
    testImplementation("junit:junit:4.13.2")
}

fun runGitCommand(command: List<String>): String {
    return try {
        ProcessBuilder(command)
            .directory(project.rootDir)
            .redirectOutput(ProcessBuilder.Redirect.PIPE)
            .redirectError(ProcessBuilder.Redirect.PIPE)
            .start()
            .inputStream.bufferedReader()
            .use { it.readText() }
            .trim()
    } catch (e: Exception) {
        logger.error("Cannot find git")
        ""
    }
}

fun getGitVersion(): String {
    val gitVersion = runGitCommand(
        listOf(
            "git",
            "describe",
            "--always",
            "--long"
        )
    ).replace(Regex("(-0)?-[^-]+$"), "")
    val versionName = if (System.getenv("GITHUB_ACTIONS") != null) {
        System.getenv("GIT_TAG_NAME") ?: gitVersion
    } else {
        gitVersion
    }
    return versionName.ifEmpty { "0.0" }
}

afterEvaluate {
    val artifactsDir = layout.projectDirectory.dir("${edenDir}/artifacts")
    val outputsDir = layout.buildDirectory.dir("outputs").get()

    android.applicationVariants.forEach { variant ->
        val variantName = variant.name
        val variantTask = variantName.replaceFirstChar { it.uppercaseChar() }

        val flavor = variant.flavorName
        val type = variant.buildType.name

        val baseName = "app-$flavor-$type"

        val apkFile = outputsDir.file("apk/$flavor/$type/$baseName.apk")
        val aabFile = outputsDir.file("bundle/$variantName/$baseName.aab")

        val taskName = "copy${variantTask}Outputs"

        tasks.register<Copy>(taskName) {
            group = "publishing"
            description = "Copy APK and AAB for $variantName to $artifactsDir"

            from(apkFile) {
                rename { "Sakura-$flavor-$type.apk" }
            }
            from(aabFile) {
                rename { "Sakura-$flavor-$type.aab" }
            }
            into(artifactsDir)

            dependsOn("assemble${variantTask}")
            dependsOn("bundle${variantTask}")
        }
    }
}
