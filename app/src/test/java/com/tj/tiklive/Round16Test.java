package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Round 16 (AI Hub merged report, F1-F18): the pure rules. */
public class Round16Test {

    @After public void reset() {
        Room.unnamedFlvFailed = false;
        Room.clearDeadFlv();
    }

    private static Room.Stream stream(String q, String codec, String flv, String hls, int h) {
        Room.Stream s = new Room.Stream();
        s.quality = q; s.codec = codec; s.flv = flv; s.hls = hls; s.width = h * 16 / 9; s.height = h;
        return s;
    }

    private static Room room(Room.Stream... ss) {
        Room r = new Room();
        r.user = "anna"; r.roomId = "1"; r.status = 2;
        r.streams.addAll(Arrays.asList(ss));
        return r;
    }

    // ---- F1

    @Test public void onlyUnnamedFlvsAreLookedUpFirstOnceOneFailed() {
        Room r = room(stream("ld", "", "http://x/360.flv", "", 360), stream("origin", "", "http://x/main.flv", "", 720));
        List<Room.Source> l = r.sources(720);
        assertTrue(Room.allUnnamedFlv(l));
        assertFalse(PlayerActivity.shouldLookUpFirst(false, false, l, r));     // nothing failed yet this run
        assertTrue(PlayerActivity.shouldLookUpFirst(true, false, l, r));
        assertFalse(PlayerActivity.shouldLookUpFirst(true, true, l, r));       // asked already: play what there is
    }

    @Test public void aNamedH264OrHlsMeansNoLookupFirst() {
        Room r = room(stream("ld", "", "http://x/360.flv", "", 360), stream("hd", "h264", "http://x/720.flv", "", 720));
        assertFalse(Room.allUnnamedFlv(r.sources(720)));
        Room h = room(stream("ld", "", "http://x/360.flv", "http://x/360.m3u8", 360));
        assertFalse(Room.allUnnamedFlv(h.sources(720)));
    }

    @Test public void deadFlvAddressesAreLeftOutWhileAnythingElseRemains() {
        Room r = room(stream("ld", "", "http://x/360.flv", "", 360), stream("hd", "h264", "http://x/720.flv", "", 720));
        Room.markDeadFlv("http://x/360.flv");
        List<Room.Source> l = r.sources(720);
        assertEquals(1, l.size());
        assertEquals("http://x/720.flv", l.get(0).url);
        Room alone = room(stream("ld", "", "http://x/360.flv", "", 360));
        assertEquals("kept when it is all there is", 1, alone.sources(720).size());
    }

    @Test public void deadFlvSetIsBounded() {
        for (int i = 0; i < Room.DEAD_FLV_MAX + 50; i++) Room.markDeadFlv("http://x/" + i + ".flv");
        assertFalse(Room.deadFlv("http://x/0.flv"));
        assertTrue(Room.deadFlv("http://x/" + (Room.DEAD_FLV_MAX + 49) + ".flv"));
    }

    @Test public void stepDownSkipsUnnamedFlvsOnceOneFailed() {
        List<Room.Source> l = new ArrayList<>();
        l.add(new Room.Source("a", false, "720p h264 FLV", 720, false));
        l.add(new Room.Source("b", false, "360p FLV", 360, true));
        l.add(new Room.Source("c", true, "480p HLS", 480, false));
        assertEquals(1, PlayerActivity.lowerSource(l, 0));
        Room.unnamedFlvFailed = true;
        assertEquals(2, PlayerActivity.lowerSource(l, 0));
    }

    // ---- F2, F9, F17

    @Test public void tasteLatchHealsOnlyWhenThePhoneReportsHealthAndNotTooOften() {
        assertFalse(PlayerActivity.tasteHealNow(false, 80, 10 * 60_000L, -20 * 60_000L));
        assertFalse(PlayerActivity.tasteHealNow(true, -1, 10 * 60_000L, -20 * 60_000L));
        assertTrue(PlayerActivity.tasteHealNow(true, 0, 10 * 60_000L, -20 * 60_000L));
        assertFalse(PlayerActivity.tasteHealNow(true, 50, 15 * 60_000L, 10 * 60_000L));
    }

