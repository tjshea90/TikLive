# HANDOFF: TikLive

Read this fully at the start of every session (after `bash tools/resume.sh`). Keep the headings `## Status` and
`## NEXT STEPS` exactly: `tools/resume.sh` prints those two sections.

## Status
- Phase: **M0 foundation DONE** (2026-12-08). Next: **M1 first-play** (nothing of M1 started yet).
- Repo: https://github.com/tjshea90/tiklive (public), default branch `main`, CI `.github/workflows/build.yml`.
- Builds: unit tests pass and the debug + release APKs build in the cloud container (see Done for sizes).
  Nothing has been installed on the tablet or phone yet.
- App today: a placeholder screen ("Foundation build"). No TikTok code runs in the app yet; the data source is proven
  with `tools/probe_live.py` (see skill tiktok-live-source).

## NEXT STEPS
Work top to bottom. Before starting a step: mark it `IN PROGRESS` here + checkpoint. After it: tick it, record what was
verified and what was not, checkpoint with a real message.

### M1 first-play: paste or share a creator -> the live stream plays (release `m1-first-play`)
1. [ ] `app/src/main/kotlin/app/tiklive/LivePage.kt`: pure Kotlin + `org.json`, no Android types.
   `fun parse(html: String): LiveResult` where `LiveResult` = `Live(info)` | `Offline(info)` | `NeedsLogin` (needLogin or
   isAgeGateRoom or liveSubOnly) | `Blocked` ("Please wait" WAF page) | `FormatChanged` (no SIGI_STATE / paths missing).
   `LiveInfo(username, nickname, roomId, title, viewers, startTime, streams: List<Stream>)`,
   `Stream(key, flvUrl, hlsUrl, codec, width, height, bitrate, audioOnly = key == "ao")`. Live only when
   `liveRoom.status == 2`. `stream_data` and `sdk_params` are JSON strings inside JSON (parse twice). Drop non-h264
   video streams. Paths and traps: `.claude/skills/tiktok-live-source/SKILL.md`.
2. [ ] Fixtures: `app/src/test/resources/live_page_live.html`, `live_page_offline.html`, `live_page_waf.html`:
   SYNTHETIC files with the same structure (write them by hand from the skill / `tools/probe_live.py --dump`): no real
   user data or real stream URLs in the public repo. `LivePageTest`: live, offline (status 4 WITH stale streams -> Offline),
   needs-login, WAF, garbage, missing `ao`, string-in-string parsing.
3. [ ] `Quality.kt` (pure): pick the default stream = smallest h264 video stream whose height >= view height (fallback:
   the largest under 1.5 Mb/s, never `origin` unless asked) + `audioOnly()` = `ao`. Tests.
4. [ ] `LiveFetcher.kt`: `HttpURLConnection` GET `TikTokLinks.livePageUrl(user)`, desktop Chrome User-Agent (same as
   probe_live.py), `Accept-Language: en-US`, connect 10 s / read 20 s timeouts, read at most 2 MB, runs on a single
   background `Executor` (no coroutines library), result posted to the main thread. One retry after 3 s on `Blocked`.
5. [ ] `PlayerActivity.kt`: Media3 `ExoPlayer` + `PlayerView` (SurfaceView, `use_controller` minimal), `ProgressiveMediaSource`
   for FLV (fallback `HlsMediaSource` when only HLS), `DefaultLoadControl` with small live buffers (min 2 s, max 8 s,
   playback 1 s, rebuffer 2 s: tune later on the tablet), keep screen on while playing, title + viewer count overlay,
   on `onPlayerError`: re-fetch the page once for a fresh URL, then show "Stream ended or unavailable" with Retry.
   Release the player in `onStop` (Go tablet: no background video). Landscape and portrait without restarting playback
   (manifest already has configChanges).
6. [ ] `MainActivity`: replace placeholder with one text field ("username or TikTok link") + Watch button + the last 10
   watched creators (SharedPreferences, newest first, tap to watch). Errors as plain sentences (skill ux-copy).
7. [ ] Manifest intent filters on PlayerActivity (or a tiny trampoline): `ACTION_SEND` `text/plain` (Share from Kestrel
   or any app) and `ACTION_VIEW` `https://www.tiktok.com` + `m.tiktok.com` paths `/@.*/live`, parsed by
   `TikTokLinks.usernameFrom`.
8. [ ] Verify: `./gradlew :app:testDebugUnitTest :app:assembleRelease`, `python3 tools/apicheck.py` (debug APK) = 0 new
   problems, APK size recorded here, baseline-prof.txt extended with the new start-up classes.
9. [ ] Release: update this file (Status, Done, ask the user to test: install `TikLive-m1-first-play.apk` from the
   GitHub Release on the tablet, share a live from Kestrel, report: does it play, delay vs the website, any stutter),
   then `bash tools/checkpoint.sh --tag m1-first-play "first playable build: share or paste a creator, plays the live stream"`
   and check the CI run published the Release.

### M2 favorites (release `m2-favorites`)
- Favorites list (SharedPreferences JSON, max 50): add from player ("Add to favorites"), from share, or by name; remove by
  long-press. Screen open = one refresh; then only on the Refresh button (NO polling). Refresh = page fetch per favorite,
  3 at a time (about 62 KB each with gzip), live ones first with viewers + title, avatar optional (skip images if it costs
  > 300 KB APK or > 10 MB RAM). Bounded list, `RecyclerView` NOT needed below 50 rows (plain ListView or LinearLayout in ScrollView).

### M3 player polish (release `m3-player`)
- Audio-only mode (`ao` stream) that keeps playing with the screen off: Media3 `MediaSessionService` + notification,
  started only by the user. Quality picker from `pull_data.options.qualities`. Auto-reconnect on stall (re-fetch page).
  Immersive full screen. Data-use line ("about X MB per hour at this quality") from the bitrate.

