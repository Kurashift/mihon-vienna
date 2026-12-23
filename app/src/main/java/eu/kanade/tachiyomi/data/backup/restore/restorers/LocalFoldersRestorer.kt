package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupLocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalCoverManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class LocalFoldersRestorer(
    private val localFolderStore: LocalFolderStore? = runCatching { Injekt.get<LocalFolderStore>() }.getOrNull(),
    private val mangaRepository: MangaRepository? = runCatching { Injekt.get<MangaRepository>() }.getOrNull(),
    private val localCoverManager: LocalCoverManager? = runCatching { Injekt.get<LocalCoverManager>() }.getOrNull(),
) {
    suspend operator fun invoke(backupFolders: List<BackupLocalFolder>) {
        val store = localFolderStore ?: return
        val repo = mangaRepository ?: return
        if (backupFolders.isEmpty()) return
        val now = System.currentTimeMillis()
        for (bf in backupFolders) {
            val normRel = LocalFolderStore.normalizeRelPath(bf.folderRelPath)
            if (normRel.isEmpty() || !normRel.contains('/')) continue
            val mangaUrl = LocalFolderStore.normalizeRelPath(bf.mangaUrl.ifBlank { normRel.substringBefore('/') })
            val manga = repo.getMangaByUrlAndSourceId(mangaUrl, LocalSource.ID) ?: continue

            val existing = store.getByRelPath(normRel)
            val incomingTrans = bf.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
            val mergedTrans = existing?.translatedTitle?.trim()?.takeIf { it.isNotEmpty() } ?: incomingTrans
            val mergedOrder = when {
                existing != null && existing.customOrder > 0L -> existing.customOrder
                bf.customOrder != null && bf.customOrder > 0L -> bf.customOrder
                else -> 0L
            }

            var coverHash = existing?.customCoverHash
            val coverBytes = bf.customCover?.takeIf { it.isNotEmpty() }
            if (coverBytes != null && coverHash == null) {
                val updated = runCatching {
                    localCoverManager?.updateFolderCover(normRel, coverBytes) != null
                }.getOrDefault(false)
                if (updated) {
                    coverHash = MiennaSyncMapper.sha256Hex(coverBytes)
                }
            }
            val covRel = existing?.coverSourceChapterRel
                ?: bf.coverSourceChapterRel?.let(LocalFolderStore::normalizeRelPath)?.takeIf { it.isNotEmpty() }
            val covPage = existing?.coverSourcePageIndex ?: bf.coverSourcePageIndex?.takeIf { it >= 0L }
            val ts = maxOf(existing?.updatedAt ?: 0L, bf.updatedAt, now)

            store.upsertFull(
                LocalFolder(
                    id = existing?.id ?: 0L,
                    mangaId = manga.id,
                    folderRelPath = normRel,
                    originalTitle = existing?.originalTitle?.ifBlank { normRel.substringAfterLast('/') }
                        ?: normRel.substringAfterLast('/'),
                    translatedTitle = mergedTrans,
                    titleUpdatedAt = if (mergedTrans != null) ts else (existing?.titleUpdatedAt ?: 0L),
                    customCoverHash = coverHash,
                    coverSourceChapterRel = covRel,
                    coverSourcePageIndex = covPage,
                    customCoverUpdatedAt = if (coverHash != null ||
                        covRel != null
                    ) {
                        ts
                    } else {
                        (existing?.customCoverUpdatedAt ?: 0L)
                    },
                    customOrder = mergedOrder,
                    customOrderUpdatedAt = if (mergedOrder > 0L) ts else (existing?.customOrderUpdatedAt ?: 0L),
                    updatedAt = ts,
                ),
            )
        }
    }
}
