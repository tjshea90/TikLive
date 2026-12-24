package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
import org.robolectric.shadows.ShadowToast;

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

/** Round 22: the tablet's endless Browse and swiping against a small stand-in for the phone, and the phone's add-only look. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
public class Round22ScreenTest {
    private Context app;
    private ServerSocket phone;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile boolean knowsLooks = true;
    private volatile int feedLives = 20, lookLives = 0, relatedLives = 0;
    private volatile String lookWhy = "";
    private ActivityController<PlayerActivity> ac;

    @Before public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        // Round 23: the stand-in's lives carry no sign of a woman: its "women only" default is left for Round23ScreenTest.
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().putBoolean("r23Women", true).commit();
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
            if (path.startsWith("/feed?") || path.startsWith("/related")) asked.add(path);
            byte[] b = body(path).getBytes(StandardCharsets.UTF_8);
            c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            c.getOutputStream().write(b);
            c.getOutputStream().flush();
        } catch (Exception ignored) { }
    }

    private String body(String path) throws Exception {
        if (path.startsWith("/related")) return rooms("rel", 0, relatedLives).toString();
        if (!path.startsWith("/feed?")) return new JSONObject().put("ok", true).put("busy", true).put("more", true).put("total", feedLives).toString();
        android.net.Uri u = android.net.Uri.parse("http://x" + path);
        int from = Integer.parseInt(u.getQueryParameter("from")), n = Integer.parseInt(u.getQueryParameter("n"));
        // As the real phone: each page ask starts its search again, so the answer always says "busy".
        if (from > 0 && "1".equals(u.getQueryParameter("look")) && knowsLooks) {
            return rooms("new", 0, lookLives).put("why", lookWhy).put("at", from).put("busy", true).put("total", feedLives + lookLives).toString();
        }
        return rooms("u", from, Math.min(feedLives, from + n)).put("busy", true).put("total", feedLives).toString();
    }

    private JSONObject rooms(String name, int from, int to) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = from; i < to; i++) {
            a.put(new JSONObject().put("id", name.hashCode() % 1000 + 5000 + "" + i).put("user", name + i).put("status", 2).put("viewers", 1000 - i)
                    .put("streams", new JSONArray().put(new JSONObject().put("q", "sd").put("flv", "").put("hls", "http://127.0.0.1:" + phone.getLocalPort() + "/hang/" + name + i + ".m3u8").put("codec", "h264"))));
        }
        return new JSONObject().put("ok", true).put("rooms", a);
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

    private void set(String field, Object v) throws Exception {
        Field f = PlayerActivity.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(ac.get(), v);
    }

    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = PlayerActivity.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(ac.get(), args);
    }

    private boolean flag(String f) { try { return (Boolean) get(f); } catch (Exception e) { throw new AssertionError(e); } }
    private int num(String f) { try { return (Integer) get(f); } catch (Exception e) { throw new AssertionError(e); } }
    private long looks() { return asked.stream().filter(p -> p.contains("look=1")).count(); }
    private BrowseView grid() throws Exception { return (BrowseView) get("browse"); }

    /** TikLive open on Browse "All" with the phone's 20 lives in the grid. */
    private void openGrid() throws Exception {
        new Prefs(app).setBrowseTopic(Topics.ALL);
        SystemClock.setCurrentTimeMillis(1_000_000_000L);         // the shadow clock starts near 0: "never asked" must be long ago
        ac = Robolectric.buildActivity(PlayerActivity.class).create().start().resume().visible();
        if (!flag("browseOpen")) call("openBrowse", new Class<?>[0]);
        until("the first lives", () -> { try { return grid().shownCount() >= feedLives && !flag("browseLoading"); } catch (Exception e) { return false; } });
    }

    /** The end of the grid: the next page comes back empty. */
    private void toTheEnd() throws Exception {
        grid().onShow();
        android.widget.GridView g = gridView(grid());
        g.setSelection(grid().shownCount() - 1);
        ShadowLooper.idleMainLooper();
        if (!flag("dryEnd") && !flag("browseLoading") && looks() == 0) call("loadBrowse", new Class<?>[]{boolean.class}, false);
    }

    private static android.widget.GridView gridView(android.view.ViewGroup v) {
        for (int i = 0; i < v.getChildCount(); i++) if (v.getChildAt(i) instanceof android.widget.GridView) return (android.widget.GridView) v.getChildAt(i);
        throw new AssertionError("no grid");
    }

    @Test public void aBusyPhoneAtTheEndOfTheListIsStillAskedForAFreshLook() throws Exception {
        lookLives = 5;
        openGrid();
        toTheEnd();
        until("the look's lives", () -> { try { return grid().shownCount() == 25; } catch (Exception e) { return false; } });
        assertTrue(asked.toString(), asked.stream().anyMatch(p -> p.contains("from=20&") && p.contains("look=1")));
        assertEquals(1, looks());
        assertFalse(flag("lookUnsupported"));
        assertEquals("u0", grid().shownRooms().get(0).user);              // the long list stays, the new ones join
    }

    @Test public void anEmptyLookIsRepeatedAfter90SecondsAndStopsAfterThree() throws Exception {
        openGrid();
        toTheEnd();
        for (int i = 1; i <= 3; i++) {
            final int k = i;
            until("look " + k, () -> looks() == k && num("emptyLooks") == k);
            ShadowLooper.idleMainLooper(89, TimeUnit.SECONDS);
            assertEquals(k, looks());
            ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS);
        }
        ShadowLooper.idleMainLooper(10, TimeUnit.MINUTES);
        Thread.sleep(100);
        assertEquals(3, looks());
        call("moreTapped", new Class<?>[0]);                              // Tj asks: it looks again at once
        until("the tapped look", () -> looks() == 4);
    }

    @Test public void anOlderPhoneIsNotAskedForLooksAgain() throws Exception {
        knowsLooks = false;
        openGrid();
        toTheEnd();
        until("the older phone's answer", () -> flag("lookUnsupported") && !flag("browseLoading"));
        ShadowLooper.idleMainLooper(5, TimeUnit.MINUTES);
        assertEquals(1, looks());
        assertEquals(20, grid().shownCount());
        assertEquals(20, num("browseFetched"));
    }

    private void swipe() throws Exception { call("userStep", new Class<?>[]{int.class}, 1); }

    /** The last card but one is picked and swiped past, and the ask ahead has been answered. */
    private void pickLast() throws Exception {
        call("browsePick", new Class<?>[]{List.class, int.class}, grid().shownRooms(), 18);
        swipe();
        assertEquals(19, num("pos"));
        until("the ask ahead", () -> flag("prefetchDry") && !flag("loadingMore"));
    }

    @Test public void anEmptyAskAheadDoesNotEndTheListAndOnlyAnEmptyLookWraps() throws Exception {
        openGrid();
        pickLast();
        assertFalse(flag("endOfList"));
        assertEquals("an ask ahead never loads the page", 0, looks());
        set("relatedAt", -10 * 60_000L);
        asked.clear();
        swipe();
        until("back to the first", () -> num("pos") == 0);
        assertEquals(asked.toString(), 3, asked.size());
        assertTrue(asked.get(0).contains("ram=1"));
        assertTrue(asked.get(1).startsWith("/related"));
        assertTrue(asked.get(2).contains("look=1"));
        assertTrue(flag("endOfList"));
        assertEquals("No new lives right now: back to the first one.", ShadowToast.getTextOfLatestToast());
    }

    @Test public void swipingPastTheLastPickGoesOnWithTheLooksLives() throws Exception {
        openGrid();
        pickLast();
        lookLives = 3;
        swipe();
        until("the next live", () -> num("pos") == 20);
        assertEquals("new0", ((Room) get("room")).user);
        assertEquals(23, num("swipeFrom"));
        assertFalse(flag("endOfList"));
    }

    @Test public void relatedLivesJoinTheSwipeListWithoutMovingItsPlace() throws Exception {
        relatedLives = 4;
        openGrid();
        call("browsePick", new Class<?>[]{List.class, int.class}, grid().shownRooms(), 18);
        swipe();
        until("the related lives", () -> { try { return ((List<?>) get("list")).size() == 24; } catch (Exception e) { return false; } });
        assertEquals(20, num("swipeFrom"));
        assertEquals(0, looks());
    }

    // ---------------------------------------------------------------- F3: stills

    @Test public void aSavedCardWithoutAStillAddressDoesNotBlockTheFreshOne() throws Exception {
        LiveThumbLoader l = new LiveThumbLoader(k -> { });
        try {
            Room saved = new Room();
            saved.user = "anna"; saved.status = 2;
            l.request(java.util.Collections.singletonList(saved), 100, 100);
            l.request(java.util.Collections.singletonList(saved), 100, 100);
            Field sk = LiveThumbLoader.class.getDeclaredField("skips");
            sk.setAccessible(true);
            assertEquals("counted once", 1, ((Map<?, ?>) sk.get(l)).get("no tf"));
            Room fresh = new Room();
            fresh.user = "anna"; fresh.status = 2; fresh.tf = "http://127.0.0.1:" + phone.getLocalPort() + "/still.flv";
            Field in = LiveThumbLoader.class.getDeclaredField("bucket");
            in.setAccessible(true);
            Field f = LiveThumbLoader.class.getDeclaredField("failedAt");
            f.setAccessible(true);
            assertTrue(((Map<?, ?>) f.get(l)).isEmpty());
            l.request(java.util.Collections.singletonList(fresh), 100, 100);
            Field w = LiveThumbLoader.class.getDeclaredField("worker");
            w.setAccessible(true);
            assertEquals(1, ((java.util.concurrent.ThreadPoolExecutor) w.get(l)).getTaskCount());
        } finally { l.shutdown(); }
    }

    @Test public void theSavedListKeepsNoStreamAddress() throws Exception {
        openGrid();
        Room r = new Room();
        r.user = "anna"; r.status = 2; r.tf = "https://pull/x.flv";
        call("saveList", new Class<?>[]{String.class, List.class}, "cats", java.util.Collections.singletonList(r));
        File f = new File(app.getCacheDir(), "browse.json");
        until("the file", () -> read(f).contains("anna"));
        assertFalse(read(f), read(f).contains("pull/x.flv"));
    }

    private static String read(File f) {
        try { return new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
    }

    // ---------------------------------------------------------------- F1: the phone's side

    @SuppressWarnings("unchecked")
    private static Map<String, Room> feedOf(TikTokBridge b) throws Exception {
        Field f = TikTokBridge.class.getDeclaredField("feed");
        f.setAccessible(true);
        return (Map<String, Room>) f.get(b);
    }

    /** The phone's one page object lives as long as the process: each test starts with nothing handed out. */
    private static TikTokBridge emptyBridge(Context app) throws Exception {
        TikTokBridge b = TikTokBridge.get(app);
        feedOf(b).clear();
        Field f = TikTokBridge.class.getDeclaredField("snap");
        f.setAccessible(true);
        f.set(b, null);
        return b;
    }

    private static Room live(int i) {
        Room r = new Room();
        r.user = "p" + i; r.roomId = "70000" + i; r.status = 2; r.viewers = i; r.seenAt = SystemClock.elapsedRealtime();
        return r;
    }

    private static List<String> users(List<Room> l) { List<String> o = new ArrayList<>(); for (Room r : l) o.add(r.user); return o; }

    @Test public void aLookOnThePhoneKeepsThePlacesAndSaysWhereItStarts() throws Exception {
        TikTokBridge b = emptyBridge(app);
        Map<String, Room> feed = feedOf(b);
        synchronized (feed) { for (int i = 0; i < 5; i++) feed.put(live(i).key(), live(i)); }
        int[] at = new int[1];
        // Lives not handed out yet: at once, in the order asked for, and the page is not touched.
        String before = b.state();
        assertEquals(java.util.Arrays.asList("p2", "p1", "p0"), users(b.browseLook(2, 40, 1000, TikTokBridge.SORT_MOST, at)));
        assertEquals(2, at[0]);
        assertEquals(before, b.state());
        // Past the end: the page opens again and only the new live comes; the tablet's place (99) was past the phone's list.
        List<List<Room>> got = new CopyOnWriteArrayList<>();
        Thread t = new Thread(() -> got.add(b.browseLook(99, 1, 15_000, TikTokBridge.SORT_MOST, at)));
        t.start();
        long end = System.nanoTime() + 10_000_000_000L;
        while (!b.state().startsWith("loading") && System.nanoTime() < end) Thread.sleep(5);
        assertTrue(b.state(), b.state().startsWith("loading"));
        Field lf = TikTokBridge.class.getDeclaredField("lock");
        lf.setAccessible(true);
        Object lock = lf.get(b);
        synchronized (lock) { Room n = live(50); feed.put(n.key(), n); lock.notifyAll(); }
        for (int i = 0; i < 1000 && t.isAlive(); i++) { ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS); t.join(10); }
        assertEquals(1, got.size());
        assertEquals(java.util.Collections.singletonList("p50"), users(got.get(0)));
        assertEquals(5, at[0]);
        assertEquals(java.util.Arrays.asList("p4", "p3", "p2", "p1", "p0", "p50"), users(b.browseAllRam(0, 40, TikTokBridge.SORT_MOST)));
        assertEquals(java.util.Arrays.asList("p3", "p4", "p50"), users(b.feedLook(3, 8, 1000, at)));
        assertEquals(3, at[0]);
    }

    @Test public void aRefusedLookLoadsNothingAndSaysWhy() throws Exception {
        TikTokBridge b = emptyBridge(app);
        Map<String, Room> feed = feedOf(b);
        Room one = live(1);
        feed.put(one.key(), one);
        Field c = TikTokBridge.class.getDeclaredField("captcha");
        c.setAccessible(true);
        c.set(b, true);
        try {
            String before = b.state();
            int[] at = new int[1];
            assertTrue(b.browseLook(9, 40, 1000, 0, at).isEmpty());
            assertTrue(b.feedLook(9, 40, 1000, at).isEmpty());
            assertEquals(1, at[0]);
            assertEquals(before, b.state());
            assertTrue(b.lookWhy().contains("check"));
        } finally { c.set(b, false); }
        assertEquals("", b.lookWhy());
    }
}
