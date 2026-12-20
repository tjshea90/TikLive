package com.tj.tiklive;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lookups TikTok answers without a login or a signature (as used by the open-source TikTok LIVE libraries):
 * api-live/user/room by @name, webcast room/info by room id, and the @name/live page's SIGI_STATE as a fallback.
 * These are cheap JSON reads, so the tablet runs them itself; the browsing feed and search need the phone helper.
 */
public final class TikTokApi {
    private static final int TIMEOUT = 10000;
    private static final String WEB = "https://www.tiktok.com";
    private static final String WEBCAST = "https://webcast.tiktok.com/webcast";
    private static final String BASE_PARAMS = "aid=1988&app_name=tiktok_web&device_platform=web_pc&app_language=en"
            + "&browser_language=en-US&browser_name=Mozilla&browser_platform=Win32&cookie_enabled=true"
            + "&browser_online=true&user_is_login=false&webcast_language=en";

    private TikTokApi() {}

    /**
     * How long one call may still take: the usual timeout, or what is left of the caller's budget. Throws when almost
     * nothing is left, so a lookup the tablet has already given up on does not go on asking TikTok.
     */
    static int budget(long remainingMs) throws IOException {
        if (remainingMs < 1500) throw new IOException("TikTok is slow");
        return (int) Math.min(TIMEOUT, remainingMs);
    }

    /** {@code deadline} is an elapsedRealtime() time, or 0 for no deadline. */
    private static int left(long deadline) throws IOException {
        return deadline == 0 ? TIMEOUT : budget(deadline - SystemClock.elapsedRealtime());
    }

    /** TikTok says there is no account with this name (so there is nothing more to look up). */
    public static final class NotFound extends IllegalStateException {
        NotFound(String m) { super(m); }
    }

    /** A room for this @name: live with addresses, or status 4 when not live. Throws when TikTok would not say. */
    public static Room byUser(String user) throws Exception { return byUser(user, 0); }

    public static Room byUser(String user, long deadline) throws Exception { return byUser(user, deadline, false); }

    /**
     * {@code liveIsEnough} (round 14 F6): the caller only needs to know whether the creator is live (the favorites check,
     * the search's @name fallback). Then a "live" from api-live is kept when room/info refuses the details (it throws for
     * signed-out lookups now), instead of being thrown away for a ~0.5 MB live-page download that seldom has them; a tap
     * on the card looks the streams up through /room as before.
     */
    public static Room byUser(String user, long deadline, boolean liveIsEnough) throws Exception {
        user = Prefs.cleanUser(user);
        if (user.isEmpty()) throw new IllegalArgumentException("no name");
        Exception first = null;
        try {
            Net.Resp r = Net.get(WEB + "/api-live/user/room/?" + BASE_PARAMS + "&uniqueId=" + Net.enc(user)
                    + "&sourceType=54", left(deadline), true);
            JSONObject j = new JSONObject(r.body);
            if ("user_not_found".equals(j.optString("message"))) throw new NotFound("No such TikTok name");
            JSONObject data = j.optJSONObject("data");
            Room room = data == null ? null : Room.parseAny(data);
            if (room != null) {
                if (room.user.isEmpty()) room.user = user;
                if (room.status == 2 && !room.hasStreams() && !room.roomId.isEmpty()) {
                    try {
                        Room full = byRoomId(room.roomId, deadline);
                        if (full.hasStreams()) return keepNames(full, room);
                    } catch (Exception e) {
                        if (!liveIsEnough) throw e;
                        Diag.log("api-live @" + user + ": live, room/info gave no details (" + e.getMessage() + ")");
                    }
                }
                Diag.log("api-live @" + user + ": status " + room.status + ", " + room.streams.size() + " streams");
                if (room.status != 0) return room;
            } else {
                Diag.log("api-live @" + user + ": " + r.code + " " + trim(r.body));
            }
        } catch (NotFound e) {
            throw e;
        } catch (Exception e) {
            first = e;
            Diag.log("api-live @" + user + " failed: " + e);
        }
        Room page = fromLivePage(user, deadline);
        if (page != null) return page;
        if (first != null) throw first;
        throw new IllegalStateException("TikTok did not answer for @" + user);
    }

    public static Room byRoomId(String roomId) throws Exception { return byRoomId(roomId, 0); }

