package com.tj.tiklive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** Round 18 (AI Hub W1-W3, F1-F10): the pure rules and readers. */
public class Round18Test {

    @After public void tearDown() { Room.clearDeadFlv(); }

    // ---------------------------------------------------------------- F1 sign-in page left behind

    @Test public void expiredSignInClosesOnlyWhenNobodyUsesIt() {
        assertTrue(TikTokBridge.shouldCloseExpiredSignIn(false, false, false));
        assertFalse("sign-in re-opened", TikTokBridge.shouldCloseExpiredSignIn(true, false, false));
        assertFalse("on the phone's screen", TikTokBridge.shouldCloseExpiredSignIn(false, true, false));
        assertFalse("an awake helper closes it itself", TikTokBridge.shouldCloseExpiredSignIn(false, false, true));
    }

    // ---------------------------------------------------------------- F3 / F4 count line and rebuild log

    @Test public void countLineSaysHowManyThePhoneHolds() {
        String t = BrowseView.infoText(40, 2, "Most viewers (of those seen)", "All", false, "", true, 0, 900);
        assertTrue(t, t.startsWith("40 found · still looking · 900 on the phone · All"));
    }

    @Test public void countLineUnchangedWithoutAPhoneTotal() {
        String old = BrowseView.infoText(40, 2, "Most viewers (of those seen)", "All", false, "", true, 1);
        assertEquals(old, BrowseView.infoText(40, 2, "Most viewers (of those seen)", "All", false, "", true, 1, 0));
        assertEquals("no more than the grid has: nothing added", old,
                BrowseView.infoText(40, 2, "Most viewers (of those seen)", "All", false, "", true, 1, 42));
    }

    @Test public void rebuildLine() {
        assertEquals("browse rebuilds: 12, slowest 34 ms at 2000 lives", BrowseView.rebuildLine(12, 34, 2000));
    }

    // ---------------------------------------------------------------- F5 cover or creator's photo

    @Test public void coverIsAvatarOnlyWhenTikTokSentNoCover() throws Exception {
        JSONObject withCover = new JSONObject("{\"id_str\":\"1\",\"status\":2,\"cover\":{\"url_list\":[\"https://c/live.jpg\"]},"
                + "\"owner\":{\"display_id\":\"anna\",\"avatar_thumb\":{\"url_list\":[\"https://c/a.jpg\"]}}}");
        Room a = Room.parseAny(withCover);
        assertEquals("https://c/live.jpg", a.cover);
        assertFalse(a.coverIsAvatar);
        JSONObject noCover = new JSONObject("{\"id_str\":\"2\",\"status\":2,"
                + "\"owner\":{\"display_id\":\"bea\",\"avatar_thumb\":{\"url_list\":[\"https://c/b.jpg\"]}}}");
        Room b = Room.parseAny(noCover);
        assertEquals("https://c/b.jpg", b.cover);
        assertTrue(b.coverIsAvatar);
        JSONObject none = new JSONObject("{\"id_str\":\"3\",\"status\":2,\"owner\":{\"display_id\":\"cat\"}}");
        Room c = Room.parseAny(none);
        assertEquals("", c.cover);
        assertFalse(c.coverIsAvatar);
        JSONObject api = new JSONObject("{\"user\":{\"uniqueId\":\"dee\",\"roomId\":\"9\",\"avatarThumb\":\"https://c/d.jpg\",\"status\":2},"
                + "\"liveRoom\":{\"title\":\"x\"}}");
        assertTrue(Room.parseAny(api).coverIsAvatar);
    }

    // ---------------------------------------------------------------- F6 the small FLV for stills

    private static Room.Stream st(String q, String flv, String hls, String codec, int w, int h) {
        Room.Stream s = new Room.Stream();
        s.quality = q; s.flv = flv; s.hls = hls; s.codec = codec; s.width = w; s.height = h;
        return s;
    }

    @Test public void thumbStreamIsTheSmallestNamedH264Flv() {
        Room r = new Room();
        r.streams.add(st("hd", "https://c/720.flv", "", "h264", 720, 1280));
        r.streams.add(st("ld", "https://c/360.flv", "", "h264", 360, 640));
        r.streams.add(st("sd", "https://c/480.flv", "", "h264", 480, 854));
        r.streams.add(st("ld2", "https://c/240_bytevc1.flv", "", "", 240, 426));    // H.265 by its address
        r.streams.add(st("ao", "https://c/audio.flv", "", "", 0, 0));
        r.streams.add(st("xx", "https://c/unnamed.flv", "", "", 288, 512));         // unnamed: after the named ones
        assertEquals("https://c/360.flv", r.thumbStream().flv);
        Room.markDeadFlv("https://c/360.flv");
        assertEquals("https://c/480.flv", r.thumbStream().flv);
    }

