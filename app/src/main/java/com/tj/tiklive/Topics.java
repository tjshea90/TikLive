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
    static final String[] IDS = {ALL, "gta", "cats", "chat"};

    static String label(String id) {
        switch (id) {
            case "gta": return "GTA 6";
            case "cats": return "Cats";
            case "chat": return "Just chatting";
            default: return "All";
        }
    }

    static boolean known(String id) {
        for (String s : IDS) if (s.equals(id)) return true;
        return false;
    }

    /** The search words for a topic, most specific first (empty for "all" or an unknown topic). */
    static List<String> words(String id) {
        String[] w;
        switch (id) {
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
                        "get ready with me", "grwm", "makeup", "outfit", "q&a", "cooking", "fitness", "singing",
                        "dance", "talk with me", "bored"};
                break;
            default:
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
