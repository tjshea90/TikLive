package com.tj.tiklive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.Map;

/** Round 10 (data): profiles, posts, account search, follow, chat sending, Following, the media relay, pacing. */
public class Round10Test {

    // ---------------------------------------------------------------- TikTok's shapes

    @Test public void profilePageUserInfoIsRead() throws Exception {
        JSONObject page = new JSONObject("{\"__DEFAULT_SCOPE__\":{\"webapp.user-detail\":{\"userInfo\":{"
                + "\"user\":{\"id\":\"123\",\"uniqueId\":\"kitty\",\"nickname\":\"Kitty 🐱\",\"secUid\":\"MS4w\",\"signature\":\"hi\","
                + "\"avatarMedium\":\"https://p16.tiktokcdn.com/a.jpeg\",\"verified\":true,\"privateAccount\":false,\"roomId\":\"7400\",\"relation\":1},"
                + "\"stats\":{\"followerCount\":12000,\"followingCount\":30,\"heartCount\":5000000,\"videoCount\":42},"
                + "\"statsV2\":{\"followerCount\":\"12345\"}}}}}");
        TikTokWeb.User u = TikTokWeb.parseUserInfo(TikTokWeb.userInfoFromPage(page));
        assertNotNull(u);
        assertEquals("kitty", u.user);
        assertEquals("123", u.id);
        assertEquals("MS4w", u.secUid);
        assertEquals(12345, u.followers);          // statsV2 (a string) wins over stats
        assertEquals(30, u.following);
        assertEquals(5000000, u.likes);
        assertEquals(42, u.videos);
        assertTrue(u.verified);
        assertTrue(u.live());
        assertEquals(1, u.relation);
        assertEquals("https://p16.tiktokcdn.com/a.jpeg", u.avatar);
        TikTokWeb.User back = TikTokWeb.User.fromJson(u.toJson());
        assertEquals("kitty", back.user);
        assertEquals(12345, back.followers);
        assertTrue(back.live());
    }

    @Test public void notLiveWhenRoomIdIsEmptyOrZero() throws Exception {
        TikTokWeb.User u = TikTokWeb.parseUserInfo(new JSONObject("{\"user\":{\"uniqueId\":\"a\",\"roomId\":\"\"},\"stats\":{}}"));
        assertFalse(u.live());
        u = TikTokWeb.parseUserInfo(new JSONObject("{\"user\":{\"uniqueId\":\"a\",\"roomId\":\"0\"}}"));
        assertFalse(u.live());
        assertEquals(-1, u.followers);
        assertNull(TikTokWeb.parseUserInfo(new JSONObject("{\"stats\":{}}")));
    }

    @Test public void userSearchEntriesAreRead() throws Exception {
        JSONObject a = new JSONObject("{\"status_code\":0,\"cursor\":10,\"has_more\":1,\"rid\":\"R1\",\"user_list\":["
                + "{\"user_info\":{\"uid\":\"9\",\"unique_id\":\"cat.cam\",\"nickname\":\"Cat Cam\",\"sec_uid\":\"S9\","
                + "\"avatar_thumb\":{\"url_list\":[\"https://p16.tiktokcdn.com/t.webp\"]},\"follower_count\":800,"
                + "\"custom_verify\":\"\",\"room_id\":7412345678901234567,\"follow_status\":0}},"
                + "{\"user_info\":{\"unique_id\":\"\"}},"
                + "{\"user_info\":{\"unique_id\":\"dog\",\"room_id\":0,\"verification_type\":1}}]}");
        List<TikTokWeb.User> l = TikTokWeb.parseUserSearch(a);
        assertEquals(2, l.size());                 // the one without a name is skipped
        assertEquals("cat.cam", l.get(0).user);
        assertTrue(l.get(0).live());
        assertEquals("7412345678901234567", l.get(0).roomId);
        assertEquals("https://p16.tiktokcdn.com/t.webp", l.get(0).avatar);
        assertEquals(0, l.get(0).relation);
        assertFalse(l.get(1).live());
        assertTrue(l.get(1).verified);
    }

