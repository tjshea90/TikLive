# HANDOFF: TikLive

Read this fully at the start of every session (after `bash tools/resume.sh`). Keep the headings `## Status` and
`## NEXT STEPS` exactly: `tools/resume.sh` prints those two sections.

## Status
- Phase: M0-M3 DONE in code. **Single-app browse (milestone `m5-browse-in-app`) is BUILT, UNTESTED ON DEVICE**: sign in, For You, Following and search run in `BrowseActivity` (GeckoView, own process `:browse`, killed after use) INSIDE the one TikLive APK. The separate Discover APK is gone (user: "I don't want the companion app").
- Repo: https://github.com/tjshea90/tiklive (public), default branch `main`, CI `.github/workflows/build.yml` (one APK per release).
- Builds: CI run 48155201600 succeeded for `90fede9`; GitHub Release `m5-browse-in-app` published (`TikLive-m5-browse-in-app.apk`, 92,791,574 B, link https://github.com/tjshea90/TikLive/releases/download/m5-browse-in-app/TikLive-m5-browse-in-app.apk). 69 JVM tests (2 env-gated, skipped), release APK 92,791,574 B (GeckoView `libxul.so` 119 MB uncompressed inside, `useLegacyPackaging`), signed v2. Installed size about 250 MB: tell the user to check free storage.
- App today: start screen = [For You] [Following] + Sign in + Recommended (snapshot, ranked by taste) + search (local + "Search TikTok LIVE") + favorites/recents -> swipeable player (like / favorite / not-interested teach a local taste model). Still missing: categories, chat, commenting.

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

### IN PROGRESS / WAITING FOR THE USER'S DEVICE TEST: single-app browse (release `m5-browse-in-app`)
User request 2026-12-08: "I don't want the companion app. The regular small app works. I just need a way to login, browse feeds, etc".
BUILT: `app/src/main/java/app/tiklive/BrowseActivity.java` (GeckoView 162 in process `:browse`, singleTask, not exported). Toolbar For You /
Following / Play N / Menu (Memory use, Debug log, desktop|mobile, Sign in, Search) / Close. Built-in WebExtension in
`app/src/main/assets/tiklive-ext/` (manifest MV2; `background.js` reads the JSON the page ITSELF fetches with
`webRequest.filterResponseData`; `content.js` reads `a[href*="/@x/live"]` cards; `rooms.js` shared extractor, `node tools/test_extract.js`
on synthetic shapes). Tapping a live (user gesture) or Play N sends `ACTION_QUEUE` (extras users/titles/viewers, <=60, validated by
`FeedItems`/`TikTokLinks`) to `PlayerActivity`, which saves the list (Recommended section, `FeedRank` + `Taste`) and swipes through it;
then BrowseActivity `runtime.shutdown()` and kills only the `:browse` process (the player process is untouched). Passive reading: NO
automated scrolling or tapping of TikTok's UI. Debug log = URL paths + JSON key shapes only, no values.
Why Gecko: the tablet's system WebView 74 cannot PARSE TikTok's scripts (acorn on all 11 bundles: optional chaining, `??`, `||=`),
so TikTok's web app cannot run there, and no other provider is selectable. Gecko only loads in `:browse`; `PlayerActivity` never touches it.
Build changes this needed (all in `:app`): Kotlin 2.4.21 (Gecko's stdlib), `androidx.annotation:annotation:1.9.1`, Mozilla Maven repo
(`includeGroup("org.mozilla.geckoview")`), `check*AarMetadata` tasks disabled (Gecko 162 wants compileSdk 37), `-keep class org.mozilla.**`.
`tools/apicheck.py`: 19 UNREVIEWED refs, ALL inside Gecko (`org.mozilla.gecko.*`, `org.webrtc.*`, version-gated by Gecko itself), only reachable in `:browse`.
USER TEST (tablet): free about 300 MB first; install `TikLive-m5-browse-in-app.apk` over the old one. 1) TikLive > Sign in to TikTok: does
tiktok.com load and can you log in? (accounts got suspended on this tablet before: your call). 2) Close, then For You: wait for the page;
does "Play N" count up? Tap it: does TikLive swipe through the lives? 3) Menu > Memory use: report the number. 4) If N stays 0:
Menu > Debug log, paste it here (paths + key shapes only): the one thing needed to fix the extractor. 5) Does the browse process vanish
(free RAM back) after TikLive opens? 6) Does a typed username still play at the same speed as before?
UNVERIFIED (no device or account here): that Gecko renders TikTok on the MT8168, its RAM, install time, that the account has a For You
live feed, the real JSON/DOM shape, that `filterResponseData` and the extension install work under GeckoView, R8 `-keep org.mozilla.**` at runtime.
Next after the report: fix the extractor from the Debug log; category chips from the page tabs; chat/comment (M5 below) only if Gecko is usable.
History of the abandoned companion-APK design: `docs/history/m4-discover-companion.md`.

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

