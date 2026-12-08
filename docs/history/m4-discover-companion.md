# History: the separate Discover companion APK (m4a-m4c), SUPERSEDED 2026-12-08

The user rejected a second app ("I don't want the companion app"). Everything below is the old design, kept word for word.
The code now lives in `:app` as `BrowseActivity` (see HANDOFF.md). Facts about the tablet WebView and GeckoView stay valid.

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