    @Test public void postsAreReadVideosAndPhotos() throws Exception {
        JSONObject a = new JSONObject("{\"statusCode\":0,\"cursor\":\"1700\",\"hasMore\":true,\"itemList\":["
                + "{\"id\":\"111\",\"desc\":\"hello\",\"createTime\":1700000000,\"isPinnedItem\":true,"
                + "\"video\":{\"cover\":\"https://p16.tiktokcdn.com/c.jpg\",\"playAddr\":\"https://v16-webapp.tiktok.com/v.mp4\","
                + "\"downloadAddr\":\"https://v16-webapp.tiktok.com/d.mp4\",\"duration\":15,\"width\":576,\"height\":1024},"
                + "\"stats\":{\"playCount\":5000,\"diggCount\":10},\"statsV2\":{\"playCount\":\"5001\"}},"
                + "{\"id\":\"222\",\"desc\":\"pics\",\"video\":{\"cover\":\"\",\"playAddr\":\"\",\"bitrateInfo\":[]},"
                + "\"imagePost\":{\"images\":[{\"imageURL\":{\"urlList\":[\"https://p16.tiktokcdn.com/i1.jpeg\"]}},"
                + "{\"imageURL\":{\"urlList\":[\"https://p16.tiktokcdn.com/i2.jpeg\"]}}],"
                + "\"cover\":{\"imageURL\":{\"urlList\":[\"https://p16.tiktokcdn.com/ic.jpeg\"]}}}},"
                + "{\"desc\":\"no id\"},"
                + "{\"id\":\"333\",\"video\":{\"bitrateInfo\":[{\"PlayAddr\":{\"UrlList\":[\"https://v19.tiktokcdn.com/b.mp4\"]}}]}}]}");
        List<TikTokWeb.Post> l = TikTokWeb.parseItemList(a);
        assertEquals(3, l.size());
        TikTokWeb.Post v = l.get(0);
        assertEquals("111", v.id);
        assertTrue(v.pinned);
        assertFalse(v.photo());
        assertEquals(5001, v.plays);
        assertEquals("https://v16-webapp.tiktok.com/v.mp4", v.play);
        assertEquals(15, v.duration);
        TikTokWeb.Post p = l.get(1);
        assertTrue(p.photo());
        assertEquals(2, p.images.size());
        assertEquals("https://p16.tiktokcdn.com/ic.jpeg", p.cover);
        assertEquals("https://v19.tiktokcdn.com/b.mp4", l.get(2).play);
        // The tablet's form carries no video address, but says there is one.
        JSONObject t = v.toJson();
        assertFalse(t.toString().contains("v.mp4"));
        TikTokWeb.Post tv = TikTokWeb.Post.fromJson(t);
        assertTrue(tv.hasVideo);
        assertEquals("hello", tv.desc);
        TikTokWeb.Post tp = TikTokWeb.Post.fromJson(p.toJson());
        assertEquals(2, tp.images.size());
        assertFalse(tp.hasVideo);
    }

    @Test public void firstUrlReadsEveryShape() throws Exception {
        assertEquals("https://a", TikTokWeb.firstUrl("https://a"));
        assertEquals("", TikTokWeb.firstUrl("not a url"));
        assertEquals("https://b", TikTokWeb.firstUrl(new JSONObject("{\"url_list\":[\"\",\"https://b\"]}")));
        assertEquals("https://c", TikTokWeb.firstUrl(new JSONObject("{\"imageURL\":{\"urlList\":[\"https://c\"]}}")));
        assertEquals("", TikTokWeb.firstUrl(null));
        assertEquals("", TikTokWeb.firstUrl(JSONObject.NULL));
    }

    // ---------------------------------------------------------------- requests

