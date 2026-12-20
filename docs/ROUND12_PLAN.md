# Round 12 (AI Hub merged report, 2026-12-20) - the work order, condensed for a cold resume

Started from `claude/tiklive-round11` d6aaf96 (= v1.0.26 + HANDOFF commit, = main). Work branch `claude/aihub-access-check-mvxn58`.
Release: merge work branch into `claude/tiklive-round11` (ff), then fast-forward `main` (CI releases only from main pushes;
version = v1.0.<run number>, must be > v1.0.26). Never force-push. Pre-approved by Tj: no questions, release when build + tests pass.
Build: run the AI Hub Maven relay first (`python3 ~/.aihub/maven/mvnproxy.py ensure`; the init script is in ~/.gradle/init.d),
then `./gradlew --no-daemon testReleaseUnitTest assembleRelease`. Strict rule: keep a change only if checked in the code; owner wishes
(W1-W6) are always built (largest safe slice, fail soft, logged, "not tested on a device").
Last message must have a table: every W and F = BUILT (commit) / FIRST SLICE (what is left) / SKIPPED (checked reason).

## Wishes
- W1 Browse: search viewers, view profile/pictures/videos, add favorites; live favorites at top of Browse with a ★ on the thumbnail.
- W2 frequent captchas even after passing; profiles/pictures/videos don't show on the tablet.
- W3 chat shows but sending gives a phone/TikTok error.
- W4 not many lives; should scroll through a lot.
- W5 account's TikTok recommendations, or a local engine from favorites / most watched.
- W6 speed / battery / RAM on phone and tablet.

## Fix list (line numbers of d6aaf96)
A. F1 `TikTokBridge.load()` clear `captcha=false` before loadUrl. F2 `Js.state` arm noteRefused("check") only on false->true
(pure `armCheck(was,cap)`). F3 Backoff.checkSeen; liftCheck lifts when why==check or checkSeen; Js.state window 5 s -> 60 s;
`passedCheck()` + `pauseActive()`; MainActivity button "I passed the check: go on now". F4 bridge.js capNow() (visible selector or
/captcha path), checkCap() on change in __tlMore/__tlApi, note 'check basis'. F5 chat() doesn't open the live page while captcha
(state "check"). F6 Backoff.mayOpenPage(why,checkSeen,now,lastOwnPageAt): first profile page / first users page allowed during an
http: pause once per 20 s. F7 feed more loop 3 s gap, skip more() while captcha, stop after 3 asks without growth. F8 /say retries
liveReady up to ~24 s; signed chat POST (sign=true); prefetch delay 12 s when chat is on (else 0... see below). F9 profile answered
under another uniqueId kept. F10 hide X-Requested-With on the helper page (Prefs.hideAppName default true + phone checkbox).
F11 Browse: one apply path (no replaceAll+addAll), replaceAll continues when the first page is all hidden, no loadBrowse while a
profile is open. F12 favorites lower-case in add/remove; toast when no name; browse.rebuild after toggle. F13 needsKey adds
/profile /videos /users /following. F14 post video audio focus + noisy. F15 sleepTrim after a late request. F16 apiPending set,
late replies dropped. F17 failed photo clears the old one.
B. F18 scoreOf(Collection) no copy; drop BrowseView.seen. F19 rebuild reads settings once; 12-colour palette. F20 saved list read once.
C. F21 🔍 and ★ pills on the Browse bar (askSearch(fromGrid): Accounts / Lives). F22 ★ on favorite cards, live favorites first past
any filter, "· ★ N live" in the info line. F23 sort menu Most / Fewest / TikTok's order / For you (Prefs.browseOrder). F24 chat
dialog: /ping hint (async, don't block opening), "On the phone" button, draft per creator, lock wording. F25 profile retry taps,
waitingNext flag, CoverLoader.clearFailed + cover counters logged.
D. F26 /following?favonly=1 (no page), failed lookups not cached, "checked"; tablet rotates 40 favorites per ask, once per 60 s,
separate favRooms map merged into All. F27 signedIn in /feed keep answer -> note on Browse. F28 profile fallbacks: posts via
item_list after the wait; api/user/detail when no user. F29 Taste.java local "For you" engine (watch seconds per creator, words),
Prefs.watch, Settings "Clear what TikLive learned". F30 dry feed: one fresh look per 240 s; /feedinfo "more".
E. F31 diag summary per fresh Browse (replays by status). F32 tests. F33 HANDOFF + README filter default.

Second look (Gemini) warnings to respect: F24 must not block the dialog on /ping; F8 prefetch delay; F1+F3 window must not lift on a
plain page change; F13/F26/F27 need both apps updated; F26 old phone ignoring favonly would open a page every minute.
