package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.robolectric.RuntimeEnvironment;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** Starts the real screens in the JVM, so a crash on start or a broken layout shows up before a build is released. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})      // 29: the tablet's Android 10 Go; 34: the target
public class ScreenSmokeTest {
    private Context app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
        // A phone address that refuses at once, so nothing waits on a network.
        new Prefs(app).setPhoneAddress("127.0.0.1:9");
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

    private static int countCells(View v) {
        if (v instanceof android.widget.GridView) return ((ViewGroup) v).getChildCount();
        if (!(v instanceof ViewGroup)) return 0;
        int n = 0;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) n += countCells(g.getChildAt(i));
        return n;
    }

    @Test public void browseViewSortsFiltersAndDrawsCards() {
        Prefs prefs = new Prefs(app);
        prefs.mark("b", Prefs.MALE);
        prefs.mark("c", Prefs.FEMALE);
        final int[] picked = {-1};
        BrowseView bv = new BrowseView(app, prefs, new BrowseView.Listener() {
            @Override public void onPick(List<Room> shown, int index) { picked[0] = index; }
            @Override public void onRefresh() { }
            @Override public void onMore() { }
            @Override public void onClose() { }
            @Override public void onSettings() { }
            @Override public void onHold(Room r) { }
        });
        List<Room> rooms = new ArrayList<>();
        rooms.add(room("a", 10));
        rooms.add(room("b", 9000));      // marked male: hidden by the default filter
        rooms.add(room("c", 300));
        rooms.add(room("d", -1));
        bv.addAll(rooms);
        bv.onShow();

        List<Room> shown = bv.shownRooms();
        assertEquals(3, shown.size());
        assertEquals("c", shown.get(0).user);
        assertEquals("a", shown.get(1).user);
        assertEquals("d", shown.get(2).user);

        FrameLayout host = new FrameLayout(app);
        host.addView(bv, new FrameLayout.LayoutParams(600, 973));
        host.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(973, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 600, 973);
        assertTrue("the grid draws cards", countCells(bv) >= 3);

        prefs.setBrowseFilter(2);        // All
        bv.rebuild();
        assertEquals(4, bv.shownRooms().size());
        assertEquals("b", bv.shownRooms().get(0).user);
        prefs.setBrowseFewest(true);     // smaller streamers first, unknown counts still last
        bv.rebuild();
        assertEquals("a", bv.shownRooms().get(0).user);
        assertEquals("d", bv.shownRooms().get(3).user);
        prefs.setBrowseFewest(false);
        prefs.setBrowseFilter(1);        // female only
        bv.rebuild();
        assertEquals(1, bv.shownRooms().size());
        bv.onHide();
    }

    private BrowseView plainGrid(Prefs prefs) {
        return new BrowseView(app, prefs, new BrowseView.Listener() {
            @Override public void onPick(List<Room> shown, int index) { }
            @Override public void onRefresh() { }
            @Override public void onMore() { }
            @Override public void onClose() { }
            @Override public void onSettings() { }
            @Override public void onHold(Room r) { }
        });
    }

    @Test public void femaleFirstPutsMarkedOnTopAndReloadKeepsThePlace() {
        Prefs prefs = new Prefs(app);
        prefs.mark("c", Prefs.FEMALE);
        prefs.setBrowseFilter(3);
        BrowseView bv = plainGrid(prefs);
        List<Room> rooms = new ArrayList<>();
        rooms.add(room("a", 10));
        rooms.add(room("e", 5000));
        rooms.add(room("c", 300));
        rooms.add(room("d", -1));
        bv.replaceAll(rooms);
        bv.onShow();
        List<Room> shown = bv.shownRooms();
        assertEquals("c", shown.get(0).user);      // marked first
        assertEquals("e", shown.get(1).user);      // then by viewers
        assertEquals("a", shown.get(2).user);
        assertEquals("d", shown.get(3).user);
        bv.replaceAll(rooms);                      // a reload does not lose or duplicate anything
        assertEquals(4, bv.shownRooms().size());
        bv.onHide();
    }

    @Test public void typedTopicsGetChipsAndCanBeRemoved() {
        Prefs prefs = new Prefs(app);
        String id = prefs.addCustomTopic("Yoga");
        assertEquals("w:yoga", id);
        prefs.setBrowseTopic(id);
        assertEquals("w:yoga", prefs.browseTopic());
        BrowseView bv = plainGrid(prefs);
        FrameLayout host = new FrameLayout(app);
        host.addView(bv, new FrameLayout.LayoutParams(600, 973));
        host.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(973, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 600, 973);
        prefs.removeCustomTopic(id);
        assertEquals(Topics.ALL, prefs.browseTopic());
        bv.buildChips();
        bv.rebuild();
        for (int i = 0; i < 4; i++) assertEquals("w:t" + i, prefs.addCustomTopic("t" + i));
        assertEquals(null, prefs.addCustomTopic("t4"));          // at most four of your own
        assertEquals(4, prefs.customTopics().size());
    }

    @Test public void cardBadgeMarksFemale() {
        Prefs prefs = new Prefs(app);
        BrowseView bv = plainGrid(prefs);
        List<Room> rooms = new ArrayList<>();
        rooms.add(room("a", 10));
        bv.replaceAll(rooms);
        bv.onShow();
        FrameLayout host = new FrameLayout(app);
        host.addView(bv, new FrameLayout.LayoutParams(600, 973));
        host.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(973, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 600, 973);
        View badge = findByDescription(bv, "Mark as female");
        assertTrue("a ♀ badge is on the card", badge != null);
        badge.performClick();
        assertEquals(Prefs.FEMALE, prefs.markOf("a"));
        host.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(973, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 600, 973);
        findByDescription(bv, "Mark as female").performClick();      // again clears it
        assertEquals(Prefs.NONE, prefs.markOf("a"));
        bv.onHide();
    }

    private static View findByDescription(View v, String d) {
        if (d.equals(String.valueOf(v.getContentDescription())) && v instanceof android.widget.TextView) return v;
        if (!(v instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) { View f = findByDescription(g.getChildAt(i), d); if (f != null) return f; }
        return null;
    }

    @Test public void savedDeadTopicOpensOnAll() {
        Prefs prefs = new Prefs(app);
        prefs.setBrowseTopic("cats");
        prefs.setTopicWorked(false);
        ActivityController<PlayerActivity> c = Robolectric.buildActivity(PlayerActivity.class).create().start().resume();
        assertEquals(Topics.ALL, new Prefs(app).browseTopic());
        c.pause().stop().destroy();
        prefs.setBrowseTopic("cats");              // choosing a topic again tries it again
        assertTrue(prefs.topicWorked());
    }

    @Test public void backFromAFreshBrowseLeaves() {
        ActivityController<PlayerActivity> c = Robolectric.buildActivity(PlayerActivity.class).create().start().resume();
        c.get().onBackPressed();
        assertTrue(c.get().isFinishing());
        c.pause().stop().destroy();
    }

    @Test public void tabletOpensOnBrowseWithoutCrashing() {
        ActivityController<PlayerActivity> c = Robolectric.buildActivity(PlayerActivity.class).create().start().resume();
        Activity a = c.get();
        assertFalse(a.isFinishing());
        c.pause().stop().start().resume();      // leave and come back
        c.pause().stop().destroy();
    }

    @Test public void tabletWithBrowseOffStartsTheFeedWithoutCrashing() {
        new Prefs(app).setOpenOnBrowse(false);
        ActivityController<PlayerActivity> c = Robolectric.buildActivity(PlayerActivity.class).create().start().resume();
        assertFalse(c.get().isFinishing());
        c.pause().stop().destroy();
    }

    @Test public void phoneScreenStartsWithoutCrashing() {
        new Prefs(app).setMode(Prefs.MODE_PHONE);
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).create().start().resume();
        assertFalse(c.get().isFinishing());
        c.pause().stop().destroy();
    }

    /**
     * The tablet: 600 x 973 px at 170 dpi with font size 1.2. The chat column, full of two-line messages, keeps its
     * height cap and its newest (last) row is inside it, at the bottom, fully drawn.
     */
    @Test @Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
    public void tabletChatShowsTheNewestRowAt170DpiAndFont12() {
        RuntimeEnvironment.setFontScale(1.2f);
        Context c = RuntimeEnvironment.getApplication();
        PlayerActivity.CappedColumn col = new PlayerActivity.CappedColumn(c);
        List<android.widget.TextView> rows = new ArrayList<>();
        for (int i = 0; i < PlayerActivity.CHAT_LINES_BIG; i++) {
            android.widget.TextView t = Ui.text(c, "", 13, 0xFFFFFFFF);
            t.setMaxLines(2);
            t.setText(PlayerActivity.chatLine("viewer" + i, "a long message that wraps onto a second line in the narrow column #" + i));
            col.addView(t, new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            rows.add(t);
        }
        col.maxH = rows.get(0).getLineHeight() * PlayerActivity.CHAT_LINES;
        int w = View.MeasureSpec.makeMeasureSpec(Ui.dp(c, 230), View.MeasureSpec.EXACTLY);
        col.measure(w, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        assertTrue(col.getMeasuredHeight() <= col.maxH);
        col.layout(0, 0, col.getMeasuredWidth(), col.getMeasuredHeight());
        android.widget.TextView last = rows.get(rows.size() - 1);
        assertTrue("newest row has height", last.getHeight() > 0);
        assertEquals("newest row ends at the bottom", col.getHeight(), last.getBottom());
        assertTrue("newest row fully inside", last.getTop() >= 0);
        assertEquals(1.2f, c.getResources().getConfiguration().fontScale, 0.001f);
        RuntimeEnvironment.setFontScale(1.0f);
    }

    /** F2: Browse loading, then Home: back on the screen, ⟳ and More are usable again. */
    @Test public void browseButtonsWorkAfterLeavingWhileLoading() throws Exception {
        ActivityController<PlayerActivity> c = Robolectric.buildActivity(PlayerActivity.class).create().start().resume();
        java.lang.reflect.Field f = PlayerActivity.class.getDeclaredField("browse");
        f.setAccessible(true);
        BrowseView b = (BrowseView) f.get(c.get());
        b.setLoading(true, "Finding lives…");
        c.pause().stop();
        java.lang.reflect.Field rf = BrowseView.class.getDeclaredField("refreshBtn");
        rf.setAccessible(true);
        assertTrue(((View) rf.get(b)).isEnabled());
        c.destroy();
    }
}
