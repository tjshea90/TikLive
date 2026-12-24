package com.tj.tiklive;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Round 15 (supplement N5), phone: every creator the phone has seen live, and at which hours of the week. At Browse open
 * the creators most likely live NOW (seen live at this hour, or the hour before or after, on at least two different hours)
 * are looked up first: personal finds before any feed loads, and the backup's best source when TikTok's own picks do not
 * come through. About 150 bytes a creator, at most {@link #MAX} (the least recently seen go first), kept in a file.
 * Thread-safe (every method synchronized); no Android, unit-tested.
 */
final class Catalog {
    static final int MAX = 5000;
    static final java.util.regex.Pattern HANDLE = java.util.regex.Pattern.compile("[a-z0-9._]{1,40}");
    static final String FILE = "catalog.tsv";

    static final class Entry {
        final String user;
        String roomId = "", tag = "", words = "";
        long viewers = -1, lastSeen;        // lastSeen: System.currentTimeMillis()
        long lastSlot = -1;                 // the hour (wall clock / 1 h) of the last sighting that counted
        int gender, count;
        final long[] mask = new long[3];    // 168 bits: hours of the week it was seen live
        long checkedAt = -1;                // elapsedRealtime of the last "is it live now" lookup (not saved)
        Entry(String user) { this.user = user; }

        boolean at(int how) { how = ((how % 168) + 168) % 168; return (mask[how >> 6] & (1L << (how & 63))) != 0; }
        void set(int how) { how = ((how % 168) + 168) % 168; mask[how >> 6] |= 1L << (how & 63); }
        int hoursSeen() { return Long.bitCount(mask[0]) + Long.bitCount(mask[1]) + Long.bitCount(mask[2]); }
    }

    private final LinkedHashMap<String, Entry> map = new LinkedHashMap<>(256, 0.75f, true);
    private boolean dirty;

    /** The hour of the week (0 = Sunday 00:00-01:00 local time). Pure given the zone. */
    static int hourOfWeek(long wall, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz, Locale.US);
        c.setTimeInMillis(wall);
        return (c.get(Calendar.DAY_OF_WEEK) - 1) * 24 + c.get(Calendar.HOUR_OF_DAY);
    }

    /** A live seen now ({@code how}: this hour of the week). One sighting per creator per clock hour counts. */
    synchronized void see(Room r, long wall, int how) { see(r, wall, how, true); }

    /**
     * Round 23: {@code add} false only updates creators already known: the background search passes thousands of strangers a
     * day, and each one added would push a creator Tj really meets out of the {@link #MAX} kept.
     */
    synchronized void see(Room r, long wall, int how, boolean add) {
        if (r == null || r.user.isEmpty() || !r.isLive()) return;
        String u = r.user.toLowerCase(Locale.ROOT);
        if (!HANDLE.matcher(u).matches()) return;            // audit: compiled once (it was compiled per room)
        Entry e = map.get(u);
        if (e == null) {
            if (!add) return;
            e = new Entry(u);
            map.put(u, e);
            while (map.size() > MAX) map.remove(map.keySet().iterator().next());
        }
        long slot = wall / 3_600_000L;
        if (slot != e.lastSlot) { e.count++; e.lastSlot = slot; e.set(how); dirty = true; }
        if (!r.roomId.isEmpty()) e.roomId = r.roomId;
        if (r.viewers >= 0) e.viewers = r.viewers;
        if (r.gender != 0) e.gender = r.gender;
        if (!r.tag.isEmpty()) e.tag = r.tag;
        if (e.words.isEmpty() || e.lastSeen < wall - 6 * 3_600_000L) {
            List<String> w = Taste.words(r.title + " " + r.nick);
            e.words = String.join(" ", w.subList(0, Math.min(5, w.size())));
        }
        e.lastSeen = wall;
    }

    synchronized int size() { return map.size(); }
    synchronized boolean dirty() { return dirty; }

    /** How many hours around {@code how} (this hour, the one before, the one after) a creator was seen live. Pure. */
    static int hits(Entry e, int how) { return (e.at(how - 1) ? 1 : 0) + (e.at(how) ? 1 : 0) + (e.at(how + 1) ? 1 : 0); }

    /**
     * Whether a creator is likely live around this hour: seen then, and a habit, not one long stream (round 15 audit: a single
     * 2-hour stream used to qualify): seen live on two different days of the week, or at the same hour of the week in two
     * different weeks (more sightings than hours of the week seen). Pure.
     */
    static boolean likely(Entry e, int how) {
        if (e.count < 2 || hits(e, how) == 0) return false;
        return daysSeen(e) >= 2 || e.count > e.hoursSeen();
    }

    /** On how many days of the week a creator was seen live. Pure. */
    static int daysSeen(Entry e) {
        int n = 0;
        for (int d = 0; d < 7; d++) for (int h = 0; h < 24; h++) if (e.at(d * 24 + h)) { n++; break; }
        return n;
    }

    /** Something that scores a creator (higher = Tj would like it more); 0 for all when nothing is known. */
    interface Scorer { double score(Entry e); }

    /**
     * Up to {@code n} creators likely live around {@code how}, best first: hits at this hour, then the scorer, then how
     * often seen. Creators in {@code skip} (live already, hidden, checked a moment ago) are left out. Copies of the users.
     */
    synchronized List<String> likelyNow(int how, int n, Collection<String> skip, Scorer sc, long nowElapsed, long recheckMs) {
        List<Entry> l = new ArrayList<>();
        for (Entry e : map.values()) {
            if (!likely(e, how) || (skip != null && skip.contains(e.user))) continue;
            if (e.checkedAt >= 0 && nowElapsed - e.checkedAt < recheckMs) continue;
            l.add(e);
        }
        final Map<Entry, Double> score = new java.util.IdentityHashMap<>();
        // Round 15 audit: Tj's taste weighs as much as the hour (it moved the order by about ±1 against 2-6 for the hour).
        for (Entry e : l) score.put(e, hits(e, how) + (sc == null ? 0 : 2 * sc.score(e)) + Math.log(1 + e.count) * 0.5);
        l.sort((a, b) -> Double.compare(score.get(b), score.get(a)));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < l.size() && out.size() < n; i++) out.add(l.get(i).user);
        return out;
    }

    /** Marks a creator as looked up now (so the next call tries others first). */
    synchronized void checked(String user, long nowElapsed) {
        Entry e = map.get(user == null ? "" : user.toLowerCase(Locale.ROOT));
        if (e != null) e.checkedAt = nowElapsed;
    }

    synchronized Entry get(String user) { return user == null ? null : map.get(user.toLowerCase(Locale.ROOT)); }

    // ---------------------------------------------------------------- the file

    synchronized String save() {
        StringBuilder b = new StringBuilder(map.size() * 120);
        for (Entry e : map.values()) {
            b.append(e.user).append('\t').append(e.roomId).append('\t').append(e.lastSeen).append('\t').append(e.count).append('\t')
                    .append(Long.toHexString(e.mask[0])).append(',').append(Long.toHexString(e.mask[1])).append(',').append(Long.toHexString(e.mask[2]))
                    .append('\t').append(e.viewers).append('\t').append(e.gender).append('\t').append(clean(e.tag)).append('\t').append(clean(e.words))
                    .append('\t').append(e.lastSlot).append('\n');
        }
        dirty = false;
        return b.toString();
    }

    private static String clean(String s) { return s == null ? "" : s.replace('\t', ' ').replace('\n', ' '); }

    /** Reads what {@link #save} wrote (a damaged line is skipped); the creators keep the file's order (oldest first). */
    synchronized void parse(String raw) {
        map.clear();
        if (raw == null) return;
        for (String line : raw.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length < 10 || !f[0].matches("[a-z0-9._]{1,40}")) continue;
            try {
                Entry e = new Entry(f[0]);
                e.roomId = f[1].matches("[0-9]{0,25}") ? f[1] : "";
                e.lastSeen = Long.parseLong(f[2]);
                e.count = Math.max(0, Math.min(100_000, Integer.parseInt(f[3])));
                String[] m = f[4].split(",");
                if (m.length != 3) continue;
                for (int i = 0; i < 3; i++) e.mask[i] = Long.parseUnsignedLong(m[i], 16);
                e.mask[2] &= (1L << 40) - 1;          // 168 = 64 + 64 + 40 bits
                e.viewers = Long.parseLong(f[5]);
                e.gender = Integer.parseInt(f[6]);
                e.tag = f[7].length() <= 40 ? f[7] : "";
                e.words = f[8].length() <= 200 ? f[8] : "";
                e.lastSlot = f.length > 9 && !f[9].isEmpty() ? Long.parseLong(f[9]) : -1;
                map.put(e.user, e);
                if (map.size() >= MAX) break;
            } catch (Exception ignored) { }
        }
        dirty = false;
    }

    /** Loads the file (none or unreadable: an empty catalog). */
    void load(File dir) {
        File f = new File(dir, FILE);
        if (!f.exists() || f.length() > 4_000_000) { parse(""); return; }
        StringBuilder b = new StringBuilder((int) f.length());
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int k;
            while ((k = r.read(buf)) > 0) b.append(buf, 0, k);
        } catch (Exception e) { parse(""); return; }
        parse(b.toString());
    }

    /** Writes the file whole (to a temporary name, then renamed, so a cut write never loses the old one). One at a time. */
    void store(File dir) { synchronized (STORE_LOCK) { storeNow(dir); } }

    private static final Object STORE_LOCK = new Object();

    private void storeNow(File dir) {
        String text = save();
        File tmp = new File(dir, FILE + ".tmp"), f = new File(dir, FILE);
        try (FileOutputStream fos = new FileOutputStream(tmp); Writer w = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
            w.write(text);
            w.flush();
            fos.getFD().sync();        // Round 16 (F6 c): on disk before the rename, so a power cut cannot leave an empty catalog
        } catch (Exception e) { synchronized (this) { dirty = true; } return; }
        if (!tmp.renameTo(f)) synchronized (this) { dirty = true; }
    }
}
