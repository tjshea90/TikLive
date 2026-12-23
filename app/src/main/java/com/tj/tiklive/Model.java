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

    /**
     * Local days since 1970 (the decay's clock and exploration's "same all day") and the hour of the day now (local time).
     * Round 15 audit: the local day, so the explored cards do not change at 7 PM Eastern (the UTC midnight).
     */
    static long today() {
        long now = System.currentTimeMillis();
        return (now + java.util.TimeZone.getDefault().getOffset(now)) / 86_400_000L;
    }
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
            if (c < 0x250) { lat++; continue; }              // Latin letters need no block lookup (audit: most titles)
            Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
            if (b == Character.UnicodeBlock.ARABIC) ara++;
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
    static List<String> features(Room r, int mark, int hourOfDay) { return features(r, mark, hourOfDay, Events.srcOf(r.pick, r.follow)); }

    /** {@link #features} with the source the grid showed the live as ({@code src}: an Events.SRC_ value). Pure. */
    static List<String> features(Room r, int mark, int hourOfDay, int src) {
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
        f.add("p:" + src);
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

    /** Round 16 (F8 b): the same score from the slots worked out once (kept on the live with its features). */
    double score(int[] slots) {
        double s = bias;
        for (int i : slots) s += w[i];
        return s;
    }

    /**
     * Round 16 (F14, Tj: "the top viewed at the top"): how much a live's viewer count adds in the learned order: about +0.24
     * at 100 viewers, +0.48 at 10,000, 0 when unknown. Small beside a liked creator or word (weights of about 1).
     */
    static final double POP = 0.12;
    static double popularity(long viewers) { return viewers <= 0 ? 0 : POP * Math.log10(1 + viewers); }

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
        // Round 15 audit: only clear examples count toward "trained" (a good watch, a ⊘, a ★, a live left at once), so one
        // tap's weak skip-above examples no longer switch For you to this model's order.
        if (weight >= 1) examples++;
        trimNamed();
    }

    /** At most {@link #MAX_NAMED} named features: the least recently touched go (round 16 F4: also after seeding). */
    private void trimNamed() {
        while (named.size() > MAX_NAMED) named.remove(named.keySet().iterator().next());
    }

    /**
     * Round 16 (F10, W3: "learned from ... searches"): a typed search's words as a weak "liked" example. The weight is
     * below 1, so it never counts as an example (one search cannot switch For you to this model's order) and stays
     * weaker than a favorite. Returns the words taught.
     */
    List<String> teachWords(List<String> words, double weight) {
        List<String> feats = new ArrayList<>();
        for (String x : words) feats.add("w:" + x);
        if (feats.isEmpty()) return new ArrayList<>();
        learn(feats, true, Math.min(0.9, weight));
        List<String> out = new ArrayList<>(words);
        return out;
    }

    /**
     * Round 15 audit (S1's click model, Joachims): "the opened card is better than the one passed over above it". Only the
     * features the two do NOT share move, so a topic's own words (on every card of its grid) are never unlearned, and the
     * creator passed over loses a little only against the one chosen. Not counted as an example.
     */
    void learnPair(List<String> better, List<String> worse, double weight) {
        if (better == null || worse == null || better.isEmpty() || worse.isEmpty() || weight <= 0) return;
        java.util.HashSet<String> a = new java.util.HashSet<>(better), b = new java.util.HashSet<>(worse);
        double g = (1 - sigmoid(score(better) - score(worse))) * LR * Math.min(3, weight);
        for (String f : a) if (!b.contains(f)) { int i = idx(f); w[i] += (float) (g - L2 * w[i]); if (named.containsKey(f)) named.put(f, w[i]); }
        for (String f : b) if (!a.contains(f)) { int i = idx(f); w[i] += (float) (-g - L2 * w[i]); if (named.containsKey(f)) named.put(f, w[i]); }
    }

    /** "Clear what TikLive learned": back to day one in place (every holder of this object sees the change). */
    void clear() {
        java.util.Arrays.fill(w, 0f);
        bias = -1.4f;
        examples = 0;
        decayedDay = 0;
        named.clear();
        recent.clear();
        seed();
    }

    /** Weights fade with a half-life of {@link #HALF_LIFE_DAYS} days ({@code day}: days since 1970). */
    void decay(long day) {
        if (decayedDay <= 0) { decayedDay = day; return; }
        long d = day - decayedDay;
        if (d <= 0) return;
        float f = (float) Math.pow(0.5, Math.min(365, d) / HALF_LIFE_DAYS);
        for (int i = 0; i < DIM; i++) w[i] *= f;
        for (Map.Entry<String, Float> e : named.entrySet()) e.setValue(e.getValue() * f);
        // Second review (logic L2): (int) truncation lost one example a day (6 went to 3 in three days) and rounding would
        // never decay a small count; round up with the chance of the fraction (a hash of the day: same result every time),
        // so the count halves every half-life on average.
        double x = examples * (double) f;
        int base = (int) Math.floor(x);
        long z = day * 0x9E3779B97F4A7C15L + examples;            // SplitMix64 finalizer: nearby days give unrelated draws
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z ^= z >>> 31;
        examples = base + (((z >>> 11) * 0x1.0p-53) < x - base ? 1 : 0);
        decayedDay = day;
    }

    boolean trained() { return examples >= MIN_EXAMPLES; }

    /** Day one: Tj's stated interests (GTA 6, cats, women, everyday streamers), which fade like everything else. */
    void seed() {
        String[][] s = {{"w:gta", "0.9"}, {"t:grand theft auto", "0.9"}, {"t:gta", "0.9"}, {"w:cat", "0.7"}, {"w:cats", "0.7"},
                {"w:kitten", "0.6"}, {"t:cats", "0.7"}, {"g:f", "0.4"}, {"b:20-100", "0.3"}, {"b:100-500", "0.3"}};
        // Round 16 (F14): the old {"b:2k+", -0.2} is gone: it pushed the most-watched lives down, against "top viewed at the top".
        for (String[] x : s) { w[idx(x[0])] += Float.parseFloat(x[1]); if (x[0].startsWith("t:") || x[0].startsWith("w:")) named.put(x[0], w[idx(x[0])]); }
        trimNamed();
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
        trimNamed();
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
    double sessionScore(List<String> feats, long now) { return sessionScore(feats, sessionMap(now)); }

    /**
     * Round 15 audit: the half-hour part as one map per sort (feature -> its lean now), so each card costs a few lookups
     * instead of comparing lists (it was most of the sort's time). Null when nothing was watched well lately.
     */
    java.util.HashMap<String, Double> sessionMap(long now) {
        if (recent.isEmpty()) return null;
        java.util.HashMap<String, Double> m = null;
        for (Object[] o : recent) {
            long age = now - (Long) o[1];
            if (age < 0 || age > SESSION_MS * 2) continue;
            double v = 0.3 * Math.exp(-age / (double) SESSION_MS);
            @SuppressWarnings("unchecked") List<String> rf = (List<String>) o[0];
            for (String f : new java.util.HashSet<>(rf)) {
                if (f.startsWith("b:") || f.startsWith("s:") || f.startsWith("p:") || f.startsWith("h:")) continue;
                if (m == null) m = new java.util.HashMap<>();
                Double d = m.get(f);
                m.put(f, d == null ? v : d + v);
            }
        }
        return m;
    }

    static double sessionScore(List<String> feats, Map<String, Double> m) {
        if (m == null) return 0;
        double s = 0;
        for (String f : feats) { Double d = m.get(f); if (d != null) s += d; }
        return s;
    }

    // ---------------------------------------------------------------- ordering a list

    /** What the order needs of the caller: a live's ♀/♂ mark (0 none), and the source it is shown as (round 15 audit). */
    interface Marks {
        int of(Room r);
        default int src(Room r) { return Events.srcOf(r.pick, r.follow); }
    }

    /**
     * Orders {@code l} by score, best first (stable: equal ones keep their order), then (S1 4.3) variety: no more than 3
     * in a row with the same tag; and exploration: every 10th place goes to a creator TikLive knows nothing about yet, the
     * same one all day (it never shuffles the grid on a redraw). {@code now}: elapsedRealtime for the half-hour part.
     */
    void sort(List<Room> l, Marks marks, int hourOfDay, long now, long day) {
        if (l.size() < 2) return;
        final IdentityHashMap<Room, Double> sc = new IdentityHashMap<>(l.size());
        final IdentityHashMap<Room, Boolean> unknown = new IdentityHashMap<>(l.size());
        java.util.HashMap<String, Double> sm = sessionMap(now);
        for (Room r : l) {
            Room.Feats fc = featsCached(r, marks == null ? 0 : marks.of(r), hourOfDay, marks == null ? Events.srcOf(r.pick, r.follow) : marks.src(r));
            List<String> f = fc.list;
            sc.put(r, score(fc.idx) + 0.5 * sessionScore(f, sm) + popularity(r.viewers));
            // The creator feature is the first one ("c:..."), so no second lower-case string per card.
            unknown.put(r, !r.user.isEmpty() && !f.isEmpty() && f.get(0).startsWith("c:") && Math.abs(w[fc.idx[0]]) < 0.01f);
        }
        Collections.sort(l, (a, b) -> Double.compare(sc.get(b), sc.get(a)));
        variety(l, 3);
        explore(l, unknown, day);
    }

    /**
     * A grid redraw scores the same lives again: their features are kept ON the live (round 15 audit: no shared cache, so
     * nothing is held after the grid lets the lives go, and no key strings are built). Rebuilt when what they are made of
     * changed. A race between two threads only builds the same list twice.
     */
    static List<String> featuresCached(Room r, int mark, int hourOfDay, int src) { return featsCached(r, mark, hourOfDay, src).list; }

    /** Round 22 (F7): what the cached features are made of, as Objects.hash gives it but without its array per live and sort. */
    static int featsKey(Room r, int mark, int hourOfDay, int src) {
        int k = 31 + java.util.Objects.hashCode(r.user);
        k = 31 * k + java.util.Objects.hashCode(r.title);
        k = 31 * k + java.util.Objects.hashCode(r.nick);
        k = 31 * k + java.util.Objects.hashCode(band(r.viewers));
        k = 31 * k + java.util.Objects.hashCode(r.tag);
        k = 31 * k + mark;
        k = 31 * k + r.gender;
        k = 31 * k + src;
        return 31 * k + (hourOfDay < 0 ? -1 : hourOfDay / 4);
    }

    /** Round 16 (F8 b): the cached features with their weight slots (hashed once, not on every sort). */
    static Room.Feats featsCached(Room r, int mark, int hourOfDay, int src) {
        int k = featsKey(r, mark, hourOfDay, src);
        Room.Feats c = r.feats;
        if (c != null && c.key == k) return c;
        List<String> f = features(r, mark, hourOfDay, src);
        int[] slots = new int[f.size()];
        for (int i = 0; i < slots.length; i++) slots[i] = idx(f.get(i));
        c = new Room.Feats(k, f, slots);
        r.feats = c;
        return c;
    }

    /**
     * Round 16 (F8 a): the day's exploration rank of a creator without building a string per card. The day is mixed in
     * through a SplitMix64 finaliser, so a different creator can win each day (a plain hash ^ day would not). Pure.
     */
    static long exploreHash(String user, long day) {
        long z = user.hashCode() * 0x9E3779B97F4A7C15L + day * 0xBF58476D1CE4E5B9L;
        z ^= z >>> 31;
        z *= 0x94D049BB133111EBL;
        z ^= z >>> 29;
        return z & 0xffffffffL;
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
                long h = exploreHash(r.user, day);
                if (h < bestH) { bestH = h; best = j; }
            }
            if (best > pos) l.add(pos, l.remove(best));
        }
    }

    // ---------------------------------------------------------------- saving (sparse: only weights that matter)

    /** At most this many weights are saved / sent to the phone (the largest), so the text stays under ~12 KB. */
    static final int SAVE_MAX = 900;

    /** For the phone (/taste, its 14,000-byte cap): the {@link #SAVE_MAX} largest weights. */
    String save() { return save(SAVE_MAX); }

    /**
     * Round 16 (F4): {@code max} weights at most; the tablet keeps its own copy whole ({@code save(DIM)}, at most ~37 KB),
     * so the smaller learned weights are no longer lost at every save.
     */
    String save(int max) {
        List<Integer> nz = new ArrayList<>();
        for (int i = 0; i < DIM; i++) if (Math.abs(w[i]) >= 0.002f) nz.add(i);
        if (nz.size() > max) {
            nz.sort((a, b) -> Float.compare(Math.abs(w[b]), Math.abs(w[a])));
            nz = new ArrayList<>(nz.subList(0, max));
            Collections.sort(nz);
        }
        StringBuilder b = new StringBuilder(nz.size() * 10 + 64);
        b.append("m1;");
        fmt3(b, bias);
        b.append(';').append(examples).append(';').append(decayedDay).append(';');
        for (int i = 0; i < nz.size(); i++) {
            if (i > 0) b.append(',');
            b.append(Integer.toString(nz.get(i), 36)).append(':');
            fmt3(b, w[nz.get(i)]);
        }
        return b.toString();
    }

    /** {@code %.3f} without String.format (round 15 audit: ~1200 of those per save on the main thread). Pure. */
    static void fmt3(StringBuilder b, float v) {
        if (!Float.isFinite(v)) { b.append('0'); return; }
        long m = Math.round(v * 1000.0);
        if (m < 0) { b.append('-'); m = -m; }
        b.append(m / 1000).append('.');
        long f = m % 1000;
        if (f < 100) b.append('0');
        if (f < 10) b.append('0');
        b.append(f);
    }

    /** The named features (tags and words), saved apart from the weights (the phone does not need them). */
    String saveNamed() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Float> e : named.entrySet()) {
            if (e.getKey().indexOf('\n') >= 0 || e.getKey().indexOf('\t') >= 0) continue;
            b.append(e.getKey()).append('\t');
            fmt3(b, e.getValue());
            b.append('\n');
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
            float bias = Float.parseFloat(f[1]);
            if (!Float.isFinite(bias)) { m.seed(); return m; }           // round 15 audit: a NaN bias made every score NaN
            m.bias = Math.max(-4, Math.min(1, bias));
            m.examples = Math.max(0, Math.min(1_000_000, Integer.parseInt(f[2])));
            long day = Long.parseLong(f[3]);
            m.decayedDay = day >= 0 && day < 200_000 ? day : 0;
            if (!f[4].isEmpty()) for (String p : f[4].split(",")) {
                int c = p.indexOf(':');
                if (c <= 0) continue;
                int i = Integer.parseInt(p.substring(0, c), 36);
                float v = Float.parseFloat(p.substring(c + 1));
                if (i >= 0 && i < DIM && !Float.isNaN(v) && Math.abs(v) < 50) m.w[i] = v;
            }
        } catch (Exception e) { Model fresh = new Model(); fresh.seed(); return fresh; }
        if (namedRaw != null) {
            // Round 16 (F4): saveNamed writes the least recently touched first, so the NEWEST are the last lines: keep those.
            String[] lines = namedRaw.split("\n");
            for (int i = Math.max(0, lines.length - MAX_NAMED); i < lines.length; i++) {
                String line = lines[i];
                int t = line.indexOf('\t');
                if (t <= 0) continue;
                try { float v = Float.parseFloat(line.substring(t + 1)); if (Float.isFinite(v)) m.named.put(line.substring(0, t), v); } catch (Exception ignored) { }
            }
            m.trimNamed();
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
