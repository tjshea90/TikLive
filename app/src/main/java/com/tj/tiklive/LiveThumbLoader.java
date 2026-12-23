package com.tj.tiklive;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Round 18 (F9, Tj's wish for a recent picture of each live instead of the creator's photo): makes live stills for the
 * Browse cards that are on the screen, only while the grid stands still. Each one reads the live's small H.264 FLV
 * ({@link Room#thumbSource}) straight from TikTok's CDN as far as its first keyframe ({@link FlvKeyframe}, at most
 * 160 KB and 2.5 s), closes the connection, and decodes that one frame ({@link LiveThumbDecoder}) into the card's size.
 *
 * Bounds: two network threads that end when idle, at most 24 waiting (the oldest go), at most 60 starts a minute, one
 * failure keeps a live out for 10 minutes, and {@link #pause} cancels everything (a live starts, the grid hides). A card
 * without a still keeps its normal cover, so nothing is ever blank. One log line per Browse visit says how it went.
 *
 * Not tested on a device or against TikTok's CDN: data used per still and the time to the first keyframe are in that line.
 */
final class LiveThumbLoader {
    interface Listener { void onStill(String key); }

    static final int QUEUE_CAP = 24, FAIL_CAP = 300;
    static final long FAIL_MS = 10 * 60_000;
    static final int CONNECT_MS = 3000, READ_MS = 3500;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(QUEUE_CAP), (r, ex) -> {
                if (ex.isShutdown()) return;
                Runnable old = ex.getQueue().poll();
                if (old instanceof Job) done(((Job) old).key);
                ex.execute(r);
            });
    private final Set<String> inFlight = new HashSet<>();            // hold this
    private final Map<String, Long> failedAt = new HashMap<>();      // hold this
    // Round 22 (F3): creators whose card had no still address, counted once each and never blocked: a list kept from last time
    // has none, and the fresh list a moment later does (they went 10 minutes without a still). Hold this.
    private final Set<String> noSource = new HashSet<>();
    private final Bucket bucket = new Bucket(12, 1000);
    private volatile int gen;
    private volatile boolean closed;

    // Counts for the log line (hold this).
    private int ok, bytes;
    private long netMs, decMs;
    private final Map<String, Integer> skips = new HashMap<>();

    LiveThumbLoader(Listener l) { listener = l; worker.allowCoreThreadTimeOut(true); }

    private final class Job implements Runnable {
        final String key, url;
        final int boxW, boxH, myGen;
        Job(String key, String url, int boxW, int boxH, int myGen) { this.key = key; this.url = url; this.boxW = boxW; this.boxH = boxH; this.myGen = myGen; }
        @Override public void run() { work(this); }
    }

    /**
     * Main thread: stills for these rooms (the cards on the screen), each at most once while it is fresh, failed, or on its
     * way. A live without a small H.264 FLV is counted ("no tf") and keeps its cover.
     */
    void request(List<Room> rooms, int boxW, int boxH) {
        if (closed || LiveThumbDecoder.disabled() || boxW <= 0 || boxH <= 0) return;
        long now = SystemClock.elapsedRealtime();
        int g = gen;
        for (Room r : rooms) {
            if (r == null || !r.isLive()) continue;
            String key = PlayerActivity.keyOf(r);
            if (LiveStills.fresh(key)) continue;
            String url = r.thumbSource();
            synchronized (this) {
                if (inFlight.contains(key)) continue;
                Long f = failedAt.get(key);
                if (f != null && now - f < FAIL_MS) continue;
                if (url.isEmpty()) {
                    if (noSource.size() > FAIL_CAP) noSource.clear();
                    if (noSource.add(key)) skip("no tf");
                    continue;
                }
                if (!bucket.take(now)) return;             // the rest wait for the next stop of the grid
                inFlight.add(key);
            }
            worker.execute(new Job(key, url, boxW, boxH, g));
        }
    }

    /** The grid moves or hides, or a live starts: queued stills are dropped and the running ones stop at their next read. */
    void pause() {
        gen++;
        cancelQueued();
    }

    /** The grid moves again: the waiting stills are dropped; the (at most two) running ones finish. */
    void cancelQueued() {
        for (Runnable r : worker.getQueue().toArray(new Runnable[0])) {
            if (worker.getQueue().remove(r) && r instanceof Job) done(((Job) r).key);
        }
    }

    void shutdown() { closed = true; gen++; worker.shutdownNow(); }

    private synchronized void done(String key) { inFlight.remove(key); }

    private void skip(String why) {         // hold this
        Integer n = skips.get(why);
        skips.put(why, n == null ? 1 : n + 1);
    }

    private void trimFailed() {             // hold this
        if (failedAt.size() <= FAIL_CAP) return;
        long now = SystemClock.elapsedRealtime();
        failedAt.values().removeIf(t -> now - t >= FAIL_MS);
        if (failedAt.size() > FAIL_CAP) failedAt.clear();
    }

    private void work(Job j) {
        String why = null;
        try {
            if (closed || j.myGen != gen) return;
            long t0 = SystemClock.elapsedRealtime();
            FlvKeyframe.Still s = fetch(j);
            long t1 = SystemClock.elapsedRealtime();
            if (s == null) {
                String fw = FETCH_WHY.get();
                why = fw != null ? fw : FlvKeyframe.lastWhy();
                if (why.isEmpty() || j.myGen != gen) why = "cancelled";
                return;
            }
            if (closed || j.myGen != gen) { why = "cancelled"; return; }
            Bitmap b = LiveThumbDecoder.decode(s, j.boxW, j.boxH, cancelOf(j.myGen));
            long t2 = SystemClock.elapsedRealtime();
            if (b == null) { why = j.myGen != gen ? "cancelled" : "decoder"; return; }
            LiveStills.put(j.key, b);
            synchronized (this) { ok++; bytes += s.bytes; netMs += t1 - t0; decMs += t2 - t1; }
            main.post(() -> { if (!closed) listener.onStill(j.key); });
        } catch (Throwable e) {
            why = "error";
        } finally {
            synchronized (this) {
                inFlight.remove(j.key);
                if (why != null && !"cancelled".equals(why)) {
                    skip(why.startsWith("codec") ? "not H.264" : why.startsWith("http") ? "http" : why);
                    failedAt.put(j.key, SystemClock.elapsedRealtime());
                    trimFailed();
                }
            }
        }
    }

    /** Cancelled once {@link #pause} or {@link #shutdown} moved the number on. */
    private java.util.function.BooleanSupplier cancelOf(int g) { return () -> closed || g != gen; }

    private FlvKeyframe.Still fetch(Job j) {
        FETCH_WHY.set(null);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(j.url).openConnection();
            c.setUseCaches(false);                       // never into the covers' disk cache
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", "https://www.tiktok.com/");
            c.setRequestProperty("Origin", "https://www.tiktok.com");
            int code = c.getResponseCode();
            if (code != 200) { setWhy("http " + code); return null; }
            try (InputStream in = c.getInputStream()) {
                return FlvKeyframe.read(in, FlvKeyframe.DEFAULT_MAX_BYTES, FlvKeyframe.DEFAULT_MAX_MS, cancelOf(j.myGen));
            }
        } catch (java.net.SocketTimeoutException e) {
            setWhy("timeout");
            return null;
        } catch (Exception e) {
            setWhy("network");
            return null;
        } finally {
            if (c != null) c.disconnect();               // TikTok stops sending the rest of the live
        }
    }

    private static final ThreadLocal<String> FETCH_WHY = new ThreadLocal<>();
    private static void setWhy(String w) { FETCH_WHY.set(w); }

    /** The log line since the last call ("" when nothing was tried), then the counts start again. */
    synchronized String takeStats() {
        int skipped = 0;
        for (int n : skips.values()) skipped += n;
        if (ok == 0 && skipped == 0) return "";
        String s = statsLine(ok, bytes, netMs, decMs, skips);
        ok = 0; bytes = 0; netMs = 0; decMs = 0;
        skips.clear();
        return s;
    }

    /** Pure, unit-tested. */
    static String statsLine(int ok, int bytes, long netMs, long decMs, Map<String, Integer> skips) {
        StringBuilder b = new StringBuilder("live stills: ok ").append(ok);
        if (ok > 0) b.append(" (avg ").append(bytes / ok / 1024).append(" KB, net ").append(netMs / ok).append(" ms, decode ")
                .append(decMs / ok).append(" ms)");
        if (!skips.isEmpty()) {
            b.append(", skipped:");
            for (Map.Entry<String, Integer> e : new java.util.TreeMap<>(skips).entrySet()) b.append(' ').append(e.getKey()).append(' ').append(e.getValue());
        }
        return b.toString();
    }

    /**
     * A token bucket: at most {@code burst} at once, then one per {@code everyMs}. Pure (the caller gives the clock), unit-tested.
     */
    static final class Bucket {
        private final int burst;
        private final long everyMs;
        private double tokens;
        private long last = -1;
        Bucket(int burst, long everyMs) { this.burst = burst; this.everyMs = everyMs; this.tokens = burst; }
        boolean take(long now) {
            if (last >= 0 && now > last) tokens = Math.min(burst, tokens + (now - last) / (double) everyMs);
            last = now;
            if (tokens < 1) return false;
            tokens -= 1;
            return true;
        }
    }
}
