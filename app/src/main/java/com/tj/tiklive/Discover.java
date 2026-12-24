package com.tj.tiklive;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Round 15 (discovery study S1 + supplement, 2026-12-20): what TikTok's LIVE feed, its searches and the watch page really
 * give the phone, measured, plus pure helpers the finding code shares. No Android, unit-tested.
 *
 * Every TikTok parameter, channel number and field named here is UNPROVEN: these helpers only read what TikTok sends and
 * say so in the phone's log and in the "discovery" block of /diag (Diag keeps only the newest 300 lines; this block is a
 * short summary that is always there, so one log from Tj answers the open questions).
 */
final class Discover {
    private Discover() { }

    // ---------------------------------------------------------------- R1: the VALUES of a few harmless feed parameters

    /**
     * Feed parameters whose value is logged (study S1 R1). None of them is a secret. Never logged: msToken, X-Bogus,
     * X-Gnarly, device_id, odinId, verifyFp, cookies (they are simply not in this list). max_time only as "present".
     */
    static final String[] FEED_VALUES = {"is_non_personalized", "user_is_login", "channel_id", "count", "req_from",
            "content_type", "region", "priority_region", "app_language", "tab", "type"};

    /** One parameter of an address, decoded, cut to 24 characters and kept to [A-Za-z0-9_.,:-] (else "?"); null when absent. */
    static String param(String url, String name) {
        if (url == null || name == null) return null;
        int q = url.indexOf('?');
        if (q < 0) return null;
        String query = url.substring(q + 1);
        int h = query.indexOf('#');
        if (h >= 0) query = query.substring(0, h);
        for (String p : query.split("&")) {
            int e = p.indexOf('=');
            String k = e >= 0 ? p.substring(0, e) : p;
            if (!k.equals(name)) continue;
            String v = e >= 0 ? p.substring(e + 1) : "";
            try { v = java.net.URLDecoder.decode(v, "UTF-8"); } catch (Exception ignored) { }
            if (v.length() > 24) v = v.substring(0, 24);
            return v.matches("[A-Za-z0-9_.,:\\-]*") ? v : "?";
        }
        return null;
    }

    /** "name=value ..." for the allowed names present in a feed address, plus "max_time=present"/"cursor=present". */
    static String paramValues(String url) {
        StringBuilder b = new StringBuilder();
        for (String k : FEED_VALUES) {
            String v = param(url, k);
            if (v != null) b.append(b.length() == 0 ? "" : " ").append(k).append('=').append(v);
        }
        for (String k : new String[]{"max_time", "cursor", "offset"}) if (param(url, k) != null) b.append(' ').append(k).append("=present");
        return b.toString();
    }

    /** The feed channel of an address (its channel_id value), or "-" when it names none. */
    static String channelOf(String url) {
        String v = param(url, "channel_id");
        return v == null || v.isEmpty() || "?".equals(v) ? "-" : v;
    }

    // ---------------------------------------------------------------- N3: does the feed simply follow viewer counts?

    /**
     * Spearman's rank correlation between a page's order and its viewer counts (most viewers = rank 1), over the rooms
     * whose count is known (at least 5, else NaN). Near 1: the feed is "most popular first", likely generic; near 0: mixed.
     */
    static double popularity(List<Long> viewersInOrder) {
        List<long[]> l = new ArrayList<>();        // {position, viewers}
        for (int i = 0; i < viewersInOrder.size(); i++) {
            Long v = viewersInOrder.get(i);
            if (v != null && v >= 0) l.add(new long[]{l.size(), v});
        }
        int n = l.size();
        if (n < 5) return Double.NaN;
        // Viewer ranks (1 = most), ties share the mean rank.
        List<long[]> byV = new ArrayList<>(l);
        byV.sort((a, b) -> Long.compare(b[1], a[1]));
        double[] vr = new double[n];
        for (int i = 0; i < n; ) {
            int j = i;
            while (j + 1 < n && byV.get(j + 1)[1] == byV.get(i)[1]) j++;
            double r = (i + j) / 2.0 + 1;
            for (int k = i; k <= j; k++) vr[(int) byV.get(k)[0]] = r;
            i = j + 1;
        }
        double mp = (n + 1) / 2.0, mv = 0;
        for (double x : vr) mv += x;
        mv /= n;
        double cov = 0, sp = 0, sv = 0;
        for (int i = 0; i < n; i++) {
            double dp = (i + 1) - mp, dv = vr[i] - mv;
            cov += dp * dv; sp += dp * dp; sv += dv * dv;
        }
        if (sp == 0 || sv == 0) return Double.NaN;
        return cov / Math.sqrt(sp * sv);
    }

