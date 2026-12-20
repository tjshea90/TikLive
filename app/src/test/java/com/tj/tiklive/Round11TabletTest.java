package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Round 11, tablet side (docs/ROUND11_TABLET.md): battery and speed. The decisions are pure helpers so they run on a
 * plain JVM: CI runs these against Android's stub jar, where every Android method throws.
 */
public class Round11TabletTest {

    // ---------------------------------------------------------------- chat pacing (T1, T14)

    @Test public void aBusyChatIsAskedAtMostOnceASecond() {
        // The phone answered at once with new lines: the next ask waits the rest of the second.
        assertEquals(950, PlayerActivity.chatWait(true, "waiting", true, 0, 50));
        assertEquals(1000, PlayerActivity.chatWait(true, "waiting", true, 0, 0));
        assertEquals(PlayerActivity.CHAT_MIN_GAP_MS, PlayerActivity.chatWait(true, "", true, 0, -5));   // a clock oddity: never shorter
        // The ask itself took a second or more (the phone held it): no extra wait.
        assertEquals(0, PlayerActivity.chatWait(true, "waiting", true, 0, 1000));
        assertEquals(0, PlayerActivity.chatWait(true, "waiting", true, 2, 9800));
    }

    @Test public void theWaitsPerStateAreKept() {
        assertEquals(15000, PlayerActivity.chatWait(true, "none", true, 5, 10_000));
        assertEquals(10000, PlayerActivity.chatWait(true, "error", true, 0, 20));
        assertEquals(10000, PlayerActivity.chatWait(true, "busy", false, 0, 20));
        assertEquals(10000, PlayerActivity.chatWait(true, "signin", true, 0, 20));
        assertEquals(4000, PlayerActivity.chatWait(true, "waiting", false, 0, 20));     // the phone's page is on a list
        assertEquals(3000, PlayerActivity.chatWait(true, "waiting", true, 3, 10_000));  // quiet: the phone held 10 s already
        assertEquals(8000, PlayerActivity.chatWait(true, "waiting", true, 12, 10_000)); // never more than 8 s for quiet
        // A "no" from the phone always waits 8 s (before round 11 it could drop to 3 s after three of them).
        assertEquals(8000, PlayerActivity.chatWait(false, "phone", true, 0, 20));
        assertEquals(8000, PlayerActivity.chatWait(false, "phone", true, 4, 20));
    }

    // ---------------------------------------------------------------- /wake and /sleep (T3, T4)

    @Test public void thePhoneOpensItsLivePageOnlyWhenTheScreenReadsItNext() {
        // Browse "All": its next pages come from the LIVE page.
        assertTrue(PlayerActivity.livePageNext(true, false, Topics.ALL, "browse", true));
        // A topic, Following, or a profile over Browse: other pages.
        assertFalse(PlayerActivity.livePageNext(true, false, "cats", "browse", true));
        assertFalse(PlayerActivity.livePageNext(true, false, Topics.FOLLOWING, "browse", false));
        assertFalse(PlayerActivity.livePageNext(true, true, Topics.ALL, "browse", false));
        // A live: with chat on, the creator's own page is opened first; the LIVE swipe feed without chat reads the LIVE page.
        assertFalse(PlayerActivity.livePageNext(false, false, Topics.ALL, "feed", true));
        assertTrue(PlayerActivity.livePageNext(false, false, Topics.ALL, "feed", false));
        assertFalse(PlayerActivity.livePageNext(false, false, Topics.ALL, "browse", false));
        assertFalse(PlayerActivity.livePageNext(false, false, Topics.ALL, "favorites", false));
        assertFalse(PlayerActivity.livePageNext(false, false, Topics.ALL, "shared", false));

        assertEquals("/wake", PlayerActivity.wakePath(false, true));
        assertEquals("/wake?p=0", PlayerActivity.wakePath(true, true));       // a list request opens the page itself
        assertEquals("/wake?p=0", PlayerActivity.wakePath(false, false));
        assertEquals("/wake?p=0", PlayerActivity.wakePath(true, false));
        // The older one-argument form is unchanged.
        assertEquals("/wake", PlayerActivity.wakePath(false));
        assertEquals("/wake?p=0", PlayerActivity.wakePath(true));
    }

    @Test public void aWakeGoesOutOnlyWhileThisOpeningIsOnTheScreen() {
        // /wake: on the screen, same opening, three tries alone, more only while LinkMeter helps.
        assertTrue(PlayerActivity.phoneWordWanted(true, 0, true, true, false));
        assertTrue(PlayerActivity.phoneWordWanted(true, 2, true, true, false));
        assertFalse(PlayerActivity.phoneWordWanted(true, PlayerActivity.WAKE_TRIES_ALONE, true, true, false));
        assertTrue(PlayerActivity.phoneWordWanted(true, PlayerActivity.WAKE_TRIES_ALONE, true, true, true));
        assertFalse(PlayerActivity.phoneWordWanted(true, 0, false, true, false));     // TikLive left the screen
        assertFalse(PlayerActivity.phoneWordWanted(true, 0, true, false, false));     // a newer opening (or ✕) took over
        assertFalse(PlayerActivity.phoneWordWanted(true, 4, false, true, true));
        // /sleep (round 14 F2): every try only while TikLive is still off the screen (a reopen drops a stale /sleep).
        assertFalse(PlayerActivity.phoneWordWanted(false, 0, true, true, false));
        assertTrue(PlayerActivity.phoneWordWanted(false, 0, false, false, false));
        assertTrue(PlayerActivity.phoneWordWanted(false, 1, false, false, false));
        assertFalse(PlayerActivity.phoneWordWanted(false, 1, true, false, false));
    }

