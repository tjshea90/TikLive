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

    // ---------------------------------------------------------------- the summary kept for /diag

    /** Keeps the newest {@code max} lines of a deque. */
    private static void push(ArrayDeque<String> d, String line, int max) {
        d.addLast(line);
        while (d.size() > max) d.removeFirst();
    }

    /** What one feed channel did since the helper started (hold the Stats lock). */
    static final class Channel {
        int requests, answers, rooms, fresh, followed, emptyAnswers;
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
        synchronized String feedRequest(String url) {
            String ch = channelOf(url);
            Channel c = channels.computeIfAbsent(ch, k -> new Channel());
            c.requests++;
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

        synchronized String report() {
            StringBuilder b = new StringBuilder("discovery (round 15):\n");
            for (Map.Entry<String, String> e : latest.entrySet()) b.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            if (!channels.isEmpty()) {
                b.append("  feed channels").append(channelSwitches > 0 ? " (the page switched channel " + channelSwitches + " times)" : "").append(":\n");
                for (Map.Entry<String, Channel> e : channels.entrySet()) {
                    Channel c = e.getValue();
                    b.append("    ").append(e.getKey()).append(": ").append(c.requests).append(" asks, ").append(c.answers)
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
