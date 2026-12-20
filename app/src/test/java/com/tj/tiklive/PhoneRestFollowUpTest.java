package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Phone follow-up on v1.0.28 (docs/PHONE_FOLLOWUP.md): N1 what the last work to end does to a helper that went to rest
 * while it ran, N2 which Browse "All" first page owns the paged list, N3 a request late in an update's hold. Plain Java
 * only (CI runs these against Android's stub jar).
 */
public class PhoneRestFollowUpTest {

    // ---------------------------------------------------------------- N1: the page never outlives the rest

    @Test public void theLastWorkToEndAfterARestClosesAHiddenPageAndTrims() {
        assertEquals(HelperService.REST_CLOSE, HelperService.afterRest(true, false, 0, true, false, false));
    }

    @Test public void aPageTheOwnerLooksAtStaysButTheListsAreTrimmed() {
        assertEquals(HelperService.REST_TRIM, HelperService.afterRest(true, false, 0, true, true, false));
        assertEquals(HelperService.REST_TRIM, HelperService.afterRest(true, false, 0, false, false, false));    // no page open
    }

    @Test public void nothingIsTouchedWhenWokenAgainStoppingStillWorkingOrSigningIn() {
        assertEquals(HelperService.REST_NOTHING, HelperService.afterRest(false, false, 0, true, false, false));  // woken again
        assertEquals(HelperService.REST_NOTHING, HelperService.afterRest(true, true, 0, true, false, false));    // stopping
        assertEquals(HelperService.REST_NOTHING, HelperService.afterRest(true, false, 1, true, false, false));   // other work
        assertEquals(HelperService.REST_NOTHING, HelperService.afterRest(true, false, 0, true, false, true));    // sign-in page
    }

    /**
     * The case that left the page open: the rest comes while a harvest ask holds the work count (its 3 s hold), so the rest
     * itself sees work and leaves the page; the harvest then ends, and the step it now takes closes it.
     */
    @Test public void aRestThatMeetsAHarvestAskClosesThePageWhenTheAskEnds() {
        int activeAtRest = 1;                                   // the interrupted harvest has not ended yet
        assertEquals(HelperService.REST_NOTHING, HelperService.afterRest(true, false, activeAtRest, true, false, false));
        assertEquals(HelperService.REST_CLOSE, HelperService.afterRest(true, false, activeAtRest - 1, true, false, false));
    }

    // ---------------------------------------------------------------- N2: the newest first page owns the paged list

    @Test public void aReloadThatEndsAfterAReSortNoLongerReplacesIt() {
        int gen = 0;
        int reload = ++gen;                 // ⟳: the LIVE page reloads (6-26 s)
        int resort = ++gen;                 // ▼/▲ meanwhile: answered at once from the kept lives
        assertTrue(TikTokBridge.setsSnapshot(resort, gen));
        assertFalse(TikTokBridge.setsSnapshot(reload, gen));   // the reload ends later: its order stays out of the paged list
    }

    @Test public void aListFromWhatIsKeptAlsoCountsAsTheNewestFirstPage() {
        int gen = 0;
        int reload = ++gen;
        gen++;                              // keptAll (kept=1 or quick=1) answers while the reload still runs
        assertFalse(TikTokBridge.setsSnapshot(reload, gen));
        int next = ++gen;                   // the next reload, alone
        assertTrue(TikTokBridge.setsSnapshot(next, gen));
    }

    // ---------------------------------------------------------------- N3: requests during an update's hold

    /** A request that starts at any moment of an update's 2-minute hold is covered to its own longest end, and the
     *  update's hold is never shortened (the lock is taken again only for an end later than the one it has). */
    @Test public void aRequestDuringAnUpdatesHoldIsCoveredAndTheHoldIsNeverShortened() {
        long t = 1_000_000, updateEnd = t + HelperService.UPDATE_HOLD_MS;
        for (long start = t; start <= updateEnd; start += 1000) {
            long heldUntil = updateEnd;                         // /update sets it to the update's end
            if (HelperService.needsAcquire(true, heldUntil, start)) {
                long renewed = start + HelperService.HOLD_MS;
                assertTrue("never shortened at +" + (start - t), renewed >= heldUntil);
                heldUntil = renewed;
            }
            assertTrue("covered at +" + (start - t), heldUntil - start >= HelperService.HOLD_RENEW_MS);
            assertTrue(heldUntil >= updateEnd);
        }
        // Once the update's hold is over (the lock let go), a request takes its own as usual.
        assertTrue(HelperService.needsAcquire(false, 0, updateEnd + 1));
    }

    @Test public void theUpdatesHoldIsLongerThanARequestsHold() {
        assertEquals(2 * 60_000L, HelperService.UPDATE_HOLD_MS);
        assertTrue(HelperService.UPDATE_HOLD_MS > HelperService.HOLD_MS);
    }
}