    @Test public void olderAndNewerPhoneAreSaid() {
        assertTrue(PlayerActivity.phoneOlder(40, 46));
        assertFalse(PlayerActivity.phoneOlder(0, 46));
        assertFalse(PlayerActivity.phoneOlder(46, 46));
        assertTrue(PlayerActivity.versionCompareText(40, 46).contains("older"));
        assertTrue(PlayerActivity.versionCompareText(50, 46).contains("newer"));
        assertEquals("", PlayerActivity.versionCompareText(46, 46));
        assertTrue(PlayerActivity.tasteStateText(true, false, -1).contains("no"));
        assertTrue(PlayerActivity.tasteStateText(false, true, 7).contains("7 learned"));
    }

    @Test public void playLineAndModelLine() {
        String p = PlayerActivity.playTimeLine(1200, 800, 2, "");
        assertTrue(p, p.contains("tap to frame 1200 ms") && p.contains("phone lookup 800 ms") && p.contains("2 sources") && p.contains("unnamed"));
        assertFalse(PlayerActivity.playTimeLine(500, -1, 1, "h264").contains("lookup"));
        String m = PlayerActivity.modelLine(6, true, Arrays.asList("cats", "gta"), Collections.emptyList(), 3);
        assertTrue(m, m.contains("6 examples") && m.contains("orders For you") && m.contains("cats, gta") && m.contains("3 searches"));
        assertFalse(PlayerActivity.modelLine(1, false, null, null, 0).contains("search"));
    }

    // ---- F4, F8, F10, F14

    @Test public void tabletKeepsEveryWeightThePhoneGetsTheLargest() {
        Model m = new Model();
        for (int i = 0; i < 2000; i++) m.w[i] = 0.01f + i * 0.0001f;
        Model whole = Model.parse(m.save(Model.DIM), "");
        int n = 0;
        for (int i = 0; i < Model.DIM; i++) if (whole.w[i] != 0f) n++;
        assertEquals(2000, n);
        Model phone = Model.parse(m.save(), "");
        n = 0;
        for (int i = 0; i < Model.DIM; i++) if (phone.w[i] != 0f) n++;
        assertEquals(Model.SAVE_MAX, n);
    }

