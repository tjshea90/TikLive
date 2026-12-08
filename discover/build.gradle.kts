plugins {
    id("com.android.application")
}

// OPTIONAL companion app (see HANDOFF.md "M4"): GeckoView (Mozilla's embeddable engine) opens tiktok.com/live so the user can
// browse / search / sign in on TikTok's own page; tapping a live hands it to TikLive and this process is killed (frees the RAM).
// A separate APK on purpose: the 91 MB engine must never be part of the 1 MB player. Java only: Gecko 162's classes carry
// Kotlin 2.4 metadata and this project compiles with Kotlin 2.2 (the :app module).
val appVersion = providers.gradleProperty("app.version").get()
val appVersionCode = runCatching {
    providers.exec { commandLine("git", "log", "-1", "--format=%ct", "HEAD"); isIgnoreExitValue = true }
        .standardOutput.asText.get().trim().toLong().minus(1_735_689_600L).toInt()
}.getOrNull()?.takeIf { it > 0 } ?: providers.gradleProperty("app.versionCode").get().toInt()

android {
    namespace = "app.tiklive.discover"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.tjshea90.tiklive.discover"
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        ndk.abiFilters += "armeabi-v7a"   // the tablet is 32-bit; the dependency is the armeabi-v7a engine anyway
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("signing/tiklive.keystore")
            storePassword = "android"
            keyAlias = "tiklive"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // no R8: Gecko ships its own consumer rules and reflection-heavy JNI glue; a 90 MB engine is not the place to shave bytes
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug { signingConfig = signingConfigs.getByName("release") }
    }

    // keep the engine's .so files compressed inside the APK (about 90 MB instead of about 200 MB); Android extracts them at install
    packaging { jniLibs { useLegacyPackaging = true } }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources.localeFilters.add("en")
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")   // Gecko declares it runtime-only; our Activity uses @NonNull/@Nullable
    implementation("org.mozilla.geckoview:geckoview-armeabi-v7a:${providers.gradleProperty("gecko.version").get()}")
}

// Gecko 162 / androidx.core 1.19 declare "compile against API 37 + AGP 9.1". Upgrading AGP would put the working :app build at risk,
// and the check only protects compile-time APIs (our one Activity uses none newer than 36). Documented in HANDOFF.md M4.
tasks.configureEach { if (name.startsWith("check") && name.endsWith("AarMetadata")) enabled = false }
