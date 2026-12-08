package app.tiklive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomQueueTest {
    @Test fun stepsAndWraps() {
        val q = RoomQueue(listOf("a", "b", "c"))
        assertEquals("b", q.step(1)); assertEquals("c", q.step(1)); assertEquals("a", q.step(1))
        assertEquals("c", q.step(-1))
    }
    @Test fun startAtIsCaseInsensitive() = assertEquals("B", RoomQueue(listOf("a", "B", "c"), "b").current)
    @Test fun peekDoesNotMove() {
        val q = RoomQueue(listOf("a", "b"))
        assertEquals("b", q.peek(1)); assertEquals("a", q.current)
    }
    @Test fun singleHasNowhereToGo() {
        val q = RoomQueue(listOf("a"))
        assertNull(q.step(1)); assertNull(q.peek(1)); assertEquals("", q.position)
    }
    @Test fun dedupesIgnoringCase() = assertEquals(2, RoomQueue(listOf("a", "A", "b")).size)
    @Test fun openInsertsAfterCurrentAndMakesCurrent() {
        val q = RoomQueue(listOf("a", "b"))
        q.open("z"); assertEquals("z", q.current); assertEquals("b", q.step(1)); assertEquals("a", q.step(1))
        q.open("B"); assertEquals("b", q.current.also { assertEquals("b", it) })
    }
    @Test fun openOnEmpty() { val q = RoomQueue(emptyList()); q.open("a"); assertEquals("a", q.current) }
    @Test fun position() = assertEquals("2/3", RoomQueue(listOf("a", "b", "c"), "b").position)
}
