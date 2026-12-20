package eu.kanade.tachiyomi.data.backup.restore.restorers

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import eu.kanade.tachiyomi.data.backup.models.BackupMarks
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.Database
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MarksRestorer(
    private val database: Database = Injekt.get(),
) {
    suspend operator fun invoke(
        backupMarks: List<BackupMarks>,
        skipLegacyDefaultMarks: Boolean = false,
    ) {
        if (backupMarks.isEmpty()) return
        val personalListStore = Injekt.get<PersonalListStore>()
        val goodDoujinStore = Injekt.get<GoodDoujinStore>()
        val getMangaByUrlAndSourceId = Injekt.get<GetMangaByUrlAndSourceId>()

        val legacyDrafts = mutableListOf<PersonalListItemDraft>()
        var defaultListId: Long? = null

        for (mark in backupMarks) {
            currentCoroutineContext().ensureActive()
            if (mark.listType == 0 && skipLegacyDefaultMarks) continue
            val manga = getMangaByUrlAndSourceId.await(mark.mangaUrl, mark.sourceId) ?: continue
            val chapter = database.chaptersQueries
                .getChapterByUrlAndMangaId(mark.chapterUrl, manga.id)
                .awaitAsOneOrNull() ?: continue
            if (mark.listType == 0) {
                val listId = defaultListId ?: personalListStore.getOrCreateDefaultMarksList().also {
                    defaultListId = it
                }
                legacyDrafts += PersonalListItemDraft(
                    listId = listId,
                    mangaId = manga.id,
                    chapterId = chapter._id,
                    note = "",
                    addedAt = mark.markedAt,
                )
            } else {
                goodDoujinStore.add(
                    MangaMark(
                        mangaId = manga.id,
                        mangaTitle = mark.mangaTitle.ifBlank { manga.title },
                        chapterId = chapter._id,
                        chapterName = mark.chapterName.ifBlank { chapter.name },
                        markedAt = mark.markedAt,
                    ),
                )
            }
        }
        if (legacyDrafts.isNotEmpty()) {
            personalListStore.addDrafts(legacyDrafts)
        }
    }
}
