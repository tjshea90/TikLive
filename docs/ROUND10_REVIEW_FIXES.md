# Round 10: review fixes (worker "fix")

Branch `claude/tiklive-round10-fix`, from `claude/tiklive-round10` at `de452b3`. Fixes for the findings in the
independent review of `0714520..de452b3` (`/home/claude/review/tiklive-round10.md`): H1, M1-M7, L1-L10 and the
"Unsure" note about backing off. Not done here (the parent's): L11, L12, L13, and the part of L9 that is inside
`PlayerActivity.askLinkMeter`.

Owner's rule "Do not assume correctness": every finding below was checked in the code first. Line numbers in
**Evidence** are the code as reviewed (`de452b3`).

**What was run** (nothing on a device, nothing against TikTok):
- `/home/claude/tlcheck/strict.sh /home/claude/tiklive-data` gives **exit 0**.
- Plain unit tests (Round10ReviewTest, Round10Test, Round9Test, Round8Test, HelpersTest, RoomTest): **90/90 pass**,
  twice: with android-all at runtime, and against a CI-like android jar where every Android method throws "Stub!"
  (made from android-all with ASM; this is how CI failed on TextUtils in run 19). The 17 new tests are in
  `app/src/test/java/com/tj/tiklive/Round10ReviewTest.java` and use plain Java only.
- bridge.js was run in a small fake page with Node (`/home/claude/fixtools/jstest/bridgetest.js`, outside the repo):
  9 checks pass (the follow and chat helpers refuse other pages and other accounts' buttons; follow-start and refused
  are said for the page's own requests, never for the phone's own).
- Every `B.*` call in bridge.js has a matching `@JavascriptInterface` method with the same argument count (checked by
  script); the R8 keep rule for `TikTokBridge$Js` covers the two new ones (`answer`, `refused`).
- ScreenSmokeTest and Round9PrefsTest need Robolectric and were not run here; they touch none of the changed code.

## Summary

| Id | Verdict | Fixed in |
|---|---|---|
| H1 | Confirmed | TikTokBridge `follow`/`followInner`/`followByButton`/`followButton`/`onProfileNow`, `userProfile(…, fresh)`; bridge.js `profileFollowBtn`, `__tlFollowState`, `__tlFollowClick` |
| M1 | Confirmed | TikTokBridge `sendChat`/`sendChatInner`/`sendByBox`/`onLiveNow`/`runOnMainIf`/`tapAt`; bridge.js `__tlChatPrep`/`__tlChatLeft`/`__tlChatSend`/`__tlChatSynth` |
| M2 | Confirmed | PlayerActivity `askChat` (`chatSending`, press id); TikTokBridge `sendTurn`, `chatRepeat`/`repeatOf`, `sendPresses`/`sendTexts`; HelperService `say`; follow press id too |
| M3 | Confirmed | TikTokBridge `followInner` (relation after every result, fresh profile load); TikTokWeb `relationAfter` |
| M4 | Confirmed | TikTokWeb `stateBeforeFollow`, `followOutcome`, `followMadeByApp`, `buttonFollowState(text, e2e)`; PlayerActivity `favoriteChanged`; HelperService `followWords` |
| M5 | Confirmed | bridge.js `started()` (follow-start); TikTokBridge `followAnswerAfter`, `followByButton` (re-read before the tap, guarded tap) |
| M6 | Confirmed | ProfileView `showProfile`, `back`, `release` |
| M7 | Confirmed | ProfileView `playVideo` (`POST_PLAYS`, `backBufferMs`), surface tap |
| L1 | Confirmed | HelperService `relay`, `mediaConnection`; TikTokWeb `nextHop` |
| L2 | Confirmed | HelperService `relay` (stall watchdog) |
| L3 | Confirmed (plus a related bug) | TikTokBridge `userProfile` cache path, `answerOf`, `addPosts`; HelperService `postsJson` |
| L4 | Confirmed | TikTokBridge `morePosts` (one deadline) |
| L5 | Confirmed | HelperService `say` (deadline by tablet kind); TikTokBridge `sendChatInner`/`sendByBox` budget; text memory |
| L6 | Confirmed (no double send found, as the reviewer said) | TikTokBridge `pageAsk`, `Js.answer`; bridge.js `answer(id, …)` |
| L7 | Confirmed (the 5xx and "only guard" parts) | TikTokWeb `chatResult`, `chatNotPosted`; TikTokBridge `boxOutcome`/`pageOutcome`/`seenInChat` |
| L8 | Confirmed | HelperService `harvest` |
| L9 | Confirmed, all four parts | HelperService `checkFavorites`; TikTokBridge `sleepTrim`; ProfileView `showImage`/`fetchBitmap`/`readCapped`. The `askLinkMeter` part: not mine (left for the parent) |
| L10 | Confirmed | ProfileView player listener, `stopVideo` |
| Unsure: back-off | Confirmed gap | TikTokWeb `Backoff`, `backoffWords`; TikTokBridge `noteRefused`/`refusedBy`/`liftCheck`/`backoffActive`, `Js.refused`/`Js.state`/`Js.reply`, `detach`; bridge.js `refusedCheck()` |

## Findings

### H1 (High): "Follow on favorite" can press the Follow button of the wrong account. **Confirmed.**
- **Evidence:** `followInner` (TikTokBridge:1678-1680) only called `userProfile` when the page was not
  `profile:<name>`; `userProfile` answers from the 2-minute cache with no page load (:1504). Then `followButton()` and
  `__tlFollowClick()` acted on whatever page was open (:1688-1694). bridge.js `followBtn()` (:577-579) was a page-wide
  `querySelector` including `[data-e2e*="follow-button"]`, with no address check. `tapAt` had no check either, and
  `waitFollow` took any follow answer. The reviewer's scenario (cached @Y while @Z's live is open) follows exactly.
