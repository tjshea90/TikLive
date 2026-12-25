package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Round 13 (Tj's own TikTok account drives Browse; TikLive's learned picks only as a backup): the pure rules. */
public class Round13Test {

    private static Room room(String user, String title, long viewers) {
        Room r = new Room();
        r.user = user;
        r.title = title;
        r.roomId = "1" + Math.abs(user.hashCode()) + "000000";
        r.status = 2;
        r.viewers = viewers;
        return r;
    }

    // ---- the account check

    @Test public void passportAnswersAreReadCarefully() {
        String[] in = Reco.fromPassport("{\"message\":\"success\",\"data\":{\"user_id_str\":\"6812345678\",\"username\":\"tj.lives\"}}");
        assertEquals(Reco.IN, in[0]);
        assertEquals("tj.lives", in[1]);
        String[] noName = Reco.fromPassport("{\"message\":\"success\",\"data\":{\"user_id\":6812345678}}");
        assertEquals(Reco.IN, noName[0]);
        assertEquals("", noName[1]);
        assertEquals(Reco.OUT, Reco.fromPassport("{\"message\":\"error\",\"data\":{\"error_code\":1,\"description\":\"Please log in\"}}")[0]);
        assertEquals(Reco.OUT, Reco.fromPassport("{\"message\":\"error\",\"data\":{\"description\":\"session expired\"}}")[0]);
        // An error that says nothing about the session (too many requests, a check) is not "signed out".
        assertEquals(Reco.UNKNOWN, Reco.fromPassport("{\"message\":\"error\",\"data\":{\"error_code\":7,\"description\":\"too frequent\"}}")[0]);
        assertEquals(Reco.UNKNOWN, Reco.fromPassport("<html>check</html>")[0]);
        assertEquals(Reco.UNKNOWN, Reco.fromPassport("")[0]);
        assertEquals(Reco.UNKNOWN, Reco.fromPassport(null)[0]);
        assertEquals(Reco.UNKNOWN, Reco.fromPassport("{\"message\":\"success\",\"data\":{\"user_id_str\":\"0\"}}")[0]);
        // A name that is not a handle is never shown.
        assertEquals("", Reco.fromPassport("{\"message\":\"success\",\"data\":{\"user_id_str\":\"5\",\"username\":\"<b>x</b>\"}}")[1]);
    }

    @Test public void theCookieDecidesFirst() {
        assertEquals(Reco.OUT, Reco.state(false, Reco.IN));
        assertEquals(Reco.IN, Reco.state(true, Reco.IN));
        assertEquals(Reco.EXPIRED, Reco.state(true, Reco.EXPIRED));
        assertEquals(Reco.UNKNOWN, Reco.state(true, Reco.UNKNOWN));
        assertTrue(Reco.accountUsable(Reco.IN));
        assertTrue(Reco.accountUsable(Reco.UNKNOWN));          // a cookie not checked yet still counts
        assertFalse(Reco.accountUsable(Reco.EXPIRED));
        assertFalse(Reco.accountUsable(Reco.OUT));
    }

    @Test public void handlesAreCleaned() {
        assertEquals("tj_live.1", Reco.cleanName("@tj_live.1"));
        assertEquals("", Reco.cleanName("a b"));
        assertEquals("", Reco.cleanName("x\ny"));
        assertEquals("", Reco.cleanName(null));
        assertEquals("", Reco.cleanName("abcdefghijabcdefghijabcdefghijabcdefghijX"));    // 41 characters
    }

    // ---- the For You page

    @Test public void forYouItemsGiveTheLiveCreatorsInOrder() {
        String page = "{\"itemList\":["
                + "{\"id\":\"1\",\"author\":{\"uniqueId\":\"Alpha\",\"roomId\":\"7451234567890123456\"}},"
                + "{\"id\":\"2\",\"author\":{\"uniqueId\":\"beta\",\"roomId\":\"\"}},"
                + "{\"id\":\"3\",\"author\":{\"uniqueId\":\"gamma\",\"roomId\":\"0\"}},"
                + "{\"id\":\"4\",\"liveRoomInfo\":{\"roomID\":\"7459999999999999999\",\"ownerInfo\":{\"uniqueId\":\"delta\"}}},"
                + "{\"id\":\"5\",\"author\":{\"uniqueId\":\"alpha\",\"roomId\":\"7451234567890123456\"}},"
                + "{\"id\":\"6\",\"author\":{\"uniqueId\":\"eps\",\"roomId\":7450000000000000001}}"
                + "],\"hasMore\":true}";
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        assertEquals(6, Reco.fypLives(page, out));
        assertEquals(Arrays.asList("alpha", "delta", "eps"), new ArrayList<>(out.keySet()));
        assertEquals("7459999999999999999", out.get("delta"));
        assertEquals("7450000000000000001", out.get("eps"));       // a number, as TikTok sometimes writes it
        assertEquals(0, Reco.fypLives("{\"statusCode\":0}", out));
        assertEquals(0, Reco.fypLives("not json", out));
        assertEquals(0, Reco.fypLives(null, out));
    }

