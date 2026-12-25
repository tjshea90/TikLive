package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Round 23: Browse's background search for women's names and topics, "women only", and TikTok's feed channels. Pure parts. */
public class Round23Test {
    private static final long MIN = 60_000L, T0 = 1_800_000_000_000L;

    private static Room room(String user, String nick, String title) {
        Room r = new Room();
        r.user = user; r.nick = nick; r.title = title; r.status = 2;
        return r;
    }

    // ---------------------------------------------------------------- the words

    @Test public void everyWordIsAboutAdultsAndUsedOnce() {
        Set<String> seen = new HashSet<>();
        List<String> all = new ArrayList<>(Arrays.asList(Sweep.NAMES));
        all.addAll(Arrays.asList(Sweep.TOPICS));
        for (String w : all) {
            assertTrue(w, Sweep.adult(w));
            assertTrue("twice: " + w, seen.add(w));
        }
        assertEquals("every word is searched", all.size(), new Sweep().size());
        for (String w : Topics.words(Topics.WOMEN)) assertTrue(w, Sweep.adult(w));
        for (String w : Reco.WOMEN_WORDS) assertTrue(w, Sweep.adult(w));
    }

    @Test public void wordsThatPointAtMinorsOrSchoolAreRefused() {
        for (String w : new String[]{"teen", "teenage girl", "girls", "girl live", "school", "high school", "college", "student", "young mom",
                "baby", "little sister", "16", "class of 2027", "cheerleader", "prom", "", " ", "a", "söme", "back to school grwm"}) assertFalse(w, Sweep.adult(w));
        assertFalse(Sweep.adult(null));
        assertTrue(Sweep.adult("women over 30"));
        assertTrue(Sweep.adult("stay at home mom"));
    }

    @Test public void aLiveThatSaysItsHostIsUnder18IsSeen() {
        for (String t : new String[]{"im 16 ask me stuff", "15 y/o", "17f bored", "8th grade vibes", "high school senior", "teen mom", "just turned 17"})
            assertTrue(t, Sweep.minorHint(t));
        for (String t : new String[]{"", "Kayla 26", "24/7 live", "sale 10% off", "PK 5v5", "over 30 club", "1.6k goal", "day 16 of 30", "18+ only",
                "18+ only, no minors", "no underage", "im 12 weeks pregnant", "I'm 10 years sober"})
            assertFalse(t, Sweep.minorHint(t));
        assertFalse(Sweep.minorHint(null));
    }

    @Test public void theFirstSearchesAreTjsExamplesAndNamesInTurn() {
        Sweep s = new Sweep();
        List<String> l = new ArrayList<>();
        for (int i = 0; i < 9; i++) l.add(s.next(T0 + i));
        assertEquals(Arrays.asList("beautiful", "kayla", "lauren", "fit check", "ashley", "megan", "women", "emily", "rachel"), l);
    }

    @Test public void aVisitGoesOnWhereTheLastOneStoppedWithTheBestWordsFirst() {
        Sweep s = new Sweep();
        long now = T0;
        for (int i = 0; i < 60; i++) {
            String w = s.next(now);
            s.answered(w, 20, "kayla".equals(w) ? 15 : "makeup".equals(w) ? 9 : i % 2, now);
            now += 3000;
        }
        Sweep later = new Sweep();                                        // the phone's app started anew an hour later
        later.parse(s.save(), now + 60 * MIN);
        later.newRun();
        assertEquals("kayla", later.next(now + 60 * MIN));
        assertEquals("makeup", later.next(now + 60 * MIN + 1));
        String third = later.next(now + 60 * MIN + 2);
        assertEquals("a word never asked", 0, later.get(third).asks);
    }

    @Test public void goodWordsComeBackAfter20MinutesOthersAfterAnHourEmptyOnesAfterDays() {
        Sweep s = new Sweep();
        for (String w; (w = s.next(T0)) != null; ) s.answered(w, "women".equals(w) || "kayla".equals(w) ? 20 : 5, "kayla".equals(w) ? 10 : 0, T0);
        s.answered("lauren", 0, 0, T0);
        s.answered("lauren", 0, 0, T0);                                   // empty twice in a row: rests
        assertNull(s.next(T0 + 19 * MIN));
        s.newRun();
        assertEquals("kayla", s.next(T0 + 21 * MIN));
        assertNull(s.next(T0 + 22 * MIN));
        Set<String> hour = new HashSet<>();
        for (String w; (w = s.next(T0 + 61 * MIN)) != null; ) hour.add(w);
        assertFalse(hour.contains("lauren"));
        assertTrue(hour.contains("women"));
        assertTrue(Sweep.dead(s.get("lauren"), T0 + 4 * 24 * 60 * MIN));
        assertFalse(Sweep.dead(s.get("lauren"), T0 + 6 * 24 * 60 * MIN));
    }

