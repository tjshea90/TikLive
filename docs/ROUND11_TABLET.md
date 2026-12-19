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
- [ ] The other fixes, in the order of "Planned".
- Tooling: the shared androidx stubs (`/home/claude/tlcheck/axstubs`) gained `Player.isPlaying()`,
  `ExoPlayer.addAnalyticsListener` and `analytics/AnalyticsListener` (`EventTime`, `onVideoDecoderInitialized` with 4
  arguments, `onDroppedVideoFrames`), each checked against the media3 1.5.1 sources (Player.java:2460,
  ExoPlayer.java:1449, AnalyticsListener.java:453/1192/1231). Additive only; recompiled into `out` with atomic moves.
- [ ] Self-review pass, final report.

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

(Rows for the other findings are added as each one is done; see "Planned" below.)

## Planned (in this order)
- T2 QR sign-in loop in the background; T4 `/wake` after `/sleep`; T3 `/wake` preload only when the LIVE page is next;
  T5 covers decoded for the cell; T10 the kept list on a cold start; T6/S1 the video surface hidden when nothing plays
  and ✕/Browse not waiting for the decoder; T7-T9, T11-T15 small ones (pool threads, idle watchdog, false stall,
  double chip build, decoder log, `onMore` after stop, last creator write, profile covers, chat after "none live").
