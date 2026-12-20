package com.tj.tiklive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicReference;

/** Round 15 audit fixes: the learning, the search calls' strikes, replays, chains, the catalog's habit, the /diag cut. */
public class Round15AuditTest {

    private static Room room(String user, String title, String tag, long viewers) {
        Room r = new Room();
        r.user = user; r.title = title; r.tag = tag; r.viewers = viewers; r.status = 2; r.roomId = "9" + Math.abs(user.hashCode()) + "00000";
        return r;
    }

    @Test public void skipAboveAsAPairNeverUnlearnsWhatBothCardsShare() {
        Model m = new Model();
        m.w[Model.idx("w:cats")] = 0.7f;
        Room tapped = room("amy", "cats at night", "cats", 80), passed = room("bob", "cats all day", "cats", 80);
        for (int i = 0; i < 40; i++) m.learnPair(Model.features(tapped, 0, 20), Model.features(passed, 0, 20), 0.2);
        assertEquals(0.7f, m.w[Model.idx("w:cats")], 0.001f);                // the topic's word stays as it was
        assertTrue(m.w[Model.idx("c:amy")] > 0);
        assertTrue(m.w[Model.idx("c:bob")] < 0);
        assertEquals(0, m.examples);                                          // pairs are not examples
    }

    @Test public void onlyClearExamplesCountTowardTrained() {
        Model m = new Model();
        for (int i = 0; i < 12; i++) m.learn(Model.features(room("u" + i, "x", "", 10), 0, 3), false, 0.15);
        assertFalse(m.trained());                                             // one tap's weak examples no longer train it
        for (int i = 0; i < 5; i++) m.learn(Model.features(room("v" + i, "x", "", 10), 0, 3), true, 1);
        assertTrue(m.trained());
    }

    @Test public void clearStartsAgainInPlace() {
        Model m = Model.parse("", "");
        for (int i = 0; i < 10; i++) m.learn(Model.features(room("zed", "knitting", "", 10), 0, 3), true, 2);
        m.recentGood(Model.features(room("zed", "knitting", "", 10), 0, 3), 1000);
        m.clear();
        assertEquals(0, m.examples);
        assertEquals(0f, m.w[Model.idx("c:zed")], 0f);
        assertEquals(0, m.sessionScore(Model.features(room("zed", "knitting", "", 10), 0, 3), 1000), 0);
        assertTrue(m.w[Model.idx("w:gta")] > 0);                              // the day-one seeds are back
    }

    @Test public void savedNumbersAreFormattedByHandAndADamagedBiasIsRefused() {
        StringBuilder b = new StringBuilder();
        Model.fmt3(b, 1.2344f); b.append(' ');
        Model.fmt3(b, -0.25f); b.append(' ');
        Model.fmt3(b, 0.0005f); b.append(' ');
        Model.fmt3(b, -0.0004f); b.append(' ');
        Model.fmt3(b, 12f); b.append(' ');
        Model.fmt3(b, Float.NaN);
        assertEquals("1.234 -0.250 0.001 0.000 12.000 0", b.toString().replace("-0.000", "0.000"));
        Model m = Model.parse("m1;NaN;7;20000;1:0.5", "");
        assertTrue(Float.isFinite(m.bias));
        assertTrue(Model.sigmoid(m.score(Model.features(room("a", "b", "", 5), 0, 1))) >= 0);
        Model ok = Model.parse("m1;-1.400;7;20000;1:0.500", "w:cats\tNaN\n");
        assertEquals(7, ok.examples);
        assertEquals(0.5f, ok.w[1], 0f);
        Model again = Model.parse(ok.save(), ok.saveNamed());
        assertEquals(ok.save(), again.save());
    }

    @Test public void featuresAreKeptOnTheLiveUntilWhatTheyAreMadeOfChanges() {
        Room r = room("amy", "cats at night", "cats", 80);
        List<String> a = Model.featuresCached(r, 0, 20, Events.SRC_FEED);
        assertSame(a, Model.featuresCached(r, 0, 20, Events.SRC_FEED));
        assertNotSame(a, Model.featuresCached(r, 0, 20, Events.SRC_FYP));   // shown as another source: built again
        assertTrue(Model.featuresCached(r, 0, 20, Events.SRC_FYP).contains("p:" + Events.SRC_FYP));
        r.viewers = 5000;                                                    // another viewer band
        assertTrue(Model.featuresCached(r, 0, 20, Events.SRC_FYP).contains("b:2k+"));
    }

    @Test public void theHalfHourPartAsAMapScoresAsTheListsDid() {
        Model m = new Model();
        List<String> f = Model.features(room("amy", "cats at night", "cats", 80), 0, 20);
        m.recentGood(f, 0);
        List<String> g = Model.features(room("bob", "cats all day", "cats", 80), 0, 20);
        // shared: w:cats, t:cats, tb:cats|20-100 (b:, s:, p:, h: never count)
        assertEquals(3 * 0.3 * Math.exp(-60_000.0 / Model.SESSION_MS), m.sessionScore(g, 60_000), 1e-9);
        assertEquals(0, Model.sessionScore(g, (java.util.Map<String, Double>) null), 0);
    }

    @Test public void theSortUsesTheSourceTheGridShowed() {
        Model m = new Model();
        m.w[Model.idx("p:" + Events.SRC_FYP)] = 3f;
        Room a = room("aaa", "x", "", 10), b = room("bbb", "x", "", 10);
        List<Room> l = new ArrayList<>(java.util.Arrays.asList(a, b));
        m.sort(l, new Model.Marks() {
            @Override public int of(Room r) { return 0; }
            @Override public int src(Room r) { return r == b ? Events.SRC_FYP : Events.SRC_FEED; }
        }, 10, 0, 1);
        assertSame(b, l.get(0));
    }

