package com.tj.tiklive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Round 24: chat through TikTok's own box, and TikTok's check on the tablet: the parts that need no screen. */
public class Round24Test {

    // ---------------------------------------------------------------- the phone's own chat request, as TikTok's page makes it

    @Test public void thePhonesOwnRequestLooksLikeThePagesOwn() throws Exception {
        Map<String, String> c = TikTokWeb.commonParams("https://www.tiktok.com/api/x/?aid=1988&device_id=5", "", "");
        String u = TikTokWeb.chatUrl("https://webcast.us.tiktok.com", c, "7400", "hi & 👋", 1700000000123L);
        assertTrue(u, u.startsWith("https://webcast.us.tiktok.com/webcast/room/chat/?aid=1988"));      // the host the page itself uses
        for (String p : new String[]{"room_id=7400", "content=hi%20%26%20%F0%9F%91%8B", "emotes_with_index=", "input_type=0",
                "client_start_timestamp_millisecond=1700000000123"}) assertTrue(p + " in " + u, u.contains(p));
        assertTrue(TikTokWeb.chatUrl(null, c, "1", "x", 1).startsWith("https://webcast.tiktok.com/webcast/room/chat/?"));
        JSONObject b = new JSONObject(TikTokWeb.chatBody("7400", "say \"hi\"", 5));
        assertEquals("7400", b.getString("room_id"));
        assertEquals("say \"hi\"", b.getString("content"));
        assertEquals("", b.getString("emotes_with_index"));
        assertEquals(0, b.getInt("input_type"));
        assertEquals(5, b.getLong("client_start_timestamp_millisecond"));
    }

    @Test public void theLogNamesWhatThePageAsksButNoValue() {
        String s = TikTokWeb.chatShape("https://webcast.us.tiktok.com/webcast/room/chat/?aid=1988&msToken=SECRET1&X-Bogus=SECRET2&content=my+words",
                "{\"via\":\"fetch\",\"m\":\"POST\",\"kind\":\"json\",\"keys\":[\"room_id\",\"content\"],\"heads\":[\"x-csrf\"]}");
        assertTrue(s, s.startsWith("https://webcast.us.tiktok.com/webcast/room/chat/ address: aid msToken X-Bogus content"));
        assertTrue(s, s.contains("fetch POST, json body: room_id content; headers: x-csrf"));
        assertFalse(s, s.contains("SECRET") || s.contains("my+words") || s.contains("1988"));
        assertEquals("", TikTokWeb.chatShape(null, "not json"));
        String a = TikTokWeb.chatAnswerText(200, "{\"status_code\":4003,\"data\":{\"prompts\":\"Slow down\",\"message\":\"m\",\"token\":\"SECRET\"}}");
        assertTrue(a, a.contains("http 200") && a.contains("status_code 4003") && a.contains("token"));
        assertFalse(a, a.contains("SECRET"));
        assertEquals("http 200, empty", TikTokWeb.chatAnswerText(200, ""));
        assertTrue(TikTokWeb.chatAnswerText(403, "<html>").contains("not JSON"));
    }

    @Test public void aCheckTurnsAnUnclearEndIntoItsOwnWords() {
        assertEquals("check", TikTokWeb.withCheck("typed", true));
        assertEquals("check", TikTokWeb.withCheck("page-moved", true));
        assertEquals("check", TikTokWeb.withCheck("empty", true));
        for (String r : new String[]{"unknown", "went", "no-word"}) assertEquals(r, "check-after", TikTokWeb.withCheck(r, true));
        // What TikTok itself said stays what it said.
        for (String r : new String[]{"sent", "rejected:7:x", "not-signed-in"}) assertEquals(r, TikTokWeb.withCheck(r, true));
        assertEquals("typed", TikTokWeb.withCheck("typed", false));
        assertNull(TikTokWeb.withCheck(null, true));
    }

    @Test public void onlyWhatWasSeenIsCalledSent() {
        assertEquals("Sent.", HelperService.sayWords("sent"));
        for (String r : new String[]{"went", "no-word", "unknown", "check-after", "empty"}) {
            String w = HelperService.sayWords(r);
            assertFalse(w, w.startsWith("Sent"));
            assertTrue(w, w.contains("look at the chat") || w.contains("Look at the chat"));
        }
        for (String r : new String[]{"check", "box-off", "box-off:Comments are off", "typed", "no-box"}) assertFalse(HelperService.sayWords(r).contains("Sent"));
        assertTrue(HelperService.sayWords("check").contains("nothing was sent"));
        assertTrue(HelperService.sayWords("box-off:Comments are off").contains("“Comments are off”"));
    }

    // ---------------------------------------------------------------- who may see the check

    @Test public void onlyTheLockedTabletSeesTheCheck() {
        assertTrue(Pairing.needsKey("/check"));
        assertTrue(Pairing.needsLock("/check"));
        assertFalse(Pairing.allowed("KEY", "other", "/check"));
        assertFalse(Pairing.allowedFrom("", "k", "/check", true));
        assertTrue(HelperService.isWork("/check"));
    }

