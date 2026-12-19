package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Round 11, phone side (docs/ROUND11_PHONE.md): what wakes a resting helper, the wake lock's hold, the chat poll's pace,
 * Browse re-sorting, and when the hidden LIVE page moves to its next live. Plain Java only (CI runs these against
 * Android's stub jar).
 */
public class Round11PhoneTest {

    private static final long NEVER = Long.MAX_VALUE;     // no /sleep since the helper started (or since /wake)

    // ---------------------------------------------------------------- P1, P2, P3: what wakes a resting helper

    @Test public void wakeAlwaysWakesFully() {
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/wake", true, false, NEVER));
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/wake", true, false, 50));        // right after /sleep
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/wake", false, true, 50));        // awake only briefly
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/wake", false, false, NEVER));
    }

    @Test public void aPingOrAnythingElseThatNeedsNoPageNeverWakesIt() {
        for (String p : new String[]{"/ping", "/feedinfo", "/sleep", "/diag", "/update", "/openapp", "/nothing", "/"}) {
            assertEquals(p, HelperService.WAKE_NONE, HelperService.wakeFor(p, true, false, NEVER));
            assertEquals(p, HelperService.WAKE_NONE, HelperService.wakeFor(p, false, true, NEVER));
        }
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor(null, true, false, NEVER));
    }

    @Test public void theTabletsWorkAndItsShareWatchWakeAHelperThatRestsLongSinceSleep() {
        for (String p : new String[]{"/feed", "/topic", "/search", "/room", "/chat", "/say", "/profile", "/videos", "/users",
                "/follow", "/following", "/media", "/chatprobe", "/loginqr", "/wait"}) {
            assertEquals(p, HelperService.WAKE_FULL, HelperService.wakeFor(p, true, false, NEVER));
            assertEquals(p, HelperService.WAKE_FULL, HelperService.wakeFor(p, true, false, HelperService.STRAY_MS));
            assertEquals(p, HelperService.WAKE_FULL, HelperService.wakeFor(p, true, false, 10 * 60_000L));
        }
    }

    @Test public void anAwakeHelperIsNotChangedByRequests() {
        // In the minute's grace after /sleep the helper is awake: only /wake cancels the sleep, nothing else changes it.
        for (String p : new String[]{"/feed", "/chat", "/wait", "/ping", "/room"}) {
            assertEquals(p, HelperService.WAKE_NONE, HelperService.wakeFor(p, false, false, 500));
            assertEquals(p, HelperService.WAKE_NONE, HelperService.wakeFor(p, false, false, NEVER));
        }
    }

    @Test public void justAfterSleepAListIsAnsweredButThePhoneRestsAgainAndChatOrTheShareWatchWakeNothing() {
        long justNow = HelperService.STRAY_MS - 1;
        for (String p : new String[]{"/feed", "/topic", "/search", "/room", "/profile", "/videos", "/users", "/media", "/say"}) {
            assertEquals(p, HelperService.WAKE_BRIEF, HelperService.wakeFor(p, true, false, 0));
            assertEquals(p, HelperService.WAKE_BRIEF, HelperService.wakeFor(p, true, false, justNow));
            assertEquals(p, HelperService.WAKE_BRIEF, HelperService.wakeFor(p, false, true, justNow));    // keeps it a little longer
        }
        // The chat poll and the share watch are nearly always on their way when TikLive closes: they never wake it then.
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/chat", true, false, 0));
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/wait", true, false, justNow));
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/chat", false, true, justNow));
    }

    @Test public void aBrieflyAwakeHelperIsWokenFullyByWhatComesAfterTheWindow() {
        // TikLive is open after all (its /wake was lost): the next request after the window wakes the helper for good.
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/wait", false, true, HelperService.STRAY_MS));
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/chat", false, true, HelperService.STRAY_MS + 1));
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/feed", false, true, 60_000));
    }

    @Test public void theWindowIsShortAndTheBriefWakeOutlastsIt() {
        assertTrue(HelperService.STRAY_MS >= 5_000);            // a request in flight, even with a resend on a busy hotspot
        assertTrue(HelperService.STRAY_MS <= 15_000);           // TikLive opened again a little later is never held back
        assertTrue(HelperService.BRIEF_MS > HelperService.STRAY_MS);
        assertTrue(HelperService.BRIEF_MS <= 60_000);           // never longer than the grace after a plain /sleep
        assertTrue(HelperService.SLEEP_GRACE_MS >= HelperService.BRIEF_MS);
    }

    @Test public void onlyAPingOrTheGoodbyeDoNotKeepTheHelperAwake() {
        assertFalse(HelperService.fromTabletInUse("/ping"));       // any device on the network may ping
        assertFalse(HelperService.fromTabletInUse("/sleep"));
        assertTrue(HelperService.fromTabletInUse("/wait"));
        assertTrue(HelperService.fromTabletInUse("/feedinfo"));
        assertTrue(HelperService.fromTabletInUse("/chat"));
        assertTrue(HelperService.fromTabletInUse("/wake"));
    }

    // ---------------------------------------------------------------- P5: the wake lock's hold

    @Test public void theWakeLockIsTakenOnlyWhenNotHeldOrRunningOut() {
        long now = 1_000_000;
        assertTrue(HelperService.needsAcquire(false, 0, now));
        assertTrue(HelperService.needsAcquire(false, now + 40_000, now));                 // let go meanwhile (timeout)
        assertFalse(HelperService.needsAcquire(true, now + HelperService.HOLD_MS, now));    // just taken: no call
        assertFalse(HelperService.needsAcquire(true, now + HelperService.HOLD_RENEW_MS, now));
        assertTrue(HelperService.needsAcquire(true, now + HelperService.HOLD_RENEW_MS - 1, now));   // running out: renewed
        assertTrue(HelperService.needsAcquire(true, now - 5, now));
    }

    @Test public void theHoldIsBoundedAndLingersBriefly() {
        assertEquals(70_000, HelperService.HOLD_MS);              // a release that never comes still ends it within 70 s
        assertTrue(HelperService.HOLD_RENEW_MS < HelperService.HOLD_MS);
        // Review F1: every request has at least HOLD_RENEW_MS of the hold from its own start, more than the longest one.
        assertTrue(HelperService.HOLD_RENEW_MS > HelperService.SAY_TABLET_MS);
        assertTrue(HelperService.HOLD_MS - HelperService.HOLD_RENEW_MS >= 10_000);   // back-to-back: one acquire per 10 s at most
        assertTrue(HelperService.LINGER_MS > 0 && HelperService.LINGER_MS <= 3_000);
        // A request that renews every 20 s (the media relay) never lets the hold run out.
        long t = 0, until = HelperService.HOLD_MS;
        for (int i = 1; i <= 10; i++) {
            t += 20_000;
            assertTrue(until > t);
            if (HelperService.needsAcquire(true, until, t)) until = t + HelperService.HOLD_MS;
        }
    }

    @Test public void aRequestStartingAnyTimeDuringAHoldIsCoveredToItsLongestEnd() {
        // Review F1: request A takes the lock at 0; request B starts at any later moment and must stay covered for 56 s.
        for (long b = 0; b <= HelperService.HOLD_MS; b += 1_000) {
            long until = HelperService.HOLD_MS;
            if (HelperService.needsAcquire(true, until, b)) until = b + HelperService.HOLD_MS;
            assertTrue("start " + b, until - b >= HelperService.SAY_TABLET_MS);
        }
    }

    @Test public void theLivePageDoesNotMoveWhileAReplayIsOnItsWay() {
        // Review F7: an answer slower than the 2-s "more" pace no longer moves the hidden LIVE page.
        assertFalse(TikTokBridge.moreSwitches(false, false, true));
        assertFalse(TikTokBridge.moreSwitches(true, false, true));
        assertTrue(TikTokBridge.moreSwitches(false, false, false));    // no replay possible: the page moves (as before)
        assertFalse(TikTokBridge.moreSwitches(true, true, false));
        assertTrue(TikTokBridge.REPLAY_IN_FLIGHT_MS >= 2_000 && TikTokBridge.REPLAY_IN_FLIGHT_MS <= 10_000);
    }

    // ---------------------------------------------------------------- P4: the chat poll's pace

    @Test public void chatAnswersAreAtLeastASecondApartButNeverLate() {
        long gap = TikTokBridge.CHAT_GAP_MS;
        assertEquals(1000, gap);
        assertEquals(0, TikTokBridge.chatHoldMs(-1, 5000, 15_000, gap));       // the first answer on a page: at once
        assertEquals(600, TikTokBridge.chatHoldMs(5000, 5400, 15_000, gap));   // 400 ms after the last: 600 more
        assertEquals(0, TikTokBridge.chatHoldMs(5000, 6000, 15_000, gap));     // a second has gone: at once
        assertEquals(0, TikTokBridge.chatHoldMs(5000, 9000, 15_000, gap));     // a quiet chat: at once
        assertEquals(100, TikTokBridge.chatHoldMs(5000, 5400, 5500, gap));     // never past the poll's own deadline
        assertEquals(0, TikTokBridge.chatHoldMs(5000, 5600, 5500, gap));
        assertEquals(0, TikTokBridge.chatHoldMs(5000, 5400, 15_000, 0));       // no gap asked (the chat test, liveReady)
    }

    // ---------------------------------------------------------------- P10: ▼ Most / ▲ Fewest re-orders without a page load

    @Test public void onlyAnOrderChangeSoonAfterAFreshListIsAReSort() {
        int most = TikTokBridge.SORT_MOST, fewest = TikTokBridge.SORT_FEWEST;
        long at = 100_000;
        assertTrue(TikTokBridge.resortOnly(most, at, fewest, at + 30_000));
        assertTrue(TikTokBridge.resortOnly(fewest, at, most, at + TikTokBridge.RESORT_MS - 1));
        assertFalse(TikTokBridge.resortOnly(most, at, most, at + 30_000));             // ⟳ or coming back: reload
        assertFalse(TikTokBridge.resortOnly(most, at, fewest, at + TikTokBridge.RESORT_MS));   // too long ago
        assertFalse(TikTokBridge.resortOnly(most, -1, fewest, at));                    // no fresh list since waking
        assertFalse(TikTokBridge.resortOnly(most, at, TikTokBridge.SORT_NONE, at + 1000));
        assertFalse(TikTokBridge.resortOnly(most, at, fewest, at - 1));                // a clock that went back: reload
    }

    // ---------------------------------------------------------------- P7: the hidden LIVE page moves only when needed

    @Test public void theLivePageMovesToItsNextLiveOnlyWhenTheReplayCannotOrDidNotHelp() {
        assertFalse(TikTokBridge.moreSwitches(true, true));       // the replay goes and the last ask brought lives: scroll only
        assertTrue(TikTokBridge.moreSwitches(true, false));       // the last ask brought nothing: the old way too
        assertTrue(TikTokBridge.moreSwitches(false, true));       // no replay possible (no cursor, TikTok said slow down)
        assertTrue(TikTokBridge.moreSwitches(false, false));
    }

    // ---------------------------------------------------------------- P11: an idle page closes sooner

    @Test public void anIdlePageClosesAfterTwoMinutes() {
        assertEquals(2 * 60_000L, TikTokBridge.IDLE_MS);
        assertTrue(TikTokBridge.IDLE_MS < HelperService.NO_TABLET_MS);
    }
}
