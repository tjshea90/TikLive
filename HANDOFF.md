# TikLive handoff (read this first)

**Before any audit, code change or build: read [`TABLET_SPEC.md`](TABLET_SPEC.md), the measured hardware and Android limits of the tablet.** It covers the tablet side of TikLive. The helper on the phone runs on another device.

## ROUND 25 (search list updated to Tj's preferences, a steadier quick search, 2026-12-25, RELEASED as v1.0.64, Actions run 51843663270) - resume here
Order: Tj, 2026-12-25 (Claude Duet): the automatic searches use only the names and topics Tj prefers; "Also see if it can search them faster".
Started from `main` bee2a32 (v1.0.61). Work branch: `claude/tiklive-round25-searches`. Release: fast-forward `main` and push; CI tags v1.0.<run>.
A branch build without a release: `gh api -X POST repos/tjshea90/TikLive/actions/workflows/build.yml/dispatches -f ref=<branch>`.
Limits: adults only (`Sweep.adult`); only the searches change, never who the "Women" filter takes for a woman (names no longer searched stay known in
`Sweep.KNOWN_NAMES`); a check, 403 or 429 stops everything as before.
- [x] L1 `Sweep.NAMES` (154 first names, 55 pairs such as "ashley nicole") and `Sweep.TOPICS` (97) are new lists: 306 words.
- [x] L2 nothing else is searched without a tap: `Sweep.auto` allows only words of these lists and of Browse's own topics (Topics). What TikLive learned from
      watching, favorites and typed searches keeps to it (Reco.picksTopic / pickTerms / pickWordList, HelperService.picks and /topic?t=p:); the phone's
      memory file drops words that are not in the lists. A search Tj types is never held back.
- [x] L3 pace: about 30 searches in the first minute as before (20 of them 1.5 s apart), then 3 s apart as before; after every 100 searches TikTok answered
      normally a step quicker: 2.5 s, then 2 s (20, 24, 30 a minute; the quick start shrinks with it, so no minute is ever busier than in v1.0.61).
      Kept in `sweep.tsv` (header: level, levelAt, step, clean, cap, capAt; the old header reads too). A stop (check, 403, 429, nothing found) takes the
      steps away, and the step that met it is not tried again for 60 days (`cap`). Searches made while 1000 lives wait for the tablet (10 s apart) do
      not count. The slow-downs after a stop are as before.
      40 a minute was built and taken out again: the review's simulation (made-up limits) gave a check every 10 days or so with a limit of 31-38 a
      minute, for about 2% more lives after ten minutes.
Why in steps: no public number says what TikTok allows, and no log of v1.0.61 came yet. In Tj's log of Dec 24 the 6 searches in 5 s went well; the check came
right after a follow that got an empty answer, not after a search.
- [x] L4 Round25Test; one independent review, its findings are fixed. All tests green on GitHub (run 63, 51843236835).
**NOTHING WAS TRIED ON A DEVICE OR AGAINST TIKTOK in this round.**
Device check for Tj: open Browse for a few minutes, then ⚙ Show log. `background search stopped after N words (N a minute, why; pace step N of 3, N a
minute)` says the pace; `TikTok refused the phone` near it means TikTok objected (the pace goes down by itself).
NEXT: Tj presses ⚙ Update on both devices and does the device check. Nothing else is open.

## ROUND 24 (chat messages reach the live, TikTok's check on the tablet, 2026-12-24, RELEASED as v1.0.61 together with round 23)
Order: Tj, 2026-12-24 (Claude Duet), "Yes, do both" to: (1) make chat sent from the tablet reach the live's chat; (2) when TikTok shows a check on the
phone's page, show it on the tablet so Tj solves it there by hand.
Started from `main` 2417b1e (v1.0.52). Work branch: `claude/tiklive-round24-chat-checks-57wzvu`. Round 23 (Browse, feeds, searches) is built by another
session on its own branch: this round owns chat sending, check handling and the tablet's check screen. Whoever releases second merges `main` first
and runs all tests on the merged code. Release: fast-forward `main` and push; CI tags v1.0.<run>.
A branch build without a release: `gh api -X POST repos/tjshea90/TikLive/actions/workflows/build.yml/dispatches -f ref=<branch>`.
Limits: Tj solves every check by hand (no solving, no made-up movements, nothing that hides the helper; the pauses stay). The picture goes only to the
locked tablet, only while a check shows, never for a sign-in, password or code page; no picture on disk or in a log. One press never posts twice.
Found: the old box selector's first match on TikTok's page is the frame (`live-chat-input-container`), not the box (`room-chat-input-field`, itself
contenteditable="plaintext-only"), so the typing way could never send. The phone's own request goes to webcast.tiktok.com with a form body; TikTok's
page (US) uses webcast.us.tiktok.com with a JSON body. TikTok's answer to a send was never seen in a log.
Plan ([x] = built and pushed):
- [x] C1 bridge.js: `chatBox` (only something one can type in, TikTok's named box first), `sendBtn` (never a gift button), `__tlChatPrep/Clear/Seen/Synth`
      (one script event only), the page's own request in the log by names only (`chat send: the page asks ...`), its HTTP status.
- [x] C2 TikTokBridge.sendChatInner: the page's box first (Enter, a real tap on Send, one script click), then, only when the box positively sent nothing,
      the phone's own request once, as the page makes it (webcast host of the page, JSON body). `sent` only when TikTok said so or the words came back.
      New words: went, no-word, check, check-after, box-off (HelperService.sayWords, TikTokWeb.withCheck / boxSentNothing).
- [x] K1 phone: `/wait?ck=N` answers `chk` (number of the check, 0 none) at once when it changes; `/check` (key + lock): CheckServer + CheckWire,
      TikTokBridge.checkBegin/checkShot/checkTouch/checkPassed/checkEnd; bridge.js `__tlCheckBox`. The page is kept while it is open (load() refuses).
- [x] K2 tablet: PlayerActivity.showCheckBar/openCheck/checkClosed, CheckScreen (own socket, one picture in flight), PhoneLink.openCheck.
- [x] L1 emulator lab: branch `claude/tiklive-r24-lab` (NEVER merged), `.github/workflows/r24-lab.yml` + `lab/r24.py`, made-up pages in LabPages.java, no
      network. Joined code, Android 15 and 16 (Actions run 51674028673, all green): every chat case; checks with pointer and touch events, on a scrolled page, with the screen off,
      two puzzles in a row, a page opened again (slow too), an emptied box left behind, a password beside the check (never pictured); the tablet's own
      notice and screen; the phone's own way; a page that was on the phone's screen before. About 19 pictures during a drag of 1.2 s, 7-17 KB each.
      Android 10 as the tablet: notice, screen, and every point of the finger reached the phone's side in order. (As the PHONE, Android 10's page engine of
      2019 loses a drag in a hidden page: not Tj's setup, his phone has Android 17; the phone's own way stays for that.)
