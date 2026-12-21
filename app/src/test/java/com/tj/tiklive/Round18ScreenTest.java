package com.tj.tiklive;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;

/** Round 18 (F9/F10): live stills on the tablet's own screen (600 x 973 px, 170 dpi); a grid without "tf" keeps its covers. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
public class Round18ScreenTest {
    private Context app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
        LiveStills.clear();
    }

    @After public void tearDown() { LiveStills.clear(); }

    private BrowseView grid(Prefs p) {
        BrowseView bv = new BrowseView(app, p, new BrowseView.Listener() {
            @Override public void onPick(List<Room> shown, int index) { }
            @Override public void onRefresh() { }
            @Override public void onMore() { }
            @Override public void onClose() { }
            @Override public void onSettings() { }
            @Override public void onHold(Room r) { }
        });
        FrameLayout host = new FrameLayout(app);
        host.addView(bv, new FrameLayout.LayoutParams(600, 973));
        host.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(973, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 600, 973);
        return bv;
    }

    private static List<Room> rooms(int n) {
        List<Room> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Room r = new Room();
            r.roomId = "r" + i; r.user = "u" + i; r.status = 2; r.viewers = 100 - i; r.cover = "https://c/" + i + ".jpg";
            Room.Stream s = new Room.Stream();
            s.quality = "hd"; s.hls = "https://c/" + i + ".m3u8"; s.codec = "h264";      // HLS only: no still source
            r.streams.add(s);
            l.add(r);
        }
        return l;
    }

    @Test public void liveStillsDefaultOnAndToggle() {
        Prefs p = new Prefs(app);
        assertTrue(p.liveStills());
        p.setLiveStills(false);
        assertFalse(p.liveStills());
    }

    @Test public void gridWithoutStillSourcesShowsCoversAndDoesNotCrash() {
        BrowseView bv = grid(new Prefs(app));
        bv.onShow();
        bv.replaceAll(rooms(30));
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
        assertNull(LiveStills.get("@u0"));
        bv.onHide();
        bv.onShow();
        bv.release();
    }

    @Test public void aPlayerStillIsKeptAndDroppedWhenTurnedOff() {
        BrowseView bv = grid(new Prefs(app));
        bv.onShow();
        bv.replaceAll(rooms(6));
        Bitmap src = Bitmap.createBitmap(240, 135, Bitmap.Config.ARGB_8888);
        bv.keepStill("@u1", src);
        assertNotNull(LiveStills.get("@u1"));
        bv.stillsToggled(false);
        assertNull(LiveStills.get("@u1"));
        bv.keepStill("@u2", src);
        assertNull("off: nothing kept", LiveStills.get("@u2"));
        bv.release();
    }
}