    @Test public void commonParamsComeFromThePagesOwnRequest() {
        Map<String, String> c = TikTokWeb.commonParams("https://www.tiktok.com/api/recommend/item_list/?aid=1988&device_id=77"
                + "&count=30&X-Bogus=XX&msToken=TT&screen_width=1280&secUid=abc&_signature=s#frag", "UA", "Europe/Paris");
        assertEquals("1988", c.get("aid"));
        assertEquals("77", c.get("device_id"));
        assertEquals("1280", c.get("screen_width"));
        assertFalse(c.containsKey("count"));       // the request's own subject is left out
        assertFalse(c.containsKey("secUid"));
        assertFalse(c.containsKey("X-Bogus"));      // signatures are made fresh by the page
        assertFalse(c.containsKey("msToken"));
        assertFalse(c.containsKey("_signature"));
        Map<String, String> d = TikTokWeb.commonParams("", "Mozilla/5.0 (X)", "Europe/Paris");
        assertEquals("1988", d.get("aid"));
        assertEquals("tiktok_web", d.get("app_name"));
        assertEquals("Europe%2FParis", d.get("tz_name"));
    }

    @Test public void requestAddressesAreBuiltCleanly() {
        Map<String, String> c = TikTokWeb.commonParams("https://www.tiktok.com/api/x/?aid=1988&device_id=5", "", "");
        String items = TikTokWeb.itemListUrl(c, "MS4w+/=", "");
        assertTrue(items, items.startsWith("https://www.tiktok.com/api/post/item_list/?aid=1988&device_id=5&secUid=MS4w%2B%2F%3D"));
        assertTrue(items, items.contains("&cursor=0"));
        assertFalse(items, items.contains("&&") || items.contains("?&"));
        String chat = TikTokWeb.chatUrl("", c, "7400", "hi there & you", 5);
        assertTrue(chat, chat.startsWith("https://webcast.tiktok.com/webcast/room/chat/?aid=1988"));
        assertTrue(chat, chat.contains("room_id=7400"));
        assertTrue(chat, chat.contains("content=hi%20there%20%26%20you"));
        String f = TikTokWeb.followUrl(c, "9", "S", true);
        assertTrue(f, f.contains("action_type=1") && f.contains("user_id=9") && f.contains("sec_user_id=S"));
        assertTrue(TikTokWeb.followUrl(c, "9", "S", false).contains("action_type=0"));
        String us = TikTokWeb.userSearchUrl(c, "cats", "10", "R1");
        assertTrue(us, us.contains("keyword=cats") && us.contains("cursor=10") && us.contains("search_id=R1"));
        assertFalse(TikTokWeb.userSearchUrl(c, "cats", "0", "").contains("search_id"));
    }

    @Test public void queryParamsAreReadFromAddresses() {
        assertEquals("MS4w+x", TikTokBridge.queryParam("https://www.tiktok.com/api/post/item_list/?aid=1&secUid=MS4w%2Bx&count=3", "secUid"));
        assertEquals("", TikTokBridge.queryParam("https://x/?a=1", "secUid"));
        assertEquals("cat cam", TikTokBridge.queryParam("?keyword=cat%20cam", "keyword"));
    }

    // ---------------------------------------------------------------- chat send results (never twice)

    @Test public void chatAnswersAreReadPrecisely() {
        assertEquals("sent", TikTokWeb.chatResult(200, "{\"status_code\":0,\"data\":{}}"));
        assertEquals("not-signed-in", TikTokWeb.chatResult(200, "{\"status_code\":20003}"));
        assertEquals("rejected:4003076:You are sending too fast", TikTokWeb.chatResult(200,
                "{\"status_code\":4003076,\"data\":{\"prompts\":\"You are sending too fast\"}}"));
        assertEquals("rejected:30001", TikTokWeb.chatResult(200, "{\"status_code\":30001}"));
        assertEquals("rejected:5:a b", TikTokWeb.chatResult(200, "{\"status_code\":5,\"data\":{\"message\":\"a:b\"}}"));
        assertEquals("empty", TikTokWeb.chatResult(200, ""));
        assertEquals("bad-answer", TikTokWeb.chatResult(200, "<html>"));
        assertEquals("http:403", TikTokWeb.chatResult(403, "denied"));
        assertEquals("unknown", TikTokWeb.chatResult(0, ""));
        assertEquals("unknown", TikTokWeb.chatResult(-1, "err"));
    }

