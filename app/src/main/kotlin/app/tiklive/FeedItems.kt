package app.tiklive

/** One recommended live as the in-app browser (BrowseActivity) saw it on TikTok's own page (a snapshot: it may have ended since). */
data class FeedItem(val user: String, val title: String, val viewers: Int)

/** Pure Kotlin, unit-tested. The browser hand-over is untrusted input: every name goes through [TikTokLinks], every text is bounded. */
object FeedItems {
    const val MAX = 60
    private const val MAX_TITLE = 100

    fun from(users: Array<String>?, titles: Array<String>?, viewers: IntArray?): List<FeedItem> {
        if (users == null) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<FeedItem>()
        for (i in users.indices) {
            if (out.size >= MAX) break
            val name = TikTokLinks.usernameFrom(users[i]) ?: continue
            if (!seen.add(name.lowercase())) continue
            out += FeedItem(name, clean(titles?.getOrNull(i).orEmpty()), (viewers?.getOrNull(i) ?: 0).coerceAtLeast(0))
        }
        return out
    }

    fun encode(list: List<FeedItem>): String = list.joinToString("\n") { "${it.user}\t${it.viewers}\t${it.title}" }

    fun decode(s: String?): List<FeedItem> = s.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('\t', limit = 3)
        if (p.size < 2) return@mapNotNull null
        val name = TikTokLinks.usernameFrom(p[0]) ?: return@mapNotNull null
        FeedItem(name, clean(p.getOrNull(2).orEmpty()), p[1].toIntOrNull()?.coerceAtLeast(0) ?: 0)
    }.take(MAX).toList()

    private fun clean(s: String) = s.replace(Regex("[\\t\\r\\n]+"), " ").trim().take(MAX_TITLE)
}
