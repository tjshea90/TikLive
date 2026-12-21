# TikLive round 15 – independent review, PHONE side

Scope: `TikTokBridge.java`, `assets/bridge.js`, `HelperService.java`, `PhoneLink.java`, `Pairing.java` (feed chains N2/C4,
search calls R5/N11, related R4, co-hosts N6, `/picks`, `/taste` + phone ranking N1, feed health, pacing, `/diag`, sleep).
Diff reviewed: `git diff 9322349..HEAD` on `claude/tiklive-round15-discovery` (HEAD 0c20c66), including the two audit fix
commits a200110 / 44683a5. Read-only: nothing was edited, built or run. Line numbers are HEAD's.

Summary: no crash or NPE found on the phone paths; locking around the new shared state (chains, related, catalog, search
counters, co-host queue) is consistent, every new map/list is bounded, no API > 29 is used. Two medium findings change
behaviour for the worse when TikTok answers differently (fail-unsafe), one medium regression of round 13's fresh-first
order, and a handful of low ones.

---

## M1 (medium) – "For you" ranked on the phone (sort 3) drops round 13's fresh-first order; with an untrained model the oldest kept lives come first

`TikTokBridge.browseAll`, L871-874:
```java
snap = liveOnly(feed.values());
sortRooms(snap, sort);
...
if (sort == SORT_NONE) freshFirst(snap, t0);
```
`sortForYou` (L981-983) returns without touching the list when the model is missing or not trained:
```java
if (m == null || l.size() < 2 || !m.trained()) return;
```
The tablet asks sort 3 as soon as the phone took ANY `/taste` (`PlayerActivity` L1821-1823: `phoneRanks && (prefs.tuneForYou() || ...) ? SORT_FORYOU`),
and `sendTaste` sends the model whether or not it is trained (L2799-2818, `phoneRanks = true` on the first ok). `tuneForYou`
is on by default. Before round 15 "For you" asked sort 0 (`phoneSort(ORDER_FORYOU) == 0`), which gets `freshFirst`.

What goes wrong: on a fresh install, after "Clear learning", or whenever the model has < 5 clear examples, the first page of
a fresh "For you" list is the `feed` map's insertion order: lives kept from earlier looks (`prune` keeps them up to
`KEEP_MS` = 30 min) come BEFORE everything the reloaded page just served. That is exactly the review M5 bug round 13 fixed
("TikTok's own order is the order of the FRESH page"); the tablet's own re-sort only reorders inside loaded pages, so the
first 40 cards are older and more often ended. With a trained model the old kept lives also compete equally with fresh ones.

Fix (smallest): apply the same rule for sort 3, after the sort (freshFirst is stable, so the model's order is kept inside
the fresh part and inside the kept part):
```java
if (sort == SORT_NONE || sort == SORT_FORYOU) freshFirst(snap, t0);
```
(If followed-first must win over freshness for a trained model, call it only when `phoneModel == null || !phoneModel.trained()`.)

## M2 (medium; trigger unconfirmed) – a 403 from an UNPROVEN call arms the shared 10-60 min pause, which also stops signed lookups (lives can't get streams)

Three new, unproven request kinds feed the shared `TikTokWeb.Backoff` on HTTP 403:
- extra feed chains (channels 87/42/1111006/86 that TikLive starts itself): `Js.reply` L4041
  `if (status == 403 || status == 429) noteRefused("http:" + status, "the feed repeat");` runs for every replay, including
  extra-chain ones; and bridge.js' XHR hook (L229 `refusedCheck(x.__tlu, x.status);`) reports the same 403 again as `feed`
  through `Js.refused` → `noteRefused`.
- the guessed live-search address (`searchApiUrl` fallback `/api/search/live/full/?...`) and copied templates: L3439
  `if (http == 403 || http == 429) refusedBy(http, "a live search");`

