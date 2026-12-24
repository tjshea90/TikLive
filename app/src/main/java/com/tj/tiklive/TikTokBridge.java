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
import java.io.File;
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
    /**
     * A page nobody used for this long is closed (round 11: 2 minutes, was 5). A hidden TikTok page keeps running its own
     * code, sockets and requests; a Browse "All" first page loads the LIVE page again anyway, so an idle page mostly served
     * later pages, a chat reopened or a profile's next posts, which now load it again after 2 idle minutes (a few seconds).
     */
    static final long IDLE_MS = 2 * 60 * 1000L;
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
    /**
     * After TikTok refused the phone (403/429 on the feed repeat, posts, accounts or a follow) or showed a check, the
     * phone asks it for nothing more by itself for a while (review: one shared pause, see TikTokWeb.Backoff). Opening
     * a page the tablet asked for (Browse, a live, its chat) goes on. Hold {@code lock}.
     */
    private final TikTokWeb.Backoff backoff = new TikTokWeb.Backoff();
    /** The page is on the phone's screen (Show TikTok page): a check passed there by hand ends the pause. */
    private volatile boolean onScreen;
    /** When the owner last hid the page on the phone (the page is looked at again then, as the owner left it). */
    private volatile long ownerSawAt = -60_000;
    /** Round 12 F3: the address the owner was looking at when they hid the page (a later "ok" there counts as passed). */
    private volatile String ownerSawUrl = "";
    /** Round 12 F6: when the owner's own profile / accounts page last opened during a pause (hold {@code lock}). */
    private long ownPageAt = -60_000;
    /** Round 12 F3: how long after the owner hid the page an "ok" scan of that same page still counts as passed by them. */
    static final long OWNER_PASS_MS = 60_000;
    /** Sign-in mode ends by itself after this long, so a forgotten sign-in never blocks the tablet for good. */
    static final long MANUAL_MS = 10 * 60 * 1000L;
    // Round 18 (F5): live rooms taken in whose card picture is TikTok's live cover / the creator's photo / nothing (hold lock).
    private int coversLive, coversAvatar, coversNone;
    /** A topic whose searches loaded and came back empty is not searched again for this long (that topic only). */
    static final long SEARCH_DEAD_MS = 3 * 60 * 1000L;
    static final int MAX_POOLS = 6;

    /** Browse "All" orders: as TikTok served them, most viewers first, fewest viewers first. */
    static final int SORT_NONE = 0, SORT_MOST = 1, SORT_FEWEST = 2;
    /** Round 15 (supplement N1): "For you" ranked on the phone over every live it holds, with Tj's model (/taste). */
    static final int SORT_FORYOU = 3;

    /** Round 15 (N1): Tj's model as the tablet last sent it (null: none yet; SORT_FORYOU keeps TikTok's order then). */
    private static volatile Model phoneModel;
    private static volatile int phoneModelHour = -1;

    /** Round 15: a new model from the tablet (/taste); null clears it. */
    static void setPhoneModel(Model m) { phoneModel = m; }
    static boolean hasPhoneModel() { return phoneModel != null; }

    /** Round 16 (F13): Tj's own ♀/♂ marks as the tablet last sent them (user lower case -> Prefs.FEMALE / MALE). */
    private static volatile java.util.Map<String, Integer> phoneMarks = java.util.Collections.emptyMap();
    static void setPhoneMarks(java.util.Map<String, Integer> m) { phoneMarks = m == null ? java.util.Collections.emptyMap() : m; }
    static int phoneMarkOf(String user) {
        if (user == null || user.isEmpty()) return 0;
        Integer v = phoneMarks.get(user.toLowerCase(java.util.Locale.ROOT));
        return v == null ? 0 : v;
    }
    /** Round 16 (F13): the marks for the model's order on the phone. */
    static final Model.Marks PHONE_MARKS = TikTokBridge::phoneMarkOf0;
    private static int phoneMarkOf0(Room r) { return phoneMarkOf(r.user); }
    /** Round 16 (F17 e): the examples of the model the tablet sent, -1 when none. */
    static int phoneModelExamples() { Model m = phoneModel; return m == null ? -1 : m.examples; }
    /** Round 16 (F17 d): the tablet's model and marks as the phone holds them, for /diag. */
    static String phoneModelText() {
        Model m = phoneModel;
        int f = 0, ma = 0;
        for (Integer v : phoneMarks.values()) { if (v == Prefs.FEMALE) f++; else if (v == Prefs.MALE) ma++; }
        return (m == null ? "none" : m.examples + " examples" + (m.trained() ? " (ranks For you)" : " (still learning)"))
                + ", marks ♀ " + f + " ♂ " + ma;
    }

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
    /**
     * Round 15 (supplement N2, fixes C4): the LIVE feed's chains, one per channel_id. Each keeps the address TikTok's page
     * used for that channel and where its next page starts (from that channel's own answers), so a cursor of one channel
     * never goes into another channel's address. The page's first channel is the main chain (replayed as before); up to
     * three other channels are replayed beside it, one ask at a time. Hold {@code lock}.
     */
    private final LinkedHashMap<String, Discover.Chain> chains = new LinkedHashMap<>();
    private String mainCh = "";
    /** Second review (logic M2): the popularity order of the main channel's last answer, in TikTok's order (lock). */
    private double mainRho = Double.NaN;
    private int mainRhoN;
    private long mainRhoAt = -1;
    private boolean extrasMade;
    private final LinkedHashMap<String, String> replayCh = new LinkedHashMap<>();     // replay id -> its channel
    private String lastNote = "";
    private int job;                   // bumped by every request that opens a page: an older request sees it and ends
    private int activeLists;           // list requests running now (chat never takes the page from them)
    /** Round 23: how often the page was loaded or closed: a call made in the page before that gets no answer any more. */
    private int loads;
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

    String labEval(String js) throws Exception {
        final String[] r = {null};
        final java.util.concurrent.CountDownLatch d = new java.util.concurrent.CountDownLatch(1);
        main.post(() -> { if (web == null) d.countDown(); else web.evaluateJavascript(js, x -> { r[0] = x; d.countDown(); }); });
        d.await(4, java.util.concurrent.TimeUnit.SECONDS);
        return r[0];
    }
    void labReset() { synchronized (lock) { backoff.clear(SystemClock.elapsedRealtime()); page = ""; } captcha = false; checkUrl = ""; checkSaid(); }

    /** Round 12 F30: TikTok's last feed answer said it has more (false: this look at the LIVE feed is used up). */
    public boolean feedHasMore() { synchronized (lock) { return anyMore(); } }

    /** Round 15: a chain for a channel (made when new). Hold {@code lock}. */
    private Discover.Chain chain(String ch, boolean ours) {
        Discover.Chain c = chains.get(ch);
        if (c == null) { c = new Discover.Chain(ch, ours); c.signedOff = signedFeedNever; chains.put(ch, c); }
        return c;
    }

    /**
     * Round 15: whether the LIVE feed may have more: the main chain says so, or an extra chain that still brings new lives
     * (audit: one merely not stopped yet kept the harvest going, and its early "nothing here" exit off). Hold {@code lock}.
     */
    private boolean anyMore() {
        Discover.Chain m = mainCh.isEmpty() ? null : chains.get(mainCh);
        // Round 23: a main channel TikLive never asks says nothing about more, once the others were started beside it.
        if (m == null || m.hasMore && !(extrasMade && Discover.unwanted(m.ch))) return true;
        for (Discover.Chain c : chains.values()) if (c != m && c.productive()) return true;
        return false;
    }

    /** Round 15: the chains in words (for /diag and the discovery summary). */
    public String chainsText() {
        synchronized (lock) {
            StringBuilder b = new StringBuilder();
            for (Discover.Chain c : chains.values()) b.append(b.length() == 0 ? "" : "; ").append(c.text());
            return b.length() == 0 ? "none yet" : b.toString();
        }
    }

    // Round 12 F31: how TikTok answered the feed replays since the last summary (status -> count). Hold lock.
    private final java.util.TreeMap<Integer, Integer> replayCounts = new java.util.TreeMap<>();

    /** "R replays (200:x 403:y)" since the last call with {@code reset}. */
    public String replayStats(boolean reset) {
        synchronized (lock) {
            int n = 0;
            StringBuilder b = new StringBuilder();
            for (Map.Entry<Integer, Integer> e : replayCounts.entrySet()) {
                n += e.getValue();
                b.append(b.length() == 0 ? "" : " ").append(e.getKey()).append(':').append(e.getValue());
            }
            if (reset) replayCounts.clear();
            return n + " replays" + (n == 0 ? "" : " (" + b + ")");
        }
    }
    public String state() { return state; }
    public int feedSize() { synchronized (lock) { return feed.size(); } }

    /** Why the list this thread just asked for ended early: "taken" (another request took the page), "failed", or "". */
    public String lastWhy() { String w = why.get(); return w == null ? "" : w; }

    // ---------------------------------------------------------------- the WebView (main thread only)

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void ensureWeb() {
        if (web != null) return;
        webMade = true;
        webShown = false;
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
        // Round 12 F10: no "X-Requested-With: com.tj.tiklive" on the helper's own requests either (switch on the phone screen;
        // signInSettings keeps and puts back whatever this leaves). Not tested against TikTok: compare the check rate in the log.
        if (new Prefs(app).hideAppName()) {
            noRequestedWith(s);
            Diag.log("helper browser: X-Requested-With off");
        }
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
                checkWaits = false;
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
                    onScreen = false;
                    ViewGroup old = (ViewGroup) v.getParent();
                    if (old != null) old.removeView(v);
                    v.destroy();
                    web = null;
                    synchronized (lock) { page = ""; loads++; lock.notifyAll(); }
                    state = "idle";
                    captcha = false;      // the page that showed the check is gone
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                if (true) return LabPages.answer(app, req);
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
        web.layout(0, 0, PAGE_W, PAGE_H);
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
        webMade = true;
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
        webShown = true;
        ViewGroup old = (ViewGroup) web.getParent();
        if (old != null) old.removeView(web);
        web.getSettings().setBlockNetworkImage(false);   // a check on the page needs its pictures
        parent.addView(web, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        onScreen = true;
        checkSaid();                  // round 24: the owner is at the phone: no notice on the tablet meanwhile
        return web;
    }

    public void detach() {
        if (onScreen && web != null) {
            // The owner hides the page they looked at (maybe after passing TikTok's check by hand): it is looked at
            // once more now, and what that finds counts as seen by them (see Js.state).
            ownerSawAt = SystemClock.elapsedRealtime();
            ownerSawUrl = curUrl;
            web.evaluateJavascript("window.__tlScanPage && window.__tlScanPage()", null);
        }
        onScreen = false;
        if (web == null) return;
        ViewGroup old = (ViewGroup) web.getParent();
        if (old != null) old.removeView(web);
        web.getSettings().setBlockNetworkImage(true);    // hidden again: no pictures, as before
        web.layout(0, 0, PAGE_W, PAGE_H);
        checkSaid();
    }

    /**
     * Round 24 (review): this page was on the phone's screen once. Android's browser then takes it for "not visible" as soon as
     * it is hidden again, for good (one that never was on a screen counts as visible): it draws nothing new, so the tablet
     * would see an old picture of the check, and TikTok's page rests. Such a page is made anew at the next load.
     */
    private volatile boolean webShown;

    /** Main thread, before a load: a hidden page that was on the phone's screen once gives way to a fresh one. */
    private void freshWeb() {
        if (web == null || !webShown || web.getParent() != null || manualBusy()) return;
        Diag.log("the page that was on the phone's screen is made anew");
        web.destroy();
        web = null;
        curUrl = "";
    }

    /** The hidden page's size in the phone's own pixels. */
    static final int PAGE_W = 1280, PAGE_H = 900;

    /** Round 24: another size for the hidden page (never while it is on the phone's screen, which sizes it). */
    private void layoutPage(int w, int h) {
        runOnMain(() -> { if (web != null && web.getParent() == null && (web.getWidth() != w || web.getHeight() != h)) web.layout(0, 0, w, h); });
    }

    private void load(String kind, String url) {
        // Round 24: while the tablet shows TikTok's check, its page stays (only a sign-in the owner starts takes it).
        if (checkPhase == 2 && !"check".equals(kind) && !"login".equals(kind)) {
            Diag.log("the page stays on TikTok's check: " + shortUrl(url) + " not opened");
            return;
        }
        // Round 12 F1: cleared here (the caller's thread) too, so a wait loop that starts right after never reads the old
        // page's flag before the main thread gets to the load.
        captcha = false;
        state = "loading " + kind;        // review M2: at once, so a page about to change is not taken for a ready one
        runOnMain(() -> {
            if (!"login".equals(kind)) freshWeb();
            ensureWeb();
            checkWaits = "check".equals(kind);
            synchronized (lock) { page = kind; srcLogged.clear(); feedAtLastMore = -1; loads++; lock.notifyAll(); }
            mediaBlocked.set(0);
            state = "loading " + kind;
            // Round 12 F1: the check belongs to the page being left; the new page's own scan (onPageFinished, +3 s) sets
            // it again if TikTok still shows one. Without this a request on the next page failed at once on a stale flag.
            captcha = false;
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
     * Called every minute by the helper service: a page nobody used for {@link #IDLE_MS} (2 minutes) is closed to save
     * battery. The WebView is destroyed, not just blanked, so its renderer process and memory go too; the next request
     * builds a fresh one (a few seconds).
     */
    public void idleCheck() {
        boolean idle;
        synchronized (lock) { idle = !page.isEmpty() && SystemClock.elapsedRealtime() - lastUse > IDLE_MS; }
        if (!idle) return;
        runOnMain(() -> {
            if (web == null || web.getParent() != null) return;   // being looked at
            Diag.log("helper page closed after " + IDLE_MS / 60_000 + " idle minutes");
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
        armSignInExpiry();
    }

    /**
     * Round 18 (F1): a sign-in that nobody finishes. Sign-in mode ends by itself after {@link #MANUAL_MS}, but when the
     * helper is asleep or off nothing else calls {@link #idleCheck}, so the detached TikTok page and its renderer stayed
     * alive for as long as the process did. This runs once, a little after sign-in mode would have ended, and closes the
     * page only when nobody uses it. Idempotent: a re-opened sign-in posts it again and the earlier one does nothing.
     */
    private final Runnable signInExpiry = () -> {
        boolean attached = web != null && web.getParent() != null;
        boolean awake = HelperService.isRunning() && !HelperService.isAsleep();
        if (!shouldCloseExpiredSignIn(manualBusy(), attached, awake)) return;
        synchronized (lock) { if (page.isEmpty() && web == null) return; }
        Diag.log("sign-in page closed: nobody finished the sign-in");
        destroy();
    };

    private void armSignInExpiry() {
        main.removeCallbacks(signInExpiry);
        main.postDelayed(signInExpiry, MANUAL_MS + 2000);
    }

    /** Round 18 (F1): close the page left by an unfinished sign-in? Only when sign-in mode is over, nobody looks at the
     *  page, and the helper is not awake (an awake helper closes an idle page itself within {@link #IDLE_MS}). */
    static boolean shouldCloseExpiredSignIn(boolean manualBusy, boolean attached, boolean helperAwake) {
        return !manualBusy && !attached && !helperAwake;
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
        armSignInExpiry();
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
        if (was) { forgetAccount(); dropAccountMarks(); }   // round 13: a new sign-in is checked afresh (it may be another account)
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
        synchronized (lock) { chatLines.clear(); chatUser = ""; chatEpoch++; profiles.clear(); following.clear(); usersFound.clear(); fypRooms = new ArrayList<>(); fypAt = -1; }
        forgetAccount();
        dropAccountMarks();
        destroy();
    }

    /** The page's address now (for the phone's "Done signing in" note). */
    public String pageUrl() { return curUrl; }

    /** True while the page is on the phone's screen (Show TikTok page). */
    public boolean shown() { return web != null && web.getParent() != null; }

    /** Round 11: a page is open (or opening) on the phone, from any thread. */
    public boolean pageOpen() { synchronized (lock) { return !page.isEmpty(); } }

    /**
     * Writes the page's cookies (the TikTok sign-in) to disk now. WebView saves them by itself only every so often, so
     * a process that ends soon after TikTok renewed them (an update, Android ending the helper) could lose the newest
     * ones and come back signed out. Cheap (a small file write); called whenever the page or the process may end.
     * <p>Round 11: only once a page was made in this process ({@link #webMade}). Cookies change only through a page (and
     * Sign out, which saves them itself), so a process that never made one has nothing unsaved, and getting the cookie
     * store would load the whole WebView engine into it for nothing (at the helper's sleep, its stop, before an update).
     */
    public static void saveCookies() {
        if (!webMade) return;
        try { CookieManager.getInstance().flush(); } catch (Throwable ignored) { }
    }

    /** Round 11: a WebView (the helper's page or a sign-in window) was made in this process, so its cookies may have changed. */
    private static volatile boolean webMade;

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
            synchronized (lock) { page = ""; loads++; lock.notifyAll(); }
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
    public List<Room> browseAll(int from, int n, long waitMs, int sort) { return browseAll(from, n, waitMs, sort, true); }

    /** A first page asked again within this long of a fresh one, with only the order changed, is a re-sort (round 11). */
    static final long RESORT_MS = 5 * 60_000L;
    // The last fresh first page of Browse "All" (the LIVE page loaded for it): its order and when (-1: none since the
    // helper woke). Hold lock.
    private int firstSort = SORT_NONE;
    private long firstAt = -1;

    /**
     * Round 11: whether a Browse "All" first page asked in order {@code sort} only re-orders the last fresh one (asked in
     * {@code lastSort} at {@code lastAt}, -1 for none): the owner switched ▼ Most / ▲ Fewest within {@link #RESORT_MS}. The
     * same order again (⟳, coming back to Browse) is not: that reloads. Pure, unit-tested.
     */
    static boolean resortOnly(int lastSort, long lastAt, int sort, long now) {
        return lastAt >= 0 && sort != SORT_NONE && sort != lastSort && now >= lastAt && now - lastAt < RESORT_MS;
    }

    /**
     * {@code warm}: false skips the "Top now" warm-up (round 11: the tablet's grid is empty and nothing was kept, so the
     * first lives go as soon as the page has them; the harvest keeps finding more).
     */
    public List<Room> browseAll(int from, int n, long waitMs, int sort, boolean warm) { return browseAll(from, n, waitMs, sort, warm, false); }

    // Round 23 (Tj: "I just want women"): {@link #snap} holds only the lives Women.shown lets through (the tablet asked w=1), so
    // its pages, places and counts are theirs. Hold lock.
    private boolean snapWomen;

    /** The live rooms of Browse "All"'s list, only the women's when {@code women}. Hold {@code lock}. */
    private List<Room> feedLive(boolean women) {
        List<Room> out = new ArrayList<>();
        for (Room r : feed.values()) if (r.isLive() && (!women || womanShown(r))) out.add(r);
        return out;
    }

    /** {@link Women#shown} with the marks the tablet sent; lives whose own words say under 18 never. */
    private static boolean womanShown(Room r) {
        return Women.shown(r, phoneMarkOf(r.user)) && !r.saysMinor();
    }

    /** The list handed out page by page, with what came in since; begun anew when the tablet's filter changed. Hold {@code lock}. */
    private void extendFeedSnap(int sort, boolean women) {
        if (snapWomen != women) { snap = null; snapWomen = women; }
        snap = extendSnap(snap, feedLive(women), sort);
    }

    /** {@code women} (round 23): only women's lives (Women.shown), in the list, its places and its count. */
    public List<Room> browseAll(int from, int n, long waitMs, int sort, boolean warm, boolean women) {
        enter();
        try {
            long t0 = SystemClock.elapsedRealtime();
            if (from == 0) {
                List<Room> resorted = null;
                synchronized (lock) {
                    // Round 11: ▼ Most / ▲ Fewest switched a moment after a fresh list: the same lives in the new order at once,
                    // from what the phone holds (it used to reload the LIVE page and wait 20-26 s only to re-order them).
                    if (resortOnly(firstSort, firstAt, sort, t0)) {
                        prune(feed, t0);
                        List<Room> l = feedLive(women);
                        if (l.size() >= n) {
                            sortRooms(l, sort);
                            snap = l;
                            snapWomen = women;
                            firstSort = sort;               // firstAt stays: switching back and forth never makes it newer
                            resorted = sub(snap, 0, n);
                        }
                    }
                }
                if (resorted != null) {
                    why.set("");
                    Diag.log("Browse order switched: " + feedSize() + " lives re-ordered, no page load");
                    return resorted;
                }
                feedInner(0, n, Math.min(waitMs, 20000), true, true);
                // "Top now": a few more pages before ranking, within the time the tablet waits.
                // Round 15 audit: not for "For you" ranked here (sort 3): the warm-up is for the viewer orders; it made every
                // fresh For-you list up to 20 s slower and doubled its feed asks.
                if (warm && sort != SORT_NONE && sort != SORT_FORYOU && !"taken".equals(lastWhy())) {
                    for (int round = 0; round < 4; round++) {
                        long left = waitMs - (SystemClock.elapsedRealtime() - t0);
                        if (left < 4000 || Thread.currentThread().isInterrupted()) break;
                        int before = feedSize();
                        feedInner(before, 40, Math.min(left - 1000, 7000), true, false);
                        if (feedSize() == before || "taken".equals(lastWhy())) break;   // the feed has nothing more now
                    }
                }
                synchronized (lock) {
                    snap = feedLive(women);
                    snapWomen = women;
                    sortRooms(snap, sort);
                    // Round 13 (review M5): TikTok's own order is the order of the FRESH page (its algorithm's for the account);
                    // lives only kept from earlier looks follow it (they kept their old places in the map).
                    // Second review (phone M1): "For you" without a trained model is TikTok's order too, fresh page first.
                    if (sort == SORT_NONE || (sort == SORT_FORYOU && (phoneModel == null || !phoneModel.trained()))) freshFirst(snap, t0);
                    if (sort == SORT_FORYOU) Diag.log("for you ranked: " + snap.size() + " lives with the model (" + (phoneModel == null ? "none: TikTok's order" : phoneModel.examples + " examples") + ")");
                    if (lastWhy().isEmpty() && !snap.isEmpty()) { firstSort = sort; firstAt = t0; }
                    // Round 15 (supplement N3): how closely TikTok's own order of this fresh page follows viewer counts.
                    // Second review (logic M2): read in the ANSWER's order of the page's main channel (rooms() keeps it); the
                    // feed map keeps a re-seen live in its old slot and mixes the extra channels, so it is not TikTok's order.
                    double rho = mainRhoAt >= t0 ? mainRho : Double.NaN;
                    if (!Double.isNaN(rho)) {
                        Discover.STATS.popularity(rho, mainRhoN);
                        Diag.log(String.format(java.util.Locale.US, "feed check: popularity order %.2f over %d lives of the main channel's last answer (1 = most viewers first)", rho, mainRhoN));
                    }
                }
            } else {
                synchronized (lock) {
                    // Round 11: the lives the phone found meanwhile (the harvest) join the list first, in the same order
                    // rule; the page is asked for more only when they are not enough (that took 6-26 s every time).
                    extendFeedSnap(sort, women);
                    // Round 14 F13: what the phone already holds past {@code from} goes at once, even short of n (a page that
                    // needed 40 waited up to 26 s for growth while 25 unseen lives sat here). Only past the end is the
                    // page asked for more.
                    if (from < snap.size()) return sub(snap, from, n);
                }
                // Round 23: the background search is finding lives now: its next ones, with no work for the page.
                List<Room> found = waitSweep(from, n, sort, women, t0 + Math.min(waitMs, SWEEP_WAIT_MS));
                if (found != null) return found;
                feedInner(feedSize(), n, Math.max(4000, waitMs - (SystemClock.elapsedRealtime() - t0)), true, false);
                synchronized (lock) { extendFeedSnap(sort, women); }
            }
            synchronized (lock) { return sub(snap, from, n); }
        } finally { leave(); }
    }

    /**
     * Round 14 F23: the next lives of Browse "All" from what the phone holds (the harvest's finds join in the same order
     * rule): no page load, no waiting, nothing taken from chat. Empty when nothing more is held.
     */
    public List<Room> browseAllRam(int from, int n, int sort) { return browseAllRam(from, n, sort, false); }

    public List<Room> browseAllRam(int from, int n, int sort, boolean women) {
        synchronized (lock) {
            if (snap == null) return new ArrayList<>();
            extendFeedSnap(sort, women);
            return sub(snap, from, n);
        }
    }

    /** Round 23: how long a page past the end waits for what the background search finds before the LIVE page is asked. */
    static final long SWEEP_WAIT_MS = 9000;

    /** Lives past {@code from} as soon as the running background search has found some; null when none came by {@code end}. */
    private List<Room> waitSweep(int from, int n, int sort, boolean women, long end) {
        while (sweepOn && SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            sleepWait(700);
            synchronized (lock) {
                if (snapWomen != women) return new ArrayList<>();          // the tablet's filter changed: nobody waits for this
                extendFeedSnap(sort, women);
                if (from < snap.size()) return sub(snap, from, n);
            }
        }
        return null;
    }

    /**
     * Round 22 F1: whether a fresh look may open the LIVE page now: never during a check, a sign-in or a pause TikTok asked
     * for, nor when the kept list is full. Pure, unit-tested.
     */
    static boolean lookAllowed(boolean check, boolean signIn, boolean paused, int held) {
        return !check && !signIn && !paused && held < MAX_FEED;
    }

    /**
     * Round 22 F1: a fresh look for the end of Browse "All" that only ADDS lives: the places already handed out stay (from=0
     * re-sorts them). Lives the phone holds past {@code from} go at once, with no page load. {@code at[0]} gets the index of
     * the first live of the answer: smaller than {@code from} when the phone rested meanwhile and forgot its list.
     */
    public List<Room> browseLook(int from, int n, long waitMs, int sort, int[] at) { return browseLook(from, n, waitMs, sort, at, false); }

    public List<Room> browseLook(int from, int n, long waitMs, int sort, int[] at, boolean women) {
        enter();
        try {
            why.set("");
            boolean signIn = manualBusy();
            int start, before;
            long t0 = SystemClock.elapsedRealtime();
            synchronized (lock) {
                extendFeedSnap(sort, women);
                start = Math.min(from, snap.size());
                at[0] = start;
                if (start < snap.size()) return sub(snap, start, n);
            }
            List<Room> found = waitSweep(start, n, sort, women, t0 + SWEEP_WAIT_MS);        // round 23
            if (found != null) return found;
            waitMs -= SystemClock.elapsedRealtime() - t0;
            synchronized (lock) {
                if (!lookAllowed(captcha, signIn, backoff.active(SystemClock.elapsedRealtime()), Math.max(feed.size(), snap.size()))) return new ArrayList<>();
                newLookLocked();                  // no prune: the tablet compares the phone's total with what it fetched
                before = feed.size();
            }
            Diag.log("fresh look from " + start + ": the LIVE page opens again");
            feedInner(before, n, waitMs, true, false);          // counts only lives not held yet
            synchronized (lock) {
                extendFeedSnap(sort, women);
                return sub(snap, start, n);
            }
        } finally { leave(); }
    }

    /** Round 22 F1: the same add-only fresh look for the plain LIVE feed (swiping full screen). */
    public List<Room> feedLook(int from, int n, long waitMs, int[] at) {
        enter();
        try {
            why.set("");
            boolean signIn = manualBusy();
            int start;
            synchronized (lock) {
                start = Math.min(from, feed.size());
                at[0] = start;
                if (start < feed.size()) return slice(feed, start, n);
                if (!lookAllowed(captcha, signIn, backoff.active(SystemClock.elapsedRealtime()), feed.size())) return new ArrayList<>();
                newLookLocked();
            }
            Diag.log("fresh look from " + start + " (LIVE feed): the LIVE page opens again");
            return feedInner(start, n, waitMs, false, false);
        } finally { leave(); }
    }

    /** Round 22 F1: why a look was refused, in words for the tablet; "" when it was not refused (TikTok just had nothing new). */
    String lookWhy() {
        if (pauseActive()) return backoffWords();
        return captcha || manualBusy() ? whyEmpty(null, 0) : "";
    }

    /** Lives in the LIVE feed's kept list that are live now (the tablet's "N found" while the phone keeps looking). */
    public int liveCount() { return liveCount(false); }

    /** {@code women} (round 23): only those the "Women" filter shows. */
    public int liveCount(boolean women) {
        synchronized (lock) {
            int k = 0;
            for (Room r : feed.values()) if (r.isLive() && (!women || womanShown(r))) k++;
            return k;
        }
    }

    /**
     * Browse "All" from what is kept, with no page load: a quick first page while the real one loads, or the list
     * again after the phone kept looking. Null when fewer than {@code min} lives are kept.
     */
    public List<Room> keptAll(int from, int n, int sort, int min) { return keptAll(from, n, sort, min, false); }

    public List<Room> keptAll(int from, int n, int sort, int min, boolean women) {
        synchronized (lock) {
            prune(feed, SystemClock.elapsedRealtime());
            List<Room> l = feedLive(women);
            if (l.size() < min) return null;
            sortRooms(l, sort);
            snap = l;
            snapWomen = women;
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
        if (backoffActive()) return "refused";
        synchronized (lock) {
            if (!"live".equals(page)) return "taken";
            if (captcha) return "check";
            if (feed.size() >= MAX_FEED) return "full";
            if (!anyMore()) return "end";
            if (activeLists > 0 || state.startsWith("loading")) return "wait";
            lastUse = SystemClock.elapsedRealtime();      // the page is in use: it must not idle out meanwhile
        }
        if (manualBusy()) return "signin";
        more();
        return "ok";
    }

    /** Round 13: lives seen since {@code since} first, each part in the order it had (stable). Pure, unit-tested. */
    static void freshFirst(List<Room> l, long since) {
        if (l.size() < 2) return;
        List<Room> fresh = new ArrayList<>(), old = new ArrayList<>();
        for (Room r : l) (r.seenAt >= since ? fresh : old).add(r);
        if (fresh.isEmpty() || old.isEmpty()) return;
        l.clear();
        l.addAll(fresh);
        l.addAll(old);
    }

    static void sortRooms(List<Room> l, int sort) {
        if (sort == SORT_MOST) Collections.sort(l, Room.BY_VIEWERS);           // stable: ties keep the order seen
        else if (sort == SORT_FEWEST) Collections.sort(l, Room.BY_FEWEST);
        else if (sort == SORT_FORYOU) sortForYou(l, phoneModel, Model.hourNow());
    }

    /**
     * Round 15 (N1): followed lives first (TikTok's order among them), then the rest by Tj's model (variety and a little
     * exploration included). No model: as TikTok gave them. Callers hold the bridge's lock (the model is used by one thread).
     */
    static void sortForYou(List<Room> l, Model m, int hourOfDay) {
        // Round 15 audit: until the model has a few clear examples, TikTok's own order stands (as "For you" was before).
        if (m == null || l.size() < 2 || !m.trained()) return;
        List<Room> fol = new ArrayList<>(), rest = new ArrayList<>();
        for (Room r : l) (r.follow > 0 || r.pick == Room.PICK_FOLLOWING ? fol : rest).add(r);
        synchronized (m) { m.sort(rest, PHONE_MARKS, hourOfDay, SystemClock.elapsedRealtime(), Model.today()); }   // F13: Tj's marks too
        l.clear();
        l.addAll(fol);
        l.addAll(rest);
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
                newLookLocked();
            } else if (feed.size() >= from + n) {
                return slice(feed, from, n);            // already kept: no page load just to hand them out
            }
            onPage = "live".equals(page);
        }
        int my = onPage ? jobNow() : loadOwned("live", LIVE_URL);
        boolean waitFresh = keep && from == 0 && reset;
        long end = start + waitMs, lastAsk = 0;
        int asked = 0, still = 0, sizeAtAsk = -1;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            long now = SystemClock.elapsedRealtime();
            boolean ready, cap;
            int size;
            synchronized (lock) {
                if (job != my) { why.set("taken"); break; }                 // another request took the page
                if (state.startsWith("error")) { why.set("failed"); break; }
                int have = waitFresh ? countSeenSince(feed, start) : feed.size() - from;
                if (have >= n) break;
                if (have > 0 && now - start > 6000) break;                  // some now beats more later
                // Round 12 F7: three asks in a row that brought nothing new: TikTok has nothing more now; go with what is here.
                if (have > 0 && still >= MORE_STILL) break;
                // Round 14 F13: TikTok said its feed has no more for this look, and two asks brought nothing: stop waiting
                // (about 6-9 s instead of the full 26 s for an empty page; the tablet's dry-end look takes over).
                if (feedDone(anyMore(), still)) break;
                ready = "live".equals(page) && !state.startsWith("loading");
                cap = captcha;
                size = feed.size();
            }
            // Round 12 F7: a 3 s gap (was 2 s: about 20 replays in 26 s on a cold Browse invited "too many"), and never
            // while TikTok shows a check (asking then only makes it angrier).
            if (ready && !cap && asked < MORE_ASKS && now - lastAsk > MORE_GAP_MS) {
                if (sizeAtAsk >= 0) still = size > sizeAtAsk ? 0 : still + 1;
                sizeAtAsk = size;
                more(); asked++; lastAsk = now;
            }
            sleepWait(1000);
        }
        synchronized (lock) { return slice(feed, from, n); }
    }

    /** The next request opens the LIVE page again and every channel starts afresh from it (round 15). Hold {@code lock}. */
    private void newLookLocked() {
        page = "";
        if (!chains.isEmpty()) Discover.STATS.set("feed chains (last look)", chainsTextLocked());
        chains.clear();
        mainCh = "";
        extrasMade = false;
        replayCh.clear();
    }

    /** Round 14 F13: a "more" wait ends early on a feed TikTok called finished, after two still asks. Pure, unit-tested. */
    static boolean feedDone(boolean hasMore, int stillAsks) { return !hasMore && stillAsks >= 2; }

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
        if (manualBusy() || checkOpen()) return null;          // the owner is signing in (or solves a check): the API lookup's answer stands
        enter();
        try { return profileInner(user, waitMs); } finally { leave(); }
    }

    private Room profileInner(String user, long waitMs) {
        touch();
        synchronized (lock) { found.clear(); }
        int my = loadOwned("user:" + user, "https://www.tiktok.com/@" + Net.enc(user) + "/live");
        long end = SystemClock.elapsedRealtime() + waitMs;
        Room best = null;
        while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
            synchronized (lock) {
                if (job != my) return best;                             // another request took the page
                for (Room r : found.values()) {
                    if (!r.user.equalsIgnoreCase(user)) continue;
                    // Round 13b (Tj's log 2026-12-20): the page's first data often has the room without its streams; the
                    // page's own room/enter answer brings them a second or two later. Wait for those (5 s more at most).
                    if (r.hasStreams()) return r;
                    if (best == null) { best = r; end = Math.min(end, SystemClock.elapsedRealtime() + 5000); }
                }
            }
            sleepWait(400);
        }
        if (best != null) Diag.log("live page @" + user + ": the room came without streams");
        return best;
    }

    /** Round 12 F7: the feed's own "more" asks while a request waits: at most this many, this far apart, stop after this many still. */
    static final int MORE_ASKS = 8, MORE_STILL = 3;
    static final long MORE_GAP_MS = 3000;

    // The feed's size at the last "more" ask on this page (-1: none yet since the page loaded). Hold lock.
    private int feedAtLastMore = -1;

    /**
     * Round 11: whether a "more" ask also moves the LIVE page to its next live (ArrowDown, the next button). That loads a
     * whole room on the hidden page (its data, its chat socket, a player whose video is blocked), so it is done only when
     * the feed replay cannot be made ({@code replay} false: no address or cursor yet, TikTok asked to slow down) or the
     * last ask brought no new lives ({@code grew} false); otherwise the page is only scrolled. Pure, unit-tested.
     */
    static boolean moreSwitches(boolean replay, boolean grew) { return !replay || !grew; }

    /** Review F7: a replay sent this recently whose answer (with the next cursor) has not come back is still on its way. */
    static final long REPLAY_IN_FLIGHT_MS = 6000;

    /** Whether the "more" ask moves the LIVE page: never while a replay is still on its way (review F7). Pure, unit-tested. */
    static boolean moreSwitches(boolean replay, boolean grew, boolean replayInFlight) {
        return !replayInFlight && moreSwitches(replay, grew);
    }

    private void more() {
        String next = null, extra = null, extraCh = null, nextCh = null;
        boolean grew, inFlight = false;
        List<String> started = null;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            int size = feed.size();
            grew = size > feedAtLastMore;
            feedAtLastMore = size;
            Discover.Chain m = mainCh.isEmpty() ? null : chains.get(mainCh);
            // TikTok said no a moment ago: no replay (the page may still scroll).
            if (!backoff.active(now) && m != null && m.askable()) {
                String nx = nextFeedUrl(m.template, m.cursor);
                // The same address again would only bring the same lives back: wait for a new cursor from TikTok.
                if (!nx.equals(m.lastSent)) { next = nx; nextCh = m.ch; m.lastSent = nx; m.sentAt = now; m.asks++; m.lastAskAt = now; }
                else inFlight = now - m.sentAt < REPLAY_IN_FLIGHT_MS;
            }
            // Round 15 (supplement N2): beside the page's own channel, the other LIVE channels (recommended, suggested; round 23:
            // no longer following and gaming), started from the page's own address with only channel_id changed.
            // One of them per ask, each at most every 6 s; one that keeps answering empty, stale or refused stops.
            if (!backoff.active(now) && m != null && !m.template.isEmpty()) {
                // Round 23: from any of the page's addresses that names a channel (its first one may name none).
                String from = "";
                if (!extrasMade) for (Discover.Chain c : chains.values()) if (Discover.chainStart(c.template, "87") != null) { from = c.template; break; }
                if (!from.isEmpty()) {
                    extrasMade = true;
                    int ours = 0;
                    for (Discover.Chain c : chains.values()) if (c.ours) ours++;
                    for (String ch : Discover.extraChannels(chains.keySet(), ours)) {
                        String st = Discover.chainStart(from, ch);
                        if (st == null) break;
                        Discover.Chain c = chain(ch, true);
                        c.template = st;
                        if (started == null) started = new ArrayList<>();
                        started.add(ch);
                    }
                }
                Discover.Chain pick = null;
                for (Discover.Chain c : chains.values()) {
                    if (c == m || !c.askable() || now - c.lastAskAt < Discover.CHAIN_GAP_MS) continue;
                    if (pick == null || c.lastAskAt < pick.lastAskAt) pick = c;
                }
                if (pick != null) {
                    pick.lastAskAt = now;
                    String nx = nextFeedUrl(pick.template, pick.cursor);
                    // An answer that never came (or never reached the page as JSON): counted as empty, once more after 30 s;
                    // so one that never answers stops after 3 (audit: it was re-sent forever).
                    boolean again = nx.equals(pick.lastSent) && now - pick.sentAt > 30_000;
                    if (again) pick.answered(0);
                    if (!pick.stopped && (!nx.equals(pick.lastSent) || again)) {
                        extra = nx; extraCh = pick.ch; pick.lastSent = nx; pick.sentAt = now; pick.asks++;
                    }
                }
            }
        }
        if (started != null) Diag.log("feed chains started beside the page's channel " + mainCh + ": " + started);
        // Round 15 audit: an extra chain's replay counts as a replay too (the hidden live is not switched while replays work).
        // Round 23: nor while the background search finds lives (each switch loads another live in the hidden page).
        js("window.__tlMore && window.__tlMore(" + (!sweepOn && moreSwitches(next != null || extra != null, grew, inFlight) ? "1" : "0") + ")");
        if (next != null) replay(next, nextCh);
        if (extra != null) replay(extra, extraCh);
    }

    /**
     * One feed replay through the page's own XMLHttpRequest (the page adds what it adds); its answer comes back as page data.
     * Round 23: first as a call the page signs; the plain repeat is for a chain those gave nothing readable.
     */
    private void replay(String url, String ch) {
        String id = Integer.toString(ids.incrementAndGet());
        synchronized (lock) {
            Discover.Chain c = chains.get(ch);
            if (c != null && c.signedOff && c.replayOff) return;
            if (c != null && !c.signedOff) {
                if (signedFeedBusy) { signedNext = new String[]{url, ch}; return; }          // the other channel's ask: right after this one
                signedFeedBusy = true;
                final int load = loads;
                new Thread(() -> {
                    Discover.Chain k = c; String at = url;
                    while (true) {
                        try { if (k != null) signedFeed(k, at, load); }
                        catch (Throwable e) { Diag.log("signed feed ask: " + e); }          // never the helper's process
                        synchronized (lock) {
                            String[] p = signedNext; signedNext = null;
                            if (p == null || load != loads || backoff.active(SystemClock.elapsedRealtime())) { signedFeedBusy = false; break; }
                            k = chains.get(p[1]); at = p[0];
                        }
                    }
                }, "signed-feed").start();
                return;
            }
            replayCh.put(id, ch);
            while (replayCh.size() > 32) evictFirst(replayCh);
            recentReplays.put(replayKey(url), ch);              // audit: kept across a fresh look (not cleared with the chains)
            while (recentReplays.size() > 32) evictFirst(recentReplays);
        }
        js("window.__tlGet && window.__tlGet(" + JSONObject.quote(id) + "," + JSONObject.quote(url) + ")");
    }

    private String[] signedNext;                     // the feed ask that waits for the one on its way: {address, channel}; hold lock
    private boolean signedFeedBusy;                  // hold lock
    private boolean signedFeedNever;                 // TikTok answered 403 to a signed feed ask; hold lock
    private int feedGain;                            // round 23: new lives TikTok's LIVE feed itself brought; hold lock

    /** Round 23: new lives from the LIVE feed since the helper started (the harvest's own yield: the search adds lives too). */
    int feedGain() { synchronized (lock) { return feedGain; } }

    /**
     * Round 23: one page of a LIVE feed channel, asked as a signed call in the open page (as the search and the lookups are);
     * its lives join the feed and its paging the chain, as the page's own answers do. Worker thread.
     */
    private void signedFeed(Discover.Chain c, String url, int load) {
        if (!paceSigned()) return;
        String[] a = apiCall("GET", url, "", true, 9000, load);
        int http = a == null ? 0 : parseInt(a[0]);
        String text = a == null ? "" : a[1];
        // As a plain repeat's: "too many" and a 403 on the main channel pause everything. A 403 also ends the signed asks for as
        // long as the helper runs (the signing may be what TikTok does not take): it must not bring on a pause again and again.
        if (http == 429 || http == 403 && c.main) refusedBy(http, "a signed feed ask");
        if (http == 403) synchronized (lock) { signedFeedNever = true; for (Discover.Chain k : chains.values()) k.signedOff = true; }
        synchronized (lock) { if (load != loads || chains.get(c.ch) != c) return; }       // the page moved on: this says nothing
        List<Room> rs = http == 200 ? Discover.roomsOf(text, 80) : new ArrayList<>();
        LinkedHashMap<String, String> paging = http == 200 ? Discover.paging(text) : new LinkedHashMap<>();
        boolean readable = http == 200 && (!rs.isEmpty() || paging.containsKey("has_more"));
        int added = 0, fol = 0;
        String off = null;
        List<Room> live = new ArrayList<>();
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            c.signedAnswer(readable);
            if (!readable) c.lastSent = "";                    // the same page may be asked again
            if (http == 403 && !c.main) c.stop("http 403");
            if (c.signedOff) off = http == 403 ? "http 403" : c.signedBad + " with nothing readable (http " + http + ")";
            if (readable) {
                for (Room r : rs) {
                    if (r.follow > 0) fol++;
                    if (!r.isLive()) continue;
                    if (intoFeed(r, now)) added++;
                    live.add(r);
                }
                feedGain += added;
                c.answered(rs.size());
                c.fresh(added, rs.size());
                c.hasMore = Discover.hasMore(paging);
                paging.remove("has_more");
                if (!paging.isEmpty()) { c.cursor.clear(); c.cursor.putAll(paging); }
            }
            lock.notifyAll();
        }
        if (readable) {
            Discover.STATS.feedAnswer(url, rs.size(), paging.isEmpty() ? null : String.valueOf(c.hasMore));
            Discover.STATS.feedFresh(url, added, fol);
            if (!live.isEmpty()) catalogSee(live);
        }
        Diag.log("signed feed ask (channel " + c.ch + "): http " + http + ", " + rs.size() + " lives, +" + added
                + (a == null || a[2].isEmpty() ? "" : " (" + a[2] + ")") + (off == null ? "" : "; plain repeats from now on: " + off));
    }

    /**
     * Round 23: puts a live one into Browse "All"'s list ({@link #feed}); true when it is new there. A full list takes no new
     * one (the page's own answers still make room for theirs). Hold {@code lock}.
     */
    private boolean intoFeed(Room r, long now) {
        r.seenAt = now;
        r.trimStreams();
        Room old = feed.get(r.key());
        if (old == null) {
            if (feed.size() >= MAX_FEED) return false;
            feed.put(r.key(), r);
        } else if (r.hasStreams() || !old.hasStreams()) feed.put(r.key(), merge(old, r));
        else {
            old.seenAt = now;
            if (r.status != 0) old.status = r.status;
            if (r.viewers >= 0) old.viewers = r.viewers;
            if (old.cover.isEmpty()) old.cover = r.cover;
            if (r.follow > 0) old.follow = r.follow;
            old.womanHint = Math.max(old.womanHint, r.womanHint);
        }
        if (r.follow > 0) {
            Room f = feed.get(r.key());
            f.pick = Room.PICK_FOLLOWING;
            following.remove(r.key());
            following.put(r.key(), f);
            while (following.size() > MAX_FOLLOWING) evictOldest(following);
        }
        return old == null;
    }

    private static <V> void evictFirst(LinkedHashMap<String, V> m) {
        java.util.Iterator<String> it = m.keySet().iterator();
        if (it.hasNext()) { it.next(); it.remove(); }
    }

    /**
     * Whether an address is one of the phone's own replays. Round 15 audit: compared without signature values (a signer that
     * adds them in the page made every replay look like the page's own), against the last 32 replays, also those sent before a
     * fresh look (a late answer of an old replay must not become the new look's main channel). Hold {@code lock}.
     */
    private boolean isOurReplay(String abs) {
        for (Discover.Chain c : chains.values()) if (abs.equals(c.lastSent)) return true;
        return !recentReplays.isEmpty() && recentReplays.containsKey(replayKey(abs));
    }

    private final LinkedHashMap<String, String> recentReplays = new LinkedHashMap<>();       // hold lock
    private final java.util.HashSet<String> roomKeysLogged = new java.util.HashSet<>();      // hold lock
    private String wsNamesLogged = "";                                                       // hold lock

    /** Pure: an address without its signature values (as nextFeedUrl builds a replay). */
    static String replayKey(String url) { return url == null ? "" : nextFeedUrl(url, java.util.Collections.emptyMap()); }

    private String chainsTextLocked() {
        StringBuilder b = new StringBuilder();
        for (Discover.Chain c : chains.values()) b.append(b.length() == 0 ? "" : "; ").append(c.text());
        return b.toString();
    }

    private static final Pattern SIGNATURE = Pattern.compile("^(X-Bogus|X-Gnarly|_signature|msToken|a_bogus)$");      // audit: a_bogus too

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
            // Round 23: the ♀ Women topic also takes the women among the lives the phone holds already (the LIVE feed and the
            // background search): they are there at once, and scrolling on needs no search page while they last.
            if (Topics.WOMEN.equals(id)) {
                for (Room r : feedLive(true)) if (!pool.rooms.containsKey(r.key()) && pool.rooms.size() < MAX_LIST) pool.rooms.put(r.key(), r);
            }
            if (from == 0) {
                prune(pool.rooms, SystemClock.elapsedRealtime());
                if (pool.next >= sources.size()) pool.next = 0;   // all searched: go round again for new lives
                if (!kind.equals(page)) pool.url = "";             // open a page now (if this topic's page is still up, go on with it)
                pool.okDone = 0;
            } else if (pool.snap != null && pool.snap.size() >= from + n) {
                return sub(pool.snap, from, n);
            } else if (pool.rooms.size() >= from + n || Topics.WOMEN.equals(id) && sweepOn && pool.rooms.size() > from) {
                return slice(pool.rooms, from, n);          // round 23: fewer too, while the background search finds more
            }
        }
        // Round 15 audit: the page's owner is read BEFORE the search calls, so a request that took the page meanwhile (a live
        // Tj tapped) keeps it and this topic ends "taken", as before round 15.
        int my = jobNow();
        // Round 15 (study R5): a first page tries TikTok's live search as calls in the open page first (signed, several
        // words at once, about a second each, no search page loads). Enough lives from them: no page is walked this time.
        // Audit: not again for the same topic within 3 minutes while its pool still holds enough lives.
        boolean apiAgain;
        long apiSpent = 0, apiStart = SystemClock.elapsedRealtime();
        synchronized (lock) {
            Long last = searchApiTopicAt.get(id);
            apiAgain = last == null || SystemClock.elapsedRealtime() - last >= SEARCH_API_TOPIC_MS || pool.rooms.size() < 12;
        }
        if (from == 0 && apiAgain && searchApiUsable()) {
            long apiMs = Math.min(waitMs - 6000, 14_000);
            synchronized (lock) { searchApiTopicAt.put(id, SystemClock.elapsedRealtime()); while (searchApiTopicAt.size() > 40) evictFirst(searchApiTopicAt); }
            List<Room> api = apiMs >= 4000 ? searchApi(Topics.words(id), apiMs, "topic") : new ArrayList<>();
            apiSpent = SystemClock.elapsedRealtime() - apiStart;
            synchronized (lock) {
                if (job != my) { why.set("taken"); return slice(pool.rooms, from, n); }
                long now = SystemClock.elapsedRealtime();
                for (Room r : api) {
                    Room old = pool.rooms.get(r.key());
                    if (old == null) { if (pool.rooms.size() >= MAX_LIST) evictOldest(pool.rooms); pool.rooms.put(r.key(), r); }
                    else pool.rooms.put(r.key(), merge(old, r));
                }
                if (!api.isEmpty()) { pool.lastAdd = now; searchDeadUntil.remove(id); }
                if (pool.rooms.size() >= Math.min(n, 12)) {
                    Diag.log("topic " + id + ": " + pool.rooms.size() + " lives from search calls, no search pages opened");
                    return slice(pool.rooms, from, n);
                }
            }
        }
        // Second review (phone M3): the walk gets the time the search calls left (it got a fresh budget, so the feed
        // fallback after an empty walk had about 2 s of its 14).
        long start = SystemClock.elapsedRealtime(), end = start + Math.max(4000, waitMs - apiSpent);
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
                if (r.isLive() && (Topics.matchesNorm(id, r.normText(), r.rawText())
                        // Round 16 (F15): the Women topic also takes the feed's lives TikTok calls female, or whose names say so.
                        || (Topics.WOMEN.equals(id) && (r.gender == 2 || r.femaleGuess() || phoneMarkOf(r.user) == Prefs.FEMALE)))) out.add(r);
            }
        }
        return out;
    }

    /** Why a topic or the feed came back empty, in words for the tablet's screen. */
    public String whyEmpty(String topicId, int totalSources) {
        if (manualBusy()) return "The phone's TikTok page is open for sign-in: tap Done on the phone.";
        if (captcha) return "TikTok wants a check: solve it here on the tablet (tap the notice), or open TikLive on the phone.";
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
        saveCatalog(true);                       // round 15: what the catalog learned goes to disk before the rest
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
            fypFound.clear();                    // round 13 (fypRooms stays: a list asked again within 10 minutes answers from it)
            related.clear();                     // round 15
            fypCand.clear();
            firstAt = -1;               // round 11: a new browsing session starts with a fresh list (no re-sort of old ones)
            int extra = feed.size() - 200;
            if (extra > 0) {
                List<Room> l = new ArrayList<>(feed.values());
                Collections.sort(l, (a, b) -> Long.compare(a.seenAt, b.seenAt));   // oldest first
                for (int i = 0; i < extra; i++) feed.remove(l.get(i).key());
            }
            // Followed lives are the feed's own rooms: only those the feed still keeps stay (review L9).
            following.keySet().retainAll(feed.keySet());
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

    public List<ChatLine> chat(String user, int since, int tabletEpoch, long waitMs, ChatState out) {
        return chat(user, since, tabletEpoch, waitMs, out, 0);
    }

    /** The tablet's chat poll is answered at most this often (round 11, see {@link #chatHoldMs}). */
    static final long CHAT_GAP_MS = 1000;
    // When the last chat poll with lines was answered, and on which numbering (hold lock): the gap counts on one page only.
    private long chatAnsweredAt = -1;
    private int chatAnsweredEpoch;

    /**
     * Round 11: how long a chat answer that has lines waits, so answers to the tablet's poll are at least {@code gapMs}
     * apart (never past {@code end}); {@code lastAt} -1: none yet. The tablet asks again the moment an answer comes, so in a
     * busy live every line was a request of its own (several a second: a connection, a worker, a wake-lock call each).
     * Lines that come meanwhile go in the same answer. Pure, unit-tested.
     */
    static long chatHoldMs(long lastAt, long now, long end, long gapMs) {
        if (lastAt < 0 || gapMs <= 0) return 0;
        return Math.max(0, Math.min(lastAt + gapMs, end) - now);
    }

    /** Round 11: the chat numbers now, with no page work (a chat poll that reached a resting helper is told "busy"). */
    public ChatState chatIdle() {
        ChatState s = new ChatState();
        synchronized (lock) { s.seq = chatSeq; s.epoch = chatEpoch; }
        s.state = "busy";
        return s;
    }

    /**
     * {@code tabletEpoch}: the numbering {@code since} belongs to (-1: not said, an older tablet). When it is not this
     * page's numbering, {@code since} means nothing here, so the held history is sent from the start.
     * {@code minGapMs}: the tablet's poll (round 11): answers that have lines are at least this far apart on one page.
     */
    public List<ChatLine> chat(String user, int since, int tabletEpoch, long waitMs, ChatState out, long minGapMs) {
        liveAskAt = SystemClock.elapsedRealtime();       // round 13: a For You reading on its way gives the page up
        boolean open;
        synchronized (lock) {
            lastUse = SystemClock.elapsedRealtime();      // chat polling keeps the page from idling out
            // Another creator: the old lines go at once (even while the page is busy), and the numbers start over.
            if (!user.equals(chatUser)) { chatLines.clear(); chatUser = user; chatEpoch++; chatPage = ""; }
            open = ("user:" + user).equals(page);
            // Round 12 F5: nor a page that shows TikTok's check (the owner has to pass it there; a chat poll used to replace it).
            if (!open && (activeLists > 0 || manualBusy() || captcha)) {
                out.seq = chatSeq; out.epoch = chatEpoch; out.open = false;
                out.state = manualBusy() ? "signin" : captcha ? "check" : "busy";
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
            // Round 11: lines are here, but the last answer on this page went less than minGapMs ago: the rest of that time
            // gathers more lines into this answer (a page that changes or a request that takes the page answers at once).
            if (minGapMs > 0 && chatSeq != from && ep == chatEpoch && chatAnsweredEpoch == ep) {
                long hold;
                while ((hold = chatHoldMs(chatAnsweredAt, SystemClock.elapsedRealtime(), end, minGapMs)) > 0
                        && ep == chatEpoch && job == my && !Thread.currentThread().isInterrupted()) {
                    try { lock.wait(hold); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
            }
            List<ChatLine> res = new ArrayList<>();
            for (ChatLine l : chatLines) if (l.seq > from) res.add(l);
            if (minGapMs > 0 && !res.isEmpty()) { chatAnsweredAt = SystemClock.elapsedRealtime(); chatAnsweredEpoch = chatEpoch; }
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
        // Round 24: a message is not typed into a page that was on the phone's screen and rests since (see webShown): opened anew.
        if (webShown && !onScreen) reloadLivePageNext();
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
            b.append("feed chains: ").append(chainsTextLocked()).append(anyMore() ? "" : " (no more)").append('\n');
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
    /** Round 12 F16: the ids an apiCall still waits for; a late answer (up to 3 million characters) is dropped, not kept. */
    private final HashSet<String> apiPending = new HashSet<>();
    // The page's own chat and follow requests (seen by bridge.js's hooks): their last answers, and counters of those
    // answers and of the requests that started, so a step knows whether one came after it.
    private String chatSendAnswer, followAnswer;
    private int chatSendSeq, chatStartSeq, followSeq, followStartSeq;
    private int chatSendHttp = 200;                     // round 24: the HTTP status of the page's own chat request's last answer
    private volatile boolean lastSendSeen;
    // Answers to the phone's own asks of bridge.js (B.answer), by each ask's random id. Only asks still waiting are
    // kept (marked PENDING), so an answer to an earlier ask is never read as a later one's (review L6).
    private final HashMap<String, String> pageAnswers = new HashMap<>();
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String PENDING = new String("waiting");      // compared by identity: no answer is this object
    private final java.security.SecureRandom rnd = new java.security.SecureRandom();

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
                    // Round 12 F9: TikTok answered the profile page under another name (a renamed account, a case or dot
                    // difference): it is still the page this request opened, so it answers that request.
                    if (p == null) p = askedProfile(page, profiles);
                    if (p == null) return;                      // a profile nobody asked for
                    if (!page.equals("profile:" + u.user.toLowerCase(java.util.Locale.ROOT)))
                        Diag.log("profile @" + page.substring(Math.min(8, page.length())) + " answered as @" + u.user);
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
                    addPosts(p, list);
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
            case "fyp": {
                // Round 13: one answer of the account's For You page (its videos): the creators in it who are live now.
                synchronized (lock) { if (!"fyp".equals(page)) return; }   // not read at all once the phone left the page
                LinkedHashMap<String, String> got = new LinkedHashMap<>();
                int n = Reco.fypLives(text, got);
                synchronized (lock) {
                    if (!"fyp".equals(page)) return;            // an answer that came after the phone left the page
                    fypItems += n;
                    for (java.util.Map.Entry<String, String> e : got.entrySet()) {
                        if (fypCand.size() >= FYP_MAX * 2) break;
                        if (!fypCand.containsKey(e.getKey())) fypCand.put(e.getKey(), e.getValue());
                    }
                    lock.notifyAll();
                }
                return;
            }
            case "follow":
                synchronized (lock) { followAnswer = text.length() > 4000 ? text.substring(0, 4000) : text; followSeq++; lock.notifyAll(); }
                return;
            case "follow-start":
                synchronized (lock) { followStartSeq++; lock.notifyAll(); }
                return;
            case "chat-start":
                synchronized (lock) { chatStartSeq++; chatSendHttp = 200; lock.notifyAll(); }
                Diag.log("chat send: the page asks " + TikTokWeb.chatShape(absolute(url), text));      // round 24: names only
                return;
            case "chat-http":                             // round 24: comes just before its answer ("chat-send")
                synchronized (lock) { chatSendHttp = parseInt(text); }
                return;
            case "chat-send":
                synchronized (lock) { chatSendAnswer = text.length() > 4000 ? text.substring(0, 4000) : text; chatSendSeq++; lock.notifyAll(); }
                return;
            default:
        }
    }

    /** Which profile a posts answer belongs to: the one with this secUid, else the profile page that is open. Hold lock. */
    /**
     * Round 12 F9: the profile the open profile page was opened for, while its account is still unread (null otherwise).
     * Pure on what it is given, so it is unit-tested. Hold {@code lock}.
     */
    static <P> P askedProfile(String page, Map<String, P> profiles, java.util.function.Predicate<P> unread) {
        if (page == null || !page.startsWith("profile:")) return null;
        P p = profiles.get(page.substring(8));
        return p != null && unread.test(p) ? p : null;
    }

    private static Profile askedProfile(String page, Map<String, Profile> profiles) {
        return askedProfile(page, profiles, p -> p.user == null);
    }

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

    /** A posts answer into a profile (at most {@link #MAX_POSTS_KEPT} kept with it) and the media relay. Hold lock. */
    private void addPosts(Profile p, List<TikTokWeb.Post> list) {
        for (TikTokWeb.Post post : list) {
            if (p.posts.size() < MAX_POSTS_KEPT || p.posts.containsKey(post.id)) p.posts.put(post.id, post);
            keepPost(post);
        }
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
        /** The page's owner number of the load that read it (0: answered from what was kept), and whether TikLive pauses. */
        int job;
        boolean backoff;
    }

    /**
     * A creator's profile, live or not: opens tiktok.com/@name on the phone's page (it becomes the page's owner) and
     * waits for the page's data (who they are) and its first posts answer (api/post/item_list, which the page asks for
     * by itself). A profile read in the last 2 minutes is answered from what was kept, with no page load.
     */
    public ProfileAnswer userProfile(String user, long waitMs) { return userProfile(user, waitMs, false); }

    /**
     * {@code fresh} (a follow): never what was kept, always this account's own page loaded now, and back as soon as the
     * account itself is read on the loaded page ({@link ProfileAnswer#job} says which load), so the follow acts on that
     * page and on TikTok's state as it is now (review H1, M3).
     */
    ProfileAnswer userProfile(String user, long waitMs, boolean fresh) {
        ProfileAnswer out = new ProfileAnswer();
        if (manualBusy()) { out.why = "The phone's TikTok page is open for sign-in: tap Done on the phone."; return out; }
        String key = user.toLowerCase(java.util.Locale.ROOT);
        enter();
        try {
            touch();
            synchronized (lock) {
                long now = SystemClock.elapsedRealtime();
                Profile kept = profiles.get(key);
                if (!fresh && kept != null && kept.user != null && now - kept.userAt < 120_000 && kept.postsSeen) {
                    // The posts answered again stay fetchable through the phone (review L3: the relay's list is shared).
                    for (TikTokWeb.Post p : kept.posts.values()) keepPost(p);
                    return answerOf(kept, out);
                }
                if (backoff.active(now)) {
                    // Round 12 F6: a "too many" pause (no check in it) still lets the owner's own profile page open, at most
                    // once per 20 s. Follows (fresh), more posts and the harvest stay paused.
                    if (fresh || captcha || !TikTokWeb.Backoff.mayOpenPage(backoff.why(), backoff.checkSeen(), now, ownPageAt)) {
                        out.why = TikTokWeb.backoffWords(backoff.why(), backoff.leftMs(now)); out.backoff = true; return out;
                    }
                    ownPageAt = now;
                    Diag.log("profile page opened during a feed pause (" + backoff.why() + ")");
                }
                while (profiles.size() >= MAX_PROFILES) profiles.remove(profiles.keySet().iterator().next());
                profiles.put(key, new Profile());
            }
            int my = loadOwned("profile:" + key, TikTokWeb.WEB + "/@" + Net.enc(user));
            out.job = my;
            long start = SystemClock.elapsedRealtime(), end = start + waitMs;
            while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                synchronized (lock) {
                    if (job != my) { out.why = "The phone's page was taken by another request: try again."; break; }
                    if (state.startsWith("error")) { out.why = "The phone's TikTok page failed to load (" + state.substring(5).trim() + ")."; break; }
                    if (captcha) { out.why = "TikTok wants a check: solve it here on the tablet (tap the notice), or open TikLive on the phone."; break; }
                    Profile p = profiles.get(key);
                    if (p == null) break;
                    long now = SystemClock.elapsedRealtime();
                    if (fresh && p.user != null && "ready".equals(state)) break;
                    // The posts come a moment after the page: wait for them up to 8 s after the account itself.
                    if (!fresh && p.user != null && (p.postsSeen || now - p.userAt > 8000 || p.user.isPrivate)) break;
                    // No account after the page finished loading: TikTok has no such name (or showed something else).
                    if (p.user == null && "ready".equals(state) && now - start > 12_000) { out.why = "TikTok showed no account @" + user + "."; break; }
                }
                sleepWait(500);
            }
            if (!fresh) profileFallbacks(user, key, my, end);
            synchronized (lock) {
                Profile p = profiles.get(key);
                if (p != null && p.user != null) return answerOf(p, out);
            }
            if (out.why.isEmpty()) out.why = "TikTok's page for @" + user + " did not load in time.";
            return out;
        } finally { leave(); }
    }

    /**
     * Round 12 F28 (wish 2): when the profile page gave no account, TikTok's api/user/detail is asked once through the
     * page; when it gave the account but no posts, api/post/item_list once. Each only with time left inside the
     * tablet's wait, never during a check or a pause, and only while the page is still this request's. Fails soft: the
     * old message stays. Not tested against TikTok (the log says what each answered).
     */
    private void profileFallbacks(String user, String key, int my, long end) {
        Profile p;
        synchronized (lock) {
            if (job != my || captcha || backoff.active(SystemClock.elapsedRealtime())) return;
            p = profiles.get(key);
        }
        if (p == null) return;
        long left = end - SystemClock.elapsedRealtime();
        if (p.user == null && left > 6000) {
            String[] a = apiCall("GET", TikTokWeb.userDetailUrl(common(false), user), "", true, Math.min(8000, left - 1000));
            int http = a == null ? 0 : parseInt(a[0]);
            refusedBy(http, "profile");
            try { if (a != null && a[1].trim().startsWith("{")) onData("user-api", "", a[1]); } catch (Exception ignored) { }
            synchronized (lock) { p = profiles.get(key); }
            Diag.log("profile @" + user + ": user detail asked (http " + http + (a == null ? ", no answer" : ", " + a[2]) + ")"
                    + (p != null && p.user != null ? ": found" : ": nothing"));
            left = end - SystemClock.elapsedRealtime();
        }
        if (p != null && p.user != null && !p.postsSeen && !p.user.isPrivate && p.user.videos != 0 && !p.user.secUid.isEmpty()
                && left > 9000 && !captcha && !backoffActive()) {
            ProfileAnswer pa = fetchPostsApi(user, p, "0", Math.min(12_000, left - 1000), new ProfileAnswer());
            Diag.log("profile @" + user + ": posts asked after the page gave none: " + pa.posts.size() + (pa.why.isEmpty() ? "" : " (" + pa.why + ")"));
        }
    }

    /** The most posts one answer hands the tablet (its profile screen keeps 300). */
    static final int MAX_POSTS_ANSWER = 300;

    private static ProfileAnswer answerOf(Profile p, ProfileAnswer out) {
        out.user = p.user;
        out.posts = new ArrayList<>();
        for (TikTokWeb.Post post : p.posts.values()) { if (out.posts.size() >= MAX_POSTS_ANSWER) break; out.posts.add(post); }
        out.cursor = p.cursor;
        out.more = p.more;
        return out;
    }

    /**
     * More posts of a creator whose profile was read: TikTok's own api/post/item_list asked through the phone's page
     * (signed there). One request per call; nothing is asked again by itself. Every step is timed against
     * {@code waitMs} in all (review L4: the tablet waits 35 s, so the phone answers within that even when it must read
     * the profile again first).
     */
    public ProfileAnswer morePosts(String user, String cursor, long waitMs) {
        ProfileAnswer out = new ProfileAnswer();
        long end = SystemClock.elapsedRealtime() + waitMs;
        String key = user.toLowerCase(java.util.Locale.ROOT);
        String bo = backoffText();
        if (bo != null) { out.why = bo; out.backoff = true; return out; }
        Profile p;
        synchronized (lock) { p = profiles.get(key); }
        if (p == null || p.user == null || p.user.secUid.isEmpty()) {
            ProfileAnswer first = userProfile(user, Math.min(20_000, waitMs - 8000));
            if (first.user == null) { out.why = first.why; out.backoff = first.backoff; return out; }
            synchronized (lock) { p = profiles.get(key); }
            if (p == null || p.user == null || p.user.secUid.isEmpty()) { out.why = "TikTok did not say which account this is."; return out; }
        }
        long left = end - SystemClock.elapsedRealtime();
        if (left < 4000 || !ensurePage(Math.min(15_000, left - 3000))) {
            out.why = left < 4000 ? "TikTok was slow: scroll again for more posts." : "The phone's TikTok page is not open (try again).";
            return out;
        }
        left = end - SystemClock.elapsedRealtime();
        if (left < 2000) { out.why = "TikTok was slow: scroll again for more posts."; return out; }
        return fetchPostsApi(user, p, cursor, Math.min(left, 15_000), out);
    }

    /**
     * TikTok's own api/post/item_list for this profile (one request, signed in the page), its posts added to {@code p}.
     * Round 12 F28: also used when the profile page itself brought no posts.
     */
    private ProfileAnswer fetchPostsApi(String user, Profile p, String cursor, long ms, ProfileAnswer out) {
        String url = TikTokWeb.itemListUrl(common(false), p.user.secUid, cursor);
        String[] a = apiCall("GET", url, "", true, ms);
        if (a == null) { out.why = "TikTok did not answer the phone in time."; return out; }
        int http = parseInt(a[0]);
        refusedBy(http, "posts");
        JSONObject o = null;
        try { if (a[1].trim().startsWith("{")) o = new JSONObject(a[1]); } catch (Exception ignored) { }
        Diag.log("more posts @" + user + ": http " + http + ", " + (o == null ? "no data" : "status " + TikTokWeb.statusCode(o)) + " (" + a[2] + ")");
        if (o == null) { out.why = http == 200 ? "TikTok gave the phone an empty answer (it may want a check)." : "TikTok answered " + http + "."; return out; }
        List<TikTokWeb.Post> list = TikTokWeb.parseItemList(o);
        synchronized (lock) {
            addPosts(p, list);
            p.cursor = o.optString("cursor", p.cursor);
            p.more = o.optBoolean("hasMore", false);
            if (!list.isEmpty()) p.postsSeen = true;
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
                long now = SystemClock.elapsedRealtime();
                if (backoff.active(now)) {
                    // Round 12 F6: the first accounts page (a page the owner asked for) may open during a "too many" pause
                    // with no check in it, at most once per 20 s; later pages (TikTok's API) stay paused.
                    if (from > 0 || captcha || !TikTokWeb.Backoff.mayOpenPage(backoff.why(), backoff.checkSeen(), now, ownPageAt)) {
                        out.why = TikTokWeb.backoffWords(backoff.why(), backoff.leftMs(now)); return out;
                    }
                    ownPageAt = now;
                    Diag.log("accounts page opened during a feed pause (" + backoff.why() + ")");
                }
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
                        if (captcha) { out.why = "TikTok wants a check: solve it here on the tablet (tap the notice), or open TikLive on the phone."; break; }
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
                        refusedBy(parseInt(a[0]), "accounts");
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
     * Follow or unfollow a creator as the signed-in owner, only on the owner's own press on the tablet. {@code nonce}:
     * that press's id ("" from an older tablet): the same press again (a connection the tablet's HTTP stack sent again)
     * gets the first answer and changes nothing.
     * <p>Always on this account's own profile page, loaded now (review H1: never what was kept, never a page another
     * request left open, and every step checks the page is still that one). Following presses the profile's own Follow
     * button (TikTok's own code makes the request), checked by its answer; one real tap only when the script click made
     * no request and the button still says Follow; the page-signed request (it names the account by its id) only when
     * neither changed anything. Never a second way while a request may be on its way (M5). Unfollowing uses that
     * request. A follow is TikLive's own only when the account was positively not followed before (M4).
     * <p>Answers "following-new" / "requested-new" (TikLive made it), "following-unsure" / "requested-unsure" (now
     * following, but nobody could tell whether it already was: the tablet never undoes it), "not-following",
     * "following" (an unfollow TikTok did not take), "already", "not-signed-in", "rejected:CODE:words", "unknown" (it may
     * have changed: look at TikTok), "page-moved" / "slow" (nothing was pressed or nothing changed), "busy", "backoff",
     * "no-profile", "empty" / "bad-answer" / "http:N".
     */
    private final Object followTurn = new Object();     // one follow at a time (two quick presses never interleave)
    private final TikTokWeb.Recent followPresses = new TikTokWeb.Recent(20, 3 * 60_000L);   // hold followTurn
    /**
     * Round 16 (F5 b, Tj's log 2026-12-21: two follows 131 s apart and TikTok showed its check): follows are spaced at
     * least this far apart. A guess from one log; lower it here if TikTok allows more. Held under followTurn.
     */
    static final long FOLLOW_GAP_MS = 120_000L;
    private long lastFollowAt = -10 * 60_000L;

    /** Seconds still to wait before the next follow (0 = go), pure, unit-tested. */
    static int followWaitS(long now, long last, long gap) {
        long left = last + gap - now;
        return left <= 0 ? 0 : (int) Math.max(1, (left + 999) / 1000);
    }

    public String follow(String user, boolean on, long waitMs) { return follow(user, on, waitMs, ""); }

    public String follow(String user, boolean on, long waitMs, String nonce) {
        synchronized (followTurn) {
            String press = nonce == null || nonce.isEmpty() ? "" : nonce + (on ? "+" : "-") + user.toLowerCase(java.util.Locale.ROOT);
            String again = followPresses.get(press, SystemClock.elapsedRealtime());
            if (again != null) {
                Diag.log("follow @" + user + ": the same press again, answered as the first (" + again + ")");
                return again;
            }
            String r = followInner(user, on, waitMs);
            followPresses.put(press, r, SystemClock.elapsedRealtime());
            return r;
        }
    }

    private String followInner(String user, boolean on, long waitMs) {
        if (!signedIn()) return "not-signed-in";
        if (manualBusy()) return "busy";
        if (backoffActive()) return "backoff";
        long end = SystemClock.elapsedRealtime() + waitMs;
        enter();                         // chat() never takes the page during the follow
        try {
            // This account's own page, loaded now: its data and its button say how things are now (H1, M3, M4).
            ProfileAnswer pa = userProfile(user, Math.min(20_000, waitMs - 10_000), true);
            if (pa.user == null) return pa.backoff || backoffActive() ? "backoff" : "no-profile";
            final int my = pa.job;
            TikTokWeb.User u = pa.user;
            if (u.id.isEmpty()) return "no-profile";
            if (backoffActive()) return "backoff";           // the page showed a check
            if (!onProfileNow(my, user)) return jobNow() == my ? "slow" : "page-moved";     // not loaded in time / taken
            JSONObject st = followButton(user, my, 4000);
            int button = st == null ? -1 : TikTokWeb.buttonFollowState(st.optString("text"), st.optString("e2e"));
            String r;
            if (on) {
                int before = TikTokWeb.stateBeforeFollow(u.relation, button);
                Diag.log("follow @" + user + ": before, relation " + u.relation + ", button " + button + (st == null ? " (not found)" : ""));
                if (before == 1) return "already";            // followed already (by hand or otherwise): nothing is touched
                int wait = followWaitS(SystemClock.elapsedRealtime(), lastFollowAt, FOLLOW_GAP_MS);
                if (wait > 0) { Diag.log("follow @" + user + ": spaced, " + wait + " s to go"); return "too-soon:" + wait; }
                lastFollowAt = SystemClock.elapsedRealtime();
                int[] b4 = {before};
                r = followByButton(user, my, button == 0 ? st : null, end, b4);
                if ("already".equals(r)) return r;
                if (r == null) r = followRequest(user, u, true, end);    // the button changed nothing: the request, once
                r = TikTokWeb.followOutcome(r, b4[0]);
            } else {
                // Nothing to undo when TikTok's data or the button positively says it is not followed.
                if (u.relation == 0 || button == 0) return "already";
                r = followRequest(user, u, false, end);
            }
            synchronized (lock) { u.relation = TikTokWeb.relationAfter(r, u.relation); }     // M3: remembered whichever way
            return r;
        } finally { leave(); }
    }

    /**
     * The profile's own Follow button ({@code st}: what it said, null when it does not say Follow): a script click, then
     * one real tap, measured again, only when the click made no request and the button still says Follow. Answers the
     * page's own request's answer, "following" when the button now says so after a press, "already" when it says so
     * with no press (it was only drawn late), "unknown" when a request is on its way without an answer or the button
     * cannot be read after a press, "page-moved" / "slow" when nothing changed, or null when nothing was pressed or
     * nothing changed (then the request may be made once). {@code before}: set to -1 when the button changed by
     * itself (the state before is then not known, so the request's follow is never taken for TikLive's own).
     */
    private String followByButton(String user, int my, JSONObject st, long end, int[] before) {
        if (st == null) return null;
        int seq0, start0;
        synchronized (lock) { seq0 = followSeq; start0 = followStartSeq; }
        JSONObject click = pageAsk("__tlFollowClick", 2000, user);
        boolean pressed = click == null || click.optBoolean("clicked");      // no answer: it may have clicked
        if (pressed) {
            String r = followAnswerAfter(seq0, start0, 4000);
            if (r != null) { Diag.log("follow @" + user + " (button): " + r); return unreadableAgain(r, user, my); }
        }
        if (!onProfileNow(my, user)) return pressed ? "unknown" : "page-moved";
        JSONObject again = followButton(user, my, 2000);
        int now = again == null ? -1 : TikTokWeb.buttonFollowState(again.optString("text"), again.optString("e2e"));
        if (now == 1) {
            Diag.log("follow @" + user + " (button): it says following now" + (pressed ? "" : ", with no press: already followed"));
            return pressed ? "following" : "already";
        }
        if (now != 0) {
            if (pressed) return "unknown";
            before[0] = -1;                               // it changed by itself: what it said before proves nothing
            return null;
        }
        // Still says Follow and no request came: the script click was ignored. One real tap, while this page is open.
        if (SystemClock.elapsedRealtime() > end - 9000) return "slow";
        JSONObject at = again.optJSONObject("at");
        if (at == null || !tapAt(at, () -> onProfileNow(my, user))) return onProfileNow(my, user) ? null : "page-moved";
        String r = followAnswerAfter(seq0, start0, 4000);
        if (r != null) { Diag.log("follow @" + user + " (tap): " + r); return unreadableAgain(r, user, my); }
        if (!onProfileNow(my, user)) return "unknown";
        JSONObject third = followButton(user, my, 2000);
        int after = third == null ? -1 : TikTokWeb.buttonFollowState(third.optString("text"), third.optString("e2e"));
        if (after == 1) { Diag.log("follow @" + user + " (tap): it says following now"); return "following"; }
        return after == 0 ? null : "unknown";       // still says Follow: neither press changed anything
    }

    /**
     * Round 16 (F5 a, Tj's log: "an answer it could not read (empty)"): TikTok's own request came back empty or unreadable.
     * The follow may well have worked, so the button is read again (never a second request, never a tap): "following"
     * when it says so, otherwise "unknown".
     */
    private String unreadableAgain(String r, String user, int my) {
        if (!TikTokWeb.followUnreadable(r)) return r;
        if (!onProfileNow(my, user)) return "unknown";
        sleepWait(1200);
        JSONObject st = followButton(user, my, 2000);
        int now = st == null ? -1 : TikTokWeb.buttonFollowState(st.optString("text"), st.optString("e2e"));
        Diag.log("follow @" + user + ": answer was " + r + ", the button now says " + (now == 1 ? "following" : now == 0 ? "follow" : "nothing readable"));
        return now == 1 ? "following" : "unknown";
    }

    /** The page-signed follow request (it names the account by its id, so it cannot follow anyone else). */
    private String followRequest(String user, TikTokWeb.User u, boolean on, long end) {
        long left = end - SystemClock.elapsedRealtime();
        if (left < 4000) return "slow";
        if (!ensurePage(Math.min(5000, left - 3000))) return "busy";
        left = end - SystemClock.elapsedRealtime();
        if (left < 2000) return "slow";
        String[] a = apiCall("POST", TikTokWeb.followUrl(common(false), u.id, u.secUid, on), "", true, Math.min(15_000, left));
        String r = a == null ? "unknown" : TikTokWeb.followResult(parseInt(a[0]), a[1], on);
        if (a != null) refusedBy(parseInt(a[0]), "follow");
        Diag.log((on ? "follow" : "unfollow") + " @" + user + " (request): " + r + (a == null ? "" : " http " + a[0] + " " + a[2]));
        return r;
    }

    /**
     * The profile's own follow button ({page, found, text, e2e, at}) while this account's page is the one this request
     * opened; asked again until bridge.js finds it (it may draw a moment after the data), at most {@code ms}.
     */
    private JSONObject followButton(String user, int my, long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (onProfileNow(my, user)) {
            JSONObject o = pageAsk("__tlFollowState", Math.max(500, Math.min(1500, end - SystemClock.elapsedRealtime())), user);
            if (o != null && o.optBoolean("found")) return o;
            if (SystemClock.elapsedRealtime() + 700 > end) break;
            sleepWait(700);
        }
        return null;
    }

    /**
     * The answer of the page's own follow request made after {@code seq0}: waits {@code ms}, and 8 s more (once) when the
     * page started one meanwhile; "unknown" when one started but no answer came (it may have gone: no second way); null
     * when the page made no request at all.
     */
    private String followAnswerAfter(int seq0, int start0, long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        boolean extended = false;
        synchronized (lock) {
            while (followSeq == seq0) {
                if (followStartSeq != start0 && !extended) { extended = true; end = SystemClock.elapsedRealtime() + 8000; }
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                try { lock.wait(Math.min(500, left)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return "unknown"; }
            }
            if (followSeq != seq0) return TikTokWeb.followResult(200, followAnswer, true);
            return followStartSeq != start0 ? "unknown" : null;
        }
    }

    /** The page is still the one request {@code my} opened, loaded with no check, and on this account's own profile. */
    private boolean onProfileNow(int my, String user) {
        synchronized (lock) {
            if (job != my || !("profile:" + user.toLowerCase(java.util.Locale.ROOT)).equals(page) || captcha
                    || state.startsWith("loading") || state.startsWith("error")) return false;
        }
        return TikTokWeb.isProfileOf(curUrl, user);
    }

    // ---------------------------------------------------------------- sending chat (review M1, M2, L5, L6, L7)

    /** One send at a time: a second press waits for the first (at most 40 s), then is checked against it. */
    private final java.util.concurrent.locks.ReentrantLock sendTurn = new java.util.concurrent.locks.ReentrantLock();
    // Hold sendTurn. By press id: the same press again (an HTTP retry) gets the first answer. By creator and words, for
    // an older tablet that sends no id: the same words again within 30 s of a send that may have gone are not sent.
    private final TikTokWeb.Recent sendPresses = new TikTokWeb.Recent(30, 3 * 60_000L);
    private final TikTokWeb.Recent sendTexts = new TikTokWeb.Recent(10, 30_000L);

    /**
     * The answer for a send that repeats an earlier one (see sendPresses / sendTexts), or null. No page work, so the
     * phone answers at once; while a send runs, {@link #sendChat} checks again once it has the turn.
     */
    public String chatRepeat(String nonce, String user, String text) {
        if (!sendTurn.tryLock()) return null;
        try { return repeatOf(nonce, user, text, SystemClock.elapsedRealtime()); } finally { sendTurn.unlock(); }
    }

    private String repeatOf(String nonce, String user, String text, long now) {
        if (nonce != null && !nonce.isEmpty()) return sendPresses.get(nonce, now);      // a newer tablet: the same press only
        String last = sendTexts.get(TikTokWeb.chatKey(user, text), now);
        return last != null && TikTokWeb.chatMayHavePosted(last) ? "repeat:" + last : null;
    }

    /**
     * Sends one chat message to this creator's live (the owner's one press on the tablet; never posted twice). The page
     * must already be on their live ({@link #liveReady}). Round 24: the page's own chat box comes first: the text is typed
     * there, then a real Enter key, then a real tap on its send button, then one click from script. TikTok's own code then
     * makes the request, on the host and with the fields and the signature TikTok expects, and its answer is read. Each next
     * way only while the box positively still holds the text and the message has not shown in the chat, and every step only
     * while the page is still this creator's live that the send started on (M1). Only when the box positively sent nothing
     * ({@link TikTokWeb#boxSentNothing}) does the phone ask TikTok itself, once, as TikTok's page would.
     * {@code nonce}: the press's id ("" from an older tablet). {@code deadline}: when the tablet stops waiting
     * (elapsedRealtime): steps that cannot finish by then are not started (L5).
     * Answers "sent" (only when TikTok said so, or the message came back in the live's chat), "went" (the page took it: its
     * box emptied, but TikTok's answer was not seen), "no-word" (TikTok answered the page's request with nothing), "unknown"
     * (it may have gone), "check" / "check-after" (TikTok shows a check: nothing posted / it was on its way), "not-signed-in",
     * "rejected:CODE:words", "typed[:words]", "no-box", "box-off[:words]" (the box is there but closed for this account),
     * "empty" / "bad-answer" / "http:N" (TikTok refused the phone's request), "page-moved" (the page moved on before anything
     * that could send went), "slow" (stopped in time: nothing went), "busy-sending" (another message is still on its way),
     * "repeat:RESULT" (the same words a moment ago: not sent again).
     */
    public String sendChat(String user, String roomId, String text, String nonce, long deadline) {
        long wait = Math.min(40_000, deadline - SystemClock.elapsedRealtime() - 2000);
        try {
            if (wait <= 0 || !sendTurn.tryLock(wait, java.util.concurrent.TimeUnit.MILLISECONDS)) return "busy-sending";
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); return "busy-sending"; }
        try {
            String again = repeatOf(nonce, user, text, SystemClock.elapsedRealtime());
            if (again != null) {
                Diag.log("chat send: the same " + (nonce == null || nonce.isEmpty() ? "words" : "press") + " again, not sent again (" + again + ")");
                return again;
            }
            String r;
            enter();                     // chat() for another creator now answers "busy" instead of taking the page (M1)
            try { r = sendChatInner(user, roomId, text, deadline); } finally { leave(); }
            long now = SystemClock.elapsedRealtime();
            sendPresses.put(nonce, r, now);
            sendTexts.put(TikTokWeb.chatKey(user, text), r, now);
            return r;
        } finally { sendTurn.unlock(); }
    }

    private String sendChatInner(String user, String roomId, String text, long deadline) {
        lastSendSeen = false;
        final int my, seq0;
        final long t0 = SystemClock.elapsedRealtime();
        String room = roomId;
        synchronized (lock) {
            // The page that liveReady opened, still this creator's live: its owner number is kept, and every step below
            // checks it, so nothing is typed or tapped on a page another request has opened since.
            if (!("user:" + user).equals(page) || !"ready".equals(state)) return "page-moved";
            my = job;
            seq0 = chatSeq;
            if (room == null || room.isEmpty()) room = roomIdFor(user);
        }
        if (captcha) return "check";
        if (!onLiveNow(my, user)) return "page-moved";
        String res = null;
        // The chat box takes up to about 25 s (typing, then up to three ways, each watched for a few seconds).
        if (deadline - t0 >= 15_000) {
            boolean[] wide = {false};
            try { res = sendByBox(user, text, my, seq0, deadline, wide); }
            finally { if (wide[0]) layoutPage(PAGE_W, PAGE_H); }
            Diag.log("chat send (the page's chat box): " + res + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            if (!TikTokWeb.boxSentNothing(res)) return confirm(res, seq0, text, user, t0, deadline);
            // A check that came up instead (the page asks for it before it sends): the phone's own request would only meet it too.
            if (captcha || lookForCheck(1200)) return confirm(res, seq0, text, user, t0, deadline);
            String clear = clearedForRequest(res, user, my);
            if (clear != null) return confirm(clear, seq0, text, user, t0, deadline);
        } else Diag.log("chat send: no time for the page's chat box, asking TikTok directly");
        // Round 24: nothing was sent through the box: the phone's own request, once, as TikTok's page makes it (the page's own
        // webcast host, a JSON body). It names the room, so it can only reach this live, and its answer says why when refused.
        if (room == null || room.isEmpty()) { Diag.log("chat send: no room id known, so TikTok was not asked directly"); return res == null ? "slow" : confirm(res, seq0, text, user, t0, deadline); }
        long left = deadline - SystemClock.elapsedRealtime() - 3500;             // 3 s after it to look for it in the chat
        if (left < 2500) return res == null ? "slow" : res;
        if (!onLiveNow(my, user)) return res == null ? "page-moved" : confirm(res, seq0, text, user, t0, deadline);
        long now = System.currentTimeMillis();
        String url = TikTokWeb.chatUrl(webcastBase(), common(true), room, text, now);
        String[] a = apiCall("POST", url, TikTokWeb.chatBody(room, text, now), 2, Math.min(9000, left), -1);
        String r = a == null ? "unknown" : TikTokWeb.chatResult(parseInt(a[0]), a[1]);
        if (a != null && parseInt(a[0]) == 429) noteRefused("http:429", "chat");
        Diag.log("chat send (the phone's own request to " + webcastBase() + "): " + r + (a == null ? " (no answer)"
                : ", " + TikTokWeb.chatAnswerText(parseInt(a[0]), a[1]) + ", " + a[2]));
        // TikTok's words beside the box say more than "refused" does: a closed box keeps its own words unless TikTok gave a code.
        if (res != null && res.startsWith("box-off") && ("empty".equals(r) || "bad-answer".equals(r) || r.startsWith("http:"))) r = res;
        return confirm(r, seq0, text, user, t0, deadline);
    }

    /**
     * Round 24: before the phone asks TikTok itself: the words leave the page's box (so the page can never send them later as
     * well) and no chat request of the page started since. Null when the way is free; else the result to answer.
     */
    private String clearedForRequest(String boxResult, String user, int my) {
        if (!"typed".equals(boxResult)) return null;                              // nothing was typed anywhere
        int[] before = pageSeqs();
        JSONObject c = pageAsk("__tlChatClear", 1500, user);
        if (c == null || c.optInt("n", -1) != 0 || !onLiveNow(my, user)) return "typed";
        synchronized (lock) {
            // A request the page made meanwhile after all (it was slow): the message is on its way, so nothing more is sent.
            return chatStartSeq != before[1] || chatSendSeq != before[0] || chatStartSeq != sendStart0 ? "unknown" : null;
        }
    }
    private int sendStart0;              // the page's chat requests started when the send began (sendTurn, read under lock)
    private long sendT0;                 // and when (sendTurn)

    /** The room id of this creator's live, from the lives the phone read (the live page, the feed); "" when unknown. Hold lock. */
    private String roomIdFor(String user) {
        for (Room r : found.values()) if (r.user.equalsIgnoreCase(user) && !r.roomId.isEmpty()) return r.roomId;
        for (Room r : feed.values()) if (r.user.equalsIgnoreCase(user) && !r.roomId.isEmpty()) return r.roomId;
        return "";
    }

    /** The page is still the one request {@code my} opened, loaded with no check, and on this creator's own live. */
    private boolean onLiveNow(int my, String user) {
        synchronized (lock) {
            if (job != my || !("user:" + user).equals(page) || captcha || state.startsWith("loading") || state.startsWith("error")) return false;
        }
        return TikTokWeb.isLiveOf(curUrl, user);
    }

    /**
     * The end of a send. When the message may be in the live, up to 4 s for it to come back in the live's chat (read on the
     * same page): then it is "sent" whatever TikTok's answer was. When it is not, the page is looked at once for TikTok's
     * check (round 24), which is what often stands behind a refused or unanswered message.
     */
    private String confirm(String res, int seq0, String text, String user, long t0, long deadline) {
        if (TikTokWeb.chatMayHavePosted(res)) {
            long ms = Math.max(500, Math.min("sent".equals(res) ? 3000 : 4000, deadline - SystemClock.elapsedRealtime() - 1500));
            long end = SystemClock.elapsedRealtime() + ms;
            for (long left = ms; left > 0 && seenInChat(seq0, text, left); left = end - SystemClock.elapsedRealtime()) {
                if (seenAsOwn(text, t0)) { lastSendSeen = true; break; }
                sleepWait(500);                                // another viewer said the same words: ours may still come
            }
            Diag.log("chat send: " + res + (lastSendSeen ? ", seen in the live's chat" : ", not seen in the chat yet"));
            if (lastSendSeen) return "sent";
        }
        if ("sent".equals(res)) return res;
        String r = TikTokWeb.withCheck(res, lookForCheck(1200));
        if (!r.equals(res)) Diag.log("chat send: TikTok shows a check now (" + res + " -> " + r + ")");
        return r;
    }

    /** Round 24: looks at the open page now for TikTok's check (bridge.js reports a change to {@link Js#state} first). */
    private boolean lookForCheck(long ms) {
        JSONObject o = pageAsk("__tlCheckLook", ms);
        return captcha || (o != null && o.optBoolean("cap"));
    }

    /** Round 24: the words that came back are not another viewer's (TikTok's socket names who said each line). */
    private boolean seenAsOwn(String text, long t0) {
        JSONObject o = pageAsk("__tlChatSeen", 1200, text, accountName(), Long.toString(SystemClock.elapsedRealtime() - t0 + 500));
        return o == null || !"other".equals(o.optString("seen"));
    }

    /** Whether the message shows in the live's chat (a line after number {@code seq0} with these words), within {@code ms}. */
    private boolean seenInChat(int seq0, String text, long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        String t = text.trim();
        synchronized (lock) {
            while (true) {
                for (ChatLine l : chatLines) if (l.seq > seq0 && l.text.trim().equals(t)) return true;
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) return false;
                try { lock.wait(Math.min(300, left)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
        }
    }

    /** Whether the last message sent showed up in the live's chat afterwards. */
    public boolean lastSendSeen() { return lastSendSeen; }

    private String sendByBox(String user, String text, int my, int seq0, long deadline, boolean[] wide) {
        synchronized (lock) { sendStart0 = chatStartSeq; }
        sendT0 = SystemClock.elapsedRealtime();
        JSONObject prep;
        long boxBy = SystemClock.elapsedRealtime() + 6000;
        while (true) {
            if (!onLiveNow(my, user)) return "page-moved";
            prep = pageAsk("__tlChatPrep", 3000, text, user);
            if (prep == null) return "unknown-page";               // no answer: nothing was sent (at most typed)
            if (!prep.optBoolean("page")) return "page-moved";      // not this creator's live: nothing was typed
            if (prep.optBoolean("hidden") && !wide[0]) {
                // Round 24: the page has its box but leaves it out at this page size (a narrow window): a desktop's width.
                wide[0] = true;
                float d = app.getResources().getDisplayMetrics().density;
                Diag.log("chat send: the page hides its chat box at " + prep.optInt("vw") + "x" + prep.optInt("vh") + ", laid out wider");
                layoutPage(Math.round(1280 * d), Math.round(900 * d));
                sleepWait(700);
                continue;
            }
            if (prep.optBoolean("box") && !prep.optBoolean("hidden")) break;
            // Round 24: the page draws its chat a moment after it has loaded: asked again for a few seconds (nothing was typed).
            if (SystemClock.elapsedRealtime() > boxBy) break;
            sleepWait(700);
        }
        Diag.log("chat send: page " + prep.optInt("vw") + "x" + prep.optInt("vh") + ", box " + (prep.optBoolean("box") ? prep.optString("name")
                + (prep.optBoolean("hidden") ? " (not shown)" : "") : prep.optBoolean("off") ? "closed" : "none") + ", typed " + prep.optInt("typed", 0) + " of " + text.length()
                + ", send button " + (prep.has("send") ? prep.optString("sendName") : "none") + (prep.has("error") ? ", " + prep.optString("error") : ""));
        if (!prep.optBoolean("box")) {
            if (prep.optBoolean("off")) { String says = prep.optString("says").replace(':', ' ').trim(); return says.isEmpty() ? "box-off" : "box-off:" + says; }
            return prep.optBoolean("login") ? "not-signed-in" : "no-box";
        }
        if (prep.optInt("typed", 0) == 0) return "no-box";
        String[] toast = {""};
        sleepWait(250);                                         // the page takes the words in (its send button wakes up)
        // 1. A real Enter key into the focused box, only while this is still the creator's live (checked on the main
        // thread in the same moment the key goes).
        // Round 24: every way is judged against the counters from before the first one, so a request of the page that starts late
        // (after the look that found nothing) is always seen before the next way goes.
        final int[] seqs = pageSeqs();
        boolean went = runOnMainIf(() -> onLiveNow(my, user), () -> {
            web.requestFocus();
            long t = SystemClock.uptimeMillis();
            web.dispatchKeyEvent(new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0));
            web.dispatchKeyEvent(new android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0));
        }, 1500);
        if (!went) return "page-moved";                         // typed only, never sent: that page is gone
        String r = boxOutcome(seqs, seq0, text, user, "enter", toast);
        if (r != null) return r;
        // 2. A real tap on the send button, measured again now (only while the box still holds the text).
        if (deadline - SystemClock.elapsedRealtime() < 9000) return typed(toast);
        JSONObject send = pageAsk("__tlChatSend", 1500, user);
        int n = send == null ? Integer.MIN_VALUE : send.optInt("n", Integer.MIN_VALUE);
        if (n == 0) { Diag.log("chat send route: enter (the box emptied late)"); return "went"; }
        if (n < 0) return "unknown";                            // the box or the page went after Enter: it may have gone
        if (captcha) return typed(toast);                       // round 24: a check covers the page: nothing is tapped on it
        JSONObject at = send.optJSONObject("send");
        if (at != null) {
            if (tapAt(at, () -> onLiveNow(my, user) && !startedSince(seqs))) {
                r = boxOutcome(seqs, seq0, text, user, "tap", toast);
                if (r != null) return r;
            } else if (startedSince(seqs)) {
                r = pageOutcome(seqs, 2500, "enter (late)");
                return r != null ? r : "unknown";
            } else if (!onLiveNow(my, user)) {
                return captcha ? typed(toast) : "unknown";      // the page moved on after Enter: Enter's outcome is not known
            }
        }
        // 3. One event from script: a click on the send button (Enter when it has none).
        if (deadline - SystemClock.elapsedRealtime() < 7000) return typed(toast);
        JSONObject synth = pageAsk("__tlChatSynth", 1500, user, Integer.toString(prep.optInt("starts")));
        if (synth != null && !synth.optBoolean("did") && !onLiveNow(my, user)) return captcha ? typed(toast) : "unknown";
        r = boxOutcome(seqs, seq0, text, user, "script", toast);
        return r != null ? r : typed(toast);
    }

    private static String typed(String[] toast) {
        String w = toast[0] == null ? "" : toast[0].trim();
        return w.isEmpty() ? "typed" : "typed:" + w.replace(':', ' ');
    }

    /** Whether the page has started a chat request since {@code seqs}. */
    private boolean startedSince(int[] seqs) { synchronized (lock) { return chatStartSeq != seqs[1]; } }

    /** The page's own chat request counters now: {answers, started}. */
    private int[] pageSeqs() { synchronized (lock) { return new int[]{chatSendSeq, chatStartSeq}; } }

    /**
     * After one real way of sending went: the page's own chat request's answer when it made one; "went" when the box
     * emptied, "sent" when the message shows in the live's chat; "unknown" when its request got no answer in time, or the box
     * could not be read (the page moved on, the box went); null only when the box positively still holds the text,
     * nothing was seen on its way and the message is not in the chat 2 s later (the next way may be tried: L7).
     */
    private String boxOutcome(int[] seqs, int seq0, String text, String user, String how, String[] toast) {
        String r = pageOutcome(seqs, 2500, how);
        if (r != null) return r;
        JSONObject left = pageAsk("__tlChatLeft", 1500, user);
        int n = left == null ? Integer.MIN_VALUE : left.optInt("n", Integer.MIN_VALUE);
        if (left != null) toast[0] = left.optString("toast", "");
        // Round 24: an emptied box says that the page took the message, not that TikTok did.
        if (n == 0) { Diag.log("chat send route: " + how + " (the box emptied)"); String late = pageOutcome(seqs, 1500, how); return late != null ? late : "went"; }
        if (n < 0) { Diag.log("chat send route: " + how + ", the box could not be read after it (" + (n == Integer.MIN_VALUE ? "no answer" : n) + ")"); return "unknown"; }
        // The box still holds the text. TikTok may keep it until its server answers, or send it a way the page's
        // requests do not show: the live's chat is watched 2 s more before any next way.
        if (seenInChat(seq0, text, 2000)) {
            // Round 24: somebody else's same words say nothing about ours: then it is not known, and nothing more is sent.
            boolean own = seenAsOwn(text, sendT0);
            Diag.log("chat send route: " + how + (own ? " (seen in the live's chat)" : " (another viewer said the same words)"));
            return own ? "sent" : "unknown";
        }
        return pageOutcome(seqs, 0, how);                       // a request that started meanwhile is still waited for
    }

    /**
     * The page's own chat request since {@code seqs}: its answer ("empty" / "bad-answer" read as "no-word": it was handed
     * to TikTok once); waits {@code ms} for one, and 8 s more (once) when one started; "unknown" when one started but no
     * answer came; null when the page made none.
     */
    private String pageOutcome(int[] seqs, long ms, String how) {
        long end = SystemClock.elapsedRealtime() + ms;
        boolean extended = false;
        synchronized (lock) {
            while (chatSendSeq == seqs[0]) {
                if (chatStartSeq != seqs[1] && !extended) { extended = true; end = SystemClock.elapsedRealtime() + 8000; }
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                try { lock.wait(Math.min(500, left)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return "unknown"; }
            }
            if (chatSendSeq != seqs[0]) {
                String r = TikTokWeb.chatResult(chatSendHttp, chatSendAnswer);
                Diag.log("chat send route: " + how + ", the page's request: " + r + ", " + TikTokWeb.chatAnswerText(chatSendHttp, chatSendAnswer));
                return "empty".equals(r) || "bad-answer".equals(r) ? "no-word" : r;
            }
            if (chatStartSeq != seqs[1]) {
                Diag.log("chat send route: " + how + ", the page's request got no answer in time");
                return "unknown";                               // on its way: never sent a second time
            }
            return null;
        }
    }

    /**
     * A real (trusted) tap on the page at an element's place as bridge.js measured it ({x, y, vw, vh} in CSS pixels),
     * only while {@code still} holds on the main thread in the same moment. Whether it was tapped.
     */
    private boolean tapAt(JSONObject at, Get<Boolean> still) {
        final double vw = at.optDouble("vw", 0), vh = at.optDouble("vh", 0), x = at.optDouble("x", -1), y = at.optDouble("y", -1);
        if (vw <= 0 || vh <= 0 || x < 0 || y < 0 || x > vw || y > vh) return false;
        return runOnMainIf(() -> web.getWidth() > 0 && web.getHeight() > 0 && Boolean.TRUE.equals(still.get()), () -> {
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
        }, 1500);
    }

    /**
     * Runs {@code r} on the main thread only when {@code still} holds there in the same moment (so a page another
     * request opened meanwhile never gets it), waiting at most {@code ms} for it. Whether it ran. When the main thread
     * is too busy to start it in time, it is called off and never runs later, so "not run" is always true; one that
     * started counts as run (an input that might have gone).
     */
    private boolean runOnMainIf(Get<Boolean> still, Runnable r, long ms) {
        final AtomicInteger st = new AtomicInteger();           // 0 waiting, 3 running, 1 ran, 2 not run
        final Object done = new Object();
        Runnable task = () -> {
            if (!st.compareAndSet(0, 3)) return;               // called off: too late
            boolean go;
            try { go = web != null && Boolean.TRUE.equals(still.get()); } catch (Throwable e) { go = false; }
            if (go) { try { r.run(); } catch (Throwable e) { Diag.log("page input failed: " + e); } }
            st.set(go ? 1 : 2);
            synchronized (done) { done.notifyAll(); }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) { task.run(); return st.get() == 1; }
        main.post(task);
        long end = SystemClock.elapsedRealtime() + ms;
        boolean late = false;
        synchronized (done) {
            while (true) {
                int s = st.get();
                if (s == 1 || s == 2) return s == 1;
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) {
                    if (st.compareAndSet(0, 2)) return false;     // never started: it never will
                    if (late) return true;                        // still running: counted as gone
                    late = true;
                    end = SystemClock.elapsedRealtime() + 2000;   // it runs right now: a moment more for it to end
                    left = 2000;
                }
                try { done.wait(Math.min(100, left)); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return !st.compareAndSet(0, 2) && st.get() != 2;
                }
            }
        }
    }

    /**
     * Asks bridge.js ({@code fn}(id, args...)) and waits for its answer (B.answer(id, json)), at most {@code ms}. Each ask
     * has its own random id, so an answer to an earlier ask is never read as this one's (review L6), and another frame
     * on the page cannot guess it. Null when the page did not answer.
     */
    private JSONObject pageAsk(String fn, long ms, String... args) {
        String id = "q" + Long.toHexString(rnd.nextLong());
        StringBuilder call = new StringBuilder("window.").append(fn).append(" && window.").append(fn).append('(').append(JSONObject.quote(id));
        for (String a : args) call.append(',').append(JSONObject.quote(a == null ? "" : a));
        call.append(')');
        synchronized (lock) { pageAnswers.put(id, PENDING); }
        String j;
        try {
            js(call.toString());
            j = waitFor(() -> { String v = pageAnswers.get(id); return v == PENDING ? null : v; }, ms);
        } finally {
            synchronized (lock) { pageAnswers.remove(id); }
        }
        try { return j == null ? null : new JSONObject(j); } catch (Exception e) { return null; }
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
    private String[] apiCall(String method, String url, String body, boolean sign, long ms) { return apiCall(method, url, body, sign, ms, -1); }
    private String[] apiCall(String method, String url, String body, boolean sign, long ms, int load) { return apiCall(method, url, body, sign ? 1 : 0, ms, load); }

    private static final String[] PAGE_GONE = {};

    /**
     * {@code sign}: 0 no, 1 with TikTok's signer on the page, 2 (round 24, chat) the same unless the page's own fetch signs it.
     * Round 23: {@code load} (the page load the call belongs to, {@link #loads}; -1: do not look): the wait ends at once when
     * the page is loaded anew or closed, since its answer can't come any more (it waited out its whole 9 s).
     */
    private String[] apiCall(String method, String url, String body, int sign, long ms, int load) {
        String id = "a" + ids.incrementAndGet();
        synchronized (lock) { apiPending.add(id); }       // round 12 F16: only a waited-for answer is kept
        js("window.__tlApi && window.__tlApi(" + JSONObject.quote(id) + "," + JSONObject.quote(method) + "," + JSONObject.quote(url)
                + "," + JSONObject.quote(body == null ? "" : body) + "," + sign + ")");
        String[] a;
        try { a = waitFor(() -> { String[] r = apiReplies.get(id); return r != null ? r : load >= 0 && loads != load ? PAGE_GONE : null; }, ms); }
        finally { synchronized (lock) { apiReplies.remove(id); apiPending.remove(id); } }
        return a == PAGE_GONE ? null : a;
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

    // ---------------------------------------------------------------- the shared pause (see TikTokWeb.Backoff)

    private boolean backoffActive() { synchronized (lock) { return backoff.active(SystemClock.elapsedRealtime()); } }

    /** Round 12: whether TikLive pauses its own asks now (the phone screen shows the "I passed the check" button then). */
    public boolean pauseActive() { return backoffActive(); }

    /** Round 12 F2: a check arms the pause once, when it first shows (a later scan of the same check does not). Pure. */
    static boolean armCheck(boolean was, boolean cap) { return cap && !was; }

    /**
     * Round 12 F3: an "ok" scan counts as the owner having passed the check when the page is on the phone's screen, or
     * when it is the same page the owner hid less than a minute ago (a plain change to another page does not). Pure.
     */
    static boolean ownerPassed(boolean onScreen, long sinceHidMs, String sawUrl, String url) {
        if (onScreen) return true;
        return sinceHidMs >= 0 && sinceHidMs < OWNER_PASS_MS && sawUrl != null && !sawUrl.isEmpty() && sawUrl.equals(url);
    }

    /**
     * Round 12 F3: the owner pressed "I passed the check" on the phone: the pause ends now, the check flag is cleared and
     * the page is looked at again (a check still there sets both again). A refusal soon after still doubles the pause.
     */
    public void passedCheck() {
        synchronized (lock) { backoff.clear(SystemClock.elapsedRealtime()); lock.notifyAll(); }
        captcha = false;
        checkSaid();
        js("window.__tlScanPage && window.__tlScanPage()");
        Diag.log("the owner said the check is passed: TikLive goes on");
    }

    /** What the tablet is told while TikLive pauses its own asks; null when it does not. */
    String backoffText() {
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            return backoff.active(now) ? TikTokWeb.backoffWords(backoff.why(), backoff.leftMs(now)) : null;
        }
    }

    /** {@link #backoffText}, or a plain line when the pause has just ended. */
    public String backoffWords() {
        String t = backoffText();
        return t != null ? t : "TikTok asked the phone to slow down a moment ago; try again now.";
    }

    /** TikTok refused the phone ({@code why}: "check", "http:403", "http:429") on {@code what}: TikLive's own asks pause. */
    private void noteRefused(String why, String what) {
        long now = SystemClock.elapsedRealtime(), left;
        boolean began;
        synchronized (lock) { began = !backoff.active(now); backoff.refuse(now, why); left = backoff.leftMs(now); }
        if (began) Diag.log("TikTok refused the phone (" + why + ", " + what + "): TikLive asks it for nothing more by itself for "
                + (left + 59_999) / 60_000 + " minutes");
    }

    /** An answer of one of the phone's own requests: a 403/429 pauses TikLive's own asks. */
    private void refusedBy(int http, String what) {
        if (http == 403 || http == 429) noteRefused("http:" + http, what);
    }

    /** The owner passed TikTok's check by hand on the phone's screen: a pause that the check began ends. */
    private void liftCheck() {
        boolean lifted;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            // Round 12 F3: also a "too many" pause that a check came with (TikTok often answers 403 and shows a check).
            lifted = backoff.active(now) && ("check".equals(backoff.why()) || backoff.checkSeen());
            if (lifted) backoff.clear(now);
        }
        if (lifted) Diag.log("TikTok's check was passed on the phone" + (checkPhase == 2 ? "'s page, by hand on the tablet" : "") + ": TikLive goes on");
    }

    // ---------------------------------------------------------------- round 24: TikTok's check on the tablet (CheckServer)

    /** 0: the tablet does not show the check; 1: it asked to (a message on its way ends first); 2: the page is kept for it; 3: it ends. */
    private volatile int checkPhase;
    /** The number of the newest check (from the clock, as the shares': a restarted phone never says one the tablet put off). */
    private volatile int checkNo = (int) (System.currentTimeMillis() / 1000L) & 0x3fffffff;
    private volatile String checkUrl = "";               // the page that showed the newest check
    private volatile Runnable checkChanged;              // HelperService: the tablet's /wait is answered now
    private boolean checkWaits;                          // main thread: the check's page was asked for and has not begun to load
    private boolean checkFinger;                         // main thread: the tablet's finger is down on the page
    private long checkFingerAt, checkShownAt = -1;       // main thread: since when; and when the check was last seen (uptime)

    /** Whether the tablet shows the check now: nothing else gets the page meanwhile. */
    boolean checkOpen() { int p = checkPhase; return p == 1 || p == 2; }
    void onCheckChange(Runnable r) { checkChanged = r; }
    private void checkSaid() { Runnable r = checkChanged; if (r != null) r.run(); }

    /** The number of the check TikTok wants solved: one shows now, or the pause that it began still runs. 0: none. */
    int checkWanted() {
        if (manualBusy() || onScreen) return 0;          // the owner is at the phone's own screen
        if (captcha) return checkNo;
        synchronized (lock) {
            return !checkUrl.isEmpty() && backoff.active(SystemClock.elapsedRealtime()) && ("check".equals(backoff.why()) || backoff.checkSeen()) ? checkNo : 0;
        }
    }

    /**
     * The tablet opens the check (worker thread): the page is kept for it until {@link #checkEnd}, lets its pictures through
     * and gets a phone's height (a check does not fit the hidden page's). When the check's page is gone since (the pause it
     * began still runs), that page is opened again, as a look on the phone's own screen would. "" when it goes on, else the
     * {@link CheckWire} word that says why not (then nothing is kept).
     */
    String checkBegin() {
        if (manualBusy()) return CheckWire.SIGNIN;
        if (onScreen) return CheckWire.PHONE;
        if (checkWanted() == 0) return CheckWire.NONE;
        synchronized (lock) {
            if (checkPhase != 0) return CheckWire.BUSY;
            checkPhase = 1;                                // /say is turned away from here on
        }
        boolean free = false;
        try {
            // A message that is on its way right now keeps the page until its answer is known.
            free = sendTurn.tryLock(15, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!free) { checkPhase = 0; return CheckWire.BUSY; }
        sendTurn.unlock();
        enter();                                           // no chat poll and no harvest takes the page meanwhile
        checkPhase = 2;
        touch();
        boolean here;
        synchronized (lock) { here = captcha && !page.isEmpty() && !webShown; }
        if (!here && checkUrl.isEmpty()) { checkEnd(); return CheckWire.FAILED; }
        if (!here) loadOwned("check", checkUrl);
        runOnMain(this::checkLayout);
        Diag.log("the tablet shows TikTok's check" + (here ? "" : " (its page opened again: " + shortUrl(checkUrl) + ")"));
        return "";
    }

    /** The tablet's view of the check ended: the page is hidden and small again, as before. */
    void checkEnd() {
        if (checkPhase != 2) return;
        checkPhase = 3;
        runOnMain(() -> {
            checkFingerGone();
            checkPhase = 0;
            checkShownAt = -1;
            if (web != null && web.getParent() == null) {
                web.getSettings().setBlockNetworkImage(true);
                web.layout(0, 0, PAGE_W, PAGE_H);
            }
        });
        leave();
        checkSaid();
    }

    /** Main thread: the page's size and pictures while the tablet shows the check (also for a page made anew meanwhile). */
    private void checkLayout() {
        if (web == null || web.getParent() != null || checkPhase != 2) return;
        float d = app.getResources().getDisplayMetrics().density;
        int w = Math.max(PAGE_W, Math.round(420 * d)), h = Math.max(PAGE_H, Math.round(760 * d));
        if (web.getWidth() == w && web.getHeight() == h) return;
        web.getSettings().setBlockNetworkImage(false);     // a check on the page needs its pictures (as attachTo)
        web.layout(0, 0, w, h);
    }

    /** One look at the page for the tablet's view of the check. */
    static final class CheckShot {
        /** The page answered; it is all there; a check shows; it asks for a sign-in or a password; it is still loading; it failed. */
        boolean answered, ready, cap, secret, loading, failed;
        /** "" or the {@link CheckWire} word that ends the view (the phone's own screen took the page, a sign-in began...). */
        String ended = "";
        /** The check's place in the view's pixels and its picture, null when there is none to show. */
        int[] place;
        Bitmap picture;
        private boolean late;                              // guarded by this: nobody waits for it any more
    }

    /**
     * Worker thread: looks at the page once. Only when the page says, in that same moment on the main thread, that TikTok's
     * check shows and that nothing asks for a sign-in or a password is the check's place drawn (into {@code into} when it
     * fits), and nothing but that place. The picture stays in memory. {@code keep}: the place shown before, kept while it
     * is nearly the same or while the finger is down ({@code hold}).
     */
    CheckShot checkShot(int[] keep, boolean hold, Bitmap into, long ms) {
        final CheckShot s = new CheckShot();
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        touch();
        main.post(() -> {
            boolean asked = false;
            try {
                s.ended = checkPhase != 2 ? CheckWire.ENDED : manualBusy() ? CheckWire.SIGNIN : onScreen ? CheckWire.PHONE : web == null ? CheckWire.FAILED : "";
                if (!s.ended.isEmpty()) return;
                checkLayout();
                s.loading = state.startsWith("loading") || checkWaits;
                s.failed = state.startsWith("error");
                if (s.loading && !LoginGuard.trustedHost(curUrl) || s.failed) { s.answered = true; return; }
                final WebView v = web;
                asked = true;
                v.evaluateJavascript("window.__tlCheckBox ? window.__tlCheckBox() : null", json -> {
                    try { synchronized (s) { if (!s.late && v == web) checkRead(s, json, keep, hold, into); } }
                    catch (Throwable e) { Diag.log("the check's picture failed: " + e); s.picture = null; }
                    finally { done.countDown(); }
                });
            } catch (Throwable e) {
                Diag.log("the check's look failed: " + e);
            } finally {
                if (!asked) done.countDown();
            }
        });
        boolean came = false;
        try { came = done.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!came) synchronized (s) { s.late = true; }
        return s;
    }

    /** Main thread, in the page's answer: whether the check shows, and its picture when nothing secret is on the page. */
    private void checkRead(CheckShot s, String json, int[] keep, boolean hold, Bitmap into) throws Exception {
        if (checkPhase != 2 || onScreen || manualBusy() || web.getParent() != null) { s.ended = onScreen ? CheckWire.PHONE : CheckWire.ENDED; return; }
        if (json == null || !json.startsWith("{")) return;                // the page's script is not there yet
        JSONObject o = new JSONObject(json);
        s.answered = true;
        s.cap = o.optBoolean("cap");
        s.ready = o.optBoolean("ready", true);
        s.secret = o.optBoolean("secret", true) || !LoginGuard.trustedHost(curUrl) || LoginGuard.isLoginPage(curUrl);
        if (!s.cap || s.secret) { checkShownAt = -1; return; }
        double vw = o.optDouble("vw", 0), vh = o.optDouble("vh", 0);
        int[] p = CheckWire.place(o.optDouble("x", 0), o.optDouble("y", 0), o.optDouble("w", 0), o.optDouble("h", 0), vw, vh, web.getWidth(), web.getHeight(), o.optBoolean("whole"));
        if (p == null) return;
        if (keep != null && (hold || CheckWire.samePlace(keep, p, (float) (CheckWire.STILL * web.getWidth() / vw)))) p = keep;
        int[] size = CheckWire.pictureSize(p[2], p[3]);
        Bitmap b = into != null && !into.isRecycled() && into.getWidth() == size[0] && into.getHeight() == size[1] ? into
                : Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        c.drawColor(android.graphics.Color.WHITE);
        c.scale(size[0] / (float) p[2], size[1] / (float) p[3]);
        c.translate(-p[0] - web.getScrollX(), -p[1] - web.getScrollY());
        web.draw(c);
        s.place = p;
        s.picture = b;
        checkShownAt = SystemClock.uptimeMillis();
    }

    /**
     * One point of the owner's finger on the tablet, given to the page as it came: {@code downAt} / {@code at} are its own
     * times (uptime; a point that is early waits for its time), {@code x} / {@code y} its place in the view. A finger may go
     * down only on a check that was seen there a moment ago. Nothing is added between the points.
     */
    void checkTouch(int action, long downAt, long at, float x, float y) {
        main.postAtTime(() -> {
            if (checkPhase != 2 || web == null || onScreen || manualBusy() || web.getParent() != null) return;
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                checkFingerGone();
                if (checkShownAt < 0 || SystemClock.uptimeMillis() - checkShownAt > 2500) return;
                checkFinger = true;
                checkFingerAt = downAt;
            } else if (!checkFinger) return;
            LabPages.points.add(action + ":" + Math.round(x) + ":" + (at - downAt));
            checkGive(action, at, x, y);
            if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) checkFinger = false;
        }, at);
    }

    /** Main thread: a finger that is down when the view ends (or a new one comes) is called off, never lifted. */
    private void checkFingerGone() {
        if (!checkFinger) return;
        checkFinger = false;
        if (web != null) checkGive(android.view.MotionEvent.ACTION_CANCEL, SystemClock.uptimeMillis(), 0, 0);
    }

    private void checkGive(int action, long at, float x, float y) {
        android.view.MotionEvent.PointerProperties p = new android.view.MotionEvent.PointerProperties();
        p.id = 0;
        p.toolType = android.view.MotionEvent.TOOL_TYPE_FINGER;
        android.view.MotionEvent.PointerCoords c = new android.view.MotionEvent.PointerCoords();
        c.x = x; c.y = y; c.pressure = 1; c.size = 1;
        android.view.MotionEvent e = android.view.MotionEvent.obtain(checkFingerAt, Math.max(checkFingerAt, at), action, 1,
                new android.view.MotionEvent.PointerProperties[]{p}, new android.view.MotionEvent.PointerCoords[]{c}, 0, 0, 1, 1, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        web.dispatchTouchEvent(e);
        e.recycle();
    }

    /** The check is gone from the page while its owner had it on the tablet: the pause that it began ends, as on the phone's own screen. */
    void checkPassed() {
        captcha = false;
        liftCheck();
        synchronized (lock) { if ("check".equals(state)) state = "ready"; lock.notifyAll(); }
        checkSaid();
    }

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

    // ---------------------------------------------------------------- round 13: Tj's own TikTok account drives Browse

    static final String FYP_URL = "https://www.tiktok.com/foryou";
    /** TikTok's own "who is signed in" answer (UNPROVEN address and fields; see Reco.fromPassport). */
    static final String ACCOUNT_URL = "https://www.tiktok.com/passport/web/account/info/?aid=1459&app_language=en";
    static final long ACCOUNT_FRESH_MS = 15 * 60_000L, ACCOUNT_ASK_GAP_MS = 60_000L;
    /** The For You page is read at most this often; a list asked again sooner answers from the last reading. */
    static final long FYP_FRESH_MS = 10 * 60_000L;
    /** Round 15 (N10): the For You page's slow pace, when it keeps finding (almost) no live creators. */
    static final long FYP_SLOW_MS = 45 * 60_000L;
    private volatile boolean fypSlow;

    /** Round 15 (N10): 4 of the last 5 readings found at most one live creator. Pure, unit-tested. */
    static boolean fypLow(List<Integer> reads) {
        if (reads == null || reads.size() < 5) return false;
        int low = 0;
        for (int i = reads.size() - 5; i < reads.size(); i++) if (reads.get(i) <= 1) low++;
        return low >= 4;
    }

    /**
     * Round 15 (S1 R2 + supplement N3): how well TikTok personalises the phone's feed, 0-100, and why (Reco.health).
     */
    public Object[] health() {
        int[] mf = Discover.STATS.mainRoomsFollowed();
        return Reco.health(accountState(), Discover.STATS.pageParam("is_non_personalized"), Discover.STATS.pageParam("user_is_login"),
                Discover.STATS.followedSeen(), mf[1], mf[0], Discover.STATS.fypReads(), Discover.STATS.popularityValues(),
                backoffActive() || captcha);
    }

    /** At most this many For You lives are looked up per reading (each is one plain room lookup). */
    static final int FYP_MAX = 20;
    static final int FYP_ASKS = 6;

    // What TikTok said about the session (Reco.IN / EXPIRED / UNKNOWN), the handle, and when (-1: never).
    private volatile String acctRead = Reco.UNKNOWN;
    private volatile String acctName = "";
    private volatile long acctAt = -1, acctAskedAt = -1;
    private volatile boolean acctPageNone;      // a page showed TikTok's app context with nobody in it: check soon
    // The For You page: creators live now (user -> room id, the page's order), rooms it carried itself, items read. Hold lock.
    private final LinkedHashMap<String, String> fypCand = new LinkedHashMap<>();
    private final LinkedHashMap<String, Room> fypFound = new LinkedHashMap<>();
    private int fypItems;
    private List<Room> fypRooms = new ArrayList<>();
    private long fypAt = -1;
    private volatile String fypWhy = "";
    // When the tablet last asked for a live's page (chat or /watch): a For You reading on its way gives the page up.
    private volatile long liveAskAt = -1;

    /** Reco.IN / OUT / EXPIRED / UNKNOWN: the session cookie and what TikTok said about it. */
    public String accountState() { return Reco.state(signedIn(), acctRead); }
    /** The signed-in handle ("" when not known or not signed in). */
    public String accountName() { return signedIn() ? acctName : ""; }
    /** Why the last For You reading has no lives ("" when it had some). */
    public String fypWhy() { return fypWhy; }

    /** Round 13 (review): what the last account said about creators (followed, its For You page) goes with it. */
    private void dropAccountMarks() {
        synchronized (lock) {
            for (Room r : feed.values()) { r.follow = 0; if (r.pick == Room.PICK_FOLLOWING || r.pick == Room.PICK_FYP) r.pick = Room.PICK_NONE; }
            following.clear();
            fypRooms = new ArrayList<>();
            fypAt = -1;
        }
    }

    private void forgetAccount() {
        acctRead = Reco.UNKNOWN;
        acctName = "";
        acctAt = -1;
        acctAskedAt = -1;
        acctPageNone = false;
    }

    private void onAccountSeen(String name, String how) {
        if (name.isEmpty() && "page-uid".equals(how) && signedIn()) {
            // Signed in, the page gave no handle (review): a reading all the same, the name stays as it was.
            if (!Reco.IN.equals(acctRead)) Diag.log("account: the page says signed in (no handle given)");
            acctRead = Reco.IN;
            acctAt = SystemClock.elapsedRealtime();
            acctPageNone = false;
        } else if (!name.isEmpty()) {
            boolean changed = !name.equals(acctName) || !Reco.IN.equals(acctRead);
            acctName = name;
            acctRead = Reco.IN;
            acctAt = SystemClock.elapsedRealtime();
            acctPageNone = false;
            if (changed) Diag.log("account: the page says signed in as @" + name);
        } else if ("page-none".equals(how) && signedIn() && !acctPageNone) {
            // Not called expired from this alone (the field names are unproven): it only makes the next check come sooner.
            acctPageNone = true;
            Diag.log("account: a page showed TikTok's app data with nobody signed in (the session cookie is there): checking");
        }
    }

    /**
     * Round 13: asks TikTok who is signed in (through the page, so its cookies go along), when the reading is older than
     * {@link #ACCOUNT_FRESH_MS} or a page hinted nobody is (at most once a minute; never during a pause or a check).
     * Worker thread. Returns {@link #accountState()}.
     */
    public String checkAccount(long ms) {
        if (!signedIn()) {
            if (!acctName.isEmpty() || !Reco.UNKNOWN.equals(acctRead)) forgetAccount();
            return Reco.OUT;
        }
        long now = SystemClock.elapsedRealtime();
        // A reading (the page's or TikTok's answer) from the last 15 minutes is enough, and TikTok is asked at most every 15
        // minutes; a page that showed nobody signed in brings the next ask forward (to a minute after the last one).
        boolean fresh = acctAt >= 0 && now - acctAt < ACCOUNT_FRESH_MS && !Reco.UNKNOWN.equals(acctRead);
        long gap = acctPageNone ? ACCOUNT_ASK_GAP_MS : ACCOUNT_FRESH_MS;
        if ((fresh && !acctPageNone) || (acctAskedAt >= 0 && now - acctAskedAt < gap)) return accountState();
        if (backoffActive() || captcha || manualBusy() || ms < 1500) return accountState();
        acctAskedAt = now;
        if (!ensurePage(Math.min(ms, 10_000))) return accountState();
        String[] a = apiCall("GET", ACCOUNT_URL, "", false, Math.max(1000, Math.min(ms, 8000)));
        if (a == null) { Diag.log("account: TikTok's account check gave no answer"); return accountState(); }
        String[] r = Reco.fromPassport(a[1]);
        acctPageNone = false;                       // answered: the next ask waits the full 15 minutes (review)
        if (Reco.IN.equals(r[0])) {
            acctRead = Reco.IN;
            if (!r[1].isEmpty()) acctName = r[1];
            acctAt = SystemClock.elapsedRealtime();
            acctPageNone = false;
        } else if (Reco.OUT.equals(r[0])) {
            acctRead = Reco.EXPIRED;                // the cookie is there, TikTok says nobody is signed in
            acctAt = SystemClock.elapsedRealtime();
        }
        Diag.log("account: TikTok's account check answered http " + a[0] + ": " + r[0]
                + (r[1].isEmpty() ? "" : " @" + r[1]) + " -> " + accountState());
        return accountState();
    }

    /**
     * Round 13: the lives Tj's own For You page points at. Opens tiktok.com/foryou (signed in: TikTok's algorithm for his
     * account), scrolls a few videos on (video is blocked: no data spent on it), reads the creators who are live now from
     * the page's own item lists, and looks each room up with the plain room lookup (no page). Marked {@link Room#PICK_FYP},
     * in the page's order. At most every {@link #FYP_FRESH_MS} unless {@code force}; the last reading answers meanwhile.
     * Worker thread; takes the phone's page (the next list request opens the LIVE page again).
     */
    public List<Room> forYouLives(long waitMs, boolean force) { return forYouLives(waitMs, force, false); }

    /** Round 23: calls of the For You list per reading, and how long a list that did not answer calls is not asked that way. */
    static final int FYP_CALLS = 4;
    static final long FYP_FORCE_MS = 3 * 60_000L;
    static final long FYP_CALLS_DEAD_MS = 30 * 60_000L;
    private long fypCallsDeadUntil = -1;                       // hold lock

    /** Round 23: whether the For You page can be read with calls now (no page is taken for it). */
    boolean fypByCalls() {
        synchronized (lock) { if (fypCallsDeadUntil >= 0 && SystemClock.elapsedRealtime() < fypCallsDeadUntil) return false; }
        return signedIn() && !manualBusy() && !captcha && !backoffActive();
    }

    /**
     * Round 23: the For You page's own list ({@code api/recommend/item_list}, TikTok-Api: from_page=fyp, count=30) asked as
     * signed calls in the page that is open, as the live search is: the phone keeps its page, so the reading no longer waits
     * until the search for lives is over (in Tj's log of 2026-12-24 it never got its turn). Returns how many videos were read
     * and puts the creators who are live into {@code cand}; 0 when TikTok gave nothing (then not tried for half an hour).
     */
    private int fypCalls(LinkedHashMap<String, String> cand, long until) {
        int items = 0, http = 0;
        if (!fypByCalls() || !ensurePage(6000)) return 0;
        for (int i = 0; i < FYP_CALLS && fypByCalls() && cand.size() < FYP_MAX && until - SystemClock.elapsedRealtime() > 3000; i++) {
            if (!paceSigned()) break;
            final int load;
            synchronized (lock) { load = loads; lastUse = SystemClock.elapsedRealtime(); }
            String[] a = apiCall("GET", TikTokWeb.recommendUrl(common(false)), "", true, 9000, load);
            boolean moved;
            synchronized (lock) { moved = load != loads; }
            if (a == null) { if (moved) return items; break; }
            http = parseInt(a[0]);
            refusedBy(http, "the For You list");               // 403 and 429 pause everything, as the page's own answers to it do
            int n = http == 200 ? Reco.fypLives(a[1], cand) : 0;
            if (n == 0) break;
            items += n;
        }
        if (items == 0) {
            // After a 403 never again while the helper runs: the page's own reading is left.
            synchronized (lock) { fypCallsDeadUntil = http == 403 ? Long.MAX_VALUE : SystemClock.elapsedRealtime() + FYP_CALLS_DEAD_MS; }
            Diag.log("for you list by calls: nothing (http " + http + "); it is read from the For You page instead, when the phone has time");
        } else Diag.log("for you list by calls: " + items + " videos, " + cand.size() + " creators live");
        return items;
    }

    /** {@code callsOnly} (round 23): only with calls ({@link #fypCalls}): the phone is still looking for lives in its page. */
    public List<Room> forYouLives(long waitMs, boolean force, boolean callsOnly) {
        long t0 = SystemClock.elapsedRealtime();
        synchronized (lock) {
            if (!force && fypAt >= 0 && t0 - fypAt < FYP_FRESH_MS) return new ArrayList<>(fypRooms);
            // Round 23: a whole reading of the last minutes answers a forced ask too (one that found nobody live was read again
            // each minute).
            if (fypAt >= 0 && t0 - fypAt < FYP_FORCE_MS) return new ArrayList<>(fypRooms);
            // Round 15 (N10): even when asked again (force), a page that finds almost nothing is read at most every 45 min.
            if (fypSlow && fypAt >= 0 && t0 - fypAt < FYP_SLOW_MS) {
                // Round 15 audit: only the lives of that reading seen in the last 10 minutes (the rest have likely ended).
                List<Room> recent = new ArrayList<>();
                for (Room r : fypRooms) if (t0 - r.seenAt < 10 * 60_000L) recent.add(r);
                fypWhy = "the For You page is read every 45 minutes now (it found almost no lives lately)";
                return recent;
            }
        }
        if (!signedIn()) { fypWhy = "the phone is not signed in to TikTok"; return new ArrayList<>(); }
        if (manualBusy()) { fypWhy = "the phone's TikTok page is open for sign-in"; return new ArrayList<>(); }
        if (backoffActive()) { fypWhy = "TikTok asked the phone to slow down: " + backoffWords(); synchronized (lock) { return new ArrayList<>(fypRooms); } }
        LinkedHashMap<String, String> cand;
        List<Room> carried;
        int items;
        boolean check = false, taken = false;
        LinkedHashMap<String, String> byCalls = new LinkedHashMap<>();
        int called = fypCalls(byCalls, t0 + Math.max(4000, Math.min(waitMs, 30_000) - 10_000));
        if (called == 0 && callsOnly) { fypWhy = "the phone is still looking for lives in its page"; return new ArrayList<>(); }
        // Round 23: a check, a pause or a live Tj opened meanwhile: the For You page is not opened after the calls.
        if (called == 0 && (captcha || backoffActive() || manualBusy() || liveAskAt > t0)) {
            fypWhy = "the phone's page was needed, or TikTok asked for a pause";
            synchronized (lock) { return new ArrayList<>(fypRooms); }
        }
        if (called > 0) {
            cand = byCalls;
            carried = new ArrayList<>();
            items = called;
        } else {
        enter();
        try {
            touch();
            synchronized (lock) { fypCand.clear(); fypFound.clear(); fypItems = 0; }
            int my = loadOwned("fyp", FYP_URL);
            long end = t0 + Math.max(4000, Math.min(waitMs, 30_000) - 10_000);    // the rest is for the room lookups
            long lastAsk = 0;
            int asks = 0;
            while (SystemClock.elapsedRealtime() < end && !Thread.currentThread().isInterrupted()) {
                long now = SystemClock.elapsedRealtime();
                boolean ready;
                synchronized (lock) {
                    if (job != my) { taken = true; break; }
                    if (state.startsWith("error")) break;
                    if (fypCand.size() >= FYP_MAX) break;
                    check = captcha;
                    ready = "fyp".equals(page) && !state.startsWith("loading");
                }
                if (check) break;
                // Review H1: the tablet asked for a live's page (its chat, or /watch) meanwhile: that live comes first.
                if (liveAskAt > t0) { taken = true; break; }
                if (ready && asks < FYP_ASKS && now - lastAsk > MORE_GAP_MS) {
                    js("window.__tlMore && window.__tlMore(1)");       // the next video: the page asks TikTok for more
                    asks++;
                    lastAsk = now;
                }
                sleepWait(500);
            }
            synchronized (lock) {
                cand = new LinkedHashMap<>(fypCand);
                carried = new ArrayList<>(fypFound.values());
                items = fypItems;
            }
        } finally { leave(); }
        }
        Reco.keepFirst(cand, FYP_MAX);
        // The rooms the page carried itself, then each live creator looked up (four at a time), in the page's order.
        final java.util.concurrent.ConcurrentHashMap<String, Room> got = new java.util.concurrent.ConcurrentHashMap<>();
        for (Room r : carried) if (r.isLive() && !r.user.isEmpty()) got.put(r.user.toLowerCase(java.util.Locale.ROOT), r);
        final java.util.concurrent.ConcurrentLinkedQueue<String[]> todo = new java.util.concurrent.ConcurrentLinkedQueue<>();
        for (java.util.Map.Entry<String, String> e : cand.entrySet()) if (!got.containsKey(e.getKey())) todo.add(new String[]{e.getKey(), e.getValue()});
        final long deadline = t0 + Math.max(6000, waitMs) - 1500;
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < Math.min(4, todo.size()); i++) {
            Thread t = new Thread(() -> {
                String[] c;
                while ((c = todo.poll()) != null && SystemClock.elapsedRealtime() < deadline - 1000) {
                    try {
                        // Round 13b: signed in through the page first (TikTok refuses many signed-out room lookups now).
                        Room r = lookupSigned("@" + c[0], deadline - SystemClock.elapsedRealtime() - 500);
                        if (r == null || !r.hasStreams()) {
                            try { Room p = TikTokApi.byRoomId(c[1], deadline); if (p != null && (r == null || p.hasStreams())) r = p; }
                            catch (Exception ignored) { }
                        }
                        if (r != null && r.isLive()) {
                            if (r.user.isEmpty()) r.user = c[0];
                            got.put(c[0], r);
                        }
                    } catch (Exception ignored) { }       // ended, not found, slow: not a live now
                }
            }, "fyp-lookup");
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) {
            try { t.join(Math.max(1, deadline - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        // Review M4 (round 13), moved after the lookups (13b review M2: a page load under them dropped their answers): the
        // LIVE page again, so Browse's next pages need no reload; not when a live's page or another request took over.
        boolean reopen;
        synchronized (lock) { reopen = "fyp".equals(page) && !taken && liveAskAt <= t0 && activeLists == 0; }
        if (reopen) loadOwned("live", LIVE_URL);
        List<Room> out = new ArrayList<>();
        java.util.HashSet<String> added = new java.util.HashSet<>();
        for (String k : cand.keySet()) { Room r = got.get(k); if (r != null && added.add(k)) { r.pick = Room.PICK_FYP; r.seenAt = SystemClock.elapsedRealtime(); out.add(r); } }
        for (java.util.Map.Entry<String, Room> e : got.entrySet()) {
            if (added.add(e.getKey())) { Room r = e.getValue(); r.pick = Room.PICK_FYP; r.seenAt = SystemClock.elapsedRealtime(); out.add(r); }
        }
        if (!out.isEmpty()) {                       // round 23: they belong in Browse "All" as well (copies)
            List<Room> copies = new ArrayList<>();
            for (Room r : out) copies.add(Room.fromJson(r.toJson()));
            synchronized (lock) { for (Room r : copies) intoFeed(r, SystemClock.elapsedRealtime()); }
        }
        String why = !out.isEmpty() ? "" : check ? "TikTok is showing a check on the phone"
                : taken ? "the phone's page was needed for another request"
                : items == 0 ? "the For You page gave no videos (TikTok may want a check, or the page changed)"
                : "none of the creators in your For You videos is live right now";
        synchronized (lock) {
            fypWhy = why;
            // A reading cut short by a check or another request is not kept for 10 minutes (the next ask tries again).
            if (!check && !taken) { fypRooms = new ArrayList<>(out); fypAt = SystemClock.elapsedRealtime(); }
        }
        Diag.log("for you page: " + items + " videos read, " + cand.size() + " creators said live, " + out.size() + " lives found in "
                + (SystemClock.elapsedRealtime() - t0) + " ms" + (why.isEmpty() ? "" : " (" + why + ")"));
        if (!check && !taken) {
            Discover.STATS.fypRead(cand.size());
            // Round 15 (supplement N10): a For You page that finds (almost) no live creators most times is read less often:
            // it takes the phone's only page for half a minute. It comes back to every 10 minutes when it finds them again.
            boolean low = fypLow(Discover.STATS.fypReads());
            if (low != fypSlow) { fypSlow = low; Diag.log(low ? "for you page: it found almost no live creators in 4 of the last 5 readings: read every 45 minutes now"
                    : "for you page: it finds live creators again: read every 10 minutes"); }
        }
        Discover.STATS.fyp(items + " videos, " + cand.size() + " live creators, " + out.size() + " lives, "
                + (SystemClock.elapsedRealtime() - t0) / 1000 + " s" + (why.isEmpty() ? "" : " (" + why + ")"));
        return out;
    }

    // ---------------------------------------------------------------- round 13b: lookups through the signed-in page

    /**
     * Round 13b (Tj's log, 2026-12-20: room/info answered status_code 4003110 with no data, and api-live gave live rooms with
     * no streams, for about half the lives): TikTok now gives a live's stream addresses only to a signed-in visitor. So the
     * phone asks through its own signed-in page, with the page's cookies: api-live/user/room for "@name" (same site), or
     * webcast room/info for "#roomId". Null when not signed in, no page could be had, or TikTok gave nothing readable.
     * Worker thread; uses whichever TikTok page is open (no page is taken; one is opened only when none is).
     */
    public Room lookupSigned(String target, long ms) { return lookupSigned(target, ms, true); }

    /** {@code mayLoad}: false uses only a TikTok page that is ready now (review M4: no page load before the plain lookups). */
    public Room lookupSigned(String target, long ms, boolean mayLoad) {
        if (target == null || target.length() < 2 || ms < 2500 || !signedIn() || manualBusy() || backoffActive()) return null;
        long t0 = SystemClock.elapsedRealtime();
        if (!mayLoad && !pageReadyNow()) return null;
        touch();                                  // review M3: the page must not idle out under the lookup
        if (!ensurePage(Math.min(ms - 1500, 8000))) return null;
        Room r = signedOnce(target, ms - (SystemClock.elapsedRealtime() - t0));
        // Review M1: the account's room lookup gave the live without its streams: the room's own details, signed too.
        if (r != null && target.startsWith("@") && r.status == 2 && !r.hasStreams() && !r.roomId.isEmpty()) {
            Room full = signedOnce("#" + r.roomId, ms - (SystemClock.elapsedRealtime() - t0));
            if (full != null && full.hasStreams()) {
                if (full.user.isEmpty()) full.user = r.user;
                if (full.nick.isEmpty()) full.nick = r.nick;
                if (full.title.isEmpty()) full.title = r.title;
                r = full;
            }
        }
        return r;
    }

    private Room signedOnce(String target, long left) {
        String url = signedLookupUrl(target, webcastBase());
        if (url == null || left < 1500) return null;
        String[] a = apiCall("GET", url, "", target.startsWith("#"), Math.min(left, 10_000));
        if (a == null) { Diag.log("signed lookup " + target + ": no answer from the page"); return null; }
        int http = parseInt(a[0]);
        if (http == 403 || http == 429) refusedBy(http, "a signed lookup");     // review L4: the shared pause
        Room r = parseLookup(a[1]);
        if (r != null && r.user.isEmpty() && target.startsWith("@")) r.user = target.substring(1);
        if (r != null && r.roomId.isEmpty() && target.startsWith("#")) r.roomId = target.substring(1);
        Diag.log("signed lookup " + target + ": http " + a[0] + (r == null ? ", nothing readable (" + TikTokApi.shortBody(a[1]) + ")"
                : ", status " + r.status + ", " + r.streams.size() + " streams"));
        return r;
    }

    /** A TikTok page is open and loaded now (no wait). */
    private boolean pageReadyNow() {
        synchronized (lock) {
            return !page.isEmpty() && !"login".equals(page) && !state.startsWith("loading") && !state.startsWith("error")
                    && LoginGuard.trustedHost(curUrl);
        }
    }

    /** The webcast host the page itself uses (webcast.us.tiktok.com in the US), from its last webcast request. */
    private String webcastBase() {
        synchronized (lock) { return webcastHost.isEmpty() ? webcastBaseOf(webcastTemplate) : webcastHost; }
    }
    private String webcastHost = "";       // hold lock

    private static final Pattern WEBCAST_MODEL = Pattern.compile("^https://webcast[a-z0-9.-]*\\.tiktok\\.com/webcast/[^?]*\\?");

    /**
     * Round 22 F4: whether a request of the page is the model for the phone's own webcast requests (its common parameters),
     * on any of TikTok's webcast hosts (a US account's page uses webcast.us.tiktok.com); never a chat send. Pure, unit-tested.
     */
    static boolean isWebcastModel(String abs) {
        return abs != null && WEBCAST_MODEL.matcher(abs).find() && !abs.contains("/room/chat");
    }

    /** Pure: "https://HOST" of a webcast address on a TikTok host, else https://webcast.tiktok.com. */
    static String webcastBaseOf(String template) {
        java.util.regex.Matcher m = Pattern.compile("^https://(webcast[a-z0-9.-]*\\.tiktok\\.com)/").matcher(template == null ? "" : template);
        return m.find() ? "https://" + m.group(1) : "https://webcast.tiktok.com";
    }

    /** Pure: the signed lookup's address for "@name" or "#roomId" (null for anything else). */
    static String signedLookupUrl(String target, String webcastBase) {
        if (target == null) return null;
        if (target.startsWith("@")) {
            String u = Prefs.cleanUser(target.substring(1));
            if (u.isEmpty()) return null;
            return "https://www.tiktok.com/api-live/user/room/?aid=1988&app_name=tiktok_web&device_platform=web_pc&app_language=en"
                    + "&uniqueId=" + Net.enc(u) + "&sourceType=54";
        }
        if (target.startsWith("#") && target.substring(1).matches("[0-9]{6,25}")) {
            return webcastBase + "/webcast/room/info/?aid=1988&app_name=tiktok_web&device_platform=web_pc&app_language=en&room_id=" + target.substring(1);
        }
        return null;
    }

    /** Pure: a room from an api-live or room/info answer ({"data": ...}), or null. */
    static Room parseLookup(String text) {
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return null;
        try {
            JSONObject d = new JSONObject(text).optJSONObject("data");
            return d == null ? null : Room.parseAny(d);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- round 15: finding more (study R4, R5, N5, N6)

    /** Lives TikTok showed beside the creator Tj watched (related, ◈): at most this many, for this long. */
    static final int MAX_RELATED = 200;
    static final long RELATED_KEEP_MS = 15 * 60_000L;
    private final LinkedHashMap<String, Room> related = new LinkedHashMap<>();     // hold lock

    /** Round 15 (R4): the related lives (◈) seen in the last 15 minutes, newest first, at most {@code n}. */
    public List<Room> relatedLives(int n) {
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            related.values().removeIf(r -> now - r.seenAt > RELATED_KEEP_MS);
            List<Room> l = liveOnly(related.values());
            Collections.reverse(l);
            return sub(l, 0, n);
        }
    }

    // ---- the creator catalog (N5)

    private final Catalog catalog = new Catalog();
    private volatile boolean catalogLoaded;
    private volatile long catalogSavedAt;
    static final long CATALOG_SAVE_MS = 30 * 60_000L;          // round 15 audit: was 10 min (~0.6 MB each time); also at sleep

    private boolean catalogLoading;                  // hold lock

    private void ensureCatalog() {
        if (catalogLoaded) return;
        synchronized (catalog) {
            if (catalogLoaded) return;
            catalog.load(app.getFilesDir());
            catalogSavedAt = SystemClock.elapsedRealtime();     // second review (phone L4): not rewritten at the first sighting
            catalogLoaded = true;
        }
        Diag.log("catalog: " + catalog.size() + " creators known");
    }

    /** Lives just seen (page data, the phone's own calls): each creator's hour of the week goes into the catalog. */
    private void catalogSee(List<Room> l) { catalogSee(l, true); }

    /** Round 23: {@code add} false only updates the creators known already (the background search's strangers). */
    private void catalogSee(List<Room> l, boolean add) {
        try {
            // Round 15 audit: the first load is not done on the page's script thread (it waited for ~0.6 MB to be read);
            // the lives seen meanwhile are left out once.
            if (!catalogLoaded) {
                boolean go;
                synchronized (lock) { go = !catalogLoading; catalogLoading = true; }
                if (go) new Thread(() -> { try { ensureCatalog(); } catch (Throwable e) { Diag.log("catalog: " + e); } }, "catalog-load").start();
                return;
            }
            long wall = System.currentTimeMillis();
            int how = Catalog.hourOfWeek(wall, java.util.TimeZone.getDefault());
            for (Room r : l) catalog.see(r, wall, how, add);
            saveCatalog(false);
        } catch (Exception e) { Diag.log("catalog: " + e.getClass().getSimpleName()); }
    }

    /** Writes the catalog (on its own short thread) when it changed: at most every 10 minutes, or {@code now}. */
    void saveCatalog(boolean now) {
        if (!catalogLoaded || !catalog.dirty()) return;
        long t = SystemClock.elapsedRealtime();
        if (!now && t - catalogSavedAt < CATALOG_SAVE_MS) return;
        catalogSavedAt = t;
        new Thread(() -> catalog.store(app.getFilesDir()), "catalog-save").start();
    }

    // ---- live search as a call in the page (R5)

    // The page's own live-search address, when the phone saw one (its exact shape is then copied); "" until then.
    private String searchTemplate = "";              // hold lock
    private int searchApiBad;                        // calls in a row that TikTok refused or answered with no list
    private long searchApiDeadUntil = -1;            // elapsedRealtime: no search calls until then (-1: never stopped)
    // Round 15 audit: 2 calls at a time (was 3), every signed call of round 15 (search, catalog, co-hosts) paced by one clock.
    static final int SEARCH_API_BAD_STOP = 3, SEARCH_API_WORDS = 8, SEARCH_API_PARALLEL = 2, SEARCH_API_EMPTY_STOP = 2;
    static final long SEARCH_API_DEAD_MS = 30 * 60_000L, SEARCH_API_STAGGER_MS = 400, SEARCH_API_TOPIC_MS = 3 * 60_000L;
    private int searchApiEmpty;                      // batches in a row that answered with no lives at all (hold lock)
    private final LinkedHashMap<String, Long> searchApiTopicAt = new LinkedHashMap<>();   // topic -> its last search calls
    private final java.util.HashMap<String, Integer> searchGen = new java.util.HashMap<>();  // per caller kind; hold lock

    /** The shared pace of round 15's signed calls: at most one every {@link #SIGNED_GAP_MS} (about 75 a minute). */
    static final long SIGNED_GAP_MS = 800;
    private long nextSignedAt;                       // hold lock

    /** Waits for this call's turn; false when interrupted. */
    private boolean paceSigned() {
        long wait;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime(), at = Math.max(now, nextSignedAt);
            nextSignedAt = at + SIGNED_GAP_MS;
            wait = at - now;
        }
        if (wait <= 0) return true;
        try { Thread.sleep(wait); return true; } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    /** Whether TikLive tries TikTok's live search as a direct call now (signed in only; not stopped for failing). */
    public boolean searchApiUsable() {
        if (!signedIn() || manualBusy() || backoffActive() || captcha) return false;
        synchronized (lock) { return searchApiDeadUntil < 0 || SystemClock.elapsedRealtime() >= searchApiDeadUntil; }
    }

    /**
     * Pure: the live-search address for {@code word}. From the page's own search address when one was seen ({@code template}:
     * its keyword, offset and count replaced, its signature and cursor dropped), else TikTok's web search API (UNPROVEN shape)
     * with the page's common parameters. Null for an empty word.
     */
    static String searchApiUrl(String template, String word, Map<String, String> common) {
        if (word == null || word.trim().isEmpty()) return null;
        String w = Net.enc(word.trim());
        if (template != null && template.contains("/api/search/") && template.indexOf('?') > 0) {
            int q = template.indexOf('?');
            StringBuilder b = new StringBuilder(template.substring(0, q));
            char sep = '?';
            for (String p : template.substring(q + 1).split("&")) {
                int e = p.indexOf('=');
                String k = e >= 0 ? p.substring(0, e) : p;
                if (k.isEmpty() || SIGNATURE.matcher(k).matches() || "a_bogus".equals(k) || "keyword".equals(k) || "offset".equals(k)
                        || "count".equals(k) || "cursor".equals(k) || "search_id".equals(k) || "web_search_code".equals(k)) continue;
                b.append(sep).append(p);
                sep = '&';
            }
            return b.append(sep).append("keyword=").append(w).append("&offset=0&count=20").toString();
        }
        StringBuilder b = new StringBuilder("https://www.tiktok.com/api/search/live/full/?");
        if (common != null) for (Map.Entry<String, String> e : common.entrySet()) b.append(e.getKey()).append('=').append(e.getValue()).append('&');
        return b.append("keyword=").append(w).append("&offset=0&count=20&from_page=search").toString();
    }

    private static int noAnswerSc(String[] a, String text) { return a == null ? -1 : Discover.statusCode(text); }

    /** Pure: whether a search call's answer counts against the API (refused, not JSON, or an error with no list). */
    static boolean searchAnswerBad(int http, String text, int rooms) { return searchAnswerBad(http, text, rooms, Discover.statusCode(text)); }

    /** Round 16 (F8 c): the same with the status code already read (each answer is parsed for it once). */
    static boolean searchAnswerBad(int http, String text, int rooms, int sc) {
        if (http != 200) return true;
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return true;
        return rooms == 0 && sc > 0;
    }

    /**
     * Pure (round 15 audit): the bad-answer count after one answer: "no answer" (the page moved on, the helper slept) changes
     * nothing; a bad one adds one; a good one starts again at 0. {@code [count, stop]}: stop 1 when it reached the stop.
     */
    static int[] searchStrike(int count, boolean noAnswer, boolean bad) {
        if (noAnswer) return new int[]{count, 0};
        if (!bad) return new int[]{0, 0};
        int c = count + 1;
        return c >= SEARCH_API_BAD_STOP ? new int[]{0, 1} : new int[]{c, 0};
    }

    /** Pure (round 15 audit): whether an address the page asked is its live search (not a suggestion that says "live"). */
    static boolean isLiveSearchUrl(String abs) {
        if (abs == null || !abs.startsWith("https://www.tiktok.com/api/search/live/")) return false;
        int q = abs.indexOf('?');
        return q > 0 && !abs.substring(0, q).contains("/sug");
    }

    /**
     * Round 15 (study R5): TikTok's live search for each word as a call made IN the open page (signed, its cookies; no page
     * load), up to {@link #SEARCH_API_PARALLEL} at a time, {@link #SEARCH_API_STAGGER_MS} apart, at most
     * {@link #SEARCH_API_WORDS} words. Rooms count as live (search lists lives). Stops for 30 minutes after
     * {@link #SEARCH_API_BAD_STOP} bad answers in a row (the topic's search pages are used then, as before). Worker thread.
     */
    public List<Room> searchApi(List<String> words, long ms) { return searchApi(words, ms, "topic"); }

    /**
     * {@code kind} ("topic", "picks"): a newer batch of the same kind stops an older one taking more words (round 15 audit:
     * chip-hopping no longer piles batches up).
     */
    public List<Room> searchApi(List<String> words, long ms, String kind) {
        final List<Room> out = java.util.Collections.synchronizedList(new ArrayList<>());
        if (words == null || words.isEmpty() || ms < 3000 || !searchApiUsable()) return out;
        final long t0 = SystemClock.elapsedRealtime(), deadline = t0 + ms;
        touch();
        if (!ensurePage(Math.min(ms - 2000, 8000))) return out;
        final Map<String, String> common = common(false);
        final String tpl;
        final int gen;
        synchronized (lock) {
            tpl = searchTemplate;
            Integer g = searchGen.get(kind);
            gen = g == null ? 1 : g + 1;
            searchGen.put(kind, gen);
        }
        final java.util.concurrent.ConcurrentLinkedQueue<String> todo = new java.util.concurrent.ConcurrentLinkedQueue<>();
        for (String w : words) { if (todo.size() >= SEARCH_API_WORDS) break; if (w != null && !w.trim().isEmpty() && !todo.contains(w.trim())) todo.add(w.trim()); }
        final java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger(),
                answered = new java.util.concurrent.atomic.AtomicInteger(), bads = new java.util.concurrent.atomic.AtomicInteger();
        final StringBuilder detail = new StringBuilder();
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < Math.min(SEARCH_API_PARALLEL, todo.size()); i++) {
            final long delay = i * SEARCH_API_STAGGER_MS;
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(delay);
                    String w;
                    while ((w = todo.poll()) != null) {
                        synchronized (lock) { if (!Integer.valueOf(gen).equals(searchGen.get(kind))) break; }     // a newer batch
                        if (deadline - SystemClock.elapsedRealtime() < 2500 || !searchApiUsable() || !paceSigned()) break;
                        long left = deadline - SystemClock.elapsedRealtime();
                        if (left < 2500) break;
                        String url = searchApiUrl(tpl, w, common);
                        if (url == null) continue;
                        long a0 = SystemClock.elapsedRealtime();
                        String[] a = apiCall("GET", url, "", true, Math.min(left - 500, 9000));
                        asked.incrementAndGet();
                        int http = a == null ? 0 : parseInt(a[0]);
                        String text = a == null ? "" : a[1];
                        List<Room> rs = Discover.roomsOf(text, 80);
                        for (Room r : rs) { liveBySearch(r); r.seenAt = SystemClock.elapsedRealtime(); r.womanHint = Sweep.hintOf(w, r.nick, r.user); }
                        int live = 0;
                        for (Room r : rs) if (r.isLive()) { out.add(r); live++; }
                        int sc = noAnswerSc(a, text);          // Round 16 (F8 c): parsed once for the check and the log
                        boolean noAnswer = a == null, bad = !noAnswer && searchAnswerBad(http, text, rs.size(), sc);
                        if (!noAnswer) answered.incrementAndGet();
                        if (bad) bads.incrementAndGet();
                        String line = "api '" + w + "': " + (noAnswer ? "no answer" : "http " + http + ", " + live + " lives, status_code "
                                + sc + (a[2].isEmpty() ? "" : " (" + a[2] + ")")) + " in " + (SystemClock.elapsedRealtime() - a0) + " ms";
                        Discover.STATS.search(line);           // each call in the report; the log gets one line per batch
                        synchronized (detail) { if (detail.length() < 300) detail.append(detail.length() == 0 ? "" : "; ").append(w).append(' ').append(noAnswer ? "-" : http + "/" + live); }
                        // Second review (phone M2): the search address is a guess; TikTok forbidding it (403) stops the search
                        // calls for 30 minutes, not every ask of the phone. "Too many" (429) still pauses everything.
                        if (http == 429) refusedBy(http, "a live search");
                        boolean dead = false;
                        synchronized (lock) {
                            int[] st = searchStrike(searchApiBad, noAnswer, bad);
                            searchApiBad = st[0];
                            if ((st[1] == 1 || http == 403) && searchApiDeadUntil < SystemClock.elapsedRealtime()) {
                                searchApiDeadUntil = SystemClock.elapsedRealtime() + SEARCH_API_DEAD_MS;
                                dead = true;
                            }
                        }
                        if (dead) Diag.log("search calls stopped for 30 minutes (" + SEARCH_API_BAD_STOP + " bad answers): topics use TikTok's search pages");
                    }
                } catch (InterruptedException ignored) {
                } catch (Throwable e) { Diag.log("search calls: " + e); }            // audit: never the helper's process
            }, "search-api");
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) {
            try { t.join(Math.max(1, deadline - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        List<Room> got;
        synchronized (out) { got = new ArrayList<>(out); }
        // Round 15 audit: answers with no lives at all, batch after batch (an address TikTok answers but never fills): stop
        // for 30 minutes after 2 such batches in a row, as for refused answers.
        boolean emptyDead = false;
        synchronized (lock) {
            // Second review (phone M3): a batch whose calls all went unanswered counts as one bad answer (each one cost the
            // topic's first page up to 14 s and never counted).
            if (asked.get() > 0 && answered.get() == 0) {
                int[] st = searchStrike(searchApiBad, false, true);
                searchApiBad = st[0];
                if (st[1] == 1 && searchApiDeadUntil < SystemClock.elapsedRealtime()) { searchApiDeadUntil = SystemClock.elapsedRealtime() + SEARCH_API_DEAD_MS; emptyDead = true; }
            }
            if (!got.isEmpty()) searchApiEmpty = 0;
            else if (answered.get() > 0 && bads.get() < answered.get() && ++searchApiEmpty >= SEARCH_API_EMPTY_STOP) {
                searchApiEmpty = 0;
                if (searchApiDeadUntil < SystemClock.elapsedRealtime()) { searchApiDeadUntil = SystemClock.elapsedRealtime() + SEARCH_API_DEAD_MS; emptyDead = true; }
            }
        }
        if (emptyDead) Diag.log("search calls stopped for 30 minutes (no answers or no lives, batch after batch): topics use TikTok's search pages");
        if (!got.isEmpty()) {
            catalogSee(got);
            // Round 23: what a topic's or the picks' search found belongs in Browse "All" as well (copies: a topic's own list
            // and the picks mark theirs).
            List<Room> copies = new ArrayList<>(got.size());
            for (Room r : got) copies.add(Room.fromJson(r.toJson()));
            synchronized (lock) { long now = SystemClock.elapsedRealtime(); for (Room r : copies) if (!r.saysMinor()) intoFeed(r, now); }
        }
        String sum = "search calls (" + kind + "): " + asked.get() + " words, " + got.size() + " lives in " + (SystemClock.elapsedRealtime() - t0) + " ms";
        synchronized (detail) { if (detail.length() > 0) sum += " [" + detail + "]"; }
        Diag.log(sum);
        return got;
    }

    // ---- round 23: the background search while Browse is open (see Sweep for the words, the order and the pace)

    private final Sweep sweep = new Sweep();
    private boolean sweepRead;                       // the words' memory was read from its file; hold sweep
    private final Sweep.Tally sweepTally = new Sweep.Tally();         // since the helper started; hold lock
    private final List<String> sweepNone = new ArrayList<>();         // words whose answers were empty, until a later one is not
    private final StringBuilder sweepLine = new StringBuilder();      // the log line being gathered (the search's thread only)
    private int sweepAnswers;                        // answers in this run, bad ones too (the search's thread only)
    private int sweepRun, sweepSilent, sweepLineN, sweepLineNew;      // the search's thread only
    private long sweepLastAt = -1;                                    // elapsedRealtime of its last search
    private volatile String sweepWord = "";                           // the word searched last, for the tablet's line
    private volatile String sweepSaid = "";                           // why it stopped last, for /diag
    /** A run goes on counting (its quick start, the good words first) when the last search was this recent. */
    static final long SWEEP_SAME_RUN_MS = 10 * 60_000L;
    /** Answers in a row with no live at all: TikTok answers, but gives the search nothing: it stops for 30 minutes. */
    static final int SWEEP_EMPTY_STOP = 10;
    /** Searches in a row the page never answered. */
    static final int SWEEP_SILENT_STOP = 3;
    static final int SWEEP_LOG_EVERY = 10;
    /** Seconds without any TikTok page before the search opens the LIVE page itself. */
    static final int SWEEP_OPEN_AFTER = 12;

    private File sweepFile() { return new File(app.getFilesDir(), Sweep.FILE); }

    private volatile boolean sweepOn;                // the background search runs now

    /** The search's thread starts: its words' memory is read once, and a new visit begins with the words that found most. */
    void sweepStart() {
        sweepOn = true;
        synchronized (sweep) {
            if (!sweepRead) {
                sweepRead = true;
                File f = sweepFile();
                if (f.exists() && f.length() < 200_000) {
                    try (InputStream in = new java.io.FileInputStream(f)) { sweep.parse(Net.readAll(in, 200_000), System.currentTimeMillis()); }
                    catch (Exception e) { Diag.log("background search: its memory could not be read: " + e.getClass().getSimpleName()); }
                }
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (sweepLastAt < 0 || now - sweepLastAt > SWEEP_SAME_RUN_MS) { sweepRun = 0; sweep.newRun(); }
        sweepSilent = 0;
        sweepAnswers = 0;
        sweepNone.clear();
    }

    /** Why the background search may not run now ("" = it may). Cheap; any thread. */
    String sweepStop(int sinceInterest) {
        String w = Sweep.stopWhy(feedSize(), sinceInterest, signedIn(), manualBusy(), captcha, backoffActive());
        if (!w.isEmpty()) return w;
        synchronized (lock) {
            long left = searchApiDeadUntil < 0 ? 0 : searchApiDeadUntil - SystemClock.elapsedRealtime();
            return left > 0 ? "TikTok's search gave the phone nothing; tried again in " + (left + 59_999) / 60_000 + " min" : "";
        }
    }

    /**
     * One background search: the next word, asked as TikTok's live search in the page that is open (no page is loaded or taken
     * for it, except that the LIVE page is opened when there has been none for {@link #SWEEP_OPEN_AFTER} waits: Browse's own
     * list opens it a moment after the search starts), its lives added to Browse "All". "ok", "wait" (no page is ready now;
     * {@code waits}: how many times in a row) or why the search stops. The search's own thread.
     */
    String sweepStep(int sinceInterest, int waits) {
        String stop = sweepStop(sinceInterest);
        if (!stop.isEmpty()) return stop;
        if (!pageReadyNow()) {
            boolean none;
            synchronized (lock) { none = page.isEmpty() && activeLists == 0; }
            if (none && waits >= SWEEP_OPEN_AFTER) { touch(); ensurePage(10_000); }
            return "wait";
        }
        String word = sweep.next(System.currentTimeMillis());
        if (word == null) return "every word was searched a short while ago";
        if (!paceSigned()) return "stopped";
        final int load;
        final String tpl;
        synchronized (lock) { load = loads; tpl = searchTemplate; lastUse = SystemClock.elapsedRealtime(); }
        String url = searchApiUrl(tpl, word, common(false));
        if (url == null) return "wait";
        sweepWord = word;
        long t0 = SystemClock.elapsedRealtime();
        String[] a = apiCall("GET", url, "", true, 9000, load);
        if (Thread.currentThread().isInterrupted()) return "stopped";
        long now = SystemClock.elapsedRealtime();
        if (a == null || parseInt(a[0]) <= 0) {
            boolean moved;
            synchronized (lock) { moved = load != loads; sweepTally.unanswered++; }
            if (moved) return "wait";                                  // another page opened: that word comes round again
            return ++sweepSilent >= SWEEP_SILENT_STOP ? "TikTok's page did not answer " + SWEEP_SILENT_STOP + " searches in a row" : "wait";
        }
        sweepSilent = 0;
        sweepAnswers++;
        sweepRun++;
        sweepLastAt = now;
        int http = parseInt(a[0]);
        Sweep.Answer r = Sweep.read(a[1], 80);
        boolean bad = searchAnswerBad(http, a[1], r.rooms.size(), r.code);
        int[] got = bad ? new int[]{0, 0} : sweepAdd(r.rooms, word, now);
        synchronized (lock) {
            sweepTally.calls++;
            sweepTally.lives += got[0];
            sweepTally.fresh += got[1];
            if (bad) sweepTally.bad++;
        }
        sweepLog(word, http, r, got, a[2]);
        if (bad) {
            // The rules of the topics' search calls (searchApi): 403 and three bad answers in a row stop every search call for
            // 30 minutes, "too many" (429) starts the shared pause. The next runs are slower as well.
            if (http == 429) refusedBy(http, "a background search");
            boolean dead;
            synchronized (lock) {
                int[] st = searchStrike(searchApiBad, false, true);
                searchApiBad = st[0];
                dead = st[1] == 1 || http == 403;
                if (dead) searchApiDeadUntil = now + SEARCH_API_DEAD_MS;
            }
            if (dead) sweep.refused(System.currentTimeMillis());              // a pause (429) counts when the run ends (sweepEnd)
            return dead || http == 429 ? "TikTok answered http " + http + ", status_code " + r.code : "ok";
        }
        synchronized (lock) { searchApiBad = 0; }
        long wall = System.currentTimeMillis();
        if (r.rooms.isEmpty()) {
            sweepNone.add(word);
            if (sweepNone.size() < SWEEP_EMPTY_STOP) return "ok";
            // Ten words in a row with nothing: that is TikTok's search, not the words, so none of them is marked as empty.
            sweepNone.clear();
            sweep.refused(wall);
            synchronized (lock) { searchApiDeadUntil = now + SEARCH_API_DEAD_MS; }
            return SWEEP_EMPTY_STOP + " searches in a row found nothing";
        }
        for (String w : sweepNone) sweep.answered(w, 0, 0, wall);
        sweepNone.clear();
        sweep.answered(word, got[0], got[1], wall);
        synchronized (lock) { searchApiEmpty = 0; }
        if (now - t0 > 6000) Diag.log("background search '" + word + "' took " + (now - t0) + " ms");
        return "ok";
    }

    /** The lives of one answer into Browse "All"'s list: {lives, new ones}. Those whose own words say under 18 are left out. */
    private int[] sweepAdd(List<Room> rooms, String word, long now) {
        List<Room> live = new ArrayList<>();
        for (Room r : rooms) {
            liveBySearch(r);
            if (!r.isLive() || r.user.isEmpty() || r.saysMinor()) continue;
            r.womanHint = Sweep.hintOf(word, r.nick, r.user);
            live.add(r);
        }
        int fresh = 0;
        synchronized (lock) {
            for (Room r : live) if (intoFeed(r, now)) fresh++;
            if (fresh > 0) lock.notifyAll();
        }
        if (!live.isEmpty()) catalogSee(live, false);
        return new int[]{live.size(), fresh};
    }

    /** One line in the log for every ten searches, and each search in /diag's summary. */
    private void sweepLog(String word, int http, Sweep.Answer r, int[] got, String how) {
        if (sweepLineN == 0) sweepLine.setLength(0);
        sweepLine.append(sweepLineN == 0 ? "" : ", ").append(word).append(' ');
        if (http != 200 || !r.json) sweepLine.append("http ").append(http);
        else sweepLine.append(got[0]).append('/').append(got[1]);
        if (r.json && r.code > 0) sweepLine.append(" (status_code ").append(r.code).append(')');
        sweepLineN++;
        sweepLineNew += got[1];
        if (sweepLineN >= SWEEP_LOG_EVERY || http != 200) sweepLogNow();
    }

    private void sweepLogNow() {
        if (sweepLineN == 0) return;
        Diag.log("background search: " + sweepLineN + " words, +" + sweepLineNew + " new lives, " + feedSize() + " held [" + sweepLine + "]");
        sweepLineN = 0;
        sweepLineNew = 0;
        Discover.STATS.set("background search", sweepText());
    }

    /** The search's thread ends ({@code ranMs}: how long it searched; {@code why}): what it learned goes to disk. */
    void sweepEnd(String why, int calls, long ranMs, boolean last) {
        if (last) sweepOn = false;
        long wall = System.currentTimeMillis();
        synchronized (lock) { sweepTally.busyMs += ranMs; }
        // TikTok's check or "slow down" came while it searched: whoever brought it on, the next searches are slower.
        if (sweepAnswers > 0 && (captcha || backoffActive())) sweep.refused(wall);
        sweepSaid = why;
        sweepLogNow();
        Discover.STATS.set("background search", sweepText());
        if (calls > 0) Diag.log("background search stopped after " + calls + " words in " + ranMs / 1000 + " s ("
                + (ranMs < 5000 ? "" : Math.round(calls * 60_000.0 / ranMs) + " a minute, ") + why + ")");
        if (!sweep.dirty()) return;
        File f = sweepFile(), tmp = new File(app.getFilesDir(), Sweep.FILE + ".tmp");
        synchronized (sweep) {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) { out.write(sweep.save().getBytes(StandardCharsets.UTF_8)); }
            catch (Exception e) { Diag.log("background search: its memory was not kept: " + e.getClass().getSimpleName()); return; }
            if (!tmp.renameTo(f)) tmp.delete();
        }
    }

    /** The gap before the next search: {@code tabletHas} lives of the list are on the tablet already. */
    long sweepGap(int tabletHas, boolean women) {
        return Sweep.gap(sweepRun, sweep.level(System.currentTimeMillis()), liveCount(women) - tabletHas > Sweep.AHEAD);
    }

    /** The word searched last and how many searches there were since the helper started (the tablet's line). */
    String sweepWord() { return sweepWord; }
    int sweepCalls() { synchronized (lock) { return sweepTally.calls; } }

    /** For /diag. */
    String sweepText() {
        long wall = System.currentTimeMillis();
        String t;
        synchronized (lock) {
            t = sweepTally.calls + " searches, " + sweepTally.lives + " lives, " + sweepTally.fresh + " new, " + sweepTally.bad + " bad, "
                    + sweepTally.unanswered + " unanswered, " + Math.round(sweepTally.perMinute()) + " a minute";
        }
        int lv = sweep.level(wall);
        String best = sweep.bestText(8);
        return t + (lv > 0 ? "; slowed " + lv + " steps after TikTok's stops" : "") + (sweepSaid.isEmpty() ? "" : "; stopped last: " + sweepSaid)
                + "; " + sweep.countText(wall) + (best.isEmpty() ? "" : "; best: " + best);
    }

    /** Round 16 (F6 a): may a catalog lookup still run (and count as checked)? Pure, unit-tested. */
    static boolean catalogLookupStillOk(long leftMs, boolean signed, boolean busy, boolean backoff, boolean pageReady) {
        return leftMs >= 2600 && signed && !busy && !backoff && pageReady;
    }

    // ---- co-hosts and battles on the watch page (N6)

    private final java.util.ArrayDeque<String> cohostQueue = new java.util.ArrayDeque<>();     // hold lock
    private final LinkedHashMap<String, Long> cohostTried = new LinkedHashMap<>();             // hold lock
    private boolean cohostRunning;                                                           // hold lock
    static final long COHOST_GAP_MS = 30_000, COHOST_RETRY_MS = 20 * 60_000L;
    static final int COHOST_PER_LIVE = 6;
    private String cohostWatched = "";                                                       // hold lock
    private int cohostCount;                                                                 // hold lock

    /**
     * Round 15 (N6): handles the watch page's socket named in a battle / co-host message (bridge.js). Each is looked up once
     * (signed, through the page already open: no page load), at most one every 30 s; a live one joins the related lives (◈).
     */
    private void cohosts(String watched, List<String> names) {
        if (!signedIn() || names.isEmpty()) return;
        boolean start = false;
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            for (String n : names) {
                String k = n.toLowerCase(java.util.Locale.ROOT);
                if (k.equalsIgnoreCase(watched)) continue;
                Long t = cohostTried.get(k);
                if (t != null && now - t < COHOST_RETRY_MS) continue;
                if (cohostQueue.contains(k) || cohostQueue.size() >= 6) continue;
                cohostQueue.add(k);
            }
            cohostWatchedNow = watched;         // Round 16 (F6 b): the live the newest names came from
            if (!cohostRunning && !cohostQueue.isEmpty()) { cohostRunning = true; start = true; }
        }
        if (start) new Thread(this::cohostLoop, "cohosts").start();
    }

    private String cohostWatchedNow = "";                                                    // hold lock

    private void cohostLoop() {
        boolean emptied = false;
        try {
            while (true) {
                String n, watched;
                synchronized (lock) {
                    n = cohostQueue.poll();
                    // Round 16 (F6 b): "not running" is set in the same lock as the empty poll, so a name queued just after is
                    // never cleared unread (before, the finally block cleared the queue after the last poll).
                    if (n == null) { cohostRunning = false; emptied = true; return; }
                    watched = cohostWatchedNow;
                    cohostTried.put(n, SystemClock.elapsedRealtime());
                    while (cohostTried.size() > 200) evictFirst(cohostTried);
                }
                if (backoffActive() || captcha || !signedIn()) return;
                // Round 15 audit: battle messages can list viewers too: at most 6 lookups per live watched.
                synchronized (lock) {
                    if (!watched.equalsIgnoreCase(cohostWatched)) { cohostWatched = watched; cohostCount = 0; }
                    if (++cohostCount > COHOST_PER_LIVE) return;
                }
                if (!paceSigned()) return;
                Room r = lookupSigned("@" + n, 9000, false);
                if (r != null && r.isLive()) {
                    r.seenAt = SystemClock.elapsedRealtime();
                    r.trimStreams();
                    if (r.pick == Room.PICK_NONE && r.follow == 0) r.pick = Room.PICK_RELATED;
                    synchronized (lock) {
                        if (related.size() >= MAX_RELATED) evictOldest(related);
                        related.put(r.key(), r);
                    }
                    Diag.log("co-host while watching @" + watched + ": @" + n + " is live");
                    Discover.STATS.misc("co-host of @" + watched + ": @" + n + " live");
                }
                Thread.sleep(COHOST_GAP_MS);
            }
        } catch (InterruptedException ignored) {
        } catch (Throwable e) { Diag.log("co-hosts: " + e);                  // audit: never the helper's process
        } finally {
            if (!emptied) synchronized (lock) { cohostRunning = false; cohostQueue.clear(); }
        }
    }

    // ---- the backup's picks in one ask (S1 4.4)

    /** Catalog creators looked up per /picks (a few: each is one signed call), and how soon one is looked up again. */
    static final int PICKS_CATALOG = 8;
    static final long CATALOG_RECHECK_MS = 10 * 60_000L;
    private volatile Catalog.Scorer catalogScorer;

    /** Round 15: a catalog scorer from Tj's model (reads the weights only: safe beside a sort on another thread). */
    static Catalog.Scorer catalogScorerFor(Model m) {
        if (m == null) return null;
        return e -> {
            Room r = new Room();
            r.user = e.user; r.title = e.words; r.tag = e.tag; r.viewers = e.viewers; r.gender = e.gender; r.status = 2;
            return m.score(Model.features(r, phoneMarkOf(e.user), -1));        // Round 16 (F13): Tj's ♀/♂ mark counts
        };
    }

    /** Round 15 (C): how the catalog's creators are ranked (Tj's taste, sent by the tablet); null: by sightings only. */
    void setCatalogScorer(Catalog.Scorer s) { catalogScorer = s; }

    /**
     * Round 15 (S1 4.4, N5, R4, R5): the backup's candidates in one ask: the related lives (◈), catalog creators likely live
     * at this hour (looked up, at most {@link #PICKS_CATALOG}), and TikTok's live search for {@code terms}. Marked: related
     * ◈, the rest ✧ (◉ when followed). {@code note} gets a one-line account. Worker thread; never loads a page except
     * when none is open.
     */
    public List<Room> picks(List<String> terms, long ms, StringBuilder note) {
        long t0 = SystemClock.elapsedRealtime(), deadline = t0 + ms;
        LinkedHashMap<String, Room> out = new LinkedHashMap<>();
        List<Room> rel = relatedLives(40);
        for (Room r : rel) out.put(r.user.toLowerCase(java.util.Locale.ROOT), copyAs(r, Room.PICK_RELATED));
        // Catalog: creators seen live at this hour on other days. One live in the phone's lists already needs no lookup.
        ensureCatalog();
        java.util.HashMap<String, Room> liveNow = new java.util.HashMap<>();
        synchronized (lock) {
            for (Room r : feed.values()) if (r.isLive() && !r.user.isEmpty()) liveNow.put(r.user.toLowerCase(java.util.Locale.ROOT), r);
        }
        int how = Catalog.hourOfWeek(System.currentTimeMillis(), java.util.TimeZone.getDefault());
        List<String> likely = catalog.likelyNow(how, PICKS_CATALOG * 3, out.keySet(), catalogScorer, t0, CATALOG_RECHECK_MS);
        int fromLists = 0, looked = 0;
        final java.util.concurrent.ConcurrentLinkedQueue<String> todo = new java.util.concurrent.ConcurrentLinkedQueue<>();
        for (String u : likely) {
            Room have = liveNow.get(u);
            if (have != null) { if (!out.containsKey(u)) { out.put(u, copyAs(have, Room.PICK_BACKUP)); fromLists++; } }
            else if (todo.size() < PICKS_CATALOG) todo.add(u);
        }
        final List<Room> found = java.util.Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicInteger lookedUp = new java.util.concurrent.atomic.AtomicInteger();
        // Round 15 audit: a page that is ready first (right after a For You page reading the LIVE page is still loading:
        // every lookup returned nothing and those creators were skipped for 10 minutes).
        if (!todo.isEmpty() && signedIn() && !backoffActive() && ensurePage(Math.min(6000, ms / 4))) {
            final long until = Math.min(deadline - 2000, t0 + ms / 2);
            List<Thread> ts = new ArrayList<>();
            for (int i = 0; i < Math.min(2, todo.size()); i++) {
                Thread t = new Thread(() -> {
                    try {
                        String u;
                        while ((u = todo.poll()) != null && SystemClock.elapsedRealtime() < until - 2500) {
                            if (!pageReadyNow() || !paceSigned()) break;
                            // Round 16 (F6 a): the pace may have eaten the time, or a pause begun: then this creator is not
                            // marked checked (lookupSigned would return nothing without asking, and it was skipped 10 min).
                            if (!catalogLookupStillOk(until - SystemClock.elapsedRealtime(), signedIn(), manualBusy(), backoffActive(), pageReadyNow())) break;
                            Room r = lookupSigned("@" + u, until - SystemClock.elapsedRealtime(), false);
                            catalog.checked(u, SystemClock.elapsedRealtime());      // only once it was really looked up
                            lookedUp.incrementAndGet();
                            if (r != null && r.isLive()) { if (r.user.isEmpty()) r.user = u; r.seenAt = SystemClock.elapsedRealtime(); r.trimStreams(); found.add(r); }
                        }
                    } catch (Throwable e) { Diag.log("picks: catalog lookup: " + e); }
                }, "picks-catalog");
                t.start();
                ts.add(t);
            }
            for (Thread t : ts) {
                try { t.join(Math.max(1, until - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        looked = lookedUp.get();
        int catalogLive;
        synchronized (found) {
            catalogLive = found.size();
            for (Room r : found) { String k = r.user.toLowerCase(java.util.Locale.ROOT); if (!out.containsKey(k)) out.put(k, copyAs(r, Room.PICK_BACKUP)); }
        }
        // Search calls for the learned words (when TikTok answers them; else the tablet asks the old search topic).
        int searched = 0;
        boolean searchOn = searchApiUsable();
        long left = deadline - SystemClock.elapsedRealtime();
        if (searchOn && terms != null && !terms.isEmpty() && left > 5000) {
            for (Room r : searchApi(terms, left - 1000, "picks")) {
                String k = r.user.toLowerCase(java.util.Locale.ROOT);
                if (!k.isEmpty() && !out.containsKey(k)) { out.put(k, copyAs(r, Room.PICK_BACKUP)); searched++; }
            }
        }
        String line = "picks: " + rel.size() + " related, catalog " + catalog.size() + " creators, " + likely.size() + " likely now, "
                + fromLists + " live in the lists, " + catalogLive + " of " + looked + " looked up live, search "
                + (searchOn ? searched + " lives" : "off") + " in " + (SystemClock.elapsedRealtime() - t0) + " ms";
        Diag.log(line);
        Discover.STATS.set("last picks", line.substring(7));
        // Round 15 audit: "searched" only when the calls found lives (else the tablet uses its search topic, as before).
        if (note != null) note.append(searchOn && searched > 0 ? "searched" : "nosearch");
        return new ArrayList<>(out.values());
    }

    /** A copy of a room marked as a pick (the lists' own rooms keep their marks). Followed lives stay ◉. */
    private static Room copyAs(Room r, int pick) {
        Room c = Room.fromJson(r.toJson());
        c.seenAt = r.seenAt;
        c.pick = r.follow > 0 || r.pick == Room.PICK_FOLLOWING ? Room.PICK_FOLLOWING : pick;
        return c;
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
            int added = 0, total, relatedAdded = 0;
            String chainStopped = null, relatedFrom = null;
            List<Room> seenLive = new ArrayList<>();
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
                            : page.startsWith("search:") ? searchFound : "fyp".equals(page) ? fypFound : found;
                    // Round 15 (study R4): on a creator's live page (chat, /watch, a live lookup) the lives TikTok shows beside
                    // that creator are its own "more like this" picks for the signed-in account: kept apart (related), marked ◈.
                    String pageUser = page.startsWith("user:") ? page.substring(5) : null;
                    // Round 23 (Tj: "I don't want the tiktok gaming feed"): the page asks that channel by itself; its lives are left
                    // out, except of creators he follows.
                    final boolean games = toFeed && src != null && Discover.GAMING.equals(Discover.channelOf(absolute(src)));
                    List<Long> order = toFeed ? new ArrayList<>() : null;    // second review (logic M2): answer order
                    for (int i = 0; i < a.length(); i++) {
                        Room r = Room.parseAny(a.optJSONObject(i));
                        if (r == null || games && r.follow == 0) continue;
                        LinkedHashMap<String, Room> tg = target;
                        if (pageUser != null && target == found && !r.user.isEmpty() && !r.user.equalsIgnoreCase(pageUser)) tg = related;
                        int cap = tg == feed ? MAX_FEED : tg == related ? MAX_RELATED : MAX_LIST;
                        if (r.status == 4) {
                            // Ended. The profile map drops it; the paged lists keep the entry, marked ended and without
                            // streams, so later pages do not shift (the tablet drops status 4; prune removes it later).
                            Room old = tg.get(r.key());
                            if (old != null) {
                                if (tg == found || tg == related) tg.remove(r.key());
                                else { old.status = 4; old.streams.clear(); }
                            }
                            continue;
                        }
                        // A search answer's room (owner, id, title) often has no status and no streams: a search on
                        // LIVE only lists lives, so it counts as live; the tablet looks its streams up when tapped.
                        if (searchPage) liveBySearch(r);
                        if (!r.isLive()) continue;              // the tablet could not show it either (one rule: Room.isLive)
                        if (order != null && order.size() < 60) order.add(r.viewers);
                        r.seenAt = now;
                        if (tg != found) r.trimStreams();       // the tablet's first choices only (memory; /room has them all)
                        if (tg == related) {
                            if (r.pick == Room.PICK_NONE && r.follow == 0) r.pick = Room.PICK_RELATED;
                            if (!related.containsKey(r.key())) relatedAdded++;
                            relatedFrom = pageUser;
                            // Round 23: they join Browse "All" too (18-25 for each live Tj opens, by his log), a copy of their
                            // own: as page data they were only lent out for "For you" and forgotten after 15 minutes.
                            if (!feed.containsKey(r.key())) { Room copy = Room.fromJson(r.toJson()); intoFeed(copy, now); }
                        }
                        if (seenLive.size() < 200) seenLive.add(r);
                        // Round 18 (F5): how often the card picture is TikTok's live cover, the creator's photo, or none.
                        if (r.cover.isEmpty()) coversNone++; else if (r.coverIsAvatar) coversAvatar++; else coversLive++;
                        Room old = tg.get(r.key());
                        if (old == null) {
                            // Full: the oldest entry makes room (it is the most likely to have ended), so new lives still come in.
                            if (tg.size() >= cap) evictOldest(tg);
                            tg.put(r.key(), r);
                            if (tg == target) added++;
                        } else if (r.hasStreams() || !old.hasStreams()) tg.put(r.key(), merge(old, r));
                        else { old.seenAt = now; if (r.status != 0) old.status = r.status; if (r.viewers >= 0) old.viewers = r.viewers; if (old.cover.isEmpty()) old.cover = r.cover; if (r.follow > 0) old.follow = r.follow; }   // keep its streams, take the new count
                        // Lives of accounts the signed-in owner follows (TikTok says so in the room, or the answer
                        // came from a "following" source): kept for Browse "Following".
                        if (r.follow > 0 || TikTokWeb.isFollowingSource(src)) {
                            Room f = tg.get(r.key());
                            if (f != null) { f.pick = Room.PICK_FOLLOWING; following.remove(r.key()); following.put(r.key(), f); }
                            while (following.size() > MAX_FOLLOWING) evictOldest(following);
                        }
                    }
                    if (pool != null && added > 0) pool.lastAdd = now;
                    if (toFeed) feedGain += added;
                    if (src != null && FEED_SRC.matcher(src).find()) {
                        int fol = 0;
                        for (int i = 0; i < a.length(); i++) {
                            JSONObject ro = a.optJSONObject(i), ow = ro == null ? null : ro.optJSONObject("owner");
                            JSONObject fi = ow == null ? null : ow.optJSONObject("follow_info");
                            if (fi != null && fi.optInt("follow_status", 0) > 0) fol++;
                        }
                        Discover.STATS.feedFresh(absolute(src), added, fol);
                        if ("live".equals(page)) {
                            Discover.Chain ch = chain(Discover.channelOf(absolute(src)), false);
                            boolean was = ch.stopped;
                            ch.fresh(added, a.length());
                            if (ch.main && order != null && order.size() >= 2) { mainRho = Discover.popularity(order); mainRhoN = order.size(); mainRhoAt = now; }
                            if (ch.stopped && !was) chainStopped = ch.ch + ": " + ch.stopWhy;
                        }
                    }
                    total = target.size();
                    Discover.STATS.set("covers (live still / avatar / none)", coversLive + " / " + coversAvatar + " / " + coversNone);   // round 18 (F5)
                    String name = shortUrl(src);
                    firstFromSrc = added > 0 && srcLogged.size() < 40 && srcLogged.add(name);
                    lock.notifyAll();
                }
                if (firstFromSrc) Diag.log("rooms on " + pageName() + " from source " + shortUrl(src));
                if (chainStopped != null) Diag.log("feed chain " + chainStopped + ": stopped");
                if (added > 0) Diag.log("+" + added + " lives from " + shortUrl(src) + " (" + total + " in list)");
                if (relatedAdded > 0) Diag.log("related while watching @" + relatedFrom + ": +" + relatedAdded + " lives");
                if (!seenLive.isEmpty()) catalogSee(seenLive);
            } catch (Exception e) {
                Diag.log("could not read rooms from " + shortUrl(src) + ": " + e);
            }
        }

        @JavascriptInterface
        public void seen(String url) {
            if (!trusted() || url == null) return;
            List<String> newNames = null;
            boolean oursSeen = false;
            synchronized (lock) {
                seenUrls.addLast(shortUrl(url));
                while (seenUrls.size() > 40) seenUrls.removeFirst();
                // The page's own requests are the model for the phone's (their common parameters; kept, never logged).
                String abs = absolute(url);
                if (abs.startsWith("https://www.tiktok.com/api/") && abs.indexOf('?') > 0) apiTemplate = abs;
                // Round 15 (R5): the page's own live-search address, copied for the phone's own search calls.
                if (isLiveSearchUrl(abs)) searchTemplate = abs;        // audit: the live search's own path only
                else if (isWebcastModel(abs)) webcastTemplate = abs;
                // Round 13b: the webcast host the page really uses (webcast.us.tiktok.com in the US), for signed lookups.
                if (abs.startsWith("https://webcast") && abs.contains(".tiktok.com/webcast/")) webcastHost = webcastBaseOf(abs);
                // Only TikTok's LIVE feed itself is replayed for more, and only from the LIVE page.
                if (url.contains("/webcast/feed") && "live".equals(page)) {
                    // Round 15 (C4): the address goes to its own channel's chain; the page's first channel is the main one.
                    String ch = Discover.channelOf(abs);
                    oursSeen = isOurReplay(abs);
                    Discover.Chain c = chain(ch, false);
                    if (mainCh.isEmpty() && !oursSeen) { mainCh = ch; c.main = true; }
                    if (!oursSeen) c.template = abs;
                    for (String k : paramNames(url)) {
                        if (feedParams.size() < 80 && feedParams.add(k)) { if (newNames == null) newNames = new ArrayList<>(); newNames.add(k); }
                    }
                }
            }
            if (newNames != null) Diag.log("feed address names: " + newNames);
            // Round 15 (study S1 R1, supplement C4): the VALUES of a few harmless parameters, per channel, logged when they change.
            if (url.contains("/webcast/feed")) {
                String p = Discover.STATS.feedRequest(absolute(url), oursSeen);
                if (p != null) Diag.log("feed params " + p);
            }
        }

        /** Paging values from a LIVE feed answer (bridge.js feedPage). */
        @JavascriptInterface
        public void page(String url, String json) {
            if (!trusted() || json == null) return;
            try {
                JSONObject o = new JSONObject(json);
                // Round 15: how many rooms the answer carried (bridge.js), for the discovery summary and its chain; then the
                // paging, into that channel's own chain (C4: never into another channel's).
                int roomsIn = o.optInt("__rooms", -1);
                o.remove("__rooms");
                Object hm = o.opt("has_more");
                String abs = url == null ? "" : absolute(url);
                if (roomsIn >= 0 && url != null) Discover.STATS.feedAnswer(abs, roomsIn, hm == null ? null : String.valueOf(hm));
                String stopped = null, newMain = null;
                synchronized (lock) {
                    if (!"live".equals(page) || url == null) return;
                    Discover.Chain c = chain(Discover.channelOf(abs), false);
                    boolean was = c.stopped;
                    if (roomsIn >= 0) c.answered(roomsIn);
                    if (c.stopped && !was) stopped = c.ch + ": " + c.stopWhy;
                    Discover.Chain m = mainCh.isEmpty() ? null : chains.get(mainCh);
                    if (Discover.betterMain(m, c, roomsIn)) {              // round 23
                        m.main = false;
                        c.main = true;
                        mainCh = c.ch;
                        newMain = m.ch + " -> " + c.ch;
                    }
                    if (o.length() > 0) {                     // no paging values: the cursor stays as it was
                        if (!isOurReplay(abs) || c.template.isEmpty()) c.template = abs;
                        c.cursor.clear();
                        java.util.Iterator<String> it = o.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            Object v = o.opt(k);
                            if ("has_more".equals(k)) {
                                c.hasMore = !(Boolean.FALSE.equals(v) || "false".equals(String.valueOf(v)) || "0".equals(String.valueOf(v)));
                            } else if (v != null && v != JSONObject.NULL) {
                                c.cursor.put(k, String.valueOf(v));
                            }
                        }
                    }
                }
                if (stopped != null) Diag.log("feed chain " + stopped + ": stopped");
                if (newMain != null) Diag.log("feed main channel " + newMain + " (it carries more lives)");
            } catch (Exception e) {
                Diag.log("could not read feed paging: " + e);
            }
        }

        /**
         * Round 13: who the page's own data says is signed in (bridge.js acctScan): a handle, or "" with how="page-none"
         * when the page has TikTok's app context but no user in it. Untrusted: only a clean handle is kept.
         */
        @JavascriptInterface
        public void account(String name, String how) {
            if (!trusted()) return;
            onAccountSeen(Reco.cleanName(name), how == null ? "" : how);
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

        /** Round 15 (N11): the field names of one room of each kind of answer, and its tag-like fields (bridge.js roomKeys). */
        @JavascriptInterface
        public void roomKeys(String line) {
            if (!trusted() || line == null) return;
            String t = line.length() > 1800 ? line.substring(0, 1800) : line;
            Discover.STATS.keys(t);
            // Round 15 audit: logged once per kind of page per run (each page load sent them again: log spam).
            int c = t.indexOf(':');
            String kind = c > 0 && c < 40 ? t.substring(0, c) : t.length() > 40 ? t.substring(0, 40) : t;
            boolean first;
            synchronized (lock) { first = roomKeysLogged.add(kind) && roomKeysLogged.size() < 30; }
            if (first) Diag.log("room fields " + (t.length() > 380 ? t.substring(0, 380) : t));
        }

        /** Round 15 (S1 R1/R5): a search answer's http status, TikTok's status_code and its rooms. */
        @JavascriptInterface
        public void answerStat(String kind, String url, int status, int rooms, int code) {
            if (!trusted() || url == null) return;
            String q = Discover.param(url, "keyword");
            if (q == null) q = Discover.param(url, "q");
            String line = shortUrl(url).replace("https://www.tiktok.com", "") + (q == null ? "" : " '" + q + "'") + ": http " + status
                    + ", " + rooms + " rooms, status_code " + code;
            Discover.STATS.search(line);
            Diag.log("search answer " + line);
        }

        /** Round 15 (N6): handles named in a battle / co-host message on the watch page (bridge.js), checked one by one. */
        @JavascriptInterface
        public void cohosts(String path, String csv) {
            if (!trusted() || csv == null || path == null) return;
            String watched;
            synchronized (lock) { watched = page.startsWith("user:") ? page.substring(5) : ""; }
            if (watched.isEmpty()) return;
            List<String> names = new ArrayList<>();
            for (String x : csv.split(",")) { String c = Reco.cleanName(x); if (c.length() >= 3 && c.matches(".*[A-Za-z].*") && names.size() < 6) names.add(c); }
            if (!names.isEmpty()) TikTokBridge.this.cohosts(watched, names);
        }

        /** Round 15 (N6): the message kinds the live page's socket carried (names and counts only), at most once a minute. */
        @JavascriptInterface
        public void wsKinds(String path, String text) {
            if (!trusted() || text == null) return;
            String t = (path == null ? "" : path) + ": " + (text.length() > 300 ? text.substring(0, 300) : text);
            Discover.STATS.ws(t);
            // Round 15 audit: the log only when the set of message names changes (the counts change every minute).
            String names = text.replaceAll("[0-9]+", "");
            boolean changed;
            synchronized (lock) { changed = !names.equals(wsNamesLogged); wsNamesLogged = names; }
            if (changed) Diag.log("ws methods " + t);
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

        @JavascriptInterface
        public void state(String s, String url) {
            if (!trusted()) return;
            boolean cap = "captcha".equals(s);
            boolean was = captcha;
            // Round 24: the check the tablet knows of already (its page still answers while the next one loads, or shows it again).
            boolean known = cap && !was && checkUrl.equals(url) && checkWanted() != 0;
            if (cap != was) Diag.log(cap ? "TikTok is showing a check on " + shortUrl(url) : "page ok: " + shortUrl(url));
            captcha = cap;
            // A check: TikLive's own asks pause (so the account is not flagged). Round 12 F2: once per check (each scan of
            // the same check page used to make the pause longer again). Passed by hand on the phone's screen: the owner
            // is there and the page is fine, so they go on (F3: within a minute of hiding that same page, not 5 s).
            // Round 24: while the tablet shows the check, the next puzzle of the same check begins no new pause; that view says
            // itself when the check is gone (checkPassed).
            if (cap && LoginGuard.trustedHost(url) && !LoginGuard.isLoginPage(url)) checkUrl = url;
            if (armCheck(was, cap)) { if (checkPhase != 2) { if (!known) checkNo++; noteRefused("check", "a page"); } }
            else if (!cap && ownerPassed(onScreen, SystemClock.elapsedRealtime() - ownerSawAt, ownerSawUrl, url)) liftCheck();
            synchronized (lock) {
                if (state.startsWith("loading")) state = cap ? "check" : "ready";
                else if (cap) state = "check";
                else if ("check".equals(state)) state = "ready";
                lock.notifyAll();
            }
            if (cap != was) checkSaid();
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
                if (!apiPending.contains(id)) return;                  // round 12 F16: nobody waits for it any more
                while (apiReplies.size() >= 32) apiReplies.remove(apiReplies.keySet().iterator().next());     // audit: was 8
                apiReplies.put(id, new String[]{Integer.toString(status), text == null ? "" : text, how == null ? "" : how});
                lock.notifyAll();
            }
        }

        /**
         * The answer to one of the phone's asks (bridge.js answer(id, ...): the chat box, the follow button). Kept only
         * while that ask still waits, so a late answer is dropped, not read by the next ask (review L6).
         */
        @JavascriptInterface
        public void answer(String id, String json) {
            if (!trusted() || id == null || json == null || json.length() > 20_000) return;
            synchronized (lock) {
                if (pageAnswers.get(id) != PENDING) return;         // nobody waits for it (late, or never asked)
                pageAnswers.put(id, json);
                lock.notifyAll();
            }
        }

        /** TikTok answered one of the page's requests the phone reads (posts, accounts, follow, chat, the feed) with 403/429. */
        @JavascriptInterface
        public void refused(String kind, int status) {
            if (!trusted() || (status != 403 && status != 429)) return;
            String k = kind == null ? "a request" : kind.length() > 20 ? kind.substring(0, 20) : kind;
            // A refused chat request is about that message (its signing, a muted account), not the account's pace.
            if ("chat-send".equals(k) && status != 429) return;
            noteRefused("http:" + status, k);
        }

        @JavascriptInterface
        public void reply(String id, int status, String body) {
            if (!trusted()) return;
            String chStop = null, ch;
            boolean mainCh = true;
            synchronized (lock) {
                replayCounts.merge(status, 1, Integer::sum);
                ch = id == null ? null : replayCh.remove(id);
                Discover.Chain c = ch == null ? null : chains.get(ch);
                if (c != null) {
                    boolean was = c.stopped;
                    mainCh = c.main;
                    // Second review (phone M2): an extra (unproven) channel that TikTok forbids stops at once.
                    if (status == 403 && !c.main && !c.stopped) c.stop("http 403");
                    c.refusedBy(status);
                    boolean off = c.replayOff;
                    c.replayStatus(status);                         // Round 16 (F16)
                    if (c.stopped && !was) chStop = c.ch + ": " + c.stopWhy;
                    else if (c.replayOff && !off) chStop = c.ch + ": replays off after " + Discover.CHAIN_ZERO_STOP + " with no answer";
                }
            }
            boolean viaFetch = "fetch".equals(body);
            if (viaFetch) Diag.log("feed repeat via fetch" + (ch == null ? "" : " (channel " + ch + ")") + ": status " + status);
            else if (status != 200) Diag.log("feed repeat" + (ch == null ? "" : " (channel " + ch + ")") + " answered " + status);
            if (chStop != null) Diag.log("feed chain " + chStop + (chStop.contains("replays off") ? "" : ": stopped"));
            // TikTok says "too many" or "forbidden": TikLive's own asks pause (the page itself still works).
            // Second review (phone M2): a 403 on an extra channel stops that chain only; the shared pause is for "too many"
            // (429) and for the page's own main channel.
            if (status == 429 || (status == 403 && mainCh)) noteRefused("http:" + status, "the feed repeat");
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
        if (fresh.pick == 0) fresh.pick = old.pick;
        if (fresh.tag.isEmpty()) fresh.tag = old.tag;
        fresh.womanHint = Math.max(fresh.womanHint, old.womanHint);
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
