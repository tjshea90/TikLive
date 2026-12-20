package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.util.List;

/** Round 13b (Tj's log, 2026-12-20: lives that would not play): the pure rules of the fix. */
public class Round13bTest {

    @After public void reset() { Room.unnamedFlvFailed = false; }

    private static JSONObject streamData(String... qualities) throws Exception {
        JSONObject data = new JSONObject();
        for (String q : qualities) {
            String[] p = q.split(":");            // quality:codec:resolution
            JSONObject sdk = new JSONObject();
            if (p.length > 1 && !p[1].isEmpty()) sdk.put("VCodec", p[1]);
            if (p.length > 2) sdk.put("resolution", p[2]);
            data.put(p[0], new JSONObject().put("main", new JSONObject()
                    .put("flv", "https://pull.example/stage/stream-" + p[0] + ".flv")
                    .put("hls", "https://pull.example/stage/stream-" + p[0] + ".m3u8")
                    .put("sdk_params", sdk.toString())));
        }
        return new JSONObject().put("pull_data", new JSONObject().put("stream_data", new JSONObject().put("data", data).toString()));
    }

    @Test public void hevcStreamDataIsReadAndMarkedH265() throws Exception {
        JSONObject live = new JSONObject().put("title", "t").put("streamData", new JSONObject())
                .put("hevcStreamData", streamData("hd::720x1280"));
        JSONObject o = new JSONObject().put("user", new JSONObject().put("uniqueId", "a").put("roomId", "7721").put("status", 2))
                .put("liveRoom", live);
        Room r = Room.parseAny(o);
        assertEquals(1, r.streams.size());
        assertEquals("h265", r.streams.get(0).codec);
        assertTrue(r.streams.get(0).isHevc());
        // H.265 plays over HLS only (the FLV reader can't): the one source is the HLS one.
        List<Room.Source> s = r.sources(720);
        assertEquals(1, s.size());
        assertTrue(s.get(0).hls);
    }

    @Test public void aCodecNamedAvcIsH264AndUrlsCanSayH265() throws Exception {
        Room r = new Room();
        Room.parseStreamHolder(streamData("hd:avc:720x1280"), r.streams);
        assertEquals("h264", r.streams.get(0).codec);
        assertFalse(r.streams.get(0).isHevc());
        Room.Stream s = new Room.Stream();
        s.flv = "https://pull.example/stage/stream-123_bytevc1_or4.flv";
        assertTrue(s.isHevc());                          // no codec named: the address says it
        s.codec = "h264";
        assertFalse(s.isHevc());                         // a codec named wins over the address
        assertTrue(Room.hevcHint("https://x/y-h265.flv"));
        assertFalse(Room.hevcHint("https://x/y-hd.flv"));
    }

    @Test public void streamsOfUnnamedCodecGoAfterTheNamedH264Ones() throws Exception {
        // Tj's log (12-20): "360p FLV" and "main FLV" (no codec named) failed as an unsupported container, "720p h264 FLV"
        // played in about a second. When TikTok names H.264 on some streams, the unnamed ones go after all of those.
        Room r = new Room();
        Room.parseStreamHolder(streamData("origin::720x1280", "hd:h264:720x1280", "sd:h264:480x854"), r.streams);
        List<Room.Stream> o = r.ordered(720);
        assertEquals("hd", o.get(0).quality);
        assertEquals("sd", o.get(1).quality);
        assertEquals("origin", o.get(2).quality);
    }

    @Test public void withNoCodecNamedTheSizeDecidesUntilAnUnnamedFlvFails() throws Exception {
        Room r = new Room();
        Room.parseStreamHolder(streamData("origin::720x1280", "sd::480x854"), r.streams);
        List<Room.Source> s = r.sources(720);
        assertEquals("https://pull.example/stage/stream-origin.flv", s.get(0).url);
        // After one unnamed FLV failed as an unsupported container this run, unnamed FLVs are tried last, their HLS
        // keeps its place (HLS can carry H.265).
        Room.unnamedFlvFailed = true;
        s = r.sources(720);
        assertTrue(s.get(0).hls);
        assertTrue(s.get(1).hls);
        assertFalse(s.get(2).hls);
        assertFalse(s.get(3).hls);
        assertEquals(4, s.size());
    }

