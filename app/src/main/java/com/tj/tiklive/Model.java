package com.tj.tiklive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Round 15 (study S1 4.2-4.3, supplement N8): TikLive's own "would Tj like this live?" score, learned from what he does.
 *
 * A hashed linear model: each live's features (its creator, title words, TikTok's tag, viewer-count band, ♀ mark, script,
 * where it came from, the hour) are hashed into {@link #DIM} weights; the score is their sum. It learns online (logistic
 * regression, one small step per example) from good watches (yes), short watches, cards passed over and ⊘ (no), with
 * weights that fade (half-life {@link #HALF_LIFE_DAYS} days). A short-term part leans toward what he watched well in the
 * last half hour. Day one starts from his stated interests (GTA 6, cats, women, smaller streamers).
 *
 * The same class scores on the tablet (the grid) and on the phone (all the lives it holds, sent as /taste): one APK. Pure
 * Java, no Android; not thread-safe (each device uses it on one thread at a time, see the callers). About 16 KB of weights.
 */
final class Model {
    static final int DIM = 4096;
    static final double HALF_LIFE_DAYS = 14, LR = 0.25, L2 = 0.002;
    /** Examples before the model's order is used (until then the old Taste order stands). */
    static final int MIN_EXAMPLES = 5;

    final float[] w = new float[DIM];
    float bias = -1.4f;                  // about a 20 % chance of a good watch before anything is known
    int examples;                        // examples learned (decays with the weights, roughly)
    long decayedDay;                     // days since 1970 of the last decay step
    /** Named features seen in good watches (tags and words), for search terms and the settings line: name -> weight. */
    private final LinkedHashMap<String, Float> named = new LinkedHashMap<>(64, 0.75f, true);
    static final int MAX_NAMED = 300;

    /** Days since 1970 (the decay's clock) and the hour of the day now (local time). */
    static long today() { return System.currentTimeMillis() / 86_400_000L; }
    static int hourNow() { return java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY); }

    // ---------------------------------------------------------------- features

    /** Viewer-count band of a live (S1 4.2: 0-20, 20-100, 100-500, 500-2k, 2k+; "?" unknown). Pure. */
    static String band(long viewers) {
        if (viewers < 0) return "?";
        if (viewers < 20) return "0-20";
        if (viewers < 100) return "20-100";
        if (viewers < 500) return "100-500";
        if (viewers < 2000) return "500-2k";
        return "2k+";
    }

    /** The main script of a title (latin, arabic, cyrillic, cjk, other, none). Pure. */
    static String script(String t) {
        if (t == null) return "none";
        int lat = 0, ara = 0, cyr = 0, cjk = 0, oth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!Character.isLetter(c)) continue;
            Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
            if (c < 0x250) lat++;
            else if (b == Character.UnicodeBlock.ARABIC) ara++;
            else if (b == Character.UnicodeBlock.CYRILLIC) cyr++;
            else if (b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.HIRAGANA
                    || b == Character.UnicodeBlock.KATAKANA || b == Character.UnicodeBlock.HANGUL_SYLLABLES) cjk++;
            else oth++;
        }
        int max = Math.max(Math.max(lat, ara), Math.max(Math.max(cyr, cjk), oth));
        if (max == 0) return "none";
        return max == lat ? "latin" : max == ara ? "arabic" : max == cyr ? "cyrillic" : max == cjk ? "cjk" : "other";
    }

    /**
     * The features of a live: "c:" creator, "w:" up to 6 title/name words, "t:" TikTok's tag, "b:" band, "g:" ♀/♂ mark
     * ({@code mark}: Prefs FEMALE 1 / MALE 2 / 0), "s:" script, "p:" source, "h:" 4-hour slot of the day, and one cross
     * "tb:" tag × band. Pure.
     */
    static List<String> features(Room r, int mark, int hourOfDay) {
        List<String> f = new ArrayList<>(16);
        if (!r.user.isEmpty()) f.add("c:" + r.user.toLowerCase(Locale.ROOT));
        int k = 0;
        for (String word : Taste.wordsCached(r.title + " " + r.nick)) { if (k++ >= 6) break; f.add("w:" + word); }
        String b = band(r.viewers);
        f.add("b:" + b);
        if (!r.tag.isEmpty()) { f.add("t:" + r.tag); f.add("tb:" + r.tag + "|" + b); }
        int g = mark == 1 ? 2 : mark == 2 ? 1 : r.gender;            // Prefs.FEMALE = 1, MALE = 2; Room.gender 2 = female
        if (g == 2) f.add("g:f"); else if (g == 1) f.add("g:m");
        f.add("s:" + script(r.title + " " + r.nick));
        f.add("p:" + Events.srcOf(r.pick, r.follow));
        if (hourOfDay >= 0) f.add("h:" + hourOfDay / 4);
        return f;
    }

    /** A feature's weight slot (FNV-1a, folded). Pure. */
    static int idx(String feature) {
        int h = 0x811c9dc5;
        for (int i = 0; i < feature.length(); i++) { h ^= feature.charAt(i); h *= 0x01000193; }
        h ^= h >>> 16;
        return (h & 0x7fffffff) % DIM;
    }

    // ---------------------------------------------------------------- scoring and learning

    double score(List<String> feats) {
        double s = bias;
        for (String f : feats) s += w[idx(f)];
        return s;
    }

    static double sigmoid(double x) { return 1 / (1 + Math.exp(-Math.max(-30, Math.min(30, x)))); }

    /** One example: {@code good} or not, with an importance {@code weight} (a ⊘ counts more than a card passed over). */
    void learn(List<String> feats, boolean good, double weight) {
        if (feats == null || feats.isEmpty() || weight <= 0) return;
        double p = sigmoid(score(feats));
        double g = ((good ? 1 : 0) - p) * LR * Math.min(3, weight);
        for (String f : feats) {
            int i = idx(f);
            w[i] += (float) (g - L2 * w[i]);
            if (good && (f.startsWith("t:") || f.startsWith("w:"))) named.put(f, w[i]);
            else if (named.containsKey(f)) named.put(f, w[i]);
        }
        bias += (float) (g * 0.1);
        bias = Math.max(-4, Math.min(1, bias));
        examples++;
        while (named.size() > MAX_NAMED) named.remove(named.keySet().iterator().next());
    }

    /** Weights fade with a half-life of {@link #HALF_LIFE_DAYS} days ({@code day}: days since 1970). */
    void decay(long day) {
        if (decayedDay <= 0) { decayedDay = day; return; }
        long d = day - decayedDay;
        if (d <= 0) return;
        float f = (float) Math.pow(0.5, Math.min(365, d) / HALF_LIFE_DAYS);
        for (int i = 0; i < DIM; i++) w[i] *= f;
        for (Map.Entry<String, Float> e : named.entrySet()) e.setValue(e.getValue() * f);
        examples = (int) (examples * f);
        decayedDay = day;
    }

    boolean trained() { return examples >= MIN_EXAMPLES; }

    /** Day one: Tj's stated interests (GTA 6, cats, women, everyday streamers), which fade like everything else. */
    void seed() {
        String[][] s = {{"w:gta", "0.9"}, {"t:grand theft auto", "0.9"}, {"t:gta", "0.9"}, {"w:cat", "0.7"}, {"w:cats", "0.7"},
                {"w:kitten", "0.6"}, {"t:cats", "0.7"}, {"g:f", "0.4"}, {"b:20-100", "0.3"}, {"b:100-500", "0.3"}, {"b:2k+", "-0.2"}};
        for (String[] x : s) { w[idx(x[0])] += Float.parseFloat(x[1]); if (x[0].startsWith("t:") || x[0].startsWith("w:")) named.put(x[0], w[idx(x[0])]); }
    }

    /** What the old learning (Taste) knew: each creator's watched minutes and words, as a head start. */
    void seedFrom(Taste t) {
        if (t == null) return;
        t.each((user, seconds, words) -> {
            float c = (float) (0.3 * Math.min(3, seconds / 300.0));
            if (c <= 0) return;
            w[idx("c:" + user)] += c;
            for (String word : words) { w[idx("w:" + word)] += 0.08f; named.put("w:" + word, w[idx("w:" + word)]); }
        });
    }

    /** The {@code n} tags Tj watched well, best first ("" prefix dropped): extra search terms. */
    List<String> topTags(int n) { return topNamed("t:", n); }
    List<String> topWords(int n) { return topNamed("w:", n); }

    private List<String> topNamed(String prefix, int n) {
        List<Map.Entry<String, Float>> l = new ArrayList<>();
        for (Map.Entry<String, Float> e : named.entrySet()) if (e.getKey().startsWith(prefix) && e.getValue() > 0.05f) l.add(e);
        l.sort((a, b) -> Float.compare(b.getValue(), a.getValue()));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < l.size() && out.size() < n; i++) out.add(l.get(i).getKey().substring(prefix.length()));
        return out;
    }

    // ---------------------------------------------------------------- this half hour (N8: two speeds of taste)

    private final List<Object[]> recent = new ArrayList<>();     // {List<String> features, Long elapsedMs}
    static final long SESSION_MS = 30 * 60_000L;

    /** A good watch just now: the next cards lean toward it for about half an hour. */
    void recentGood(List<String> feats, long now) {
        recent.add(new Object[]{feats, now});
        while (recent.size() > 3) recent.remove(0);
    }

    /** The short-term part: shared features with the last good watches, fading over half an hour. */
    double sessionScore(List<String> feats, long now) {
        if (recent.isEmpty()) return 0;
        double s = 0;
        for (Object[] o : recent) {
            long age = now - (Long) o[1];
            if (age < 0 || age > SESSION_MS * 2) continue;
            @SuppressWarnings("unchecked") List<String> rf = (List<String>) o[0];
            int shared = 0;
            for (String f : feats) if (!f.startsWith("b:") && !f.startsWith("s:") && !f.startsWith("p:") && !f.startsWith("h:") && rf.contains(f)) shared++;
            s += shared * 0.3 * Math.exp(-age / (double) SESSION_MS);
        }
        return s;
    }

    // ---------------------------------------------------------------- ordering a list

    /** What the order needs of the caller: a live's ♀/♂ mark (0 none). */
    interface Marks { int of(Room r); }

    /**
     * Orders {@code l} by score, best first (stable: equal ones keep their order), then (S1 4.3) variety: no more than 3
     * in a row with the same tag; and exploration: every 10th place goes to a creator TikLive knows nothing about yet, the
     * same one all day (it never shuffles the grid on a redraw). {@code now}: elapsedRealtime for the half-hour part.
     */
    void sort(List<Room> l, Marks marks, int hourOfDay, long now, long day) {
        if (l.size() < 2) return;
        final IdentityHashMap<Room, Double> sc = new IdentityHashMap<>();
        final IdentityHashMap<Room, Boolean> unknown = new IdentityHashMap<>();
        for (Room r : l) {
            List<String> f = featuresCached(r, marks == null ? 0 : marks.of(r), hourOfDay);
            sc.put(r, score(f) + 0.5 * sessionScore(f, now));
            unknown.put(r, !r.user.isEmpty() && Math.abs(w[idx("c:" + r.user.toLowerCase(Locale.ROOT))]) < 0.01f);
        }
        Collections.sort(l, (a, b) -> Double.compare(sc.get(b), sc.get(a)));
        variety(l, 3);
        explore(l, unknown, day);
    }

    /** A grid redraw scores the same lives again: their features are kept (by everything they are made of), at most 3000. */
    private final LinkedHashMap<String, List<String>> featCache = new LinkedHashMap<String, List<String>>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<String>> e) { return size() > 3000; }
    };

    List<String> featuresCached(Room r, int mark, int hourOfDay) {
        String k = r.user + '\u0001' + r.title + '\u0001' + r.nick + '\u0001' + band(r.viewers) + '\u0001' + r.tag + '\u0001' + mark
                + '\u0001' + r.gender + '\u0001' + Events.srcOf(r.pick, r.follow) + '\u0001' + (hourOfDay / 4);
        List<String> f = featCache.get(k);
        if (f == null) { f = features(r, mark, hourOfDay); featCache.put(k, f); }
        return f;
    }

    /** At most {@code max} lives in a row with the same (non-empty) tag: the next one that differs moves up. Pure. */
    static void variety(List<Room> l, int max) {
        for (int i = max; i < l.size(); i++) {
            String t = l.get(i).tag;
            if (t.isEmpty()) continue;
            boolean run = true;
            for (int k = 1; k <= max; k++) if (!t.equals(l.get(i - k).tag)) { run = false; break; }
            if (!run) continue;
            for (int j = i + 1; j < l.size() && j <= i + 10; j++) {
                if (!t.equals(l.get(j).tag)) { l.add(i, l.remove(j)); break; }
            }
        }
    }

    /** Every 10th place (from the 10th) goes to the "unknown" creator among the next 30 with the day's lowest hash. */
    static void explore(List<Room> l, Map<Room, Boolean> unknown, long day) {
        for (int pos = 9; pos < l.size(); pos += 10) {
            int best = -1;
            long bestH = Long.MAX_VALUE;
            for (int j = pos; j < l.size() && j < pos + 30; j++) {
                Room r = l.get(j);
                if (!Boolean.TRUE.equals(unknown.get(r))) continue;
                long h = (r.user + "#" + day).hashCode() & 0xffffffffL;
                if (h < bestH) { bestH = h; best = j; }
            }
            if (best > pos) l.add(pos, l.remove(best));
        }
    }

    // ---------------------------------------------------------------- saving (sparse: only weights that matter)

    /** At most this many weights are saved / sent to the phone (the largest), so the text stays under ~12 KB. */
    static final int SAVE_MAX = 900;

    String save() {
        List<Integer> nz = new ArrayList<>();
        for (int i = 0; i < DIM; i++) if (Math.abs(w[i]) >= 0.002f) nz.add(i);
        if (nz.size() > SAVE_MAX) {
            nz.sort((a, b) -> Float.compare(Math.abs(w[b]), Math.abs(w[a])));
            nz = new ArrayList<>(nz.subList(0, SAVE_MAX));
            Collections.sort(nz);
        }
        StringBuilder b = new StringBuilder(nz.size() * 10 + 64);
        b.append("m1;").append(String.format(Locale.US, "%.3f", bias)).append(';').append(examples).append(';').append(decayedDay).append(';');
        for (int i = 0; i < nz.size(); i++) {
            if (i > 0) b.append(',');
            b.append(Integer.toString(nz.get(i), 36)).append(':').append(String.format(Locale.US, "%.3f", w[nz.get(i)]));
        }
        return b.toString();
    }

    /** The named features (tags and words), saved apart from the weights (the phone does not need them). */
    String saveNamed() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Float> e : named.entrySet()) {
            if (e.getKey().indexOf('\n') >= 0 || e.getKey().indexOf('\t') >= 0) continue;
            b.append(e.getKey()).append('\t').append(String.format(Locale.US, "%.3f", e.getValue())).append('\n');
        }
        return b.toString();
    }

    /** Reads {@link #save}; anything damaged gives an empty (seeded) model, never an error. */
    static Model parse(String raw, String namedRaw) {
        Model m = new Model();
        if (raw == null || !raw.startsWith("m1;")) { m.seed(); return m; }
        try {
            String[] f = raw.split(";", 5);
            if (f.length < 5) { m.seed(); return m; }
            m.bias = Math.max(-4, Math.min(1, Float.parseFloat(f[1])));
            m.examples = Math.max(0, Integer.parseInt(f[2]));
            m.decayedDay = Long.parseLong(f[3]);
            if (!f[4].isEmpty()) for (String p : f[4].split(",")) {
                int c = p.indexOf(':');
                if (c <= 0) continue;
                int i = Integer.parseInt(p.substring(0, c), 36);
                float v = Float.parseFloat(p.substring(c + 1));
                if (i >= 0 && i < DIM && !Float.isNaN(v) && Math.abs(v) < 50) m.w[i] = v;
            }
        } catch (Exception e) { Model fresh = new Model(); fresh.seed(); return fresh; }
        if (namedRaw != null) for (String line : namedRaw.split("\n")) {
            int t = line.indexOf('\t');
            if (t <= 0) continue;
            try { m.named.put(line.substring(0, t), Float.parseFloat(line.substring(t + 1))); } catch (Exception ignored) { }
            if (m.named.size() >= MAX_NAMED) break;
        }
        return m;
    }

    /** A short line for the log and Settings: examples, the liked tags and words. */
    String summary() {
        return examples + " examples; likes " + (topTags(4).isEmpty() ? "" : "tags " + topTags(4) + ", ") + "words " + topWords(6);
    }

    /** Pure helper for tests: a features map count (how many features of {@code l} the model has a weight for). */
    int known(List<String> feats) {
        int n = 0;
        for (String f : feats) if (w[idx(f)] != 0f) n++;
        return n;
    }

}
