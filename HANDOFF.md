# TikLive handoff (read this first)

## State (2026-12-18)
- DONE, untested on devices and against TikTok: the whole first version (phone helper + tablet player, feed,
  search, @name, favorites, share-from-phone, settings, log). Builds only on GitHub Actions (no Android SDK in the
  Claude container; dl.google.com is blocked there).
- First build v1.0.1 released green. Actions probe from a US GitHub machine: api-live/user/room answered
  logged out with full user data, and tiktok.com/live loaded (HTTP 200, has __UNIVERSAL_DATA_FOR_REHYDRATION__).
  No live stream was played yet anywhere.
- Repo is PRIVATE: GitHub refused a visibility change through the Claude proxy. Tj switches it in
  Settings → Danger Zone → Change visibility.
- Audit fixes (AI Hub order, built + unit tests green locally and in CI): endless skip loop capped, crash after Back
  during a list request, stale network tasks, share watcher after quick Home/back, shares after phone restart
  (time-seeded counter), empty/non-TikTok shares, one-item swipe goes to the LIVE feed, feed refreshes on `from=0`,
  first page of 3, paging offset (`fetched`), icon-only buttons so ⚙ fits, pressed feedback, settings saved on
  dismiss, `http://` stripped from the phone address, helper errors shown as the phone's words, notification
  churn, request-line cap, spin after shutdown, short links no longer download bodies.
- Second audit (AI Hub order, built + unit tests green locally): stale pendingStep no longer jumps a live, a phone
  outage no longer burns through Favorites, search returns partial pages after 6 s and re-searches on page 1,
  mistyped @name answers at once, captcha page shows images (hidden page still blocks them), repeat feed request no
  longer copies its body, port-busy notice stays, accept loop can't spin, share target only follows tiktok.com
  hosts, ended lives aren't shared to the tablet, one toast at a time, screen may sleep after 60 s without playing,
  quality pills in two rows, Copy on the tablet log, address change reloads, unit tests for the helpers.
- Third audit (AI Hub order, built + unit tests green locally): a dead WebView renderer no longer kills the phone app
  (`onRenderProcessGone`), a failed main-frame page load is logged and shown in the helper state (`onReceivedError`),
  `byUser` falls through to the live page after a plain failure (only `NotFound` is final), an ended live goes
  straight to the fresh lookup instead of trying every quality first, "Hide page" with the helper off closes the page.
- Not done from the third audit (needs a device or Tj's say): phone standby / `/bye` lease (touches wake lock and
  idle WebView, both left out on purpose before), keyword seeding and favorites ranking (TikTok search unproven),
  removing the @name guess in search (it is the only way to find a person by plain name if TikTok search needs login).
- Left out on purpose (second audit): phone-screen page/helper hand-off (L8), "TikTok page" button rename (L7),
  Test-connection button (I2 part), serialising WebView requests, audio focus, wake-lock changes.
- Left out on purpose: pairing token, long-press remove favorite, source label, port-busy notice, idle WebView
  destroy, wake-lock changes (see the audit message).

## Fourth audit (AI Hub order, 2026-12-18) - IN PROGRESS, resume here
Owner answers: phone is Android 17 (no Shizuku), manual female/male marks yes, open on Browse yes.
Work branch `claude/tikhub-audit-findings-aofn3o` (same start commit 48f15c1 as `claude/tiklive-ai-audit-m6nzua` and `main`).
Release = fast-forward `main` to the finished branch (build.yml releases only from main), then also fast-forward
`claude/tiklive-ai-audit-m6nzua`. Never force-push.
- [x] A. Phone side: wake lock only for /feed /search /room (2 min), paging clamped, no page loads while stopping,
  lookup deadlines (phone answers "TikTok is slow" before the tablet's timeout), idle page destroyed (not blanked) and
  check flag reset, TikTok page hidden when the phone screen stops.
- [x] B. Tablet: timeouts /room 35 s, search 40 s; no list work while stopped; shares survive a process restart;
  long-press on a favorite.
- [ ] C. Browse grid (most viewers, covers), female/male marks, open-on-Browse setting.
- [ ] D. Settings (Test phone, Update), in-app updater + /update + phone version `pv`.
- [ ] E. Tests, final build, release.
Deliberately NOT done (reasons in the final message): opSeq/"busy" (breaks feed paging after a profile fallback),
/bye lease, 3-minute idle (kept 5), tiktok-host check on lastFeedUrl, Shizuku, chat, auto gender, key rotation, token.

## How it works
- `TikTokBridge` (phone): hidden signed-out WebView on tiktok.com/live and /search/live?q=. `assets/bridge.js`
  hooks fetch/XHR at document start and hands every room object with stream addresses to Java. "More" scrolls,
  presses ArrowDown, and replays the page's last webcast feed URL through the page (so TikTok's page signs it).
- `TikTokApi` (phone): unsigned lookups for one @name (api-live/user/room → webcast room/info → @user/live page).
- `HelperService` (phone): foreground service, HTTP on port 8833 (LinkMeter uses 8765-8767, FastWifi 8797):
  /ping /feed?from=&n= /search?q=&from=&n= /room?t=@name|#roomId /wait?since= (shares) /diag.
- `PlayerActivity` (tablet): Media3 ExoPlayer, FLV first (H.264 only), HLS fallback; sources ordered by
  `Room.sources(quality)`; stall >12 s or error → next source → fresh lookup → skip. Speeds up 8% to catch up
  when more than 5 s behind.
- `Room`: parses every TikTok shape seen; `RoomTest` covers it.

## Next
0. Check the newest release installs; the fixes above were not run on a device.
1. Tj installs the release on both devices and reports. The log (tablet ⚙ → Show log) has both devices' logs.
2. Most likely first problems: TikTok's logged-out web feed may not load in the hidden page (check `seen` list in
   /diag), or FLV streams refuse without some header (then HLS should play).

## Resume
`git log --oneline -5`, read this file, then the newest Actions run:
`gh api repos/tjshea90/TikLive/actions/runs?per_page=3`.
