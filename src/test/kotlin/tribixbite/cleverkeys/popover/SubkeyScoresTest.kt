package tribixbite.cleverkeys.popover

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage

class SubkeyScoresTest {
    @Test fun scoresPersistAndNewSelectionsCanOvertakeAnOldFavorite() {
        val storage = InMemoryLearnedStorage()
        val first = SubkeyScores(storage)
        repeat(32) { first.record("a", 0, "old") }
        val reopened = SubkeyScores(storage)
        reopened.record("a", 1, "new")
        assertEquals(16, reopened.count("a", 0, "old"))
        assertEquals(1, reopened.count("a", 1, "new"))
        repeat(16) { reopened.record("a", 1, "new") }
        assertTrue(reopened.count("a", 1, "new") > reopened.count("a", 0, "old"))
        assertEquals(0, reopened.count("b", 1, "new"))
        assertEquals(0, reopened.count("a", 1, "remapped"))
        reopened.record("a", 1, "remapped")
        assertEquals(0, reopened.count("a", 1, "new"))
        reopened.clear()
        assertEquals(0, first.count("a", 1, "remapped"))
    }
}
