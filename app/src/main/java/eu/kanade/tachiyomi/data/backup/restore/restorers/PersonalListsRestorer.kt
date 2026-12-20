package eu.kanade.tachiyomi.data.backup.restore.restorers

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import eu.kanade.tachiyomi.data.backup.models.BackupPersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.Database
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class PersonalListsRestorer(
    private val database: Database = Injekt.get(),
    private val personalListStore: PersonalListStore = Injekt.get(),
    private val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId = Injekt.get(),
) {
    suspend operator fun invoke(backupLists: List<BackupPersonalList>) {
        if (backupLists.isEmpty()) return
        val existingSnapshot = personalListStore.snapshot()
        val existingBySlug = existingSnapshot.lists
            .mapNotNull { list -> list.slug?.let { it to list } }
            .toMap()
            .toMutableMap()
        val existingByName = existingSnapshot.lists
            .associateBy { it.name.trim().lowercase() }
            .toMutableMap()

        val drafts = mutableListOf<PersonalListItemDraft>()
        for (backupList in backupLists.sortedBy { it.sortOrder }) {
            currentCoroutineContext().ensureActive()
            val trimmedName = backupList.name.trim()
            if (trimmedName.isEmpty()) continue

            val target = backupList.slug?.let { existingBySlug[it] }
                ?: existingByName[trimmedName.lowercase()]
                ?: personalListStore.createList(
                    name = trimmedName,
                    colorKey = backupList.colorKey,
                    iconKey = backupList.iconKey,
                    slug = backupList.slug?.takeIf { it !in existingBySlug },
                    createdAt = backupList.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                ).also { created ->
                    created.slug?.let { existingBySlug[it] = created }
                    existingByName[created.name.trim().lowercase()] = created
                }

            for (item in backupList.items) {
                currentCoroutineContext().ensureActive()
                val manga = getMangaByUrlAndSourceId.await(item.mangaUrl, item.sourceId) ?: continue
                val chapterId = if (item.chapterUrl != null) {
                    database.chaptersQueries
                        .getChapterByUrlAndMangaId(item.chapterUrl, manga.id)
                        .awaitAsOneOrNull()
                        ?._id ?: continue
                } else {
                    null
                }
                drafts += PersonalListItemDraft(
                    listId = target.id,
                    mangaId = manga.id,
                    chapterId = chapterId,
                    note = item.note,
                    addedAt = item.addedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
            }
        }
        personalListStore.addDrafts(drafts)
    }
}
