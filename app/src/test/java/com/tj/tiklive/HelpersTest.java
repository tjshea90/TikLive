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

    @Test public void viewersText() {
        assertEquals("999", Room.viewersText(999));
        assertEquals("1.5K", Room.viewersText(1500));
        assertEquals("12K", Room.viewersText(12000));
        assertEquals("2.5M", Room.viewersText(2500000));
    }
}
