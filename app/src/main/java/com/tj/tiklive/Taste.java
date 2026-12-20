package com.tj.tiklive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Round 12 F29 (wish 5): TikLive's own "For you" order, learned on the tablet only. Round 13: it is only the BACKUP,
 * used when Tj's TikTok account can't drive Browse (not signed in, sign-in expired, a check, an empty feed); signed in,
 * TikTok's own order and the account's picks lead. It is the fallback the owner asked for: lives of creators the owner watched most, and lives whose title or name shares words with them, come first.
 * It learns watch seconds per creator (counted only while a live plays) and up to 3 words of that live, after 20 s on it.
 * At most {@link #MAX} creators (about 20 KB in Prefs), written once per stop / at most once per 5 minutes. Pure: no
 * Android, so it is unit-tested. Not thread-safe (main thread only).
 */
final class Taste {
    static final int MAX = 200;
    /** Seconds on one live before its words are learned (skimming past a live teaches nothing). */
    static final int WORDS_AFTER_S = 20;

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
            "live", "lives", "tiktok", "with", "from", "this", "that", "your", "have", "just", "come", "here", "what",
            "when", "chat", "chatting", "please", "follow", "like", "love", "stream", "streaming", "today", "night",
            "going", "join", "talk", "vibes", "good", "best", "time", "hello", "everyone", "guys", "more"));

    /**
     * Round 14 F26: short words that do name a kind of live (a game, a sport, a pet...). Every other word under 4 letters
     * stays out ("the", "and", "hi"): a broad 3-letter rule would only add noise. ("music" left the stop list.)
     */
    private static final Set<String> SHORT_OK = new HashSet<>(Arrays.asList(
            "gta", "cod", "nba", "nfl", "ufc", "wwe", "mma", "rap", "gym", "diy", "cat", "dog", "pet", "art", "car",
            "edm", "rpg", "fps", "dnd"));

    /** Round 14 F28: words of the lives Tj said "Not interested" in (at most {@link #NO_MAX}); each costs 3 points. */
    static final int NO_MAX = 100;
    private final LinkedHashSet<String> no = new LinkedHashSet<>();

    private static final class Entry {
        long seconds;
        final LinkedHashMap<String, Boolean> words = new LinkedHashMap<>();
    }

    private final LinkedHashMap<String, Entry> map = new LinkedHashMap<>();     // least recently watched first

    /** Reads what {@link #save} wrote; a damaged line is skipped, never an error. */
    static Taste parse(String raw) {
        Taste t = new Taste();
        if (raw == null || raw.isEmpty()) return t;
        for (String line : raw.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length < 2 || f[0].isEmpty()) continue;
            long s;
            try { s = Long.parseLong(f[1]); } catch (NumberFormatException e) { continue; }
            if (s <= 0) continue;
            Entry e = new Entry();
            e.seconds = Math.min(s, 10_000_000L);
            if (f.length > 2) for (String w : f[2].split(" ")) if (!w.isEmpty() && e.words.size() < 3) e.words.put(w, true);
            t.map.put(f[0], e);
            if (t.map.size() >= MAX) break;
        }
        return t;
    }

    String save() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Entry> m : map.entrySet()) {
            if (b.length() > 0) b.append('\n');
            b.append(m.getKey()).append('\t').append(m.getValue().seconds).append('\t').append(String.join(" ", m.getValue().words.keySet()));
        }
        return b.toString();
    }

    boolean isEmpty() { return map.isEmpty() && no.isEmpty(); }
    int size() { return map.size(); }
    void clear() { map.clear(); no.clear(); }

    /** Round 14 F28: "Not interested": up to 3 words of this live count against lives that share them. */
    void dislike(String user, String text) {
        int k = 0;
        for (String w : words(text)) {
            if (k++ >= 3) break;
            no.remove(w);
            no.add(w);
        }
        while (no.size() > NO_MAX) no.remove(no.iterator().next());
        // A creator Tj is not interested in teaches nothing more (their seconds go).
        String u = clean(user);
        if (!u.isEmpty()) map.remove(u);
    }

    int dislikedCount() { return no.size(); }

    /** Round 14 F28: the disliked words, saved apart (Prefs.tasteNo) so the taste lines keep their format. */
    String saveNo() { return String.join(" ", no); }

    void parseNo(String raw) {
        no.clear();
        if (raw == null) return;
        for (String w : raw.split(" ")) if (!w.isEmpty() && no.size() < NO_MAX) no.add(w);
    }

    /** Round 14 F28: 3 points off for each disliked word in this live's title or name (at most 2 words). */
    int penalty(String text) {
        if (no.isEmpty()) return 0;
        int k = 0;
        for (String w : wordsCached(text)) if (no.contains(w) && ++k >= 2) break;
        return 3 * k;
    }

    /** Round 15: each creator's seconds and words (the new model's head start). */
    interface Each { void take(String user, long seconds, java.util.Set<String> words); }
    void each(Each e) { for (Map.Entry<String, Entry> m : map.entrySet()) e.take(m.getKey(), m.getValue().seconds, m.getValue().words.keySet()); }

    long seconds(String user) {
        Entry e = user == null ? null : map.get(user.toLowerCase(Locale.ROOT));
        return e == null ? 0 : e.seconds;
    }

    /**
     * {@code seconds} watched of {@code user}'s live; {@code text} (its title and display name) gives up to 3 words when
     * this one live was watched at least {@link #WORDS_AFTER_S} s. The creator becomes the most recent; the least recent
     * goes past {@link #MAX}.
     */
    void add(String user, long seconds, long thisLiveSeconds, String text) {
        String u = clean(user);
        if (u.isEmpty() || seconds < 0) return;
        if (seconds == 0 && !map.containsKey(u)) return;         // words alone never start an entry (it needs seconds)
        Entry e = map.remove(u);
        if (e == null) e = new Entry();
        e.seconds = Math.min(10_000_000L, e.seconds + seconds);
        if (thisLiveSeconds >= WORDS_AFTER_S) {
            for (String w : words(text)) {
                e.words.remove(w);
                e.words.put(w, true);                 // newest last
                while (e.words.size() > 3) e.words.remove(e.words.keySet().iterator().next());
            }
        }
        map.put(u, e);
        while (map.size() > MAX) map.remove(map.keySet().iterator().next());
    }

    /** Round 13: what one favorite counts for: as much as 5 watched minutes (one step of {@link #score}). */
    static final int FAVORITE_S = 300;

    /**
     * Round 13 (Tj: learn from "the accounts I add to favorites"): a creator added to the favorites counts as at least
     * {@link #FAVORITE_S} watched seconds, and the words of their live (when known) are learned at once.
     */
    void favorite(String user, String text) {
        long have = seconds(user);
        add(user, Math.max(0, FAVORITE_S - have), WORDS_AFTER_S, text);     // 0: already counted, words only
    }

    /** Round 13: a creator TikLive already knows: the words of this live are learned too (no seconds added). */
    void learnWords(String user, String text) {
        if (seconds(user) > 0) add(user, 0, WORDS_AFTER_S, text);       // never starts an entry (favorite() does that)
    }

    /**
     * Round 13: the backup's search words, best first: each word weighs the watched seconds of the creators it came from;
     * {@code extra} texts (the live favorites' titles) come after them. At most {@code n}.
     */
    List<String> searchWords(int n, Collection<String> extra) {
        Map<String, Long> w = new HashMap<>();
        for (Map.Entry<String, Entry> m : map.entrySet()) {
            for (String word : m.getValue().words.keySet()) w.merge(word, m.getValue().seconds, Long::sum);
        }
        List<Map.Entry<String, Long>> l = new ArrayList<>(w.entrySet());
        Collections.sort(l, (a, b) -> b.getValue() != a.getValue().longValue() ? Long.compare(b.getValue(), a.getValue()) : a.getKey().compareTo(b.getKey()));
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Long> e : l) { if (out.size() >= n) break; if (!no.contains(e.getKey())) out.add(e.getKey()); }
        if (extra != null) for (String t : extra) for (String word : words(t)) { if (out.size() >= n) break; if (!out.contains(word) && !no.contains(word)) out.add(word); }
        return out;
    }

    private static String clean(String user) {
        if (user == null) return "";
        String u = user.trim().toLowerCase(Locale.ROOT);
        return u.indexOf('\t') >= 0 || u.indexOf('\n') >= 0 || u.indexOf(' ') >= 0 ? "" : u;
    }

    /** Round 14 F17: compiled once (String.split compiled this pattern again for every title on every rebuild). */
    private static final java.util.regex.Pattern SPLIT = java.util.regex.Pattern.compile("[^\\p{L}\\p{N}]+");

    /**
     * Round 14 F17: the words of the titles seen lately, so a rebuild (every merge of a page, every filter tap) does not
     * split every title again. Locked (round 15: the phone sorts on two threads); at most {@link #WORDS_KEPT} texts.
     */
    private static final int WORDS_KEPT = 600;
    private static final LinkedHashMap<String, List<String>> WORDS_CACHE = new LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<String>> e) { return size() > WORDS_KEPT; }
    };

    /** {@link #words}, remembered for the titles seen lately (the list returned must not be changed). */
    static List<String> wordsCached(String text) {
        if (text == null) return Collections.emptyList();
        // Round 15 audit: the phone now reaches this from two request threads (the For-you sort and the /picks catalog
        // scorer), and an access-ordered LinkedHashMap breaks under parallel use. The lock is uncontended on the tablet.
        synchronized (WORDS_CACHE) {
            List<String> w = WORDS_CACHE.get(text);
            if (w == null) { w = Collections.unmodifiableList(words(text)); WORDS_CACHE.put(text, w); }
            return w;
        }
    }

    /** Words worth comparing: 4+ letters or digits, lower case, not in the stop list (and a few short ones, round 14 F26). */
    static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String w : SPLIT.split(text.toLowerCase(Locale.ROOT))) {
            boolean ok = w.length() >= 4 ? w.length() <= 30 && !STOP.contains(w) : SHORT_OK.contains(w);
            if (ok && !out.contains(w)) out.add(w);
        }
        return out;
    }

    /** The words of the {@code n} most-watched creators, plus {@code extra} texts (the live favorites' titles). */
    Set<String> topWords(int n, Collection<String> extra) {
        List<Map.Entry<String, Entry>> l = new ArrayList<>(map.entrySet());
        Collections.sort(l, (a, b) -> Long.compare(b.getValue().seconds, a.getValue().seconds));
        Set<String> out = new HashSet<>();
        for (int i = 0; i < l.size() && i < n; i++) out.addAll(l.get(i).getValue().words.keySet());
        if (extra != null) for (String t : extra) out.addAll(words(t));
        out.removeAll(no);                      // round 14 F28
        return out;
    }

    /** 3 per 5 watched minutes of this creator (at most 9), +2 when its title or name shares a word with {@code top}. */
    static int score(long watchedSeconds, String text, Set<String> top) {
        int s = 3 * (int) Math.min(3, watchedSeconds / 300);
        if (top != null && !top.isEmpty()) for (String w : wordsCached(text)) if (top.contains(w)) { s += 2; break; }
        return s;
    }

    /** Highest score first; a stable sort, so equal ones keep TikTok's own order. */
    void sort(List<Room> rooms, Set<String> top) {
        if (rooms.size() < 2) return;
        Map<Room, Integer> sc = new HashMap<>();
        for (Room r : rooms) { String t = r.title + " " + r.nick; sc.put(r, score(seconds(r.user), t, top) - penalty(t)); }
        Collections.sort(rooms, (a, b) -> Integer.compare(sc.get(b), sc.get(a)));
    }
}
