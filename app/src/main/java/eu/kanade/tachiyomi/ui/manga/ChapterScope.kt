package eu.kanade.tachiyomi.ui.manga

import java.io.Serializable

/**
 * Which of a work's chapters the details screen shows.
 *
 * The library list can be narrowed to the works carrying a mark or belonging to a personal list,
 * and the chapters that put a work on that list are exactly the ones the reader came for.
 *
 * This is a property of one visit rather than a per-work setting: it is handed over through the
 * route like the browse list's random pool, never stored in the work's chapter flags.
 */
@Suppress("ktlint:standard:class-naming")
sealed interface ChapterScope : Serializable {
    data object ALL : ChapterScope {
        private fun readResolve(): Any = ALL
    }

    data object GOOD_DOUJIN : ChapterScope {
        private fun readResolve(): Any = GOOD_DOUJIN
    }

    data class PERSONAL_LIST(val listId: Long) : ChapterScope
}

/**
 * Whether a chapter belongs to the part of the work [scope] shows.
 *
 * For a [ChapterScope.PERSONAL_LIST], when the whole work is in that list (`listId in mangaPersonalListIds`),
 * all of its chapters stay visible; otherwise only chapters explicitly placed in that list are shown.
 */
fun ChapterScope.includes(
    chapterId: Long,
    mangaPersonalListIds: Set<Long>,
    chapterPersonalListIds: Map<Long, Set<Long>>,
    goodDoujinChapterIds: Set<Long>,
): Boolean = when (this) {
    ChapterScope.ALL -> true
    ChapterScope.GOOD_DOUJIN -> chapterId in goodDoujinChapterIds
    is ChapterScope.PERSONAL_LIST -> {
        listId in mangaPersonalListIds ||
            listId in chapterPersonalListIds[chapterId].orEmpty()
    }
}

/**
 * The works a random pick may land on under [scope], or null when it narrows nothing.
 */
fun ChapterScope.randomPoolMangaIds(
    personalListMangaIds: (listId: Long) -> Collection<Long>,
    goodDoujinMangaIds: Collection<Long>,
): Set<Long>? = when (this) {
    ChapterScope.ALL -> null
    ChapterScope.GOOD_DOUJIN -> goodDoujinMangaIds.toHashSet()
    is ChapterScope.PERSONAL_LIST -> personalListMangaIds(listId).toHashSet()
}

/**
 * The scope a random *good doujin* jump opens with.
 */
fun ChapterScope.opensGoodDoujinJump(): ChapterScope = when (this) {
    ChapterScope.GOOD_DOUJIN -> ChapterScope.GOOD_DOUJIN
    ChapterScope.ALL,
    is ChapterScope.PERSONAL_LIST,
    -> ChapterScope.ALL
}
