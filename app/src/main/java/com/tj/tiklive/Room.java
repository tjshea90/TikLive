package com.tj.tiklive;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * One TikTok LIVE room and the stream addresses TikTok gave for it.
 *
 * TikTok hands out room data in a few shapes (all read by {@link #parseAny}):
 * - webcast room/info and the LIVE feed: {id_str, title, owner{display_id, nickname}, user_count, status, stream_url{...}}
 * - api-live/user/room and the page's SIGI_STATE: {user{uniqueId, nickname, roomId, status}, liveRoom{title, streamData, ...}}
 * stream_url holds the addresses either as live_core_sdk_data.pull_data.stream_data (a JSON string with one entry per
 * quality: origin, uhd, hd, sd, ld, ao) or as the older flv_pull_url map (FULL_HD1, HD1, SD1, SD2) and hls_pull_url.
 * status 2 is live; 4 is ended.
 */
public final class Room {
    public String roomId = "";
    public String user = "";      // the @name, without the @
    public String nick = "";
    public String title = "";
    public long viewers = -1;
    public int status = 0;        // 0 unknown, 2 live, 4 ended
    public String cover = "";
    public final List<Stream> streams = new ArrayList<>();
    /** Phone only: SystemClock.elapsedRealtime() when the helper last saw this room (kept lists drop old ones). */
    public long seenAt;
    /** What TikTok says of the creator when it says anything: 0 unknown, 1 male, 2 female (only used if the owner asks). */
    public int gender;
    /**
     * Phone, signed in: TikTok's follow state of the signed-in account for this creator, from the room's
     * owner.follow_info.follow_status (0 not following, 1 following, 2 friends); 0 when TikTok does not say.
     */
    public int follow;
    /**
     * Round 13: why the account recommends this live (0 none). Set by the phone on lives from Tj's own TikTok account
     * (accounts he follows, his For You page) and on the backup's own picks; carried to the tablet ("pk").
     */
    public int pick;
    static final int PICK_NONE = 0, PICK_FOLLOWING = 1, PICK_FYP = 2, PICK_BACKUP = 3;
    /** The quality the phone trimmed the streams for (toJson(q)), or -1 when they are all there. */
    public int fq = -1;
    private String normCache, rawCache;     // title + names, ready for topic matching (worked out once)
    private int guessCache = -1;            // femaleGuess(), worked out once

    /**
     * A guess, from the display name and @name only, that the creator is a woman (words such as "girl", "queen",
     * "her", or emoji such as 💅 👸 🎀 ♀). Used only when the owner turns it on, only to order "♀ first", and shown
     * as a dim "♀?": it is often wrong, so it never hides anyone and never marks anyone.
     */
    public boolean femaleGuess() {
        if (guessCache < 0) guessCache = guessFemale(nick, user) ? 1 : 0;
        return guessCache == 1;
    }

    private static final String[] GUESS_EMOJI = {"💅", "👸", "💄", "👗", "🎀", "💃", "👩", "🙋‍♀", "💁‍♀", "🧚‍♀", "♀", "👠", "👛", "🌸"};
    private static final java.util.regex.Pattern GUESS_WORDS = java.util.regex.Pattern.compile(
            "(^|[^a-z])(girl|girly|girlie|gurl|queen|princess|lady|miss|mrs|sis|mama|mommy|momma|wife|gal|she|her|chica|reina|"
                    + "babygirl|bbygirl|goddess|diva|barbie|mami|hermosa|bella)(s)?($|[^a-z])");

    static boolean guessFemale(String nick, String user) {
        String n = (nick == null ? "" : nick) + " " + (user == null ? "" : user);
        for (String e : GUESS_EMOJI) if (n.contains(e)) return true;
        String l = n.toLowerCase(java.util.Locale.ROOT).replace('_', ' ').replace('.', ' ');
        return GUESS_WORDS.matcher(l).find();
    }

    /** Title and names, normalised for {@link Topics#matchesNorm} (cached). */
    String normText() {
        if (normCache == null) normCache = Topics.normText(title + " " + nick + " " + user);
        return normCache;
    }

    /** Title and names in lower case (hashtags and emoji are matched in this; cached). */
    String rawText() {
        if (rawCache == null) rawCache = (title + " " + nick + " " + user).toLowerCase(java.util.Locale.ROOT);
        return rawCache;
    }

    public static final class Stream {
        public String quality = "";  // origin, uhd, hd, sd, ld, FULL_HD1, HD1, SD1, SD2, hls
        public String flv = "";
        public String hls = "";
        public String codec = "";    // h264, h265 or "" when TikTok does not say
        public int width, height;    // 0 when TikTok does not say
        public long bitrate;

        int shortSide() {
            if (width > 0 && height > 0) return Math.min(width, height);
            switch (quality) {
                case "origin": case "uhd": case "FULL_HD1": return 1080;
                case "hd": case "HD1": return 720;
                case "sd": case "SD1": return 480;
                case "ld": case "SD2": return 360;
                default: return 0;
            }
        }

        boolean isHevc() { return codec.contains("265") || codec.contains("hevc") || codec.contains("bytevc1"); }
    }

    /** One way to play the room: an address and whether it is HLS (else FLV). */
    public static final class Source {
        public final String url;
        public final boolean hls;
        public final String label;
        public final int shortSide;     // the picture's short side (0 when TikTok does not say)
        Source(String url, boolean hls, String label) { this(url, hls, label, 0); }
        Source(String url, boolean hls, String label, int shortSide) { this.url = url; this.hls = hls; this.label = label; this.shortSide = shortSide; }
        @Override public String toString() { return label; }
    }

    /** Most viewers first; a room whose count TikTok did not give (-1) goes last. Used with a stable sort. */
    static final java.util.Comparator<Room> BY_VIEWERS = (a, b) -> Long.compare(b.viewers, a.viewers);

    /** Fewest viewers first (smaller, everyday streamers); a room whose count is unknown still goes last. */
    static final java.util.Comparator<Room> BY_FEWEST = (a, b) -> {
        boolean ua = a.viewers < 0, ub = b.viewers < 0;
        if (ua != ub) return ua ? 1 : -1;
        return Long.compare(a.viewers, b.viewers);
    };

    public boolean isLive() { return status == 2 || (status == 0 && !streams.isEmpty()); }
    public boolean hasStreams() { return !streams.isEmpty(); }
    public String key() { return !roomId.isEmpty() ? roomId : "@" + user; }

    // ---------------------------------------------------------------- choosing what to play

    /**
     * The order to try: the best quality whose short side is at most {@code maxShort} (0 = best of all), then lower
     * ones, then higher ones; H.265 after every H.264 stream. H.264 over FLV first (lowest delay); HLS as the fallback. H.265 goes over HLS only,
     * because the FLV reader plays H.264 only.
     */
    public List<Source> sources(int maxShort) {
        List<Source> out = new ArrayList<>();
        for (Stream s : ordered(maxShort)) {
            String lab = label(s);
            if (!s.flv.isEmpty() && !s.isHevc()) add(out, new Source(s.flv, false, lab + " FLV", s.shortSide()));
            if (!s.hls.isEmpty()) add(out, new Source(s.hls, true, lab + " HLS", s.shortSide()));
        }
        return out;
    }

    /** The video streams in the order {@link #sources} tries them. */
    List<Stream> ordered(int maxShort) {
        List<Stream> vids = new ArrayList<>();
        for (Stream s : streams) {
            if ("ao".equals(s.quality)) continue;  // audio only
            if (s.flv.isEmpty() && s.hls.isEmpty()) continue;
            vids.add(s);
        }
        final int cap = maxShort <= 0 ? Integer.MAX_VALUE : maxShort;
        Collections.sort(vids, (a, b) -> {
            if (a.isHevc() != b.isHevc()) return a.isHevc() ? 1 : -1;  // H.265 last: old tablets may not decode it
            int sa = a.shortSide(), sb = b.shortSide();
            boolean fa = sa <= cap, fb = sb <= cap;
            if (fa != fb) return fa ? -1 : 1;                 // fitting ones first
            if (sa != sb) return fa ? Integer.compare(sb, sa)  // fitting: biggest first
                                    : Integer.compare(sa, sb); // too big: smallest first
            return 0;
        });
        return vids;
    }

    /** At most this many streams per live are kept in the phone's lists (memory); a lookup (/room) gives all of them. */
    static final int KEEP_STREAMS = 4;

    /**
     * Phone: keeps only the streams the tablet tries first at any quality it may ask for (best overall and best up to
     * 720p, taken in turn), at most {@link #KEEP_STREAMS}; audio-only and the rest go.
     */
    void trimStreams() {
        if (streams.size() <= KEEP_STREAMS) return;
        java.util.LinkedHashSet<Stream> keep = new java.util.LinkedHashSet<>();
        List<Stream> best = ordered(0), mid = ordered(720), low = ordered(360);
        for (int i = 0; keep.size() < KEEP_STREAMS && i < best.size(); i++) {
            if (i < mid.size()) keep.add(mid.get(i));
            if (keep.size() < KEEP_STREAMS) keep.add(best.get(i));
            if (keep.size() < KEEP_STREAMS && i < low.size()) keep.add(low.get(i));
        }
        if (keep.isEmpty()) return;                          // no video stream at all: leave it as it was
        streams.clear();
        streams.addAll(keep);
    }

    private static void add(List<Source> out, Source s) {
        for (Source o : out) if (o.url.equals(s.url)) return;
        out.add(s);
    }

    private static String label(Stream s) {
        int ss = s.shortSide();
        String q = ss > 0 ? ss + "p" : s.quality;
        return s.codec.isEmpty() ? q : q + " " + s.codec;
    }

    // ---------------------------------------------------------------- parsing

    /** Reads any of TikTok's room shapes; null when the object is not a room. */
    public static Room parseAny(JSONObject o) {
        if (o == null) return null;
        Room r = new Room();
        JSONObject user = o.optJSONObject("user");
        JSONObject live = o.optJSONObject("liveRoom");
        if (user != null && live != null) {             // api-live / SIGI_STATE shape
            r.user = str(user, "uniqueId", "unique_id", "display_id");
            r.nick = str(user, "nickname");
            r.gender = gender(user);
            r.roomId = str(user, "roomId", "room_id");
            r.status = user.optInt("status", live.optInt("status", 0));
            r.title = str(live, "title");
            r.cover = str(live, "coverUrl");
            JSONObject stats = live.optJSONObject("liveRoomStats");
            if (stats != null) r.viewers = stats.optLong("userCount", -1);
            if (r.roomId.isEmpty()) r.roomId = str(live, "roomId", "id_str");
            JSONObject sd = live.optJSONObject("streamData");
            if (sd != null) parseStreamHolder(sd, r.streams);
            JSONObject su = live.optJSONObject("stream_url");
            if (su != null) parseStreamHolder(su, r.streams);
            if (r.status == 4) r.streams.clear();
            return r.roomId.isEmpty() && r.user.isEmpty() ? null : r;
        }
        JSONObject su = o.optJSONObject("stream_url");
        JSONObject owner = o.optJSONObject("owner");
        if (su == null && owner == null) return null;
        r.roomId = str(o, "id_str", "room_id_str", "roomId");
        if (r.roomId.isEmpty()) {
            long id = o.optLong("id", 0);
            if (id > 0) r.roomId = Long.toString(id);
        }
        r.title = str(o, "title");
        r.status = o.optInt("status", 0);
        r.viewers = o.optLong("user_count", -1);
        if (r.viewers < 0) {
            JSONObject stats = o.optJSONObject("stats");
            if (stats != null) r.viewers = stats.optLong("user_count", stats.optLong("total_user", -1));
        }
        r.cover = firstUrl(o.optJSONObject("cover"));
        if (owner != null) {
            r.user = str(owner, "display_id", "unique_id", "uniqueId");
            r.nick = str(owner, "nickname");
            r.gender = gender(owner);
            JSONObject fi = owner.optJSONObject("follow_info");
            if (fi != null) r.follow = Math.max(0, fi.optInt("follow_status", 0));
        }
        if (su != null) parseStreamHolder(su, r.streams);
        if (r.status == 4) r.streams.clear();
        return r.roomId.isEmpty() && r.user.isEmpty() ? null : r;
    }

    /** TikTok's user objects sometimes carry "gender" (1 male, 2 female); anything else is unknown (0). */
    static int gender(JSONObject u) {
        if (u == null) return 0;
        int g = u.optInt("gender", 0);
        return g == 1 || g == 2 ? g : 0;
    }

    static void parseStreamHolder(JSONObject su, List<Stream> out) {
        // New layout: a JSON string with one entry per quality.
        JSONObject pull = null;
        JSONObject core = su.optJSONObject("live_core_sdk_data");
        if (core != null) pull = core.optJSONObject("pull_data");
        if (pull == null) pull = su.optJSONObject("pull_data");
        Object sdRaw = pull != null ? pull.opt("stream_data") : su.opt("stream_data");
        JSONObject sd = asObject(sdRaw);
        if (sd != null) {
            JSONObject data = sd.optJSONObject("data");
            if (data != null) {
                Iterator<String> it = data.keys();
                while (it.hasNext()) {
                    String q = it.next();
                    JSONObject qo = data.optJSONObject(q);
                    if (qo == null) continue;
                    JSONObject main = qo.optJSONObject("main");
                    if (main == null) main = qo;
                    Stream s = new Stream();
                    s.quality = q;
                    s.flv = str(main, "flv");
                    s.hls = str(main, "hls");
                    JSONObject sdk = asObject(main.opt("sdk_params"));
                    if (sdk != null) readSdk(s, sdk);
                    if (!s.flv.isEmpty() || !s.hls.isEmpty()) out.add(s);
                }
            }
        }
        // Older layout.
        JSONObject flvMap = su.optJSONObject("flv_pull_url");
        if (flvMap != null) {
            Iterator<String> it = flvMap.keys();
            while (it.hasNext()) {
                String q = it.next();
                String u = flvMap.optString(q, "");
                if (u.isEmpty() || hasUrl(out, u)) continue;
                Stream s = new Stream();
                s.quality = q;
                s.flv = u;
                out.add(s);
            }
        }
        JSONObject hlsMap = su.optJSONObject("hls_pull_url_map");
        if (hlsMap != null) {
            Iterator<String> it = hlsMap.keys();
            while (it.hasNext()) {
                String q = it.next();
                String u = hlsMap.optString(q, "");
                if (u.isEmpty() || hasUrl(out, u)) continue;
                Stream same = null;
                for (Stream s : out) if (q.equals(s.quality) && s.hls.isEmpty()) same = s;
                if (same != null) same.hls = u;
                else { Stream s = new Stream(); s.quality = q; s.hls = u; out.add(s); }
            }
        }
        String hls = su.optString("hls_pull_url", "");
        if (!hls.isEmpty() && !hasUrl(out, hls)) {
            Stream s = new Stream();
            s.quality = "hls";
            s.hls = hls;
            out.add(s);
        }
        String rtmp = su.optString("rtmp_pull_url", "");
        if (!rtmp.isEmpty() && rtmp.startsWith("http") && rtmp.contains(".flv") && !hasUrl(out, rtmp)) {
            Stream s = new Stream();
            s.quality = "main";
            s.flv = rtmp;
            out.add(s);
        }
    }

    private static void readSdk(Stream s, JSONObject sdk) {
        s.codec = str(sdk, "VCodec", "vcodec").toLowerCase();
        String res = str(sdk, "resolution");
        int x = res.indexOf('x');
        if (x > 0) {
            try {
                s.width = Integer.parseInt(res.substring(0, x).trim());
                s.height = Integer.parseInt(res.substring(x + 1).trim());
            } catch (NumberFormatException ignored) { }
        }
        s.bitrate = sdk.optLong("vbitrate", 0);
    }

    private static boolean hasUrl(List<Stream> out, String u) {
        for (Stream s : out) if (u.equals(s.flv) || u.equals(s.hls)) return true;
        return false;
    }

    private static JSONObject asObject(Object raw) {
        if (raw instanceof JSONObject) return (JSONObject) raw;
        if (raw instanceof String) {
            String t = ((String) raw).trim();
            if (t.startsWith("{")) {
                try { return new JSONObject(t); } catch (JSONException ignored) { }
            }
        }
        return null;
    }

    private static String firstUrl(JSONObject img) {
        if (img == null) return "";
        JSONArray a = img.optJSONArray("url_list");
        return a != null && a.length() > 0 ? a.optString(0, "") : "";
    }

    static String str(JSONObject o, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v == null || v == JSONObject.NULL) continue;
            String s = String.valueOf(v);
            if (!s.isEmpty()) return s;
        }
        return "";
    }

    // ---------------------------------------------------------------- compact form, phone -> tablet

    public JSONObject toJson() { return toJson(-1); }

    /**
     * {@code forQuality} >= 0: only the two streams the tablet would try first at that quality (0 = best) go along,
     * which is what a Browse page needs (a grid of 40 lives with every quality's addresses is ~4 KB a live, most of it
     * never used); the tablet asks the phone again if those two fail. -1: every stream.
     */
    public JSONObject toJson(int forQuality) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", roomId).put("user", user).put("nick", nick).put("title", title)
                    .put("viewers", viewers).put("status", status).put("cover", cover);
            if (gender != 0) o.put("g", gender);
            if (follow > 0) o.put("fs", follow);
            if (pick > 0) o.put("pk", pick);
            JSONArray a = new JSONArray();
            List<Stream> send = streams;
            if (forQuality >= 0 && streams.size() > 2) {
                List<Stream> ord = ordered(forQuality);
                send = new ArrayList<>(ord.subList(0, Math.min(2, ord.size())));
                o.put("fq", forQuality);         // trimmed for this quality: another quality needs a lookup (/room)
            }
            for (Stream s : send) {
                a.put(new JSONObject().put("q", s.quality).put("flv", s.flv).put("hls", s.hls).put("codec", s.codec)
                        .put("w", s.width).put("h", s.height).put("br", s.bitrate));
            }
            o.put("streams", a);
        } catch (JSONException ignored) { }
        return o;
    }

    public static Room fromJson(JSONObject o) {
        Room r = new Room();
        r.roomId = o.optString("id", "");
        r.user = o.optString("user", "");
        r.nick = o.optString("nick", "");
        r.title = o.optString("title", "");
        r.viewers = o.optLong("viewers", -1);
        r.status = o.optInt("status", 0);
        r.cover = o.optString("cover", "");
        r.gender = o.optInt("g", 0);
        r.follow = o.optInt("fs", 0);
        r.pick = o.optInt("pk", 0);
        if (r.pick < 0 || r.pick > PICK_BACKUP) r.pick = 0;
        r.fq = o.optInt("fq", -1);
        JSONArray a = o.optJSONArray("streams");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject so = a.optJSONObject(i);
                if (so == null) continue;
                Stream s = new Stream();
                s.quality = so.optString("q", "");
                s.flv = so.optString("flv", "");
                s.hls = so.optString("hls", "");
                s.codec = so.optString("codec", "");
                s.width = so.optInt("w", 0);
                s.height = so.optInt("h", 0);
                s.bitrate = so.optLong("br", 0);
                r.streams.add(s);
            }
        }
        return r;
    }

    public String headline() {
        String name = nick.isEmpty() ? "@" + user : nick + "  @" + user;
        if (viewers >= 0) name += "  ·  " + viewersText(viewers) + " watching";
        return name;
    }

    static String viewersText(long v) {
        // Rounded, so 9,999 reads "10K" like 10,000 does (it read "10.0K"), and 999,600 reads "1.0M", not "1000K".
        if (v >= 999_500) return String.format(java.util.Locale.US, "%.1fM", v / 1e6);
        if (v >= 9_950) return Math.round(v / 1e3) + "K";
        if (v >= 1000) return String.format(java.util.Locale.US, "%.1fK", v / 1e3);
        return Long.toString(v);
    }
}
