package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentsFormatTest {
    @Test fun pushPutsNewestFirstAndDedupes() = assertEquals(listOf("C", "a", "b"), Recents.push(listOf("a", "b", "c"), "C"))
    @Test fun pushCaps() = assertEquals(10, Recents.push((1..10).map { "u$it" }, "new").size)
    @Test fun roundTrip() = assertEquals(listOf("a", "b"), Recents.decode(Recents.encode(listOf("a", "b"))))
    @Test fun decodeNullAndBlank() { assertEquals(emptyList<String>(), Recents.decode(null)); assertEquals(listOf("a"), Recents.decode("\n a \n\n")) }
    @Test fun remove() = assertEquals(listOf("b"), Recents.remove(listOf("a", "b"), "A"))

    @Test fun counts() {
        assertEquals("0", Format.count(0)); assertEquals("999", Format.count(999)); assertEquals("1.2K", Format.count(1234))
        assertEquals("1K", Format.count(1000)); assertEquals("12K", Format.count(12_345)); assertEquals("1.3M", Format.count(1_250_000))
    }
}

class FavoritesTest {
    @Test fun toggleAddsThenRemoves() {
        val a = Favorites.toggle(emptyList(), "x"); assertEquals(listOf("x"), a)
        assertEquals(emptyList<String>(), Favorites.toggle(a, "X"))
    }
    @Test fun capsAt50() = assertEquals(50, (1..60).fold(emptyList<String>()) { l, i -> Favorites.toggle(l, "u$i") }.size)
    @Test fun decodeAllows50() = assertEquals(50, Favorites.decode((1..60).joinToString("\n") { "u$it" }).size)
}
