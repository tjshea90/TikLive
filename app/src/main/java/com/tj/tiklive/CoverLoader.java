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
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Tablet: small cover pictures for the Browse grid, without a library. Up to three worker threads (they end by
 * themselves when idle), pictures decoded down to the cell size (RGB_565, 2 bytes a pixel) and kept in a 4 MB cache.
 * While a live plays the loader is only paused (no downloads, cache kept); it is shut down when the app leaves.
 */
final class CoverLoader {
    private static final int MAX_BYTES = 300 * 1024;   // a bigger picture is skipped (the grid shows a coloured box)

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(3, 3, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    // Addresses that will never give a picture (too big, refused, not an image): not asked again on every bind.
    private final Set<String> failed = new HashSet<>();
    // Addresses that failed in a way that may pass (a 5xx, a timeout): given up on after three tries, so a flaky CDN is not asked at every bind.
    private final java.util.Map<String, Integer> misses = new java.util.HashMap<>();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
    };
    private volatile boolean closed, paused;

    CoverLoader() { worker.allowCoreThreadTimeOut(true); }

    /** The grid is hidden behind a live: queued downloads stop, the cache stays. */
    void pause() { paused = true; }

    /** The grid is back: the cells ask again for what is missing. */
    void resume() { paused = false; }

    /** Main thread. Shows the cover in {@code iv} when it is ready (a view re-used for another room is left alone). */
    void load(String url, ImageView iv, int widthPx) {
        iv.setTag(url);
        Bitmap hit = url.isEmpty() ? null : cache.get(url);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(null);                      // the coloured box and letter behind it show meanwhile
        if (url.isEmpty() || closed || paused || !(url.startsWith("https://") || url.startsWith("http://"))) return;
        synchronized (failed) { if (failed.contains(url)) return; }
        try {
            worker.execute(() -> {
                // The cell may have been re-used for another room while this waited in the queue: skip the download.
                if (closed || paused || !url.equals(iv.getTag())) return;
                Bitmap b = fetch(url, widthPx);
                if (b == null || closed) return;
                cache.put(url, b);
                main.post(() -> { if (!closed && url.equals(iv.getTag())) iv.setImageBitmap(b); });
            });
        } catch (RuntimeException ignored) { /* shut down meanwhile */ }
    }

    void shutdown() {
        closed = true;
        worker.shutdownNow();
        cache.evictAll();
        synchronized (failed) { failed.clear(); misses.clear(); }
    }

    private void miss(String url) {
        synchronized (failed) {
            Integer n = misses.get(url);
            int k = n == null ? 1 : n + 1;
            misses.put(url, k);
            if (k >= 3) failed.add(url);
        }
    }

    private void giveUp(String url) { synchronized (failed) { failed.add(url); } }

    private Bitmap fetch(String url, int widthPx) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", "https://www.tiktok.com/");
            int code = c.getResponseCode();
            if (code != 200) {
                if ((code >= 300 && code < 500)) giveUp(url);      // a redirect to another protocol, or refused: never
                else miss(url);                                    // a 5xx may pass: three tries
                return null;
            }
            byte[] data = readCapped(c.getInputStream());
            if (data == null) { giveUp(url); return null; }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) { giveUp(url); return null; }
            o.inSampleSize = sampleSize(o.outWidth, widthPx);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null) giveUp(url);
            return b;
        } catch (Exception e) {
            miss(url);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The largest power of two that still leaves the picture at least {@code want} pixels wide. */
    static int sampleSize(int width, int want) {
        int s = 1;
        while (want > 0 && width / (s * 2) >= want) s *= 2;
        return s;
    }

    /** All of the stream, or null when it is longer than the cap. */
    private static byte[] readCapped(InputStream in) throws Exception {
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
