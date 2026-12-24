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
    public void setMode(String m) {
        SharedPreferences.Editor e = p.edit().putString("mode", m);
        // A new install starts with "♀ first (♂ hidden)"; an existing one keeps the filter it had.
        if (mode().isEmpty() && !p.contains("browseFilter")) e.putInt("browseFilter", 3);
        e.apply();
    }

    /** Largest short side of the picture to ask for: 360, 480, 720, 1080, or 0 for the best there is. */
    public int quality() { return p.getInt("quality", 720); }
    public void setQuality(int q) { p.edit().putInt("quality", q).apply(); }

    /** Empty means: use the Wi-Fi gateway, which is the phone when the tablet is on its hotspot. */
    public String phoneAddress() { return p.getString("phone", ""); }
    public void setPhoneAddress(String a) { p.edit().putString("phone", cleanAddress(a)).apply(); }

    /** The last three phone addresses that answered (newest first), tried again after the gateways. */
    public List<String> goodPhones() {
        List<String> out = new ArrayList<>();
        for (String h : p.getString("goodPhones", "").split(",")) if (!h.isEmpty()) out.add(h);
        return out;
    }

    /** Puts {@code h} first in {@link #goodPhones()} (writes only when the list changes). */
    public synchronized void addGoodPhone(String h) {
        if (h == null || h.isEmpty() || h.contains(",")) return;
        List<String> l = goodPhones();
        if (!l.isEmpty() && l.get(0).equals(h)) return;
        p.edit().putString("goodPhones", String.join(",", recentFirst(l, h, 3))).apply();
    }

    static List<String> recentFirst(List<String> l, String h, int max) {
        List<String> out = new ArrayList<>();
        out.add(h);
        for (String x : l) if (!x.equals(h) && out.size() < max) out.add(x);
        return out;
    }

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

    private String favsRaw;
    private List<String> favsCache;

    /** The saved creators (read from storage once and kept until they change: the player asks on every live). */
    public synchronized List<String> favorites() {
        refreshFavs();
        return new ArrayList<>(favsCache);
    }

    private java.util.Set<String> favsSet;

    private void refreshFavs() {
        String s = p.getString("favs", "");
        if (!s.equals(favsRaw) || favsCache == null) {
            List<String> out = new ArrayList<>();
            for (String u : s.split(",")) if (!u.trim().isEmpty()) out.add(u.trim());
            favsRaw = s;
            favsCache = java.util.Collections.unmodifiableList(out);
            // Round 12 F12: looked up lower-case (a name saved with capitals by an older build still counts).
            favsSet = new java.util.HashSet<>();
            for (String u : out) favsSet.add(u.toLowerCase(Locale.ROOT));
        }
    }

    /** No copy and no list walk: Browse asks this for every card it binds. */
    public synchronized boolean isFavorite(String userLower) {
        refreshFavs();
        return favsSet.contains(userLower);
    }

    /** Round 12 F12: saved lower-case (TikTok names are not case-sensitive; isFavorite looks them up lower-case). */
    public void addFavorite(String user) {
        user = cleanUser(user).toLowerCase(Locale.ROOT);
        if (user.isEmpty()) return;
        LinkedHashSet<String> set = new LinkedHashSet<>(favorites());
        for (String u : favorites()) if (u.equalsIgnoreCase(user)) return;       // already saved (maybe with capitals)
        set.add(user);
        p.edit().putString("favs", String.join(",", set)).apply();
    }

    /** Removes {@code user} whatever its case (an older build saved some names with capitals). */
    public void removeFavorite(String user) {
        String u0 = cleanUser(user);
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String u : favorites()) if (!u.equalsIgnoreCase(u0)) set.add(u);
        p.edit().putString("favs", String.join(",", set)).apply();
    }

    /** Round 12 F10 (phone): hide "X-Requested-With: com.tj.tiklive" on the helper's TikTok page (on by default). */
    public boolean hideAppName() { return p.getBoolean("hideAppName", true); }
    public void setHideAppName(boolean on) { p.edit().putBoolean("hideAppName", on).apply(); }

    // ---------------------------------------------------------------- marks (the owner's own labels; nothing leaves the tablet)

    public static final int NONE = 0, FEMALE = 1, MALE = 2;
    private LinkedHashSet<String> female, male, noAuto;

    private void loadMarks() {
        if (female != null) return;
        female = csv(p.getString("female", ""));
        male = csv(p.getString("male", ""));
        noAuto = csv(p.getString("noAuto", ""));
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

    /**
     * Round 16 (F13): Tj's marks as the /marks body ("f\tuser" / "m\tuser" lines), the newest {@code max} of each kind,
     * at most {@code maxBytes} (pure on the sets; unit-tested through {@link #marksBody(java.util.Collection, java.util.Collection, int, int)}).
     */
    public synchronized String marksBody(int max, int maxBytes) {
        loadMarks();
        return marksBody(female, male, max, maxBytes);
    }

    static String marksBody(java.util.Collection<String> fem, java.util.Collection<String> mal, int max, int maxBytes) {
        StringBuilder b = new StringBuilder();
        appendNewest(b, 'f', fem, max, maxBytes);
        appendNewest(b, 'm', mal, max, maxBytes);
        return b.toString();
    }

    private static void appendNewest(StringBuilder b, char kind, java.util.Collection<String> set, int max, int maxBytes) {
        java.util.List<String> l = new java.util.ArrayList<>(set);
        for (int i = Math.max(0, l.size() - max); i < l.size(); i++) {
            String u = l.get(i);
            if (!u.matches("[a-z0-9._]{1,40}")) continue;
            if (b.length() + u.length() + 3 > maxBytes) return;
            b.append(kind).append('\t').append(u).append('\n');
        }
    }

    /** Round 16 (F13): reads a /marks body: user -> FEMALE / MALE (anything else skipped). Pure. */
    static java.util.HashMap<String, Integer> parseMarks(String body) {
        java.util.HashMap<String, Integer> m = new java.util.HashMap<>();
        if (body == null) return m;
        for (String line : body.split("\n")) {
            if (line.length() < 3 || line.charAt(1) != '\t') continue;
            String u = line.substring(2).trim().toLowerCase(Locale.ROOT);
            if (!u.matches("[a-z0-9._]{1,40}")) continue;
            char k = line.charAt(0);
            if (k == 'f') m.put(u, FEMALE); else if (k == 'm') m.put(u, MALE);
            if (m.size() >= 400) break;
        }
        return m;
    }

    public void setPhoneMarks(String body) { p.edit().putString("phoneMarks", body == null ? "" : body).apply(); }
    public String phoneMarks() { return p.getString("phoneMarks", ""); }

    public synchronized void mark(String user, int mark) {
        String u = cleanUser(user).toLowerCase(Locale.ROOT);
        if (u.isEmpty()) return;
        loadMarks();
        female.remove(u);
        male.remove(u);
        noAuto.remove(u);
        if (mark == FEMALE) female.add(u);
        else if (mark == MALE) male.add(u);
        else if (noAuto.size() < 1000) noAuto.add(u);     // cleared: auto ♀ must not put the badge straight back
        p.edit().putString("female", String.join(",", female)).putString("male", String.join(",", male))
                .putString("noAuto", String.join(",", noAuto)).apply();
    }

    // ---------------------------------------------------------------- round 14 F28: "Not interested" (hidden creators)

    private LinkedHashSet<String> hidden;
    static final int HIDDEN_MAX = 500;

    /** Whether the owner said "Not interested" in this creator (Browse and the swipe lists skip them). */
    public synchronized boolean isHidden(String user) {
        if (user == null || user.isEmpty()) return false;
        if (hidden == null) hidden = csv(p.getString("hidden", ""));
        return !hidden.isEmpty() && hidden.contains(user.toLowerCase(Locale.ROOT));
    }

    /** Hides a creator (lower case; the oldest goes past {@link #HIDDEN_MAX}). */
    public synchronized void hideCreator(String user) {
        String u = cleanUser(user).toLowerCase(Locale.ROOT);
        if (u.isEmpty()) return;
        if (hidden == null) hidden = csv(p.getString("hidden", ""));
        hidden.remove(u);
        hidden.add(u);
        while (hidden.size() > HIDDEN_MAX) hidden.remove(hidden.iterator().next());
        p.edit().putString("hidden", String.join(",", hidden)).apply();
    }

    public synchronized int hiddenCount() {
        if (hidden == null) hidden = csv(p.getString("hidden", ""));
        return hidden.size();
    }

    /** "Show them again": every hidden creator comes back. */
    public synchronized void unhideAll() {
        hidden = new LinkedHashSet<>();
        p.edit().remove("hidden").apply();
    }

    /** Round 14 F28: the words of the lives Tj was not interested in (Taste.dislike; its own key, so the taste format stays). */
    /**
     * Round 16 (F10): the words of Tj's last typed searches, newest last (at most {@link #MAX_SEARCH_WORDS}, comma separated),
     * and how many searches taught something. Cleared by "Clear what TikLive learned".
     */
    static final int MAX_SEARCH_WORDS = 20;
    public String searchWords() { return p.getString("searchWords", ""); }
    public int searchesLearned() { return p.getInt("searchesLearned", 0); }
    public void setSearchWords(String s) { p.edit().putString("searchWords", s == null ? "" : s).putInt("searchesLearned", s == null || s.isEmpty() ? 0 : searchesLearned()).apply(); }
    public void addSearchWords(java.util.List<String> words) {
        String merged = mergeSearchWords(searchWords(), words, MAX_SEARCH_WORDS);
        p.edit().putString("searchWords", merged).putInt("searchesLearned", searchesLearned() + 1).apply();
    }

    /** The newest {@code max} words, each once, newest last (pure, unit-tested). */
    static String mergeSearchWords(String old, java.util.List<String> add, int max) {
        java.util.LinkedHashSet<String> s = new java.util.LinkedHashSet<>();
        if (old != null) for (String w : old.split(",")) if (!w.isEmpty()) s.add(w);
        for (String w : add) { s.remove(w); s.add(w); }
        java.util.List<String> l = new java.util.ArrayList<>(s);
        return String.join(",", l.subList(Math.max(0, l.size() - max), l.size()));
    }

    public String tasteNo() { return p.getString("tasteNo", ""); }
    public void setTasteNo(String s) { p.edit().putString("tasteNo", s).apply(); }

    /** Round 14 F24: order the rest of "For you" (below the account's own picks) by what TikLive learned. */
    public boolean tuneForYou() { return p.getBoolean("tuneForYou", true); }
    public void setTuneForYou(boolean on) { p.edit().putBoolean("tuneForYou", on).apply(); }

    /** Round 14 F27: how much Tj used each topic chip ("id=n,..."). */
    public String topicUse() { return p.getString("topicUse", ""); }
    public void setTopicUse(String s) { p.edit().putString("topicUse", s).apply(); }

    /** Marks many creators female at once ("Mark all visible ♀"), with one write. A male mark is left as it is. */
    public synchronized void markAllFemale(List<String> users) {
        loadMarks();
        for (String user : users) {
            String u = cleanUser(user).toLowerCase(Locale.ROOT);
            if (u.isEmpty() || male.contains(u)) continue;
            female.add(u);
        }
        p.edit().putString("female", String.join(",", female)).apply();
    }

    /**
     * The mark Browse uses for a live: the owner's own mark always wins; with "auto ♀" on, a creator TikTok itself
     * calls female (gender 2) counts as female when unmarked. Nothing is written.
     */
    public int effectiveMark(Room r) { return effectiveMark(r, markOf(r.user), autoFemale()); }

    /** Round 12 F19: the same with the owner's own mark and the auto ♀ setting already read (Browse reads them once). */
    public int effectiveMark(Room r, int own, boolean autoOn) {
        if (own == NONE && r.gender == 2 && autoOn && !clearedByOwner(r.user)) return FEMALE;
        return own;
    }

    /** The owner cleared this creator's mark: TikTok's "female" no longer marks them by itself. */
    public synchronized boolean clearedByOwner(String user) {
        if (user == null || user.isEmpty()) return false;
        loadMarks();
        return noAuto.contains(user.toLowerCase(Locale.ROOT));
    }

    /** Off by default: count creators TikTok calls female as ♀ (TikTok rarely says; never overrides a mark). */
    /** Off unless the owner turns it on: "♀ first" puts creators whose names look female next after the marked ones. */
    public boolean guessFemale() { return p.getBoolean("guessFemale", false); }
    public void setGuessFemale(boolean on) { p.edit().putBoolean("guessFemale", on).apply(); }

    public boolean autoFemale() { return p.getBoolean("autoFemale", false); }
    public void setAutoFemale(boolean on) { p.edit().putBoolean("autoFemale", on).apply(); }

    /** Browse grid columns: 3 (default) or 2 (bigger covers). */
    public int browseCols() { int c = p.getInt("browseCols", 3); return c == 2 ? 2 : 3; }
    public void setBrowseCols(int c) { p.edit().putInt("browseCols", c == 2 ? 2 : 3).apply(); }

    /** Stream buffering: 0 smooth (more buffer), 1 normal (default), 2 low delay (less buffer, may pause more). */
    public int streamMode() { int m = p.getInt("streamMode", 1); return m < 0 || m > 2 ? 1 : m; }
    public void setStreamMode(int m) { p.edit().putInt("streamMode", m).apply(); }

    /** The creator that played last, so the chat test works without a live playing. */
    public String lastCreator() { return p.getString("lastCreator", ""); }
    public void setLastCreator(String u) { if (u != null && !u.isEmpty() && !u.equals(lastCreator())) p.edit().putString("lastCreator", u).apply(); }

    /** Phone: the pairing lock was offered once already (after the first tablet key arrived). */
    public boolean lockOffered() { return p.getBoolean("lockOffered", false); }
    public void setLockOffered() { p.edit().putBoolean("lockOffered", true).apply(); }

    /** Browse filter: 0 = hide male (female + unmarked), 1 = female only, 2 = show all, 3 = female first (nobody hidden but male). */
    public int browseFilter() { return p.getInt("browseFilter", 0); }
    public void setBrowseFilter(int f) { p.edit().putInt("browseFilter", f).apply(); }

    /** Browse topic: one of {@link Topics#IDS} ("all" = TikTok's LIVE feed). */
    public String browseTopic() {
        String t = p.getString("browseTopic", Topics.ALL);
        if (Topics.isCustom(t)) return customTopics().contains(t) ? t : Topics.ALL;
        return Topics.known(t) ? t : Topics.ALL;
    }
    public void setBrowseTopic(String t) { p.edit().putString("browseTopic", Topics.known(t) ? t : Topics.ALL).putBoolean("topicWorked", true).apply(); }

    /** The topics the owner typed (at most {@link Topics#MAX_CUSTOM}), in the order added. */
    public java.util.List<String> customTopics() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String id : p.getString("customTopics", "").split(",")) if (Topics.isCustom(id) && !out.contains(id) && out.size() < Topics.MAX_CUSTOM) out.add(id);
        return out;
    }
    /** Adds a typed topic and returns its id (null when the words are unusable or four are saved already). */
    public String addCustomTopic(String typed) {
        String id = Topics.customId(typed);
        if (id == null) return null;
        java.util.List<String> l = customTopics();
        if (!l.contains(id)) { if (l.size() >= Topics.MAX_CUSTOM) return null; l.add(id); }
        p.edit().putString("customTopics", String.join(",", l)).apply();
        return id;
    }
    public void removeCustomTopic(String id) {
        java.util.List<String> l = customTopics();
        l.remove(id);
        p.edit().putString("customTopics", String.join(",", l)).apply();
        if (id.equals(p.getString("browseTopic", ""))) setBrowseTopic(Topics.ALL);
    }

    /** False once a topic's first page came back empty from the phone: the next start opens on All instead of a dead tab. */
    public boolean topicWorked() { return p.getBoolean("topicWorked", true); }
    public void setTopicWorked(boolean ok) { if (ok != topicWorked()) p.edit().putBoolean("topicWorked", ok).apply(); }

    /** Browse order: false = most viewers first, true = fewest viewers first (smaller streamers). */
    public boolean browseFewest() { return browseOrder() == ORDER_FEWEST; }
    public void setBrowseFewest(boolean on) { setBrowseOrder(on ? ORDER_FEWEST : ORDER_MOST); }

    /** Round 12 F23: Browse orders. Most viewers (default), fewest, TikTok's own order, TikLive's "For you" (Taste). */
    public static final int ORDER_MOST = 0, ORDER_FEWEST = 1, ORDER_TIKTOK = 2, ORDER_FORYOU = 3;

    /** An older install that only knew most / fewest keeps what it had. */
    public int browseOrder() {
        if (p.contains("browseOrder")) { int o = p.getInt("browseOrder", 0); return o < 0 || o > 3 ? ORDER_MOST : o; }
        return p.getBoolean("browseFewest", false) ? ORDER_FEWEST : ORDER_MOST;
    }
    public void setBrowseOrder(int o) {
        if (o < 0 || o > 3) o = ORDER_MOST;
        p.edit().putInt("browseOrder", o).putBoolean("browseFewest", o == ORDER_FEWEST).apply();
    }

    /**
     * Round 13 (Tj: use his TikTok account's recommendations as much as possible): Browse switches to "For you" once,
     * on the first start of this version (he can pick another order afterwards; it is not switched again).
     * Returns whether it switched now.
     */
    /**
     * Round 16 (F11, W6: "a lot of women live streams"): ♀ first also uses the name guess and TikTok's own gender field,
     * switched on ONCE (they only order "♀ first" and never hide anyone; both can be turned off in ⚙ / the filter menu,
     * and nothing turns them on again). True only when it switched.
     */
    public boolean round16WomenOnce() {
        if (p.getBoolean("r16Women", false)) return false;
        p.edit().putBoolean("guessFemale", true).putBoolean("autoFemale", true).putBoolean("r16Women", true).apply();
        return true;
    }

    /** Round 23: Browse's filter that shows only women's lives ({@link Women}). */
    static final int FILTER_WOMEN = 4;

    /**
     * Round 23 (Tj, 2026-12-24: "I just want women"): Browse shows only women's lives, set ONCE (whatever the filter was, except
     * "♀ only", which is stricter). The filter button changes it back and nothing sets it again. True only when it switched.
     */
    public boolean round23WomenOnce() {
        if (p.getBoolean("r23Women", false)) return false;
        boolean set = browseFilter() != 1 && browseFilter() != FILTER_WOMEN;
        SharedPreferences.Editor e = p.edit().putBoolean("r23Women", true);
        if (set) e.putInt("browseFilter", FILTER_WOMEN);
        e.apply();
        return set;
    }

    public boolean round13ForYouOnce() {
        if (p.getBoolean("r13ForYou", false)) return false;
        p.edit().putInt("browseOrder", ORDER_FORYOU).putBoolean("browseFewest", false).putBoolean("r13ForYou", true).apply();
        return true;
    }

    /** Round 13, on by default: while a live plays, the phone keeps that live open in its signed-in page so TikTok learns. */
    /** Round 14 F21: the one-time hint "✕ goes to Browse; hold ✕ to close" was shown. */
    public boolean closeHintShown() { return p.getBoolean("closeHintShown", false); }
    public void setCloseHintShown() { p.edit().putBoolean("closeHintShown", true).apply(); }

    public boolean learnOnTikTok() { return p.getBoolean("learnOnTikTok", true); }
    public void setLearnOnTikTok(boolean on) { p.edit().putBoolean("learnOnTikTok", on).apply(); }

    /** Round 15: TikLive's learned model (Model.save) and its named tags/words (Model.saveNamed), "" when none yet. */
    public String model() { return p.getString("model", ""); }
    public String modelNamed() { return p.getString("modelNamed", ""); }
    /** Round 15 (N9): Browse's mode memory {mode, downStreak, upStreak, modeBeforeGate}; {0,0,0,-1} when none. */
    public int[] modeState() {
        int[] st = {Reco.MODE_ACCOUNT, 0, 0, -1};
        String[] f = p.getString("modeState", "").split(",");
        if (f.length == 4) try { for (int i = 0; i < 4; i++) st[i] = Integer.parseInt(f[i].trim()); } catch (NumberFormatException e) { return new int[]{0, 0, 0, -1}; }
        if (st[0] < 0 || st[0] > 2 || st[3] < -1 || st[3] > 2) return new int[]{0, 0, 0, -1};
        return st;
    }
    public void setModeState(int[] st) { p.edit().putString("modeState", st[0] + "," + st[1] + "," + st[2] + "," + st[3]).apply(); }

    /** Round 15, phone helper: the model the tablet last sent (/taste), kept apart from a player's own. */
    public String phoneModel() { return p.getString("phoneModel", ""); }
    public void setPhoneModel(String m) { p.edit().putString("phoneModel", m == null ? "" : m).apply(); }
    public void setModel(String m, String named) { p.edit().putString("model", m == null ? "" : m).putString("modelNamed", named == null ? "" : named).apply(); }

    /** Round 15: per-source looks and good watches (Events.Sources.save), "" when nothing yet. */
    public String srcStats() { return p.getString("srcStats", ""); }
    public void setSrcStats(String s) { p.edit().putString("srcStats", s == null ? "" : s).apply(); }

    /** Round 12 F29: what TikLive learned for "For you" (Taste.save), "" when nothing. */
    public String taste() { return p.getString("taste", ""); }
    public void setTaste(String s) { p.edit().putString("taste", s == null ? "" : s).apply(); }

    /** Whether a creator with this mark shows under that Browse filter. */
    static boolean visible(int filter, int mark) {
        switch (filter) {
            case 1: return mark == FEMALE;
            case 2: return true;
            default: return mark != MALE;      // 0, 3 (female first) and 4 (women: Browse looks at more, see BrowseView.passes)
        }
    }

    /** Off by default: lists from the LIVE feed and search leave out creators marked male. */
    public boolean showMarkedMale() { return p.getBoolean("showMale", false); }
    public void setShowMarkedMale(boolean on) { p.edit().putBoolean("showMale", on).apply(); }

    /** On by default: the tablet shows the live's chat (read on the phone from the creator's live page). */
    /** Round 18 (F9): Browse cards show a recent picture of each live (made from its small stream) instead of the cover. */
    public boolean liveStills() { return p.getBoolean("liveStills", true); }
    public void setLiveStills(boolean on) { p.edit().putBoolean("liveStills", on).apply(); }
    public boolean showChat() { return p.getBoolean("showChat", true); }
    public void setShowChat(boolean on) { p.edit().putBoolean("showChat", on).apply(); }

    /** Off by default: a button to send chat through the phone's own page (works only if the owner signed in on the phone). */
    public boolean sendChat() { return p.getBoolean("sendChat", false); }
    public void setSendChat(boolean on) { p.edit().putBoolean("sendChat", on).apply(); }

    /**
     * Round 10, off by default: adding a favorite also follows the creator on TikTok (through the phone's signed-in
     * page), and removing one unfollows them, but only when TikLive did that follow ({@link #followedByApp}).
     */
    public boolean followOnFavorite() { return p.getBoolean("followOnFav", false); }
    public void setFollowOnFavorite(boolean on) { p.edit().putBoolean("followOnFav", on).apply(); }

    /** Creators TikLive itself followed on TikTok (lower case, at most 500): only these are unfollowed when unfavorited. */
    public synchronized boolean followedByApp(String user) {
        return csv(p.getString("appFollowed", "")).contains(cleanUser(user).toLowerCase(Locale.ROOT));
    }

    public synchronized void setFollowedByApp(String user, boolean on) {
        String u = cleanUser(user).toLowerCase(Locale.ROOT);
        if (u.isEmpty()) return;
        LinkedHashSet<String> set = csv(p.getString("appFollowed", ""));
        boolean changed = on ? set.add(u) : set.remove(u);
        if (!changed) return;
        while (set.size() > 500) set.remove(set.iterator().next());
        p.edit().putString("appFollowed", String.join(",", set)).apply();
    }

    /** This device's random key, sent to the phone helper so a locked helper knows its tablet. Made on first use. */
    private static final Object KEY_LOCK = new Object();

    public String tabletKey() { synchronized (KEY_LOCK) { return tabletKeyLocked(); } }

    /** Every Prefs object shares one lock here, so two threads on first use cannot each make (and save) a different key. */
    private String tabletKeyLocked() {
        String k = p.getString("tabletKey", "");
        if (k.length() != 32) {
            byte[] b = new byte[16];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x & 0xff));
            k = sb.toString();
            p.edit().putString("tabletKey", k).apply();
        }
        return k;
    }

    /** Phone only: the tablet key the helper is locked to ("" = not locked, any device on the network may use it). */
    public String lockedKey() { return p.getString("lockedKey", ""); }
    public void setLockedKey(String k) { p.edit().putString("lockedKey", k == null ? "" : k).apply(); }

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