    @Test public void roomIdsMustLookLikeRoomIds() {
        assertEquals("", Reco.roomIdOf(null));
        assertEquals("", Reco.roomIdOf("0"));
        assertEquals("", Reco.roomIdOf("12"));
        assertEquals("", Reco.roomIdOf("74512x"));
        assertEquals("7451234567", Reco.roomIdOf(" 7451234567 "));
    }

    @Test public void keepFirstKeepsThePageOrder() {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) m.put("u" + i, "r" + i);
        Reco.keepFirst(m, 20);
        assertEquals(20, m.size());
        assertTrue(m.containsKey("u0"));
        assertTrue(m.containsKey("u19"));
        assertFalse(m.containsKey("u20"));
    }

    // ---- which source Browse uses

    @Test public void theAccountIsUsedWheneverItCanBe() {
        assertEquals(Reco.SRC_ACCOUNT, Reco.source("1", Reco.IN, false, 40));
        assertEquals(Reco.SRC_ACCOUNT, Reco.source("1", Reco.UNKNOWN, false, 40));
        assertEquals(Reco.SRC_ACCOUNT, Reco.source("1", "", false, 40));             // a phone that has the cookie but no check yet
        assertEquals(Reco.SRC_BACKUP, Reco.source("0", Reco.OUT, false, 40));
        assertEquals(Reco.SRC_BACKUP, Reco.source("", "", false, 40));              // an older phone says nothing
        assertEquals(Reco.SRC_BACKUP, Reco.source("1", Reco.EXPIRED, false, 40));
        assertEquals(Reco.SRC_BACKUP, Reco.source("1", Reco.IN, true, 40));         // a check
        assertEquals(Reco.SRC_BACKUP, Reco.source("1", Reco.IN, false, 0));         // an empty feed
    }

    @Test public void theBackupSaysWhy() {
        assertTrue(Reco.backupWhy("0", Reco.OUT, false, 9).contains("not signed in"));
        assertTrue(Reco.backupWhy("1", Reco.EXPIRED, false, 9).contains("expired"));
        assertTrue(Reco.backupWhy("1", Reco.IN, true, 9).contains("check"));
        assertTrue(Reco.backupWhy("1", Reco.IN, false, 0).contains("empty"));
        assertTrue(Reco.backupWhy("", "", false, 9).contains("older"));
        String acc = Reco.sourceLine(Reco.SRC_ACCOUNT, "tj.lives", "");
        assertTrue(acc.contains("your TikTok account @tj.lives"));
        assertTrue(acc.contains("For You"));
        assertFalse(Reco.sourceLine(Reco.SRC_ACCOUNT, "", "").contains("@"));
        String b = Reco.sourceLine(Reco.SRC_BACKUP, "", "the phone is not signed in to TikTok");
        assertTrue(b.contains("backup"));
        assertTrue(b.contains("because the phone is not signed in"));
        assertTrue(PlayerActivity.otherOrderLine(Reco.SRC_ACCOUNT, "x", "", Prefs.ORDER_MOST).contains("most viewers"));
        assertTrue(PlayerActivity.otherOrderLine(Reco.SRC_BACKUP, "", "TikTok is showing a check on the phone", Prefs.ORDER_TIKTOK).contains("without your account"));
        assertTrue(PlayerActivity.stillSignedIn("1", Reco.IN));
        assertTrue(PlayerActivity.stillSignedIn("1", ""));
        assertFalse(PlayerActivity.stillSignedIn("1", Reco.EXPIRED));
        assertFalse(PlayerActivity.stillSignedIn("0", Reco.UNKNOWN));
        assertFalse(PlayerActivity.stillSignedIn("", ""));
    }

    @Test public void forYouOrderPutsTheAccountsPicksFirst() {
        assertEquals(0, Reco.rank(Room.PICK_FOLLOWING, 0));
        assertEquals(0, Reco.rank(Room.PICK_NONE, 1));        // TikTok says Tj follows them
        assertEquals(1, Reco.rank(Room.PICK_FYP, 0));
        assertEquals(Reco.RANK_BACKUP, Reco.rank(Room.PICK_BACKUP, 0));        // round 15: ◈ related goes at 2
        assertEquals(2, Reco.rank(Room.PICK_RELATED, 0));
        assertEquals(Reco.RANK_REST, Reco.rank(Room.PICK_NONE, 0));
        assertEquals(4, BrowseView.PICK_GLYPH.length);
    }

    @Test public void tiktoksOrderIsTheFreshPagesOrder() {
        Room a = room("a", "", 1), b = room("b", "", 2), c = room("c", "", 3), d = room("d", "", 4);
        a.seenAt = 5; b.seenAt = 100; c.seenAt = 7; d.seenAt = 120;
        List<Room> l = new ArrayList<>(Arrays.asList(a, b, c, d));
        TikTokBridge.freshFirst(l, 100);
        assertEquals(Arrays.asList(b, d, a, c), l);
        List<Room> all = new ArrayList<>(Arrays.asList(a, c));
        TikTokBridge.freshFirst(all, 100);                    // none fresh: as it was
        assertEquals(Arrays.asList(a, c), all);
    }

    // ---- the backup's searches

    @Test public void backupSearchTopics() {
        assertEquals("p:cats,gta,yoga", Reco.picksTopic(Arrays.asList("Cats", "gta", "yoga", "cats", "no")));
        assertNull(Reco.picksTopic(Collections.emptyList()));
        assertNull(Reco.picksTopic(Arrays.asList("é", "a b")));
        assertEquals("p:cats,dogs,golf,food", Reco.picksTopic(Arrays.asList("cats", "dogs", "golf", "food", "yoga")));      // round 25: words of the lists only
        assertTrue(Reco.isPicks("p:cats,gta6"));
        assertFalse(Reco.isPicks("p:"));
        assertFalse(Reco.isPicks("p:a,b"));
        assertFalse(Reco.isPicks("p:aaa,bbb,ccc,ddd,eee"));
        assertFalse(Reco.isPicks("p:aaa&x=1"));
        assertEquals(Arrays.asList("cats", "gta6"), Reco.pickWords("p:cats,gta6"));
        assertTrue(Topics.known("p:cats,gta6"));
        assertEquals("Picked for you", Topics.label("p:cats"));
        assertEquals(Arrays.asList("cats", "gta6"), Topics.words("p:cats,gta6"));
        assertEquals(2, Topics.sources("p:cats,gta6").size());
    }

    // ---- the backup learns from favorites and watch time

    @Test public void favoritesTeachTheBackup() {
        Taste t = new Taste();
        t.favorite("Kitty", "Cat cafe stream");
        assertEquals(Taste.FAVORITE_S, t.seconds("kitty"));
        t.favorite("kitty", "");                             // added again: no more credit
        assertEquals(Taste.FAVORITE_S, t.seconds("kitty"));
        t.add("gamer", 1200, 600, "GTA6 heists tonight");
        List<String> w = t.searchWords(6, Collections.singletonList("Rescue kittens live"));
        assertEquals("gta6", w.get(0));                       // the longest-watched creator's words first
        assertTrue(w.contains("cafe"));
        assertTrue(w.contains("rescue") || w.contains("kittens"));
        assertTrue(w.size() <= 6);
        assertEquals(4, t.searchWords(4, null).size());
        // Words alone never make an entry; they add to one that exists.
        t.learnWords("nobody", "Fishing trip");
        assertEquals(0, t.seconds("nobody"));
        t.learnWords("gamer", "Racing cars");
        assertEquals(1200, t.seconds("gamer"));
        Taste back = Taste.parse(t.save());
        assertEquals(1200, back.seconds("gamer"));
        assertEquals(Taste.FAVORITE_S, back.seconds("kitty"));
    }

    @Test public void aFavoriteSeenLiveFirstTimeStillCounts() {
        Taste t = new Taste();
        t.learnWords("newfav", "Knitting night");            // not known yet: nothing (the favorite() call gives credit)
        assertTrue(t.isEmpty());
        t.favorite("newfav", "Knitting night");
        assertEquals(Collections.singletonList("knitting"), t.searchWords(1, null));
    }

    // ---- what goes between the phone and the tablet

    @Test public void thePickTravelsWithTheRoom() throws Exception {
        Room r = room("alpha", "hi", 10);
        r.pick = Room.PICK_FYP;
        Room back = Room.fromJson(r.toJson());
        assertEquals(Room.PICK_FYP, back.pick);
        assertEquals(Room.PICK_NONE, Room.fromJson(room("b", "", 1).toJson()).pick);
        org.json.JSONObject bad = room("c", "", 1).toJson().put("pk", 99);
        assertEquals(Room.PICK_NONE, Room.fromJson(bad).pick);
        Room old = room("alpha", "hi", 10);
        old.pick = Room.PICK_FOLLOWING;
        Room fresh = room("alpha", "hi", 12);
        assertEquals(Room.PICK_FOLLOWING, TikTokBridge.merge(old, fresh).pick);
    }

    @Test public void theNewPhonePathsNeedTheKeyAndHoldTheCpu() {
        for (String p : new String[]{"/foryoupage", "/watch"}) {
            assertTrue(p, Pairing.needsKey(p));
            assertTrue(p, HelperService.isWork(p));
            assertFalse(p, Pairing.needsLock(p));
        }
    }

    // ---- the words Tj reads

    @Test public void thePhoneAndSettingsSayWhatTheAccountDoes() {
        assertTrue(MainActivity.accountLine(false, Reco.OUT, "").contains("Not signed in"));
        assertTrue(MainActivity.accountLine(true, Reco.EXPIRED, "x").contains("expired"));
        assertTrue(MainActivity.accountLine(true, Reco.IN, "tj.lives").contains("as @tj.lives"));
        assertTrue(MainActivity.accountLine(true, Reco.UNKNOWN, "").contains("For You"));
        assertTrue(PlayerActivity.phoneAccountText(false, "", "").contains("backup"));
        assertTrue(PlayerActivity.phoneAccountText(true, Reco.EXPIRED, "").contains("expired"));
        assertTrue(PlayerActivity.phoneAccountText(true, Reco.IN, "tj.lives").contains("@tj.lives"));
    }
}
