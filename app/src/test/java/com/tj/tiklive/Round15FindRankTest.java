package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;

/** Round 15 B-D (discovery study): finding more, ranking better, detecting and switching. Pure rules only. */
public class Round15FindRankTest {

    private static final String PAGE = "https://webcast.us.tiktok.com/webcast/feed/?aid=1988&channel_id=86&count=6&max_time=17"
            + "&cursor=5&X-Bogus=SIG&msToken=TOK&region=US";

    // ---- N2 / C4: feed chains

    @Test public void anotherChannelStartsFromThePagesAddressWithOnlyTheChannelChanged() {
        String s = Discover.chainStart(PAGE, "87");
        assertNotNull(s);
        assertTrue(s, s.contains("channel_id=87"));
        assertFalse(s, s.contains("channel_id=86"));
        assertFalse(s, s.contains("max_time") || s.contains("cursor=") || s.contains("X-Bogus") || s.contains("msToken"));
        assertTrue(s, s.contains("aid=1988") && s.contains("count=6") && s.contains("region=US"));
        assertNull(Discover.chainStart("https://webcast.tiktok.com/webcast/feed/?aid=1988", "87"));     // names no channel
        assertNull(Discover.chainStart(PAGE, "8;7"));
    }

    @Test public void theCursorOfOneChannelNeverGoesIntoAnother() {
        Discover.Chain a = new Discover.Chain("86", false), b = new Discover.Chain("87", true);
        a.template = PAGE;
        a.cursor.put("max_time", "999");
        b.template = Discover.chainStart(PAGE, "87");
        String nb = TikTokBridge.nextFeedUrl(b.template, b.cursor);
        assertFalse(nb, nb.contains("999"));
        assertTrue(TikTokBridge.nextFeedUrl(a.template, a.cursor).contains("max_time=999"));
    }

    @Test public void anExtraChainStopsWhenItKeepsGivingNothingButTheMainNever() {
        Discover.Chain extra = new Discover.Chain("87", true);
        extra.asks = 3;
        for (int i = 0; i < Discover.CHAIN_EMPTY_STOP; i++) extra.answered(0);
        assertTrue(extra.stopped);
        Discover.Chain main = new Discover.Chain("86", false);
        main.main = true;
        main.asks = 9;
        for (int i = 0; i < 10; i++) { main.answered(0); main.fresh(0, 6); main.refusedBy(403); }
        assertFalse(main.stopped);
        Discover.Chain stale = new Discover.Chain("42", true);
        stale.asks = 5;
        for (int i = 0; i < Discover.CHAIN_STALE_STOP; i++) stale.fresh(0, 5);
        assertTrue(stale.stopped);
        Discover.Chain refused = new Discover.Chain("1111006", true);
        refused.refusedBy(403);
        assertFalse(refused.stopped);
        refused.refusedBy(403);
        assertTrue(refused.stopped);
        Discover.Chain fine = new Discover.Chain("89", true);
        fine.asks = 2;
        fine.answered(0);
        fine.answered(6);
        fine.answered(0);
        assertFalse(fine.stopped);                     // not 3 in a row
    }

    @Test public void atMostThreeExtraChannels() {
        // Round 23: gaming and following are no longer asked.
        assertEquals(Collections.singletonList("87"), Discover.extraChannels(Collections.singletonList("86"), 0));
        assertEquals(Collections.singletonList("86"), Discover.extraChannels(Collections.singletonList("87"), 0));
        assertEquals(Arrays.asList("87", "86"), Discover.extraChannels(Collections.singletonList("42"), 0));
        assertEquals(Collections.singletonList("87"), Discover.extraChannels(Collections.singletonList("86"), 2));
        assertEquals(Collections.emptyList(), Discover.extraChannels(Collections.singletonList("86"), 3));
    }

    // ---- R5: search calls

