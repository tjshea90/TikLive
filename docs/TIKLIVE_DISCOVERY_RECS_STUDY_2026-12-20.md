# TikLive: more lives, faster, and recommendations that really work (light study, 2026-12-20)

For: the next Claude session that builds this. Written by a study thread (tj outlook account's project). **No app code was
changed and nothing was released.** Everything here is read from the code at `main` a95cb51 (v1.0.38, round 14) plus a little
web research. Every TikTok address, parameter and field named below is **unproven** unless it says "seen in Tj's log":
TikTok publishes none of this, and nothing here was run against TikTok or on a device.

Tj's ask (2026-12-20, Claude Duet, verbatim): "Do a light study on how you can code the tiklive app to show more live feeds,
find them faster and in bigger batches, and ensure the tiktok algorithms for finding interesting live streams that I would
like works, and if it doesn't, how to improve the fallback algorithm in the app so that it works well for finding
interesting live streams I would like based on my usage and automatically works if the app detects that the tiktok
algorithms are not coming through."

Earlier wishes that still bind (from HANDOFF and docs): he wants the TikTok account used as fully as possible and doesn't mind
risking it (ROUND13_PLAN); TikLive's own picks are only the backup; he mainly watches GTA 6, cats, and women who are average
rather than big popular streamers (2026-12-18 ask behind round 10). Phone = Samsung Galaxy A15 (helper, signed in), tablet =
Android 10 Go, 2 GB, armv7 (player). Repo rules: Java + Views, no ADB, never sign in on the tablet, public lives only, builds and
releases only via GitHub Actions on pushes to main, `[no-release]` skips a release (see CLAUDE.md, HANDOFF.md).

---

## 0. The short answer, ranked (build in this order)

| # | What | Why it matters | Size |
|---|------|----------------|------|
| R1 | **Measure first:** log the *values* of a few harmless feed parameters, lives per feed answer, follow marks per page, and search answer status | Today the phone logs only parameter **names** (`feed address names: [...]`, TikTokBridge.Js.seen ~L3083). So `is_non_personalized` in Tj's log tells us nothing yet: we don't know whether it was `true` or `false`. Every later choice depends on this. | S |
| R2 | **Personalization health score** on the phone, sent with `/feed` and `/ping` (`ph`: 0-100 plus reasons) | Replaces today's yes/no source rule (Reco.source: signed in, not expired, no check, list not empty). A signed-in phone can still get a generic feed; today that counts as "account working". | M |
| R3 | **Outcome check on the tablet:** compare how Tj actually treats account lives (◉/✦) vs backup lives (✧): opens, watch seconds, quick skips. Blend the two sources by those results (a small bandit) instead of switching all-or-nothing. | The truest test of "is TikTok's algorithm finding streams I like" is what Tj watches. It also makes the fallback switch on by itself, gradually. | M |
| R4 | **Keep "more like this" lives from the watch page.** When the phone holds a creator's live page open (`/watch`, round 13 "Let TikTok learn"), the lives TikTok shows/loads next to it are TikTok's own signed-in "related" picks. Today they land in the profile map `found` and are thrown away (Js.rooms ~L3017, `target = ... : found`). | Free, personalized, item-to-item recommendations from TikTok itself, seeded by what Tj is watching right now. | S-M |
| R5 | **Searches as API calls in the page, several at once,** instead of loading one search page after another (`topicInner` ~L1215 loads `search/live?q=` pages in sequence). Use `__tlApi` (bridge.js ~L541, already used for posts/users/follow). | Topic and backup searches go from ~5-8 s per word to ~1 s, 3-4 in parallel; more words per minute = bigger batches. Also the likely fix for "Cats came back 0 signed in". | M |
| R6 | **Slimmer list pages, bigger pages:** list rooms without stream addresses (or 1 stream for the first rows), `n=80..120` per tablet page; streams fetched signed at open (already done since 13b by `/room`). | Pages are ~8 KB a live now (Room.toJson, LIST_STREAMS=3). Slimmer = faster on the hotspot and the Go tablet; streams in a list go stale anyway. | S-M |
| R7 | **Batch liveness checks** for favorites, followed and learned creators with a known room id (TikTok's `webcast/room/check_alive/?room_ids=a,b,c`, unproven on web) instead of one lookup each. | 40 favorites in one call instead of 40 lookups (today 4 at a time, rotated each minute). | S |
| R8 | **Better backup recommender** (section 3): richer features (TikTok's room category/hashtag, viewer-count band, ♀ marks, language), positive AND negative signals with time decay, more candidate sources (R4, R5, R7, learned creators), exploration and variety. | The current backup is 3 words per creator + one 4-word search every 10 minutes (Taste, Reco.picksTopic); it can only find lives whose titles repeat those words. | M-L |

Do R1 alone first (a `[no-release]`-free small release), get one phone log and one tablet log from Tj, then decide R2-R8 with real
numbers. Everything else below says which log line proves or disproves it.

---

## 1. How it works now (map for the builder)

Phone (helper, `TikTokBridge.java`, `HelperService.java`, `assets/bridge.js`); one hidden signed-in WebView, one page at a time
(`job`, `loadOwned`), one cookie store (signed in = everything signed in).

- **Browse "All":** `browseAll` (~L789) loads `tiktok.com/live`, waits for fresh lives (`feedInner` ~L934: "more" every 3 s, max 8
  asks, `MORE_GAP_MS`), optional "Top now" warm-up, then sorts (Most / Fewest / TikTok's order with `freshFirst`). Later pages come
  from RAM first (`browseAllRam`, round 14 F23).
- **More lives:** `more()` (~L1087) replays TikTok's own last `webcast/feed` address with the next cursor (`nextFeedUrl` ~L1117:
  copies **every** parameter of the page's address except the signature, then puts `max_time` / `cursor` / `offset` from the last
  answer). The replay is a plain XHR in the page (`__tlGet`, bridge.js ~L726), unsigned. Rooms come back through the page's XHR
  hook (`harvest`, bridge.js ~L100) into `feed` (max 4000, kept 30 min). The **harvest** thread (`HelperService.harvestLoop`
  ~L609) keeps asking while Browse is open: every 4 s, doubling to 30 s when asks bring nothing, stops after 4 empty asks or 10 min.
- **Account:** `checkAccount` (~L2772) reads `passport/web/account/info` every 15 min → IN / EXPIRED / UNKNOWN (UNKNOWN counts
  as usable). `forYouLives` (~L2811) opens `tiktok.com/foryou`, scrolls 6 times, reads `api/recommend/item_list` items whose
  author has a `roomId` (Reco.fypLives), looks up to 20 of them (signed), every 10 min at most. `followingLives` (~L2680) = rooms
  seen with `follow_status` > 0 plus favorites looked up.
- **Topics / backup searches:** `topicInner` (~L1215) loads `tiktok.com/search/live?q=WORD` pages one after another and pools
  what their answers carry.

Tablet (`PlayerActivity.java`, `BrowseView.java`, `Reco.java`, `Taste.java`):

- `applySource` (PlayerActivity ~L1924): `Reco.source(signed, acct, check, lives)` → ACCOUNT unless not signed in / expired /
  check / empty list. ACCOUNT → `loadAccountPicks` (~L1975: `/following` each minute, `/foryoupage` each 10 min) and, with ⚙
  "Order the rest by what TikLive learned" on, learned picks below them. BACKUP → `loadBackupPicks` (~L2036): one `/topic?t=p:w1,w2,..`
  search of up to 4 learned words, at most every 10 min.
- Order in "For you": `Reco.rank` → ◉ followed, ✦ For You page, ✧ backup, then the rest (Taste order when tuning is on).
- `Taste`: per creator watch seconds (max 200 creators) + up to 3 title words after 20 s on a live; favorites count 300 s;
  "Not interested" words cost 3 points; `score = 3 × min(3, seconds/300) + 2 if a top word matches − penalty`.

---

## 2. More lives, faster, bigger batches (question 1)

### 2.1 R1: measure what the feed really returns (do this first)
In `Js.seen` (~L3083) next to `feed address names`, log the **values** of a short allow-list only (none of these are secrets):
`is_non_personalized, user_is_login, channel_id, count, req_from, content_type, region, priority_region, app_language, max_time`
(the last only as "present"). Never log `msToken`, `X-Bogus`, `X-Gnarly`, `device_id`, `odinId`, `verifyFp` or cookies. Example
line: `feed params: is_non_personalized=false user_is_login=true channel_id=86 count=6 req_from=...`.

In `Js.page` / `harvest`, count rooms per feed answer and keep a rolling average: `feed answer: 6 rooms (2 new), has_more true`.
Also log per Browse session: rooms with `follow_status>0` seen, viewer-count quartiles of the fresh page, and for topic/search
pages the HTTP status and room count of each search answer (`search cats: http 200, 0 rooms, status_code X`).

Test: unit test the allow-list filter (a URL with every name → only the allowed values out, secrets never). Device: Tj sends
the phone log after one Browse; read `feed params:` and `feed answer:`.

### 2.2 Bigger feed pages (after R1 shows `count`)
If the page's own `count` is small (web pages often ask 6-20), `nextFeedUrl` can put a larger `count` (try 20, then 40) into
the **replay** only. Guard it: if an answer with a raised count comes back with fewer rooms than the page's own, 4xx, or a
`status_code` != 0, fall back to the page's count for the rest of the session and log it. Pure helper `replayCount(pageCount,
lastGood, lastAnswerSize)` with a unit test. Risk: TikTok may cap or flag odd counts; the shared 403/429 back-off (TikTokWeb.Backoff)
already protects the account.

### 2.3 R5: searches as page API calls, in parallel
Today each topic word costs a page load (5-8 s, plus the page's own sockets) and runs one after another. Instead, from whatever
TikTok page is open (`ensurePage`), call TikTok's live-search answer directly with `__tlApi(id, 'GET', url, '', sign=true)`
(the same path `/videos` and `/users` use: page cookies, msToken, `frontierSign` X-Bogus when present):

- candidate address (unproven, to confirm in the phone's "seen" list while a `search/live` page is open):
  `https://www.tiktok.com/api/search/live/full/?keyword=WORD&offset=0&count=20&from_page=search&web_search_code=...` built from the
  page's `apiTemplate` common parameters (TikTokBridge already keeps `apiTemplate`, see Js.seen).
- Outside sources say live search gives **one page per keyword** (about 30 rooms, later offsets empty: apify mu0i/tiktok-live-scraper
  notes). So batches come from **more keywords**, not deeper paging: expand each topic into 6-12 variants (e.g. Cats → cats, cat,
  kitten, kitty, catsoftiktok, meow, 🐱 words) and run 3-4 calls at once, at most ~1 per second overall, stop a word that gives 0
  twice (`searchDeadUntil` already exists per topic: make it per word).
- Parse with the existing `walk`/`Room.parseAny` (search rooms are JSON strings in `live_info.raw_data`; `liveBySearch` marks them
  live).
- Why Cats gave 0 signed in (Tj's log): unknown. Candidates to check with R1's search log: the search page showed a check or a
  "sign-in/consent" interstitial; the live tab is filled by a request the page makes only when scrolled into view (hidden WebView);
  `acceptSource` dropped the answers because their address contained "feed"; or the search answer moved to a name `harvest`'s quick
  filter (`stream_url` / `liveRoom` / `user_count`) does not match. A direct API call removes the page-layout part of the doubt.

Test: pure builder test for the search URL (encoding, no signature names copied), a parser test with a saved search answer
(add a sanitized sample to `app/src/test/resources` once one is captured). Device log: `search api cats: http 200, 27 rooms in
640 ms`.

### 2.4 R4: "more like this" from the watch page
`/watch` keeps the playing creator's live page open, signed in, video blocked (round 13 A3). That page loads TikTok's own next/related
lives (what swipe-up would show; on web the live page also lists "Recommended LIVE"). These rooms reach `Js.rooms` with `page =
"user:<name>"` and go into `found`, which is cleared on the next profile lookup.

Change: when `page` is the watch page, put rooms that are not the watched creator into a new small map `related` (max 200, 15 min),
mark them `pick = 4` (new `Room.PICK_RELATED`, shown as e.g. ⟡ "like what you're watching"), and serve them via `/feedinfo` or a
new `/related?since=` that the tablet polls while a live plays (once a minute, as `/watch` already does). Do not call
`__tlMore(1)` on the watch page: that moves the page to another live, so TikTok would no longer see the one Tj watches. Read only
what the page loads by itself, plus one replay of the watch page's own `webcast/feed` address if it uses one (R1's log of `seen`
on that page will show).

Ranking: in "For you", ⟡ goes right after ◉/✦ while the session is fresh; in the backup these are the best candidates of all.
Test: unit test the routing rule (page "user:x", room user y → related; room user x → found). Device log: `related while
watching @x: N lives`.

### 2.5 R6: slimmer list pages, bigger pages
Since 13b the tablet's open path asks the phone `/room` (signed lookup first) for fresh streams anyway. So lists can carry
`streams` for only the first 8 rooms of a page (fast start for what's on screen) and none for the rest; `Room.toJson(forQuality)`
gets a `withStreams` flag. Then raise the tablet page from `n=40` to `n=100` (PlayerActivity ~L1819) and the grid's prefetch
distance (round 14: next page asked 12 cards ahead) can stay. Measure: answer bytes and ms in `browse page from=N: M lives in X ms`
(already logged) before/after. Risk: a live whose stream address was in the list starts ~0.5-1 s later; keep streams for the
first rows and for picks (◉ ✦ ⟡) to avoid that.

### 2.6 R7: batch liveness
TikTokLive-style libraries use `webcast/room/check_alive/?room_ids=ID1,ID2,...` (batch; answer `data[] {alive, room_id}`), outside docs
list a batch version too (dev.to TokInsight article). For favorites/followed/learned creators whose last room id is known, one signed
call (`signedOnce`-style, from the page) checks up to ~50 at once; only the alive ones then get a full lookup for streams. Room ids
change each time a creator goes live, so creators without a fresh id still need the per-user lookup (api-live). Keep the existing
4-at-a-time path as fallback. Log: `check alive: 40 asked, 7 alive in 900 ms`.

### 2.7 Small speed items
- Warm start: when the tablet sends `/wake` (TikLive opened), let the phone start a 30-60 s harvest if the LIVE page is the open
  page anyway, so Browse's first page comes from RAM. Battery cost is the same as opening Browse a few seconds later; skip it
  when the phone's battery is under ~20% (LinkMeter/phone state) or the last opening didn't open Browse.
- The "Top now" warm-up (up to 4 extra rounds before the first page) delays the first page by up to ~20 s when sorting by
  viewers; for "For you" it's already skipped. Consider always showing the first page at once and re-sorting in place when the
  warm-up ends (BrowseView already merges).
- Keep one-heavy-page-at-a-time: the For You page reading still takes the page (30-50 s). With R5's API calls, the For You items
  could be read with `api/recommend/item_list` called directly in the open page (signed) instead of loading `/foryou` (unproven: the
  endpoint wants many page parameters; try with `apiTemplate`), which would stop it from ever blocking the LIVE page.

---

## 3. Are TikTok's own recommendations coming through? How to tell (question 2)

### 3.1 What we know
- Signed in: true, and the feed address contains a parameter named `is_non_personalized` (seen in Tj's log). Its **value is not
  logged** (see R1). On TikTok web this parameter appears on many requests; `false` is normal for a personalized signed-in session.
  If it is `true`, TikTok is serving a non-personalized feed (TikTok offers a non-personalized feed option; also possible if the
  page was built before the session cookie was valid).
- `nextFeedUrl` copies the page's value into every replay, so whatever the page says, all of "more" says too.
- The account check (`passport/web/account/info`) and the page's app-context user are unproven names; UNKNOWN is treated as
  signed in (Reco.state). So "Source: your TikTok account" can show even if TikTok never confirmed the session.
- The For You page path depends on `author.roomId` / `liveRoomInfo` in item lists (unproven). If it reads 0 every time,
  `for you page: N videos read, 0 creators said live` will say so.

### 3.2 R2: a personalization health score (phone), replacing the yes/no rule
Compute per Browse session on the phone (pure function in Reco, unit-tested), send as `ph` (0-100) and `phWhy` in `/feed` and
`/ping`:

| Signal | Healthy | Bad sign | Weight |
|---|---|---|---|
| Account check | IN with a handle | EXPIRED / OUT; UNKNOWN for > 30 min | gate (0 if EXPIRED/OUT) |
| `is_non_personalized` value (R1) | `false`/absent | `true` | −40 |
| `user_is_login` value (R1) | `true`/1 | `false`/0 while the cookie is there | −40 |
| Followed lives in the LIVE feed (`follow_status>0` per 100 rooms) | > 0 when Tj follows anyone live | always 0 over 3 sessions while `/following` finds live follows | −15 |
| For You page | items read > 0 | 0 items 3 readings in a row (page broken or check) | −15 |
| Feed looks generic | mixed viewer counts | the fresh page's median viewers far above the session's search/related lives (generic "top" feed) | −10 |
| Agreement with Tj's taste | ✦/feed lives overlap Taste words or creators at least as often as a random LIVE page does | far below | −10 |
| Refusals | none | 403/429 back-off or check this session | −20 |

Thresholds: ≥ 60 = account mode; 30-59 = blended; < 30 = backup. Show the reason in the source line ("Source: blended, because
TikTok's feed looks the same as signed-out (is_non_personalized=true)").

Optional and stronger, if R1 shows the generic-feed question is open: once a day, compare the signed feed's first 60 lives with a
signed-out sample (a plain request from the tablet or phone without cookies, if TikTok still serves the feed signed-out; it
may not). Jaccard overlap > 0.6 = the account changes little. Costs one request; skip if TikTok refuses signed-out feeds.

### 3.3 R3: judge by what Tj watches (tablet), and blend automatically
Per source (◉ followed, ✦ FYP, ⟡ related, feed-in-TikTok-order, ✧ backup), keep in Prefs (small, decayed weekly by half):
impressions (card shown ≥ 1 s on screen), opens, watch seconds, quick skips (< 5 s), favorites, chats. Score per source =
`(opens/impressions) × median watch seconds`, with a Beta prior so a new source isn't judged on 3 cards.

Blend: fill the "For you" grid by interleaving sources with weights from Thompson sampling on those scores (team-draft
interleaving is the textbook way to compare two rankers fairly on the same screen). With R2:
- health ≥ 60: account sources get at least 70% of slots, backup ≥ 10% (keeps learning, shows Tj alternatives);
- 30-59: weights decide freely;
- < 30 or empty: backup 100% (today's behaviour).
This answers "automatically works if the app detects that the TikTok algorithms are not coming through" on two levels: the
phone's signals (R2) and Tj's own behaviour (R3). Log once per session: `sources: ✦ 12% open, 85 s median; ✧ 20% open, 140 s →
weights ✦ 0.45 ✧ 0.35 ...`.

Tests: pure `Blend.pick(weights, rng)` and `SourceStats` decay/prior tests; a seeded interleave test that every source gets its
share within ±5% over 1000 slots.

---

## 4. A better backup recommender (question 3)

Goal: finds lives Tj would like **from his usage**, works with or without the account, light enough for the Go tablet (score
a few thousand rooms in < 50 ms).

### 4.1 Candidates (where lives come from), most important first
1. ⟡ Related lives from watch pages (R4): TikTok's own "more like this", even when the account feed is generic.
2. Learned creators: the top ~60 creators by affinity (watch seconds, favorites, chats) checked for live status: batch (R7) where
   a room id is known, else rotated like favorites (40 per minute, round 12).
3. Learned searches, many and parallel (R5): top 8-12 learned terms (words, hashtags, room categories), each a live-search API
   call, at most every 5 min per term, 3-4 at a time.
4. Tj's standing interests as fixed seeds: GTA 6, cats (topics exist), plus the ♀ preference (his "♀ first" filter and marks).
5. The LIVE feed itself (signed or not), re-ranked.

### 4.2 Features per room (all from data the phone already has or can log)
- Words of title + nickname (existing `Taste.words`), **hashtags** separately, and TikTok's room category if present
  (webcast rooms often carry a `hashtag` {title} or game tag; not parsed by `Room.parseAny` today: confirm with one room dump in
  `/diag`, then add `Room.cat`).
- Creator id (affinity).
- Viewer band: 0-20, 20-100, 100-500, 500-2k, 2k+. Tj said he wants "average, not necessarily big popular streamers": learn his
  preferred bands from what he watches long instead of a fixed rule; default prior favours 20-500.
- ♀ mark / gender guess (Room.gender, name guess) when Tj uses "♀ first".
- Language/region of the title (cheap script check: Latin, Arabic, Cyrillic, CJK...); skip lives in languages he never watches.
- Freshness (minutes since seen) and whether it came from ◉/✦/⟡ (TikTok's signal as a feature, not a gate).

### 4.3 Learning
- Positive: watch ≥ 60 s (weight grows with log of seconds), favorite (= 5 min today: keep), chat sent, follow.
- Negative: quick skip < 5 s **counts a little** when it repeats (today it teaches nothing, round 14 F26: right for one skip, but
  three quick skips of lives sharing a word/category say something), "Not interested" (exists: −3 per word, hide creator).
- Time decay: half-life ~14 days per feature, so old phases fade.
- Model: a per-feature weight table (naive-Bayes-style log-odds, or a tiny online logistic regression with SGD; both are a few
  hundred lines of plain Java, no libraries). Inputs above, output a score. Keep the current `Taste` file format readable (migrate
  into a new `Taste2` prefs key; keep the old one until the new one has data).
- Exploration: + a small UCB bonus for creators/categories seen few times, so the backup doesn't only re-show known creators.
- Variety: when filling the grid, at most ~3 in a row from the same category/creator family (a simple MMR-style pass).

### 4.4 Where it plugs in
- `Taste.sort` → `Taste2.sort(rooms, ctx)` (same call sites; BrowseView rebuilds ~L737/L884 use `Reco.rank` first, then Taste).
- `loadBackupPicks` (PlayerActivity ~L2036): from one 4-word search every 10 min to the candidate plan in 4.1 (phone side: a new
  `/picks?terms=...&creators=...` that runs R5/R7 in one request and answers a merged, de-duplicated list marked ✧).
- The source line and ⚙ "Learned: N creators · words" stay; add "Learned categories" and "Preferred size: 20-500 viewers".

### 4.5 Risks
- More signed calls = more chance of 403/429 or a check. Keep everything behind the existing shared back-off
  (`TikTokWeb.Backoff`, `noteRefused`) and the one-request-per-~second budget. Tj accepts account risk, but a check blocks the whole
  helper until he passes it.
- Phone battery: parallel API calls are cheaper than page loads (no page, no sockets), so R5 likely saves battery overall; R4 costs
  nothing new (the page is open already for `/watch`).
- Tablet memory: stats and weights are small (< 50 KB); bigger pages (R6) mean more Room objects: keep the grid cap (2000).

---

## 5. Build plan for the next session

1. **Round A (diagnostics, release):** R1 logs (feed values allow-list, rooms per answer, follow counts, search answer status,
   one sanitized room JSON's top-level keys in `/diag` for categories). Unit tests for the allow-list. Release; ask Tj for both logs
   after one Browse, one topic (Cats), one live watched > 2 min.
2. **Round B (detection + blending):** R2 score on the phone (`Reco.health(...)`, pure), `ph` in `/feed` `/ping`; R3 stats and blend
   on the tablet; source line shows mode and reason.
3. **Round C (finding more):** R5 search API (with the variant lists per topic), R4 related lives, R7 batch alive, R6 slim pages.
4. **Round D (backup v2):** section 4 (`Taste2`, candidates, exploration, variety), migrate Taste.
5. Each round: independent review (as rounds 10-14 did), CI green on a branch build (`build.yml` dispatch), release by
   fast-forwarding main, update HANDOFF.md.

Log lines to look for on the devices: `feed params:`, `feed answer:`, `search api <word>:`, `related while watching @x:`,
`check alive:`, `health: N (reasons)`, `sources: ... → weights ...`, `browse page from=N: M lives in X ms`.

## 6. Open questions only the logs can settle
- Value of `is_non_personalized` / `user_is_login` in the signed-in feed address.
- How many rooms a feed answer holds and whether a raised `count` is honoured.
- Whether the live-search API answers signed in from the WebView, and why the Cats search page gave 0.
- Whether the watch page loads related rooms by itself (and through which address).
- Whether `check_alive` answers on the web host for a signed-in page.
- Whether TikTok's room JSON carries a category/hashtag field we can learn from.

## Sources
- Code: tjshea90/TikLive main a95cb51 (HANDOFF.md, docs/ROUND10_DATA.md, docs/ROUND13_PLAN.md, the files named above).
- Live search gives one page per keyword (about 30 rooms): https://apify.com/mu0i/tiktok-live-scraper.md
- Batch room liveness (`webcast_room_check_alive_batch`, room_ids comma separated): https://dev.to/tokinsight/how-to-scrape-tiktok-livewebcast-room-data-via-tokinsight-api-56jl
- Both are third-party descriptions of TikTok's unpublished web API, not TikTok documentation.
