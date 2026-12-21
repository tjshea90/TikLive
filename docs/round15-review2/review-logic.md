# Round 15 review: shared logic (Model, Catalog, Reco, Taste, Events, Discover, Prefs, Room)

Reviewer: independent read-only review of `git diff 9322349..HEAD` on `claude/tiklive-round15-discovery` (HEAD 0c20c66),
including the first audit's fixes (a200110, 44683a5). Nothing in the repo was changed. Scratch checks were run in
`/tmp/rv` on copies of `Model.java` with stub `Room`/`Taste`/`Events` (desktop JVM, so timings are only relative).

Summary: no crash or data-loss bug found in the scoped classes. The maths is right (FNV-1a hashing, clamped sigmoid,
logistic SGD with lazy L2, half-life decay, Marsaglia-Tsang Gamma → Beta, Thompson draws, weighted interleave, Spearman with
tied ranks, hour-of-week masks with week wrap). Persistence fails safe: a damaged string gives a fresh seeded model, the
catalog is written to a temp file and renamed, and the event file is trimmed. The phone-side model is never changed after
it is parsed. Two medium findings are about whether the R3 and N3 signals measure what the studies say. Everything else is
low.

---

## Medium

### M1. Source stats (R3/C1) count plays the comparison never looked at, so ◉ and topic-grid plays inflate the "account" side
**Where.**
- `PlayerActivity.java:2394` `browsePick` sets `kind = "browse"` for every Browse grid: any topic and any order.
- `PlayerActivity.java:2722` `watchKind = kind;` (lives reached by swiping inherit it too).
- `PlayerActivity.java:2892-2903`:
  ```java
  boolean fromBrowse = "browse".equals(watchKind);
  ...
  if (fromBrowse) { srcStats().played(src, good); srcDirty = true; }
  ```
- Looks are counted only in All + For you, and never for pinned cards. `PlayerActivity.java:2858-2868`:
  ```java
  boolean forYou = Topics.ALL.equals(prefs.browseTopic()) && prefs.browseOrder() == Prefs.ORDER_FORYOU;
  ...
  if (browse.pinned(x)) continue;
  if (forYou && browse.firstLook(k)) { st.look(srcOf(x)); srcDirty = true; }
  ```
  `BrowseView.pinned` (`BrowseView.java:474-477`) returns true for ★ and for every ◉ in For you.
- `Reco.java:249` puts ◉ into the account side: `for (int i : new int[]{Events.SRC_FEED, Events.SRC_FOLLOW, Events.SRC_FYP, Events.SRC_RELATED})`.