- **Change:**
  - `followInner` always calls `userProfile(user, …, fresh=true)`: this account's own page loaded now, never the cache
    (it returns the load's page-owner number, `ProfileAnswer.job`).
  - `enter()` is held for the whole follow.
  - Every step first checks `onProfileNow(my, user)`: same owner number, page `profile:<name>`, loaded, no check, and
    `curUrl` is exactly `/@name` (`TikTokWeb.isProfileOf`, any case, query or trailing slash allowed).
  - bridge.js `__tlFollowState(id, user)` / `__tlFollowClick(id, user)` find nothing unless `location.pathname` is
    exactly `/@user`. `profileFollowBtn` takes only `[data-e2e="follow-button"]` / `[data-e2e="unfollow-button"]`
    (no wildcard). It skips any button inside a list of other accounts (suggest, recommend, user card, side nav…),
    and when the page names the account (`[data-e2e="user-title"]`) it takes the button next to that name. With no
    title and two buttons it takes none. The click happens only while the button says "Follow" or "Follow back",
    checked in the same moment.
  - The real tap is re-measured and dispatched on the main thread only while `onProfileNow` still holds there
    (`tapAt(at, guard)` through `runOnMainIf`). An input that missed its moment is called off, never sent late.
- **Tests:** `aProfilePageIsOnlyThatAccountsOwn`; JS harness: own button, not the suggested one; nothing on a live
  page or on @kittycat; no click on "Following"; suggested-only finds none; no title with two buttons finds none.

### M1 (Medium): the chat-box fallback can type and send into another creator's live. **Confirmed.**
- **Evidence:** `sendChat` (:1756) ran without `enter()`, so `chat()` for another creator could take the page
  (:1248 checks only `activeLists > 0`). Nothing re-checked `page`/`job` between steps (:1799-1833). `__tlChatPrep`
  (bridge.js:535) took the first box on any page.
- **Change:**
  - `sendChat` holds `enter()`, so `chat()` for anyone else answers "busy".
  - `sendChatInner` records the page owner after `liveReady` and returns "page-moved" (nothing was sent) when it is
    not that creator's loaded live.
  - `onLiveNow(my, user)` (owner number, `user:<name>`, loaded, no check, `curUrl` exactly `/@name/live`) is checked
    before typing. The Enter key and the tap are dispatched on the main thread only while it holds in that same
    moment (`runOnMainIf`).
  - bridge.js `__tlChatPrep(id, text, user)`, `__tlChatLeft`, `__tlChatSend` and `__tlChatSynth` act only on `/@user/live`.
  - Results are honest: "page-moved" only when nothing that could send went. After an Enter or a tap, a page that
    moved on, or a box that cannot be read, gives "unknown".
  - The tap's place is measured again just before it (`__tlChatSend`), and only while the box still holds the text.
  - The old `__tlSay` (unused, typed into any page's first box) and `Js.sayResult` are removed.
- **Tests:** `aLivePageIsOnlyThatCreatorsOwn`; JS harness: nothing typed on another creator's live (every helper
  answers "not this page"); typed on this creator's live.

### M2 (Medium): a second Send press while the first is still going can post twice. **Confirmed.**
- **Evidence:** `askChat` (PlayerActivity:1750-1782) let 💬 open again with the kept draft while `/say` waited up to
  60 s. The phone had no lock or memory around `sendChat`. The tablet's `HttpURLConnection` (PhoneLink.getText) is
  Android's OkHttp-based one, which can resend a GET after a connection failure, so one press can reach the phone twice.
- **Change:**
  - Tablet: `chatSending` blocks 💬 and a second dialog's Send until the answer comes; it is reset in a `finally`.
    Each press sends its own id (`&n=<uuid>`).
  - Phone: `sendTurn` (one send at a time; a second waits up to 40 s, then is checked).
  - `sendPresses`: the same press id within 3 minutes gets the first answer and sends nothing (an HTTP retry).
  - `sendTexts`, for a tablet with no id (older): the same words to the same creator within 30 s, after a send that
    may have gone ("sent" or "unknown"), answers `repeat:<result>` and sends nothing. A deliberate new press from a
    newer tablet has a new id and is sent.
  - `/follow` carries a press id too (`TikTokBridge.follow(…, nonce)`, `followPresses`).
- **Tests:** `aShortMemoryAnswersARepeatOnce`, `theNewResultsHaveWords` (repeat words).

### M3 (Medium): a follow made through the page's button is not remembered. **Confirmed.**
- **Evidence:** the "already" check (:1684) used the cached `u.relation`; the button and tap paths (:1694-1700)
  returned without updating it; only the request path did (:1714). So relation 0, a follow by button, then an
  unfollow within 2 minutes answered "already".
- **Change:** `u.relation = TikTokWeb.relationAfter(r, u.relation)` after every result, whichever way it went. Also,
  each follow and unfollow reads the profile fresh (H1), so a stale cache no longer decides. An unfollow says "already"
  only when TikTok's data or the button positively says the account is not followed.
- **Tests:** `theRelationIsRememberedWhicheverWayTheFollowWent`.

### M4 (Medium): a follow Tj made by hand can be recorded as TikLive's, and later undone. **Confirmed.**
- **Evidence:** with `relation` -1 and the button text unknown (not English, icon-only, `unfollow-button` matched,
  not found), the code went to the follow request (:1708-1716). Its answer was "following" whether or not he already
  followed, and the tablet recorded it (PlayerActivity:2464).
- **Change:**
  - `TikTokWeb.stateBeforeFollow(relation, button)`: any sign of following (relation 1/2/4 or the button) means
    "already" and nothing is touched; positively not following is relation 0 or the button saying Follow; anything
    else is unknown. `buttonFollowState(text, e2e)` counts an `unfollow-button` as following.
  - `followOutcome` makes the result "following-new" / "requested-new" only for positively not followed, else
    "following-unsure" / "requested-unsure". If the button turns into "Following" with no press of ours, it says
    "already". If it changes to something unreadable by itself, the state before becomes unknown.
  - Tablet `favoriteChanged` records `followedByApp` only for `followMadeByApp(r)` ("-new"). A follow an older phone
    reports ("following") is never recorded, so it is never undone. The record is cleared when an unfollow finds the
    account not followed ("already").
- **Tests:** `anUnfollowButtonMeansFollowingWhateverItSays`, `anySignOfFollowingWinsSoAHandFollowIsNeverTakenForTikLives`,
  `onlyAFollowOfAnAccountPositivelyNotFollowedIsRecordedAsTikLives`.

### M5 (Medium): the script click, then a real tap, can toggle the follow twice. **Confirmed** (the code path; TikTok's timing is unproven).
- **Evidence:** after `__tlFollowClick` the code waited 4 s (:1695), then tapped the same place (:1697-1698) with no
  "a request is on its way" signal and no re-read of the button.
- **Change:**
  - bridge.js `started()` says `follow-start` when the page's own `api/commit/follow` request leaves (fetch and XHR;
    never for the phone's own requests).
  - `followAnswerAfter` waits 8 s more (once) when a follow started, and answers "unknown" if no answer came. Then
    nothing else is tried.
  - Before the tap, the button is read again: the tap happens only when it still says Follow, through the guarded
    main-thread dispatch.
  - After a press, a button that cannot be read means "unknown". The page-signed request (it names the account by id,
    and `action_type=1` follows only) comes only when neither press changed anything.
- **Tests:** JS harness "follow-start said for the page's request, not for the phone's own".

### M6 (Medium): "more posts" stops working for good after switching profiles mid-load. **Confirmed.**
- **Evidence:** `loadMorePosts` set `postsLoading = true` (ProfileView:438) and only its own answer reset it, after
  `if (g != profileGen) return;` (:460-461). `showProfile`, `back()` and `release()` bump `profileGen`, so that answer
  is dropped and the flag stays true.
- **Change:** `postsLoading = false` in `showProfile`, in `back()` (to the accounts) and in `release()`; `usersLoading`
  too in `release()`.
- **Tests:** none (view state; no plain-Java seam).

### M7 (Medium, battery): a looping post video is downloaded again on every loop. **Confirmed.**
- **Evidence:** `setRepeatMode(REPEAT_MODE_ONE)` (ProfileView:620) with a plain `DefaultHttpDataSource`: ExoPlayer's
  repeat reads a new period from the source each loop. Every loop is a `/media` request (phone wakes, fetches from
  TikTok).
- **Change:**
  - No repeat mode. A post plays at most `POST_PLAYS` = 3 times in a row (`STATE_ENDED`: `seekTo(0)` again), then
    shows "tap to play it again" (tapping the video starts 3 more).
  - Posts of a minute or less are kept whole in the player's memory (`DefaultLoadControl` back buffer =
    duration + 2 s), so playing again reads nothing more through the phone. Longer posts keep no back buffer (the
    tablet's 128 MB heap) and re-read at most twice.
  - This also lets the tablet's screen sleep again after the third play (with L10).
  - Chosen over a disk cache (`SimpleCache`): no new media3 classes (their exact API could not be checked here:
    Google Maven is not reachable from this container), and an endless loop would keep the screen on.
- **Tests:** `aShortPostIsKeptWholeSoPlayingItAgainFetchesNothing`.
- Tooling: the androidx stub for strict.sh gained `DefaultLoadControl.Builder.setBackBuffer(int, boolean)`
  (`/home/claude/tlcheck/axstubs/src/...`, recompiled into `out`). It is media3's long-standing signature. The
  parent's strict check on the merged code needs that stub (already in place on this machine).

### L1 (Low): the media relay sends TikTok's cookies along any redirect. **Confirmed.**
- **Evidence:** `setInstanceFollowRedirects(true)` with a hand-set `Cookie` (HelperService:1035-1043); the host was
  checked only after the redirect was followed (:1046). Android's HttpURLConnection keeps hand-set headers across
  hosts (it drops only Authorization).
- **Change:** `relay` follows redirects by hand (at most `MEDIA_HOPS` = 3). `TikTokWeb.nextHop` resolves each `Location`
  and refuses it unless it is https on TikTok's own file hosts, before it is asked. `mediaConnection` gives each hop
  only its own `CookieManager.getCookie(next)`.
- **Tests:** `aMediaRedirectIsCheckedBeforeItIsAsked`.

### L2 (Low): a vanished tablet keeps a relay thread and a media place for many minutes. **Confirmed.**
- **Evidence:** `sock.setSoTimeout(0)` (HelperService:306) and Java socket writes have no timeout; `out.write`
  (:1066) blocks until TCP gives up.
- **Change:** a watchdog on the service's main handler (every 10 s while the relay runs) closes the tablet's socket
  when no write went through for `MEDIA_STALL_MS` = 30 s. That ends the blocked write. It is stopped in a `finally`
  (`over` flag + `removeCallbacks`).
- **Tests:** constants in `aMediaRedirectIsCheckedBeforeItIsAsked`; the watchdog itself needs a device.

### L3 (Low): a cached profile answer can name posts the media relay has forgotten. **Confirmed, plus a related bug.**
- **Evidence:** the cache path returned `answerOf(kept, …)` (:1504-1505) without refreshing `postCache` (LRU 400).
  **Related bug found while checking:** that cached answer returned every kept post, but `postsJson` sent only the
  first 60 (HelperService:878) with the cursor after the last one. So reopening a scrolled profile within 2 minutes
  skipped posts 61-N for good.
- **Change:**
  - The cache path calls `keepPost` for each post it answers.
  - `answerOf` and `postsJson` send up to `MAX_POSTS_ANSWER` = 300 (what the tablet keeps).
  - `addPosts` caps a profile's kept posts at 400.
- **Tests:** `MAX_POSTS_ANSWER` checked in `theHarvestHoldsTheCpuOnlyAroundEachAsk`.

### L4 (Low): `/videos` can take longer than the tablet waits. **Confirmed.**
- **Evidence:** `morePosts` could spend `userProfile` 25 s (:1554), then `ensurePage` 15 s and `apiCall` 15 s, against
  the tablet's 35 s (ProfileView:448).
- **Change:** `morePosts` works to one deadline (`waitMs` = 28 s): profile ≤ 20 s, `ensurePage` and `apiCall` only
  with the time left, and "TikTok was slow: scroll again" instead of an answer that comes too late.
- **Tests:** none (timing around the page).

### L5 (Low): an older tablet waits 20 s for `/say`. **Confirmed** (a compatibility point while only the phone is updated).
- **Change:**
  - `say` gives a request with no press id (an older tablet) an 18.5 s deadline and a newer one 56 s
    (`SAY_OLD_TABLET_MS` / `SAY_TABLET_MS`). `sendChatInner` and `sendByBox` start no step that cannot finish by then.
    The box path needs 15 s, so older tablets get TikTok's chat request and a clear answer in time.
  - Its retry of the same words within 30 s is answered from memory (M2) and not sent again.
- **Tests:** `theNewResultsHaveWords` (deadline constants).

### L6 (Low): results from earlier asks can be read as the current one. **Confirmed** (no double send from it).
- **Evidence:** the shared slots `chatPrepJson`, `chatLeftN`, `chatToast`, `followStateJson` (:1371-1372), reset
  before each ask with no id; `chatToast` was never reset per send (:1831).
- **Change:**
  - `pageAsk(fn, ms, args…)` gives each ask a random 64-bit id. bridge.js answers with `B.answer(id, json)`, and
    `Js.answer` keeps it only while that ask still waits (`PENDING`). A late answer is dropped, and another frame
    cannot guess an id.
  - The toast now comes with each box answer.
  - The four slots and their interface methods are gone. The page's own requests' answers stay as events with counters.
- **Tests:** JS harness (each answer carries its own id).

### L7 (Low, unsure): when the chat box may be tried next. **Confirmed** for 5xx, and for "the box still holds the text" as the only guard.
- **Evidence:** `chatNotPosted` counted `http:5xx` and `bad-answer` as never posted (TikTokWeb:464). `boxOutcome` went
  on to the next way even when the box could not be read at all (`n == null`, TikTokBridge:1861-1864).
- **Change:**
  - `chatResult` gives a 5xx, and a 200 JSON answer with no status, as "unknown" (never followed by another way).
    `chatNotPosted` accepts `http:N` only below 500; empty answers and HTML pages still count as not posted.
  - `boxOutcome` goes on only when the box positively still holds the text, no request started, and the message has
    not shown in the live's chat for 2 s more (`seenInChat`). A box that cannot be read after a press is "unknown".
- **Tests:** `aServerErrorOrAnAnswerWithNoStatusMayHavePosted`.

### L8 (Low, battery): Browse "All" held the phone's wake lock continuously for up to 10 minutes. **Confirmed.**
- **Evidence:** `busyStart(); Thread.sleep(harvestGap(empty)); busyEnd()` (HelperService:453-454) held the lock
  through every pause.
- **Change:** the pause holds nothing. The wake lock covers only each ask and `HARVEST_HOLD_MS` = 3 s after it (the
  page reads TikTok's answer). The new lives are counted then.
- **Tests:** `theHarvestHoldsTheCpuOnlyAroundEachAsk`.

### L9 (Low): small memory and lifetime leftovers. **Confirmed**, all four.
- `favChecked` (static, 200 full rooms, :930/:982): now at most `FAV_CHECK_MAX` = 60, rooms trimmed to their 4 first
  streams, and entries older than 3 minutes dropped on each use (`checkFavorites`). Not cleared in `goToSleep`
  (that is the parent's sleep code); with these bounds it holds about 250 KB at worst.
- `following` (500, not trimmed on sleep): `sleepTrim` keeps only the followed lives the trimmed feed still holds.
- `fetchBitmap`: a queued picture fetch that is no longer wanted is skipped before it starts (`viewGen` is volatile
  now). `readCapped` reads into one array of the announced size (no doubling buffer and copy), and refuses more than
  8 MB from the length or from the bytes.
- `askLinkMeter`'s thread keeps the Activity: **not changed** (`askLinkMeter` is the parent's). The fix is
  `getApplicationContext()` there.
- **Tests:** `aPictureIsReadIntoOneBufferOfItsOwnSize`, `FAV_CHECK_MAX` in `theHarvestHoldsTheCpuOnlyAroundEachAsk`.

### L10 (Low): the tablet's screen sleeps during a post video. **Confirmed.**
- **Evidence:** `showProfileScreen` calls `keepAwake(false)` (PlayerActivity:2425), and the post player never kept
  the screen on.
- **Change:** `surface.setKeepScreenOn(playing)` in `onIsPlayingChanged`, and off in `stopVideo`. With M7 the screen
  may sleep again after the third play or a pause.

### Unsure note: only the feed backed off on 403/429. **Confirmed gap.**
- **Evidence:** `feedRefusedUntil` was set only in `Js.reply` (the feed repeat, :2231-2232). Item list, user search,
  follow and profile loads never paused. A check page only ended the current wait; the next tablet tap loaded
  another page.
- **Change:** one shared, simple pause, `TikTokWeb.Backoff`, held under the bridge's lock.
  - **Triggers:** 403/429 on the phone's own requests (posts, accounts, follow; chat 429 only) through `refusedBy`.
    The page's own requests of those kinds and the feed, through bridge.js `refusedCheck` → `Js.refused`. The feed
    repeat (`Js.reply`). A check page (`Js.state("captcha")`).
  - **Length:** 10 minutes; a refusal while it pauses keeps it at least that long again; one within 30 minutes of the
    last pause's end doubles it (20, 40, 60 at most).
  - **What pauses:** opening profiles that are not kept, more posts, account searches, follows and unfollows, and the
    feed repeat / harvest (they replace the old `feedRefusedUntil`). The tablet is told why in plain words
    (`backoffWords`). Opening Browse, a live and its chat goes on.
  - **Ending early:** passing the check by hand ends it. While the page is on the phone's screen, or within 5 s of
    hiding it, a scan that finds no check lifts a pause that a check began. Hiding the page now scans it once more.
- **Tests:** `tikTokRefusingThePhonePausesItsOwnAsksTenMinutes`,
  `aRefusalWhileItPausesKeepsItGoingAndOneSoonAfterDoubles`,
  `passingTheCheckByHandEndsThePauseButASoonRefusalStillDoubles`, `thePauseIsSaidPlainly`; JS harness (refused).

## Compatibility (the phone usually updates first)

| Phone / tablet | What happens |
|---|---|
| New phone, old tablet | `/say` with no press id gets the 18.5 s budget and the 30 s words memory. The old tablet records `followedByApp` only for the bare "following"/"requested" the new phone no longer sends, so nothing is recorded and nothing is ever unfollowed. The notes are the phone's own words. |
| Old phone, new tablet | `&n=` is ignored. The new tablet records `followedByApp` only for "-new", so nothing an old phone reports is ever undone. 💬 still waits for each answer. |
| New phone, new tablet | All of the above. |

## What Tj will notice
- **Follow on favorite** (setting off by default) always opens the account's profile on the phone first (about 5-10 s
  more). Pressing ★ while watching that creator's live pauses reading its chat until the follow is done; it comes
  back by itself.
- After a follow where TikLive could not tell whether he already followed, the note says removing the favorite will
  leave that follow in place.
- **Chat:** 💬 says "Still sending your last message…" until the phone answers. Swiping to another live during a send
  shows that live's chat as busy until the send ends.
- **Post videos** play 3 times, then "tap to play it again"; short posts replay without the phone fetching them again.
  The screen stays on while a post plays.
- After TikTok refuses the phone or shows a check, profiles, account search and follows say TikLive is waiting N
  minutes so his account is not flagged. Browse and lives still work.

## Device checks (phone log lines)
- `follow @x: before, relation N, button M`, then `follow @x (button|tap|request): …`. A follow of an account already
  followed by hand must end in "already" and never be recorded.
- `chat send route: enter|tap|script …`, `chat send: the same press again, not sent again`.
- `TikTok refused the phone (check|http:403|http:429, …): TikLive asks it for nothing more by itself for N minutes`
  and `TikTok's check was passed on the phone: TikLive goes on`. If the check line ever shows on ordinary pages, the
  check selector in `__tlScanPage` is too broad: before, that only ended the current wait; now it also pauses for 10
  minutes.
- `media v: TikTok sent the file … not fetched` (a redirect off TikTok's hosts), `media v: the tablet took nothing for
  30 s; stopped`.

## Left open (with reasons)
- **L9, `askLinkMeter`** keeping the Activity: the parent's (PlayerActivity `askLinkMeter` is outside this worker's
  files). Fix: `getApplicationContext()` in that thread.
- **L11, L12, L13:** the parent's, as assigned.
- **Not changed, noted:** `BOX_SEL` still ends with the generic `div[contenteditable="true"], textarea`. It is now only
  used on the creator's own live page (M1), so the cross-page risk is gone. A wrong box on that page is unlikely and
  pre-existing.
- **Not changed, noted:** `LoginGuard.host()` cannot parse an address whose query holds `|`, `{` or `}`. Then
  `Js.trusted()` would ignore that page. The new page checks cut the query first. LoginGuard is outside this worker's
  findings.