    @Test public void signInPagesAreNeverPictured() {
        for (String u : new String[]{"https://www.tiktok.com/login", "https://www.tiktok.com/login/phone-or-email?x=1", "https://www.tiktok.com/signup",
                "https://www.tiktok.com/passport/web/x", "https://www.tiktok.com/setting"}) assertTrue(u, LoginGuard.isLoginPage(u));
        for (String u : new String[]{"https://www.tiktok.com/@login/live", "https://www.tiktok.com/live", "https://www.tiktok.com/@a", ""}) assertFalse(u, LoginGuard.isLoginPage(u));
    }

    // ---------------------------------------------------------------- the messages

    @Test public void messagesComeOutAsTheyWentIn() throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(raw);
        CheckWire.write(out, CheckWire.STATE, CheckWire.CHECK.getBytes("UTF-8"));
        CheckWire.write(out, CheckWire.PICTURE, CheckWire.picture(7, 3, 640, 500, new byte[]{1, 2, 3, 9}, 3));
        CheckWire.write(out, CheckWire.ACK, CheckWire.ints(7));
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw.toByteArray()));
        CheckWire.Msg m = CheckWire.read(in, 100);
        assertEquals(CheckWire.STATE, m.kind);
        assertEquals("check", new String(m.body, "UTF-8"));
        m = CheckWire.read(in, 100);
        assertEquals(7, CheckWire.int4(m.body, 0));
        assertEquals(3, CheckWire.int4(m.body, 4));
        assertEquals(640, CheckWire.int4(m.body, 8));
        assertEquals(500, CheckWire.int4(m.body, 12));
        assertArrayEquals(new byte[]{1, 2, 3}, Arrays.copyOfRange(m.body, CheckWire.PICTURE_HEAD, m.body.length));
        assertEquals(7, CheckWire.int4(CheckWire.read(in, 100).body, 0));
        assertNull(CheckWire.read(in, 100));                                                            // the end
        // A length no TikLive would send (another program on the port) is refused before any memory is taken for it.
        try { CheckWire.read(new DataInputStream(new ByteArrayInputStream(new byte[]{'P', 0x7f, 0, 0, 0})), CheckWire.MAX_PICTURE); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("bytes")); }
        try { CheckWire.read(new DataInputStream(new ByteArrayInputStream(new byte[]{'P', -1, -1, -1, -1})), 100); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("bytes")); }
    }

    @Test public void everyPointOfTheFingerTravelsUnchangedAndNoneIsAdded() throws Exception {
        List<CheckWire.Point> pts = new ArrayList<>();
        pts.add(new CheckWire.Point(CheckWire.DOWN, 0, 0.1f, 0.8f));
        for (int i = 1; i < 40; i++) pts.add(new CheckWire.Point(CheckWire.MOVE, i * 8, 0.1f + i * 0.02f, 0.8f - i * 0.001f));
        pts.add(new CheckWire.Point(CheckWire.UP, 333, 0.9f, 0.76f));
        byte[] b = CheckWire.touch(12, pts);
        assertEquals(12, CheckWire.touchPlace(b));
        List<CheckWire.Point> got = CheckWire.points(b);
        assertEquals(pts.size(), got.size());
        for (int i = 0; i < got.size(); i++) {
            assertEquals(pts.get(i).action, got.get(i).action);
            assertEquals(pts.get(i).t, got.get(i).t);
            assertEquals(pts.get(i).x, got.get(i).x, 0f);
            assertEquals(pts.get(i).y, got.get(i).y, 0f);
        }
        // A finger that slides off the picture stays at its edge: never another place on the phone's page.
        got = CheckWire.points(CheckWire.touch(1, Arrays.asList(new CheckWire.Point(CheckWire.MOVE, 5, 1.7f, -0.3f))));
        assertEquals(1f, got.get(0).x, 0f);
        assertEquals(0f, got.get(0).y, 0f);
        // Damaged ones end the list.
        assertEquals(0, CheckWire.points(CheckWire.touch(1, Arrays.asList(new CheckWire.Point(9, 5, 0, 0)))).size());
        assertEquals(0, CheckWire.points(CheckWire.touch(1, Arrays.asList(new CheckWire.Point(CheckWire.MOVE, 5, Float.NaN, 0)))).size());
        assertEquals(0, CheckWire.points(CheckWire.touch(1, Arrays.asList(new CheckWire.Point(CheckWire.MOVE, -5, 0, 0)))).size());
        assertEquals(0, CheckWire.points(new byte[]{0, 0, 0, 1, 2}).size());
    }

    // ---------------------------------------------------------------- the place on the page

    @Test public void thePictureShowsTheChecksPlaceAndNothingElse() {
        // Tj's phone: density 2.8125, the page 1280 x 2138 pixels = 455.1 x 760.2 CSS pixels.
        int[] p = CheckWire.place(47.5, 200, 360, 380, 455.1, 760.2, 1280, 2138, false);
        assertEquals(133, p[0], 1);
        assertEquals(562, p[1], 1);
        assertEquals(1013, p[2], 2);
        assertEquals(1069, p[3], 2);
        int[] s = CheckWire.pictureSize(p[2], p[3]);
        assertEquals(CheckWire.MAX_SIDE, Math.max(s[0], s[1]));
        assertEquals(p[2] / (float) p[3], s[0] / (float) s[1], 0.01f);
        assertArrayEquals(new int[]{300, 200}, CheckWire.pictureSize(300, 200));                         // never blown up
        // Cut at the page's edges; a place outside it is none.
        assertArrayEquals(new int[]{0, 0, 110, 60}, CheckWire.place(-10, -40, 120, 100, 500, 500, 500, 500, false));
        assertNull(CheckWire.place(600, 10, 100, 100, 500, 500, 500, 500, false));
        assertNull(CheckWire.place(10, 10, 100, 100, 0, 0, 500, 500, false));
        assertArrayEquals(new int[]{0, 0, 500, 400}, CheckWire.place(0, 0, 0, 0, 500, 400, 500, 400, true));      // TikTok's /captcha page
        assertNull(CheckWire.place(0, 0, 0, 0, 500, 400, 500, 400, false));                                      // no card yet: no picture of the page
    }

    @Test public void aSliderPieceThatMovesDoesNotMoveThePicture() {
        int[] a = {100, 100, 800, 900};
        assertTrue(CheckWire.samePlace(a, new int[]{104, 98, 800, 905}, 28));
        assertTrue(CheckWire.samePlace(a, new int[]{100, 100, 820, 900}, 28));
        assertFalse(CheckWire.samePlace(a, new int[]{100, 100, 840, 900}, 28));
        assertFalse(CheckWire.samePlace(a, new int[]{150, 100, 800, 900}, 28));
        assertFalse(CheckWire.samePlace(null, a, 28));
    }

    @Test public void thePageIsDrawnOftenOnlyWhileSomethingMoves() {
        assertEquals(CheckWire.FAST_MS, CheckWire.pace(true, 60_000, 60_000));
        assertEquals(CheckWire.FAST_MS, CheckWire.pace(false, 1000, 60_000));
        assertEquals(CheckWire.FAST_MS, CheckWire.pace(false, 60_000, 1000));
        assertEquals(CheckWire.SLOW_MS, CheckWire.pace(false, 60_000, 60_000));
    }

    // ---------------------------------------------------------------- the notice and the screen's words

    @Test public void theNoticeShowsOncePerCheck() {
        assertFalse(CheckWire.notice(0, 0, false));
        assertTrue(CheckWire.notice(5, 0, false));
        assertFalse(CheckWire.notice(5, 5, false));               // Later
        assertTrue(CheckWire.notice(6, 5, false));                // the next check
        assertFalse(CheckWire.notice(5, 0, true));                // it is open already
    }

    @Test public void theScreenSaysWhatHappenedAndWhatToDo() {
        for (String s : new String[]{CheckWire.GONE, CheckWire.NONE, CheckWire.PHONE, CheckWire.SIGNIN, CheckWire.BUSY, CheckWire.FAILED, CheckWire.SECRET, CheckWire.IDLE, CheckWire.ENDED}) {
            assertTrue(s, CheckWire.last(s));
            assertTrue(s, CheckScreen.wordsFor(s, "").length() > 10);
            assertEquals(s, !CheckWire.GONE.equals(s) && !CheckWire.NONE.equals(s), CheckScreen.mayRetry(s));
        }
        assertFalse(CheckWire.last(CheckWire.LOADING));
        assertFalse(CheckWire.last(CheckWire.CHECK));
        assertEquals("why", CheckScreen.wordsFor(CheckWire.ENDED, "why"));
        assertTrue(CheckScreen.wordsFor(CheckWire.SECRET, "").contains("stays on the phone"));
        assertTrue(PhoneLink.noCheckWords("unknown /check").contains("Press Update"));
        assertTrue(PhoneLink.noCheckWords(Pairing.LOCK_FIRST).contains("Lock the helper"));
        assertTrue(PhoneLink.noCheckWords("").contains("Show TikTok page"));
        assertTrue(PlayerActivity.chatHint(true, true, true, true).contains("Press Send"));
    }

    @Test public void thePictureFitsTheScreenWhole() {
        assertArrayEquals(new float[]{0, 50, 500, 550}, CheckScreen.fit(700, 700, 500, 600, 2f), 0.01f);
        assertArrayEquals(new float[]{200, 100, 400, 500}, CheckScreen.fit(100, 200, 600, 600, 2f), 0.01f);       // at most twice its size
    }
}
