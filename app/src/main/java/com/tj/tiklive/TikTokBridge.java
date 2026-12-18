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
    public List<Room> feed(int from, int n, long waitMs) {
        touch();
        boolean onPage;
        synchronized (lock) {
            // from=0 is the tablet starting a new browsing session: forget the lives seen earlier (many have ended)
            // and open the LIVE page again, so the list is today's and does not grow for as long as the helper runs.
            if (from == 0) { feed.clear(); page = ""; }
            onPage = "live".equals(page);
        }
        if (!onPage) load("live", LIVE_URL);
        long start = SystemClock.elapsedRealtime(), end = start + waitMs, lastAsk = 0;
        int asked = 0;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            long now = SystemClock.elapsedRealtime();
            boolean ready;
            synchronized (lock) {
                if (feed.size() >= from + n) break;
                if (feed.size() > from && now - start > 6000) break;   // some now beats more later
                ready = "live".equals(page) && !state.startsWith("loading");
            }
            if (ready && asked < 4 && now - lastAsk > 2500) { more(); asked++; lastAsk = now; }
            sleepWait(1000);
        }
        synchronized (lock) { return slice(feed, from, n); }
    }

    public List<Room> search(String q, int from, int n, long waitMs) {
        touch();
        boolean fresh;
        synchronized (lock) {
            // A first page (from=0) is a new search: load it again so the rooms are current, not last time's.
            fresh = from == 0 || !q.equals(query) || !("search:" + q).equals(page);
            if (fresh) { found.clear(); query = q; }
        }
        if (fresh) load("search:" + q, "https://www.tiktok.com/search/live?q=" + Net.enc(q));
        long start = SystemClock.elapsedRealtime(), end = start + waitMs;
        boolean asked = false;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            synchronized (lock) { if (found.size() >= from + n) break; }
            if (!fresh && !asked) { js("window.__tlMore && window.__tlMore()"); asked = true; }
            sleepWait(1000);
            synchronized (lock) { if (found.size() > from && SystemClock.elapsedRealtime() - start > 6000) break; }   // some now beats more later (as feed())
        }
        synchronized (lock) { return slice(found, from, n); }
    }

    /** One creator's live, read from their tiktok.com/@name/live page. Null when the page shows none. */
    public Room profile(String user, long waitMs) {
        touch();
        synchronized (lock) { found.clear(); query = ""; }
        load("user:" + user, "https://www.tiktok.com/@" + Net.enc(user) + "/live");
        long end = SystemClock.elapsedRealtime() + waitMs;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            synchronized (lock) {
                for (Room r : found.values()) if (r.user.equalsIgnoreCase(user)) return r;
            }
            sleepWait(800);
        }
        return null;
    }

    private void more() {
        js("window.__tlMore && window.__tlMore()");
        String url;
        synchronized (lock) { url = lastFeedUrl; }
        if (!url.isEmpty()) {
            String clean = url.replaceAll("([?&])(X-Bogus|X-Gnarly|_signature|msToken)=[^&]*", "$1").replaceAll("&&+", "&");
            String id = Integer.toString(ids.incrementAndGet());
            js("window.__tlGet && window.__tlGet(" + JSONObject.quote(id) + "," + JSONObject.quote(clean) + ")");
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
                    boolean toFeed = "live".equals(page) && !src.contains("search");
                    LinkedHashMap<String, Room> target = toFeed ? feed : found;
                    for (int i = 0; i < a.length(); i++) {
                        Room r = Room.parseAny(a.optJSONObject(i));
                        if (r == null || r.status == 4) continue;
                        Room old = target.get(r.key());
                        if (old == null) { target.put(r.key(), r); added++; }
                        else if (r.hasStreams() || !old.hasStreams()) target.put(r.key(), merge(old, r));
                    }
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
