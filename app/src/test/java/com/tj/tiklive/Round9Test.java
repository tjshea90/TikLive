package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

/** The pure rules added in round 9 (wake, lock, topics, paging, streams, sign-in, chat, playback). */
public class Round9Test {

    private static Room room(String user, long viewers) {
        Room r = new Room();
        r.user = user;
        r.roomId = "id" + user;
        r.status = 2;
        r.viewers = viewers;
        return r;
    }

    private static Room.Stream stream(String q, int w, int h) {
        Room.Stream s = new Room.Stream();
        s.quality = q;
        s.flv = "https://pull/" + q + ".flv";
        s.hls = "https://pull/" + q + ".m3u8";
        s.width = w;
        s.height = h;
        return s;
    }

    @Test public void wakeIsAlwaysSentAndSaysWhenAListWasJustAsked() {
        assertEquals("/wake", PlayerActivity.wakePath(false));
        assertEquals("/wake?p=0", PlayerActivity.wakePath(true));
        assertTrue(PlayerActivity.helperRefused("failed to connect to /192.168.43.1 (port 8833): connect failed: ECONNREFUSED (Connection refused)"));
        assertFalse(PlayerActivity.helperRefused("connect timed out"));
        assertFalse(PlayerActivity.helperRefused(null));
    }

    @Test public void postingAndUpdatingNeedTheLock() {
        for (String p : new String[]{"/say", "/update", "/openapp", "/loginqr"}) {
            assertTrue(p, Pairing.needsLock(p));
            assertTrue(p, Pairing.needsKey(p));
        }
        for (String p : new String[]{"/feed", "/chat", "/ping", "/diag", "/chatprobe", "/wake", "/sleep"}) assertFalse(p, Pairing.needsLock(p));
    }

    @Test public void hashtagsMustBeTheWholeWordOrAKnownEnding() {
        assertTrue(Topics.matches("cats", "#catsoftiktok live"));
        assertTrue(Topics.matches("cats", "chill #cat"));
        assertTrue(Topics.matches("cats", "#catlover here"));
        assertFalse(Topics.matches("cats", "#catering business"));
        assertFalse(Topics.matches("cats", "#category5"));
        assertFalse(Topics.matches("cats", "Dog walk 🐾"));            // a paw is any pet
        assertTrue(Topics.matches("pets", "Dog walk 🐾"));
        assertFalse(Topics.matches("chat", "Cooking tonight"));
        assertFalse(Topics.matches("chat", "dance battle"));
        assertTrue(Topics.matches("chat", "late night chat"));
        assertFalse(Topics.matches("gaming", "playing guitar"));
        assertFalse(Topics.matches("asmr", "going to sleep soon"));
        assertTrue(Topics.tagMatches("#cats", "#cat"));
        assertFalse(Topics.tagMatches("#catx", "#cat"));
        assertTrue(Topics.tagMatches("#catx #cat", "#cat"));
    }

    @Test public void emptyTopicSaysWhy() {
        String w = HelperService.noMatchWhy("Cats", 120, false);
        assertTrue(w, w.contains("Cats") && w.contains("120") && w.contains("sign-in"));
        assertFalse(HelperService.noMatchWhy("Cats", 3, true).contains("sign-in"));
    }

    @Test public void searchPagesTakeNoFeedAnswers() {
        assertFalse(TikTokBridge.acceptSource("topic:cats", "https://webcast.tiktok.com/webcast/feed/?aid=1"));
        assertFalse(TikTokBridge.acceptSource("search:cat", "/webcast/feed/?x"));
        assertTrue(TikTokBridge.acceptSource("topic:cats", "https://www.tiktok.com/api/search/live/full/?q=cats"));
        assertTrue(TikTokBridge.acceptSource("live", "https://webcast.tiktok.com/webcast/feed/?aid=1"));
        assertTrue(TikTokBridge.acceptSource("topic:cats", null));
        Room r = new Room();
        r.roomId = "7";
        r.user = "kit";
        TikTokBridge.liveBySearch(r);
        assertEquals(2, r.status);
        Room ended = new Room();
        ended.roomId = "8";
        ended.user = "x";
        ended.status = 4;
        TikTokBridge.liveBySearch(ended);
        assertEquals(4, ended.status);
        Room noName = new Room();
        noName.roomId = "9";
        TikTokBridge.liveBySearch(noName);
        assertEquals(0, noName.status);
    }

