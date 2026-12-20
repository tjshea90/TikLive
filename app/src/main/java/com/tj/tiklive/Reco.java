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
            if (t.matches("[a-z0-9]{3,20}") && !ok.contains(t)) ok.add(t);
            if (ok.size() >= MAX_PICK_WORDS) break;
        }
        return ok.isEmpty() ? null : PICKS + String.join(",", ok);
    }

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

    /** Where a live goes in "For you": accounts Tj follows, then his For You page's lives, then the backup's picks, then the rest. */
    static int rank(int pick, int follow) {
        if (pick == Room.PICK_FOLLOWING || follow > 0) return 0;
        if (pick == Room.PICK_FYP) return 1;
        if (pick == Room.PICK_BACKUP) return 2;
        return 3;
    }

    /** Keeps the first {@code max} entries of a user -> room map (the For You page's order), dropping the rest. */
    static <V> void keepFirst(LinkedHashMap<String, V> m, int max) {
        int i = 0;
        for (java.util.Iterator<Map.Entry<String, V>> it = m.entrySet().iterator(); it.hasNext(); ) {
            it.next();
            if (++i > max) it.remove();
        }
    }
}