    @Test public void theNewestNamedWordsSurviveARestore() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 600; i++) b.append("w:word").append(i).append('\t').append("0.500\n");
        Model m = Model.parse(new Model().save(), b.toString());
        String names = m.saveNamed();
        assertTrue(names.contains("w:word599\t"));
        assertFalse(names.contains("w:word0\t"));
        assertEquals(Model.MAX_NAMED, names.split("\n").length);
    }

    @Test public void searchesTeachWeaklyAndNeverCountAsExamples() {
        Model m = new Model();
        double before = m.score(Collections.singletonList("w:yoga"));
        m.teachWords(Arrays.asList("yoga"), 0.3);
        assertEquals(0, m.examples);
        assertTrue(m.score(Collections.singletonList("w:yoga")) > before);
        assertTrue(m.topWords(5).contains("yoga"));
        assertEquals(Collections.emptyList(), PlayerActivity.searchTeachWords("@anna"));
        assertEquals(Collections.emptyList(), PlayerActivity.searchTeachWords("  "));
        List<String> w = PlayerActivity.searchTeachWords("cats kitten yoga fitness dance gaming");
        assertEquals(4, w.size());
    }

    @Test public void slotsScoreTheSameAsNames() {
        Model m = new Model();
        Room r = new Room();
        r.user = "anna"; r.title = "gta 6 night"; r.viewers = 300; r.status = 2;
        Room.Feats f = Model.featsCached(r, 0, 20, 0);
        assertEquals(m.score(f.list), m.score(f.idx), 1e-9);
        assertTrue(f == Model.featsCached(r, 0, 20, 0));
    }

    @Test public void exploreHashChangesWithTheDay() {
        int differ = 0;
        for (int d = 0; d < 20; d++) if (Model.exploreHash("anna", d) != Model.exploreHash("anna", d + 1)) differ++;
        assertEquals(20, differ);
        // the winner between two creators is not the same every day
        int aWins = 0;
        for (int d = 0; d < 60; d++) if (Model.exploreHash("anna", d) < Model.exploreHash("bella", d)) aWins++;
        assertTrue(aWins > 5 && aWins < 55);
    }

    @Test public void moreViewersRankHigherWhenAllElseIsEqual() {
        assertEquals(0, Model.popularity(-1), 0);
        assertEquals(0, Model.popularity(0), 0);
        assertTrue(Model.popularity(100_000) > Model.popularity(100));
        Model m = new Model();
        Room a = new Room(), b = new Room();
        a.user = "aa"; b.user = "bb"; a.status = b.status = 2;
        a.viewers = 3000; b.viewers = 2500;        // same band (2k+): only the popularity term differs
        List<Room> l = new ArrayList<>(Arrays.asList(b, a));
        m.sort(l, null, -1, 0, 1);
        assertEquals("aa", l.get(0).user);
    }

    @Test public void seedNoLongerPushesBigLivesDown() {
        Model m = new Model();
        m.seed();
        assertEquals(0f, m.w[Model.idx("b:2k+")], 0f);
    }

    @Test public void decayHalvesOnlyWhenDaysPass() {
        Model m = new Model();
        m.examples = 8;
        m.decay(100);
        m.decay(100);
        assertEquals(8, m.examples);
        m.decay(100 + (long) Model.HALF_LIFE_DAYS);
        assertTrue(m.examples >= 3 && m.examples <= 5);
    }

    // ---- F5, F6, F7

    @Test public void followsAreSpaced() {
        assertEquals(0, TikTokBridge.followWaitS(500_000, 100_000, TikTokBridge.FOLLOW_GAP_MS));
        assertEquals(60, TikTokBridge.followWaitS(160_000, 100_000, 120_000));
        assertTrue(HelperService.followWords("too-soon:60", true, "anna").contains("60 s"));
        assertTrue(TikTokWeb.followUnreadable("empty"));
        assertTrue(TikTokWeb.followUnreadable("bad-answer"));
        assertFalse(TikTokWeb.followUnreadable("following"));
        assertFalse(HelperService.followWords("empty", true, "anna").contains("nothing more was tried"));
        assertEquals(60, PlayerActivity.parseIntOr("60", 0));
        assertEquals(0, PlayerActivity.parseIntOr("x", 0));
    }

    @Test public void catalogCreatorIsCheckedOnlyWhenReallyAsked() {
        assertTrue(TikTokBridge.catalogLookupStillOk(5000, true, false, false, true));
        assertFalse(TikTokBridge.catalogLookupStillOk(2000, true, false, false, true));
        assertFalse(TikTokBridge.catalogLookupStillOk(5000, true, false, true, true));
        assertFalse(TikTokBridge.catalogLookupStillOk(5000, true, false, false, false));
    }

    @Test public void oneBlendDrawPerOpening() {
        assertTrue(PlayerActivity.blendNeedsDraw(null, -1, 0));
        double[] w = {0.5, 0.3, 0.2};
        assertFalse(PlayerActivity.blendNeedsDraw(w, 1, 1));
        assertTrue(PlayerActivity.blendNeedsDraw(w, 1, 2));
    }

    // ---- F8 c, F12, F13, F15, F16

    @Test public void searchAnswerCheckWithTheCodeReadOnce() {
        assertTrue(TikTokBridge.searchAnswerBad(403, "{}", 0, -1));
        assertTrue(TikTokBridge.searchAnswerBad(200, "{\"status_code\":5}", 0, 5));
        assertFalse(TikTokBridge.searchAnswerBad(200, "{\"status_code\":0}", 3, 0));
        assertEquals(TikTokBridge.searchAnswerBad(200, "{\"status_code\":5}", 0),
                TikTokBridge.searchAnswerBad(200, "{\"status_code\":5}", 0, 5));
    }

    @Test public void picksWordsPutWhatWasLearnedFirst() {
        List<String> l = Reco.pickWordList(Arrays.asList("gta", "cats", "yoga"), Arrays.asList("cooking", "dance", "x"), "women",
                Arrays.asList("music", "gta", "chill"));
        assertEquals(Arrays.asList("gta", "cats", "cooking", "dance", "women", "music"), l);       // round 25: "chill" is on no list
        String terms = Reco.pickTerms(l, null);
        assertTrue(terms, terms.contains("women"));
        assertFalse(Reco.pickWordList(null, null, "", Arrays.asList("music")).contains(""));
    }

    @Test public void marksBodyRoundTrips() {
        String b = Prefs.marksBody(Arrays.asList("anna", "bad name!", "cara"), Arrays.asList("dan"), 150, 6000);
        assertEquals("f\tanna\nf\tcara\nm\tdan\n", b);
        java.util.HashMap<String, Integer> m = Prefs.parseMarks(b + "x\tzed\nnonsense\n");
        assertEquals(3, m.size());
        assertEquals(Prefs.FEMALE, (int) m.get("anna"));
        assertEquals(Prefs.MALE, (int) m.get("dan"));
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 400; i++) many.add("user" + i);
        String cut = Prefs.marksBody(many, Collections.emptyList(), 150, 6000);
        assertEquals(150, cut.split("\n").length);
        assertTrue(cut.contains("user399"));
        assertTrue(Prefs.marksBody(many, Collections.emptyList(), 400, 500).length() <= 500);
    }

    @Test public void searchWordsKeepTheNewest() {
        assertEquals("b,c,a", Prefs.mergeSearchWords("a,b,c", Arrays.asList("a"), 20));
        assertEquals("c,d", Prefs.mergeSearchWords("a,b,c", Arrays.asList("d"), 2));
    }

    @Test public void womenTopic() {
        assertTrue(Topics.known(Topics.WOMEN));
        assertEquals("♀ Women", Topics.label(Topics.WOMEN));
        assertTrue(Topics.matches(Topics.WOMEN, "Ladies night chat"));
        assertTrue(Topics.matches(Topics.WOMEN, "getting ready 💅"));
        assertFalse(Topics.matches(Topics.WOMEN, "gta 6 online"));
        assertFalse(Topics.words(Topics.WOMEN).isEmpty());
    }

    @Test public void replaysStopAfterThreeWithNoAnswer() {
        Discover.Chain c = new Discover.Chain("86", true);
        c.template = "https://x/feed?channel_id=86";
        assertTrue(c.productive());
        c.replayStatus(0);
        c.replayStatus(0);
        c.replayStatus(200);                 // a real answer starts again
        c.replayStatus(0);
        c.replayStatus(-1);
        assertFalse(c.replayOff);
        c.replayStatus(0);
        assertTrue(c.replayOff);
        assertTrue(c.productive());          // round 23: signed calls are still tried
        c.signedAnswer(false);
        c.signedAnswer(false);
        assertFalse(c.productive());
        assertFalse(c.stopped);              // the page's own answers still feed it
        assertTrue(c.text().contains("replays off"));
    }

    @Test public void topViewersHelper() {
        Room a = new Room(), b = new Room();
        a.viewers = 10; b.viewers = 5000;
        assertEquals(5000, BrowseView.maxViewers(Arrays.asList(a, b)));
        assertEquals(-1, BrowseView.maxViewers(Collections.emptyList()));
    }
}
