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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phone only. A small HTTP server on port 8833 (LinkMeter uses 8765-8767 and FastWifi 8797) that the tablet asks
 * for the LIVE feed, search results and single lives, plus a queue of lives shared from the phone's TikTok app.
 * Only addresses on the local network may use it.
 */
public final class HelperService extends Service {
    public static final int PORT = 8833;
    private static final String CHANNEL = "helper";
    private static final int NOTE_ID = 1;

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
    private ExecutorService pool;
    private Thread acceptor;
    private PowerManager.WakeLock wake;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TikTokBridge bridge;
    private String lastNote = "";

    // Asleep: the TikTok page is closed and nothing holds the phone awake; only the listener waits for the tablet.
    // The tablet wakes the helper when TikLive opens there (/wake, or any request) and puts it to sleep when TikLive
    // closes there (/sleep, after a minute's grace). Three minutes without hearing from the tablet does the same.
    private static volatile boolean asleep;
    private volatile long lastTablet = SystemClock.elapsedRealtime();
    private static final long SLEEP_GRACE_MS = 60_000, NO_TABLET_MS = 3 * 60_000;
    private final Runnable sleepNow = this::goToSleep;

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
        portBusy = false;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Tablet helper", NotificationManager.IMPORTANCE_LOW));
        Notification n = note("Ready for the tablet");
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTE_ID, n);
        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TikLive:helper");
        wake.setReferenceCounted(false);
        pool = Executors.newFixedThreadPool(6);
        acceptor = new Thread(this::acceptLoop, "helper-accept");
        acceptor.start();
        running = this;
        asleep = false;
        main.postDelayed(tick, 60_000);
        Diag.log("helper started on port " + PORT);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override
    public void onDestroy() {
        running = null;
        stopping = true;
        main.removeCallbacks(tick);
        main.removeCallbacks(sleepNow);
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        if (pool != null) pool.shutdownNow();
        if (wake != null && wake.isHeld()) wake.release();
        bridge.destroy();
        Diag.log("helper stopped");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            bridge.idleCheck();
            if (asleep) bridge.pruneAll();            // a sleeping phone gives back lives that have ended
            if (!asleep && SystemClock.elapsedRealtime() - lastTablet > NO_TABLET_MS) {
                Diag.log("no word from the tablet for 3 minutes");
                goToSleep();
            }
            update();
            main.postDelayed(this, 60_000);
        }
    };

    private void update() {
        if (running != this) return;
        String text = portBusy
                ? "Port " + PORT + " is busy. Restart the phone."
                : asleep
                ? "Asleep. It wakes when you open TikLive on the tablet."
                : bridge.captcha()
                ? "TikTok wants a check. Open TikLive on the phone."
                : "Ready for the tablet · " + served.get() + " requests · " + bridge.feedSize() + " lives found";
        if (text.equals(lastNote)) return;
        lastNote = text;
        getSystemService(NotificationManager.class).notify(NOTE_ID, note(text));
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
                // 100.64/10 (some VPNs and tethering): only once the helper is locked to a tablet's key.
                if (!local && !(Pairing.isCgnat(a.getAddress()) && !new Prefs(this).lockedKey().isEmpty())) { s.close(); continue; }
                final Socket accepted = s;
                pool.execute(() -> handle(accepted));
            } catch (Exception e) {
                if (s != null) { try { s.close(); } catch (Exception ignored) { } }   // never handed to a worker
                if (server.isClosed()) break;
                Diag.log("accept: " + e);
                try { Thread.sleep(200); } catch (InterruptedException ie) { return; }   // no busy loop on a repeating error
            }
        }
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(15000);
            BufferedReader in = new BufferedReader(new InputStreamReader(new Capped(sock.getInputStream(), 16 * 1024), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) return;
            String h;
            String key = "";
            while ((h = in.readLine()) != null && !h.isEmpty()) {
                if (h.regionMatches(true, 0, "x-tl-key:", 0, 9)) key = h.substring(9).trim();
            }
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            Uri u = Uri.parse("http://x" + parts[1]);
            String path = u.getPath() == null ? "/" : u.getPath();
            String locked = new Prefs(this).lockedKey();
            if (!Pairing.allowed(locked, key, path)) {
                writeJson(sock, err("locked: this phone only answers its own tablet. On the phone press Unlock in TikLive."));
                return;
            }
            if (!key.isEmpty()) lastKey = key;
            tabletSeen(path);
            if (!"/wait".equals(path)) {
                served.incrementAndGet();
                lastClient = sock.getInetAddress().getHostAddress();
                // Only real work keeps the phone awake, and only for as long as such work can take (the tablet gives
                // up on a request well before 2 minutes). /ping, /diag and unknown paths used to hold it for 10.
                if (path.equals("/feed") || path.equals("/topic") || path.equals("/search") || path.equals("/room") || path.equals("/update")
                        || path.equals("/chat") || path.equals("/say")) wake.acquire(2 * 60 * 1000L);
            }
            sock.setSoTimeout(0);
            String body;
            String type = "application/json";
            switch (path) {
                case "/ping": body = new JSONObject().put("ok", true).put("app", "tiklive")
                        .put("version", BuildConfigVersion.name(this)).put("code", Updater.installedCode(this))
                        .put("check", bridge.captcha()).put("asleep", asleep)
                        .put("locked", !locked.isEmpty()).put("you", !locked.isEmpty() && locked.equals(key)).toString(); break;
                case "/feed": {
                    if (stopped()) { body = err("the helper is stopping"); break; }
                    List<Room> fr = bridge.feed(from(u), count(u), 20000, "1".equals(u.getQueryParameter("keep")));
                    body = rooms(fr, fr.isEmpty() ? bridge.whyEmpty(null, 0) : "", "");
                    break;
                }
                case "/topic": body = stopped() ? err("the helper is stopping") : topic(u); break;
                case "/search": body = stopped() ? err("the helper is stopping") : search(u); break;
                case "/chat": body = stopped() ? err("the helper is stopping") : chat(u); break;
                case "/say": body = stopped() ? err("the helper is stopping") : say(u); break;
                case "/chatprobe": body = stopped() ? err("the helper is stopping") : chatProbe(u); break;
                case "/room": body = room(u.getQueryParameter("t")); break;
                case "/wake":
                    wakeUp(true);
                    body = new JSONObject().put("ok", true).toString();
                    break;
                case "/sleep":
                    main.removeCallbacks(sleepNow);
                    main.postDelayed(sleepNow, SLEEP_GRACE_MS);
                    body = new JSONObject().put("ok", true).toString();
                    break;
                case "/wait": body = waitShare(num(u, "since", 0)); break;
                case "/update": body = new JSONObject().put("ok", true).put("state", Updater.askFromHelper(this)).toString(); break;
                case "/diag":
                    type = "text/plain";
                    body = "state: " + bridge.state() + "\ncheck: " + bridge.captcha() + "\nfeed: " + bridge.feedSize()
                            + "\n" + bridge.poolsText() + "\n" + bridge.chatText()
                            + "\n\nrequests the page made:\n" + bridge.seenText() + "\n\nlog:\n" + Diag.dump();
                    break;
                default: body = err("unknown " + path);
            }
            write(sock, type, body);
        } catch (Exception e) {
            Diag.log("request failed: " + e);
        }
    }

    private static void writeJson(Socket sock, String body) throws IOException { write(sock, "application/json", body); }

    private static void write(Socket sock, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        OutputStream out = sock.getOutputStream();
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: " + b.length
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

    /** True once the service is being stopped: no new page loads then (they would build a WebView nothing closes). */
    /** Every request is the tablet in use: it cancels a pending sleep and wakes a sleeping helper. */
    private void tabletSeen(String path) {
        lastTablet = SystemClock.elapsedRealtime();
        if ("/sleep".equals(path)) return;
        main.removeCallbacks(sleepNow);
        if (asleep && !"/wake".equals(path)) wakeUp(false);
    }

    /** TikLive opened on the tablet: back to work, and open the LIVE page early so the first lives come quickly. */
    private void wakeUp(boolean preload) {
        boolean was = asleep;
        asleep = false;
        if (was) Diag.log("helper woken by the tablet");
        if (preload && !stopped()) bridge.showLive(false);
        main.post(this::update);
    }

    /** TikLive closed on the tablet: close the TikTok page and let the phone sleep. The listener stays. */
    private void goToSleep() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(this::goToSleep); return; }
        if (asleep || running != this) return;
        asleep = true;
        if (!bridge.shown()) bridge.destroy();     // the page stays only while someone looks at it on the phone
        if (wake != null && wake.isHeld()) wake.release();
        Diag.log("helper asleep until the tablet opens TikLive");
        update();
    }

    private boolean stopped() { return stopping || Thread.currentThread().isInterrupted(); }

    private String search(Uri u) throws Exception {
        String q = u.getQueryParameter("q");
        if (q == null || q.trim().isEmpty()) return err("empty search");
        q = q.trim();
        // The tablet waits 40 s for a search: the page gets 18 s, the @name fallback only what is left of 32 s.
        long deadline = SystemClock.elapsedRealtime() + 32000;
        List<Room> r = bridge.search(q, from(u), count(u), 18000);
        if (r.isEmpty() && from(u) == 0 && !stopped() && deadline - SystemClock.elapsedRealtime() >= 5000) {
            // Search found nothing (or TikTok wants a login for it): try the words as a @name.
            String name = Prefs.cleanUser(q.replace(" ", ""));
            try {
                Room one = TikTokApi.byUser(name, deadline);
                if (one.isLive()) r.add(one);
            } catch (Exception ignored) { }
        }
        return rooms(r);
    }

    /**
     * A Browse topic: "all" is the LIVE feed (kept list), anything else the topic's merged searches. The tablet waits
     * 45 s; the phone answers within 30 s with what it has.
     */
    private String topic(Uri u) throws Exception {
        String t = u.getQueryParameter("t");
        if (t == null || !Topics.known(t)) return err("unknown topic");
        if (Topics.ALL.equals(t)) {
            List<Room> fr = bridge.feed(from(u), count(u), 20000, true);
            return rooms(fr, fr.isEmpty() ? bridge.whyEmpty(null, 0) : "", "");
        }
        List<String> sources = Topics.sources(t);
        int from = from(u), n = count(u);
        long t0 = SystemClock.elapsedRealtime();
        List<Room> r = new ArrayList<>();
        boolean viaFeed = false;
        if (bridge.searchDead()) {
            viaFeed = true;                        // TikTok's search gave nothing a moment ago: no point walking it again
        } else {
            r = bridge.topic(t, sources, from, n, from == 0 ? 24000 : 30000);
            // Search gave a first page nothing: the LIVE feed lives whose title or name says the topic (labelled for the tablet).
            if (r.isEmpty() && from == 0 && !stopped()) viaFeed = true;
        }
        if (viaFeed && !stopped()) {
            long left = 40000 - (SystemClock.elapsedRealtime() - t0);
            r = bridge.topicFromFeed(t, from, n, Math.max(0, Math.min(14000, left)));
        }
        if (!r.isEmpty()) return rooms(r, "", viaFeed ? "live" : "");
        return rooms(r, bridge.whyEmpty(t, sources.size()), "");
    }

    /** Chat lines of the live this creator is in (the phone reads the creator's live page), after number {@code since}. */
    private String chat(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        int[] out = new int[2];
        List<TikTokBridge.ChatLine> lines = bridge.chat(user, Math.max(0, num(u, "since", 0)), 10000, out);
        JSONArray a = new JSONArray();
        for (TikTokBridge.ChatLine l : lines) a.put(new JSONObject().put("s", l.seq).put("n", l.nick).put("t", l.text));
        return new JSONObject().put("ok", true).put("seq", out[0]).put("open", out[1] == 1).put("lines", a).toString();
    }

    /** Sends one chat message through the phone's page (only when the owner signed in on the phone). */
    private String say(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        String text = u.getQueryParameter("text");
        if (user.isEmpty() || text == null || text.trim().isEmpty()) return err("nothing to send");
        if (text.length() > 150) text = text.substring(0, 150);
        if (!bridge.liveReady(user, 9000)) return err("the phone's page is not on this live yet (try again in a moment)");
        bridge.sendChat(text.trim());
        Thread.sleep(2500);
        return new JSONObject().put("ok", true).put("note", bridge.lastNote()).toString();
    }

    /** For the Settings "Chat test": opens this creator's live page on the phone and says what chat it found. */
    private String chatProbe(Uri u) throws Exception {
        String user = Prefs.cleanUser(u.getQueryParameter("u"));
        if (user.isEmpty()) return err("no creator named");
        int[] out = new int[2];
        List<TikTokBridge.ChatLine> lines = bridge.chat(user, 0, 12000, out);
        String note = bridge.lastNote();
        String sample = lines.isEmpty() ? "" : " Last line: " + lines.get(lines.size() - 1).nick + ": " + lines.get(lines.size() - 1).text;
        return new JSONObject().put("ok", true).put("lines", lines.size()).put("page", out[1] == 1)
                .put("note", (lines.isEmpty() ? (note.isEmpty() ? "no chat lines found yet" : note) : lines.size() + " chat lines read.") + sample).toString();
    }

    private String room(String t) throws Exception {
        if (t == null || t.isEmpty()) return err("no live named");
        Room r = null;
        String why = "";
        // The tablet waits 35 s for a lookup. Stop asking TikTok before that, so the phone's answer ("TikTok is
        // slow") arrives in time instead of the tablet reporting a phone that is in fact fine.
        long deadline = SystemClock.elapsedRealtime() + 28000;
        try { r = TikTokApi.resolve(t, deadline); }
        catch (TikTokApi.NotFound e) { return err(e.getMessage()); }     // no such account: nothing to look for on its page
        catch (Exception e) { why = e.getMessage(); }
        if ((r == null || (r.status == 2 && !r.hasStreams())) && t.startsWith("@")) {
            long rest = deadline - SystemClock.elapsedRealtime();
            if (rest > 4000 && !stopped()) {
                Room p = bridge.profile(t.substring(1), Math.min(15000, rest - 1000));
                if (p != null) r = p;
            }
        }
        if (r == null) return err(why == null || why.isEmpty() ? "TikTok did not answer" : why);
        JSONArray a = new JSONArray().put(r.toJson());
        return new JSONObject().put("ok", true).put("rooms", a).toString();
    }

    private String waitShare(int since) throws Exception {
        long end = System.currentTimeMillis() + 25000;
        synchronized (SHARE_LOCK) {
            // The tablet starts a new watcher whenever its screen starts and ignores the old one's answer: let the old
            // one go now instead of holding one of the helper's six workers for up to 25 s.
            final int my = ++waitGen;
            SHARE_LOCK.notifyAll();
            while (shareSeq <= since && my == waitGen && System.currentTimeMillis() < end) {
                SHARE_LOCK.wait(Math.max(1, end - System.currentTimeMillis()));
            }
            // "pv": this phone's version number, so a tablet that is older can offer to update itself.
            JSONObject o = new JSONObject().put("ok", true).put("seq", shareSeq).put("pv", Updater.installedCode(this));
            if (shareSeq > since) {
                o.put("target", shareTarget);
                if (shareRoom != null) o.put("room", shareRoom.toJson());
                if (shareAt > 0) o.put("age", (System.currentTimeMillis() - shareAt) / 1000L);   // seconds since the share
            }
            return o.toString();
        }
    }

    private static String rooms(List<Room> list) throws Exception { return rooms(list, "", ""); }

    /** {@code why}: said only when the list is empty; {@code via}: "live" when the lives came from the LIVE feed, not a search. */
    static String rooms(List<Room> list, String why, String via) throws Exception {
        JSONArray a = new JSONArray();
        for (Room r : list) a.put(r.toJson());
        JSONObject o = new JSONObject().put("ok", true).put("rooms", a);
        if (list.isEmpty() && why != null && !why.isEmpty()) o.put("why", why);
        if (via != null && !via.isEmpty()) o.put("via", via);
        return o.toString();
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
}
