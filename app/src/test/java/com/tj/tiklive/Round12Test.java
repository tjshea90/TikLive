package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Round 12 (AI Hub merged report): the pure rules of the fixes, without Android. */
public class Round12Test {

    private static Room room(String user, String title, long viewers) {
        Room r = new Room();
        r.user = user;
        r.title = title;
        r.roomId = "id" + user;
        r.status = 2;
        r.viewers = viewers;
        return r;
    }

    // F2
    @Test public void aCheckArmsThePauseOnlyWhenItFirstShows() {
        assertTrue(TikTokBridge.armCheck(false, true));
        assertFalse(TikTokBridge.armCheck(true, true));     // the same check scanned again
        assertFalse(TikTokBridge.armCheck(true, false));
        assertFalse(TikTokBridge.armCheck(false, false));
    }

    // F3
    @Test public void passingACheckEndsAPauseTheCheckWasPartOf() {
        TikTokWeb.Backoff b = new TikTokWeb.Backoff();
        b.refuse(0, "http:403");
        assertFalse(b.checkSeen());
        b.refuse(1000, "check");
        assertTrue(b.checkSeen());
        assertEquals("http:403", b.why());                   // the first reason stays
        b.clear(2000);
        assertFalse(b.active(2000));
        assertFalse(b.checkSeen());
        b.refuse(3000, "check");                             // a new pause that starts with a check
        assertTrue(b.checkSeen());
    }

    @Test public void onlyTheSamePageTheOwnerHidLiftsByItself() {
        assertTrue(TikTokBridge.ownerPassed(true, 999_999, "", "x"));                      // on the phone's screen
        assertTrue(TikTokBridge.ownerPassed(false, 30_000, "https://www.tiktok.com/live", "https://www.tiktok.com/live"));
        assertFalse(TikTokBridge.ownerPassed(false, 30_000, "https://www.tiktok.com/live", "https://www.tiktok.com/@a"));
        assertFalse(TikTokBridge.ownerPassed(false, 61_000, "https://www.tiktok.com/live", "https://www.tiktok.com/live"));
        assertFalse(TikTokBridge.ownerPassed(false, 1000, "", ""));
    }

    // F6
    @Test public void theOwnersOwnPageMayOpenDuringATooManyPauseOnly() {
        assertTrue(TikTokWeb.Backoff.mayOpenPage("http:429", false, 100_000, 0));
        assertFalse(TikTokWeb.Backoff.mayOpenPage("http:429", false, 100_000, 90_000));   // once per 20 s
        assertFalse(TikTokWeb.Backoff.mayOpenPage("http:403", true, 100_000, 0));         // a check came with it
        assertFalse(TikTokWeb.Backoff.mayOpenPage("check", false, 100_000, 0));
        assertFalse(TikTokWeb.Backoff.mayOpenPage(null, false, 100_000, 0));
    }

    // F9
    @Test public void aProfileAnsweredUnderAnotherNameAnswersTheAskedOne() {
        Map<String, String[]> profiles = new HashMap<>();
        String[] asked = {null};
        profiles.put("anna.b", asked);
        assertSame(asked, TikTokBridge.askedProfile("profile:anna.b", profiles, p -> p[0] == null));
        asked[0] = "read";
        assertNull(TikTokBridge.askedProfile("profile:anna.b", profiles, p -> p[0] == null));   // already read: not replaced
        assertNull(TikTokBridge.askedProfile("live", profiles, p -> true));
        assertNull(TikTokBridge.askedProfile("profile:other", profiles, p -> true));
    }

    // F13
    @Test public void ownerSessionReadsNeedTheKey() {
        for (String p : new String[]{"/profile", "/videos", "/users", "/following"}) assertTrue(p, Pairing.needsKey(p));
        assertFalse(Pairing.needsKey("/feed"));
        assertFalse(Pairing.needsKey("/ping"));
        assertFalse(Pairing.needsLock("/profile"));          // the unlocked default still works
    }

    // F18 / F19
    @Test public void scoreTakesAnyCollectionAndThePaletteIsOpaque() {
        List<Room> l = Arrays.asList(room("a", "", 5), room("b", "", 5));
        assertEquals(BrowseView.scoreOf(l), BrowseView.scoreOf(new HashSet<>(l)));
        int[] p = BrowseView.palette(12, 0.45f, 0.35f);
        assertEquals(12, p.length);
        for (int c : p) assertEquals(0xFF, c >>> 24);
        assertEquals(12, new HashSet<>(Arrays.asList(Arrays.stream(p).boxed().toArray(Integer[]::new))).size());
    }

    // F22
    @Test public void infoLineSaysHowManyFavoritesAreLive() {
        String t = BrowseView.infoText(40, 2, BrowseView.orderLabel(Prefs.ORDER_TIKTOK), "All", false, "", false, 3);
        assertTrue(t, t.contains("★ 3 live"));
        assertTrue(t.contains("TikTok's order"));
        assertFalse(BrowseView.infoText(40, 0, false, "All", false, "").contains("★"));
    }