### USER-VERIFIED 2026-12-08 (on the tablet): typing a username plays the live ("it works"). Player + FLV + tablet decoder are proven.
The user's build then had NO browse: "it doesn't let me scroll and browse live streams".
Checked again from the container: a LIVE creator's own page has `recommendLiveRooms: []` + `getRecommendLive: 0` (TikTok's script
loads the list later with signed calls) and the HTML of tiktok.com/live holds no `/@name/live` links. So NO native list exists
without TikTok's own web app running: browsing = GeckoView running TikTok's own web app (now `BrowseActivity` in the app) or nothing. Do not spend time looking for an
unsigned list endpoint again (also tried: webcast/feed, api/live/*, api/search/live: signed or login-only).

### Chat + commenting (later release `m6-chat`) - only if BrowseActivity (Gecko) proves usable on the tablet; otherwise chat stays in Kestrel
- Bottom chat strip (last ~40 lines, plain TextViews, ring buffer) fed by the signed-in WebView's chat DOM/messages;
  comment box that types into the page's own comment field (no own signing). If M4 is not reliable, chat stays out.

### M6 Kestrel handoff (separate repo, ASK THE USER FIRST)
- In Kestrel (`tjshea90/Browser` or `tjshea90/Kestrel-Private`: confirm which) show "Watch in TikLive" on
  `tiktok.com/@*/live`, `ACTION_VIEW` with package `io.github.tjshea90.tiklive`. Branch/PR, not a push to its main.

## Done
- **Single app: browse inside TikLive (2026-12-08, `m5-browse-in-app`)**: `:discover` module deleted; `BrowseActivity.java` (GeckoView 162, process `:browse`),
  extension in `app/src/main/assets/tiklive-ext/`, `FeedItems` + `ACTION_QUEUE` hand-over, Recommended section, MainActivity For You / Following / Sign in / Search TikTok LIVE.
  Verified here: `./gradlew :app:testDebugUnitTest :app:assembleRelease` OK (69 tests, 2 skipped), APK 92.8 MB signed v2, manifest has `BrowseActivity process=:browse`, APK holds
  `libxul.so` + `omni.ja` + `tiklive-ext/*`, `node tools/test_extract.js` OK. NOT run anywhere (no device).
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
- Stack copied from yt-lite (AGP 8.10.1, Gradle 9.3.0, Kotlin 2.4.21 since the Gecko merge (was 2.2.0), Media3 1.7.1) — Reason: already proven to build here
  and play H.264 on the MT8168. Newer exist (Media3 1.12 rc, AGP 9.x, Kotlin 2.5): upgrade one at a time with a reason.
- FLV first, HLS fallback; H.264 only (ignore `hevcStreamData`) — Reason: FLV is present in every room seen, lower delay;
  MT8168 H.264 hardware decode is the proven path.
- GeckoView inside `:app`, used ONLY by `BrowseActivity` in process `:browse` (DECIDED 2026-12-08, replaces the companion-APK design) —
  Reason: the user wants one app; TikTok's web app cannot run in the tablet's system WebView 74 (syntax), and GeckoView is the only
  per-app engine. Cost: APK about 93 MB (was 1.1 MB), installed about 250 MB, Kotlin 2.4.21, AAR-metadata checks off. The player
  process never loads Gecko. If the user's test shows Gecko unusable on the MT8168: delete `BrowseActivity` + assets + Gecko
  dependency (APK back to about 1.1 MB) and keep Kestrel for discovery (M6).
- Scope (CHANGED 2026-12-08 by the user): the player core stays public + login-free. The user now also wants discovery,
  search, categories and commenting, which need a signed-in session: allowed ONLY as the opt-in BrowseActivity (GeckoView) bridge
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
- User-verified on the tablet 2026-12-08: a typed username plays. STILL NOT verified: swipe feel, delay, memory, start time, share/VIEW intents, favorites/taste, BrowseActivity (Gecko); TikTok's answers from the user's hotspot IP; Media3 FLV playback of these
  streams on the MT8168 (expected to work: H.264 FLV is a standard Media3 path).
- CI verified 2026-12-08: run for 26d81f3 succeeded, `wip:` tips were skipped, and GitHub Release `m0-foundation`
  was published with `TikLive-m0-foundation.apk` (202,855 B, placeholder screen only). The user may install it to check
  that sideloading works on the tablet; later releases install over it (same key).
