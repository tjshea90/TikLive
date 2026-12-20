package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** Round 14: the screens with the new close path, the hidden creators and the topic chips, at the tablet's API 29. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29})
public class Round14ScreenTest {
    private Context app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
        new Prefs(app).setPhoneAddress("127.0.0.1:9");
    }

    private static Room room(String user, long viewers) {
        Room r = new Room();
        r.user = user;
        r.roomId = "1" + Math.abs(user.hashCode()) + "000000";
        r.status = 2;
        r.viewers = viewers;
        return r;
    }

    private BrowseView grid(Prefs prefs) {
        return new BrowseView(app, prefs, new BrowseView.Listener() {
            @Override public void onPick(List<Room> shown, int index) { }
            @Override public void onRefresh() { }
            @Override public void onMore() { }
            @Override public void onClose() { }
            @Override public void onSettings() { }
            @Override public void onHold(Room r) { }
        });
    }

    @Test public void backOutOfTheAppClosesItOnceAndTwiceIsHarmless() {
        ActivityController<PlayerActivity> c = Robolectric.buildActivity(PlayerActivity.class).create().start().resume();
        c.get().onBackPressed();
        assertTrue(c.get().isFinishing());
        c.get().onBackPressed();                 // exitApp runs once
        assertTrue(c.get().isFinishing());
        c.pause().stop().destroy();
    }

    @Test public void notInterestedCreatorsLeaveTheGridButFavoritesStay() {
        Prefs prefs = new Prefs(app);
        prefs.hideCreator("Bob");
        prefs.hideCreator("amy");
        prefs.addFavorite("amy");                // a favorite always shows
        BrowseView bv = grid(prefs);
        List<Room> rooms = new ArrayList<>();
        rooms.add(room("amy", 10));
        rooms.add(room("bob", 500));
        rooms.add(room("cat", 50));
        bv.replaceAll(rooms);
        List<String> shown = new ArrayList<>();
        for (Room r : bv.shownRooms()) shown.add(r.user);
        assertTrue(shown.contains("amy"));
        assertFalse(shown.contains("bob"));
        assertTrue(shown.contains("cat"));
        prefs.unhideAll();
        bv.rebuild();
        assertEquals(3, bv.shownRooms().size());
        bv.release();
    }

    @Test public void usedTopicsComeFirstAfterAllAndFollowing() {
        Prefs prefs = new Prefs(app);
        prefs.setTopicUse("fitness=9,cats=4");
        BrowseView bv = grid(prefs);
        List<String> t = bv.orderedTopics();
        assertEquals(Topics.ALL, t.get(0));
        assertEquals(Topics.FOLLOWING, t.get(1));
        assertEquals("fitness", t.get(2));
        assertEquals("cats", t.get(3));
        bv.release();
    }

    @Test public void theGridStopsGrowingPastMaxKept() {
        Prefs prefs = new Prefs(app);
        BrowseView bv = grid(prefs);
        List<Room> page = new ArrayList<>();
        for (int i = 0; i < BrowseView.MAX_KEPT + 50; i++) page.add(room("u" + i, i));
        bv.addAll(page);
        assertTrue(bv.shownRooms().size() <= BrowseView.MAX_KEPT);
        bv.release();
    }
}