    @Test public void searchStrikesIgnoreNoAnswerAndStartAgainAfterAStop() {
        assertArrayEquals(new int[]{2, 0}, TikTokBridge.searchStrike(2, true, false));      // the page moved on: no change
        assertArrayEquals(new int[]{0, 0}, TikTokBridge.searchStrike(2, false, false));     // a good answer
        assertArrayEquals(new int[]{1, 0}, TikTokBridge.searchStrike(0, false, true));
        assertArrayEquals(new int[]{0, 1}, TikTokBridge.searchStrike(2, false, true));      // the third: stop, counter reset
    }

    @Test public void onlyTheLiveSearchItselfIsTakenAsTheTemplate() {
        assertTrue(TikTokBridge.isLiveSearchUrl("https://www.tiktok.com/api/search/live/full/?keyword=cats&aid=1988"));
        assertFalse(TikTokBridge.isLiveSearchUrl("https://www.tiktok.com/api/search/general/sug/?keyword=gta+6+live"));
        assertFalse(TikTokBridge.isLiveSearchUrl("https://www.tiktok.com/api/search/live/sug/?keyword=cats"));
        assertFalse(TikTokBridge.isLiveSearchUrl("https://www.tiktok.com/api/search/user/full/?keyword=live"));
        assertFalse(TikTokBridge.isLiveSearchUrl(null));
    }

    @Test public void replaysAreRecognisedWithoutTheirSignatures() {
        String sent = TikTokBridge.nextFeedUrl("https://webcast.tiktok.com/webcast/feed/?channel_id=86&a_bogus=zz&X-Bogus=yy&cursor=5",
                Collections.emptyMap());
        assertFalse(sent.contains("a_bogus"));
        assertFalse(sent.contains("X-Bogus"));
        assertEquals(TikTokBridge.replayKey(sent), TikTokBridge.replayKey(sent + "&X-Bogus=abc&a_bogus=def"));
    }

    @Test public void anExtraChainCountsAsMoreOnlyWhileItBringsNewLives() {
        Discover.Chain c = new Discover.Chain("87", true);
        c.template = "https://webcast.tiktok.com/webcast/feed/?channel_id=87";
        assertTrue(c.productive());                                           // not asked yet
        c.asks = 1;
        c.answered(10);
        c.fresh(4, 10);
        assertTrue(c.productive());
        c.answered(10);
        c.fresh(0, 10);                                                       // nothing new
        assertFalse(c.productive());
        c.answered(0);                                                        // an answer that never came counts as empty
        c.answered(0);
        c.answered(0);
        assertTrue(c.stopped);
    }

    @Test public void theCatalogWantsAHabitNotOneLongStream() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long wall = 1_000_000_000_000L;
        int how = Catalog.hourOfWeek(wall, utc);
        Catalog c = new Catalog();
        Room r = room("maya", "gta", "", 50);
        c.see(r, wall, how);
        c.see(r, wall + 3_600_000L, (how + 1) % 168);
        c.see(r, wall + 7_200_000L, (how + 2) % 168);
        assertEquals(1, Catalog.daysSeen(c.get("maya")));
        assertTrue(c.likelyNow(how, 5, null, null, 0, 0).isEmpty());
    }

    @Test public void aGoodWatchLaterCountsTheGoodOnce() {
        Events.Sources s = Events.Sources.parse("", 0);
        s.played(Events.SRC_FYP, false);
        s.goodLater(Events.SRC_FYP);
        s.goodLater(Events.SRC_FYP);                                          // never above the looks
        assertEquals(1, s.seen[Events.SRC_FYP], 0);
        assertEquals(1, s.good[Events.SRC_FYP], 0);
    }

    @Test public void theDiagReportIsCutToItsSize() {
        Discover.Stats st = new Discover.Stats();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 1400; i++) big.append('k');
        for (int i = 0; i < 6; i++) st.keys("live" + i + ": " + big);
        for (int i = 0; i < 12; i++) st.misc("a line " + i + " " + big.substring(0, 200));
        String cut = st.report(260, 1500);
        assertTrue(cut.length() <= 1600);
        for (String line : cut.split("\n")) assertTrue(line.length() <= 262);
        assertTrue(st.report().length() > cut.length());
    }

    @Test public void theWordCacheSurvivesTwoThreads() throws Exception {
        AtomicReference<Throwable> err = new AtomicReference<>();
        Runnable job = () -> {
            try { for (int i = 0; i < 20_000; i++) Taste.wordsCached("title number " + (i % 1500) + " cats " + Thread.currentThread().getId()); }
            catch (Throwable t) { err.set(t); }
        };
        Thread a = new Thread(job), b = new Thread(job);
        a.start(); b.start(); a.join(); b.join();
        assertEquals(null, err.get());
        assertEquals(Taste.words("cats at night"), Taste.wordsCached("cats at night"));
    }

    @Test public void healthAloneStopsAtBlended() {
        int[] st = {Reco.MODE_BLENDED, 0, 0, -1};
        for (int i = 0; i < 10; i++) assertEquals(Reco.MODE_BLENDED, Reco.nextMode(st, 0, false));
        assertEquals(Reco.MODE_BACKUP, Reco.nextMode(st, 0, true));          // a hard gate still goes to the backup
    }
}
