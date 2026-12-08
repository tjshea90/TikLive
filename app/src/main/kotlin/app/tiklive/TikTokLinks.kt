package app.tiklive

/**
 * Pure Kotlin (no Android types): unit-tested on the JVM in TikTokLinksTest.
 * Turns whatever the user shares or types into a TikTok username, and builds the one page the app reads per creator.
 */
object TikTokLinks {
    private val USERNAME = Regex("^[A-Za-z0-9._]{1,64}$")
    private val AT_USER = Regex("""tiktok\.com/@([A-Za-z0-9._]{1,64})""", RegexOption.IGNORE_CASE)

    /** "@name", "name", "https://www.tiktok.com/@name/live?x=y", or share text that contains such a link -> "name". */
    fun usernameFrom(input: String): String? {
        val s = input.trim()
        AT_USER.find(s)?.let { return it.groupValues[1] }
        val bare = s.removePrefix("@")
        return if (USERNAME.matches(bare)) bare else null
    }

    /** The live page: its HTML carries SIGI_STATE with room status, title, viewers and stream URLs (see the tiktok-live-source skill). */
    fun livePageUrl(username: String): String = "https://www.tiktok.com/@$username/live"
}
