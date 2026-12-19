package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HelpersTest {
    @Test public void cleanUserTakesTheNameOutOfLinksAndText() {
        assertEquals("Bob", Prefs.cleanUser("https://www.tiktok.com/@Bob/live?x=1"));
        assertEquals("amy", Prefs.cleanUser("@amy please"));
        assertEquals("", Prefs.cleanUser("@"));
    }

    @Test public void cleanAddressDropsSchemeAndPath() {
        assertEquals("192.168.1.5:8833", Prefs.cleanAddress("http://192.168.1.5:8833/ping"));
    }

    @Test public void targetFromUrl() {
        assertEquals("@bob", TikTokApi.targetFromUrl("https://www.tiktok.com/@bob/live"));
        assertEquals("#1234567", TikTokApi.targetFromUrl("https://www.tiktok.com/live?room_id=1234567"));
    }

    @Test public void onlyRealTikTokHostsAreFollowed() {
        assertTrue(TikTokApi.isTikTokHost("https://vm.tiktok.com/x"));
        assertTrue(TikTokApi.isTikTokHost("https://www.tiktok.com/@bob"));
        assertTrue(TikTokApi.isTikTokHost("https://tiktok.com/@bob"));
        assertFalse(TikTokApi.isTikTokHost("https://evil.example/?x=tiktok.com"));
        assertFalse(TikTokApi.isTikTokHost("https://nottiktok.com/x"));
        assertFalse(TikTokApi.isTikTokHost("not a url"));
    }

    @Test public void plainWordsAreNotAName() throws Exception {
        assertEquals("", TikTokApi.targetFromText("hello there"));
        assertEquals("@amy", TikTokApi.targetFromText("@amy please"));
        assertEquals("@amy", TikTokApi.targetFromText("amy"));
    }

    @Test public void lookupBudgetIsCappedByTheDeadline() throws Exception {
        assertEquals(10000, TikTokApi.budget(60000));      // plenty of time: the usual 10 s
        assertEquals(4000, TikTokApi.budget(4000));        // little left: only that much
        try { TikTokApi.budget(1000); org.junit.Assert.fail("should give up"); }
        catch (java.io.IOException e) { assertEquals("TikTok is slow", e.getMessage()); }
    }

    private static Room room(String user, long viewers) {
        Room r = new Room();
        r.user = user;
        r.viewers = viewers;
        return r;
    }

    @Test public void browseSortsMostViewersFirstAndKeepsTiesInOrder() {
        java.util.List<Room> l = new java.util.ArrayList<>();
        l.add(room("a", 10));
        l.add(room("unknown", -1));
        l.add(room("b", 500));
        l.add(room("c", 10));
        java.util.Collections.sort(l, Room.BY_VIEWERS);
        assertEquals("b", l.get(0).user);
        assertEquals("a", l.get(1).user);      // tied with c: TikTok's order is kept
        assertEquals("c", l.get(2).user);
        assertEquals("unknown", l.get(3).user);
    }

    @Test public void fewestViewersFirstKeepsUnknownLast() {
        java.util.List<Room> l = new java.util.ArrayList<>();
        l.add(room("big", 9000));
        l.add(room("unknown", -1));
        l.add(room("small", 3));
        l.add(room("mid", 120));
        java.util.Collections.sort(l, Room.BY_FEWEST);
        assertEquals("small", l.get(0).user);
        assertEquals("mid", l.get(1).user);
        assertEquals("big", l.get(2).user);
        assertEquals("unknown", l.get(3).user);
    }

    @Test public void nextFeedPageUsesTikToksCursorAndDropsTheSignature() {
        java.util.Map<String, String> c = new java.util.LinkedHashMap<>();
        c.put("max_time", "1766100000123");
        c.put("min_time", "5");
        String last = "https://webcast.tiktok.com/webcast/feed/?aid=1988&count=20&max_time=0&msToken=abc&X-Bogus=xyz";
        String next = TikTokBridge.nextFeedUrl(last, c);
        assertTrue(next, next.contains("max_time=1766100000123"));
        assertFalse(next, next.contains("max_time=0"));
        assertFalse(next, next.contains("min_time"));            // the newest end is not where the next page starts
        assertFalse(next, next.contains("X-Bogus"));
        assertFalse(next, next.contains("msToken"));
        assertTrue(next, next.startsWith("https://webcast.tiktok.com/webcast/feed/?aid=1988&count=20"));
        assertFalse(next, next.contains("&&"));

        java.util.Map<String, String> c2 = new java.util.LinkedHashMap<>();
        c2.put("next_cursor", "40");
        String n2 = TikTokBridge.nextFeedUrl("https://webcast.tiktok.com/webcast/feed/?aid=1988", c2);
        assertEquals("https://webcast.tiktok.com/webcast/feed/?aid=1988&cursor=40", n2);

        java.util.Map<String, String> c3 = new java.util.LinkedHashMap<>();
        c3.put("next_cursor", "99");
        c3.put("cursor", "40");                                   // both given: the plain name wins
        String n3 = TikTokBridge.nextFeedUrl("https://webcast.tiktok.com/webcast/feed/?cursor=0&aid=1", c3);
        assertEquals("https://webcast.tiktok.com/webcast/feed/?cursor=40&aid=1", n3);
    }

    @Test public void keptListsDropOnlyOldLives() {
        java.util.LinkedHashMap<String, Room> m = new java.util.LinkedHashMap<>();
        Room old = room("old", 5); old.seenAt = 1000;
        Room fresh = room("fresh", 5); fresh.seenAt = 1000 + TikTokBridge.KEEP_MS;
        Room never = room("never", 5);                            // seenAt 0: not timed, kept
        m.put("old", old); m.put("fresh", fresh); m.put("never", never);
        TikTokBridge.prune(m, 2000 + TikTokBridge.KEEP_MS);
        assertFalse(m.containsKey("old"));
        assertTrue(m.containsKey("fresh"));
        assertTrue(m.containsKey("never"));
    }

    @Test public void topicsAreKeywordSearches() {
        assertTrue(Topics.known("gta"));
        assertTrue(Topics.known(Topics.ALL));
        assertFalse(Topics.known("nope"));
        assertTrue(Topics.sources(Topics.ALL).isEmpty());
        for (String id : new String[]{"gta", "cats", "chat"}) {
            java.util.List<String> s = Topics.sources(id);
            assertTrue(id, s.size() >= 6);
            for (String u : s) assertTrue(u, u.startsWith("https://www.tiktok.com/search/live?q=") && !u.contains(" "));
        }
        assertEquals("https://www.tiktok.com/search/live?q=gta+6", Topics.sources("gta").get(0));
        assertEquals("https://www.tiktok.com/search/live?q=q%26a", Topics.searchUrl("q&a"));
    }

    @Test public void browseFilterShowsWhatItSays() {
        // 0: female + unmarked (male hidden)
        assertTrue(Prefs.visible(0, Prefs.FEMALE));
        assertTrue(Prefs.visible(0, Prefs.NONE));
        assertFalse(Prefs.visible(0, Prefs.MALE));
        // 1: female only
        assertTrue(Prefs.visible(1, Prefs.FEMALE));
        assertFalse(Prefs.visible(1, Prefs.NONE));
        assertFalse(Prefs.visible(1, Prefs.MALE));
        // 2: everything
        assertTrue(Prefs.visible(2, Prefs.MALE));
        // 3: female first (male still hidden)
        assertTrue(Prefs.visible(3, Prefs.FEMALE));
        assertTrue(Prefs.visible(3, Prefs.NONE));
        assertFalse(Prefs.visible(3, Prefs.MALE));
    }

    @Test public void topicWordsMatchWholeWordsOnly() {
        assertTrue(Topics.matches("cats", "My cat Luna"));
        assertTrue(Topics.matches("cats", "CATS 🐱 live"));
        assertFalse(Topics.matches("cats", "location tour"));
        assertTrue(Topics.matches("gta", "GTA 6 RP tonight"));
        assertTrue(Topics.matches("chat", "Q&A tonight"));
        assertFalse(Topics.matches(Topics.ALL, "cat"));
        assertFalse(Topics.matches("cats", ""));
        assertTrue(Topics.matches("w:yoga", "Morning yoga flow"));
        assertFalse(Topics.matches("w:yoga", "yogaman"));
    }

    @Test public void typedTopicsAreSafeIds() {
        assertEquals("w:yoga", Topics.customId("  Yoga! "));
        assertEquals("w:real estate", Topics.customId("Real   Estate"));
        assertEquals(null, Topics.customId("!!!"));
        assertEquals(null, Topics.customId(""));
        assertTrue(Topics.known("w:yoga"));
        assertFalse(Topics.known("w:yo&ga"));
        assertFalse(Topics.known("w:"));
        assertFalse(Topics.known("w:" + "a".repeat(40)));
        assertEquals("Yoga", Topics.label("w:yoga"));
        assertEquals(java.util.Collections.singletonList("real estate"), Topics.words("w:real estate"));
        assertEquals("https://www.tiktok.com/search/live?q=yoga", Topics.sources("w:yoga").get(0));
    }

    @Test public void pairingLock() {
        assertTrue(Pairing.allowed("", "", "/feed"));            // not locked: everyone
        assertTrue(Pairing.allowed("abc", "", "/ping"));         // /ping always answers (it says whether it is locked)
        assertFalse(Pairing.allowed("abc", "", "/feed"));
        assertFalse(Pairing.allowed("abc", "abd", "/feed"));
        assertTrue(Pairing.allowed("abc", "abc", "/feed"));
        assertTrue(Pairing.isCgnat(new byte[]{100, 64, 0, 1}));
        assertTrue(Pairing.isCgnat(new byte[]{100, 127, (byte) 255, (byte) 255}));
        assertFalse(Pairing.isCgnat(new byte[]{100, 63, (byte) 255, (byte) 255}));
        assertFalse(Pairing.isCgnat(new byte[]{100, (byte) 128, 0, 1}));
        assertFalse(Pairing.isCgnat(new byte[]{10, 0, 0, 1}));
    }

    @Test public void emptyAnswersCarryTheirReason() throws Exception {
        org.json.JSONObject o = new org.json.JSONObject(HelperService.rooms(new java.util.ArrayList<Room>(), "no lives", ""));
        assertEquals("no lives", o.getString("why"));
        assertFalse(o.has("via"));
        Room r = new Room();
        r.user = "a";
        org.json.JSONObject o2 = new org.json.JSONObject(HelperService.rooms(java.util.Collections.singletonList(r), "ignored", "live"));
        assertFalse(o2.has("why"));                               // a reason only when there is nothing to show
        assertEquals("live", o2.getString("via"));
    }

    @Test public void backButtonChoices() {
        for (int mask = 0; mask < 16; mask++) {
            boolean open = (mask & 1) != 0, has = (mask & 2) != 0, via = (mask & 4) != 0, grid = (mask & 8) != 0;
            int got = PlayerActivity.backAction(open, has, via, grid);
            int want = open ? (has && !via ? PlayerActivity.BACK_RESUME : PlayerActivity.BACK_EXIT)
                            : (grid ? PlayerActivity.BACK_GRID : PlayerActivity.BACK_EXIT);
            assertEquals("mask " + mask, want, got);
        }
        assertEquals(PlayerActivity.BACK_GRID, PlayerActivity.backAction(false, true, false, true));   // pick, then Back
        assertEquals(PlayerActivity.BACK_EXIT, PlayerActivity.backAction(true, true, true, true));     // the Back-opened grid leaves
    }

    @Test public void coverIsDecodedNoBiggerThanNeeded() {
        assertEquals(1, CoverLoader.sampleSize(150, 130));     // already small
        assertEquals(4, CoverLoader.sampleSize(720, 130));     // 720 -> 180 wide, still >= 130
        assertEquals(1, CoverLoader.sampleSize(720, 0));       // unknown target: do not shrink
    }

    @Test public void releaseNumberComesFromTheLatestTag() {
        assertEquals(12, Updater.versionFromLocation("https://github.com/tjshea90/TikLive/releases/tag/v1.0.12"));
        assertEquals(7, Updater.versionFromLocation("https://github.com/tjshea90/TikLive/releases/tag/v1.0.7/"));
        assertEquals(31, Updater.versionFromLocation("https://github.com/tjshea90/TikLive/releases/tag/v2.4.31?x=1"));
        assertEquals(-1, Updater.versionFromLocation("https://github.com/tjshea90/TikLive/releases"));
        assertEquals(-1, Updater.versionFromLocation("https://github.com/tjshea90/TikLive/releases/tag/nightly"));
        assertEquals(-1, Updater.versionFromLocation(null));
    }

    @Test public void viewersText() {
        assertEquals("999", Room.viewersText(999));
        assertEquals("1.5K", Room.viewersText(1500));
        assertEquals("12K", Room.viewersText(12000));
        assertEquals("2.5M", Room.viewersText(2500000));
    }
}
