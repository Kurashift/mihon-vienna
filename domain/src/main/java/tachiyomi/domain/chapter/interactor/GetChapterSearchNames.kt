package tachiyomi.domain.chapter.interactor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import tachiyomi.domain.chapter.repository.ChapterRepository

/**
 * Loads searchable chapter names (both original names and manually assigned Chinese translated
 * names) for the given manga, keyed by manga id. Used by library search so a chapter reaches its
 * owning manga whether searched by original name or translated name.
 */
class GetChapterSearchNames(
    private val chapterRepository: ChapterRepository,
) {

    fun observe(mangaIds: List<Long>): Flow<Map<Long, List<String>>> {
        val distinctIds = mangaIds.distinct()
        return chapterRepository.observeSearchNames(distinctIds)
            .map { entries ->
                entries
                    .groupBy { it.mangaId }
                    .mapValues { (_, names) -> names.map { it.name }.distinct() }
            }
            .distinctUntilChanged()
    }
}
