package com.tj.tiklive;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.net.wifi.WifiManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tablet: talks to the phone helper. The phone can be reached over its Wi-Fi hotspot, Wi-Fi Direct, a Bluetooth tether
 * or a VPN address the owner types; with nothing typed the tablet asks, all at once, the default route's gateway, the
 * Wi-Fi gateway (the phone, on its own hotspot), the Wi-Fi Direct group owner (192.168.49.1, LinkMeter's link), the
 * last three addresses that answered, and the usual tether gateways (hotspot 192.168.43.1, USB 192.168.42.1,
 * Bluetooth 192.168.44.1), one quick /ping each, takes the first in that order that answers, and keeps it while it
 * keeps answering.
 */
public final class PhoneLink {
    private final Context app;
    private final Prefs prefs;

    // The address that answered last (shared by every PhoneLink in the app) and its route's name for Settings.
    private static volatile String good = "";
    private static volatile String goodRoute = "";
    private static volatile long goodAt;
    private static final long GOOD_MS = 30_000;
    private static final Object PROBE = new Object();

    /** A network link came up: the next request asks every route again (the last good address is still tried first). */
    static void networkChanged() { goodAt = 0; }

    public PhoneLink(Context c) {
        app = c.getApplicationContext();
        prefs = new Prefs(app);
    }

    /** The phone's address for showing (never asks the network): typed, else the one that answered last, else the gateway. */
    public String host() {
        String typed = prefs.phoneAddress();
        if (!typed.isEmpty()) return typed;
        if (!good.isEmpty()) return good;
        String g = gateway();
        return g.isEmpty() ? "192.168.43.1" : g;
    }

    /** How the phone was reached last ("typed address", "Wi-Fi gateway", "Bluetooth tether"...), or "" when not yet. */
    public String route() { return !prefs.phoneAddress().isEmpty() ? "typed address" : goodRoute; }

    /** The gateway of the default route of the network in use (IPv4 only; "" when none). */
    private String routeGateway() {
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            if (lp == null) return "";
            for (RouteInfo r : lp.getRoutes()) {
                InetAddress g = r.getGateway();
                if (r.isDefaultRoute() && g instanceof Inet4Address && !g.isAnyLocalAddress()) return g.getHostAddress();
            }
        } catch (Exception ignored) { }
        return "";
    }

    private String gateway() {
        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm == null ? null : wm.getDhcpInfo();
            if (d != null && d.gateway != 0) {
                int g = d.gateway;
                return (g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff);
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** The addresses to try, in order, each with its route's name (pure, so it is unit-tested). */
    static List<String[]> candidates(String gateway, String lastGood) {
        List<String> l = new ArrayList<>();
        l.add(lastGood);
        return candidates("", gateway, lastGood, l);
    }

    static List<String[]> candidates(String routeGw, String gateway, String lastGood, List<String> recent) {
        List<String[]> out = new ArrayList<>();
        addCand(out, routeGw, "default route");
        addCand(out, gateway, "Wi-Fi gateway");
        addCand(out, lastGood, "last address that answered");
        addCand(out, "192.168.49.1", "Wi-Fi Direct (LinkMeter)");
        if (recent != null) for (String h : recent) addCand(out, h, "an address that answered before");
        addCand(out, "192.168.43.1", "phone hotspot");
        addCand(out, "192.168.42.1", "USB tether");
        addCand(out, "192.168.44.1", "Bluetooth tether");
        return out;
    }

    private static void addCand(List<String[]> out, String h, String route) {
        if (h == null || h.isEmpty()) return;
        for (String[] c : out) if (c[0].equals(h)) return;
        out.add(new String[]{h, route});
    }

    /** "http://host:8833" for a host, a host:port, an IPv6 address (bare or in brackets) or [v6]:port. */
    static String baseFor(String h) {
        if (h.startsWith("[")) return "http://" + (h.contains("]:") ? h : h + ":" + HelperService.PORT);
        int colons = h.length() - h.replace(":", "").length();
        if (colons >= 2) return "http://[" + h + "]:" + HelperService.PORT;      // a bare IPv6 address has no port
        return colons == 1 ? "http://" + h : "http://" + h + ":" + HelperService.PORT;
    }

    public String base() { return baseFor(host()); }

    /**
     * The address to use for a request (worker threads only: it may /ping a few addresses, at most about 5 s). A typed
     * address is always used as typed.
     */
    private String hostForRequest() {
        String typed = prefs.phoneAddress();
        if (!typed.isEmpty()) return typed;
        if (!good.isEmpty() && SystemClock.elapsedRealtime() - goodAt < GOOD_MS) return good;
        synchronized (PROBE) {
            if (!good.isEmpty() && SystemClock.elapsedRealtime() - goodAt < GOOD_MS) return good;   // another thread just found it
            String gw = gateway();
            List<String[]> cands = candidates(routeGateway(), gw, good, prefs.goodPhones());
            int i = firstAnswer(cands, 3500);
            if (i >= 0) {
                String[] c = cands.get(i);
                if (!c[0].equals(good)) Diag.log("phone found at " + c[0] + " (" + c[1] + ")");
                good = c[0];
                goodRoute = c[1];
                goodAt = SystemClock.elapsedRealtime();
                prefs.addGoodPhone(good);
                return good;
            }
            return gw.isEmpty() ? (good.isEmpty() ? "192.168.43.1" : good) : gw;
        }
    }

    /**
     * Pings every candidate at once (one short thread each, only while the phone is unknown) and returns the index of
     * the first one, in order, that answered: it waits for an earlier candidate only while that one may still answer.
     * -1 when none answered within {@code waitMs}.
     */
    private int firstAnswer(List<String[]> cands, long waitMs) {
        final int[] res = new int[cands.size()];       // 0 waiting, 1 answered, -1 did not
        final Object lock = new Object();
        for (int k = 0; k < cands.size(); k++) {
            final int idx = k;
            final String h = cands.get(k)[0];
            Thread t = new Thread(() -> {
                boolean ok = ping(h);
                synchronized (lock) { res[idx] = ok ? 1 : -1; lock.notifyAll(); }
            }, "probe");
            t.setDaemon(true);
            t.start();
        }
        long end = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            while (true) {
                int pick = pick(res);
                if (pick != PICK_WAIT) return pick;
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) {
                    for (int k = 0; k < res.length; k++) if (res[k] == 1) return k;
                    return -1;
                }
                try { lock.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return -1; }
            }
        }
    }

    static final int PICK_WAIT = -2;

    /** The first answered index when every earlier one has failed; -1 when all failed; PICK_WAIT to keep waiting. */
    static int pick(int[] res) {
        for (int k = 0; k < res.length; k++) {
            if (res[k] == 0) return PICK_WAIT;
            if (res[k] == 1) return k;
        }
        return -1;
    }

    private boolean ping(String h) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(baseFor(h) + "/ping").openConnection();
            c.setConnectTimeout(1000);
            c.setReadTimeout(1500);
            c.setUseCaches(false);
            c.setRequestProperty("X-TL-Key", prefs.tabletKey());
            try (InputStream in = c.getInputStream()) {
                return Net.readAll(in, 4096).contains("tiklive");
            }
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public String getText(String path, int timeoutMs) throws Exception { return getText(path, timeoutMs, null); }

    /**
     * {@code handle}: when given, holds the connection while it runs, so another thread can {@link #cancel} it (a
     * Browse request the owner no longer wants: a new topic, or the app left the screen).
     */
    public String getText(String path, int timeoutMs, AtomicReference<HttpURLConnection> handle) throws Exception {
        path = withOpen(path, openId);
        String h = hostForRequest();
        HttpURLConnection c = (HttpURLConnection) new URL(baseFor(h) + path).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(timeoutMs);
        c.setUseCaches(false);
        c.setRequestProperty("X-TL-Key", prefs.tabletKey());
        if (handle != null) handle.set(c);
        try (InputStream in = c.getInputStream()) {
            String body = Net.readAll(in, 4 << 20);
            if (h.equals(good)) goodAt = SystemClock.elapsedRealtime();     // still answering: no probing for a while
            return body;
        } catch (java.net.ConnectException | java.net.NoRouteToHostException | java.net.SocketTimeoutException e) {
            // Could not connect at all: try the other routes next time (a long poll that timed out reading says nothing).
            boolean noConnect = !(e instanceof java.net.SocketTimeoutException) || String.valueOf(e.getMessage()).contains("connect");
            if (noConnect && h.equals(good)) good = "";
            throw e;
        } finally {
            if (handle != null) handle.compareAndSet(c, null);
            c.disconnect();
        }
    }

    /**
     * Round 14 F4: this opening of TikLive (new in each onStart). Every request names it (o=), so the phone can turn away
     * the late requests of an opening that its /sleep ended instead of waking up for them. "" before the first onStart.
     */
    static volatile String openId = "";

    /** A new opening id (onStart): short, different each time. */
    static String newOpenId() {
        return Long.toString(System.nanoTime() & 0xffffffffffL, 36) + Integer.toString((int) (Math.random() * 1296), 36);
    }

    /** {@code path} with {@code o=<id>} added, unless it has an o= already or the id is empty. Pure, unit-tested. */
    static String withOpen(String path, String id) {
        if (id == null || id.isEmpty() || path.contains("?o=") || path.contains("&o=")) return path;
        return path + (path.indexOf('?') >= 0 ? "&" : "?") + "o=" + id;
    }

    /** Round 24: a connection that stays open both ways ({@link CheckWire}). */
    static final class Stream {
        final java.net.Socket sock;
        final java.io.DataInputStream in;
        final java.io.DataOutputStream out;
        Stream(java.net.Socket s, java.io.DataInputStream in, java.io.DataOutputStream out) { sock = s; this.in = in; this.out = out; }
        void close() { try { sock.close(); } catch (Exception ignored) { } }
    }

    /**
     * Round 24: opens TikTok's check on the phone ({@code GET /check}), its header read. A phone that says no (not locked to
     * this tablet, too old to know it) is a {@link HelperError} with words for the owner. Worker thread.
     */
    Stream openCheck() throws Exception {
        String h = hostForRequest();
        URL u = new URL(baseFor(h));
        String name = u.getHost();
        java.net.Socket s = new java.net.Socket();
        boolean ok = false;
        try {
            s.connect(new java.net.InetSocketAddress(InetAddress.getByName(name.startsWith("[") ? name.substring(1, name.length() - 1) : name), u.getPort()), 3000);
            s.setTcpNoDelay(true);
            s.setSoTimeout(30_000);                       // the phone's page may take a while to open; then pictures and words come
            java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(s.getOutputStream(), 4096));
            out.write(("GET " + withOpen("/check", openId) + " HTTP/1.1\r\nHost: " + name + "\r\nX-TL-Key: " + prefs.tabletKey() + "\r\nConnection: close\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.flush();
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(s.getInputStream(), 32 * 1024));
            StringBuilder head = new StringBuilder();
            for (int c; head.indexOf("\r\n\r\n") < 0; ) {
                if ((c = in.read()) < 0 || head.length() > 4096) throw new java.io.IOException("no answer");
                head.append((char) c);
            }
            if (!head.toString().contains(CheckWire.TYPE)) {
                s.setSoTimeout(5000);
                String e = "";
                try { e = new JSONObject(Net.readAll(in, 64 * 1024)).optString("error"); } catch (Exception ignored) { }
                throw new HelperError(noCheckWords(e));
            }
            ok = true;
            return new Stream(s, in, out);
        } finally { if (!ok) try { s.close(); } catch (Exception ignored) { } }
    }

    /** The owner's words for a phone that does not show the check ({@code error}: what it said). Pure, unit-tested. */
    static String noCheckWords(String error) {
        if (error == null || error.isEmpty()) return "The phone did not show the check. Solve it on the phone: open TikLive there and tap Show TikTok page.";
        if (error.startsWith("unknown ")) return "The phone's TikLive is older and can't show the check here. Press Update in ⚙, or solve it on the phone: open TikLive there and tap Show TikTok page.";
        return "The phone says: " + error;
    }

    /** Ends a request held in {@code handle} now (from any thread; the network close runs on its own short thread). */
    public static void cancel(AtomicReference<HttpURLConnection> handle) {
        if (handle == null) return;                 // nothing was asked yet
        final HttpURLConnection c = handle.getAndSet(null);
        if (c != null) new Thread(c::disconnect, "cancel").start();
    }

    public JSONObject get(String path, int timeoutMs) throws Exception {
        return new JSONObject(getText(path, timeoutMs));
    }

    /** The phone answered, but said no (for example, no such TikTok name). */
    public static final class HelperError extends IllegalStateException {
        HelperError(String m) { super(m); }
    }

    public List<Room> rooms(String path, int timeoutMs) throws Exception { return rooms(path, timeoutMs, null, null); }

    public List<Room> rooms(String path, int timeoutMs, String[] meta) throws Exception { return rooms(path, timeoutMs, meta, null); }

    /** {@code meta}: when given, {@code meta[0]} gets the phone's reason for an empty list and {@code meta[1]} where a topic's lives came from. */
    public List<Room> rooms(String path, int timeoutMs, String[] meta, AtomicReference<HttpURLConnection> handle) throws Exception {
        JSONObject o = new JSONObject(getText(path, timeoutMs, handle));
        if (meta != null && meta.length >= 2) { meta[0] = o.optString("why", ""); meta[1] = o.optString("via", ""); }
        if (meta != null && meta.length >= 5) {
            // Browse "All" only: how many lives the phone holds, whether it is still looking, and whether this was its
            // fresh list or a quick one from what it kept (an older phone sends none of these).
            meta[2] = o.has("total") ? Integer.toString(o.optInt("total")) : "";
            meta[3] = o.optBoolean("busy") ? "1" : "";
            meta[4] = o.optBoolean("fresh", true) ? "" : "kept";
        }
        // Round 12 F27: "1" / "0" when the phone says whether it is signed in to TikTok ("" from an older phone).
        if (meta != null && meta.length >= 6) meta[5] = o.has("signedIn") ? (o.optBoolean("signedIn") ? "1" : "0") : "";
        // Round 13: the phone's account state (Reco.IN / OUT / EXPIRED / UNKNOWN, "" an older phone), the signed-in handle,
        // and whether TikTok shows a check on the phone ("1").
        if (meta != null && meta.length >= 9) {
            meta[6] = o.optString("acct", "");
            meta[7] = Reco.cleanName(o.optString("account", ""));
            meta[8] = o.optBoolean("check") ? "1" : "";
        }
        // Round 14 F5: the favorites the phone really got an answer for (null: an older phone that does not say).
        if (meta != null && meta.length >= 10) {
            JSONArray ca = o.optJSONArray("checked");
            if (ca == null) meta[9] = null;
            else { StringBuilder b = new StringBuilder(); for (int i = 0; i < ca.length(); i++) b.append(i > 0 ? "," : "").append(ca.optString(i)); meta[9] = b.toString(); }
        }
        // Round 15 (S1 R2): the phone's feed health 0-100 and why ("" from an older phone).
        if (meta != null && meta.length >= 12) {
            meta[10] = o.has("ph") ? Integer.toString(o.optInt("ph")) : "";
            meta[11] = o.optString("phWhy", "");
        }
        // Round 22 (F1): where a fresh look's lives start in the phone's list ("" from an older phone, which knows no looks).
        if (meta != null && meta.length >= 13) meta[12] = o.has("at") ? Integer.toString(o.optInt("at")) : "";
        // Round 23: whether the phone's background search runs, whether it can read the For You page without taking its page,
        // and how many lives it holds in all ("total" counts only the women's when they were asked).
        if (meta != null && meta.length >= 16) {
            meta[13] = o.optBoolean("sweep") ? "1" : "";
            meta[14] = o.optBoolean("fc") ? "1" : "";
            meta[15] = o.has("held") ? Integer.toString(o.optInt("held")) : "";
        }
        if (!o.optBoolean("ok")) throw new HelperError(o.optString("error", "the phone said no"));
        return parseRooms(o);
    }

    /** The rooms of a phone answer ({"rooms": [...]}); damaged entries are skipped. */
    static List<Room> parseRooms(JSONObject o) {
        JSONArray a = o.optJSONArray("rooms");
        List<Room> out = new ArrayList<>();
        if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject j = a.optJSONObject(i); if (j != null) out.add(Room.fromJson(j)); }
        return out;
    }

    /** Round 15: a small POST (the taste profile for /taste); the answer's text. */
    public String postText(String path, String body, int timeoutMs) throws Exception {
        path = withOpen(path, openId);
        String h = hostForRequest();
        HttpURLConnection c = (HttpURLConnection) new URL(baseFor(h) + path).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(timeoutMs);
        c.setUseCaches(false);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("X-TL-Key", prefs.tabletKey());
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(b.length);
        try {
            try (java.io.OutputStream out = c.getOutputStream()) { out.write(b); }
            try (InputStream in = c.getInputStream()) { return Net.readAll(in, 1 << 20); }
        } finally {
            c.disconnect();
        }
    }
}
