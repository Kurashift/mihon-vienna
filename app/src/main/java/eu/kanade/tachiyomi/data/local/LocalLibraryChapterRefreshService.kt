package eu.kanade.tachiyomi.data.local

import android.content.Context
import eu.kanade.tachiyomi.ui.browse.source.browse.LocalChapterMoveCandidate
import eu.kanade.tachiyomi.ui.browse.source.browse.StoredLocalChapter
import eu.kanade.tachiyomi.ui.browse.source.browse.canRefreshLocalWorkDuringPartialScan
import eu.kanade.tachiyomi.ui.browse.source.browse.detectLocalChapterMoves
import eu.kanade.tachiyomi.ui.browse.source.browse.detectStaleLocalChapterMoves
import eu.kanade.tachiyomi.ui.browse.source.browse.findExactLocalChapterDuplicateGroups
import eu.kanade.tachiyomi.ui.browse.source.browse.mergeExactLocalChapterDuplicates
import eu.kanade.tachiyomi.ui.browse.source.browse.mergeMovedLocalChapter
import eu.kanade.tachiyomi.ui.browse.source.browse.pendingLocalMoveNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalChapterSyncScan
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager
import java.util.Date

enum class LocalChapterRefreshResult {
    UPDATED,
    NO_CHANGES,
    PARTIAL,
    STORAGE_UNAVAILABLE,
    BUSY,
}

/**
 * Coordinates library-wide local chapter reconciliation (move relocation, duplicate merge,
 * confirmed deletion removal, and index commit) so both the local browse screen and the manga
 * detail screen share one serialized, move-safe path.
 */
