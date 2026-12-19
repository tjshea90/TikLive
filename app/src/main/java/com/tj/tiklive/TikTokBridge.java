package com.tj.tiklive;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phone only. A hidden WebView on tiktok.com that collects LIVE rooms (with their stream addresses) from the pages
 * TikTok itself serves: the LIVE feed (tiktok.com/live), LIVE search (tiktok.com/search/live) and one creator's live
 * page (also where chat is read). TikTok signs its own feed and search requests in its page code, which is why this
 * runs in a real browser engine on the phone rather than as plain requests on the tablet. Video and pictures are
 * blocked here: the phone never plays anything, it only reads the room lists.
 *
 * One page serves every request, so requests take turns: each one that opens a page owns it ({@code job}); an older
 * request sees that and ends. While the owner signs in on the phone, the page is theirs alone ({@link #manualBusy}).
 */
public final class TikTokBridge {
    public static final String LIVE_URL = "https://www.tiktok.com/live";
    static final String LOGIN_URL = "https://www.tiktok.com/login/phone-or-email/email";
    /** A phone browser's name for the sign-in page only (TikTok's phone sign-in page is simpler and has the email form). */
    static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final long IDLE_MS = 5 * 60 * 1000L;
    /** Kept lists (Browse) drop a live the helper has not seen for this long: most of them have ended by then. */
    static final long KEEP_MS = 30 * 60 * 1000L;
    /** No list grows past this many lives (memory on the phone, and the tablet's grid). */
    static final int MAX_LIST = 1500;
    /** Sign-in mode ends by itself after this long, so a forgotten sign-in never blocks the tablet for good. */
    static final long MANUAL_MS = 10 * 60 * 1000L;
    /** A topic whose searches loaded and came back empty is not searched again for this long (that topic only). */
    static final long SEARCH_DEAD_MS = 3 * 60 * 1000L;
    static final int MAX_POOLS = 6;

    /** Browse "All" orders: as TikTok served them, most viewers first, fewest viewers first. */
    static final int SORT_NONE = 0, SORT_MOST = 1, SORT_FEWEST = 2;

    private static TikTokBridge instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private String script = "";
    private boolean docStart;
    private volatile String curUrl = "";            // the page's address now (kept on the main thread; read anywhere)

    private final Object lock = new Object();
    private final LinkedHashMap<String, Room> feed = new LinkedHashMap<>();
    private final LinkedHashMap<String, Room> found = new LinkedHashMap<>();        // profile pages
    private final LinkedHashMap<String, Room> searchFound = new LinkedHashMap<>();  // search pages (own map: profile and chat never clear it)
    private String searchQ = "";
    private long searchAt;
    private List<Room> snap;                       // Browse "All": the sorted list handed out page by page (stable paging)
    private String page = "";          // what is loaded: "live", "search:<q>", "user:<name>", "topic:<id>", "login" or ""
    private long lastUse;
    private volatile String state = "idle";
    private volatile boolean captcha;
    private String lastFeedUrl = "";
    // Where the LIVE feed's next page starts, from TikTok's own last feed answer (bridge.js feedPage).
    private final LinkedHashMap<String, String> feedCursor = new LinkedHashMap<>();
    private boolean feedHasMore = true;
    private String lastReplay = "";
    private String lastNote = "";
    private int job;                   // bumped by every request that opens a page: an older request sees it and ends
    private int activeLists;           // list requests running now (chat never takes the page from them)
    private final Map<String, Long> searchDeadUntil = new HashMap<>();   // per topic: its search gave nothing a moment ago
    private final Map<String, String> topicVia = new HashMap<>();        // per topic: where its first page came from
    private volatile long manualUntil;  // the owner is signing in on the phone until then (0 = not)
    private final ThreadLocal<String> why = new ThreadLocal<>();          // "taken" / "failed": why this thread's list ended early
    private final LinkedHashSet<String> feedParams = new LinkedHashSet<>();  // names (never values) seen in TikTok's feed addresses

    /** One Browse topic's pool: the lives found by its searches so far, and which search comes next. */
    private static final class Pool {
        final LinkedHashMap<String, Room> rooms = new LinkedHashMap<>();
        int next;                 // index of the next source page to open
        String url = "";          // the source page open now ("" = none yet)
        long loadedAt, lastAdd, lastMore;
        int mores;                // times this source page was asked for more
        int okDone;               // sources of this round that loaded and were finished with (not lost, not timed out)
    }
    // Most recently used last, so the pool in use is the last one dropped.
    private final LinkedHashMap<String, Pool> pools = new LinkedHashMap<>(16, 0.75f, true);
    private final ArrayDeque<String> seenUrls = new ArrayDeque<>();
    private final AtomicInteger ids = new AtomicInteger();

    private TikTokBridge(Context c) {
        app = c.getApplicationContext();
        try {
            script = Net.readAll(app.getAssets().open("bridge.js"), 1 << 20);
        } catch (Exception e) {
            Diag.log("bridge.js missing: " + e);
        }
    }

    public static synchronized TikTokBridge get(Context c) {
        if (instance == null) instance = new TikTokBridge(c);
        return instance;
    }

    public boolean captcha() { return captcha; }
    public String state() { return state; }
    public int feedSize() { synchronized (lock) { return feed.size(); } }

    /** Why the list this thread just asked for ended early: "taken" (another request took the page), "failed", or "". */
    public String lastWhy() { String w = why.get(); return w == null ? "" : w; }

    // ---------------------------------------------------------------- the WebView (main thread only)

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void ensureWeb() {
        if (web != null) return;
        web = new WebView(app);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(manualBusy() ? MOBILE_UA : Net.UA);
        s.setBlockNetworkImage(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(false);           // a sign-in "popup" opens in this page (checked like any other)
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new Js(), "TLBridge");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, script, Collections.singleton("https://www.tiktok.com"));
            docStart = true;
        }
        Diag.log("helper browser ready (start script " + (docStart ? "on" : "off") + ")");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean user, Message m) {
                return false;                         // no second window: nothing opens outside the checked page
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String u = req.getUrl().toString();
                if (LoginGuard.isBlockedProvider(u)) {
                    Diag.log("sign-in page of " + LoginGuard.host(u) + " not opened (it refuses embedded pages)");
                    setNote(LoginGuard.BLOCKED_NOTE);
                    return true;
                }
                if (LoginGuard.isAppScheme(u)) {
                    Diag.log("app link not opened: " + u.substring(0, Math.min(40, u.length())));
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap icon) {
                curUrl = url == null ? "" : url;
                if (!docStart) v.evaluateJavascript(script, null);
            }

            @Override
            public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                curUrl = url == null ? "" : url;      // in-page navigation (the page changes its address itself)
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!docStart) v.evaluateJavascript(script, null);
                v.evaluateJavascript("window.__tlScanPage && window.__tlScanPage()", null);
                // Some pages fill in later; look again, but only if this is still the same page.
                final String loaded = url == null ? "" : url;
                main.postDelayed(() -> {
                    if (web == null || web != v || !loaded.equals(curUrl)) return;
                    web.evaluateJavascript("window.__tlScanPage && window.__tlScanPage()", null);
                    synchronized (lock) { if (state.startsWith("loading")) state = "ready"; lock.notifyAll(); }
                }, 3000);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (!req.isForMainFrame()) return;
                String w = String.valueOf(err.getDescription());
                Diag.log("helper page failed: " + err.getErrorCode() + " " + w);
                synchronized (lock) { if (state.startsWith("loading")) state = "error " + w; lock.notifyAll(); }
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                // The page's renderer died (memory pressure or a crash). Without this the whole app is killed,
                // helper included. Drop the page; the next request builds a fresh one.
                Diag.log("helper page renderer gone (" + (d.didCrash() ? "crashed" : "killed") + ")");
                if (v == web) {
                    ViewGroup old = (ViewGroup) v.getParent();
                    if (old != null) old.removeView(v);
                    v.destroy();
                    web = null;
                    synchronized (lock) { page = ""; lock.notifyAll(); }
                    state = "idle";
                    captcha = false;      // the page that showed the check is gone
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                String u = req.getUrl().toString();
                if (req.isForMainFrame() && LoginGuard.isBlockedProvider(u)) {
                    // A navigation that slipped past shouldOverrideUrlLoading (a form post, a script): say why instead.
                    byte[] b = LoginGuard.blockedPageHtml().getBytes(StandardCharsets.UTF_8);
                    return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(b));
                }
                if (isMedia(u)) {
                    InputStream empty = new ByteArrayInputStream(new byte[0]);
                    return new WebResourceResponse("text/plain", "utf-8", 204, "No Content", null, empty);
                }
                return null;
            }
        });
        // A real size, so the page lays out its feed as on a desktop screen.
        web.layout(0, 0, 1280, 900);
        web.onResume();
        web.resumeTimers();
    }

    /** Video the page would play: never downloaded here (the LIVE preview, and the For You videos a signed-in page shows). */
    static boolean isMedia(String u) {
        String l = u.toLowerCase();
        int q = l.indexOf('?');
        String path = q >= 0 ? l.substring(0, q) : l;
        return path.endsWith(".flv") || path.endsWith(".m3u8") || path.endsWith(".ts") || path.endsWith(".m4s")
                || path.endsWith(".mp4") || path.endsWith(".webm") || l.startsWith("https://pull-") || l.startsWith("http://pull-")
                || l.contains("/stage/stream-") || l.contains("mime_type=video") || l.contains("/video/tos/");
    }

    /** For the phone screen: show the hidden page (to see what TikTok shows, or pass a check by hand). */
    public WebView attachTo(ViewGroup parent) {
        ensureWeb();
        ViewGroup old = (ViewGroup) web.getParent();
        if (old != null) old.removeView(web);
        web.getSettings().setBlockNetworkImage(false);   // a check on the page needs its pictures
        parent.addView(web, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return web;
    }

    public void detach() {
        if (web == null) return;
        ViewGroup old = (ViewGroup) web.getParent();
        if (old != null) old.removeView(web);
        web.getSettings().setBlockNetworkImage(true);    // hidden again: no pictures, as before
        web.layout(0, 0, 1280, 900);
    }

    private void load(String kind, String url) {
        runOnMain(() -> {
            ensureWeb();
            synchronized (lock) { page = kind; }
            state = "loading " + kind;
            Diag.log("helper opens " + TikTokBridge.shortUrl(url));
            web.loadUrl(url);
        });
    }

    /** Opens a page for a request and makes that request the page's owner; returns its number. */
    private int loadOwned(String kind, String url) {
        int my;
        synchronized (lock) { my = ++job; lock.notifyAll(); }
        load(kind, url);
        return my;
    }

    private int jobNow() { synchronized (lock) { return job; } }
    private void enter() { synchronized (lock) { activeLists++; } }
    private void leave() { synchronized (lock) { activeLists--; lock.notifyAll(); } }

    private void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else main.post(r);
    }

    private void js(String code) {
        runOnMain(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void setNote(String t) {
        synchronized (lock) { lastNote = t; lock.notifyAll(); }
    }

    /** For the phone screen: make sure a page is open, then (re)load the LIVE page when asked. Never during sign-in. */
    public void showLive(boolean reload) {
        if (manualBusy()) return;
        touch();
        boolean open;
        synchronized (lock) { open = !page.isEmpty(); }
        if (reload || !open) load("live", LIVE_URL);
    }

    /**
     * Called every minute by the helper service: a page left open for 5 minutes is closed to save battery. The
     * WebView is destroyed, not just blanked, so its renderer process and memory go too; the next request builds
     * a fresh one (a few seconds).
     */
    public void idleCheck() {
        boolean idle;
        synchronized (lock) { idle = !page.isEmpty() && SystemClock.elapsedRealtime() - lastUse > IDLE_MS; }
        if (!idle) return;
        runOnMain(() -> {
            if (web == null || web.getParent() != null) return;   // being looked at
            Diag.log("helper page closed after 5 idle minutes");
            destroy();
        });
    }

    // ---------------------------------------------------------------- signing in on the phone (by hand, never on the tablet)

    /**
     * For the phone screen: opens TikTok's email / username sign-in page with a phone browser's name, and keeps the
     * page for the owner until {@link #finishLogin} (or 10 minutes): the tablet's requests are told the page is busy
     * instead of taking it away mid-sign-in.
     */
    public void openLogin() {
        touch();
        manualUntil = SystemClock.elapsedRealtime() + MANUAL_MS;
        setNote("");
        runOnMain(() -> {
            ensureWeb();
            web.getSettings().setUserAgentString(MOBILE_UA);
        });
        loadOwned("login", LOGIN_URL);
        Diag.log("sign-in page opened on the phone");
    }

    /** Done (or Cancel) on the phone: the page goes back to the helper, cookies are saved. Returns whether signed in. */
    public boolean finishLogin() {
        boolean was = manualUntil != 0;
        manualUntil = 0;
        runOnMain(() -> { if (web != null) web.getSettings().setUserAgentString(Net.UA); });
        try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }
        boolean in = signedIn();
        if (was) Diag.log("sign-in finished: " + (in ? "signed in" : "not signed in"));
        synchronized (lock) { if ("login".equals(page)) page = ""; }   // the next request opens its own page
        return in;
    }

    /** True while the owner signs in on the phone (ends by itself after {@link #MANUAL_MS}). */
    public boolean manualBusy() {
        long u = manualUntil;
        if (u == 0) return false;
        if (SystemClock.elapsedRealtime() < u) return true;
        manualUntil = 0;
        Diag.log("sign-in mode ended by itself after 10 minutes");
        runOnMain(() -> { if (web != null) web.getSettings().setUserAgentString(Net.UA); });
        return false;
    }

    /** Whether the phone's page has a TikTok session (the sessionid cookie). False when it cannot be told. */
    public static boolean signedIn() {
        try {
            return LoginGuard.hasSession(CookieManager.getInstance().getCookie("https://www.tiktok.com"));
        } catch (Throwable e) {
            return false;
        }
    }

    /** Sign out: all of the page's cookies go (TikTok's and any other site's it visited). */
    public void signOut() {
        runOnMain(() -> {
            try {
                CookieManager.getInstance().removeAllCookies(null);
                CookieManager.getInstance().flush();
            } catch (Throwable ignored) { }
        });
        Diag.log("signed out of TikTok on the phone");
    }

    /** True while the page is on the phone's screen (Show TikTok page). */
    public boolean shown() { return web != null && web.getParent() != null; }

    public void destroy() {
        runOnMain(() -> {
            if (web != null) {
                detach();
                web.destroy();
                web = null;
            }
            synchronized (lock) { page = ""; lock.notifyAll(); }
            state = "idle";
            captcha = false;      // "TikTok wants a check" belongs to the page that is now gone
            curUrl = "";
        });
    }

    // ---------------------------------------------------------------- what the helper serves (worker threads)

    /** Rooms from the LIVE feed (the swipe list), from index {@code from}; asks the page for more when there are not enough. */
    public List<Room> feed(int from, int n, long waitMs) {
        enter();
        try { return feedInner(from, n, waitMs, false, true); } finally { leave(); }
    }

    /**
     * Browse "All": the lives kept from the last {@link #KEEP_MS} plus what the LIVE page adds now, as one list in the
     * order asked for ({@code sort}). A first page (from=0) reloads the LIVE page, waits for fresh lives (not just the
     * kept ones), asks it for a few more pages when sorting by viewers (so the top is the top of more lives), then
     * hands out a fixed snapshot page by page; later pages add what the page finds next, sorted among themselves.
     */
    public List<Room> browseAll(int from, int n, long waitMs, int sort) {
        enter();
        try {
            long t0 = SystemClock.elapsedRealtime();
            if (from == 0) {
                feedInner(0, n, Math.min(waitMs, 20000), true, true);
                // "Top now": a few more pages before ranking, within the time the tablet waits.
                if (sort != SORT_NONE && !"taken".equals(lastWhy())) {
                    for (int round = 0; round < 4; round++) {
                        long left = waitMs - (SystemClock.elapsedRealtime() - t0);
                        if (left < 4000 || Thread.currentThread().isInterrupted()) break;
                        int before = feedSize();
                        feedInner(before, 40, Math.min(left - 1000, 7000), true, false);
                        if (feedSize() == before || "taken".equals(lastWhy())) break;   // the feed has nothing more now
                    }
                }
                synchronized (lock) {
                    snap = liveOnly(feed.values());
                    sortRooms(snap, sort);
                }
            } else {
                boolean need;
                synchronized (lock) { need = snap == null || from + n > snap.size(); }
                if (need) {
                    feedInner(feedSize(), n, waitMs, true, false);
                    synchronized (lock) {
                        if (snap == null) snap = new ArrayList<>();
                        Set<String> have = new HashSet<>();
                        for (Room r : snap) have.add(r.key());
                        List<Room> add = new ArrayList<>();
                        for (Room r : feed.values()) if (r.isLive() && !have.contains(r.key())) add.add(r);
                        sortRooms(add, sort);
                        snap.addAll(add);
                    }
                }
            }
            synchronized (lock) { return sub(snap, from, n); }
        } finally { leave(); }
    }

    static void sortRooms(List<Room> l, int sort) {
        if (sort == SORT_MOST) Collections.sort(l, Room.BY_VIEWERS);           // stable: ties keep the order seen
        else if (sort == SORT_FEWEST) Collections.sort(l, Room.BY_FEWEST);
    }

    private static List<Room> liveOnly(Iterable<Room> rooms) {
        List<Room> out = new ArrayList<>();
        for (Room r : rooms) if (r.isLive()) out.add(r);
        return out;
    }

    /**
     * {@code keep}: a first page keeps the lives seen in the last {@link #KEEP_MS} and waits for FRESH ones from the
     * reloaded page (it used to answer at once with the oldest kept 40). {@code reset} false: never start over, only
     * ask for more (used for "more" pages and the "Top now" warm-up).
     */
    private List<Room> feedInner(int from, int n, long waitMs, boolean keep, boolean reset) {
        touch();
        why.set("");
        long start = SystemClock.elapsedRealtime();
        boolean onPage;
        synchronized (lock) {
            if (from == 0 && reset) {
                // from=0 is the tablet starting a new browsing session: forget the lives seen earlier (many have ended)
                // and open the LIVE page again, so the list is today's and does not grow for as long as the helper runs.
                if (keep) prune(feed, start); else feed.clear();
                page = "";
                feedCursor.clear();
                feedHasMore = true;
                lastReplay = "";
            } else if (feed.size() >= from + n) {
                return slice(feed, from, n);            // already kept: no page load just to hand them out
            }
            onPage = "live".equals(page);
        }
        int my = onPage ? jobNow() : loadOwned("live", LIVE_URL);
        boolean waitFresh = keep && from == 0 && reset;
        long end = start + waitMs, lastAsk = 0;
        int asked = 0;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            long now = SystemClock.elapsedRealtime();
            boolean ready;
            synchronized (lock) {
                if (job != my) { why.set("taken"); break; }                 // another request took the page
                if (state.startsWith("error")) { why.set("failed"); break; }
                int have = waitFresh ? countSeenSince(feed, start) : feed.size() - from;
                if (have >= n) break;
                if (have > 0 && now - start > 6000) break;                  // some now beats more later
                ready = "live".equals(page) && !state.startsWith("loading");
            }
            if (ready && asked < 8 && now - lastAsk > 2000) { more(); asked++; lastAsk = now; }
            sleepWait(1000);
        }
        synchronized (lock) { return slice(feed, from, n); }
    }

    private static int countSeenSince(LinkedHashMap<String, Room> m, long since) {
        int k = 0;
        for (Room r : m.values()) if (r.seenAt >= since) k++;
        return k;
    }

    public List<Room> search(String q, int from, int n, long waitMs) {
        enter();
        try { return searchInner(q, from, n, waitMs); } finally { leave(); }
    }

    /**
     * Search lives are kept in their own map for the query, so a later page survives chat or a profile lookup using
     * the page meanwhile: it is served from what was found, and only reopens the search when more is needed.
     */
    private List<Room> searchInner(String q, int from, int n, long waitMs) {
        touch();
        why.set("");
        boolean fresh, onPage;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            fresh = from == 0 || !q.equals(searchQ) || now - searchAt > 10 * 60_000L;
            if (fresh) { searchFound.clear(); searchQ = q; }
            searchAt = now;
            if (!fresh && searchFound.size() >= from + n) return slice(searchFound, from, n);
            onPage = ("search:" + q).equals(page);
        }
        int my = fresh || !onPage ? loadOwned("search:" + q, "https://www.tiktok.com/search/live?q=" + Net.enc(q)) : jobNow();
        long start = SystemClock.elapsedRealtime(), end = start + waitMs;
        boolean askMore = !fresh && onPage, asked = false;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            synchronized (lock) {
                if (job != my) { why.set("taken"); break; }
                if (searchFound.size() >= from + n) break;
            }
            if (askMore && !asked) { js("window.__tlMore && window.__tlMore()"); asked = true; }
            sleepWait(1000);
            synchronized (lock) { if (searchFound.size() > from && SystemClock.elapsedRealtime() - start > 6000) break; }   // some now beats more later (as feed())
        }
        synchronized (lock) { return slice(searchFound, from, n); }
    }

    /** One creator's live, read from their tiktok.com/@name/live page. Null when the page shows none. */
    public Room profile(String user, long waitMs) {
        if (manualBusy()) return null;          // the owner is signing in: the API lookup's answer stands
        enter();
        try { return profileInner(user, waitMs); } finally { leave(); }
    }

    private Room profileInner(String user, long waitMs) {
        touch();
        synchronized (lock) { found.clear(); }
        int my = loadOwned("user:" + user, "https://www.tiktok.com/@" + Net.enc(user) + "/live");
        long end = SystemClock.elapsedRealtime() + waitMs;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            synchronized (lock) {
                if (job != my) return null;                             // another request took the page
                for (Room r : found.values()) if (r.user.equalsIgnoreCase(user)) return r;
            }
            sleepWait(800);
        }
        return null;
    }

    private void more() {
        js("window.__tlMore && window.__tlMore()");
        String next;
        synchronized (lock) {
            if (lastFeedUrl.isEmpty() || !feedHasMore) return;
            next = nextFeedUrl(lastFeedUrl, feedCursor);
            // The same address again would only bring the same lives back: wait for a new cursor from TikTok.
            if (next.equals(lastReplay)) return;
            lastReplay = next;
        }
        String id = Integer.toString(ids.incrementAndGet());
        js("window.__tlGet && window.__tlGet(" + JSONObject.quote(id) + "," + JSONObject.quote(next) + ")");
    }

    private static final Pattern SIGNATURE = Pattern.compile("^(X-Bogus|X-Gnarly|_signature|msToken)$");

    /**
     * The LIVE feed address for the next page: TikTok's last feed address without its signature (the page signs the
     * repeat itself), with the paging values from TikTok's last feed answer put in. A value the answer calls
     * {@code next_cursor}/{@code next_offset} goes into the address as {@code cursor}/{@code offset}. The query is
     * rebuilt from its parts, so it never has "?&" or "&&" in it.
     */
    static String nextFeedUrl(String last, Map<String, String> cursor) {
        int q = last.indexOf('?');
        String base = q >= 0 ? last.substring(0, q) : last;
        String hash = "";
        String query = q >= 0 ? last.substring(q + 1) : "";
        int h = query.indexOf('#');
        if (h >= 0) { hash = query.substring(h); query = query.substring(0, h); }
        LinkedHashMap<String, String> parts = new LinkedHashMap<>();
        for (String p : query.split("&")) {
            if (p.isEmpty()) continue;
            int e = p.indexOf('=');
            String k = e >= 0 ? p.substring(0, e) : p;
            if (k.isEmpty() || SIGNATURE.matcher(k).matches()) continue;
            parts.put(k, e >= 0 ? p.substring(e + 1) : "");
        }
        for (Map.Entry<String, String> e : cursor.entrySet()) {
            String k = e.getKey();
            if ("min_time".equals(k)) continue;          // the newest end of the page: not where the next one starts
            if ("next_cursor".equals(k)) k = "cursor";
            else if ("next_offset".equals(k)) k = "offset";
            if (cursor.containsKey(k) && !k.equals(e.getKey())) continue;   // both given: the plain name wins
            parts.put(k, Net.enc(e.getValue()));
        }
        StringBuilder b = new StringBuilder(base);
        char sep = '?';
        for (Map.Entry<String, String> e : parts.entrySet()) {
            b.append(sep).append(e.getKey()).append('=').append(e.getValue());
            sep = '&';
        }
        return b.append(hash).toString();
    }

    private static final Pattern PARAM = Pattern.compile("[?&]([A-Za-z0-9_.\\-]{1,40})=");

    /** The parameter NAMES of an address (never the values), for the log: which category names TikTok's feed takes. */
    static List<String> paramNames(String url) {
        List<String> out = new ArrayList<>();
        if (url == null) return out;
        Matcher m = PARAM.matcher(url);
        while (m.find()) if (!out.contains(m.group(1))) out.add(m.group(1));
        return out;
    }

    /** Drops the lives not seen for {@link #KEEP_MS}. Call holding {@code lock}. */
    static void prune(LinkedHashMap<String, Room> m, long now) {
        java.util.Iterator<Room> it = m.values().iterator();
        while (it.hasNext()) {
            Room r = it.next();
            if (r.seenAt > 0 && now - r.seenAt > KEEP_MS) it.remove();
        }
    }

    // ---------------------------------------------------------------- Browse topics (several searches, one pool)

    /**
     * Lives for a Browse topic, from index {@code from}. The phone opens the topic's search pages one after another
     * (asking each for more a couple of times) and merges every live into the topic's pool, which is kept between
     * calls: a first page (from=0) drops lives older than {@link #KEEP_MS} and goes on with the next searches, and
     * starts the searches over once all have been done. A first page that finds nothing after two searches that loaded
     * stops there. Returns what it has after about 8 s, or at the deadline.
     */
    public List<Room> topic(String id, List<String> sources, int from, int n, long waitMs) {
        enter();
        try { return topicInner(id, sources, from, n, waitMs); } finally { leave(); }
    }

    private List<Room> topicInner(String id, List<String> sources, int from, int n, long waitMs) {
        touch();
        why.set("");
        if (sources.isEmpty()) return new ArrayList<>();
        final String kind = "topic:" + id;
        Pool pool;
        synchronized (lock) {
            pool = pools.get(id);                                       // also marks it the most recently used
            if (pool == null) {
                while (pools.size() >= MAX_POOLS) { String eldest = pools.keySet().iterator().next(); pools.remove(eldest); }
                pool = new Pool();
                pools.put(id, pool);
            }
            if (from == 0) {
                prune(pool.rooms, SystemClock.elapsedRealtime());
                if (pool.next >= sources.size()) pool.next = 0;   // all searched: go round again for new lives
                if (!kind.equals(page)) pool.url = "";             // open a page now (if this topic's page is still up, go on with it)
                pool.okDone = 0;
            } else if (pool.rooms.size() >= from + n) {
                return slice(pool.rooms, from, n);
            }
        }
        int my = jobNow();
        long start = SystemClock.elapsedRealtime(), end = start + waitMs;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            long now = SystemClock.elapsedRealtime();
            String open = null;
            boolean askMore = false, done;
            synchronized (lock) {
                if (job != my) { why.set("taken"); break; }             // another request took the page
                int have = pool.rooms.size();
                if (have >= from + n) break;
                if (have > from && now - start > 8000) break;          // some now beats more later
                if (captcha) break;                                     // TikTok wants a check: the phone says so
                // The page switches on the main thread a moment after load(): give it 3 s before calling it gone.
                boolean lost = !kind.equals(page) && now - pool.loadedAt > 3000;
                boolean loading = state.startsWith("loading");
                boolean failed = state.startsWith("error");
                boolean finished = !loading && now - pool.loadedAt > 6000 && now - Math.max(pool.lastAdd, pool.lastMore) > 4000 && pool.mores >= 2;
                boolean timedOut = now - pool.loadedAt > 18000;
                boolean sourceDone = pool.url.isEmpty() || lost || finished || timedOut || (failed && !pool.url.isEmpty());
                if (sourceDone) {
                    // Only a source that loaded and was asked for more counts toward "this topic's search is empty".
                    if (!pool.url.isEmpty() && finished && !lost && !failed) pool.okDone++;
                    boolean emptyEnough = from == 0 && pool.rooms.isEmpty() && pool.okDone >= 2;
                    if (pool.next >= sources.size() || emptyEnough) {
                        done = true;
                    } else {
                        open = sources.get(pool.next++);
                        pool.url = open;
                        pool.loadedAt = now;
                        pool.lastAdd = now;
                        pool.lastMore = now;
                        pool.mores = 0;
                        done = false;
                    }
                } else {
                    done = false;
                    if (!loading && now - pool.loadedAt > 3000 && now - pool.lastMore > 2500 && pool.mores < 2) {
                        askMore = true;
                        pool.mores++;
                        pool.lastMore = now;
                    }
                }
            }
            if (done) break;                                            // every search done and nothing more to add
            if (open != null) my = loadOwned(kind, open);
            else if (askMore) js("window.__tlMore && window.__tlMore()");
            sleepWait(800);
        }
        synchronized (lock) {
            // Two searches loaded and gave this topic nothing: skip its search for a few minutes (this topic only;
            // a slow page, a failed page or a page another request took never counts).
            if (from == 0 && pool.rooms.isEmpty() && pool.okDone >= 2 && !captcha && job == my) {
                if (!searchDeadUntil.containsKey(id)) Diag.log("TikTok search gave nothing for " + id + ": it uses the LIVE feed for 3 minutes");
                searchDeadUntil.put(id, SystemClock.elapsedRealtime() + SEARCH_DEAD_MS);
            } else if (!pool.rooms.isEmpty()) searchDeadUntil.remove(id);
            return slice(pool.rooms, from, n);
        }
    }

    /** True for a few minutes after TikTok's search gave this topic nothing: it is then matched over the LIVE feed. */
    public boolean searchDead(String id) {
        synchronized (lock) {
            Long t = searchDeadUntil.get(id);
            return t != null && SystemClock.elapsedRealtime() < t;
        }
    }

    /** Where a topic's lives came from on its first page ("search", "live", "live-nomatch"), so later pages follow it. */
    public String topicVia(String id) { synchronized (lock) { String v = topicVia.get(id); return v == null ? "" : v; } }
    public void setTopicVia(String id, String via) { synchronized (lock) { topicVia.put(id, via); } }

    /**
     * Lives from the LIVE feed whose title or name says they belong to the topic (whole words, hashtags, emoji), from
     * index {@code from}. Asks the feed for more (up to {@code waitMs}) when there are too few matches yet.
     */
    public List<Room> topicFromFeed(String id, int from, int n, long waitMs) {
        enter();
        try {
            List<Room> m = matchFeed(id);
            if (m.size() < from + n && waitMs > 0) {
                feedInner(feedSize(), 40, waitMs, true, feedSize() == 0);
                m = matchFeed(id);
            }
            return sub(m, from, n);
        } finally { leave(); }
    }

    /** The kept LIVE feed list from index {@code from} (no topic): a topic none of whose lives match shows these. */
    public List<Room> keptFeed(int from, int n, long waitMs) {
        enter();
        try { return liveOnly(feedInner(from, n, waitMs, true, feedSize() == 0)); } finally { leave(); }
    }

    private List<Room> matchFeed(String id) {
        List<Room> out = new ArrayList<>();
        synchronized (lock) {
            for (Room r : feed.values()) {
                if (r.isLive() && Topics.matchesNorm(id, r.normText(), r.rawText())) out.add(r);
            }
        }
        return out;
    }

    /** Why a topic or the feed came back empty, in words for the tablet's screen. */
    public String whyEmpty(String topicId, int totalSources) {
        if (manualBusy()) return "The phone's TikTok page is open for sign-in: tap Done on the phone.";
        if (captcha) return "TikTok is asking the phone for a check: open TikLive on the phone and pass it.";
        if ("taken".equals(lastWhy())) return "The phone's page was busy with another request: tap ⟳ to ask again.";
        String st = state;
        if (st.startsWith("error")) return "The phone's TikTok page failed to load (" + st.substring(5).trim() + ").";
        if (topicId == null) return "TikTok's LIVE page gave the phone no lives.";
        synchronized (lock) {
            Pool p = pools.get(topicId);
            int done = p == null ? 0 : p.next;
            return "The phone searched " + done + " of " + totalSources + " TikTok pages and found no lives (search may need a login).";
        }
    }

    /** While the helper sleeps: drop lives not seen for 30 minutes from every list (the lists themselves stay). */
    public void pruneAll() {
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            prune(feed, now);
            prune(found, now);
            prune(searchFound, now);
            for (Pool p : pools.values()) prune(p.rooms, now);
        }
    }

    /**
     * Going to sleep: give back what only helps while the tablet browses. The feed keeps its 200 newest lives (so
     * Browse is not empty right after waking), everything else is dropped; the next request fills it again.
     */
    public void sleepTrim() {
        synchronized (lock) {
            found.clear();
            searchFound.clear();
            searchQ = "";
            pools.clear();
            seenUrls.clear();
            snap = null;
            chatLines.clear();
            chatUser = "";
            int extra = feed.size() - 200;
            if (extra > 0) {
                List<Room> l = new ArrayList<>(feed.values());
                Collections.sort(l, (a, b) -> Long.compare(a.seenAt, b.seenAt));   // oldest first
                for (int i = 0; i < extra; i++) feed.remove(l.get(i).key());
            }
        }
    }

    // ---------------------------------------------------------------- live chat (read from the creator's live page)

    /** One chat line read from the page. */
    static final class ChatLine {
        final int seq; final String nick, text;
        ChatLine(int seq, String nick, String text) { this.seq = seq; this.nick = nick; this.text = text; }
    }
    private static final int CHAT_KEEP = 60;
    private final ArrayDeque<ChatLine> chatLines = new ArrayDeque<>();
    private int chatSeq;
    private String chatUser = "";
    /** Changes whenever the chat numbers start over (another creator, a fresh page, a restarted helper). */
    private int chatEpoch = new java.util.Random().nextInt(1 << 30);
    private String chatPage = "";        // what the page said about chat: "found", "none" or "" (not known yet)
    private String sayResult;

    /** What {@link #chat} answers besides the lines. */
    static final class ChatState {
        int seq, epoch;
        boolean open;
        String state = "";      // loading / waiting / none / busy / check / signin
    }

    /**
     * Makes sure the phone's page is on this creator's live page (chat is read from it), then waits up to
     * {@code waitMs} for lines after {@code since}. Never takes the page from a list request that is running, nor from
     * the owner signing in.
     */
    public List<ChatLine> chat(String user, int since, long waitMs, ChatState out) {
        boolean open;
        synchronized (lock) {
            lastUse = SystemClock.elapsedRealtime();      // chat polling keeps the page from idling out
            // Another creator: the old lines go at once (even while the page is busy), and the numbers start over.
            if (!user.equals(chatUser)) { chatLines.clear(); chatUser = user; chatEpoch++; chatPage = ""; }
            open = ("user:" + user).equals(page);
            if (!open && (activeLists > 0 || manualBusy())) {
                out.seq = chatSeq; out.epoch = chatEpoch; out.open = false;
                out.state = manualBusy() ? "signin" : "busy";
                return new ArrayList<>();
            }
            if (!open) { chatLines.clear(); chatEpoch++; chatPage = ""; }   // a fresh page: fresh numbers
        }
        if (!open) loadOwned("user:" + user, "https://www.tiktok.com/@" + Net.enc(user) + "/live");
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            int ep = chatEpoch;
            int from = since;
            // A "since" beyond the newest number belongs to an earlier helper: answer at once (the new epoch tells the
            // tablet to start over) instead of waiting for numbers that will take long to come.
            while (chatSeq == from && ep == chatEpoch && SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                try { lock.wait(Math.max(1, end - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            List<ChatLine> res = new ArrayList<>();
            for (ChatLine l : chatLines) if (l.seq > from) res.add(l);
            out.seq = chatSeq;
            out.epoch = chatEpoch;
            out.open = ("user:" + user).equals(page);
            out.state = !out.open ? "busy" : captcha ? "check" : state.startsWith("loading") ? "loading"
                    : "none".equals(chatPage) && chatLines.isEmpty() ? "none" : "waiting";
            return res;
        }
    }

    /** Opens the creator's live page when needed and waits until it has loaded. False when it did not within {@code waitMs}. */
    public boolean liveReady(String user, long waitMs) {
        chat(user, Integer.MAX_VALUE - 1, 0, new ChatState());
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            while (SystemClock.elapsedRealtime() < end) {
                if (("user:" + user).equals(page) && "ready".equals(state) && LoginGuard.isLivePage(curUrl)) return true;
                try { lock.wait(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            // Only a loaded live page: never a check page or a failed one (typing there would go nowhere).
            return ("user:" + user).equals(page) && "ready".equals(state) && LoginGuard.isLivePage(curUrl);
        }
    }

    /**
     * Types a message into the live page's chat box and sends it (works only when the phone is signed in on its page).
     * Waits up to {@code waitMs} for the page to say what happened: "sent", "typed" (typed, but the box did not
     * empty), "no-box", "not-signed-in", or "unknown" when the page said nothing.
     */
    public String sendChat(String text, long waitMs) {
        synchronized (lock) { sayResult = null; }
        js("window.__tlSay && window.__tlSay(" + JSONObject.quote(text) + ")");
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            while (sayResult == null && SystemClock.elapsedRealtime() < end) {
                try { lock.wait(Math.max(1, end - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            return sayResult == null ? "unknown" : sayResult;
        }
    }

    /** How many lines are held (for /diag). */
    public String chatText() {
        synchronized (lock) { return "chat: " + chatLines.size() + " lines for " + chatUser + " (page says " + (chatPage.isEmpty() ? "?" : chatPage) + "), note: " + lastNote; }
    }

    public String lastNote() { synchronized (lock) { return lastNote; } }

    /** How many lives the topic pools hold (for /diag). */
    public String poolsText() {
        synchronized (lock) {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, Pool> e : pools.entrySet()) {
                b.append(e.getKey()).append(": ").append(e.getValue().rooms.size()).append(" lives, next search ")
                        .append(e.getValue().next).append(", page ").append(shortUrl(e.getValue().url))
                        .append(", via ").append(topicVia.get(e.getKey())).append('\n');
            }
            b.append("search empty for: ").append(searchDeadUntil.keySet()).append(", state ").append(state).append(", check ").append(captcha)
                    .append(", sign-in mode ").append(manualBusy()).append('\n');
            b.append("feed paging: ").append(feedCursor).append(feedHasMore ? "" : " (no more)").append('\n');
            b.append("feed address names: ").append(feedParams);
            return b.toString();
        }
    }

    private void touch() { synchronized (lock) { lastUse = SystemClock.elapsedRealtime(); } }

    private void sleepWait(long ms) {
        synchronized (lock) {
            try { lock.wait(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    /** Page {@code from}..{@code from+n} of a list, copying only that page (not the whole list). */
    private static List<Room> slice(LinkedHashMap<String, Room> m, int from, int n) {
        List<Room> out = new ArrayList<>();
        from = Math.max(0, from);
        if (from >= m.size()) return out;
        int i = 0;
        for (Room r : m.values()) {
            if (i >= from + n) break;
            if (i++ >= from) out.add(r);
        }
        return out;
    }

    static List<Room> sub(List<Room> l, int from, int n) {
        from = Math.max(0, from);
        if (l == null || from >= l.size()) return new ArrayList<>();
        return new ArrayList<>(l.subList(from, Math.min(l.size(), from + n)));
    }

    public String seenText() {
        synchronized (lock) { return String.join("\n", seenUrls); }
    }

    // ---------------------------------------------------------------- called from the page's JavaScript

    /**
     * The page's script talks to these. Only a TikTok page may (the object is there on every page the WebView opens,
     * so a page from anywhere else is ignored). Untrusted input throughout: parsed, cut short, never run.
     */
    final class Js {
        private boolean trusted() { return LoginGuard.trustedHost(curUrl); }

        @JavascriptInterface
        public void rooms(String json, String src) {
            if (!trusted() || json == null) return;
            int added = 0, total;
            try {
                JSONArray a = new JSONArray(json);
                synchronized (lock) {
                    long now = SystemClock.elapsedRealtime();
                    Pool pool = page.startsWith("topic:") ? pools.get(page.substring(6)) : null;
                    boolean toFeed = "live".equals(page) && (src == null || !src.contains("search"));
                    LinkedHashMap<String, Room> target = pool != null ? pool.rooms : toFeed ? feed
                            : page.startsWith("search:") ? searchFound : found;
                    for (int i = 0; i < a.length(); i++) {
                        Room r = Room.parseAny(a.optJSONObject(i));
                        if (r == null) continue;
                        if (r.status == 4) { target.remove(r.key()); continue; }   // ended: out of the list now
                        if (!r.isLive()) continue;              // the tablet could not show it either (one rule: Room.isLive)
                        r.seenAt = now;
                        Room old = target.get(r.key());
                        if (old == null) {
                            if (target.size() >= MAX_LIST) continue;
                            target.put(r.key(), r);
                            added++;
                        } else if (r.hasStreams() || !old.hasStreams()) target.put(r.key(), merge(old, r));
                        else { old.seenAt = now; if (r.viewers >= 0) old.viewers = r.viewers; if (old.cover.isEmpty()) old.cover = r.cover; }   // keep its streams, take the new count
                    }
                    if (pool != null && added > 0) pool.lastAdd = now;
                    total = target.size();
                    lock.notifyAll();
                }
                if (added > 0) Diag.log("+" + added + " lives from " + shortUrl(src) + " (" + total + " in list)");
            } catch (Exception e) {
                Diag.log("could not read rooms from " + shortUrl(src) + ": " + e);
            }
        }

        @JavascriptInterface
        public void seen(String url) {
            if (!trusted() || url == null) return;
            List<String> newNames = null;
            synchronized (lock) {
                seenUrls.addLast(shortUrl(url));
                while (seenUrls.size() > 40) seenUrls.removeFirst();
                // Only TikTok's LIVE feed itself is replayed for more, and only from the LIVE page.
                if (url.contains("/webcast/feed") && "live".equals(page)) {
                    lastFeedUrl = absolute(url);
                    for (String k : paramNames(url)) {
                        if (feedParams.size() < 80 && feedParams.add(k)) { if (newNames == null) newNames = new ArrayList<>(); newNames.add(k); }
                    }
                }
            }
            if (newNames != null) Diag.log("feed address names: " + newNames);
        }

        /** Paging values from a LIVE feed answer (bridge.js feedPage). */
        @JavascriptInterface
        public void page(String url, String json) {
            if (!trusted() || json == null) return;
            try {
                JSONObject o = new JSONObject(json);
                synchronized (lock) {
                    if (!"live".equals(page)) return;
                    lastFeedUrl = absolute(url);
                    feedCursor.clear();
                    java.util.Iterator<String> it = o.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        Object v = o.opt(k);
                        if ("has_more".equals(k)) {
                            feedHasMore = !(Boolean.FALSE.equals(v) || "false".equals(String.valueOf(v)) || "0".equals(String.valueOf(v)));
                        } else if (v != null && v != JSONObject.NULL) {
                            feedCursor.put(k, String.valueOf(v));
                        }
                    }
                }
            } catch (Exception e) {
                Diag.log("could not read feed paging: " + e);
            }
        }

        /** A short finding from the page, logged when it changes (for example whether a live page shows chat). */
        @JavascriptInterface
        public void note(String text) {
            if (!trusted()) return;
            String t = text == null ? "" : (text.length() > 200 ? text.substring(0, 200) : text);
            synchronized (lock) {
                if (t.equals(lastNote)) return;
                lastNote = t;
            }
            Diag.log("page: " + t);
        }

        /** Whether the live page shows chat lines: "found" or "none" (bridge.js chatStart). */
        @JavascriptInterface
        public void chatState(String s) {
            if (!trusted()) return;
            synchronized (lock) { chatPage = "found".equals(s) ? "found" : "none".equals(s) ? "none" : chatPage; lock.notifyAll(); }
        }

        /** What happened to a message the page was asked to send (bridge.js __tlSay). */
        @JavascriptInterface
        public void sayResult(String s) {
            if (!trusted()) return;
            String r = s == null ? "unknown" : s.length() > 20 ? s.substring(0, 20) : s;
            synchronized (lock) { sayResult = r; lock.notifyAll(); }
            Diag.log("chat send: " + r);
        }

        @JavascriptInterface
        public void state(String s, String url) {
            if (!trusted()) return;
            boolean cap = "captcha".equals(s);
            if (cap != captcha) Diag.log(cap ? "TikTok is showing a check on " + shortUrl(url) : "page ok: " + shortUrl(url));
            captcha = cap;
            synchronized (lock) {
                if (state.startsWith("loading")) state = cap ? "check" : "ready";
                else if (cap) state = "check";
                else if ("check".equals(state)) state = "ready";
                lock.notifyAll();
            }
        }

        /** One chat line the page shows. Untrusted text: cut short, never used as anything but text. */
        @JavascriptInterface
        public void chat(String nick, String text) {
            if (!trusted() || text == null) return;
            text = text.trim();
            if (text.isEmpty()) return;
            nick = nick == null ? "" : nick.trim();
            if (nick.length() > 30) nick = nick.substring(0, 30);
            if (text.length() > 200) text = text.substring(0, 200);
            synchronized (lock) {
                for (ChatLine l : chatLines) if (l.nick.equals(nick) && l.text.equals(text)) { if (chatSeq - l.seq < 40) return; }
                chatLines.addLast(new ChatLine(++chatSeq, nick, text));
                while (chatLines.size() > CHAT_KEEP) chatLines.removeFirst();
                chatPage = "found";
                lock.notifyAll();
            }
        }

        @JavascriptInterface
        public void reply(String id, int status, String body) {
            if (status != 200) Diag.log("feed repeat answered " + status);
        }
    }

    /** A newer copy of a room: what it lacks (names, title, count, streams, cover) comes from the older one. */
    static Room merge(Room old, Room fresh) {
        if (fresh.user.isEmpty()) fresh.user = old.user;
        if (fresh.nick.isEmpty()) fresh.nick = old.nick;
        if (fresh.title.isEmpty()) fresh.title = old.title;
        if (fresh.viewers < 0) fresh.viewers = old.viewers;
        if (fresh.cover.isEmpty()) fresh.cover = old.cover;
        if (fresh.gender == 0) fresh.gender = old.gender;
        if (!fresh.hasStreams()) fresh.streams.addAll(old.streams);
        return fresh;
    }

    private static String absolute(String u) {
        if (u.startsWith("//")) return "https:" + u;
        if (u.startsWith("/")) return "https://www.tiktok.com" + u;
        return u;
    }

    static String shortUrl(String u) {
        if (u == null) return "";
        int q = u.indexOf('?');
        return q > 0 ? u.substring(0, q) : (u.length() > 120 ? u.substring(0, 120) : u);
    }
}
