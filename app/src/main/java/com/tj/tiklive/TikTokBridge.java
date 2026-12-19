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

import androidx.webkit.WebSettingsCompat;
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
    /** TikTok's sign-in chooser (Google, QR code, phone / email / username, ...). */
    static final String LOGIN_URL = "https://www.tiktok.com/login";
    /** TikTok's "scan with the TikTok app" sign-in page (its QR code is shown on the tablet). */
    static final String QR_URL = "https://www.tiktok.com/login/qrcode";
    /** A phone browser's name for the sign-in page only (TikTok's phone sign-in page is simpler and has the email form). */
    static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final long IDLE_MS = 5 * 60 * 1000L;
    /** Kept lists (Browse) drop a live the helper has not seen for this long: most of them have ended by then. */
    static final long KEEP_MS = 30 * 60 * 1000L;
    /** No list grows past this many lives (memory on the phone, and the tablet's grid); a full list drops its oldest. */
    static final int MAX_LIST = 1500;
    /**
     * The LIVE feed's kept list (Browse "All") may hold more: each live keeps only 4 streams now (Room.trimStreams),
     * about 8 KB a live with its addresses, so 4000 lives are about 32 MB of the phone's heap (its limit is 256 MB or
     * more on the A15). The tablet only ever gets pages of 40.
     */
    static final int MAX_FEED = 4000;
    /** After TikTok refused a feed repeat (403/429), the phone does not ask it for more for this long. */
    static final long FEED_REFUSED_MS = 10 * 60_000L;
    private volatile long feedRefusedUntil;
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
    private final HashSet<String> srcLogged = new HashSet<>();   // the sources that gave rooms on the page open now (logged once)

    /** One Browse topic's pool: the lives found by its searches so far, and which search comes next. */
    private static final class Pool {
        final LinkedHashMap<String, Room> rooms = new LinkedHashMap<>();
        int next;                 // index of the next source page to open
        String url = "";          // the source page open now ("" = none yet)
        long loadedAt, lastAdd, lastMore;
        int mores;                // times this source page was asked for more
        int okDone;               // sources of this round that loaded and were finished with (not lost, not timed out)
        List<Room> snap;          // the sorted list handed out page by page (stable paging, as Browse "All")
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
        s.setSupportMultipleWindows(false);           // windows only in sign-in mode (signInSettings)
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
                // Only while the owner signs in by hand ("Continue with Google" opens a window): a window of its own
                // over the sign-in page, without the helper's bridge. Never for the hidden page.
                return manualBusy() && openPopup(v, m);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String u = req.getUrl().toString();
                if (LoginGuard.isBlockedProvider(u, manualBusy())) {
                    Diag.log("sign-in page of " + LoginGuard.host(u) + " not opened (not in sign-in mode)");
                    setNote(LoginGuard.BLOCKED_NOTE);
                    signNote = LoginGuard.BLOCKED_NOTE;
                    return true;
                }
                if (LoginGuard.isProviderRefusal(u)) refused(u);
                if (LoginGuard.isAppScheme(u)) {
                    Diag.log("app link not opened: " + u.substring(0, Math.min(40, u.length())));
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap icon) {
                curUrl = url == null ? "" : url;
                if (manualBusy()) Diag.log("sign-in page: " + LoginGuard.host(curUrl) + shortPath(curUrl));
                if (LoginGuard.isProviderRefusal(curUrl)) refused(curUrl);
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
                if (req.isForMainFrame() && LoginGuard.isBlockedProvider(u, manualBusy())) {
                    // A navigation that slipped past shouldOverrideUrlLoading (a form post, a script): say why instead.
                    byte[] b = LoginGuard.blockedPageHtml().getBytes(StandardCharsets.UTF_8);
                    return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(b));
                }
                if (isMedia(u) && SystemClock.elapsedRealtime() >= mediaOkUntil) {
                    mediaBlocked.incrementAndGet();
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

    // ---------------------------------------------------------------- sign-in windows (sign-in mode only)

    private final List<WebView> popups = new ArrayList<>();
    private java.util.Set<String> savedAllowList;   // the X-Requested-With setting before sign-in mode (put back after)

    /** A provider refused the page: say so on the phone (once per page) with what to do instead. */
    private void refused(String url) {
        Diag.log("sign-in refused by " + LoginGuard.host(url) + " (embedded page)");
        setNote(LoginGuard.REFUSED_NOTE);
        signNote = LoginGuard.REFUSED_NOTE;
    }

    /** What the phone screen says under the sign-in button (a block, a refusal), "" when nothing to say. */
    private volatile String signNote = "";
    public String signNote() { return signNote; }

    private static String shortPath(String u) {
        try { String p = new java.net.URI(u).getPath(); return p == null ? "" : p.length() > 40 ? p.substring(0, 40) : p; }
        catch (Exception e) { return ""; }
    }

    /** Main thread: a sign-in window ("Continue with Google") over the sign-in page. False when it cannot be shown. */
    @SuppressLint("SetJavaScriptEnabled")
    private boolean openPopup(WebView parentView, Message m) {
        if (!(parentView.getParent() instanceof ViewGroup) || popups.size() >= 3) return false;
        final WebView pop = new WebView(parentView.getContext());
        WebSettings s = pop.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(MOBILE_UA);
        s.setSupportMultipleWindows(false);
        noRequestedWith(s);
        CookieManager.getInstance().setAcceptThirdPartyCookies(pop, true);
        pop.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String u = req.getUrl().toString();
                if (LoginGuard.isAppScheme(u)) return true;
                if (LoginGuard.isBlockedProvider(u, manualBusy())) { setNote(LoginGuard.BLOCKED_NOTE); return true; }
                return false;
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
                Diag.log("sign-in window: " + LoginGuard.host(url) + shortPath(url));
                if (LoginGuard.isProviderRefusal(url)) refused(url);
            }
        });
        pop.setWebChromeClient(new WebChromeClient() {
            @Override public void onCloseWindow(WebView w) { closePopup(w); }
        });
        ((ViewGroup) parentView.getParent()).addView(pop, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        popups.add(pop);
        WebView.WebViewTransport t = (WebView.WebViewTransport) m.obj;
        t.setWebView(pop);
        m.sendToTarget();
        Diag.log("sign-in window opened");
        return true;
    }

    private void closePopup(WebView w) {
        if (w == null || !popups.remove(w)) return;
        ViewGroup p = (ViewGroup) w.getParent();
        if (p != null) p.removeView(w);
        w.destroy();
        Diag.log("sign-in window closed");
    }

    private void closePopups() {
        runOnMain(() -> { for (WebView w : new ArrayList<>(popups)) closePopup(w); });
    }

    /** No "X-Requested-With: com.tj.tiklive" header (some sign-in pages refuse app pages by it), where supported. */
    private static void noRequestedWith(WebSettings s) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
            }
        } catch (Throwable ignored) { }
    }

    /** Main thread: the page's settings for sign-in mode (on) or for the helper (off). */
    private void signInSettings(boolean on) { signInSettings(on, true); }

    /** {@code phoneLayout}: the phone browser's name (the email form); false keeps the desktop name (the QR page). */
    private void signInSettings(boolean on, boolean phoneLayout) {
        if (web == null) return;
        WebSettings s = web.getSettings();
        s.setUserAgentString(on && phoneLayout ? MOBILE_UA : Net.UA);
        s.setSupportMultipleWindows(on);
        s.setJavaScriptCanOpenWindowsAutomatically(on);
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                if (on) {
                    if (savedAllowList == null) savedAllowList = new java.util.HashSet<>(WebSettingsCompat.getRequestedWithHeaderOriginAllowList(s));
                    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
                } else if (savedAllowList != null) {
                    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, savedAllowList);
                    savedAllowList = null;
                }
            }
        } catch (Throwable e) { Diag.log("sign-in header setting: " + e); }
        if (!on) closePopups();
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
            synchronized (lock) { page = kind; srcLogged.clear(); }
            mediaBlocked.set(0);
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
        signNote = "";
        qrMode = false;
        runOnMain(() -> {
            ensureWeb();
            signInSettings(true);
        });
        loadOwned("login", LOGIN_URL);
        Diag.log("sign-in page opened on the phone");
    }

    private volatile boolean qrMode;                // sign-in mode was started by the tablet's QR sign-in

    /** True while the tablet's "Sign in with the TikTok app" holds the page (sign-in mode for the QR code). */
    public boolean qrMode() { return qrMode && manualBusy(); }

    /**
     * The tablet's "Sign in with the TikTok app": sign-in mode (10 minutes at most) with TikTok's QR sign-in page on
     * the phone's own page, so scanning it with the TikTok app signs THIS page in (never the tablet).
     */
    public void openQrLogin() {
        touch();
        manualUntil = SystemClock.elapsedRealtime() + MANUAL_MS;
        qrMode = true;
        signNote = "";
        synchronized (lock) { qrData = null; }
        runOnMain(() -> {
            ensureWeb();
            signInSettings(true, false);
        });
        loadOwned("login", QR_URL);
        Diag.log("QR sign-in page opened on the phone (for the tablet)");
    }

    /**
     * Worker thread: the QR code on the open sign-in page as PNG bytes, waiting up to {@code waitMs}; when the page
     * shows none, a picture of the whole page instead ({@code out[0]} says which). Null when neither could be made.
     */
    public byte[] qrImage(long waitMs, String[] out) {
        long end = SystemClock.elapsedRealtime() + waitMs;
        // Let the page load first (its code draws the QR code a moment after).
        synchronized (lock) {
            while (SystemClock.elapsedRealtime() < end && (state.startsWith("loading") || !"login".equals(page))) {
                try { lock.wait(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }
        }
        for (int attempt = 0; attempt < 4 && SystemClock.elapsedRealtime() < end; attempt++) {
            synchronized (lock) { qrData = null; }
            js("window.__tlQr && window.__tlQr()");
            long stop = Math.min(end, SystemClock.elapsedRealtime() + 2500);
            String d;
            synchronized (lock) {
                while (qrData == null && SystemClock.elapsedRealtime() < stop) {
                    try { lock.wait(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                }
                d = qrData;
            }
            if (d != null && !d.isEmpty()) {
                int comma = d.indexOf(',');
                try {
                    out[0] = "code (" + qrWhat + ")";
                    return android.util.Base64.decode(d.substring(comma + 1), android.util.Base64.DEFAULT);
                } catch (Exception e) { Diag.log("QR code unreadable: " + e); }
            }
            try { Thread.sleep(1200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
        }
        out[0] = "page picture";
        return pagePicture();
    }

    /** A picture of the phone's page (scaled to 640 wide), for when no QR element was found. Null if it fails. */
    private byte[] pagePicture() {
        final byte[][] res = new byte[1][];
        final Object done = new Object();
        final boolean[] fin = {false};
        main.post(() -> {
            try {
                if (web != null && web.getWidth() > 0 && web.getHeight() > 0) {
                    float k = 640f / web.getWidth();
                    Bitmap b = Bitmap.createBitmap(640, Math.max(1, Math.round(web.getHeight() * k)), Bitmap.Config.RGB_565);
                    android.graphics.Canvas c = new android.graphics.Canvas(b);
                    c.drawColor(android.graphics.Color.WHITE);
                    c.scale(k, k);
                    web.draw(c);
                    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                    b.compress(Bitmap.CompressFormat.PNG, 100, o);
                    b.recycle();
                    res[0] = o.toByteArray();
                }
            } catch (Throwable e) { Diag.log("page picture failed: " + e); }
            synchronized (done) { fin[0] = true; done.notifyAll(); }
        });
        synchronized (done) {
            long end = SystemClock.elapsedRealtime() + 4000;
            while (!fin[0] && SystemClock.elapsedRealtime() < end) {
                try { done.wait(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        return res[0];
    }

    /** "Reload sign-in page" on the phone (sign-in mode only). */
    public void reloadLogin() {
        if (!manualBusy()) return;
        closePopups();
        loadOwned("login", LOGIN_URL);
    }

    /** Done (or Cancel) on the phone: the page goes back to the helper, cookies are saved. Returns whether signed in. */
    public boolean finishLogin() {
        boolean was = manualUntil != 0;
        manualUntil = 0;
        qrMode = false;
        runOnMain(() -> signInSettings(false));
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
        runOnMain(() -> signInSettings(false));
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

    /**
     * Sign out: all of the page's cookies go (TikTok's and any other site's it visited), saved once the removal has
     * really finished; then the signed-in page itself is closed and its chat lines dropped. {@code done} runs on the
     * main thread with whether a session is still there (false = signed out).
     */
    public void signOut(Runnable done) {
        runOnMain(() -> {
            try {
                CookieManager.getInstance().removeAllCookies(removed -> {
                    try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }
                    Diag.log("signed out of TikTok on the phone (cookies removed: " + removed + ", session left: " + signedIn() + ")");
                    if (done != null) done.run();
                });
            } catch (Throwable e) {
                Diag.log("sign out failed: " + e);
                if (done != null) done.run();
            }
        });
        synchronized (lock) { chatLines.clear(); chatUser = ""; chatEpoch++; profiles.clear(); following.clear(); usersFound.clear(); }
        destroy();
    }

    /** The page's address now (for the phone's "Done signing in" note). */
    public String pageUrl() { return curUrl; }

    /** True while the page is on the phone's screen (Show TikTok page). */
    public boolean shown() { return web != null && web.getParent() != null; }

    /**
     * Writes the page's cookies (the TikTok sign-in) to disk now. WebView saves them by itself only every so often, so
     * a process that ends soon after TikTok renewed them (an update, Android ending the helper) could lose the newest
     * ones and come back signed out. Cheap (a small file write); called whenever the page or the process may end.
     */
    public static void saveCookies() {
        try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }
    }

    public void destroy() {
        saveCookies();                 // round 10: the sign-in survives the page, an update and the process
        closePopups();
        // Requests waiting on the page end now (they see another "owner") instead of running to their deadline while
        // holding the phone's wake lock.
        synchronized (lock) { job++; lock.notifyAll(); }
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

    /** Lives in the LIVE feed's kept list that are live now (the tablet's "N found" while the phone keeps looking). */
    public int liveCount() {
        synchronized (lock) {
            int k = 0;
            for (Room r : feed.values()) if (r.isLive()) k++;
            return k;
        }
    }

    /**
     * Browse "All" from what is kept, with no page load: a quick first page while the real one loads, or the list
     * again after the phone kept looking. Null when fewer than {@code min} lives are kept.
     */
    public List<Room> keptAll(int from, int n, int sort, int min) {
        synchronized (lock) {
            prune(feed, SystemClock.elapsedRealtime());
            List<Room> l = liveOnly(feed.values());
            if (l.size() < min) return null;
            sortRooms(l, sort);
            snap = l;
            return sub(snap, from, n);
        }
    }

    /**
     * One step of the phone looking for more lives while the tablet's Browse is open (worker thread, every few
     * seconds): asks the open LIVE page for its next page. Never loads or takes a page. Answers "ok", "wait" (a tablet
     * request is using the page) or why it should stop: "taken" (another page is open), "full", "end", "check",
     * "signin".
     */
    public String harvestStep() {
        if (SystemClock.elapsedRealtime() < feedRefusedUntil) return "refused";
        synchronized (lock) {
            if (!"live".equals(page)) return "taken";
            if (captcha) return "check";
            if (feed.size() >= MAX_FEED) return "full";
            if (!feedHasMore) return "end";
            if (activeLists > 0 || state.startsWith("loading")) return "wait";
            lastUse = SystemClock.elapsedRealtime();      // the page is in use: it must not idle out meanwhile
        }
        if (manualBusy()) return "signin";
        more();
        return "ok";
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
        if (SystemClock.elapsedRealtime() < feedRefusedUntil) return;       // TikTok said no a moment ago: scrolling only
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
    public List<Room> topic(String id, List<String> sources, int from, int n, long waitMs, int sort) {
        enter();
        try {
            List<Room> walked = topicInner(id, sources, from, n, waitMs);
            synchronized (lock) {
                Pool pool = pools.get(id);
                if (pool == null) return walked;
                // The tablet pages through one fixed, sorted list: a live that ends or a new one found later never
                // shifts the pages already handed out (the pool itself is a map in the order found).
                if (from == 0 || pool.snap == null) pool.snap = extendSnap(null, pool.rooms.values(), sort);
                else if (from + n > pool.snap.size()) pool.snap = extendSnap(pool.snap, pool.rooms.values(), sort);
                return sub(pool.snap, from, n);
            }
        } finally { leave(); }
    }

    /**
     * {@code snap} plus the live rooms of {@code all} not in it yet, those sorted among themselves by {@code sort}
     * (null snap: all live rooms, sorted). Rooms already handed out keep their places. Pure, so it is unit-tested.
     */
    static List<Room> extendSnap(List<Room> snap, Iterable<Room> all, int sort) {
        List<Room> out = snap == null ? new ArrayList<>() : snap;
        Set<String> have = new HashSet<>();
        for (Room r : out) have.add(r.key());
        List<Room> add = new ArrayList<>();
        for (Room r : all) if (r.isLive() && !have.contains(r.key())) add.add(r);
        sortRooms(add, sort);
        out.addAll(add);
        return out;
    }

    /** A topic's first page may stop early (after 8 s) once it has a dozen lives (or the page's worth), not after one. */
    static boolean firstPageEnough(int have, int from, int n, long elapsedMs) {
        if (have <= from || elapsedMs <= 8000) return false;
        return from > 0 || have - from >= Math.min(n, 12);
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
            } else if (pool.snap != null && pool.snap.size() >= from + n) {
                return sub(pool.snap, from, n);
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
                // Some now beats more later, but a first page waits for more than one search word's lives.
                if (firstPageEnough(have, from, n, now - start)) break;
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
                    if (!pool.url.isEmpty()) {
                        Diag.log("source done: " + shortQuery(pool.url) + " " + pool.rooms.size() + " in pool ("
                                + (finished ? "finished" : timedOut ? "timeout" : lost ? "lost" : failed ? "failed" : "?") + ")");
                    }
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

    /** ⟳ on the tablet: search this topic again now, even if its search came back empty a moment ago. */
    public void clearSearchDead(String id) {
        synchronized (lock) { if (searchDeadUntil.remove(id) != null) Diag.log("search for " + id + " tried again (⟳)"); }
    }

    /** A search page's address for the log: the path and its q= words only. */
    static String shortQuery(String u) {
        if (u == null) return "";
        int q = u.indexOf("q=");
        String base = shortUrl(u);
        if (q < 0) return base;
        int e = u.indexOf('&', q);
        return base + "?" + (e < 0 ? u.substring(q) : u.substring(q, e));
    }

    /** True for a few minutes after TikTok's search gave this topic nothing: it is then matched over the LIVE feed. */
    public boolean searchDead(String id) {
        synchronized (lock) {
            Long t = searchDeadUntil.get(id);
            return t != null && SystemClock.elapsedRealtime() < t;
        }
    }

    /** Where a topic's lives came from on its first page ("search" or "live"), so later pages follow it. */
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
            profiles.clear();
            postCache.clear();
            usersFound.clear();
            usersQ = "";
            apiReplies.clear();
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
    private volatile String wsText = "";  // the chat socket's counters (bridge.js), for /diag and the chat test
    /** Video is let through (not blocked) until then: only for "Chat test with video", 25 s at most. */
    private volatile long mediaOkUntil;
    private final AtomicInteger mediaBlocked = new AtomicInteger();   // video requests blocked on the page open now
    private String qrData;                // the sign-in QR code the page found (bridge.js __tlQr), null while waiting
    private String qrWhat = "";
    private String sayResult;

    /** What {@link #chat} answers besides the lines. */
    static final class ChatState {
        int seq, epoch;
        boolean open;
        String state = "";      // loading / waiting / none / busy / check / signin / error
    }

    /**
     * Makes sure the phone's page is on this creator's live page (chat is read from it), then waits up to
     * {@code waitMs} for lines after {@code since}. Never takes the page from a list request that is running, nor from
     * the owner signing in.
     */
    public List<ChatLine> chat(String user, int since, long waitMs, ChatState out) { return chat(user, since, -1, waitMs, out); }

    /**
     * {@code tabletEpoch}: the numbering {@code since} belongs to (-1: not said, an older tablet). When it is not this
     * page's numbering, {@code since} means nothing here, so the held history is sent from the start.
     */
    public List<ChatLine> chat(String user, int since, int tabletEpoch, long waitMs, ChatState out) {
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
        int my = !open ? loadOwned("user:" + user, "https://www.tiktok.com/@" + Net.enc(user) + "/live") : jobNow();
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            int ep = chatEpoch;
            int from = tabletEpoch >= 0 && tabletEpoch != chatEpoch ? 0 : since;
            // A "since" beyond the newest number belongs to an earlier helper: answer at once (the new epoch tells the
            // tablet to start over) instead of waiting for numbers that will take long to come. A list request that
            // takes the page ends the wait too (the tablet then hears "busy" at once, not after 10 s).
            while (chatSeq == from && ep == chatEpoch && job == my && SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                try { lock.wait(Math.max(1, end - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            List<ChatLine> res = new ArrayList<>();
            for (ChatLine l : chatLines) if (l.seq > from) res.add(l);
            out.seq = chatSeq;
            out.epoch = chatEpoch;
            out.open = ("user:" + user).equals(page);
            out.state = !out.open ? "busy" : captcha ? "check" : state.startsWith("loading") ? "loading"
                    : state.startsWith("error") ? "error"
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

    /** How many lines are held (for /diag). */
    public String chatText() {
        synchronized (lock) {
            return "chat: " + chatLines.size() + " lines for " + chatUser + " (page says " + (chatPage.isEmpty() ? "?" : chatPage) + "), note: " + lastNote
                    + "\nchat socket: " + (wsText.isEmpty() ? "none opened yet" : wsText) + "; video requests blocked on this page: " + mediaBlocked.get();
        }
    }

    /** The chat socket's counters ("ws opened 1, frames 40, chat 12, dom 0"), "" before any. */
    public String wsText() { return wsText; }
    public int mediaBlocked() { return mediaBlocked.get(); }

    /** The next chat request opens the live page afresh (the video test needs a load with video allowed). */
    public void reloadLivePageNext() { synchronized (lock) { if (page.startsWith("user:")) page = ""; } }

    /** "Chat test with video": the page may load its video for {@code ms} (to see whether chat needs it). */
    public void allowMediaFor(long ms) {
        mediaOkUntil = SystemClock.elapsedRealtime() + Math.min(ms, 25_000L);
        Diag.log("video allowed on the phone's page for " + Math.min(ms, 25_000L) / 1000 + " s (chat test)");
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

    // ---------------------------------------------------------------- round 10: profiles, posts, accounts, follow, chat sending

    static final int MAX_FOLLOWING = 500, MAX_PROFILES = 6, MAX_POSTS_KEPT = 400;
    /** Lives of accounts the signed-in owner follows (see Js.rooms), oldest first. */
    private final LinkedHashMap<String, Room> following = new LinkedHashMap<>();
    // The page's last www.tiktok.com/api and webcast requests: their common parameters are used for the phone's own.
    private String apiTemplate = "", webcastTemplate = "";
    private final LinkedHashMap<String, String[]> apiReplies = new LinkedHashMap<>();   // id -> {http, text, how}
    private String chatPrepJson, followStateJson, chatToast = "", chatSendAnswer, followAnswer;
    private Integer chatLeftN;
    private int chatSendSeq, chatStartSeq, followSeq;
    private volatile boolean lastSendSeen;

    /** One creator's profile as the phone has read it (the profile page, then more posts asked for). */
    static final class Profile {
        TikTokWeb.User user;
        final LinkedHashMap<String, TikTokWeb.Post> posts = new LinkedHashMap<>();
        String cursor = "0";
        boolean more = true, postsSeen;
        long userAt;
    }
    private final LinkedHashMap<String, Profile> profiles = new LinkedHashMap<>(8, 0.75f, true);
    /** Posts the tablet may ask the phone to fetch (/media): only these addresses are ever fetched. Most recent last. */
    private final LinkedHashMap<String, TikTokWeb.Post> postCache = new LinkedHashMap<>(64, 0.75f, true);
    // Account search: the words, what was found, where TikTok's next page starts.
    private String usersQ = "", usersCursor = "0", usersSearchId = "";
    private boolean usersMore;
    private final LinkedHashMap<String, TikTokWeb.User> usersFound = new LinkedHashMap<>();

    /** Called on the JavaScript thread (Js.data): reads an answer the page got. */
    private void onData(String kind, String url, String text) throws Exception {
        switch (kind) {
            case "user": case "user-api": {
                JSONObject o = new JSONObject(text);
                TikTokWeb.User u = TikTokWeb.parseUserInfo("user".equals(kind) ? o : o.optJSONObject("userInfo"));
                if (u == null || u.user.isEmpty()) return;
                synchronized (lock) {
                    Profile p = profiles.get(u.user.toLowerCase(java.util.Locale.ROOT));
                    if (p == null) return;                      // a profile nobody asked for
                    p.user = u;
                    p.userAt = SystemClock.elapsedRealtime();
                    lock.notifyAll();
                }
                Diag.log("profile @" + u.user + ": " + (u.live() ? "live now, " : "") + u.videos + " posts, relation " + u.relation);
                return;
            }
            case "items": {
                JSONObject o = new JSONObject(text);
                List<TikTokWeb.Post> list = TikTokWeb.parseItemList(o);
                String sec = queryParam(url, "secUid");
                synchronized (lock) {
                    Profile p = profileForItems(sec);
                    if (p == null) return;
                    for (TikTokWeb.Post post : list) { p.posts.put(post.id, post); keepPost(post); }
                    if (o.has("cursor")) p.cursor = o.optString("cursor", p.cursor);
                    if (o.has("hasMore")) p.more = o.optBoolean("hasMore", false);
                    p.postsSeen = true;
                    lock.notifyAll();
                }
                return;
            }
            case "users": {
                JSONObject o = new JSONObject(text);
                String q = queryParam(url, "keyword");
                List<TikTokWeb.User> list = TikTokWeb.parseUserSearch(o);
                synchronized (lock) {
                    if (!q.isEmpty() && !q.equalsIgnoreCase(usersQ)) return;     // an older search's answer
                    for (TikTokWeb.User u : list) if (usersFound.size() < 300) usersFound.put(u.user.toLowerCase(java.util.Locale.ROOT), u);
                    usersCursor = o.optString("cursor", usersCursor);
                    usersMore = o.optInt("has_more", o.optBoolean("has_more") ? 1 : 0) != 0;
                    String rid = o.optString("rid", "");
                    JSONObject lp = o.optJSONObject("log_pb");
                    if (rid.isEmpty() && lp != null) rid = lp.optString("impr_id", "");
                    if (!rid.isEmpty()) usersSearchId = rid;
                    lock.notifyAll();
                }
                return;
            }
            case "follow":
                synchronized (lock) { followAnswer = text.length() > 4000 ? text.substring(0, 4000) : text; followSeq++; lock.notifyAll(); }
                return;
            case "chat-start":
                synchronized (lock) { chatStartSeq++; lock.notifyAll(); }
                return;
            case "chat-send":
                synchronized (lock) { chatSendAnswer = text.length() > 4000 ? text.substring(0, 4000) : text; chatSendSeq++; lock.notifyAll(); }
                return;
            default:
        }
    }

    /** Which profile a posts answer belongs to: the one with this secUid, else the profile page that is open. Hold lock. */
    private Profile profileForItems(String secUid) {
        if (!secUid.isEmpty()) {
            for (Profile p : profiles.values()) if (p.user != null && secUid.equals(p.user.secUid)) return p;
        }
        if (page.startsWith("profile:")) {
            Profile p = profiles.get(page.substring(8));
            // A posts answer on the profile page before its own data was read: take it only when nothing says otherwise.
            if (p != null && (secUid.isEmpty() || p.user == null || p.user.secUid.isEmpty())) return p;
        }
        return null;
    }

    private void keepPost(TikTokWeb.Post p) {
        postCache.put(p.id, p);
        while (postCache.size() > MAX_POSTS_KEPT) postCache.remove(postCache.keySet().iterator().next());
    }

    /** A post the phone read, for the media relay (null when it was never read or has been dropped). */
    public TikTokWeb.Post post(String id) { synchronized (lock) { return id == null ? null : postCache.get(id); } }

    static String queryParam(String url, String name) {
        if (url == null) return "";
        Matcher m = Pattern.compile("[?&]" + Pattern.quote(name) + "=([^&#]*)").matcher(url);
        if (!m.find()) return "";
        try { return java.net.URLDecoder.decode(m.group(1), "UTF-8"); } catch (Exception e) { return m.group(1); }
    }

    /** What a profile request answers. */
    static final class ProfileAnswer {
        TikTokWeb.User user;
        List<TikTokWeb.Post> posts = new ArrayList<>();
        String cursor = "0", why = "";
        boolean more;
    }

    /**
     * A creator's profile, live or not: opens tiktok.com/@name on the phone's page (it becomes the page's owner) and
     * waits for the page's data (who they are) and its first posts answer (api/post/item_list, which the page asks for
     * by itself). A profile read in the last 2 minutes is answered from what was kept, with no page load.
     */
    public ProfileAnswer userProfile(String user, long waitMs) {
        ProfileAnswer out = new ProfileAnswer();
        if (manualBusy()) { out.why = "The phone's TikTok page is open for sign-in: tap Done on the phone."; return out; }
        String key = user.toLowerCase(java.util.Locale.ROOT);
        enter();
        try {
            touch();
            synchronized (lock) {
                Profile kept = profiles.get(key);
                if (kept != null && kept.user != null && SystemClock.elapsedRealtime() - kept.userAt < 120_000 && kept.postsSeen) {
                    return answerOf(kept, out);
                }
                while (profiles.size() >= MAX_PROFILES) profiles.remove(profiles.keySet().iterator().next());
                profiles.put(key, new Profile());
            }
            int my = loadOwned("profile:" + key, TikTokWeb.WEB + "/@" + Net.enc(user));
            long start = SystemClock.elapsedRealtime(), end = start + waitMs;
            while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                synchronized (lock) {
                    if (job != my) { out.why = "The phone's page was taken by another request: try again."; break; }
                    if (state.startsWith("error")) { out.why = "The phone's TikTok page failed to load (" + state.substring(5).trim() + ")."; break; }
                    if (captcha) { out.why = "TikTok is asking the phone for a check: open TikLive on the phone and pass it."; break; }
                    Profile p = profiles.get(key);
                    if (p == null) break;
                    long now = SystemClock.elapsedRealtime();
                    // The posts come a moment after the page: wait for them up to 8 s after the account itself.
                    if (p.user != null && (p.postsSeen || now - p.userAt > 8000 || p.user.isPrivate)) break;
                    // No account after the page finished loading: TikTok has no such name (or showed something else).
                    if (p.user == null && "ready".equals(state) && now - start > 12_000) { out.why = "TikTok showed no account @" + user + "."; break; }
                }
                sleepWait(500);
            }
            synchronized (lock) {
                Profile p = profiles.get(key);
                if (p != null && p.user != null) return answerOf(p, out);
            }
            if (out.why.isEmpty()) out.why = "TikTok's page for @" + user + " did not load in time.";
            return out;
        } finally { leave(); }
    }

    private static ProfileAnswer answerOf(Profile p, ProfileAnswer out) {
        out.user = p.user;
        out.posts = new ArrayList<>(p.posts.values());
        out.cursor = p.cursor;
        out.more = p.more;
        return out;
    }

    /**
     * More posts of a creator whose profile was read: TikTok's own api/post/item_list asked through the phone's page
     * (signed there). One request per call; nothing is asked again by itself.
     */
    public ProfileAnswer morePosts(String user, String cursor, long waitMs) {
        ProfileAnswer out = new ProfileAnswer();
        String key = user.toLowerCase(java.util.Locale.ROOT);
        Profile p;
        synchronized (lock) { p = profiles.get(key); }
        if (p == null || p.user == null || p.user.secUid.isEmpty()) {
            ProfileAnswer first = userProfile(user, Math.min(waitMs, 25_000));
            if (first.user == null) { out.why = first.why; return out; }
            synchronized (lock) { p = profiles.get(key); }
            if (p == null || p.user == null || p.user.secUid.isEmpty()) { out.why = "TikTok did not say which account this is."; return out; }
        }
        if (!ensurePage(waitMs)) { out.why = "The phone's TikTok page is not open (try again)."; return out; }
        String url = TikTokWeb.itemListUrl(common(false), p.user.secUid, cursor);
        String[] a = apiCall("GET", url, "", true, Math.min(waitMs, 15_000));
        if (a == null) { out.why = "TikTok did not answer the phone in time."; return out; }
        int http = parseInt(a[0]);
        JSONObject o = null;
        try { if (a[1].trim().startsWith("{")) o = new JSONObject(a[1]); } catch (Exception ignored) { }
        Diag.log("more posts @" + user + ": http " + http + ", " + (o == null ? "no data" : "status " + TikTokWeb.statusCode(o)) + " (" + a[2] + ")");
        if (o == null) { out.why = http == 200 ? "TikTok gave the phone an empty answer (it may want a check)." : "TikTok answered " + http + "."; return out; }
        List<TikTokWeb.Post> list = TikTokWeb.parseItemList(o);
        synchronized (lock) {
            for (TikTokWeb.Post post : list) { p.posts.put(post.id, post); keepPost(post); }
            p.cursor = o.optString("cursor", p.cursor);
            p.more = o.optBoolean("hasMore", false);
            out.user = p.user;
            out.posts = list;
            out.cursor = p.cursor;
            out.more = p.more;
        }
        if (list.isEmpty() && out.more) out.more = false;      // nothing new: never ask the same page again by itself
        return out;
    }

    /** What an account search answers. */
    static final class UsersAnswer {
        List<TikTokWeb.User> users = new ArrayList<>();
        String cursor = "0", why = "";
        boolean more;
    }

    /**
     * Accounts for some words, live or not: the first page from TikTok's own search page (tiktok.com/search/user?q=,
     * the account tab of a search, made as the signed-in owner); later pages from TikTok's api/search/user/full with the
     * cursor and search id of the last answer.
     */
    public UsersAnswer searchUsers(String q, int from, long waitMs) {
        UsersAnswer out = new UsersAnswer();
        if (manualBusy()) { out.why = "The phone's TikTok page is open for sign-in: tap Done on the phone."; return out; }
        enter();
        try {
            touch();
            int have;
            synchronized (lock) {
                boolean same = q.equalsIgnoreCase(usersQ);
                if (from > 0 && same && usersFound.size() > from) return usersSlice(from, out);
                if (from == 0 || !same) {
                    usersQ = q;
                    usersFound.clear();
                    usersCursor = "0";
                    usersSearchId = "";
                    usersMore = false;
                }
                have = usersFound.size();
            }
            if (from == 0) {
                int my = loadOwned("users:" + q, TikTokWeb.WEB + "/search/user?q=" + Net.enc(q));
                long start = SystemClock.elapsedRealtime(), end = start + waitMs;
                while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                    synchronized (lock) {
                        if (job != my) { out.why = "The phone's page was taken by another request: try again."; break; }
                        if (captcha) { out.why = "TikTok is asking the phone for a check: open TikLive on the phone and pass it."; break; }
                        if (state.startsWith("error")) { out.why = "The phone's TikTok page failed to load."; break; }
                        if (!usersFound.isEmpty() && SystemClock.elapsedRealtime() - start > 3000) break;
                        if ("ready".equals(state) && SystemClock.elapsedRealtime() - start > 15_000) break;
                    }
                    sleepWait(500);
                }
            } else {
                String cursor, sid;
                boolean more;
                synchronized (lock) { cursor = usersCursor; sid = usersSearchId; more = usersMore; }
                if (more && ensurePage(waitMs)) {
                    String[] a = apiCall("GET", TikTokWeb.userSearchUrl(common(false), q, cursor, sid), "", true, Math.min(waitMs, 15_000));
                    if (a != null) {
                        try {
                            JSONObject o = new JSONObject(a[1]);
                            onData("users", "?keyword=" + Net.enc(q), a[1]);
                            Diag.log("more accounts for a search: " + TikTokWeb.parseUserSearch(o).size() + " (" + a[2] + ")");
                        } catch (Exception e) { out.why = "TikTok gave the phone no list (it may want a check)."; }
                    }
                }
            }
            synchronized (lock) {
                if (usersFound.size() <= have && from > 0) usersMore = false;
                if (usersFound.isEmpty() && out.why.isEmpty())
                    out.why = TikTokBridge.signedIn() ? "TikTok found no accounts for those words." : "TikTok found no accounts (account search often needs the phone signed in).";
                return usersSlice(from, out);
            }
        } finally { leave(); }
    }

    private UsersAnswer usersSlice(int from, UsersAnswer out) {
        int i = 0;
        for (TikTokWeb.User u : usersFound.values()) { if (i++ >= from && out.users.size() < 40) out.users.add(u); }
        out.cursor = usersCursor;
        out.more = usersMore || usersFound.size() > from + out.users.size();
        return out;
    }

    /**
     * Follow or unfollow a creator as the signed-in owner (only on the owner's own press on the tablet). Following uses
     * the profile page's own Follow button first (TikTok's own code makes the request), checked by its answer; a real
     * tap when a scripted click did nothing; the page-signed request only when the button made no request at all.
     * Unfollowing uses the request (the button's unfollow menu differs). Never more than one request that can change
     * the state. Answers "following", "not-following", "requested", "already", "not-signed-in", "rejected:..." or why not.
     */
    private final Object followTurn = new Object();     // one follow at a time (two quick presses never interleave)

    public String follow(String user, boolean on, long waitMs) {
        synchronized (followTurn) { return followInner(user, on, waitMs); }
    }

    private String followInner(String user, boolean on, long waitMs) {
        if (!signedIn()) return "not-signed-in";
        if (manualBusy()) return "busy";
        long end = SystemClock.elapsedRealtime() + waitMs;
        String key = user.toLowerCase(java.util.Locale.ROOT);
        boolean onPage;
        synchronized (lock) { onPage = ("profile:" + key).equals(page); }
        if (!onPage || profileUser(key) == null) {
            ProfileAnswer pa = userProfile(user, Math.min(20_000, waitMs - 5000));
            if (pa.user == null) return "no-profile";
        }
        TikTokWeb.User u = profileUser(key);
        if (u == null || u.id.isEmpty()) return "no-profile";
        if (u.relation >= 0 && (u.relation > 0) == on && u.relation != 4) return "already";
        enter();
        try {
            if (on) {
                JSONObject st = followButton(3000);
                int state = st == null ? -1 : TikTokWeb.buttonFollowState(st.optString("text"));
                if (state == 1) return "already";
                if (state == 0) {
                    int seq0;
                    synchronized (lock) { seq0 = followSeq; }
                    js("window.__tlFollowClick && window.__tlFollowClick()");
                    String r = waitFollow(seq0, 4000, true);
                    if (r != null) { Diag.log("follow @" + user + " (button): " + r); return r; }
                    JSONObject at = st.optJSONObject("at");
                    if (at != null && tapAt(at)) {
                        r = waitFollow(seq0, 4000, true);
                        if (r != null) { Diag.log("follow @" + user + " (tap): " + r); return r; }
                    }
                    // The button made no request at all (a scripted click and a tap were both ignored): it changed
                    // nothing, so the request may be made once.
                    JSONObject again = followButton(2000);
                    if (again != null && TikTokWeb.buttonFollowState(again.optString("text")) == 1) return "following";
                }
            }
            if (SystemClock.elapsedRealtime() > end - 3000) return "slow";
            if (!ensurePage(5000)) return "busy";
            String[] a = apiCall("POST", TikTokWeb.followUrl(common(false), u.id, u.secUid, on), "", true, Math.max(3000, end - SystemClock.elapsedRealtime()));
            String r = a == null ? "unknown" : TikTokWeb.followResult(parseInt(a[0]), a[1], on);
            Diag.log((on ? "follow" : "unfollow") + " @" + user + " (request): " + r + (a == null ? "" : " http " + a[0] + " " + a[2]));
            if (!r.startsWith("rejected") && !"unknown".equals(r) && !"empty".equals(r) && !r.startsWith("http") && !"bad-answer".equals(r)) {
                synchronized (lock) { u.relation = "following".equals(r) ? 1 : "requested".equals(r) ? 4 : 0; }
            }
            return r;
        } finally { leave(); }
    }

    private TikTokWeb.User profileUser(String key) {
        synchronized (lock) { Profile p = profiles.get(key); return p == null ? null : p.user; }
    }

    /** The page's follow button ({found, text, at}), or null when the page did not say within {@code ms}. */
    private JSONObject followButton(long ms) {
        synchronized (lock) { followStateJson = null; }
        js("window.__tlFollowState && window.__tlFollowState()");
        String j = waitFor(() -> followStateJson, ms);
        try { JSONObject o = j == null ? null : new JSONObject(j); return o != null && o.optBoolean("found") ? o : null; }
        catch (Exception e) { return null; }
    }

    /** The answer of the page's own follow request made after {@code seq0}, read as a result; null when none came. */
    private String waitFollow(int seq0, long ms, boolean wanted) {
        long end = SystemClock.elapsedRealtime() + ms;
        synchronized (lock) {
            while (followSeq == seq0 && SystemClock.elapsedRealtime() < end) {
                try { lock.wait(Math.max(1, end - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
            }
            if (followSeq == seq0) return null;
            String r = TikTokWeb.followResult(200, followAnswer, wanted);
            return r;
        }
    }

    /**
     * Sends one chat message to the live page that is open (the owner's one press on the tablet; never repeated in a
     * way that could post it twice). First TikTok's own chat request (webcast/room/chat, made in the page so the page's
     * code signs it), whose answer says exactly why when TikTok refuses. Only when that request provably never reached
     * TikTok's chat (an empty answer, an error page) is the page's chat box used: the text is typed there, then a real
     * Enter key, then a real tap on its send button, then the page's own events, each only while the box still holds
     * the text (it empties when the message goes). The page's own send request is read when it makes one.
     * Answers "sent", "not-signed-in", "rejected:CODE:words", "typed[:words]", "no-box", "unknown" (no answer: it may
     * have gone; check the chat before sending again).
     */
    public String sendChat(String user, String roomId, String text) {
        lastSendSeen = false;
        int seq0;
        synchronized (lock) { seq0 = chatSeq; if (roomId == null || roomId.isEmpty()) roomId = roomIdFor(user); }
        String res = null;
        if (!roomId.isEmpty()) {
            String body = "room_id=" + Net.enc(roomId) + "&content=" + TikTokWeb.enc(text);
            String[] a = apiCall("POST", TikTokWeb.chatUrl(common(true), roomId, text), body, false, 9000);
            res = a == null ? "unknown" : TikTokWeb.chatResult(parseInt(a[0]), a[1]);
            Diag.log("chat send (TikTok's chat request): " + res + (a == null ? " (no answer)" : " http " + a[0] + " " + a[2]));
            if (!TikTokWeb.chatNotPosted(res)) return confirm(res, seq0, text);
        } else {
            Diag.log("chat send: no room id known, using the chat box");
        }
        return confirm(sendByBox(text), seq0, text);
    }

    /** The room id of this creator's live, from the lives the phone read (the live page, the feed); "" when unknown. Hold lock. */
    private String roomIdFor(String user) {
        for (Room r : found.values()) if (r.user.equalsIgnoreCase(user) && !r.roomId.isEmpty()) return r.roomId;
        for (Room r : feed.values()) if (r.user.equalsIgnoreCase(user) && !r.roomId.isEmpty()) return r.roomId;
        return "";
    }

    /** For "sent" and "unknown": up to 3 s for the message to show up in the live's chat (read on the same page). */
    private String confirm(String res, int seq0, String text) {
        if (!"sent".equals(res) && !"unknown".equals(res)) return res;
        long end = SystemClock.elapsedRealtime() + 3000;
        String t = text.trim();
        synchronized (lock) {
            while (SystemClock.elapsedRealtime() < end) {
                for (ChatLine l : chatLines) if (l.seq > seq0 && l.text.trim().equals(t)) { lastSendSeen = true; break; }
                if (lastSendSeen) break;
                try { lock.wait(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        Diag.log("chat send: " + res + (lastSendSeen ? ", seen in the live's chat" : ", not seen in the chat yet"));
        return lastSendSeen ? "sent" : res;
    }

    /** Whether the last message sent showed up in the live's chat afterwards. */
    public boolean lastSendSeen() { return lastSendSeen; }

    private String sendByBox(String text) {
        synchronized (lock) { chatPrepJson = null; }
        js("window.__tlChatPrep && window.__tlChatPrep(" + JSONObject.quote(text) + ")");
        String j = waitFor(() -> chatPrepJson, 3000);
        JSONObject prep;
        try { prep = j == null ? null : new JSONObject(j); } catch (Exception e) { prep = null; }
        if (prep == null) return "unknown-page";
        if (!prep.optBoolean("box")) return prep.optBoolean("login") ? "not-signed-in" : "no-box";
        if (prep.optInt("typed", 0) == 0) return "no-box";
        int sendSeq0, startSeq0;
        synchronized (lock) { sendSeq0 = chatSendSeq; startSeq0 = chatStartSeq; }
        // 1. A real Enter key into the focused box.
        runOnMainWait(() -> {
            if (web == null) return;
            web.requestFocus();
            long t = SystemClock.uptimeMillis();
            web.dispatchKeyEvent(new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0));
            web.dispatchKeyEvent(new android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0));
        }, 1500);
        String r = boxOutcome(sendSeq0, startSeq0, 2500, "enter");
        if (r != null) return r;
        // 2. A real tap on the send button.
        JSONObject send = prep.optJSONObject("send");
        if (send != null && tapAt(send)) {
            r = boxOutcome(sendSeq0, startSeq0, 2500, "tap");
            if (r != null) return r;
        }
        // 3. The page's own events from script (what earlier versions did).
        js("window.__tlChatSynth && window.__tlChatSynth()");
        r = boxOutcome(sendSeq0, startSeq0, 2500, "script");
        if (r != null) return r;
        String w;
        synchronized (lock) { w = chatToast == null ? "" : chatToast; }
        return w.isEmpty() ? "typed" : "typed:" + w.replace(':', ' ');
    }

    /**
     * After one way of sending: the page's own chat request's answer when it made one, "sent" when the box emptied,
     * null when the text is still in the box (nothing went: the next way may be tried).
     */
    private String boxOutcome(int sendSeq0, int startSeq0, long ms, String how) {
        long end = SystemClock.elapsedRealtime() + ms;
        boolean extended = false;
        synchronized (lock) {
            while (chatSendSeq == sendSeq0 && SystemClock.elapsedRealtime() < end) {
                // The page started its own chat request: wait for its answer (8 s more, once) and try no other way.
                if (chatStartSeq != startSeq0 && !extended) { extended = true; end = SystemClock.elapsedRealtime() + 8000; }
                try { lock.wait(Math.max(1, Math.min(500, end - SystemClock.elapsedRealtime()))); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return "unknown"; }
            }
            if (chatSendSeq == sendSeq0 && chatStartSeq != startSeq0) {
                Diag.log("chat send route: " + how + ", the page's request got no answer in time");
                return "unknown";                                      // on its way: never sent a second time
            }
            if (chatSendSeq != sendSeq0) {
                String r = TikTokWeb.chatResult(200, chatSendAnswer);
                Diag.log("chat send route: " + how + ", the page's request: " + r);
                // The page's own request was made: whatever it says, the message was handed to TikTok once.
                return "empty".equals(r) || "bad-answer".equals(r) ? "unknown" : r;
            }
        }
        synchronized (lock) { chatLeftN = null; }
        js("window.__tlChatLeft && window.__tlChatLeft()");
        Integer n = waitFor(() -> chatLeftN, 1500);
        if (n != null && n == 0) { Diag.log("chat send route: " + how + " (the box emptied)"); return "sent"; }
        if (n != null && n < 0) return "no-box";
        return null;
    }

    /** A real (trusted) tap on the page at an element's place as bridge.js measured it ({x, y, vw, vh} in CSS pixels). */
    private boolean tapAt(JSONObject at) {
        final double vw = at.optDouble("vw", 0), vh = at.optDouble("vh", 0), x = at.optDouble("x", -1), y = at.optDouble("y", -1);
        if (vw <= 0 || vh <= 0 || x < 0 || y < 0 || x > vw || y > vh) return false;
        final boolean[] done = {false};
        runOnMainWait(() -> {
            if (web == null || web.getWidth() <= 0 || web.getHeight() <= 0) return;
            float px = (float) (x * web.getWidth() / vw), py = (float) (y * web.getHeight() / vh);
            long t = SystemClock.uptimeMillis();
            android.view.MotionEvent d = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, px, py, 0);
            d.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            web.dispatchTouchEvent(d);
            d.recycle();
            android.view.MotionEvent u = android.view.MotionEvent.obtain(t, t + 80, android.view.MotionEvent.ACTION_UP, px, py, 0);
            u.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            web.dispatchTouchEvent(u);
            u.recycle();
            done[0] = true;
        }, 1500);
        return done[0];
    }

    /** Runs {@code r} on the main thread and waits for it (at most {@code ms}). */
    private void runOnMainWait(Runnable r, long ms) {
        if (Looper.myLooper() == Looper.getMainLooper()) { r.run(); return; }
        final Object done = new Object();
        final boolean[] fin = {false};
        main.post(() -> {
            try { r.run(); } catch (Throwable e) { Diag.log("page input failed: " + e); }
            synchronized (done) { fin[0] = true; done.notifyAll(); }
        });
        long end = SystemClock.elapsedRealtime() + ms;
        synchronized (done) {
            while (!fin[0] && SystemClock.elapsedRealtime() < end) {
                try { done.wait(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    private interface Get<T> { T get(); }

    /** Waits (on the shared lock) until {@code g} gives something other than null, at most {@code ms}. */
    private <T> T waitFor(Get<T> g, long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        synchronized (lock) {
            T v = g.get();
            while (v == null && SystemClock.elapsedRealtime() < end) {
                try { lock.wait(Math.max(1, end - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                v = g.get();
            }
            return v;
        }
    }

    /** The common parameters for the phone's own request, from the page's last webcast ({@code webcast}) or api request. */
    private Map<String, String> common(boolean webcast) {
        String t;
        synchronized (lock) { t = webcast && !webcastTemplate.isEmpty() ? webcastTemplate : apiTemplate.isEmpty() ? webcastTemplate : apiTemplate; }
        return TikTokWeb.commonParams(t, Net.UA, java.util.TimeZone.getDefault().getID());
    }

    /**
     * One request made by the phone's TikTok page (bridge.js __tlApi), answered {http, text, how}; null when the page
     * gave no answer within {@code ms} (no page, or the page moved on).
     */
    private String[] apiCall(String method, String url, String body, boolean sign, long ms) {
        String id = "a" + ids.incrementAndGet();
        js("window.__tlApi && window.__tlApi(" + JSONObject.quote(id) + "," + JSONObject.quote(method) + "," + JSONObject.quote(url)
                + "," + JSONObject.quote(body == null ? "" : body) + "," + sign + ")");
        String[] a = waitFor(() -> apiReplies.get(id), ms);
        synchronized (lock) { apiReplies.remove(id); }
        return a;
    }

    /** A TikTok page is open on the phone (one is opened, the LIVE page, when none is), so requests can be made in it. */
    private boolean ensurePage(long ms) {
        boolean need;
        synchronized (lock) {
            if (!page.isEmpty() && !"login".equals(page) && !state.startsWith("loading") && !state.startsWith("error")
                    && LoginGuard.trustedHost(curUrl)) return true;
            need = page.isEmpty();
        }
        if (manualBusy()) return false;
        if (need) load("live", LIVE_URL);
        long end = SystemClock.elapsedRealtime() + Math.min(ms, 15_000);
        synchronized (lock) {
            while (SystemClock.elapsedRealtime() < end && (page.isEmpty() || state.startsWith("loading") || !LoginGuard.trustedHost(curUrl))) {
                try { lock.wait(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            return !page.isEmpty() && !state.startsWith("loading") && !state.startsWith("error") && LoginGuard.trustedHost(curUrl);
        }
    }

    private static int parseInt(String s) { try { return Integer.parseInt(s); } catch (Exception e) { return 0; } }

    /**
     * Browse "Following": the lives of accounts the signed-in owner follows that the phone has seen (TikTok marks them
     * in the LIVE feed's rooms, or they came from a "following" source on the LIVE page). Asks the LIVE page for more
     * when it has few (up to {@code waitMs}). Most viewers first.
     */
    public List<Room> followingLives(long waitMs) {
        enter();
        try {
            int have;
            synchronized (lock) { prune(following, SystemClock.elapsedRealtime()); have = liveOnly(following.values()).size(); }
            if (have < 10 && waitMs > 0) feedInner(feedSize(), 40, waitMs, true, feedSize() == 0);
            synchronized (lock) {
                List<Room> l = liveOnly(following.values());
                Collections.sort(l, Room.BY_VIEWERS);
                return l;
            }
        } finally { leave(); }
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
                boolean firstFromSrc;
                synchronized (lock) {
                    long now = SystemClock.elapsedRealtime();
                    Pool pool = page.startsWith("topic:") ? pools.get(page.substring(6)) : null;
                    boolean searchPage = pool != null || page.startsWith("search:");
                    // A search page also loads TikTok's LIVE feed (its side bar, its preview): those lives are not
                    // search results and must not fill a topic with unrelated lives.
                    if (!acceptSource(page, src)) return;
                    boolean toFeed = "live".equals(page) && (src == null || !src.contains("search"));
                    LinkedHashMap<String, Room> target = pool != null ? pool.rooms : toFeed ? feed
                            : page.startsWith("search:") ? searchFound : found;
                    int cap = target == feed ? MAX_FEED : MAX_LIST;
                    for (int i = 0; i < a.length(); i++) {
                        Room r = Room.parseAny(a.optJSONObject(i));
                        if (r == null) continue;
                        if (r.status == 4) {
                            // Ended. The profile map drops it; the paged lists keep the entry, marked ended and without
                            // streams, so later pages do not shift (the tablet drops status 4; prune removes it later).
                            Room old = target.get(r.key());
                            if (old != null) {
                                if (target == found) target.remove(r.key());
                                else { old.status = 4; old.streams.clear(); }
                            }
                            continue;
                        }
                        // A search answer's room (owner, id, title) often has no status and no streams: a search on
                        // LIVE only lists lives, so it counts as live; the tablet looks its streams up when tapped.
                        if (searchPage) liveBySearch(r);
                        if (!r.isLive()) continue;              // the tablet could not show it either (one rule: Room.isLive)
                        r.seenAt = now;
                        if (target != found) r.trimStreams();   // the tablet's first choices only (memory; /room has them all)
                        Room old = target.get(r.key());
                        if (old == null) {
                            // Full: the oldest entry makes room (it is the most likely to have ended), so new lives still come in.
                            if (target.size() >= cap) evictOldest(target);
                            target.put(r.key(), r);
                            added++;
                        } else if (r.hasStreams() || !old.hasStreams()) target.put(r.key(), merge(old, r));
                        else { old.seenAt = now; if (r.status != 0) old.status = r.status; if (r.viewers >= 0) old.viewers = r.viewers; if (old.cover.isEmpty()) old.cover = r.cover; if (r.follow > 0) old.follow = r.follow; }   // keep its streams, take the new count
                        // Lives of accounts the signed-in owner follows (TikTok says so in the room, or the answer
                        // came from a "following" source): kept for Browse "Following".
                        if (r.follow > 0 || TikTokWeb.isFollowingSource(src)) {
                            Room f = target.get(r.key());
                            if (f != null) { following.remove(r.key()); following.put(r.key(), f); }
                            while (following.size() > MAX_FOLLOWING) evictOldest(following);
                        }
                    }
                    if (pool != null && added > 0) pool.lastAdd = now;
                    total = target.size();
                    String name = shortUrl(src);
                    firstFromSrc = added > 0 && srcLogged.size() < 40 && srcLogged.add(name);
                    lock.notifyAll();
                }
                if (firstFromSrc) Diag.log("rooms on " + pageName() + " from source " + shortUrl(src));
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
                // The page's own requests are the model for the phone's (their common parameters; kept, never logged).
                String abs = absolute(url);
                if (abs.startsWith("https://www.tiktok.com/api/") && abs.indexOf('?') > 0) apiTemplate = abs;
                else if (abs.startsWith("https://webcast.tiktok.com/webcast/") && abs.indexOf('?') > 0 && !abs.contains("/room/chat")) webcastTemplate = abs;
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

        /** The chat socket's counters (bridge.js, at most every 10 s and only when they changed). */
        @JavascriptInterface
        public void wsStats(String text) {
            if (!trusted() || text == null) return;
            String t = text.length() > 160 ? text.substring(0, 160) : text;
            if (t.equals(wsText)) return;
            wsText = t;
            Diag.log("chat socket: " + t);
        }

        /** The sign-in QR code bridge.js found ("" when none), and what it was (canvas, img, svg, none). */
        @JavascriptInterface
        public void qr(String data, String what) {
            if (!trusted()) return;
            String d = data == null || !data.startsWith("data:image/") || data.length() > 400_000 ? "" : data;
            synchronized (lock) { qrData = d; qrWhat = what == null ? "" : (what.length() > 30 ? what.substring(0, 30) : what); lock.notifyAll(); }
            Diag.log("sign-in code on the page: " + (d.isEmpty() ? "not found (" + qrWhat + ")" : qrWhat + ", " + d.length() / 1024 + " KB"));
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
                // The same name and text within the last 10 lines is the same message read twice (the page's list and
                // its socket both carry it); older repeats are real (people do say "hi" again).
                for (ChatLine l : chatLines) if (l.nick.equals(nick) && l.text.equals(text)) { if (chatSeq - l.seq < 10) return; }
                chatLines.addLast(new ChatLine(++chatSeq, nick, text));
                while (chatLines.size() > CHAT_KEEP) chatLines.removeFirst();
                chatPage = "found";
                lock.notifyAll();
            }
        }

        /** Round 10: an answer the page got that the phone reads (a profile, posts, accounts, follow, the page's chat send). */
        @JavascriptInterface
        public void data(String kind, String url, String text) {
            if (!trusted() || kind == null || text == null || text.length() > 3_000_000) return;
            try { onData(kind, url == null ? "" : url, text); }
            catch (Exception e) { Diag.log("could not read " + kind + " from " + shortUrl(url) + ": " + e.getClass().getSimpleName()); }
        }

        /** The answer to a request the phone made through the page (bridge.js __tlApi). */
        @JavascriptInterface
        public void apiReply(String id, int status, String text, String how) {
            if (!trusted() || id == null) return;
            synchronized (lock) {
                while (apiReplies.size() >= 8) apiReplies.remove(apiReplies.keySet().iterator().next());
                apiReplies.put(id, new String[]{Integer.toString(status), text == null ? "" : text, how == null ? "" : how});
                lock.notifyAll();
            }
        }

        /** What __tlChatPrep found: the chat box, the typed length, where the box and send button are. */
        @JavascriptInterface
        public void chatPrep(String json) {
            if (!trusted()) return;
            synchronized (lock) { chatPrepJson = json == null ? "{}" : json; lock.notifyAll(); }
        }

        /** How much text is left in the chat box (-1: no box) and any message TikTok showed. */
        @JavascriptInterface
        public void chatLeft(int n, String words) {
            if (!trusted()) return;
            String w = words == null ? "" : words.length() > 100 ? words.substring(0, 100) : words;
            synchronized (lock) { chatLeftN = n; chatToast = w; lock.notifyAll(); }
        }

        /** What the profile page's follow button says and where it is (__tlFollowState). */
        @JavascriptInterface
        public void followState(String json) {
            if (!trusted()) return;
            synchronized (lock) { followStateJson = json == null ? "{}" : json; lock.notifyAll(); }
        }

        @JavascriptInterface
        public void reply(String id, int status, String body) {
            if (!trusted()) return;
            if (status != 200) Diag.log("feed repeat answered " + status);
            // TikTok says "too many" or "forbidden": no more asks for 10 minutes (the page itself still works).
            if (status == 403 || status == 429) {
                feedRefusedUntil = SystemClock.elapsedRealtime() + FEED_REFUSED_MS;
                Diag.log("TikTok refused the feed repeat (" + status + "): no more asks for 10 minutes");
            }
        }
    }

    /**
     * Whether rooms that came from {@code src} belong on the page open now: a topic or search page takes no LIVE-feed
     * answers (TikTok's search page loads the feed too). Pure, so it is unit-tested.
     */
    static boolean acceptSource(String page, String src) {
        boolean searchPage = page != null && (page.startsWith("topic:") || page.startsWith("search:"));
        if (!searchPage) return true;
        return src == null || !FEED_SRC.matcher(src).find();
    }

    private static final Pattern FEED_SRC = Pattern.compile("webcast[^?]*feed", Pattern.CASE_INSENSITIVE);

    /** A room from a search answer with a room id and a creator but no status and no streams: live (search lists lives). */
    static void liveBySearch(Room r) {
        if (r.status == 0 && !r.hasStreams() && !r.roomId.isEmpty() && !r.user.isEmpty()) r.status = 2;
    }

    /** Drops the first (oldest) entry of a full list. Call holding {@code lock}. */
    static void evictOldest(LinkedHashMap<String, Room> m) {
        java.util.Iterator<String> it = m.keySet().iterator();
        if (it.hasNext()) { it.next(); it.remove(); }
    }

    private String pageName() { synchronized (lock) { return page.isEmpty() ? "(no page)" : page; } }

    /** A newer copy of a room: what it lacks (names, title, count, streams, cover) comes from the older one. */
    static Room merge(Room old, Room fresh) {
        if (fresh.user.isEmpty()) fresh.user = old.user;
        if (fresh.nick.isEmpty()) fresh.nick = old.nick;
        if (fresh.title.isEmpty()) fresh.title = old.title;
        if (fresh.viewers < 0) fresh.viewers = old.viewers;
        if (fresh.cover.isEmpty()) fresh.cover = old.cover;
        if (fresh.gender == 0) fresh.gender = old.gender;
        if (fresh.follow == 0) fresh.follow = old.follow;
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
