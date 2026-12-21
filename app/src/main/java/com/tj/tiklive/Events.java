package com.tj.tiklive;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Round 15 (study S1 R3, supplement C1/C2/N8), tablet: what Tj does with the lives each source brings, kept two ways.
 *
 * 1. {@link Sources}: per source (◉ followed, ✦ For You page, ◈ like what he watched, ✧ TikLive's picks, the rest of
 *    TikTok's LIVE feed), how many of its cards he looked at and how many of those led to a GOOD watch (opened and
 *    watched 60 s or more, or saved, or chatted). "Looked at" follows the skip-above rule: the cards before the one he
 *    tapped were seen and passed over; cards after it say nothing. That counts a source by what Tj chose among the cards
 *    he saw, not by where it sat in the grid (correction C1), and a yes/no outcome fits a Beta prior (C2).
 * 2. A small event file (taste-events.tsv, newest ~10 000 lines): one line per open, play, favorite, chat and "Not
 *    interested", so a later session can test a new ranking against what Tj really did. Handles and numbers only.
 *
 * The counts halve every 7 days (old habits fade). Main thread for {@link Sources}; the file is written on its own thread.
 */
final class Events {
    private Events() { }

    /** Sources, in the order shown in the log. */
    static final int SRC_FEED = 0, SRC_FOLLOW = 1, SRC_FYP = 2, SRC_BACKUP = 3, SRC_RELATED = 4, N_SRC = 5;
    static final String[] SRC_NAME = {"feed", "◉ followed", "✦ for you page", "✧ TikLive", "◈ like this"};

    /** The source of a card from what the phone said of it. Pure. */
    static int srcOf(int pick, int follow) {
        if (pick == Room.PICK_FOLLOWING || follow > 0) return SRC_FOLLOW;
        if (pick == Room.PICK_FYP) return SRC_FYP;
        if (pick == Room.PICK_RELATED) return SRC_RELATED;
        if (pick == Room.PICK_BACKUP) return SRC_BACKUP;
        return SRC_FEED;
    }

    /** A watch that says "I liked this": a minute or more, or a favorite or a chat during it. Pure. */
    static boolean good(long secs, boolean favOrChat) { return favOrChat || secs >= 60; }

    /** Per-source looks and good watches, decayed; serialised into one Prefs string. */
    static final class Sources {
        final double[] seen = new double[N_SRC], good = new double[N_SRC];
        long decayedAt;                 // System.currentTimeMillis() of the last halving (0: never)
        static final long HALF_MS = 7L * 24 * 3600 * 1000;

        static Sources parse(String raw, long now) {
            Sources s = new Sources();
            s.decayedAt = now;
            if (raw == null || raw.isEmpty()) return s;
            String[] f = raw.split(";");
            try {
                if (f.length > 0) s.decayedAt = Long.parseLong(f[0]);
                for (int i = 1; i < f.length && i <= N_SRC; i++) {
                    String[] p = f[i].split(":");
                    if (p.length < 2) continue;
                    double a = Double.parseDouble(p[0]), b = Double.parseDouble(p[1]);
                    if (a >= 0 && b >= 0 && a < 1e7 && b <= a + 1e-9) { s.seen[i - 1] = a; s.good[i - 1] = b; }
                }
            } catch (Exception e) { return new Sources(); }
            s.decay(now);
            return s;
        }

        String save() {
            StringBuilder b = new StringBuilder(Long.toString(decayedAt));
            for (int i = 0; i < N_SRC; i++) b.append(';').append(String.format(Locale.US, "%.2f:%.2f", seen[i], good[i]));
            return b.toString();
        }

        /** Halves the counts once per 7 days that passed (a clock set back changes nothing). */
        void decay(long now) {
            if (decayedAt <= 0) { decayedAt = now; return; }
            while (now - decayedAt >= HALF_MS) {
                for (int i = 0; i < N_SRC; i++) { seen[i] /= 2; good[i] /= 2; }
                decayedAt += HALF_MS;
            }
        }

        void look(int src) { if (src >= 0 && src < N_SRC) seen[src] += 1; }
        /** A card that was played: looked at, and good or not. A good one counts once however it became good. */
        void played(int src, boolean isGood) {
            if (src < 0 || src >= N_SRC) return;
            seen[src] += 1;
            if (isGood) good[src] = Math.min(seen[src], good[src] + 1);
        }

        /** Round 15 audit: a live counted as played earlier became good later (Tj came back to it): the good only. */
        void goodLater(int src) { if (src >= 0 && src < N_SRC) good[src] = Math.min(seen[src], good[src] + 1); }

        /** The mean good rate with a Beta(1, 4) prior (a source with no data starts at 20 %, about a plain feed card). */
        double rate(int src) { return (good[src] + 1) / (seen[src] + 5); }

