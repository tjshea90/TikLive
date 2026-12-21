package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Round 15 second review: the fixes that can be checked off the device (docs/round15-review2/). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29})
public class Round15Review2Test {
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

    /** T1: the few followed creators /picks looked up are added; the ◉ lives /following merged before stay. */
    @Test public void picksFollowedLivesAddToTheFollowedOnesInsteadOfReplacingThem() {
        BrowseView bv = grid(new Prefs(app));
        long t = 1_000_000L;
        bv.mergePicks(new ArrayList<>(Arrays.asList(room("amy", 10), room("bob", 20), room("cat", 30))), Room.PICK_FOLLOWING, t, false);
        assertEquals(3, bv.pickCount(Room.PICK_FOLLOWING));
        bv.mergePicks(new ArrayList<>(Arrays.asList(room("amy", 11), room("dan", 40))), Room.PICK_FOLLOWING, t + 1000, false, false);
        assertEquals(4, bv.pickCount(Room.PICK_FOLLOWING));
        // A list of the kind's own (/following) still replaces it, as before.
        bv.mergePicks(new ArrayList<>(Arrays.asList(room("amy", 12))), Room.PICK_FOLLOWING, t + 2000, false);
        assertEquals(1, bv.pickCount(Room.PICK_FOLLOWING));
    }

    /** T1: lives older than the keep time still go when only adding. */
    @Test public void addingStillDropsExpiredPicks() {
        BrowseView bv = grid(new Prefs(app));
        long t = 1_000_000L;
        bv.mergePicks(new ArrayList<>(Arrays.asList(room("amy", 10))), Room.PICK_FOLLOWING, t, false);
        bv.mergePicks(new ArrayList<>(Arrays.asList(room("bob", 10))), Room.PICK_FOLLOWING, t + BrowseView.PICK_KEEP_MS + 1, false, false);
        assertEquals(1, bv.pickCount(Room.PICK_FOLLOWING));
    }

    /** T7: the line names the grid's real order: ✧ come before TikTok's LIVE feed. */
    @Test public void accountLineNamesTikLivesPicksBeforeTheLiveFeed() {
        String tuned = Reco.modeLine(Reco.MODE_ACCOUNT, "tj", "", true);
        assertTrue(tuned, tuned.indexOf('✧') >= 0 && tuned.indexOf('✧') < tuned.indexOf("LIVE feed"));
        String plain = Reco.modeLine(Reco.MODE_ACCOUNT, "tj", "", false);
        assertEquals(plain, -1, plain.indexOf('✧'));
    }

    /** Logic L2: the example count halves every half-life on average; it no longer loses one a day. */
    @Test public void exampleCountDecaysByHalfLifeNotByOneADay() {
        Model n = new Model();
        n.examples = 6;
        n.decay(1000);                           // the first call only sets the start
        n.decay(1014);
        assertEquals(3, n.examples);            // one half-life in one step: exactly half
        Model m = new Model();
        m.examples = 6;
        m.decay(1000);
        for (long d = 1001; d <= 1003; d++) m.decay(d);
        assertTrue("was " + m.examples, m.examples >= 4);     // 6 × 0.5^(3/14) = 5.2 (truncation gave 3)
        double sum = 0;
        for (int start = 0; start < 400; start++) {
            Model k = new Model();
            k.examples = 20;
            k.decay(2000 + start * 50);
            for (int d = 1; d <= 14; d++) k.decay(2000 + start * 50 + d);
            sum += k.examples;
        }
        double mean = sum / 400;
        assertTrue("mean " + mean, mean > 9 && mean < 11);    // 20 halves to 10 over 14 daily steps
    }

    /** Phone M3: a batch whose calls all went unanswered is a strike like a bad answer, through the same rule. */
    @Test public void anUnansweredBatchCountsAsOneStrike() {
        int[] st = TikTokBridge.searchStrike(0, false, true);
        assertEquals(1, st[0]);
        assertEquals(0, st[1]);
        int[] none = TikTokBridge.searchStrike(1, true, false);
        assertEquals(1, none[0]);                // a single "no answer" call still changes nothing
    }
}
