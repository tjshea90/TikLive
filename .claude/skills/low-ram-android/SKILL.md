---
name: low-ram-android
description: Building and checking apps for a 2 GB Android 10 (Go edition) tablet with a MediaTek MT8168 (32-bit ARM). Use when an app targets that tablet, any low-RAM or Android Go device, or when judging size, memory, start time or stutter of an Android app.
---

# Low-RAM Android: the 2 GB, Android 10 Go, MT8168 tablet

## The device
Android 10 = API 29 (`minSdk 29`). Go edition, 2 GB RAM, MediaTek MT8168 (four small Cortex-A53 cores), 32-bit userspace: an APK with native code must carry `armeabi-v7a`. Slow storage and CPU: what feels instant on a phone does not here.

## What Go edition switches off by default (developer.android.com/guide/topics/androidgo)
Picture-in-picture · draw over other apps (`SYSTEM_ALERT_WINDOW`) · split screen · live wallpapers · multi-display · launcher shortcuts · large images in widgets (RemoteViews) · VR. Never make a feature depend on one; give a plain alternative.

## Android's targets for Go devices (…/build-for-billions/device-capacity)
Installed size under 40 MB · memory (PSS) at most 90 MB · start under 5 s · smooth with 1 GB of RAM · `targetSdk` the latest.

## Build
- R8 shrinking and resource shrinking on in release (check the project's own recorded decisions before changing R8 settings).
- Ship a baseline profile (`androidx.profileinstaller` + `src/main/baseline-prof.txt` or the Gradle plugin). A sideloaded APK gets no profile from Play, so without one every screen starts uncompiled.
- No `largeHeap`. Few, small libraries: each costs start time and memory. No image-loading or animation library for a handful of icons.
- Keep only the languages and densities the app uses when libraries drag in many.

## Code
- `ActivityManager.isLowRamDevice()` / `memoryClass`: read less often, cache less, animate less.
- `onTrimMemory()`: drop caches and off-screen data.
- Nothing runs off screen unless the user asked: no polling, no services or wake locks for convenience; batch network work.
- Read and parse off the main thread; stream large answers instead of holding them as one string; bound every list and cache.
- Compose: stable parameters; lazy lists with `key` and `contentType`; no clock or ticker that redraws a whole screen; no blur, large shadows or stacked translucency; short, few animations. Load `compose-performance` for the detail.
- Newer platform features (predictive back, dynamic colour, themed icons, notification permission, edge-to-edge APIs) need a version check and a fallback on Android 10.

## Check it before calling it done
1. Screens at 800 dp wide and 600 dp wide, upright and sideways, and at font scale 1.3.
2. On a low-memory simulated device: Android 10 `x86` (32-bit) image, 2048 MB, `ro.config.low_ram=true`. In a project with `tools/emu.sh`:
   `bash tools/emu.sh start go` · `install APK` · `perf PACKAGE` (median cold start, memory, stuttering frames, size) · `crashes` · `stop`.
   Without it: `adb shell am start -W`, `adb shell dumpsys meminfo PKG`, `adb shell dumpsys gfxinfo PKG` after `adb shell cmd package compile -m speed-profile -f PKG`.
3. Compare before and after the change on the same device, release build. The simulator has a far faster processor than the MT8168 and is not real Go software: it proves a change made things better or worse, not what the tablet will measure. The tablet's own numbers are the truth.