        /** A Thompson sample of the good rate (Beta(good + 1, seen - good + 4)). */
        double sample(int src, Random rng) {
            double a = good[src] + 1, b = Math.max(0, seen[src] - good[src]) + 4;
            return betaSample(a, b, rng);
        }

        String summary() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < N_SRC; i++) {
                if (seen[i] < 0.5) continue;
                if (b.length() > 0) b.append(", ");
                b.append(SRC_NAME[i]).append(String.format(Locale.US, " %.0f good of %.0f looked at (%.0f%%)", good[i], seen[i], 100 * rate(i)));
            }
            return b.length() == 0 ? "nothing yet" : b.toString();
        }
    }

    /** Beta(a, b) from two Gamma draws (Marsaglia-Tsang; a, b > 0). Pure given the generator. */
    static double betaSample(double a, double b, Random rng) {
        double x = gamma(a, rng), y = gamma(b, rng);
        return x + y <= 0 ? 0.5 : x / (x + y);
    }

    static double gamma(double k, Random rng) {
        if (k < 1) return gamma(k + 1, rng) * Math.pow(Math.max(1e-12, rng.nextDouble()), 1.0 / k);
        double d = k - 1.0 / 3, c = 1 / Math.sqrt(9 * d);
        while (true) {
            double x = rng.nextGaussian(), v = 1 + c * x;
            if (v <= 0) continue;
            v = v * v * v;
            double u = rng.nextDouble();
            if (u < 1 - 0.0331 * x * x * x * x || Math.log(Math.max(1e-300, u)) < 0.5 * x * x + d * (1 - v + Math.log(v))) return d * v;
        }
    }

    // ---------------------------------------------------------------- the event file

    static final String FILE = "taste-events.tsv";
    static final long MAX_BYTES = 1_500_000, KEEP_BYTES = 750_000;
    private static ExecutorService io;

    /** One line: time, event, creator, source, position, viewers, seconds, extra. Tabs and line breaks taken out. Pure. */
    static String line(long t, String ev, String user, int src, int pos, long viewers, long secs, String extra) {
        return t / 1000 + "\t" + clean(ev) + "\t" + clean(user) + "\t" + src + "\t" + pos + "\t" + viewers + "\t" + secs + "\t" + clean(extra) + "\n";
    }

    private static String clean(String s) {
        if (s == null) return "";
        String t = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    /** Appends a line on the file's own thread; the file is cut to its newest half past {@link #MAX_BYTES}. */
    static void write(final File dir, final String line) {
        if (dir == null || line == null) return;
        run(() -> {
            File f = new File(dir, FILE);
            try {
                // Round 16 (F6 d): after a failed rename the trim waits an hour (it streamed a 750 KB copy on every write).
                if (f.length() > MAX_BYTES && System.currentTimeMillis() - trimFailedAt > 3_600_000L) trim(f);
                try (FileOutputStream o = new FileOutputStream(f, true)) { o.write(line.getBytes(StandardCharsets.UTF_8)); }
            } catch (Exception ignored) { }
        });
    }

    /** Round 15 audit: "Clear what TikLive learned" deletes the file too (it holds creators and times), on its own thread. */
    static void clear(final File dir) {
        if (dir == null) return;
        run(() -> { File f = new File(dir, FILE); if (f.exists() && !f.delete()) Diag.log("events: could not delete " + FILE); });
    }

    private static synchronized void run(Runnable job) {
        if (io == null) io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "events"); t.setDaemon(true); return t; });
        io.execute(job);
    }

    /** The newest {@link #KEEP_BYTES} from a whole line on, streamed through a small buffer into a new file (round 15 audit). */
    private static void trim(File f) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        try (RandomAccessFile r = new RandomAccessFile(f, "r"); FileOutputStream o = new FileOutputStream(tmp, false)) {
            long len = r.length();
            r.seek(Math.max(0, len - KEEP_BYTES));
            byte[] b = new byte[16 * 1024];
            boolean lineStart = len <= KEEP_BYTES;
            int k;
            while ((k = r.read(b)) > 0) {
                int off = 0;
                if (!lineStart) {
                    while (off < k && b[off] != '\n') off++;
                    if (off < k) { lineStart = true; off++; }
                }
                if (lineStart && off < k) o.write(b, off, k - off);
            }
        }
        if (!tmp.renameTo(f)) { tmp.delete(); trimFailedAt = System.currentTimeMillis(); }
    }
    private static volatile long trimFailedAt;

    /** How many lines the file holds (for the log; reads the file, so call it off the main thread). */
    static int lines(File dir) {
        File f = new File(dir, FILE);
        if (!f.exists()) return 0;
        int n = 0;
        try (java.io.InputStream in = new java.io.BufferedInputStream(new java.io.FileInputStream(f))) {
            byte[] b = new byte[8192];
            int k;
            while ((k = in.read(b)) > 0) for (int i = 0; i < k; i++) if (b[i] == '\n') n++;
        } catch (Exception ignored) { }
        return n;
    }
}
