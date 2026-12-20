# Round 13 (Tj, 2026-12-20): Browse from Tj's own TikTok account first, TikLive's learned picks only as a backup

Tj's words (Claude Duet, 2026-12-20 01:12 UTC): "I don't care about losing my account. Use the account as much as possible
for real live recommendations and the algorithms to find me streams I like, plus the for you page, use my account to its
full benefit. Also build a backup Recommendation system ... which learns from the live feeds and accounts I add you to
favorites or watch longest. This should only be a backup if the app can't use the tiktok account algorithms".

Started from main 2ad954e (= v1.0.28 + HANDOFF). Work branch `claude/tiklive-round13` (tj outlook account's thread).
Release = fast-forward `main` to the release commit (CI releases only from main pushes). Signing key/package unchanged.
Checks here: `/home/claude/tlcheck/check.sh` (javac vs android-all 15; media3/webkit errors filtered) + CI `build.yml`
dispatched on the branch (full unit tests + APK). No Android SDK here (dl.google.com blocked).

## Evidence for the design (read in the code, 2ad954e)
- Sign-in already exists on the phone (email page, QR from the tablet) and the helper WebView shares ONE cookie store, so
  every page the phone opens after sign-in is signed in (ROUND10_DATA: "Signed in, the LIVE feed the phone reads IS TikTok's
  personalised feed"). Decision: keep ONE signed-in store for everything (no separate WebView profile): Tj wants the account
  used for all browsing; a second profile only makes sense to keep browsing signed OUT, the opposite of the ask.
- But the default Browse order is Most viewers, which throws TikTok's personal ranking away; "For you" re-ranked with
  TikLive's Taste even when signed in; sign-in is labelled "optional, only needed to send chat".
- Following lives exist (`/following`, room follow_status). The For You VIDEO page is not read. Nothing checks that the
  session is still good (only that a sessionid cookie exists). TikTok only learns what Tj watches while chat is on (the
  chat poll opens the creator's live page, signed in).

## Work list (tick as committed)
- [x] A1 phone: account check: page data (`webapp.app-context`.user) + `passport/web/account/info` (unproven names); state
      in / expired / out / unknown with @name; in /ping and /feed; phone screen says "Signed in as @x" or "expired".
- [x] A2 phone: `/foryoupage`: opens tiktok.com/foryou signed in, reads `api/recommend/item_list` answers (author.roomId,
      liveRoomInfo), looks the lives up with the plain room lookup, answers rooms marked pick=2; at most every 10 min
      (cached), the LIVE page reopened after. Needs the key.
- [x] A3 phone: `/watch?u=`: opens the playing creator's live page (video blocked, signed in) so TikTok sees the watch.
- [x] A4 phone: Room.pick (1 following, 2 For You page, 3 backup pick) carried to the tablet; `/following` marks pick=1.
- [x] A5 phone: topic "p:w1,w2,.." (backup searches, one search per learned word).
- [x] B1 tablet: For you = the account when the phone is signed in and fine: TikTok's own order, followed lives (◉) and
      For You page lives (✦) first; one-time switch of the Browse order to For you; source line always on Browse.
- [x] B2 tablet: backup only when the account can't be used (not signed in, expired, a check, an empty list): Taste order
      + "p:" searches from learned words (✧), source line says why.
- [x] B3 tablet: Taste learns favorites (credit + words) and live favorites' titles; ordered search words.
- [x] B4 tablet: Settings "YOUR TIKTOK ACCOUNT": status, Let TikTok learn what I watch (on), follow-on-favorite, sign-in.
- [x] B5 phone screen: sign-in button says what it is for now.
- [ ] C tests, independent review (each finding checked in the code), fixes, CI green, release, HANDOFF.

## Independent review (fresh reviewer, every finding checked in the code here) and what was done
- H1 picks kept running after Browse closed and took the phone's page from the live just opened: FIXED (picksWanted flag +
  cancellable handle, closeBrowse/onStop/onDestroy stop them; /following?nopage=1 does no page work; the For You reading on
  the phone gives the page up as soon as a chat or /watch asks for a live, liveAskAt).
- M1 ✧ written onto the phone's shared feed rooms by a "p:" topic answered from the feed: FIXED (marked on copies).
- M2 one check or empty list wiped the account's picks: FIXED (kept while the phone is still signed in; dropped only when
  signed out or expired, and then the For You page is asked again at once).
- M3 For You lives up to 20 min old: FIXED (the tablet sends force=1 on its 10-minute gate; picks older than 10 min are not shown).
- M4 the For You reading stopped the phone's harvest: FIXED (asked only after the phone stops looking; the LIVE page is
  reopened after a reading).
- M5 "TikTok's order" was first-seen order of the 30-minute kept list: FIXED (fresh page's lives first, freshFirst).
- M6 the backup search ran whenever its word list changed: FIXED (once per 10 minutes, whatever the words).
- Low, fixed: source lines' wording, the account check's pause after an answer, uid-only page user, account marks dropped on
  sign-out / a new sign-in, watch pings at most once a minute and restarted when the setting is switched back on, ✧ mixed by
  learned score (not above the most-watched creators), more words asked before the a-z filter, the order pill set before
  Browse is built, battery note on the setting, For You answers not parsed after leaving the page.
- Low, left: the account check can add up to 4 s to the first All page once per 15 minutes (well inside the tablet's 35 s);
  the first /watch may log "busy" (the next minute's ask opens the page).
- Unproven against TikTok (logged so the next round can tell): the page's app-context user, passport/web/account/info,
  author.roomId / liveRoomInfo in api/recommend/item_list, and whether a hidden live page with video off counts as watching.

## Round 13b (playback): see HANDOFF.md. Review 2 verdicts: H1 Round8Test fixed; M1 signed room/info chained after api-live
with no streams; M2 load() sets "loading" at once and the For You reopen moved after its lookups; M3 touch() in signed
lookups; M4 /room uses the signed lookup only on a ready page; M5 the live-page fallback whenever not ended and no streams;
L1 a signed "ended" is not replaced by a plain "live, no streams"; L2 no B.seen for the phone's own requests; L3 the
webcast host from any webcast*.tiktok.com; L4 403/429 from signed lookups pause like other refusals. L5, L6, L8 left.
