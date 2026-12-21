# Round 15 review: tablet UI side (BrowseView, PlayerActivity)

Scope: `git diff 9322349..HEAD` (branch `claude/tiklive-round15-discovery`, HEAD 0c20c66): how Browse uses the modes, the blend, /picks, sort 3, the grid keeping its place, co-hosts and related lives, source marks and event logging, what runs when TikLive leaves the screen, and the calls into Model, Reco, PhoneLink and Events. Read-only; nothing in the repo was changed. Each finding below was checked in the code. Line numbers are at HEAD.

## Findings

### T1 (high): a /picks answer wipes the account's ◉ followed lives from For you

Where:
- `PlayerActivity.java:2135`: `else if (r.pick == Room.PICK_FOLLOWING || r.follow > 0) fol.add(r);     // audit: ◉ stays ◉, not ✧`
- `PlayerActivity.java:2164`: `if (!fol.isEmpty()) browse.mergePicks(notHidden(fol), Room.PICK_FOLLOWING, t, false);`
- `BrowseView.java:541` (mergePicks, removal loop): `if ((e.getValue().pick == kind && !keep.contains(e.getKey())) || at == null || now - at > PICK_KEEP_MS) {`

What goes wrong: `mergePicks(rooms, kind, …)` *replaces* every held pick of that kind. In ACCOUNT mode with "tune" on (the default), `loadAccountPicks` merges `/following?n=40` (up to 40 ◉ lives). Its completion then calls `loadBackupPicks()` (line 2089). The phone's `copyAs` (`TikTokBridge.java:3653`) marks every followed creator in /picks as `PICK_FOLLOWING`, whether it came from related lives, the catalog or a search. Catalog creators are ones Tj watched, so many of them are followed. So `fol` is often non-empty but holds only 1-3 lives. Merging it as kind FOLLOWING then removes every other ◉ pick that came from /following.

