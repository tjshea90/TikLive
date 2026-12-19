package com.tj.tiklive;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.List;

public final class Prefs {
    public static final String MODE_PHONE = "phone";
    public static final String MODE_TABLET = "tablet";

    private final SharedPreferences p;

    public Prefs(Context c) { p = c.getApplicationContext().getSharedPreferences("tiklive", Context.MODE_PRIVATE); }

    public String mode() { return p.getString("mode", ""); }
    public void setMode(String m) { p.edit().putString("mode", m).apply(); }

    /** Largest short side of the picture to ask for: 360, 480, 720, 1080, or 0 for the best there is. */
    public int quality() { return p.getInt("quality", 720); }
    public void setQuality(int q) { p.edit().putInt("quality", q).apply(); }

    /** Empty means: use the Wi-Fi gateway, which is the phone when the tablet is on its hotspot. */
    public String phoneAddress() { return p.getString("phone", ""); }
    public void setPhoneAddress(String a) { p.edit().putString("phone", cleanAddress(a)).apply(); }

    /** What was typed, without a leading http:// or https:// and without anything after the host (and port). */
    static String cleanAddress(String a) {
        if (a == null) return "";
        a = a.trim();
        String l = a.toLowerCase();
        if (l.startsWith("http://")) a = a.substring(7);
        else if (l.startsWith("https://")) a = a.substring(8);
        int slash = a.indexOf('/');
        if (slash >= 0) a = a.substring(0, slash);
        return a.trim();
    }

    public boolean helperOn() { return p.getBoolean("helper", false); }
    public void setHelperOn(boolean on) { p.edit().putBoolean("helper", on).apply(); }

    /** The last share number seen from the phone (-1: none yet), kept so a share made while the app was closed is not missed. */
    public int shareSeq() { return p.getInt("shareSeq", -1); }
    public void setShareSeq(int n) { p.edit().putInt("shareSeq", n).apply(); }

    /** The newest phone version the tablet has already offered to update to (so the question is asked once). */
    public int updatePrompted() { return p.getInt("updatePrompted", 0); }
    public void setUpdatePrompted(int v) { p.edit().putInt("updatePrompted", v).apply(); }

    public boolean muted() { return p.getBoolean("muted", false); }
    public void setMuted(boolean m) { p.edit().putBoolean("muted", m).apply(); }

    public List<String> favorites() {
        String s = p.getString("favs", "");
        List<String> out = new ArrayList<>();
        for (String u : s.split(",")) if (!u.trim().isEmpty()) out.add(u.trim());
        return out;
    }

    public void addFavorite(String user) {
        user = cleanUser(user);
        if (user.isEmpty()) return;
        LinkedHashSet<String> set = new LinkedHashSet<>(favorites());
        set.add(user);
        p.edit().putString("favs", String.join(",", set)).apply();
    }

    public void removeFavorite(String user) {
        LinkedHashSet<String> set = new LinkedHashSet<>(favorites());
        set.remove(user);
        p.edit().putString("favs", String.join(",", set)).apply();
    }

    // ---------------------------------------------------------------- marks (the owner's own labels; nothing leaves the tablet)

    public static final int NONE = 0, FEMALE = 1, MALE = 2;
    private LinkedHashSet<String> female, male;

    private void loadMarks() {
        if (female != null) return;
        female = csv(p.getString("female", ""));
        male = csv(p.getString("male", ""));
    }

    private static LinkedHashSet<String> csv(String s) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String u : s.split(",")) if (!u.trim().isEmpty()) out.add(u.trim());
        return out;
    }

    public synchronized int markOf(String user) {
        if (user == null || user.isEmpty()) return NONE;
        loadMarks();
        String u = user.toLowerCase(Locale.ROOT);
        return female.contains(u) ? FEMALE : male.contains(u) ? MALE : NONE;
    }

    public synchronized void mark(String user, int mark) {
        String u = cleanUser(user).toLowerCase(Locale.ROOT);
        if (u.isEmpty()) return;
        loadMarks();
        female.remove(u);
        male.remove(u);
        if (mark == FEMALE) female.add(u);
        else if (mark == MALE) male.add(u);
        p.edit().putString("female", String.join(",", female)).putString("male", String.join(",", male)).apply();
    }

    /** Browse filter: 0 = hide male (female + unmarked), 1 = female only, 2 = show all, 3 = female first (nobody hidden but male). */
    public int browseFilter() { return p.getInt("browseFilter", 0); }
    public void setBrowseFilter(int f) { p.edit().putInt("browseFilter", f).apply(); }

    /** Browse topic: one of {@link Topics#IDS} ("all" = TikTok's LIVE feed). */
    public String browseTopic() {
        String t = p.getString("browseTopic", Topics.ALL);
        return Topics.known(t) ? t : Topics.ALL;
    }
    public void setBrowseTopic(String t) { p.edit().putString("browseTopic", Topics.known(t) ? t : Topics.ALL).putBoolean("topicWorked", true).apply(); }

    /** False once a topic's first page came back empty from the phone: the next start opens on All instead of a dead tab. */
    public boolean topicWorked() { return p.getBoolean("topicWorked", true); }
    public void setTopicWorked(boolean ok) { if (ok != topicWorked()) p.edit().putBoolean("topicWorked", ok).apply(); }

    /** Browse order: false = most viewers first, true = fewest viewers first (smaller streamers). */
    public boolean browseFewest() { return p.getBoolean("browseFewest", false); }
    public void setBrowseFewest(boolean on) { p.edit().putBoolean("browseFewest", on).apply(); }

    /** Whether a creator with this mark shows under that Browse filter. */
    static boolean visible(int filter, int mark) {
        switch (filter) {
            case 1: return mark == FEMALE;
            case 2: return true;
            default: return mark != MALE;      // 0 and 3 (female first)
        }
    }

    /** Off by default: lists from the LIVE feed and search leave out creators marked male. */
    public boolean showMarkedMale() { return p.getBoolean("showMale", false); }
    public void setShowMarkedMale(boolean on) { p.edit().putBoolean("showMale", on).apply(); }

    /** On by default: the tablet opens on the Browse grid instead of playing a random live. */
    public boolean openOnBrowse() { return p.getBoolean("openBrowse", true); }
    public void setOpenOnBrowse(boolean on) { p.edit().putBoolean("openBrowse", on).apply(); }

    public static String cleanUser(String u) {
        if (u == null) return "";
        u = u.trim();
        int at = u.indexOf("/@");
        if (at >= 0) u = u.substring(at + 2);
        if (u.startsWith("@")) u = u.substring(1);
        int cut = u.length();
        for (int i = 0; i < u.length(); i++) {
            char ch = u.charAt(i);
            if (ch == '/' || ch == '?' || ch == ' ' || ch == ',') { cut = i; break; }
        }
        return u.substring(0, cut);
    }
}
