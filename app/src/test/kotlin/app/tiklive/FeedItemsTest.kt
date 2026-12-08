package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedItemsTest {
    @Test fun validatesDedupesAndCleans() {
        val l = FeedItems.from(arrayOf("chef_ann", "bad name!", "CHEF_ANN", "https://www.tiktok.com/@zed/live", "a/b"),
            arrayOf("Cooking\tpasta\n", "x", "dup", "Hi", "evil"), intArrayOf(10, 20, 30, -5, 1))
        assertEquals(listOf("chef_ann", "zed"), l.map { it.user })
        assertEquals("Cooking pasta", l[0].title)
        assertEquals(0, l[1].viewers)          // negative -> 0
    }
    @Test fun missingArraysAreFine() {
        assertEquals(emptyList<FeedItem>(), FeedItems.from(null, null, null))
        assertEquals(listOf(FeedItem("a", "", 0)), FeedItems.from(arrayOf("a"), null, null))
    }
    @Test fun capsCount() = assertEquals(FeedItems.MAX, FeedItems.from(Array(200) { "u$it" }, null, null).size)
    @Test fun longTitlesAreCut() = assertEquals(100, FeedItems.from(arrayOf("a"), arrayOf("x".repeat(500)), null)[0].title.length)
    @Test fun roundTrip() {
        val l = listOf(FeedItem("a", "Hello world", 12), FeedItem("b.c", "", 0))
        assertEquals(l, FeedItems.decode(FeedItems.encode(l)))
    }
    @Test fun decodeSkipsGarbage() = assertTrue(FeedItems.decode("nonsense\n\t\t\nbad name\t1\tx").isEmpty())
}