    @Test public void browseListsCarryThreeStreams() throws Exception {
        Room r = new Room();
        r.roomId = "1";
        r.status = 2;
        Room.parseStreamHolder(streamData("origin::1080x1920", "uhd:h264:1080x1920", "hd:h264:720x1280", "sd:h264:480x854", "ld:h264:360x640"), r.streams);
        JSONArray a = r.toJson(720).getJSONArray("streams");
        assertEquals(Room.LIST_STREAMS, a.length());
        assertEquals("hd", a.getJSONObject(0).getString("q"));
    }

    @Test public void theStartOfAStreamIsDescribed() {
        // FLV header (9 bytes) + previous tag size (4) + a video tag whose first data byte is 0x1C (key frame, codec 12).
        byte[] hevc = new byte[40];
        hevc[0] = 'F'; hevc[1] = 'L'; hevc[2] = 'V'; hevc[3] = 1; hevc[4] = 5; hevc[8] = 9;
        hevc[13] = 9; hevc[16] = 1; hevc[24] = 0x1C;
        assertTrue(PlayerActivity.describeStart(hevc).contains("H.265"));
        byte[] avc = hevc.clone();
        avc[24] = 0x17;
        assertTrue(PlayerActivity.describeStart(avc).contains("H.264"));
        assertTrue(PlayerActivity.describeStart("{\"status_code\":4003110}".getBytes()).startsWith("not a video"));
        assertEquals("an HLS list", PlayerActivity.describeStart("#EXTM3U\n#EXT-X-VERSION:3".getBytes()));
        assertEquals("nothing", PlayerActivity.describeStart(new byte[0]));
    }

    @Test public void errorsAreSaidPlainly() {
        assertTrue(PlayerActivity.friendlyError(androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, "X").contains("video type"));
        assertTrue(PlayerActivity.friendlyError(androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, "X").contains("refused"));
        assertEquals("SOMETHING_ELSE", PlayerActivity.friendlyError(-12345, "SOMETHING_ELSE"));
    }

    @Test public void signedLookupsAskTheRightAddresses() {
        assertEquals("https://webcast.us.tiktok.com", TikTokBridge.webcastBaseOf("https://webcast.us.tiktok.com/webcast/feed/?aid=1988"));
        assertEquals("https://webcast.tiktok.com", TikTokBridge.webcastBaseOf("https://evil.example/webcast/feed/"));
        assertEquals("https://webcast.tiktok.com", TikTokBridge.webcastBaseOf(""));
        String u = TikTokBridge.signedLookupUrl("@Some.One", "https://webcast.us.tiktok.com");
        assertTrue(u.startsWith("https://www.tiktok.com/api-live/user/room/?"));
        assertTrue(u.contains("uniqueId=some.one") || u.contains("uniqueId=Some.One"));
        assertEquals("https://webcast.us.tiktok.com/webcast/room/info/?aid=1988&app_name=tiktok_web&device_platform=web_pc&app_language=en&room_id=7721187981281413901",
                TikTokBridge.signedLookupUrl("#7721187981281413901", "https://webcast.us.tiktok.com"));
        assertNull(TikTokBridge.signedLookupUrl("#abc", "https://webcast.tiktok.com"));
        assertNull(TikTokBridge.signedLookupUrl("plain", "https://webcast.tiktok.com"));
        assertNull(TikTokBridge.signedLookupUrl(null, "https://webcast.tiktok.com"));
    }

    @Test public void lookupAnswersAreRead() throws Exception {
        assertNull(TikTokBridge.parseLookup("{\"data\":{\"prompts\":\"\"},\"status_code\":4003110}"));   // Tj's log: no room in it
        assertNull(TikTokBridge.parseLookup("<html>"));
        assertNull(TikTokBridge.parseLookup(null));
        JSONObject live = new JSONObject().put("title", "hi").put("streamData", streamData("hd:h264:720x1280"));
        String ans = new JSONObject().put("data", new JSONObject()
                .put("user", new JSONObject().put("uniqueId", "a").put("roomId", "7721").put("status", 2)).put("liveRoom", live)).toString();
        Room r = TikTokBridge.parseLookup(ans);
        assertEquals(1, r.streams.size());
        assertTrue(r.isLive());
    }
}
