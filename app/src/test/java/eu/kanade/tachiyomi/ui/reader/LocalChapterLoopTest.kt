package eu.kanade.tachiyomi.ui.reader

import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalChapterLoopTest {

    @Test
    fun `three chapter collection loops bidirectionally between first and last`() {
        val chapters = listOf(chapter(1L, "A"), chapter(2L, "B"), chapter(3L, "C"))

        val (firstPrev, firstNext) = resolveAdjacentChapters(chapters, currentIndex = 0, loopChapters = true)
        assertSame(chapters[2], firstPrev)
        assertSame(chapters[1], firstNext)

        val (midPrev, midNext) = resolveAdjacentChapters(chapters, currentIndex = 1, loopChapters = true)
        assertSame(chapters[0], midPrev)
        assertSame(chapters[2], midNext)

        val (lastPrev, lastNext) = resolveAdjacentChapters(chapters, currentIndex = 2, loopChapters = true)
        assertSame(chapters[1], lastPrev)
        assertSame(chapters[0], lastNext)
    }

    @Test
    fun `loop disabled stops at both first and last chapters`() {
        val chapters = listOf(chapter(1L, "A"), chapter(2L, "B"), chapter(3L, "C"))

        val (firstPrev, firstNext) = resolveAdjacentChapters(chapters, currentIndex = 0, loopChapters = false)
        assertNull(firstPrev)
        assertSame(chapters[1], firstNext)

        val (lastPrev, lastNext) = resolveAdjacentChapters(chapters, currentIndex = 2, loopChapters = false)
        assertSame(chapters[1], lastPrev)
        assertNull(lastNext)
    }

    @Test
    fun `single chapter never loops to itself`() {
        val chapters = listOf(chapter(1L, "Only"))

        val (prev, next) = resolveAdjacentChapters(chapters, currentIndex = 0, loopChapters = true)

        assertNull(prev)
        assertNull(next)
    }

    @Test
    fun `two chapter collection links other chapter in both directions with balanced ref counting`() {
        val chapters = listOf(chapter(1L, "A"), chapter(2L, "B"))

        val (firstPrev, firstNext) = resolveAdjacentChapters(chapters, currentIndex = 0, loopChapters = true)
        assertSame(chapters[1], firstPrev)
        assertSame(chapters[1], firstNext)
        val firstViewer = ViewerChapters(chapters[0], firstPrev, firstNext)
        firstViewer.ref()

        val (lastPrev, lastNext) = resolveAdjacentChapters(chapters, currentIndex = 1, loopChapters = true)
        assertSame(chapters[0], lastPrev)
        assertSame(chapters[0], lastNext)
        val lastViewer = ViewerChapters(chapters[1], lastPrev, lastNext)
        lastViewer.ref()

        firstViewer.unref()
        lastViewer.unref()
    }

    @Test
    fun `three chapter wrap distinguishes forward and backward loop transitions`() {
        val ids = listOf(10L, 20L, 30L)

        assertEquals(
            ChapterEntryDirection.Forward,
            resolveChapterEntryDirection(
                selectedChapterId = 10L,
                previousChapterId = 30L,
                chapterIds = ids,
                loopChapters = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Backward,
            resolveChapterEntryDirection(
                selectedChapterId = 30L,
                previousChapterId = 10L,
                chapterIds = ids,
                loopChapters = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Backward,
            resolveChapterEntryDirection(
                selectedChapterId = 20L,
                previousChapterId = 30L,
                chapterIds = ids,
                loopChapters = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Forward,
            resolveChapterEntryDirection(
                selectedChapterId = 30L,
                previousChapterId = 10L,
                chapterIds = ids,
                loopChapters = false,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Backward,
            resolveChapterEntryDirection(
                selectedChapterId = 10L,
                previousChapterId = 30L,
                chapterIds = ids,
                loopChapters = false,
            ),
        )
    }

    @Test
    fun `all chapters read pill triggers only on false to true transition for multi chapter works`() {
        assertFalse(shouldNotifyAllChaptersRead(previousAllRead = null, nowAllRead = true, totalChapters = 3))
        assertFalse(shouldNotifyAllChaptersRead(previousAllRead = true, nowAllRead = true, totalChapters = 3))
        assertFalse(shouldNotifyAllChaptersRead(previousAllRead = false, nowAllRead = false, totalChapters = 3))
        assertFalse(shouldNotifyAllChaptersRead(previousAllRead = false, nowAllRead = true, totalChapters = 1))
        assertTrue(shouldNotifyAllChaptersRead(previousAllRead = false, nowAllRead = true, totalChapters = 2))
        assertTrue(shouldNotifyAllChaptersRead(previousAllRead = false, nowAllRead = true, totalChapters = 5))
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
