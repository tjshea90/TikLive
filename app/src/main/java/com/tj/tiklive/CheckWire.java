package com.tj.tiklive;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Round 24 (Tj, 2026-12-24: "Is there a way to send the bot checks to my tablet screen so I don't have to switch devices"):
 * what the phone and the tablet say to each other while the tablet shows TikTok's check. One connection, opened by the
 * tablet as {@code GET /check}; after the phone's HTTP header both sides send messages: one byte for the kind, four for the
 * length, then the body.
 *
 * Phone to tablet: {@link #STATE} (a word, a line of text) and {@link #PICTURE} (its number, the number of the place on the
 * page it shows, its size, a JPEG). Tablet to phone: {@link #ACK} (that picture is on the screen, the next may come),
 * {@link #TOUCH} (what the finger on the tablet did, point by point with its own times) and {@link #ALIVE}.
 *
 * Tj solves the check: only the finger's own points travel; nothing here makes, adds or smooths one. Pure, unit-tested.
 */
final class CheckWire {
    private CheckWire() {}

    static final int STATE = 'S', PICTURE = 'P', ACK = 'A', TOUCH = 'T', ALIVE = 'K';
    static final String TYPE = "application/x-tiklive-check";

    /** Nothing in either direction is bigger: a longer message means the other side is not TikLive. */
    static final int MAX_PICTURE = 3 << 20, MAX_SMALL = 64 * 1024;

    // What the phone says about the check (STATE).
    static final String LOADING = "loading", CHECK = "check", GONE = "gone", NONE = "none", PHONE = "phone", SIGNIN = "signin",
            BUSY = "busy", FAILED = "failed", SECRET = "secret", IDLE = "idle", ENDED = "ended";

    /** Whether the phone ends the view with this word. */
    static boolean last(String state) { return !LOADING.equals(state) && !CHECK.equals(state); }

    // What a finger did (TOUCH), as MotionEvent numbers its actions.
    static final int DOWN = 0, UP = 1, MOVE = 2, CANCEL = 3;

    static final class Msg {
        final int kind;
        final byte[] body;
        Msg(int kind, byte[] body) { this.kind = kind; this.body = body; }
    }

    static void write(DataOutputStream out, int kind, byte[] body) throws IOException {
        out.writeByte(kind);
        out.writeInt(body.length);
        out.write(body);
        out.flush();
    }

    /** The next message, or null at the end of the connection. {@code max}: the longest body this side takes. */
    static Msg read(DataInputStream in, int max) throws IOException {
        int kind = in.read();
        if (kind < 0) return null;
        int n = in.readInt();
        if (n < 0 || n > max) throw new IOException("a message of " + n + " bytes");
        byte[] b = new byte[n];
        in.readFully(b);
        return new Msg(kind, b);
    }

    // ---------------------------------------------------------------- numbers in a body

    static int int4(byte[] b, int at) throws EOFException {
        if (at < 0 || at + 4 > b.length) throw new EOFException();
        return (b[at] & 0xff) << 24 | (b[at + 1] & 0xff) << 16 | (b[at + 2] & 0xff) << 8 | (b[at + 3] & 0xff);
    }

    static void put4(byte[] b, int at, int v) { b[at] = (byte) (v >>> 24); b[at + 1] = (byte) (v >>> 16); b[at + 2] = (byte) (v >>> 8); b[at + 3] = (byte) v; }

    static byte[] ints(int... v) {
        byte[] b = new byte[v.length * 4];
        for (int i = 0; i < v.length; i++) put4(b, i * 4, v[i]);
        return b;
    }

    // ---------------------------------------------------------------- the picture

    /** Bytes before the JPEG in a {@link #PICTURE}: its number, the place it shows, its width and height. */
    static final int PICTURE_HEAD = 16;

    static byte[] picture(int seq, int place, int w, int h, byte[] jpeg, int len) {
        byte[] b = new byte[PICTURE_HEAD + len];
        put4(b, 0, seq); put4(b, 4, place); put4(b, 8, w); put4(b, 12, h);
        System.arraycopy(jpeg, 0, b, PICTURE_HEAD, len);
        return b;
    }

    // ---------------------------------------------------------------- what the finger did

    /** One point of the finger: {@code t} ms after it went down, {@code x}/{@code y} 0..1 across the picture. */
    static final class Point {
        final int action, t;
        final float x, y;
        Point(int action, int t, float x, float y) { this.action = action; this.t = t; this.x = x; this.y = y; }
    }

    static final int MAX_POINTS = 400;
    private static final int POINT_BYTES = 13;

    /** {@code place}: the number of the place (see {@link #picture}) the finger went down on. */
    static byte[] touch(int place, List<Point> pts) {
        int n = Math.min(MAX_POINTS, pts.size());
        byte[] b = new byte[4 + n * POINT_BYTES];
        put4(b, 0, place);
        for (int i = 0, at = 4; i < n; i++, at += POINT_BYTES) {
            Point p = pts.get(i);
            b[at] = (byte) p.action;
            put4(b, at + 1, p.t);
            put4(b, at + 5, Float.floatToIntBits(p.x));
            put4(b, at + 9, Float.floatToIntBits(p.y));
        }
        return b;
    }

    static int touchPlace(byte[] b) throws EOFException { return int4(b, 0); }

    /** The points of a {@link #TOUCH}; one that is damaged (an unknown action, a place that is no number) ends the list. */
    static List<Point> points(byte[] b) throws EOFException {
        List<Point> l = new ArrayList<>();
        for (int at = 4; at + POINT_BYTES <= b.length && l.size() < MAX_POINTS; at += POINT_BYTES) {
            int a = b[at], t = int4(b, at + 1);
            float x = Float.intBitsToFloat(int4(b, at + 5)), y = Float.intBitsToFloat(int4(b, at + 9));
            if (a < DOWN || a > CANCEL || t < 0 || Float.isNaN(x) || Float.isNaN(y)) break;
            l.add(new Point(a, t, Math.max(0, Math.min(1, x)), Math.max(0, Math.min(1, y))));
        }
        return l;
    }

    // ---------------------------------------------------------------- the place on the page

    /** Room (CSS pixels) a check's card may move or grow before the picture's place follows it (the slider's piece moves). */
    static final float STILL = 10;
    /** The picture's longest side: enough to see a puzzle's gap on the tablet, small enough for 12 pictures a second. */
    static final int MAX_SIDE = 720;

    /**
     * The place (in the page view's own pixels: left, top, width, height) the picture shows, from the check's card as
     * bridge.js measured it (CSS pixels of a {@code vw} x {@code vh} page) on a view of {@code viewW} x {@code viewH} pixels.
     * Without a card there is none (null: nothing is pictured), unless the page itself is the check ({@code whole}, TikTok's
     * /captcha address). Null too when the numbers make no sense. Pure.
     */
    static int[] place(double x, double y, double w, double h, double vw, double vh, int viewW, int viewH, boolean whole) {
        if (!(vw > 0) || !(vh > 0) || viewW <= 0 || viewH <= 0) return null;
        double k = viewW / vw, ky = viewH / vh;
        if (!(w > 0) || !(h > 0)) return whole ? new int[]{0, 0, viewW, viewH} : null;
        int l = (int) Math.max(0, Math.floor(x * k)), t = (int) Math.max(0, Math.floor(y * ky));
        int r = (int) Math.min(viewW, Math.ceil((x + w) * k)), b = (int) Math.min(viewH, Math.ceil((y + h) * ky));
        if (r - l < 20 || b - t < 20) return null;
        return new int[]{l, t, r - l, b - t};
    }

    /** Whether {@code now} is still the place {@code old} ({@code slack}: view pixels each edge may differ). Pure. */
    static boolean samePlace(int[] old, int[] now, float slack) {
        if (old == null || now == null) return false;
        return Math.abs(old[0] - now[0]) <= slack && Math.abs(old[1] - now[1]) <= slack
                && Math.abs(old[0] + old[2] - now[0] - now[2]) <= slack && Math.abs(old[1] + old[3] - now[1] - now[3]) <= slack;
    }

    /** The picture's size for a place: never bigger than the page itself, {@link #MAX_SIDE} at most. Pure. */
    static int[] pictureSize(int w, int h) {
        float k = Math.min(1f, MAX_SIDE / (float) Math.max(w, h));
        return new int[]{Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k))};
    }

    // ---------------------------------------------------------------- how often the page is drawn

    static final long FAST_MS = 50, SLOW_MS = 500, FAST_FOR_MS = 2500;

    /** The pause before the next look at the page: quick while the finger works or the picture moves, slow when all is still. Pure. */
    static long pace(boolean fingerDown, long sinceTouchMs, long sinceChangeMs) {
        return fingerDown || sinceTouchMs < FAST_FOR_MS || sinceChangeMs < FAST_FOR_MS ? FAST_MS : SLOW_MS;
    }

    // ---------------------------------------------------------------- the notice

    /**
     * Whether the tablet should say that TikTok wants a check: {@code now} is the number of the check on the phone (0 none),
     * {@code later} the one Tj put off. Pure.
     */
    static boolean notice(int now, int later, boolean showing) { return now != 0 && now != later && !showing; }
}