    // F23
    @Test public void ordersMapToThePhonesSort() {
        assertEquals(1, PlayerActivity.phoneSort(Prefs.ORDER_MOST));
        assertEquals(2, PlayerActivity.phoneSort(Prefs.ORDER_FEWEST));
        assertEquals(0, PlayerActivity.phoneSort(Prefs.ORDER_TIKTOK));
        assertEquals(0, PlayerActivity.phoneSort(Prefs.ORDER_FORYOU));
    }

    // F24
    @Test public void chatHintSaysWhatStandsInTheWay() {
        assertTrue(PlayerActivity.chatHint(false, true, true, false).contains("not signed in"));
        assertTrue(PlayerActivity.chatHint(true, false, false, false).contains("locked"));
        assertTrue(PlayerActivity.chatHint(true, true, false, false).contains("another tablet"));
        assertTrue(PlayerActivity.chatHint(true, true, true, true).contains("check"));
        assertEquals("", PlayerActivity.chatHint(true, true, true, false));
    }

    // F26
    @Test public void favoritesWindowRotatesThroughEveryone() {
        List<String> f = new ArrayList<>();
        for (int i = 0; i < 101; i++) f.add("u" + i);
        HashSet<String> seen = new HashSet<>();
        int cursor = 0;
        for (int k = 0; k < 3; k++) {
            List<String> w = PlayerActivity.favWindow(f, cursor, 40);
            assertEquals(40, w.size());
            seen.addAll(w);
            cursor = (cursor + w.size()) % f.size();
        }
        assertEquals(101, seen.size());
        assertEquals(3, PlayerActivity.favWindow(Arrays.asList("a", "b", "c"), 7, 40).size());
        assertTrue(PlayerActivity.favWindow(Collections.emptyList(), 0, 40).isEmpty());
    }

    // F27
    @Test public void signedNoteIsHonest() {
        assertTrue(PlayerActivity.signedNote("0", Prefs.ORDER_MOST).contains("not signed in"));
        assertTrue(PlayerActivity.signedNote("1", Prefs.ORDER_TIKTOK).contains("your account"));
        assertEquals("", PlayerActivity.signedNote("1", Prefs.ORDER_MOST));
        assertEquals("", PlayerActivity.signedNote("", Prefs.ORDER_TIKTOK));     // an older phone says nothing
    }

    // F29
    @Test public void tasteLearnsWatchTimeAndWords() {
        Taste t = new Taste();
        t.add("Anna", 600, 600, "Cooking pasta tonight");
        t.add("bob", 10, 10, "gaming marathon");           // skimmed: no words learned
        assertEquals(600, t.seconds("anna"));
        Taste back = Taste.parse(t.save());
        assertEquals(600, back.seconds("ANNA"));
        assertEquals(10, back.seconds("bob"));
        java.util.Set<String> top = back.topWords(5, null);
        assertTrue(top.contains("cooking"));
        assertFalse(top.contains("gaming"));
        assertFalse(top.contains("tonight") && top.contains("live"));
        // Anna's 10 minutes: 3 per 5 minutes = 6; a stranger whose title shares "pasta": 2; an unrelated one: 0.
        assertEquals(6, Taste.score(600, "", top));
        assertEquals(2, Taste.score(0, "Fresh pasta live", top));
        assertEquals(0, Taste.score(0, "something else", top));
        List<Room> l = new ArrayList<>(Arrays.asList(room("x", "random", 900), room("y", "pasta night", 5), room("anna", "hi", 1)));
        back.sort(l, top);
        assertEquals("anna", l.get(0).user);
        assertEquals("y", l.get(1).user);
        assertEquals("x", l.get(2).user);
    }

    @Test public void tasteSurvivesDamageAndStaysSmall() {
        Taste t = Taste.parse("good\t120\tword\nbroken line\n\tno-name\t5\nbad\tNaN\t\nneg\t-5\t");
        assertEquals(1, t.size());
        assertEquals(120, t.seconds("good"));
        for (int i = 0; i < Taste.MAX + 50; i++) t.add("u" + i, 1, 1, "");
        assertEquals(Taste.MAX, t.size());
        assertEquals(0, t.seconds("good"));                 // the least recently watched went first
        t.add("has space", 100, 100, "");                    // never a name with a space or tab
        assertEquals(0, t.seconds("has space"));
    }

    // F30
    @Test public void aDryListLooksAgainAtMostEveryFourMinutes() {
        assertTrue(PlayerActivity.shouldLookAgain(false, true, true, false, PlayerActivity.DRY_LOOK_MS));
        assertFalse(PlayerActivity.shouldLookAgain(false, true, true, false, PlayerActivity.DRY_LOOK_MS - 1));
        assertFalse(PlayerActivity.shouldLookAgain(true, true, true, false, 999_999));      // the phone still looks
        assertFalse(PlayerActivity.shouldLookAgain(false, false, true, false, 999_999));    // off the screen
        assertFalse(PlayerActivity.shouldLookAgain(false, true, true, true, 999_999));      // a profile is over it
    }

    // F7
    @Test public void feedAsksAreSlowerAndStopWhenNothingComes() {
        assertTrue(TikTokBridge.MORE_GAP_MS >= 3000);
        assertTrue(TikTokBridge.MORE_STILL <= 3);
        assertTrue(TikTokBridge.MORE_ASKS <= 8);
    }
}