- [x] R1 independent review: no way to post twice, no false "sent"; its findings are fixed: a page that was once on the phone's screen is made anew
      (`webShown` / `freshWeb`: Android's browser draws nothing new in it once it is hidden again), "gone" only once the check's page is all there, never
      the page around a check, hidden or old toasts are not read as TikTok's answer, names only in the log.
- [x] R2 second review (the fixes and the join): two fixes: `ownChat` gives up after 10 s (a request of the phone's own that is never answered would have
      hidden the page's next one, and one press could have posted twice); "gone" only after 1.5 s of the finished page. Joint fix a70018a taken in.
- [x] README. [x] joined with round 23 (HANDOFF, bridge.js: `own` by its bare address plus `ownChat`, HelperService, TikTokBridge.apiCall).
- [x] RELEASED: v1.0.61 (tag on 0f07ee7, Actions run 51674982521); it holds rounds 23 and 24.
Tests: Round24Test (plain), Round24ScreenTest (Robolectric, a stand-in phone). A quick local check without the Android SDK: javac against
Robolectric's android-all.jar and small stand-ins for media3/webkit, then JUnit for the tests without Robolectric (about 6 s); the rest runs on GitHub.
**NOTHING WAS TRIED ON A DEVICE OR AGAINST TIKTOK in this round.** That the old rule typed into the frame is certain from the code and from public
descriptions of TikTok's page; that TikTok's box takes a message this way is only known from made-up pages.
Device check for Tj (update BOTH devices): 1. Send one chat message on a live. 2. When "TikTok wants a check" shows, tap Solve it here and solve it.
3. If a message does not arrive: ⚙ Show log and send it. The lines that decide: phone `chat send: page ...`, `chat send: the page asks ...`,
`chat send (the page's chat box): ...`, `chat send route: ...`, `chat send: ... seen` / `not seen`; tablet `the check on this tablet: ...`.
Follow on a favorite (empty http 200, then a check, @carafoxygirl 15:01:56): not touched; TikTok probably wanted the check for it, so solve it, then Follow again.
Where the two rounds meet (round 23's thread): after a check solved on the tablet the background search goes on at once, at its slower step
(PlayerActivity.checkClosed -> searchAgain; HelperService.sweepRests: no extra 3 minutes after a check, the pause itself holds it).
NEXT: Tj updates BOTH devices and does the device check, and sends the logs if something fails. Nothing else is open.

## ROUND 23 (many more lives of women in Browse: background searches, 2026-12-24, RELEASED as v1.0.61 together with round 24)
Order: Tj, 2026-12-24 (Claude Duet): "find more ways to make it like the real tiktok live and use my account as much as possible because it still
doesn't find many live streams ... a search for the browse section which runs in the background automatically when I go to the browse tab which
searches for female names like Kayla, Lauren, etc. And female type topics like beautiful, fit check, etc. ... search female names and topics really
fast to add to the browse live streams section, like hundreds of searches to continually add more live streams"; later the same day: "I don't want the
tiktok gaming feed. I just want women". Without breaking or slowing anything.
Started from `main` 2417b1e (v1.0.52). Work branch: `claude/tiklive-round23-more-lives-dd88hb`. Release: fast-forward `main` and push; CI tags v1.0.<run>.
A branch build without a release: `gh api -X POST repos/tjshea90/TikLive/actions/workflows/build.yml/dispatches -f ref=<branch>`.
ROUND 24 (chat, TikTok's check on the tablet) is built by ANOTHER thread on `claude/tiklive-round24-chat-checks-57wzvu`. Whoever releases second merges
`main` first and runs all tests on the merged code.

What Tj's log of 2026-12-24 14:58-15:02 showed (v1.0.52, WARP on): TikTok's LIVE search answers calls made in the phone's page (6 words: 106 lives in
5.2 s, http 200); the LIVE feed brought ~150 new lives in 2 minutes, mostly from channel 1111006 (games); channel 86 is the best (18 a page) but
TikLive's repeats of it got status 0; every repeat went out twice (XMLHttpRequest failed, then fetch); channel 42 (following) answered 35 times empty and
was even taken as the main one; the lives beside a watched one (18-25 each) never reached All; the For You page was never read because the phone was
always "still looking"; TikTok's gender field was empty on every live.
Limits kept: a check, 403 or 429 stops or pauses everything as before (the pause itself is unchanged); nothing solves or avoids a check; adult words
only (`Sweep.adult`, tested) and lives whose own words say under 18 are left out; nothing is liked, followed or written by itself.
Built ([x] = built, tested, reviewed):
- [x] S1 `Sweep.java` (new, pure): 300 women's names (given mostly 1965-2000) and 90 topics women go live about; order (best words first, then turns; an
      empty word rests 5 days), memory in the phone's file `sweep.tsv`; pace: 20 searches 1.5 s apart, then one every 3 s (about 30 in the first minute, 20
      a minute after), 10 s when 1000 lives wait, at most 250 per visit, slower for days after a check (`level`).
- [x] S2 phone loop: `HelperService.sweep/sweepLoop/stopSweep`, `TikTokBridge.sweepStep/...`. Starts with Browse's first page, goes on while the tablet
      asks `/feedinfo?go=1`, ends when Browse closes, a live/profile/search/other topic opens (`stopsSweep`), on a check, pause, sign-in, sleep.
- [x] S3 women only: `Women.java` (new, pure): Tj's marks, women's first names, words, emoji, which search found the live (`Room.womanHint` "wh"); a man's
      name or word takes the weak signs away. Browse filter 4 "♀ Women", set ONCE as the default (`Prefs.round23WomenOnce`); "Show everyone" is in the same
      menu. The phone hands out only those lives on `/feed?...&w=1` (own places and count, `snapWomen`). Followed creators and favorites always show.
      GTA 6, Cats and the other topics are as before. Swiping from All and the LIVE feed shows women only too while the filter is on.
- [x] S4 LIVE feed: gaming (1111006) never asked and its lives not taken in; following (42) never asked by TikLive; channels 86 and 87 are asked with calls
      the page signs, plain repeats only when those give nothing readable; one request each instead of two; no page switches while the search runs.
- [x] S5 For You page read with calls in the open page (`fypCalls`, `/foryoupage?calls=1`), so it no longer waits for the search; lives beside a watched one
      and topic search results also join All.
- [x] S6 tablet: a page's lives go BELOW the ones before it (`Room.batch`), each page sorted by itself, so cards on the screen never move; it asks on by
      itself at the end; the count line shows the word searched and "tap here to sort them in"; `/feedinfo` every 5-15 s only while the phone works.
- [x] S7 tests: Round23Test, Round23ScreenTest (stand-in phone). Two independent reviews (phone, tablet), all findings fixed.
**NOTHING WAS TRIED ON A DEVICE OR AGAINST TIKTOK in this round** (TikTok can't be reached from the build machine). The numbers per minute are what the
code does; how many lives they bring is only known from Tj's one log.
Left out, with reasons: page 2 of a search (400 words' first pages are more than enough); following-list calls (TikTok's own channel is always empty);
search pages opened one by one (calls work); more than 2000 lives in the grid.
Seen, not built (not asked): "follow on favorite" got an empty answer and a check came right after (@carafoxygirl, 15:01:56): its button is no longer
found on the profile page.
Device check for Tj (update BOTH devices): 1. Open Browse, wait a minute: the count line shows names being searched and the number on the phone grows.
2. Scroll down: more women keep coming, nothing jumps. 3. Tap a live, go back: the search starts again. 4. ⚙ Show log and send it.
Read there: phone `background search: 10 words, +N new lives`, `background search stopped after N words (N a minute, why)`, `signed feed ask (channel 86):
http ...`, `for you list by calls`; `TikTok refused the phone` near them means the pace is too fast (raise `Sweep.GAP_MS`).
Tuning knobs: Sweep.FAST_GAP_MS / GAP_MS / FAST_CALLS / PER_INTEREST / AHEAD, HelperService.HARVEST_SWEEP_MS, Women.MEN / MEN_FIRST, Sweep.NAMES / TOPICS.
Local checks used here (no Gradle needed): ecj over the sources with android-all, JUnit for the plain tests; everything else on Actions.

## ROUND 22 (AI Hub merged report: W1-W3 + F1-F10, 2026-12-23, RELEASED as v1.0.52) - older block
Order: AI Hub work order (approved in advance by Tj): build the wishes and the fix list, test, release.
Started from `claude/integration-20261222` 490a179 (= v1.0.51 + HANDOFF commit = `main`). Work branch: `claude/tikhub-aihub-review-0ssgd9`.
Release path: work branch -> `claude/integration-20261222` (fast-forward) -> `main` (fast-forward, push); CI tags and releases v1.0.<run number> (> 51).
Build here: AI Hub MVN1 relay, `printf 'sdk.dir=/opt/android-sdk\n' > local.properties`, `./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
RELEASED: v1.0.52 (tag on 35cbb29, Actions run 51216780121, 4th attempt: attempts 1-3 failed only because Maven Central answered 429 to
Robolectric's Android image download on GitHub's machine; if that happens again, wait ~10 min and re-run the failed job, the code is fine).
NEXT: Tj presses ⚙ Update on BOTH devices, does the device check below and sends the logs. Nothing else is open.
The bug behind W3: the automatic fresh look at the end of Browse "All" never ran: each /feed answer said "busy" (the ask itself starts the
phone's search) and the tablet looked only when the phone was not busy.
- [x] F1 phone: `/feed?...&look=1` (from > 0): add-only fresh look (TikTokBridge.browseLook / feedLook / lookAllowed / lookWhy); answer has "at".
      No page load while unseen lives are held, or during a check, sign-in, 403/429 pause, or with a full list (4000).
- [x] F2 tablet: PlayerActivity.lookDelay / lookAgainSoon / startLook / moreTapped; BrowseView.nearBottom, onBottom, onMoreTap. Every 90 s at
      the end of All, three empty looks stop it until Tj scrolls there or taps More lives. Older phone: lookUnsupported (⟳ as before).
- [x] F3 stills: a card without an address no longer blocks its creator for 10 min; browse.json keeps no "tf".
- [x] F4 phone: webcast settings are copied from regional hosts too (TikTokBridge.isWebcastModel). If chat send gets worse on the US account, undo it.
- [x] F5 stills cache freed when memory is critical (PlayerActivity.dropStills).
- [x] F6 LiveThumbDecoder: source columns worked out once. F7 Model: no array per live and sort, no second hash. (Gain not measured.)
- [x] F8 swiping past the last live: phone's list, then /related (once a minute), then a look, then live 1 with a toast (nextSwipeSource / swipeDry).
- [x] F9 LIVE feed asks 5 ahead (was 3), and a delayed ask is dropped when the page already came (wantAhead).
- [x] F10 Round22Test, Round22ScreenTest (a stand-in phone over HTTP that always says "busy"), README.
**F1, F2, F4 and F8 are NOT TESTED ON A DEVICE and not against TikTok.** Unknown: how many new lives one look brings.
Device check (update BOTH devices first): 1. Browse All, scroll to the end, wait: "Looking again for fresh lives…", then cards or a message.
2. Tap one of the last cards and swipe past the end: no jump to the first live without the toast. 3. Send one chat message.
4. After a long session read (⚙ Show log): tablet `dry feed: look gave N lives`, `swiping: fresh look gave`, `browse rebuilds: ...`, `live stills: ...`;
phone `fresh look from`, `feed chains:`, `browse All: N replays`.
W3 left for later, each needs that phone log first: signed feed repeats, rotating LIVE channels, refill from search, smaller "still looking"
request, endless topics. MAX_KEPT (2000) stays until `browse rebuilds` shows under ~50 ms on the tablet.
Tuning knobs: PlayerActivity.DRY_LOOK_MS (90 s), MAX_EMPTY_LOOKS (3), TAP_LOOK_MS (15 s), RELATED_SWIPE_MS (60 s).

## ROUND 21 (speed profile built after all, 2026-12-22, RELEASED as v1.0.51) - older block
Tj (16:12Z): "What are the risks of adding the speed profile to linkmeter and launcher And tiklive? If it is very low risk, build the best
speed profile which works on install". So the small gain (round 20: nothing beyond noise on emulators) no longer decides, the risk does.
Work branch: `claude/speed-profile-r21` from `claude/integration-20261222` (the newest line, = main + HANDOFF commits).
BUILT: `gradle/speed-profile.gradle` + `tools/SpeedProfile.java` (every release build carries a profile of the whole app, no library);
Android 16/17 (phone) compiles from it during the install; tablet (Android 10): `SpeedUp` compiles the app right after an update
(UpdateReceiver, MY_PACKAGE_REPLACED) and ends that process only when nothing used it; a first install compiles 4 s after the player first opens;
the app's own Update button hands the new version's profile to the installer (`Updater.addProfile`, TikLive.dm), so from the version
after this one the tablet compiles during the install too. An installer that refuses the .dm: the next press goes without it.
Files: app/build.gradle, UpdateReceiver, Updater, SpeedUp, MainActivity, PlayerActivity (one line in the log), SpeedUpTest, build.yml (check).
TESTED (Actions run 51109122945, branch claude/profile-lab3, release build installed over v1.0.49): Android 10: compiled 2 s after the install (5118 KB,
903 ms), process ended, next start uses it; app opened at once: compiled while it ran and stayed open. Android 17: compiled during the install (4308 KB),
helper path unchanged. No crash. Fresh review: nothing High or Medium; its two small remarks are done (a refused .dm no longer blocks the next press for
2 minutes; the sentence above on first installs).
RELEASED: v1.0.51 (Actions run 51120024410, commit 252ba5c, main); its APK checked: profile of the whole app OK, same signing certificate as v1.0.49.
NOT TRIED ON A DEVICE. NEXT: nothing. Start the next round from `main`. Lab branch `claude/profile-lab3` is closed (same tree as the base).

## ROUND 20 (speed profile, 2026-12-22) - nothing to build (replaced by round 21)
Tj: "Make the best profile possible for all of my apps. If the profile can be made to make any app faster, build it. And they should do the profile on install so they run as fast as possible immediately after installing".
Measured on Android 10 and 17 emulators (v1.0.49, not compiled against compiled whole, 12 runs each): start 411 / 408 ms and
362 / 368 ms, a 25 s random walk through the app 1692 / 1656 ms of processor time (same-walk difference -191 to +45): noise.
(Round 21 builds it anyway, on Tj's word.) How it is done where it helps: tools/SpeedProfile.java and SpeedUp in tjshea90/Portfolio.

## ROUND 19 (AI Hub order "Linkmeter": phone battery audit, 2026-12-22) - older block
Result: **no TikLive change to build, nothing released.** Every item of the merged report (W1-W3, F1-F8) is in
tjshea90/LinkMeter; its W/F numbers are not TikLive's. Nothing left to do here.
Checked here: the helper starts asleep (HelperService.onCreate, `asleep = true`, no tick); the harvest holds the CPU only per ask and
stops after 10 min (HelperService.harvestLoop); the tablet's chat loop asks at most once a second (PlayerActivity.chatWait);
the share watch is held 25 s by the phone and backs off on errors (waitShare / startShareWatch). No LinkMeter-style tight loop.
Branches: `claude/integration-20261222` = main (6a573fa) + the one commit of `claude/aihub-access-check-sawwfh` (HANDOFF only).
It is the newest line; start the next round from it. `main` was not touched. The backup tags could not be pushed (git server 403);
they would be 6a573fa (main) and d45cbc5 (sawwfh), and both branches are unchanged.
Release (when there is something to release): fast-forward `main` to the work branch, CI releases v1.0.<run number> (> 49).

## ROUND 18 (AI Hub merged report: W1-W3 + F1-F11, 2026-12-21) - older block
Order: AI Hub work order (approved in advance by Tj): build the wishes and F1-F11, build + tests, release.
Started from `claude/funny-wright-6hr5mm` d0ec3f9 (= v1.0.48 + HANDOFF commit). Work branch: `claude/aihub-access-check-sawwfh` (merged by fast-forward; later work: new commits there or on funny-wright, then the same fast-forwards).
Release: merge the work branch into `claude/funny-wright-6hr5mm` (fast-forward), then `git checkout main && git merge --ff-only
claude/funny-wright-6hr5mm && git push origin main`; CI releases v1.0.<run number> (> 48).
Build here: run the AI Hub MVN1 relay script, `printf 'sdk.dir=/opt/android-sdk\n' > local.properties`, then
`./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
Wishes: W1 battery/CPU audit (F1, F2); W2 many lives (F3 phone total on the count line, F4 rebuild-time log);
W3 live-frame thumbnails (F5 cover-field probe, F6 Room.tf smallest H.264 FLV, F7 FlvKeyframe, F8 LiveThumbDecoder,
F9 LiveStills + LiveThumbLoader + Settings toggle, F10 PixelCopy of the watched live).
Status ([x] = built and pushed):
- [x] F1 phone: an unfinished sign-in page closes itself 10 min + 2 s later when the helper is asleep/off
      (TikTokBridge.signInExpiry / shouldCloseExpiredSignIn); MainActivity.onStart closes it when asleep too.
- [x] F2 phone: harvest "wait" passes sleep the full gap without the wake lock (HelperService.harvestLoop pageBusy).
- [x] F3 tablet: count line "· N on the phone" (BrowseView.setPhoneTotal / infoText 9-arg; reset on topic change).
- [x] F4 tablet: "browse rebuilds: N, slowest X ms at Y lives" on hide/release (BrowseView.rebuildLine).
- [x] F5 phone: bridge.js roomKeys adds "pics: ..." field names; Room.coverIsAvatar; /diag "covers (live still / avatar / none)".
- [x] F6 Room.tf + thumbStream/thumbSource (smallest H.264 FLV; sent as "tf" only when not among the sent streams).
- [x] F7 FlvKeyframe.java (pure Java; stops at the first IDR; 160 KB / 2.5 s caps; SPS size parse).
- [x] F8 LiveThumbDecoder.java (software AVC first, one codec per frame, released at once; 3 failures = off for the run).
- [x] F9 LiveStills.java (3 MB LRU, fresh 180 s, shown 20 min) + LiveThumbLoader.java (2 threads, queue 24, 60/min bucket,
      10-min failure memo) + BrowseView (stills only after the grid stops; cancelQueued on scroll; pause on hide) +
      Prefs.liveStills (default on) + Settings checkbox in BROWSE AND CHAT.
- [x] F10 PlayerActivity.copyStill: PixelCopy 1.5 s after the first frame -> BrowseView.keepStill (black frames dropped).
- [x] F11 Round18Test (20) + Round18ScreenTest (3). Local: 327 tests green, assembleRelease OK, APK 1,452,316 bytes
      (v1.0.48 build here: 1,435,428).
- [x] RELEASED: merged (fast-forward) into claude/funny-wright-6hr5mm, main fast-forwarded to 8d286c5; CI run 49 built, tested and released **v1.0.49** (tag v1.0.49 on 8d286c5, APK on the releases page).
Next step: Tj presses ⚙ Update on BOTH devices (the phone sends "tf" and has F1/F2/F5; the tablet has the rest).
NOT TESTED ON A DEVICE OR AGAINST TIKTOK (no emulator or phone here). Log lines to read after a Browse session:
tablet `live stills: decoder <name> (software|hardware)`, `live stills: ok N (avg A KB, net X ms, decode Y ms), skipped: ...`,
`live stills: off for this run after 3 decoder failures (...)`, `live still from the player failed: ...`,
`browse rebuilds: N, slowest X ms at Y lives`; phone /diag `covers (live still / avatar / none)`, `room fields ... pics: ...`,
`sign-in page closed: nobody finished the sign-in`.
Tuning knobs: FlvKeyframe.DEFAULT_MAX_BYTES (160 KB) / DEFAULT_MAX_MS (2.5 s), Room.THUMB_MAX_SIDE (720),
LiveThumbLoader Bucket(12, 1000 ms) / FAIL_MS (10 min) / CONNECT_MS, READ_MS, LiveStills.FRESH_MS (180 s) / SHOW_MS (20 min) /
MAX_BYTES (3 MB). If "skipped: no tf" dominates, the phone is not updated (or has only HLS lives: HLS stills = R8-14, later).
W2 remainders (need a phone /diag after a long Browse session first): R1-08..R1-11 feed transport / count probe / search
fan-out, MAX_KEPT raise only if `browse rebuilds` stays under ~50 ms at 2000 lives.
Nothing in round 18 was run on a device or against TikTok.

## ROUND 17 (battery audit v1.0.47, 2026-12-21) - older block
Source: Tj asked for every ACCURATE finding of the battery audit reports (TikLive B1-B10, the external TL-1..TL-10, the adjudications)
that costs no speed or feature. Work branch: `claude/funny-wright-6hr5mm` (from 51e8dfe = v1.0.47). RELEASED at Tj's word (2026-12-21, "release TikLive too"): `main` was
fast-forwarded to this work branch (plain `git merge --ff-only`, nothing else on main); CI run 48 built, tested and released **v1.0.48** (APK on the
GitHub releases page; main = ec24757). Later work: new commits on the work branch, then the same fast-forward when Tj asks (`git checkout main && git merge --ff-only
claude/funny-wright-6hr5mm && git push origin main`). Both devices need the update: the phone gets TL-10 and TL-2, the tablet gets B4 and B10d.
Build here: `printf 'sdk.dir=/opt/android-sdk\n' > local.properties` (git ignores it), then `./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
Built (all on the work branch):
- [x] TL-10 phone: the 2-minute CPU hold after /update ends when the update thread ends (Updater.askFromHelper(ctx, done),
      HelperService.updateEnded, updateDoneAt); an update that finished before the hold began takes no hold at all.
- [x] TL-2 phone: bridge.js stops its WebSocket tick (wsUntick) when the last webcast/im socket closes; a later socket re-arms it (ws.live).
- [x] B4 tablet: 3 heavy dropped-frame reports (>=30 frames each) within 60 s step the live down to the next smaller source, as stalls do
      (PlayerActivity.dropsCallForStepDown / noteDrops); no smaller stream: only a log line. This live only.
- [x] B10d tablet: the chat state label is written only when its text changed (PlayerActivity.setChatState).
- [x] Tests: Round17BatteryTest (dropsCallForStepDown, holdForUpdate).
Left out on purpose (not without Tj or a device check):
- B1 (chat wake lock across the long-poll wait): could drop chat lines when the CPU sleeps; needs a measured, device-gated experiment.
- B2 (stop the Browse harvest earlier): already bounded (60 s per ask, 10 min cap, 4 empty rounds stop, back-off to 30 s).
- B3 (parse the page JSON once, dedupe in JS): cannot be checked against TikTok here; a risk of losing lives.
- B5 (forward buffer / resolution cap), B6 (smaller avatars): stall risk and a visible quality loss.
- B7 (Browse rebuild debounce): merges are already batched (redraw=false) and addAll needs the grid at once; the saving is tiny.
- TL-1 (web.onPause), TL-5 (thread pool), TL-3b (seek to live edge), TL-9 (HttpResponseCache; the relay sends no-store): do not do.
- TL-3a (watchdog while paused): not real, the only pauses (audio focus / noisy) already remove the watchdog.
- TL-7 (LoadControl only for the first player): false, a new player is built per post. The replay cap is Tj's call.
- Tj's calls: TL-4 (60 s keep-screen), TL-6 (chat gap), TL-7 replay cap, 720p -> 480p default.
Device checks for Tj after a release (nothing ran on a device): log line `heavy frame drops (3 reports in 60 s) ... stepped down` on a
weak-decoder live; the phone's `update asked by the tablet: ...` line, and the phone sleeping soon after an update that found nothing.

## ROUND 16 (AI Hub merged report: W1-W7 + F1-F18, 2026-12-21) - older block
Order: the AI Hub work order (approved in advance by Tj): build every F-item and wish, build + tests, release.
Started from claude/tiklive-round15-discovery f426bda (= v1.0.46 = main). Work branch: `claude/tikhub-aihub-review-tmk8eg`.
Release: merge the work branch into `claude/tiklive-round15-discovery`, then fast-forward `main` to it (CI releases only
on main pushes; the version is v1.0.<run number>, must be > 46).
Build here: run the AI Hub MVN1 relay script (in the order text; writes ~/.aihub and ~/.gradle/init.d), put
`sdk.dir=/opt/android-sdk` in local.properties (not committed), then `./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
Baseline on f426bda: green (3 min).
Status (one line per item, [x] = built and pushed):
- [x] F1 unnamed FLV: lookup first when a live has only unnamed FLVs (PlayerActivity.shouldLookUpFirst), dead FLV
      addresses remembered (Room.markDeadFlv, 128 max) and left out; step-down skips unnamed FLVs (lowerSource)
- [x] F2 /taste latch heals when the phone reports health (tasteHealNow), older-phone toast + log, testPhone version line
- [x] F3 noteOpen firstPair  - [x] F4 Model.save(DIM) locally, newest named kept  - [x] F8 a/b explore hash, int[] slots
- [x] F14 popularity term (Model.POP 0.12), b:2k+ seed dropped  - [x] F17 a/b/e (tap-to-frame line, previous-source counters, /ping examples)
- [x] F5 follow (TikTokBridge FOLLOW_GAP_MS 120 s, unreadableAgain; tablet retries once after the gap; ★/✕ checked in turn)  - [x] F6 a-d
- - [x] F7 blend once per opening (PlayerActivity blendW/blendNeedsDraw)  - [x] F8 c  - [x] F10 searches teach (teachSearch, Prefs searchWords)
- [x] F11 ♀ guess + TikTok gender on once (Prefs.round16WomenOnce), gender + top-viewers log line  - [x] R3-04 clear during upload
- [x] F9 Settings Learned line (modelLine), testPhone takes-the-model + version lines, codec in streamLine
- [x] F12 picks words (Reco.pickWordList: model words, newest searches, women/girls with ♀ first)
- [x] F13 POST /marks (HelperService.marks, Prefs.marksBody/parseMarks, TikTokBridge.PHONE_MARKS in sortForYou + catalog)
- [x] F15 ♀ Women topic (Topics.WOMEN; phone matchFeed also takes gender 2 / name guess / ♀ marks)
- [x] F16 chain replays off after 3 status-0 (Discover.Chain.replayStatus), bridge.js __tlGet retries once with fetch
- [x] F17 c (isSearch ignores /suggest), d (/diag model line), e (phone screen line), g (feed chains line per fresh list)
- [x] F18 tests (Round16Test 26, Round16ScreenTest 4) + comments (Reco 9.1 % floor, CoverLoader cache note)
- [x] local: 299 tests green, assembleRelease OK, APK 1,434,104 bytes (v1.0.46: 1,421,716)
- [x] merged (fast-forward) into claude/tiklive-round15-discovery; main fast-forwarded to the "Round 16: release" commit;
      CI on main builds, tests and releases v1.0.<run number> (see GitHub releases; must be > 46).
Next step: Tj presses ⚙ Update on BOTH devices (the phone must be updated too: /marks, /ping examples, feed-replay
changes and the Women topic's feed matching live on the phone). Then read these log lines (nothing was tested on a device):
tablet `only unnamed FLVs for @x: asking the phone for the full list first`, `play: tap to frame N ms, ...`,
`previous source had N stalls`, `the phone now reports its feed health: trying ...`, `the phone runs TikLive N, this
tablet M`, `search 'x' taught: ...`, `picks search words: ...`, `marks sent to the phone`, `TikTok's gender on the grid's
lives: ♀ N, ♂ M of T; top viewers: ...`, `follow on favorite @x: spaced by the phone, again in N s`;
phone `feed repeat via fetch (channel N): status S`, `feed chain N: replays off after 3 with no answer`, `feed chains: ...`,
`follow @x: answer was empty, the button now says ...`, `marks from the tablet: N creators`, per-word `api 'girls': ...`.
Tuning knobs if the log says so: TikTokBridge.FOLLOW_GAP_MS (120 s), Model.POP (0.12), Discover.CHAIN_ZERO_STOP (3),
Room.DEAD_FLV_MAX (128), Reco.WOMEN_WORDS, Topics.words(WOMEN).
Left out on purpose (see the merged report's section 6): channel-86 promotion, deep-page cap, signed lookups during the
check pause, chat start timing, HLS offset, new toolbar/menu controls, msToken/frontierSign replays.
Nothing in round 16 was run on a device or against TikTok.

## ROUND 15 (discovery + recommendations, from two studies, 2026-12-20) - resume here
Tj's ask (verbatim): "For my tiklive app and repo, thoroughly read the attached and update the tiklive app with all good
findings. When finished, audit the new code for bugs and efficiency of code and battery efficiency".
Studies (in the project's shared files, tiklive/): `TIKLIVE_DISCOVERY_RECS_STUDY_2026-12-20.md` (S1, items R1-R8) and
`TIKLIVE_DISCOVERY_RECS_SUPPLEMENT_2026-12-20.md` (N1-N11, corrections C1-C9, merged build order in its section 3). Both read
main a95cb51 (v1.0.38); the code had not moved since (only docs). Every TikTok address/parameter/channel in them is UNPROVEN:
everything built here fails safe (guarded, logged, falls back to the old behaviour).
Work branch: `claude/tiklive-round15-discovery` (from main ebdea8c). Release = fast-forward `main` to the release commit.
Local checks (no Android SDK here): `/home/claude/tlcheck/check.sh` (javac of main + tests, API-35 and minSdk checks) and
`/home/claude/tlcheck/runtests.sh` (plain JUnit). If the container is new, rebuild that harness (a subagent built it in
~45 min: android-all 15 from Maven Central, media3 1.5.1 from raw.githubusercontent sources, androidx stubs) or rely on CI:
`gh api -X POST repos/tjshea90/TikLive/actions/workflows/build.yml/dispatches -f ref=<branch>` (unit tests + APK, no release).
Plan (merged order): A measure -> B find more -> C rank better -> D detect and switch -> audit. Status:
- [x] A (measure, no behaviour change): phone logs/stores feed parameter VALUES per channel (allow-list, never tokens),
      rooms/new/followed per feed answer per channel, channel switches (C4 evidence), popularity order of each fresh page
      (N3), search answers (http, rooms, status_code), the watch page socket's message kinds (N6), one room's field names
      + tag fields per answer kind (N11), For You page readings (N10); all in a "discovery (round 15)" block at the END of
      the phone's /diag (and the phone's Show log). Room.tag parsed (guarded names). Tablet: per-source looks/good watches
      (skip-above, C1/C2; Events.Sources, Prefs srcStats) and an event file taste-events.tsv (N8); its summary is in the
      tablet's Show log. Files: Discover.java, Events.java (new), bridge.js, TikTokBridge, Room, HelperService (/diag),
      MainActivity (log), PlayerActivity, Prefs; tests Round15MeasureTest.
- [x] A released by the "Round 15 A: release" commit on main = v1.0.41 (CI run 41).
- [x] B-D BUILT on the work branch by the first session (3b0ca04 "B-D (in progress)" + fc83a34 tests): feed chains by channel
      (N2/C4), search calls (R5/N11), related lives (R4), co-hosts (N6), catalog (N5), /picks, learned model + phone ranking
      (N8/N1: /taste, sort 3), feed health (R2/N3/C3), modes with memory (N9) and blend/interleave (R3/C1/C2).
      Files: TikTokBridge, HelperService, bridge.js, Discover, Events, Model (new), Catalog (new), Reco, Taste, BrowseView,
      PlayerActivity, PhoneLink, Prefs, Room, Pairing; tests Round15FindRankTest, Round15AuditTest.
- [x] First audit's fixes, part 1 (a200110) and part 2 (44683a5). CI branch build run 43 on 44683a5 GREEN.
      The first session's audit findings LIST was never pushed (only its fixes), so it is unknown whether any finding was left open.
- [x] Second independent review (2026-12-21, another Claude session after the first was cut off): reports in
      docs/round15-review2/ (phone, logic, tablet). Fixed (63176d3 + the next commit): T1 ◉ kept when /picks merges followed
      lives (BrowseView.mergePicks replace=false), T6 /picks failure falls back to the topic search, T2/T3/logic M1 only the
      TAPPED card teaches a strong no and counts for the source comparison (All + For you, not pinned; PlayerActivity
      tappedKey/watchChosen/watchSrcCount), phone M1 For you without a trained model shows the fresh page first, logic M2
      popularity order from the main channel's answer order (TikTokBridge mainRho), phone M2 a 403 on an extra chain or the
      guessed search stops that call only (shared pause on 429 / main channel; bridge.js __tlMine), phone M3 unanswered search
      batches count + the walk gets the time left, T5 /taste not turned off after passing failures once accepted, T7 mode line
      in the grid's order, T9 grid keeps its pixel offset, logic L2 example decay unbiased, phone L4 catalog not rewritten at
      start. Tests: Round15Review2Test. LEFT OPEN (low, see the reports): T4, T8 (main-thread sort cost on the Go tablet,
      unmeasured), logic L1/L3-L9, phone L1-L3, L5-L7 (N3 response lift, ch 42 as ◉, ch 87 as ✦ not built: unproven channels).
- [x] CI branch build run 45 GREEN on e0de78c (unit tests incl. Round15Review2Test, APK, package + key check).
- [x] Released by the "Round 15: release" commit, fast-forwarded to main (version = v1.0.<that main run's number>; see GitHub releases).
Next step: Tj updates both devices (⚙ Update) and does the device checks below; then the left-open lows above. Resume: `git checkout claude/tiklive-round15-discovery`;
branch build `gh api -X POST repos/tjshea90/TikLive/actions/workflows/build.yml/dispatches -f ref=claude/tiklive-round15-discovery`.
Release: an empty or HANDOFF commit "Round 15: release (...)" on the branch, then `git push origin HEAD:main` (fast-forward only).
Device checks after the update (nothing here ran on a device): Browse For you keeps the ◉ lives after a minute; log lines
`feed check: popularity order`, `feed chain <ch>: stopped` (http 403 on an extra channel should NOT start the phone's pause),
`search calls (topic)`, `taste sent to the phone`, `learned picks:`.

## ROUND 14 (AI Hub merged report: W1-W6 + F1-F30, 2026-12-20) - resume here
- RELEASED v1.0.38 (CI run 38 green: unit tests, APK, package + key check) from 9002263 = claude/tiklive-round13 = main.
  Next: Tj updates both devices (⚙ Update) and does the device checks below. Nothing was run on a device or against TikTok.
Started from claude/tiklive-round13 d552a17 (v1.0.36 + 2). Work branch: claude/aihub-access-check-0nkbvg (same commit).
Release: merge the work branch into claude/tiklive-round13, then fast-forward main to it (CI releases only on main pushes).
Build here: `python3 ~/.aihub/maven/mvnproxy.py ensure` (relay script: see the AI Hub order), `local.properties` with
`sdk.dir=/opt/android-sdk` (not committed), then `./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
Fix list is in the order text (F1-F30); status per item below, one commit per group (A F1-F12, B F13-F20, C F21, D F22-F28, E F29-F30).
- [x] A (F1-F12, 199 tests green)  - [x] B (F13-F20)  - [x] C (F21)  - [x] D (F22-F28)  - [x] E (F29-F30)  - [x] tests green locally
      (215 tests, assembleRelease OK, APK 1,364,036 bytes = +13 KB)  - [x] merged into claude/tiklive-round13 and released by fast-forwarding main ("Round 14: release")
ALL items built; NOTHING was run on a device or against TikTok. Built (short):
- Close: ✕ on Browse, Back out of the app and HOLD ✕ (live/profile/post) all go through exitApp(): finishAndRemoveTask()
  (Recents card goes), /sleep?now=1 tried at 0/2.5/8 s only while TikLive stays closed, a /wake in flight is cancelled.
  One-time toast: "✕ goes to Browse. Hold ✕ (or tap ✕ in Browse) to close TikLive." (Prefs closeHintShown).
- Phone rest: every tablet request carries o=<opening id> (PhoneLink.openId, new per onStart); /sleep stores it; a late work
  request / share watch of that opening gets "this opening of TikLive is closed" and wakes nothing (not /follow /say /loginqr).
  /watch is treated like /chat after /sleep. When the last work (request or harvest ask) ends while asleep, the page closes
  and the lists are trimmed (finishSleepIfIdle). /update holds the CPU only for "checking". 30 s write guard on answers >16 KB.
- Lists: favorites check n=40 + phone's "checked" list (own thread); a live favorite kept when room/info refuses (liveIsEnough);
  For You read retried in ~1 min after a failure; PICK_KEEP 15 min; feedinfo tolerates 2 misses and restarts on return.
- Speed: phone hands over unseen lives at once (partial pages), stops waiting on a finished feed after 2 still asks; next page
  asked 12 cards ahead; covers of the next 2 rows prefetched (not in a fling, queue half free); keep-alive for covers;
  Content-Length checks; 408/429 retried; dry-end look every 90 s ADDS to the grid; grid asks on when the phone found more;
  grid capped at 2000 lives; swiping past a Browse "All" pick goes on from the phone's RAM (/feed ...&ram=1).
- Learning: ⚙ "Order the rest of For you by what TikLive learned" (default on): Taste order below ◉/✦ and ✧ learned searches
  in account mode too; quick skips (<5 s, unknown creator) teach nothing; gta/cod/nba/... and "music" are words now;
  ⊘ Not interested (long-press menu): hides the creator (Prefs hidden, max 500) and its words cost 3 points (Prefs tasteNo,
  max 100); ⚙ shows "Learned: N creators · words" and "Hidden creators: N · Show them again"; topic chips ordered by use
  (Prefs topicUse; tap +1, a topic's live watched 20 s +3); Clear learning clears words, dislikes, topic use, ✧ picks.
Log lines to read after Tj uses it: `closed with ✕|Back|held ✕: task removed`, `phone told to rest (try N)`, phone
`work ended after the helper went to rest: its page is closed`, phone answers "this opening of TikLive is closed",
`favorites live: N of 40 asked, M answered`, `api-live @x: live, room/info gave no details`, `browse page from=N: M lives in X ms`,
`browse covers: N loaded, M refused`, `dry feed: fresh look gave N lives, grid now M`, `learned picks: N lives for p:...`,
`not interested: @x`, `chat send ... page's webcast host ...`, `an answer to the tablet stalled for 30 s`.
Device checks for Tj: ✕ on Browse -> Recents has no TikLive card, phone log says asleep; hold ✕ on a live closes; swipe past the
last Browse card keeps going; long-press a card -> ⊘ Not interested; ⚙ shows learned words.

## ROUND 13b (Tj: about half the lives failed, "TikTok didn't send", "container" errors, "reconnecting", 2026-12-20) - resume here
- Released as v1.0.36 (commit 35d468b, CI run 36 green). Branch claude/tiklive-round13. NOT yet checked on the devices.
- Root cause, from Tj's two logs: (1) TikTok now refuses stream details to signed-out lookups (webcast room/info status_code
  4003110; api-live status 2 with no streams), and the live page's first room (SIGI_STATE) comes before room/enter brings
  the streams. (2) Streams whose codec TikTok doesn't name ("360p FLV", "main FLV") are H.265; Media3's FLV reader plays
  H.264 only, so they fail with ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED. Named "720p h264 FLV" opened in about a second.
- Fix: phone /room asks signed first (TikTokBridge.lookupSigned, inside the open page, only when a page is ready; api-live
  for @, then webcast room/info for the room id when it gave no streams), then the plain lookup, then the live page, which
  now waits up to 5 s more for a room with streams. Room reads hevcStreamData (H.265), VCodec names and URL hints; named
  H.264 streams go before unnamed ones; after an unnamed FLV fails once this run, unnamed FLVs are tried last (their HLS
  keeps its place). The tablet logs why a stream failed and sniffs the first 4 KB of a failed FLV (max 3 a run).
- Review (separate, docs/ROUND13_PLAN.md): H1 test, M1-M5 and L1-L4 fixed; L5, L6, L8 left (minor).
- Log lines to read on the devices: phone "signed lookup @x: http 200, status 2, N streams"; tablet "an FLV of unnamed
  codec failed to open", "stream ... answered ...: FLV, video codec 12 (H.265)", phone "live page @x: the room came
  without streams".
- Left behind: the probe branch claude/tiklive-probe still exists on GitHub (deleting it was refused from here).

## ROUND 13 (Tj: use his TikTok account for Browse, learned picks only as a backup, 2026-12-20) - resume here
Plan, evidence, review and verdicts: `docs/ROUND13_PLAN.md`. Branch `claude/tiklive-round13` from main 2ad954e (v1.0.28),
released by fast-forwarding main ("Round 13: release"). Done by the tj outlook account's thread. Signing key/package unchanged.
- [x] Phone: account check (page app-context user + passport/web/account/info; in/expired/out/unknown, @name in /ping and
      /feed), /foryoupage (tiktok.com/foryou signed in, item_list authors with roomId, plain room lookups, pick=2, 10-min cache,
      force=1, gives the page up to a live's chat or /watch, LIVE page reopened after), /watch (keeps the playing creator's live
      page open, signed in, video off), Room.pick "pk", followed lives pick=1, "p:" backup topic (copies marked pick=3),
      /following?nopage=1, fresh-first TikTok order, phone screen + sign-in wording, account marks dropped on sign-out/in.
- [x] Tablet: Browse order switched to ✦ For you once; For you = account (◉ follows, ✦ For You page, TikTok's order) whenever
      the phone is signed in and fine; backup (Taste order + ✧ searches of learned words, favorites counted) only when not
      signed in / expired / check / empty; source line on top of Browse; ⚙ "Let TikTok learn what I watch" (on); account lines.
- [x] Round13Test (pure rules), independent review (H1, M1-M6, lows: all checked, fixed except two harmless lows), CI green.
- [x] Released v1.0.32 (Actions run 32 green) from 784a9fe on main. Next: Tj updates both devices (⚙ Update), signs in on the phone,
      and reads the log lines below. Nothing was run on a device or against TikTok.
Log lines to read after Tj uses it: `account:` (page / TikTok's account check), `browse source:`, `account picks:`,
`for you page: N videos read, M creators said live, K lives found`, `backup picks:`, `let TikTok learn: @x watching`,
`Browse order set to For you`. If `for you page` reads 0 videos every time, the FYP answer names differ (look at the phone's
"seen" list in /diag for recommend/item_list); if `account:` never says signed in while the cookie is there, the
app-context / passport names differ (Browse still uses the account: unknown counts as signed in).

## ROUND 12 (AI Hub merged report: W1-W6 + F1-F33, 2026-12-20) - resume here
Plan and rules: `docs/ROUND12_PLAN.md`. Work branch `claude/aihub-access-check-mvxn58` (from d6aaf96), merged into
`claude/tiklive-round11`; release = fast-forward `main` to it (CI releases only from main pushes).
- [x] A F1-F17  - [x] B F18-F20  - [x] C F21-F25  - [x] D F26-F30  - [x] E F31-F33  - [x] 165 tests green + assembleRelease locally
- [x] released: v1.0.28 (Actions run 28 green) from 86e21a1 on main = claude/tiklive-round11. Next: Tj installs both apps; read the log lines below.
Built (all NOT tested on a device or against TikTok): stale check flag cleared on every page load; check pause armed once per
check; passing a check (or the phone's new "I passed the check: go on now" button) also ends a 403/429 pause that a check came
with; check detection needs a visible element or a /captcha address ("check basis:" log); chat polls never replace a check page;
the owner's first profile / accounts page may open during a 403/429 pause (once per 20 s); feed "more" every 3 s, none during a
check, stops after 3 still asks; /say waits up to ~24 s for the live page, chat POST signed, chat-on prefetch waits 12 s on the
last live too; profile answered under another name kept; X-Requested-With hidden on the helper page (phone checkbox); Browse:
one apply path, all-hidden first page asks for more, no grid load while a profile is open; favorites lower-case; /profile
/videos /users /following need the key; post video audio focus; sleep trim after a late request; late API replies dropped;
failed photo clears the old one; 🔍 and ★ on the Browse bar; ★ on favorite cards, live favorites first past any filter;
order menu Most / Fewest / TikTok / For you; chat box hint (async /ping), "On the phone", draft per creator; profile retry
taps + cover counts; /following?favonly=1 (no page; failed lookups unknown) with the tablet rotating 40 favorites a minute;
signed-in note; profile fallbacks (api/user/detail, item_list); Taste.java "For you" (watch seconds, words; ⚙ clear);
dry-feed fresh look every 4 min max + "no more" note; "browse All: N replays (200:x 403:y)" log line.
Log lines to read after Tj uses it: `check basis:`, `the owner said the check is passed`, `profile page opened during a feed
pause`, `chat send (TikTok's chat request): … signed`, `chat send: the live page was not ready after`, `profile @x answered
as @y`, `user detail asked`, `posts asked after the page gave none`, `favorites live: N of 40 checked`, `browse All: … replays`,
`dry feed: fresh look`, `profile screen covers: N loaded, M refused`, `helper browser: X-Requested-With off`.
Next round if the log says so: replays mostly 403 -> sign __tlGet like __tlApi (R9-04); many covers refused -> covers via the
phone's /media relay; chat still refused while signed -> look at the answer text in `chat send`.

## ROUND 11 (speed, battery and sleep review of the whole app, 2026-12-19) - resume here
Tj's ask: "review the entire apps for speed and battery efficiency improvements and that they properly sleep when not in use";
"make sure nothing is wasteful on either the phone or tablet batteries". Decided by Tj: the phone's hotspot stays on when TikLive
closes with ✕; it rests only after the Launcher's "Back to custom" return with Pocket return on (Launcher asks LinkMeter to put the
phone to sleep: hotspot, Wi-Fi, airplane mode) or when Tj turns it off. TikLive never touches the hotspot (checked: no hotspot code
here; Launcher `PocketReturn.java`, Pocket return is off by default and switched in Launcher control). LinkMeter's half of the same
review is LinkMeter round 55 (its repo).
History: started by the tj Gmail account's session (two workers from main b5b7e17 = v1.0.22: `claude/tiklive-r11-phone`,
`claude/tiklive-r11-tablet`); it stopped before merging. Finished by the tj outlook account's session: both merged into
`claude/tiklive-round11` (nothing dropped; the worker branches are kept as they were), phone review + fixes, tablet plan finished.
Release = fast-forward `main` to the release commit (CI releases only from main). Signing key, package and keystore unchanged.
Docs: `docs/ROUND11_PHONE.md` (P1-P16, review F1-F10, phone battery estimate, phone checks), `docs/ROUND11_TABLET.md` (T1-T19,
self-review R1-R4, tablet battery estimate, tablet checks).
Checks here (no Android SDK; dl.google.com blocked): `/home/claude/tlcheck/check.sh` = javac of main + tests against Android 15
android-all (Maven Central) and media3 1.5.1 BUILT FROM SOURCE (github androidx/media tag 1.5.1) + small androidx.annotation /
webkit stubs; `/home/claude/tlcheck/runtests.sh` = plain JUnit (120 tests OK). Rebuild that folder if the container is new
(see the round 11 thread notes). CI (`build.yml`, dispatch on the branch) is the real build.
- [x] Phone: rest by default, only TikLive's own work wakes it, chat paced, one wake-lock call per 10 s, faster Browse paging/sort,
      idle page 2 min (P1-P16), review fixes F1-F5, F7-F10 (F6 left, harmless).
- [x] Tablet: chat paced, QR loop ends off screen, wake/sleep order, preload only when needed, covers decoded for their cell,
      kept list at once, player released after the next screen is drawn, idle watchdog/threads, decoder + dropped frames logged,
      no chat after "none live" (T1-T19, R1-R4).
- [x] Released v1.0.26 ("Round 11: release" 3f4f5c5 on main, CI run 50547662770 green: unit tests, APK, package + key check).
- [ ] Tj installs on BOTH devices (Update in ⚙ updates both) and
      checks the lists at the end of the two docs. Nothing was run on a device or against TikTok.


## ROUND 10 (Tj's 7 asks + the remote wake, 2026-12-19, released v1.0.22)
Branch `claude/tiklive-round10` (from main 0714520 = v1.0.17). Release = fast-forward `main` (CI releases only from main pushes).
No Android SDK in this container (dl.google.com 403): type-check with javac (`/home/claude/tlcheck/strict.sh`, android-all 34 + small
androidx stubs; rebuild them if the container is new) and let CI build. A branch build without release: `gh api -X POST
repos/tjshea90/TikLive/actions/workflows/build.yml/dispatches -f ref=<branch>`.
Docs of this round: `docs/ROUND10_DATA.md` (asks 2, 3, 5, 6: TikTok endpoints, what is proven/unproven), `docs/ROUND10_REVIEW_FIXES.md`
(the fresh review's 21 findings, verdicts and fixes). LinkMeter's half of the wake: LinkMeter repo `docs/TIKLIVE_WAKE.md` (round 54).
- [x] Ask 1 sign-in kept: cookies saved (`TikTokBridge.saveCookies`) when the page closes, the helper sleeps or stops, and before an
      update installs (phone only); CI step "Same package and signing key" refuses a build whose package, certificate SHA-256
      (B6C1E84F...0B0B02) or versionCode (must be above the newest release's) differs. allowBackup=false and the repo keystore unchanged.
- [x] Wake/sleep: phone `WakeReceiver` (exported, action com.tj.tiklive.action.WAKE_HELPER: starts a helper that is switched on;
      answers started/running/off/not-phone/not-allowed). Tablet: /wake tries 3 alone, then (when the 2nd fails) asks LinkMeter's tablet
      door (`LinkMeterLink`, content://com.tj.linkmeter.tiklive wake_start/wake_state) and keeps trying about 2.5 min; reads LinkMeter's
      words every 5 s, opens Android's Wi-Fi panel when LinkMeter says the tablet's Wi-Fi is off; Browse reloads when the phone is back.
      `/sleep?now=1` rests at once.
- [x] X (ask 4): ✕ top right of a live, profile or post goes home (Browse); ✕ on Browse closes TikLive and sends /sleep?now=1. Back
      still steps back one screen.
- [x] Asks 2, 3, 5, 6 (data worker): see docs/ROUND10_DATA.md. [x] Review + fixes (docs/ROUND10_REVIEW_FIXES.md; L9/L11/L12 on the
      wake path fixed here: app context in the LinkMeter thread, LinkMeter asked from the 2nd failed /wake, null answer = "did not answer").
- [x] CI branch build green (run 21: unit tests, APK, package + key check). Released by the "Round 10: release" commit on main.
- [ ] Tj installs TikLive AND LinkMeter v0.2.321 on BOTH devices and tests (nothing was run on a device or against TikTok).
Device checks and log lines: the report in the task; logs `asked LinkMeter`, `LinkMeter:`, `phone back after LinkMeter's help`,
`wake from LinkMeter:` (phone), `closed with ✕`, `chat send`, `profile @`, `follow @`, `TikTok refused the phone`.

## ROUND 9 (AI Hub merged report, 2026-12-19) - resume here
Order: W1-W10 wishes + fix list F1-F35 (A F1-F22, B F23-F26, C F27-F29, D F30-F34, E F35).
Started from 0cbd877 (v1.0.15 + 1 commit, = claude/aihub-access-check-hf4t22 = main). Work branch: claude/aihub-access-check-2bhy6b.
Release: merge work branch into claude/aihub-access-check-hf4t22, then fast-forward main (CI releases only from main).
Build locally: Maven relay first (`python3 ~/.aihub/maven/mvnproxy.py ensure`), then `./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
- [x] A  - [x] B  - [x] C  - [x] D  - [x] E  - [x] tests green (81 unit/screen tests, sdk 29 + 34; one at 170 dpi, font 1.2)
- [x] released v1.0.17 (2bffea0 "Round 9: release", CI run 17 green; main = claude/aihub-access-check-hf4t22)
Next: Tj installs the new build on BOTH devices (new endpoints /loginqr, /feedinfo; /ping full=1; /feed total/busy/fresh/quick/kept;
/chat ep; /topic sort/force; /chatprobe video). Lock the helper to the tablet once (posting, update and the QR code need it).
Then send the phone log (phone: Show log) and the tablet log (⚙ Show log). Look for: `ws opened`, `ws frames N, chat M, dom K`,
`kept looking for lives: N asks, M more`, `topic X: N lives via`, `source done:`, `phone found at … (route)`, `phone woke`,
`stepped down`, `network link up`, `sign-in page:`, `QR`.

## Round 9 - built + tests green locally. NOT tested on a device or against TikTok (nothing here was run on the tablet or phone).
- **Wake/sleep (W4, W5, F1, F9-F11, F30, F31):** every open sends /wake (p=0 right after a list ask), reads `ok`, retries 0/3/8 s;
  /sleep tried twice. "Helper not running" said plainly (connection refused). A network link coming up (Wi-Fi/Bluetooth)
  wakes the phone and retries a Browse that could not reach it. Sleep closes the page and ends waiting work; bounded helper
  queue (16), 6 s header read; /update holds the wake lock 2 min. Settings PHONE block: state, memory/threads (/ping?full=1),
  resting time, battery-exemption warning, last wake error.
- **Topics (W8, F4-F8):** no more unrelated "newest lives"; hashtags match whole tags (or -s/-oftiktok/-lover…); 🐾 only pets;
  chat/gaming/asmr words cleaned; topic pages take only search answers (not LIVE-feed answers); search rooms count as live;
  first page waits for more than one search word; ⟳ clears the "search empty" latch; topic paging is a stable snapshot sorted
  most/fewest. Empty topic says why (sign-in hint).
- **Chat (W2, W9, F12, F14-F17):** bottom-anchored rows (8 / 15), newest always visible; WebSocket protobuf reader (primary) with the
  DOM reader as fallback, counters in the log; states with words (connecting, none, busy, sign-in, check, error, phone, n/a);
  long-press hides, tap shows; prefetch waits 12 s while chat starts; chat test with video (25 s) in Settings.
- **Sign-in (W3, W10, F18-F21):** login page is tiktok.com/login; in sign-in mode Google/Apple/Facebook pages may open (popups too,
  max 3), X-Requested-With removed where supported; Google refusal shown on the phone; Reload sign-in page; QR sign-in shown on the
  tablet (scan with the TikTok app on the phone), needs the Lock; chat draft kept until sent; 150-character cut by characters.
- **Browse (W1, F23-F28, F33, F34):** phone found on all routes at once (default route, Wi-Fi gateway, Wi-Fi Direct 192.168.49.1,
  last three good, tethers); phone keeps up to 2500 lives with 4 streams each (evicts oldest); covers on a 10 MB disk cache (covers
  only), decoded for the real cell width, ≤1 MP; while Browse "All" is open the phone keeps asking for more (every 3 s, 1 min per ask,
  3 min max) and the line says "still looking"; one reload when it stops (near the top only); quick first page from kept lives,
  fresh list 8 s later; the last list is kept on the tablet and shown with its age; "♀ first (♂ hidden)" is the default for new
  installs; a cleared mark stays cleared under auto ♀; up to 3 pages asked by themselves when one adds nothing visible; topic
  chips by viewers; opt-in name guess for "♀ first" (dim ♀?) with its agreement shown in Settings.
- **Video (W6, F13, F32):** a quality change fetches the full stream list first; 3 stalls in 45 s step down to a smaller picture
  (only logs when there is none: a choppy live is not skipped); audio focus; "Paused. Tap to resume."; Settings "Last live" line.
- **Small (F22, F26, F27, F35):** Updater keeps its commit time across restarts; share redirects never leave TikTok; share checks the
  helper switch; bridge replies only from tiktok.com; isFavorite without copies; Browse title 16 sp, fading edges, Next and ⚙ first;
  unused pruneAll removed.
- **Not built (owner/outside repo):** starting a STOPPED phone helper from the tablet (needs a LinkMeter action, outside this repo:
  Tj's say); signing key rotation (Tj's decision + a secret); VPN 100.64 candidate (not in LinkMeter's docs).

## ROUND 8 (done, released v1.0.15)
Order: W1-W10 wishes + fix list F1-F39 (groups A F1-F15, B F16-F22, C F23-F27, D F28-F36, E F37-F39).
Started from bcdc37e (= v1.0.14 = main = claude/aihub-access-check-hf4t22). Work branch: claude/aihub-tikhive-review-y4deri.
Release: merge work branch into claude/aihub-access-check-hf4t22, then fast-forward main (CI releases only from main).
Build locally works here: /opt/android-sdk exists; run the Maven relay first (~/.aihub/maven/mvnproxy.py ensure), then
`./gradlew --no-daemon testReleaseUnitTest assembleRelease`.
Progress (tick as committed): see git log "Round 8 group X" commits. Release commit: "Round 8: release" (no [no-release]).
Next: Tj tries it on both devices; send the tablet log (⚙ Show log) - look for `chat names:`, `first frame`, `feed params`, `phone woke`.
- [x] A  - [x] B  - [x] C  - [x] D  - [x] E  - [x] tests green (53 unit/screen tests, sdk 29 + 34)  - [x] released v1.0.15 (7ade27a, CI run 15 green)

## Round 8 (AI Hub merged report) - built + 53 unit/screen tests green locally (sdk 29 and 34). NOT tested on a device or against TikTok.
Both devices need the new build (new phone endpoints and fields: /openapp, /chat epoch+state, /say result, /ping signedIn+state,
/feed keep=1&sort=&quality=). Old tablets lose /diag, /update (they lack the key header).
- **Sign-in (W3, W10):** phone opens TikTok's email login with a phone browser name; Google/Apple/Facebook/X pages are blocked
  (`LoginGuard`) because Google refuses embedded pages ("browser may not be secure"). "Done signing in" saves cookies and says
  whether `sessionid` is there; Sign out clears cookies. While signing in (max 10 min) the tablet's list requests get "busy".
  Not tested against the real thing.
- **Chat (W2, W9):** overlay bottom-left (230 dp), sibling of the controls, grey state line (loading / waiting / none / busy /
  sign-in), coloured names, 2-line cap per message, 8 lines, tap for 15. Phone sends an epoch so the tablet resets. Reading
  starts 2.5 s after the live starts, backs off when quiet. Selectors are still guesses: with none found, the phone logs class
  names after 8 s (`chat names:`). /say returns sent / typed / no-box / not-signed-in. Not tested against the real thing.
- **Topics (W8, F6, F7, F30):** a topic never comes back empty: search pages, then LIVE-feed lives matching words, hashtags and
  emoji ("live"), then the newest LIVE lives ("live-nomatch"), each said under the count. Per-topic 3-minute search latch only
  after two search pages loaded empty. New topics Sports, ASMR, Cooking, Pets, Fitness; chips ordered by lives/viewers seen.
- **Browse (W1, F23-F28, F31):** All is sorted by the phone over its whole kept list (up to 1500, 30 min), with a short
  "Top now" warm-up; honest count line; filter menu (Mark all shown ♀, auto-♀ from TikTok's gender field when present, 2/3
  columns); 44 dp ♀ badge; @handle on cards.
- **Rest (W4, W5, F11, F16, F17):** the phone tick stops while asleep, caches are trimmed, its pool threads time out, the wake
  lock is held only during requests; only /wake cancels a pending /sleep; tablet onStop drops answers in flight. Helper off =
  fully stopped (shares refused too).
- **Video (W6, F22, F36):** catch-up uses HLS live offset (FLV: buffer), seeks only when seekable, an ended live moves on
  after 3 s, a phone outage is "try again" (not dead), headphones out pauses, stream modes Smooth / Normal / Low delay, first-frame
  time logged (`first frame N ms`) for tuning.
- **Links (W7, F35):** PhoneLink probes the gateway, last good address, 192.168.43.1 (hotspot), .42.1 (USB), .44.1 (Bluetooth
  tether) and IPv6; Test shows the route. VPN (100.64/10) tablets may /ping to pair, then need the lock. LinkMeter's ports are untouched.
- **Safety (F10, F12, F13):** bridge JS calls only from tiktok.com pages; requests with Origin / Sec-Fetch-Site are refused;
  /say /update /diag /chatprobe /openapp need the tablet key; lock offered once on the phone; shares validated before the helper
  starts, 15 s lookup cap; a second Update press does not throw away a waiting install.
- **Skipped (checked):** R1-06 pauseTimers (global, would freeze the working page); clearing covers 60 s after play (owner kept
  covers while playing; RUNNING_LOW trims instead); preferring sd/ld on Go when Best (owner chose Best); KEEP_MS 15 min (kept 30 so
  W1 keeps more lives).

## State (2026-12-19)
- Seventh round (see below) is the newest; then the sixth audit.
- Fifth audit (AI Hub order, built + unit tests green locally, released from main): see "Fifth audit" below. Newest = that.
- Newest: Browse revamp (topics, paging, fewest viewers) - see its section below. Untested on devices.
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

## Seventh round (Tj: "install everything I asked for", 2026-12-19) - built + 31 unit/screen tests green locally, NOT tested on devices
Built on top of the sixth audit's items. Needs both devices updated (the tablet's `/topic` and `/chat` need the new phone build).
- **Topics that find nothing (Tj: "Cats does not work"):** when TikTok's search gives a topic's first page nothing, the phone matches the
  LIVE feed's titles/names against the topic's words (whole words, `Topics.matches`) and the tablet says so under the count; for 5 minutes
  after that topics skip the search walk (`searchDead`). Empty answers carry a `why` (captcha / page error / "searched N of M pages").
- **More feeds:** built-in Gaming / Music / Dance, and a "＋" chip to type your own topic (up to 4, hold a chip to remove; ids `w:<words>`).
- **Chat (read-only overlay):** `bridge.js` reads chat lines from the creator's live page (selectors are guesses: TikTok's real DOM was never
  seen); phone `/chat?u=&since=` long-poll; tablet shows the last 8 lines over the video (Settings: "Show the live's chat"). If the page shows no
  chat the column stays hidden. Settings "Chat test (phone)" asks the phone to open the playing creator's page and reports what it found;
  with 0 lines the phone log has `chat lines on the live page: 0 [class names]` so the selectors can be fixed next round.
- **Sign-in and sending chat:** phone screen "Sign in to TikTok on this phone (optional)" opens TikTok's login page in the phone's page
  (hand sign-in; the tablet never signs in). Tablet Settings "Let me send chat" (off by default) adds a 💬 button; the phone types into the
  page's chat box (`__tlSay`, also a guess). Untested.
- **Pairing lock (opt-in):** tablet sends a random key (`X-TL-Key`); phone button "Lock the helper to my tablet" keeps the last key seen; a
  locked helper answers only `/ping` to other devices; 100.64/10 addresses are accepted only while locked. Default off: nothing changes.
- **Phone WebView:** one request owns the page at a time (`job` counter), stale loops end; sleeping phone prunes old lives; typed-topic pools
  capped at 8. **Tablet:** stale Browse requests are skipped, LIVE list restart reloads the grid, cover retries stop after 3 misses, ♀ badge
  on each card, Settings in labelled groups.
NOT done: automatic female detection (TikTok gives none), signing-key rotation, network-security-config, Bluetooth/VPN transport.

## Sixth audit (AI Hub order, 2026-12-19) - built + unit tests green locally (25), NOT tested on devices
Started from 77d696d (= v1.0.12 = `main` = `claude/browse-topics-2vsdym`), worked on `claude/aihub-access-check-hf4t22`,
released by fast-forwarding `main` and `claude/browse-topics-2vsdym` (CI releases only from main).
Kept (small, checked in the code): F1 Back from a live picked in Browse reopens the grid (`PlayerActivity.backAction`, tested),
Back from that grid leaves; F2 a topic whose first page came back empty is not reopened at start (`Prefs.topicWorked`);
F7 a fresh copy with no streams still updates the viewer count; F10 `deadUntil` pruned past 64 entries; F12 filter names
"Hide ♂ / ♀ only / Show all / ♀ first"; F14 "hidden by the filter" counts only live rooms; F15 a Browse reload keeps your place
(`BrowseView.replaceAll`); F16 "Chatting" chip is "Just chatting"; F17 phone off-switch/help text says the tablet cannot wake a
stopped helper; empty-topic message says what happened (wording only).
NOT done (needs a device, TikTok's real pages or Tj's say): F3 one-page-at-a-time on the phone, F4 phone `why` field, F5 topic
fallback from the LIVE feed, F6, F8 pairing lock, F9 phone prune while asleep, F11 cover retry limit, F13 badge, F18 settings
groups, F19 custom topics, F20 chat probe button; chat overlay, sign-in, signing-key rotation, network config, Bluetooth/VPN.
NEXT: Tj installs, checks Back, the filter names and the dead-topic start; sends the phone log (`/diag` "pools").

## Fifth audit (AI Hub order, 2026-12-19) - built + unit tests green locally, NOT tested on devices
Started from 635ff00 (= v1.0.11 = `main` = `claude/browse-topics-2vsdym`), worked on `claude/tiklive-ai-audit-jay4vl`,
released by fast-forwarding `main` (CI releases only from main) and `claude/browse-topics-2vsdym`. Owner answers: topics
GTA 6 / Cats / Chatting show 0 feeds (so no new topics), build chat+sign-in anyway, pairing token yes.
Kept: A1 `/sleep` `/wake` on their own thread (not lost when the 2-thread pool is shut down); A4 Browse buttons light fill on
black + "▼ Most viewers"/"▲ Fewest viewers"; A5 grid keeps the top card when a page arrives (by key); A6 Browse reloads after the app
returns if older than 60 s; A7 phone's 3 buttons shrink text (autosize 10-14 sp); A8 helper off closes the page box; A9 phone shows
"Allow background" while battery optimisation is on; A10 stale share (>10 min) not played after Home; A11 covers that can never load
(>300 KB, 4xx, not an image) are not re-fetched; A12 no `/wake` right after a list request (double page load); A13 an older `/wait`
long-poll answers at once; B1 Browse covers paused (not freed) while a live plays, freed on Stop/low memory; B2 up to 3 cover
threads (end when idle); B3 Browse retries 4 s / 8 s after a fast connect failure.
NOT done (and why): A2 (own pool for Browse) and A3 (one-page-at-a-time token on the phone) - they only help together and the
topic walk is the part that returns 0 feeds, which cannot be tested here; A14 (trim phone RAM) - no measured gain; B4 more topics -
topics return 0 feeds today; chat overlay, sign-in/chat and pairing token - need TikTok's real page and a device to try on
(the chat probe from the Browse revamp is still the only chat code); network config, Bluetooth/VPN, signing-key rotation.
NEXT: Tj installs, checks Browse buttons on the tablet at font 1.2, and sends the phone log for the topics (`/diag` "pools").

## Fourth audit (AI Hub order, 2026-12-18) - DONE, released (see git tags / Actions)
Owner answers: phone is Android 17 (no Shizuku), manual female/male marks yes, open on Browse yes.
Started from 48f15c1 (= `main` = `claude/tiklive-ai-audit-m6nzua`), worked on `claude/tikhub-audit-findings-aofn3o`,
released by fast-forwarding `main` (build.yml releases only from main) and the audit branch. Never force-push.
- A. Phone: wake lock only for /feed /search /room /update (2 min, was 10 for every request), paging clamped, no page
  loads while stopping, lookup deadlines (phone says "TikTok is slow" before the tablet's timeout: /room 35 s,
  search 40 s), idle page destroyed (not blanked) + check flag reset, TikTok page hidden when the phone screen stops.
- B. Tablet: no list work while stopped (onStart resumes), shares survive a process restart (seq in prefs, age <= 10
  min on the first answer), hold a favorite to remove it.
- C. Browse grid (`BrowseView`, `CoverLoader`): most viewers first, covers, ♀/♂ marks (`Prefs.mark`), filter chip,
  open on Browse (setting, default on). The ExoPlayer is made only when something plays (`playRoom`), released while
  the grid is open.
- D. `Updater` + `UpdateReceiver`: GitHub releases/latest redirect -> download -> PackageInstaller. Phone endpoint
  `/update`, phone version `pv` in `/wait`, tablet offers to update once per newer phone version, helper restarts after
  an update (MY_PACKAGE_REPLACED). Settings: Test the phone, Update.
- E. Tests: 13 unit tests + 4 Robolectric screen smoke tests (`ScreenSmokeTest`, test-only dependency).
NOT tested on the devices: Browse layout width (8 toolbar pills, estimated to fit 600 px), cover loading from TikTok's CDN,
the install flow, silent update on the phone, helper restart after an update, wake lock 2 min on a sleeping phone.
Deliberately NOT done: opSeq/"busy" (it would break feed paging after a profile fallback), /bye lease, 3-minute idle
(kept 5), tiktok-host check on lastFeedUrl, Shizuku (phone is Android 17), live chat, automatic gender, signing-key
rotation (key is public in the repo), pairing token.

## Tablet wakes and rests the phone helper (Tj, 2026-12-18) - released, NOT tested on devices
Tj: "the app on my tablet can start and stop the helper on the phone remotely over the hotspot ... without altering
any other parts". Nothing can start a phone app from the network unless something there already listens, so the
helper's foreground service (the listener, port 8833) stays on; "off" is **asleep**: TikTok page destroyed, wake lock
released, notification says Asleep. Tablet `PlayerActivity.onStart` sends `/wake` (also preloads the LIVE page),
`onStop` sends `/sleep` (phone sleeps after 60 s unless the tablet asks again). Any request wakes it; 3 minutes with no
request (the tablet's `/wait` poll comes every ~25 s while open) puts it to sleep. Boot starts the helper
(`UpdateReceiver` BOOT_COMPLETED). The phone screen asks once to let TikLive ignore battery optimisation (keeps the
listener's network in Doze). Shizuku not used. "Turn helper off" on the phone still stops it fully (then the tablet
cannot wake it).

## Browse revamp: topics, paging, small streamers (Tj, 2026-12-19) - NOT tested on devices
Tj: "Build all the fixes and new features you can confidently build now" (after the chat/browse study,
`/mnt/project-files/tiklive/TIKLIVE_CHAT_BROWSE_STUDY_2026-12-18.md` in the Claude project, not in this repo).
Branch `claude/browse-topics-2vsdym`, released by fast-forwarding `main` (built and unit-tested green on Actions
before the release; the release is the newest `v1.0.N` tag).
- **Feed paging:** `bridge.js` `feedPage()` hands TikTok's paging values from every LIVE feed answer (`has_more`,
  `max_time`, `cursor`, `next_cursor`, `offset`...) to `TikTokBridge.Js.page`; `more()` now replays the feed URL with
  the NEXT cursor (`nextFeedUrl`, unit-tested) instead of the same URL, stops when `has_more` is false and never sends
  the same address twice. Up to 8 asks per request (was 4). Which names TikTok really uses: `/diag` shows
  "feed paging: {...}".
- **Topics** (`Topics.java`): All (LIVE feed) / GTA 6 / Cats / Chatting. A topic is a list of public TikTok LIVE
  searches (`tiktok.com/search/live?q=`); `TikTokBridge.topic()` opens them one after another (asks each page for more
  twice), merging every live into a per-topic pool kept between calls. Phone endpoint `/topic?t=&from=&n=` (30 s;
  tablet waits 45 s). TikTok search signed-out is still unproven: if it needs a login/check the topic returns nothing
  and Browse says so.
- **Kept lists:** rooms carry `seenAt` (phone clock); Browse's first page asks `/feed?...&keep=1`, which keeps the
  lives seen in the last 30 min (`KEEP_MS`) and reopens the LIVE page to add new ones. Lists cap at 1500 (`MAX_LIST`).
  The LIVE swipe feed (`/feed` without keep) still starts fresh.
- **Tablet Browse:** a second row of chips (topics) + "Most viewers / Fewest viewers" (`Room.BY_FEWEST`, unknown
  counts last), pages of 40, more is asked by itself when scrolling near the end (stops after an empty answer or an
  error until ⟳ or More lives). A topic change drops the answer in flight (`browseGen`). Prefs `browseTopic`,
  `browseFewest`. An old phone answers "unknown /topic": the tablet says to update.
- **Chat:** NOT built. Only a probe: on a `@name/live` page `bridge.js` counts chat-like elements and the log says
  "page: chat lines on the live page: N". If N > 0 on the phone, reading chat from the page (study option A) is the
  next step. Sign-in/sending chat NOT built (needs a pairing token first and Tj's decision on account risk).
NOT tested: everything above against TikTok and on both devices (no Android SDK in the Claude container; built and
unit-tested on GitHub Actions only).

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
0. Install the newest release on both devices (the first update by hand; later ones with the Update button) and check
   the list under "NOT tested on the devices" above.
1. Tj installs the release on both devices and reports. The log (tablet ⚙ → Show log) has both devices' logs.
2. Most likely first problems: TikTok's logged-out web feed may not load in the hidden page (check `seen` list in
   /diag), or FLV streams refuse without some header (then HLS should play).

## Resume
`git log --oneline -5`, read this file, then the newest Actions run:
`gh api repos/tjshea90/TikLive/actions/runs?per_page=3`.
