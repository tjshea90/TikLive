package com.tj.tiklive;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Browse topics. "all" is TikTok's LIVE feed as before; every other topic is a list of TikTok LIVE searches that
 * the phone works through one after another and merges into one pool, because one search gives only a few dozen
 * lives. The words are public keyword searches on tiktok.com/search/live; nothing here signs in.
 */
final class Topics {
    private Topics() {}

    static final String ALL = "all";
    /**
     * Round 10: the lives of accounts the owner follows on TikTok (as the phone's signed-in page shows them) and their
     * favorites that are live. Not a search: the phone answers it from /following, so it has no words.
     */
    static final String FOLLOWING = "following";
    /** Round 16 (F15, W6: "a lot of women live streams"): the ♀ Women topic (a search like the others; hides nothing elsewhere). */
    static final String WOMEN = "women";
    static final String[] IDS = {ALL, WOMEN, "gta", "cats", "chat", "gaming", "music", "dance", "sports", "asmr", "cooking", "pets", "fitness"};
    /** Topics the owner typed: id "w:" + the words (letters, digits and spaces, at most 30). */
    static final String CUSTOM = "w:";
    static final int MAX_CUSTOM = 4;

    static String label(String id) {
        switch (id) {
            case WOMEN: return "♀ Women";
            case "gta": return "GTA 6";
            case "cats": return "Cats";
            case "chat": return "Just chatting";
            case "gaming": return "Gaming";
            case "music": return "Music";
            case "dance": return "Dance";
            case "sports": return "Sports";
            case "asmr": return "ASMR";
            case "cooking": return "Cooking";
            case "pets": return "Pets";
            case "fitness": return "Fitness";
            case FOLLOWING: return "Following";
            default:
                if (Reco.isPicks(id)) return "Picked for you";
                if (isCustom(id)) {
                    String w = id.substring(CUSTOM.length());
                    return Character.toUpperCase(w.charAt(0)) + w.substring(1);
                }
                return "All";
        }
    }

    static boolean known(String id) {
        if (id == null) return false;
        if (FOLLOWING.equals(id)) return true;
        if (Reco.isPicks(id)) return true;          // round 13: the backup's searches
        for (String s : IDS) if (s.equals(id)) return true;
        return isCustom(id);
    }

    /** A typed topic: "w:" and 1 to 30 lower-case letters, digits or single spaces (safe to put in an address). */
    static boolean isCustom(String id) {
        return id != null && id.matches("w:[a-z0-9]([a-z0-9 ]{0,28}[a-z0-9])?") && !id.contains("  ");
    }