    @Test public void theMemoryFileSurvivesDamage() {
        Sweep s = new Sweep();
        s.answered("kayla", 20, 12, T0);
        s.refused(T0);
        String raw = s.save();
        assertFalse(s.dirty());
        Sweep t = new Sweep();
        t.parse("nonsense\n" + raw + "girls\t3\t0\t9\t5\nlauren\tx\t0\t1\t5\nashley\t1\t0\tNaN\t5\namanda\t1\t0\t3\t" + (T0 + 99 * MIN) + "\n\t\t\t\t\n", T0 + MIN);
        assertEquals(12, t.get("kayla").fresh, 0.01);
        assertEquals(1, t.get("kayla").asks);
        assertNull("not in the lists any more", t.get("girls"));
        assertEquals(0, t.get("lauren").asks);
        assertEquals(0, t.get("ashley").asks);
        assertEquals("from the future", 0, t.get("amanda").asks);
        assertEquals(1, t.level(T0 + MIN));
        t.parse(null, T0);
    }

    // ---------------------------------------------------------------- the pace

    @Test public void thePaceIsAboutTwentyAMinuteAndSlowsAfterTikToksStops() {
        assertEquals(1500, Sweep.gap(0, 0, 0, false));
        assertEquals(1500, Sweep.gap(Sweep.FAST_CALLS - 1, 0, 0, false));
        assertEquals(3000, Sweep.gap(Sweep.FAST_CALLS, 0, 0, false));
        assertEquals(10_000, Sweep.gap(0, 0, 0, true));
        assertEquals("no quick start after a stop", 6000, Sweep.gap(0, 1, 0, false));
        assertEquals(12_000, Sweep.gap(0, 2, 0, false));
        assertEquals(Sweep.MAX_GAP_MS, Sweep.gap(500, 4, 0, true));
        Sweep s = new Sweep();
        for (int i = 0; i < 9; i++) s.refused(T0);
        assertEquals(Sweep.MAX_LEVEL, s.level(T0));
        assertEquals(Sweep.MAX_LEVEL - 1, s.level(T0 + 25 * 60 * MIN));      // one step back per quiet day
        assertEquals(0, s.level(T0 + 30L * 24 * 60 * MIN));
    }

    @Test public void whatStopsTheSearch() {
        assertEquals("", Sweep.stopWhy(100, 10, true, false, false, false));
        assertFalse(Sweep.stopWhy(100, 10, true, true, false, false).isEmpty());
        assertFalse(Sweep.stopWhy(100, 10, true, false, true, false).isEmpty());
        assertFalse(Sweep.stopWhy(100, 10, true, false, false, true).isEmpty());
        assertFalse(Sweep.stopWhy(100, 10, false, false, false, false).isEmpty());
        assertFalse(Sweep.stopWhy(Sweep.FULL, 10, true, false, false, false).isEmpty());
        assertFalse(Sweep.stopWhy(100, Sweep.PER_INTEREST, true, false, false, false).isEmpty());
        for (String p : new String[]{"/room", "/chat", "/say", "/watch", "/profile", "/videos", "/media", "/follow", "/users", "/search", "/loginqr"}) assertTrue(p, HelperService.stopsSweep(p));
        for (String p : new String[]{"/feed", "/feedinfo", "/topic", "/following", "/related", "/foryoupage", "/picks", "/ping", "/diag", "/wake", "/taste", "", null}) assertFalse(p, HelperService.stopsSweep(p));
    }

    @Test public void aSearchAnswerIsReadOnce() throws Exception {
        String live = "{\"status_code\":0,\"data\":[{\"live_info\":{\"id_str\":\"71\",\"title\":\"hi\",\"status\":2,\"owner\":{\"display_id\":\"kayla.r\",\"nickname\":\"Kayla\"}}}]}";
        Sweep.Answer a = Sweep.read(live, 80);
        assertTrue(a.json);
        assertEquals(0, a.code);
        assertEquals(1, a.rooms.size());
        assertEquals("kayla.r", a.rooms.get(0).user);
        assertFalse(Sweep.read("", 80).json);
        assertFalse(Sweep.read("<html>", 80).json);
        assertEquals(2483, Sweep.read("{\"status_code\":2483}", 80).code);
    }

    // ---------------------------------------------------------------- women only

    @Test public void whatASearchSaysAboutALive() {
        assertEquals(2, Sweep.hintOf("kayla", "Kayla Rose", "kr22"));
        assertEquals(2, Sweep.hintOf("kayla", "", "itskaylarose"));
        assertEquals("a short name only as a word", 1, Sweep.hintOf("amy", "Tamy", "gamyx"));
        assertEquals(2, Sweep.hintOf("amy", "Amy", "x"));
        assertEquals("April is a month too", 1, Sweep.hintOf("april", "April sale", "shop"));
        assertEquals(1, Sweep.hintOf("makeup", "x", "y"));
        assertEquals(1, Sweep.hintOf(" Ladies ", "x", "y"));
        assertEquals(0, Sweep.hintOf("gta 6", "Kayla", "kayla"));
        assertEquals(0, Sweep.hintOf(null, "Kayla", "kayla"));
    }