    @Test public void thumbStreamNoneWithOnlyHlsOrH265() {
        Room r = new Room();
        r.streams.add(st("hd", "", "https://c/a.m3u8", "h264", 720, 1280));
        r.streams.add(st("sd", "https://c/b.flv", "", "h265", 480, 854));
        assertNull(r.thumbStream());
        assertEquals("", r.thumbSource());
    }

    @Test public void tfGoesAlongWhenTheTrimDropsTheSmallStream() throws Exception {
        Room r = new Room();
        r.roomId = "7"; r.user = "anna"; r.status = 2;
        r.streams.add(st("origin", "https://c/1080.flv", "", "h264", 1080, 1920));
        r.streams.add(st("hd", "https://c/720.flv", "", "h264", 720, 1280));
        r.streams.add(st("sd", "https://c/480.flv", "", "h264", 480, 854));
        r.streams.add(st("ld", "https://c/360.flv", "", "h264", 360, 640));
        JSONObject o = r.toJson(0);
        assertEquals("https://c/360.flv", o.optString("tf"));
        Room t = Room.fromJson(o);
        assertEquals("https://c/360.flv", t.tf);
        assertEquals("https://c/360.flv", t.thumbSource());
        // Every stream sent: the tablet finds it itself, nothing extra on the wire.
        JSONObject full = r.toJson(-1);
        assertFalse(full.has("tf"));
        assertEquals("https://c/360.flv", Room.fromJson(full).thumbSource());
    }

    @Test public void oldPhoneJsonHasNoTfAndBigStreamsGiveNoStill() throws Exception {
        Room t = Room.fromJson(new JSONObject("{\"id\":\"1\",\"user\":\"a\",\"status\":2,\"streams\":[{\"q\":\"origin\",\"flv\":\"https://c/x.flv\",\"codec\":\"h264\",\"w\":1080,\"h\":1920}]}"));
        assertEquals("", t.tf);
        assertEquals("a 1080p keyframe would only pass the byte cap", "", t.thumbSource());
        Room bad = Room.fromJson(new JSONObject("{\"id\":\"1\",\"tf\":\"javascript:x\"}"));
        assertEquals("", bad.tf);
    }

    // ---------------------------------------------------------------- F7 reading one keyframe from FLV

    private static final class Bw {
        final ByteArrayOutputStream o = new ByteArrayOutputStream();
        int cur, n;
        void u(int bits, int v) { for (int i = bits - 1; i >= 0; i--) bit((v >> i) & 1); }
        void bit(int b) { cur = (cur << 1) | b; if (++n == 8) { o.write(cur); cur = 0; n = 0; } }
        void ue(int v) { int x = v + 1, len = 32 - Integer.numberOfLeadingZeros(x); for (int i = 0; i < len - 1; i++) bit(0); u(len, x); }
        byte[] done() { bit(1); while (n != 0) bit(0); return o.toByteArray(); }
    }

    /** A baseline SPS for 640 x 360 (368 coded, 8 rows cropped). */
    static byte[] sps640x360() {
        Bw w = new Bw();
        w.u(8, 0x67);
        w.u(8, 66); w.u(8, 0); w.u(8, 30);
        w.ue(0);            // sps id
        w.ue(0);            // log2_max_frame_num - 4
        w.ue(2);            // poc type 2
        w.ue(1);            // ref frames
        w.u(1, 0);
        w.ue(39);           // 40 MBs wide
        w.ue(22);           // 23 MB rows
        w.u(1, 1);          // frame_mbs_only
        w.u(1, 1);          // direct 8x8
        w.u(1, 1);          // cropping
        w.ue(0); w.ue(0); w.ue(0); w.ue(4);
        w.u(1, 0);          // no VUI
        return w.done();
    }

    static final byte[] PPS = {0x68, (byte) 0xCE, 0x3C, (byte) 0x80};

    private static void tag(ByteArrayOutputStream o, int type, byte[] body) {
        o.write(type);
        o.write((body.length >> 16) & 0xFF); o.write((body.length >> 8) & 0xFF); o.write(body.length & 0xFF);
        o.write(0); o.write(0); o.write(0); o.write(0);
        o.write(0); o.write(0); o.write(0);
        o.write(body, 0, body.length);
        int prev = body.length + 11;
        o.write((prev >> 24) & 0xFF); o.write((prev >> 16) & 0xFF); o.write((prev >> 8) & 0xFF); o.write(prev & 0xFF);
    }

