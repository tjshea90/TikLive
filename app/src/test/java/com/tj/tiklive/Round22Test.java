package com.tj.tiklive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Round 22 (AI Hub report F1-F9): the pure rules. */
public class Round22Test {
    @Test public void threeEmptyLooksStopUntilTjActs() {
        assertEquals(0, PlayerActivity.lookDelay(true, true, true, PlayerActivity.MAX_EMPTY_LOOKS - 1, 90_000));
        assertEquals(-1, PlayerActivity.lookDelay(true, true, true, PlayerActivity.MAX_EMPTY_LOOKS, 90_000));
    }

    @Test public void noLookDuringACheckASignInAPauseOrWithAFullList() {
        assertTrue(TikTokBridge.lookAllowed(false, false, false, TikTokBridge.MAX_FEED - 1));
        assertFalse(TikTokBridge.lookAllowed(true, false, false, 0));
        assertFalse(TikTokBridge.lookAllowed(false, true, false, 0));
        assertFalse(TikTokBridge.lookAllowed(false, false, true, 0));
        assertFalse(TikTokBridge.lookAllowed(false, false, false, TikTokBridge.MAX_FEED));
    }

    @Test public void swipingAsksMemoryThenRelatedThenALook() {
        int n = PlayerActivity.SWIPE_NORMAL, r = PlayerActivity.SWIPE_RELATED, l = PlayerActivity.SWIPE_LOOK;
        assertEquals(r, PlayerActivity.nextSwipeSource(n, true, false, true, true));
        assertEquals(l, PlayerActivity.nextSwipeSource(r, true, true, true, true));
        assertEquals(l, PlayerActivity.nextSwipeSource(n, true, true, false, true));
        assertEquals(l, PlayerActivity.nextSwipeSource(n, false, true, true, true));       // the LIVE feed has no related step
        assertEquals(-1, PlayerActivity.nextSwipeSource(n, false, false, true, true));     // an ask ahead never loads the page
        assertEquals(-1, PlayerActivity.nextSwipeSource(r, true, false, true, true));
        assertEquals(-1, PlayerActivity.nextSwipeSource(r, true, true, true, false));
        assertEquals(-1, PlayerActivity.nextSwipeSource(l, true, true, true, true));
    }

    @Test public void theNextPageIsAskedFiveAheadAndNotOnceItCame() {
        assertTrue(PlayerActivity.wantAhead(false, false, 11, 6, 5));
        assertFalse(PlayerActivity.wantAhead(false, false, 11, 5, 5));
        assertFalse(PlayerActivity.wantAhead(false, false, 19, 7, 5));       // the page came meanwhile
        assertFalse(PlayerActivity.wantAhead(true, false, 11, 10, 5));
        assertFalse(PlayerActivity.wantAhead(false, true, 11, 10, 5));       // the last ask ahead was dry
    }

    @Test public void webcastSettingsComeFromEveryTikTokHostButNoOther() {
        assertTrue(TikTokBridge.isWebcastModel("https://webcast.tiktok.com/webcast/feed/?aid=1988"));
        assertTrue(TikTokBridge.isWebcastModel("https://webcast.us.tiktok.com/webcast/room/enter/?aid=1988"));
        assertFalse(TikTokBridge.isWebcastModel("https://webcast.us.tiktok.com/webcast/room/chat/?aid=1988"));
        assertFalse(TikTokBridge.isWebcastModel("https://webcast.us.tiktok.com/webcast/feed/"));
        assertFalse(TikTokBridge.isWebcastModel("https://webcast.example.com/x.tiktok.com/webcast/a?b=1"));
        assertFalse(TikTokBridge.isWebcastModel(null));
    }

    @Test public void stillsGoOnlyWhenMemoryIsReallyShort() {
        assertTrue(PlayerActivity.dropStills(15, false));
        assertFalse(PlayerActivity.dropStills(15, true));       // the grid shows them
        assertFalse(PlayerActivity.dropStills(10, false));
        assertFalse(PlayerActivity.dropStills(20, false));      // TikLive only left the screen
        assertTrue(PlayerActivity.dropStills(40, true));
    }

    @Test public void stillPixelsAreTheSameAsBefore() {
        int w = 64, h = 36, boxW = 17, boxH = 23;
        java.util.Random rng = new java.util.Random(7);
        byte[] yb = new byte[w * h], ub = new byte[w * h / 4], vb = new byte[w * h / 4];
        rng.nextBytes(yb); rng.nextBytes(ub); rng.nextBytes(vb);
        int[] win = {5, 3, 41, 29};
        short[] want = new short[boxW * boxH];
        for (int by = 0; by < boxH; by++) for (int bx = 0; bx < boxW; bx++) {
            int sy = win[1] + (int) ((long) by * win[3] / boxH), sx = win[0] + (int) ((long) bx * win[2] / boxW);
            int c = 298 * ((yb[sy * w + sx] & 0xFF) - 16), ci = (sy >> 1) * (w / 2) + (sx >> 1);
            int d = (ub[ci] & 0xFF) - 128, e = (vb[ci] & 0xFF) - 128;
            int r = cl((c + 409 * e + 128) >> 8), g = cl((c - 100 * d - 208 * e + 128) >> 8), b = cl((c + 516 * d + 128) >> 8);
            want[by * boxW + bx] = (short) (((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
        }
        assertArrayEquals(want, LiveThumbDecoder.toRgb565(ByteBuffer.wrap(yb), w, 1, ByteBuffer.wrap(ub), ByteBuffer.wrap(vb), w / 2, 1, win, boxW, boxH));
    }

    private static int cl(int x) { return x < 0 ? 0 : Math.min(x, 255); }

    @Test public void theFeatureKeyIsTheSameNumberAsBefore() {
        Room r = new Room();
        r.user = "anna"; r.title = "gta night"; r.nick = null; r.viewers = 300; r.gender = 2;
        assertEquals(Objects.hash(r.user, r.title, r.nick, Model.band(r.viewers), r.tag, 1, r.gender, 3, 5), Model.featsKey(r, 1, 20, 3));
        assertEquals(Objects.hash(r.user, r.title, r.nick, Model.band(r.viewers), r.tag, 0, r.gender, 0, -1), Model.featsKey(r, 0, -1, 0));
    }

    @Test public void theCreatorSlotIsTheFirstOneSoTheOrderStands() {
        Model m = new Model();
        List<Room> l = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            Room r = new Room();
            r.user = "u" + i; r.title = i % 3 == 0 ? "yoga" : "cats"; r.viewers = 10 * i; r.status = 2;
            l.add(r);
            Room.Feats f = Model.featsCached(r, 0, 20, 0);
            assertTrue(f.list.get(0).startsWith("c:"));
            assertEquals(Model.idx(f.list.get(0)), f.idx[0]);
        }
        List<Room> a = new ArrayList<>(l), b = new ArrayList<>(l);
        m.sort(a, null, 20, 1000, 5);
        for (Room r : l) r.feats = null;                   // nothing cached: the same order
        m.sort(b, null, 20, 1000, 5);
        assertEquals(a, b);
    }
}
