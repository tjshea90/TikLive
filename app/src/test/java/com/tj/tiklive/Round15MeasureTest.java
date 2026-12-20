package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Round 15 A (discovery study: measure first): the pure helpers behind the phone's and the tablet's new log lines. */
public class Round15MeasureTest {

    private static final String FEED = "https://webcast.us.tiktok.com/webcast/feed/?aid=1988&channel_id=86&count=6"
            + "&is_non_personalized=false&user_is_login=true&req_from=live_page&max_time=1700000000000&msToken=SECRETTOKEN"
            + "&X-Bogus=SIGNATURE&device_id=7000000000001&verifyFp=verify_secret&odinId=7111&region=US";

    @Test public void feedParamValuesKeepOnlyTheAllowList() {
        String v = Discover.paramValues(FEED);
        assertTrue(v, v.contains("is_non_personalized=false"));
        assertTrue(v, v.contains("user_is_login=true"));
        assertTrue(v, v.contains("channel_id=86"));
        assertTrue(v, v.contains("count=6"));
        assertTrue(v, v.contains("region=US"));
        assertTrue(v, v.contains("max_time=present"));
        for (String secret : new String[]{"SECRETTOKEN", "SIGNATURE", "7000000000001", "verify_secret", "7111", "1700000000000", "msToken", "device_id", "odinId"}) {
            assertFalse(secret, v.contains(secret));
        }
    }

    @Test public void aStrangeValueIsNeverCopiedIntoTheLog() {
        assertEquals("?", Discover.param("https://x/?req_from=%3Cscript%3E", "req_from"));
        assertEquals("abcdefghijklmnopqrstuvwx", Discover.param("https://x/?tab=abcdefghijklmnopqrstuvwxyz", "tab"));
        assertNull(Discover.param("https://x/?a=1", "b"));
        assertNull(Discover.param("no query", "a"));
    }

    @Test public void channelOfAFeedAddress() {
        assertEquals("86", Discover.channelOf(FEED));
        assertEquals("-", Discover.channelOf("https://webcast.tiktok.com/webcast/feed/?aid=1988"));
        assertEquals("-", Discover.channelOf(null));
    }

    @Test public void popularityOrderIsOneForAViewerSortedPageAndLowForAShuffledOne() {
        List<Long> sorted = new ArrayList<>();
        for (int i = 0; i < 40; i++) sorted.add(10_000L - i * 100);
        assertEquals(1.0, Discover.popularity(sorted), 1e-9);
        List<Long> rev = new ArrayList<>(sorted);
        Collections.reverse(rev);
        assertEquals(-1.0, Discover.popularity(rev), 1e-9);
        List<Long> sh = new ArrayList<>(sorted);
        Collections.shuffle(sh, new Random(7));
        assertTrue(Math.abs(Discover.popularity(sh)) < 0.4);
        assertTrue(Double.isNaN(Discover.popularity(Arrays.asList(5L, 4L, -1L, 3L))));       // too few known counts
    }

    @Test public void roomsAreFoundInJavaAsTheBridgeFindsThem() throws Exception {
        JSONObject room = new JSONObject().put("id_str", "7300000000000000001").put("title", "gta 6 night with the crew, races, heists and a long title so the raw string is long enough").put("status", 2)
                .put("user_count", 42).put("owner", new JSONObject().put("display_id", "maya").put("nickname", "Maya"))
                .put("stream_url", new JSONObject().put("flv_pull_url", new JSONObject().put("HD1", "https://pull/x.flv")));
        // A search answer: the room as a JSON string in live_info.raw_data.
        JSONObject search = new JSONObject().put("data", new org.json.JSONArray().put(new JSONObject()
                .put("live_info", new JSONObject().put("raw_data", room.toString()))));
        List<Room> rs = Discover.roomsOf(search.toString(), 50);
        assertEquals(1, rs.size());
        assertEquals("maya", rs.get(0).user);
        assertEquals(42, rs.get(0).viewers);
        assertTrue(Discover.roomsOf("<html>", 50).isEmpty());
        assertTrue(Discover.roomsOf("", 50).isEmpty());
    }

    @Test public void pagingAndStatusOfAnAnswer() {
        Map<String, String> p = Discover.paging("{\"extra\":{\"has_more\":true,\"max_time\":1234},\"data\":[]}");
        assertEquals("1234", p.get("max_time"));
        assertTrue(Discover.hasMore(p));
        assertFalse(Discover.hasMore(Discover.paging("{\"extra\":{\"has_more\":false}}")));
        assertFalse(Discover.hasMore(Discover.paging("{\"has_more\":0}")));
        assertTrue(Discover.hasMore(Discover.paging("{}")));                 // not said: may have more
        assertEquals(0, Discover.statusCode("{\"status_code\":0}"));
        assertEquals(4003110, Discover.statusCode("{\"data\":{\"status_code\":4003110}}"));
        assertEquals(-1, Discover.statusCode("nope"));
    }

