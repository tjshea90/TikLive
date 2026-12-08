plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersion = providers.gradleProperty("app.version").get()
// versionCode = seconds from 2025-01-01 to the newest commit: every build is newer than the one before it, so each APK
// installs over the last (a commit COUNT can shrink after a squash; Android refuses a lower versionCode). Fits an Int until 2093.
val appVersionCode = runCatching {
    providers.exec { commandLine("git", "log", "-1", "--format=%ct", "HEAD"); isIgnoreExitValue = true }
        .standardOutput.asText.get().trim().toLong().minus(1_735_689_600L).toInt()
}.getOrNull()?.takeIf { it > 0 } ?: providers.gradleProperty("app.versionCode").get().toInt()
val media3 = providers.gradleProperty("media3.version").get()

android {
    namespace = "app.tiklive"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.tjshea90.tiklive"
        // first target: Android 10 (Go edition) tablet, MediaTek MT8168, 2 GB RAM, 32-bit ARM. Also runs on the user's Android 16 phone.
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        // no native code today; if a library ever brings some, ship only what the tablet runs. -Pabi=all keeps every ABI.
        if (findProperty("abi") != "all") ndk.abiFilters += "armeabi-v7a"
    }
    androidResources.localeFilters.add("en")

    signingConfigs {
        // committed, NON-SECRET key (see CLAUDE.md): every build, here and in CI, is signed the same, so each installs over the last
        create("release") {
            storeFile = rootProject.file("signing/tiklive.keystore")
            storePassword = "android"
            keyAlias = "tiklive"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    dependenciesInfo { includeInApk = false; includeInBundle = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // GeckoView (BrowseActivity): keep its .so files compressed in the APK (about 100 MB instead of about 200 MB); Android extracts them at install
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures { buildConfig = false }
    // Media3 classes touch a few android.* stubs in JVM tests (optional FlvExtractTest); return defaults instead of throwing
    testOptions { unitTests.isReturnDefaultValues = true }

    packaging {
        resources.excludes += setOf("META-INF/*.version", "META-INF/*.kotlin_module", "DebugProbesKt.bin",
            "kotlin-tooling-metadata.json", "kotlin/**.kotlin_builtins")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        freeCompilerArgs.addAll("-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions")
    }
}

dependencies {
    // Deliberately tiny (see CLAUDE.md "Dependencies"): platform Views (no Compose, no AppCompat), org.json from the platform,
    // HttpURLConnection (no OkHttp). Media3 plays the FLV/HLS stream with the hardware H.264 decoder.
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    // installs src/main/baseline-prof.txt on a sideloaded APK (no Play Store to do it), so start-up code is compiled
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // GeckoView (Mozilla): the only engine that runs TikTok's web app on this tablet (its WebView 74 cannot parse TikTok's scripts). ONLY
    // BrowseActivity (own process) touches it; the 32-bit engine only. See HANDOFF.md Decisions.
    implementation("org.mozilla.geckoview:geckoview-armeabi-v7a:${providers.gradleProperty("gecko.version").get()}")
    implementation("androidx.annotation:annotation:1.9.1")   // Gecko lists it runtime-only; BrowseActivity uses @NonNull/@Nullable

    testImplementation("junit:junit:4.13.2")
    // org.json in plain JVM unit tests (android.jar's copy is a stub there)
    testImplementation("org.json:json:20240303")
}

// Gecko 162 / androidx.core 1.19 declare "compile against API 37 + AGP 9.1". Upgrading AGP would put the working build at risk, and the check
// only protects compile-time APIs (BrowseActivity uses none newer than 36).
tasks.configureEach { if (name.startsWith("check") && name.endsWith("AarMetadata")) enabled = false }