    /** Round 24 turned the order round (the page's box first): what may be followed by the phone's own request. */
    @Test public void onlyABoxThatSentNothingMayBeFollowedByThePhonesOwnRequest() {
        assertTrue(TikTokWeb.boxSentNothing(null));               // the box was not tried
        assertTrue(TikTokWeb.boxSentNothing("typed"));            // every way tried, the words still stand there
        assertTrue(TikTokWeb.boxSentNothing("no-box"));
        assertTrue(TikTokWeb.boxSentNothing("box-off"));
        assertTrue(TikTokWeb.boxSentNothing("box-off:Log in to comment"));
        for (String r : new String[]{"sent", "went", "no-word", "unknown", "rejected:4003076:x", "not-signed-in", "typed:Too fast",
                "unknown-page", "page-moved", "check", "check-after", "slow", "http:403"}) assertFalse(r, TikTokWeb.boxSentNothing(r));
    }

    @Test public void chatWordsSayWhy() {
        assertTrue(HelperService.sayWords("rejected:4003076:slow down").contains("“slow down”"));
        assertTrue(HelperService.sayWords("rejected:4003076:slow down").contains("4003076"));
        assertTrue(HelperService.sayWords("typed:You are muted").contains("You are muted"));
        assertTrue(HelperService.sayWords("http:403").contains("403"));
        assertTrue(HelperService.sayWords("unknown").contains("may or may not"));
        assertEquals("Sent.", HelperService.sayWords("sent"));
        for (String r : new String[]{"empty", "bad-answer", "no-box", "not-signed-in", "typed", "unknown-page", "zzz"}) {
            assertFalse(r, HelperService.sayWords(r).isEmpty());
        }
    }

    // ---------------------------------------------------------------- follow

    @Test public void followAnswersAndButtons() {
        assertEquals("following", TikTokWeb.followResult(200, "{\"status_code\":0,\"follow_status\":1}", true));
        assertEquals("following", TikTokWeb.followResult(200, "{\"status_code\":0,\"follow_status\":2}", true));
        assertEquals("requested", TikTokWeb.followResult(200, "{\"status_code\":0,\"follow_status\":4}", true));
        assertEquals("not-following", TikTokWeb.followResult(200, "{\"status_code\":0,\"follow_status\":0}", false));
        assertEquals("not-following", TikTokWeb.followResult(200, "{\"status_code\":0}", false));
        assertEquals("not-signed-in", TikTokWeb.followResult(200, "{\"status_code\":8}", true));
        assertEquals("rejected:10101:busy", TikTokWeb.followResult(200, "{\"status_code\":10101,\"status_msg\":\"busy\"}", true));
        assertEquals("empty", TikTokWeb.followResult(200, " ", true));
        assertEquals("unknown", TikTokWeb.followResult(0, null, true));
        assertEquals(0, TikTokWeb.buttonFollowState("Follow"));
        assertEquals(0, TikTokWeb.buttonFollowState(" Follow back "));
        assertEquals(1, TikTokWeb.buttonFollowState("Following"));
        assertEquals(1, TikTokWeb.buttonFollowState("Friends"));
        assertEquals(1, TikTokWeb.buttonFollowState("Requested"));
        assertEquals(-1, TikTokWeb.buttonFollowState(""));
        assertEquals(-1, TikTokWeb.buttonFollowState("Share"));
        assertTrue(HelperService.followWords("following", true, "a").startsWith("Following @a"));
        assertTrue(HelperService.followWords("rejected:9:limit", true, "a").contains("“limit”"));
        assertTrue(HelperService.followWords("already", false, "a").contains("don't follow"));
        assertFalse(HelperService.followWords("weird", true, "a").isEmpty());
    }

    // ---------------------------------------------------------------- Following, media, pacing, locks

    @Test public void followingSourcesAndRooms() throws Exception {
        assertTrue(TikTokWeb.isFollowingSource("https://webcast.tiktok.com/webcast/feed/?req_from=pc_web_following"));
        assertFalse(TikTokWeb.isFollowingSource("https://webcast.tiktok.com/webcast/feed/?channel_id=86"));
        assertFalse(TikTokWeb.isFollowingSource(null));
        Room r = Room.parseAny(new JSONObject("{\"id_str\":\"1\",\"status\":2,\"owner\":{\"display_id\":\"a\","
                + "\"follow_info\":{\"follow_status\":1}},\"stream_url\":{}}"));
        assertEquals(1, r.follow);
        assertEquals(1, Room.fromJson(r.toJson()).follow);
        Room old = new Room();
        old.follow = 2;
        Room fresh = new Room();
        assertEquals(2, TikTokBridge.merge(old, fresh).follow);
        assertTrue(Topics.known(Topics.FOLLOWING));
        assertEquals("Following", Topics.label(Topics.FOLLOWING));
        assertTrue(Topics.sources(Topics.FOLLOWING).isEmpty());
    }

