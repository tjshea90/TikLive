package com.tj.tiklive;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Round 13 (Tj, 2026-12-20: "Use the account as much as possible for real live recommendations ... plus the for you page
 * ... build a backup Recommendation system ... only a backup if the app can't use the tiktok account algorithms").
 * Pure helpers (no Android), unit-tested: who the phone is signed in as, which lives the account's For You page points
 * at, which source Browse's "For you" uses, and the backup's search words.
 *
 * Every TikTok field name here is UNPROVEN (from public projects and TikTok's web pages as seen elsewhere, not from Tj's
 * signed-in phone); each reader returns "unknown" rather than a wrong answer when a name is missing, and the phone logs
 * what it found ("account:", "for you page:").
 */
final class Reco {
    private Reco() { }

    // ---------------------------------------------------------------- the phone's TikTok account

    /** Account states: the phone has no session cookie; TikTok answered as a signed-in user; the cookie is there but
     *  TikTok says nobody is signed in (expired or signed out elsewhere); not checked or not readable yet. */
    static final String IN = "in", OUT = "out", EXPIRED = "expired", UNKNOWN = "unknown";

    /** A TikTok handle as it may be shown: letters, digits, dot and underscore, at most 40; "" for anything else. */
    static String cleanName(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.startsWith("@")) t = t.substring(1);
        return t.matches("[A-Za-z0-9._]{1,40}") ? t : "";
    }

    /**
     * TikTok's account answer (passport/web/account/info): {"message":"success","data":{"username":..,"user_id_str":..}}
     * when signed in, {"message":"error","data":{"error_code":..}} when not. Returns {state, name}: IN with the name
     * ("" when it gives none), OUT, or UNKNOWN for anything else (an HTML page, an empty or changed answer).
     */
    static String[] fromPassport(String text) {
        String[] unknown = {UNKNOWN, ""};
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return unknown;
        try {
            JSONObject o = new JSONObject(text);
            JSONObject d = o.optJSONObject("data");
            String msg = o.optString("message", "");
            if (d != null && ("error".equals(msg) || d.has("error_code"))) {
                // Only the "not signed in" family is OUT; any other error (too many, a check) says nothing about the session.
                // The words, not the code: TikTok's error codes are not known here, and a wrong OUT would drop the account.
                String desc = (d.optString("description", "") + " " + d.optString("name", "")).toLowerCase(Locale.ROOT);
                if (desc.contains("login") || desc.contains("log in") || desc.contains("session") || desc.contains("not logged")) return new String[]{OUT, ""};
                return unknown;
            }
            if (d != null && "success".equals(msg)) {
                String id = d.optString("user_id_str", "");
                if (id.isEmpty() && d.optLong("user_id", 0) > 0) id = Long.toString(d.optLong("user_id"));
                if (id.isEmpty() || "0".equals(id)) return unknown;
                String name = cleanName(d.optString("username", ""));
                if (name.isEmpty()) name = cleanName(d.optString("unique_id", ""));
                return new String[]{IN, name};
            }
        } catch (Exception ignored) { }
        return unknown;
    }

    /**
     * The state Browse should believe: no session cookie is OUT whatever was read before; a cookie with an account read
     * IN or EXPIRED keeps that reading; otherwise UNKNOWN (counted as signed in: the cookie is there).
     */
    static String state(boolean cookie, String read) {
        if (!cookie) return OUT;
        if (IN.equals(read) || EXPIRED.equals(read)) return read;
        return UNKNOWN;
    }

    /** Whether TikTok's account can drive Browse: a session cookie that TikTok did not call expired. */
    static boolean accountUsable(String state) { return IN.equals(state) || UNKNOWN.equals(state); }

    // ---------------------------------------------------------------- the account's For You page

    /**
     * Lives the For You page points at, from one {@code api/recommend/item_list} answer: an item whose author has a room
     * id (TikTok's web user object carries {@code roomId}, "" when not live), or an item that is itself a live card
     * ({@code liveRoomInfo}). Appends user -> room id (first seen kept, so the page's order stays) and returns how many
     * items the answer had (0 when it was not an item list).
     */
    static int fypLives(String text, LinkedHashMap<String, String> out) {
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return 0;
        try {
            JSONObject o = new JSONObject(text);
            JSONArray items = o.optJSONArray("itemList");
            if (items == null) items = o.optJSONArray("item_list");
            if (items == null) items = o.optJSONArray("items");
            if (items == null) return 0;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String user = "", room = "";
                JSONObject a = it.optJSONObject("author");
                if (a != null) {
                    user = cleanName(a.optString("uniqueId", a.optString("unique_id", "")));
                    room = roomIdOf(a.opt("roomId"));
                    if (room.isEmpty()) room = roomIdOf(a.opt("room_id"));
                }
                JSONObject live = it.optJSONObject("liveRoomInfo");
                if (live == null) live = it.optJSONObject("live_room_info");
                if (live != null) {
                    if (room.isEmpty()) room = roomIdOf(live.opt("roomID"));
                    if (room.isEmpty()) room = roomIdOf(live.opt("roomId"));
                    if (room.isEmpty()) room = roomIdOf(live.opt("id_str"));
                    JSONObject owner = live.optJSONObject("ownerInfo");
                    if (owner == null) owner = live.optJSONObject("owner");
                    if (user.isEmpty() && owner != null) user = cleanName(owner.optString("uniqueId", owner.optString("display_id", "")));
                }
                if (!room.isEmpty() && !user.isEmpty()) {
                    String k = user.toLowerCase(Locale.ROOT);
                    if (!out.containsKey(k)) out.put(k, room);
                }
            }
            return items.length();
        } catch (Exception e) {
            return 0;
        }
    }

    /** A room id as TikTok writes it (a string or a number); "" for none, "0" or anything that is not digits. */
    static String roomIdOf(Object v) {
        if (v == null || v == JSONObject.NULL) return "";
        String s = String.valueOf(v).trim();
        return s.matches("[1-9][0-9]{5,24}") ? s : "";
    }

    // ---------------------------------------------------------------- which source Browse's "For you" uses

    /** Where Browse "For you" took its lives from. */
    static final int SRC_ACCOUNT = 1, SRC_BACKUP = 2;

    /**
     * {@code signed}: the phone's "1" / "0" ("" an older phone that does not say); {@code acct} its account state ("" an
     * older phone); {@code check}: TikTok shows a check on the phone; {@code lives}: how many lives the list brought.
     * The account is used whenever it can be: signed in, not expired, no check in the way and a list that is not empty.
     */
    static int source(String signed, String acct, boolean check, int lives) {
        if (!"1".equals(signed)) return SRC_BACKUP;
        if (EXPIRED.equals(acct)) return SRC_BACKUP;
        if (check || lives <= 0) return SRC_BACKUP;
        return SRC_ACCOUNT;
    }

    /** Why the backup is used, in Tj's words (for the line on Browse). */
    static String backupWhy(String signed, String acct, boolean check, int lives) {
        if ("".equals(signed)) return "the phone has an older TikLive (update it with ⚙ › Update)";
        if (!"1".equals(signed)) return "the phone is not signed in to TikTok";
        if (EXPIRED.equals(acct)) return "the phone's TikTok sign-in has expired";
        if (check) return "TikTok is showing a check on the phone";
        if (lives <= 0) return "TikTok's feed for your account came back empty";
        return "";
    }

    /** The line at the top of Browse that says plainly which source "For you" is using. */
    static String sourceLine(int src, String name, String why) {
        if (src == SRC_ACCOUNT) {
            return "Source: your TikTok account" + (cleanName(name).isEmpty() ? "" : " @" + cleanName(name))
                    + " (◉ you follow · ✦ your For You page · then TikTok's LIVE feed for you)";
        }
        return "Source: TikLive's backup (what it learned from your favorites and longest watches, ✧ its own finds), because "
                + (why == null || why.isEmpty() ? "the account could not be used" : why) + ".";
    }

    // ---------------------------------------------------------------- round 15: is TikTok's own recommendation coming through?

    /**
     * Round 15 (study S1 R2 with supplement N3/C3): how well TikTok personalises the phone's feed, 0-100, with the reasons.
     * Inputs (all from the phone's own measurements; "" / -1 / empty when not known, which costs nothing):
     * {@code acct} account state; {@code nonPersonalized} / {@code userIsLogin} the page's own feed parameter values;
     * {@code totalFollowed} / {@code mainFollowed} / {@code mainRooms} followed rooms seen in all channels and in the page's;
     * {@code fypReads} live creators each For You page reading found (newest last); {@code popularity} the fresh pages'
     * popularity-order values (newest last); {@code refused} a 403/429 pause or a check now.
     * Returns {score, reasons} (reasons "" when healthy). Pure, unit-tested.
     */
    static Object[] health(String acct, String nonPersonalized, String userIsLogin, int totalFollowed, int mainFollowed, int mainRooms,
                           List<Integer> fypReads, List<Double> popularity, boolean refused) {
        List<String> why = new ArrayList<>();
        if (OUT.equals(acct) || EXPIRED.equals(acct)) return new Object[]{0, OUT.equals(acct) ? "not signed in" : "the sign-in expired"};
        int s = 100;
        if ("true".equals(nonPersonalized) || "1".equals(nonPersonalized)) { s -= 40; why.add("TikTok marks the feed non-personalized"); }
        if ("false".equals(userIsLogin) || "0".equals(userIsLogin)) { s -= 40; why.add("TikTok's feed says nobody is signed in"); }
        if (totalFollowed > 0 && mainFollowed == 0 && mainRooms >= 50) { s -= 10; why.add("followed lives show only outside the main feed"); }
        if (fypReads != null && fypReads.size() >= 3) {
            int n = fypReads.size(), zeros = 0;
            for (int i = n - 3; i < n; i++) if (fypReads.get(i) == 0) zeros++;
            if (zeros == 3) { s -= 15; why.add("the For You page found no live creators 3 times"); }
        }
        if (popularity != null && popularity.size() >= 3) {
            int n = popularity.size(), high = 0;
            for (int i = n - 3; i < n; i++) if (popularity.get(i) > 0.7) high++;
            if (high == 3) { s -= 20; why.add("the feed is just the most watched lives"); }
        }
        if (refused) { s -= 20; why.add("TikTok asked the phone to slow down or check"); }
        return new Object[]{Math.max(0, s), String.join("; ", why)};
    }

    /** Browse modes (supplement N9): TikTok's picks lead; TikTok's and TikLive's are mixed; TikLive's own (backup). */
    static final int MODE_ACCOUNT = 0, MODE_BLENDED = 1, MODE_BACKUP = 2;
    static final String[] MODE_NAME = {"account", "blended", "backup"};
    /** Health at or above this is "healthy"; below the second, backup-worthy. */
    static final int HEALTHY = 60, POOR = 30;

    /**
     * Round 15 (N9): the next mode, with memory. {@code st} = {mode, downStreak, upStreak, modeBeforeGate (-1 none)}; it is
     * updated in place and the new mode returned. A hard gate (not signed in, expired, a check, an empty list) goes to
     * BACKUP at once and remembers the mode before it, which comes back at once when the gate clears. Otherwise a worse
     * mode only after 2 sessions in a row below its threshold, a better one only after 3 healthy sessions in a row, one
     * step at a time. Round 15 audit: health alone goes down to BLENDED at most (its biggest penalties read TikTok parameters
     * that are not proven yet; BACKUP stops the ◉ follows), so BACKUP comes only with a hard gate; and health -1 (an older
     * phone, which sends none) counts as healthy, so a mode a newer phone left behind does not stick. Pure, unit-tested.
     */
    static int nextMode(int[] st, int health, boolean gate) {
        if (gate) {
            if (st[3] < 0 && st[0] != MODE_BACKUP) st[3] = st[0];
            st[0] = MODE_BACKUP;
            st[1] = 0; st[2] = 0;
            return st[0];
        }
        if (st[3] >= 0) { st[0] = st[3]; st[3] = -1; st[1] = 0; st[2] = 0; }
        if (health < 0) health = HEALTHY;
        int want = health >= HEALTHY ? MODE_ACCOUNT : MODE_BLENDED;
        if (want > st[0]) {                      // worse
            st[2] = 0;
            if (++st[1] >= 2) { st[0] = Math.min(MODE_BACKUP, st[0] + 1); st[1] = 0; }
        } else if (want < st[0]) {               // better
            st[1] = 0;
            if (++st[2] >= 3) { st[0] = Math.max(MODE_ACCOUNT, st[0] - 1); st[2] = 0; }
        } else { st[1] = 0; st[2] = 0; }
        return st[0];
    }

    /**
     * Round 15 (S1 R3 with C1/C2): Tj's own verdict. When TikLive's picks (✧) lead to good watches clearly more often than
     * TikTok's (◉ ✦ ◈ and the feed), with enough looks at both, TikTok's picks are not what he likes: a health penalty with
     * its reason; else {0, ""}. Pure.
     */
    static Object[] outcomePenalty(double[] seen, double[] good) {
        double accS = 0, accG = 0;
        for (int i : new int[]{Events.SRC_FEED, Events.SRC_FOLLOW, Events.SRC_FYP, Events.SRC_RELATED}) { accS += seen[i]; accG += good[i]; }
        double bakS = seen[Events.SRC_BACKUP], bakG = good[Events.SRC_BACKUP];
        if (accS < 20 || bakS < 20) return new Object[]{0, ""};
        double acc = (accG + 1) / (accS + 5), bak = (bakG + 1) / (bakS + 5);
        if (bak - acc > 0.10) return new Object[]{15, String.format(java.util.Locale.US, "you like TikLive's picks more (%.0f%% vs %.0f%% good)", 100 * bak, 100 * acc)};
        return new Object[]{0, ""};
    }

    /**
     * Round 15 (S1 R3): fills the slots from groups by weight (each slot picks a non-empty group with chance ∝ its weight),
     * keeping each group's own order. Deterministic for a given generator (the grid uses one seed per Browse session, so a
     * redraw never reshuffles it). Pure.
     */
    static List<Room> interleave(List<List<Room>> groups, double[] weights, java.util.Random rng) {
        List<Room> out = new ArrayList<>();
        int[] at = new int[groups.size()];
        while (true) {
            double tot = 0;
            for (int g = 0; g < groups.size(); g++) if (at[g] < groups.get(g).size()) tot += Math.max(1e-6, weights[g]);
            if (tot <= 0) break;
            double x = rng.nextDouble() * tot;
            int pick = -1;
            for (int g = 0; g < groups.size(); g++) {
                if (at[g] >= groups.get(g).size()) continue;
                x -= Math.max(1e-6, weights[g]);
                pick = g;
                if (x <= 0) break;
            }
            out.add(groups.get(pick).get(at[pick]++));
        }
        return out;
    }

    /**
     * Round 15: the groups' weights for a mode, from Thompson samples of each source's good rate ({@code sample}: per group).
     * ACCOUNT: TikTok's groups get at least 70 %, TikLive's (the last group) 10-30 %; BLENDED: every group at least about 9 % (the 10 % floor
     * is applied before the weights are normalised again, so with three groups it can end at 0.10 / 1.10 = 9.1 %; round 16 F18).
     * Normalised to 1. Pure.
     */
    static double[] blendWeights(int mode, double[] sample) {
        int n = sample.length;
        double[] w = sample.clone();
        double tot = 0;
        for (double x : w) tot += Math.max(1e-6, x);
        for (int i = 0; i < n; i++) w[i] = Math.max(1e-6, w[i]) / tot;
        if (mode == MODE_ACCOUNT && n >= 2) {
            double bak = Math.max(0.10, Math.min(0.30, w[n - 1]));
            double acc = 1 - w[n - 1];
            for (int i = 0; i < n - 1; i++) w[i] = acc <= 0 ? (1 - bak) / (n - 1) : w[i] / acc * (1 - bak);
            w[n - 1] = bak;
        } else if (mode == MODE_BLENDED) {
            for (int i = 0; i < n; i++) w[i] = Math.max(0.10, w[i]);
            double t = 0;
            for (double x : w) t += x;
            for (int i = 0; i < n; i++) w[i] /= t;
        }
        return w;
    }

    /** Round 15: the line at the top of Browse for each mode, with the reason when TikTok's picks are not fully used. */
    static String modeLine(int mode, String name, String why, boolean tuned) {
        String n = cleanName(name).isEmpty() ? "" : " @" + cleanName(name);
        if (mode == MODE_ACCOUNT) {
            // Second review T7: in the grid's own order (✧ come before the LIVE feed, BrowseView.sortFor).
            return "Source: your TikTok account" + n + " (◉ you follow · ✦ your For You page · ◈ like what you watched · "
                    + (tuned ? "✧ TikLive's own picks · then TikTok's LIVE feed ordered by what you watch)" : "then TikTok's LIVE feed in TikTok's order)");
        }
        if (mode == MODE_BLENDED) {
            return "Source: your TikTok account" + n + " mixed with TikLive's own picks (✧), because "
                    + (why == null || why.isEmpty() ? "TikTok's picks look less personal lately" : why) + ".";
        }
        return sourceLine(SRC_BACKUP, name, why);
    }

    // ---------------------------------------------------------------- the backup's searches

    /** Topic id prefix for the backup's searches: "p:" and up to {@link #MAX_PICK_WORDS} words, comma separated. */
    static final String PICKS = "p:";
    static final int MAX_PICK_WORDS = 4;

    /** A backup search topic from learned words (plain a-z, 0-9, 3 to 20 long kept), or null when none is usable. */
    static String picksTopic(List<String> words) {
        if (words == null) return null;
        List<String> ok = new ArrayList<>();
        for (String w : words) {
            if (w == null) continue;
            String t = w.toLowerCase(Locale.ROOT).trim();
            if (t.matches("[a-z0-9]{3,20}") && !ok.contains(t) && Sweep.auto(t)) ok.add(t);
            if (ok.size() >= MAX_PICK_WORDS) break;
        }
        return ok.isEmpty() ? null : PICKS + String.join(",", ok);
    }

    /**
     * Round 15: the terms /picks searches: the learned words (as {@link #picksTopic} keeps them) then TikTok's tags Tj
     * watched well (N11; letters, digits and spaces, 2-30 long), at most 8, comma separated ("" when none).
     */
    static String pickTerms(List<String> words, List<String> tags) {
        List<String> out = new ArrayList<>();
        if (words != null) for (String w : words) {
            String t = w == null ? "" : w.toLowerCase(Locale.ROOT).trim();
            if (t.matches("[a-z0-9]{3,20}") && !out.contains(t) && Sweep.auto(t)) out.add(t);
            if (out.size() >= 5) break;
        }
        if (tags != null) for (String w : tags) {
            String t = w == null ? "" : w.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
            if (t.matches("[\\p{L}\\p{N} ]{2,30}") && !out.contains(t) && Sweep.auto(t)) out.add(t);
            if (out.size() >= 8) break;
        }
        return String.join(",", out);
    }

    /**
     * Round 16 (F12, W3-W5): the words the phone searches for picks, from everything TikLive learned: the model's best words
     * (2), the newest typed searches (2), one women's word while "♀ first" is on ({@code womenWord}, "" otherwise), then the
     * watched creators' and favorites' words. Each once; the callers keep the first few (no extra calls on the phone). Round
     * 25: only words that may be searched without being asked ({@link Sweep#auto}; {@link #picksTopic} and {@link #pickTerms}
     * keep to it as well). Pure.
     */
    static List<String> pickWordList(List<String> modelWords, List<String> searchNewestFirst, String womenWord, List<String> tasteWords) {
        List<String> out = new ArrayList<>();
        addSome(out, modelWords, 2);
        addSome(out, searchNewestFirst, 2);
        if (womenWord != null && !womenWord.isEmpty() && !out.contains(womenWord)) out.add(womenWord);
        addSome(out, tasteWords, Integer.MAX_VALUE);
        return out;
    }

    private static void addSome(List<String> out, List<String> from, int max) {
        if (from == null) return;
        int k = 0;
        for (String w : from) {
            if (k >= max) break;
            String t = w == null ? "" : w.toLowerCase(Locale.ROOT).trim();
            if (!t.matches("[a-z0-9]{3,20}") || out.contains(t) || !Sweep.auto(t)) continue;
            out.add(t);
            k++;
        }
    }

    /** Round 16 (F12): the women's search words, used in turn (one per ask). */
    static final String[] WOMEN_WORDS = {"women", "ladies", "makeup", "beautiful", "grwm"};      // round 23: adults only ("girls" is gone)

    /** Whether an id is a backup search topic (safe to put in an address). */
    static boolean isPicks(String id) {
        return id != null && id.matches("p:[a-z0-9]{3,20}(,[a-z0-9]{3,20}){0," + (MAX_PICK_WORDS - 1) + "}");
    }

    /** The search words of a backup topic (empty when it is not one). */
    static List<String> pickWords(String id) {
        List<String> out = new ArrayList<>();
        if (!isPicks(id)) return out;
        for (String w : id.substring(PICKS.length()).split(",")) out.add(w);
        return out;
    }

    // ---------------------------------------------------------------- the grid's "For you" order

    /**
     * Where a live goes in "For you": accounts Tj follows, his For You page's lives, round 15: lives TikTok showed beside
     * what he watched (◈), then the backup's picks, then the rest.
     */
    static int rank(int pick, int follow) {
        if (pick == Room.PICK_FOLLOWING || follow > 0) return 0;
        if (pick == Room.PICK_FYP) return 1;
        if (pick == Room.PICK_RELATED) return 2;
        if (pick == Room.PICK_BACKUP) return 3;
        return 4;
    }

    /** The rank of TikLive's own picks (✧) and of the rest (Round 15: 3 and 4; they were 2 and 3). */
    static final int RANK_BACKUP = 3, RANK_REST = 4;

    /** Keeps the first {@code max} entries of a user -> room map (the For You page's order), dropping the rest. */
    static <V> void keepFirst(LinkedHashMap<String, V> m, int max) {
        int i = 0;
        for (java.util.Iterator<Map.Entry<String, V>> it = m.entrySet().iterator(); it.hasNext(); ) {
            it.next();
            if (++i > max) it.remove();
        }
    }
}
