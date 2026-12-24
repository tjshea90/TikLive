package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/** Round 24: the notice and the check's screen on the tablet, against a small stand-in for the phone. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
public class Round24ScreenTest {
    private Context app;
    private ServerSocket phone;
    private ActivityController<PlayerActivity> ac;
    private volatile int chk;                                  // the check on the stand-in phone's page
    private volatile String sayResult = "check", refuse = "";
    private final Object changed = new Object();
    private volatile DataOutputStream toTablet;
    private volatile int views, waits;
    private volatile boolean viewEnded;
    private final List<CheckWire.Msg> heard = new CopyOnWriteArrayList<>();

    @Before public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
        new File(app.getCacheDir(), "browse.json").delete();
        phone = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        new Prefs(app).setPhoneAddress("127.0.0.1:" + phone.getLocalPort());
        Thread t = new Thread(() -> {
            while (!phone.isClosed()) {
                try { Socket s = phone.accept(); Thread w = new Thread(() -> answer(s)); w.setDaemon(true); w.start(); }
                catch (Exception e) { return; }
            }
        });
        t.setDaemon(true);
        t.start();
        SystemClock.setCurrentTimeMillis(1_000_000_000L);
    }

    @After public void tearDown() throws Exception {
        if (ac != null) ac.pause().stop().destroy();
        phone.close();
        LiveStills.clear();
    }

    private void answer(Socket s) {
        try (Socket c = s) {
            DataInputStream in = new DataInputStream(c.getInputStream());
            StringBuilder head = new StringBuilder();
            for (int b; head.indexOf("\r\n\r\n") < 0 && (b = in.read()) >= 0; ) head.append((char) b);
            if (head.length() == 0) return;
            String path = head.substring(0, head.indexOf("\r\n")).split(" ")[1];
            android.net.Uri u = android.net.Uri.parse("http://x" + path);
            if ("/check".equals(u.getPath()) && refuse.isEmpty()) { view(c, in); return; }
            String body;
            if ("/wait".equals(u.getPath())) {
                waits++;
                String ck = u.getQueryParameter("ck");
                assertNotNull("the tablet says which check it knows", ck);
                synchronized (changed) { for (long end = System.nanoTime() + 15_000_000_000L; Integer.parseInt(ck) == chk && System.nanoTime() < end && !phone.isClosed(); ) changed.wait(200); }
                body = new JSONObject().put("ok", true).put("seq", 1).put("pv", 0).put("chk", chk).toString();
            } else if ("/check".equals(u.getPath())) body = new JSONObject().put("ok", false).put("error", refuse).toString();
            else if ("/say".equals(u.getPath())) body = new JSONObject().put("ok", true).put("result", sayResult).put("note", HelperService.sayWords(sayResult)).toString();
            else body = new JSONObject().put("ok", true).put("rooms", new JSONArray()).toString();
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            c.getOutputStream().write(b);
            c.getOutputStream().flush();
        } catch (Exception ignored) { }
    }

    /** The stand-in's side of the check: it only listens; the test says what goes to the tablet. */
    private void view(Socket c, DataInputStream in) throws Exception {
        DataOutputStream out = new DataOutputStream(c.getOutputStream());
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + CheckWire.TYPE + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        viewEnded = false;
        toTablet = out;
        views++;
        try { for (CheckWire.Msg m; (m = CheckWire.read(in, 1 << 20)) != null; ) heard.add(m); }
        finally { viewEnded = true; }
    }

    private static void until(String what, BooleanSupplier done) throws Exception {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue("in time: " + what, System.nanoTime() < end);
            ShadowLooper.idleMainLooper();
            Thread.sleep(10);
        }
        ShadowLooper.idleMainLooper();
    }

    private Object get(String field) {
        try { Field f = PlayerActivity.class.getDeclaredField(field); f.setAccessible(true); return f.get(ac.get()); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = PlayerActivity.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(ac.get(), args);
    }

    private void open() { ac = Robolectric.buildActivity(PlayerActivity.class).create().start().resume().visible(); }
    private boolean notice() { View b = (View) get("checkBar"); return b != null && b.getVisibility() == View.VISIBLE; }
    private CheckScreen screen() { return (CheckScreen) get("checkScreen"); }
    private void check(int n) { synchronized (changed) { chk = n; changed.notifyAll(); } }

    private static <T extends TextView> T find(View v, Class<T> type, String text) {
        if (type.isInstance(v) && ((TextView) v).getText().toString().contains(text) && v.getVisibility() == View.VISIBLE) return type.cast(v);
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { T t = find(((ViewGroup) v).getChildAt(i), type, text); if (t != null) return t; }
        return null;
    }

    private void tap(View in, String text) { Button b = find(in, Button.class, text); assertNotNull(text, b); b.performClick(); ShadowLooper.idleMainLooper(); }

    /** A black picture of 200 x 200. */
    private static final String JPEG = "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCADIAMgBAREA/8QA"
            + "HwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3"
            + "ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3"
            + "+Pn6/9oACAEBAAA/APn+iiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiii"
            + "iiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiii"
            + "iiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiii"
            + "iiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiii"
            + "iiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiiv//Z";

    private void picture(int seq, int place) throws Exception {
        byte[] j = java.util.Base64.getDecoder().decode(JPEG);
        CheckWire.write(toTablet, CheckWire.PICTURE, CheckWire.picture(seq, place, 200, 200, j, j.length));
    }

    private void say(String w) throws Exception { CheckWire.write(toTablet, CheckWire.STATE, w.getBytes(StandardCharsets.UTF_8)); }

    private View pane() { ViewGroup s = screen(); return s.getChildAt(s.getChildCount() - 1); }
    private void draw() { Bitmap b = Bitmap.createBitmap(564, 915, Bitmap.Config.ARGB_8888); screen().draw(new Canvas(b)); }
    private long heard(int kind) { return heard.stream().filter(m -> m.kind == kind).count(); }

    private void finger(int action, long down, long at, float x, float y) {
        MotionEvent e = MotionEvent.obtain(down, at, action, x, y, 0);
        pane().dispatchTouchEvent(e);
        e.recycle();
    }

    @Test public void theNoticeComesOnlyWithACheckAndLaterPutsThatOneOff() throws Exception {
        open();
        until("the tablet asks the phone", () -> waits > 0);
        assertFalse(notice());
        check(77);
        until("the notice", this::notice);
        assertEquals(0, views);                                            // nothing is asked of the phone before Tj taps
        tap((View) get("root"), "Later");
        assertFalse(notice());
        check(78);
        until("the next check's notice", this::notice);
        check(0);
        until("no check, no notice", () -> !notice());
    }

    @Test public void theCheckOpensTakesTheFingerAndClosesWhenItIsGone() throws Exception {
        open();
        check(77);
        until("the notice", this::notice);
        tap((View) get("root"), "Solve it here");
        assertFalse(notice());
        until("the view on the phone", () -> views == 1 && toTablet != null);
        assertNotNull(screen());
        assertNotNull(find(screen(), TextView.class, "Getting the check"));
        say(CheckWire.CHECK);
        picture(1, 4);
        until("the picture", () -> { draw(); return heard(CheckWire.ACK) == 1; });
        assertNotNull(find(screen(), TextView.class, "Solve it with your finger"));
        picture(2, 4);
        until("the next picture", () -> { draw(); return heard(CheckWire.ACK) == 2; });

        View p = pane();
        assertTrue(p.getWidth() > 300 && p.getHeight() > 300);
        float cx = p.getWidth() / 2f, cy = p.getHeight() / 2f;
        long t = SystemClock.uptimeMillis();
        finger(MotionEvent.ACTION_DOWN, t, t, 2, 2);                       // beside the picture: nothing goes
        finger(MotionEvent.ACTION_UP, t, t + 20, 2, 2);
        finger(MotionEvent.ACTION_DOWN, t, t, cx, cy);
        finger(MotionEvent.ACTION_MOVE, t, t + 40, cx + 30, cy);
        finger(MotionEvent.ACTION_MOVE, t, t + 90, cx + 60, cy);
        finger(MotionEvent.ACTION_UP, t, t + 130, cx + 60, cy);
        until("the finger's points", () -> heard(CheckWire.TOUCH) == 4);
        CheckWire.Msg[] m = heard.stream().filter(x -> x.kind == CheckWire.TOUCH).toArray(CheckWire.Msg[]::new);
        int[] action = {CheckWire.DOWN, CheckWire.MOVE, CheckWire.MOVE, CheckWire.UP}, at = {0, 40, 90, 130};
        float last = -1;
        for (int i = 0; i < 4; i++) {
            assertEquals(4, CheckWire.touchPlace(m[i].body));
            List<CheckWire.Point> l = CheckWire.points(m[i].body);
            assertEquals(1, l.size());                                     // as many points as the screen gave, none made up
            assertEquals(action[i], l.get(0).action);
            assertEquals(at[i], l.get(0).t);
            assertTrue(l.get(0).x >= last);
            last = l.get(0).x;
        }

        check(0);
        say(CheckWire.GONE);
        until("the screen closes", () -> screen() == null);
        assertFalse(notice());
        until("the connection is closed", () -> viewEnded);
    }

    @Test public void backClosesTheCheckAndTheNoticeStays() throws Exception {
        open();
        check(77);
        until("the notice", this::notice);
        tap((View) get("root"), "Solve it here");
        until("the view on the phone", () -> views == 1);
        ac.get().onBackPressed();
        ShadowLooper.idleMainLooper();
        assertNull(screen());
        assertFalse(ac.get().isFinishing());
        assertTrue(notice());
        until("the connection is closed", () -> viewEnded);
    }

    @Test public void leavingTikLiveEndsTheView() throws Exception {
        open();
        check(77);
        until("the notice", this::notice);
        tap((View) get("root"), "Solve it here");
        until("the view on the phone", () -> views == 1);
        ac.pause().stop();
        assertNull(screen());
        until("the connection is closed", () -> viewEnded);
        ac.start().resume();
    }

    @Test public void aPhoneThatSaysNoIsShownInItsOwnWordsAndCanBeTriedAgain() throws Exception {
        refuse = "unknown /check";
        open();
        check(77);
        until("the notice", this::notice);
        tap((View) get("root"), "Solve it here");
        until("the older phone's words", () -> find(screen(), TextView.class, "older") != null);
        refuse = "";
        tap(screen(), "Try again");
        until("the view on the phone", () -> views == 1);
        say(CheckWire.PHONE);
        until("the phone's own screen has it", () -> find(screen(), TextView.class, "phone's own screen") != null);
        assertNotNull(screen());                                           // it stays until Tj closes it
    }

    @Test public void aMessageStoppedByTheCheckOpensItAndIsReadyToSendAgain() throws Exception {
        open();
        if ((Boolean) get("browseOpen")) call("closeBrowse", new Class<?>[]{boolean.class}, false);
        Room r = new Room();
        r.user = "carla";
        r.roomId = "7400";
        Field f = PlayerActivity.class.getDeclaredField("room");
        f.setAccessible(true);
        f.set(ac.get(), r);
        call("askChat", new Class<?>[0]);
        android.app.AlertDialog d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        android.widget.EditText in = find(d.getWindow().getDecorView(), android.widget.EditText.class, "");
        in.setText("hello there");
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
        until("the check opens by itself", () -> screen() != null && views == 1);
        say(CheckWire.GONE);
        until("the screen closes", () -> screen() == null);
        android.app.AlertDialog again = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(again != d && again.isShowing());
        assertEquals("hello there", find(again.getWindow().getDecorView(), android.widget.EditText.class, "").getText().toString());
        again.dismiss();
    }
}
