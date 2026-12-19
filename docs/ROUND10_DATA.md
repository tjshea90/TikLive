# Round 10 (data worker): chat sending, profiles, accounts, more lives, Following, follow on favorite

Branch `claude/tiklive-round10-data` (from main = v1.0.17). Owner's asks handled here: 2 (more streams), 3 (TikTok's own
matching), 5 (sending chat), 6 (search accounts, profiles, videos and photos of accounts that are not live).

**Nothing here was run against TikTok or on a device.** No Android SDK in this container; the code was type-checked
with javac against android-all 34 plus small stubs of the androidx classes it uses, and 73 plain unit tests pass
(Round10Test + the older pure tests). Every TikTok endpoint, field and page structure below is **unproven** unless it
says otherwise: it comes from public open-source projects, not from watching Tj's signed-in page.

## What was built

### A. Sending chat (ask 5) - `TikTokBridge.sendChat`, `bridge.js __tlApi / __tlChatPrep / __tlChatLeft`
Why it failed before (most likely): `__tlSay` pressed Enter with script-made KeyboardEvents (`isTrusted=false`) on a
WebView that is not attached to a window; TikTok's chat box very likely ignores those. The tablet could not say why.

New chain, one send per press, never posted twice:
1. **TikTok's own chat request**, made inside the phone's signed-in live page with the page's own `fetch` (TikTok's
   code on the page adds what it adds; the msToken cookie is put in): `POST https://webcast.tiktok.com/webcast/room/chat/`
   with the page's common parameters (copied from the page's last webcast request: aid, device_id, browser_*, ...),
   `room_id` and `content` (in the query, as TikTok-Live-Connector v1 sent it, and in a form body). The tablet now sends
   the room id with `/say` (`&r=`). TikTok's answer is read: `status_code 0` = sent, `20003` = not signed in, any other
   status = TikTok refused this message, reported with TikTok's own words (`data.prompts`/`data.message`/...).
2. Only when that request **provably never reached TikTok's chat** (HTTP 200 with an empty body = TikTok refused the
   request itself, an HTML/error page, a non-200 status) is the **page's chat box** used: the text is typed with
   `execCommand` (the page sees real input events), then a **real Enter key** from Java (`WebView.dispatchKeyEvent`),
   then a **real tap** on the send button (`WebView.dispatchTouchEvent` at the place bridge.js measured), then the old
   script events. Each next way only while the box still holds the text (it empties when the message goes). When the
   page itself makes its chat request, its answer (captured by the fetch/XHR hook) gives the precise result.
3. "No answer" (a network error, CORS, a timeout) is **never** followed by another way: it may have been posted. The
   phone then watches the live's chat (read on the same page) for 3 s: when the message shows up it says "sent".
   Results: `sent`, `not-signed-in`, `rejected:CODE:words`, `typed[:TikTok's words]`, `no-box`, `empty`, `http:N`,
   `unknown` (look at the chat before sending again). `HelperService.sayWords` turns them into plain words; the tablet's
   💬 toast shows them (it now waits 45 s). Logged: the HTTP status, the result and how the request was made
   (`token`, `signed`, `csrf`, `network`) - never cookies or tokens.

### B. Profiles, posts and photos of any account (ask 6)
Phone endpoints (all new; worker threads, wake lock only while they run; one request owns the page as before):
- `/profile?u=@name` - opens `https://www.tiktok.com/@name` on the phone's page (signed in when the phone is), reads
  the account from the page's `__UNIVERSAL_DATA_FOR_REHYDRATION__` (`__DEFAULT_SCOPE__["webapp.user-detail"].userInfo`
  = `{user, stats, statsV2}`; the older `SIGI_STATE.UserModule/ItemModule` too) and the first posts from the
  `api/post/item_list` answer the page fetches by itself. Answer: `{ok, user:{id, sec, u, nick, avatar, bio, room, fol,
  fing, likes, vids, ver, priv, rel}, posts:[{id, desc, cover, plays, likes, cmts, dur, w, h, pin, at, video, imgs}],
  cursor, more, signedIn}`. A profile read in the last 2 minutes answers from what was kept (no page load).
- `/videos?u=@name&cursor=` - the next posts: `GET https://www.tiktok.com/api/post/item_list/?<page's common params>
  &secUid=&count=30&cursor=&coverFormat=2`, made in the page and signed there (`window.byted_acrawler.frontierSign`
  gives `X-Bogus`, as the TikTok-Api project does).
- `/users?q=words&from=` - accounts, live or not: opens TikTok's own account search page
  `https://www.tiktok.com/search/user?q=` (as the signed-in owner, so it counts as his search) and reads its
  `api/search/user/full` answer (`user_list[].user_info{uid, unique_id, nickname, avatar_thumb, follower_count,
  room_id, sec_uid, follow_status, custom_verify}`); later pages: `api/search/user/full/?keyword=&cursor=&search_id=`.
