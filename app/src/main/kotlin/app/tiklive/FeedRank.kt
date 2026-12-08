package app.tiklive

/** A creator as the lists see it. [live] false = offline, unknown or not checked yet. */
data class Candidate(val name: String, val nickname: String = "", val title: String = "", val viewers: Int = 0, val live: Boolean = false)

object FeedRank {
    /** Live first; among live ones best taste score first, then most viewers; the rest keep their order. Stable. */
    fun rank(list: List<Candidate>, taste: Taste): List<Candidate> {
        val scored = list.map { it to (if (it.live) taste.score(it.name, it.nickname + " " + it.title) else 0f) }
        return scored.sortedWith(
            compareByDescending<Pair<Candidate, Float>> { it.first.live }.thenByDescending { it.second }.thenByDescending { it.first.viewers },
        ).map { it.first }
    }

    /** Local keyword search over what the app already knows (name, nickname, title): every word must appear. */
    fun search(query: String, list: List<Candidate>): List<Candidate> {
        val words = query.lowercase().split(Regex("\\s+")).map { it.removePrefix("@") }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return list.filter { c ->
            val hay = (c.name + " " + c.nickname + " " + c.title).lowercase()
            words.all { it in hay }
        }
    }
}
