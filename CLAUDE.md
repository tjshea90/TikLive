# TikLive (repo `tjshea90/TikLive`): a tiny native Android player for PUBLIC TikTok LIVE streams

Goal: watch public TikTok LIVE streams on the user's 2 GB Android 10 Go tablet without the TikTok app (TikTok suspends
every account that logs in on that tablet) and without running TikTok's heavy website in a browser. One plain HTTPS
request per creator returns the room status and a direct FLV stream URL; Media3 plays it with the hardware H.264 decoder.
Playing a live needs no login, no TikTok JavaScript and no WebView. Browsing (For You, Following, search, login) is ONE
OPTIONAL screen, `BrowseActivity`, which runs GeckoView in its own process (`:browse`) and is killed after use, so the
player never pays for it. The user wants a single app: no companion APK.

## FIRST THING EVERY SESSION (cold resume) - skill: cold-resume
1. `bash tools/resume.sh` (the SessionStart hook runs `--brief` and starts the autosaver): git/remote state, SDK status, NEXT STEPS.
2. Write this session's attribution trailers (from your system reminder) to `.checkpoint/trailers` (untracked).
3. `NO GIT REMOTE` or `Unpushed commits > 0` -> fix first: `add_repo` tjshea90/TikLive (push), `git remote add origin
   https://github.com/tjshea90/tiklive` if missing, `bash tools/checkpoint.sh "sync"`.
4. `Android SDK: MISSING` -> `bash tools/setup.sh` (skill: android-build).
5. Read `HANDOFF.md` fully: it is the source of truth for Done / IN PROGRESS / NEXT STEPS. Never redo Done items.

## Interruption protocol (the user's usage limit can cut a session at ANY moment)
Checkpoint ladder, automatic through `.claude/settings.json` hooks + `tools/autosave-loop.sh` + `tools/checkpoint.sh`:
- **L0** every Write/Edit -> throttled (90 s) `wip:` commit + background push
- **L0b** autosave loop every 90 s in the background (covers long builds and script edits)
- **L1** end of every turn (Stop hook) -> forced `wip:` commit + push
- **L2** after each finished unit of work -> `bash tools/checkpoint.sh "feat: ..."`
- **L3** each milestone -> update HANDOFF.md FIRST, then `bash tools/checkpoint.sh --tag mN-name "..."`; pushing that
  commit to `main` as the tip makes CI publish GitHub Release `mN-name` with `TikLive-mN-name.apk`.
Rules: before any task over ~10 minutes, write its plan + first step under NEXT STEPS (mark `IN PROGRESS`) and checkpoint.
Never leave HANDOFF.md describing work that is not committed. Keep HANDOFF.md short (under ~25 KB): move finished
milestone detail to `docs/history/` word for word when it grows.

## Branches and releases
`main` is the default and release branch. Work directly on `main` (or on the branch the harness gives you, then
fast-forward `main` to it: `git push origin <sha>:refs/heads/main`, never force). CI: tests + release APK on every push to
`main` and every PR; `wip:` tips skipped; `milestone(NAME):` tips publish a Release. Tag pushes from the cloud container
get 403 (CI makes the tag). Repo settings writes get 403 (hand the user the text). Use `gh api repos/tjshea90/tiklive/...`
(REST) only; GraphQL is blocked here.

## Target devices & budgets (skill: low-ram-android)
- Tablet (first target): "Alps 711", MediaTek MT8168 (4x Cortex-A53, Mali-G52 MC2), 2 GB RAM, Android 10 Go (API 29),
  32-bit, `ro.config.low_ram=true`, memory class 128 MB, screen 600x973 px @170 dpi portrait, font scale 1.2, system WebView
  74 (cannot parse TikTok's JS: hence GeckoView for browsing; no other provider selectable), no reliable Google Play Services. Gets internet through the phone's hotspot (watch data use).
- Phone (second): Moto G (2026), Android 16.
- Budgets: the PLAYER path (MainActivity + PlayerActivity, default process) stays light: PSS under 90 MB while playing,
  the browse process is separate and killed after use. The APK is about 93 MB (GeckoView 162 libxul.so ships inside, kept
  compressed with `useLegacyPackaging`); do not add anything else big. Cold start under 2 s to a usable screen, no polling, no
  background work except playback the user started, bound every list/cache. H.264 only (never the HEVC streams).

## Layout
`app/` the single app: Kotlin player + start screen in `app/src/main/kotlin/app/tiklive/`, `BrowseActivity.java` (GeckoView, process `:browse`) in `app/src/main/java/app/tiklive/`, its built-in WebExtension in `app/src/main/assets/tiklive-ext/` (reads the lives TikTok's own page loads) · code (package `app.tiklive`, application id
`io.github.tjshea90.tiklive`) · `app/src/test/` JVM unit tests (parsers on fixtures) · `tools/` setup, checkpoint ladder,
`probe_live.py` (talks to real TikTok pages the way the app does), `apicheck.py` (API-29 call check) · `.claude/skills/`
project skills: cold-resume, android-build, tiktok-live-source, low-ram-android · `signing/` committed non-secret key.

## Build / verify (skill: android-build)
`./gradlew :app:testDebugUnitTest :app:assembleRelease` · after dependency changes `./gradlew :app:assembleDebug && python3
tools/apicheck.py` · when stream finding breaks `python3 -I tools/probe_live.py --check-stream USERNAME`.
No emulator or device here: on-device behaviour is verified only by the user. Say so in every report.

## Dependencies
Deliberately tiny: platform Activity + Views (no AppCompat/Compose: start time and memory on the Go tablet), platform
`org.json`, `HttpURLConnection`, Media3 (exoplayer, hls; plain SurfaceView, NO media3-ui), profileinstaller. A new library needs a Decision in HANDOFF.md. GeckoView (`org.mozilla.geckoview:geckoview-armeabi-v7a`) is allowed ONLY for
`BrowseActivity`; no other class may touch `org.mozilla.*`, so the player process never loads it. Kotlin 2.4.21 (Gecko's stdlib), AAR-metadata checks disabled (Gecko 162 wants compileSdk 37).

## Scope and rules
- Player core: public streams, no login. Sign-in (M4/M5, comments + discovery) is the user's opt-in inside BrowseActivity on TikTok's
  own login page only (never handle credentials, default off, recommend phone not tablet). No device/identity spoofing, no
  own request signer, nothing that gets around a TikTok block or ban, never broadcast. No polling; refresh on user action; at most 3 page fetches at a time.
- Honest reporting: never claim something works unless a command proved it; list what was not verified.
- Prefer deleting code to adding it. Keep the app usable at 600 dp width, portrait and landscape, font scale 1.3.
- Other skills worth loading when relevant (user's plugin kit, if present): tj-android-kit:anr-audit-and-fix,
  tj-android-kit:r8-analyzer, tj-android-kit:systematic-debugging, tj-android-kit:verification-before-completion,
  tj-android-kit:ux-copy, tj-android-kit:accessibility-review, tj-android-kit:edge-to-edge (Android 15+ phone).