    @Test public void theSummaryNamesChannelsAndNeverGrowsWithoutEnd() {
        Discover.Stats st = new Discover.Stats();
        assertTrue(st.feedRequest(FEED) != null);                       // new params: logged
        assertNull(st.feedRequest(FEED.replace("max_time=1700000000000", "max_time=1700000000999")));   // only the cursor moved
        st.feedAnswer(FEED, 6, "true");
        st.feedFresh(FEED, 2, 1);
        st.feedRequest(FEED.replace("channel_id=86", "channel_id=87"));
        for (int i = 0; i < 50; i++) st.search("s" + i);
        String r = st.report();
        assertTrue(r, r.contains("86: 2 asks (0 by TikLive), 1 answers, 6 rooms (6.0 a page, 2 new, 1 followed, 0 empty)"));
        assertTrue(r, r.contains("switched channel 1 times"));
        assertFalse(r, r.contains("s41"));                              // only the newest 8 searches
        assertTrue(r, r.contains("s49"));
        assertEquals(1, st.followedSeen());
    }

    @Test public void aRoomsTagIsReadFromTheFirstFieldThatHasOne() throws Exception {
        assertEquals("grand theft auto", Room.tagOf(new JSONObject().put("game_tag", new JSONObject().put("show_name", "Grand Theft Auto"))));
        assertEquals("cats", Room.tagOf(new JSONObject().put("hashtag", new JSONObject().put("title", "Cats"))));
        assertEquals("chat", Room.tagOf(new JSONObject().put("tag", new org.json.JSONArray().put("Chat"))));
        assertEquals("", Room.tagOf(new JSONObject().put("hashtag", new JSONObject().put("title", "https://x"))));
        assertEquals("", Room.tagOf(new JSONObject().put("tag", "12345")));
        assertEquals("", Room.tagOf(new JSONObject()));
        Room r = new Room();
        r.roomId = "1"; r.user = "a"; r.status = 2; r.tag = "cats";
        assertEquals("cats", Room.fromJson(r.toJson()).tag);
        r.pick = Room.PICK_RELATED;
        assertEquals(Room.PICK_RELATED, Room.fromJson(r.toJson()).pick);
    }

    // ---- the tablet's per-source counts

    @Test public void sourcesCountLooksAndGoodWatchesAndRoundTrip() {
        long now = 1_000_000_000_000L;
        Events.Sources s = Events.Sources.parse("", now);
        s.look(Events.SRC_FEED); s.look(Events.SRC_FEED);
        s.played(Events.SRC_FYP, true);
        s.played(Events.SRC_FYP, false);
        Events.Sources b = Events.Sources.parse(s.save(), now);
        assertEquals(2, b.seen[Events.SRC_FEED], 1e-9);
        assertEquals(2, b.seen[Events.SRC_FYP], 1e-9);
        assertEquals(1, b.good[Events.SRC_FYP], 1e-9);
        assertEquals(2 / 7.0, b.rate(Events.SRC_FYP), 1e-9);          // Beta(1, 4) prior
        assertEquals(0.2, b.rate(Events.SRC_RELATED), 1e-9);          // nothing known: the prior
        // A week later the counts are halved, two weeks later quartered.
        Events.Sources c = Events.Sources.parse(s.save(), now + 15L * 24 * 3600 * 1000);
        assertEquals(0.5, c.seen[Events.SRC_FYP], 1e-9);
        // Damaged text: nothing, never an error.
        assertEquals(0, Events.Sources.parse("x;y:z", now).seen[0], 1e-9);
        assertEquals(0, Events.Sources.parse("5;1:9", now).seen[0], 1e-9);    // good > seen: refused
    }

    @Test public void sourceOfACard() {
        assertEquals(Events.SRC_FOLLOW, Events.srcOf(Room.PICK_NONE, 1));
        assertEquals(Events.SRC_FYP, Events.srcOf(Room.PICK_FYP, 0));
        assertEquals(Events.SRC_RELATED, Events.srcOf(Room.PICK_RELATED, 0));
        assertEquals(Events.SRC_BACKUP, Events.srcOf(Room.PICK_BACKUP, 0));
        assertEquals(Events.SRC_FEED, Events.srcOf(Room.PICK_NONE, 0));
        assertTrue(Events.good(60, false));
        assertTrue(Events.good(3, true));
        assertFalse(Events.good(59, false));
    }

    @Test public void betaSamplesStayInRangeAndFollowTheirMean() {
        Random rng = new Random(1);
        double sum = 0;
        for (int i = 0; i < 4000; i++) {
            double x = Events.betaSample(3, 7, rng);
            assertTrue(x >= 0 && x <= 1);
            sum += x;
        }
        assertEquals(0.3, sum / 4000, 0.02);
        double small = 0;
        for (int i = 0; i < 2000; i++) small += Events.betaSample(0.5, 0.5, rng);
        assertEquals(0.5, small / 2000, 0.05);
    }

    @Test public void anEventLineHasNoTabsOrBreaksInsideItsFields() {
        String l = Events.line(5000, "play", "a\tb\nc", 2, 7, 100, 61, "x\ty");
        assertEquals(8, l.trim().split("\t", -1).length);
        assertTrue(l.endsWith("\n"));
        assertTrue(l.startsWith("5\tplay\ta b c\t2\t7\t100\t61\tx y"));
    }
}
