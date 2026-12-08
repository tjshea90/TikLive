package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePageTest {
    private fun fixture(name: String) = javaClass.getResource("/$name")!!.readText()
    private fun live() = fixture("live_page_live.html")

    @Test fun liveRoomParses() {
        val r = LivePage.parse(live()) as LiveResult.Live
        assertEquals("demo_creator", r.info.username)
        assertEquals("Demo Creator", r.info.nickname)
        assertEquals("7000000000000000001", r.info.roomId)
        assertEquals("Demo live: cooking", r.info.title)
        assertEquals(1234, r.info.viewers)
        assertEquals(1796343911L, r.info.startTime)
    }

    @Test fun streamDataIsParsedFromStringInString() {
        val s = (LivePage.parse(live()) as LiveResult.Live).info.streams.associateBy { it.key }
        val hd = s.getValue("hd")
        assertEquals(960, hd.width); assertEquals(540, hd.height); assertEquals(1_200_000, hd.bitrate)
        assertTrue(hd.flvUrl.startsWith("https://pull-flv.example.invalid/")); assertTrue(hd.hlsUrl.endsWith("sign=x"))
        assertEquals("", s.getValue("ao").hlsUrl)
        assertEquals(1920, s.getValue("origin").height)
    }

    @Test fun nonH264VideoIsDropped() {
        val keys = (LivePage.parse(live()) as LiveResult.Live).info.streams.map { it.key }
        assertFalse("x265" in keys)
        assertTrue("ao" in keys)
    }

    @Test fun missingAudioOnlyIsFine() {
        // "ao" is only a key inside the stream_data string: rename it there and the room still plays, just without audio-only
        val r = LivePage.parse(live().replace("\\\"ao\\\"", "\\\"zz\\\"")) as LiveResult.Live
        assertFalse(r.info.streams.any { it.audioOnly })
        assertTrue(r.info.streams.any { it.key == "hd" })
    }

    @Test fun offlinePageWithStaleStreamsIsOffline() {
        val r = LivePage.parse(fixture("live_page_offline.html")) as LiveResult.Offline
        assertEquals("demo_creator", r.info.username)
        assertTrue(r.info.streams.isEmpty())
    }

    @Test fun needLoginRoom() {
        val r = LivePage.parse(live().replace("\"needLogin\": false", "\"needLogin\": true"))
        assertTrue(r is LiveResult.NeedsLogin)
    }

    @Test fun ageGateRoom() {
        assertTrue(LivePage.parse(live().replace("\"isAgeGateRoom\": false", "\"isAgeGateRoom\": true")) is LiveResult.NeedsLogin)
    }

    @Test fun subscriberOnlyRoom() {
        assertTrue(LivePage.parse(live().replace("\"liveSubOnly\": 0", "\"liveSubOnly\": 1")) is LiveResult.NeedsLogin)
    }

    @Test fun wafChallengePage() = assertEquals(LiveResult.Blocked, LivePage.parse(fixture("live_page_waf.html")))

    @Test fun unknownCreator() = assertEquals(LiveResult.NotFound, LivePage.parse(fixture("live_page_notfound.html")))

    @Test fun garbage() {
        assertEquals(LiveResult.FormatChanged, LivePage.parse(""))
        assertEquals(LiveResult.FormatChanged, LivePage.parse("<html>hello</html>"))
        assertEquals(LiveResult.FormatChanged, LivePage.parse("<script id=\"SIGI_STATE\" type=\"application/json\">{not json</script>"))
        assertEquals(LiveResult.FormatChanged, LivePage.parse("<script id=\"SIGI_STATE\" type=\"application/json\">{\"x\":1}</script>"))
        assertEquals(LiveResult.FormatChanged, LivePage.parse("<script id=\"SIGI_STATE\" type=\"application/json\">{\"LiveRoom\":"))
    }

    @Test fun liveWithoutStreamsIsFormatChanged() {
        val html = live().replace("\"stream_data\"", "\"stream_data_moved\"")
        assertEquals(LiveResult.FormatChanged, LivePage.parse(html))
    }

    @Test fun jsonNullTitleIsEmpty() {
        val r = LivePage.parse(live().replace("\"title\": \"Demo live: cooking\"", "\"title\": null")) as LiveResult.Live
        assertEquals("", r.info.title)
    }
}
