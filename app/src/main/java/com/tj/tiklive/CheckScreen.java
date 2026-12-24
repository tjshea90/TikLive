package com.tj.tiklive;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Round 24, tablet: TikTok's check from the phone's page, solved here by hand ({@link CheckWire}). It shows the picture the
 * phone sends and passes on what the finger does, point by point with its own times. Nothing runs before it is opened; when
 * it closes its connection, threads and pictures go.
 */
@SuppressLint("ViewConstructor")
final class CheckScreen extends LinearLayout {
    interface Host {
        /** Opens the connection (worker thread); throws with words for the owner when the phone says no. */
        PhoneLink.Stream open() throws Exception;
        /** The screen closed: {@code gone}: TikTok's check is gone (solved), so TikLive may go on. */
        void closed(boolean gone);
    }

    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextView words;
    private final Button again;
    private final Pane pane;
    private Session session;                                  // main thread; null: nothing is connected
    private boolean shut;

    CheckScreen(Context c, Host host) {
        super(c);
        this.host = host;
        setOrientation(VERTICAL);
        setBackgroundColor(0xF2101010);
        setClickable(true);                                   // touches beside the picture go nowhere behind it
        setKeepScreenOn(true);
        int p = Ui.dp(c, 12);
        setPadding(p, p, p, p);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(VERTICAL);
        texts.addView(Ui.text(c, "TikTok wants a check", 18, Color.WHITE));
        words = Ui.text(c, "", 14, 0xFFCCCCCC);
        words.setMaxLines(4);
        texts.addView(words);
        top.addView(texts, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        again = Ui.button(c, "Try again", true);
        again.setVisibility(GONE);
        again.setOnClickListener(v -> start());
        top.addView(again, margin(8));
        Button x = Ui.pill(c, "✕", true);
        x.setContentDescription("Close the check");
        x.setMinWidth(Ui.dp(c, 48));
        x.setMinimumWidth(Ui.dp(c, 48));
        x.setOnClickListener(v -> close(false));
        top.addView(x, margin(8));
        addView(top, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pane = new Pane(c);
        pane.setContentDescription("TikTok's check on the phone. Solve it with your finger.");
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = p;
        addView(pane, lp);
    }

    private LayoutParams margin(int start) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(Ui.dp(getContext(), start));
        return lp;
    }

    /** Main thread: connects (again). */
    void start() {
        if (shut) return;
        if (session != null) session.end();
        again.setVisibility(GONE);
        pane.clear();
        words.setText(wordsFor(CheckWire.LOADING, ""));
        session = new Session();
        session.begin();
    }

    /** Main thread: closes the screen for good. */
    void close(boolean gone) {
        if (shut) return;
        shut = true;
        if (session != null) { session.end(); session = null; }
        pane.clear();
        host.closed(gone);
    }

    /** What the screen says for the phone's word ({@code why}: the phone's own words, or what went wrong). Pure. */
    static String wordsFor(String state, String why) {
        switch (state) {
            case CheckWire.LOADING: return "Getting the check from the phone's TikTok page…";
            case CheckWire.CHECK: return "Solve it with your finger. It goes to TikTok's page on the phone.";
            case CheckWire.GONE: return "The check is gone. TikLive goes on.";
            case CheckWire.NONE: return "TikTok shows no check now.";
            case CheckWire.PHONE: return "TikTok's page is open on the phone's own screen: solve the check there.";
            case CheckWire.SIGNIN: return "The phone's TikTok page is open for sign-in. Finish that on the phone first.";
            case CheckWire.SECRET: return "TikTok asks for a sign-in on that page. That stays on the phone: open TikLive there and tap Show TikTok page.";
            case CheckWire.BUSY: return "The phone's TikTok page is still busy. Try again in a moment.";
            case CheckWire.IDLE: return "Nobody touched the check for 3 minutes, so the phone stopped showing it.";
            case CheckWire.FAILED: return "The phone's TikTok page did not show the check. Try again, or on the phone open TikLive and tap Show TikTok page.";
            default: return why == null || why.isEmpty() ? "The connection to the phone ended." : why;
        }
    }

    /** Whether trying again from here can help. Pure. */
    static boolean mayRetry(String state) { return !CheckWire.GONE.equals(state) && !CheckWire.NONE.equals(state) && !CheckWire.LOADING.equals(state) && !CheckWire.CHECK.equals(state); }

    // ---------------------------------------------------------------- the connection

    private final class Session {
        private volatile boolean over;
        private volatile PhoneLink.Stream link;
        private final LinkedBlockingQueue<CheckWire.Msg> out = new LinkedBlockingQueue<>(2000);
        private int pictures;
        private long bytes, began = SystemClock.elapsedRealtime();

        void begin() { new Thread(this::run, "check-view").start(); }

        /** Any thread. */
        void end() {
            over = true;
            out.offer(new CheckWire.Msg(0, new byte[0]));          // the writer wakes up and ends
            final PhoneLink.Stream l = link;
            if (l != null) new Thread(l::close, "check-close").start();      // closing may write: never on the main thread
        }

        void send(int kind, byte[] body) { if (!over) out.offer(new CheckWire.Msg(kind, body)); }

        private void run() {
            String word = CheckWire.ENDED, why = "";
            try {
                PhoneLink.Stream l = host.open();
                link = l;
                if (over) return;
                new Thread(() -> write(l.out), "check-touch").start();
                word = read(l.in);
            } catch (IOException e) {
                why = over ? "" : "The connection to the phone ended (" + e.getMessage() + ").";
            } catch (Exception e) {
                why = String.valueOf(e.getMessage());
            } finally {
                boolean mine = !over;
                end();
                Diag.log("the check on this tablet: " + word + (why.isEmpty() ? "" : " (" + why + ")") + ", " + pictures + " pictures, "
                        + bytes / 1024 + " KB in " + (SystemClock.elapsedRealtime() - began) / 1000 + " s");
                final String w = word, y = why;
                if (mine) main.post(() -> ended(this, w, y));
            }
        }

        private String read(DataInputStream in) throws IOException {
            BitmapFactory.Options o = new BitmapFactory.Options();
            while (!over) {
                CheckWire.Msg m = CheckWire.read(in, CheckWire.MAX_PICTURE);
                if (m == null) return CheckWire.ENDED;
                if (m.kind == CheckWire.STATE) {
                    String s = new String(m.body, StandardCharsets.UTF_8);
                    if (CheckWire.last(s)) return s;
                    main.post(() -> { if (session == this) words.setText(wordsFor(s, "")); });
                } else if (m.kind == CheckWire.PICTURE) {
                    final int seq = CheckWire.int4(m.body, 0), place = CheckWire.int4(m.body, 4);
                    pictures++;
                    bytes += m.body.length;
                    final Bitmap b = decode(m.body, o);
                    if (b == null) { send(CheckWire.ACK, CheckWire.ints(seq)); continue; }
                    main.post(() -> { if (session == this) pane.show(b, seq, place); else pane.spare(b); });
                }
            }
            return CheckWire.ENDED;
        }

        private Bitmap decode(byte[] body, BitmapFactory.Options o) {
            int at = CheckWire.PICTURE_HEAD, n = body.length - at;
            o.inMutable = true;
            o.inBitmap = pane.takeSpare();
            try { return BitmapFactory.decodeByteArray(body, at, n, o); }
            catch (IllegalArgumentException e) { o.inBitmap = null; return BitmapFactory.decodeByteArray(body, at, n, o); }     // another size
        }

        private void write(DataOutputStream to) {
            try {
                while (!over) {
                    CheckWire.Msg m = out.poll(5, TimeUnit.SECONDS);
                    if (over) return;
                    if (m == null) m = new CheckWire.Msg(CheckWire.ALIVE, new byte[0]);
                    CheckWire.write(to, m.kind, m.body);
                }
            } catch (Exception gone) { /* the reader says how it ended */ }
        }
    }

    private void ended(Session s, String state, String why) {
        if (session != s || shut) return;
        session = null;
        pane.clear();
        if (CheckWire.GONE.equals(state) || CheckWire.NONE.equals(state)) { close(true); return; }
        words.setText(wordsFor(state, why));
        again.setVisibility(mayRetry(state) ? VISIBLE : GONE);
    }

    // ---------------------------------------------------------------- the picture and the finger

    /** Where a picture of {@code w} x {@code h} sits in a pane, whole and as big as fits ({@code up}: at most so many times its size). Pure. */
    static float[] fit(int w, int h, int paneW, int paneH, float up) {
        float k = Math.min(up, Math.min(paneW / (float) w, paneH / (float) h));
        float dw = w * k, dh = h * k, l = (paneW - dw) / 2, t = (paneH - dh) / 2;
        return new float[]{l, t, l + dw, t + dh};
    }

    /** One finger's event as points on the picture at {@code at} (left, top, right, bottom), with the times the screen gave. Pure but for the event. */
    static List<CheckWire.Point> pointsOf(MotionEvent e, int finger, int action, float[] at) {
        List<CheckWire.Point> l = new ArrayList<>();
        int i = e.findPointerIndex(finger);
        if (i < 0) return l;
        float w = at[2] - at[0], h = at[3] - at[1];
        if (action == CheckWire.MOVE) for (int k = 0; k < e.getHistorySize(); k++) {
            l.add(new CheckWire.Point(CheckWire.MOVE, (int) (e.getHistoricalEventTime(k) - e.getDownTime()), (e.getHistoricalX(i, k) - at[0]) / w, (e.getHistoricalY(i, k) - at[1]) / h));
        }
        l.add(new CheckWire.Point(action, action == CheckWire.DOWN ? 0 : (int) (e.getEventTime() - e.getDownTime()), (e.getX(i) - at[0]) / w, (e.getY(i) - at[1]) / h));
        return l;
    }

    private final class Pane extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF to = new RectF();
        private Bitmap bmp;
        private int seq, place, shownSeq;
        private final ArrayList<Bitmap> spares = new ArrayList<>();        // guarded by itself: pictures to decode into again
        private int finger = -1, fingerPlace;
        private float[] fingerAt;

        Pane(Context c) { super(c); }

        void show(Bitmap b, int seq, int place) {
            Bitmap old = bmp;
            bmp = b;
            this.seq = seq;
            this.place = place;
            if (old != null) spare(old);
            invalidate();
        }

        /** A picture no longer shown; decoded into again only two pictures later, when the screen has let it go. */
        void spare(Bitmap b) { synchronized (spares) { spares.add(b); while (spares.size() > 3) spares.remove(0); } }
        Bitmap takeSpare() { synchronized (spares) { return spares.size() >= 2 ? spares.remove(0) : null; } }

        void clear() {
            finger = -1;
            bmp = null;
            seq = shownSeq = 0;                                    // the next connection counts its pictures from 1 again
            synchronized (spares) { spares.clear(); }
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            if (bmp == null) return;
            float[] f = fit(bmp.getWidth(), bmp.getHeight(), getWidth(), getHeight(), 2f);
            to.set(f[0], f[1], f[2], f[3]);
            c.drawBitmap(bmp, null, to, paint);
            if (shownSeq != seq) {
                shownSeq = seq;
                if (session != null) session.send(CheckWire.ACK, CheckWire.ints(seq));       // on the screen: the next may come
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    finger = -1;
                    if (bmp == null || !to.contains(e.getX(), e.getY())) return true;
                    finger = e.getPointerId(0);
                    fingerPlace = place;
                    fingerAt = new float[]{to.left, to.top, to.right, to.bottom};
                    requestUnbufferedDispatch(e);                  // every point at once, not once per frame
                    give(e, CheckWire.DOWN);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (finger >= 0) give(e, CheckWire.MOVE);
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    if (finger < 0 || e.getPointerId(e.getActionIndex()) != finger) return true;
                    give(e, CheckWire.UP);
                    finger = -1;
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (finger >= 0) give(e, e.getActionMasked() == MotionEvent.ACTION_UP ? CheckWire.UP : CheckWire.CANCEL);
                    finger = -1;
                    return true;
                default:
                    return true;
            }
        }

        private void give(MotionEvent e, int action) {
            List<CheckWire.Point> l = pointsOf(e, finger, action, fingerAt);
            if (session != null && !l.isEmpty()) session.send(CheckWire.TOUCH, CheckWire.touch(fingerPlace, l));
        }
    }
}
