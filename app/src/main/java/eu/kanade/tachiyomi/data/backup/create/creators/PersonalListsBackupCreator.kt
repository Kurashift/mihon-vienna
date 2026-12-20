package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.models.BackupPersonalList
import eu.kanade.tachiyomi.data.backup.models.BackupPersonalListItem
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class PersonalListsBackupCreator(
    private val personalListStore: PersonalListStore = Injekt.get(),
) {
    suspend operator fun invoke(): List<BackupPersonalList> {
        val snapshot = personalListStore.snapshot()
        val itemsByListId = snapshot.items.groupBy { it.listId }
        return snapshot.lists.map { list ->
            currentCoroutineContext().ensureActive()
            val backupItems = itemsByListId[list.id].orEmpty().map { item ->
                BackupPersonalListItem(
                    sourceId = item.mangaSource,
                    mangaUrl = item.mangaUrl,
                    chapterUrl = item.chapterUrl,
                    note = item.note,
                    addedAt = item.addedAt,
                )
            }
            BackupPersonalList(
                name = list.name,
                slug = list.slug,
                colorKey = list.colorKey,
                iconKey = list.iconKey,
                sortOrder = list.sortOrder,
                createdAt = list.createdAt,
                items = backupItems,
            )
        }
    }
}