    @Test public void mediaRelayFetchesOnlyTikToksOwnFiles() {
        assertTrue(TikTokWeb.mediaHostAllowed("https://v16-webapp-prime.tiktok.com/video/tos/x.mp4?a=1"));
        assertTrue(TikTokWeb.mediaHostAllowed("https://p16-sign-va.tiktokcdn.com/obj/x.jpeg"));
        assertTrue(TikTokWeb.mediaHostAllowed("https://p19-common-sign.tiktokcdn-us.com/x.webp"));
        assertFalse(TikTokWeb.mediaHostAllowed("http://v16-webapp.tiktok.com/x.mp4"));     // https only
        assertFalse(TikTokWeb.mediaHostAllowed("https://eviltiktok.com/x"));
        assertFalse(TikTokWeb.mediaHostAllowed("https://tiktok.com.evil.net/x"));
        assertFalse(TikTokWeb.mediaHostAllowed("https://192.168.43.1/x"));
        assertFalse(TikTokWeb.mediaHostAllowed("not a url"));
        assertTrue(Pairing.needsKey("/media"));
        assertTrue(Pairing.needsKey("/follow"));
        assertTrue(Pairing.needsLock("/follow"));
        assertFalse(Pairing.needsLock("/media"));
        assertTrue(Pairing.needsKey("/profile"));          // round 12 F13: owner-session reads need the key too
        for (String p : new String[]{"/profile", "/videos", "/users", "/follow", "/following", "/media"}) assertTrue(p, HelperService.isWork(p));
    }

    @Test public void rangesAreRead() {
        long[] r = TikTokWeb.parseRange("bytes=100-");
        assertEquals(100, r[0]);
        assertEquals(-1, r[1]);
        r = TikTokWeb.parseRange("Bytes=0-499");
        assertEquals(499, r[1]);
        assertNull(TikTokWeb.parseRange("bytes=-500"));
        assertNull(TikTokWeb.parseRange("bytes=5-1"));
        assertNull(TikTokWeb.parseRange("bytes=0-1,5-9"));
        assertNull(TikTokWeb.parseRange("items=0-1"));
        assertNull(TikTokWeb.parseRange(null));
    }

    @Test public void harvestSlowsDownWhenTikTokHasNothingNew() {
        assertEquals(4000, HelperService.harvestGap(0));
        assertEquals(8000, HelperService.harvestGap(1));
        assertEquals(16000, HelperService.harvestGap(2));
        assertEquals(30000, HelperService.harvestGap(3));
        assertEquals(30000, HelperService.harvestGap(20));
    }

    @Test public void profileLinesReadPlainly() {
        assertEquals("1.2M", TikTokWeb.shortCount(1_200_000));
        assertEquals("?", TikTokWeb.shortCount(-1));
        TikTokWeb.User u = new TikTokWeb.User();
        u.user = "kitty";
        u.followers = 12_000;
        u.likes = 5_000_000;
        assertEquals("12K followers · 5.0M likes", ProfileView.countsLine(u));
        assertEquals("@kitty · 12K followers", ProfileView.accountLine(u));
        u.roomId = "7400";
        assertEquals("@kitty · 12K followers · ● LIVE", ProfileView.accountLine(u));
        assertEquals("", ProfileView.relationText(0));
        assertTrue(ProfileView.relationText(2).contains("each other"));
        TikTokWeb.Post p = new TikTokWeb.Post();
        p.plays = 1500;
        assertEquals("▶ 1.5K", ProfileView.cellText(p));
        p.images.add("https://x");
        assertEquals("📷 1", ProfileView.cellText(p));
    }
}
