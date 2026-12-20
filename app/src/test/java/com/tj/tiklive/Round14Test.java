package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Round 14 (AI Hub merged report: close fully, the phone rests, lists fill with Tj's interests, endless Browse): pure rules. */
public class Round14Test {

    // ---- F1-F4: closing and the phone's rest

    @Test public void aSleepGoesOutOnlyWhileTikLiveStaysClosed() {
        for (int i = 0; i < PlayerActivity.SLEEP_WAITS.length; i++) {
            assertTrue(PlayerActivity.phoneWordWanted(false, i, false, false, false));
            assertFalse(PlayerActivity.phoneWordWanted(false, i, true, true, false));    // reopened meanwhile: stale
        }
        assertEquals(3, PlayerActivity.SLEEP_WAITS.length);
        assertEquals(0, PlayerActivity.SLEEP_WAITS[0]);
    }

    @Test public void theRestIsFinishedOnlyWhenTheLastWorkEnds() {
        assertTrue(HelperService.shouldFinishSleep(true, 0, false, true, false));
        assertFalse(HelperService.shouldFinishSleep(false, 0, false, true, false));    // awake again
        assertFalse(HelperService.shouldFinishSleep(true, 1, false, true, false));     // another request still uses the page
        assertFalse(HelperService.shouldFinishSleep(true, 0, true, true, false));      // stopping: onDestroy does it
        assertFalse(HelperService.shouldFinishSleep(true, 0, false, false, false));    // an old service
        assertFalse(HelperService.shouldFinishSleep(true, 0, false, true, true));      // signing in on the phone
    }

    @Test public void lateRequestsOfAClosedOpeningAreTurnedAway() {
        assertTrue(HelperService.isStale("/feed", "abc", "abc"));
        assertTrue(HelperService.isStale("/watch", "abc", "abc"));
        assertTrue(HelperService.isStale("/chat", "abc", "abc"));
        assertTrue(HelperService.isStale("/wait", "abc", "abc"));
        assertFalse(HelperService.isStale("/feed", "new", "abc"));        // the new opening
        assertFalse(HelperService.isStale("/feed", "", "abc"));           // an older tablet
        assertFalse(HelperService.isStale("/feed", null, "abc"));
        assertFalse(HelperService.isStale("/feed", "abc", ""));           // nothing closed
        assertFalse(HelperService.isStale("/ping", "abc", "abc"));        // not work
        assertFalse(HelperService.isStale("/feedinfo", "abc", "abc"));
        assertFalse(HelperService.isStale("/follow", "abc", "abc"));      // the owner's own actions still go
        assertFalse(HelperService.isStale("/say", "abc", "abc"));
        assertFalse(HelperService.isStale("/loginqr", "abc", "abc"));
    }

    @Test public void aWatchPingJustAfterSleepWakesNothing() {
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/watch", true, false, 0));
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/watch", true, false, HelperService.STRAY_MS - 1));
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/watch", true, false, HelperService.STRAY_MS));
    }

    @Test public void everyRequestNamesItsOpening() {
        assertEquals("/feed?o=x1", PhoneLink.withOpen("/feed", "x1"));
        assertEquals("/feed?from=0&n=40&o=x1", PhoneLink.withOpen("/feed?from=0&n=40", "x1"));
        assertEquals("/sleep?now=1&o=old", PhoneLink.withOpen(PhoneLink.withOpen("/sleep?now=1", "old"), "new"));   // kept
        assertEquals("/feed", PhoneLink.withOpen("/feed", ""));
        assertEquals("/feed?no=1&o=x", PhoneLink.withOpen("/feed?no=1", "x"));
        assertFalse(PhoneLink.newOpenId().isEmpty());
    }

    @Test public void anUpdateHoldsTheCpuOnlyWhenADownloadStarts() {
        assertTrue(HelperService.holdForUpdate("checking"));
        assertFalse(HelperService.holdForUpdate("busy"));
        assertFalse(HelperService.holdForUpdate("allow"));
    }

    // ---- F5, F7, F11

    @Test public void onlyAnsweredFavoritesMayBeDropped() {
        List<String> win = Arrays.asList("Amy", "bob", "Cat");
        assertEquals(Arrays.asList("amy", "bob", "cat"), PlayerActivity.favChecked(win, null));      // older phone: all
        assertEquals(Arrays.asList("amy", "cat"), PlayerActivity.favChecked(win, "cat,amy"));
        assertTrue(PlayerActivity.favChecked(win, "").isEmpty());                                     // nothing answered
    }

    @Test public void aFailedForYouReadingIsAskedAgainInAMinute() {
        long t = 1_000_000L;
        assertEquals(t, PlayerActivity.nextAskAt(t, true, PlayerActivity.FYP_ASK_MS));
        long next = PlayerActivity.nextAskAt(t, false, PlayerActivity.FYP_ASK_MS);
        assertEquals(60_000L, next + PlayerActivity.FYP_ASK_MS - t);          // the 10-minute gate opens a minute from now
    }

    @Test public void followingThroughTopicNeedsTheKey() {
        assertTrue(Pairing.needsKey("/topic", "following"));
        assertFalse(Pairing.needsKey("/topic", "gaming"));
        assertTrue(Pairing.needsKey("/following", null));
        assertFalse(Pairing.needsKey("/feed", null));
    }
    // ---- F13-F20: speed and covers

    @Test public void aFinishedFeedStopsTheWaitAfterTwoStillAsks() {
        assertFalse(TikTokBridge.feedDone(true, 5));
        assertFalse(TikTokBridge.feedDone(false, 1));
        assertTrue(TikTokBridge.feedDone(false, 2));
    }

    @Test public void coverAnswersThatMayPassAreAskedAgain() {
        assertTrue(CoverLoader.mayPass(500));
        assertTrue(CoverLoader.mayPass(503));
        assertTrue(CoverLoader.mayPass(429));
        assertTrue(CoverLoader.mayPass(408));
        assertFalse(CoverLoader.mayPass(403));
        assertFalse(CoverLoader.mayPass(404));
        assertFalse(CoverLoader.mayPass(301));
    }

    @Test public void theNextPageIsAskedAboutAScreenAhead() {
        assertFalse(BrowseView.nearEnd(0, 9, 40));
        assertTrue(BrowseView.nearEnd(19, 9, 40));      // 28 >= 28
        assertFalse(BrowseView.nearEnd(18, 9, 40));
        assertTrue(BrowseView.nearEnd(0, 9, 12));       // a short first page asks again at once
        assertFalse(BrowseView.nearEnd(0, 0, 40));
        assertFalse(BrowseView.nearEnd(0, 9, 0));
    }

    @Test public void cachedWordsAreTheSameWords() {
        String t = "Late night GTA RP with friends";
        assertEquals(Taste.words(t), Taste.wordsCached(t));
        assertEquals(Taste.wordsCached(t), Taste.wordsCached(t));
        assertTrue(Taste.wordsCached(null).isEmpty());
    }

    @Test public void theRoomAnswerIsBuiltOnce() throws Exception {
        Room r = new Room();
        r.user = "amy"; r.roomId = "123"; r.status = 2;
        List<Room> l = Arrays.asList(r);
        assertEquals(HelperService.rooms(l, "", "live", -1), HelperService.roomsJson(l, "", "live", -1).toString());
    }

    @Test public void aRoomWithoutACoverShowsTheCreatorsPicture() throws Exception {
        org.json.JSONObject owner = new org.json.JSONObject().put("display_id", "amy")
                .put("avatar_medium", new org.json.JSONObject().put("url_list", new org.json.JSONArray().put("https://p/a.jpg")));
        Room r = Room.parseAny(new org.json.JSONObject().put("id_str", "77").put("status", 2).put("owner", owner));
        assertEquals("https://p/a.jpg", r.cover);
        org.json.JSONObject withCover = new org.json.JSONObject().put("id_str", "77").put("status", 2).put("owner", owner)
                .put("cover", new org.json.JSONObject().put("url_list", new org.json.JSONArray().put("https://p/c.jpg")));
        assertEquals("https://p/c.jpg", Room.parseAny(withCover).cover);
        org.json.JSONObject api = new org.json.JSONObject()
                .put("user", new org.json.JSONObject().put("uniqueId", "bo").put("roomId", "88").put("status", 2).put("avatarMedium", "https://p/b.jpg"))
                .put("liveRoom", new org.json.JSONObject().put("title", "hi"));
        assertEquals("https://p/b.jpg", Room.parseAny(api).cover);
    }
    // ---- F22-F28: endless Browse and learning

    @Test public void theDryLookComesAfter90Seconds() {
        assertTrue(PlayerActivity.shouldLookAgain(false, true, true, false, 90_000L));
        assertFalse(PlayerActivity.shouldLookAgain(false, true, true, false, 89_999L));
    }

    @Test public void anEndlessGridKeepsAtMostMaxKeptLivesButNeverTheTopCard() {
        java.util.LinkedHashMap<String, Room> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 10; i++) { Room r = new Room(); r.user = "u" + i; m.put("@u" + i, r); }
        BrowseView.trimOldest(m, 6, "@u0");
        assertEquals(6, m.size());
        assertTrue(m.containsKey("@u0"));          // the top card stays
        assertFalse(m.containsKey("@u1"));
        assertTrue(m.containsKey("@u9"));
    }

    @Test public void aQuickSkipTeachesNothing() {
        assertEquals(0, PlayerActivity.watchCredit(false, 0, 3));
        assertEquals(7, PlayerActivity.watchCredit(false, 3, 7));      // past 5 s: the whole time counts
        assertEquals(5, PlayerActivity.watchCredit(false, 10, 15));
        assertEquals(3, PlayerActivity.watchCredit(true, 0, 3));       // a known creator: every second
        assertEquals(0, PlayerActivity.watchCredit(true, 5, 5));
    }

    @Test public void shortGameWordsAndMusicAreLearned() {
        assertEquals(Arrays.asList("gta"), Taste.words("GTA 6 RP"));
        assertTrue(Taste.words("late night music").contains("music"));
        assertFalse(Taste.words("hi the and").contains("the"));
        assertTrue(Taste.words("hi the and").isEmpty());
    }

    @Test public void notInterestedCountsAgainstLivesLikeIt() {
        Taste t = new Taste();
        t.add("amy", 900, 900, "kittens and puppies");
        t.dislike("bob", "poker casino night");
        assertEquals(2, t.dislikedCount());                // "night" is a stop word
        assertEquals(6, t.penalty("big poker casino table"));
        assertEquals(0, t.penalty("kittens"));
        Taste back = Taste.parse(t.save());
        back.parseNo(t.saveNo());
        assertEquals(2, back.dislikedCount());
        t.dislike("x", "kittens");
        assertFalse(t.searchWords(5, null).contains("kittens"));
        List<Room> l = new java.util.ArrayList<>();
        Room a = new Room(); a.user = "c1"; a.title = "poker"; l.add(a);
        Room b = new Room(); b.user = "c2"; b.title = "chess"; l.add(b);
        t.sort(l, java.util.Collections.emptySet());
        assertEquals("c2", l.get(0).user);                 // the disliked one goes down
        t.clear();
        assertEquals(0, t.dislikedCount());
    }

    @Test public void topicChipsRememberUse() {
        String u = BrowseView.bumpUse("", "cats", 1);
        u = BrowseView.bumpUse(u, "cats", 3);
        u = BrowseView.bumpUse(u, "gta", 1);
        assertEquals(Integer.valueOf(4), BrowseView.parseUse(u).get("cats"));
        assertEquals(Integer.valueOf(1), BrowseView.parseUse(u).get("gta"));
        String big = BrowseView.bumpUse("cats=150,gta=50", "dance", 10);      // past 200: all halve
        assertEquals(Integer.valueOf(75), BrowseView.parseUse(big).get("cats"));
        assertEquals(Integer.valueOf(5), BrowseView.parseUse(big).get("dance"));
        assertEquals("cats=1", BrowseView.bumpUse("cats=1", "a,b", 1));         // a bad id changes nothing
        assertTrue(BrowseView.parseUse("x=,=3,y=2").containsKey("y"));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 16; i++) many.append(i > 0 ? "," : "").append("t").append(i).append('=').append(i + 2);
        java.util.Map<String, Integer> full = BrowseView.parseUse(BrowseView.bumpUse(many.toString(), "new", 1));
        assertEquals(16, full.size());
        assertTrue(full.containsKey("new"));                  // a new topic gets in; the least used one goes
        assertFalse(full.containsKey("t0"));
    }
}
