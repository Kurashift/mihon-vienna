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
    fun `three chapter collection loops forward from last to first only`() {
        val chapters = listOf(chapter(1L, "A"), chapter(2L, "B"), chapter(3L, "C"))

        val (firstPrev, firstNext) = resolveAdjacentChapters(chapters, currentIndex = 0, loopForward = true)
        assertNull(firstPrev)
        assertSame(chapters[1], firstNext)

        val (midPrev, midNext) = resolveAdjacentChapters(chapters, currentIndex = 1, loopForward = true)
        assertSame(chapters[0], midPrev)
        assertSame(chapters[2], midNext)

        val (lastPrev, lastNext) = resolveAdjacentChapters(chapters, currentIndex = 2, loopForward = true)
        assertSame(chapters[1], lastPrev)
        assertSame(chapters[0], lastNext)
    }

    @Test
    fun `loop disabled stops at last chapter`() {
        val chapters = listOf(chapter(1L, "A"), chapter(2L, "B"), chapter(3L, "C"))

        val (lastPrev, lastNext) = resolveAdjacentChapters(chapters, currentIndex = 2, loopForward = false)

        assertSame(chapters[1], lastPrev)
        assertNull(lastNext)
    }

    @Test
    fun `single chapter never loops to itself`() {
        val chapters = listOf(chapter(1L, "Only"))

        val (prev, next) = resolveAdjacentChapters(chapters, currentIndex = 0, loopForward = true)

        assertNull(prev)
        assertNull(next)
    }

    @Test
    fun `two chapter collection marks shared adjacent chapter on last chapter`() {
        val chapters = listOf(chapter(1L, "A"), chapter(2L, "B"))

        val (firstPrev, firstNext) = resolveAdjacentChapters(chapters, currentIndex = 0, loopForward = true)
        assertFalse(ViewerChapters(chapters[0], firstPrev, firstNext).hasSharedAdjacentChapter)

        val (lastPrev, lastNext) = resolveAdjacentChapters(chapters, currentIndex = 1, loopForward = true)
        assertSame(chapters[0], lastPrev)
        assertSame(chapters[0], lastNext)
        val viewerChapters = ViewerChapters(chapters[1], lastPrev, lastNext)
        assertTrue(viewerChapters.hasSharedAdjacentChapter)

        // Balanced ref/unref even when prev and next point to the same ReaderChapter.
        viewerChapters.ref()
        viewerChapters.unref()
    }

    @Test
    fun `wrapping from last chapter to first counts as forward entry when loop enabled`() {
        val ids = listOf(10L, 20L, 30L)

        assertEquals(
            ChapterEntryDirection.Forward,
            resolveChapterEntryDirection(
                selectedChapterId = 10L,
                previousChapterId = 30L,
                chapterIds = ids,
                loopForward = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Backward,
            resolveChapterEntryDirection(
                selectedChapterId = 20L,
                previousChapterId = 30L,
                chapterIds = ids,
                loopForward = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Backward,
            resolveChapterEntryDirection(
                selectedChapterId = 10L,
                previousChapterId = 30L,
                chapterIds = ids,
                loopForward = false,
            ),
        )
    }

    @Test
    fun `two chapter wrap from second to first counts as forward when loop enabled`() {
        val ids = listOf(10L, 20L)

        assertEquals(
            ChapterEntryDirection.Forward,
            resolveChapterEntryDirection(
                selectedChapterId = 10L,
                previousChapterId = 20L,
                chapterIds = ids,
                loopForward = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Forward,
            resolveChapterEntryDirection(
                selectedChapterId = 20L,
                previousChapterId = 10L,
                chapterIds = ids,
                loopForward = true,
            ),
        )
        assertEquals(
            ChapterEntryDirection.Direct,
            resolveChapterEntryDirection(
                selectedChapterId = 10L,
                previousChapterId = 10L,
                chapterIds = ids,
                loopForward = true,
            ),
        )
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
