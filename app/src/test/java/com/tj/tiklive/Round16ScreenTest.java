package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

/** Round 16: settings switched once, and the ♀ Women chip on the tablet's own screen (600 x 973 px, 170 dpi, font 1.2). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "w564dp-h915dp-port-170dpi")
public class Round16ScreenTest {
    private Context app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test public void womenGuessIsSwitchedOnOnceOnly() {
        Prefs p = new Prefs(app);
        assertFalse(p.guessFemale());
        assertTrue(p.round16WomenOnce());
        assertTrue(p.guessFemale());
        assertTrue(p.autoFemale());
        p.setGuessFemale(false);                     // Tj turns it off: it stays off
        assertFalse(p.round16WomenOnce());
        assertFalse(p.guessFemale());
    }

    @Test public void searchWordsAreRememberedAndCleared() {
        Prefs p = new Prefs(app);
        p.addSearchWords(Arrays.asList("yoga", "cats"));
        p.addSearchWords(Arrays.asList("gta"));
        assertEquals("yoga,cats,gta", p.searchWords());
        assertEquals(2, p.searchesLearned());
        p.setSearchWords("");
        assertEquals("", p.searchWords());
        assertEquals(0, p.searchesLearned());
    }

    @Test public void marksGoOutAsBody() {
        Prefs p = new Prefs(app);
        p.mark("Anna", Prefs.FEMALE);
        p.mark("dan", Prefs.MALE);
        assertEquals("f\tanna\nm\tdan\n", p.marksBody(150, 5800));
    }

    @Test public void womenChipIsInTheScrollingRow() {
        RuntimeEnvironment.setFontScale(1.2f);
        BrowseView bv = new BrowseView(app, new Prefs(app), new BrowseView.Listener() {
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
        Button women = find(bv, "♀ Women");
        assertTrue("the ♀ Women chip is there", women != null);
        assertTrue("drawn", women.getWidth() > 0 && women.getHeight() > 0);
    }

    private static Button find(View v, String text) {
        if (v instanceof Button && text.equals(((Button) v).getText().toString())) return (Button) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { Button b = find(g.getChildAt(i), text); if (b != null) return b; }
        }
        return null;
    }
}
