package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Round 14 (AI Hub merged report: close fully, the phone rests, lists fill with Tj's interests, endless Browse): pure rules. */
public class Round14Test {

    // ---- F1-F4: closing and the phone's rest

    @Test public void aSleepGoesOutOnlyWhileTikLiveStaysClosed() {
        for (int i = 0; i < PlayerActivity.SLEEP_WAITS.length; i++) {
            assertTrue(PlayerActivity.phoneWordWanted(false, i, false, false, false));
            assertFalse(PlayerActivity.phoneWordWanted(false, i, true, true, false));    // reopened meanwhile: stale
        }
        assertEquals(3, PlayerActivity.SLEEP_WAITS.length);
        assertEquals(0, PlayerActivity.SLEEP_WAITS[0]);
    }

    @Test public void theRestIsFinishedOnlyWhenTheLastWorkEnds() {
        assertTrue(HelperService.shouldFinishSleep(true, 0, false, true, false));
        assertFalse(HelperService.shouldFinishSleep(false, 0, false, true, false));    // awake again
        assertFalse(HelperService.shouldFinishSleep(true, 1, false, true, false));     // another request still uses the page
        assertFalse(HelperService.shouldFinishSleep(true, 0, true, true, false));      // stopping: onDestroy does it
        assertFalse(HelperService.shouldFinishSleep(true, 0, false, false, false));    // an old service
        assertFalse(HelperService.shouldFinishSleep(true, 0, false, true, true));      // signing in on the phone
    }

    @Test public void lateRequestsOfAClosedOpeningAreTurnedAway() {
        assertTrue(HelperService.isStale("/feed", "abc", "abc"));
        assertTrue(HelperService.isStale("/watch", "abc", "abc"));
        assertTrue(HelperService.isStale("/chat", "abc", "abc"));
        assertTrue(HelperService.isStale("/wait", "abc", "abc"));
        assertFalse(HelperService.isStale("/feed", "new", "abc"));        // the new opening
        assertFalse(HelperService.isStale("/feed", "", "abc"));           // an older tablet
        assertFalse(HelperService.isStale("/feed", null, "abc"));
        assertFalse(HelperService.isStale("/feed", "abc", ""));           // nothing closed
        assertFalse(HelperService.isStale("/ping", "abc", "abc"));        // not work
        assertFalse(HelperService.isStale("/feedinfo", "abc", "abc"));
        assertFalse(HelperService.isStale("/follow", "abc", "abc"));      // the owner's own actions still go
        assertFalse(HelperService.isStale("/say", "abc", "abc"));
        assertFalse(HelperService.isStale("/loginqr", "abc", "abc"));
    }

    @Test public void aWatchPingJustAfterSleepWakesNothing() {
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/watch", true, false, 0));
        assertEquals(HelperService.WAKE_NONE, HelperService.wakeFor("/watch", true, false, HelperService.STRAY_MS - 1));
        assertEquals(HelperService.WAKE_FULL, HelperService.wakeFor("/watch", true, false, HelperService.STRAY_MS));
    }

    @Test public void everyRequestNamesItsOpening() {
        assertEquals("/feed?o=x1", PhoneLink.withOpen("/feed", "x1"));
        assertEquals("/feed?from=0&n=40&o=x1", PhoneLink.withOpen("/feed?from=0&n=40", "x1"));
        assertEquals("/sleep?now=1&o=old", PhoneLink.withOpen(PhoneLink.withOpen("/sleep?now=1", "old"), "new"));   // kept
        assertEquals("/feed", PhoneLink.withOpen("/feed", ""));
        assertEquals("/feed?no=1&o=x", PhoneLink.withOpen("/feed?no=1", "x"));
        assertFalse(PhoneLink.newOpenId().isEmpty());
    }

    @Test public void anUpdateHoldsTheCpuOnlyWhenADownloadStarts() {
        assertTrue(HelperService.holdForUpdate("checking"));
        assertFalse(HelperService.holdForUpdate("busy"));
        assertFalse(HelperService.holdForUpdate("allow"));
    }

    // ---- F5, F7, F11

    @Test public void onlyAnsweredFavoritesMayBeDropped() {
        List<String> win = Arrays.asList("Amy", "bob", "Cat");
        assertEquals(Arrays.asList("amy", "bob", "cat"), PlayerActivity.favChecked(win, null));      // older phone: all
        assertEquals(Arrays.asList("amy", "cat"), PlayerActivity.favChecked(win, "cat,amy"));
        assertTrue(PlayerActivity.favChecked(win, "").isEmpty());                                     // nothing answered
    }

    @Test public void aFailedForYouReadingIsAskedAgainInAMinute() {
        long t = 1_000_000L;
        assertEquals(t, PlayerActivity.nextAskAt(t, true, PlayerActivity.FYP_ASK_MS));
        long next = PlayerActivity.nextAskAt(t, false, PlayerActivity.FYP_ASK_MS);
        assertEquals(60_000L, next + PlayerActivity.FYP_ASK_MS - t);          // the 10-minute gate opens a minute from now
    }

    @Test public void followingThroughTopicNeedsTheKey() {
        assertTrue(Pairing.needsKey("/topic", "following"));
        assertFalse(Pairing.needsKey("/topic", "gaming"));
        assertTrue(Pairing.needsKey("/following", null));
        assertFalse(Pairing.needsKey("/feed", null));
    }
}
