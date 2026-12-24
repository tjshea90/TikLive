package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Round 23: Browse fills while the phone searches (a small stand-in for the phone), women only, and the phone's own lists. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
public class Round23ScreenTest {
    private Context app;
    private ServerSocket phone;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile int women = 12, everyone = 30;
    private volatile boolean sweeping = true, looking = true;
    private ActivityController<PlayerActivity> ac;

    @Before public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
        new File(app.getCacheDir(), "browse.json").delete();
        phone = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        new Prefs(app).setPhoneAddress("127.0.0.1:" + phone.getLocalPort());
        Thread t = new Thread(() -> {
            while (!phone.isClosed()) {
                try { Socket s = phone.accept(); Thread w = new Thread(() -> answer(s)); w.setDaemon(true); w.start(); }
                catch (Exception e) { return; }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @After public void tearDown() throws Exception {
        if (ac != null) ac.pause().stop().destroy();
        phone.close();
        LiveStills.clear();
    }

    private void answer(Socket s) {
        try (Socket c = s) {
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
            String first = in.readLine();
            if (first == null) return;
            for (String h = in.readLine(); h != null && !h.isEmpty(); h = in.readLine()) { /* headers */ }
            String path = first.split(" ")[1];
            if (path.startsWith("/wait") || path.startsWith("/hang")) { Thread.sleep(20_000); return; }
            asked.add(path);
            byte[] b = body(path).getBytes(StandardCharsets.UTF_8);
            c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            c.getOutputStream().write(b);
            c.getOutputStream().flush();
        } catch (Exception ignored) { }
    }

    /** The stand-in: w=1 hands out Kayla 0, 1, 2...; without it everyone. */
    private String body(String path) throws Exception {
        android.net.Uri u = android.net.Uri.parse("http://x" + path);
        boolean w = "1".equals(u.getQueryParameter("w"));
        JSONObject o = new JSONObject().put("ok", true).put("busy", looking).put("more", true).put("sweep", sweeping).put("word", sweeping ? "lauren" : "")
                .put("fc", true).put("total", w ? women : everyone).put("held", everyone);
        if (!path.startsWith("/feed?")) return o.put("rooms", new JSONArray()).toString();
        int from = Integer.parseInt(u.getQueryParameter("from")), n = Integer.parseInt(u.getQueryParameter("n"));
        JSONArray a = new JSONArray();
        for (int i = from; i < Math.min(w ? women : everyone, from + n); i++) {
            a.put(new JSONObject().put("id", (w ? "71" : "72") + (1000 + i)).put("user", (w ? "kayla" : "user") + i).put("nick", w ? "Kayla " + i : "x")
                    .put("status", 2).put("viewers", w ? 10 + i : 1000 - i)
                    .put("streams", new JSONArray().put(new JSONObject().put("q", "sd").put("flv", "").put("hls", "http://127.0.0.1:" + phone.getLocalPort() + "/hang/" + i + ".m3u8").put("codec", "h264"))));
        }
        return o.put("rooms", a).toString();
    }

    private static void until(String what, BooleanSupplier done) throws Exception {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue("in time: " + what, System.nanoTime() < end);
            ShadowLooper.idleMainLooper();
            Thread.sleep(10);
        }
        ShadowLooper.idleMainLooper();
    }

    private Object get(String field) throws Exception {
        Field f = PlayerActivity.class.getDeclaredField(field);
        f.setAccessible(true);
        return f.get(ac.get());
    }

    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = PlayerActivity.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(ac.get(), args);
    }

    private boolean flag(String f) { try { return (Boolean) get(f); } catch (Exception e) { throw new AssertionError(e); } }
    private BrowseView grid() { try { return (BrowseView) get("browse"); } catch (Exception e) { throw new AssertionError(e); } }
    private long count(String part) { return asked.stream().filter(p -> p.contains(part)).count(); }
    private List<String> users() { List<String> l = new ArrayList<>(); for (Room r : grid().shownRooms()) l.add(r.user); return l; }

    private void openGrid() throws Exception {
        new Prefs(app).setBrowseTopic(Topics.ALL);
        SystemClock.setCurrentTimeMillis(1_000_000_000L);
        ac = Robolectric.buildActivity(PlayerActivity.class).create().start().resume().visible();
        if (!flag("browseOpen")) call("openBrowse", new Class<?>[0]);
        until("the first lives", () -> grid().shownCount() >= 12 && !flag("browseLoading"));
    }

    @Test public void browseShowsWomenOnlyOnceAndTheFilterBringsEveryoneBack() throws Exception {
        openGrid();
        assertEquals(Prefs.FILTER_WOMEN, new Prefs(app).browseFilter());
        assertTrue(asked.toString(), asked.stream().filter(p -> p.startsWith("/feed?")).allMatch(p -> p.contains("w=1")));
        assertTrue(users().toString(), users().stream().allMatch(x -> x.startsWith("kayla")));
        new Prefs(app).setBrowseFilter(2);                                // as the filter menu does
        asked.clear();
        call("browseAnew", new Class<?>[]{String.class}, "kept");
        until("everyone", () -> users().stream().anyMatch(x -> x.startsWith("user")) && !flag("browseLoading"));
        String p = asked.stream().filter(x -> x.startsWith("/feed?")).findFirst().orElse("");
        assertTrue(p, p.contains("kept=1") && !p.contains("w=1"));
        assertFalse("never set again", new Prefs(app).round23WomenOnce());
        assertEquals(2, new Prefs(app).browseFilter());
    }

    @Test public void theFilterSetOnlyMarkedIsLeftAlone() {
        Prefs p = new Prefs(app);
        p.setBrowseFilter(1);
        assertFalse(p.round23WomenOnce());
        assertEquals(1, p.browseFilter());
    }

    @Test public void theGridGrowsByItselfWhileThePhoneSearchesAndNothingMoves() throws Exception {
        openGrid();
        List<String> before = users();
        women = 90;                                                       // the background search found more
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS);
        until("the poll", () -> count("/feedinfo?go=1") > 0);
        String poll = asked.stream().filter(p -> p.startsWith("/feedinfo")).findFirst().orElse("");
        assertTrue(poll, poll.contains("at=12") && poll.contains("w=1"));
        until("a page more", () -> grid().shownCount() == 52);
        assertEquals("the ones Tj saw stay where they are", before, users().subList(0, 12));
        assertEquals("no page load of its own", 0, count("look=1"));
        assertTrue(flag("phoneSweeping"));
    }

