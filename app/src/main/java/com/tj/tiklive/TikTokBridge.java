package com.tj.tiklive;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phone only. A hidden, logged-out WebView on tiktok.com that collects LIVE rooms (with their stream addresses) from
 * the pages TikTok itself serves: the LIVE feed (tiktok.com/live), LIVE search (tiktok.com/search/live) and one
 * creator's live page. TikTok signs its own feed and search requests in its page code, which is why this runs in a
 * real browser engine on the phone rather than as plain requests on the tablet. Video and pictures are blocked here:
 * the phone never plays anything, it only reads the room lists.
 */
public final class TikTokBridge {
    public static final String LIVE_URL = "https://www.tiktok.com/live";
    private static final long IDLE_MS = 5 * 60 * 1000L;
    /** Kept lists (Browse) drop a live the helper has not seen for this long: most of them have ended by then. */
    static final long KEEP_MS = 30 * 60 * 1000L;
    /** No list grows past this many lives (memory on the phone, and the tablet's grid). */
    static final int MAX_LIST = 1500;

    private static TikTokBridge instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private String script = "";
    private boolean docStart;

    private final Object lock = new Object();
    private final LinkedHashMap<String, Room> feed = new LinkedHashMap<>();
    private final LinkedHashMap<String, Room> found = new LinkedHashMap<>();  // search and profile pages
    private String page = "";          // what is loaded: "live", "search:<q>", "user:<name>" or ""
    private String query = "";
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
    private volatile long searchDeadUntil;   // TikTok's search gave nothing a moment ago: topics use the LIVE feed

    /** One Browse topic's pool: the lives found by its searches so far, and which search comes next. */
    private static final class Pool {
        final LinkedHashMap<String, Room> rooms = new LinkedHashMap<>();
        int next;                 // index of the next source page to open
        String url = "";          // the source page open now ("" = none yet)
        long loadedAt, lastAdd, lastMore;
        int mores;                // times this source page was asked for more
    }
    private final LinkedHashMap<String, Pool> pools = new LinkedHashMap<>();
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

