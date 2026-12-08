#!/usr/bin/env bash
# One-shot, idempotent environment setup for a fresh container (Claude Code cloud session, Linux box, CI).
#   bash tools/setup.sh            JDK check + Android SDK + local.properties + Gradle warm-up (about 2-4 min the first time)
#   bash tools/setup.sh --build    the same, then a debug build + unit tests as proof the toolchain works
#   bash tools/setup.sh --check    only report what is present / missing, change nothing
# Safe to run again: everything already present is skipped. Needs network access to dl.google.com,
# maven.google.com (Google Maven), maven-central.storage-download.googleapis.com (Google's mirror of Maven Central),
# repo.maven.apache.org (Maven Central, fallback) and services.gradle.org (Gradle wrapper).
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}
PLATFORM="platforms;android-36"      # compileSdk / targetSdk
PLATFORM_MIN="platforms;android-29"  # minSdk: tools/apicheck.py reads its android.jar
BUILD_TOOLS="build-tools;36.0.0"
BUILD_TOOLS_AGP="build-tools;35.0.0"   # AGP 8.10 default; it would download it on the first build anyway
mode=${1:-}

ok()   { printf '  [ok]   %s\n' "$*"; }
miss() { printf '  [MISS] %s\n' "$*"; }
step() { printf '\n== %s\n' "$*"; }

step "Java (need 17+; 21 recommended)"
if command -v java >/dev/null && java -version 2>&1 | grep -qE 'version "(1[7-9]|2[0-9])'; then
  ok "$(java -version 2>&1 | grep -v JAVA_TOOL | grep -v _JAVA_OPTIONS | head -1)"
else
  miss "JDK 17+ not found"
  if [ "$mode" != "--check" ] && command -v apt-get >/dev/null && [ "$(id -u)" = 0 ]; then
    apt-get update -qq && apt-get install -y -qq openjdk-21-jdk-headless >/dev/null && ok "installed openjdk-21"
  else
    echo "  install a JDK 21 (e.g. apt-get install openjdk-21-jdk-headless) and run again"; exit 1
  fi
fi

step "Repositories reachable"
for u in https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/maven-metadata.xml \
         https://maven-central.storage-download.googleapis.com/maven2/org/jetbrains/kotlin/kotlin-stdlib/maven-metadata.xml \
         https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/maven-metadata.xml \
         https://services.gradle.org/distributions/; do
  c=$(curl -s -o /dev/null -m 20 -w '%{http_code}' "$u" || echo 000)
  [ "$c" = 200 ] && ok "$c ${u%%/maven2*}" || miss "$c $u"
done

step "Android SDK at $SDK"
have_sdk() { [ -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ] && [ -d "$SDK/platforms/android-36" ] \
             && [ -d "$SDK/platforms/android-29" ] && [ -d "$SDK/build-tools/36.0.0" ] && [ -d "$SDK/platform-tools" ]; }
if have_sdk; then ok "cmdline-tools, android-36, android-29, build-tools 36.0.0, platform-tools"
elif [ "$mode" = "--check" ]; then miss "SDK incomplete (run: bash tools/setup.sh)"
else
  mkdir -p "$SDK/cmdline-tools"
  if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
    zip=$(curl -s -m 30 https://dl.google.com/android/repository/repository2-3.xml \
          | grep -oE 'commandlinetools-linux-[0-9]+_latest\.zip' | sort -t- -k3 -n | tail -1)
    zip=${zip:-commandlinetools-linux-17093898_latest.zip}
    echo "  downloading $zip"
    tmp=$(mktemp -d)
    curl -fsSL -m 600 -o "$tmp/ct.zip" "https://dl.google.com/android/repository/$zip"
    (cd "$tmp" && unzip -q ct.zip) && rm -rf "$SDK/cmdline-tools/latest" && mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
    rm -rf "$tmp"
  fi
  SM="$SDK/cmdline-tools/latest/bin/sdkmanager"
  yes | "$SM" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
  "$SM" --sdk_root="$SDK" --install "platform-tools" "$PLATFORM" "$PLATFORM_MIN" "$BUILD_TOOLS" "$BUILD_TOOLS_AGP" 2>&1 | grep -vE '^\[=*' | tail -3
  have_sdk && ok "SDK installed" || { miss "SDK install incomplete"; exit 1; }
fi

if [ "$mode" != "--check" ]; then
  step "local.properties"
  echo "sdk.dir=$SDK" > "$ROOT/local.properties"; ok "sdk.dir=$SDK"
  step "Gradle wrapper (downloads Gradle once)"
  ./gradlew --version -q >/dev/null 2>&1 && ok "$(./gradlew --version 2>/dev/null | grep '^Gradle')" || { miss "gradlew failed"; exit 1; }
fi

step "Checkpoint ladder"
[ -s .checkpoint/trailers ] && ok ".checkpoint/trailers set" \
  || miss ".checkpoint/trailers missing: write the two attribution lines from your system reminder there"
git remote get-url origin >/dev/null 2>&1 && ok "origin $(git remote get-url origin | sed 's#//[^@]*@#//#')" || miss "no git remote"

if [ "$mode" = "--build" ]; then
  step "Proof build: unit tests + debug APK"
  ./gradlew --no-daemon -q :app:testDebugUnitTest :app:assembleDebug
  ls -l app/build/outputs/apk/debug/*.apk
fi
echo; echo "setup done. Build: ./gradlew :app:assembleRelease   Tests: ./gradlew :app:testDebugUnitTest"