    public static Room byRoomId(String roomId, long deadline) throws Exception {
        Net.Resp r = Net.get(WEBCAST + "/room/info/?" + BASE_PARAMS + "&room_id=" + Net.enc(roomId), left(deadline), true);
        JSONObject j = new JSONObject(r.body);
        JSONObject data = j.optJSONObject("data");
        Room room = data == null ? null : Room.parseAny(data);
        if (room == null) {
            Diag.log("room/info " + roomId + ": " + r.code + " " + trim(r.body));
            throw new IllegalStateException("TikTok gave no details for that live");
        }
        if (room.roomId.isEmpty()) room.roomId = roomId;
        Diag.log("room/info " + roomId + ": status " + room.status + ", " + room.streams.size() + " streams");
        return room;
    }

    private static Room fromLivePage(String user, long deadline) {
        try {
            Net.Resp r = Net.get(WEB + "/@" + Net.enc(user) + "/live", left(deadline), true);
            Matcher m = Pattern.compile("<script id=\"SIGI_STATE\" type=\"application/json\">(.*?)</script>",
                    Pattern.DOTALL).matcher(r.body);
            if (!m.find()) {
                Diag.log("live page @" + user + ": " + r.code + ", no SIGI_STATE"
                        + (r.body.contains("captcha") ? " (captcha)" : ""));
                return null;
            }
            JSONObject sigi = new JSONObject(m.group(1));
            JSONObject info = sigi.optJSONObject("LiveRoom");
            if (info != null) info = info.optJSONObject("liveRoomUserInfo");
            Room room = Room.parseAny(info);
            if (room == null) return null;
            if (room.user.isEmpty()) room.user = user;
            if (room.status == 2 && !room.hasStreams() && !room.roomId.isEmpty()) {
                try { return keepNames(byRoomId(room.roomId, deadline), room); } catch (Exception ignored) { }
            }
            Diag.log("live page @" + user + ": status " + room.status + ", " + room.streams.size() + " streams");
            return room;
        } catch (Exception e) {
            Diag.log("live page @" + user + " failed: " + e);
            return null;
        }
    }

    private static Room keepNames(Room full, Room names) {
        if (full.user.isEmpty()) full.user = names.user;
        if (full.nick.isEmpty()) full.nick = names.nick;
        if (full.title.isEmpty()) full.title = names.title;
        if (full.viewers < 0) full.viewers = names.viewers;
        if (full.status == 0) full.status = names.status;
        return full;
    }

    /** What a shared text or link points at: a {@code @name} or a {@code #roomId}, or "" when nothing fits. */
    public static String targetFromText(String text) throws Exception {
        if (text == null) return "";
        Matcher m = Pattern.compile("https?://[^\\s]+").matcher(text);
        String url = m.find() ? m.group() : "";
        if (url.isEmpty()) {
            String trimmed = text.trim();
            // Plain words ("hello there") are not a name; "@name please" and a bare name still are.
            if (Pattern.compile("\\s").matcher(trimmed).find() && !trimmed.startsWith("@")) return "";
            String u = Prefs.cleanUser(text);
            return u.matches("[A-Za-z0-9._]{2,}") ? "@" + u : "";
        }
        String t = targetFromUrl(url);
        if (!t.isEmpty()) return t;
        if (isTikTokHost(url)) {          // vm.tiktok.com / vt.tiktok.com short links
            String fin = Net.finalUrl(url, TIMEOUT);
            Diag.log("share link went to " + fin);
            return targetFromUrl(fin);
        }
        return "";
    }

    /** True only when the link's own host is tiktok.com or one of its subdomains. */
    static boolean isTikTokHost(String url) {
        try {
            String h = new java.net.URL(url).getHost().toLowerCase(java.util.Locale.ROOT);
            return h.equals("tiktok.com") || h.endsWith(".tiktok.com");
        } catch (Exception e) {
            return false;
        }
    }

    static String targetFromUrl(String url) {
        Matcher room = Pattern.compile("[?&](?:room_id|roomId)=(\\d{6,})").matcher(url);
        if (room.find()) return "#" + room.group(1);
        Matcher user = Pattern.compile("tiktok\\.com/@([A-Za-z0-9._]+)").matcher(url);
        if (user.find()) return "@" + user.group(1);
        return "";
    }

    /** "@name" or "#roomId" to a room. */
    public static Room resolve(String target) throws Exception { return resolve(target, 0); }

    public static Room resolve(String target, long deadline) throws Exception {
        if (target.startsWith("#")) return byRoomId(target.substring(1), deadline);
        return byUser(target.startsWith("@") ? target.substring(1) : target, deadline);
    }

    /** A short, safe piece of an answer for the log. */
    static String shortBody(String s) { return trim(s == null ? "" : s); }

    private static String trim(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ');
        return s.length() > 160 ? s.substring(0, 160) + "..." : s;
    }
}