    @Test public void theSearchIsAskedOnOnlyWhileBrowseIsInFront() throws Exception {
        openGrid();
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS);
        until("the poll", () -> count("/feedinfo?go=1") > 0);
        call("browsePick", new Class<?>[]{List.class, int.class}, grid().shownRooms(), 0);
        ShadowLooper.idleMainLooper();
        asked.clear();
        ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS);
        Thread.sleep(100);
        assertEquals(asked.toString(), 0, count("/feedinfo"));
        call("openBrowse", new Class<?>[0]);                              // back within a minute: no reload, the search starts again
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
        until("the search again", () -> count("open=1") > 0 || count("/feed?") > 0);
    }

    @Test public void theSearchGoesOnWhenTheCheckIsSolvedOnTheTablet() throws Exception {
        openGrid();
        looking = sweeping = false;                                       // a check: the phone stopped, and the tablet asks no more
        ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS);
        until("nothing on its way", () -> !flag("browseLoading") && !flag("phoneSweeping"));
        Thread.sleep(50);
        ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS);
        asked.clear();
        call("checkClosed", new Class<?>[]{boolean.class}, false);         // put away, not solved: nothing starts
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS);
        Thread.sleep(50);
        assertEquals(asked.toString(), 0, count("open=1"));
        call("checkClosed", new Class<?>[]{boolean.class}, true);
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS);
        until("the search again", () -> count("open=1") == 1);
    }

    @Test public void aGridThatRestsAtItsTopIsSortedAnewOnceWhenThePhoneIsDone() throws Exception {
        women = 40;                                                       // more than a screenful: nothing is asked for its end
        openGrid();
        women = 90;
        looking = sweeping = false;
        ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS);
        until("the kept list", () -> count("kept=1") == 1 && !flag("browseLoading"));
        ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS);
        Thread.sleep(50);
        ShadowLooper.idleMainLooper();
        assertEquals(1, count("kept=1"));
        assertFalse(flag("phoneSweeping"));
    }

    @Test public void aFingerOnTheGridKeepsItAsItIsWhenThePhoneIsDone() throws Exception {
        women = 40;
        openGrid();
        women = 90;
        looking = sweeping = false;
        Field f = BrowseView.class.getDeclaredField("touchedAt");
        f.setAccessible(true);
        f.set(grid(), Long.MAX_VALUE / 2);                                // Tj is touching it
        List<String> before = users();
        ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS);
        until("the last poll", () -> count("/feedinfo?go=1") > 0 && !flag("phoneSweeping"));
        assertEquals(0, count("kept=1"));
        assertEquals(before, users());
    }

    @Test public void aLaterPageNeverReordersTheCardsBeforeIt() throws Exception {
        new Prefs(app).setBrowseFilter(Prefs.FILTER_WOMEN);
        BrowseView v = new BrowseView(app, new Prefs(app), new BrowseView.Listener() {
            @Override public void onPick(List<Room> shown, int index) { }
            @Override public void onRefresh() { }
            @Override public void onMore() { }
            @Override public void onClose() { }
            @Override public void onSettings() { }
            @Override public void onHold(Room r) { }
        });
        List<Room> first = new ArrayList<>(), later = new ArrayList<>();
        for (int i = 0; i < 6; i++) { first.add(live("kayla" + i, "Kayla", 10 + i)); later.add(live("lauren" + i, "Lauren", 100 + i)); }
        v.replaceAll(first);
        List<String> before = names(v.shownRooms());
        assertTrue(v.addAll(later));
        assertEquals(before, names(v.shownRooms()).subList(0, 6));
        assertTrue(names(v.shownRooms()).subList(6, 12).stream().allMatch(x -> x.startsWith("lauren")));
        List<Room> again = new ArrayList<>();
        again.add(live("kayla3", "Kayla", 999));                          // seen again with more viewers: it keeps its page
        v.addAll(again);
        assertEquals(12, v.shownCount());
        assertTrue(names(v.shownRooms()).subList(0, 6).contains("kayla3"));
    }

    // ---------------------------------------------------------------- the phone's lists

    @SuppressWarnings("unchecked")
    private static Map<String, Room> feedOf(TikTokBridge b) throws Exception {
        Field f = TikTokBridge.class.getDeclaredField("feed");
        f.setAccessible(true);
        return (Map<String, Room>) f.get(b);
    }

    private static Room live(String user, String nick, int viewers) {
        Room r = new Room();
        r.user = user; r.nick = nick; r.roomId = "7000" + viewers; r.status = 2; r.viewers = viewers; r.seenAt = SystemClock.elapsedRealtime();
        return r;
    }

    private static List<String> names(List<Room> l) { List<String> o = new ArrayList<>(); for (Room r : l) o.add(r.user); return o; }

    @Test public void thePhoneHandsOutWomenOnlyWithTheirOwnPlacesAndCount() throws Exception {
        TikTokBridge b = TikTokBridge.get(app);
        Map<String, Room> feed = feedOf(b);
        feed.clear();
        Room hinted = live("x9", "zz", 5), young = live("kaylab", "Kayla 16 y/o", 6);
        hinted.womanHint = 1;
        for (Room r : new Room[]{live("kayla1", "Kayla", 1), live("gamer", "zz", 2), live("mike", "Mike", 3), live("lauren", "Lauren", 4), hinted, young}) feed.put(r.key(), r);
        assertEquals(6, b.liveCount());
        assertEquals(3, b.liveCount(true));
        assertEquals(java.util.Arrays.asList("x9", "lauren", "kayla1"), names(b.keptAll(0, 40, TikTokBridge.SORT_MOST, 1, true)));
        Room more = live("ashley", "Ashley", 100), man = live("steve", "Steve", 200);
        feed.put(more.key(), more);
        feed.put(man.key(), man);
        assertEquals("the new one joins below", java.util.Arrays.asList("ashley"), names(b.browseAllRam(3, 40, TikTokBridge.SORT_MOST, true)));
        assertEquals("everyone again: another list", 8, b.keptAll(0, 40, TikTokBridge.SORT_MOST, 1, false).size());
        assertEquals(8, b.browseAllRam(0, 40, TikTokBridge.SORT_MOST, false).size());
        assertEquals("the filter changed between two pages: that list anew", 4, b.browseAllRam(0, 40, TikTokBridge.SORT_MOST, true).size());
        feed.clear();
    }

    /** What the page's script hands over, as the LIVE page would. */
    private static void pageSends(TikTokBridge b, String channel, String user) throws Exception {
        for (String[] kv : new String[][]{{"curUrl", "https://www.tiktok.com/live"}, {"page", "live"}}) {
            Field f = TikTokBridge.class.getDeclaredField(kv[0]);
            f.setAccessible(true);
            f.set(b, kv[1]);
        }
        JSONArray a = new JSONArray().put(new JSONObject().put("id_str", "7" + Math.abs(user.hashCode())).put("status", 2).put("title", "t")
                .put("owner", new JSONObject().put("display_id", user).put("nickname", user)));
        b.new Js().rooms(a.toString(), "https://webcast.us.tiktok.com/webcast/feed/?aid=1988&channel_id=" + channel);
    }

    @Test public void theGamingFeedsLivesStayOut() throws Exception {
        TikTokBridge b = TikTokBridge.get(app);
        feedOf(b).clear();
        try {
            pageSends(b, Discover.GAMING, "gamer1");
            assertEquals(0, b.liveCount());
            pageSends(b, "86", "kayla1");
            assertEquals(1, b.liveCount());
        } finally {
            Field f = TikTokBridge.class.getDeclaredField("page");
            f.setAccessible(true);
            f.set(b, "");
            feedOf(b).clear();
        }
    }

    @Test public void theSearchDoesNotRunSignedOut() throws Exception {
        TikTokBridge b = TikTokBridge.get(app);
        assertFalse(TikTokBridge.signedIn());
        assertFalse(b.sweepStop(0).isEmpty());
        assertEquals(b.sweepStop(0), b.sweepStep(0, 0));
        assertNotNull(b.sweepText());
    }
}
