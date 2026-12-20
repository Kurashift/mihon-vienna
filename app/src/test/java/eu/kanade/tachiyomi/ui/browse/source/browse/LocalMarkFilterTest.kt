package eu.kanade.tachiyomi.ui.browse.source.browse

import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.MarkFilter
import eu.kanade.tachiyomi.ui.manga.ChapterScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LocalMarkFilterTest {

    @Test
    fun `mark filters map to the displayed part of a work`() {
        assertEquals(ChapterScope.PERSONAL_LIST(42L), MarkFilter.PERSONAL_LIST(42L).toChapterScope())
        assertEquals(ChapterScope.GOOD_DOUJIN, MarkFilter.GOOD_DOUJIN.toChapterScope())
        assertEquals(ChapterScope.ALL, MarkFilter.NONE.toChapterScope())
        assertEquals(ChapterScope.ALL, MarkFilter.NOT_IN_LIBRARY.toChapterScope())
    }

    @Test
    fun `mark filters encode and decode stably`() {
        assertEquals(MarkFilter.NONE, MarkFilter.decode(MarkFilter.NONE.encode()))
        assertEquals(MarkFilter.GOOD_DOUJIN, MarkFilter.decode(MarkFilter.GOOD_DOUJIN.encode()))
        assertEquals(MarkFilter.NOT_IN_LIBRARY, MarkFilter.decode(MarkFilter.NOT_IN_LIBRARY.encode()))
        assertEquals(MarkFilter.PERSONAL_LIST(7L), MarkFilter.decode(MarkFilter.PERSONAL_LIST(7L).encode()))
        assertEquals(MarkFilter.NONE, MarkFilter.decode("FLAGGED"))
    }
}
