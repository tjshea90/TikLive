---
name: android-build
description: Build, test, check and release the TikLive Android app from a cloud container with no emulator and no device - setup, Gradle commands, API-29 check, size check, CI releases and what cannot be verified here. Use before any build, dependency change or release.
---

# Building TikLive

## Setup (once per container)
`bash tools/setup.sh` installs the Android SDK to `/opt/android-sdk` (cmdline-tools, platforms 36 and 29, build-tools
36.0.0, platform-tools), writes `local.properties`, warms the Gradle wrapper. `--check` only reports; `--build` also
runs the unit tests and a debug build. Idempotent.

Repositories (settings.gradle.kts): Google Maven (AndroidX/Media3/AGP only) -> Google's mirror of Maven Central
`https://maven-central.storage-download.googleapis.com/maven2/` -> Maven Central -> Gradle Plugin Portal.

## Commands
- Unit tests: `./gradlew :app:testDebugUnitTest`
- Release APK (R8 + resource shrinking, signed with the committed key): `./gradlew :app:assembleRelease`
  -> `app/build/outputs/apk/release/app-release.apk`
- Debug APK: `./gradlew :app:assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`
- Calls to APIs that do not exist on Android 10 (crash on the tablet): after any dependency change or new platform call
  `./gradlew :app:assembleDebug && python3 tools/apicheck.py` (needs platforms;android-29, setup.sh installs it).
- Size: `ls -l app/build/outputs/apk/release/*.apk` and record it in HANDOFF.md. Budget: under 6 MB (foundation with
  Media3 should be about 2-3 MB; anything that adds more than 500 KB needs a reason in HANDOFF.md Decisions).
- Long builds: run Gradle in the background with output to a log and wait on the log; a foreground command can time out.

## Stack (proven on the tablet in tjshea90/yt-lite; upgrade one thing at a time and say why)
AGP 8.10.1 · Gradle wrapper 9.3.0 · Kotlin 2.2.0 · JDK 17 target (21 to run Gradle) · Media3 1.7.1 · compileSdk/targetSdk 36 · minSdk 29.
Dependencies are deliberately few: platform `Activity` + Views (no AppCompat, no Compose), `org.json` from the platform,
`HttpURLConnection` (gzip built in), Media3 exoplayer + hls + ui, profileinstaller. Adding a library = a Decision entry.

## Signing and installing
`signing/tiklive.keystore` (alias `tiklive`, passwords `android`) is committed ON PURPOSE and is not a secret: every
build from any session or CI has the same signature, so the user can install each APK over the last one.

## CI and releases (.github/workflows/build.yml)
- Every push to `main` and every PR: unit tests + release APK, uploaded as an artifact. A pushed tip starting `wip:` is skipped.
- A push to `main` whose TIP commit message starts `milestone(NAME):` also publishes GitHub Release NAME with
  `TikLive-NAME.apk` (CI creates the tag: tag pushes from the cloud container get HTTP 403).
- After pushing, read the run: `gh api 'repos/tjshea90/tiklive/actions/runs?branch=main&per_page=3' --jq '.workflow_runs[] | [.head_sha[0:7], .status, .conclusion, .display_title] | @tsv'`
- Use REST (`gh api repos/...`) only: GraphQL and account-wide endpoints are blocked from the cloud session. Repo settings
  (description, topics) also return 403: give the user the text to paste instead.

## What cannot be verified here
No emulator, no device. The user's tablet (and Android 16 phone) are the only real tests. Every report says what was NOT
verified: playback, memory, start time, look on the 600x973 @170 dpi panel at font scale 1.2.
Static checks that DO work here: unit tests (pure Kotlin parsers on saved fixtures), apicheck, lint (`./gradlew :app:lintRelease`),
APK size, `tools/probe_live.py` against the real TikTok pages.