    @Test public void signsOfAWoman() {
        assertEquals(Women.STRONG, Women.sign(room("kr22", "Kayla ✨", ""), Prefs.NONE));
        assertEquals(Women.STRONG, Women.sign(room("lauren.b", "", ""), Prefs.NONE));
        assertEquals(Women.STRONG, Women.sign(room("x1", "👸", ""), Prefs.NONE));
        assertEquals(Women.WEAK, Women.sign(room("x1", "x", "GRWM for work"), Prefs.NONE));
        assertEquals(Women.NONE, Women.sign(room("x1", "x", "ranked grind"), Prefs.NONE));
        assertEquals(Women.MAN, Women.sign(room("mike_tv", "", "grwm"), Prefs.NONE));
        assertEquals(Women.MAN, Women.sign(room("x1", "Big John", ""), Prefs.NONE));
        Room found = room("x1", "x", "hello");
        found.womanHint = 1;
        assertEquals(Women.WEAK, Women.sign(found, Prefs.NONE));
        Room man = room("carlos88", "Carlos", "hello");
        man.womanHint = 1;
        assertEquals("a man found by a women's search", Women.MAN, Women.sign(man, Prefs.NONE));
        assertEquals("Tj's mark wins", Women.STRONG, Women.sign(man, Prefs.FEMALE));
        assertEquals("Tj's mark wins", Women.MAN, Women.sign(room("kayla", "Kayla", ""), Prefs.MALE));
        Room says = room("x1", "x", "");
        says.gender = 1;
        assertEquals(Women.MAN, Women.sign(says, Prefs.NONE));
        says.gender = 2;
        assertEquals(Women.STRONG, Women.sign(says, Prefs.NONE));
    }

    @Test public void namesThatAreAlsoOrdinaryWordsDoNotDecide() {
        assertEquals(Women.NONE, Women.sign(room("willpower", "I will win", "chase the grant"), Prefs.NONE));
        for (String n : Sweep.NAMES) assertFalse(n + " is on the men's list", Women.textSign(n, "", "") == Women.MAN);
        assertEquals("inside a word it is no name", Women.NONE, Women.textSign("johnsonville", "tompkins", ""));
        assertEquals("a last name or a place", Women.NONE, Women.textSign("Olivia Martin", "zoe_jackson", ""));
        assertEquals(Women.WEAK, Women.textSign("San Diego Beauty", "sdb", "lashes and nails"));
        assertEquals("as the first word it is his", Women.MAN, Women.textSign("Martin", "x", ""));
        assertEquals(Women.MAN, Women.textSign("x", "martin.live", ""));
        assertEquals("Julian is not Julia", 1, Sweep.hintOf("julia", "Julian", "julian_x"));
        assertEquals(1, Sweep.hintOf("diana", "Indiana Mike", "x"));
        assertEquals(Women.MAN, Women.sign(room("ncdave", "North Carolina Dave", ""), Prefs.NONE));
    }

    @Test public void theWomenFilterKeepsFollowedCreatorsAndTopicsTjChose() {
        Room plain = room("x1", "x", "hi"), followed = room("x2", "x", "hi"), woman = room("kayla1", "Kayla", "");
        followed.follow = 1;
        int f = Prefs.FILTER_WOMEN;
        assertFalse(BrowseView.passes(f, Topics.ALL, plain, Prefs.NONE));
        assertTrue(BrowseView.passes(f, Topics.ALL, followed, Prefs.NONE));
        assertFalse(BrowseView.passes(f, Topics.ALL, followed, Prefs.MALE));
        assertTrue(BrowseView.passes(f, Topics.ALL, woman, Prefs.NONE));
        assertFalse(BrowseView.passes(f, Topics.WOMEN, plain, Prefs.NONE));
        assertTrue("GTA 6 shows everyone but ♂", BrowseView.passes(f, "gta", plain, Prefs.NONE));
        assertFalse(BrowseView.passes(f, "gta", plain, Prefs.MALE));
        assertTrue("Show everyone", BrowseView.passes(2, Topics.ALL, plain, Prefs.NONE));
        assertTrue(BrowseView.passes(3, Topics.ALL, plain, Prefs.NONE));
    }

