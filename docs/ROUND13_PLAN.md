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
- [ ] A1 phone: account check: page data (`webapp.app-context`.user) + `passport/web/account/info` (unproven names); state
      in / expired / out / unknown with @name; in /ping and /feed; phone screen says "Signed in as @x" or "expired".
- [ ] A2 phone: `/foryoupage`: opens tiktok.com/foryou signed in, reads `api/recommend/item_list` answers (author.roomId,
      liveRoomInfo), looks the lives up with the plain room lookup, answers rooms marked pick=2; at most every 10 min
      (cached), the LIVE page reopened after. Needs the key.
- [ ] A3 phone: `/watch?u=`: opens the playing creator's live page (video blocked, signed in) so TikTok sees the watch.
- [ ] A4 phone: Room.pick (1 following, 2 For You page, 3 backup pick) carried to the tablet; `/following` marks pick=1.
- [ ] A5 phone: topic "p:w1,w2,.." (backup searches, one search per learned word).
- [ ] B1 tablet: For you = the account when the phone is signed in and fine: TikTok's own order, followed lives (◉) and
      For You page lives (✦) first; one-time switch of the Browse order to For you; source line always on Browse.
- [ ] B2 tablet: backup only when the account can't be used (not signed in, expired, a check, an empty list): Taste order
      + "p:" searches from learned words (✧), source line says why.
- [ ] B3 tablet: Taste learns favorites (credit + words) and live favorites' titles; ordered search words.
- [ ] B4 tablet: Settings "YOUR TIKTOK ACCOUNT": status, Let TikTok learn what I watch (on), follow-on-favorite, sign-in.
- [ ] B5 phone screen: sign-in button says what it is for now.
- [ ] C tests, independent review (each finding checked in the code), fixes, CI green, release, HANDOFF.
