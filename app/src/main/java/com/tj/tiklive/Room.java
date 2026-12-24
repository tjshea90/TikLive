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
    /** Round 18 (F5): the cover is the creator's photo (TikTok sent no live cover). Phone side only, never sent. */
    transient boolean coverIsAvatar;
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
    /** Round 15 (study R4): TikTok's own "more like this" while Tj watched a live (the watch page's other lives). */
    static final int PICK_RELATED = 4;
    static final int PICK_MAX = PICK_RELATED;
    /**
     * Round 15 (study N11 / S1 4.2): TikTok's own tag or category of the live (a game, a hashtag), lower case, "" when TikTok
     * sends none. UNPROVEN field names (see {@link #tagOf}); the phone logs a room's field names so they can be pinned.
     */
    public String tag = "";

    /**
     * Round 23: how the phone's searches found this live: 2 by a woman's first name that the creator's names carry ("kayla" and
     * @kaylarose22: counts as the "♀?" guess, {@link #femaleGuess}), 1 by any other search for women (a name, "makeup"), 0 not
     * by one. Read by {@link Women}; it never marks anyone. Sent to the tablet ("wh").
     */
    public int womanHint;
    /** Round 23: {@link Women}'s reading of the names and title, worked out once (it depends on nothing else). */
    transient int womanCache = Integer.MIN_VALUE;

    /** Round 23, tablet: which page of Browse's list first brought it (0: the first list, a favorite or a pick). Not sent. */
    transient int batch;

    /** Round 15 audit: the model's features of this live, kept with it (see Model.featuresCached). Not saved or sent. */
    transient volatile Feats feats;

    static final class Feats {
        final int key;
        final java.util.List<String> list;
        /** Round 16 (F8 b): Model.idx of each feature, worked out once. */
        final int[] idx;
        Feats(int key, java.util.List<String> list) { this(key, list, null); }
        Feats(int key, java.util.List<String> list, int[] idx) {
            this.key = key; this.list = list;
            if (idx == null) { idx = new int[list.size()]; for (int i = 0; i < idx.length; i++) idx[i] = Model.idx(list.get(i)); }
            this.idx = idx;
        }
    }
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
        if (womanHint >= 2) return true;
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
        // Round 23: or a first name that is almost only women's, as a word of its own ("Kayla", "lauren.b").
        return GUESS_WORDS.matcher(l).find() || Sweep.womansName(nick, user);
    }

    private transient int minorCache = -1;
    /** Round 23: {@link Sweep#minorHint} of its title and names, worked out once (the women's list looks at every live often). */
    boolean saysMinor() {
        if (minorCache < 0) minorCache = Sweep.minorHint(title + " " + nick + " " + user) ? 1 : 0;
        return minorCache == 1;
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

        boolean isHevc() {
            if (codec.contains("265") || codec.contains("hevc") || codec.contains("bytevc1") || codec.contains("bvc1")) return true;
            if (!codec.isEmpty()) return false;              // TikTok named another codec (h264)
            // Round 13b: TikTok did not name the codec. Its addresses often say it ("..._bytevc1...", "...h265...").
            return hevcHint(flv) || hevcHint(hls);
        }

        /**
         * Round 13b (Tj's log, 2026-12-20: every "360p FLV" and "main FLV" stream failed with a container error and the
         * "720p h264 FLV" of the same lives played at once): a stream whose codec TikTok does not name. TikTok's old fields
         * (flv_pull_url, rtmp_pull_url) and the creator's origin now often carry H.265, which the FLV reader cannot open.
         */
        boolean unnamed() { return codec.isEmpty() && !isHevc(); }
    }

    /** One way to play the room: an address and whether it is HLS (else FLV). */
    public static final class Source {
        public final String url;
        public final boolean hls;
        public final String label;
        public final int shortSide;     // the picture's short side (0 when TikTok does not say)
        /** Round 16 (F1): an FLV whose codec TikTok does not name (often H.265, which the FLV reader can't open). */
        public final boolean unnamedFlv;
        Source(String url, boolean hls, String label) { this(url, hls, label, 0); }
        Source(String url, boolean hls, String label, int shortSide) { this(url, hls, label, shortSide, false); }
        Source(String url, boolean hls, String label, int shortSide, boolean unnamedFlv) {
            this.url = url; this.hls = hls; this.label = label; this.shortSide = shortSide; this.unnamedFlv = unnamedFlv;
        }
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

    /** Round 13b: an address that says it carries H.265 (TikTok's ByteVC1 is H.265). */
    static boolean hevcHint(String url) {
        if (url == null || url.isEmpty()) return false;
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.contains("bytevc1") || u.contains("_h265") || u.contains("-h265") || u.contains("hevc") || u.contains("codec=h265");
    }

    /**
     * Round 13b: set once an FLV of unnamed codec failed to open as a container this run (it was H.265). From then on such a
     * stream's FLV is tried only after every other address of the live (its HLS keeps its place; see {@link #sources}).
     */
    static volatile boolean unnamedFlvFailed;

    /**
     * Round 16 (F1, Tj's log 2026-12-21: the same dead "360p FLV" / "main FLV" addresses failed again on every re-open):
     * FLV addresses that failed as a container this run. At most {@link #DEAD_FLV_MAX} (eldest go first, ~30 KB worst case).
     * {@link #sources} leaves them out while the live has any other address; HLS is never put here.
     */
    static final int DEAD_FLV_MAX = 128;
    private static final java.util.LinkedHashMap<String, Boolean> DEAD_FLV = new java.util.LinkedHashMap<String, Boolean>(32, 0.75f, false) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Boolean> e) { return size() > DEAD_FLV_MAX; }
    };
    static void markDeadFlv(String url) {
        if (url == null || url.isEmpty()) return;
        synchronized (DEAD_FLV) { DEAD_FLV.put(url, Boolean.TRUE); }
    }
    static boolean deadFlv(String url) {
        synchronized (DEAD_FLV) { return DEAD_FLV.containsKey(url); }
    }
    static void clearDeadFlv() { synchronized (DEAD_FLV) { DEAD_FLV.clear(); } }

    /** Round 16 (F1): every address of this source list is an FLV of unnamed codec (none named, no HLS). Pure. */
    static boolean allUnnamedFlv(List<Source> l) {
        if (l == null || l.isEmpty()) return false;
        for (Source s : l) if (!s.unnamedFlv) return false;
        return true;
    }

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
        List<Source> out = new ArrayList<>(), late = new ArrayList<>();
        boolean deferUnnamed = unnamedFlvFailed;
        for (Stream s : ordered(maxShort)) {
            String lab = label(s);
            if (!s.flv.isEmpty() && !s.isHevc()) {
                Source f = new Source(s.flv, false, lab + " FLV", s.shortSide(), s.unnamed());
                if (deferUnnamed && s.unnamed()) late.add(f); else add(out, f);
            }
            if (!s.hls.isEmpty()) add(out, new Source(s.hls, true, lab + " HLS", s.shortSide()));
        }
        for (Source f : late) add(out, f);                   // still tried: one may be H.264 after all
        // Round 16 (F1): an FLV address that already failed as a container fails again: left out while anything else remains.
        List<Source> alive = new ArrayList<>(out.size());
        for (Source f : out) if (f.hls || !deadFlv(f.url)) alive.add(f);
        return alive.isEmpty() ? out : alive;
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
        // Round 13b: when TikTok names H.264 on some of this live's streams, those go before the ones it names nothing on
        // (whatever their size: a named H.264 at another size beats an unnamed one that will not open).
        boolean named = false;
        for (Stream s : vids) if (!s.codec.isEmpty() && !s.isHevc()) { named = true; break; }
        final boolean namedFirst = named;
        Collections.sort(vids, (a, b) -> {
            if (a.isHevc() != b.isHevc()) return a.isHevc() ? 1 : -1;  // H.265 last: old tablets may not decode it
            if (namedFirst && a.unnamed() != b.unnamed()) return a.unnamed() ? 1 : -1;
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
            // Round 14 F20: no cover: the creator's picture, not an empty coloured tile.
            if (r.cover.isEmpty()) { r.cover = str(user, "avatarMedium", "avatarLarger", "avatarThumb"); r.coverIsAvatar = !r.cover.isEmpty(); }
            JSONObject stats = live.optJSONObject("liveRoomStats");
            if (stats != null) r.viewers = stats.optLong("userCount", -1);
            if (r.roomId.isEmpty()) r.roomId = str(live, "roomId", "id_str");
            JSONObject sd = live.optJSONObject("streamData");
            if (sd != null) parseStreamHolder(sd, r.streams);
            JSONObject su = live.optJSONObject("stream_url");
            if (su != null) parseStreamHolder(su, r.streams);
            // Round 13b: TikTok's web page can give the H.265 streams apart ("hevcStreamData"; the codec often unnamed in
            // them): read too, marked H.265, so a live that has only those still plays (over HLS) instead of "no stream".
            JSONObject hd = live.optJSONObject("hevcStreamData");
            if (hd != null) parseStreamHolder(hd, r.streams, "h265");
            r.tag = tagOf(live);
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
            // Round 14 F20: no cover: the creator's picture, not an empty coloured tile.
            boolean noCover = r.cover.isEmpty();
            if (r.cover.isEmpty()) r.cover = firstUrl(owner.optJSONObject("avatar_medium"));
            if (r.cover.isEmpty()) r.cover = firstUrl(owner.optJSONObject("avatar_thumb"));
            r.coverIsAvatar = noCover && !r.cover.isEmpty();
            JSONObject fi = owner.optJSONObject("follow_info");
            if (fi != null) r.follow = Math.max(0, fi.optInt("follow_status", 0));
        }
        if (su != null) parseStreamHolder(su, r.streams);
        r.tag = tagOf(o);
        if (r.status == 4) r.streams.clear();
        return r.roomId.isEmpty() && r.user.isEmpty() ? null : r;
    }

    private static final String[] TAG_KEYS = {"hashtag", "game_tag", "gameTag", "game_category", "room_tag", "category",
            "live_type_tag", "sub_tag", "tag"};
    private static final String[] TAG_NAMES = {"title", "show_name", "full_name", "tag_name", "name", "label"};

    /**
     * Round 15: a room's tag or category from the first field that has one: a short string, or an object (or the first of
     * a list) with a title-like name. Lower case, 2-40 characters, no addresses; "" when none. Pure, unit-tested.
     */
    static String tagOf(JSONObject o) {
        if (o == null) return "";
        for (String k : TAG_KEYS) {
            Object v = o.opt(k);
            if (v instanceof JSONArray && ((JSONArray) v).length() > 0) v = ((JSONArray) v).opt(0);
            String t = "";
            if (v instanceof String) t = (String) v;
            else if (v instanceof JSONObject) for (String n : TAG_NAMES) { t = ((JSONObject) v).optString(n, ""); if (!t.isEmpty()) break; }
            t = t.trim().toLowerCase(java.util.Locale.ROOT);
            if (t.length() >= 2 && t.length() <= 40 && !t.contains("http") && !t.matches("[0-9]+")) return t;
        }
        return "";
    }

    /** TikTok's user objects sometimes carry "gender" (1 male, 2 female); anything else is unknown (0). */
    static int gender(JSONObject u) {
        if (u == null) return 0;
        int g = u.optInt("gender", 0);
        return g == 1 || g == 2 ? g : 0;
    }

    static void parseStreamHolder(JSONObject su, List<Stream> out) { parseStreamHolder(su, out, ""); }

    /** {@code defaultCodec}: the codec of a stream whose own parameters name none ("" = unknown). */
    static void parseStreamHolder(JSONObject su, List<Stream> out, String defaultCodec) {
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
                    if (s.codec.isEmpty()) s.codec = defaultCodec;
                    if ((!s.flv.isEmpty() || !s.hls.isEmpty()) && !hasUrl(out, s.flv.isEmpty() ? s.hls : s.flv)) out.add(s);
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
        s.codec = str(sdk, "VCodec", "vcodec", "v_codec").toLowerCase(java.util.Locale.ROOT);
        if ("avc".equals(s.codec) || "avc1".equals(s.codec)) s.codec = "h264";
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

    /** Streams a Browse / feed page carries per live (round 13b: 3). */
    static final int LIST_STREAMS = 3;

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
            if (!tag.isEmpty()) o.put("tag", tag);
            if (womanHint > 0) o.put("wh", womanHint);
            JSONArray a = new JSONArray();
            List<Stream> send = streams;
            if (forQuality >= 0 && streams.size() > LIST_STREAMS) {
                List<Stream> ord = ordered(forQuality);
                // Round 13b: three (was two): when the first one is an H.265 origin TikTok did not name, the third is
                // usually a plain H.264 copy, so the live plays without a "Reconnecting" lookup.
                send = new ArrayList<>(ord.subList(0, Math.min(LIST_STREAMS, ord.size())));
                o.put("fq", forQuality);         // trimmed for this quality: another quality needs a lookup (/room)
            }
            for (Stream s : send) {
                a.put(new JSONObject().put("q", s.quality).put("flv", s.flv).put("hls", s.hls).put("codec", s.codec)
                        .put("w", s.width).put("h", s.height).put("br", s.bitrate));
            }
            o.put("streams", a);
            // Round 18 (F6): the small H.264 FLV the tablet reads one keyframe of for a live still. Sent only when the tablet
            // could not find it among the streams above (its own pick over those gives the same stream otherwise).
            Stream t = thumbStream();
            String tfu = !tf.isEmpty() ? tf : t == null ? "" : t.flv;
            if (!tfu.isEmpty() && (t == null || !send.contains(t) || !tfu.equals(t.flv))) o.put("tf", tfu);
        } catch (JSONException ignored) { }
        return o;
    }

    /** Round 18 (F6): the live-still address the phone sent ("tf"); "" when none (older phone, or it is in the streams). */
    public String tf = "";

    /**
     * Round 18 (F6): the stream a live still is read from: the smallest H.264 FLV (named H.264 before unnamed, unknown sizes
     * last), never H.265, audio only, or an FLV that already failed to open. Null when none. Pure, unit-tested.
     */
    Stream thumbStream() {
        Stream best = null;
        for (Stream s : streams) {
            if (s.flv.isEmpty() || s.isHevc() || "ao".equals(s.quality) || deadFlv(s.flv)) continue;
            if (best == null || thumbBetter(s, best)) best = s;
        }
        return best;
    }

    private static boolean thumbBetter(Stream a, Stream b) {
        if (a.unnamed() != b.unnamed()) return !a.unnamed();
        int sa = a.shortSide(), sb = b.shortSide();
        if ((sa > 0) != (sb > 0)) return sa > 0;
        return sa < sb;
    }

    /** Round 18 (F6): the largest short side a still is read from (a bigger keyframe would pass the byte cap anyway). */
    static final int THUMB_MAX_SIDE = 720;

    /**
     * Round 18 (F6), tablet: the FLV address to read a live still from: the phone's "tf", else the smallest H.264 FLV among
     * the streams this tablet has, when it is no bigger than {@link #THUMB_MAX_SIDE}. "" when there is none.
     */
    String thumbSource() {
        if (!tf.isEmpty()) return deadFlv(tf) ? "" : tf;
        Stream t = thumbStream();
        if (t == null || t.shortSide() > THUMB_MAX_SIDE) return "";
        return t.flv;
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
        if (r.pick < 0 || r.pick > PICK_MAX) r.pick = 0;
        r.tag = o.optString("tag", "");
        if (r.tag.length() > 40) r.tag = "";
        r.womanHint = Math.max(0, Math.min(2, o.optInt("wh", 0)));      // round 23
        r.fq = o.optInt("fq", -1);
        r.tf = o.optString("tf", "");                         // round 18 (F6)
        if (r.tf.length() > 1500 || !r.tf.startsWith("http")) r.tf = "";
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
