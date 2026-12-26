package eu.kanade.tachiyomi.data.local

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.ui.reader.loader.LocalPageListCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.isSingleChapterEntryName
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

/**
 * 同作品内三层合集子目录重组服务（新建合集 / 移入已有合集 / 移回作者顶层 + 全链路撤销）：
 * - 全流程持有 `withLocalChapterMutationLock(manga.url)`；
 * - 物理移动优先走 `moveUniFileDirect`（SAF `moveDocument` / 同卷原子 `Files.move`），失败安全回退复制+校验+删源；
 * - 数据库通过 `chapterRepository.relocateAll` 原位更新 `url`，100% 保留 `chapter.id`（阅读进度、历史、珍藏、个人清单、译名与 LAN 同步身份零丢失）；
 * - 空合集仅在目录内不存在未知用户文件时清理，并完整快照合集译名、排序与 `cover.*` 字节以支持一键撤销。
 */
class LocalFolderOrganizationService(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem = Injekt.get(),
    private val chapterRepository: ChapterRepository = Injekt.get(),
    private val chapterCoverManager: LocalChapterCoverManager = Injekt.get(),
    private val localCoverManager: LocalCoverManager = Injekt.get(),
    private val localFolderStore: LocalFolderStore? = runCatching { Injekt.get<LocalFolderStore>() }.getOrNull(),
) {

    data class MovedChapterRecord(
        val chapterId: Long,
        val oldUrl: String,
        val newUrl: String,
        val oldParentRel: String,
        val newParentRel: String,
        val oldFileName: String,
        val newFileName: String,
        val movedDirectly: Boolean,
    )

    data class CleanedFolderRecord(
        val folderRelPath: String,
        val folderMeta: LocalFolder?,
        val coverBytes: ByteArray?,
    )

    data class UndoSnapshot(
        val mangaId: Long,
        val mangaUrl: String,
        val movedChapters: List<MovedChapterRecord>,
        val createdFolderRelPath: String?,
        val cleanedFolders: List<CleanedFolderRecord>,
        val priorCustomOrders: Map<Long, Long> = emptyMap(),
        val priorFolderOrders: Map<String, Long> = emptyMap(),
    )

    sealed interface Outcome {
        data class Success(
            val movedCount: Int,
            val targetFolderRelPath: String?,
            val folderEmptied: Boolean,
            val undoSnapshot: UndoSnapshot?,
        ) : Outcome

        data class AlreadyExists(val folderName: String) : Outcome

        data class Failure(val message: String) : Outcome
    }

    /** 将同作品内若干单篇（或来源分话）移入已有三层合集子目录。 */
    suspend fun moveChaptersToFolder(
        manga: Manga,
        chapters: List<Chapter>,
        targetFolderRelPath: String,
    ): Outcome = withContext(Dispatchers.IO) {
        if (!manga.isLocal()) return@withContext Outcome.Failure("Not a local manga")
        val normTargetFolder = LocalFolderStore.normalizeRelPath(targetFolderRelPath)
        val folderSubName = normTargetFolder.removePrefix("${LocalFolderStore.normalizeRelPath(manga.url)}/")
        if (folderSubName.isBlank() || folderSubName.contains('/')) {
            return@withContext Outcome.Failure("Invalid target folder path")
        }

        val uniqueChapters = chapters.distinctBy { it.id }.filter { ch ->
            !isSingleChapterEntryName(ch.url.substringAfterLast('/')) &&
                LocalFolderStore.extractFolderRelPath(manga.url, ch.url) != normTargetFolder
        }
        if (uniqueChapters.isEmpty()) {
            return@withContext Outcome.Success(
                movedCount = 0,
                targetFolderRelPath = normTargetFolder,
                folderEmptied = false,
                undoSnapshot = null,
            )
        }

        withLocalChapterMutationLock(manga.url) {
            val mangaDir = fileSystem.getMangaDirectory(manga.url)
                ?: return@withLocalChapterMutationLock Outcome.Failure("Manga directory unavailable")
            val targetDir = mangaDir.findFile(folderSubName)?.takeIf { it.isDirectory }
                ?: mangaDir.createDirectory(folderSubName)
                ?: return@withLocalChapterMutationLock Outcome.Failure("Cannot access target collection directory")

            executeMoveBatch(
                manga = manga,
                mangaDir = mangaDir,
                chapters = uniqueChapters,
                targetDir = targetDir,
                targetParentRel = normTargetFolder,
                createdFolderRel = null,
                targetFolderOrder = null,
                sourceFolderCheckOnly = null,
            )
        }
    }

    /** 在当前本地作者目录下新建三层合集子目录并归入所选篇目。 */
    suspend fun createFolderFromChapters(
        manga: Manga,
        chapters: List<Chapter>,
        folderName: String,
        targetCustomOrder: Long? = null,
    ): Outcome = withContext(Dispatchers.IO) {
        if (!manga.isLocal()) return@withContext Outcome.Failure("Not a local manga")
        val cleanName = sanitizeLocalFolderName(folderName)
        if (cleanName.isBlank() || cleanName == "." || cleanName == "..") {
            return@withContext Outcome.Failure("Invalid folder name")
        }
        val uniqueChapters = chapters.distinctBy { it.id }.filter { ch ->
            !isSingleChapterEntryName(ch.url.substringAfterLast('/'))
        }
        if (uniqueChapters.isEmpty()) {
            return@withContext Outcome.Failure("No chapters selected")
        }

        val normMangaUrl = LocalFolderStore.normalizeRelPath(manga.url)
        val newFolderRel = "$normMangaUrl/$cleanName"

        withLocalChapterMutationLock(manga.url) {
            val mangaDir = fileSystem.getMangaDirectory(manga.url)
                ?: return@withLocalChapterMutationLock Outcome.Failure("Manga directory unavailable")
            if (mangaDir.findFile(cleanName) != null) {
                return@withLocalChapterMutationLock Outcome.AlreadyExists(cleanName)
            }
            val targetDir = mangaDir.createDirectory(cleanName)
                ?: return@withLocalChapterMutationLock Outcome.Failure("Cannot create collection directory")

            val result = executeMoveBatch(
                manga = manga,
                mangaDir = mangaDir,
                chapters = uniqueChapters,
                targetDir = targetDir,
                targetParentRel = newFolderRel,
                createdFolderRel = newFolderRel,
                targetFolderOrder = targetCustomOrder,
                sourceFolderCheckOnly = null,
            )
            if (result !is Outcome.Success || result.movedCount == 0) {
                runCatching {
                    if (targetDir.listFiles().orEmpty().isEmpty()) targetDir.delete()
                }
            }
            result
        }
    }

    /** 将合集内指定分话移回作者根目录；若合集被搬空且无未知文件，自动清理空子目录并保留撤销快照。 */
    suspend fun moveChaptersOutOfFolder(
        manga: Manga,
        folderRelPath: String,
        chapters: List<Chapter>,
    ): Outcome = withContext(Dispatchers.IO) {
        if (!manga.isLocal()) return@withContext Outcome.Failure("Not a local manga")
        val normMangaUrl = LocalFolderStore.normalizeRelPath(manga.url)
        val normFolderRel = LocalFolderStore.normalizeRelPath(folderRelPath)
        val uniqueChapters = chapters.distinctBy { it.id }.filter { ch ->
            !isSingleChapterEntryName(ch.url.substringAfterLast('/')) &&
                LocalFolderStore.extractFolderRelPath(manga.url, ch.url) == normFolderRel
        }
        if (uniqueChapters.isEmpty()) {
            return@withContext Outcome.Success(
                movedCount = 0,
                targetFolderRelPath = null,
                folderEmptied = false,
                undoSnapshot = null,
            )
        }

        withLocalChapterMutationLock(manga.url) {
            val mangaDir = fileSystem.getMangaDirectory(manga.url)
                ?: return@withLocalChapterMutationLock Outcome.Failure("Manga directory unavailable")
            executeMoveBatch(
                manga = manga,
                mangaDir = mangaDir,
                chapters = uniqueChapters,
                targetDir = mangaDir,
                targetParentRel = normMangaUrl,
                createdFolderRel = null,
                targetFolderOrder = null,
                sourceFolderCheckOnly = normFolderRel,
            )
        }
    }

    /** 一键撤销刚执行的同作品合集新建 / 移入 / 移出操作。 */
    suspend fun undo(snapshot: UndoSnapshot): Boolean = withContext(Dispatchers.IO) {
        withLocalChapterMutationLock(snapshot.mangaUrl) {
            val mangaDir = fileSystem.getMangaDirectory(snapshot.mangaUrl) ?: return@withLocalChapterMutationLock false
            val normMangaUrl = LocalFolderStore.normalizeRelPath(snapshot.mangaUrl)
            val now = System.currentTimeMillis()
            var succeeded = true

            try {
                // 1. 先恢复被清理的合集目录、外置封面与 LocalFolderStore 元信息
                for (cleaned in snapshot.cleanedFolders) {
                    val subName = cleaned.folderRelPath.removePrefix("$normMangaUrl/")
                    if (subName.isNotBlank() && !subName.contains('/')) {
                        val dir = mangaDir.findFile(subName)?.takeIf { it.isDirectory }
                            ?: mangaDir.createDirectory(subName)
                        if (dir != null && cleaned.coverBytes != null && cleaned.coverBytes.isNotEmpty()) {
                            runCatching {
                                localCoverManager.updateFolderCover(cleaned.folderRelPath, cleaned.coverBytes)
                            }
                        }
                    }
                    val meta = cleaned.folderMeta
                    if (meta != null && localFolderStore != null) {
                        val restoredTs = maxOf(now, meta.customCoverUpdatedAt + 1L)
                        localFolderStore.upsertFull(
                            meta.copy(
                                customCoverUpdatedAt = restoredTs,
                                updatedAt = restoredTs,
                            ),
                        )
                    }
                }

                // 2. 逆向移回每一个章节文件与数据库 URL
                val dbUpdates = ArrayList<ChapterUpdate>(snapshot.movedChapters.size)
                for (rec in snapshot.movedChapters.asReversed()) {
                    val curParentDir = resolveParentDir(mangaDir, normMangaUrl, rec.newParentRel) ?: continue
                    val oldParentDir = ensureParentDir(mangaDir, normMangaUrl, rec.oldParentRel) ?: continue
                    val curFile = curParentDir.findFile(rec.newFileName) ?: continue
                    val movedBack = moveFileBetweenDirs(
                        sourceFile = curFile,
                        sourceParent = curParentDir,
                        targetParent = oldParentDir,
                        targetName = rec.oldFileName,
                    )
                    if (!movedBack) {
                        succeeded = false
                        continue
                    }
                    dbUpdates += ChapterUpdate(
                        id = rec.chapterId,
                        mangaId = snapshot.mangaId,
                        url = rec.oldUrl,
                    )
                    runCatching { LocalPageListCache.invalidateArchive(curFile.uri.toString()) }
                    runCatching { chapterCoverManager.migrateLegacyCover(rec.chapterId, rec.newUrl, rec.oldUrl) }
                }

                if (dbUpdates.isNotEmpty()) {
                    chapterRepository.relocateAll(dbUpdates)
                }

                // 恢复所有章节与合集的原始 custom_order，避免 relocateAll 清零导致撤销后跑到队尾
                if (snapshot.priorCustomOrders.isNotEmpty()) {
                    chapterRepository.updateAll(
                        snapshot.priorCustomOrders.map { (id, order) ->
                            ChapterUpdate(id = id, customOrder = order)
                        },
                    )
                }
                if (snapshot.priorFolderOrders.isNotEmpty() && localFolderStore != null) {
                    for ((rel, order) in snapshot.priorFolderOrders) {
                        localFolderStore.setCustomOrder(snapshot.mangaId, rel, order, now)
                    }
                }

                // 3. 若撤销的是新建合集，清理已空的该目录与 LocalFolderStore 记录
                val createdRel = snapshot.createdFolderRelPath
                if (createdRel != null) {
                    val subName = createdRel.removePrefix("$normMangaUrl/")
                    val createdDir = mangaDir.findFile(subName)?.takeIf { it.isDirectory }
                    if (createdDir != null && isOnlyHousekeepingFiles(createdDir)) {
                        createdDir.listFiles().orEmpty().forEach { runCatching { it.delete() } }
                        runCatching { createdDir.delete() }
                    }
                    localFolderStore?.deleteByRelPath(createdRel)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to undo local folder organization" }
                succeeded = false
            } finally {
                withContext(NonCancellable) {
                    runCatching { localSource()?.refreshMutatedWorks(setOf(snapshot.mangaUrl)) }
                    runCatching { Injekt.get<MiennaSyncService>().markLocalDirtyAndScheduleSync() }
                }
            }
            succeeded
        }
    }

    private suspend fun executeMoveBatch(
        manga: Manga,
        mangaDir: UniFile,
        chapters: List<Chapter>,
        targetDir: UniFile,
        targetParentRel: String,
        createdFolderRel: String?,
        targetFolderOrder: Long?,
        sourceFolderCheckOnly: String?,
    ): Outcome {
        val normMangaUrl = LocalFolderStore.normalizeRelPath(manga.url)
        val allChaptersBefore = chapterRepository.getChapterByMangaId(manga.id)
        val priorCustomOrders = allChaptersBefore.associate { it.id to it.customOrder }
        val priorFolderOrders = localFolderStore?.getByMangaId(manga.id)
            ?.associate { it.folderRelPath to it.customOrder }
            .orEmpty()
        val movedRecords = ArrayList<MovedChapterRecord>(chapters.size)
        val dbUpdates = ArrayList<ChapterUpdate>(chapters.size)
        val touchedSourceFolders = LinkedHashSet<String>()
        sourceFolderCheckOnly?.let(touchedSourceFolders::add)

        try {
            val existingKeys = targetDir.listFiles().orEmpty()
                .mapTo(HashSet()) { chapterImportKey(it.name.orEmpty(), isFile = !it.isDirectory) }

            for (chapter in chapters) {
                val normChapterUrl = LocalFolderStore.normalizeRelPath(chapter.url)
                val relInsideManga = normChapterUrl.removePrefix("$normMangaUrl/")
                if (relInsideManga == normChapterUrl || relInsideManga.isBlank()) continue
                val oldFileName = relInsideManga.substringAfterLast('/')
                val oldSubParent = relInsideManga.substringBeforeLast('/', "")
                val oldParentRel = if (oldSubParent.isEmpty()) normMangaUrl else "$normMangaUrl/$oldSubParent"
                if (oldSubParent.isNotEmpty()) {
                    touchedSourceFolders += oldParentRel
                }
                val sourceParentDir = if (oldSubParent.isEmpty()) {
                    mangaDir
                } else {
                    fileSystem.resolveRelativeFile(mangaDir, oldSubParent)?.takeIf { it.isDirectory }
                } ?: continue
                val sourceFile = sourceParentDir.findFile(oldFileName) ?: continue

                val destName = allocateUniqueName(
                    baseName = oldFileName,
                    isDirectory = sourceFile.isDirectory,
                    existingKeys = existingKeys,
                )
                val movedDirect = moveUniFileDirect(
                    context = context,
                    source = sourceFile,
                    sourceParent = sourceParentDir,
                    targetParent = targetDir,
                    targetName = destName,
                )
                val movedOk = if (movedDirect) {
                    // DocumentsContract.moveDocument 保持原文件名；若因重名分配了新名，移动后再重命名
                    if (destName != oldFileName) {
                        targetDir.findFile(oldFileName)?.renameTo(destName) ?: true
                    } else {
                        true
                    }
                } else {
                    copyAndRemoveFallback(sourceFile, targetDir, destName)
                }
                if (!movedOk) {
                    error("Failed to move chapter $oldFileName")
                }

                val newUrl = "$targetParentRel/$destName"
                movedRecords += MovedChapterRecord(
                    chapterId = chapter.id,
                    oldUrl = chapter.url,
                    newUrl = newUrl,
                    oldParentRel = oldParentRel,
                    newParentRel = targetParentRel,
                    oldFileName = oldFileName,
                    newFileName = destName,
                    movedDirectly = movedDirect,
                )
                dbUpdates += ChapterUpdate(
                    id = chapter.id,
                    mangaId = manga.id,
                    url = newUrl,
                )
                runCatching { LocalPageListCache.invalidateArchive(sourceFile.uri.toString()) }
            }

            if (movedRecords.isEmpty()) {
                return Outcome.Failure("No chapters could be moved")
            }

            // 单次事务原位迁移 chapter.url（100% 保留 chapter.id 与所有关联进度/标记/清单/译名）
            chapterRepository.relocateAll(dbUpdates)
            for (rec in movedRecords) {
                runCatching { chapterCoverManager.migrateLegacyCover(rec.chapterId, rec.oldUrl, rec.newUrl) }
            }

            val now = System.currentTimeMillis()
            if (createdFolderRel != null && localFolderStore != null) {
                localFolderStore.ensureFolder(
                    mangaId = manga.id,
                    folderRelPath = createdFolderRel,
                    originalTitle = createdFolderRel.substringAfterLast('/'),
                    nowMs = now,
                )
                if (targetFolderOrder != null) {
                    localFolderStore.setCustomOrder(
                        mangaId = manga.id,
                        folderRelPath = createdFolderRel,
                        customOrder = targetFolderOrder,
                        nowMs = now,
                    )
                }
            }

            // 同作品内重组严禁让 relocateAll 把 custom_order 归零导致合集/移出项飞到队尾：
            // - 手动排序模式：新合集锚定在目标卡原位、移入合集锚定在目标合集原位、移出合集锚定在来源合集原位；
            // - 非手动排序模式：原样回填每话旧 custom_order，彻底不破坏潜在自定义序。
            preserveOrAnchorCustomOrder(
                manga = manga,
                allChaptersBefore = allChaptersBefore,
                priorCustomOrders = priorCustomOrders,
                movedRecords = movedRecords,
                targetParentRel = targetParentRel,
                createdFolderRel = createdFolderRel,
                sourceFolderCheckOnly = sourceFolderCheckOnly,
                nowMs = now,
            )

            // 检查来源合集是否已被搬空，若空且无未知文件则快照清理
            val cleanedFolders = ArrayList<CleanedFolderRecord>()
            if (touchedSourceFolders.isNotEmpty()) {
                val remainingChapters = chapterRepository.getChapterByMangaId(manga.id)
                val remainingFolders = remainingChapters
                    .mapNotNull { LocalFolderStore.extractFolderRelPath(manga.url, it.url) }
                    .toHashSet()
                for (srcRel in touchedSourceFolders) {
                    if (srcRel == targetParentRel || srcRel in remainingFolders) continue
                    val cleaned = cleanupEmptiedFolder(mangaDir, normMangaUrl, srcRel)
                    if (cleaned != null) {
                        cleanedFolders += cleaned
                    }
                }
            }

            val folderEmptied = sourceFolderCheckOnly != null &&
                cleanedFolders.any { it.folderRelPath == sourceFolderCheckOnly }

            return Outcome.Success(
                movedCount = movedRecords.size,
                targetFolderRelPath = if (folderEmptied) null else targetParentRel.takeIf { it != normMangaUrl },
                folderEmptied = folderEmptied,
                undoSnapshot = UndoSnapshot(
                    mangaId = manga.id,
                    mangaUrl = manga.url,
                    movedChapters = movedRecords,
                    createdFolderRelPath = createdFolderRel,
                    cleanedFolders = cleanedFolders,
                    priorCustomOrders = priorCustomOrders,
                    priorFolderOrders = priorFolderOrders,
                ),
            )
        } catch (e: CancellationException) {
            rollbackForwardMoves(mangaDir, normMangaUrl, movedRecords)
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Local folder organization failed for ${manga.url}" }
            rollbackForwardMoves(mangaDir, normMangaUrl, movedRecords)
            return Outcome.Failure(e.message ?: "Failed to move local chapters")
        } finally {
            withContext(NonCancellable) {
                runCatching { localSource()?.refreshMutatedWorks(setOf(manga.url)) }
                runCatching { Injekt.get<MiennaSyncService>().markLocalDirtyAndScheduleSync() }
            }
        }
    }

    private suspend fun preserveOrAnchorCustomOrder(
        manga: Manga,
        allChaptersBefore: List<Chapter>,
        priorCustomOrders: Map<Long, Long>,
        movedRecords: List<MovedChapterRecord>,
        targetParentRel: String,
        createdFolderRel: String?,
        sourceFolderCheckOnly: String?,
        nowMs: Long,
    ) {
        if (movedRecords.isEmpty()) return
        if (manga.sorting != Manga.CHAPTER_SORTING_CUSTOM) {
            val restoreUpdates = movedRecords.mapNotNull { rec ->
                val oldOrder = priorCustomOrders[rec.chapterId] ?: return@mapNotNull null
                ChapterUpdate(id = rec.chapterId, customOrder = oldOrder)
            }
            if (restoreUpdates.isNotEmpty()) {
                chapterRepository.updateAll(restoreUpdates)
            }
            return
        }

        val movedIds = movedRecords.mapTo(HashSet()) { it.chapterId }
        val newUrlById = movedRecords.associate { it.chapterId to it.newUrl }
        val sortedBefore = allChaptersBefore.sortedWith(getChapterSort(manga))
        val remaining = sortedBefore.filterNot { it.id in movedIds }
        val movedOrdered = movedRecords.mapNotNull { rec ->
            sortedBefore.firstOrNull { it.id == rec.chapterId }
        }
        val normMangaUrl = LocalFolderStore.normalizeRelPath(manga.url)

        val insertIndex = when {
            // 新建合集：锚定在被叠放目标卡（首篇）原本所在的列表位置
            createdFolderRel != null -> {
                val anchorId = movedRecords.first().chapterId
                sortedBefore.takeWhile { it.id != anchorId }.count { it.id !in movedIds }
            }
            // 移入已有合集：紧跟在该合集原有末尾，保持合集在顶层的既有位置不动
            targetParentRel != normMangaUrl -> {
                val lastIdx = remaining.indexOfLast {
                    LocalFolderStore.extractFolderRelPath(manga.url, it.url) == targetParentRel
                }
                if (lastIdx >= 0) lastIdx + 1 else remaining.size
            }
            // 从合集移回顶层：紧跟在来源合集原位（若合集已空则留在合集原来占用的位置）
            sourceFolderCheckOnly != null -> {
                val lastRemainInSource = remaining.indexOfLast {
                    LocalFolderStore.extractFolderRelPath(manga.url, it.url) == sourceFolderCheckOnly
                }
                if (lastRemainInSource >= 0) {
                    lastRemainInSource + 1
                } else {
                    val firstSourceInBefore = sortedBefore.indexOfFirst {
                        LocalFolderStore.extractFolderRelPath(manga.url, it.url) == sourceFolderCheckOnly
                    }
                    if (firstSourceInBefore >= 0) {
                        sortedBefore.take(firstSourceInBefore).count { it.id !in movedIds }
                    } else {
                        remaining.size
                    }
                }
            }
            else -> remaining.size
        }.coerceIn(0, remaining.size)

        val finalList = ArrayList<Chapter>(sortedBefore.size)
        finalList.addAll(remaining.subList(0, insertIndex))
        finalList.addAll(movedOrdered)
        finalList.addAll(remaining.subList(insertIndex, remaining.size))

        chapterRepository.updateAll(
            finalList.mapIndexed { index, ch ->
                ChapterUpdate(id = ch.id, customOrder = (index + 1).toLong())
            },
        )

        val store = localFolderStore ?: return
        val seenFolders = LinkedHashSet<String>()
        var topRank = 0L
        for (ch in finalList) {
            val effectiveUrl = newUrlById[ch.id] ?: ch.url
            val folderRel = LocalFolderStore.extractFolderRelPath(manga.url, effectiveUrl)
            if (folderRel != null) {
                if (seenFolders.add(folderRel)) {
                    topRank += 1L
                    store.setCustomOrder(manga.id, folderRel, topRank, nowMs)
                }
            } else {
                topRank += 1L
            }
        }
    }

    private suspend fun cleanupEmptiedFolder(
        mangaDir: UniFile,
        normMangaUrl: String,
        folderRel: String,
    ): CleanedFolderRecord? {
        val folderMeta = localFolderStore?.getByRelPath(folderRel)
        val coverBytes = runCatching {
            localCoverManager.findFolderCover(folderRel)?.openInputStream()?.use { it.readBytes() }
        }.getOrNull()?.takeIf { it.isNotEmpty() }

        val subName = folderRel.removePrefix("$normMangaUrl/")
        val dir = if (subName.isNotBlank() && !subName.contains('/')) {
            mangaDir.findFile(subName)?.takeIf { it.isDirectory }
        } else {
            null
        }
        if (dir != null && isOnlyHousekeepingFiles(dir)) {
            dir.listFiles().orEmpty().forEach { runCatching { it.delete() } }
            runCatching { dir.delete() }
        }
        localFolderStore?.deleteByRelPath(folderRel)
        return CleanedFolderRecord(
            folderRelPath = folderRel,
            folderMeta = folderMeta,
            coverBytes = coverBytes,
        )
    }

    private fun isOnlyHousekeepingFiles(dir: UniFile): Boolean {
        val children = dir.listFiles() ?: return false
        return children.all { child ->
            if (child.isDirectory) return@all false
            val name = child.name.orEmpty()
            val lower = name.lowercase()
            lower == ".nomedia" ||
                lower == "desktop.ini" ||
                lower == "thumbs.db" ||
                (
                    child.nameWithoutExtension.equals("cover", ignoreCase = true) &&
                        ImageUtil.isImage(name) { child.openInputStream() }
                    )
        }
    }

    private fun resolveParentDir(mangaDir: UniFile, normMangaUrl: String, parentRel: String): UniFile? {
        if (parentRel == normMangaUrl) return mangaDir
        val sub = parentRel.removePrefix("$normMangaUrl/")
        return fileSystem.resolveRelativeFile(mangaDir, sub)?.takeIf { it.isDirectory }
    }

    private fun ensureParentDir(mangaDir: UniFile, normMangaUrl: String, parentRel: String): UniFile? {
        if (parentRel == normMangaUrl) return mangaDir
        val sub = parentRel.removePrefix("$normMangaUrl/")
        return mangaDir.findFile(sub)?.takeIf { it.isDirectory } ?: mangaDir.createDirectory(sub)
    }

    private suspend fun moveFileBetweenDirs(
        sourceFile: UniFile,
        sourceParent: UniFile,
        targetParent: UniFile,
        targetName: String,
    ): Boolean {
        val direct = moveUniFileDirect(context, sourceFile, sourceParent, targetParent, targetName)
        if (direct) {
            val origName = sourceFile.name.orEmpty()
            if (origName.isNotEmpty() && origName != targetName) {
                targetParent.findFile(origName)?.renameTo(targetName)
            }
            return true
        }
        return copyAndRemoveFallback(sourceFile, targetParent, targetName)
    }

    private suspend fun copyAndRemoveFallback(
        sourceFile: UniFile,
        targetParent: UniFile,
        destName: String,
    ): Boolean {
        val temp = if (sourceFile.isDirectory) {
            targetParent.createDirectory(".mihon-fmove-${UUID.randomUUID()}")
        } else {
            targetParent.createFile(".mihon-fmove-${UUID.randomUUID()}.tmp")
        } ?: return false
        return try {
            copyEntry(sourceFile, temp) {}
            if (!temp.renameTo(destName)) {
                deleteRecursively(temp)
                false
            } else {
                deleteRecursively(sourceFile)
                true
            }
        } catch (e: CancellationException) {
            deleteRecursively(temp)
            throw e
        } catch (_: Throwable) {
            deleteRecursively(temp)
            false
        }
    }

    private suspend fun rollbackForwardMoves(
        mangaDir: UniFile,
        normMangaUrl: String,
        movedRecords: List<MovedChapterRecord>,
    ) {
        for (rec in movedRecords.asReversed()) {
            runCatching {
                val curParent = resolveParentDir(mangaDir, normMangaUrl, rec.newParentRel) ?: return@runCatching
                val oldParent = resolveParentDir(mangaDir, normMangaUrl, rec.oldParentRel) ?: return@runCatching
                val curFile = curParent.findFile(rec.newFileName) ?: return@runCatching
                moveFileBetweenDirs(curFile, curParent, oldParent, rec.oldFileName)
            }
        }
    }

    private fun allocateUniqueName(
        baseName: String,
        isDirectory: Boolean,
        existingKeys: MutableSet<String>,
    ): String {
        val initialKey = chapterImportKey(baseName, isFile = !isDirectory)
        if (existingKeys.add(initialKey)) return baseName
        val dot = if (isDirectory) -1 else baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        for (i in 1..999) {
            val candidate = "$stem ($i)$ext"
            val key = chapterImportKey(candidate, isFile = !isDirectory)
            if (existingKeys.add(key)) return candidate
        }
        val fallback = "${System.currentTimeMillis()}_$baseName"
        existingKeys.add(chapterImportKey(fallback, isFile = !isDirectory))
        return fallback
    }

    private fun localSource(): LocalSource? =
        Injekt.get<SourceManager>().get(LocalSource.ID) as? LocalSource
}
