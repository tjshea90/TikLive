package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayDeque;

/** Battery audit 2026-12-21: the pure rules (dropped-frame step-down, the update hold). */
public class Round17BatteryTest {

    @Test public void lightDropReportsNeverStepDown() {
        ArrayDeque<Long> t = new ArrayDeque<>();
        for (int i = 0; i < 20; i++) assertFalse(PlayerActivity.dropsCallForStepDown(t, i * 1000L, PlayerActivity.HEAVY_DROP_FRAMES - 1));
        assertTrue(t.isEmpty());
    }

    @Test public void threeHeavyReportsInAMinuteStepDownOnce() {
        ArrayDeque<Long> t = new ArrayDeque<>();
        assertFalse(PlayerActivity.dropsCallForStepDown(t, 0, 50));
        assertFalse(PlayerActivity.dropsCallForStepDown(t, 20_000, 60));
        assertTrue(PlayerActivity.dropsCallForStepDown(t, 40_000, 50));
        assertTrue("the list starts again after an answer", t.isEmpty());
        assertFalse(PlayerActivity.dropsCallForStepDown(t, 41_000, 50));
    }

    @Test public void heavyReportsSpreadOverMoreThanAMinuteDoNotCount() {
        ArrayDeque<Long> t = new ArrayDeque<>();
        long now = 0;
        for (int i = 0; i < 10; i++, now += 40_000) assertFalse("one every 40 s never makes three in a minute", PlayerActivity.dropsCallForStepDown(t, now, 80));
    }

    @Test public void aLightReportBetweenHeavyOnesIsIgnored() {
        ArrayDeque<Long> t = new ArrayDeque<>();
        assertFalse(PlayerActivity.dropsCallForStepDown(t, 0, 50));
        assertFalse(PlayerActivity.dropsCallForStepDown(t, 10_000, 3));
        assertFalse(PlayerActivity.dropsCallForStepDown(t, 20_000, 50));
        assertTrue(PlayerActivity.dropsCallForStepDown(t, 30_000, 50));
    }

    @Test public void theUpdateHoldStartsOnlyWhenADownloadStarts() {
        assertTrue(HelperService.holdForUpdate("checking"));
        assertFalse(HelperService.holdForUpdate("busy"));
        assertFalse(HelperService.holdForUpdate("allow"));
        assertFalse(HelperService.holdForUpdate(null));
        assertEquals(60_000L, PlayerActivity.DROP_WINDOW_MS);
    }
}