class LocalLibraryChapterRefreshService(
    private val context: Context,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val networkToLocalManga: NetworkToLocalManga,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val deletionService: LocalEntryDeletionService,
    private val coverManager: LocalChapterCoverManager,
    private val isTransferRunning: () -> Boolean = { LocalChapterTransferJob.isRunning(context) },
) {

    private val refreshMutex = Mutex()

    suspend fun refresh(
        local: LocalSource,
        quiet: Boolean,
        forceObserveMangaUrls: Set<String> = emptySet(),
    ): LocalChapterRefreshResult = withIOContext {
        refreshMutex.withLock {
            try {
                if (deletionService.progress.value != null || isTransferRunning()) {
                    return@withLock LocalChapterRefreshResult.BUSY
                }
                val scan = local.scanChapterChanges(
                    lastSuccessfulBaseDirectoryLastModified = 0L,
                    reuseUnchangedFolders = quiet,
                    forceObserveMangaUrls = forceObserveMangaUrls,
                )
                if (!scan.isRootReadable) return@withLock LocalChapterRefreshResult.STORAGE_UNAVAILABLE
                if (!scan.isReliable) return@withLock LocalChapterRefreshResult.PARTIAL
                if (!local.isCurrentChapterScan(scan) ||
                    deletionService.progress.value != null ||
                    isTransferRunning()
                ) {
                    return@withLock LocalChapterRefreshResult.PARTIAL
                }
                val complete = scan.unavailableMangaUrls.isEmpty()
                if (complete && (scan.changedMangaUrls.isNotEmpty() || scan.removedMangaUrls.isNotEmpty())) {
                    relocateMovedLocalChapters(scan)
                }
                val unconfirmedNames = if (complete) {
                    emptySet()
                } else {
                    pendingLocalMoveNames(
                        scan.previousChapterFileNamesByMangaUrl,
                        scan.chapterFileNamesByMangaUrl,
                    )
                }
                val candidates = scan.changedMangaUrls.filter { url ->
                    // A missing chapter may have moved into one of the unreadable works.
                    complete || canRefreshLocalWorkDuringPartialScan(
                        previous = scan.previousChapterFileNamesByMangaUrl[url].orEmpty(),
                        current = scan.chapterFileNamesByMangaUrl[url].orEmpty(),
                        unconfirmedNames = unconfirmedNames,
                    )
                }
                val semaphore = Semaphore(LOCAL_REFRESH_CONCURRENCY)
                val successful = coroutineScope {
                    candidates.map { url ->
                        async {
                            semaphore.withPermit {
                                val manga = mangaRepository.getMangaByUrlAndSourceId(url, LocalSource.ID)
                                if (manga == null || updateMangaFromRemote(
                                        source = local,
                                        manga = manga,
                                        fetchChapters = true,
                                        localScan = scan,
                                    ).isSuccess
                                ) {
                                    url
                                } else {
                                    null
                                }
                            }
                        }
                    }.awaitAll().filterNotNull().toSet()
                }
                val removed = if (complete) scan.removedMangaUrls else emptySet()
                if (deletionService.progress.value != null || isTransferRunning()) {
                    return@withLock LocalChapterRefreshResult.PARTIAL
                }
                val commit = local.commitChapterRefresh(scan, successful, removed)
                    ?: return@withLock LocalChapterRefreshResult.PARTIAL
                when {
                    !commit.indexSaved || !complete || successful.size != scan.changedMangaUrls.size ->
                        LocalChapterRefreshResult.PARTIAL
                    commit.changed -> LocalChapterRefreshResult.UPDATED
                    else -> LocalChapterRefreshResult.NO_CHANGES
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Local library refresh failed" }
                LocalChapterRefreshResult.PARTIAL
            }
        }
    }

    private suspend fun relocateMovedLocalChapters(scan: LocalChapterSyncScan) {
        val mangaUrlById = mangaRepository.getMangaIdsBySourceId(LocalSource.ID)
            .entries.associate { (url, id) -> id to url }
        if (mangaUrlById.isEmpty()) return
        val mangaByUrl = mutableMapOf<String, Manga>()
        val allStoredChapters = chapterRepository
            .getChaptersByMangaIds(mangaUrlById.keys.toList())
        val historyByMangaId = mutableMapOf<Long, Map<Long, Date?>>()
        suspend fun readAt(mangaId: Long, chapterId: Long): Date? {
            val histories = historyByMangaId[mangaId] ?: historyRepository
                .getHistoryByMangaId(mangaId)
                .associate { it.chapterId to it.readAt }
                .also { historyByMangaId[mangaId] = it }
            return histories[chapterId]
        }

        val duplicateGroups = findExactLocalChapterDuplicateGroups(allStoredChapters)
        duplicateGroups.forEach { duplicates ->
            val keeper = duplicates.minBy(Chapter::id)
            val preferredProgressId = duplicates
                .mapNotNull { chapter -> readAt(chapter.mangaId, chapter.id)?.let { it to chapter.id } }
                .maxByOrNull { it.first }
                ?.second
            val merged = mergeExactLocalChapterDuplicates(duplicates, preferredProgressId)
            // 漫画可能已被删除（比如本地文件刚被清理掉），拿不到就跳过这组，
            // 否则 awaitAsOne 会抛 "ResultSet returned null"。
            runCatching { mangaRepository.getMangaById(keeper.mangaId) }
                .getOrNull() ?: return@forEach
            duplicates.filterNot { it.id == keeper.id }.forEach { duplicate ->
                coverManager.copyCustomCover(keeper.id, duplicate.id)
                chapterRepository.mergeRelocatedChapter(merged, duplicate.id)
                coverManager.deleteCustomCover(duplicate.id)
            }
        }

        if (scan.chapterFileNamesByMangaUrl.isEmpty()) return
        val duplicateIds = duplicateGroups.flatMap { group ->
            val keeperId = group.minOf(Chapter::id)
            group.map(Chapter::id).filterNot { it == keeperId }
        }.toHashSet()
        val storedChapters = allStoredChapters
            .filterNot { it.id in duplicateIds }
            .mapNotNull { chapter ->
                val mangaUrl = mangaUrlById[chapter.mangaId] ?: return@mapNotNull null
                StoredLocalChapter(
                    chapterId = chapter.id,
                    mangaId = chapter.mangaId,
                    mangaUrl = mangaUrl,
                    fileName = chapter.url.substringAfter('/', chapter.url),
                )
            }
        val candidates = (
            detectLocalChapterMoves(
                storedChapters = storedChapters,
                previousFileNamesByMangaUrl = scan.previousChapterFileNamesByMangaUrl,
                currentFileNamesByMangaUrl = scan.chapterFileNamesByMangaUrl,
            ) + detectStaleLocalChapterMoves(
                storedChapters = storedChapters,
                currentFileNamesByMangaUrl = scan.chapterFileNamesByMangaUrl,
            )
            ).distinctBy(LocalChapterMoveCandidate::chapterId)
        if (candidates.isEmpty()) return

        candidates.forEach { candidate ->
            val targetManga = mangaByUrl[candidate.newMangaUrl] ?: (
                mangaRepository.getMangaByUrlAndSourceId(candidate.newMangaUrl, LocalSource.ID)
                    ?: networkToLocalManga(
                        Manga.create().copy(
                            source = LocalSource.ID,
                            url = candidate.newMangaUrl,
                            title = candidate.newMangaUrl,
                        ),
                    )
                ).also { mangaByUrl[candidate.newMangaUrl] = it }
            val oldChapterUrl = "${candidate.oldMangaUrl}/${candidate.fileName}"
            val newChapterUrl = "${candidate.newMangaUrl}/${candidate.fileName}"
            val chapter = chapterRepository.getChapterById(candidate.chapterId) ?: return@forEach
            val duplicate = candidate.duplicateChapterId
                ?.let { chapterRepository.getChapterById(it) }
                ?.takeIf { it.mangaId == targetManga.id && it.url == newChapterUrl }
            if (duplicate != null) {
                // Keep both files until the database transaction succeeds. A failed merge must
                // not delete the duplicate chapter's only custom cover.
                coverManager.copyCustomCover(chapter.id, duplicate.id)
            }
            coverManager.migrateLegacyCover(
                chapterId = candidate.chapterId,
                oldChapterUrl = oldChapterUrl,
                newChapterUrl = newChapterUrl,
            )
            if (duplicate == null) {
                chapterRepository.relocateAll(
                    listOf(
                        ChapterUpdate(
                            id = candidate.chapterId,
                            mangaId = targetManga.id,
                            url = newChapterUrl,
                        ),
                    ),
                )
            } else {
                val oldReadAt = readAt(chapter.mangaId, chapter.id)
                val duplicateReadAt = readAt(duplicate.mangaId, duplicate.id)
                chapterRepository.mergeRelocatedChapter(
                    chapterUpdate = mergeMovedLocalChapter(
                        chapter = chapter,
                        duplicate = duplicate,
                        targetMangaId = targetManga.id,
                        targetUrl = newChapterUrl,
                        preferDuplicateProgress = duplicateReadAt != null &&
                            (oldReadAt == null || duplicateReadAt.after(oldReadAt)),
                    ),
                    duplicateChapterId = duplicate.id,
                )
                coverManager.deleteCustomCover(duplicate.id)
            }
        }
    }

    companion object {
        private const val LOCAL_REFRESH_CONCURRENCY = 6
    }
}