    // ---------------------------------------------------------------- reading TikTok's answers in Java (the phone's own calls)

    /** Whether an object is one of TikTok's room shapes (as bridge.js isRoom). */
    static boolean isRoom(JSONObject o) {
        if (o == null) return false;
        if (o.optJSONObject("stream_url") != null) return true;
        if (o.optJSONObject("liveRoom") != null && o.optJSONObject("user") != null) return true;
        JSONObject owner = o.optJSONObject("owner");
        return owner != null && (o.has("id_str") || o.has("id")) && (o.has("user_count") || o.opt("title") instanceof String);
    }

    /** Every room object in an answer (as bridge.js walk: room JSON in strings too), at most {@code max}. */
    static void roomsIn(Object o, int depth, List<JSONObject> out, int max) {
        if (o == null || o == JSONObject.NULL || depth > 14 || out.size() >= max) return;
        if (o instanceof String) {
            String s = (String) o;
            if (s.length() > 200 && s.charAt(0) == '{' && (s.indexOf("stream_url") > 0 || s.indexOf("\"owner\"") > 0)) {
                try { roomsIn(new JSONObject(s), depth + 1, out, max); } catch (Exception ignored) { }
            }
            return;
        }
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length() && out.size() < max; i++) roomsIn(a.opt(i), depth + 1, out, max);
            return;
        }
        if (!(o instanceof JSONObject)) return;
        JSONObject j = (JSONObject) o;
        if (isRoom(j)) { out.add(j); return; }
        Iterator<String> it = j.keys();
        while (it.hasNext() && out.size() < max) roomsIn(j.opt(it.next()), depth + 1, out, max);
    }

    /** The rooms of an answer's text ("" or not JSON: none). */
    static List<Room> roomsOf(String text, int max) {
        List<Room> out = new ArrayList<>();
        if (text == null || text.isEmpty() || (text.charAt(0) != '{' && text.charAt(0) != '[')) return out;
        List<JSONObject> objs = new ArrayList<>();
        try { roomsIn(text.charAt(0) == '{' ? new JSONObject(text) : new JSONArray(text), 0, objs, max); }
        catch (Exception e) { return out; }
        for (JSONObject j : objs) {
            Room r = Room.parseAny(j);
            if (r != null) out.add(r);
        }
        return out;
    }

    /** TikTok's own status_code of an answer (0 = fine), -1 when the answer is not JSON or names none. */
    static int statusCode(String text) {
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return -1;
        try {
            JSONObject o = new JSONObject(text);
            if (o.has("status_code")) return o.optInt("status_code", -1);
            if (o.has("statusCode")) return o.optInt("statusCode", -1);
            JSONObject d = o.optJSONObject("data");
            if (d != null && d.has("status_code")) return d.optInt("status_code", -1);
        } catch (Exception ignored) { }
        return -1;
    }

    static final String[] PAGE_KEYS = {"has_more", "max_time", "min_time", "cursor", "next_cursor", "offset", "next_offset"};

    /** The paging values of a feed answer (as bridge.js feedPage): extra, the answer itself, then its data object. */
    static LinkedHashMap<String, String> paging(String text) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (text == null || text.isEmpty() || text.charAt(0) != '{') return out;
        try {
            JSONObject j = new JSONObject(text);
            JSONObject[] holders = {j.optJSONObject("extra"), j, j.optJSONObject("data")};
            for (JSONObject h : holders) {
                if (h == null) continue;
                for (String k : PAGE_KEYS) {
                    if (out.containsKey(k)) continue;
                    Object v = h.opt(k);
                    if (v == null || v == JSONObject.NULL || v instanceof JSONObject || v instanceof JSONArray) continue;
                    out.put(k, String.valueOf(v));
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** has_more of a paging map: false only when TikTok says so (false / 0). */
    static boolean hasMore(Map<String, String> paging) {
        String v = paging.get("has_more");
        return v == null || !("false".equals(v) || "0".equals(v));
    }

    // ---------------------------------------------------------------- N2: several LIVE feed chains, one per channel

    /**
     * One LIVE feed "chain": the address TikTok's page used for a channel, where its next page starts, and how it went.
     * The page's own channel is the main chain; other channels are started by the phone from the main chain's address with
     * only channel_id changed (supplement N2; the channel numbers are UNPROVEN). Hold the bridge's lock.
     */
    static final class Chain {
        final String ch;
        String template = "";
        final LinkedHashMap<String, String> cursor = new LinkedHashMap<>();
        boolean hasMore = true, ours, stopped, main;
        String lastSent = "", stopWhy = "";
        long lastAskAt = -1_000_000, sentAt;
        int asks, answers, rooms, added, emptyRun, staleRun, refused;
        /**
         * Round 16 (F16, Tj's log: every replay answered status 0, and status 0 was never counted): replies with no status
         * in a row; at {@link #CHAIN_ZERO_STOP} this chain's replays stop ({@code replayOff}; the page's own answers of the
         * channel still feed it, so this is not {@link #stopped}).
         */
        int zero;
        boolean replayOff;
        /**
         * Round 23 (Tj's log of 2026-12-24: TikTok's best channel, 86, answered none of the plain repeats, and every other one was
         * sent twice, while calls the page itself signs worked for the search and the lookups): a chain is asked with the page's
         * signed calls first; after {@link #SIGNED_BAD_STOP} of those that gave nothing readable ({@code signedOff}) with the
         * plain repeats of round 15.
         */
        int signedAsks, signedBad;
        boolean signedOff;
        Chain(String ch, boolean ours) { this.ch = ch; this.ours = ours; }

        /** Round 16 (F16): a replay's status: 0 / -1 (no answer reached the page) count; any real answer starts again. */
        void replayStatus(int http) {
            if (http > 0) { zero = 0; return; }
            if (++zero >= CHAIN_ZERO_STOP && !replayOff) replayOff = true;
        }

        /** A feed answer of this channel came in (its paging already taken). Stops a chain of ours that keeps giving nothing. */
        void answered(int roomsIn) {
            answers++;
            rooms += Math.max(0, roomsIn);
            emptyRun = roomsIn == 0 ? emptyRun + 1 : 0;
            if (!main && asks > 0 && !stopped && emptyRun >= CHAIN_EMPTY_STOP) stop(emptyRun + " empty answers in a row");
        }

        /** How many of an answer's rooms were new to the list (0 of some: a "stale" answer). */
        void fresh(int newRooms, int roomsIn) {
            added += Math.max(0, newRooms);
            if (roomsIn > 0) staleRun = newRooms > 0 ? 0 : staleRun + 1;
            if (!main && asks > 0 && !stopped && staleRun >= CHAIN_STALE_STOP) stop(staleRun + " answers with nothing new");
        }

        /** TikTok answered one of this chain's asks with an HTTP error. */
        void refusedBy(int http) {
            if (http == 200 || http <= 0) return;
            refused++;
            if (!main && !stopped && refused >= CHAIN_REFUSED_STOP) stop("http " + http);
        }

        void stop(String why) { stopped = true; stopWhy = why; }

        /** Round 23: what a signed call of this chain gave: readable (an answer with TikTok's list in it) or not. */
        void signedAnswer(boolean readable) {
            signedAsks++;
            if (readable) { signedBad = 0; return; }
            if (++signedBad >= SIGNED_BAD_STOP) signedOff = true;
        }

        /** Round 23: may be asked at all: with a signed call, or a plain repeat once those are off. */
        boolean askable() { return !stopped && !(replayOff && signedOff) && hasMore && !template.isEmpty() && !unwanted(ch); }

        /** Round 15 audit: still worth asking: not stopped, more to come, and not asked yet or its last answer brought new lives. */
        boolean productive() { return askable() && (answers == 0 || (emptyRun == 0 && staleRun == 0)); }

        String text() {
            return ch + (main ? " (the page's main)" : ours ? " (started by TikLive)" : " (the page's)") + ": " + asks + " asks, " + answers + " answers, " + rooms
                    + " rooms, " + added + " new" + (hasMore ? "" : ", no more") + (stopped ? ", stopped: " + stopWhy : "")
                    + (replayOff ? ", replays off (" + CHAIN_ZERO_STOP + " with no answer)" : "")
                    + (signedAsks > 0 ? ", " + signedAsks + " signed" + (signedOff ? " (off: nothing readable)" : "") : "");
        }
    }

    static final int CHAIN_EMPTY_STOP = 3, CHAIN_STALE_STOP = 4, CHAIN_REFUSED_STOP = 2, MAX_EXTRA_CHAINS = 3, CHAIN_ZERO_STOP = 3, SIGNED_BAD_STOP = 2;
    /** An extra chain is asked at most this often (the page's own chain keeps its own pace). */
    static final long CHAIN_GAP_MS = 6000;
    /** Channels the phone tries beside the page's own: 87 recommended, 86 suggested (the best one in Tj's log of 2026-12-24). */
    static final String[] EXTRA_CHANNELS = {"87", "86"};

    private static final java.util.regex.Pattern CURSOR_KEY = java.util.regex.Pattern.compile("^(max_time|min_time|cursor|offset|next_cursor|next_offset)$");
    private static final java.util.regex.Pattern SIGN_KEY = java.util.regex.Pattern.compile("^(X-Bogus|X-Gnarly|_signature|msToken|a_bogus)$");

    /**
     * The first address of another channel's chain: {@code template} (a feed address of the page) with channel_id set to
     * {@code ch} and its cursor and signature taken out. Null when the template names no channel (nothing to change). Pure.
     */
    static String chainStart(String template, String ch) {
        if (template == null || ch == null || !ch.matches("[0-9]{1,12}")) return null;
        int q = template.indexOf('?');
        if (q < 0) return null;
        String base = template.substring(0, q), query = template.substring(q + 1);
        int h = query.indexOf('#');
        if (h >= 0) query = query.substring(0, h);
        StringBuilder b = new StringBuilder(base);
        boolean had = false;
        char sep = '?';
        for (String p : query.split("&")) {
            if (p.isEmpty()) continue;
            int e = p.indexOf('=');
            String k = e >= 0 ? p.substring(0, e) : p;
            if (k.isEmpty() || CURSOR_KEY.matcher(k).matches() || SIGN_KEY.matcher(k).matches()) continue;
            if ("channel_id".equals(k)) { p = "channel_id=" + ch; had = true; }
            b.append(sep).append(p);
            sep = '&';
        }
        return had ? b.toString() : null;
    }

    /** TikTok's gaming channel (Tj, 2026-12-24: "I don't want the tiktok gaming feed"): never asked, its lives not taken in. */
    static final String GAMING = "1111006";
    /** TikTok's following channel: 35 answers in Tj's log, all empty; the page asks it by itself, TikLive no longer does. */
    static final String FOLLOWING = "42";

    /** Round 23: a channel TikLive never asks for more. */
    static boolean unwanted(String ch) { return GAMING.equals(ch) || FOLLOWING.equals(ch); }

    /**
     * Round 23: whether the page's channel {@code c} takes over as the main chain (asked at every step) from {@code main}.
     * The page's first channel became the main one, and in Tj's log of 2026-12-24 that was "following" (or one with no number),
     * which answered 35 times with no live at all. A channel whose answers carry at least twice as many lives replaces it; one
     * TikLive never asks ({@link #unwanted}) is replaced by the first that carries any. Pure.
     */
    static boolean betterMain(Chain main, Chain c, int roomsIn) {
        if (main == null || c == null || c == main || c.ours || c.stopped || unwanted(c.ch) || roomsIn <= 0) return false;
        if (unwanted(main.ch)) return true;
        if (main.answers == 0) return false;
        return roomsIn * (long) main.answers >= 2L * main.rooms;
    }

    /** The extra channels to start beside {@code have} (the ones known already), at most {@link #MAX_EXTRA_CHAINS} in all. Pure. */
    static List<String> extraChannels(java.util.Collection<String> have, int oursAlready) {
        List<String> out = new ArrayList<>();
        for (String c : EXTRA_CHANNELS) {
            if (oursAlready + out.size() >= MAX_EXTRA_CHAINS) break;
            if (!have.contains(c)) out.add(c);
        }
        return out;
    }

    // ---------------------------------------------------------------- the summary kept for /diag

    /** Keeps the newest {@code max} lines of a deque. */
    private static void push(ArrayDeque<String> d, String line, int max) {
        d.addLast(line);
        while (d.size() > max) d.removeFirst();
    }

    /** What one feed channel did since the helper started (hold the Stats lock). */
    static final class Channel {
        int requests, replays, answers, rooms, fresh, followed, emptyAnswers;
        String params = "", hasMore = "?";
    }

    /**
     * The discovery summary: thread-safe, small (a few KB), rendered by {@link #report}. Phone and tablet keep one each
     * ({@link #STATS}); only what the device it runs on measured goes in it.
     */
    static final class Stats {
        private final TreeMap<String, Channel> channels = new TreeMap<>();
        private final ArrayDeque<String> pop = new ArrayDeque<>(), search = new ArrayDeque<>(), fyp = new ArrayDeque<>(),
                keys = new ArrayDeque<>(), ws = new ArrayDeque<>(), misc = new ArrayDeque<>();
        private final LinkedHashMap<String, String> latest = new LinkedHashMap<>();
        private String lastReqChannel = "", lastAnsChannel = "";
        private int channelSwitches;

        /** A feed request the page made. Returns the params line when it is new for its channel (log it), else null. */
        synchronized String feedRequest(String url) { return feedRequest(url, false); }

        /** {@code ours}: one of the phone's own replays (counted, but not as the page switching channel). */
        synchronized String feedRequest(String url, boolean ours) {
            String ch = channelOf(url);
            Channel c = channels.computeIfAbsent(ch, k -> new Channel());
            c.requests++;
            if (ours) { c.replays++; return null; }
            if (!lastReqChannel.isEmpty() && !lastReqChannel.equals(ch)) channelSwitches++;
            lastReqChannel = ch;
            String p = paramValues(url);
            if (p.replaceAll(" (max_time|cursor|offset)=present", "").equals(c.params.replaceAll(" (max_time|cursor|offset)=present", ""))) return null;
            c.params = p;
            return "channel " + ch + ": " + p;
        }

        /** A feed answer (bridge.js feedPage): how many rooms it carried and TikTok's has_more (null when not given). */
        synchronized void feedAnswer(String url, int rooms, String hasMore) {
            String ch = channelOf(url);
            Channel c = channels.computeIfAbsent(ch, k -> new Channel());
            c.answers++;
            c.rooms += rooms;
            if (rooms == 0) c.emptyAnswers++;
            if (hasMore != null) c.hasMore = hasMore;
            lastAnsChannel = ch;
        }

        /** The rooms of a feed answer as the list took them: how many were new to it, how many said "followed". */
        synchronized void feedFresh(String url, int fresh, int followed) {
            Channel c = channels.computeIfAbsent(channelOf(url), k -> new Channel());
            c.fresh += fresh;
            c.followed += followed;
        }

        /** A parameter's value in the page's last own feed address ("" when not seen). For the health score. */
        synchronized String pageParam(String name) {
            Channel c = channels.get(lastReqChannel);
            if (c == null) return "";
            for (String kv : c.params.split(" ")) if (kv.startsWith(name + "=")) return kv.substring(name.length() + 1);
            return "";
        }

        /** Rooms and followed rooms of the page's own (main) channel. */
        synchronized int[] mainRoomsFollowed() {
            Channel c = channels.get(lastReqChannel);
            return c == null ? new int[]{0, 0} : new int[]{c.rooms, c.followed};
        }

        private final ArrayDeque<Integer> fypCreators = new ArrayDeque<>();

        /** The For You page's last readings: how many live creators each found (newest last, at most 5). */
        synchronized void fypRead(int creators) { fypCreators.addLast(creators); while (fypCreators.size() > 5) fypCreators.removeFirst(); }
        synchronized List<Integer> fypReads() { return new ArrayList<>(fypCreators); }

        /** Followed rooms seen in the LIVE feed so far (all channels): for the health score. */
        synchronized int followedSeen() {
            int n = 0;
            for (Channel c : channels.values()) n += c.followed;
            return n;
        }

        synchronized String lastAnswerChannel() { return lastAnsChannel; }

        synchronized void popularity(double rho, int n) {
            if (Double.isNaN(rho)) return;
            push(pop, String.format(Locale.US, "%.2f (%d lives)", rho, n), 6);
        }

        /** The last few popularity values (newest last); for the health score. */
        synchronized List<Double> popularityValues() {
            List<Double> out = new ArrayList<>();
            for (String s : pop) { try { out.add(Double.parseDouble(s.substring(0, s.indexOf(' ')))); } catch (Exception ignored) { } }
            return out;
        }

        synchronized void search(String line) { push(search, line, 8); }
        synchronized void fyp(String line) { push(fyp, line, 5); }
        synchronized void keys(String line) { push(keys, line, 6); }
        synchronized void ws(String line) { push(ws, line, 4); }
        synchronized void misc(String line) { push(misc, line, 12); }
        /** One named value shown as "name: value" (replaced each time). */
        synchronized void set(String name, String value) { latest.put(name, value == null ? "" : value); }

        /**
         * Round 15 audit: the report cut for /diag (each line at most {@code lineMax} characters, the whole at most
         * {@code totalMax}): the tablet keeps only the end of the phone's text, and the full block pushed the phone's log out.
         */
        synchronized String report(int lineMax, int totalMax) {
            StringBuilder b = new StringBuilder();
            for (String line : report().split("\n")) {
                if (b.length() + Math.min(line.length(), lineMax) + 1 > totalMax) { b.append("  … (cut; the phone's own log has all of it)\n"); break; }
                b.append(line.length() > lineMax ? line.substring(0, lineMax) + "…" : line).append('\n');
            }
            return b.toString();
        }

        synchronized String report() {
            StringBuilder b = new StringBuilder("discovery (round 15):\n");
            for (Map.Entry<String, String> e : latest.entrySet()) b.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            if (!channels.isEmpty()) {
                b.append("  feed channels").append(channelSwitches > 0 ? " (the page switched channel " + channelSwitches + " times)" : "").append(":\n");
                for (Map.Entry<String, Channel> e : channels.entrySet()) {
                    Channel c = e.getValue();
                    b.append("    ").append(e.getKey()).append(": ").append(c.requests).append(" asks (").append(c.replays).append(" by TikLive), ").append(c.answers)
                            .append(" answers, ").append(c.rooms).append(" rooms (")
                            .append(c.answers == 0 ? "-" : String.format(Locale.US, "%.1f", c.rooms / (double) c.answers)).append(" a page, ")
                            .append(c.fresh).append(" new, ").append(c.followed).append(" followed, ").append(c.emptyAnswers)
                            .append(" empty), has_more ").append(c.hasMore).append(" | ").append(c.params).append('\n');
                }
            }
            section(b, "popularity order of fresh pages (1 = most viewers first)", pop);
            section(b, "search answers", search);
            section(b, "for you page readings", fyp);
            section(b, "room fields", keys);
            section(b, "watch page socket", ws);
            section(b, "other", misc);
            return b.toString();
        }

        private static void section(StringBuilder b, String title, ArrayDeque<String> d) {
            if (d.isEmpty()) return;
            b.append("  ").append(title).append(":\n");
            for (String s : d) b.append("    ").append(s).append('\n');
        }
    }

    /** This device's summary (phone or tablet: each keeps its own). */
    static final Stats STATS = new Stats();
}
