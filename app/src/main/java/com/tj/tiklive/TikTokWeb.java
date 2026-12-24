package com.tj.tiklive;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure helpers (org.json only, no Android) for the parts of tiktok.com that are not LIVE rooms: a creator's profile,
 * their posts (videos and photo posts), account search, follow and chat requests. The phone reads these from the
 * pages and answers its signed-in TikTok page gets (see bridge.js); the tablet reads the compact forms the phone sends.
 *
 * Where the shapes come from (none of it was seen from here against the real site; marked "unproven" in
 * docs/ROUND10_DATA.md): the open-source TikTok-Api project (davidteather/TikTok-Api: api/post/item_list with secUid
 * and cursor, api/search/user/full with keyword and cursor, webapp.user-detail in the page's rehydration data, video
 * downloadAddr/playAddr fetched with the session's cookies and a tiktok.com Referer, and signing a request in the page
 * with window.byted_acrawler.frontierSign), and TikTok-Live-Connector v1 (zerodytrash: POST webcast/room/chat/ with
 * room_id and content, status_code 0 = sent, 20003 = the session expired).
 */
final class TikTokWeb {
    private TikTokWeb() {}

    static final String WEB = "https://www.tiktok.com";

    // ---------------------------------------------------------------- what the phone hands the tablet

    /** A creator's account, live or not. */
    static final class User {
        String id = "", secUid = "", user = "", nick = "", avatar = "", bio = "", roomId = "";
        long followers = -1, following = -1, likes = -1, videos = -1;
        boolean verified, isPrivate;
        /** TikTok's own follow state for the signed-in account: 0 not following, 1 following, 2 friends, 4 requested; -1 unknown. */
        int relation = -1;

