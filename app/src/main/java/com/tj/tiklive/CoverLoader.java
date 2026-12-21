package com.tj.tiklive;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Tablet: small cover pictures for the Browse grid, without a library. Up to three worker threads (they end by
 * themselves when idle), pictures decoded down to the cell size (RGB_565, 2 bytes a pixel) and kept in a 4 MB cache.
 * While a live plays the loader is only paused (no downloads, cache kept); it is shut down when the app leaves.
 * Downloaded covers are also kept on disk (a 10 MB HTTP cache in the app's cache folder, made on the first download,
 * off the main thread), so a list opened again draws without the network; only cover downloads use it.
 */
final class CoverLoader {
    private static final int MAX_BYTES = 300 * 1024;   // a bigger picture is skipped (the grid shows a coloured box)

    private final Handler main = new Handler(Looper.getMainLooper());
    static final int QUEUE_CAP = 48, SET_CAP = 300;
    // At most 48 waiting: a fast scroll drops the oldest asks (cells long gone off screen), not the newest.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(3, 3, 10, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(QUEUE_CAP), (r, ex) -> {
                if (ex.isShutdown()) return;
                Runnable old = ex.getQueue().poll();
                if (old instanceof Job) forget(((Job) old).url);
                ex.execute(r);
            });

    private void forget(String url) { synchronized (failed) { inFlight.remove(url); waiting.remove(url); } }

    /** Round 14 F15: views that asked for a picture already on its way (a rebuild binds several cells to one cover). */
    static final int WAIT_VIEWS = 4;

    /** A queued download, so a dropped one can be forgotten (and asked again when its cell shows). */
    private static final class Job implements Runnable {
        final String url;
        final Runnable body;
        Job(String url, Runnable body) { this.url = url; this.body = body; }
        @Override public void run() { body.run(); }
    }
    // Addresses being fetched or waiting: a cell bound twice (a rebuild) does not download the same picture twice.
    private final Set<String> inFlight = new HashSet<>();
    private final java.util.Map<String, List<java.lang.ref.WeakReference<ImageView>>> waiting = new java.util.HashMap<>();
    // Addresses that will never give a picture (too big, refused, not an image): not asked again on every bind.
    private final Set<String> failed = new HashSet<>();
    // Addresses that failed in a way that may pass (a 5xx, a timeout): given up on after three tries, so a flaky CDN is not asked at every bind.
    private final java.util.Map<String, Integer> misses = new java.util.HashMap<>();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
    };
    private volatile boolean closed, paused;

    private final java.io.File cacheDir;
    private static boolean diskTried;

    CoverLoader(java.io.File cacheDir) { this.cacheDir = cacheDir; worker.allowCoreThreadTimeOut(true); }

    /**
     * Worker thread, once per process: installs the 10 MB disk cache for covers. Every other connection in the app is
     * then left out of it by default (the player's segments and the update download must never fill it); a failure
     * only means no disk cache.
     */
    private void diskCache() {
        synchronized (CoverLoader.class) {
            if (diskTried || cacheDir == null) return;
            diskTried = true;
            try {
                // Round 16 (F18, R8-15): setDefaultUseCaches is static in effect (it sets every URLConnection's default), so
                // this one call keeps the player and the update download out of the process-wide cache installed next; the
                // cover loader itself turns caching on for its own connections.
                new URL("https://www.tiktok.com/").openConnection().setDefaultUseCaches(false);   // no connection is made
                if (android.net.http.HttpResponseCache.getInstalled() == null)
                    android.net.http.HttpResponseCache.install(new java.io.File(cacheDir, "covers"), 10L * 1024 * 1024);
            } catch (Exception | LinkageError e) {
                Diag.log("cover disk cache off: " + e);
            }
        }
    }

    /**
     * Round 14 F15: bumped when the cell size changes, so a picture decoded for the old size is shown where it was asked
     * but never kept in the cache (it would answer the new size's binds under the same address).
     */
    private volatile int sizeGen;

    /** Covers kept in memory are dropped (the cell size changed); the disk copies stay. */
    void clearMemory() { sizeGen++; cache.evictAll(); }

    /** The grid is hidden behind a live: queued downloads stop, the cache stays. */
    void pause() { paused = true; }

    /** The grid is back: the cells ask again for what is missing. */
    void resume() { paused = false; }

    /** A cover for a cell {@code widthPx} wide and 4/3 of that high (the profile's post grid). */
    void load(String url, ImageView iv, int widthPx) { load(url, iv, widthPx, widthPx * 4 / 3); }

    /**
     * Main thread. Shows the cover in {@code iv} when it is ready (a view re-used for another room is left alone). The
     * picture is decoded for a {@code boxW}×{@code boxH} cell drawn with CENTER_CROP (round 11: no bigger than that).
     */
    void load(String url, ImageView iv, int boxW, int boxH) {
        iv.setTag(url);
        Bitmap hit = url.isEmpty() ? null : cache.get(url);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(null);                      // the coloured box and letter behind it show meanwhile
        if (!fetchable(url)) return;
        synchronized (failed) {
            if (failed.contains(url)) return;
            if (!inFlight.add(url)) {
                // Already on its way (a bind or a prefetch): when it lands, it is shown in every view that asked meanwhile.
                List<java.lang.ref.WeakReference<ImageView>> l = waiting.get(url);
                if (l == null) { l = new ArrayList<>(2); waiting.put(url, l); }
                if (l.size() >= WAIT_VIEWS) l.remove(0);
                l.add(new java.lang.ref.WeakReference<>(iv));
                return;
            }
            if (inFlight.size() > SET_CAP) inFlight.clear();
        }
        submit(url, iv, boxW, boxH);
    }

    private boolean fetchable(String url) {
        return !url.isEmpty() && !closed && !paused && (url.startsWith("https://") || url.startsWith("http://"));
    }

    /**
     * Round 14 F14: fetches a cover the grid will show in a moment (the rows just below the screen), into the memory
     * cache, with no view. Main thread. Only while the queue is at most half full, so the covers on screen keep first
     * place; never for a picture kept, on its way, or given up on; nothing while paused or closed.
     */
    void prefetch(String url, int boxW, int boxH) {
        if (url == null || !fetchable(url) || cache.get(url) != null) return;
        if (worker.getQueue().size() >= QUEUE_CAP / 2) return;
        synchronized (failed) {
            if (failed.contains(url) || !inFlight.add(url)) return;
            if (inFlight.size() > SET_CAP) inFlight.clear();
        }
        submit(url, null, boxW, boxH);
    }

    /** {@code iv}: the view that asked (null for a prefetch). The caller has put {@code url} in inFlight. */
    private void submit(String url, ImageView iv, int boxW, int boxH) {
        final int gen = sizeGen;
        try {
            worker.execute(new Job(url, () -> {
                try {
                    // The cell may have been re-used for another room while this waited in the queue: skip the download.
                    if (closed || paused || (iv != null && !url.equals(iv.getTag()) && !isWaited(url))) return;
                    Bitmap b = fetch(url, boxW, boxH);
                    if (b == null || closed) return;
                    if (gen == sizeGen) cache.put(url, b);       // round 14 F15: an old-size picture is not kept
                    final List<ImageView> others = new ArrayList<>(2);
                    synchronized (failed) {
                        List<java.lang.ref.WeakReference<ImageView>> l = waiting.remove(url);
                        if (l != null) for (java.lang.ref.WeakReference<ImageView> w : l) { ImageView v = w.get(); if (v != null && v != iv) others.add(v); }
                    }
                    if (iv == null && others.isEmpty()) return;  // a prefetch nobody waits for: it is in the cache
                    main.post(() -> {
                        if (closed) return;
                        if (iv != null && url.equals(iv.getTag())) iv.setImageBitmap(b);
                        for (ImageView v : others) if (url.equals(v.getTag())) v.setImageBitmap(b);
                    });
                } finally {
                    synchronized (failed) { inFlight.remove(url); waiting.remove(url); }
                }
            }));
        } catch (RuntimeException e) { synchronized (failed) { inFlight.remove(url); } /* shut down meanwhile */ }
    }

    private boolean isWaited(String url) {
        synchronized (failed) {
            List<java.lang.ref.WeakReference<ImageView>> l = waiting.get(url);
            if (l == null) return false;
            for (java.lang.ref.WeakReference<ImageView> w : l) { ImageView v = w.get(); if (v != null && url.equals(v.getTag())) return true; }
            return false;
        }
    }

    /** Memory runs low: half the kept covers go (the ones on screen stay drawn; scrolled-away ones load again). */
    void trim() { cache.trimToSize(cache.maxSize() / 2); }

    void shutdown() {
        closed = true;
        worker.shutdownNow();
        cache.evictAll();
        synchronized (failed) { failed.clear(); misses.clear(); inFlight.clear(); waiting.clear(); }
    }

    private void miss(String url) {
        synchronized (failed) {
            Integer n = misses.get(url);
            int k = n == null ? 1 : n + 1;
            if (misses.size() >= SET_CAP) misses.clear();      // a long session must not grow these for ever
            misses.put(url, k);
            if (k >= 3) giveUpLocked(url);
        }
    }

    private void giveUp(String url) { synchronized (failed) { giveUpLocked(url); } }

    // Round 12 F25: how covers went since the last report (for the log: a lot refused means TikTok's picture server
    // turns the tablet away, and the phone's relay would be the next step).
    private final java.util.concurrent.atomic.AtomicInteger okCount = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger refusedCount = new java.util.concurrent.atomic.AtomicInteger();

    /** "covers: N loaded, M refused" since the last call ("" when none were fetched). */
    String takeStats() {
        int ok = okCount.getAndSet(0), no = refusedCount.getAndSet(0);
        return ok + no == 0 ? "" : "covers: " + ok + " loaded, " + no + " refused";
    }

    /** Round 12 F25: a retry tap asks again for pictures given up on (a refusal may have passed by now). */
    void clearFailed() { synchronized (failed) { failed.clear(); misses.clear(); } }

    private void giveUpLocked(String url) {
        if (failed.size() >= SET_CAP) failed.clear();
        failed.add(url);
    }

    private Bitmap fetch(String url, int boxW, int boxH) {
        HttpURLConnection c = null;
        boolean readWhole = false;          // round 14 F15: the body was read to its end (the connection can be reused)
        try {
            diskCache();
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setUseCaches(true);
            c.setConnectTimeout(5000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", "https://www.tiktok.com/");
            int code = c.getResponseCode();
            if (code != 200) {
                if (code >= 400) refusedCount.incrementAndGet();
                if (mayPass(code)) miss(url);                      // a 5xx, a timeout or "too many" may pass: three tries
                else giveUp(url);                                  // a redirect to another protocol, or refused: never
                return null;
            }
            // Round 14 F15: a picture said to be over the cap is not downloaded at all; one of known size is read into
            // one array of exactly that size (no growing buffer and copy).
            long len = c.getContentLengthLong();
            if (len > MAX_BYTES) { giveUp(url); return null; }
            byte[] data = readCapped(c.getInputStream(), len);
            if (data == null) { giveUp(url); return null; }
            readWhole = true;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) { giveUp(url); return null; }
            // Round 11: decoded for the cell, not up to twice its size (a 720x1280 cover for a 188x159 Browse cell was
            // kept at 360x640, 460 KB, so the 4 MB cache held less than one screen and scrolling back decoded again).
            int[] plan = decodePlan(o.outWidth, o.outHeight, boxW, boxH);
            if (plan[0] < 0) { giveUp(url); return null; }
            o.inJustDecodeBounds = false;
            o.inSampleSize = plan[0];
            if (plan[2] < plan[1]) {             // the decoder scales the sampled picture the rest of the way
                o.inScaled = true;
                o.inDensity = plan[1];
                o.inTargetDensity = plan[2];
            }
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null) { giveUp(url); return null; }
            b.setDensity(Bitmap.DENSITY_NONE);   // drawn at its own pixel size (the densities above were only a ratio)
            okCount.incrementAndGet();
            return b;
        } catch (Exception e) {
            miss(url);
            return null;
        } finally {
            // Round 14 F15: only a connection that failed is closed. One whose body was read to the end goes back to the
            // pool for the next cover from the same server (disconnect() could close that shared socket: a new TLS
            // handshake per cover on the tablet's slow cores).
            if (c != null && !readWhole) c.disconnect();
        }
    }

    /** Round 14 F15: an answer that may be different next time (asked again, three tries at most). Pure, unit-tested. */
    static boolean mayPass(int code) {
        return code >= 500 || code == 408 || code == 429 || code < 300;
    }

    /**
     * How to decode a {@code w}×{@code h} picture for a {@code boxW}×{@code boxH} cell drawn with CENTER_CROP (round 11;
     * pure, unit-tested): {@code {sample, fromWidth, toWidth}}. CENTER_CROP shows the picture scaled until it covers the
     * box on both sides, so that size is all that is needed: the picture is sampled down by a power of two while it still
     * covers it, then the decoder scales it from {@code fromWidth} to {@code toWidth} pixels wide (equal: no scaling).
     * Never more than a million pixels ({@link #capPixels}); {@code sample} is -1 when even 1/64 is bigger than that.
     * A picture smaller than the box, or a box of unknown size, is not scaled.
     */
    static int[] decodePlan(int w, int h, int boxW, int boxH) {
        if (w <= 0 || h <= 0) return new int[]{-1, 0, 0};
        double s = boxW > 0 && boxH > 0 ? Math.max((double) boxW / w, (double) boxH / h) : 1;
        int tw = w, th = h;
        if (s < 1) {
            tw = Math.max(1, (int) Math.ceil(w * s - 1e-9));
            th = Math.max(1, (int) Math.ceil(h * s - 1e-9));
        }
        int sample = 1;
        while (w / (sample * 2) >= tw && h / (sample * 2) >= th) sample *= 2;
        sample = capPixels(w, h, sample);
        if (sample < 0) return new int[]{-1, 0, 0};
        int sw = Math.max(1, w / sample);
        return new int[]{sample, sw, Math.min(sw, tw)};
    }

    /** The largest power of two that leaves the picture at least {@code wantW} wide and {@code wantH} high. */
    static int sampleSize(int width, int height, int wantW, int wantH) {
        int s = 1;
        while (wantW > 0 && width / (s * 2) >= wantW && (wantH <= 0 || height / (s * 2) >= wantH)) s *= 2;
        return s;
    }

    /** {@code s}, doubled until the decoded picture is at most a million pixels; -1 when even 1/64 is bigger. */
    static int capPixels(int w, int h, int s) {
        while ((long) w * h / ((long) s * s) > 1_000_000L) {
            if (s >= 64) return -1;
            s *= 2;
        }
        return s;
    }

    /** The largest power of two that still leaves the picture at least {@code want} pixels wide. */
    static int sampleSize(int width, int want) {
        int s = 1;
        while (want > 0 && width / (s * 2) >= want) s *= 2;
        return s;
    }

    /**
     * All of the stream, or null when it is longer than the cap. {@code len} (round 14 F15): the length the server gave
     * (-1 unknown); a known one is read into one array of that size, and a stream that ends short of it is an error.
     */
    private static byte[] readCapped(InputStream in, long len) throws Exception {
        if (len > 0 && len <= MAX_BYTES) {
            try (InputStream is = in) {
                byte[] b = new byte[(int) len];
                int off = 0;
                while (off < b.length) {
                    int n = is.read(b, off, b.length - off);
                    if (n < 0) throw new java.io.EOFException("cover cut short");
                    off += n;
                }
                return b;
            }
        }
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(32 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) return null;
            }
            return out.toByteArray();
        }
    }
}
