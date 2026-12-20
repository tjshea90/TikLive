package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Round 12: the Browse screen's new parts on the tablet's own screen (600 x 973 px, 170 dpi, font 1.2). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
public class Round12ScreenTest {
    private Context app;
    private int asked;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
        asked = 0;
    }

    private static Room room(String user, long viewers) {
        Room r = new Room();
        r.user = user;
        r.nick = user.toUpperCase();
        r.roomId = "id" + user;
        r.status = 2;
        r.viewers = viewers;
        return r;
    }

    private BrowseView grid(Prefs prefs) {
        return new BrowseView(app, prefs, new BrowseView.Listener() {
            @Override public void onPick(List<Room> shown, int index) { }
            @Override public void onRefresh() { }
            @Override public void onMore() { asked++; }
            @Override public void onClose() { }
            @Override public void onSettings() { }
            @Override public void onHold(Room r) { }
        });
    }

    private static void layout(View v) {
        if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
        FrameLayout host = new FrameLayout(v.getContext());
        host.addView(v, new FrameLayout.LayoutParams(600, 973));
        host.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(973, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 600, 973);
    }

    /** F21: the bar keeps the title and every pill (🔍 ★ order filter ⟳ ⚙ ✕) inside 600 px at font 1.2, longest filter label. */
    @Test public void browseBarFitsWithSearchAndFavorites() {
        RuntimeEnvironment.setFontScale(1.2f);
        Prefs prefs = new Prefs(app);
        prefs.setBrowseFilter(3);                         // the longest label: "♀ first (♂ hidden)"
        prefs.setBrowseOrder(Prefs.ORDER_FORYOU);         // the longest order label
        BrowseView bv = grid(prefs);
        layout(bv);
        LinearLayout bar = (LinearLayout) bv.getChildAt(0);
        assertEquals(8, bar.getChildCount());             // title + 7 pills
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            assertTrue("inside the screen: " + i, c.getRight() <= bar.getWidth());
            assertTrue("drawn: " + i, c.getWidth() > 0);
        }
        assertEquals("🔍", ((Button) bar.getChildAt(1)).getText().toString());
        assertEquals("★", ((Button) bar.getChildAt(2)).getText().toString());
        RuntimeEnvironment.setFontScale(1.0f);
    }

    /** F22: a live favorite goes first with its ★ even when the filter would hide it; the star never sticks to a reused card. */
    @Test public void favoritesGoFirstWithAStarPastTheFilter() {
        Prefs prefs = new Prefs(app);
        prefs.addFavorite("Fav");                          // saved lower-case (F12)
        prefs.mark("fav", Prefs.MALE);
        prefs.setBrowseFilter(1);                          // ♀ only: would hide "fav"
        prefs.mark("c", Prefs.FEMALE);
        BrowseView bv = grid(prefs);
        bv.addAll(Arrays.asList(room("c", 900), room("fav", 3), room("z", 50)));
        List<Room> s = bv.shownRooms();
        assertEquals("fav", s.get(0).user);
        assertEquals("c", s.get(1).user);
        assertEquals(2, s.size());
        bv.onShow();
        layout(bv);
        assertEquals(View.VISIBLE, starOf(bv, 0));
        assertEquals(View.GONE, starOf(bv, 1));
        prefs.removeFavorite("FAV");                       // any case
        bv.rebuild();
        layout(bv);
        assertFalse(prefs.isFavorite("fav"));
        assertEquals("c", bv.shownRooms().get(0).user);
        assertEquals(View.GONE, starOf(bv, 0));
        bv.onHide();
    }

    /** F26: checked favorites the feed lacks join "All" at the top; one checked again and not live leaves at once. */
    @Test public void checkedFavoritesJoinAllAndLeaveWhenNotLive() {
        Prefs prefs = new Prefs(app);
        prefs.addFavorite("anna");
        BrowseView bv = grid(prefs);
        bv.replaceAll(Arrays.asList(room("x", 100), room("y", 50)));
        bv.mergeFavorites(Arrays.asList(room("anna", 7)), Arrays.asList("anna"), 0);
        assertEquals("anna", bv.shownRooms().get(0).user);
        assertEquals(3, bv.shownRooms().size());
        bv.mergeFavorites(new ArrayList<>(), Arrays.asList("anna"), 1000);
        assertEquals(2, bv.shownRooms().size());
    }

    /** F11: a first page the filter hides completely asks for the next by itself (the grid has nothing to scroll). */
    @Test public void anAllHiddenFirstPageAsksForMore() {
        Prefs prefs = new Prefs(app);
        prefs.setBrowseFilter(1);                          // ♀ only, nobody marked: all hidden
        BrowseView bv = grid(prefs);
        android.app.Activity a = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get();
        a.setContentView(bv);                              // attached, as on the tablet (a posted ask runs then)
        List<Room> rooms = new ArrayList<>();
        for (int i = 0; i < 40; i++) rooms.add(room("u" + i, i));
        bv.replaceAll(rooms);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals(1, asked);
        assertTrue(bv.shownRooms().isEmpty());
    }

    private static int starOf(BrowseView bv, int cell) {
        android.widget.GridView g = findGrid(bv);
        ViewGroup card = (ViewGroup) g.getChildAt(cell);
        FrameLayout art = (FrameLayout) card.getChildAt(0);
        for (int i = 0; i < art.getChildCount(); i++) {
            View v = art.getChildAt(i);
            if (v instanceof TextView && "★".contentEquals(((TextView) v).getText())) return v.getVisibility();
        }
        throw new AssertionError("no star view");
    }

    private static android.widget.GridView findGrid(ViewGroup v) {
        for (int i = 0; i < v.getChildCount(); i++) {
            View c = v.getChildAt(i);
            if (c instanceof android.widget.GridView) return (android.widget.GridView) c;
            if (c instanceof ViewGroup) { android.widget.GridView g = findGrid((ViewGroup) c); if (g != null) return g; }
        }
        return null;
    }
}
