package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.models.BackupLocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.image.LocalCoverManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class LocalFoldersBackupCreator(
    private val localFolderStore: LocalFolderStore? = runCatching { Injekt.get<LocalFolderStore>() }.getOrNull(),
    private val mangaRepository: MangaRepository? = runCatching { Injekt.get<MangaRepository>() }.getOrNull(),
    private val localCoverManager: LocalCoverManager? = runCatching { Injekt.get<LocalCoverManager>() }.getOrNull(),
) {
    suspend operator fun invoke(): List<BackupLocalFolder> {
        val store = localFolderStore ?: return emptyList()
        val folders = runCatching { store.getAll() }.getOrDefault(emptyList())
        if (folders.isEmpty()) return emptyList()
        val mangaUrlById = HashMap<Long, String>()
        return folders.mapNotNull { folder ->
            val mangaUrl = mangaUrlById.getOrPut(folder.mangaId) {
                runCatching { mangaRepository?.getMangaById(folder.mangaId)?.url }
                    .getOrNull()
                    ?: folder.folderRelPath.substringBefore('/')
            }
            val coverBytes = runCatching {
                localCoverManager?.findFolderCover(folder.folderRelPath)
                    ?.openInputStream()
                    ?.use { it.readBytes() }
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()
            BackupLocalFolder(
                mangaUrl = mangaUrl,
                folderRelPath = folder.folderRelPath,
                translatedTitle = folder.translatedTitle?.trim()?.takeIf { it.isNotEmpty() },
                customOrder = folder.customOrder.takeIf { it > 0L },
                customCover = coverBytes,
                coverSourceChapterRel = folder.coverSourceChapterRel,
                coverSourcePageIndex = folder.coverSourcePageIndex,
                updatedAt = folder.updatedAt,
            )
        }
    }
}
