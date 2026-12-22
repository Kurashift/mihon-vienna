package eu.kanade.tachiyomi.ui.reader.viewer

import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChapterStripTrackerTest {

    @Test
    fun `two chapter ring keeps distinct prev and next strip ids and preserves visible strips across transitions`() {
        val a = chapter(1L, "A")
        val b = chapter(2L, "B")
        val tracker = ChapterStripTracker()

        // Start on A: prev = B, curr = A, next = B
        val atA = tracker.update(ViewerChapters(currChapter = a, prevChapter = b, nextChapter = b))
        assertNotEquals(atA.prev, atA.next)
        assertNotEquals(atA.prev, atA.curr)
        assertNotEquals(atA.curr, atA.next)
        assertEquals(ChapterSlot.PREV, tracker.slotOf(atA.prev!!))
        assertEquals(ChapterSlot.CURR, tracker.slotOf(atA.curr))
        assertEquals(ChapterSlot.NEXT, tracker.slotOf(atA.next!!))

        // Scroll forward into B (next strip): A stays above B with its old curr stripId, B keeps its old next stripId
        val atBForward = tracker.update(
            ViewerChapters(currChapter = b, prevChapter = a, nextChapter = a),
            activeStripId = atA.next,
        )
        assertEquals(atA.curr, atBForward.prev)
        assertEquals(atA.next, atBForward.curr)
        assertNotEquals(atBForward.prev, atBForward.next)
        assertNotEquals(atA.prev, atBForward.next)

        // Scroll backward back into A (prev strip): A keeps its stripId, B stays below A with its stripId
        val backToA = tracker.update(
            ViewerChapters(currChapter = a, prevChapter = b, nextChapter = b),
            activeStripId = atBForward.prev,
        )
        assertEquals(atBForward.prev, backToA.curr)
        assertEquals(atBForward.curr, backToA.next)
        assertNotEquals(backToA.prev, backToA.next)
    }

    @Test
    fun `three chapter bidirectional loop preserves strips across last to first and first to last`() {
        val a = chapter(1L, "A")
        val b = chapter(2L, "B")
        val c = chapter(3L, "C")
        val tracker = ChapterStripTracker()

        // Start on last chapter C: prev = B, curr = C, next = A
        val atC = tracker.update(ViewerChapters(currChapter = c, prevChapter = b, nextChapter = a))

        // Scroll forward from C into A: C stays above A
        val atA = tracker.update(
            ViewerChapters(currChapter = a, prevChapter = c, nextChapter = b),
            activeStripId = atC.next,
        )
        assertEquals(atC.curr, atA.prev)
        assertEquals(atC.next, atA.curr)
        assertNotEquals(atC.prev, atA.next)

        // Scroll backward from A back into C: A stays below C
        val backToC = tracker.update(
            ViewerChapters(currChapter = c, prevChapter = b, nextChapter = a),
            activeStripId = atA.prev,
        )
        assertEquals(atA.prev, backToC.curr)
        assertEquals(atA.curr, backToC.next)
        assertNotEquals(atA.next, backToC.prev)
    }

    @Test
    fun `same chapter preload refresh keeps all unchanged strip ids stable`() {
        val a = chapter(1L, "A")
        val b = chapter(2L, "B")
        val c = chapter(3L, "C")
        val tracker = ChapterStripTracker()

        val initial = tracker.update(ViewerChapters(currChapter = b, prevChapter = a, nextChapter = c))
        val refreshed = tracker.update(
            ViewerChapters(currChapter = b, prevChapter = a, nextChapter = c),
            activeStripId = initial.curr,
        )
        assertEquals(initial, refreshed)

        val loopTurnedOff = tracker.update(
            ViewerChapters(currChapter = b, prevChapter = a, nextChapter = null),
            activeStripId = initial.curr,
        )
        assertEquals(initial.prev, loopTurnedOff.prev)
        assertEquals(initial.curr, loopTurnedOff.curr)
        assertNull(loopTurnedOff.next)
    }

    private fun chapter(id: Long, name: String): ReaderChapter {
        val db = ChapterImpl().apply {
            this.id = id
            this.url = "manga/$name"
            this.name = name
        }
        return ReaderChapter(db)
    }
}