    // ---------------------------------------------------------------- covers decoded for the cell (T5)

    private static void plan(int sample, int from, int to, int[] got) {
        assertEquals("sample", sample, got[0]);
        assertEquals("from width", from, got[1]);
        assertEquals("to width", to, got[2]);
    }

    @Test public void aCoverIsDecodedForTheCellNotTwiceItsSize() {
        // A 720x1280 cover in a Browse cell (188 x 159 px at 170 dpi, 3 columns): sampled to 360x640, then scaled to 188 wide.
        plan(2, 360, 188, CoverLoader.decodePlan(720, 1280, 188, 159));
        // Before round 11 it was kept at 360x640: 460 KB in RGB_565. Now 188x334: about 125 KB, so the 4 MB cache holds
        // some 32 covers instead of 9 (less than one screen).
        int before = 360 * 640 * 2, after = 188 * (1280 * 188 / 720) * 2;
        assertTrue(before / after >= 3);
        // A square cover, a wide one (the height decides), an avatar.
        plan(2, 360, 188, CoverLoader.decodePlan(720, 720, 188, 159));
        plan(4, 320, 283, CoverLoader.decodePlan(1280, 720, 188, 159));
        plan(8, 90, 77, CoverLoader.decodePlan(720, 720, 77, 77));
        // Exactly four times the box: sampled, no scaling left.
        plan(4, 188, 188, CoverLoader.decodePlan(752, 1336, 188, 159));
    }

    @Test public void aCoverNeverEndsUpSmallerThanTheCellOrBiggerThanAMillionPixels() {
        // Smaller than the cell: not scaled (CENTER_CROP enlarges it on the screen).
        plan(1, 100, 100, CoverLoader.decodePlan(100, 150, 188, 159));
        // Unknown cell size: only the million-pixel cap.
        plan(4, 1000, 1000, CoverLoader.decodePlan(4000, 3000, 0, 0));
        plan(16, 250, 212, CoverLoader.decodePlan(4000, 3000, 188, 159));
        assertEquals(512, CoverLoader.decodePlan(100_000, 100_000, 188, 159)[0]);    // huge but a small cell: 195 px a side
        assertEquals(-1, CoverLoader.decodePlan(100_000, 100_000, 0, 0)[0]);         // over a million pixels even at 1/64
        assertEquals(-1, CoverLoader.decodePlan(0, 100, 188, 159)[0]);
        // Whatever the picture and the cell, the result still covers the cell on both sides.
        int[][] pics = {{720, 1280}, {1080, 1920}, {720, 720}, {1280, 720}, {300, 400}, {640, 360}, {1000, 3000}};
        int[][] boxes = {{188, 159}, {289, 159}, {190, 253}, {77, 77}, {51, 51}};
        for (int[] p : pics) for (int[] b : boxes) {
            int[] r = CoverLoader.decodePlan(p[0], p[1], b[0], b[1]);
            double outW = r[2], outH = (double) (p[1] / r[0]) * r[2] / r[1];
            boolean small = p[0] < b[0] || p[1] < b[1];
            if (!small) {
                assertTrue(p[0] + "x" + p[1] + " in " + b[0] + "x" + b[1] + " width", outW >= b[0] - 1);
                assertTrue(p[0] + "x" + p[1] + " in " + b[0] + "x" + b[1] + " height", outH >= b[1] - 1);
            }
            assertTrue("never scaled up", r[2] <= r[1]);
            assertTrue("at most a million pixels", (long) (p[0] / r[0]) * (p[1] / r[0]) <= 1_000_000L);
        }
    }

    // ---------------------------------------------------------------- the first grid (T10)

    @Test public void theColdStartShowsTheKeptListWhileThePhoneAnswers() {
        assertTrue(PlayerActivity.showSavedFirst(true, 0, true, "quick"));      // the cold start (it was left out)
        assertTrue(PlayerActivity.showSavedFirst(true, 0, true, ""));           // a topic chosen, an empty grid
        assertFalse(PlayerActivity.showSavedFirst(true, 0, true, "kept"));      // the phone's own list again
        assertFalse(PlayerActivity.showSavedFirst(true, 1, true, ""));          // a retry: it is already showing
        assertFalse(PlayerActivity.showSavedFirst(true, 0, false, "quick"));    // the grid has cards
        assertFalse(PlayerActivity.showSavedFirst(false, 0, true, ""));         // a next page
    }

    @Test public void aPhoneThatCannotBeReachedIsAskedLessAndLessOften() {
        assertEquals(6000, PlayerActivity.chatLinkWait(1));
        assertEquals(12000, PlayerActivity.chatLinkWait(2));
        assertEquals(20000, PlayerActivity.chatLinkWait(3));
        assertEquals(20000, PlayerActivity.chatLinkWait(50));
        assertEquals(6000, PlayerActivity.chatLinkWait(0));          // never below the first step
    }
}
