package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

public class RoomTest {
    private static String streamData() throws Exception {
        JSONObject d = new JSONObject();
        String[][] qs = {{"origin", "1080x1920", "h265"}, {"hd", "720x1280", "h264"}, {"sd", "480x854", "h264"}, {"ld", "360x640", "h264"}};
        for (String[] q : qs) {
            JSONObject sdk = new JSONObject().put("resolution", q[1]).put("VCodec", q[2]);
            d.put(q[0], new JSONObject().put("main", new JSONObject()
                    .put("flv", "https://pull/" + q[0] + ".flv").put("hls", "https://pull/" + q[0] + ".m3u8")
                    .put("sdk_params", sdk.toString())));
        }
        return new JSONObject().put("data", d).toString();
    }

    @Test
    public void readsApiLiveShape() throws Exception {
        JSONObject api = new JSONObject()
                .put("user", new JSONObject().put("uniqueId", "bob").put("roomId", "123").put("status", 2))
                .put("liveRoom", new JSONObject().put("title", "hi")
                        .put("streamData", new JSONObject().put("pull_data", new JSONObject().put("stream_data", streamData()))));
        Room r = Room.parseAny(api);
        assertEquals("bob", r.user);
        assertEquals("123", r.roomId);
        assertTrue(r.isLive());
        List<Room.Source> s = r.sources(720);
        assertEquals("https://pull/hd.flv", s.get(0).url);
        assertFalse(s.get(0).hls);
        assertTrue("H.265 goes last", s.get(s.size() - 1).label.contains("h265"));
    }

    @Test
    public void readsFeedShapeAndRoundTrips() throws Exception {
        JSONObject su = new JSONObject().put("live_core_sdk_data",
                new JSONObject().put("pull_data", new JSONObject().put("stream_data", streamData())));
        JSONObject feed = new JSONObject().put("id_str", "9").put("status", 2).put("user_count", 1234)
                .put("owner", new JSONObject().put("display_id", "amy")).put("stream_url", su);
        Room r = Room.fromJson(Room.parseAny(feed).toJson());
        assertEquals("amy", r.user);
        assertEquals("9", r.roomId);
        assertEquals("https://pull/sd.flv", r.sources(480).get(0).url);
        assertEquals("https://pull/hd.flv", r.sources(0).get(0).url);
    }
}
