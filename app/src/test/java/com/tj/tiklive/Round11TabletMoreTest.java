package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.Player;

import org.junit.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Round 11, tablet side, the second half (docs/ROUND11_TABLET.md: T7, T8, T9, T12). Pure helpers only, so they run on a
 * plain JVM (CI runs them against Android's stub jar, where every Android method throws).
 */
public class Round11TabletMoreTest {

    // ---------------------------------------------------------------- T12: which decoder plays

    @Test public void androidsOwnAndVendorSoftwareDecodersAreCalledSoftware() {
        for (String n : new String[]{"c2.android.avc.decoder", "OMX.google.h264.decoder", "c2.android.hevc.decoder",
                "OMX.MTK.VIDEO.DECODER.SW.AVC", "c2.mtk.sw.avc.decoder", "OMX.ffmpeg.h264.decoder", "c2.vendor.avc.decoder.sw"}) {
            assertTrue(n, PlayerActivity.decoderKind(n).startsWith("software"));
        }
    }

    @Test public void vendorHardwareDecodersAreCalledHardware() {
        for (String n : new String[]{"OMX.MTK.VIDEO.DECODER.AVC", "c2.mtk.avc.decoder", "OMX.qcom.video.decoder.avc",
                "OMX.Exynos.avc.dec", "OMX.sprd.h264.decoder", "c2.unisoc.avc.decoder", "OMX.allwinner.video.decoder.avc"}) {
            assertEquals(n, "hardware", PlayerActivity.decoderKind(n));
        }
        // A name that merely contains "sw" inside a word is not a software mark.
        assertEquals("hardware", PlayerActivity.decoderKind("OMX.swift.video.decoder.avc"));
        assertEquals("unknown", PlayerActivity.decoderKind(""));
        assertEquals("unknown", PlayerActivity.decoderKind(null));
    }

    // ---------------------------------------------------------------- T8: the watchdog rests when nothing loads

    @Test public void theWatchdogRestsOnlyWhenNothingIsLoadingOrTheLiveEnded() {
        assertTrue(PlayerActivity.idleWatch(Player.STATE_IDLE));
        assertTrue(PlayerActivity.idleWatch(Player.STATE_ENDED));
        // Loading (the stall timer) and playing (the catch-up to live) still need it every second.
        assertFalse(PlayerActivity.idleWatch(Player.STATE_BUFFERING));
        assertFalse(PlayerActivity.idleWatch(Player.STATE_READY));
    }

    // ---------------------------------------------------------------- T9: the watchdog's own jump is not a stall

    @Test public void bufferingRightAfterTheWatchdogsOwnJumpIsNotAStall() {
        long seek = 100_000;
        assertFalse(PlayerActivity.countsAsStall(0, seek, seek));                // reported from inside the seek call
        assertFalse(PlayerActivity.countsAsStall(0, seek + 2999, seek));
        assertTrue(PlayerActivity.countsAsStall(0, seek + PlayerActivity.OWN_SEEK_MS, seek));
        assertTrue(PlayerActivity.countsAsStall(0, seek + 60_000, seek));
    }

    @Test public void stallsAreCountedAsBeforeOtherwise() {
        assertTrue(PlayerActivity.countsAsStall(0, 5000, 0));                    // never jumped
        assertFalse(PlayerActivity.countsAsStall(4000, 5000, 0));                // before the first frame: loading, not a stall
        assertFalse(PlayerActivity.countsAsStall(4000, 5000, 4900));
        assertTrue(PlayerActivity.countsAsStall(0, 5000, 9000));                 // a clock oddity: counted, as before
    }

    // ---------------------------------------------------------------- T7: the worker pool ends idle threads

    @Test public void theWorkerPoolHasTwoThreadsThatEndWhenIdle() throws Exception {
        ExecutorService e = PlayerActivity.workers();
        try {
            ThreadPoolExecutor t = (ThreadPoolExecutor) e;
            assertEquals(2, t.getCorePoolSize());
            assertEquals(2, t.getMaximumPoolSize());
            assertTrue(t.allowsCoreThreadTimeOut());
            assertEquals(30, t.getKeepAliveTime(TimeUnit.SECONDS));
            // Tasks beyond two wait in the queue (none is refused), as with the fixed pool before.
            final int[] ran = {0};
            for (int i = 0; i < 5; i++) e.execute(() -> { synchronized (ran) { ran[0]++; } });
            e.shutdown();
            assertTrue(e.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(5, ran[0]);
        } finally {
            e.shutdownNow();
        }
    }
}
