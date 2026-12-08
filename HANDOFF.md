# HANDOFF: TikLive

Read this fully at the start of every session (after `bash tools/resume.sh`). Keep the headings `## Status` and
`## NEXT STEPS` exactly: `tools/resume.sh` prints those two sections.

## Status
- Phase: M0, M1, M2 DONE in code; **M1 + M2 await the user's on-device test** (releases `m1-first-play`, `m2-favorites`). Next to build: M3 (polish). M4 (discovery/login) is blocked by the user's outdated WebView: see NEXT STEPS, ask which device.
- Repo: https://github.com/tjshea90/tiklive (public), default branch `main`, CI `.github/workflows/build.yml`.
- Builds: unit tests pass, release APK about 1.11 MB. CI runs succeeded for `21a5a07` and `da400e7`; GitHub Releases `m1-first-play`
  (1,087,171 B) and `m2-favorites` (`TikLive-m2-favorites.apk`, 1,108,435 B) are published. Nothing has been installed on the tablet or phone yet.
- App today: start screen (username/link, local search, favorites with live status, recents, Swipe-through-live) -> swipeable
  player with like / favorite / not-interested buttons that teach a local taste model. Still missing: chat, TikTok-wide
  search, categories, discovery, login (vision + feasibility in NEXT STEPS; all need the M4 signed-in bridge).

## NEXT STEPS
Work top to bottom. Before starting a step: mark it `IN PROGRESS` here + checkpoint. After it: tick it, record what was
verified and what was not, checkpoint with a real message.

### Vision (user, 2026-12-08): a very light, snappy TikTok-LIVE-only viewer that works like TikTok LIVE
Swipe up/down to switch lives; search users + keywords; categories; like/dislike to learn taste; chat along the bottom;
optional sign-in to COMMENT only (never to broadcast); animations/features minimal; low RAM + CPU.
**Feasibility probed 2026-12-08 (cloud container, logged out)** - drives the milestone order:
- Per-creator live page (SIGI_STATE) = works unsigned -> player, swipe, favorites, like/dislike are all buildable now.
- Live search (`api/search/live/full`) answers "Please login your account first" (2483); user lookup (`api/user/detail`),
  `webcast/feed`, `api/live/*` need TikTok's signed calls (X-Bogus/msToken from webmssdk.js). Only keyword
  suggestions (`api/search/general/preview`) answer unsigned.
- Even a real browser (Playwright) logged out sees "No LIVE streams for you yet" on tiktok.com/live and /live/gaming:
  the For You / category feeds are personalised -> discovery, categories and live search need a SIGNED-IN session,
  and TikTok's own page script (a WebView) to do the signing. We will NOT write our own X-Bogus signer or use a
  third-party signing service (Decision below).
- Chat (read) and commenting (write) need TikTok's signed websocket / signed POST: also only via a signed-in WebView.
So: M1-M3 are fully native + verifiable here; M4+ (discovery/search/categories/chat/comment) = opt-in signed-in WebView
bridge, phone first, UNPROVEN until tested on a device with the user's account. Say so in every report.

### M1 first-play + swipe: DONE in code, WAITING FOR THE USER'S DEVICE TEST (release `m1-first-play`)
User test (phone or tablet): install `TikLive-m1-first-play.apk` from the GitHub Release (installs over m0). Type
`weathernewslive` (a 24/7 stream) or share a live link from Kestrel/TikTok -> does it play? delay vs the website? stutter?
Add 2+ creators (open them once each: they become the swipe list) and swipe up/down: does the switch feel instant?
Report: tablet/phone, which creator, what you saw. If FLV stalls try tuning `setBufferDurationsMs` in PlayerActivity.ensurePlayer.

### M2 favorites + feed + like/dislike: DONE in code, WAITING FOR THE USER'S DEVICE TEST (release `m2-favorites`)
User test: star 3+ creators while watching (right-side buttons: heart = like, star = favorite, x = not interested), go back:
Favorites shows live ones first with viewers + title, "Swipe through live" starts the feed over the live ones, best first
(taste, then viewers). Like a cooking live and dislike a gaming one, then check the order after Refresh. Search box:
word + Search filters your lists; a username/link + Watch opens it. Report taste ranking sanity, button size/feel, list speed.
Known limits: taste only reorders creators the app already knows (no discovery source until M4); a refresh of 50 favorites
costs about 3 MB (3 fetches at a time, button + once per open after 2 min).

### M3 player polish (release `m3-player`)
- Quality picker, auto-reconnect on stall, immersive fullscreen, data-use line, audio-only mode with screen off
  (`MediaSessionService`, started by the user only).

### M4 Discover bridge - BLOCKED: needs a modern engine on the tablet (user, 2026-12-08: WebView "permanently outdated"; app is TABLET-ONLY)
Tablet facts (user file `hardware_.txt`, same as CLAUDE.md): Alps 711 / tb8168p1_bsp, MT8168B, Mali-G52 MC2, Android 10 Go
API 29 patch 2021-07, 32-bit system image (sys_mssi_t_32), locked bootloader, secure boot, no root, low_ram, memory class
128 MB, 2 GB RAM. The file does NOT say which WebView provider is installed: the user taps "Device check" (m2b build) and
sends the dialog text; also Developer options -> "WebView implementation" (which packages are listed).
Engine research (2026-12-08, web; nothing built or tested):
- Chromium embeddable in an app: NO maintained light option. Crosswalk is dead; Chromium's own devs say embedding `content`
  means adopting the GN build or building a JAR/AAR yourself and paying every upgrade forever; `content_shell` is a test
  shell. Not buildable in this container, 32-bit ARM, and a Chromium renderer is 200+ MB of RAM: over budget on 2 GB Go.
