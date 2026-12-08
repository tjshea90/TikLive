package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteTest {
    @Test fun unknownIsZero() = assertEquals(0f, Taste().score("anyone", "random title"), 0f)

    @Test fun likeRaisesCreatorAndWords() {
        val t = Taste(); t.like("chef_ann", "Cooking pasta tonight")
        assertTrue(t.score("chef_ann", "") > 0.9f)
        assertTrue(t.score("someone_else", "pasta recipes") > 0f)     // learned the word, not only the creator
        assertEquals(0f, t.score("someone_else", "gaming marathon"), 0f)
    }

    @Test fun dislikeLowersAndOutweighsOneLike() {
        val t = Taste(); t.like("a", "minecraft build"); t.dislike("b", "minecraft rage")
        assertTrue(t.score("b", "minecraft rage") < t.score("a", "minecraft build"))
    }

    @Test fun tasteCanChange() {
        val t = Taste(); repeat(3) { t.like("a", "chess") }
        repeat(8) { t.dislike("a", "chess") }
        assertTrue(t.score("a", "chess") < 0f)
    }

    @Test fun tokensSkipStopwordsNumbersAndShortWords() =
        assertEquals(setOf("cooking", "pasta"), Taste.tokens("LIVE: Cooking, pasta! 2026 is on #the"))

    @Test fun cjkUsesCharacterPairs() = assertEquals(setOf("ウェ", "ェザ", "ザー"), Taste.tokens("ウェザー"))

    @Test fun roundTripKeepsScores() {
        val t = Taste(); t.like("a", "cooking pasta"); t.dislike("b", "gaming")
        val u = Taste.decode(t.encode())
        assertEquals(t.score("a", "cooking"), u.score("a", "cooking"), 0.0001f)
        assertEquals(t.score("b", "gaming"), u.score("b", "gaming"), 0.0001f)
    }

    @Test fun decodeIgnoresGarbage() = assertTrue(Taste.decode("nonsense\nc\tx\tnotanumber\nx\ty\t1").isEmpty)

    @Test fun staysBounded() {
        val t = Taste()
        for (i in 0 until 400) t.like("user$i", "word${i}a word${i}b word${i}c")
        val lines = t.encode().lines().filter { it.isNotEmpty() }
        assertTrue(lines.count { it.startsWith("t") } <= Taste.MAX_TERMS)
        assertTrue(lines.count { it.startsWith("c") } <= Taste.MAX_CREATORS)
    }

    @Test fun resetClears() { val t = Taste(); t.like("a", "pasta"); t.reset(); assertTrue(t.isEmpty) }
}