    private static byte[] avcConfig(byte[] sps, byte[] pps) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x17); b.write(0); b.write(0); b.write(0); b.write(0);
        b.write(1); b.write(sps[1]); b.write(sps[2]); b.write(sps[3]); b.write(0xFF);
        b.write(0xE1); b.write(sps.length >> 8); b.write(sps.length & 0xFF); b.write(sps, 0, sps.length);
        b.write(1); b.write(pps.length >> 8); b.write(pps.length & 0xFF); b.write(pps, 0, pps.length);
        return b.toByteArray();
    }

    private static byte[] frame(int head, byte[]... nals) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(head); b.write(1); b.write(0); b.write(0); b.write(0);
        for (byte[] n : nals) {
            b.write((n.length >> 24) & 0xFF); b.write((n.length >> 16) & 0xFF); b.write((n.length >> 8) & 0xFF); b.write(n.length & 0xFF);
            b.write(n, 0, n.length);
        }
        return b.toByteArray();
    }

    private static ByteArrayOutputStream flvStart() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write('F'); o.write('L'); o.write('V'); o.write(1); o.write(5);
        o.write(0); o.write(0); o.write(0); o.write(9);
        o.write(0); o.write(0); o.write(0); o.write(0);       // PreviousTagSize0
        return o;
    }

    private static byte[] goodFlv(int idrSize) {
        ByteArrayOutputStream o = flvStart();
        tag(o, 8, new byte[]{(byte) 0xAF, 1, 1, 2, 3});         // audio first
        tag(o, 18, new byte[40]);                               // script data
        tag(o, 9, avcConfig(sps640x360(), PPS));
        tag(o, 9, frame(0x27, new byte[]{0x41, 1, 2}));         // an inter frame before the keyframe
        byte[] idr = new byte[idrSize];
        idr[0] = 0x65;
        tag(o, 9, frame(0x17, new byte[]{0x09, (byte) 0xF0}, new byte[]{0x06, 5, 1}, idr));   // AUD (dropped), SEI, IDR
        tag(o, 9, frame(0x27, new byte[]{0x41, 9}));
        return o.toByteArray();
    }

    private static FlvKeyframe.Still read(byte[] b, int max) {
        return FlvKeyframe.read(new ByteArrayInputStream(b), max, 2500, null);
    }

    @Test public void readsTheFirstKeyframeAsAnnexB() {
        FlvKeyframe.Still s = read(goodFlv(100), FlvKeyframe.DEFAULT_MAX_BYTES);
        assertNotNull(FlvKeyframe.lastWhy(), s);
        assertEquals(640, s.width);
        assertEquals(360, s.height);
        assertEquals(0, s.sps[0]); assertEquals(1, s.sps[3]); assertEquals(0x67, s.sps[4]);
        assertArrayEquals(new byte[]{0, 0, 0, 1, 0x68, (byte) 0xCE, 0x3C, (byte) 0x80}, s.pps);
        // SEI then IDR, each after a start code; the access unit delimiter is gone.
        assertEquals(4 + 3 + 4 + 100, s.idr.length);
        assertEquals(0x06, s.idr[4]);
        assertEquals(0x65, s.idr[11]);
        assertTrue(s.bytes > 0);
    }

    @Test public void h265AndEnhancedStopAtOnce() {
        ByteArrayOutputStream o = flvStart();
        tag(o, 9, new byte[]{0x1C, 0, 0, 0, 0, 1});            // codec id 12
        assertNull(read(o.toByteArray(), FlvKeyframe.DEFAULT_MAX_BYTES));
        assertEquals("codec 12", FlvKeyframe.lastWhy());
        o = flvStart();
        tag(o, 9, new byte[]{(byte) 0x90, 'h', 'v', 'c', '1', 0});
        assertNull(read(o.toByteArray(), FlvKeyframe.DEFAULT_MAX_BYTES));
        assertEquals("enhanced", FlvKeyframe.lastWhy());
    }

    @Test public void capsCutAndCancelGiveNull() {
        assertNull(read(goodFlv(5000), 3000));
        assertEquals("too big", FlvKeyframe.lastWhy());
        byte[] g = goodFlv(100);
        byte[] cut = java.util.Arrays.copyOf(g, 120);
        assertNull(read(cut, FlvKeyframe.DEFAULT_MAX_BYTES));
        assertEquals("cut", FlvKeyframe.lastWhy());
        assertNull(FlvKeyframe.read(new ByteArrayInputStream(g), FlvKeyframe.DEFAULT_MAX_BYTES, 2500, () -> true));
        assertEquals("cancelled", FlvKeyframe.lastWhy());
        assertNull(read("<html>".getBytes(), 1000));
    }

    @Test public void keyframeBeforeConfigIsRefused() {
        ByteArrayOutputStream o = flvStart();
        tag(o, 9, frame(0x17, new byte[]{0x65, 1}));
        assertNull(read(o.toByteArray(), FlvKeyframe.DEFAULT_MAX_BYTES));
        assertEquals("no config", FlvKeyframe.lastWhy());
    }

    @Test public void unescapeDropsEmulationBytes() {
        assertArrayEquals(new byte[]{1, 0, 0, 1, 0, 0, 0}, FlvKeyframe.unescape(new byte[]{1, 0, 0, 3, 1, 0, 0, 3, 0}));
    }

    // ---------------------------------------------------------------- F8 the picture

    @Test public void windowKeepsTheBoxShape() {
        assertArrayEquals(new int[]{0, 160, 360, 320}, LiveThumbDecoder.window(360, 640, 180, 160));   // portrait: top and bottom go
        assertArrayEquals(new int[]{140, 0, 360, 360}, LiveThumbDecoder.window(640, 360, 160, 160));   // landscape: the sides go
    }

    @Test public void greyPlanesGiveGreyAndChromaStrideDoesNotMatter() {
        int w = 8, h = 8;
        ByteBuffer y = ByteBuffer.allocate(w * h);
        for (int i = 0; i < w * h; i++) y.put(i, (byte) 126);
        ByteBuffer u1 = ByteBuffer.allocate(16), v1 = ByteBuffer.allocate(16);
        ByteBuffer uv2 = ByteBuffer.allocate(32);                    // interleaved, pixel stride 2
        for (int i = 0; i < 16; i++) { u1.put(i, (byte) 128); v1.put(i, (byte) 128); }
        for (int i = 0; i < 32; i++) uv2.put(i, (byte) 128);
        int[] win = {0, 0, w, h};
        short[] a = LiveThumbDecoder.toRgb565(y, w, 1, u1, v1, 4, 1, win, 4, 4);
        short[] b = LiveThumbDecoder.toRgb565(y, w, 1, uv2, uv2.duplicate(), 8, 2, win, 4, 4);
        assertArrayEquals(a, b);
        int px = a[0] & 0xFFFF;
        int r = (px >> 11) << 3, g = ((px >> 5) & 0x3F) << 2, bl = (px & 0x1F) << 3;
        assertTrue("grey: " + r + "," + g + "," + bl, Math.abs(r - g) <= 8 && Math.abs(g - bl) <= 8 && r > 100 && r < 140);
    }

    // ---------------------------------------------------------------- F9 / F10 pacing, log, black frames

    @Test public void bucketAllowsABurstThenOnePerSecond() {
        LiveThumbLoader.Bucket b = new LiveThumbLoader.Bucket(12, 1000);
        for (int i = 0; i < 12; i++) assertTrue(b.take(0));
        assertFalse(b.take(0));
        assertFalse(b.take(500));
        assertTrue(b.take(1500));
        assertFalse(b.take(1600));
        long t = 1600;
        int got = 0;
        for (int i = 0; i < 120; i++, t += 500) if (b.take(t)) got++;
        assertTrue("about one a second over a minute: " + got, got >= 58 && got <= 62);
    }

    @Test public void statsLine() {
        Map<String, Integer> sk = new HashMap<>();
        assertEquals("live stills: ok 2 (avg 40 KB, net 600 ms, decode 80 ms)", LiveThumbLoader.statsLine(2, 81920, 1200, 160, sk));
        sk.put("no tf", 5);
        sk.put("too big", 1);
        assertEquals("live stills: ok 0, skipped: no tf 5 too big 1", LiveThumbLoader.statsLine(0, 0, 0, 0, sk));
    }

    @Test public void stillsAreShownForTwentyMinutes() {
        assertTrue(LiveStills.showable(0, LiveStills.SHOW_MS - 1));
        assertFalse(LiveStills.showable(0, LiveStills.SHOW_MS));
    }

    @Test public void blackFramesAreDropped() {
        int[] black = new int[48];
        java.util.Arrays.fill(black, 0xFF050505);
        assertTrue(PlayerActivity.mostlyBlack(black));
        black[20] = 0xFF808080;
        assertFalse(PlayerActivity.mostlyBlack(black));
        assertTrue(PlayerActivity.mostlyBlack(new int[0]));
    }
}
