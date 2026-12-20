package eu.kanade.tachiyomi.ui.browse.source.browse

import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.MarkFilter
import eu.kanade.tachiyomi.ui.manga.ChapterScope

/**
 * The part of a work the details screen should show when opened from a list narrowed by [this].
 *
 * A mark or personal-list filter names the works/chapters that put an entry on the list, so the
 * work's own page opens scoped to those entries. If the whole work belongs to that personal list,
 * all chapters remain visible.
 */
internal fun MarkFilter.toChapterScope(): ChapterScope = when (this) {
    MarkFilter.NONE,
    MarkFilter.NOT_IN_LIBRARY,
    -> ChapterScope.ALL

    is MarkFilter.PERSONAL_LIST -> ChapterScope.PERSONAL_LIST(listId)
    MarkFilter.GOOD_DOUJIN -> ChapterScope.GOOD_DOUJIN
}
