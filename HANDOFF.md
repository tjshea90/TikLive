# HANDOFF: TikLive

Read this fully at the start of every session (after `bash tools/resume.sh`). Keep the headings `## Status` and
`## NEXT STEPS` exactly: `tools/resume.sh` prints those two sections.

## Status
- Phase: M0, M1, M2 DONE in code; **M1 + M2 await the user's on-device test** (releases `m1-first-play`, `m2-favorites`). Next to build: M3 (polish). M4 (discovery/login) is blocked by the user's outdated WebView: see NEXT STEPS, ask which device.
- Repo: https://github.com/tjshea90/tiklive (public), default branch `main`, CI `.github/workflows/build.yml`.
- Builds: unit tests pass, release APK about 1.11 MB. CI succeeded for `21a5a07`, `da400e7`, `58982f5` (m2b-device-check) and `cbb27ad` (m4a-discover-spike, also attaches the 104 MB Discover APK); GitHub Releases `m1-first-play`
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

### USER REQUEST 2026-12-08: "let me login from TikLive; show recommended (For You) lives, saved friends (Following) + lists from my account; see if the signed-in account gives me the For You feed to simply scroll"  -> BUILT, UNTESTED ON DEVICE (release `m4c-discover-feed`)
Plan: login ONLY on TikTok's own login page inside Discover (Gecko keeps the cookies; TikLive/we never see credentials). Discover loads
tiktok.com/live (For You) or /live/following and a built-in GeckoView WebExtension (assets/tiklive-ext: background.js reads the JSON the
page ITSELF fetches via webRequest.filterResponseData + content.js reads `a[href*="/@x/live"]` cards) collects rooms (user, title,
viewers) -> native. "Play N" / tapping a card (user gesture) hands the WHOLE list to TikLive (ACTION QUEUE, extras users/titles/viewers,
validated by TikTokLinks) -> TikLive saves it (Recommended section on the start screen, ranked by taste) and swipes through it with the
fast player; Discover kills itself. Passive reading only: NO automated scrolling/tapping of TikTok's UI. Info menu has a Debug log
(URL paths + JSON key SHAPES only, no values/tokens) so the user can paste what the page really loads and the extractor can be fixed.
BUILT: TikLive start screen = [For You] [Following] + "Sign in to TikTok" + Recommended section (last snapshot, ranked by taste) + Search;
`PlayerActivity` accepts ACTION QUEUE (`FeedItems.from`, validated, <=60) and swipes through it; Discover = toolbar For You / Following /
Play N / Menu (memory, Debug log, desktop|mobile, sign in) / Close, extension `assets/tiklive-ext` (rooms.js tested with
`node tools/test_extract.js` on synthetic shapes), taps hand over the whole list, automatic redirects are NOT handed over. 69 JVM tests
(2 env-gated). USER TEST: install both APKs; TikLive > Sign in (log in on TikTok's page; Menu > Close) ; TikLive > For You; wait for the
page; does "Play N" count up? tap it: does TikLive swipe through recommended lives? If N stays 0: Discover > Menu > Debug log, paste it
here (URL paths + key shapes only): that is the one thing needed to fix the extractor.
UNVERIFIED (no device, no account here): that the account gets the For You live feed, the real JSON/DOM shape, that filterResponseData
works under GeckoView 162, that the extension installs. Risk the user accepted: logging in on this tablet got accounts suspended before.

### USER-VERIFIED 2026-12-08 (on the tablet): typing a username plays the live ("it works"). Player + FLV + tablet decoder are proven.
The user's build then had NO browse (no Discover installed): "it doesn't let me scroll and browse live streams".
Checked again from the container: a LIVE creator's own page has `recommendLiveRooms: []` + `getRecommendLive: 0` (TikTok's script
loads the list later with signed calls) and the HTML of tiktok.com/live holds no `/@name/live` links. So NO native list exists
without TikTok's own web app running: browsing = the Discover (Gecko) companion or nothing. Do not spend time looking for an
unsigned list endpoint again (also tried: webcast/feed, api/live/*, api/search/live: signed or login-only).
WAITING FOR: the user's report on `m4b-discover-browse` (does Discover render tiktok.com/live, RAM button numbers, login, tap-a-live).
If it renders and is usable: build the BULK hand-over (GeckoView WebExtension: background script + content script reads the
`a[href*="/@"][href$="/live"]` cards -> native list in Discover/TikLive + swipe queue); do not build it before that report.

### USER FEEDBACK 2026-12-08: "the app requires me to search specific users; I want keyword search AND to browse lives without typing a user"
Done in `m4b-discover-browse`: TikLive start screen has **Browse live** (opens Discover at tiktok.com/live) and **Search** now
offers "Search TikTok LIVE for <keyword>" (opens Discover at tiktok.com/search/live?q=...; TikTok's page asks for login to
search - verified from the container: "Log in to search"), then your local matches. Missing Discover -> a dialog with the
download link (constant `DISCOVER_DOWNLOAD` in MainActivity: update it to the newest `*discover*` release tag when it changes).
Discover accepts `ACTION io.github.tjshea90.tiklive.action.DISCOVER` + extra `url` (only https tiktok.com pages), singleTask.
Probed: `/live/gaming` exists, `/live/music` and `/live/discover` are 404 (categories are tabs on the page itself); logged-out
from a datacenter the feed is empty (real feed JSON never seen: write NO extractor until a device run shows the real shape).
NEXT (after the user reports): if Discover works, let it hand over MANY lives at once (content-script DOM/response extraction ->
list in TikLive + swipe feed) instead of one per tap; categories chips from the page's tabs; keep the engine out of `:app`.
Known noise: `:discover:lintVitalAnalyzeRelease` prints 3 "e: ... kotlin-stdlib 2.4.21 incompatible metadata" lines; harmless
(lint reading Gecko's jar), build and tests pass.

### M4 Discover companion (separate optional APK `TikLive-discover`): BUILT, untested (spike, 2026-12-08)
FACTS (user's Device check, 2026-12-08): tablet WebView = `com.android.webview 74.0.3729.186`, the ONLY provider in Developer
options -> no newer system WebView can be selected; RAM 1954 MB total (731 MB free idle), 32-bit process, memory class 128/256.
RESEARCH (web, nothing run on the tablet yet): no light maintained embeddable Chromium exists (Crosswalk dead; `content_shell`
is a test shell, build is not feasible here). GeckoView (Mozilla) is the only embeddable engine as a library: Maven
`https://maven.mozilla.org/maven2`, artifact `org.mozilla.geckoview:geckoview-armeabi-v7a:162.0.20261204170453`, AAR 91 MB.
DESIGN: keep `:app` (TikLive, 1.1 MB) free of any engine. New module `:discover` = separate APK, applicationId
`io.github.tjshea90.tiklive.discover`, Java only (no Kotlin: Gecko 162 is built with Kotlin 2.4, our compiler is 2.2),
GeckoView + toolbar [Live | Desktop/Mobile | RAM | Close]. It opens `https://www.tiktok.com/live` where the user browses,
searches, picks categories and may sign in ON TIKTOK'S OWN PAGE (we never see credentials). When the page navigates to
`/@name/live` (onLoadRequest AND onLocationChange: the web app routes client-side) the companion fires
`ACTION_VIEW https://www.tiktok.com/@name/live` with package `io.github.tjshea90.tiklive`, shuts the Gecko runtime down and
kills its own process (frees the RAM before TikLive plays). TikLive needs no change: its VIEW filter already exists.
UNKNOWN until the user measures on the tablet: does tiktok.com/live render + log in under Gecko on the MT8168; RAM of the
"RAM" button (budget: leave the tablet usable, the process is killed on handoff); APK size and install time.
Decision (new dependency, companion only): GeckoView `geckoview-armeabi-v7a` in `:discover`. Reason: only per-app engine;
fallback if it fails: keep using Kestrel for discovery (share a live into TikLive).
Chat/commenting: only inside the Gecko page (TikLive has no chat); a later idea, not planned.
Steps: 1 [x] repo + `:discover` builds: `discover-release.apk` 103,742,491 B (libxul.so 119 MB unpacked, armeabi-v7a only, signed
v2, installed footprint roughly 250-270 MB because libs are extracted). Needed: `androidx.annotation` added (Gecko lists it
runtime-only) and the `check*AarMetadata` tasks disabled for this module (Gecko 162 + androidx.core 1.19 want compileSdk 37 / AGP 9.1;
bumping AGP would risk :app). 2 [x] `DiscoverActivity` (Java): toolbar Live / Desktop|Mobile / RAM / Close, hand-off on
`/@name/live` via load request + location change, runtime.shutdown + killProcess. 3 [x] CI builds both and attaches
`TikLive-Discover-NAME.apk` ONLY to releases whose name contains `discover`. 4 [ ] user test (release `m4a-discover-spike`):
install TikLive first, then the Discover APK (opens by its own icon); does tiktok.com/live render? tap RAM: total PSS +
free RAM? sign in works? tap a live -> does TikLive open and play, and is the Gecko RAM gone? Then decide keep / drop.
NOT verified at all: anything running (no device here); Gecko API calls were only compiled, never executed.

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
- User-verified on the tablet 2026-12-08: a typed username plays. STILL NOT verified: swipe feel, delay, memory, start time, share/VIEW intents, favorites/taste, Discover; TikTok's answers from the user's hotspot IP; Media3 FLV playback of these
  streams on the MT8168 (expected to work: H.264 FLV is a standard Media3 path).
- CI verified 2026-12-08: run for 26d81f3 succeeded, `wip:` tips were skipped, and GitHub Release `m0-foundation`
  was published with `TikLive-m0-foundation.apk` (202,855 B, placeholder screen only). The user may install it to check
  that sideloading works on the tablet; later releases install over it (same key).