    // ---------------------------------------------------------------- the WebView (main thread only)

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void ensureWeb() {
        if (web != null) return;
        web = new WebView(app);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(Net.UA);
        s.setBlockNetworkImage(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new Js(), "TLBridge");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, script, Collections.singleton("https://www.tiktok.com"));
            docStart = true;
        }
        Diag.log("helper browser ready (start script " + (docStart ? "on" : "off") + ")");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView v, String url, Bitmap icon) {
                if (!docStart) v.evaluateJavascript(script, null);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!docStart) v.evaluateJavascript(script, null);
                v.evaluateJavascript("window.__tlScanPage && window.__tlScanPage()", null);
                // Some pages fill in later; look again.
                main.postDelayed(() -> {
                    if (web != null) web.evaluateJavascript("window.__tlScanPage && window.__tlScanPage()", null);
                    synchronized (lock) { if (state.startsWith("loading")) state = "ready"; lock.notifyAll(); }
                }, 3000);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (!req.isForMainFrame()) return;
                String why = String.valueOf(err.getDescription());
                Diag.log("helper page failed: " + err.getErrorCode() + " " + why);
                synchronized (lock) { if (state.startsWith("loading")) state = "error " + why; lock.notifyAll(); }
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

    static boolean isMedia(String u) {
        String l = u.toLowerCase();
        int q = l.indexOf('?');
        String path = q >= 0 ? l.substring(0, q) : l;
        return path.endsWith(".flv") || path.endsWith(".m3u8") || path.endsWith(".ts") || path.endsWith(".m4s")
                || path.endsWith(".mp4") || l.startsWith("https://pull-") || l.startsWith("http://pull-")
                || l.contains("/stage/stream-");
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
            Diag.log("helper opens " + url);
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

    private boolean stale(int my) { synchronized (lock) { return job != my; } }
    private int jobNow() { synchronized (lock) { return job; } }
    private void enter() { synchronized (lock) { activeLists++; } }
    private void leave() { synchronized (lock) { activeLists--; lock.notifyAll(); } }

    private void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else main.post(r);
    }

    private void js(String code) {
        runOnMain(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    /** For the phone screen: make sure a page is open, then (re)load the LIVE page when asked. */
    public void showLive(boolean reload) {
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

    /** For the phone screen: opens TikTok's sign-in page, so the owner can sign in by hand (the tablet never does). */
    public void openLogin() {
        touch();
        loadOwned("login", "https://www.tiktok.com/login");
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
        });
    }

    // ---------------------------------------------------------------- what the helper serves (worker threads)

    /** Rooms from the LIVE feed, from index {@code from}; asks the page for more when there are not enough. */
    public List<Room> feed(int from, int n, long waitMs) { return feed(from, n, waitMs, false); }

    /**
     * {@code keep} (Browse): a first page keeps the lives found in the last {@link #KEEP_MS} and opens the LIVE page
     * again to add new ones, so reloading Browse grows the list instead of starting from nothing.
     */
    public List<Room> feed(int from, int n, long waitMs, boolean keep) {
        enter();
        try { return feedInner(from, n, waitMs, keep); } finally { leave(); }
    }

    private List<Room> feedInner(int from, int n, long waitMs, boolean keep) {
        touch();
        boolean onPage;
        synchronized (lock) {
            // from=0 is the tablet starting a new browsing session: forget the lives seen earlier (many have ended)
            // and open the LIVE page again, so the list is today's and does not grow for as long as the helper runs.
            if (from == 0) {
                if (keep) prune(feed, SystemClock.elapsedRealtime());
                else feed.clear();
                page = "";
                feedCursor.clear();
                feedHasMore = true;
                lastReplay = "";
            }
            onPage = "live".equals(page);
        }
        int my = onPage ? jobNow() : loadOwned("live", LIVE_URL);
        long start = SystemClock.elapsedRealtime(), end = start + waitMs, lastAsk = 0;
        int asked = 0;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            long now = SystemClock.elapsedRealtime();
            boolean ready;
            synchronized (lock) {
                if (job != my) break;                                   // another request took the page
                if (feed.size() >= from + n) break;
                if (feed.size() > from && now - start > 6000) break;   // some now beats more later
                ready = "live".equals(page) && !state.startsWith("loading");
            }
            if (ready && asked < 8 && now - lastAsk > 2000) { more(); asked++; lastAsk = now; }
            sleepWait(1000);
        }
        synchronized (lock) { return slice(feed, from, n); }
    }

    public List<Room> search(String q, int from, int n, long waitMs) {
        enter();
        try { return searchInner(q, from, n, waitMs); } finally { leave(); }
    }

    private List<Room> searchInner(String q, int from, int n, long waitMs) {
        touch();
        boolean fresh;
        synchronized (lock) {
            // A first page (from=0) is a new search: load it again so the rooms are current, not last time's.
            fresh = from == 0 || !q.equals(query) || !("search:" + q).equals(page);
            if (fresh) { found.clear(); query = q; }
        }
        int my = fresh ? loadOwned("search:" + q, "https://www.tiktok.com/search/live?q=" + Net.enc(q)) : jobNow();
        long start = SystemClock.elapsedRealtime(), end = start + waitMs;
        boolean asked = false;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            synchronized (lock) { if (job != my || found.size() >= from + n) break; }
            if (!fresh && !asked) { js("window.__tlMore && window.__tlMore()"); asked = true; }
            sleepWait(1000);
            synchronized (lock) { if (found.size() > from && SystemClock.elapsedRealtime() - start > 6000) break; }   // some now beats more later (as feed())
        }
        synchronized (lock) { return slice(found, from, n); }
    }

    /** One creator's live, read from their tiktok.com/@name/live page. Null when the page shows none. */
    public Room profile(String user, long waitMs) {
        enter();
        try { return profileInner(user, waitMs); } finally { leave(); }
    }

    private Room profileInner(String user, long waitMs) {
        touch();
        synchronized (lock) { found.clear(); query = ""; }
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

    /**
     * The LIVE feed address for the next page: TikTok's last feed address without its signature (the page signs the
     * repeat itself), with the paging values from TikTok's last feed answer put in. A value the answer calls
     * {@code next_cursor}/{@code next_offset} goes into the address as {@code cursor}/{@code offset}.
     */
    static String nextFeedUrl(String last, java.util.Map<String, String> cursor) {
        String u = last.replaceAll("([?&])(X-Bogus|X-Gnarly|_signature|msToken)=[^&]*", "$1").replaceAll("&&+", "&");
        if (u.endsWith("&")) u = u.substring(0, u.length() - 1);
        u = u.replace("?&", "?");
        for (java.util.Map.Entry<String, String> e : cursor.entrySet()) {
            String k = e.getKey();
            if ("min_time".equals(k)) continue;          // the newest end of the page: not where the next one starts
            if ("next_cursor".equals(k)) k = "cursor";
            else if ("next_offset".equals(k)) k = "offset";
            if (cursor.containsKey(k) && !k.equals(e.getKey())) continue;   // both given: the plain name wins
            String v = Net.enc(e.getValue());
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("([?&])" + java.util.regex.Pattern.quote(k) + "=[^&]*").matcher(u);
            if (m.find()) u = u.substring(0, m.start()) + m.group(1) + k + "=" + v + u.substring(m.end());
            else u += (u.indexOf('?') >= 0 ? "&" : "?") + k + "=" + v;
        }
        return u;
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
     * starts the searches over once all have been done. Returns what it has after about 8 s, or at the deadline.
     */
    public List<Room> topic(String id, List<String> sources, int from, int n, long waitMs) {
        enter();
        try { return topicInner(id, sources, from, n, waitMs); } finally { leave(); }
    }

    private List<Room> topicInner(String id, List<String> sources, int from, int n, long waitMs) {
        touch();
        if (sources.isEmpty()) return new ArrayList<>();
        final String kind = "topic:" + id;
        Pool pool;
        synchronized (lock) {
            pool = pools.get(id);
            if (pool == null) {
                if (pools.size() >= 8) { String eldest = pools.keySet().iterator().next(); pools.remove(eldest); }   // typed topics: keep few
                pool = new Pool();
                pools.put(id, pool);
            }
            if (from == 0) {
                prune(pool.rooms, SystemClock.elapsedRealtime());
                if (pool.next >= sources.size()) pool.next = 0;   // all searched: go round again for new lives
                if (!kind.equals(page)) pool.url = "";             // open a page now (if this topic's page is still up, go on with it)
            }
        }
        int my = jobNow();
        long start = SystemClock.elapsedRealtime(), end = start + waitMs;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            long now = SystemClock.elapsedRealtime();
            String open = null;
            boolean askMore = false, done;
            synchronized (lock) {
                if (job != my) break;                                   // another request took the page
                int have = pool.rooms.size();
                if (have >= from + n) break;
                if (have > from && now - start > 8000) break;          // some now beats more later
                if (captcha) break;                                     // TikTok wants a check: the phone says so
                // The page switches on the main thread a moment after load(): give it 3 s before calling it gone.
                boolean lost = !kind.equals(page) && now - pool.loadedAt > 3000;
                boolean loading = state.startsWith("loading");
                boolean sourceDone = pool.url.isEmpty() || lost
                        || (!loading && now - pool.loadedAt > 6000 && now - Math.max(pool.lastAdd, pool.lastMore) > 4000 && pool.mores >= 2)
                        || now - pool.loadedAt > 18000;
                if (sourceDone) {
                    if (pool.next >= sources.size()) {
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
            // A first page that found nothing after at least two searches: TikTok's search gives this page nothing
            // (signed out). Topics use the LIVE feed for a few minutes instead of waiting through the searches again.
            if (from == 0 && sources.size() >= 3 && pool.rooms.isEmpty() && pool.next >= 2 && !captcha && job == my) {
                if (searchDeadUntil == 0) Diag.log("TikTok search gave nothing for " + id + ": topics use the LIVE feed for now");
                searchDeadUntil = SystemClock.elapsedRealtime() + 5 * 60 * 1000L;
            } else if (!pool.rooms.isEmpty()) searchDeadUntil = 0;
            return slice(pool.rooms, from, n);
        }
    }

    /** True for a few minutes after TikTok's search gave nothing: topics are then matched over the LIVE feed. */
    public boolean searchDead() { return SystemClock.elapsedRealtime() < searchDeadUntil; }

    /**
     * Lives from the LIVE feed whose title or name says they belong to the topic (whole words), from index
     * {@code from}. Asks the feed for more (up to {@code waitMs}) when there are too few matches yet.
     */
    public List<Room> topicFromFeed(String id, int from, int n, long waitMs) {
        enter();
        try {
            List<Room> m = matchFeed(id);
            if (m.size() < from + n && waitMs > 0) {
                feedInner(feedSize(), 40, waitMs, true);
                m = matchFeed(id);
            }
            from = Math.max(0, from);
            if (from >= m.size()) return new ArrayList<>();
            return new ArrayList<>(m.subList(from, Math.min(m.size(), from + n)));
        } finally { leave(); }
    }

    private List<Room> matchFeed(String id) {
        List<Room> out = new ArrayList<>();
        synchronized (lock) {
            for (Room r : feed.values()) {
                if (r.isLive() && Topics.matches(id, r.title + " " + r.nick + " " + r.user)) out.add(r);
            }
        }
        return out;
    }

    /** Why a topic or the feed came back empty, in words for the tablet's screen. */
    public String whyEmpty(String topicId, int totalSources) {
        if (captcha) return "TikTok is asking the phone for a check: open TikLive on the phone and pass it.";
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
            for (Pool p : pools.values()) prune(p.rooms, now);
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

    /**
     * Makes sure the phone's page is on this creator's live page (chat is read from it), then waits up to
     * {@code waitMs} for lines after {@code since}. Never takes the page from a list request that is running.
     * Returns the lines and, in {@code out[0]}, the newest number (and {@code out[1]} = 1 when the page is open).
     */
    public List<ChatLine> chat(String user, int since, long waitMs, int[] out) {
        boolean open;
        synchronized (lock) {
            lastUse = SystemClock.elapsedRealtime();      // chat polling keeps the page from idling out
            open = ("user:" + user).equals(page);
            if (!open && activeLists == 0) {
                if (!user.equals(chatUser)) { chatLines.clear(); chatUser = user; }
            } else if (!open) {
                out[0] = chatSeq; out[1] = 0;
                return new ArrayList<>();
            }
        }
        if (!open) loadOwned("user:" + user, "https://www.tiktok.com/@" + Net.enc(user) + "/live");
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            while (chatSeq <= since && SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                try { lock.wait(Math.max(1, end - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            List<ChatLine> res = new ArrayList<>();
            for (ChatLine l : chatLines) if (l.seq > since) res.add(l);
            out[0] = chatSeq; out[1] = ("user:" + user).equals(page) ? 1 : 0;
            return res;
        }
    }

    /** Opens the creator's live page when needed and waits until it has loaded. False when it did not within {@code waitMs}. */
    public boolean liveReady(String user, long waitMs) {
        chat(user, Integer.MAX_VALUE - 1, 0, new int[2]);
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            while (SystemClock.elapsedRealtime() < end) {
                if (("user:" + user).equals(page) && "ready".equals(state)) return true;
                try { lock.wait(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            return ("user:" + user).equals(page) && !state.startsWith("loading");
        }
    }

    /** Types a message into the live page's chat box and sends it (works only when the phone is signed in on its page). */
    public void sendChat(String text) {
        js("window.__tlSay && window.__tlSay(" + JSONObject.quote(text) + ")");
    }

    /** How many lines are held (for /diag). */
    public String chatText() {
        synchronized (lock) { return "chat: " + chatLines.size() + " lines for " + chatUser + ", note: " + lastNote; }
    }

    public String lastNote() { synchronized (lock) { return lastNote; } }

    /** How many lives the topic pools hold (for /diag). */
    public String poolsText() {
        synchronized (lock) {
            StringBuilder b = new StringBuilder();
            for (java.util.Map.Entry<String, Pool> e : pools.entrySet()) {
                b.append(e.getKey()).append(": ").append(e.getValue().rooms.size()).append(" lives, next search ")
                        .append(e.getValue().next).append(", page ").append(e.getValue().url).append('\n');
            }
            b.append("search dead: ").append(searchDead()).append(", state ").append(state).append(", check ").append(captcha).append('\n');
            b.append("feed paging: ").append(feedCursor).append(feedHasMore ? "" : " (no more)");
            return b.toString();
        }
    }

    private void touch() { synchronized (lock) { lastUse = SystemClock.elapsedRealtime(); } }

    private void sleepWait(long ms) {
        synchronized (lock) {
            try { lock.wait(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    private static List<Room> slice(LinkedHashMap<String, Room> m, int from, int n) {
        List<Room> all = new ArrayList<>(m.values());
        from = Math.max(0, from);
        if (from >= all.size()) return new ArrayList<>();
        return new ArrayList<>(all.subList(from, Math.min(all.size(), from + n)));
    }

    public String seenText() {
        synchronized (lock) { return String.join("\n", seenUrls); }
    }

    // ---------------------------------------------------------------- called from the page's JavaScript

    final class Js {
        @JavascriptInterface
        public void rooms(String json, String src) {
            int added = 0, total;
            try {
                JSONArray a = new JSONArray(json);
                synchronized (lock) {
                    long now = SystemClock.elapsedRealtime();
                    Pool pool = page.startsWith("topic:") ? pools.get(page.substring(6)) : null;
                    boolean toFeed = "live".equals(page) && !src.contains("search");
                    LinkedHashMap<String, Room> target = pool != null ? pool.rooms : toFeed ? feed : found;
                    for (int i = 0; i < a.length(); i++) {
                        Room r = Room.parseAny(a.optJSONObject(i));
                        if (r == null || r.status == 4) continue;
                        r.seenAt = now;
                        Room old = target.get(r.key());
                        if (old == null) {
                            if (target.size() >= MAX_LIST) continue;
                            target.put(r.key(), r);
                            added++;
                        } else if (r.hasStreams() || !old.hasStreams()) target.put(r.key(), merge(old, r));
                        else { old.seenAt = now; if (r.viewers >= 0) old.viewers = r.viewers; }   // keep its streams, take the new count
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
            synchronized (lock) {
                seenUrls.addLast(shortUrl(url));
                while (seenUrls.size() > 40) seenUrls.removeFirst();
                if (url.contains("/webcast/feed") || (url.contains("feed") && url.contains("webcast"))) lastFeedUrl = absolute(url);
            }
        }

        /** Paging values from a LIVE feed answer (bridge.js feedPage). */
        @JavascriptInterface
        public void page(String url, String json) {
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
            String t = text == null ? "" : (text.length() > 200 ? text.substring(0, 200) : text);
            synchronized (lock) {
                if (t.equals(lastNote)) return;
                lastNote = t;
            }
            Diag.log("page: " + t);
        }

        @JavascriptInterface
        public void state(String s, String url) {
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
            if (text == null) return;
            text = text.trim();
            if (text.isEmpty()) return;
            nick = nick == null ? "" : nick.trim();
            if (nick.length() > 30) nick = nick.substring(0, 30);
            if (text.length() > 200) text = text.substring(0, 200);
            synchronized (lock) {
                for (ChatLine l : chatLines) if (l.nick.equals(nick) && l.text.equals(text)) { if (chatSeq - l.seq < 40) return; }
                chatLines.addLast(new ChatLine(++chatSeq, nick, text));
                while (chatLines.size() > CHAT_KEEP) chatLines.removeFirst();
                lock.notifyAll();
            }
        }

        @JavascriptInterface
        public void reply(String id, int status, String body) {
            if (status != 200) Diag.log("feed repeat answered " + status);
        }
    }

    private static Room merge(Room old, Room fresh) {
        if (fresh.user.isEmpty()) fresh.user = old.user;
        if (fresh.nick.isEmpty()) fresh.nick = old.nick;
        if (fresh.title.isEmpty()) fresh.title = old.title;
        if (fresh.viewers < 0) fresh.viewers = old.viewers;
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