- `/media?id=POST&k=v|img|cover&n=INDEX` - a post's video or picture, fetched by the phone with its TikTok cookies
  (CookieManager) and a tiktok.com Referer (TikTok's video addresses refuse other devices) and passed on as it comes,
  with `Range` (seeking). Only posts the phone read itself, and only TikTok's own file hosts (tiktok.com, tiktokcdn*.com,
  ...), are ever fetched: the tablet cannot make the phone fetch anything else. Needs the tablet key. At most 3 at once.
  The wake lock is refreshed every 20 s while bytes flow and released when they stop.

Tablet: `ProfileView` (new, same style as BrowseView). Pages: **Accounts** (search results with avatar, name,
followers, ● LIVE) and **Profile** (avatar, name ✓, @handle, ● LIVE now, followers/following/likes, bio, ★ Favorite,
● Watch live when live, "You follow them on TikTok", and a 3-column grid of posts with covers, ▶ plays / 📷 count,
📌 pinned; more posts as you scroll). A post opens full screen: a video plays in the view's own small ExoPlayer from
the phone's `/media` (MP4, loops, tap to pause, the live player is released first); a photo post shows its pictures
one at a time (‹ Before / Next ›), each decoded for the screen and at most 1 MP. ▲/▼ go to the post before/after.
Reachable from: the search dialog's new **Accounts** button; a favorite in the Favorites list (opens the profile; Watch
live is there when they are live); the playing live's creator name (tap the headline); the long-press menu ("Profile,
videos and photos"). Back closes the viewer, then goes back to the accounts, then closes. Leaving the app stops the
video (onWindowVisibilityChanged), covers pause; closing releases everything. Lists are capped (300 accounts, 300
posts), covers use the loader's 4 MB.

### C. More lives (ask 2)
- The phone's Browse "All" list keeps up to **4000** lives (was 2500; ~8 KB a live with 4 streams = ~32 MB of the
  phone's heap; the tablet still gets pages of 40).
- **Pacing** of "keep looking while Browse is open": one "more" ask every **4 s** while asks bring new lives (about a
  person swiping through LIVE), doubled after each ask that brought none (8, 16, 30 s max), stopping after **4 empty asks
  in a row**, after **10 minutes** (was 3), when the tablet stops asking (each `/feed` or `/feedinfo` poll keeps it
  going one more minute), on a check (captcha), and for **10 minutes after TikTok answers a feed repeat with 403/429**
  (the page may still scroll, no replays). Why: the old fixed 3 s for 3 minutes was faster than a person and stopped
  early; this keeps going longer but slows to almost nothing when TikTok has nothing new.
- Signed in, the LIVE feed the phone reads **is** TikTok's personalised feed for Tj's account (TikTok's own matching):
  no code was needed for that; signing in is what turns it on.
- **Following** chip in Browse (right after All): the lives of accounts Tj follows that the phone has seen (TikTok
  puts `owner.follow_info.follow_status` in each LIVE room when signed in - read into `Room.follow`; also anything that
  came from a request whose address says "follow", in case the LIVE page's side bar uses one), plus his **favorites that
  are live now** (looked up with the plain room lookup, four at a time, each at most every 3 minutes, 40 at most).
  Phone: `/topic?t=following&fav=a,b,c` (also `/following?fav=`). Old phones answer "unknown topic" -> the tablet says
  to update.

### D. TikTok's own matching (ask 3)
- Searches made on the phone's signed-in page (LIVE search, account search) are Tj's own searches on TikTok.
- Setting (tablet ⚙ BROWSE AND CHAT, **off by default**): "Also follow on TikTok when I add a favorite (and unfollow
  when I remove one TikLive followed)". On the owner's press of ★ / Save / the profile's Favorite, the tablet asks
  `/follow?u=@name&on=1` (needs the tablet key and the Lock, like `/say`). The phone: opens the profile, reads the follow
  button; if not following, presses the profile page's own **Follow** button (a script click, then a real tap if that
  made no request), and reads the answer of the page's own `api/commit/follow/user` request; only if the button made no
  request at all, it makes that request itself once (`POST api/commit/follow/user/?action_type=1&user_id=&sec_user_id=
  &from=18&from_pre=0&type=1&channel_id=0`, signed in the page, with the tt_csrf_token header). Unfollow (removing a
  favorite TikLive followed; `Prefs.followedByApp`) uses that request with `action_type=0`. "Already following" never
  marks it as TikLive's follow, so a follow Tj made by hand is never undone. Results said plainly (`followWords`).
- Nothing simulates watch time, likes or gifts.

