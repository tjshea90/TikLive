package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityTest {
    private fun s(key: String, w: Int, h: Int, br: Int) = Stream(key, "https://x/$key.flv", "", "h264", w, h, br)
    private val set = listOf(
        s("ld", 640, 360, 600_000), s("sd", 960, 540, 800_000), s("hd", 960, 540, 1_200_000),
        s("uhd", 1280, 720, 1_800_000), s("origin", 1080, 1920, 8_336_000),
        Stream("ao", "https://x/ao.flv", "", "h264", 0, 0, 0),
    )

    @Test fun tabletLandscapeStreamNeedsOnlyItsWidth() = assertEquals("ld", Quality.pick(set, 600, 973)?.key)
    @Test fun tabletPortraitStreams() {
        val p = listOf(s("ld", 360, 640, 600_000), s("sd", 540, 960, 800_000), s("hd", 720, 1280, 1_800_000), s("origin", 1080, 1920, 8_000_000))
        assertEquals("sd", Quality.pick(p, 600, 973)?.key)
        assertEquals("sd", Quality.pick(p, 1080, 2400)?.key)   // nothing big enough: largest under 1.5 Mb/s (hd is 1.8)
    }
    @Test fun smallViewGetsLowest() = assertEquals("ld", Quality.pick(set, 640, 360)?.key)
    @Test fun bigViewNeverGetsOriginWhenOthersExist() = assertEquals("hd", Quality.pick(set, 2000, 1200)?.key)   // nothing big enough: largest under 1.5 Mb/s
    @Test fun onlyOriginAndAudioPlaysOrigin() = assertEquals("origin", Quality.pick(set.filter { it.key == "origin" || it.key == "ao" }, 600, 973)?.key)
    @Test fun audioOnlyNeverPickedAsVideo() = assertNull(Quality.pick(set.filter { it.audioOnly }, 600, 973))
    @Test fun audioOnlyHelper() = assertEquals("ao", Quality.audioOnly(set)?.key)
    @Test fun unknownViewSizeUsesBitrate() = assertEquals("sd", Quality.pick(set, 0, 0)?.key)
    @Test fun noStreams() = assertNull(Quality.pick(emptyList(), 600, 973))
}
