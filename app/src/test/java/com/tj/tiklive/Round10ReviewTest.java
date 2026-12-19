package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Round 10 review fixes (docs/ROUND10_REVIEW_FIXES.md): the right page for a follow and a chat send, what a follow was
 * before, chat results that may have posted, the shared pause after TikTok refuses the phone, repeats of one press,
 * media redirects. Plain Java only (CI runs these against Android's stub jar).
 */
public class Round10ReviewTest {

    // ---------------------------------------------------------------- H1, M1: which page is open

    @Test public void aProfilePageIsOnlyThatAccountsOwn() {
        assertTrue(TikTokWeb.isProfileOf("https://www.tiktok.com/@Kitty", "kitty"));
        assertTrue(TikTokWeb.isProfileOf("https://www.tiktok.com/@kitty/?lang=en", "@Kitty"));
        assertTrue(TikTokWeb.isProfileOf("https://www.tiktok.com/%40kitty", "kitty"));         // an encoded @
        assertTrue(TikTokWeb.isProfileOf("https://www.tiktok.com/@kitty?a=|b{c}", "kitty"));    // an odd query: the path decides
        assertFalse(TikTokWeb.isProfileOf("https://www.tiktok.com/@kitty/live", "kitty"));
        assertFalse(TikTokWeb.isProfileOf("https://www.tiktok.com/@kittycat", "kitty"));
        assertFalse(TikTokWeb.isProfileOf("https://www.tiktok.com/@other", "kitty"));
        assertFalse(TikTokWeb.isProfileOf("https://www.tiktok.com/live", "kitty"));
        assertFalse(TikTokWeb.isProfileOf("https://evil.example/@kitty", "kitty"));
        assertFalse(TikTokWeb.isProfileOf("http://www.tiktok.com/@kitty", "kitty"));          // https only
        assertFalse(TikTokWeb.isProfileOf("https://www.tiktok.com/@kitty", ""));
        assertFalse(TikTokWeb.isProfileOf(null, "kitty"));
        assertFalse(TikTokWeb.isProfileOf("not an address", "kitty"));
    }

    @Test public void aLivePageIsOnlyThatCreatorsOwn() {
        assertTrue(TikTokWeb.isLiveOf("https://www.tiktok.com/@Kitty/live", "kitty"));
        assertTrue(TikTokWeb.isLiveOf("https://www.tiktok.com/@kitty/live/?enter_from=x", "@kitty"));
        assertFalse(TikTokWeb.isLiveOf("https://www.tiktok.com/@kitty", "kitty"));
        assertFalse(TikTokWeb.isLiveOf("https://www.tiktok.com/@next/live", "kitty"));        // the next creator's live
        assertFalse(TikTokWeb.isLiveOf("https://www.tiktok.com/@kitty/live/extra", "kitty"));
        assertFalse(TikTokWeb.isLiveOf("https://m.example.com/@kitty/live", "kitty"));
    }

    // ---------------------------------------------------------------- M3, M4, M5: what a follow was before

    @Test public void anUnfollowButtonMeansFollowingWhateverItSays() {
        assertEquals(1, TikTokWeb.buttonFollowState("", "unfollow-button"));      // icon only
        assertEquals(1, TikTokWeb.buttonFollowState("Follow", "unfollow-button"));
        assertEquals(0, TikTokWeb.buttonFollowState("Follow", "follow-button"));
        assertEquals(-1, TikTokWeb.buttonFollowState("", "follow-button"));
        assertEquals(1, TikTokWeb.buttonFollowState("Following", null));
    }

    @Test public void anySignOfFollowingWinsSoAHandFollowIsNeverTakenForTikLives() {
        assertEquals(1, TikTokWeb.stateBeforeFollow(1, -1));
        assertEquals(1, TikTokWeb.stateBeforeFollow(2, 0));      // friends, even if the button reads Follow
        assertEquals(1, TikTokWeb.stateBeforeFollow(4, -1));     // already asked (a private account)
        assertEquals(1, TikTokWeb.stateBeforeFollow(-1, 1));
        assertEquals(1, TikTokWeb.stateBeforeFollow(0, 1));      // the button says following: it wins
        assertEquals(0, TikTokWeb.stateBeforeFollow(0, -1));
        assertEquals(0, TikTokWeb.stateBeforeFollow(-1, 0));
        assertEquals(0, TikTokWeb.stateBeforeFollow(0, 0));
        assertEquals(-1, TikTokWeb.stateBeforeFollow(-1, -1));   // nobody can tell
    }

    @Test public void onlyAFollowOfAnAccountPositivelyNotFollowedIsRecordedAsTikLives() {
        assertEquals("following-new", TikTokWeb.followOutcome("following", 0));
        assertEquals("requested-new", TikTokWeb.followOutcome("requested", 0));
        assertEquals("following-unsure", TikTokWeb.followOutcome("following", -1));
        assertEquals("requested-unsure", TikTokWeb.followOutcome("requested", -1));
        assertEquals("unknown", TikTokWeb.followOutcome("unknown", 0));
        assertEquals("rejected:9:x", TikTokWeb.followOutcome("rejected:9:x", 0));
        assertEquals("slow", TikTokWeb.followOutcome("slow", 0));
        assertTrue(TikTokWeb.followMadeByApp("following-new"));
        assertTrue(TikTokWeb.followMadeByApp("requested-new"));
        assertFalse(TikTokWeb.followMadeByApp("following-unsure"));
        assertFalse(TikTokWeb.followMadeByApp("following"));     // an older phone: never recorded, so never undone
        assertFalse(TikTokWeb.followMadeByApp("requested"));
        assertFalse(TikTokWeb.followMadeByApp("already"));
        assertFalse(TikTokWeb.followMadeByApp(null));
    }

    @Test public void theRelationIsRememberedWhicheverWayTheFollowWent() {
        assertEquals(1, TikTokWeb.relationAfter("following-new", 0));
        assertEquals(1, TikTokWeb.relationAfter("following-unsure", -1));
        assertEquals(1, TikTokWeb.relationAfter("following", 0));
        assertEquals(4, TikTokWeb.relationAfter("requested-new", 0));
        assertEquals(0, TikTokWeb.relationAfter("not-following", 1));
        assertEquals(1, TikTokWeb.relationAfter("unknown", 1));
        assertEquals(0, TikTokWeb.relationAfter("rejected:1:x", 0));
        assertEquals(-1, TikTokWeb.relationAfter(null, -1));
    }

    // ---------------------------------------------------------------- L7: chat answers that may have posted

    @Test public void aServerErrorOrAnAnswerWithNoStatusMayHavePosted() {
        assertEquals("unknown", TikTokWeb.chatResult(500, "oops"));
        assertEquals("unknown", TikTokWeb.chatResult(502, ""));
        assertEquals("unknown", TikTokWeb.chatResult(503, "{\"status_code\":0}"));
        assertEquals("unknown", TikTokWeb.chatResult(200, "{\"data\":{}}"));        // JSON with no status
        assertEquals("http:403", TikTokWeb.chatResult(403, "{\"data\":{}}"));
        assertEquals("bad-answer", TikTokWeb.chatResult(200, "<html>check</html>"));
        assertEquals("empty", TikTokWeb.chatResult(200, "  "));
        assertFalse(TikTokWeb.chatNotPosted("unknown"));
        assertFalse(TikTokWeb.chatNotPosted("http:500"));
        assertFalse(TikTokWeb.chatNotPosted("http:503"));
        assertFalse(TikTokWeb.chatNotPosted("http:x"));
        assertTrue(TikTokWeb.chatNotPosted("http:403"));
        assertTrue(TikTokWeb.chatNotPosted("http:404"));
        assertTrue(TikTokWeb.chatNotPosted("empty"));
        assertTrue(TikTokWeb.chatNotPosted("bad-answer"));
        assertTrue(TikTokWeb.chatMayHavePosted("sent"));
        assertTrue(TikTokWeb.chatMayHavePosted("unknown"));
        assertFalse(TikTokWeb.chatMayHavePosted("typed"));
        assertFalse(TikTokWeb.chatMayHavePosted("no-box"));
        assertFalse(TikTokWeb.chatMayHavePosted("rejected:1:x"));
        assertFalse(TikTokWeb.chatMayHavePosted(null));
    }

    // ---------------------------------------------------------------- the shared pause

    private static final long MIN = 60_000L;

    @Test public void tikTokRefusingThePhonePausesItsOwnAsksTenMinutes() {
        TikTokWeb.Backoff b = new TikTokWeb.Backoff();
        assertFalse(b.active(0));
        b.refuse(1000, "http:429");
        assertTrue(b.active(1000));
        assertTrue(b.active(1000 + 10 * MIN - 1));
        assertFalse(b.active(1000 + 10 * MIN));
        assertEquals("http:429", b.why());
        assertEquals(10 * MIN, b.leftMs(1000));
        assertEquals(0, b.leftMs(1000 + 20 * MIN));
    }

    @Test public void aRefusalWhileItPausesKeepsItGoingAndOneSoonAfterDoubles() {
        TikTokWeb.Backoff b = new TikTokWeb.Backoff();
        b.refuse(0, "check");
        b.refuse(8 * MIN, "http:403");                    // while pausing: at least 10 minutes again from now
        assertTrue(b.active(17 * MIN));
        assertFalse(b.active(18 * MIN));
        assertEquals("check", b.why());                   // the first reason stays
        b.refuse(20 * MIN, "http:429");                   // 2 minutes after it ended: 20 minutes
        assertTrue(b.active(39 * MIN));
        assertFalse(b.active(40 * MIN));
        b.refuse(41 * MIN, "http:429");                   // 40
        assertTrue(b.active(80 * MIN));
        assertFalse(b.active(81 * MIN));
        b.refuse(82 * MIN, "http:429");                   // 60 at most
        assertFalse(b.active(142 * MIN));
        assertTrue(b.active(141 * MIN));
        b.refuse(10_000 * MIN, "http:429");               // long after: 10 minutes again
        assertFalse(b.active(10_010 * MIN));
    }

    @Test public void passingTheCheckByHandEndsThePauseButASoonRefusalStillDoubles() {
        TikTokWeb.Backoff b = new TikTokWeb.Backoff();
        b.refuse(0, "check");
        b.clear(2 * MIN);
        assertFalse(b.active(2 * MIN));
        assertEquals("", b.why());
        b.refuse(3 * MIN, "check");
        assertTrue(b.active(22 * MIN));                   // 20 minutes: it was refused again soon after
        assertFalse(b.active(23 * MIN));
    }

    @Test public void thePauseIsSaidPlainly() {
        String w = TikTokWeb.backoffWords("check", 9 * MIN + 1);
        assertTrue(w, w.contains("check") && w.contains("10 more minutes") && w.contains("pass the check"));
        w = TikTokWeb.backoffWords("http:429", 30_000);
        assertTrue(w, w.contains("429") && w.contains("1 more minute ") && !w.contains("pass the check"));
        assertTrue(TikTokWeb.backoffWords(null, 0).contains("1 more minute"));
    }

    // ---------------------------------------------------------------- M2: one press is acted on once

    @Test public void aShortMemoryAnswersARepeatOnce() {
        TikTokWeb.Recent r = new TikTokWeb.Recent(2, 1000);
        r.put("a", "sent", 0);
        assertEquals("sent", r.get("a", 1000));
        assertNull(r.get("a", 1001));                     // too old
        r.put("a", "sent", 0);
        r.put("b", "unknown", 0);
        r.put("c", "typed", 0);                           // at most 2: the oldest goes
        assertNull(r.get("a", 0));
        assertEquals("unknown", r.get("b", 0));
        r.put("", "x", 0);
        r.put(null, "x", 0);
        assertNull(r.get("", 0));
        assertNull(r.get(null, 0));
        r.clear();
        assertNull(r.get("c", 0));
        assertEquals(TikTokWeb.chatKey("@Kitty", " hi "), TikTokWeb.chatKey("kitty", "hi"));
        assertFalse(TikTokWeb.chatKey("kitty", "hi").equals(TikTokWeb.chatKey("other", "hi")));
    }

    @Test public void theNewResultsHaveWords() {
        for (String r : new String[]{"page-moved", "slow", "busy-sending", "repeat:sent", "repeat:unknown"}) {
            String w = HelperService.sayWords(r);
            assertFalse(r, w.isEmpty() || w.startsWith("The phone's page did not say"));
        }
        assertTrue(HelperService.sayWords("repeat:sent").contains("did not send them again"));
        assertTrue(HelperService.sayWords("repeat:unknown").contains("look at the chat"));
        assertTrue(HelperService.sayWords("page-moved").contains("nothing was sent"));
        for (String r : new String[]{"following-new", "following-unsure", "requested-new", "requested-unsure", "page-moved", "backoff"}) {
            String w = HelperService.followWords(r, true, "kitty");
            assertFalse(r, w.isEmpty() || w.contains("could not read"));
        }
        assertTrue(HelperService.followWords("following-unsure", true, "kitty").contains("leave this follow in place"));
        assertTrue(HelperService.followWords("page-moved", true, "kitty").contains("nothing was changed"));
        // An older tablet waits 20 s for /say: the phone answers before that.
        assertTrue(HelperService.SAY_OLD_TABLET_MS < 20_000);
        assertTrue(HelperService.SAY_TABLET_MS < 60_000);
    }

    // ---------------------------------------------------------------- L1, L2, L8, L9: the media relay, pacing, memory

    @Test public void aMediaRedirectIsCheckedBeforeItIsAsked() {
        String from = "https://v16-webapp.tiktok.com/video/tos/a.mp4?x=1";
        assertEquals("https://v16-webapp.tiktok.com/video/tos/b.mp4", TikTokWeb.nextHop(from, "/video/tos/b.mp4"));
        assertEquals("https://v19.tiktokcdn.com/b.mp4", TikTokWeb.nextHop(from, "https://v19.tiktokcdn.com/b.mp4"));
        assertNull(TikTokWeb.nextHop(from, "https://evil.example/b.mp4"));          // the cookies never go there
        assertNull(TikTokWeb.nextHop(from, "http://v19.tiktokcdn.com/b.mp4"));      // https only
        assertNull(TikTokWeb.nextHop(from, "https://tiktokcdn.com.evil.net/b"));
        assertNull(TikTokWeb.nextHop(from, ""));
        assertNull(TikTokWeb.nextHop(from, null));
        assertNull(TikTokWeb.nextHop("not an address", "/b"));
        assertTrue(HelperService.MEDIA_HOPS >= 1 && HelperService.MEDIA_HOPS <= 5);
        assertTrue(HelperService.MEDIA_STALL_MS >= 15_000 && HelperService.MEDIA_STALL_MS <= 60_000);
    }

    // ---------------------------------------------------------------- M7, L9: the tablet's post viewer

    @Test public void aShortPostIsKeptWholeSoPlayingItAgainFetchesNothing() {
        assertEquals(17_000, ProfileView.backBufferMs(15));
        assertEquals(62_000, ProfileView.backBufferMs(60));
        assertEquals(0, ProfileView.backBufferMs(61));        // longer: not kept (memory), replays are capped instead
        assertEquals(0, ProfileView.backBufferMs(0));         // TikTok did not say
        assertEquals(0, ProfileView.backBufferMs(-5));
        assertTrue(ProfileView.POST_PLAYS >= 1 && ProfileView.POST_PLAYS <= 5);
    }

    @Test public void aPictureIsReadIntoOneBufferOfItsOwnSize() throws Exception {
        byte[] src = new byte[100_000];
        for (int i = 0; i < src.length; i++) src[i] = (byte) i;
        byte[] got = ProfileView.readCapped(new java.io.ByteArrayInputStream(src), src.length, 1 << 20);
        assertEquals(src.length, got.length);
        assertEquals(src[99_999], got[99_999]);
        got = ProfileView.readCapped(new java.io.ByteArrayInputStream(src), -1, 1 << 20);     // length not said
        assertEquals(src.length, got.length);
        got = ProfileView.readCapped(new java.io.ByteArrayInputStream(src), 200_000, 1 << 20);  // the answer ended early
        assertEquals(src.length, got.length);
        try { ProfileView.readCapped(new java.io.ByteArrayInputStream(src), 2_000_000, 1 << 20); throw new AssertionError("said too big"); }
        catch (IllegalStateException expected) { }
        try { ProfileView.readCapped(new java.io.ByteArrayInputStream(src), -1, 50_000); throw new AssertionError("was too big"); }
        catch (IllegalStateException expected) { }
        assertEquals(0, ProfileView.readCapped(new java.io.ByteArrayInputStream(new byte[0]), 0, 10).length);
    }

    @Test public void theHarvestHoldsTheCpuOnlyAroundEachAsk() {
        assertTrue(HelperService.HARVEST_HOLD_MS > 0);
        assertTrue(HelperService.HARVEST_HOLD_MS <= HelperService.HARVEST_STEP_MS);
        assertTrue(HelperService.FAV_CHECK_MAX >= 40);       // the tablet sends at most 40 favorites
        assertTrue(HelperService.FAV_CHECK_MAX <= 100);
        assertEquals(300, TikTokBridge.MAX_POSTS_ANSWER);
    }
}