## Where things came from
- TikTok-Live-Connector v1.2.3 (`zerodytrash/TikTok-Live-Connector`, `src/index.js sendMessage`,
  `src/lib/webcastConfig.js`): `POST webcast/room/chat/` with room_id + content as params, status 0 / 20003, the
  webcast common params.
- TikTokLive (`isaackogan/TikTokLive`, `client/web/routes/send_room_chat.py`, `web_settings.py`): chat now goes through
  a signing service with `content` + `target_room_id` (so a page-made request is the free equivalent), web params.
- TikTok-Api (`davidteather/TikTok-Api`, `tiktok.py`, `api/user.py`, `api/search.py`, `api/video.py`): page-context
  fetch, `byted_acrawler.frontierSign` for X-Bogus, msToken from cookies, `api/post/item_list` (secUid, count, cursor,
  itemList, hasMore), `api/search/user/full` (keyword, cursor, from_page=search, search_id=rid, user_list[].user_info),
  `api/user/detail` / `webapp.user-detail.userInfo`, video `downloadAddr`/`playAddr` fetched with session cookies and a
  tiktok.com Referer.
- gotiktoklive (`Davincible/gotiktoklive`, `feed.go`): the LIVE feed is `webcast/feed/?channel_id=86&max_time=`
  (matches what the phone already replays).
- From memory, not from a source here (most unproven): the follow request's parameters and `follow_status` answer,
  `owner.follow_info.follow_status` in LIVE rooms, `tt-csrf-token` header, `relation` in userInfo.user,
  `imagePost.images[].imageURL.urlList`, `isPinnedItem`, the follow button's `data-e2e="follow-button"`.

## Unproven (check first on the devices; the logs say)
- Whether the page-made chat request is accepted (log: `chat send (TikTok's chat request): ... http N token/signed`).
- Whether a real Enter / tap reaches a WebView that is not on the screen (log: `chat send route: enter|tap|script`).
- Profile data names (log: `profile @x: ... posts, relation N`; `profile page: no user data` when the page had none).
- Posts answer on the profile page and `more posts @x: http N, status S (token signed)`.
- Whether TikTok's video addresses play through the phone with its cookies (log: `media v: TikTok answered N`,
  tablet: `post video failed: ...`).
- Account search page and its answer (log: `more accounts for a search`).
- Follow (log: `follow @x (button|tap|request): result`).
- Following (log: `following: N from TikTok, M live favorites of K`).
- Harvest pacing (log: `kept looking for lives: N asks, M more (stopped: ...)`; `TikTok refused the feed repeat`).

## Files touched
New: `TikTokWeb.java` (pure parsers/builders/results), `ProfileView.java` (tablet screen), `Round10Test.java`,
this file. Changed: `bridge.js` (data capture in the fetch/XHR hooks, `__tlApi`, profile scan, chat box helpers,
follow button helpers), `TikTokBridge.java` (round-10 section; templates in `seen`; Following in `rooms`; MAX_FEED,
403/429 back-off; old `sendChat` replaced), `HelperService.java` (new cases + handlers at the end, `isWork`, Range
header, `say`, `sayWords`, harvest pacing, `/feedinfo` keeps looking, `/topic` Following), `Pairing.java` (`/follow`
needs key + lock, `/media` needs key), `Room.java` (`follow`), `Topics.java` (`FOLLOWING`), `BrowseView.java`
(Following chip after All), `Prefs.java` (follow-on-favorite, followedByApp), `PlayerActivity.java` (small hooks:
headline tap, Back, Browse Following favorites, long-press item, chat room id + 45 s, search Accounts button,
favorites open profiles, favoriteChanged, the setting, `playRoom` waits while a profile is open, shares close the
profile; and one round-10 block at the end: openProfile/openAccounts/closeProfile/favoriteChanged).

## For the other worker / the parent
- `closeProfile(boolean resume)` in PlayerActivity closes the profile screen (the top bar X should call it when it
  closes "whatever screen" is open).
- `/home/claude/tlcheck/check.sh` has a bug: `2>&1 > "$out/log.txt"` sends javac's errors to the terminal and an
  empty file to the filter, so it always prints `NON-ANDROIDX ERRORS: 0`. Use `> "$out/log.txt" 2>&1`, and also filter
  "does not override" and "WebSettingsCompat" (androidx noise). Fixed copy: `/tmp/check_fixed.sh`; androidx stubs for a
  full compile: `/tmp/axstubs/out` (not in the repo).

## Left / next
- Device check of everything above (the logs name each step).
- If the page-made chat request is refused with an empty answer every time, the chat box path is the fallback; if the
  real Enter/tap do not reach a detached WebView, the next step is showing the page in a 1x1 overlay while sending (needs
  the overlay permission: Tj's call).
- `__tlSay` (the old script-only send) is still in bridge.js but no longer used by Java.
