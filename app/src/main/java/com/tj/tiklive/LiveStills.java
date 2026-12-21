package com.tj.tiklive;

import android.graphics.Bitmap;
import android.os.SystemClock;
import android.util.LruCache;

/**
 * Round 18 (F9/F10): recent pictures of lives (made from a live's own stream, or copied from the player while Tj watched
 * it), keyed by {@link PlayerActivity#keyOf}. One small memory cache for the process (3 MB, about 50 card-sized RGB_565
 * pictures), nothing on disk. A picture older than {@link #SHOW_MS} is not shown any more (the card's cover is), and one
 * older than {@link #FRESH_MS} is made again when its card shows.
 */
final class LiveStills {
    private LiveStills() { }

    static final long FRESH_MS = 180_000, SHOW_MS = 20 * 60_000;
    static final int MAX_BYTES = 3 * 1024 * 1024;

    private static final class Still {
        final Bitmap bmp;
        final long at;
        Still(Bitmap b, long at) { this.bmp = b; this.at = at; }
    }

    private static final LruCache<String, Still> CACHE = new LruCache<String, Still>(MAX_BYTES) {
        @Override protected int sizeOf(String k, Still s) { return s.bmp.getByteCount(); }
    };

    /** Main or worker thread. The picture to show for this live, or null. */
    static Bitmap get(String key) {
        if (key == null) return null;
        Still s = CACHE.get(key);
        return s != null && showable(s.at, SystemClock.elapsedRealtime()) ? s.bmp : null;
    }

    /** A picture younger than {@link #FRESH_MS} is there (no need to make another). */
    static boolean fresh(String key) {
        Still s = key == null ? null : CACHE.get(key);
        return s != null && SystemClock.elapsedRealtime() - s.at < FRESH_MS;
    }

    static void put(String key, Bitmap b) {
        if (key == null || b == null) return;
        CACHE.put(key, new Still(b, SystemClock.elapsedRealtime()));
    }

    static void clear() { CACHE.evictAll(); }

    /** Memory runs low: half of them go. */
    static void trim() { CACHE.trimToSize(CACHE.size() / 2); }

    static int count() { return CACHE.snapshot().size(); }

    /** Pure, unit-tested: a picture taken at {@code at} is still shown at {@code now}. */
    static boolean showable(long at, long now) { return now - at < SHOW_MS; }
}
