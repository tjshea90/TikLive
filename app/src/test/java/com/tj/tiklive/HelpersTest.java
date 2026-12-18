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
