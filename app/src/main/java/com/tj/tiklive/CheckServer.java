package com.tj.tiklive;

import android.graphics.Bitmap;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Round 24, phone: one tablet looks at TikTok's check on the phone's page and solves it by hand ({@link CheckWire}). Only the
 * check's place on the page is sent, only while the page says that a check shows, and never when it asks for a sign-in or a
 * password ({@link TikTokBridge#checkShot}); no picture is kept or written to the log. The finger's own points go to the page
 * as they come. The view ends by itself: the check is gone, nobody touched it for a while, or the tablet left.
 */
final class CheckServer {
    /** What the helper's service lends: the CPU hold and whether it is stopping. */
    interface Host {
        void work();                 // still working: the CPU stays awake
        boolean stopped();
    }

    /** Nothing touched for this long: the view ends (the phone would draw its page for nobody). */
    static final long IDLE_MS = 3 * 60_000;
    /** The tablet says it is there every 5 s: silent for this long, it has gone. */
    static final int SILENT_MS = 15_000;
    /** And the phone says a word at least this often (the tablet gives up after 30 s of nothing). */
    static final long SAY_MS = 8_000;
    /** The check must be gone this long before it counts as passed (TikTok swaps puzzles: one goes, the next comes). */
    static final long GONE_MS = 1500;
    /** The same while its page is not all there (TikTok loads it again after the check: the next puzzle may come with it). */
    static final long GONE_LOADING_MS = 6000;
    /** The page's script gives no answer for this long: the view ends. */
    static final long SILENT_PAGE_MS = 15_000;
    /** A page opened again for its check: this long to load, and this long for the check to show up on it once it is there. */
    static final long LOAD_MS = 30_000, SHOW_MS = 7000;

    private static CheckServer now;                              // the view that runs (guarded by the class)

    private final TikTokBridge bridge;
    private final Socket sock;
    private final Host host;
    private DataOutputStream out;
    private volatile long sentAt;                                // when the tablet last heard anything
    private volatile boolean open = true;

    // Shared by the two threads (hold this): the place shown last and its number, the picture the tablet has confirmed.
    private int[] place;
    private int placeNo, acked;
    private boolean finger;                                      // the tablet's finger is down
    private int fingerPlace;                                     // on the place with this number
    private int[] fingerAt;
    private long fingerDown;                                     // the phone's uptime when it went down
    private long touchedAt = SystemClock.elapsedRealtime();

    private CheckServer(TikTokBridge bridge, Socket sock, Host host) { this.bridge = bridge; this.sock = sock; this.host = host; }

    /** Serves {@code /check} on this worker thread until the view ends. A newer view ends an older one. */
    static void serve(TikTokBridge bridge, Socket sock, Host host) throws IOException {
        CheckServer c = new CheckServer(bridge, sock, host), old;
        synchronized (CheckServer.class) { old = now; now = c; }
        if (old != null) old.close();
        try { c.run(); }
        finally { synchronized (CheckServer.class) { if (now == c) now = null; } }
    }

    private void close() {
        open = false;
        try { sock.close(); } catch (IOException ignored) { }
    }

    private void run() throws IOException {
        sock.setTcpNoDelay(true);
        sock.setSoTimeout(SILENT_MS);
        out = new DataOutputStream(new java.io.BufferedOutputStream(sock.getOutputStream(), 32 * 1024));
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + CheckWire.TYPE + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        say(CheckWire.LOADING);
        String no = bridge.checkBegin();
        // An older view of this tablet (its screen came back) may still be ending.
        for (int i = 0; i < 20 && CheckWire.BUSY.equals(no) && open && !host.stopped(); i++) { SystemClock.sleep(150); no = bridge.checkBegin(); }
        if (!no.isEmpty()) {
            Diag.log("the tablet asked for TikTok's check: " + no);
            lastWord(no);
            sock.setSoTimeout(2000);
            try { listen(); } catch (IOException ignored) { }             // until the tablet has read it and closed
            return;
        }
        final Thread sender = new Thread(() -> {
            String end = CheckWire.ENDED;
            try { end = show(); }
            catch (IOException gone) { /* the tablet left */ }
            catch (Throwable e) { Diag.log("the check on the tablet: " + e); }
            finally {
                bridge.checkEnd();                                        // first, so the tablet's next ask finds the page free
                Diag.log("the tablet's view of the check ended: " + end);
                try { if (open) lastWord(end); } catch (IOException ignored) { }
                open = false;
            }
        }, "check-view");
        sender.start();
        try { listen(); }
        catch (IOException gone) { /* the tablet left, or the view ended */ }
        finally {
            open = false;
            sender.interrupt();
            try { sender.join(6000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            close();
        }
    }

    /** The view's last word; the tablet closes the connection when it has read it (closing here first could lose the word). */
    private void lastWord(String w) throws IOException {
        say(w);
        try { sock.shutdownOutput(); } catch (IOException ignored) { }
    }

    // ---------------------------------------------------------------- pictures out

    /** Until the view ends; answers its last word. */
    private String show() throws IOException {
        final long began = SystemClock.elapsedRealtime();
        long readyAt = -1, goneAt = -1, loadAt = began, silentAt = -1, bareAt = -1, changedAt = began, heldAt = began;
        boolean seen = false;
        int seq = 0;
        Bitmap bmp = null;
        byte[] last = null, px = null;
        String said = CheckWire.LOADING;
        while (open && !host.stopped()) {
            long t = SystemClock.elapsedRealtime();
            if (t - heldAt > 20_000) { heldAt = t; host.work(); }
            if (t - sentAt > SAY_MS) say(said);                           // a still picture sends nothing: the tablet hears that the phone is there
            int[] keep;
            boolean down;
            long touched;
            synchronized (this) { keep = place; down = finger; touched = touchedAt; }
            if (t - touched > IDLE_MS) return CheckWire.IDLE;
            TikTokBridge.CheckShot s = bridge.checkShot(keep, down, bmp, 4000);
            if (!open) break;
            t = SystemClock.elapsedRealtime();
            if (!s.ended.isEmpty()) return s.ended;
            if (s.failed) return CheckWire.FAILED;
            if (s.cap && s.secret) return CheckWire.SECRET;                // a sign-in or a password beside the check: never shown
            if (!s.answered && !s.loading) {
                if (silentAt < 0) silentAt = t;
                if (t - silentAt > SILENT_PAGE_MS) return CheckWire.FAILED;
                SystemClock.sleep(300);
                continue;
            }
            silentAt = -1;
            if (s.cap) {
                goneAt = readyAt = loadAt = -1;
                if (s.picture == null) {
                    // The check is there but nothing of it is drawn yet (or its place cannot be told): never the page instead.
                    if (bareAt < 0) bareAt = t;
                    if (t - bareAt > LOAD_MS) return CheckWire.FAILED;
                } else {
                    seen = true;
                    bareAt = -1;
                    bmp = s.picture;
                    int n = bmp.getByteCount();
                    if (px == null || px.length != n) { px = new byte[n]; last = null; }
                    bmp.copyPixelsToBuffer(ByteBuffer.wrap(px));
                    int no;
                    boolean moved;
                    synchronized (this) {
                        moved = !Arrays.equals(place, s.place);
                        if (moved) { place = s.place; placeNo++; }
                        no = placeNo;
                    }
                    if (moved || last == null || !Arrays.equals(px, last)) {
                        if (last == null) last = new byte[n];
                        byte[] was = last; last = px; px = was;             // kept to compare the next one with
                        changedAt = t;
                        ByteArrayOutputStream jpeg = new ByteArrayOutputStream(64 * 1024);
                        bmp.compress(Bitmap.CompressFormat.JPEG, 80, jpeg);
                        byte[] j = jpeg.toByteArray();
                        send(CheckWire.PICTURE, CheckWire.picture(++seq, no, bmp.getWidth(), bmp.getHeight(), j, j.length));
                        if (!CheckWire.CHECK.equals(said)) { said = CheckWire.CHECK; say(said); }
                        waitFor(seq);
                    }
                }
            } else if (s.loading || !seen && !s.ready) {
                // Its page is opened again: the check comes with it.
                bareAt = goneAt = readyAt = -1;
                if (loadAt < 0) loadAt = t;
                if (t - loadAt > LOAD_MS) return CheckWire.FAILED;
                if (!CheckWire.LOADING.equals(said)) { said = CheckWire.LOADING; say(said); }
            } else {
                bareAt = loadAt = -1;
                if (!s.ready) readyAt = -1; else if (readyAt < 0) readyAt = t;
                if (goneAt < 0) goneAt = t;
                if (seen ? (s.ready ? t - readyAt > GONE_MS : t - goneAt > GONE_LOADING_MS) : t - readyAt > SHOW_MS) {
                    bridge.checkPassed();
                    return CheckWire.GONE;
                }
            }
            synchronized (this) {
                // A finger that goes down ends the slow pause; the quick one always passes, so the page has time for the finger.
                while (open) {
                    long now = SystemClock.elapsedRealtime(), rest = CheckWire.pace(finger, now - touchedAt, now - changedAt) - (now - t);
                    if (rest <= 0) break;
                    try { wait(rest); } catch (InterruptedException e) { return CheckWire.ENDED; }
                }
            }
        }
        return CheckWire.ENDED;
    }

    /** One picture at a time: the next goes only once the tablet shows this one (2 s at most, so a lost word stops nothing). */
    private synchronized void waitFor(int seq) {
        long end = SystemClock.elapsedRealtime() + 2000;
        for (long left = 2000; open && acked < seq && left > 0; left = end - SystemClock.elapsedRealtime()) {
            try { wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private void say(String state) throws IOException { send(CheckWire.STATE, state.getBytes(StandardCharsets.UTF_8)); }

    private void send(int kind, byte[] body) throws IOException {
        synchronized (out) { CheckWire.write(out, kind, body); }
        sentAt = SystemClock.elapsedRealtime();
    }

    // ---------------------------------------------------------------- the finger in

    private void listen() throws IOException {
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(sock.getInputStream(), 4096));
        while (true) {
            CheckWire.Msg m = CheckWire.read(in, CheckWire.MAX_SMALL);
            if (m == null) return;
            if (!open) continue;                                          // the view is over: only its end is waited for
            if (m.kind == CheckWire.ACK) synchronized (this) { acked = Math.max(acked, CheckWire.int4(m.body, 0)); notifyAll(); }
            else if (m.kind == CheckWire.TOUCH) touch(CheckWire.touchPlace(m.body), CheckWire.points(m.body));
        }
    }

    /** The finger's points, on the place it went down on; a finger that goes down on a picture that is no longer shown is left out. */
    private void touch(int no, List<CheckWire.Point> pts) {
        for (CheckWire.Point p : pts) {
            int[] at;
            long down;
            synchronized (this) {
                if (p.action == CheckWire.DOWN) {
                    finger = place != null && no == placeNo;
                    fingerPlace = no;
                    fingerAt = place;
                    fingerDown = SystemClock.uptimeMillis() - p.t;
                } else if (!finger || no != fingerPlace) continue;
                if (!finger) continue;
                at = fingerAt;
                down = fingerDown;
                touchedAt = SystemClock.elapsedRealtime();
                if (p.action == CheckWire.UP || p.action == CheckWire.CANCEL) finger = false;
                notifyAll();                                    // the next picture now, not after the slow pause
            }
            bridge.checkTouch(p.action, down, down + p.t, at[0] + p.x * at[2], at[1] + p.y * at[3]);
        }
    }
}
