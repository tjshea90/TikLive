# Round 11 (phone side): speed, battery and resting

Branch `claude/tiklive-r11-phone` (from `b5b7e17` = release v1.0.22). Owner's ask (Tj): "review the entire apps for speed and
battery efficiency improvements and that they properly sleep when not in use"; "the goal is always to conserve phone battery
when tiklive is not in use". The hotspot stays on after TikLive closes (Tj's decision): nothing here touches it.

Scope: the phone side only (`HelperService`, `TikTokBridge` + `assets/bridge.js`, `TikTokApi`, `TikTokWeb`, `Updater`,
`UpdateReceiver`, `WakeReceiver`, `MainActivity`, `Diag`, `Prefs` where the phone uses it). The tablet side is another worker's.

**Nothing here was run on a device or against TikTok.** No Android SDK in this container. Checks: `/home/claude/tlcheck/strict.sh`
(javac against android-all 34 + androidx stubs), the plain JUnit tests (with android-all and with a CI-like stub jar where every
Android method throws), and a small Node harness that runs `bridge.js` in a fake page (`/home/claude/phonetools/jstest/`,
outside the repo; how to run it is at the end).

Line numbers under **Evidence** are the code as it was at `b5b7e17`.

## Status

- [x] Read everything on the phone side; findings below (each checked in the code).
- [x] Fixes built, tests added, strict check green, pushed (commits 75ec8ce, b3551fc on `claude/tiklive-r11-phone`, by the tj Gmail
      account's worker; that session stopped there).
- [x] Independent review pass on the changes (2026-12-19, tj outlook account's session, on the merged branch
      `claude/tiklive-round11`): 2 Medium, 8 Low, no High. Fixed: F1-F5, F7-F10. Left: F6 (below). See "Review fixes".
- Checks after the review fixes: `/home/claude/tlcheck/check.sh` (javac of main + tests against Android 15 android-all and the
  real media3 1.5.1 built from source) exit 0; `runtests.sh` (plain JUnit) OK; `node --check bridge.js` OK. CI builds the branch.

## Findings

Severity is about battery or speed on the phone, not about crashes (none found).

| Id | Sev | Where (b5b7e17) | Finding |
|---|---|---|---|
| P1 | High | HelperService.java:532-538, 296 | Any accepted request wakes a resting helper, `/ping` included |
| P2 | High | HelperService.java:532-538, 554-557 | After `/sleep?now=1` the closing tablet's last requests wake the phone again (and `/chat` loads a TikTok live page) |
| P3 | Medium | HelperService.java:121, 134-136, 83 | The helper starts awake after a boot, an update, LinkMeter's restart or the phone switch, for 3-4 minutes |
| P4 | Medium | TikTokBridge.java:1280-1291; PlayerActivity.java:1756-1765 (tablet, read only) | A busy chat brings the tablet back for every line: several `/chat` asks a second |
| P5 | Medium | HelperService.java:483-496 | Every work request makes two binder calls into Android's power service (wake lock acquire + release) |
| P6 | Medium | bridge.js:311-387 | The page's chat list is scanned every 1.5 s / 5 s (whole-page MutationObserver with characterData) even while the chat socket already gives every line |
| P7 | Medium | TikTokBridge.java:912-925; bridge.js:640-651 | Every "more" ask also moves the hidden LIVE page to the next live (ArrowDown + next button), even when the feed replay already brings new lives |
| P8 | Medium | TikTokBridge.java:727-742 | Browse "All" page 2 and later always ask the page for 40 more lives (at least 6 s, up to 26 s) before adding the lives the phone already found |
| P9 | Medium | HelperService.java:334-343; TikTokBridge.java:711-722 | A cold Browse open (nothing kept) waits for the "Top now" warm-up: about 20-26 s before the first grid |
| P10 | Medium | TikTokBridge.java:711-726 | Changing ▼ Most / ▲ Fewest reloads the LIVE page and runs the warm-up again (20-26 s) just to re-order |
| P11 | Low | TikTokBridge.java:64, 475-484 | An idle TikTok page stays open 5 minutes after its last use while TikLive is open |
| P12 | Low | HelperService.java:440-481, 378-385 | The harvest keeps asking for more lives during the minute's grace after `/sleep`, and its thread takes the wake lock once more after the helper rests |
| P13 | Low | TikTokBridge.java:670-672, 674-675; HelperService.java:566 | `saveCookies()` loads the whole WebView engine into a process that never made a page (at sleep, at stop, before an update) |
| P14 | Low | bridge.js:203 | A 10-s JS timer runs on every TikTok page the phone opens, though only creator live pages ever open a chat socket |
| P15 | Low | HelperService.java:313-318, 848 | `/ping` and every `/wait` (each 25 s while TikLive is open) read the version from PackageManager (a binder call each) |
| P16 | Low | HelperService.java:262 | Each request allocates a 16 KB BufferedReader buffer for a few hundred bytes of headers |

### P1 (High): any accepted request wakes a resting helper
- **Evidence:** `handle()` calls `tabletSeen(path)` for every request that passed the key and lock checks (:296). `tabletSeen`
  wakes a sleeping helper for any path but `/wake` and `/sleep` (:536-537: `if (sleepPending) return; if (asleep) wakeUp(false);`).
  That includes `/ping` (no key needed), `/feedinfo`, `/diag`, `/update`, `/openapp`. The tablet's `PhoneLink.firstAnswer` sends
  `/ping` to every route at once whenever its address is older than 30 s, and any device on the hotspot can `/ping` port 8833.
  Once awake, the helper only rests again through the 3-minute fallback (`tick`, :164-167), i.e. 3-4 minutes later. Something
  that pings every 3 minutes keeps it awake for good (the tick, notification updates, and any page a later request opens).
- **Change:** see the wake rules below (`HelperService.wakeFor`). Only `/wake`, work requests and the share watch `/wait` can
  wake it. `/ping` no longer refreshes the 3-minute timer either.

### P2 (High): the closing tablet's last requests wake the phone right after `/sleep?now=1`
- **Evidence:** `/sleep?now=1` (✕ on the tablet's home screen) runs `goToSleep` at once (:383), which clears `sleepPending` (:556).
  The tablet's chat poll (`/chat`, PlayerActivity:1731, sent again the moment the last one answers) and share watch (`/wait`,
  PlayerActivity:1833) are nearly always on their way; one sent in the closing moment travels on its own connection and can
  reach the phone just after the `/sleep`. Then `tabletSeen` wakes the helper (:537) and `/chat` loads the creator's live page
  (`TikTokBridge.chat` → `loadOwned`, :1272). The page and the awake state last until the 3-minute fallback.
- **Change:** `lastSleepAsk` remembers the last `/sleep`. For 10 s after it (`STRAY_MS`) a list or lookup request is answered
  but the helper rests again 30 s after the last one ends (`WAKE_BRIEF`, `briefSleep`); `/chat` and `/wait` wake nothing then,
  and `/chat` gets a "busy" answer without a page (the tablet asks again in 10 s). `/wake` always wakes it fully, so opening
  TikLive again at once works as before.

### P3 (Medium): the helper starts awake
- **Evidence:** `onCreate` sets `asleep = false` and posts the tick (:135-136); `lastTablet` is the start time (:83). Started by
  `BOOT_COMPLETED`/`MY_PACKAGE_REPLACED` (UpdateReceiver.restartHelper), LinkMeter (WakeReceiver.wake) or the phone screen
  (MainActivity.showPhone), it stays awake until the first tick after 3 minutes (3-4 min), with notification text changes
  ("Ready for the tablet" → "Awake: serving the tablet." → "Asleep…").
- **Change:** it starts resting (the listener only, notification "Asleep…"). The tablet always sends `/wake` when TikLive opens
  (onStart), and a list request or `/wait` from a tablet that is already open wakes it too (no `/sleep` came, so no 10-s window).

### P4 (Medium): a busy chat brings the tablet back for every line
- **Evidence:** `chat()` returns as soon as one new line arrives (:1280). The tablet's chat loop asks again at once when lines
  came (`wait = 0`, PlayerActivity:1759-1765). In a busy live that is several requests a second, each a new TCP connection, a
  pool thread, a JSON answer and a wake lock acquire + release on the phone (P5).
- **Change:** the phone answers `/chat` at most once a second (`CHAT_GAP_MS`): when lines are there and the last answer for this
  page went less than a second ago, it waits for the rest of that second, gathering lines. The first answer on a page and any
  answer after a quiet second go at once. Trade-off: up to 1 s more delay on a busy chat, which scrolls faster than anyone reads.

### P5 (Medium): two binder calls per work request
- **Evidence:** `busyStart` calls `wake.acquire(45_000)` for every request (:487). The lock is not reference counted, and
  Android's `WakeLock.acquireLocked` makes the binder call into PowerManagerService every time when not reference counted
  (even when held). `busyEnd` releases (another binder call) the moment no request runs (:494). With chat polls back to back that
  is an acquire/release pair per poll, each also noted in the battery history.
- **Change:** `needsAcquire`: the lock is acquired only when not held or when less than 15 s of its 45 s are left; it is let go
  1.5 s after the last request ends (`LINGER_MS`), so back-to-back requests keep one hold. The harvest lets go at once (review L8
  stands). The 45 s timeout is unchanged, so a lost release still ends by itself.

### P6 (Medium): the page's chat list is scanned while the chat socket already gives every line
- **Evidence:** `chatStart` watches `document.body` with `{childList, subtree, characterData}` (bridge.js:356-357, 362) and scans
  every 5 s (:365-368); each mutation schedules `chatScan` 1.5 s later, a `querySelectorAll` of ten attribute-substring
  selectors over the whole page (:322). A live page changes all the time (viewer count, gifts, timers: characterData fires on
  each). The socket reader (:227-283) is the primary source; the DOM lines are deduplicated in Java (`Js.chat`, :2530).
- **Change:** while the socket has given a chat line in the last 20 s, the DOM observer is disconnected and the 5-s look does
  nothing; it comes back by itself when the socket is quiet for 20 s. The whole-page watch (before any line is found) no longer
  listens to text changes (`characterData` only on the chat list once found). With no working socket, reading works as before.

### P7 (Medium): every "more" ask moves the hidden LIVE page to the next live
- **Evidence:** `more()` always runs `__tlMore()` (:913), which dispatches ArrowDown and clicks the next button (bridge.js:645-649).
  On tiktok.com/live that switches the page's featured live: a new room, its chat socket, its data, a player whose video the
  phone blocks. `feedInner` calls `more()` every 2 s while it waits (:842) and the harvest every 4-30 s; the feed replay
  (`__tlGet` of the next cursor, :924) is what brings the next page of lives.
- **Change:** the featured live is switched only when the replay cannot be made or the last ask brought no new lives
  (`moreSwitches`); otherwise the page is only scrolled. When replays stop bringing lives, the old way comes back at the next ask.

### P8 (Medium): Browse page 2 waits for the page before adding lives the phone already has
- **Evidence:** `browseAll(from > 0)` calls `feedInner(feedSize(), n, …)` whenever the snapshot is short (:729-731): it asks for
  40 lives beyond everything kept, so it waits at least 6 s (`have > 0 && > 6000`, :839) and up to 26 s when TikTok has nothing
  more, loading the LIVE page again if it was closed. Only then are the lives the harvest found added (:732-740).
- **Change:** the lives found meanwhile join the snapshot first (`extendSnap`, the same order rule); the page is asked only when
  they are not enough for the page asked.

### P9 (Medium): a cold Browse open waits for the "Top now" warm-up
- **Evidence:** the tablet opens Browse with `quick=1`. With fewer than 40 lives kept (always after 30 minutes of rest:
  `keptAll` prunes at `KEEP_MS`), the phone runs `browseAll` with its warm-up: the first page (≤ 20 s), then up to 4 more rounds of
  up to 7 s each within 26 s (:711-722). The tablet does not paint its saved list for a quick load (PlayerActivity:1386, read
  only), so the grid is blank meanwhile.
- **Change:** a quick ask that found too few kept lives answers as soon as the first page is ready (no warm-up); the harvest
  keeps finding lives afterwards (scroll, ⟳ and the tablet's reload after the harvest show them in order).

### P10 (Medium): ▼ Most / ▲ Fewest reloads the LIVE page
- **Evidence:** the tablet's sort switch asks `/feed?from=0&keep=1&sort=…` again (PlayerActivity `onSort` → `browseTopicChanged`).
  `browseAll(0)` resets and reloads the LIVE page and runs the warm-up (:711-726), 20-26 s, only to put the same lives in another
  order.
- **Change:** a first page asked within 5 minutes of a fresh one, with only the order changed and at least a page of live lives
  kept, is the kept list in the new order at once (`resortOnly`). The same order again (⟳, coming back) reloads as before.

### P11 (Low): an idle page stays 5 minutes
- **Evidence:** `IDLE_MS = 5 min` (:64), checked each minute (:475-484). A Browse "All" first page reloads the LIVE page anyway
  (`feedInner` reset, :814-818), so the idle page mostly serves later pages, chat of the same creator and profile pages.
- **Change:** 2 minutes. Trade-off: a later page, a profile's next posts or a chat reopened after 2 idle minutes loads the page
  again (a few seconds).

### P12 (Low): the harvest outlives the tablet
- **Evidence:** `/sleep` (:378-385) does not touch the harvest, which goes on asking for more lives (and switching the LIVE page,
  P7) for up to the minute's grace. Its loop checks `asleep` only after `Thread.sleep` and `busyStart()` (:457-463), so after the
  helper rests the thread wakes once more and takes the 45-s wake lock before noticing.
- **Change:** `/sleep` and resting stop the harvest at once (its thread is interrupted); the loop checks before taking the lock.

### P13 (Low): saving cookies loads the WebView engine for nothing
- **Evidence:** `saveCookies()` calls `CookieManager.getInstance().flush()` (:670-672); `destroy()` calls it first (:675), and
  `goToSleep` calls both (:565-566). In a process that never made a page (the 3-minute fallback after a boot, or the helper
  switched off), `CookieManager.getInstance()` loads the WebView engine only to flush nothing.
- **Change:** `saveCookies()` flushes only once a page was made in this process (`webMade`). Cookies only change through a page
  (or Sign out, which flushes itself), so nothing unsaved is skipped. The sign-in is still saved at every point it was before.

### P14 (Low): a JS timer on every page
- **Evidence:** `setInterval(…, 10000)` at bridge.js:203 runs on every page for as long as it lives.
- **Change:** started when the first chat socket opens.

### P15 (Low): version read per `/wait`
- **Evidence:** `/ping` calls `BuildConfigVersion.name` and `Updater.installedCode` (:314), `/wait` calls `installedCode`
  (:848): PackageManager binder calls, the second every 25 s while TikLive is open.
- **Change:** read once when the helper starts (an update always restarts the process).

### P16 (Low): request buffers
- **Evidence:** `new BufferedReader(new InputStreamReader(...))` (:262) uses BufferedReader's 8192-char buffer for a few hundred
  bytes of headers.
- **Change:** a 1 KB buffer (lines longer than that still read whole).

## Checked and fine (no change)
- **Resting:** with the page destroyed (`goToSleep` → `bridge.destroy()` unless shown on the phone), the tick removed and the
  wake lock released, the only thing left is the acceptor thread blocked in `accept()` and the foreground notification. Pool
  threads time out after 30 s (`allowCoreThreadTimeOut`). No alarms, sensors, location or receivers registered at run time.
  `WakeReceiver` and `UpdateReceiver` run only on their broadcasts. `MainActivity` polls (5 s) only while its screen shows.
- **Wake lock while awake:** held only while work requests run (45 s timeout each), 2 min for `/update`, refreshed by the media
  relay every 20 s while bytes flow, 3 s per harvest ask. No leak path found (`busyEnd` in `finally`).
- **Memory:** every list and map on the phone is bounded (feed 4000, lists 1500, pools 6, profiles 6 × 400 posts, post cache 400,
  accounts 300, following 500, favorites 60, chat 60 lines, log 300 lines, seen 40, presses 30/20/10); `sleepTrim` drops all
  but 200 feed lives.
- **WebView:** images blocked while hidden, video blocked (`shouldInterceptRequest` → 204), no offscreen raster, desktop size.
- **Speed:** `/wake?p=0` after a list ask (tablet) avoids a double LIVE page load; `quick=1` answers from kept lives at once.

## Left / ideas that need a device
- Whether TikTok's live page keeps retrying the blocked video (phone `/diag`: "video requests blocked on this page: N" while a
  live plays; if N keeps growing, the player retries and a stronger block, such as pausing the page's video element, is next).
- Telemetry requests of TikTok's page could be blocked to save radio, but TikTok's security SDK (msToken) must keep working:
  needs a device and TikTok to try.
- A Browse request the tablet cancelled keeps working on the phone until it ends (≤ 26-40 s, bounded by the minute's grace).
- `/videos` after the page idled out loads the LIVE page to make its request; the profile page would be lighter, but its own
  posts answer would move the kept cursor (needs care).


## Review fixes (independent review, 2026-12-19)

| Id | Sev | Finding | Change |
|---|---|---|---|
| F1 | Medium | P5 side effect: a request that started while another's hold had 15-45 s left took no hold of its own, so a long request (`/say` up to 56 s, `/topic` ~40 s) could lose the CPU partway | `HOLD_MS` 70 s, `HOLD_RENEW_MS` 60 s: every request has at least 60 s from its own start (> `SAY_TABLET_MS`), back-to-back requests still take the lock at most once in 10 s, a lost release ends within 70 s. Tests: `aRequestStartingAnyTimeDuringAHoldIsCoveredToItsLongestEnd`, `theHoldIsBoundedAndLingersBriefly`. |
| F2 | Medium | P6 side effect: rows the page list added while the socket talked were never marked seen; after 20 s of socket quiet they all went out again as new chat | bridge.js keeps the newest 300 texts the socket gave (`wsSaid`); a page row with such a text is marked seen and not sent. Rows the socket never gave still go out, so nothing new is lost. |
| F3 | Low | The 3-minute fallback meeting sign-in mode, then a `/wake`, left an awake helper with no tick (never rests without a later /sleep) | `wakeUpLocked` always re-posts the tick when none is waiting. |
| F4 | Low | `goToSleep` closed the page, trimmed the lists and let the wake lock go after releasing `stateLock`, without looking at running requests | Done under `stateLock`; the page and lists only when no request works; the wake lock through `releaseIfIdle` (never under a working request). |
| F5 | Low | P15 not done for `/wait` | `/wait` sends the cached `versionCode`. |
| F6 | Low | P13 saves little: the first `/ping` reads the sign-in cookie, which loads the WebView engine anyway | Left: harmless; caching `signedIn` would change what /ping reports right after a sign-in. |
| F7 | Low | P7 partly fixed: while a feed replay waited for TikTok's answer, the 2-s "more" still moved the hidden LIVE page | `more()` notes when the replay was sent; for 6 s (`REPLAY_IN_FLIGHT_MS`) the page is only scrolled. Test: `theLivePageDoesNotMoveWhileAReplayIsOnItsWay`. |
| F8 | Low | A brief wake that met sign-in mode left `sleepNow` pending; a later full wake did not cancel it. (Also: the brief rest comes 30 s after the stray request STARTED, up to ~60 s when something still runs; the text above says "after it ends".) | `wakeUpLocked` removes `sleepNow` when it ends a brief wake. The timing is as described here. |
| F9 | Low | A plain `/sleep` (tablet only left the screen) stopped the harvest at once; on a quick return Browse "All" stopped growing | Only `/sleep?now=1` (✕) stops it at once; a plain /sleep keeps it through the minute's grace (goToSleep stops it after). |
| F10 | Low | The Status block above said the fixes were not built | Updated. |

## Battery estimate (phone)

**An estimate from reading the code, not a measurement: nothing here was run on the phone or against TikTok.**

| Situation | Before round 11 | After | Rough effect on the phone |
|---|---|---|---|
| TikLive closed, phone helper on, hotspot on (Tj's choice) | A `/ping` from anything on the hotspot (the tablet's address probe, Settings) woke the helper for 3-4 min with its minute tick; after a boot, update or LinkMeter restart it started awake for 3-4 min; the closing tablet's last `/chat` could reopen a TikTok live page right after ✕ | Starts asleep; only `/wake`, work requests and the share watch wake it; stray requests after ✕ get "busy" without a page and the helper rests 30 s later | From "a WebView page and CPU every few minutes" to nothing of TikLive's own: the hotspot itself is then the cost (tens of mA, Tj's choice, untouched). |
| Watching a live with a busy chat | One `/chat` answer per line burst (several a second), a wake-lock acquire + release per request, the page's chat list scanned every 1.5 s while the socket already gave every line | At most one answer a second, one wake-lock call per 10 s at most, the page list resting while the socket talks | Chat-related CPU on the phone perhaps 3-10× less; a few percent of the phone's draw while watching (the WebView page and the hotspot radio dominate). |
| Browsing "All" | Every later page waited for 40 more lives from the page (6-26 s); ▼/▲ reloaded the LIVE page and its warm-up (20-26 s); every "more" moved the hidden page to the next live (a whole room loaded) | Lives already found come first; a re-sort uses what is kept; the page moves only when a replay cannot help | Faster pages (seconds instead of up to 26 s) and fewer rooms loaded on the hidden page: perhaps 20-40 % less WebView work while browsing. |
| An idle TikTok page while TikLive is open | Stayed 5 min after its last use | 2 min | Small. |

## What Tj should check on the phone
1. Close TikLive with ✕ on the tablet: the phone's notification says asleep within a few seconds (`helper asleep until the tablet opens TikLive`). The hotspot stays on.
2. Leave it for 10 minutes with the tablet on the hotspot: the phone log shows no `helper woken by the tablet` until TikLive is opened again.
3. Open TikLive: Browse fills, a live plays, chat shows; no chat line appears twice after a quiet spell.
4. Phone Settings > Battery > TikLive after an evening of use, compared with before (the honest test of these estimates).