`Backoff.refuse` starts a 10-minute pause, doubled up to 60 min when refused again within 30 min. While it lasts
`lookupSigned` returns null at once (`... || backoffActive()) return null;`), the harvest returns "refused", feed replays stop,
and `health()` subtracts 20 (`backoffActive() || captcha`). Since round 13b TikTok gives stream addresses only to signed
lookups, so a single 403 on an experimental channel/search address can stop lives from playing for 10+ minutes. The chain is
only stopped after `CHAIN_REFUSED_STOP = 2` refusals and search after 3 bad answers in a row, so the pause can be armed (and
lengthened) more than once before the experiment shuts itself off.

Whether TikTok answers these with 403 (vs. 200 + status_code) is not known: that is the point of "UNPROVEN"; the brief
requires such code to fail safe, and this path does not.

Fix: for experimental calls, stop the experiment instead of pausing everything:
- `Js.reply`: if the replay's chain is not the main one (`c != null && !c.main`), on 403 call `c.stop("http 403")` and do NOT
  call `noteRefused`; keep the shared pause for 429 (a real "too many") and for the main chain. In bridge.js `__tlGet` mark
  the XHR (`x.__tlOwn = 1`) and skip `refusedCheck` in the XHR hook when it is set (Java's `reply` decides).
- `searchApi`: on 403 set `searchApiDeadUntil = now + SEARCH_API_DEAD_MS` at once and do not call `refusedBy`; call it only
  for 429.

## M3 (low-medium) – search calls that never answer never count against the API; each topic's first page can lose ~14 s every time

`searchApi` L3432: `boolean noAnswer = a == null, bad = !noAnswer && searchAnswerBad(...)`; `searchStrike` leaves the count
unchanged for "no answer", and the empty-batch stop (L3467) needs `answered.get() > 0`. So if the page never answers the
`__tlApi` call (fetch hangs, the call is dropped by a page wrapper, bridge.js not ready), `searchApiUsable()` stays true
forever and every first page of every topic spends the whole `apiMs` (L1398: `Math.min(waitMs - 6000, 14_000)` = 14 s
for the 24 s topic budget) waiting on calls that time out (`apiCall(..., Math.min(left - 500, 9000))`).

That time is also not taken off the page walk: after the API part, `topicInner` starts a fresh budget
(L1416 `long start = SystemClock.elapsedRealtime(), end = start + waitMs;`), so a topic can take 14 + 24 = 38 s, and
HelperService's feed fallback is squeezed (HelperService L979 `long left = 40000 - (...)` → about 2 s instead of 14 s).
When the search calls fail (the likely case for an unproven address) the old behaviour is therefore slower and its feed
fallback has almost no time.

Fix: (1) count a batch with `asked > 0 && answered == 0` as one bad answer (or stop the API for 30 min after two such
batches), and (2) walk with what is left: `end = start + Math.max(8000, waitMs - apiSpent)` where `apiSpent` is the API
part's elapsed time.

## L1 (low) – catalog creators are marked "checked" (skipped for 10 min) even when no lookup ran

`picks()` L3607-3610:
```java
while ((u = todo.poll()) != null && SystemClock.elapsedRealtime() < until - 2500) {
    if (!pageReadyNow() || !paceSigned()) break;
    Room r = lookupSigned("@" + u, until - SystemClock.elapsedRealtime(), false);
    catalog.checked(u, SystemClock.elapsedRealtime());      // only once it was really looked up
```
`paceSigned()` can sleep (the 800 ms clock is shared with search and co-host calls), after which `until - now` may be
< 2500; `lookupSigned` then returns null without any call (`ms < 2500`), as it also does when the page went busy, the
pause started or sign-in mode opened. The creator is still marked checked and left out for `CATALOG_RECHECK_MS` (10 min);
the comment says the opposite. Fix: re-check the time after pacing (`if (until - now < 2500) break;`) and call
`catalog.checked` only when a real answer came (`r != null`, or have `lookupSigned` report whether it asked).

## L2 (low) – co-host queue race and attribution

`cohostLoop` L3517 polls `null` and returns inside `synchronized (lock)`, but `cohostRunning = false; cohostQueue.clear();`
happens later in `finally` (L3546). A `cohosts()` call in between sees `cohostRunning == true`, queues names and starts no
thread; `finally` then clears them. bridge.js never resends those handles for that page (`cohostSaid`), so they are lost.
Also the loop keeps the `watched` it started with: names queued for the next live count against the old live's cap of 6 and
are logged as co-hosts of the old creator. Fix: set `cohostRunning = false` in the same synchronized block that sees the
empty queue (and only clear the queue on the early-return paths); pass `watched` with each queued name.

## L3 (low) – the phone's "For you" order is not the tablet's order (N1 says same class, same order)

`sortForYou` calls `m.sort(rest, null, ...)` with the model parsed from `Model.save()`. `save()` sends only the weights:
the half-hour "session" part (`recent`, N8 "two speeds of taste") is not sent, and `marks == null` means the tablet's
♀/♂ creator marks (`prefs.markOf`) are not used; only `r.gender`. Also only the 900 largest weights travel, so more
creators look "unknown" to `explore()` on the phone. Result: after a good GTA watch the phone's ranking does not lean GTA,
and the exploration slots differ from the tablet's. Not a crash; the item does not do what N1/N8 describe. Fix (if wanted):
send the session features (last 3 good watches with their age) and the marked creators with `/taste`, or document the
difference.

## L4 (low) – catalog file written at the first sighting after every start

`catalogSavedAt` starts at 0 (L3247) and `saveCatalog(false)` (L3276, called on every `rooms()` batch) compares
`elapsedRealtime - 0 >= 30 min`, which is true after any boot older than 30 minutes. So right after each load the first
sighting writes the ~0.6 MB file again. Fix: set `catalogSavedAt = SystemClock.elapsedRealtime()` in `ensureCatalog()`
after the load. (Related, not a bug: the Javadoc of `saveCatalog` still says "at most every 10 minutes".)

## L5 (low) – each search answer is parsed as JSON three times

`searchApi`: `Discover.roomsOf(text, 80)` (L3428), `searchAnswerBad` → `Discover.statusCode(text)`, and the log line calls
`Discover.statusCode(text)` again (L3436). Search answers can be hundreds of KB; on the phone this is wasted CPU per word
(up to 8 words per batch). Fix: compute `int sc = Discover.statusCode(text)` once and pass it to the bad-check and the log.

## L6 (low; unconfirmed) – if TikTok's fetch wrapper rewrites the address, the phone's own search answers are harvested as page data

`__tlApi` marks `own[url]` with the address it built; bridge.js' fetch hook (L201) recognises the call only by exact
address. If TikTok's page wraps `window.fetch` after bridge.js and adds parameters (X-Bogus, msToken, X-Gnarly) before
calling the original, `mine` is false: the answer goes through `harvest`/`B.seen`. On a creator's live page (`user:`),
`Js.rooms` then sends the search rooms to `related` (◈, "TikTok's own picks beside this creator", polluting the source
stats and the backup's related band), and `Js.seen` takes the phone's own call as `searchTemplate`. The mechanism is from
round 13b; round 15 adds the exposure. Unconfirmed: depends on wrapper order in TikTok's page (the round 15 A logs'
"search answer" lines while on a watch page would show it). Fix: mark own calls with a header or a query marker that the
hook can match after rewriting (e.g. compare `own` by `nextFeedUrl`-style key without signature values, as `replayKey` does
in Java).

## L7 (low, claims) – parts of N2 / N3 / N10 that HANDOFF lists as built are not in the code

- N2 step 4: rooms from TikLive's Following chain (42) are not marked ◉ and the Gaming chain does not feed the GTA interest;
  rooms of every extra chain go into `feed` in arrival order (they change "All"/TikTok's order).
- N10: the For You video page is slowed to every 45 min (`fypSlow`), but chain 87 is not used as the ✦ source instead.
- N3: the "response lift" signal is not implemented (no `Reco.lift`); feed health uses popularity, parameters, FYP reads and
  following agreement only.
None is a bug; HANDOFF's "feed chains (N2/C4) ... feed health (R2/N3/C3)" reads as complete. Either build them or say
"partly" in HANDOFF.

## Outside phone scope, noticed on the /taste path (tablet)

`PlayerActivity.sendTaste` L2821: `else if (w.startsWith("unknown") || ++tasteFails >= 2) { ... tasteUnsupported = true; }`.
Two transient failures (phone briefly unreachable, 8 s read timeout while the phone is busy) switch the taste upload off for
the whole run, so the phone keeps ranking with a stale model. Consider counting only "unknown"/refused answers, or resetting
`tasteFails` after a successful `/ping`.

---

## Checked and fine (no finding)

- C4 fix: `Js.seen` / `Js.page` / `Js.reply` key everything by `channelOf(abs)`; a replay's cursor stays in its channel's
  chain; `isOurReplay` compares without signature values (incl. `a_bogus`), and `recentReplays` (32) survives a fresh look.
  Fresh looks reload the page, so late answers of old XHRs are aborted.
- Extra chains: started once per look from the main template (`chainStart` drops cursor and signatures, refuses templates
  without `channel_id`), at most 3, each at most every 6 s, stopped after 3 empty / 4 stale / 2 refused answers (never the
  main one); `anyMore()` only counts an extra that still brings new lives. Request rate stays ≤ main + 1 extra per `more()`.
- `/taste`: body read by Content-Length with an 8 s timeout, `Capped` 16 KB stream, 14 000 limit vs. `Model.save()` ≤ ~11 KB
  of ASCII (so char vs byte length cannot differ), damaged text gives a seeded, untrained model (TikTok's order).
- Phone model threading: `sortForYou` runs under the bridge lock and `synchronized (m)`; the catalog scorer only reads
  weights; the phone never calls `learn`. `Room.feats` is volatile.
- Catalog: every method synchronized, LRU 5000, temp-file + rename, load off the JS thread (picks loads synchronously on its
  worker), `checkedAt` not persisted (elapsedRealtime safe).
- `/picks`: isWork (CPU hold ≤ 45 s), stale-opening check applies, busy/stopped checks, 30 s budget under the tablet's 50 s.
- Co-hosts: bridge.js excludes supporter/army/rank/gift messages, ≤ 6 handles a message, one send per 30 s, watched creator
  excluded; Java: one signed lookup per 30 s, ≤ 6 per live, `mayLoad=false`, retried after 20 min, Throwable caught.
- Search calls: 2 threads, shared 800 ms pace, per-kind generation stops older batches, Throwable caught, `a[2]` only read
  when an answer exists; `apiReplies` cap 32 and removal in `finally`.
- Bounded state: `related` 200 + 15 min, `cohostTried` 200, `searchApiTopicAt` 40, `replayCh` / `recentReplays` 32,
  `roomKeysLogged` (≤ 5 kinds from bridge.js), Stats deques; `sleepTrim` clears `related` and saves the catalog.
- `/diag`: discovery block cut to 260-char lines / 4.5 KB and placed last; `ws methods` and `room fields` log only on change.
- No Java API above level 29 in the new code (`removeIf`, `String.join`, `merge`, `parseUnsignedLong`, `Float.isFinite` are ≤ 26).
- PhoneLink: `meta[10]/[11]` guarded by `meta.length >= 12` (the tablet allocates 12); `parseRooms` skips damaged entries;
  `postText` sends the key, fixed length, closes the connection.
- Tests (`Round15FindRankTest`, `Round15AuditTest`) match the code they test (chainStart, extraChannels, Chain stops,
  replayKey, searchApiUrl/searchAnswerBad/searchStrike/isLiveSearchUrl, fypLow). None covers M1 (sort 3 + freshFirst) or
  M2 (403 handling); add one for each fix.