    @Test public void theHintTravelsToTheTabletAndOldJsonReads() throws Exception {
        Room r = room("x1", "x", "");
        r.womanHint = 2;
        assertEquals(2, Room.fromJson(r.toJson()).womanHint);
        assertTrue(Room.fromJson(r.toJson()).femaleGuess());
        r.womanHint = 1;
        assertEquals(1, Room.fromJson(r.toJson()).womanHint);
        assertFalse(Room.fromJson(r.toJson()).femaleGuess());
        r.womanHint = 0;
        assertFalse(r.toJson().has("wh"));
        assertEquals(2, Room.fromJson(new JSONObject().put("user", "a").put("wh", 99)).womanHint);
    }

    @Test public void laterPagesStayBelowTheOnesBefore() {
        List<Room> l = new ArrayList<>();
        int[] b = {2, 0, 1, 0, 2, 1};
        for (int i = 0; i < b.length; i++) { Room r = room("u" + i, "", ""); r.batch = b[i]; l.add(r); }
        BrowseView.byBatch(l);
        StringBuilder s = new StringBuilder();
        for (Room r : l) s.append(r.user);
        assertEquals("u1u3u2u5u0u4", s.toString());
        BrowseView.byBatch(new ArrayList<>());
        List<Room> same = new ArrayList<>(Arrays.asList(room("a", "", ""), room("b", "", "")));
        BrowseView.byBatch(same);
        assertEquals("a", same.get(0).user);
    }

    @Test public void theCountLineSaysWhatIsSearched() {
        assertEquals("40 found · searching “kayla” · 412 on the phone, tap here to sort them in · All · For you",
                BrowseView.infoText(40, 0, "For you", "All", false, "", true, 0, 412, "kayla", true));
        assertEquals("40 found · still looking · All · For you", BrowseView.infoText(40, 0, "For you", "All", false, "", true, 0, 40, "", false));
        assertEquals("No lives to show. Searching “kayla”…", BrowseView.infoText(0, 0, "For you", "All", false, "", false, 0, 0, "kayla", false));
        assertEquals("No lives to show · 3 hidden by the filter.", BrowseView.infoText(0, 3, "For you", "All", false, "", false, 0, 0, "", false));
    }

    // ---------------------------------------------------------------- TikTok's feed channels

    private static Discover.Chain chain(String ch, boolean ours, int answers, int rooms) {
        Discover.Chain c = new Discover.Chain(ch, ours);
        c.template = "https://webcast.us.tiktok.com/webcast/feed/?channel_id=" + ch;
        for (int i = 0; i < answers; i++) c.answered(rooms);
        return c;
    }

    @Test public void theGamingAndFollowingChannelsAreNeverAsked() {
        assertFalse(chain(Discover.GAMING, false, 3, 12).askable());
        assertFalse(chain(Discover.FOLLOWING, false, 3, 0).askable());
        assertTrue(chain("86", false, 3, 18).askable());
        assertTrue(chain("87", true, 0, 0).productive());
    }

    @Test public void aChannelWithLivesReplacesAnEmptyMainOne() {
        Discover.Chain following = chain("42", false, 0, 0), best = chain("86", false, 1, 18), games = chain(Discover.GAMING, false, 1, 20);
        assertTrue("at once: the main one is never asked", Discover.betterMain(following, best, 18));
        assertFalse(Discover.betterMain(following, games, 20));
        assertFalse(Discover.betterMain(following, best, 0));
        assertFalse(Discover.betterMain(best, best, 18));
        assertFalse(Discover.betterMain(null, best, 18));
        Discover.Chain small = chain("87", false, 4, 6);
        assertTrue(Discover.betterMain(small, best, 18));
        assertFalse("not for a little more", Discover.betterMain(small, best, 8));
        assertFalse(Discover.betterMain(small, chain("86", true, 1, 18), 18));
    }

    @Test public void aChannelIsAskedWithSignedCallsFirstThenPlainRepeats() {
        Discover.Chain c = chain("86", false, 0, 0);
        assertFalse(c.signedOff);
        c.signedAnswer(false);
        c.signedAnswer(true);
        c.signedAnswer(false);
        assertFalse(c.signedOff);
        c.signedAnswer(false);
        assertTrue(c.signedOff);
        assertTrue("the plain repeats are left", c.askable());
        for (int i = 0; i < Discover.CHAIN_ZERO_STOP; i++) c.replayStatus(0);
        assertFalse(c.askable());
        assertNotNull(c.text());
        assertEquals(Collections.emptyList(), Discover.extraChannels(Arrays.asList("86", "87"), 0));
    }

    @Test public void aSearchStoppedByACheckStartsAgainAsSoonAsTheCheckIsSolved() {
        assertTrue(HelperService.sweepRests(10, false));                    // TikTok's search gave nothing: a rest
        assertFalse(HelperService.sweepRests(10, true));                    // a check: the pause holds it, and Tj can end that
        assertFalse(HelperService.sweepRests(Sweep.PER_INTEREST, false));   // enough for one visit: the next scroll starts it
    }
}
