package com.tj.tiklive;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Round 9 rules that live in saved settings. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class Round9PrefsTest {
    private Context app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test public void newInstallsStartWithFemaleFirst() {
        Prefs p = new Prefs(app);
        p.setMode(Prefs.MODE_TABLET);
        assertEquals(3, p.browseFilter());
    }

    @Test public void anExistingFilterIsKept() {
        Prefs p = new Prefs(app);
        p.setMode(Prefs.MODE_TABLET);
        p.setBrowseFilter(2);
        p.setMode(Prefs.MODE_TABLET);
        assertEquals(2, p.browseFilter());
        app.getSharedPreferences("tiklive", Context.MODE_PRIVATE).edit().clear().putString("mode", "tablet").commit();
        p = new Prefs(app);
        p.setMode(Prefs.MODE_PHONE);              // an upgrade (mode already chosen): the old default stays
        assertEquals(0, p.browseFilter());
    }

    @Test public void aClearedMarkStaysClearedUnderAutoFemale() {
        Prefs p = new Prefs(app);
        p.setAutoFemale(true);
        Room r = new Room();
        r.user = "Ann";
        r.gender = 2;
        assertEquals(Prefs.FEMALE, p.effectiveMark(r));
        p.mark("Ann", Prefs.NONE);
        assertEquals(Prefs.NONE, p.effectiveMark(r));
        assertEquals(Prefs.NONE, new Prefs(app).effectiveMark(r));     // saved
        p.mark("Ann", Prefs.FEMALE);
        p.mark("Ann", Prefs.MALE);
        assertEquals(Prefs.MALE, p.effectiveMark(r));
    }

    @Test public void favoritesAnswerFromASet() {
        Prefs p = new Prefs(app);
        p.addFavorite("bob");
        assertEquals(true, p.isFavorite("bob"));
        p.removeFavorite("bob");
        assertEquals(false, p.isFavorite("bob"));
        p.addGoodPhone("10.0.0.2");
        p.addGoodPhone("10.0.0.3");
        assertEquals("10.0.0.3", p.goodPhones().get(0));
    }
}
