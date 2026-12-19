# Round 11, tablet side: battery, sleeping and speed (worker "tablet")

Branch `claude/tiklive-r11-tablet`, from `b5b7e17` (= release v1.0.22). Owner's ask (Tj): "review the entire apps for
speed and battery efficiency improvements and that they properly sleep when not in use"; "make sure nothing is wasteful
on either the phone or tablet batteries". He also decided: the phone's hotspot stays on after TikLive closes (nothing
here touches the hotspot).

Area: the whole tablet side (`PlayerActivity`, `BrowseView`, `ProfileView`, `CoverLoader`, `PhoneLink`, `Net`, `Ui`,
`Room`, `Topics`, `Prefs` as the tablet uses it, `LinkMeterLink`, `ShareActivity`'s tablet branch). The phone files
(`HelperService`, `TikTokBridge`, `bridge.js`, `TikTokApi`, `TikTokWeb`, `Updater`, `UpdateReceiver`, `WakeReceiver`,
`MainActivity`) belong to the phone worker and were only read here.

**Nothing here was run on a device.** No Android SDK in this container. Checked with `/home/claude/tlcheck/strict.sh`
(javac against android-all 34 + androidx stubs: exit 0) and plain JUnit (`Round11TabletTest` + the older plain tests),
both with android-all at runtime and against a CI-like android jar where every Android method throws. Line numbers in
**Evidence** are the code as it was at `b5b7e17` unless they say otherwise.

## Status (resume here)
- [x] Audit: sleeping off the screen, battery and speed while open (findings below).
- [x] T1/T14 chat pacing (`chatWait`, `chatLinkWait`).
- [x] T2 QR loop; T4 wake/sleep order (`PHONE_WORD`, `phoneWordWanted`); T3 preload (`livePageNext`, `wakePath(a, b)`).
- [x] T5 covers for the cell (`CoverLoader.decodePlan`); T10 kept list on a cold start (`showSavedFirst`); T11; T13.
- [x] T6/S1 player released after the next screen is drawn, surface only with a player, T18 release-timeout error
  (`dropPlayer`, `finishRelease`); T7 idle worker threads (`workers()`); T8 resting watchdog (`idleWatch`); T9 own jump
  not a stall (`countsAsStall`); T12 decoder log (`decoderLog`, `decoderKind`); T15 last creator saved once; T16 profile
  covers with the screen; T17 no chat after "none live"; T19 grid waits behind a profile.
- [x] Self-review pass of every round 11 tablet change (T1-T19): R1-R4 fixed, the rest checked (section "Self-review").
- [x] Battery estimate and the tablet check list (end of this file).
- Checks at the end (second worker, 2026-12-19): `/home/claude/tlcheck/check.sh` (javac of main + tests against Android
  15 android-all and the real media3 1.5.1 built from source): exit 0, no error lines. `/home/claude/tlcheck/runtests.sh`
  (plain JUnit): OK, 120 tests (114 before + 6 in `Round11TabletMoreTest`).
- Tooling: the shared androidx stubs (`/home/claude/tlcheck/axstubs`) gained `Player.isPlaying()`,
  `ExoPlayer.addAnalyticsListener` and `analytics/AnalyticsListener` (`EventTime`, `onVideoDecoderInitialized` with 4
  arguments, `onDroppedVideoFrames`), each checked against the media3 1.5.1 sources (Player.java:2460,
  ExoPlayer.java:1449, AnalyticsListener.java:453/1192/1231). Additive only; recompiled into `out` with atomic moves.
- [x] Self-review pass (section "Self-review"); final report in HANDOFF.md "ROUND 11".

## How the tablet side sleeps (checked one by one)
When TikLive leaves the screen (Home, another app, screen off, ✕, Back out), `onStop` runs before the window goes
away. What each piece does then (code as at `b5b7e17`):

| Piece | Stops how | Evidence |
|---|---|---|
| Live player (ExoPlayer, decoders) | released in `onStop` | PlayerActivity:628 |
| Post player (profile) | released when the window hides | ProfileView:339-346 `onWindowVisibilityChanged` |
| Watchdog (1 s) | removed in `onStop` | PlayerActivity:629 |
| Share watcher (`/wait`, 25 s hold) | `started=false`, `shareGen++`; the thread ends after its current wait (<=30 s) | PlayerActivity:617,630,1831-1834 |
| Chat reader (`/chat`) | `stopChat()` bumps `chatGen`; ends after its current ask or wait | PlayerActivity:613,1605,1727-1733 |
| `/wake` retries | stop at the next check (`started`, `shareGen`) | PlayerActivity:510 |
| LinkMeter state poll (5 s, <=2.5 min) | stops at the next check | PlayerActivity:576 |
| Browse feedinfo poll (15 s) | removed in `onStop`; its answer is dropped (`browseGen`) | PlayerActivity:612,1265 |
| Browse request in flight | cancelled (`PhoneLink.cancel`) | PlayerActivity:622 |
| Covers (Browse) | loader shut down, cache emptied | PlayerActivity:631, BrowseView:287 |
| Covers (profile) | paused (threads end after 10 s idle; cache kept) | ProfileView:344 |
| Network callback | unregistered | PlayerActivity:611,463 |
| Keep-screen-on | a window flag: no effect once the window is gone | PlayerActivity:188-194 |
| Wake locks / Wi-Fi locks | the tablet takes none (ExoPlayer's wake mode is the default, none) | grep: no WakeLock/WifiLock in tablet files |
| Worker pool `bg` (2 threads) | idle threads stay parked (no CPU) until `onDestroy` | PlayerActivity:71 (finding T7) |
| QR sign-in loop | **keeps running** for up to 10 min | finding T2 |
| `/wake` already past its check | **may reach the phone after the `/sleep`** | finding T4 |

## Findings

| Id | Severity | Where (b5b7e17) | Evidence | Change |
|---|---|---|---|---|
| T1 | Medium (battery, both devices, while a live plays with chat) | PlayerActivity:1727-1769; phone TikTokBridge:1280, HelperService:251,483-496 | The phone answers `/chat` the moment one new line exists (its wait loop ends when `chatSeq != from`); the tablet asked again with no pause while lines kept coming (`wait = 0` unless quiet for 3 answers). On a busy chat that is one request per line burst; every `/chat` is "work" on the phone (wake lock taken and released) and a redraw of up to 15 rows here. | Done: `chatWait` keeps the per-state waits and puts at least 1 s between the starts of two asks (a quiet chat, held 10 s by the phone, waits nothing more). Lines arrive in a batch once a second. Only the newest 15 lines of a batch are styled. |
| T14 | Low (battery, while the phone helper is down) | PlayerActivity:1764-1767 | A chat ask that cannot reach the phone was retried every 6 s, and each try probes every route to the phone (PhoneLink:130-150, up to 8 short connections). | Done: `chatLinkWait` 6 s, 12 s, then 20 s. |
| T2 | Medium (battery, phone kept awake from the background) | PlayerActivity:2212-2272 | The QR sign-in loop runs `while (open[0] && !destroyed && now < deadline)`: it never looks at `started`, and the dialog closes only by hand. It asks `/ping` every 3 s and `/loginqr?fresh=1` (the phone reloads TikTok's QR page) every 90 s, for up to 10 minutes. The dialog does not keep the screen on, so the tablet's own screen timeout (while Tj picks up the phone to scan) was the usual way into the background. On the phone each `/ping` counts as the tablet (it wakes a resting helper again after its sleep) and sign-in mode holds off its sleep. | Done: the screen stays on while the code shows (the code must be visible to be scanned); `onStop` closes the dialog, whose dismiss sends `/loginqr?done=1` (sign-in mode ends, the phone may rest); after 10 minutes the loop ends sign-in mode on the phone itself, lets the screen sleep and says how to get a new code. |
| T4 | Low-Medium (battery, phone) | PlayerActivity:507-515, 616, 654-660; PhoneLink:130-150; phone HelperService:373-384, 533-536, 84, 160-168 | Each `/wake` try checked "still wanted" before `link.get`, which may first look for the phone (up to 3.5 s) and connect. A `/sleep` (onStop) or ✕'s `/sleep?now=1` sent meanwhile could reach the phone first; the late `/wake` then cancels the pending sleep (or wakes the phone right after "rest now" and preloads its LIVE page), and the phone stays up until its 3-minute "no word from the tablet" fallback. | Done: every `/wake` and `/sleep` is checked and sent under one static lock (`PHONE_WORD`), with the check (`phoneWordWanted`, the same rules as before) inside it; `onStop` records `started=false` and a new opening number before it queues the `/sleep`, and ✕ starts a new opening number at once. In every order the phone hears the tablet's last word last. A `/sleep` may now wait for a `/wake` in flight (at most its 5 s timeout): the phone's 60 s grace makes that harmless. |
| T3 | Medium (battery, phone) | PlayerActivity:446-449, 490; phone HelperService:373-376, 543-552, TikTokBridge:462-468, 1272, 475-484 (IDLE_MS :64) | Every return to the screen sent `/wake` with preload unless a list was asked in the last 2 s. After the phone had rested (its page destroyed), it then loaded the TikTok LIVE page. When the tablet came back to a live with chat, a profile or a topic, that page was replaced 2.5 s later (chat opens `@user/live`) or never used, and stayed open up to 5 idle minutes. | Done: `livePageNext(...)` (Browse "All", or the LIVE swipe feed with chat off) decides; everything else sends `/wake?p=0`. The phone already understands p=0 (round 9). |

| T5 | Medium (memory, battery and smoothness while browsing) | CoverLoader:57,191-198; BrowseView:294-298,498,524 | Covers were sampled so both sides stayed at least the cell's width and 4/3 of it (`sampleSize(w, h, cw, cw*4/3)`), but a Browse cell's cover area is about 188x159 px (3 columns at 170 dpi; 150 dp high) and drawn CENTER_CROP. A 720x1280 cover was kept at 360x640: 460 KB (RGB_565), 7.5x the pixels on the screen. The 4 MB cache held about 9: less than one screen (12 cards), so scrolling back decoded again (disk cache read + JPEG decode on a worker each time) and the GPU uploaded 4x bigger textures. Profile avatars (77 px) were kept at 180x180. | Done: `decodePlan(w, h, boxW, boxH)` samples by a power of two while the picture still covers the cell's CENTER_CROP size, then the decoder scales the rest of the way (`inDensity`/`inTargetDensity`; the bitmap's density is then set to none so it is drawn at its pixel size). 720x1280 for 188x159: 188x334, 125 KB (3.7x less); the cache holds ~32 covers. Still at most a million pixels. Browse passes its real cell (width, 150 dp); the profile passes avatars square and post cells 3:4. The post grid also stops making new layout params on every bind. |
| T10 | Medium (speed: the first grid) | PlayerActivity:1248, 1386 | On a cold start Browse asks the phone with `how = "quick"`, but the kept list was painted only when `how` was empty, so the grid stayed empty for the phone's whole first load (up to 26 s when the phone had rested and kept nothing), though the README says "The last list shows at once, marked with its age". | Done: `showSavedFirst` lets the quick load paint it too. The phone's answer replaces it in place; a list that comes back first is never covered by it (the paint checks the grid is still empty and still loading). |
| T11 | Low (speed: cold start) | BrowseView:116,175; PlayerActivity:1246 | A new grid builds its chips and cards in its constructor, then `openBrowse` built them again (about 15 buttons, each with its own drawables). | Done: not again for a grid made just now. |
| T13 | Low (battery) | BrowseView:156-160, 348-351; PlayerActivity:1218 | `onMore` (scrolling near the end, or a page that showed nothing new) never looked at `started`: a fling still running after Home, or an ask posted just before `onStop`, loaded a Browse page in the background. | Done: `onMore` only while TikLive is on the screen. |

| T6/S1 | Medium (speed: opening Browse or a profile from a live; memory) | PlayerActivity:1242, 2462 (release), 2079; media3 1.5.1 ExoPlayerImpl.release:1061, ExoPlayerImplInternal.release:481-487 (`DEFAULT_RELEASE_TIMEOUT_MS` 500) | `ExoPlayer.release()` blocks the calling (main) thread until the playback thread has released the decoders and the audio track, up to 500 ms; openBrowse and showProfileScreen called it before the new screen was made visible, so ✕, Back or Browse on a live froze on the last frame for that long on the armv7 tablet. The video surface stayed VISIBLE behind the grid and profile holding the live's last frame (one layer and its buffer; two SurfaceViews in one window have no defined order, so the stale one could even sit over a profile's post video: not seen on a device, but possible). | Done: `dropPlayer(afterFrame)` clears the field, and for Browse/profile posts the release behind the traversal that draws the new screen (queued after `setVisibility`, which asked for that drawing; a later frame-safe point is not needed). `finishRelease()` runs a waiting release before a new player is made (never two decoders), in onStop and onDestroy. The surface is INVISIBLE whenever no player exists (start, after every release) and VISIBLE again in `makePlayer`, before `setVideoSurfaceView`. Post videos on the profile still release at once (their viewer's own surface would block 2 s if hidden first): left as it was. |
| T18 | Low (bug: noise, wasted work after a slow release) | PlayerActivity:628, 1242, 2462 then 781-783, 951-968 | The player field was cleared only after `release()` returned. A release that timed out reports `onPlayerError(ERROR_CODE_TIMEOUT)` from inside `release()` (ExoPlayerImpl:1061-1069); `failSource` then saw a player and a room, and moved to the next source: "play @user …" logged, `setMediaSource`/`prepare` on the released player, "Loading …" put under the grid. | Done: `dropPlayer` clears the field first, so `failSource` returns at once (it checks `player == null`). |
| T7 | Low (memory while closed) | PlayerActivity:71 | `Executors.newFixedThreadPool(2)` keeps both threads parked until onDestroy, also with TikLive in the background (no CPU, but two stacks for as long as the process lives). | Done: `workers()`: the same two threads and unbounded queue, each ending after 30 idle seconds (`allowCoreThreadTimeOut`). Tested (`theWorkerPoolHasTwoThreadsThatEndWhenIdle`). |
| T8 | Low (battery, screen on, nothing playing) | PlayerActivity:972-997, 1164-1165, 866-868 | The 1 s watchdog re-posted itself as long as a player and a room existed, also after `player.stop()`: "None of these are live" (step), a link failure ("Swipe to try again"), and while a lookup was on its way: a main-thread wake-up every second for nothing until the screen went off. | Done: `idleWatch(state)`: in IDLE or ENDED it does not post itself again. Everything that starts loading (`playSource`, a tap after a pause) posts it again; `prepare()` reports BUFFERING at once (masked state), so the first tick never sees IDLE. |
| T9 | Low (picture quality: a false step-down) | PlayerActivity:738, 984-985, 924-936 | The watchdog jumps towards live (`seekToDefaultPosition`, HLS more than 6 s behind) and ExoPlayer reports BUFFERING for that jump from inside the call. It was counted as a stall, and three stalls in 45 s step the live down to a smaller picture: one jump plus two real stalls stepped down one stall early. | Done: `seekAt` is noted before the jump; `countsAsStall(sourceAt, now, seekAt)` leaves out buffering within 3 s of it. The 12 s stall timer is unchanged (a jump that never plays still fails over). Tested. |
| T12 | Medium (finding the biggest possible battery cost) | PlayerActivity:718 (`setEnableDecoderFallback(true)`) | Nothing said which video decoder played. With fallback on, a hardware decoder that fails to start is replaced by Android's software one (c2.android.* / OMX.google.*), which on this armv7 tablet would cost far more power (every frame on the CPU) and drop frames; it would have looked like "TikLive drains the battery" with no clue in the log. | Done: an `AnalyticsListener` (media3 1.5.1 AnalyticsListener:1192, 1231; `ExoPlayer.addAnalyticsListener`:1449) logs `video decoder NAME (hardware|software: uses more battery, ready in N ms)` and counts dropped frames (logged per source: `video frames dropped on the last source: N`); Settings' "Last live" line shows both. `decoderKind` tested. |
| T15 | Low (battery, storage writes) | PlayerActivity:1719; Prefs:210 | Every live whose chat started wrote `lastCreator` (an `apply()` rewrites the whole settings file, with all marks and favorites; Android also waits for pending writes when the screen stops). It is read only by Settings' chat test when nothing plays. | Done: kept in a field and saved once in onStop; the chat test reads the field first. |
| T16 | Low (memory in the background) + bug (empty covers) | ProfileView:339-346 | When TikLive left the screen the profile's loader was only paused (its 4 MB cache kept), and on return only un-paused: cells bound while paused, and downloads that were waiting, never asked again, so they stayed empty boxes until scrolled away and back (the header avatar for good). | Done: the loader is shut down like Browse's; on return the shown cells and the header avatar ask again (the disk cache answers, no phone). |
| T17 | Low-Medium (battery, both devices) | PlayerActivity:1159-1166 | "None of these are live right now" stopped the player but not the chat reader: it kept asking `/chat` (the phone kept that creator's page open and its wake lock turning) until the screen went off. | Done: `stopChat()` there too. |
| T19 | Low-Medium (battery, phone and tablet; the phone's one page) | PlayerActivity:433-437, 2472 | TikLive coming back with a profile over the grid reloaded the hidden grid when it was a minute old: covers decoded behind the profile and a `/feed` list asked, which moves the phone's one TikTok page to the LIVE page while the profile needs it (and /wake had just said p=0, T3). | Done: onStart leaves the grid alone while a profile covers it (`gridWaits`); closing the profile shows the grid and does that reload then. "Watch live" closes the grid before the profile, so nothing is reloaded only to be cancelled. |

Rows R1-R4 are from the self-review below.

| Id | Severity | Where | Evidence | Change |
|---|---|---|---|---|
| R1 | Low (looks: blurred avatars) | ProfileView:534, 845 (b5b7e17); T5 | One loader holds one picture per address. The accounts list decodes an avatar for 48 dp, then the profile opened from that row finds it in the cache and draws it at 72 dp. Before T5 the power-of-two sampling usually kept it larger; with T5's exact size it is scaled up 1.5×. | Done: avatars are decoded for 72 dp in both places (a few KB each). |
| R2 | Low (guard: blurred first cover) | BrowseView:295-298; T5 | GridView binds its first card while measuring, when `getWidth()` is still 0 the first time; such a cover would be decoded for 130 dp instead of its ~188 px column and stay scaled up. The grid is normally laid out empty before the first list comes, so this was not seen. | Done: the screen's width stands in before the first layout (as on the profile screen). |
| R3 | Low (phone battery) | PlayerActivity:2228 (QR loop) | A `/loginqr?fresh=1` already on its way when the dialog closed (by hand or by onStop) could end after the dialog's own `done=1`, turning sign-in mode on again on the phone (it holds the phone's rest off). | Done: when that ask ends with the dialog closed, the loop sends `done=1` once more, after it. |
| R4 | Low (QR usability) | PlayerActivity:188-194, 754 | T2 keeps the screen on while the code shows, but a live stopping behind the dialog (`onIsPlayingChanged(false)` → `keepAwake(false)`) still cleared the flag a minute later. | Done: `letSleep` leaves the flag while `qrKeepsScreen`; the 10-minute end and the dismiss lift it. |

## Planned (in this order; all done, see the rows above)
- T2 QR sign-in loop in the background; T4 `/wake` after `/sleep`; T3 `/wake` preload only when the LIVE page is next;
  T5 covers decoded for the cell; T10 the kept list on a cold start; T6/S1 the video surface hidden when nothing plays
  and ✕/Browse not waiting for the decoder; T7-T9, T11-T15 small ones (pool threads, idle watchdog, false stall,
  double chip build, decoder log, `onMore` after stop, last creator write, profile covers, chat after "none live").

## Self-review of every round 11 tablet change (T1-T19)

Read again as one diff (`git diff b5b7e17..HEAD` on the tablet files) for races, leaks and things that stop working.
Fixed: R1-R4 (rows above), and the ordering of the deferred release (it must be posted after `setVisibility`, or it runs
before the drawing; corrected in the same round). Checked and left as they are:
- **Wake/sleep order (T4):** `PHONE_WORD` is only ever held around one check and one `link.get`; `link.get` may take
  `PhoneLink.PROBE` inside it, and nothing takes them the other way round, so no deadlock. A `/sleep` can wait up to one
  `/wake` timeout (5 s connect + read, plus a probe of at most 3.5 s): harmless under the phone's 60 s grace.
- **QR dismiss in onStop (T2):** `Dialog.dismiss()` calls its listener later (a posted message), so the dialog's
  `/loginqr?done=1` reaches the phone after the `/sleep`. The phone (HelperService `wakeFor`) treats a work request in the
  60 s grace as nothing to wake ("an awake helper is not changed"), and `done=1` ends sign-in mode, so the sleep goes
  through. Not changed.
- **Chat (T1, T14, T17):** one reader per `chatGen`; every exit path bumps it (stopChat, hideChat, onStop through
  `started`); the 1 s gap counts from the start of an ask, so a quiet chat held 10 s by the phone waits nothing more.
- **Share watch:** unchanged apart from `shareGen` moving before the `/sleep` in onStop (T4); the watcher still stops on
  the next answer or failure (at most its 30 s read timeout), and onStart starts a new one.
- **Browse paging (T10, T11, T13, T19):** the kept list only paints an empty grid that is still loading for the same
  `browseGen`; `onMore` needs `started`; a grid made in `openBrowse` is not rebuilt twice; the reload behind a profile
  happens when it closes.
- **Covers (T5, T16, R1, R2):** `decodePlan` never scales up (`min(sw, tw)`), keeps the million-pixel cap, and sets the
  bitmap's density to none so it is drawn at its pixel size; the Browse "2 columns" switch still empties the memory
  cache. A cover smaller than its cell is shown as before (CENTER_CROP scales it up).
- **Player (T6, T8, T9, T12, T18):** a release waiting for its frame is always finished before a new player is made, in
  onStop and in onDestroy (onDestroy's `removeCallbacksAndMessages` would otherwise drop it); the old player's last
  events find `player == null`; the analytics events come on the main thread (the player's application looper).
- **Not changed, on purpose:** `PhoneLink` closes each connection after its answer (no keep-alive): a kept connection
  could be stale after the phone's helper restarts or the hotspot changes, and the requests are few once T1 paces the
  chat. A post video on a profile is still released at once when its viewer closes (hiding its surface first would make
  ExoPlayer wait up to 2 s to detach it); post videos are short and opened by hand. The share watch's 25 s long poll
  while TikLive is on the screen is what makes shares from the phone arrive at once.

## Battery estimate (tablet)

**An estimate from reading the code, not a measurement: nothing here was run on the tablet.** The tablet's own big
costs are the screen, the video decoder and Wi-Fi while a live plays; round 11 does not change how a live is decoded or
shown, so most of what it saves is small on the tablet and larger on the phone (docs/ROUND11_PHONE.md).

| Situation | What round 11 changes on the tablet | Rough effect on the tablet |
|---|---|---|
| Watching a live with a busy chat | At most one `/chat` a second instead of one per burst of lines (each a new connection, a JSON parse and up to 15 rows restyled and redrawn); only the newest 15 lines of a batch styled; no false step-down after the watchdog's jump | CPU work for chat roughly 3-10× less on a busy chat; perhaps 1-3 % of the tablet's draw while watching (the screen and the decoder dominate). The phone saves more (fewer wake-lock turns and page reads). |
| Watching, decoder trouble | Nothing saved by itself, but the log now names the decoder and the dropped frames | If it ever shows "software", that alone can be the biggest drain on the tablet (every frame on the armv7 CPU): worth checking once. |
| Browsing the grid | Covers decoded ~3.7× smaller (125 KB instead of 460 KB for a 720×1280 cover), so the 4 MB cache holds ~32 instead of ~9 (scrolling back no longer decodes again); smaller textures to upload; no chip rebuild on a cold start; no page asked after leaving; the grid not reloaded behind a profile | Decoding and drawing work while scrolling perhaps 20-40 % less; overall a few percent of the tablet's draw while browsing (the screen dominates). Faster: the kept list shows at once on a cold start; ✕ or Browse from a live no longer waits up to 0.5 s for the decoders. |
| Screen on, nothing playing (an error, "none live") | No 1 s watchdog, no chat reader | Very small on the tablet (a wake-up a second on an already-awake CPU); the stopped chat reader saves the phone a held page. |
| TikLive closed or in the background | No QR loop (it could poll the phone every 3 s for 10 minutes); the wake/sleep order guaranteed (T4); worker threads end after 30 s; profile covers freed | On the tablet: from "occasionally up to 10 minutes of Wi-Fi traffic every 3 s after a QR sign-in" to nothing; otherwise it was already near zero and stays so (no timers, no wake locks: the tablet takes none). The real saving is the phone resting sooner and staying at rest. |

## What Tj should check on the tablet

All in ⚙ › Show log (tablet and phone), or ⚙ › PICTURE "Last live".
1. Play a live for a minute, then open the log: a line `video decoder NAME (hardware, ready in N ms)`. If it says
   `software: uses more battery`, tell Claude (that decoder costs much more battery). "Last live" in ⚙ says the same.
2. Lines `video frames dropped on the last source: N`: a few dozen now and then is normal; hundreds every time means the
   tablet cannot keep up at that quality (pick a lower one).
3. On a live, press ✕ or Browse: the grid should appear at once (before: a short freeze on the last frame).
4. Open a profile from the accounts list (🔍 › Accounts): the avatar at the top is as sharp as in the list. The first
   cover at the top left of Browse is as sharp as the others.
5. Open a profile, press Home, wait a minute, come back: the post covers show (not empty boxes). Close the profile: the
   grid reloads then if it was more than a minute old (the phone's log shows its `/feed` only then).
6. A busy chat moves about once a second, in small batches. When "None of these are live right now" shows, the chat box
   goes away (the phone's log shows no more `/chat`).
7. Sign in with the TikTok app (⚙): the screen stays on while the code shows, even if a live stops behind it. Press Home
   while the code shows: the phone's log shows sign-in mode ending and, a minute later, the helper resting.
8. Close TikLive with ✕: the tablet log ends with `closed with ✕: phone told to rest now`, and the phone's log shows no
   `/wake` after it. Leave with Home: `phone told to rest` (the phone rests a minute later).
9. Fewer `3 stalls in 45 s … stepped down` lines on HLS lives that drift (the watchdog's own jump is no longer a stall).
