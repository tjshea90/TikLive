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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tablet: small cover pictures for the Browse grid, without a library. One worker thread, pictures decoded
 * down to the cell size (RGB_565, 2 bytes a pixel) and kept in a 4 MB cache. It lives only while Browse is open.
 */
final class CoverLoader {
    private static final int MAX_BYTES = 300 * 1024;   // a bigger picture is skipped (the grid shows a coloured box)

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
    };
    private volatile boolean closed;

    /** Main thread. Shows the cover in {@code iv} when it is ready (a view re-used for another room is left alone). */
    void load(String url, ImageView iv, int widthPx) {
        iv.setTag(url);
        Bitmap hit = url.isEmpty() ? null : cache.get(url);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(null);                      // the coloured box and letter behind it show meanwhile
        if (url.isEmpty() || closed || !(url.startsWith("https://") || url.startsWith("http://"))) return;
        try {
            worker.execute(() -> {
                // The cell may have been re-used for another room while this waited in the queue: skip the download.
                if (closed || !url.equals(iv.getTag())) return;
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
    }

    private static Bitmap fetch(String url, int widthPx) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", "https://www.tiktok.com/");
            if (c.getResponseCode() != 200) return null;
            byte[] data = readCapped(c.getInputStream());
            if (data == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            o.inSampleSize = sampleSize(o.outWidth, widthPx);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Exception e) {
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
