package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterScopeTest {

    private val listId = 100L
    private val chapterLists = mapOf(
        11L to setOf(listId),
        12L to setOf(listId),
    )
    private val goodDoujins = setOf(12L, 13L)

    @Test
    fun `all keeps every chapter whether marked or not`() {
        assertTrue(ChapterScope.ALL.includes(11L, emptySet(), chapterLists, goodDoujins))
        assertTrue(ChapterScope.ALL.includes(12L, emptySet(), chapterLists, goodDoujins))
        assertTrue(ChapterScope.ALL.includes(99L, emptySet(), chapterLists, goodDoujins))
    }

    @Test
    fun `personal list scope keeps matching chapters when only chapters are listed`() {
        val scope = ChapterScope.PERSONAL_LIST(listId)
        assertTrue(scope.includes(11L, emptySet(), chapterLists, goodDoujins))
        assertTrue(scope.includes(12L, emptySet(), chapterLists, goodDoujins))
        assertFalse(scope.includes(13L, emptySet(), chapterLists, goodDoujins))
        assertFalse(scope.includes(99L, emptySet(), chapterLists, goodDoujins))
    }

    @Test
    fun `personal list scope keeps every chapter when the whole work is in that list`() {
        val scope = ChapterScope.PERSONAL_LIST(listId)
        assertTrue(scope.includes(99L, setOf(listId), emptyMap(), emptySet()))
    }

    @Test
    fun `good doujin keeps only the good doujin chapters`() {
        assertTrue(ChapterScope.GOOD_DOUJIN.includes(12L, emptySet(), chapterLists, goodDoujins))
        assertTrue(ChapterScope.GOOD_DOUJIN.includes(13L, emptySet(), chapterLists, goodDoujins))
        assertFalse(ChapterScope.GOOD_DOUJIN.includes(11L, emptySet(), chapterLists, goodDoujins))
        assertFalse(ChapterScope.GOOD_DOUJIN.includes(99L, emptySet(), chapterLists, goodDoujins))
    }

    @Test
    fun `a chapter carrying both personal list and good doujin is kept by either scope`() {
        assertTrue(ChapterScope.PERSONAL_LIST(listId).includes(12L, emptySet(), chapterLists, goodDoujins))
        assertTrue(ChapterScope.GOOD_DOUJIN.includes(12L, emptySet(), chapterLists, goodDoujins))
    }

    @Test
    fun `a scope with no marks keeps nothing`() {
        assertFalse(ChapterScope.PERSONAL_LIST(listId).includes(11L, emptySet(), emptyMap(), emptySet()))
        assertFalse(ChapterScope.GOOD_DOUJIN.includes(11L, emptySet(), emptyMap(), emptySet()))
    }

    @Test
    fun `marks of another list do not leak in`() {
        assertFalse(
            ChapterScope.PERSONAL_LIST(listId).includes(11L, setOf(200L), mapOf(11L to setOf(200L)), emptySet()),
        )
        assertFalse(ChapterScope.GOOD_DOUJIN.includes(11L, emptySet(), emptyMap(), setOf(21L, 22L)))
    }

    @Test
    fun `a mark scope narrows the random pool to its own works`() {
        assertEquals(
            setOf(1L, 2L),
            ChapterScope.PERSONAL_LIST(listId).randomPoolMangaIds({
                if (it ==
                    listId
                ) {
                    listOf(1L, 2L)
                } else {
                    emptyList()
                }
            }, setOf(2L, 3L)),
        )
        assertEquals(
            setOf(2L, 3L),
            ChapterScope.GOOD_DOUJIN.randomPoolMangaIds({ listOf(1L, 2L) }, setOf(2L, 3L)),
        )
    }

    @Test
    fun `the all scope leaves the random pool alone`() {
        assertNull(ChapterScope.ALL.randomPoolMangaIds({ listOf(1L) }, setOf(2L)))
    }

    @Test
    fun `a mark scope with no marks has an empty random pool, not an open one`() {
        assertEquals(
            emptySet<Long>(),
            ChapterScope.PERSONAL_LIST(listId).randomPoolMangaIds({ emptyList() }, emptyList()),
        )
        assertEquals(
            emptySet<Long>(),
            ChapterScope.GOOD_DOUJIN.randomPoolMangaIds({ emptyList() }, emptyList()),
        )
    }

    @Test
    fun `a good doujin jump keeps its scope only where the reader asked for it`() {
        assertEquals(ChapterScope.GOOD_DOUJIN, ChapterScope.GOOD_DOUJIN.opensGoodDoujinJump())
    }

    @Test
    fun `a good doujin jump opens the whole work under a scope its pool does not agree with`() {
        assertEquals(ChapterScope.ALL, ChapterScope.ALL.opensGoodDoujinJump())
        assertEquals(ChapterScope.ALL, ChapterScope.PERSONAL_LIST(listId).opensGoodDoujinJump())
    }
}
