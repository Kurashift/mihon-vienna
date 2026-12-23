package eu.kanade.presentation.manga

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.MangaCover
import java.util.Date

class ChapterProgressUiTest {

    @Test
    fun `unknown total pages has no determinate progress`() {
        val chapter = Chapter.create().copy(lastPageRead = 7, totalPages = 0)

        assertNull(chapter.toChapterProgressUi())
    }

    @Test
    fun `unstarted chapter shows zero progress`() {
        val progress = Chapter.create()
            .copy(lastPageRead = 0, totalPages = 19)
            .toChapterProgressUi()

        assertEquals(0, progress?.readPages)
        assertEquals(19, progress?.totalPages)
        assertEquals(0f, progress?.fraction)
    }

    @Test
    fun `partial chapter shows persisted progress`() {
        val progress = Chapter.create()
            .copy(lastPageRead = 7, totalPages = 19)
            .toChapterProgressUi()

        assertEquals(7, progress?.readPages)
        assertEquals(7f / 19f, progress?.fraction)
    }

    @Test
    fun `explicitly read chapter shows complete progress`() {
        val progress = Chapter.create()
            .copy(read = true, lastPageRead = 0, totalPages = 19)
            .toChapterProgressUi()

        assertEquals(19, progress?.readPages)
        assertEquals(1f, progress?.fraction)
    }

    @Test
    fun `stale unread progress never looks complete`() {
        val progress = Chapter.create()
            .copy(read = false, lastPageRead = 19, totalPages = 19)
            .toChapterProgressUi()

        assertEquals(18, progress?.readPages)
        assertEquals(18f / 19f, progress?.fraction)
    }

    @Test
    fun `single page unread chapter stays at zero`() {
        val progress = Chapter.create()
            .copy(read = false, lastPageRead = 1, totalPages = 1)
            .toChapterProgressUi()

        assertEquals(0, progress?.readPages)
        assertEquals(0f, progress?.fraction)
    }

    @Test
    fun `history entry shows zero progress when total pages is known`() {
        val progress = historyEntry(lastPageRead = 0, totalPages = 17, read = false)
            .toChapterProgressUi()

        assertEquals(0, progress?.readPages)
        assertEquals(17, progress?.totalPages)
    }

    @Test
    fun `history entry uses 1-based page progress without off-by-one and caps unread`() {
        val partial = historyEntry(lastPageRead = 7, totalPages = 19, read = false)
            .toChapterProgressUi()
        val staleUnread = historyEntry(lastPageRead = 19, totalPages = 19, read = false)
            .toChapterProgressUi()
        val completed = historyEntry(lastPageRead = 0, totalPages = 19, read = true)
            .toChapterProgressUi()
        val unknown = historyEntry(lastPageRead = 3, totalPages = 0, read = false)
            .toChapterProgressUi()

        assertEquals(7, partial?.readPages)
        assertEquals(19, partial?.totalPages)
        assertEquals(18, staleUnread?.readPages)
        assertEquals(19, completed?.readPages)
        assertNull(unknown)
    }

    private fun historyEntry(
        lastPageRead: Long,
        totalPages: Long,
        read: Boolean,
    ) = HistoryWithRelations(
        id = 1L,
        chapterId = 2L,
        mangaId = 3L,
        title = "作品名",
        chapterNumber = 1.0,
        readAt = Date(1_700_000_000_000L),
        readDuration = 0L,
        coverData = MangaCover(
            mangaId = 3L,
            sourceId = 0L,
            isMangaFavorite = true,
            url = null,
            lastModified = 0L,
        ),
        chapterFlags = 0L,
        chapterName = "第1话",
        chapterTranslatedName = null,
        chapterUrl = "chapter-url",
        chapterVersion = 1L,
        chapterDateUpload = 0L,
        chapterLastModifiedAt = 0L,
        chapterLastPageRead = lastPageRead,
        chapterTotalPages = totalPages,
        chapterRead = read,
    )
}