- System WebView replacements (Cromite SystemWebView supports Android 10 + arm32; Google's Android System WebView arm-v7a,
  newer ones need the Trichrome Library APK too): they are SYSTEM-wide providers, not "opens only with the app", and Android
  only lets the user pick a provider the firmware whitelists. On a locked, unrooted OEM build the whitelist is unknown ->
  only the Device-check / Developer-options answer can tell. If a modern provider IS selectable, it is the lightest fix
  (no APK weight, shared memory) and TikLive would only create a WebView on demand.
- GeckoView (Mozilla, real embeddable engine, arm32 builds): the only per-app engine that exists as a library. About 30 MB
  compressed per ABI (libxul), RAM far above the 90 MB PSS budget; Mozilla's own minimum is 2 GB RAM / quad-core 1.2 GHz,
  tested on Moto G5/Pixel 2. Would roughly 25x the APK and might get the app killed on the 128 MB class device. Unproven.
Recommendation: (1) get the Device-check answer; (2) if a newer WebView provider is selectable, use it (on-demand, opt-in);
(3) otherwise keep discovery/login/chat in Kestrel and hand lives to TikLive (already works: Share / VIEW link);
(4) GeckoView only if the user accepts a 30+ MB, RAM-heavy build after a measured spike on the tablet.
No WebView/Gecko code in the normal playback path. Opt-in only, default off, sign-out wipes cookies.

### M5 chat (release `m5-chat`) - depends on M4 (a) working; with option (b) chat stays in Kestrel
- Bottom chat strip (last ~40 lines, plain TextViews, ring buffer) fed by the signed-in WebView's chat DOM/messages;
  comment box that types into the page's own comment field (no own signing). If M4 is not reliable, chat stays out.

### M6 Kestrel handoff (separate repo, ASK THE USER FIRST)
- In Kestrel (`tjshea90/Browser` or `tjshea90/Kestrel-Private`: confirm which) show "Watch in TikLive" on
  `tiktok.com/@*/live`, `ACTION_VIEW` with package `io.github.tjshea90.tiklive`. Branch/PR, not a push to its main.

## Done
- **M2 favorites + feed + taste (2026-12-08)**: `Favorites` (50), `Store` (3 prefs strings), `Taste` (per-creator score + word
  weights, decay 0.98/update, <=300 terms/200 creators, CJK character pairs), `FeedRank` (live first, taste, viewers) + local
  search, MainActivity (favorites with live status, Refresh, Swipe through live, search, recents, "forget what I liked"),
  player buttons (like, favorite, not interested = learn + next). Queue extra from outside is parsed by `TikTokLinks`
  (exported activity). 63 JVM tests (2 env-gated, skipped without their env var), apicheck 0 unreviewed, release APK 1.11 MB. Nothing of M2 run on a device.
- **M1 first-play + swipe (2026-12-08)**: `LivePage` (SIGI_STATE parser), `Quality` (smallest non-upscaled h264, never origin
  unless alone, <=1.15x upscale), `RoomQueue` (swipe list, wrap-around, skip offline), `Recents` (10, SharedPreferences),
  `LiveFetcher` (HttpURLConnection, 3 threads, 60 s LRU of 8, in-flight sharing, one retry after 3 s on WAF),
  `PlayerActivity` (one ExoPlayer + SurfaceView in `VideoFrame`, FLV via `FlvExtractor` only, HLS fallback, vertical fling
  = next/previous, tap = hide info, immersive, released in onStop, re-fetch page once per 10 s on error, next room prefetched),
  `MainActivity` (field + Watch + recents, long-press removes), manifest filters for Share (text/plain) and
  `https://(www|m).tiktok.com/@*/live`. Dropped `media3-ui` (plain SurfaceView): APK 1.09 MB release (budget 6 MB).
  44 JVM tests (parser on synthetic fixtures, quality, queue, recents, formatting). `apicheck.py`: 0 unreviewed non-androidx refs.
  Real-data checks (cloud container): parser run on REAL pages saved outside the repo: live `weathernewslive` (hd 1280x720 +
  ao parsed, picker chose hd), offline `tiktok` (status 4 -> Offline, stale streams ignored), unknown user -> NotFound; Media3
  `FlvExtractor` fed 1.5 MB of a real stream: H.264 High 1280x720 + AAC, 462 samples / 5.9 s (`FlvExtractTest`, env-gated:
  `TIKLIVE_FLV=file ./gradlew :app:testDebugUnitTest --tests '*FlvExtractTest*' -i`; `RealPageTest` takes `TIKLIVE_REAL_PAGES`).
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
- Scope (CHANGED 2026-12-08 by the user): the player core stays public + login-free. The user now also wants discovery,
  search, categories and commenting, which need a signed-in session: allowed ONLY as the opt-in M4/M5 WebView bridge
  (TikTok's own login page, own signing by TikTok's own script, never our credentials handling, default off, sign-out
  wipes). Still out of scope: device/identity spoofing, our own X-Bogus/msToken signer, third-party signing services,
  anything that evades a block or ban, broadcasting. Reason for caution: the user's accounts get suspended when logged in
  on the tablet - say so before first sign-in, recommend the phone.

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
- NOT verified: anything on the tablet or phone (swipe feel, decoder, delay, memory, start time, share/VIEW intents); TikTok's answers from the user's hotspot IP; Media3 FLV playback of these
  streams on the MT8168 (expected to work: H.264 FLV is a standard Media3 path).
- CI verified 2026-12-08: run for 26d81f3 succeeded, `wip:` tips were skipped, and GitHub Release `m0-foundation`
  was published with `TikLive-m0-foundation.apk` (202,855 B, placeholder screen only). The user may install it to check
  that sideloading works on the tablet; later releases install over it (same key).