    @Test public void fullListsDropTheirOldest() {
        LinkedHashMap<String, Room> m = new LinkedHashMap<>();
        m.put("a", room("a", 1));
        m.put("b", room("b", 1));
        TikTokBridge.evictOldest(m);
        assertEquals(Arrays.asList("b"), new ArrayList<>(m.keySet()));
        TikTokBridge.evictOldest(new LinkedHashMap<>());        // empty: nothing happens
    }

    @Test public void topicPagesAreAStableSortedSnapshot() {
        List<Room> pool = new ArrayList<>(Arrays.asList(room("a", 5), room("b", 50), room("c", 7)));
        List<Room> snap = TikTokBridge.extendSnap(null, pool, TikTokBridge.SORT_MOST);
        assertEquals("b", snap.get(0).user);
        assertEquals("c", snap.get(1).user);
        // A bigger live found later goes after the pages already handed out, not into them.
        pool.add(room("d", 999));
        Room ended = room("e", 1000);
        ended.status = 4;
        pool.add(ended);
        snap = TikTokBridge.extendSnap(snap, pool, TikTokBridge.SORT_MOST);
        assertEquals(4, snap.size());
        assertEquals("b", snap.get(0).user);
        assertEquals("d", snap.get(3).user);
    }

    @Test public void firstTopicPageWaitsForMoreThanOneWord() {
        assertFalse(TikTokBridge.firstPageEnough(1, 0, 40, 9000));      // one live after 9 s: keep searching
        assertTrue(TikTokBridge.firstPageEnough(12, 0, 40, 9000));
        assertTrue(TikTokBridge.firstPageEnough(5, 0, 5, 9000));        // a small page is enough
        assertFalse(TikTokBridge.firstPageEnough(30, 0, 40, 7000));     // before 8 s never
        assertTrue(TikTokBridge.firstPageEnough(41, 40, 40, 9000));     // later pages: some now beats more later
    }

    @Test public void streamsAreTrimmedToTheTabletsChoicesAndSayTheirQuality() throws Exception {
        Room r = room("bob", 10);
        r.streams.add(stream("origin", 1080, 1920));
        r.streams.add(stream("uhd", 1080, 1920));
        r.streams.add(stream("hd", 720, 1280));
        r.streams.add(stream("sd", 480, 854));
        r.streams.add(stream("ld", 360, 640));
        Room.Stream ao = stream("ao", 0, 0);
        r.streams.add(ao);
        r.trimStreams();
        assertEquals(Room.KEEP_STREAMS, r.streams.size());
        assertFalse(r.streams.contains(ao));
        List<String> q = new ArrayList<>();
        for (Room.Stream s : r.streams) q.add(s.quality);
        assertTrue(q.toString(), q.contains("hd") && q.contains("ld") && (q.contains("origin") || q.contains("uhd")));
        JSONObject trimmed = r.toJson(720);
        assertEquals(720, Room.fromJson(trimmed).fq);
        assertEquals(-1, Room.fromJson(r.toJson(-1)).fq);
    }

    @Test public void signInModeLetsProvidersOpen() {
        String g = "https://accounts.google.com/o/oauth2/auth?x=1";
        assertTrue(LoginGuard.isBlockedProvider(g, false));
        assertFalse(LoginGuard.isBlockedProvider(g, true));
        assertTrue(LoginGuard.isBlockedProvider("http://accounts.google.com/x", true));     // never plain http
        assertTrue(LoginGuard.isProviderRefusal("https://accounts.google.com/signin/rejected?x"));
        assertTrue(LoginGuard.isProviderRefusal("https://accounts.google.com/o/oauth2/auth?error=disallowed_useragent"));
        assertFalse(LoginGuard.isProviderRefusal("https://www.tiktok.com/login"));
        assertEquals("https://www.tiktok.com/login", TikTokBridge.LOGIN_URL);
    }

