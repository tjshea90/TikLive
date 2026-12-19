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
- [ ] The other fixes, in the order of the findings table.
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

(Rows for the other findings are added as each one is done; see "Planned" below.)

## Planned (in this order)
- T2 QR sign-in loop in the background; T4 `/wake` after `/sleep`; T3 `/wake` preload only when the LIVE page is next;
  T5 covers decoded for the cell; T10 the kept list on a cold start; T6/S1 the video surface hidden when nothing plays
  and ✕/Browse not waiting for the decoder; T7-T9, T11-T15 small ones (pool threads, idle watchdog, false stall,
  double chip build, decoder log, `onMore` after stop, last creator write, profile covers, chat after "none live").
