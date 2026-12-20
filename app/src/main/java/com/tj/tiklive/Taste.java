package com.tj.tiklive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Round 12 F29 (wish 5): TikLive's own "For you" order, learned on the tablet only. TikTok's own recommendations for the
 * account are not reachable (the app's list is signed and bound to the device); this is the fallback the owner asked
 * for: lives of creators the owner watched most, and lives whose title or name shares words with them, come first.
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
            "going", "join", "talk", "music", "vibes", "good", "best", "time", "hello", "everyone", "guys", "more"));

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

    boolean isEmpty() { return map.isEmpty(); }
    int size() { return map.size(); }
    void clear() { map.clear(); }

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
        if (u.isEmpty() || seconds <= 0) return;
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

    private static String clean(String user) {
        if (user == null) return "";
        String u = user.trim().toLowerCase(Locale.ROOT);
        return u.indexOf('\t') >= 0 || u.indexOf('\n') >= 0 || u.indexOf(' ') >= 0 ? "" : u;
    }

    /** Words worth comparing: 4+ letters or digits, lower case, not in the stop list. */
    static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 4 && w.length() <= 30 && !STOP.contains(w) && !out.contains(w)) out.add(w);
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
        return out;
    }

    /** 3 per 5 watched minutes of this creator (at most 9), +2 when its title or name shares a word with {@code top}. */
    static int score(long watchedSeconds, String text, Set<String> top) {
        int s = 3 * (int) Math.min(3, watchedSeconds / 300);
        if (top != null && !top.isEmpty()) for (String w : words(text)) if (top.contains(w)) { s += 2; break; }
        return s;
    }

    /** Highest score first; a stable sort, so equal ones keep TikTok's own order. */
    void sort(List<Room> rooms, Set<String> top) {
        if (rooms.size() < 2) return;
        Map<Room, Integer> sc = new HashMap<>();
        for (Room r : rooms) sc.put(r, score(seconds(r.user), r.title + " " + r.nick, top));
        Collections.sort(rooms, (a, b) -> Integer.compare(sc.get(b), sc.get(a)));
    }
}
