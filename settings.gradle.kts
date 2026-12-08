// Repositories, in the order Gradle asks them:
//   1. Google Maven (google()): AndroidX, Media3, the Android Gradle plugin. Limited to those groups so Gradle never asks it for anything else.
//   2. Google's mirror of Maven Central (maven-central.storage-download.googleapis.com): fast, and reachable from the cloud container.
//   3. Maven Central itself: fallback if the mirror is missing an artifact or is down.
//   4. Gradle Plugin Portal (plugins only).
val mavenCentralGoogleMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

pluginManagement {
    repositories {
        google {
            content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("com\\.google.*"); includeGroupByRegex("androidx.*") }
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGoogleMirror" }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("com\\.google.*"); includeGroupByRegex("androidx.*") }
        }
        maven(mavenCentralGoogleMirror) { name = "MavenCentralGoogleMirror" }
        mavenCentral()
        // GeckoView (Mozilla) for the optional :discover companion app only
        maven("https://maven.mozilla.org/maven2/") { name = "Mozilla"; content { includeGroup("org.mozilla.geckoview") } }
    }
}

rootProject.name = "TikLive"
include(":app")
include(":discover")