### M4 Kestrel handoff (separate repo, ASK THE USER FIRST)
- In the Kestrel browser (another Claude account is actively building it; confirm WHICH repo with the user:
  `tjshea90/Browser` or `tjshea90/Kestrel-Private`), when the page URL matches `tiktok.com/@*/live` show a
  "Watch in TikLive" button that fires `ACTION_VIEW` with the URL and package `io.github.tjshea90.tiklive`
  (fallback: hide the button if not installed). Small, self-contained change as a branch/PR, not a push to its main.

### Later / ideas (not planned)
- Read-only chat needs TikTok's signed websocket: out of scope unless a no-signing way appears.
- Discovery grid: `tiktok.com/live` builds it with signed calls; `LiveRoom.recommendLiveRooms` in a live page was empty
  when checked. Kestrel stays the place to discover lives.

## Done
- **M0 foundation (2026-12-08)**: public repo; Gradle skeleton `:app` (Views + Media3 1.7.1 + profileinstaller, minSdk 29,
  target/compile 36, R8 + resource shrink, committed signing key, versionCode from commit time); repositories with
  Google's mirror of Maven Central (settings.gradle.kts); `tools/setup.sh` (idempotent SDK install + proof build);
  checkpoint ladder (`tools/checkpoint.sh`, `autosave-loop.sh`, `resume.sh`, hooks in `.claude/settings.json`);
  skills in `.claude/skills/` (cold-resume, android-build, tiktok-live-source, low-ram-android copied from the user's
  tj-android-kit); `tools/probe_live.py`; `tools/apicheck.py` (copied from yt-lite, default path changed to `:app`);
  CI workflow with milestone Releases; `TikTokLinks.kt` + 8 unit tests; placeholder `MainActivity`.
  Build results: `tools/setup.sh --build` from an empty container: SDK installed, 8/8 unit tests pass, debug APK 10.6 MB (unshrunk); `:app:assembleRelease` OK, release APK 202,859 B (Media3 not yet referenced, so R8 removes it: expect about 1.5-2.5 MB once the player uses it); `tools/apicheck.py` 0 unreviewed non-androidx refs. AGP also installs build-tools 35.0.0 by itself on first build (harmless).

## Decisions
- Standalone player app + (later) a small "Watch in TikLive" button in Kestrel, NOT a "TikTok mode" inside Kestrel —
  Reason: the weight of tiktok.com/live is TikTok's own web app (player, chat, tracking); a browser cannot remove it
  without breaking the page. A native player runs none of it, and Android can reclaim Kestrel's memory while it plays.
  Kestrel stays the place to discover lives (the browse grid only exists on the website).
- Data source = the creator's live page HTML (SIGI_STATE), no signing, no login — Reason: verified 2026-12-08 that it
  carries status, title, viewers and direct FLV URLs; `api-live/user/room` needs X-Bogus signing (other tools use a
  third-party signer, tikrec.com: rejected as a dependency).
- Views, not Compose; no AppCompat/OkHttp/kotlinx libraries — Reason: 2 GB Go tablet start time and memory; the app has
  two or three simple screens. Revisit only with measurements from the tablet.
- Stack copied from yt-lite (AGP 8.10.1, Gradle 9.3.0, Kotlin 2.2.0, Media3 1.7.1) — Reason: already proven to build here
  and play H.264 on the MT8168. Newer exist (Media3 1.12 rc, AGP 9.x, Kotlin 2.5): upgrade one at a time with a reason.
- FLV first, HLS fallback; H.264 only (ignore `hevcStreamData`) — Reason: FLV is present in every room seen, lower delay;
  MT8168 H.264 hardware decode is the proven path.
- Scope: public streams only, no login / cookies / account features / spoofing — Reason: the user's TikTok accounts get
  suspended on the tablet; an app with no account has nothing to suspend. The user asked about spoofing the device in the
  planning chat; that was declined and is out of scope.

## Context from the planning chat (2026-12-08, claude.ai)
- The user's tablet (details in CLAUDE.md) cannot use the TikTok app: any account, even in good standing, is suspended
  right after logging in on it (TikTok blocks the device/firmware: generic MediaTek reference build, unencrypted storage,
  likely not Play-certified). Advice given: stop logging accounts in on the tablet, appeal from the phone.
- `tiktok.com/live` works in the user's own browser Kestrel (desktop mode). The user wants something lighter that plays
  only the stream: this app.
- The user prefers longer sessions if they give a better product and fewer bugs, but saving usage where possible.
- The user's other repos with the same conventions: `tjshea90/yt-lite` (same tablet, same checkpoint ladder, mature
  notes on MT8168 video), Kestrel browser (`tjshea90/Browser` / `tjshea90/Kestrel-Private`, built by another Claude account).

## Verified / not verified
- Verified here (cloud container, datacenter IP): live page fetch + SIGI_STATE paths, FLV stream bytes (`FLV\x01\x05`),
  `check_alive` batch, `room/info`, offline page = status 4 with stale streams; SDK install via setup.sh; Gradle build and
  unit tests (see Done).
- NOT verified: anything on the tablet or phone; TikTok's answers from the user's hotspot IP; Media3 FLV playback of these
  streams on the MT8168 (expected to work: H.264 FLV is a standard Media3 path).
- CI verified 2026-12-08: run for 26d81f3 succeeded, `wip:` tips were skipped, and GitHub Release `m0-foundation`
  was published with `TikLive-m0-foundation.apk` (202,855 B, placeholder screen only). The user may install it to check
  that sideloading works on the tablet; later releases install over it (same key).