**What goes wrong.** `Events.Sources` is meant to compare sources on the same footing: cards Tj passed over (skip-above)
plus cards he played, all from the For you grid. In practice:
1. A play from a topic grid ("Cats", "GTA") or from another order (Most, Fewest, TikTok's) adds `seen+1` and often `good+1`
   for that card's source. None of the cards he skipped on that screen are counted. Those sources' rates drift up.
2. ◉ cards are pinned, so they never get a "looked at" count. They only get `seen` when played, so ◉ shows a rate close to
   "share of followed plays that were good", which is high. `outcomePenalty` adds ◉ to the account side, so `acc` is
   inflated. The "you like TikLive's picks more" verdict (−15 health) then rarely fires, which defeats R3's purpose.
3. The Thompson draws for ✦/◈/✧ (`PlayerActivity.java:1975`) are biased the same way, by plays outside the For you
   comparison.

This does not crash anything. It biases the blend weights and the mode.

**Smallest fix.**
- Record whether the watch started in the comparison: in `watchStart`, set
  `watchCompared = "browse".equals(kind) && Topics.ALL.equals(pickTopic) && prefs.browseOrder() == Prefs.ORDER_FORYOU && (browse == null || !browse.pinned(r))`.
  In `playEnded`, use `watchCompared` instead of `fromBrowse` for `played()` and `goodLater()`.
- Drop `Events.SRC_FOLLOW` from the account list in `Reco.outcomePenalty`, since ◉ is never judged by looks. Add a unit
  test: with seen/good only for FOLLOW and BACKUP, the penalty is unchanged by FOLLOW.

### M2. The health score's "popularity order" (N3, −20) is computed on the feed map's order, not on TikTok's page order (impact unconfirmed)
**Where.**
- `TikTokBridge.java:878-882` (round A code, now fed into `Reco.health` by round 15 at `TikTokBridge.java:2897`):
  ```java
  for (Room r : feed.values()) { if (r.seenAt >= t0 && r.isLive()) v.add(r.viewers); if (v.size() >= 60) break; }
  double rho = Discover.popularity(v);
  ```
- `feed` is an insertion-ordered `LinkedHashMap` (`TikTokBridge.java:125`). A room seen again keeps its old slot
  (`TikTokBridge.java:3722`: `tg.put(r.key(), merge(old, r))` on an existing key does not move it). Rooms of the phone's
  extra chains (N2) probably land in the same map (not checked in detail).

**What goes wrong.** On a fresh Browse with `keep`, rooms TikTok shows again sit at their old places from up to 30 minutes
earlier, and only the new rooms follow in page order. The list that ρ is computed on is therefore not "the fresh page's
order". With extra chains it may also mix channels. `Reco.health` subtracts 20 when the last 3 ρ values are above 0.7
(`Reco.java:198-202`), and with `nextMode` two such lists move Browse to BLENDED. The signal can fire, or fail to fire, for
reasons that have nothing to do with personalisation. Unconfirmed: how often re-seen rooms are in a fresh page, and
whether the extra chains write into `feed`. The device log would show it.

**Smallest fix.** Compute ρ per feed answer, in answer order, for the page's own (main) channel only. That is where the
answer's rooms are parsed, in the `Js.page` handler. Push it with `Discover.STATS.popularity(...)`, and stop computing it
from `feed.values()`. Alternatively, keep a `List<Long>` of viewers in the order the fresh answer listed them.

---

## Low

### L1. Two transient `/taste` failures switch phone ranking (N1) off for the rest of the app run
`PlayerActivity.java:2820-2823`:
```java
else if (w.startsWith("unknown") || ++tasteFails >= 2) {
    phoneRanks = false; modelSentVersion = v; tasteUnsupported = true;
```
An exception from `PhoneLink.postText` counts as a failure: a Wi-Fi drop, the helper restarting, or a timeout while the
phone is busy. Two of them, about 2 minutes apart, set `tasteUnsupported = true` until TikLive is closed. "For you" then
falls back to TikTok's order on the phone (`PlayerActivity.java:1822`). The comment is right about an old phone that
drops the body. The trouble is that a healthy phone that blinks is treated the same way.
**Fix:** only `"unknown"` (an old phone) sets `tasteUnsupported`. On other failures keep `phoneRanks` as it was and widen
`tasteSentAt` (for example 10 minutes after 2 failures), or count only failures where the connection was answered but the
body was not read.

### L2. `Model.decay` truncates `examples`, so a lightly trained model "untrains" after a day or two
`Model.java:172`: `examples = (int) (examples * f);`. With a 14-day half-life, one day is f ≈ 0.952. For any value under 21
the cast drops exactly 1 a day. A scratch run confirmed 6 → 5 → 4 → 3. Once below `MIN_EXAMPLES` (5), `trained()` is
false: the tablet goes back to the Taste order (`BrowseView.java:803`) and the phone stops ranking
(`TikTokBridge.java:982`), until the next clear example. The order then flips back and forth.
**Fix:** `examples = (int) Math.round(examples * f);`, or keep a `double` count.

### L3. The tablet's own saved model keeps only the 900 largest weights
`Model.java:327-336` caps `save()` at `SAVE_MAX = 900`. The same `save()` is the tablet's own persistence
(`PlayerActivity.java:2941`, `Prefs.setModel`), not only the copy sent to the phone. Every time the tablet's process is
recreated, all smaller weights are lost. Scratch run: about 200 taps (each with up to 12 skip-above pairs) left 2,488
weights at or above 0.002, and 900 were saved. Measured effect is small: mean |score change| 0.03, max 0.14, and the
top-100 order kept 98 of 100. Low.
**Fix, optional:** save the tablet's own copy uncapped (every |w| ≥ 0.002, at most 4,096, about 40 KB) and keep the
900-weight cap for `/taste`.

### L4. `Model.parse` keeps the OLDEST 300 named features when more were saved
`seed()`/`seedFrom()` (`Model.java:182, 192`) add to `named` without the `MAX_NAMED` trim, which only runs in `learn()`.
With up to 200 Taste creators × 3 words, the first save after migration can hold about 600 names. `saveNamed()` writes
them in access order (least recent first), and `parse` stops at 300 (`Model.java:398`). The most recent words are dropped,
and those feed `topWords`/`topTags` (the search terms).
**Fix:** apply the same `while (named.size() > MAX_NAMED) remove eldest` at the end of `seed()` and `seedFrom()`. Or, in
`parse`, skip the first `lines - MAX_NAMED` lines instead of breaking at 300.

### L5. `Model.sort` re-hashes every feature string on every grid rebuild (tablet main thread; size on device unconfirmed)
`Model.java:113-116` (`score`) and `271-274` call `idx(f)`, an FNV loop over every character, for about 12 features per
live on each sort. Only the feature list is cached (`Room.Feats`), not the slot numbers. Scratch timing for 2,000 lives:
about 60 ms per sort interpreted (`-Xint`) and about 3 ms with JIT on a desktop; scoring is about half of that. On the
armv7 Go tablet, `BrowseView.rebuild` runs on each page merge, filter tap and picks merge, and this can be tens of
milliseconds of main-thread work (dropped frames). Unconfirmed on the device.
**Fix:** store `int[] idx` beside `list` in `Room.Feats` (computed once in `featuresCached`) and add `score(int[])`.

### L6. Catalog LRU is refreshed by lookups, not only by sightings
`Catalog.java:47` uses an access-ordered map, and `checked()` (`:129`) and `get()` (`:133`) call `map.get`. Each `/picks`
lookup of a creator who is not live moves that creator to "most recent", against the class comment ("the least recently
seen go first").
**Fix:** use an insertion-ordered map and do `map.remove(u); map.put(u, e);` in `see()`, or read with an iteration-free
`containsKey`/a separate `HashMap` index in `checked`/`get`.

### L7. Catalog "habit" test: one stream across local midnight counts as two days
`Catalog.java:92-95`: `daysSeen(e) >= 2` is true for a single stream from 23:00 to 01:00, which sets bits on two days of
the week. That creator is then "likely" every evening and costs a signed lookup (`PICKS_CATALOG` is 8 per `/picks`). This
is the case the audit tried to exclude.
**Fix:** when counting days, ignore a day whose only set hours are 0 (or 0-1) when hour 23 of the previous day is also set.
Or keep a small "distinct calendar days" counter updated in `see()` from `wall / 86_400_000` (local).

### L8. File robustness (catalog and event file)
- `Catalog.storeNow` (`Catalog.java:197-204`) renames without `getFD().sync()`. After a power cut the renamed file can be
  empty on some file systems, and the catalog (about 0.75 MB of history) is lost.
  **Fix:** `FileOutputStream fo = ...; ...; w.flush(); fo.getFD().sync();` before the rename.
- `Events.trim` (`Events.java:190`): if `renameTo` fails, the file stays over 1.5 MB, and every later `write()` copies
  750 KB again. That is wasted battery and I/O.
  **Fix:** if the rename fails, delete the original file (the history is not critical), or stop trimming for the rest of
  the run.

### L9. BLENDED's "every group at least 10 %" is not what `blendWeights` gives
`Reco.java:298-303` raises each weight to 0.10 and then normalises, so a floored group ends at 0.1/Σ (for example 0.091
with weights {0.9, 0.1, 0.1}). The test was loosened to match (`Round15FindRankTest.java:305`: `x >= 0.09`). Harmless.
Either fix the comment ("about 10 %") or apply the floor after normalising: give each floored group 0.10 and scale the
others down to 1 − 0.10·k.

---

## Tests: do they test the right things?

- `Round15FindRankTest` and `Round15AuditTest` match the code they target. I checked each assertion against the source;
  none of them asserts old behaviour. `Round15MeasureTest` changed only the report string. `Round13Test`'s rank values were
  updated for ◈ at 2.
- Gaps and weak checks:
  - **C1 has no test.** The study asked for "a source shown only at the top does not win against an equal source shown
    lower". The skip-above and source counting live in `PlayerActivity.noteOpen`/`playEnded`, so nothing tests them. That
    is also why M1 went unnoticed. A small pure helper, for example `Events.count(sources, shownSrcs, tappedIndex, pinned)`,
    would make it testable.
  - **The Beta/Gamma sampler is untested.** I read it and it is correct Marsaglia-Tsang. Add a seeded check that the mean
    of `betaSample(a, b)` is about a/(a+b) for a < 1, a = 1 and a > 1.
  - `theModelSavesSmallAndParsesBack`: `broken.bias == -1.4` also holds for a model that failed to seed, so it only proves
    "no exception". Assert a seed weight too, for example `broken.w[Model.idx("w:gta")] > 0`.
  - `varietyBreaksLongRunsOfOneTag`: the loop's `assertFalse(... && i < 4)` only checks i = 3, which the `assertEquals`
    above already covers. Assert instead that no run longer than 3 remains while a different tag is within reach.
  - `theModelSavesSmallAndParsesBack` tolerance 0.6: loose but fine given L3's measured 0.14.
  - No test of `Reco.health` with ρ from a real feed order (see M2). No test of `Model.decay` on `examples` (L2).

## Checked and fine (no finding)
- **Hashing:** FNV-1a with 32-bit wrap, folded, `& 0x7fffffff % 4096`. Collisions are expected at 4,096 slots by design.
  `explore`'s "unknown creator" test is approximate because of them; that is acceptable.
- **Learning:** `learn`/`learnPair` gradients and signs; bias clamp; L2 only on touched weights; NaN and Inf guarded at
  parse (`Float.isFinite` on bias, `!isNaN && |v| < 50` on weights). Learning bounds the weights (step at most 0.75).
- **Clock:** `today()`/`hourNow()` both use local time. Clock-back is handled in `Model.decay` and in
  `Events.Sources.decay`.
- **Thompson / interleave:** Beta(good+1, seen−good+4) matches the Beta(1, 4) prior. `interleave` always terminates and is
  deterministic per seed. ACCOUNT-mode normalisation holds at `acc` near 0.
- **Mode hysteresis:** `nextMode` gate memory and restore are correct. `Prefs.modeState` validation is safe.
- **Popularity correlation:** Spearman with mean ranks for ties; NaN when fewer than 5 counts or zero variance.
- **Catalog maths:** hour-of-week wrap (167 ↔ 0); 168-bit mask with `mask[2] &= (1L<<40)-1` at parse; one count per clock
  hour.
- **Catalog persistence and locking:** dirty flag reset and restored on a failed write; `STORE_LOCK` serialises writers.
  Every Catalog method is synchronized. The scorer runs inside the catalog lock and only reads model weights plus
  `Taste.wordsCached` (its own lock). No lock-order cycle was found (bridge → model → words; catalog → words).
- **Phone model and `/taste`:**
  - `phoneModel` is `volatile` and never changed after `Model.parse`; the sort holds `synchronized (m)`.
  - `Room.feats` is `volatile` and immutable.
  - The `/taste` body is pure ASCII (`m1;`, base-36 indices, digits), so reading `Content-Length` bytes as chars is safe
    there.
  - At most 900 entries is about 9-11 KB, under the 14,000 cap.
- **`Taste.wordsCached` lock:** correct. On the phone the 600-entry cache thrashes when 4,000 titles are sorted. That costs
  only the first sort, because features are then cached on the room.
- **`Events` writer:** single daemon executor; `clear` and `write` are ordered on it. `Sources` is used on the main thread
  only, which I checked at every call site.
- **API level:** no API above 29 in the scoped files (`Float.isFinite` is Java 8 and available on API 24+).
