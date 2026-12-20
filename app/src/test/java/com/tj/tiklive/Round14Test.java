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
}
