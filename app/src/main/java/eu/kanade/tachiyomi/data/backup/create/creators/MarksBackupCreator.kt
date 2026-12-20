package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.models.BackupMarks
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MangaRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MarksBackupCreator(
    private val personalListStore: PersonalListStore = Injekt.get(),
    private val goodDoujinStore: GoodDoujinStore = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val chapterRepository: ChapterRepository = Injekt.get(),
) {
    suspend operator fun invoke(): List<BackupMarks> {
        val personalSnapshot = personalListStore.snapshot()
        val defaultMarksListId = personalSnapshot.lists
            .firstOrNull { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
            ?.id

        // 默认「标记清单」的篇目级记录仍同步输出为旧格式 listType=0，确保旧版可读取；
        // 完整自定义清单与整部作品记录由 Backup.backupPersonalLists (ProtoNumber 109) 承载。
        val legacyDefaultMarks = if (defaultMarksListId != null) {
            personalSnapshot.items
                .filter { it.listId == defaultMarksListId && it.chapterId != null && it.chapterUrl != null }
                .map { item ->
                    currentCoroutineContext().ensureActive()
                    BackupMarks(
                        sourceId = item.mangaSource,
                        mangaUrl = item.mangaUrl,
                        chapterUrl = item.chapterUrl!!,
                        mangaTitle = item.mangaTitle,
                        chapterName = item.chapterName.orEmpty(),
                        markedAt = item.addedAt,
                        listType = 0,
                    )
                }
        } else {
            emptyList()
        }

        val goodDoujins = goodDoujinStore.snapshot().mapNotNull { mark ->
            currentCoroutineContext().ensureActive()
            val manga = mangaRepository.getMangaByIdOrNull(mark.mangaId) ?: return@mapNotNull null
            val chapter = chapterRepository.getChapterById(mark.chapterId) ?: return@mapNotNull null
            if (chapter.mangaId != manga.id) return@mapNotNull null
            BackupMarks(
                sourceId = manga.source,
                mangaUrl = manga.url,
                chapterUrl = chapter.url,
                mangaTitle = mark.mangaTitle,
                chapterName = mark.chapterName,
                markedAt = mark.markedAt,
                listType = 1,
            )
        }
        return legacyDefaultMarks + goodDoujins
    }
}