    @Test public void chatTextIsCutByCharactersPeopleSee() {
        String emoji = "😀";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 160; i++) b.append(emoji);
        String cut = HelperService.cutCodePoints(b.toString(), 150);
        assertEquals(150, cut.codePointCount(0, cut.length()));
        assertTrue(Character.isSurrogatePair(cut.charAt(cut.length() - 2), cut.charAt(cut.length() - 1)));
        assertEquals("hi", HelperService.cutCodePoints("hi", 150));
        assertEquals("", HelperService.cutCodePoints(null, 150));
    }

    @Test public void chatStatesHaveWords() {
        for (String st : new String[]{"loading", "waiting", "none", "busy", "signin", "check", "error", "phone", "nouser", "link", ""}) {
            assertTrue(st, PlayerActivity.chatStateText(st, 0).startsWith("Chat"));
        }
        assertTrue(PlayerActivity.chatStateText("phone", 0, "locked").contains("locked"));
        assertTrue(PlayerActivity.chatStateText("waiting", 0).contains("connecting"));
    }

    @Test public void stallsStepDownToASmallerPicture() {
        List<Room.Source> l = new ArrayList<>();
        l.add(new Room.Source("a", false, "720p FLV", 720));
        l.add(new Room.Source("b", true, "720p HLS", 720));
        l.add(new Room.Source("c", false, "480p FLV", 480));
        assertEquals(2, PlayerActivity.lowerSource(l, 0));
        assertEquals(-1, PlayerActivity.lowerSource(l, 2));
        assertEquals(-1, PlayerActivity.lowerSource(l, 5));
        List<Room.Source> unknown = new ArrayList<>();
        unknown.add(new Room.Source("a", false, "main FLV", 0));
        unknown.add(new Room.Source("b", false, "x", 360));
        assertEquals(-1, PlayerActivity.lowerSource(unknown, 0));
    }

    @Test public void phoneRestFigures() throws Exception {
        JSONObject o = new JSONObject().put("pss", 41 * 1024).put("threads", 9).put("asleep", true).put("asleepSince", 600).put("batteryExempt", false);
        String t = PlayerActivity.phoneRestText(o);
        assertTrue(t, t.contains("41 MB") && t.contains("9 threads") && t.contains("10 min") && t.contains("background"));
        assertEquals("", PlayerActivity.phoneRestText(new JSONObject().put("batteryExempt", true)));
    }

    @Test public void shareLinksNeverLeaveTikTok() {
        assertTrue(TikTokApi.isTikTokHost("https://vm.tiktok.com/abc"));
        assertFalse(TikTokApi.isTikTokHost("https://evil.example/https://www.tiktok.com/@x"));
        assertNull(null);
    }

    @Test public void phoneIsLookedForEverywhereAtOnce() {
        List<String[]> c = PhoneLink.candidates("10.1.1.1", "192.168.43.1", "", Arrays.asList("10.9.9.9", "192.168.43.1"));
        assertEquals("10.1.1.1", c.get(0)[0]);
        assertEquals("192.168.43.1", c.get(1)[0]);
        assertEquals("192.168.49.1", c.get(2)[0]);
        assertEquals("10.9.9.9", c.get(3)[0]);
        for (int i = 0; i < c.size(); i++) for (int j = i + 1; j < c.size(); j++) assertFalse(c.get(i)[0].equals(c.get(j)[0]));
        assertEquals(PhoneLink.PICK_WAIT, PhoneLink.pick(new int[]{0, 1}));     // the gateway may still answer
        assertEquals(1, PhoneLink.pick(new int[]{-1, 1, 0}));
        assertEquals(0, PhoneLink.pick(new int[]{1, 0}));
        assertEquals(-1, PhoneLink.pick(new int[]{-1, -1}));
        assertEquals(Arrays.asList("c", "a", "b"), Prefs.recentFirst(Arrays.asList("a", "b", "c"), "c", 3));
        assertEquals(Arrays.asList("d", "a", "b"), Prefs.recentFirst(Arrays.asList("a", "b", "c"), "d", 3));
    }

    @Test public void hugeCoversAreDecodedSmallOrSkipped() {
        assertEquals(1, CoverLoader.capPixels(720, 960, 1));
        assertEquals(4, CoverLoader.capPixels(4000, 3000, 1));      // 12 MP -> 750 K pixels
        assertEquals(4, CoverLoader.capPixels(4000, 3000, 4));
        assertEquals(-1, CoverLoader.capPixels(100_000, 100_000, 1));
    }

    @Test public void emptyPagesAskAgainThreeTimes() {
        assertTrue(BrowseView.shouldAskAgain(false, true, false, 0));
        assertTrue(BrowseView.shouldAskAgain(false, true, false, 2));
        assertFalse(BrowseView.shouldAskAgain(false, true, false, 3));
        assertFalse(BrowseView.shouldAskAgain(true, true, false, 0));     // the page showed something
        assertFalse(BrowseView.shouldAskAgain(false, false, false, 0));   // the phone had nothing: no loop
        assertFalse(BrowseView.shouldAskAgain(false, true, true, 0));
    }

    @Test public void femaleGuessReadsNamesOnly() {
        assertTrue(Room.guessFemale("Queen Bee", "bee"));
        assertTrue(Room.guessFemale("Ana 💅", "ana"));
        assertTrue(Room.guessFemale("", "its_girl_maria"));
        assertFalse(Room.guessFemale("Sherlock", "sher.lock"));         // "her" inside a word is not "her"
        assertFalse(Room.guessFemale("Mike", "mike99"));
        assertFalse(Room.guessFemale(null, null));
        Room r = new Room();
        r.nick = "Lady Gaming";
        assertTrue(r.femaleGuess());
    }

    @Test public void savedBrowseListIsShownOnlyWhileRecent() {
        long now = 10L * 24 * 3_600_000L;
        assertTrue(PlayerActivity.savedListUsable(now - 60_000, now));
        assertFalse(PlayerActivity.savedListUsable(now - 7 * 3_600_000L, now));
        assertFalse(PlayerActivity.savedListUsable(0, now));
        assertFalse(PlayerActivity.savedListUsable(now + 60_000, now));      // a clock set back: not trusted
        assertTrue(PlayerActivity.savedListNote(now - 12 * 60_000, now).startsWith("From 12 min ago"));
        assertTrue(PlayerActivity.savedListNote(now - 10_000, now).startsWith("From a moment ago"));
        assertTrue(BrowseView.infoText(40, 0, false, "All", false, "", true).contains("still looking"));
        assertFalse(BrowseView.infoText(40, 0, false, "All", false, "", false).contains("still looking"));
    }

    @Test public void redirectsLeavingTikTokAreNotFollowed() throws Exception {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            final int[] hits = {0};
            Thread t = new Thread(() -> {
                try (java.net.Socket so = ss.accept()) {
                    hits[0]++;
                    java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(so.getInputStream()));
                    while (true) { String l = in.readLine(); if (l == null || l.isEmpty()) break; }
                    so.getOutputStream().write(("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:" + ss.getLocalPort()
                            + "/second\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                } catch (Exception ignored) { }
            });
            t.start();
            String end = Net.finalUrl("http://127.0.0.1:" + ss.getLocalPort() + "/first", 3000);
            t.join(3000);
            assertEquals("http://127.0.0.1:" + ss.getLocalPort() + "/second", end);
            assertEquals(1, hits[0]);          // the second, non-TikTok address was never fetched
        }
    }
}
