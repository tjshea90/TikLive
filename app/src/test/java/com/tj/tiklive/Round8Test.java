package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The pure rules added in round 8 (sign-in guard, pairing, phone addresses, topics, sorting, texts). */
public class Round8Test {

    @Test public void loginGuardBlocksProvidersOnly() {
        assertTrue(LoginGuard.isBlockedProvider("https://accounts.google.com/o/oauth2/auth?x=1"));
        assertTrue(LoginGuard.isBlockedProvider("https://appleid.apple.com/auth/authorize"));
        assertTrue(LoginGuard.isBlockedProvider("https://www.facebook.com/v12.0/dialog/oauth"));
        assertFalse(LoginGuard.isBlockedProvider("https://www.facebook.com/somepage"));
        assertFalse(LoginGuard.isBlockedProvider("https://www.tiktok.com/login/phone-or-email/email"));
        assertFalse(LoginGuard.isBlockedProvider("https://accounts.google.com.evil.example/"));
        assertTrue(LoginGuard.isAppScheme("intent://x#Intent;end"));
        assertTrue(LoginGuard.isAppScheme("snssdk1233://live"));
        assertFalse(LoginGuard.isAppScheme("https://www.tiktok.com/"));
        assertTrue(LoginGuard.trustedHost("https://www.tiktok.com/@a/live"));
        assertFalse(LoginGuard.trustedHost("http://www.tiktok.com/"));
        assertFalse(LoginGuard.trustedHost("https://tiktok.com.example.org/"));
        assertTrue(LoginGuard.isLivePage("https://www.tiktok.com/@bob.x/live"));
        assertFalse(LoginGuard.isLivePage("https://www.tiktok.com/@bob/video/1"));
        assertTrue(LoginGuard.hasSession("a=1; sessionid=abc; b=2"));
        assertTrue(LoginGuard.hasSession("sessionid_ss=abc"));
        assertFalse(LoginGuard.hasSession("sessionid=; tt_csrf=1"));
        assertFalse(LoginGuard.hasSession(null));
    }

    @Test public void pairingRules() {
        assertTrue(Pairing.allowedFrom("", "", "/ping", true));
        assertFalse(Pairing.allowedFrom("", "", "/feed", true));       // CGNAT while unlocked: /ping only
        assertTrue(Pairing.allowedFrom("", "", "/feed", false));
        assertTrue(Pairing.allowedFrom("k", "k", "/feed", true));      // locked: the key decides
        assertTrue(Pairing.fromWebPage("https://evil.example", null));
        assertTrue(Pairing.fromWebPage(null, "cross-site"));
        assertFalse(Pairing.fromWebPage(null, null));
        assertFalse(Pairing.fromWebPage("", "none"));
        assertTrue(Pairing.needsKey("/say"));
        assertTrue(Pairing.needsKey("/diag"));
        assertFalse(Pairing.needsKey("/feed"));
        assertFalse(Pairing.needsKey("/ping"));
    }

    @Test public void phoneAddresses() {
        List<String[]> c = PhoneLink.candidates("192.168.43.1", "10.0.0.5");
        assertEquals("192.168.43.1", c.get(0)[0]);
        assertEquals("10.0.0.5", c.get(1)[0]);
        assertEquals("192.168.49.1", c.get(2)[0]);
        for (int i = 0; i < c.size(); i++) for (int j = i + 1; j < c.size(); j++) assertFalse(c.get(i)[0].equals(c.get(j)[0]));
        assertTrue(c.size() >= 4);
        assertEquals("http://192.168.43.1:" + HelperService.PORT, PhoneLink.baseFor("192.168.43.1"));
        assertEquals("http://10.0.0.2:9000", PhoneLink.baseFor("10.0.0.2:9000"));
        assertEquals("http://[fe80::1]:" + HelperService.PORT, PhoneLink.baseFor("fe80::1"));
        assertEquals("http://[fe80::1]:" + HelperService.PORT, PhoneLink.baseFor("[fe80::1]"));
        assertEquals("http://[fe80::1]:99", PhoneLink.baseFor("[fe80::1]:99"));
    }

    @Test public void viewerCountsRound() {
        assertEquals("10K", Room.viewersText(9_999));
        assertEquals("9.9K", Room.viewersText(9_900));
        assertEquals("1.0M", Room.viewersText(999_600));
        assertEquals("950", Room.viewersText(950));
    }

    @Test public void topicsMatchWordsEmojiAndHashtags() {
        assertTrue(Topics.matches("cats", "My cat Luna"));
        assertFalse(Topics.matches("cats", "location chat"));
        assertTrue(Topics.matches("cats", "sleepy time 🐱"));
        assertTrue(Topics.matches("cats", "#catsoftiktok live"));
        assertTrue(Topics.matches("fitness", "morning workout 💪"));
        assertFalse(Topics.matches(Topics.ALL, "anything"));
        for (String id : Topics.IDS) {
            assertTrue(Topics.known(id));
            if (!Topics.ALL.equals(id)) assertFalse(id, Topics.words(id).isEmpty());
        }
        assertEquals("ASMR", Topics.label("asmr"));
    }