Those ◉ lives that the feed page did not bring leave the For you grid until the next /following ask, and that ask runs only on the next fresh list (⟳, or reopening after 60 s) or when the phone stops looking. The same happens in backup mode while the phone is still signed in (review M2 keeps the account's picks there on purpose, and this merge removes them). This breaks round 13's "◉ accounts you follow first".

Fix (smallest): merge `fol` without replacing. Either skip it when `browse.accountSource()` is true (/following already brings them), or merge the union, for example `fol` plus the currently held FOLLOWING picks that are still fresh. Another way: a `mergePicks(..., boolean replace)` overload whose removal loop skips `pick == kind` when `replace` is false.

### T2 (medium): quick swipes are taught as strong "no" examples and count toward "trained"

Where: `PlayerActivity.java:2892` `boolean fromBrowse = "browse".equals(watchKind);` and `:2909` `teach(r, false, fromBrowse && watchLiveSecs < 8 ? 1 : 0.3, hour, src);`

What goes wrong: the comment says a clear no is "only for a card Tj chose in the grid (a live swiped past was served, not chosen)". But `kind` stays `"browse"` for every live swiped to from a grid pick: `browsePick` sets it at line 2394, `step()` never changes it, and the `/feed…&ram=1` continuation keeps it. So every grid live swiped past after 2-8 s gets a weight-1 negative. In `Model.learn`, `weight >= 1` also does `examples++`. A few quick swipes therefore make `model.trained()` true, and For you switches from the Taste order to the model order. That model would then be built mostly from served-and-skipped lives, pushing down their creator, words, tag, band and `g:f`. Over time that works against the day-one seeds (GTA, women).

Fix: remember which live was actually tapped. In `browsePick`, set `chosenKey = keyOf(list.get(pos))`. In `watchStart`, set `watchChosen = "browse".equals(kind) && keyOf(r).equals(chosenKey)`. Use `watchChosen` instead of `fromBrowse` in the weight at :2909.

### T3 (medium): per-source plays are counted everywhere, but looks only in All + For you, so the R3 verdict and the blend are skewed

Where: looks: `PlayerActivity.java:2868` `if (forYou && browse.firstLook(k)) { st.look(srcOf(x)); srcDirty = true; }`. Plays: `:2903` `if (fromBrowse) { srcStats().played(src, good); srcDirty = true; }`.

What goes wrong: `played()` adds `seen += 1` (and `good += 1`) for any live opened from any grid: a topic grid ("Cats"), the Most, Fewest or TikTok orders, and lives swiped to. The passed-over looks that balance it are counted only in All with For you. Plays from topic grids and other orders are mostly SRC_FEED, or a held ✦/◈/✧ pick through `srcFor`. Their good rate is then inflated by watches the skip-above rule never "looked" at. `Reco.outcomePenalty` (the "you like TikLive's picks more" test behind ACCOUNT → BLENDED) and the Thompson blend weights both read these counts. Correction C1 asked for the opposite: count a source by what Tj chose among the cards he saw.

Fix: at `watchStart`, record `watchForYou = "browse".equals(kind) && Topics.ALL.equals(pickTopic) && prefs.browseOrder() == Prefs.ORDER_FORYOU`, and call `played`/`goodLater` only when it is true (`pickTopic` is already set in `browsePick`).

### T4 (low): skip-above can teach "worse" against a card Tj opened earlier in the same list

Where: `PlayerActivity.java:2876`: `if (forYou) browse.firstLook(keyOf(tapped));`. The tapped card is marked as looked, but nothing marks it in `paired`.

What goes wrong: Tj opens card 3, watches it, comes back and taps card 10. Card 3 was never passed over, but it is above the new tap and not yet in `paired`. So `learnPair(tf(10), f(3), 0.2)` teaches against the creator he just chose.

Fix: also call `browse.firstPair(keyOf(tapped))` next to the `firstLook` call, unconditionally, so an opened card is never used as the worse card of a pair.

### T5 (low): two link failures switch /taste off for the whole run

Where: `PlayerActivity.java:2821`: `else if (w.startsWith("unknown") || ++tasteFails >= 2) { phoneRanks = false; modelSentVersion = v; tasteUnsupported = true; …`

What goes wrong: `sendTaste()` first runs when Browse is created at app start, and the code itself notes that the tablet often joins the hotspot a few seconds after the app opens. A connect timeout or a phone asleep behind LinkMeter is not an "older phone". Two such failures, for example at open and on a ⟳ two minutes later, set `tasteUnsupported` until the activity is recreated. Phone ranking (sort 3, N1) stays off even after the phone is back. This fails safe (TikTok's order), but N1 silently stays off.

Fix: mark the phone as unsupported only on an answer that starts with "unknown". For other failures, keep the 2-minute retry, or reset `tasteFails` and `tasteUnsupported` in `phoneBack()` and when a Browse load succeeds.

### T6 (low): /picks failures other than the phone's own error never fall back to the old search topic

Where: `PlayerActivity.java:2143` `} catch (Exception e) { if (picksWanted) Diag.log("backup picks: " + e.getMessage()); }`. Only the `HelperError` branch sets `how = "topic"`. The fallback at `:2148` needs `how.endsWith("topic")`.

What goes wrong: a /picks call that times out (50 s), loses its connection or returns something that is not JSON leaves `how` as `""`. The old `/topic?t=p:…` search is then skipped. If /picks keeps failing that way, ✧ picks stop entirely instead of falling back to the v1.0.41 behaviour the brief requires.

Fix: in that catch, `if (picksWanted) how = "topic";`. The 10-minute `topicAt` throttle already limits the cost.

### T7 (low): in ACCOUNT mode, ✧ sit above TikTok's LIVE feed, but the source line says the reverse

Where: `BrowseView.java:831`: `if (mode != Reco.MODE_BLENDED) { backup = groups.get(2); groups.set(2, new ArrayList<>()); }`. Then `l.addAll(backup)` comes before `l.addAll(rest)`. The text at `Reco.java:311-312` is `"… · then TikTok's LIVE feed" + (tuned ? " ordered by what you watch; then ✧ TikLive's own picks)" …`.

What goes wrong: with the account healthy and tune on, all held ✧ picks (up to about 60) come before every LIVE-feed live (rank 4). The Browse line tells Tj they come after the feed. Either the code or the text is wrong. The order menu text ("✧ after those") is ambiguous.

Fix: decide which order is meant. To match the line, use `l.addAll(rest); if (backup != null) l.addAll(backup);`. Otherwise reword `modeLine`.

### T8 (low; device cost unconfirmed): the model sort of the whole grid runs on the main thread at every redraw

Where: `BrowseView.sortFor` calls `model.sort(l, gridMarks, …)` over the whole `shown` list (up to `MAX_KEPT` = 2000) on every `rebuild()`. That includes every page added while scrolling (`addAll`), each picks merge, each ♀ badge tap, `setSource`, and `setBlend`.

- The `setBlend` "same" check at `BrowseView.java:503` (`boolean same = this.mode == mode && blendSeed == seed && …`) is never true, because `applySource` passes a new `rng.nextLong()` every time. So every fresh For you list adds one more full redraw.
- `Model.explore` builds a string per candidate (`Model.java:317`: `long h = (r.user + "#" + day).hashCode() & 0xffffffffL;`), up to about 6000 per sort.
- On the tablet, `keyOf` is called per room for `srcFor`, and `Objects.hash` allocates an Object[] per room per sort.

I measured this locally (desktop JVM, 2000 rooms, warm feature cache): about 7-13 ms with JIT and about 77 ms interpreted. `explore` alone is about 16 ms interpreted. A cold sort (features built) took 47 ms with JIT and 478 ms interpreted. I did not measure the armv7 Go tablet. Tens of ms per redraw is plausible there, so a deep grid would stutter when a page arrives mid-fling. Every 4 hours the whole feature cache rebuilds at once (`hourOfDay / 4` is in the cache key).

Fixes (small):
- `explore`: hash without building a string, e.g. `long h = (r.user.hashCode() * 0x9E3779B1L ^ day) & 0xffffffffL`.
- `setBlend`: redraw only when `mode` or `weights` changed, not the seed, or keep one seed per Browse opening.
- Optionally keep the last sorted order and sort only when the inputs change.

### T9 (low): "keeps its place" loses the partial row offset

Where: `BrowseView.java:703`: `grid.setSelection(i)`.

What goes wrong: `setSelection` puts the card's row flush with the top of the grid. When a merge or a page moves the top card, the grid jumps by up to a row height. This now happens on picks merges too, not only on page adds.

Fix: before `rebuildNow()`, read `int top = grid.getChildCount() > 0 ? grid.getChildAt(0).getTop() : 0;`, then call `grid.setSelectionFromTop(i, top)`. `AbsListView.setSelectionFromTop` exists since API 21, and minSdk is 29.

## Checked and found sound (no finding)

- **Model threads on the tablet:** `Model` is used only on the main thread. That covers sort, learn, learnPair, save in `sendTaste`, `topTags` in `loadBackupPicks`, and `saveTaste`/`onStop`/`onDestroy`. Worker threads get only strings and lists.
- **Picks threads:** the picks threads post results to the main thread and check `destroyed`, `browse` and `picksWanted` there. `Taste.wordsCached` is locked.
- **Leaving the screen:** `onStop` sets `picksWanted` false and cancels `picksCall`. It also cancels the grid call and stops the feedinfo poll. `watchPing` stops itself on `!started`. The taste POST is one short call (3 s connect, 8 s read). The Events writer is one idle daemon thread. No new repeating timer survives `onStop`.
- **Outcome on leave:** `playEnded()` in `openBrowse`, `onStop` and `onDestroy` counts once (`watchCounted`) and later adds a good watch only once. ⊘ no longer makes a watch good, and ★ is not taught twice beyond the stated +2/+1.
- **Mode memory:** a gate goes to backup at once and comes back at once (`ms[3]`). Otherwise one counted step per 5 minutes, and health alone stops at BLENDED. `Prefs.modeState` validates what it reads.
- **Blend:** `Reco.interleave` always ends, also with NaN weights. Group indexes match `Reco.rank` (✦ → 0, ◈ → 1, ✧ → 2). The sample order in `applySource` matches.
- **mergePicks "a weaker kind never takes a stronger one's live":** correct as written, apart from T1, which is about a same-kind merge.
- **PhoneLink:** `postText` is ASCII-safe for `Model.save()` (the phone reads characters by Content-Length bytes, and the body is pure ASCII). It stays under the phone's 14 000-byte limit: at most 900 entries of about 12 characters each. `parseRooms` skips damaged entries. `meta[10]`/`meta[11]` are guarded by `meta.length >= 12`, and only `loadBrowse` passes a 12-slot array.
- **Unit tests:** the Round15FindRank and Round15Audit tests and the Round13 glyph-count change still describe the code as it is: `nextMode`, `blendWeights`, `interleave`, `outcomePenalty`, `goodLater`, the save/parse, variety and explore helpers, and `PICK_GLYPH.length == 4`. No test covers T1-T4. Each fix above can be tested as pure logic (a mergePicks union test, a chosen-versus-swiped weight helper).
