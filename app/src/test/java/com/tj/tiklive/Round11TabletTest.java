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

    @Test public void aPhoneThatCannotBeReachedIsAskedLessAndLessOften() {
        assertEquals(6000, PlayerActivity.chatLinkWait(1));
        assertEquals(12000, PlayerActivity.chatLinkWait(2));
        assertEquals(20000, PlayerActivity.chatLinkWait(3));
        assertEquals(20000, PlayerActivity.chatLinkWait(50));
        assertEquals(6000, PlayerActivity.chatLinkWait(0));          // never below the first step
    }
}
