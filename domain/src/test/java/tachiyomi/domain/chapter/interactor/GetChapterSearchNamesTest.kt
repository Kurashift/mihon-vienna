package tachiyomi.domain.chapter.interactor

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.ChapterSearchName
import tachiyomi.domain.chapter.model.chapterSearchNamesOf
import tachiyomi.domain.chapter.repository.ChapterRepository

class GetChapterSearchNamesTest {

    @Test
    fun `chapterSearchNamesOf includes both original and translated names trimmed`() {
        assertEquals(
            listOf(
                ChapterSearchName(1L, "Vol.1 Chapter 1"),
                ChapterSearchName(1L, "第一话 译名"),
            ),
            chapterSearchNamesOf(
                mangaId = 1L,
                url = "collection-a/Vol.1 Chapter 1.cbz",
                name = "  Vol.1 Chapter 1  ",
                translatedName = "  第一话 译名  ",
            ),
        )
    }

    @Test
    fun `chapterSearchNamesOf deduplicates identical original and translated names`() {
        assertEquals(
            listOf(ChapterSearchName(1L, "同名篇目")),
            chapterSearchNamesOf(
                mangaId = 1L,
                url = "collection-a/同名篇目.cbz",
                name = "同名篇目",
                translatedName = " 同名篇目 ",
            ),
        )
    }

    @Test
    fun `chapterSearchNamesOf skips virtual single-chapter placeholder name`() {
        assertEquals(
            emptyList<ChapterSearchName>(),
            chapterSearchNamesOf(
                mangaId = 2L,
                url = "single-work/.__single__",
                name = "正文",
                translatedName = null,
            ),
        )
    }

    @Test
    fun `chapterSearchNamesOf keeps translated name on virtual single-chapter work`() {
        assertEquals(
            listOf(ChapterSearchName(2L, "单篇中文译名")),
            chapterSearchNamesOf(
                mangaId = 2L,
                url = "single-work/.__single__",
                name = "正文",
                translatedName = "单篇中文译名",
            ),
        )
    }

    @Test
    fun `observe groups and deduplicates names per manga id`() = runTest {
        val entries = MutableStateFlow(
            listOf(
                ChapterSearchName(7L, "Original A"),
                ChapterSearchName(7L, "译名 A"),
                ChapterSearchName(7L, "Original A"),
                ChapterSearchName(8L, "Original B"),
            ),
        )
        val repository = mockk<ChapterRepository> {
            every { observeSearchNames(listOf(7L, 8L)) } returns entries
        }

        val result = GetChapterSearchNames(repository).observe(listOf(7L, 7L, 8L)).first()

        assertEquals(
            mapOf(
                7L to listOf("Original A", "译名 A"),
                8L to listOf("Original B"),
            ),
            result,
        )
    }
}
