package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Test

class FeedRankTest {
    private fun c(n: String, live: Boolean, v: Int = 0, title: String = "") = Candidate(n, n, title, v, live)

    @Test fun liveFirstThenViewers() {
        val r = FeedRank.rank(listOf(c("off1", false), c("small", true, 10), c("big", true, 500), c("off2", false)), Taste())
        assertEquals(listOf("big", "small", "off1", "off2"), r.map { it.name })
    }

    @Test fun tasteBeatsViewers() {
        val t = Taste(); t.like("niche", "chess puzzles")
        val r = FeedRank.rank(listOf(c("huge", true, 9000, "dance party"), c("niche", true, 5, "chess puzzles")), t)
        assertEquals("niche", r.first().name)
    }

    @Test fun dislikedGoesDownAmongLive() {
        val t = Taste(); t.dislike("noisy", "screaming")
        val r = FeedRank.rank(listOf(c("noisy", true, 9000, "screaming"), c("calm", true, 3, "lofi")), t)
        assertEquals("calm", r.first().name)
    }

    @Test fun searchNeedsEveryWordAcrossNameNicknameTitle() {
        val l = listOf(Candidate("chef_ann", "Ann", "Pasta night", 10, true), Candidate("gamer1", "G1", "Chess blitz", 5, true))
        assertEquals(listOf("chef_ann"), FeedRank.search("ann pasta", l).map { it.name })
        assertEquals(listOf("gamer1"), FeedRank.search("@GAMER1", l).map { it.name })
        assertEquals(emptyList<Candidate>(), FeedRank.search("pasta chess", l))
        assertEquals(emptyList<Candidate>(), FeedRank.search("  ", l))
    }
}
