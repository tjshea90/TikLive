package com.tj.tiklive;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phone only. A small HTTP server on port 8833 (LinkMeter uses 8765-8767 and FastWifi 8797) that the tablet asks
 * for the LIVE feed, search results and single lives, plus a queue of lives shared from the phone's TikTok app.
 * Only addresses on the local network may use it, never a web page (see {@link Pairing#fromWebPage}).
 */
public final class HelperService extends Service {
    public static final int PORT = 8833;
    private static final String CHANNEL = "helper";
    private static final int NOTE_ID = 1, NOTE_OPEN = 31;

    private static volatile HelperService running;
    private static final Object SHARE_LOCK = new Object();
    // Seeded from the clock so a restarted helper never goes back to a number the tablet has already seen.
    private static int shareSeq = (int) (System.currentTimeMillis() / 1000L);
    private static int waitGen;                       // each /wait takes the next number: an older one still parked answers at once
    private static String shareTarget = "";
    private static Room shareRoom;
    private static long shareAt;                       // System.currentTimeMillis() of the last share, 0 when none
    public static final AtomicInteger served = new AtomicInteger();
    public static volatile String lastClient = "";
    /** The key the tablet that last talked to this helper sent (for "Lock to my tablet"); never logged. */
    public static volatile String lastKey = "";
    private static volatile boolean portBusy;

    private volatile ServerSocket server;
    private volatile boolean stopping;
    private ThreadPoolExecutor pool;
    private Thread acceptor;
    private PowerManager.WakeLock wake;
    private final AtomicInteger active = new AtomicInteger();   // requests doing real work now (the wake lock follows them)
    private long heldUntil;                                     // when the wake lock's own timeout ends it (hold this)
    private final Runnable letGo = this::releaseIfIdle;         // the wake lock goes a moment after the last request
    private long lastFullLog;                                   // the "queue full" log line, at most once a minute
    private volatile long updateHoldUntil;                      // an update downloads until then: the wake lock stays (or until the update thread ends)
    private volatile long updateDoneAt;                         // battery audit TL-10: when the last update thread ended (elapsedRealtime)
    private final Handler main = new Handler(Looper.getMainLooper());
    private TikTokBridge bridge;
    private String lastNote = "";
    // Read once (round 11): /ping and every /wait said them, each a PackageManager call. An update restarts the process.
    private String versionName = "?";
    private int versionCode;

    // Asleep: the TikTok page is closed and nothing holds the phone awake; only the listener waits for the tablet.
    // The tablet wakes the helper when TikLive opens there (/wake, or a list request) and puts it to sleep when TikLive
    // closes there (/sleep, after a minute's grace). Three minutes without hearing from the tablet does the same.
    // Round 11: it also starts asleep, and only /wake, the tablet's work requests and its share watch wake it (wakeFor).
    private static volatile boolean asleep;
    private volatile long asleepAt;                  // when it last went to sleep (for "resting for N min" in Settings)
    private volatile long lastTablet = SystemClock.elapsedRealtime();
    /** When the tablet last said /sleep (elapsedRealtime), -1 when it has not since the helper started or since /wake. */
    private volatile long lastSleepAsk = -1;
    /** Round 14 F4: the tablet's opening of TikLive that the last /sleep ended ("" none or an older tablet). */
    private volatile String closedOpen = "";
    /** Awake only to answer a request that came just after TikLive closed on the tablet: it rests again soon (briefSleep). */
    private volatile boolean briefWake;
    static final long SLEEP_GRACE_MS = 60_000, NO_TABLET_MS = 3 * 60_000;
    /**
     * Round 11. For this long after /sleep a request may be one the closing tablet had already sent (the chat poll and the
     * share watch are nearly always on their way): it never wakes the helper fully. And a helper woken by one rests again this
     * long after the last such request ends.
     */
    static final long STRAY_MS = 10_000, BRIEF_MS = 30_000;
    /**
     * Round 11: the resting state (asleep, briefWake, the tick, the pending sleeps) changes only while holding this. Requests
     * wake the helper on worker threads while it goes to sleep on the main thread; without it a wake could land between
     * "asleep" and "no tick" and leave an awake helper with no tick, which then never rests (nor closes its page).
     */
    private final Object stateLock = new Object();
    private final Runnable sleepNow = () -> goToSleep(false);
    private final Runnable briefSleep = new Runnable() {
        @Override public void run() {
            if (!briefWake || running != HelperService.this) return;
            if (active.get() > 0) { main.postDelayed(this, BRIEF_MS); return; }    // never in the middle of an answer
            goToSleep(true);
        }
    };

    public static boolean isRunning() { return running != null; }

    /** On, but resting until the tablet opens TikLive. */
    public static boolean isAsleep() { return running != null && asleep; }

    /** Another app holds the port, so the tablet cannot connect even though the helper is on. */
    public static boolean portBusy() { return portBusy; }

    public static void start(Context c) {
        Intent i = new Intent(c, HelperService.class);
        c.startForegroundService(i);
    }

    public static void stop(Context c) { c.stopService(new Intent(c, HelperService.class)); }

    /** From the share screen: the tablet plays this next. */
    public static void share(String target, Room room) {
        synchronized (SHARE_LOCK) {
            shareSeq++;
            shareTarget = target;
            shareRoom = room;
            shareAt = System.currentTimeMillis();
            SHARE_LOCK.notifyAll();
        }
        Diag.log("shared to tablet: " + target);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        bridge = TikTokBridge.get(this);
        bridge.onCheckChange(() -> { synchronized (SHARE_LOCK) { SHARE_LOCK.notifyAll(); } main.post(this::update); });       // round 24
        // Round 15 (N1): the model the tablet last sent (kept across restarts), for "For you" and the catalog.
        try {
            String raw = new Prefs(this).phoneModel();
            if (raw.startsWith("m1;") && !TikTokBridge.hasPhoneModel()) {
                Model m = Model.parse(raw, "");
                TikTokBridge.setPhoneModel(m);
                bridge.setCatalogScorer(TikTokBridge.catalogScorerFor(m));
            }
            TikTokBridge.setPhoneMarks(Prefs.parseMarks(new Prefs(this).phoneMarks()));     // Round 16 (F13)
        } catch (Exception ignored) { }
        portBusy = false;
        // Round 11: started by a boot, an update, LinkMeter or the switch on the phone, the helper rests at once (the listener
        // only: no tick, no page). It used to start awake and rest only after the 3-minute fallback. TikLive on the tablet
        // always sends /wake when it opens, and a tablet that is already open wakes it with its next list ask or share watch.
        asleep = true;
        asleepAt = SystemClock.elapsedRealtime();
        versionName = BuildConfigVersion.name(this);
        versionCode = Updater.installedCode(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Tablet helper", NotificationManager.IMPORTANCE_LOW));
        lastNote = noteText();
        Notification n = note(lastNote);
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTE_ID, n);
        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TikLive:helper");
        wake.setReferenceCounted(false);
        // Six workers for the long polls (/wait 25 s, lists up to 40 s) next to quick ones; idle workers end after 30 s,
        // so a sleeping helper holds no threads. At most 16 wait: the tablet uses about four at once, so a full queue
        // means something else on the network is flooding the port, and those connections are closed at once.
        pool = new ThreadPoolExecutor(6, 6, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16));
        pool.allowCoreThreadTimeOut(true);
        acceptor = new Thread(this::acceptLoop, "helper-accept");
        acceptor.start();
        running = this;
        Diag.log("helper started on port " + PORT + ", resting until TikLive opens on the tablet");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override
    public void onDestroy() {
        running = null;
        stopping = true;
        bridge.onCheckChange(null);
        main.removeCallbacksAndMessages(null);       // the tick, a pending sleep, and every other post
        stopHarvest();
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        if (pool != null) pool.shutdownNow();
        if (wake != null && wake.isHeld()) wake.release();
        bridge.destroy();             // saves the cookies first (TikTokBridge.saveCookies)
        Diag.log("helper stopped");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /** Every minute while awake (none while asleep: nothing to check then, and the phone may doze). */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (asleep) return;
            bridge.idleCheck();
            if (SystemClock.elapsedRealtime() - lastTablet > NO_TABLET_MS) {
                Diag.log("no word from the tablet for 3 minutes");
                goToSleep(false);
                return;
            }
            update();
            main.postDelayed(this, 60_000);
        }
    };

    /** The notification says the helper's state; it changes only when the state does (not with every request). */
    private void update() {
        if (running != this) return;
        String text = noteText();
        if (text.equals(lastNote)) return;
        lastNote = text;
        getSystemService(NotificationManager.class).notify(NOTE_ID, note(text));
    }

    /** The notification's words for the state now (a helper awake only for a moment after TikLive closed still says asleep). */
    private String noteText() {
        return portBusy
                ? "Port " + PORT + " is busy. Restart the phone."
                : asleep || briefWake
                ? "Asleep. It wakes when you open TikLive on the tablet."
                : bridge.qrMode()
                ? "The tablet shows a sign-in code: scan it with the TikTok app."
                : bridge.manualBusy()
                ? "Sign-in open on the phone: tap Done when finished."
                : bridge.captcha()
                ? "TikTok wants a check. Solve it on the tablet, or open TikLive here."
                : "Awake: serving the tablet.";
    }

    private Notification note(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle("TikLive helper")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    // ---------------------------------------------------------------- the tiny server

    private void acceptLoop() {
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(PORT));
        } catch (Exception e) {
            Diag.log("port " + PORT + " busy: " + e.getMessage());
            portBusy = true;
            try { if (server != null) server.close(); } catch (Exception ignored) { }
            main.post(() -> getSystemService(NotificationManager.class).notify(NOTE_ID, note("Port " + PORT + " is busy. Restart the phone.")));
            return;
        }
        if (stopping) {      // the service was stopped while the port was being bound
            try { server.close(); } catch (Exception ignored) { }
            return;
        }
        while (!server.isClosed()) {
            Socket s = null;
            try {
                s = server.accept();
                InetAddress a = s.getInetAddress();
                boolean local = a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress();
                // 100.64/10 (some VPNs and tethering) is let in; until the helper is locked it may only /ping (see handle).
                if (!local && !Pairing.isCgnat(a.getAddress())) { s.close(); continue; }
                final Socket accepted = s;
                try {
                    pool.execute(() -> handle(accepted));
                } catch (RejectedExecutionException full) {
                    try { accepted.close(); } catch (Exception ignored) { }
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastFullLog > 60_000) { lastFullLog = now; Diag.log("helper busy: a connection was turned away (queue full)"); }
                }
            } catch (Exception e) {
                if (s != null) { try { s.close(); } catch (Exception ignored) { } }   // never handed to a worker
                if (server.isClosed()) break;
                Diag.log("accept: " + e);
                try { Thread.sleep(200); } catch (InterruptedException ie) { return; }   // no busy loop on a repeating error
            }
        }
    }

    /** Paths that make the phone work (a page load or a lookup): they hold the CPU awake while they run, at most 45 s. */
    static boolean isWork(String path) {
        switch (path) {
            case "/feed": case "/topic": case "/search": case "/room": case "/chat": case "/say": case "/chatprobe": case "/loginqr": return true;
            // Round 10: a profile, more posts, account search, follow, "Following" lives, and a post's bytes while they flow.
            case "/profile": case "/videos": case "/users": case "/follow": case "/following": case "/media": return true;
            // Round 13: the account's For You page, and keeping the playing creator's live page open (signed in).
            case "/foryoupage": case "/watch": return true;
            // Round 15: the backup's picks in one ask (catalog lookups, search calls); /taste is cheap and not work.
            case "/picks": return true;
            // Round 24: TikTok's check on the tablet, while it is open there.
            case "/check": return true;
            default: return false;
        }
    }

    private void handle(Socket s) {
        boolean working = false;
        try (Socket sock = s) {
            sock.setSoTimeout(6000);         // the request line and headers (the tablet sends them at once)
            // A small buffer (round 11): the tablet's request is a few hundred bytes; longer lines still read whole.
            BufferedReader in = new BufferedReader(new InputStreamReader(new Capped(sock.getInputStream(), 16 * 1024), StandardCharsets.UTF_8), 1024);
            String line = in.readLine();
            if (line == null) return;
            String h;
            String key = "", origin = "", fetchSite = "", range = "";
            int contentLength = 0;
            while ((h = in.readLine()) != null && !h.isEmpty()) {
                if (h.regionMatches(true, 0, "x-tl-key:", 0, 9)) key = h.substring(9).trim();
                else if (h.regionMatches(true, 0, "content-length:", 0, 15)) { try { contentLength = Integer.parseInt(h.substring(15).trim()); } catch (NumberFormatException ignored) { } }
                else if (h.regionMatches(true, 0, "range:", 0, 6)) range = h.substring(6).trim();     // /media (video seeking)
                else if (h.regionMatches(true, 0, "origin:", 0, 7)) origin = h.substring(7).trim();
                else if (h.regionMatches(true, 0, "sec-fetch-site:", 0, 15)) fetchSite = h.substring(15).trim();
            }
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            Uri u = Uri.parse("http://x" + parts[1]);
            String path = u.getPath() == null ? "/" : u.getPath();
            // A web page on some device in the network (a link, a form, a script) never gets an answer: only the app does.
            if (Pairing.fromWebPage(origin, fetchSite)) { write(sock, 403, "application/json", err("not for web pages")); return; }
            if (Pairing.needsKey(path, u.getQueryParameter("t")) && key.isEmpty()) { write(sock, 401, "application/json", err("this needs the TikLive tablet app")); return; }
            String locked = new Prefs(this).lockedKey();
            boolean cgnat = Pairing.isCgnat(sock.getInetAddress().getAddress());
            if (!Pairing.allowedFrom(locked, key, path, cgnat)) {
                writeJson(sock, err(cgnat && locked.isEmpty()
                        ? "over this network the phone answers only after Lock: on the phone press Lock the helper to my tablet."
                        : "locked: this phone only answers its own tablet. On the phone press Unlock in TikLive."));
                if (cgnat && !key.isEmpty() && locked.isEmpty()) lastKey = key;
                return;
            }
            if (Pairing.needsLock(path) && locked.isEmpty()) {
                if (!key.isEmpty()) lastKey = key;          // so the Lock button on the phone knows this tablet
                writeJson(sock, err(Pairing.LOCK_FIRST));
                return;
            }
            // While locked, only the paired tablet's key is remembered (another device's /ping must not replace it).
            if (!key.isEmpty() && (locked.isEmpty() || locked.equals(key))) lastKey = key;
            // Round 14 F4: every request of a round-14 tablet names its opening of TikLive (o=). /sleep remembers the one it
            // ends; a late work request or share watch of that closed opening is answered "closed" and wakes nothing (no
            // page, no CPU hold). /wake (TikLive opened again) clears it. An older tablet sends no o=: as before.
            String open = u.getQueryParameter("o");
            if ("/wake".equals(path)) closedOpen = "";
            else if (isStale(path, open, closedOpen)) {
                writeJson(sock, err("this opening of TikLive is closed"));
                return;
            }
            tabletSeen(path);
            if (!"/wait".equals(path)) {
                served.incrementAndGet();
                lastClient = sock.getInetAddress().getHostAddress();
            }
            // A chat poll that reaches a resting helper (one the closing tablet had sent, see wakeFor) is told "busy" at once:
            // no page is opened for it and the CPU is not held.
            // Round 14 F4: the same for the "keep the creator's live page open" ping (/watch): no page for a resting helper.
            boolean restingChat = ("/chat".equals(path) || "/watch".equals(path)) && (asleep || briefWake);
            if (isWork(path) && !restingChat) { working = true; busyStart(); }
            // Round 15 audit: the /taste body must arrive within 8 s (a short one never holds a thread forever).
            sock.setSoTimeout("/taste".equals(path) || "/marks".equals(path) ? 8000 : 0);
            String body;
            String type = "application/json";
            boolean signIn = bridge.manualBusy(), busyPage = signIn || bridge.checkOpen();
            String busyText = signIn ? "The phone's TikTok page is open for sign-in. Tap Done on the phone, then try again."
                    : "The phone's TikTok page is kept for the check on your tablet: solve it first, then try again.";       // round 24
            if (stopsSweep(path)) stopSweep("a live, a profile or a search was opened on the tablet");      // round 23
            switch (path) {
                case "/ping": {
                    JSONObject o = new JSONObject().put("ok", true).put("app", "tiklive")
                            .put("version", versionName).put("code", versionCode)
                            .put("check", bridge.captcha()).put("asleep", asleep).put("state", stateWord())
                            .put("signedIn", TikTokBridge.signedIn()).put("signin", signIn)
                            .put("acct", bridge.accountState()).put("account", bridge.accountName())
                            .put("locked", !locked.isEmpty()).put("you", !locked.isEmpty() && locked.equals(key))
                            .put("batteryExempt", batteryExempt());
                    Object[] ph = bridge.health();
                    o.put("ph", (int) ph[0]).put("phWhy", (String) ph[1]);
                    o.put("examples", TikTokBridge.phoneModelExamples());     // Round 16 (F17 e): -1 = no model from the tablet
                    o.put("caps", "taste,marks,picks,related");             // Round 16 (R3-03): what this phone takes
                    if (asleep) o.put("asleepSince", (SystemClock.elapsedRealtime() - asleepAt) / 1000);
                    // Memory only when Settings asks (full=1): reading it walks the process's memory map (some ms).
                    if ("1".equals(u.getQueryParameter("full"))) {
                        o.put("pss", android.os.Debug.getPss()).put("threads", Thread.activeCount());
                    }
                    body = o.toString();
                    break;
                }
                case "/feed": {
                    if (stopped()) { body = err("the helper is stopping"); break; }
                    if (busyPage) { body = err(busyText); break; }
                    int q = num(u, "quality", -1);
                    List<Room> fr = null;
                    final int sg = sweepGen;            // round 23: a live opened meanwhile ends the search: not begun again behind it
                    boolean keep = "1".equals(u.getQueryParameter("keep")), fresh = true;
                    int sort = num(u, "sort", TikTokBridge.SORT_NONE);
                    // Round 23: w=1: only women's lives (the tablet's "Women" filter), so its pages and counts are theirs.
                    final boolean women = keep && "1".equals(u.getQueryParameter("w"));
                    if (keep && from(u) == 0) { sweepWomen = women; sweepHas = 0; sweep(true); }      // searching starts with the page
                    if (keep && from(u) == 0 && ("1".equals(u.getQueryParameter("kept")) || "1".equals(u.getQueryParameter("quick")))) {
                        // kept=1: the list again from what the phone found meanwhile (no page load). quick=1: the
                        // kept lives at once when there are 40, and the tablet asks again for the fresh list.
                        fr = bridge.keptAll(0, count(u), sort, "1".equals(u.getQueryParameter("kept")) ? 1 : 40, women);
                        fresh = fr == null;
                    }
                    // Round 14 F23: ram=1 (swiping on past a Browse pick): only what the phone holds, no page load, no harvest.
                    boolean ram = keep && from(u) > 0 && "1".equals(u.getQueryParameter("ram"));
                    if (ram) { fr = bridge.browseAllRam(from(u), count(u), sort, women); fresh = false; }
                    // Round 22 (F1): look=1 at the end of the tablet's list: a fresh look that only adds ("at": where its lives start).
                    boolean look = !ram && from(u) > 0 && "1".equals(u.getQueryParameter("look"));
                    int[] at = {from(u)};
                    if (look) fr = keep ? bridge.browseLook(from(u), count(u), 26000, sort, at, women) : bridge.feedLook(from(u), count(u), 20000, at);
                    if (fr == null) {
                        // Round 11: a quick ask that found too few kept lives means the tablet's grid is empty: the first
                        // page goes as soon as it is ready, without the "Top now" warm-up (about 20 s more); the harvest
                        // below keeps finding lives, and scrolling, ⟳ or the tablet's later reload show them in order.
                        boolean warm = !(keep && "1".equals(u.getQueryParameter("quick")));
                        if (keep) fr = bridge.browseAll(from(u), count(u), 26000, sort, warm, women);
                        else fr = bridge.feed(from(u), count(u), 20000);
                    }
                    if (keep && fresh) harvest();       // Browse is open: keep finding lives for a minute
                    if (keep && !ram && sg == sweepGen) { sweepWomen = women; sweepHas = at[0] + fr.size(); sweep(true); }          // round 23: and search meanwhile
                    JSONObject fo = roomsJson(fr, !fr.isEmpty() ? "" : look ? bridge.lookWhy() : bridge.whyEmpty(null, 0), "", q);
                    if (look) fo.put("at", at[0]);
                    if (keep) {
                        // Round 12 F27: whether these are the account's LIVE feed (signed in) or TikTok's general one.
                        boolean signed = TikTokBridge.signedIn();
                        // Round 13: on a fresh first page, who is signed in (TikTok asked at most every 15 minutes, a few
                        // seconds at most; the LIVE page is open then, so no page load), so Browse can say whose feed this is.
                        if (signed && fresh && from(u) == 0) bridge.checkAccount(4000);
                        fo.put("total", bridge.liveCount(women)).put("busy", harvesting).put("fresh", fresh).put("signedIn", signed)
                                .put("acct", bridge.accountState()).put("account", bridge.accountName()).put("check", bridge.captcha())
                                .put("sweep", sweeping).put("fc", bridge.fypByCalls()).put("held", bridge.liveCount());           // round 23
                        // Round 15 (S1 R2, N3): how well TikTok personalises this feed (the tablet's mode decides on it).
                        Object[] ph = bridge.health();
                        fo.put("ph", (int) ph[0]).put("phWhy", (String) ph[1]);
                        if (fresh && from(u) == 0) {
                            String hl = ph[0] + (((String) ph[1]).isEmpty() ? "" : " (" + ph[1] + ")");
                            Discover.STATS.set("feed health (100 = personalised)", hl);
                            Discover.STATS.set("feed chains", bridge.chainsText());
                            Diag.log("feed health: " + hl);
                            Diag.log("feed chains: " + bridge.chainsText());      // Round 16 (F17 g): each channel's yield
                        }
                        // Round 12 F31: one summary line per fresh Browse "All" list (how TikTok answered the replays).
                        if (fresh && from(u) == 0) Diag.log("browse All: " + bridge.replayStats(true) + ", total " + bridge.liveCount() + ", signed in " + signed);
                    }
                    body = fo.toString();
                    break;
                }
                case "/feedinfo": {
                    // The tablet still shows Browse "All" (it asks this only then): keep looking for another minute.
                    if (harvesting) harvestUntil = SystemClock.elapsedRealtime() + HARVEST_ASK_MS;
                    // Round 23: go=1 (a tablet that knows the background search, its Browse in front): the search goes on, or starts
                    // again after a live was watched; at: how many of the phone's lives the tablet has. An older tablet only
                    // keeps a running one going.
                    final boolean iw = "1".equals(u.getQueryParameter("w"));
                    if ("1".equals(u.getQueryParameter("go")) && !stopped() && !busyPage) {
                        sweepWomen = iw;
                        sweepHas = num(u, "at", sweepHas);
                        sweep("1".equals(u.getQueryParameter("open")));
                    } else if (sweeping) sweepUntil = SystemClock.elapsedRealtime() + SWEEP_ASK_MS;
                    // Cheap: what the phone has found for Browse "All" and whether it is still looking (no page work).
                    // Round 12 F30: "more" says whether TikTok's feed still has more for this look (false: only ⟳ finds new ones).
                    JSONObject fi = new JSONObject().put("ok", true).put("total", bridge.liveCount(iw)).put("busy", harvesting)
                            .put("more", bridge.feedHasMore()).put("sweep", sweeping).put("searches", bridge.sweepCalls())
                            .put("word", sweeping ? bridge.sweepWord() : "").put("fc", bridge.fypByCalls());
                    body = fi.toString();
                    break;
                }
                case "/topic": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : topic(u); break;
                case "/search": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : search(u); break;
                case "/chat": body = stopped() ? err("the helper is stopping") : restingChat ? chatResting() : chat(u); break;
                case "/say": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : say(u); break;
                case "/chatprobe": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : chatProbe(u); break;
                case "/openapp": body = openInApp(u); break;
                case "/loginqr": body = stopped() ? err("the helper is stopping") : loginQr(u); break;
                case "/room": body = room(u.getQueryParameter("t")); break;
                case "/profile": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : profileOf(u); break;
                case "/videos": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : videosOf(u); break;
                case "/users": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : usersFor(u); break;
                case "/follow": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : followUser(u); break;
                case "/following": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : followingLives(u); break;
                case "/foryoupage": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : forYouPage(u); break;
                // Round 15 (study R4): TikTok's "more like this" lives seen while Tj watched (no page work, no lookup).
                case "/taste": body = taste(in, contentLength); break;
                case "/marks": body = marks(in, contentLength); break;     // Round 16 (F13)
                case "/related": body = roomsJson(bridge.relatedLives(Math.max(1, Math.min(60, num(u, "n", 40)))), "", "related", num(u, "quality", -1)).toString(); break;
                case "/picks": body = stopped() ? err("the helper is stopping") : busyPage ? err(busyText) : picks(u); break;
                case "/watch": body = stopped() ? err("the helper is stopping") : restingChat ? new JSONObject().put("ok", true).put("state", "resting").toString()
                        : busyPage ? err(busyText) : watch(u); break;
                case "/media":
                    // Writes its own answer (the post's bytes, with Range for seeking): nothing more is written here.
                    media(sock, u, range);
                    return;
                case "/wake":
                    // p=0: the tablet has just asked for a list, which opens the page itself (an old tablet omits p).
                    wakeUp(!"0".equals(u.getQueryParameter("p")));
                    body = new JSONObject().put("ok", true).put("state", stateWord()).toString();
                    break;
                case "/sleep":
                    // Round 11: for the next STRAY_MS a request may be one the closing tablet had already sent (wakeFor).
                    lastSleepAsk = SystemClock.elapsedRealtime();
                    closedOpen = open == null ? "" : open;      // round 14 F4: the opening this /sleep ends
                    // ✕ (now=1): nobody looks at Browse now, so the phone stops looking for more lives at once. A plain
                    // /sleep (the tablet only left the screen) keeps it through the minute's grace, so a quick look
                    // elsewhere does not leave Browse "All" stuck (review F9); goToSleep stops it when the grace ends.
                    if ("1".equals(u.getQueryParameter("now"))) stopHarvest();
                    main.removeCallbacks(sleepNow);
                    // now=1 (round 10): the owner closed TikLive with ✕ on the tablet's home screen: rest at once. Without
                    // it (the tablet only left the screen) the minute's grace stays, so a quick look elsewhere costs nothing.
                    main.postDelayed(sleepNow, "1".equals(u.getQueryParameter("now")) ? 0 : SLEEP_GRACE_MS);
                    body = new JSONObject().put("ok", true).toString();
                    break;
                case "/wait": body = waitShare(num(u, "since", 0), num(u, "ck", -1)); break;
                case "/check":
                    // Round 24: TikTok's check on the tablet: writes its own answer (pictures out, the finger's points in).
                    if (stopped()) { body = err("the helper is stopping"); break; }
                    CheckServer.serve(bridge, sock, new CheckServer.Host() {
                        @Override public void work() { lastTablet = SystemClock.elapsedRealtime(); busyStart(); busyEnd(); }
                        @Override public boolean stopped() { return HelperService.this.stopped() || asleep; }
                    });
                    return;
                case "/update": {
                    final long askedAt = SystemClock.elapsedRealtime();
                    String st = Updater.askFromHelper(this, this::updateEnded);
                    // Round 14 F9: the 2-minute CPU hold only when a download really starts ("checking"); "busy" and
                    // "allow" start nothing, and held the CPU 2 minutes for nothing before.
                    if (holdForUpdate(st)) {                // the download runs on after the answer
                        synchronized (this) {
                            // battery audit TL-10: already over before the hold began (offline, nothing newer): no hold at all
                            if (updateDoneAt < askedAt) {
                                updateHoldUntil = SystemClock.elapsedRealtime() + 2 * 60 * 1000L;
                                main.removeCallbacks(letGo);
                                wake.acquire(2 * 60 * 1000L);
                                heldUntil = updateHoldUntil;
                            }
                        }
                    }
                    body = new JSONObject().put("ok", true).put("state", st).toString();
                    break;
                }
                case "/diag":
                    type = "text/plain";
                    // The newest 120 log lines only: the tablet shows its own log above, and the whole log is long.
                    body = "TikLive " + versionName + " on the phone\nstate: " + bridge.state() + "\ncheck: " + bridge.captcha() + "\nfeed: " + bridge.feedSize()
                            + "\nsigned in: " + TikTokBridge.signedIn() + ", asleep: " + asleep
                            + "\nmemory: " + android.os.Debug.getPss() / 1024 + " MB, threads: " + Thread.activeCount()
                            + ", background allowed: " + batteryExempt()
                            + "\n" + bridge.poolsText() + "\n" + bridge.chatText()
                            + "\nmodel from the tablet: " + TikTokBridge.phoneModelText()        // Round 16 (F17 d)

                            + "\n\nrequests the page made:\n" + bridge.seenText() + "\n\nlog (newest 120 lines):\n" + Diag.tail(120)
                            + "\n" + Discover.STATS.report(260, 4500);     // round 15: last (the tablet keeps the end); audit: at most ~4.5 KB
                    break;
                default: body = err("unknown " + path);
            }
            // Round 14 F19: a socket write has no timeout of its own: a tablet that vanished mid-answer (hotspot gone)
            // held this worker until TCP gave up, minutes later. A big answer gets 30 s, then its socket is closed.
            Runnable stall = null;
            if (body.length() > STALL_GUARD_CHARS) {
                stall = () -> { Diag.log("an answer to the tablet stalled for 30 s: its link was closed"); try { sock.close(); } catch (Exception ignored) { } };
                main.postDelayed(stall, 30_000);
            }
            try { write(sock, 200, type, body); }
            finally { if (stall != null) main.removeCallbacks(stall); }
        } catch (Exception e) {
            Diag.log("request failed: " + e);
        } finally {
            // Round 11: the helper went to rest while this request worked (/sleep?now=1 or the 3-minute fallback in the
            // middle of it): the page it opened is closed when the LAST work ends (busyEnd -> finishSleepIfIdle). Round 14
            // F3: no 1.5 s hold linger while resting, and never under another request that still uses the page.
            if (working) busyEnd(!asleep);
        }
    }

    /**
     * Round 14 F3: whether a rest that found work running (goToSleep skips the page and the lists then) is finished now
     * that the last request or harvest ask ended. Pure, unit-tested.
     */
    static boolean shouldFinishSleep(boolean asleep, int active, boolean stopping, boolean current, boolean manualBusy) {
        return asleep && active == 0 && !stopping && current && !manualBusy;
    }

    /**
     * Round 14 F3: the work that kept goToSleep from closing the page (a request, or the harvest's ask still running at
     * ✕) has ended: close the page (unless the owner looks at it on the phone) and trim the lists, as goToSleep would have.
     * Before, a harvest ask that ran at ✕ left the hidden TikTok page and its lists (up to ~32 MB) until the next wake.
     */
    private void finishSleepIfIdle() {
        synchronized (stateLock) {
            if (!shouldFinishSleep(asleep, active.get(), stopping, running == this, bridge.manualBusy())) return;
            if (!bridge.shown() && bridge.pageOpen()) {
                Diag.log("work ended after the helper went to rest: its page is closed");
                bridge.destroy();
            }
            bridge.sleepTrim();
        }
    }

    /**
     * Round 14 F4: whether a request belongs to an opening of TikLive that the tablet has closed (its /sleep named it): only
     * work requests and the share watch, which would otherwise wake the helper or open a page. Pure, unit-tested.
     */
    static boolean isStale(String path, String open, String closedOpen) {
        if (open == null || open.isEmpty() || closedOpen == null || closedOpen.isEmpty()) return false;
        if (!isWork(path) && !"/wait".equals(path)) return false;
        // The owner's own actions still go through (a follow, a chat message, the end of QR sign-in sent as the screen closed).
        if ("/follow".equals(path) || "/say".equals(path) || "/loginqr".equals(path)) return false;
        return open.equals(closedOpen);
    }

    /** Round 14 F19: answers longer than this (Browse pages, profiles) get the 30 s write guard. */
    static final int STALL_GUARD_CHARS = 16 * 1024;

    /** Round 14 F9: whether an /update answer means a download starts now (then the CPU is held for it). Pure. */
    static boolean holdForUpdate(String state) { return "checking".equals(state); }

    /** off / asleep / signin / check / awake: what the tablet's Settings shows. */
    private String stateWord() {
        return asleep ? "asleep" : bridge.manualBusy() ? "signin" : bridge.captcha() ? "check" : "awake";
    }

    // ---------------------------------------------------------------- looking for more lives while Browse is open

    private volatile long harvestUntil;
    private volatile boolean harvesting;
    // Round 11: stopHarvest bumps the number; a harvest thread of an older number ends at once (and is interrupted).
    private volatile int harvestGen;
    private Thread harvestThread;                    // the running harvest (hold this)
    private int harvestThreadGen;                    // the number it runs for (hold this)
    static final long HARVEST_ASK_MS = 60_000, HARVEST_MAX_MS = 10 * 60_000, HARVEST_STEP_MS = 4000, HARVEST_STEP_MAX_MS = 30_000,
            HARVEST_SWEEP_MS = 16_000;
    /** The CPU is held awake only across each ask and this long after it (the page reads TikTok's answer meanwhile). */
    static final long HARVEST_HOLD_MS = 3000;
    /** Asks in a row that added no live before the phone stops looking (TikTok has nothing new for now). */
    static final int HARVEST_EMPTY_STOP = 4;

    /**
     * The pause before the next "more" ask (round 10 pacing): 4 s while asks bring new lives (about a person swiping
     * through LIVE), doubled after each ask that brought none, 30 s at most. Pure, unit-tested.
     */
    static long harvestGap(int emptyInARow) {
        long g = HARVEST_STEP_MS;
        for (int i = 0; i < emptyInARow && g < HARVEST_STEP_MAX_MS; i++) g *= 2;
        return Math.min(g, HARVEST_STEP_MAX_MS);
    }

    /**
     * The tablet's Browse "All" asked: for the next minute (each ask extends it, {@link #HARVEST_MAX_MS} = 10 minutes at
     * most in one go) the phone asks its open LIVE page for another page every 4 s ({@link #harvestGap}), so the grid grows without the owner scrolling. It never
     * loads a page or takes one from chat or a search, and stops when the list is full, TikTok has no more, wants a
     * check, sign-in starts or the helper sleeps. One short thread, only while it runs.
     */
    private void harvest() {
        harvestUntil = SystemClock.elapsedRealtime() + HARVEST_ASK_MS;
        final TikTokBridge b = bridge;
        final Thread t;
        synchronized (this) {
            // One that was told to stop (an older number) may still be ending: a new one starts beside it.
            if (harvestThread != null && harvestThreadGen == harvestGen) return;
            harvesting = true;
            final int gen = harvestGen;
            t = new Thread(() -> harvestLoop(b, gen), "harvest");
            harvestThread = t;
            harvestThreadGen = gen;
        }
        t.start();
    }

    private void harvestLoop(TikTokBridge b, int gen) {
        long start = SystemClock.elapsedRealtime();
        int asks = 0, before = b.feedGain(), empty = 0, lastCount = before;       // round 23: what the feed itself brought
        boolean pageBusy = false;   // round 18 (F2): the last pass found the page busy ("wait")
        String why = "the tablet stopped asking";
        try {
            while (true) {
                // The pause itself holds nothing (review L8: the phone may sleep through it); the wake lock covers
                // only the ask and the few seconds the page takes to read TikTok's answer. It stops with the
                // tablet's interest, after 4 asks that brought nothing, or after 10 minutes.
                // Round 23: while the background search finds lives, the feed is asked four times less often.
                long gap = sweeping ? Math.max(HARVEST_SWEEP_MS, harvestGap(empty)) : harvestGap(empty), hold = Math.min(gap, HARVEST_HOLD_MS);
                // Round 18 (F2): after a "wait" (a tablet list or a page load holds the page) the whole gap passes before
                // the next look, held by nothing, instead of re-taking the wake lock every second until the page frees.
                Thread.sleep(pageBusy ? gap : gap - hold);
                pageBusy = false;
                // Round 11: looked at before the CPU is held (a harvest that outlived the tablet took the lock once more).
                long now = SystemClock.elapsedRealtime();
                if (gen != harvestGen) { why = "the tablet left TikLive"; break; }
                if (now > harvestUntil) break;
                if (now - start > HARVEST_MAX_MS) { why = "10 minutes"; break; }
                if (stopping || asleep || briefWake || running != this) { why = "the helper rests"; break; }
                busyStart();
                try {
                    String st = b.harvestStep();
                    if ("wait".equals(st)) { pageBusy = true; continue; }
                    if (!"ok".equals(st)) { why = st; break; }
                    asks++;
                    Thread.sleep(hold);                  // the page takes in this ask's lives
                    int c = b.feedGain();
                    empty = c > lastCount ? 0 : empty + 1;
                    lastCount = c;
                    if (empty >= HARVEST_EMPTY_STOP) { why = "TikTok had nothing new " + HARVEST_EMPTY_STOP + " times"; break; }
                } finally { busyEnd(false); }          // no lingering hold between asks (review L8)
            }
        } catch (InterruptedException e) {
            why = "the tablet left TikLive";
        } finally {
            synchronized (this) {
                if (harvestThread == Thread.currentThread()) { harvesting = false; harvestThread = null; }
            }
            Diag.log("kept looking for lives: " + asks + " asks, " + (b.feedGain() - before) + " more (stopped: " + why + ")");
        }
    }

    // ---------------------------------------------------------------- round 23: the background search while Browse is open

    /** The search goes on this long after the tablet's last word that its Browse is open (it says so every 15 s). */
    static final long SWEEP_ASK_MS = 60_000;
    /** One that ended by itself (no page, no answers, every word done) is not started again for this long. */
    static final long SWEEP_REST_MS = 3 * 60_000L;
    /** Seconds the search waits for a TikTok page that is ready before it gives up. */
    static final int SWEEP_WAITS = 45;
    private volatile long sweepUntil;
    private volatile boolean sweeping;
    private volatile int sweepGen, sweepHas;         // sweepHas: how many of the phone's lives the tablet has
    private volatile boolean sweepWomen;             // ... counted among the women's lives only (its "Women" filter)
    private volatile String sweepStopWhy = "";
    private final AtomicInteger sweepSince = new AtomicInteger();     // searches since Browse was last used
    private Thread sweepThread;                      // the running search (hold this)
    private int sweepThreadGen;                      // the number it runs for (hold this)
    private long sweepRestUntil;                     // hold this

    /** Requests that mean Tj does something else now (a live, a profile, a search of his own): the phone works for that. Pure. */
    static boolean stopsSweep(String path) {
        switch (path == null ? "" : path) {
            case "/room": case "/chat": case "/say": case "/watch": case "/chatprobe": case "/profile": case "/videos": case "/media":
            case "/follow": case "/users": case "/search": case "/loginqr": return true;
            default: return false;
        }
    }

    /**
     * Browse is open on the tablet: the phone asks TikTok's LIVE search for one word after another (Sweep) and adds what it
     * finds to Browse "All", until Browse closes, a live or a profile opens, TikTok objects, or there is plenty.
     * {@code interest}: Browse was opened or asked for a page just now (the search may run {@link Sweep#PER_INTEREST} more).
     */
    private void sweep(boolean interest) {
        long now = SystemClock.elapsedRealtime();
        sweepUntil = now + SWEEP_ASK_MS;
        if (interest) sweepSince.set(0);
        final TikTokBridge b = bridge;
        if (asleep || briefWake || !b.sweepStop(sweepSince.get()).isEmpty()) return;
        final Thread t;
        synchronized (this) {
            if (sweepThread != null && sweepThreadGen == sweepGen || now < sweepRestUntil) return;
            sweeping = true;
            sweepStopWhy = "";
            final int gen = sweepGen;
            t = new Thread(() -> sweepLoop(b, gen), "sweep");
            sweepThread = t;
            sweepThreadGen = gen;
        }
        t.start();
    }

    /**
     * Whether a search that ended by itself rests for {@link #SWEEP_REST_MS}. Not during TikLive's own pause after a check or
     * "too many" ({@code paused}): that pause holds it already, and it ends at once when Tj solves the check by hand. Pure.
     */
    static boolean sweepRests(int sinceInterest, boolean paused) { return !paused && sinceInterest < Sweep.PER_INTEREST; }

    private void sweepLoop(TikTokBridge b, int gen) {
        int calls = 0, waits = 0;
        long ran = 0;
        String why = "";
        boolean rest = false;
        try {
            b.sweepStart();
            while (true) {
                long t0 = SystemClock.elapsedRealtime();
                if (gen != sweepGen) break;
                if (t0 > sweepUntil) { why = "Browse is closed on the tablet"; break; }
                if (stopping || asleep || briefWake || running != this) { why = "the helper rests"; break; }
                String st;
                busyStart();
                try { st = b.sweepStep(sweepSince.get(), waits); }
                finally { busyEnd(!asleep); }            // with the short linger: else the phone may doze off between two searches
                if ("wait".equals(st)) {
                    if (++waits > SWEEP_WAITS) { why = "no TikTok page was ready"; rest = true; break; }
                    Thread.sleep(1000);
                    continue;
                }
                if (gen != sweepGen) break;              // stopped from outside: its reason counts, and no rest
                waits = 0;
                // Round 23: enough searches for one visit is no fault: Tj's next scroll starts it again at once.
                if (!"ok".equals(st)) { why = st; rest = sweepRests(sweepSince.get(), b.captcha() || b.pauseActive()); break; }
                calls++;
                sweepSince.incrementAndGet();
                long gap = b.sweepGap(sweepHas, sweepWomen);
                Thread.sleep(Math.max(300, gap - (SystemClock.elapsedRealtime() - t0)));
                ran += SystemClock.elapsedRealtime() - t0;
            }
        } catch (InterruptedException e) {
            // stopSweep: its reason is kept there
        } catch (Throwable e) {
            why = String.valueOf(e);                 // never the helper's process
            rest = true;
        } finally {
            if (why.isEmpty()) why = sweepStopWhy.isEmpty() ? "the helper rests" : sweepStopWhy;
            boolean last;
            synchronized (this) {
                last = sweepThread == Thread.currentThread();
                if (last) { sweeping = false; sweepThread = null; }
                if (rest) sweepRestUntil = SystemClock.elapsedRealtime() + SWEEP_REST_MS;
            }
            Thread.interrupted();                    // the file below is written whole
            try { b.sweepEnd(why, calls, ran, last); } catch (Throwable e) { Diag.log("background search: " + e); }
        }
    }

    /** The background search ends now, not at its next word. */
    private void stopSweep(String why) {
        Thread t;
        synchronized (this) {
            t = sweepThread;
            if (t == null) return;
            sweepStopWhy = why;
            sweepGen++;
            sweeping = false;
        }
        t.interrupt();
    }

    /** Round 11: the harvest ends now (the tablet left TikLive, or the helper rests or stops), not at its next ask. */
    private void stopHarvest() {
        stopSweep("the tablet left TikLive");
        Thread t;
        synchronized (this) {
            harvestGen++;
            t = harvestThread;
        }
        if (t != null) t.interrupt();
    }

    // ---------------------------------------------------------------- the CPU while the phone works

    /** The wake lock's own timeout: a release that never comes still ends it (each work request renews it). */
    static final long HOLD_MS = 70_000;
    /**
     * A request renews the hold only when less than this is left of it (each acquire is a call into Android's power service).
     * Round 11 review (F1): it is longer than the longest request (/say up to 56 s, /topic about 40 s), so every request has
     * at least this much of the hold from its own start; back-to-back requests still take the lock at most once in 10 s.
     */
    static final long HOLD_RENEW_MS = 60_000;
    /** The hold goes this long after the last request ends, so requests that follow each other (chat polls) share one. */
    static final long LINGER_MS = 1_500;

    /**
     * Round 11: whether a request starting now must (re)take the wake lock: when it is not held, or its timeout is less than
     * {@link #HOLD_RENEW_MS} away. Every acquire of a lock that is not reference counted is a binder call into Android's
     * power service (and a note in the battery history), even when it is held already. Pure, unit-tested.
     */
    static boolean needsAcquire(boolean held, long heldUntil, long now) {
        return !held || heldUntil - now < HOLD_RENEW_MS;
    }

    /** The CPU stays awake while at least one request works (70 s at most past the last start, so a lost release cannot drain the battery). */
    private synchronized void busyStart() {
        active.incrementAndGet();
        main.removeCallbacks(letGo);
        // An update's 2-minute hold is never shortened to 70 s by a request that starts meanwhile.
        long now = SystemClock.elapsedRealtime();
        if (now < updateHoldUntil) return;
        try {
            if (needsAcquire(wake.isHeld(), heldUntil, now)) { wake.acquire(HOLD_MS); heldUntil = now + HOLD_MS; }
        } catch (Exception ignored) { }
    }

    private void busyEnd() { busyEnd(true); }

    /** {@code linger}: keep the hold {@link #LINGER_MS} more for a request that follows at once (not for the harvest). */
    private synchronized void busyEnd(boolean linger) {
        if (active.decrementAndGet() <= 0) {
            active.set(0);
            // Round 14 F3: the last work ended while the helper rests: finish the rest on the main thread (no lock nesting).
            if (asleep) main.post(this::finishSleepIfIdle);
            if (SystemClock.elapsedRealtime() < updateHoldUntil) return;    // an update is still downloading
            main.removeCallbacks(letGo);
            if (linger) main.postDelayed(letGo, LINGER_MS);
            else releaseIfIdle();
        }
    }

    /**
     * Battery audit 2026-12-21 (TL-10): the update thread ended: its 2-minute hold (kept only as a cap) ends now, and the wake lock goes
     * if no request works. Runs on the update thread.
     */
    private synchronized void updateEnded() {
        updateDoneAt = SystemClock.elapsedRealtime();
        updateHoldUntil = 0;
        releaseIfIdle();
    }

    /** Lets the wake lock go when no request works (and no update downloads). */
    private synchronized void releaseIfIdle() {
        if (active.get() > 0 || SystemClock.elapsedRealtime() < updateHoldUntil) return;
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception ignored) { }
        heldUntil = 0;
    }

    private static void writeJson(Socket sock, String body) throws IOException { write(sock, 200, "application/json", body); }

    private static void write(Socket sock, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        OutputStream out = sock.getOutputStream();
        String status = code == 200 ? "200 OK" : code == 401 ? "401 Unauthorized" : code == 403 ? "403 Forbidden" : code + " Error";
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(b);
        out.flush();
    }

    /** Reads at most {@code max} bytes, then looks like the end of the stream (a request line has no business being longer). */
    private static final class Capped extends FilterInputStream {
        private int left;
        Capped(InputStream in, int max) { super(in); left = max; }
        @Override public int read() throws IOException {
            if (left <= 0) return -1;
            int c = super.read();
            if (c >= 0) left--;
            return c;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = super.read(b, off, Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }
    }

    /** What a request does to a resting helper (see {@link #wakeFor}). */
    static final int WAKE_NONE = 0, WAKE_FULL = 1, WAKE_BRIEF = 2;

    /**
     * Round 11: what a request does to a resting helper. Pure, unit-tested.
     * <ul>
     * <li>{@code /wake} (TikLive opened on the tablet) always wakes it fully, and cancels a pending sleep.</li>
     * <li>Only the tablet's work requests ({@link #isWork}) and its share watch ({@code /wait}) can wake it. {@code /ping}
     * (the tablet's address probe, Settings, or any device on the network), {@code /feedinfo}, {@code /sleep}, {@code /diag},
     * {@code /update} and {@code /openapp} never do: they need no page and no awake helper.</li>
     * <li>An awake helper is not changed (in the minute's grace after /sleep, only /wake cancels the sleep).</li>
     * <li>For {@link #STRAY_MS} after /sleep ({@code sinceSleepAskMs}, Long.MAX_VALUE when none) a request may be one the
     * closing tablet had already sent: a list or a lookup is answered but the phone rests again soon after
     * ({@code WAKE_BRIEF}: TikLive may have been opened again at once, and its /wake then wakes it fully); the chat poll and
     * the share watch wake nothing then.</li>
     * </ul>
     * {@code brief}: the helper is awake only for such a request; then a work request keeps it so a little longer, and one
     * that comes after the window (the tablet is open after all) wakes it fully.
     */
    static int wakeFor(String path, boolean asleep, boolean brief, long sinceSleepAskMs) {
        if (path == null) return WAKE_NONE;
        if ("/wake".equals(path)) return WAKE_FULL;
        boolean work = isWork(path);
        if (!work && !"/wait".equals(path)) return WAKE_NONE;
        if (!asleep && !brief) return WAKE_NONE;
        if (sinceSleepAskMs >= 0 && sinceSleepAskMs < STRAY_MS) {
            // Round 14 F4: /watch too (it would open the creator's live page for a tablet that has closed).
            return work && !"/chat".equals(path) && !"/watch".equals(path) ? WAKE_BRIEF : WAKE_NONE;
        }
        return WAKE_FULL;
    }

    /** Whether a request says the tablet is still there (it keeps an awake helper from its 3-minute fallback). Pure. */
    static boolean fromTabletInUse(String path) {
        return !"/ping".equals(path) && !"/sleep".equals(path);     // anything on the network may /ping
    }

    /**
     * The tablet's requests wake a resting helper as {@link #wakeFor} says. A pending /sleep is cancelled only by /wake
     * (TikLive opened again on the tablet): a late request from the tablet's last moments must not keep the phone up.
     */
    private void tabletSeen(String path) {
        long now = SystemClock.elapsedRealtime();
        if (fromTabletInUse(path)) lastTablet = now;
        synchronized (stateLock) {
            if ("/wake".equals(path)) {                 // the case below wakes it (with or without the LIVE page)
                main.removeCallbacks(sleepNow);
                lastSleepAsk = -1;
                return;
            }
            long ask = lastSleepAsk;
            switch (wakeFor(path, asleep, briefWake, ask < 0 ? Long.MAX_VALUE : now - ask)) {
                case WAKE_FULL: wakeUpLocked(); break;
                case WAKE_BRIEF: wakeBrieflyLocked(path); break;
                default:
            }
        }
    }

    /** TikLive opened on the tablet: back to work, and open the LIVE page early so the first lives come quickly. */
    private void wakeUp(boolean preload) {
        synchronized (stateLock) { wakeUpLocked(); }
        if (preload && !stopped()) bridge.showLive(false);
    }

    /** Hold stateLock. */
    private void wakeUpLocked() {
        boolean was = asleep || briefWake;
        asleep = false;
        if (briefWake) {
            briefWake = false;
            main.removeCallbacks(briefSleep);
            // Review F8: a brief wake that met sign-in mode left a sleep waiting; the tablet is open now, so it goes.
            main.removeCallbacks(sleepNow);
        }
        if (was) Diag.log("helper woken by the tablet");
        // Review F3: an awake helper always has its tick (the 3-minute fallback lives there). The tick could be missing
        // after the fallback met sign-in mode and a /wake then came, which left the phone awake for good.
        if (was || !main.hasCallbacks(tick)) {
            main.removeCallbacks(tick);
            main.postDelayed(tick, 60_000);
        }
        main.post(this::update);
    }

    /**
     * Round 11: a list or lookup came just after TikLive closed on the tablet (wakeFor): it is answered, and the helper rests
     * again {@link #BRIEF_MS} after the last such request (briefSleep), unless /wake comes. No tick, no notification change.
     * Hold stateLock.
     */
    private void wakeBrieflyLocked(String path) {
        if (asleep) Diag.log(path + " came just after TikLive closed on the tablet: answered, then the helper rests again");
        asleep = false;
        briefWake = true;
        main.removeCallbacks(briefSleep);
        main.postDelayed(briefSleep, BRIEF_MS);
    }

    /** A chat poll that reached a resting helper: "busy" at once, no page (the tablet asks again in 10 s). */
    private String chatResting() throws Exception {
        TikTokBridge.ChatState st = bridge.chatIdle();
        return new JSONObject().put("ok", true).put("seq", st.seq).put("epoch", st.epoch).put("open", false)
                .put("state", "busy").put("lines", new JSONArray()).toString();
    }

    /**
     * TikLive closed on the tablet: close the TikTok page and let the phone sleep. The listener stays.
     * {@code onlyIfBrief} (round 11, briefSleep): only while the helper is still awake just for a request that came after
     * TikLive closed; a /wake that came meanwhile wins.
     */
    private void goToSleep(boolean onlyIfBrief) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> goToSleep(onlyIfBrief)); return; }
        synchronized (stateLock) {
            if (asleep || running != this || (onlyIfBrief && !briefWake)) return;
            if (bridge.manualBusy()) {              // the owner is signing in on the phone: not now
                main.postDelayed(sleepNow, SLEEP_GRACE_MS);
                return;
            }
            if (briefWake) Diag.log("nothing more came after TikLive closed on the tablet: the helper rests again");
            asleep = true;
            briefWake = false;
            main.removeCallbacks(briefSleep);
            asleepAt = SystemClock.elapsedRealtime();
            main.removeCallbacks(tick);             // nothing to check while asleep
            // Review F4: the rest is done while still holding the state lock, so a request that wakes the helper cannot
            // land in the middle of it (and lose its page, its lists or its CPU hold). Each step is cheap (destroy only posts).
            stopHarvest();                          // round 11: at once, not at its next ask
            // The page stays while someone looks at it on the phone, or while a request still uses it (that request closes
            // it when it ends, see handle()).
            if (!bridge.shown() && active.get() == 0) bridge.destroy();
            TikTokBridge.saveCookies();             // round 10: a sleeping phone may be ended by Android: the sign-in is on disk
            if (active.get() == 0) bridge.sleepTrim();
        }
        synchronized (this) {
            main.removeCallbacks(letGo);
            releaseIfIdle();                        // never under a request that still works (review F4)
        }
        Diag.log("helper asleep until the tablet opens TikLive");
        update();
    }

    /** Whether Android lets TikLive run in the background (a Doze-limited phone may not hear the tablet's wake-up). */
    private boolean batteryExempt() {
        try {
            PowerManager pm = getSystemService(PowerManager.class);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) { return false; }
    }

    private boolean stopped() { return stopping || Thread.currentThread().isInterrupted(); }

    private String search(Uri u) throws Exception {
        String q = u.getQueryParameter("q");
        if (q == null || q.trim().isEmpty()) return err("empty search");
        q = q.trim();
        // The tablet waits 40 s for a search: the page gets 18 s, the @name fallback only what is left of 32 s.
        long deadline = SystemClock.elapsedRealtime() + 32000;
        List<Room> r = bridge.search(q, from(u), count(u), 18000);
        if (r.isEmpty() && "taken".equals(bridge.lastWhy())) return err("The phone's page was busy with another request: try again.");
        if (r.isEmpty() && from(u) == 0 && !stopped() && deadline - SystemClock.elapsedRealtime() >= 5000) {
            // Search found nothing (or TikTok wants a login for it): try the words as a @name.
            String name = Prefs.cleanUser(q.replace(" ", ""));
            try {
                Room one = TikTokApi.byUser(name, deadline, true);
                if (one.isLive()) r.add(one);
            } catch (Exception ignored) { }
        }
        return rooms(r, "", "", num(u, "quality", -1));
    }

    /**
     * A Browse topic: "all" is the LIVE feed (kept list), anything else the topic's merged searches. When its searches
     * find nothing, the LIVE feed's lives whose title, name or tags say the topic ("live"). When none do, the answer is
     * empty with the reason: unrelated lives are never shown under a topic (they used to be, as "live-nomatch").
     * Later pages follow where the first page came from. The tablet waits 45 s; the phone answers within about 40 s.
     */
    private String topic(Uri u) throws Exception {
        String t = u.getQueryParameter("t");
        if (t == null || !Topics.known(t)) return err("unknown topic");
        if (Topics.FOLLOWING.equals(t)) return followingLives(u);      // round 10: no search, the owner's own lives
        if (Reco.isPicks(t)) {                                         // round 25: an older tablet's words keep to the rule as well
            t = Reco.picksTopic(Reco.pickWords(t));
            if (t == null) return rooms(new ArrayList<>(), "", "search", -1);
        }
        int q = num(u, "quality", -1);
        if (Topics.ALL.equals(t)) {
            List<Room> fr = bridge.browseAll(from(u), count(u), 26000, num(u, "sort", TikTokBridge.SORT_NONE));
            return rooms(fr, fr.isEmpty() ? bridge.whyEmpty(null, 0) : "", "", q);
        }
        // Round 23: the topic's own searches go first (they took turns with the background search and came up to 45% later).
        if (!Topics.WOMEN.equals(t) && !Reco.isPicks(t)) stopSweep("another topic was opened on the tablet");
        List<String> sources = Topics.sources(t);
        int from = from(u), n = count(u);
        int sort = num(u, "sort", TikTokBridge.SORT_NONE);
        if (from == 0 && "1".equals(u.getQueryParameter("force"))) bridge.clearSearchDead(t);   // ⟳: search again now
        long t0 = SystemClock.elapsedRealtime();
        List<Room> r;
        String via;
        if (from == 0) {
            via = "search";
            r = new ArrayList<>();
            if (bridge.searchDead(t)) {
                via = "live";                          // this topic's search gave nothing a moment ago: no point walking it again
            } else {
                r = bridge.topic(t, sources, 0, n, 24000, sort);
                if (r.isEmpty() && "taken".equals(bridge.lastWhy())) return err("The phone's page was busy with another request: tap ⟳ to ask again.");
                if (r.isEmpty() && !stopped() && !bridge.captcha()) via = "live";
            }
            if ("live".equals(via) && !stopped()) {
                long left = 40000 - (SystemClock.elapsedRealtime() - t0);
                r = bridge.topicFromFeed(t, 0, n, Math.max(0, Math.min(14000, left)));
            }
            bridge.setTopicVia(t, via);
            Diag.log("topic " + t + ": " + r.size() + " lives via " + via + " in " + (SystemClock.elapsedRealtime() - t0) + " ms"
                    + (TikTokBridge.signedIn() ? " (search: signed-in)" : " (search: signed out)"));
        } else {
            via = bridge.topicVia(t);
            if ("live".equals(via)) r = bridge.topicFromFeed(t, from, n, 14000);
            else { via = "search"; r = bridge.topic(t, sources, from, n, 30000, sort); }
        }
        // Round 13: the backup's own picks. Marked on copies (review M1: a topic answered from the feed hands out the feed's own
        // rooms, which would carry the mark into every list).
        if (Reco.isPicks(t)) {
            List<Room> marked = new ArrayList<>();
            for (Room x : r) { Room c = Room.fromJson(x.toJson()); c.pick = Room.PICK_BACKUP; c.seenAt = x.seenAt; marked.add(c); }
            r = marked;
        }
        if (Topics.WOMEN.equals(t) && !stopped()) { sweepWomen = true; sweepHas = from + r.size(); sweep(true); }     // round 23
        String why = "";
        if (r.isEmpty()) {
            why = "live".equals(via) && !bridge.captcha() && !bridge.manualBusy() && !"taken".equals(bridge.lastWhy())
                    ? noMatchWhy(Topics.label(t), bridge.feedSize(), TikTokBridge.signedIn())
                    : bridge.whyEmpty(t, sources.size());
        }
        return Topics.WOMEN.equals(t) ? roomsJson(r, why, via, q).put("sweep", sweeping).toString() : rooms(r, why, via, q);
    }

    /** Why a topic is empty after its searches and the LIVE feed both found nothing for it (pure, unit-tested). */
    static String noMatchWhy(String label, int feedLives, boolean signedIn) {
        return "TikTok's search gave the phone nothing for " + label
                + (signedIn ? "" : " (TikTok search often needs a sign-in on the phone)")
                + ", and none of the " + feedLives + " lives on the LIVE feed say " + label + " in their title, name or tags.";
    }

    /** Chat lines of the live this creator is in (the phone reads the creator's live page), after number {@code since}. */
    private String chat(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        TikTokBridge.ChatState st = new TikTokBridge.ChatState();
        // Round 11: at most one answer with lines a second (a busy chat used to bring the tablet back for every line).
        List<TikTokBridge.ChatLine> lines = bridge.chat(user, Math.max(0, num(u, "since", 0)), num(u, "ep", -1), 10000, st,
                TikTokBridge.CHAT_GAP_MS);
        JSONArray a = new JSONArray();
        for (TikTokBridge.ChatLine l : lines) a.put(new JSONObject().put("s", l.seq).put("n", l.nick).put("t", l.text));
        return new JSONObject().put("ok", true).put("seq", st.seq).put("epoch", st.epoch).put("open", st.open)
                .put("state", st.state).put("lines", a).toString();
    }

    /**
     * Sends one chat message through the phone's page (only when the owner signed in on the phone), and says what
     * happened. {@code n}: the press's id (a newer tablet): the same press again gets the first answer and sends nothing.
     */
    private String say(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        String text = u.getQueryParameter("text");
        if (user.isEmpty() || text == null || text.trim().isEmpty()) return err("nothing to send");
        text = cutCodePoints(text.trim(), 150).trim();
        String nonce = u.getQueryParameter("n");
        nonce = nonce == null ? "" : nonce.length() > 64 ? nonce.substring(0, 64) : nonce;
        // An older tablet (no press id) waits 20 s for this answer, a newer one 60 s: the phone answers within that and
        // starts no step it could not finish in time (review L5).
        long deadline = SystemClock.elapsedRealtime() + (nonce.isEmpty() ? SAY_OLD_TABLET_MS : SAY_TABLET_MS);
        String again = bridge.chatRepeat(nonce, user, text);
        if (again != null) return sayAnswer(again, false);
        if (!TikTokBridge.signedIn()) return sayAnswer("not-signed-in", false);
        if (bridge.captcha()) return sayAnswer("check", false);              // round 24: known already: the tablet shows it at once
        // Round 12 F8: the page may be busy with a list for a while (Browse, its warm-up): keep waiting for it while there
        // is time for the send itself (about 32 s) afterwards. An older tablet (18.5 s) keeps the single 8 s wait.
        long readyBy = Math.min(SystemClock.elapsedRealtime() + 24_000, deadline - 32_000);
        boolean ready = bridge.liveReady(user, 8000);
        int tries = 1;
        while (!ready && !bridge.captcha() && SystemClock.elapsedRealtime() < readyBy && !stopped()) { ready = bridge.liveReady(user, 4000); tries++; }
        if (!ready) {
            Diag.log("chat send: the live page was not ready after " + tries + " waits" + (bridge.captcha() ? " (check shown)" : ""));
            if (bridge.captcha()) return sayAnswer("check", false);         // round 24: the tablet offers to show it
            return err("the phone's page is not on this live yet (the phone was loading lives; try again in a moment)");
        }
        // One send per press: sendChat never posts the message twice (see TikTokBridge.sendChat).
        String result = bridge.sendChat(user, u.getQueryParameter("r"), text, nonce, deadline);
        return sayAnswer(result, bridge.lastSendSeen());
    }

    /** How long the tablet waits for /say, less a margin: an older one (no press id) 20 s, a newer one 60 s. */
    static final long SAY_OLD_TABLET_MS = 18_500, SAY_TABLET_MS = 56_000;

    /** /say's answer. "repeat:R" (the same words a moment ago, not sent again) answers R, with its own words. */
    private static String sayAnswer(String result, boolean seen) throws Exception {
        String r = result.startsWith("repeat:") ? result.substring(7) : result;
        return new JSONObject().put("ok", true).put("result", r).put("seen", seen)
                .put("note", sayWords(result) + (seen ? " It shows in the live's chat." : "")).toString();
    }

    /** At most {@code max} characters as people count them (an emoji is one, never cut in half). */
    static String cutCodePoints(String t, int max) {
        if (t == null) return "";
        if (t.codePointCount(0, t.length()) <= max) return t;
        return t.substring(0, t.offsetByCodePoints(0, max));
    }

    /** The tablet's words for what the page said about a sent message. */
    static String sayWords(String result) {
        String r = result == null ? "" : result;
        if (r.startsWith("rejected:")) {
            // "rejected:CODE:TikTok's words": TikTok refused this message itself.
            String[] p = r.split(":", 3);
            String words = p.length > 2 ? p[2].trim() : "";
            return "TikTok did not take the message" + (words.isEmpty() ? "" : ": “" + words + "”")
                    + " (code " + (p.length > 1 ? p[1] : "?") + "). Chat may be limited for you here (followers only, slow mode, muted or a new account).";
        }
        if (r.startsWith("typed:")) {
            return "Typed into the chat box, but TikTok did not send it. TikTok showed: “" + r.substring(6).trim() + "”.";
        }
        if (r.startsWith("box-off:")) return "TikTok's page keeps its chat box closed for you here. It says: “" + r.substring(8).trim() + "”. Nothing was sent.";
        if (r.startsWith("http:")) return "TikTok refused the phone's request (HTTP " + r.substring(5) + "); nothing was sent.";
        if (r.startsWith("repeat:")) {
            return "sent".equals(r.substring(7))
                    ? "You sent these same words a moment ago and they were sent, so the phone did not send them again."
                    : "You sent these same words a moment ago and the phone could not tell whether they went, so it did not send them again: look at the chat first.";
        }
        switch (r) {
            case "sent": return "Sent.";
            case "typed": return "Typed into the chat box, but TikTok did not send it (maybe chat is closed for you).";
            case "no-box": return "This live's page has no chat box on the phone (TikTok may not offer chat to this account here).";
            case "not-signed-in": return "The phone is not signed in to TikTok (or its sign-in ran out). Sign in on the phone, or use Open in TikTok app.";
            case "empty": case "bad-answer": return "TikTok gave the phone an empty answer, so it most likely did not take the message. Look at the chat before sending it again.";
            case "went": return "TikTok's page took the message, but it has not shown up in the live's chat: look at the chat before sending it again.";
            case "no-word": return "TikTok answered with nothing, which usually means it dropped the message: look at the chat before sending it again.";
            case "check": return "TikTok wants a check first, so nothing was sent. Solve the check, then send it again.";
            case "check-after": return "TikTok asked for a check while the message was on its way. Solve the check, then look at the chat before sending it again.";
            case "box-off": return "TikTok's page keeps its chat box closed for you on this live, so nothing was sent.";
            case "unknown": return "The phone could not read TikTok's answer, so it may or may not have gone: look at the chat before sending it again.";
            case "unknown-page": return "The phone's page did not answer; nothing was sent.";
            case "page-moved": return "The phone's TikTok page moved on to another request before the message went; nothing was sent. Try again.";
            case "slow": return "TikTok was slow, so the phone stopped before trying the chat box; nothing was sent.";
            case "busy-sending": return "The phone is still sending your last message; wait for its answer before sending again.";
            default: return "The phone's page did not say whether it was sent.";
        }
    }

    /** For the Settings "Chat test": opens this creator's live page on the phone and says what chat it found (counts only). */
    private String chatProbe(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        boolean video = "1".equals(u.getQueryParameter("video"));
        if (video) { bridge.allowMediaFor(25_000); bridge.reloadLivePageNext(); }
        TikTokBridge.ChatState st = new TikTokBridge.ChatState();
        List<TikTokBridge.ChatLine> lines = bridge.chat(user, 0, 12000, st);
        String note = bridge.lastNote();
        String ws = bridge.wsText();
        String text = (!lines.isEmpty() ? lines.size() + " chat lines read."
                : "none".equals(st.state) ? "The page shows no chat lines (the phone log has the page's names for the next fix)."
                : note.isEmpty() ? "No chat lines found yet." : note)
                + "\nChat socket: " + (ws.isEmpty() ? "none opened" : ws) + "."
                + (video ? "\n(Video was allowed for this test.)" : "\nVideo requests blocked: " + bridge.mediaBlocked() + ".");
        Diag.log("chat test" + (video ? " with video" : "") + ": " + lines.size() + " lines, socket: " + (ws.isEmpty() ? "none" : ws));
        return new JSONObject().put("ok", true).put("lines", lines.size()).put("page", st.open).put("state", st.state)
                .put("ws", ws).put("note", text).toString();
    }

    /**
     * The tablet's "Sign in with the TikTok app": the phone opens TikTok's QR sign-in page on its own (hidden) page
     * and sends the code as a PNG; scanning it with the TikTok app on the phone signs the phone's page in. done=1
     * ends sign-in mode (signed in, or the tablet closed its dialog); fresh=1 loads a new code.
     */
    private String loginQr(Uri u) throws Exception {
        boolean in = TikTokBridge.signedIn();
        if ("1".equals(u.getQueryParameter("done"))) {
            if (bridge.qrMode()) in = bridge.finishLogin();
            return new JSONObject().put("ok", true).put("signedIn", in).toString();
        }
        if (in && !"1".equals(u.getQueryParameter("again"))) return new JSONObject().put("ok", true).put("signedIn", true).toString();
        if (bridge.manualBusy() && !bridge.qrMode()) return err("Sign-in is open on the phone's screen: finish it there, or press Done signing in.");
        if (!bridge.qrMode() || "1".equals(u.getQueryParameter("fresh"))) bridge.openQrLogin();
        main.post(this::update);
        String[] what = {""};
        byte[] png = bridge.qrImage(15000, what);
        if (png == null || png.length == 0) return err("The phone's sign-in page showed no code yet (the phone log says what it found).");
        return new JSONObject().put("ok", true).put("signedIn", TikTokBridge.signedIn()).put("what", what[0])
                .put("png", android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)).toString();
    }

    /**
     * "Open this live in the TikTok app" (for chatting in the real app): Android may not let a background app open a
     * screen, so a notification that opens it on a tap is always left too.
     */
    private String openInApp(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        String url = liveUrl(user);
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        boolean opened = false;
        try { startActivity(view); opened = true; } catch (Exception e) { Diag.log("open in TikTok: " + e); }
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("handoff", "Open in TikTok", NotificationManager.IMPORTANCE_HIGH));
            PendingIntent tap = PendingIntent.getActivity(this, 2, view, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            nm.notify(NOTE_OPEN, new Notification.Builder(this, "handoff").setSmallIcon(R.drawable.ic_note)
                    .setContentTitle("Open @" + user + " in TikTok").setContentText("Tap to watch and chat in the TikTok app")
                    .setContentIntent(tap).setAutoCancel(true).build());
        } catch (Exception e) { Diag.log("open-in-TikTok notification: " + e); }
        return new JSONObject().put("ok", true).put("note", opened
                ? "Sent to the phone: TikTok should open there (or tap the notification)." : "Sent to the phone: tap the notification there.").toString();
    }

    static String liveUrl(String user) { return "https://www.tiktok.com/@" + Net.enc(Prefs.cleanUser(user)) + "/live"; }

    private String room(String t) throws Exception {
        if (t == null || t.isEmpty()) return err("no live named");
        Room r = null;
        String w = "";
        // The tablet waits 35 s for a lookup. Stop asking TikTok before that, so the phone's answer ("TikTok is
        // slow") arrives in time instead of the tablet reporting a phone that is in fact fine.
        long deadline = SystemClock.elapsedRealtime() + 28000;
        // Round 13b (Tj's log, 2026-12-20): TikTok now gives many lives' stream addresses to signed-in visitors only (the
        // signed-out room/info answered status_code 4003110, api-live gave the room with no streams). Signed in, the phone
        // asks through its own page first; the plain lookups and then the live page follow when that gives no streams.
        // Review M4: only on a TikTok page that is ready now (no page load before the plain lookups).
        if (TikTokBridge.signedIn() && !stopped()) r = bridge.lookupSigned(t, 9000, false);
        if (r == null || !r.hasStreams()) {
            try {
                Room p = TikTokApi.resolve(t, deadline);
                // Review L1: a signed "ended" is not replaced by a plain "live, no streams".
                if (p != null && (r == null || p.hasStreams() || (r.status == 0 && p.status != 0))) r = p;
            }
            catch (TikTokApi.NotFound e) { if (r == null) return err(e.getMessage()); }   // no such account: nothing to look for on its page
            catch (Exception e) { w = e.getMessage(); }
        }
        String name = t.startsWith("@") ? t.substring(1) : r != null ? r.user : "";
        if ((r == null || (r.status != 4 && !r.hasStreams())) && !name.isEmpty()) {     // review M5: not only status 2
            long rest = deadline - SystemClock.elapsedRealtime();
            if (rest > 4000 && !stopped()) {
                Room p = bridge.profile(name, Math.min(15000, rest - 1000));
                if (p != null && (r == null || p.hasStreams())) r = p;
            }
        }
        if (r == null) return err(w == null || w.isEmpty() ? "TikTok did not answer" : w);
        JSONArray a = new JSONArray().put(r.toJson());
        return new JSONObject().put("ok", true).put("rooms", a).toString();
    }

    /** {@code ck}: the check the tablet knows of (0 none; -1: an older tablet, which is told nothing and waits as before). */
    private String waitShare(int since, int ck) throws Exception {
        long end = System.currentTimeMillis() + 25000;
        synchronized (SHARE_LOCK) {
            // The tablet starts a new watcher whenever its screen starts and ignores the old one's answer: let the old
            // one go now instead of holding one of the helper's six workers for up to 25 s.
            final int my = ++waitGen;
            SHARE_LOCK.notifyAll();
            while (shareSeq <= since && my == waitGen && (ck < 0 || ck == bridge.checkWanted()) && System.currentTimeMillis() < end) {
                SHARE_LOCK.wait(Math.max(1, end - System.currentTimeMillis()));
            }
            // "pv": this phone's version number, so a tablet that is older can offer to update itself.
            JSONObject o = new JSONObject().put("ok", true).put("seq", shareSeq).put("pv", versionCode);
            if (ck >= 0) o.put("chk", bridge.checkWanted());           // round 24: the number of TikTok's check, 0 none
            if (shareSeq > since) {
                o.put("target", shareTarget);
                if (shareRoom != null) o.put("room", shareRoom.toJson());
                if (shareAt > 0) o.put("age", (System.currentTimeMillis() - shareAt) / 1000L);   // seconds since the share
            }
            return o.toString();
        }
    }

    static String rooms(List<Room> list, String why, String via) throws Exception { return rooms(list, why, via, -1); }

    /**
     * {@code why}: said only when the list is empty; {@code via}: where a topic's lives came from ("search", "live",
     * "live-nomatch"); {@code q}: the tablet's quality, so each live carries only the two streams it would try first.
     */
    static String rooms(List<Room> list, String why, String via, int q) throws Exception {
        return roomsJson(list, why, via, q).toString();
    }

    /** Round 14 F18: the answer as an object, for the paths that add fields (no string -> parse -> string round trip). */
    static JSONObject roomsJson(List<Room> list, String why, String via, int q) throws Exception {
        JSONArray a = new JSONArray();
        for (Room r : list) a.put(r.toJson(q));
        JSONObject o = new JSONObject().put("ok", true).put("rooms", a);
        if (list.isEmpty() && why != null && !why.isEmpty()) o.put("why", why);
        if (via != null && !via.isEmpty()) o.put("via", via);
        return o;
    }

    private static String err(String m) {
        try { return new JSONObject().put("ok", false).put("error", m).toString(); }
        catch (Exception e) { return "{\"ok\":false}"; }
    }

    /** Paging numbers from the tablet, kept in range: a negative start or a huge page never reaches the page code. */
    private static int from(Uri u) { return Math.max(0, num(u, "from", 0)); }
    private static int count(Uri u) { return Math.max(1, Math.min(40, num(u, "n", 8))); }

    private static int num(Uri u, String k, int def) {
        try { return Integer.parseInt(u.getQueryParameter(k)); } catch (Exception e) { return def; }
    }

    // ---------------------------------------------------------------- round 10: profiles, posts, accounts, follow, Following, media

    /** /profile?u=@name: who the creator is (live or not) and their first posts, read from their profile page. */
    private String profileOf(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        TikTokBridge.ProfileAnswer a = bridge.userProfile(user, 30000);    // the tablet waits 40 s
        if (a.user == null) return err(a.why.isEmpty() ? "TikTok did not show @" + user + "." : a.why);
        return postsJson(a).put("user", a.user.toJson()).put("signedIn", TikTokBridge.signedIn()).toString();
    }

    /** /videos?u=@name&cursor=: the next posts of a creator whose profile was read (one TikTok request). */
    private String videosOf(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        String cursor = u.getQueryParameter("cursor");
        TikTokBridge.ProfileAnswer a = bridge.morePosts(user, cursor == null ? "0" : cursor, 28000);   // the tablet waits 35 s
        if (a.user == null && a.posts.isEmpty()) return err(a.why.isEmpty() ? "TikTok gave no more posts." : a.why);
        JSONObject o = postsJson(a);
        if (!a.why.isEmpty()) o.put("why", a.why);
        return o.toString();
    }

    private static JSONObject postsJson(TikTokBridge.ProfileAnswer a) throws Exception {
        JSONArray p = new JSONArray();
        // A profile answered from what the phone kept may hold everything the tablet scrolled (its cursor is after the
        // last of them), so all of them go, up to what the tablet keeps.
        for (int i = 0; i < a.posts.size() && i < TikTokBridge.MAX_POSTS_ANSWER; i++) p.put(a.posts.get(i).toJson());
        return new JSONObject().put("ok", true).put("posts", p).put("cursor", a.cursor).put("more", a.more);
    }

    /** /users?q=&from=: accounts for some words, live or not (TikTok's account search, as the signed-in owner). */
    private String usersFor(Uri u) throws Exception {
        String q = u.getQueryParameter("q");
        if (q == null || q.trim().isEmpty()) return err("empty search");
        TikTokBridge.UsersAnswer a = bridge.searchUsers(q.trim(), from(u), 28000);    // the tablet waits 40 s
        JSONArray arr = new JSONArray();
        for (TikTokWeb.User x : a.users) arr.put(x.toJson());
        JSONObject o = new JSONObject().put("ok", true).put("users", arr).put("more", a.more);
        if (a.users.isEmpty() && !a.why.isEmpty()) o.put("why", a.why);
        return o.toString();
    }

    /**
     * /follow?u=@name&on=1|0: follow or unfollow on TikTok as the signed-in owner. Needs the lock (it acts in the owner's
     * name) and is only ever sent on the owner's own press on the tablet; one attempt per press.
     */
    private String followUser(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        boolean on = !"0".equals(u.getQueryParameter("on"));
        String nonce = u.getQueryParameter("n");                              // the press's id (a newer tablet)
        nonce = nonce == null ? "" : nonce.length() > 64 ? nonce.substring(0, 64) : nonce;
        String r = bridge.follow(user, on, 35000, nonce);                     // the tablet waits 45 s
        String note = "backoff".equals(r) ? bridge.backoffWords() : followWords(r, on, user);
        return new JSONObject().put("ok", true).put("result", r).put("note", note).toString();
    }

    /** The tablet's words for a follow result (pure, unit-tested). */
    static String followWords(String r, boolean on, String user) {
        String who = "@" + user;
        String x = r == null ? "" : r;
        if (x.startsWith("too-soon:")) {           // Round 16 (F5 b)
            String n = x.substring(9);
            return "Your last follow was less than 2 minutes ago; TikLive spaces follows so TikTok does not ask for a check."
                    + " The favorite is saved: TikLive tries the follow again in " + n + " s.";
        }
        if (x.startsWith("rejected:")) {
            String[] p = x.split(":", 3);
            return "TikTok did not " + (on ? "follow " : "unfollow ") + who + (p.length > 2 && !p[2].trim().isEmpty() ? ": “" + p[2].trim() + "”" : "")
                    + " (code " + (p.length > 1 ? p[1] : "?") + ").";
        }
        switch (x) {
            case "following-new": return "Following " + who + " on TikTok now.";
            case "following-unsure": return "Following " + who + " on TikTok now. TikLive could not tell whether you already followed them,"
                    + " so removing the favorite will leave this follow in place.";
            case "requested-new": return "Asked to follow " + who + " (a private account: they have to accept).";
            case "requested-unsure": return "Asked to follow " + who + " (a private account: they have to accept). TikLive could not tell"
                    + " whether you had already asked, so removing the favorite will leave this in place.";
            case "page-moved": return "The phone's TikTok page moved on to another request before the follow; nothing was changed. Try again.";
            case "backoff": return "TikTok asked the phone to slow down a moment ago, so TikLive did not follow anyone (your account is not flagged). Try again in a few minutes.";
            case "following": return on ? "Following " + who + " on TikTok now." : "TikTok still shows you following " + who + ".";
            case "not-following": return on ? "TikTok did not follow " + who + "." : "Unfollowed " + who + " on TikTok.";
            case "requested": return "Asked to follow " + who + " (a private account: they have to accept).";
            case "already": return on ? "You already follow " + who + " on TikTok." : "You don't follow " + who + " on TikTok.";
            case "not-signed-in": return "The phone is not signed in to TikTok, so it cannot follow anyone.";
            case "no-profile": return "The phone could not open " + who + "'s TikTok page.";
            case "busy": return "The phone's TikTok page is busy (sign-in is open): try again.";
            case "slow": return "TikTok was too slow; nothing was changed.";
            case "unknown": return "The phone could not read TikTok's answer: look at " + who + "'s page in TikTok to see if it worked.";
            case "empty": case "bad-answer":       // Round 16 (F5 a): an older path; the button is read again now
                return "TikTok answered without saying whether it worked: look at " + who + "'s page in TikTok.";
            default: return "TikTok gave the phone an answer it could not read (" + x + "); nothing more was tried.";
        }
    }

    // Favorites that were looked up lately (live or not), so Browse "Following" does not ask TikTok again each time:
    // 60 at most, each with its room's 4 first streams only, dropped once 3 minutes old (review L9: it is static).
    private static final java.util.LinkedHashMap<String, Object[]> favChecked = new java.util.LinkedHashMap<>();
    static final long FAV_CHECK_MS = 3 * 60_000;
    static final int FAV_CHECK_MAX = 100;       // round 12 F26: the tablet rotates through every favorite, 40 at a time

    /**
     * /following?fav=a,b,c: Browse "Following". The lives of accounts the signed-in owner follows that the LIVE page
     * showed (TikTok marks them), plus the tablet's favorites that are live now (each looked up at most every 3
     * minutes, four at a time, 40 at most). Most viewers first.
     */
    private String followingLives(Uri u) throws Exception {
        long t0 = SystemClock.elapsedRealtime();
        List<String> favs = new ArrayList<>();
        String f = u.getQueryParameter("fav");
        if (f != null) for (String x : f.split(",")) { String c = Prefs.cleanUser(x); if (!c.isEmpty() && !favs.contains(c) && favs.size() < 40) favs.add(c); }
        java.util.LinkedHashMap<String, Room> out = new java.util.LinkedHashMap<>();
        // Round 12 F26: favonly=1 (Browse "All" asking which favorites are live): only the plain lookups, no page on the phone.
        boolean favOnly = "1".equals(u.getQueryParameter("favonly"));
        // Round 13 (review H1): nopage=1 (the tablet's background "For you" picks): only what the phone has already seen.
        boolean noPage = "1".equals(u.getQueryParameter("nopage"));
        if (!favOnly) for (Room r : bridge.followingLives(TikTokBridge.signedIn() && !noPage ? 12000 : 0)) out.put("@" + r.user.toLowerCase(java.util.Locale.ROOT), r);
        int tiktokOnes = out.size();
        // Round 14 F5: which names got a real answer (live or not); the tablet drops only those from its ★ list.
        java.util.Set<String> checked = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
        List<Room> favLive = checkFavorites(favs, t0 + 30000, checked);
        for (Room r : favLive) { String k = "@" + r.user.toLowerCase(java.util.Locale.ROOT); if (!out.containsKey(k)) out.put(k, r); }
        List<Room> list = new ArrayList<>(out.values());
        java.util.Collections.sort(list, Room.BY_VIEWERS);
        int from = from(u), n = count(u);
        List<Room> page = TikTokBridge.sub(list, from, n);
        Diag.log("following: " + tiktokOnes + " from TikTok, " + favLive.size() + " live favorites of " + favs.size());
        String why = list.isEmpty() ? (TikTokBridge.signedIn()
                ? "None of the accounts you follow or your favorites are live right now (that the phone could see)."
                : "None of your favorites are live right now. Sign in on the phone to also see the accounts you follow on TikTok.") : "";
        JSONObject o = roomsJson(page, from == 0 ? why : "", "following", num(u, "quality", -1));
        if (!favOnly) return o.toString();
        JSONArray ca = new JSONArray();
        synchronized (checked) { for (String c : checked) ca.put(c); }
        return o.put("checked", ca).toString();
    }

    /**
     * Round 13: /foryoupage. The lives Tj's own For You page points at (TikTokBridge.forYouLives: read at most every 10
     * minutes, ?force=1 sooner), marked pick=2, in the page's order; with who is signed in.
     */
    private String forYouPage(Uri u) throws Exception {
        int q = num(u, "quality", -1);
        List<Room> l;
        String why;
        if (!TikTokBridge.signedIn()) {
            l = new ArrayList<>();
            why = "The phone is not signed in to TikTok.";
        } else {
            bridge.checkAccount(5000);
            l = Reco.accountUsable(bridge.accountState())
                    ? bridge.forYouLives(32000, "1".equals(u.getQueryParameter("force")), "1".equals(u.getQueryParameter("calls"))) : new ArrayList<>();
            why = l.isEmpty() ? (Reco.EXPIRED.equals(bridge.accountState()) ? "The phone's TikTok sign-in has expired." : bridge.fypWhy()) : "";
        }
        JSONObject o = roomsJson(TikTokBridge.sub(l, from(u), count(u)), from(u) == 0 ? why : "", "fyp", q);
        o.put("signedIn", TikTokBridge.signedIn()).put("acct", bridge.accountState()).put("account", bridge.accountName());
        return o.toString();
    }

    /**
     * Round 13: /watch?u=@name. The tablet plays this creator's live: the phone keeps that creator's live page open in
     * its signed-in page (video blocked), as the chat does, so TikTok sees what Tj watches and can learn from it. Asked
     * again about once a minute while the live plays (that keeps the page from closing); it ends with the page's idle
     * time once the tablet stops asking. Not signed in: nothing to learn, no page.
     */
    private String watch(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator");
        if (!TikTokBridge.signedIn()) return new JSONObject().put("ok", true).put("state", "not-signed-in").toString();
        TikTokBridge.ChatState st = new TikTokBridge.ChatState();
        bridge.chat(user, Integer.MAX_VALUE - 1, 0, st);        // opens the live page when needed, waits for nothing
        return new JSONObject().put("ok", true).put("state", st.open ? "watching" : st.state).toString();
    }

    /**
     * Round 15 (supplement N1): POST /taste with the tablet's model (Model.save, at most ~12 KB): the phone ranks "For you"
     * with it over every live it holds (sort=3) and orders the catalog's creators with it. Kept in the phone's settings.
     */
    private String taste(BufferedReader in, int len) throws Exception {
        if (len <= 0 || len > 14_000) return err("no taste sent");
        char[] buf = new char[len];
        int got = 0, k;
        while (got < len && (k = in.read(buf, got, len - got)) > 0) got += k;
        if (got < len) return err("taste cut short");             // audit: never keep half a profile
        String raw = new String(buf, 0, got);
        if (!raw.startsWith("m1;")) return err("not a taste profile");
        Model m = Model.parse(raw, "");
        TikTokBridge.setPhoneModel(m);
        bridge.setCatalogScorer(TikTokBridge.catalogScorerFor(m));
        new Prefs(this).setPhoneModel(raw);
        Diag.log("taste from the tablet: " + m.examples + " examples, " + raw.length() + " bytes");
        return new JSONObject().put("ok", true).put("examples", m.examples).toString();
    }

    /** Round 16 (F13): POST /marks: Tj's own ♀/♂ marks, so the phone's For you and catalog use them (6,000 bytes at most). */
    private String marks(BufferedReader in, int len) throws Exception {
        if (len < 0 || len > 6_000) return err("no marks sent");
        char[] buf = new char[len];
        int got = 0, k;
        while (got < len && (k = in.read(buf, got, len - got)) > 0) got += k;
        if (got < len) return err("marks cut short");
        String raw = new String(buf, 0, got);
        java.util.HashMap<String, Integer> m = Prefs.parseMarks(raw);
        TikTokBridge.setPhoneMarks(m);
        new Prefs(this).setPhoneMarks(raw);
        Diag.log("marks from the tablet: " + m.size() + " creators");
        return new JSONObject().put("ok", true).put("marks", m.size()).toString();
    }

    /**
     * Round 15 (S1 4.4): /picks?terms=a,b,c&n=60. The backup's candidates in one ask (TikTokBridge.picks): related lives,
     * catalog creators likely live now, and TikTok's live search for the learned terms (when its calls work; "search":
     * false tells the tablet to ask the old search topic too).
     */
    private String picks(Uri u) throws Exception {
        List<String> terms = new ArrayList<>();
        String t = u.getQueryParameter("terms");
        if (t != null) for (String w : t.split(",")) {
            String c = w.trim().toLowerCase(java.util.Locale.ROOT);
            if (c.matches("[\\p{L}\\p{N} ]{2,30}") && !terms.contains(c) && Sweep.auto(c) && terms.size() < TikTokBridge.SEARCH_API_WORDS) terms.add(c);
        }
        StringBuilder note = new StringBuilder();
        List<Room> l = bridge.picks(terms, 30_000, note);
        int n = Math.max(1, Math.min(60, num(u, "n", 40)));
        JSONObject o = roomsJson(TikTokBridge.sub(l, 0, n), l.isEmpty() ? "TikLive found no picks right now." : "", "picks", num(u, "quality", -1));
        return o.put("search", "searched".contentEquals(note)).toString();
    }

    /** Which of these names are live now, looked up with TikTok's plain room lookup (no sign-in), four at a time. */
    private List<Room> checkFavorites(List<String> names, long deadline, java.util.Set<String> checked) {
        final List<Room> live = java.util.Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.ConcurrentLinkedQueue<String> todo = new java.util.concurrent.ConcurrentLinkedQueue<>();
        long now = SystemClock.elapsedRealtime();
        synchronized (favChecked) {
            favChecked.values().removeIf(c -> now - (Long) c[0] >= FAV_CHECK_MS);       // old answers say nothing now
            for (String n : names) {
                Object[] c = favChecked.get(n.toLowerCase(java.util.Locale.ROOT));
                if (c != null && now - (Long) c[0] < FAV_CHECK_MS) { if (c[1] != null) live.add((Room) c[1]); checked.add(n.toLowerCase(java.util.Locale.ROOT)); }
                else todo.add(n);
            }
        }
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < Math.min(4, todo.size()); i++) {
            Thread t = new Thread(() -> {
                String n;
                while ((n = todo.poll()) != null && SystemClock.elapsedRealtime() < deadline - 2000 && !stopping) {
                    Room r = null;
                    boolean known = true;
                    try { r = TikTokApi.byUser(n, deadline, true); }
                    catch (TikTokApi.NotFound e) { /* no such live: a real answer */ }
                    catch (Exception e) { known = false; }       // round 12 F26: a failed lookup is unknown, not "offline"
                    Room liveOne = r != null && r.isLive() ? r : null;
                    if (liveOne != null) { liveOne.trimStreams(); live.add(liveOne); }     // the tablet's first choices
                    if (!known) continue;                        // asked again next time (not kept for 3 minutes)
                    checked.add(n.toLowerCase(java.util.Locale.ROOT));
                    synchronized (favChecked) {
                        favChecked.put(n.toLowerCase(java.util.Locale.ROOT), new Object[]{SystemClock.elapsedRealtime(), liveOne});
                        while (favChecked.size() > FAV_CHECK_MAX) favChecked.remove(favChecked.keySet().iterator().next());
                    }
                }
            }, "fav-check");
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) {
            try { t.join(Math.max(1, deadline - SystemClock.elapsedRealtime())); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        synchronized (live) { return new ArrayList<>(live); }
    }

    private static final AtomicInteger mediaOpen = new AtomicInteger();
    static final int MEDIA_MAX = 3;

    /**
     * /media?id=POST&k=v|img|cover&n=INDEX: a post's video or picture, fetched by the phone with its TikTok cookies and
     * a tiktok.com Referer (TikTok's video addresses refuse other devices) and passed on to the tablet as it comes,
     * with Range for seeking. Only posts the phone read itself, and only TikTok's own file hosts, are ever fetched:
     * the tablet cannot make the phone fetch anything else. The wake lock is held while bytes flow.
     */
    private void media(Socket sock, Uri u, String range) throws IOException {
        TikTokWeb.Post p = bridge.post(u.getQueryParameter("id"));
        if (p == null) { write(sock, 404, "text/plain", "That post is no longer on the phone: open the profile again."); return; }
        String k = u.getQueryParameter("k");
        List<String> urls = new ArrayList<>();
        if ("v".equals(k)) { urls.add(p.play); urls.add(p.download); }
        else if ("img".equals(k)) { int n = num(u, "n", 0); if (n >= 0 && n < p.images.size()) urls.add(p.images.get(n)); }
        else urls.add(p.cover);
        List<String> ok = new ArrayList<>();
        for (String x : urls) if (x != null && !x.isEmpty() && !ok.contains(x) && TikTokWeb.mediaHostAllowed(x)) ok.add(x);
        if (ok.isEmpty()) { write(sock, 404, "text/plain", "TikTok gave no file for that post."); return; }
        if (mediaOpen.incrementAndGet() > MEDIA_MAX) {
            mediaOpen.decrementAndGet();
            write(sock, 503, "text/plain", "The phone is already sending three files.");
            return;
        }
        try {
            for (String x : ok) if (relay(sock, x, range, k)) return;
            write(sock, 502, "text/plain", "TikTok refused the file.");
        } finally {
            mediaOpen.decrementAndGet();
        }
    }

    /** Redirects the media relay follows, each checked before it is asked (review L1). */
    static final int MEDIA_HOPS = 3;
    /** A tablet that takes no bytes for this long has gone (asleep, off the hotspot): the relay stops (review L2). */
    static final long MEDIA_STALL_MS = 30_000;

    /**
     * Fetches one address and passes it on; false (nothing written) when TikTok refused it, so another may be tried.
     * Redirects are followed by hand: each next address must be one of TikTok's own file hosts before it is asked, and
     * gets only its own cookies, so the TikTok sign-in never goes anywhere else (L1).
     */
    private boolean relay(Socket sock, String url, String range, String kind) throws IOException {
        java.net.HttpURLConnection c = null;
        try {
            String at = url;
            int code;
            for (int hop = 0; ; hop++) {
                c = mediaConnection(at, range);
                code = c.getResponseCode();
                if (code < 300 || code >= 400) break;
                String next = TikTokWeb.nextHop(at, c.getHeaderField("Location"));
                c.disconnect();
                c = null;
                if (next == null || hop >= MEDIA_HOPS) {            // hop: redirects followed so far
                    Diag.log("media " + kind + ": TikTok sent the file " + (next == null ? "to an address TikLive does not fetch" : "through too many redirects") + "; not fetched");
                    return false;
                }
                at = next;
            }
            if (code != 200 && code != 206) {
                Diag.log("media " + kind + ": TikTok answered " + code);
                return false;
            }
            String type = c.getContentType();
            if (type == null || type.isEmpty()) type = "v".equals(kind) ? "video/mp4" : "image/jpeg";
            long len = c.getContentLengthLong();
            String cr = c.getHeaderField("Content-Range");
            StringBuilder h = new StringBuilder("HTTP/1.1 ").append(code == 206 ? "206 Partial Content" : "200 OK")
                    .append("\r\nContent-Type: ").append(type.replaceAll("[\r\n]", "")).append("\r\nAccept-Ranges: bytes");
            if (len >= 0) h.append("\r\nContent-Length: ").append(len);
            if (code == 206 && cr != null) h.append("\r\nContent-Range: ").append(cr.replaceAll("[\r\n]", ""));
            h.append("\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n");
            // A write to a tablet that has gone blocks until TCP gives up (often 10 minutes or more), holding a worker and
            // one of the three media places: a watchdog closes the connection when nothing went out for 30 s (L2).
            final java.util.concurrent.atomic.AtomicLong moved = new java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime());
            final java.util.concurrent.atomic.AtomicBoolean over = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable dog = new Runnable() {
                @Override public void run() {
                    if (over.get()) return;
                    if (SystemClock.elapsedRealtime() - moved.get() < MEDIA_STALL_MS) { main.postDelayed(this, 10_000); return; }
                    Diag.log("media " + kind + ": the tablet took nothing for 30 s; stopped");
                    try { sock.close(); } catch (IOException ignored) { }      // the blocked write ends now
                }
            };
            main.postDelayed(dog, 10_000);
            try {
                OutputStream out = sock.getOutputStream();
                out.write(h.toString().getBytes(StandardCharsets.UTF_8));
                long sent = 0, lastHold = SystemClock.elapsedRealtime();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0 && !stopping) {
                        out.write(buf, 0, n);
                        long now = SystemClock.elapsedRealtime();
                        moved.set(now);
                        sent += n;
                        if (sent > 400L * 1024 * 1024) break;                 // no post is this big
                        if (now - lastHold > 20_000) { lastHold = now; busyStart(); busyEnd(); }   // the wake lock again when it runs low
                    }
                    out.flush();
                } catch (IOException gone) {
                    // The tablet closed the connection (it seeks, the viewer closed, or the watchdog ended it).
                }
            } finally {
                over.set(true);
                main.removeCallbacks(dog);
            }
            return true;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** One media request: TikTok's own headers, this address's own cookies, no redirects followed (relay checks each). */
    private static java.net.HttpURLConnection mediaConnection(String url, String range) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", Net.UA);
        c.setRequestProperty("Referer", "https://www.tiktok.com/");
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Encoding", "identity");
        try {
            String ck = android.webkit.CookieManager.getInstance().getCookie(url);
            if (ck != null && !ck.isEmpty()) c.setRequestProperty("Cookie", ck);     // never logged
        } catch (Throwable ignored) { }
        if (TikTokWeb.parseRange(range) != null) c.setRequestProperty("Range", range);
        return c;
    }
}
