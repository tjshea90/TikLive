package com.tj.tiklive;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashSet;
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