        boolean live() { return !roomId.isEmpty() && !"0".equals(roomId); }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id).put("sec", secUid).put("u", user).put("nick", nick).put("avatar", avatar).put("bio", bio)
                        .put("room", roomId).put("fol", followers).put("fing", following).put("likes", likes)
                        .put("vids", videos).put("ver", verified).put("priv", isPrivate).put("rel", relation);
            } catch (Exception ignored) { }
            return o;
        }

        static User fromJson(JSONObject o) {
            User u = new User();
            if (o == null) return u;
            u.id = o.optString("id", "");
            u.secUid = o.optString("sec", "");
            u.user = o.optString("u", "");
            u.nick = o.optString("nick", "");
            u.avatar = o.optString("avatar", "");
            u.bio = o.optString("bio", "");
            u.roomId = o.optString("room", "");
            u.followers = o.optLong("fol", -1);
            u.following = o.optLong("fing", -1);
            u.likes = o.optLong("likes", -1);
            u.videos = o.optLong("vids", -1);
            u.verified = o.optBoolean("ver");
            u.isPrivate = o.optBoolean("priv");
            u.relation = o.optInt("rel", -1);
            return u;
        }
    }

    /** One post: a video, or a photo post (several pictures). */
    static final class Post {
        String id = "", desc = "", cover = "";
        /** Phone only (never sent to the tablet: they need the phone's cookies, so the tablet plays them through /media). */
        String play = "", download = "";
        final List<String> images = new ArrayList<>();
        long plays = -1, likes = -1, comments = -1, created;
        int duration, width, height;
        boolean pinned;

        boolean photo() { return !images.isEmpty(); }

        /** The tablet's form: no video addresses; at most 35 picture addresses. */
        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id).put("desc", desc).put("cover", cover).put("plays", plays).put("likes", likes)
                        .put("cmts", comments).put("dur", duration).put("w", width).put("h", height).put("pin", pinned)
                        .put("at", created).put("video", !play.isEmpty() || !download.isEmpty());
                if (!images.isEmpty()) {
                    JSONArray a = new JSONArray();
                    for (int i = 0; i < images.size() && i < 35; i++) a.put(images.get(i));
                    o.put("imgs", a);
                }
            } catch (Exception ignored) { }
            return o;
        }

        /** Set on the tablet: whether the phone had a video address for it. */
        boolean hasVideo;

        static Post fromJson(JSONObject o) {
            Post p = new Post();
            if (o == null) return p;
            p.id = o.optString("id", "");
            p.desc = o.optString("desc", "");
            p.cover = o.optString("cover", "");
            p.plays = o.optLong("plays", -1);
            p.likes = o.optLong("likes", -1);
            p.comments = o.optLong("cmts", -1);
            p.duration = o.optInt("dur", 0);
            p.width = o.optInt("w", 0);
            p.height = o.optInt("h", 0);
            p.pinned = o.optBoolean("pin");
            p.created = o.optLong("at", 0);
            p.hasVideo = o.optBoolean("video");
            JSONArray a = o.optJSONArray("imgs");
            if (a != null) for (int i = 0; i < a.length(); i++) { String s = a.optString(i, ""); if (!s.isEmpty()) p.images.add(s); }
            return p;
        }
    }

    // ---------------------------------------------------------------- reading TikTok's shapes

    /** The first address in any of TikTok's picture shapes: a string, {urlList}, {url_list}, {UrlList}, or a list of them. */
    static String firstUrl(Object o) {
        if (o == null || o == JSONObject.NULL) return "";
        if (o instanceof String) { String s = (String) o; return s.startsWith("http") ? s : ""; }
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) { String s = firstUrl(a.opt(i)); if (!s.isEmpty()) return s; }
            return "";
        }
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (String k : new String[]{"urlList", "url_list", "UrlList"}) {
                String s = firstUrl(j.opt(k));
                if (!s.isEmpty()) return s;
            }
            for (String k : new String[]{"imageURL", "image_url", "PlayAddr", "playAddr", "url"}) {
                String s = firstUrl(j.opt(k));
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    /** A count TikTok gives as a number or as a string ("statsV2"); -1 when there is none. */
    static long count(JSONObject o, String... keys) {
        if (o == null) return -1;
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof Number) return ((Number) v).longValue();
            if (v instanceof String) {
                try { return Long.parseLong(((String) v).trim()); } catch (NumberFormatException ignored) { }
            }
        }
        return -1;
    }

    private static String str(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            Object v = o.opt(k);
            if (v == null || v == JSONObject.NULL || v instanceof JSONObject || v instanceof JSONArray) continue;
            String s = String.valueOf(v);
            if (!s.isEmpty()) return s;
        }
        return "";
    }

    /** {@code userInfo} of the profile page (webapp.user-detail) or api/user/detail: {user:{...}, stats:{...}}. Null when not one. */
    static User parseUserInfo(JSONObject info) {
        if (info == null) return null;
        JSONObject u = info.optJSONObject("user");
        if (u == null) return null;
        User r = new User();
        r.id = str(u, "id", "uid");
        r.secUid = str(u, "secUid", "sec_uid");
        r.user = str(u, "uniqueId", "unique_id");
        r.nick = str(u, "nickname");
        r.avatar = firstUrl(u.opt("avatarMedium"));
        if (r.avatar.isEmpty()) r.avatar = firstUrl(u.opt("avatarThumb"));
        if (r.avatar.isEmpty()) r.avatar = firstUrl(u.opt("avatarLarger"));
        r.bio = str(u, "signature");
        r.verified = u.optBoolean("verified", false);
        r.isPrivate = u.optBoolean("privateAccount", u.optBoolean("secret", false));
        r.roomId = str(u, "roomId", "room_id");
        if ("0".equals(r.roomId)) r.roomId = "";
        if (u.has("relation")) r.relation = u.optInt("relation", -1);
        JSONObject s = info.optJSONObject("statsV2");
        JSONObject s1 = info.optJSONObject("stats");
        r.followers = pick(count(s, "followerCount"), count(s1, "followerCount"));
        r.following = pick(count(s, "followingCount"), count(s1, "followingCount"));
        r.likes = pick(count(s, "heartCount", "heart"), count(s1, "heartCount", "heart"));
        r.videos = pick(count(s, "videoCount"), count(s1, "videoCount"));
        return r.user.isEmpty() && r.id.isEmpty() ? null : r;
    }

    private static long pick(long a, long b) { return a >= 0 ? a : b; }

    /** The profile's userInfo inside the page's __UNIVERSAL_DATA_FOR_REHYDRATION__ ({__DEFAULT_SCOPE__:{"webapp.user-detail":{userInfo}}}). */
    static JSONObject userInfoFromPage(JSONObject universal) {
        if (universal == null) return null;
        JSONObject scope = universal.optJSONObject("__DEFAULT_SCOPE__");
        JSONObject detail = scope == null ? null : scope.optJSONObject("webapp.user-detail");
        if (detail == null) detail = universal.optJSONObject("webapp.user-detail");
        JSONObject info = detail == null ? null : detail.optJSONObject("userInfo");
        if (info == null) info = universal.optJSONObject("userInfo");
        return info;
    }

    /** An entry of api/search/user/full's user_list ({user_info:{...}}), or the user_info itself. */
    static User parseSearchUser(JSONObject entry) {
        if (entry == null) return null;
        JSONObject u = entry.optJSONObject("user_info");
        if (u == null) u = entry;
        User r = new User();
        r.id = str(u, "uid", "id");
        r.secUid = str(u, "sec_uid", "secUid");
        r.user = str(u, "unique_id", "uniqueId");
        r.nick = str(u, "nickname");
        r.avatar = firstUrl(u.opt("avatar_medium"));
        if (r.avatar.isEmpty()) r.avatar = firstUrl(u.opt("avatar_thumb"));
        if (r.avatar.isEmpty()) r.avatar = firstUrl(u.opt("avatarThumb"));
        r.bio = str(u, "signature");
        r.followers = count(u, "follower_count", "followerCount");
        r.following = count(u, "following_count", "followingCount");
        r.likes = count(u, "total_favorited");
        r.videos = count(u, "aweme_count");
        r.verified = !str(u, "custom_verify", "enterprise_verify_reason").isEmpty() || u.optInt("verification_type", 0) > 0;
        r.roomId = str(u, "room_id", "roomId");
        if ("0".equals(r.roomId)) r.roomId = "";
        if (u.has("follow_status")) r.relation = u.optInt("follow_status", -1);
        return r.user.isEmpty() ? null : r;
    }

    /** api/search/user/full's answer: the accounts in it (at most 60). */
    static List<User> parseUserSearch(JSONObject answer) {
        List<User> out = new ArrayList<>();
        JSONArray a = answer == null ? null : answer.optJSONArray("user_list");
        if (a == null) return out;
        for (int i = 0; i < a.length() && out.size() < 60; i++) {
            User u = parseSearchUser(a.optJSONObject(i));
            if (u != null) out.add(u);
        }
        return out;
    }

    /** One item of api/post/item_list (or the page's ItemModule). Null when it has no id. */
    static Post parseItem(JSONObject it) {
        if (it == null) return null;
        Post p = new Post();
        p.id = str(it, "id", "aweme_id");
        if (p.id.isEmpty()) return null;
        p.desc = str(it, "desc");
        p.created = count(it, "createTime", "create_time");
        if (p.created < 0) p.created = 0;
        p.pinned = it.optBoolean("isPinnedItem", false);
        JSONObject v = it.optJSONObject("video");
        if (v != null) {
            p.cover = firstUrl(v.opt("cover"));
            if (p.cover.isEmpty()) p.cover = firstUrl(v.opt("originCover"));
            p.play = firstUrl(v.opt("playAddr"));
            p.download = firstUrl(v.opt("downloadAddr"));
            if (p.play.isEmpty()) {
                JSONArray br = v.optJSONArray("bitrateInfo");
                if (br != null) p.play = firstUrl(br);
            }
            p.duration = v.optInt("duration", 0);
            p.width = v.optInt("width", 0);
            p.height = v.optInt("height", 0);
        }
        JSONObject ip = it.optJSONObject("imagePost");
        JSONArray imgs = ip == null ? null : ip.optJSONArray("images");
        if (imgs != null) {
            for (int i = 0; i < imgs.length() && p.images.size() < 35; i++) {
                String u = firstUrl(imgs.optJSONObject(i));
                if (!u.isEmpty()) p.images.add(u);
            }
            if (p.cover.isEmpty()) p.cover = firstUrl(ip.opt("cover"));
            if (p.cover.isEmpty() && !p.images.isEmpty()) p.cover = p.images.get(0);
        }
        JSONObject s2 = it.optJSONObject("statsV2");
        JSONObject s = it.optJSONObject("stats");
        p.plays = pick(count(s2, "playCount"), count(s, "playCount"));
        p.likes = pick(count(s2, "diggCount"), count(s, "diggCount"));
        p.comments = pick(count(s2, "commentCount"), count(s, "commentCount"));
        return p;
    }

    /** api/post/item_list's itemList (at most 60 posts). */
    static List<Post> parseItemList(JSONObject answer) {
        List<Post> out = new ArrayList<>();
        JSONArray a = answer == null ? null : answer.optJSONArray("itemList");
        if (a == null && answer != null) a = answer.optJSONArray("items");
        if (a == null) return out;
        for (int i = 0; i < a.length() && out.size() < 60; i++) {
            Post p = parseItem(a.optJSONObject(i));
            if (p != null) out.add(p);
        }
        return out;
    }

    // ---------------------------------------------------------------- building requests the phone's page signs

    /**
     * The parameters every tiktok.com web request carries (taken from a real request the page made, so the device id,
     * screen and language are the page's own). Anything else in the template (paging, the request's own subject,
     * signatures) is left out.
     */
    static final Set<String> COMMON = new HashSet<>(Arrays.asList(
            "aid", "app_language", "app_name", "browser_language", "browser_name", "browser_online", "browser_platform",
            "browser_version", "channel", "cookie_enabled", "device_id", "device_platform", "device_type", "focus_state",
            "history_len", "is_fullscreen", "is_page_visible", "language", "os", "priority_region", "region", "screen_height",
            "screen_width", "tz_name", "user_is_login", "verifyFp", "webcast_language", "data_collection_enabled", "odinId",
            "WebIdLastTime", "webcast_sdk_version", "update_version_code", "version_code", "live_id", "did_rule"));

    private static final Set<String> NEVER = new HashSet<>(Arrays.asList("X-Bogus", "X-Gnarly", "_signature", "msToken", "a_bogus"));

    /** The common parameters of {@code template} (an address the page requested), or TikTok-Api's defaults when there is none. */
    static LinkedHashMap<String, String> commonParams(String template, String ua, String tz) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        int q = template == null ? -1 : template.indexOf('?');
        if (q >= 0) {
            String query = template.substring(q + 1);
            int h = query.indexOf('#');
            if (h >= 0) query = query.substring(0, h);
            for (String part : query.split("&")) {
                int e = part.indexOf('=');
                if (e <= 0) continue;
                String k = part.substring(0, e);
                if (COMMON.contains(k) && !NEVER.contains(k)) out.put(k, part.substring(e + 1));
            }
        }
        if (!out.containsKey("aid")) {
            // No request seen yet: the same set the TikTok-Api project sends (it works from a real browser page too).
            put(out, "aid", "1988");
            put(out, "app_language", "en");
            put(out, "app_name", "tiktok_web");
            put(out, "browser_language", "en-US");
            put(out, "browser_name", "Mozilla");
            put(out, "browser_online", "true");
            put(out, "browser_platform", "Win32");
            put(out, "browser_version", enc(ua == null ? "" : ua.replaceFirst("^Mozilla/", "")));
            put(out, "channel", "tiktok_web");
            put(out, "cookie_enabled", "true");
            put(out, "device_platform", "web_pc");
            put(out, "focus_state", "true");
            put(out, "history_len", "3");
            put(out, "is_fullscreen", "false");
            put(out, "is_page_visible", "true");
            put(out, "os", "windows");
            put(out, "screen_height", "900");
            put(out, "screen_width", "1440");
            put(out, "tz_name", enc(tz == null || tz.isEmpty() ? "America/New_York" : tz));
            put(out, "webcast_language", "en");
        }
        return out;
    }

    private static void put(Map<String, String> m, String k, String v) { if (!m.containsKey(k)) m.put(k, v); }

    static String enc(String s) {
        try { return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20"); } catch (Exception e) { return ""; }
    }

    static String build(String base, Map<String, String> common, String... pairs) {
        StringBuilder b = new StringBuilder(base);
        char sep = base.indexOf('?') >= 0 ? '&' : '?';
        LinkedHashMap<String, String> all = new LinkedHashMap<>(common);
        for (int i = 0; i + 1 < pairs.length; i += 2) all.put(pairs[i], enc(pairs[i + 1]));
        for (Map.Entry<String, String> e : all.entrySet()) {
            b.append(sep).append(e.getKey()).append('=').append(e.getValue());
            sep = '&';
        }
        return b.toString();
    }

    /** Round 12 F28: one account's details (TikTok-Api: uniqueId), asked when the profile page gave none. */
    static String userDetailUrl(Map<String, String> common, String uniqueId) {
        return build(WEB + "/api/user/detail/", common, "uniqueId", uniqueId);
    }

    /** More of a creator's posts (TikTok-Api: secUid, count, cursor). */
    static String itemListUrl(Map<String, String> common, String secUid, String cursor) {
        return build(WEB + "/api/post/item_list/", common, "secUid", secUid, "count", "30", "cursor",
                cursor == null || cursor.isEmpty() ? "0" : cursor, "coverFormat", "2");
    }

    /** Round 23: the signed-in account's For You list (TikTok-Api: api/recommend/item_list, from_page=fyp, count). */
    static String recommendUrl(Map<String, String> common) {
        return build(WEB + "/api/recommend/item_list/", common, "from_page", "fyp", "count", "30");
    }

    /** More accounts for a search (TikTok-Api: keyword, cursor, from_page=search, search_id from the last answer). */
    static String userSearchUrl(Map<String, String> common, String q, String cursor, String searchId) {
        if (searchId == null || searchId.isEmpty())
            return build(WEB + "/api/search/user/full/", common, "keyword", q, "cursor", cursor == null ? "0" : cursor, "from_page", "search");
        return build(WEB + "/api/search/user/full/", common, "keyword", q, "cursor", cursor == null ? "0" : cursor, "from_page", "search",
                "search_id", searchId);
    }

    /**
     * Follow (on) or unfollow (off): the request the profile page's own button makes, as written down by people who
     * watched it (action_type 1/0, user_id, sec_user_id, from 18, type 1). The phone's page signs it. Unproven.
     */
    static String followUrl(Map<String, String> common, String userId, String secUid, boolean on) {
        return build(WEB + "/api/commit/follow/user/", common, "action_type", on ? "1" : "0", "channel_id", "0", "from", "18",
                "from_pre", "0", "type", "1", "user_id", userId, "sec_user_id", secUid);
    }

    /**
     * A chat message as TikTok's own live page asks for it (round 24; public projects that watched the page, December 2026):
     * POST webcast/room/chat/ on {@code host} (the webcast host the page itself uses: webcast.us.tiktok.com for a US account),
     * the message in the address and again in a JSON body ({@link #chatBody}). {@code now}: System.currentTimeMillis().
     */
    static String chatUrl(String host, Map<String, String> common, String roomId, String text, long now) {
        String h = host == null || host.isEmpty() ? "https://webcast.tiktok.com" : host;
        return build(h + "/webcast/room/chat/", common, "room_id", roomId, "content", text, "emotes_with_index", "", "input_type", "0",
                "client_start_timestamp_millisecond", Long.toString(now));
    }

    /** The JSON body that goes with {@link #chatUrl}. */
    static String chatBody(String roomId, String text, long now) {
        try {
            return new JSONObject().put("room_id", roomId).put("content", text).put("emotes_with_index", "").put("input_type", 0)
                    .put("client_start_timestamp_millisecond", now).toString();
        } catch (Exception e) { return "{}"; }
    }

    // ---------------------------------------------------------------- reading what TikTok said

    /** TikTok's own words in an answer (data.prompts, data.message, status_msg, message, extra.description), cut to 100. */
    static String tiktokWords(JSONObject o) {
        if (o == null) return "";
        JSONObject d = o.optJSONObject("data");
        JSONObject x = o.optJSONObject("extra");
        String s = str(d, "prompts", "message", "description");
        if (s.isEmpty()) s = str(o, "status_msg", "statusMsg", "message", "prompts");
        if (s.isEmpty()) s = str(x, "description", "message");
        if ("success".equalsIgnoreCase(s) || "ok".equalsIgnoreCase(s)) s = "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 100 ? s.substring(0, 100) : s;
    }

    /** The status code in an answer (status_code, statusCode), or Integer.MIN_VALUE when there is none. */
    static int statusCode(JSONObject o) {
        if (o == null) return Integer.MIN_VALUE;
        if (o.has("status_code")) return o.optInt("status_code", Integer.MIN_VALUE);
        if (o.has("statusCode")) return o.optInt("statusCode", Integer.MIN_VALUE);
        return Integer.MIN_VALUE;
    }

    /**
     * What a chat request's answer means: "sent"; "not-signed-in" (TikTok's 20003: no session); "rejected:CODE:words";
     * "empty" (HTTP 200 with no body: TikTok refused the request itself, it was not posted); "http:CODE"; "unknown"
     * (no answer: it may have been posted, so nothing is tried again). Pure, unit-tested.
     */
    static String chatResult(int http, String body) {
        if (http <= 0) return "unknown";
        // A server error can come after TikTok's chat already took the message (review L7): it may have been posted.
        if (http >= 500) return "unknown";
        String b = body == null ? "" : body.trim();
        if (http == 200 && b.isEmpty()) return "empty";
        JSONObject o = null;
        try { if (b.startsWith("{")) o = new JSONObject(b); } catch (Exception ignored) { }
        if (o == null) return http == 200 ? "bad-answer" : "http:" + http;
        int code = statusCode(o);
        if (code == 0) return "sent";
        if (code == 20003) return "not-signed-in";
        // TikTok's answer with no status at all: nobody can tell what happened, so it is never followed by another way.
        if (code == Integer.MIN_VALUE) return http == 200 ? "unknown" : "http:" + http;
        String w = tiktokWords(o).replace(':', ' ');
        return "rejected:" + code + (w.isEmpty() ? "" : ":" + w);
    }

    /**
     * Whether a chat result means the message may be in the live now (then the same text is never sent again at once). Round
     * 24: also "went" (the page's box emptied, TikTok's answer was not seen), "no-word" (TikTok answered the page's own
     * request with nothing) and "check-after" (TikTok showed a check once the message was on its way).
     */
    static boolean chatMayHavePosted(String result) {
        return "sent".equals(result) || "unknown".equals(result) || "went".equals(result) || "no-word".equals(result) || "check-after".equals(result);
    }

    /**
     * Round 24: whether the page's chat box positively sent nothing, so the phone may ask TikTok itself, once: there was no box
     * to type in, or after every way the box still held the words and nothing was seen on its way ("typed"). When TikTok said
     * something beside the box ("typed:words", for example too fast) that is its answer, and nothing more is tried. Pure.
     */
    static boolean boxSentNothing(String result) {
        return result == null || "typed".equals(result) || "no-box".equals(result) || result.startsWith("box-off");
    }

    /**
     * Round 24: the result once the page is known to show TikTok's check ({@code check}): "check" when nothing was posted,
     * "check-after" when the message was on its way (TikTok's page may send it by itself once the check is passed). A message
     * TikTok took ("sent"), and a clear refusal of the message itself, stay as they are. Pure, unit-tested.
     */
    static String withCheck(String result, boolean check) {
        if (!check || result == null || "sent".equals(result) || result.startsWith("rejected:") || "not-signed-in".equals(result)) return result;
        return chatMayHavePosted(result) ? "check-after" : "check";
    }

    /**
     * Round 24: the page's own chat request in words for the log: where it went, the names of its address parameters, body
     * fields and headers (never a value). {@code shape}: bridge.js shapeOf. Pure, unit-tested.
     */
    static String chatShape(String url, String shape) {
        StringBuilder b = new StringBuilder();
        String u = url == null ? "" : url;
        int q = u.indexOf('?');
        b.append(q < 0 ? u : u.substring(0, q));
        if (q >= 0) {
            b.append(" address:");
            String query = u.substring(q + 1);
            int n = 0;
            for (String part : query.split("&")) {
                int e = part.indexOf('=');
                String k = e < 0 ? part : part.substring(0, e);
                if (!k.isEmpty() && k.length() <= 50 && n++ < 60) b.append(' ').append(k);
            }
        }
        try {
            JSONObject o = new JSONObject(shape == null || shape.isEmpty() ? "{}" : shape);
            b.append("; ").append(o.optString("via")).append(' ').append(o.optString("m")).append(", ").append(o.optString("kind")).append(" body:");
            JSONArray k = o.optJSONArray("keys"), h = o.optJSONArray("heads");
            for (int i = 0; k != null && i < k.length(); i++) b.append(' ').append(k.optString(i));
            if (h != null && h.length() > 0) { b.append("; headers:"); for (int i = 0; i < h.length(); i++) b.append(' ').append(h.optString(i)); }
        } catch (Exception ignored) { }
        return b.length() > 1200 ? b.substring(0, 1200) : b.toString();
    }

    /** Round 24: a chat answer for the log: TikTok's code, its words and the names of what it sent, never a value beside them. */
    static String chatAnswerText(int http, String body) {
        String b = body == null ? "" : body.trim();
        StringBuilder s = new StringBuilder("http ").append(http);
        if (b.isEmpty()) return s.append(", empty").toString();
        JSONObject o;
        try { o = new JSONObject(b); } catch (Exception e) { return s.append(", ").append(b.length()).append(" characters, not JSON").toString(); }
        int c = statusCode(o);
        String w = tiktokWords(o);
        s.append(c == Integer.MIN_VALUE ? ", no status_code" : ", status_code " + c).append(w.isEmpty() ? "" : " (" + w + ")");
        JSONObject d = o.optJSONObject("data");
        if (d != null) {
            s.append(", data:");
            int n = 0;
            for (java.util.Iterator<String> it = d.keys(); it.hasNext() && n++ < 20; ) s.append(' ').append(it.next());
        }
        return s.toString();
    }

    /** A follow request's answer: "following" / "not-following" / "requested" / "not-signed-in" / "rejected:CODE:words" / ... */
    static String followResult(int http, String body, boolean wanted) {
        if (http <= 0) return "unknown";
        String b = body == null ? "" : body.trim();
        if (http == 200 && b.isEmpty()) return "empty";
        JSONObject o = null;
        try { if (b.startsWith("{")) o = new JSONObject(b); } catch (Exception ignored) { }
        if (o == null) return http == 200 ? "bad-answer" : "http:" + http;
        int code = statusCode(o);
        if (code == 8 || code == 20003) return "not-signed-in";
        if (code != 0 && code != Integer.MIN_VALUE) {
            String w = tiktokWords(o).replace(':', ' ');
            return "rejected:" + code + (w.isEmpty() ? "" : ":" + w);
        }
        int fs = o.optInt("follow_status", -1);
        if (fs < 0) return code == 0 ? (wanted ? "following" : "not-following") : "bad-answer";
        return fs == 4 ? "requested" : fs > 0 ? "following" : "not-following";
    }

    /** Round 16 (F5 a): an answer that says nothing either way (TikTok's empty 200, or text that is not JSON). */
    static boolean followUnreadable(String r) { return "empty".equals(r) || "bad-answer".equals(r); }

    /** What the profile page's follow button says: 1 following (Following, Friends, Requested...), 0 not following, -1 unknown. */
    static int buttonFollowState(String text) {
        String t = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) return -1;
        if (t.startsWith("following") || t.startsWith("friends") || t.startsWith("requested") || t.startsWith("unfollow")
                || t.equals("message")) return 1;
        if (t.startsWith("follow")) return 0;           // "Follow", "Follow back"
        return -1;
    }

    /** As {@link #buttonFollowState(String)}, with the button's data-e2e name: an "unfollow-button" means following. */
    static int buttonFollowState(String text, String e2e) {
        if (e2e != null && e2e.trim().equalsIgnoreCase("unfollow-button")) return 1;
        return buttonFollowState(text);
    }

    /**
     * Before a follow: 1 already following (TikTok's relation, or the profile's own button, says so: then nothing is
     * touched), 0 positively not following, -1 nobody can tell. Any sign of following wins, so a follow the owner made by
     * hand is never taken for TikLive's own (review M4). {@code relation}: TikTok's relation from the profile's data
     * (0, 1, 2 friends, 4 requested; -1 unknown). {@code button}: {@link #buttonFollowState}. Pure, unit-tested.
     */
    static int stateBeforeFollow(int relation, int button) {
        if (relation == 1 || relation == 2 || relation == 4 || button == 1) return 1;
        if (relation == 0 || button == 0) return 0;
        return -1;
    }

    /**
     * A follow's result as the tablet records it. TikLive may later undo only a follow it made itself, so "-new" is added
     * when the account was positively not followed before ({@code stateBefore} 0), "-unsure" when nobody could tell (the
     * tablet then never unfollows it). Other results pass through. Pure, unit-tested.
     */
    static String followOutcome(String result, int stateBefore) {
        if (!"following".equals(result) && !"requested".equals(result)) return result;
        return result + (stateBefore == 0 ? "-new" : "-unsure");
    }

    /** Whether the tablet may record a follow as TikLive's own (so removing the favorite later unfollows it). */
    static boolean followMadeByApp(String result) {
        return "following-new".equals(result) || "requested-new".equals(result);
    }

    /** TikTok's relation after a follow result (1 following, 4 requested, 0 not following); {@code old} when it says nothing. */
    static int relationAfter(String result, int old) {
        if (result == null) return old;
        if (result.startsWith("following")) return 1;
        if (result.startsWith("requested")) return 4;
        if (result.equals("not-following")) return 0;
        return old;
    }

    // ---------------------------------------------------------------- which page is open (review H1, M1)

    private static String handle(String user) {
        String s = user == null ? "" : user.trim();
        while (s.startsWith("@")) s = s.substring(1);
        return s.toLowerCase(Locale.ROOT);
    }

    /** The address without its query and fragment (so a character a query may hold never spoils reading the rest). */
    private static String noQuery(String url) {
        String u = url.trim();
        int cut = u.length();
        for (char ch : new char[]{'?', '#'}) { int i = u.indexOf(ch); if (i >= 0 && i < cut) cut = i; }
        return u.substring(0, cut);
    }

    /** The path of a tiktok.com (https) address, decoded, in lower case, without a trailing "/"; "" for any other. */
    private static String tiktokPath(String url) {
        if (url == null) return "";
        try {
            String base = noQuery(url);
            if (!LoginGuard.trustedHost(base)) return "";
            String p = new java.net.URI(base).getPath();
            if (p == null) return "";
            while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
            return p.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    /** Whether {@code url} is {@code user}'s own profile page on tiktok.com (any case; a trailing "/" or a query allowed). */
    static boolean isProfileOf(String url, String user) {
        String h = handle(user);
        return !h.isEmpty() && tiktokPath(url).equals("/@" + h);
    }

    /** Whether {@code url} is {@code user}'s own live page on tiktok.com ("/@user/live", any case). */
    static boolean isLiveOf(String url, String user) {
        String h = handle(user);
        return !h.isEmpty() && tiktokPath(url).equals("/@" + h + "/live");
    }

    // ---------------------------------------------------------------- not asking TikTok too much (review: the shared back-off)

    /**
     * One shared pause for what TikLive asks TikTok for by itself beyond opening a page: more lives (the feed repeat),
     * more posts, more accounts, follows and profile pages. After TikTok answers 403/429 or shows a check (captcha),
     * none of those is asked for 10 minutes, so the owner's account is not flagged; a refusal within 30 minutes of the
     * last pause doubles it (20, 40, 60 minutes at most). A refusal while it pauses keeps it going at least that long
     * again. Times are the phone's elapsedRealtime, passed in, so it is unit-tested. Not thread-safe: hold a lock.
     */
    static final class Backoff {
        static final long BASE_MS = 10 * 60_000L, MAX_MS = 60 * 60_000L, SOON_MS = 30 * 60_000L;
        private long until, length;
        private String why = "";
        /** Round 12 F3: a check showed while this pause lasts (passing it then ends a "too many" pause too). */
        private boolean checkSeen;

        void refuse(long now, String reason) {
            String r = reason == null ? "" : reason;
            if (now < until) {                                         // already pausing: at least as long again from now
                until = Math.max(until, now + length);
                if (why.isEmpty()) why = r;
                if ("check".equals(r)) checkSeen = true;
                return;
            }
            boolean soon = length > 0 && now - until < SOON_MS;       // refused again soon after the last pause ended
            length = soon ? Math.min(MAX_MS, length * 2) : BASE_MS;
            until = now + length;
            why = r;
            checkSeen = "check".equals(r);
        }

        boolean checkSeen() { return checkSeen; }

        /**
         * Round 12 F6: the owner's own first profile page (or first accounts page) may still open during a "too many"
         * pause, at most once per 20 s, never when a check is part of the pause. Pure.
         */
        static boolean mayOpenPage(String why, boolean checkSeen, long now, long lastOwnPageAt) {
            return why != null && why.startsWith("http:") && !checkSeen && now - lastOwnPageAt >= OWN_PAGE_GAP_MS;
        }
        static final long OWN_PAGE_GAP_MS = 20_000;

        boolean active(long now) { return now < until; }
        long leftMs(long now) { return Math.max(0, until - now); }
        String why() { return why; }

        /** The owner passed TikTok's check by hand on the phone: go on now (a refusal soon after still doubles). */
        void clear(long now) { until = Math.min(until, now); why = ""; checkSeen = false; }
    }

    /** What the tablet is told while the pause lasts ({@code why}: "check" or "http:403" / "http:429"). Pure. */
    static String backoffWords(String why, long leftMs) {
        long min = Math.max(1, (leftMs + 59_999) / 60_000);
        boolean check = "check".equals(why);
        String cause = check ? "TikTok showed a check (captcha) on the phone"
                : why != null && why.startsWith("http:") ? "TikTok answered the phone with “too many” or “not allowed” (" + why.substring(5) + ")"
                : "TikTok refused the phone";
        return cause + ", so TikLive waits " + min + " more minute" + (min == 1 ? "" : "s")
                + " before opening profiles, searching accounts or following, so your account is not flagged."
                + (check ? " To go on now, pass the check by hand: tap the notice on the tablet, or on the phone open TikLive, tap Show TikTok page and hide the page again." : "");
    }

    /**
     * A short memory of answers by key (one press's id, or a creator and a message): at most {@code max} entries, each
     * kept {@code ttlMs}. Used so the same press is never acted on twice (review M2). Times are passed in (unit-tested).
     * Not thread-safe: callers hold their own lock.
     */
    static final class Recent {
        private final int max;
        private final long ttl;
        private final LinkedHashMap<String, Object[]> m = new LinkedHashMap<>();

        Recent(int max, long ttlMs) { this.max = Math.max(1, max); this.ttl = ttlMs; }

        void put(String key, String value, long now) {
            if (key == null || key.isEmpty()) return;
            m.remove(key);
            m.put(key, new Object[]{now, value});
            while (m.size() > max) m.remove(m.keySet().iterator().next());
        }

        String get(String key, long now) {
            if (key == null || key.isEmpty()) return null;
            Object[] e = m.get(key);
            if (e == null) return null;
            if (now - (Long) e[0] > ttl) { m.remove(key); return null; }
            return (String) e[1];
        }

        void clear() { m.clear(); }
    }

    /** The memory key for one creator's message (the same words to the same live). */
    static String chatKey(String user, String text) {
        return handle(user) + "\n" + (text == null ? "" : text.trim());
    }

    /**
     * Where a media redirect goes ({@code location} read against {@code current}), or null when it leaves TikTok's own
     * file hosts or is not an address: checked before it is asked, so the phone's TikTok cookies never go anywhere else
     * (review L1). Pure.
     */
    static String nextHop(String current, String location) {
        if (location == null || location.trim().isEmpty()) return null;
        try {
            String next = new java.net.URL(new java.net.URL(current), location.trim()).toString();
            return mediaHostAllowed(next) ? next : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- following, media

    /** A source whose rooms are the signed-in account's followed lives (its address says "follow"; unproven). */
    static boolean isFollowingSource(String url) {
        return url != null && url.toLowerCase(Locale.ROOT).contains("follow");
    }

    /**
     * Hosts the phone may fetch a post's video or picture from for the tablet: TikTok's own CDNs only, so the relay can
     * never be used to fetch anything else.
     */
    static boolean mediaHostAllowed(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            if (!"https".equals(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase(Locale.ROOT);
            for (String ok : new String[]{"tiktok.com", "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokv.com",
                    "tiktokv.us", "tiktokv.eu", "ibyteimg.com", "ibytedtos.com", "byteoversea.com", "muscdn.com", "akamaized.net"}) {
                if (h.equals(ok) || h.endsWith("." + ok)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** "bytes=A-B" / "bytes=A-": {A, B or -1}; null when absent or not one simple range. */
    static long[] parseRange(String header) {
        if (header == null) return null;
        String h = header.trim().toLowerCase(Locale.ROOT);
        if (!h.startsWith("bytes=") || h.indexOf(',') >= 0) return null;
        String r = h.substring(6).trim();
        int d = r.indexOf('-');
        if (d <= 0) return null;
        try {
            long a = Long.parseLong(r.substring(0, d).trim());
            String e = r.substring(d + 1).trim();
            long b = e.isEmpty() ? -1 : Long.parseLong(e);
            if (a < 0 || (b >= 0 && b < a)) return null;
            return new long[]{a, b};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** "1.2M", "34K", "980" (as the live viewer counts). */
    static String shortCount(long n) { return n < 0 ? "?" : Room.viewersText(n); }
}