    @Test public void searchCallAddressesCopyThePagesOwnShapeOrBuildOne() {
        String tpl = "https://www.tiktok.com/api/search/live/full/?aid=1988&keyword=old&offset=20&count=12&search_id=x&X-Bogus=s&region=US";
        String u = TikTokBridge.searchApiUrl(tpl, "gta 6", null);
        assertTrue(u, u.contains("keyword=gta+6") || u.contains("keyword=gta%206"));
        assertTrue(u, u.contains("offset=0") && u.contains("count=20") && u.contains("region=US"));
        assertFalse(u, u.contains("keyword=old") || u.contains("X-Bogus") || u.contains("search_id") || u.contains("offset=20"));
        Map<String, String> common = new LinkedHashMap<>();
        common.put("aid", "1988");
        String b = TikTokBridge.searchApiUrl("", "cats", common);
        assertTrue(b, b.startsWith("https://www.tiktok.com/api/search/live/full/?aid=1988&keyword=cats"));
        assertNull(TikTokBridge.searchApiUrl(tpl, "  ", null));
    }

    @Test public void aSearchAnswerIsBadOnlyWhenRefusedOrAnErrorWithNoList() {
        assertTrue(TikTokBridge.searchAnswerBad(403, "{}", 0));
        assertTrue(TikTokBridge.searchAnswerBad(200, "<html>", 0));
        assertTrue(TikTokBridge.searchAnswerBad(200, "{\"status_code\":10101}", 0));
        assertFalse(TikTokBridge.searchAnswerBad(200, "{\"status_code\":0,\"data\":[]}", 0));    // a word with no lives is fine
        assertFalse(TikTokBridge.searchAnswerBad(200, "{\"status_code\":5}", 3));
    }

    // ---- N5: the catalog

    private static Room live(String user, long viewers) {
        Room r = new Room();
        r.user = user; r.roomId = "7" + Math.abs(user.hashCode()) + "000000"; r.status = 2; r.viewers = viewers; r.title = "gta night";
        return r;
    }

