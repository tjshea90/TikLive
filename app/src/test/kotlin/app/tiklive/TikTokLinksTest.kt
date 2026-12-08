package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TikTokLinksTest {
    @Test fun bareName() = assertEquals("weathernewslive", TikTokLinks.usernameFrom("weathernewslive"))
    @Test fun atName() = assertEquals("some.user_1", TikTokLinks.usernameFrom("  @some.user_1 "))
    @Test fun liveLink() = assertEquals("abc", TikTokLinks.usernameFrom("https://www.tiktok.com/@abc/live?enter_from=share"))
    @Test fun shareText() = assertEquals("abc", TikTokLinks.usernameFrom("Watch abc LIVE! https://www.tiktok.com/@abc/live"))
    @Test fun mobileHost() = assertEquals("abc", TikTokLinks.usernameFrom("https://m.TikTok.com/@abc/live"))
    @Test fun rejectsJunk() = assertNull(TikTokLinks.usernameFrom("hello world"))
    @Test fun rejectsEmpty() = assertNull(TikTokLinks.usernameFrom("   "))
    @Test fun pageUrl() = assertEquals("https://www.tiktok.com/@abc/live", TikTokLinks.livePageUrl("abc"))
}