    /** Turns what the owner typed into a topic id, or null when nothing usable is left. */
    static String customId(String typed) {
        if (typed == null) return null;
        String w = typed.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd} ]", " ").replaceAll("\\s+", " ").trim();
        w = w.replaceAll("[^a-z0-9 ]", "").replaceAll(" +", " ").trim();     // only plain letters and digits go in the id
        if (w.length() > 30) w = w.substring(0, 30).trim();
        String id = CUSTOM + w;
        return isCustom(id) ? id : null;
    }

    private static final java.util.Map<String, List<String>> NEEDLES = new java.util.HashMap<>();

    private static String norm(String t) {
        StringBuilder b = new StringBuilder(" ");
        boolean gap = true;
        for (int i = 0; i < t.length(); i++) {
            char c = Character.toLowerCase(t.charAt(i));
            if (Character.isLetterOrDigit(c)) { b.append(c); gap = false; }
            else if (!gap) { b.append(' '); gap = true; }
        }
        if (!gap) b.append(' ');
        return b.toString();
    }

    /**
     * Whether a live's title or name says it is about this topic: a whole-word match of one of the topic's words
     * ("cat" matches "My cat Luna", not "location"). Used when TikTok's search gives nothing.
     */
    static boolean matches(String id, String text) {
        if (text == null || text.isEmpty() || ALL.equals(id)) return false;
        return matchesNorm(id, norm(text), text.toLowerCase(java.util.Locale.ROOT));
    }

    /** The same test with the text already normalised ({@link #normText}) and lower-cased (a Room caches both). */
    static boolean matchesNorm(String id, String hay, String raw) {
        if (ALL.equals(id) || hay == null) return false;
        List<String> needles, tags, emo;
        synchronized (NEEDLES) {
            needles = NEEDLES.get(id);
            tags = TAGS.get(id);
            emo = EMO.get(id);
            if (needles == null) {
                needles = new ArrayList<>();
                tags = new ArrayList<>();
                for (String w : words(id)) {
                    String n = norm(w);
                    if (n.trim().length() > 0) needles.add(n);
                    // "#cat", "#cats", "#catsoftiktok": a hashtag of a one-word topic word (see tagMatches).
                    String t = w.trim();
                    if (t.length() >= 3 && t.indexOf(' ') < 0 && t.matches("[a-z0-9]+")) tags.add("#" + t);
                }
                emo = emojis(id);                              // 🐱 in a title says "cats" as well as a word does
                NEEDLES.put(id, needles);
                TAGS.put(id, tags);
                EMO.put(id, emo);
            }
        }
        for (String n : needles) if (hay.contains(n)) return true;
        if (raw != null) {
            for (String t : tags) if (tagMatches(raw, t)) return true;
            for (String e : emo) if (raw.contains(e)) return true;
        }
        return false;
    }

    private static final java.util.Map<String, List<String>> TAGS = new java.util.HashMap<>();
    private static final java.util.Map<String, List<String>> EMO = new java.util.HashMap<>();
    /** What may follow a topic word inside one hashtag and still mean the topic ("#catsoftiktok", not "#catering"). */
    private static final java.util.Set<String> TAG_ENDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "s", "softiktok", "oftiktok", "tok", "lover", "lovers", "life", "mom", "dad", "live", "stream", "time"));

    /** Whether {@code raw} has the hashtag {@code tag} ("#cat") whole, or followed only by one of {@link #TAG_ENDS}. */
    static boolean tagMatches(String raw, String tag) {
        int from = 0;
        while (true) {
            int i = raw.indexOf(tag, from);
            if (i < 0) return false;
            int j = i + tag.length();
            int k = j;
            while (k < raw.length() && Character.isLetterOrDigit(raw.charAt(k))) k++;
            if (k == j || TAG_ENDS.contains(raw.substring(j, k))) return true;
            from = j;
        }
    }

    /** The text as {@link #matchesNorm} wants it (lower case, words between single spaces). */
    static String normText(String t) { return t == null ? " " : norm(t); }

    /** Emoji that say a live is about a topic (matched as they are, in the raw title). */
    static List<String> emojis(String id) {
        String[] e;
        switch (id) {
            case "cats": e = new String[]{"🐱", "🐈", "😺", "😸", "😻", "😽"}; break;     // 🐾 is any pet (Pets keeps it)
            case WOMEN: e = new String[]{"💅", "👸", "💄", "👗", "🎀", "👩", "👠", "🙋‍♀", "💁‍♀", "🧚‍♀", "♀"}; break;
            case "gaming": e = new String[]{"🎮", "🕹"}; break;
            case "music": e = new String[]{"🎵", "🎶", "🎤", "🎸", "🎹", "🎧", "🎻", "🥁"}; break;
            case "dance": e = new String[]{"💃", "🕺"}; break;
            case "chat": e = new String[]{"💬", "☕"}; break;
            case "sports": e = new String[]{"⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏒", "🥊"}; break;
            case "asmr": e = new String[]{"🎧", "👂"}; break;
            case "cooking": e = new String[]{"🍳", "👩‍🍳", "👨‍🍳", "🍕", "🍰", "🥘", "🍜"}; break;
            case "pets": e = new String[]{"🐶", "🐕", "🐱", "🐈", "🐾", "🐰", "🐹", "🦜", "🐠"}; break;
            case "fitness": e = new String[]{"💪", "🏋", "🧘", "🏃"}; break;
            default: return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        Collections.addAll(out, e);
        return out;
    }

    /** The search words for a topic, most specific first (empty for "all" or an unknown topic). */
    static List<String> words(String id) {
        String[] w;
        switch (id) {
            case WOMEN:
                // Round 23: adults only: "girls" and "girl live" are gone. Round 25: updated to Tj's preferences.
                w = new String[]{"women", "ladies", "beautiful", "makeup", "get ready with me", "grwm", "fit check", "lady", "female", "ootd"};
                break;
            case "gta":
                w = new String[]{"gta 6", "gta vi", "gta 6 online", "gta 6 gameplay", "gta rp", "gta 6 live",
                        "grand theft auto", "gta"};
                break;
            case "cats":
                w = new String[]{"cats", "cat", "kitten", "kittens", "cat live", "my cat", "cat cam", "rescue cats",
                        "cute cats", "cat cafe"};
                break;
            case "chat":
                w = new String[]{"chatting", "just chatting", "come chat", "late night chat", "chill stream",
                        "get ready with me", "grwm", "q&a", "talk with me", "bored", "lets talk", "storytime"};
                break;
            case "gaming":
                w = new String[]{"gaming", "gamer", "minecraft", "fortnite", "roblox", "valorant", "call of duty", "cod",
                        "gta", "fifa", "ps5", "xbox", "gameplay"};
                break;
            case "music":
                w = new String[]{"music", "singing", "song", "songs", "guitar", "piano", "karaoke", "dj", "rap", "covers"};
                break;
            case "dance":
                w = new String[]{"dance", "dancing", "choreo", "tiktok dance", "salsa", "twerk"};
                break;
            case "sports":
                w = new String[]{"sports", "football", "soccer", "basketball", "nba", "nfl", "boxing", "ufc", "golf",
                        "tennis", "watch party"};
                break;
            case "asmr":
                w = new String[]{"asmr", "asmr live", "whisper", "tapping", "mouth sounds", "relaxing", "asmr sleep"};
                break;
            case "cooking":
                w = new String[]{"cooking", "cook with me", "baking", "recipe", "kitchen", "mukbang", "food"};
                break;
            case "pets":
                w = new String[]{"pets", "dog", "dogs", "puppy", "puppies", "cats", "kitten", "parrot", "bunny", "pet live"};
                break;
            case "fitness":
                w = new String[]{"fitness", "workout", "gym", "yoga", "pilates", "training", "workout with me", "running"};
                break;
            default:
                if (isCustom(id)) return new ArrayList<>(Collections.singletonList(id.substring(CUSTOM.length())));
                if (Reco.isPicks(id)) return Reco.pickWords(id);
                return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        Collections.addAll(out, w);
        return out;
    }

    /** The pages the phone opens for a topic: one TikTok LIVE search page per word. */
    static List<String> sources(String id) {
        List<String> out = new ArrayList<>();
        for (String word : words(id)) out.add(searchUrl(word));
        return out;
    }

    static String searchUrl(String q) {
        String e;
        try { e = URLEncoder.encode(q, "UTF-8"); } catch (Exception ex) { e = q; }
        return "https://www.tiktok.com/search/live?q=" + e;
    }
}