    @Test public void hourOfWeekWrapsAndLikelyNeedsTwoSightings() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        assertEquals(4 * 24 + 0, Catalog.hourOfWeek(0L, utc));          // 1 Jan 1970 was a Thursday, 00:00
        Catalog c = new Catalog();
        long wall = 1_000_000_000_000L;
        int how = Catalog.hourOfWeek(wall, utc);
        c.see(live("maya", 50), wall, how);
        c.see(live("maya", 60), wall + 60_000, how);                     // the same clock hour: one sighting
        assertTrue(c.likelyNow(how, 10, null, null, 0, 0).isEmpty());
        c.see(live("maya", 70), wall + 3_600_000L, (how + 1) % 168);     // one long stream (two hours, one day): no habit yet
        assertTrue(c.likelyNow(how, 10, null, null, 0, 0).isEmpty());
        c.see(live("maya", 70), wall + 7 * 24 * 3_600_000L, how);        // a week later, same hour: a habit
        assertEquals(Collections.singletonList("maya"), c.likelyNow(how, 10, null, null, 0, 0));
        Catalog d2 = new Catalog();                                      // two different days of the week count too
        d2.see(live("lee", 50), wall, how);
        d2.see(live("lee", 50), wall + 24 * 3_600_000L, (how + 24) % 168);
        assertEquals(Collections.singletonList("lee"), d2.likelyNow(how, 10, null, null, 0, 0));
        assertEquals(Collections.singletonList("maya"), c.likelyNow((how + 2) % 168, 10, null, null, 0, 0));   // the hour around
        assertTrue(c.likelyNow((how + 5) % 168, 10, null, null, 0, 0).isEmpty());
        assertTrue(c.likelyNow(how, 10, Collections.singletonList("maya"), null, 0, 0).isEmpty());      // skipped
        c.checked("maya", 1000);
        assertTrue(c.likelyNow(how, 10, null, null, 2000, 60_000).isEmpty());                            // checked a moment ago
        // The week wraps: hour 167 and hour 0 are neighbours.
        Catalog.Entry e = new Catalog.Entry("x");
        e.set(167);
        assertTrue(e.at(-1));
        assertEquals(1, Catalog.hits(e, 0));
    }

    @Test public void theCatalogFileRoundTripsAndDropsTheOldestPastItsCap() {
        Catalog c = new Catalog();
        long wall = 1_000_000_000_000L;
        Room r = live("cat.mom_1", 120);
        r.tag = "cats";
        c.see(r, wall, 10);
        c.see(r, wall + 3_600_000L, 11);
        Catalog d = new Catalog();
        d.parse(c.save());
        Catalog.Entry e = d.get("cat.mom_1");
        assertNotNull(e);
        assertEquals(2, e.count);
        assertTrue(e.at(10) && e.at(11) && !e.at(12));
        assertEquals("cats", e.tag);
        assertEquals(120, e.viewers);
        d.parse("bad\tline\n" + c.save() + "x\ty");
        assertEquals(1, d.size());
        Catalog big = new Catalog();
        for (int i = 0; i < Catalog.MAX + 5; i++) big.see(live("u" + i, 5), wall, 1);
        assertEquals(Catalog.MAX, big.size());
        assertNull(big.get("u0"));
        assertNotNull(big.get("u" + (Catalog.MAX + 4)));
    }

    // ---- N8: the model

    private static Room room(String user, String title, String tag, long viewers) {
        Room r = new Room();
        r.user = user; r.title = title; r.tag = tag; r.viewers = viewers; r.status = 2; r.roomId = "9" + Math.abs(user.hashCode()) + "00000";
        return r;
    }

    @Test public void theModelLearnsWhatIsWatchedWellAndWhatIsSkipped() {
        Model m = new Model();
        for (int i = 0; i < 40; i++) {
            m.learn(Model.features(room("a" + i, "chill cats stream", "cats", 80), 0, 20), true, 1);
            m.learn(Model.features(room("b" + i, "loud sports talk", "sports", 80), 0, 20), false, 1);
        }
        Room cats = room("new1", "sleepy cats", "cats", 90), sports = room("new2", "sports tonight", "sports", 90);
        assertTrue(m.score(Model.features(cats, 0, 20)) > m.score(Model.features(sports, 0, 20)) + 1);
        assertTrue(m.trained());
        assertEquals("cats", m.topTags(1).get(0));
    }

    @Test public void dayOneSeedsRankTjsStatedInterestsFirst() {
        Model m = Model.parse("", "");                     // nothing saved: seeded
        Room gta = room("g", "GTA 6 heists", "", 60), other = room("o", "knitting", "", 60), big = room("b", "knitting", "", 50_000);
        assertTrue(m.score(Model.features(gta, 0, 12)) > m.score(Model.features(other, 0, 12)));
        assertTrue(m.score(Model.features(other, 0, 12)) > m.score(Model.features(big, 0, 12)));   // smaller streamers first
        Room woman = room("w", "knitting", "", 60);
        assertTrue(m.score(Model.features(woman, Prefs.FEMALE, 12)) > m.score(Model.features(other, 0, 12)));
    }

    @Test public void theModelSavesSmallAndParsesBack() {
        Model m = Model.parse("", "");
        Random rng = new Random(3);
        for (int i = 0; i < 3000; i++) m.learn(Model.features(room("u" + rng.nextInt(2000), "w" + rng.nextInt(5000) + " live", "t" + rng.nextInt(50), rng.nextInt(3000)), 0, rng.nextInt(24)), rng.nextBoolean(), 1);
        String s = m.save();
        assertTrue(s.length() < 13_000);                    // fits the phone's request cap with room to spare
        Model b = Model.parse(s, m.saveNamed());
        Room probe = room("u5", "w7 live", "t3", 50);
        assertEquals(m.score(Model.features(probe, 0, 3)), b.score(Model.features(probe, 0, 3)), 0.6);   // only small weights dropped
        assertEquals(m.examples, b.examples);
        Model broken = Model.parse("m1;x;y;z;1:2", "");
        assertEquals(-1.4f, broken.bias, 1e-6);             // damaged: a fresh seeded model, never an error
    }

    @Test public void weightsFadeWithTheirHalfLife() {
        Model m = new Model();
        m.w[5] = 1f;
        m.decay(100);
        m.decay(114);
        assertEquals(0.5f, m.w[5], 1e-4);
        m.decay(110);                                       // a clock set back changes nothing
        assertEquals(0.5f, m.w[5], 1e-4);
    }

    @Test public void varietyBreaksLongRunsOfOneTag() {
        List<Room> l = new ArrayList<>();
        for (int i = 0; i < 6; i++) l.add(room("g" + i, "x", "gta", 10));
        l.add(room("c", "x", "cats", 10));
        Model.variety(l, 3);
        assertEquals("cats", l.get(3).tag);
        for (int i = 3; i < l.size(); i++) {
            boolean run = true;
            for (int k = 1; k <= 3; k++) if (!l.get(i).tag.equals(l.get(i - k).tag)) run = false;
            if (i != 6) assertFalse("run at " + i, run && l.get(i).tag.equals("gta") && i < 4);
        }
    }

    @Test public void explorationIsStableForADay() {
        List<Room> l = new ArrayList<>();
        Map<Room, Boolean> unknown = new HashMap<>();
        for (int i = 0; i < 40; i++) { Room r = room("u" + i, "x", "", 10); l.add(r); unknown.put(r, i >= 20); }
        List<Room> a = new ArrayList<>(l), b = new ArrayList<>(l);
        Model.explore(a, unknown, 20_000);
        Model.explore(b, unknown, 20_000);
        assertEquals(a, b);                                 // the same order on every redraw of the day
        assertTrue(unknown.get(a.get(9)) || unknown.get(a.get(19)));
    }

    // ---- R2 / N3 / N9 / R3: health, modes, blend

    @Test public void healthCountsTheSignsOfAGenericFeed() {
        Object[] ok = Reco.health(Reco.IN, "false", "true", 5, 3, 200, Arrays.asList(4, 2, 3), Arrays.asList(0.2, 0.3, 0.1), false);
        assertEquals(100, ok[0]);
        assertEquals("", ok[1]);
        Object[] bad = Reco.health(Reco.UNKNOWN, "true", "false", 4, 0, 120, Arrays.asList(0, 0, 0), Arrays.asList(0.9, 0.8, 0.95), true);
        assertEquals(0, bad[0]);
        assertEquals(0, Reco.health(Reco.EXPIRED, "", "", 0, 0, 0, null, null, false)[0]);
        Object[] unknown = Reco.health(Reco.UNKNOWN, "", "", 0, 0, 0, null, null, false);
        assertEquals(100, unknown[0]);                       // nothing known costs nothing
    }

    @Test public void modesMoveWithMemoryAndNeverFlap() {
        int[] st = {Reco.MODE_ACCOUNT, 0, 0, -1};
        assertEquals(Reco.MODE_ACCOUNT, Reco.nextMode(st, 20, false));     // one poor list: stays
        assertEquals(Reco.MODE_BLENDED, Reco.nextMode(st, 20, false));     // two: one step down
        assertEquals(Reco.MODE_BLENDED, Reco.nextMode(st, 90, false));
        assertEquals(Reco.MODE_BLENDED, Reco.nextMode(st, 90, false));
        assertEquals(Reco.MODE_ACCOUNT, Reco.nextMode(st, 90, false));     // three healthy: back up
        // Alternating scores never flip it.
        int[] f = {Reco.MODE_ACCOUNT, 0, 0, -1};
        for (int i = 0; i < 20; i++) assertEquals(Reco.MODE_ACCOUNT, Reco.nextMode(f, i % 2 == 0 ? 10 : 90, false));
        // A hard gate: backup at once, the mode before it back at once when it clears.
        int[] g = {Reco.MODE_BLENDED, 1, 0, -1};
        assertEquals(Reco.MODE_BACKUP, Reco.nextMode(g, 90, true));
        assertEquals(Reco.MODE_BACKUP, Reco.nextMode(g, 90, true));
        assertEquals(Reco.MODE_BLENDED, Reco.nextMode(g, 90, false));
        assertEquals(-1, g[3]);
        // An older phone (no health): counts as healthy, so a mode left behind comes back after 3 lists.
        int[] o = {Reco.MODE_BLENDED, 1, 0, -1};
        assertEquals(Reco.MODE_BLENDED, Reco.nextMode(o, -1, false));
        assertEquals(Reco.MODE_BLENDED, Reco.nextMode(o, -1, false));
        assertEquals(Reco.MODE_ACCOUNT, Reco.nextMode(o, -1, false));
        // Health alone never goes below BLENDED (audit: BACKUP only with a hard gate); a BACKUP saved earlier climbs back.
        int[] p = {Reco.MODE_ACCOUNT, 0, 0, -1};
        for (int i = 0; i < 6; i++) Reco.nextMode(p, 0, false);
        assertEquals(Reco.MODE_BLENDED, p[0]);
        int[] q = {Reco.MODE_BACKUP, 0, 0, -1};
        for (int i = 0; i < 3; i++) Reco.nextMode(q, 40, false);
        assertEquals(Reco.MODE_BLENDED, q[0]);
    }

    @Test public void tjsOwnVerdictCountsOnlyWithEnoughLooks() {
        double[] seen = new double[Events.N_SRC], good = new double[Events.N_SRC];
        seen[Events.SRC_FEED] = 100; good[Events.SRC_FEED] = 10;
        seen[Events.SRC_BACKUP] = 10; good[Events.SRC_BACKUP] = 8;
        assertEquals(0, Reco.outcomePenalty(seen, good)[0]);             // too few looks at ✧
        seen[Events.SRC_BACKUP] = 40; good[Events.SRC_BACKUP] = 20;
        assertEquals(15, Reco.outcomePenalty(seen, good)[0]);
        good[Events.SRC_FEED] = 45;
        assertEquals(0, Reco.outcomePenalty(seen, good)[0]);
    }

    @Test public void blendSharesHoldTheirFloorsAndTheInterleaveIsFairAndStable() {
        double[] acc = Reco.blendWeights(Reco.MODE_ACCOUNT, new double[]{0.2, 0.2, 0.9});
        assertEquals(0.30, acc[2], 1e-9);                       // ✧ at most 30 % with the account
        assertEquals(1.0, acc[0] + acc[1] + acc[2], 1e-9);
        double[] low = Reco.blendWeights(Reco.MODE_ACCOUNT, new double[]{0.5, 0.5, 0.0});
        assertEquals(0.10, low[2], 1e-9);                       // and at least 10 %
        double[] bl = Reco.blendWeights(Reco.MODE_BLENDED, new double[]{0.9, 0.0, 0.1});
        for (double x : bl) assertTrue(x >= 0.09);
        List<List<Room>> groups = new ArrayList<>();
        for (int g = 0; g < 3; g++) { List<Room> l = new ArrayList<>(); for (int i = 0; i < 1000; i++) l.add(room("g" + g + "_" + i, "x", "", 1)); groups.add(l); }
        List<Room> out = Reco.interleave(groups, new double[]{0.5, 0.3, 0.2}, new Random(9));
        assertEquals(3000, out.size());
        int[] first = new int[3];
        for (int i = 0; i < 1000; i++) first[out.get(i).user.charAt(1) - '0']++;
        assertEquals(500, first[0], 60);
        assertEquals(300, first[1], 60);
        assertEquals(200, first[2], 60);
        assertEquals(out, Reco.interleave(groups, new double[]{0.5, 0.3, 0.2}, new Random(9)));     // one seed, one order
        // Each group keeps its own order.
        int last = -1;
        for (Room r : out) if (r.user.startsWith("g1_")) { int k = Integer.parseInt(r.user.substring(3)); assertTrue(k > last); last = k; }
    }

    @Test public void forYouPageIsReadLessWhenItKeepsFindingNothing() {
        assertFalse(TikTokBridge.fypLow(Arrays.asList(0, 0, 0)));
        assertTrue(TikTokBridge.fypLow(Arrays.asList(0, 1, 0, 5, 0)));
        assertFalse(TikTokBridge.fypLow(Arrays.asList(0, 3, 0, 5, 0)));
    }

    @Test public void pickTermsKeepWordsThenTags() {
        assertEquals("gta,cats,grand theft auto", Reco.pickTerms(Arrays.asList("GTA", "cats", "x!", "gta"), Arrays.asList("Grand Theft Auto", "http://x")));
        assertEquals("", Reco.pickTerms(null, null));
    }

    @Test public void ranksPutRelatedLivesAfterTheAccountsOwnPicks() {
        assertTrue(Reco.rank(Room.PICK_FYP, 0) < Reco.rank(Room.PICK_RELATED, 0));
        assertTrue(Reco.rank(Room.PICK_RELATED, 0) < Reco.rank(Room.PICK_BACKUP, 0));
        assertTrue(Reco.rank(Room.PICK_BACKUP, 0) < Reco.rank(Room.PICK_NONE, 0));
    }
}