    @Test public void feedAddressesAreClean() {
        java.util.Map<String, String> c = new java.util.LinkedHashMap<>();
        c.put("next_cursor", "7");
        String n = TikTokBridge.nextFeedUrl("https://webcast.tiktok.com/webcast/feed/?&aid=1&&count=20", c);
        assertFalse(n, n.contains("?&"));
        assertFalse(n, n.contains("&&"));
        assertTrue(n, n.contains("cursor=7"));
        assertEquals(Arrays.asList("aid", "channel_id", "count"),
                TikTokBridge.paramNames("https://x/feed/?aid=1&channel_id=86&count=20&aid=2"));
        assertTrue(TikTokBridge.paramNames(null).isEmpty());
    }

    private static Room room(String user, long viewers) {
        Room r = new Room();
        r.user = user;
        r.viewers = viewers;
        return r;
    }

    @Test public void sortingKeepsOrderOfTies() {
        List<Room> l = new ArrayList<>(Arrays.asList(room("a", 5), room("b", 50), room("c", 5), room("d", -1)));
        TikTokBridge.sortRooms(l, TikTokBridge.SORT_MOST);
        assertEquals("b", l.get(0).user);
        assertEquals("a", l.get(1).user);
        assertEquals("c", l.get(2).user);
        TikTokBridge.sortRooms(l, TikTokBridge.SORT_FEWEST);
        assertEquals("a", l.get(0).user);
    }

    @Test public void toJsonTrimsStreamsForTheTablet() throws Exception {
        Room r = room("bob", 10);
        r.roomId = "1";
        r.status = 2;
        for (String q : new String[]{"origin", "hd", "sd", "ld"}) {
            Room.Stream s = new Room.Stream();
            s.quality = q;
            s.flv = "https://pull/" + q + ".flv";
            r.streams.add(s);
        }
        JSONObject all = r.toJson(-1), trimmed = r.toJson(720);
        int full = Room.fromJson(all).streams.size(), few = Room.fromJson(trimmed).streams.size();
        assertEquals(4, full);
        assertEquals(Room.LIST_STREAMS, few);
    }

    @Test public void sayResultsHaveWords() {
        for (String r : new String[]{"sent", "typed", "no-box", "not-signed-in", "unknown", null}) {
            assertFalse(HelperService.sayWords(r).isEmpty());
        }
        assertEquals("Sent.", HelperService.sayWords("sent"));
    }

    @Test public void browseInfoLineIsHonest() {
        String t = BrowseView.infoText(40, 3, false, "All", false, "");
        assertTrue(t, t.contains("40 found so far"));
        assertTrue(t, t.contains("3 hidden"));
        assertTrue(t, t.contains("of those seen"));
        assertEquals("No lives to show.", BrowseView.infoText(0, 0, false, "All", false, ""));
        assertTrue(BrowseView.infoText(0, 2, false, "All", false, "").contains("2 hidden"));
    }

    @Test public void topicScoreCountsViewersFirst() {
        // Round 9: people watching count first; the number of lives only breaks ties.
        long busy = BrowseView.scoreOf(Arrays.asList(room("a", 900_000)));
        long many = BrowseView.scoreOf(Arrays.asList(room("a", 1), room("b", 1)));
        assertTrue(busy > many);
        assertTrue(BrowseView.scoreOf(Arrays.asList(room("a", 5), room("b", 5))) > BrowseView.scoreOf(Arrays.asList(room("a", 10))));
    }

    @Test public void coverSamplingKeepsBothSides() {
        assertEquals(2, CoverLoader.sampleSize(720, 960, 300, 400));
        assertEquals(1, CoverLoader.sampleSize(720, 500, 300, 400));      // the height would drop below the cell
        assertEquals(1, CoverLoader.sampleSize(100, 100, 300, 400));
    }

    @Test public void playerHelpers() {
        assertEquals(4, PlayerActivity.bufferFor(1).length);
        assertTrue(PlayerActivity.bufferFor(0)[1] > PlayerActivity.bufferFor(2)[1]);
        assertEquals("", PlayerActivity.viaNote("search", "Cats"));
        assertTrue(PlayerActivity.viaNote("live-nomatch", "Cats").contains("No live matched Cats"));
        assertTrue(PlayerActivity.chatStateText("none", 0).contains("no messages"));
        assertTrue(PlayerActivity.chatStateText("waiting", 3).startsWith("Chat"));
    }
}
