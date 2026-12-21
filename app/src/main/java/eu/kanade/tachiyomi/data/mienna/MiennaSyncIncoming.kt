package eu.kanade.tachiyomi.data.mienna

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.MangaCoverUpdate
import eu.kanade.tachiyomi.data.manga.MangaCoverUpdateStore
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.data.manga.RandomSelectionCooldown
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.PermanentReadingRecord
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Collections
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

internal data class PullApplyStats(
    val worksUpdated: Int,
    val chaptersUpdated: Int,
    val translationsUpdated: Int,
    val marksUpdated: Int,
    val collectionsUpdated: Int,
    val coversUpdated: Int,
    val failedCoverDownloads: Int = 0,
    val unmatchedDetails: List<UnmatchedSyncItem>,
)

internal suspend fun MiennaSyncService.applyIncomingState(
    allMangas: List<Manga>,
    mangaById: Map<Long, Manga>,
    allChapters: List<Chapter>,
    historyByChapterId: Map<Long, ChapterHistorySummary>,
    serverWorks: List<ServerWorkSnapshot>,
    serverFolders: List<ServerFolderSnapshot> = emptyList(),
    serverChapters: List<ServerChapterSnapshot>,
    serverMarks: List<MarkSyncRecord>,
    serverCollections: List<CollectionSyncRecord>,
    serverCollectionItems: List<CollectionItemSyncRecord>,
    serverDurations: List<DurationBucketSyncRecord>,
    serverPersonalLists: List<PersonalListSyncRecord>,
    serverPersonalListItems: List<PersonalListItemSyncRecord>,
    serverLedgerRecords: List<ReadingLedgerSyncRecord>,
    serverRandomCooldowns: List<RandomCooldownSyncRecord>,
    coverDownloader: (String) -> ByteArray?,
): PullApplyStats {
    val unmatched = ArrayList<UnmatchedSyncItem>()

    // 先合并永久阅读账本（含更高版本的显式未读 / 完成态与跨端累计时长），再合并章节表，
    // 避免对端旧章节的 is_read=true 在触发器中把本机显式未读顶回已读并递增版本号。
    importServerLedgerRecords(serverLedgerRecords)
    val freshPermanentRecords = runCatching {
        historyRepository.exportPermanentRecords()
    }.getOrDefault(emptyList())
    val explicitUnreadRelPaths = extractExplicitUnreadLocalRelPaths(freshPermanentRecords)
    val freshChapters = allMangas.keysChunkedLoadChapters()
    val freshHistoryByChapterId = loadHistoryByChapterId(
        allMangas,
        freshChapters,
        freshPermanentRecords,
    )

    val workApply = applyServerWorks(
        localMangas = allMangas,
        serverWorks = serverWorks,
        coverDownloader = coverDownloader,
        unmatched = unmatched,
    )
    val folderApply = applyServerFolders(
        mangaLookup = workApply.lookupByKey,
        serverFolders = serverFolders,
        coverDownloader = coverDownloader,
    )
    val chapterApply = applyServerChapters(
        localChapters = freshChapters,
        mangaById = mangaById,
        workIdentityIndex = workApply.syncUidByMangaId,
        historyByChapterId = freshHistoryByChapterId,
        serverChapters = serverChapters,
        explicitUnreadRelPaths = explicitUnreadRelPaths,
        coverDownloader = coverDownloader,
        unmatched = unmatched,
    )
    val worksUpdated = workApply.updatedCount + folderApply.updatedCount
    val chaptersUpdated = chapterApply.updatedCount
    val translationsUpdated = chapterApply.translationsUpdated + folderApply.translationsUpdated
    val matchedMangaByKey = workApply.lookupByKey
    val matchedChapterByKey = chapterApply.lookupByKey
    val coversUpdated = workApply.coversUpdated + folderApply.coversUpdated + chapterApply.coversUpdated
    val failedCoverDownloads =
        workApply.failedCoverDownloads + folderApply.failedCoverDownloads + chapterApply.failedCoverDownloads
    val marksUpdated = applyServerMarks(
        serverMarks = serverMarks,
        mangaById = mangaById,
        chapterLookup = matchedChapterByKey,
        allChapters = freshChapters,
        hasStructuredPersonalListItems = serverPersonalListItems.isNotEmpty(),
    )
    val personalListsUpdated = applyServerPersonalLists(
        serverPersonalLists = serverPersonalLists,
        serverPersonalListItems = serverPersonalListItems,
        mangaById = mangaById,
        mangaLookup = matchedMangaByKey,
        chapterLookup = matchedChapterByKey,
    )
    val collectionsUpdated = applyServerCollections(
        serverCollections = serverCollections,
        serverCollectionItems = serverCollectionItems,
        allMangas = allMangas,
        mangaLookup = matchedMangaByKey,
    )
    applyServerDurations(
        serverDurations = serverDurations,
        chapterLookup = matchedChapterByKey,
        historyByChapterId = freshHistoryByChapterId,
    )
    applyServerLedgerHiddenMarks(
        serverLedgerRecords = serverLedgerRecords,
        chapterLookup = matchedChapterByKey,
        historyByChapterId = freshHistoryByChapterId,
    )
    applyServerRandomCooldowns(
        serverRandomCooldowns = serverRandomCooldowns,
        mangaLookup = matchedMangaByKey,
    )

    return PullApplyStats(
        worksUpdated = worksUpdated,
        chaptersUpdated = chaptersUpdated,
        translationsUpdated = translationsUpdated,
        marksUpdated = marksUpdated + personalListsUpdated,
        collectionsUpdated = collectionsUpdated,
        coversUpdated = coversUpdated,
        failedCoverDownloads = failedCoverDownloads,
        unmatchedDetails = unmatched,
    )
}

internal data class FolderApplyResult(
    val updatedCount: Int,
    val translationsUpdated: Int,
    val coversUpdated: Int,
    val failedCoverDownloads: Int,
)

internal suspend fun MiennaSyncService.applyServerFolders(
    mangaLookup: Map<String, List<Manga>>,
    serverFolders: List<ServerFolderSnapshot>,
    coverDownloader: (String) -> ByteArray?,
): FolderApplyResult {
    val store = localFolderStore ?: return FolderApplyResult(0, 0, 0, 0)
    if (serverFolders.isEmpty()) return FolderApplyResult(0, 0, 0, 0)

    val now = System.currentTimeMillis()
    val localSource = sourceManager?.get(LocalSource.ID) as? LocalSource
    var updatedCount = 0
    var translationsUpdated = 0
    var coversUpdated = 0
    var failedCoverDownloads = 0

    for (sf in serverFolders) {
        if (sf.deletedAt != null) continue
        val normRel = MiennaSyncMapper.normalizeRelPath(sf.relPath)
        val slashIdx = normRel.indexOf('/')
        if (slashIdx <= 0) continue
        val workRel = normRel.substring(0, slashIdx)
        val folderName = normRel.substring(slashIdx + 1)

        val targetManga = mangaLookup["rel:$workRel"]?.firstOrNull { it.source == LocalSource.ID }
            ?: sf.workSyncUid.takeIf { it.isNotEmpty() }?.let { uid ->
                mangaLookup["uid:$uid"]?.firstOrNull { it.source == LocalSource.ID }
            }
            ?: continue

        val local = store.getByRelPath(normRel)
        val remoteRowTs = MiennaSyncMapper.clampRemoteTs(sf.updatedAt, now)
        val remoteTitleTs = MiennaSyncMapper.clampRemoteTs(
            sf.titleUpdatedAt.takeIf { it > 0L } ?: remoteRowTs,
            now,
        )
        val effLocalTitleTs = local?.let { if (it.titleUpdatedAt > 0L) it.titleUpdatedAt else it.updatedAt } ?: 0L

        val localTrans = local?.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        val remoteTrans = sf.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        var changed = false

        val (mergedTrans, mergedTitleTs) = when {
            localTrans == null && remoteTrans != null -> {
                changed = true
                translationsUpdated += 1
                remoteTrans to maxOf(effLocalTitleTs, remoteTitleTs)
            }
            localTrans != null &&
                remoteTrans != null &&
                remoteTitleTs > effLocalTitleTs &&
                localTrans != remoteTrans -> {
                changed = true
                translationsUpdated += 1
                remoteTrans to remoteTitleTs
            }
            else -> localTrans to effLocalTitleTs
        }

        val remoteCoverHash = sf.customCoverHash?.trim()?.takeIf { it.isNotEmpty() }
        val remoteCoverRel = sf.coverSourceChapterRel?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf {
            it.isNotEmpty()
        }
        val remoteCoverPage = sf.coverSourcePageIndex?.takeIf { it >= 0L }
        val remoteCoverTs = MiennaSyncMapper.clampRemoteTs(sf.customCoverUpdatedAt, now)
        val hasRemoteCover = remoteCoverHash != null || (remoteCoverRel != null && remoteCoverPage != null)
        val localCoverTs = local?.customCoverUpdatedAt ?: 0L

        var mergedCoverHash = local?.customCoverHash
        var mergedCoverRel = local?.coverSourceChapterRel
        var mergedCoverPage = local?.coverSourcePageIndex
        var mergedCoverTs = localCoverTs

        if (hasRemoteCover && remoteCoverTs > localCoverTs) {
            var bytes: ByteArray? = null
            if (remoteCoverRel != null && remoteCoverPage != null && localSource != null) {
                bytes = runCatching {
                    localSource.extractChapterPageBytes(remoteCoverRel, remoteCoverPage.toInt())
                }.getOrNull()
            }
            if (bytes == null && remoteCoverHash != null) {
                bytes = runCatching { coverDownloader(remoteCoverHash) }.getOrNull()
            }
            if (bytes != null && bytes.isNotEmpty()) {
                runCatching { localCoverManager?.updateFolderCover(normRel, bytes) }
                mergedCoverHash = remoteCoverHash
                mergedCoverRel = remoteCoverRel
                mergedCoverPage = remoteCoverPage
                mergedCoverTs = remoteCoverTs
                changed = true
                coversUpdated += 1
            } else {
                failedCoverDownloads += 1
            }
        } else if (!hasRemoteCover && remoteCoverTs > 0L && remoteCoverTs > localCoverTs) {
            runCatching { localCoverManager?.deleteFolderCover(normRel) }
            if (mergedCoverHash != null || mergedCoverRel != null || mergedCoverTs > 0L) {
                mergedCoverHash = null
                mergedCoverRel = null
                mergedCoverPage = null
                mergedCoverTs = remoteCoverTs
                changed = true
                coversUpdated += 1
            }
        }

        val remoteOrderTs = MiennaSyncMapper.clampRemoteTs(sf.customOrderUpdatedAt, now)
        val localOrder = local?.customOrder ?: 0L
        val localOrderTs = local?.customOrderUpdatedAt ?: 0L
        val (mergedOrder, mergedOrderTs) = when {
            remoteOrderTs > localOrderTs -> {
                if (sf.customOrder != localOrder) changed = true
                sf.customOrder to remoteOrderTs
            }
            sf.customOrder > 0L && localOrder == 0L && localOrderTs == 0L -> {
                changed = true
                sf.customOrder to maxOf(remoteOrderTs, remoteRowTs)
            }
            else -> localOrder to localOrderTs
        }

        if (changed || local == null) {
            store.upsertFull(
                LocalFolder(
                    id = local?.id ?: 0L,
                    mangaId = targetManga.id,
                    folderRelPath = normRel,
                    originalTitle = sf.originalTitle.ifBlank { folderName },
                    translatedTitle = mergedTrans,
                    titleUpdatedAt = mergedTitleTs,
                    customCoverHash = mergedCoverHash,
                    coverSourceChapterRel = mergedCoverRel,
                    coverSourcePageIndex = mergedCoverPage,
                    customCoverUpdatedAt = mergedCoverTs,
                    customOrder = mergedOrder,
                    customOrderUpdatedAt = mergedOrderTs,
                    updatedAt = maxOf(local?.updatedAt ?: 0L, remoteRowTs, mergedTitleTs, mergedCoverTs, mergedOrderTs),
                ),
            )
            if (changed) updatedCount += 1
        }
    }

    return FolderApplyResult(
        updatedCount = updatedCount,
        translationsUpdated = translationsUpdated,
        coversUpdated = coversUpdated,
        failedCoverDownloads = failedCoverDownloads,
    )
}

internal data class WorkApplyResult(
    val updatedCount: Int,
    val coversUpdated: Int,
    val failedCoverDownloads: Int,
    val syncUidByMangaId: Map<Long, String>,
    val lookupByKey: Map<String, List<Manga>>,
)

internal suspend fun MiennaSyncService.applyServerWorks(
    localMangas: List<Manga>,
    serverWorks: List<ServerWorkSnapshot>,
    coverDownloader: (String) -> ByteArray?,
    unmatched: MutableList<UnmatchedSyncItem>,
): WorkApplyResult {
    val byKey = HashMap<String, MutableList<Manga>>()
    for (manga in localMangas) {
        val identity = resolveMangaIdentity(manga)
        if (identity != null) {
            if (identity.syncUid.isNotEmpty()) {
                byKey.getOrPut("uid:${identity.syncUid}") { mutableListOf() }.add(manga)
            }
            if (identity.relPath.isNotEmpty()) {
                byKey.getOrPut("rel:${identity.relPath}") { mutableListOf() }.add(manga)
            }
        }
    }
    if (serverWorks.isEmpty() || localMangas.isEmpty()) {
        return WorkApplyResult(0, 0, 0, emptyMap(), byKey)
    }

    val now = System.currentTimeMillis()
    val updates = ArrayList<MangaUpdate>()
    val matchedMangaSyncUid = HashMap<Long, String>()
    var coversUpdated = 0
    var failedCoverDownloads = 0

    for (sw in serverWorks) {
        if (sw.deletedAt != null) continue
        val normRel = MiennaSyncMapper.normalizeRelPath(sw.relPath)
        val candidates = LinkedHashSet<Manga>()
        if (sw.syncUid.isNotEmpty()) {
            byKey["uid:${sw.syncUid}"]?.let(candidates::addAll)
        }
        if (normRel.isNotEmpty()) {
            byKey["rel:$normRel"]?.let(candidates::addAll)
        }
        if (candidates.isEmpty()) {
            unmatched.add(
                UnmatchedSyncItem(
                    kind = "work",
                    relPath = normRel,
                    syncUid = sw.syncUid.ifEmpty { null },
                    reason = "手机端未找到对应相对路径的作品",
                ),
            )
            continue
        }

        for (manga in candidates) {
            if (sw.syncUid.isNotEmpty()) {
                matchedMangaSyncUid[manga.id] = sw.syncUid
                byKey.getOrPut("uid:${sw.syncUid}") { mutableListOf() }.add(manga)
            }
            val localUpdatedMs = maxOf(
                MiennaSyncMapper.normalizeToMillis(manga.favoriteModifiedAt ?: 0L),
                MiennaSyncMapper.normalizeToMillis(manga.lastModifiedAt),
            )
            val nextFav = if (sw.updatedAt > localUpdatedMs && sw.favorite != manga.favorite) {
                sw.favorite
            } else {
                null
            }
            val nextNotes = if (
                sw.notes.isNotBlank() &&
                (manga.notes.isBlank() || (sw.updatedAt > localUpdatedMs && sw.notes != manga.notes))
            ) {
                sw.notes
            } else {
                null
            }
            val nextTitle = if (manga.source == MiennaLanSource.ID) {
                val serverDisplay = sw.translatedTitle?.trim()?.takeIf { it.isNotEmpty() } ?: sw.originalTitle
                if (serverDisplay.isNotBlank() && serverDisplay != manga.title && sw.updatedAt > localUpdatedMs) {
                    serverDisplay
                } else {
                    null
                }
            } else {
                null
            }

            var workingMemo = manga.memo
            var memoChanged = false
            if (sw.syncUid.isNotEmpty()) {
                MiennaSyncMapper.withMiennaIdentity(workingMemo, sw.syncUid, normRel)?.let {
                    workingMemo = it
                    memoChanged = true
                }
            }

            // 同步更早的有效导入时间，帮助手机与电脑「导入日期」顺序收敛一致
            val clampedRemoteDateAdded = MiennaSyncMapper.clampRemoteTs(sw.dateAdded, now)
            val nextDateAdded = if (
                clampedRemoteDateAdded > 0L &&
                (manga.dateAdded <= 0L || clampedRemoteDateAdded < manga.dateAdded)
            ) {
                clampedRemoteDateAdded
            } else {
                null
            }

            // 同步作品主自定义封面（支持云端封面拉取、零字节页指针本地抽图兜底，以及显式还原默认封面）
            var nextThumbnailUrl: String? = null
            var nextCoverLastModified: Long? = null
            val remoteHash = sw.customCoverHash?.trim().orEmpty()
            val remoteHasPointer =
                !sw.coverSourceChapterRel.isNullOrBlank() && (sw.coverSourcePageIndex ?: -1L) >= 0L
            val localCoverAt = MiennaSyncMapper.latestCoverMutationAt(workingMemo)
            val localCoverHash = MiennaSyncMapper.readMemoString(
                workingMemo,
                MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_HASH,
            )
            if (manga.source == LocalSource.ID && localCoverManager != null) {
                val localSource = sourceManager?.get(LocalSource.ID) as? LocalSource
                val coverDecision = MiennaSyncMapper.resolveRemoteCoverDecision(
                    localCoverAtMs = localCoverAt,
                    localCoverHash = localCoverHash,
                    remoteCoverAtMs = sw.customCoverUpdatedAt,
                    remoteCoverHash = remoteHash,
                    remoteHasPagePointer = remoteHasPointer,
                    nowMs = now,
                )
                val clampedCoverTs = MiennaSyncMapper.clampRemoteTs(sw.customCoverUpdatedAt, now)
                when (coverDecision) {
                    RemoteCoverDecision.APPLY -> {
                        val downloaded = if (remoteHash.length >= 16) {
                            runCatching { coverDownloader(remoteHash) }.getOrNull()
                        } else {
                            null
                        }
                        val resolvedBytes = downloaded?.takeIf { it.isNotEmpty() }
                            ?: if (remoteHasPointer && localSource != null) {
                                runCatching {
                                    localSource.extractChapterPageBytes(
                                        chapterUrl = MiennaSyncMapper.normalizeRelPath(
                                            sw.coverSourceChapterRel.orEmpty(),
                                        ),
                                        pageIndex = (sw.coverSourcePageIndex ?: 0L).toInt(),
                                    )
                                }.getOrNull()?.takeIf { it.isNotEmpty() }
                            } else {
                                null
                            }
                        if (resolvedBytes != null) {
                            val coverUri = runCatching {
                                localCoverManager?.update(manga.toSManga(), ByteArrayInputStream(resolvedBytes))
                                    ?.uri?.toString()
                            }.getOrNull()
                            if (coverUri != null) {
                                runCatching { coverCache?.deleteCustomCover(manga.id) }
                                runCatching { localSource?.refreshMangaCover(manga.url, coverUri) }
                                coverUpdateStore?.publish(manga.id, MangaCoverUpdate(coverUri, clampedCoverTs))
                                nextThumbnailUrl = coverUri
                                nextCoverLastModified = clampedCoverTs
                                workingMemo = MiennaSyncMapper.withCustomCoverMeta(
                                    memo = workingMemo,
                                    updatedAtMs = clampedCoverTs,
                                    coverHash = remoteHash.takeIf { it.length >= 16 },
                                    sourceChapterRel = sw.coverSourceChapterRel,
                                    sourcePageIndex = sw.coverSourcePageIndex,
                                )
                                memoChanged = true
                                coversUpdated++
                            } else {
                                failedCoverDownloads++
                            }
                        } else {
                            // 绝不把未真正落盘成功的 hash/时间戳写入 memo，避免毒化 LWW 导致永不重试
                            failedCoverDownloads++
                        }
                    }
                    RemoteCoverDecision.RESET -> {
                        runCatching { coverCache?.deleteCustomCover(manga.id) }
                        val restoredUri = runCatching {
                            localSource?.resetMangaCoverToDefault(manga.url)
                        }.getOrNull()
                        if (restoredUri != null) {
                            coverUpdateStore?.publish(manga.id, MangaCoverUpdate(restoredUri, clampedCoverTs))
                            nextThumbnailUrl = restoredUri
                        }
                        nextCoverLastModified = clampedCoverTs
                        workingMemo = MiennaSyncMapper.withCustomCoverReset(workingMemo, clampedCoverTs)
                        memoChanged = true
                        coversUpdated++
                    }
                    RemoteCoverDecision.SKIP -> Unit
                }
            }

            // 同步作品详情篇目排序/显示偏好（仅修改 sorting / dir / display 位，保留筛选位）
            var nextChapterFlags: Long? = null
            val remoteChapterPrefsTs = MiennaSyncMapper.clampRemoteTs(sw.chapterPrefsUpdatedAt, now)
            if (remoteChapterPrefsTs > 0L &&
                (sw.chapterSortMode != null || sw.chapterSortDir != null || sw.chapterDisplayMode != null)
            ) {
                val localChapterPrefsAt = MiennaSyncMapper.readMemoLong(
                    workingMemo,
                    MiennaSyncMapper.MEMO_KEY_CHAPTER_PREFS_AT,
                ) ?: 0L
                if (remoteChapterPrefsTs > localChapterPrefsAt) {
                    val mergedFlags = MiennaSyncMapper.applyMiennaChapterPrefsToFlags(
                        existingFlags = manga.chapterFlags,
                        sortMode = sw.chapterSortMode,
                        sortDir = sw.chapterSortDir,
                        displayMode = sw.chapterDisplayMode,
                    )
                    if (mergedFlags != manga.chapterFlags) {
                        nextChapterFlags = mergedFlags
                    }
                    workingMemo = MiennaSyncMapper.withMemoLong(
                        workingMemo,
                        MiennaSyncMapper.MEMO_KEY_CHAPTER_PREFS_AT,
                        remoteChapterPrefsTs,
                    )
                    memoChanged = true
                }
            }

            if (
                nextFav != null ||
                nextNotes != null ||
                nextTitle != null ||
                nextDateAdded != null ||
                nextChapterFlags != null ||
                nextThumbnailUrl != null ||
                nextCoverLastModified != null ||
                memoChanged
            ) {
                updates.add(
                    MangaUpdate(
                        id = manga.id,
                        favorite = nextFav,
                        notes = nextNotes,
                        title = nextTitle,
                        dateAdded = nextDateAdded,
                        chapterFlags = nextChapterFlags,
                        thumbnailUrl = nextThumbnailUrl,
                        coverLastModified = nextCoverLastModified,
                        memo = if (memoChanged) workingMemo else null,
                    ),
                )
            }
        }
    }

    if (updates.isNotEmpty()) {
        mangaRepository.updateAll(updates)
    }
    return WorkApplyResult(updates.size, coversUpdated, failedCoverDownloads, matchedMangaSyncUid, byKey)
}

internal data class ChapterApplyResult(
    val updatedCount: Int,
    val translationsUpdated: Int,
    val coversUpdated: Int,
    val failedCoverDownloads: Int,
    val lookupByKey: Map<String, List<Chapter>>,
)

internal suspend fun MiennaSyncService.applyServerChapters(
    localChapters: List<Chapter>,
    mangaById: Map<Long, Manga>,
    workIdentityIndex: Map<Long, String>,
    historyByChapterId: Map<Long, ChapterHistorySummary>,
    serverChapters: List<ServerChapterSnapshot>,
    explicitUnreadRelPaths: Set<String>,
    coverDownloader: (String) -> ByteArray?,
    unmatched: MutableList<UnmatchedSyncItem>,
): ChapterApplyResult {
    val byKey = HashMap<String, MutableList<Chapter>>()
    for (chapter in localChapters) {
        val parent = mangaById[chapter.mangaId] ?: continue
        val identity = resolveChapterIdentity(chapter, parent)
        if (identity != null) {
            if (identity.syncUid.isNotEmpty()) {
                byKey.getOrPut("uid:${identity.syncUid}") { mutableListOf() }.add(chapter)
            }
            if (identity.relPath.isNotEmpty()) {
                byKey.getOrPut("rel:${identity.relPath}") { mutableListOf() }.add(chapter)
            }
        }
    }
    if (serverChapters.isEmpty() || localChapters.isEmpty()) {
        return ChapterApplyResult(0, 0, 0, 0, byKey)
    }

    val chapterUpdates = ArrayList<ChapterUpdate>()
    val historyUpdates = ArrayList<HistoryUpdate>()
    val historyIdsToHide = LinkedHashSet<Long>()
    var translationsUpdated = 0
    var coversUpdated = 0
    var failedCoverDownloads = 0

    for (sc in serverChapters) {
        if (sc.deletedAt != null) continue
        val normRel = MiennaSyncMapper.normalizeRelPath(sc.relPath)
        val candidates = LinkedHashSet<Chapter>()
        if (sc.syncUid.isNotEmpty()) {
            byKey["uid:${sc.syncUid}"]?.let(candidates::addAll)
        }
        if (normRel.isNotEmpty()) {
            byKey["rel:$normRel"]?.let(candidates::addAll)
        }
        if (candidates.isEmpty()) {
            unmatched.add(
                UnmatchedSyncItem(
                    kind = "chapter",
                    relPath = normRel,
                    syncUid = sc.syncUid.ifEmpty { null },
                    reason = "手机端未找到对应相对路径的篇目",
                ),
            )
            continue
        }

        for (chapter in candidates) {
            if (sc.syncUid.isNotEmpty()) {
                byKey.getOrPut("uid:${sc.syncUid}") { mutableListOf() }.add(chapter)
            }
            val hist = historyByChapterId[chapter.id]
            val localLastReadAt = maxOf(hist?.lastReadAt ?: 0L, chapter.markedReadAt)
            val localUpdatedMs = maxOf(
                MiennaSyncMapper.normalizeToMillis(chapter.lastModifiedAt),
                localLastReadAt,
            )
            val parent = mangaById[chapter.mangaId]
            val localRelNorm = if (parent?.source == LocalSource.ID) {
                MiennaSyncMapper.normalizeRelPath(chapter.url)
            } else {
                ""
            }
            val isExplicitUnread = (normRel.isNotEmpty() && normRel in explicitUnreadRelPaths) ||
                (localRelNorm.isNotEmpty() && localRelNorm in explicitUnreadRelPaths)
            val decision = MiennaSyncMapper.resolveChapterMerge(
                local = LocalChapterSnapshot(
                    read = chapter.read,
                    lastPageRead = chapter.lastPageRead,
                    totalPages = chapter.totalPages,
                    translatedName = chapter.translatedName,
                    lastReadAtMs = localLastReadAt,
                    updatedAtMs = localUpdatedMs,
                    bookmark = chapter.bookmark,
                    historyHidden = hist?.hidden ?: false,
                    explicitUnread = isExplicitUnread,
                ),
                server = sc,
            )
            var workingChapterMemo = chapter.memo
            var chapterMemoChanged = false
            if (sc.syncUid.isNotEmpty()) {
                MiennaSyncMapper.withMiennaIdentity(workingChapterMemo, sc.syncUid, normRel)?.let {
                    workingChapterMemo = it
                    chapterMemoChanged = true
                }
            }

            // 按需拉取自定义篇目封面（支持本地页指针抽图兜底与显式还原默认），并在落盘后递增 version 立即刷新界面
            var bumpedVersion: Long? = null
            val remoteHash = sc.customCoverHash?.trim().orEmpty()
            val remoteHasPagePtr = (sc.coverSourcePageIndex ?: -1L) >= 0L
            val localChapterCoverAt = MiennaSyncMapper.latestCoverMutationAt(workingChapterMemo)
            if (parent?.source == LocalSource.ID && sc.customCoverUpdatedAt > 0L) {
                val localSource = sourceManager?.get(LocalSource.ID) as? LocalSource
                val existingBytes = localChapterCoverManager.exportCustom(chapter.id)
                val localHash = existingBytes?.let(MiennaSyncMapper::sha256Hex)
                    ?: MiennaSyncMapper.readMemoString(
                        workingChapterMemo,
                        MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_HASH,
                    )
                val effectiveLocalCoverAt = if (existingBytes != null) {
                    maxOf(localChapterCoverAt, localUpdatedMs)
                } else {
                    localChapterCoverAt
                }
                val chCoverDecision = MiennaSyncMapper.resolveRemoteCoverDecision(
                    localCoverAtMs = effectiveLocalCoverAt,
                    localCoverHash = localHash,
                    remoteCoverAtMs = sc.customCoverUpdatedAt,
                    remoteCoverHash = remoteHash,
                    remoteHasPagePointer = remoteHasPagePtr,
                )
                val clampedCoverTs = MiennaSyncMapper.clampRemoteTs(sc.customCoverUpdatedAt)
                when (chCoverDecision) {
                    RemoteCoverDecision.APPLY -> {
                        val downloaded = if (remoteHash.length >= 16) {
                            runCatching { coverDownloader(remoteHash) }.getOrNull()
                        } else {
                            null
                        }
                        val resolvedBytes = downloaded?.takeIf { it.isNotEmpty() }
                            ?: if (remoteHasPagePtr && localSource != null) {
                                runCatching {
                                    localSource.extractChapterPageBytes(
                                        chapterUrl = chapter.url,
                                        pageIndex = (sc.coverSourcePageIndex ?: 0L).toInt(),
                                    )
                                }.getOrNull()?.takeIf { it.isNotEmpty() }
                            } else {
                                null
                            }
                        if (resolvedBytes != null) {
                            if (localChapterCoverManager.restoreCustom(chapter.id, resolvedBytes)) {
                                coversUpdated++
                                bumpedVersion = chapter.version + 1L
                                workingChapterMemo = MiennaSyncMapper.withCustomCoverMeta(
                                    memo = workingChapterMemo,
                                    updatedAtMs = clampedCoverTs,
                                    coverHash = remoteHash.takeIf { it.length >= 16 },
                                    sourceChapterRel = null,
                                    sourcePageIndex = sc.coverSourcePageIndex,
                                )
                                chapterMemoChanged = true
                            } else {
                                failedCoverDownloads++
                            }
                        } else {
                            failedCoverDownloads++
                        }
                    }
                    RemoteCoverDecision.RESET -> {
                        localChapterCoverManager.deleteCustomCover(chapter.id)
                        coversUpdated++
                        bumpedVersion = chapter.version + 1L
                        workingChapterMemo = MiennaSyncMapper.withCustomCoverReset(workingChapterMemo, clampedCoverTs)
                        chapterMemoChanged = true
                    }
                    RemoteCoverDecision.SKIP -> Unit
                }
            }

            // 同步篇目手动拖拽排位（独立 LWW 时间戳）
            var nextCustomOrder: Long? = null
            val remoteOrderTs = MiennaSyncMapper.clampRemoteTs(sc.customOrderUpdatedAt)
            val localOrderAt = MiennaSyncMapper.readMemoLong(
                workingChapterMemo,
                MiennaSyncMapper.MEMO_KEY_CUSTOM_ORDER_AT,
            ) ?: 0L
            val remoteOrderVal = sc.customOrder.coerceAtLeast(0L)
            if (remoteOrderTs > localOrderAt && remoteOrderVal != chapter.customOrder) {
                nextCustomOrder = remoteOrderVal
                workingChapterMemo = MiennaSyncMapper.withMemoLong(
                    workingChapterMemo,
                    MiennaSyncMapper.MEMO_KEY_CUSTOM_ORDER_AT,
                    remoteOrderTs,
                )
                chapterMemoChanged = true
            } else if (remoteOrderVal > 0L && chapter.customOrder == 0L && localOrderAt == 0L) {
                nextCustomOrder = remoteOrderVal
                workingChapterMemo = MiennaSyncMapper.withMemoLong(
                    workingChapterMemo,
                    MiennaSyncMapper.MEMO_KEY_CUSTOM_ORDER_AT,
                    maxOf(remoteOrderTs, sc.updatedAt).coerceAtLeast(1L),
                )
                chapterMemoChanged = true
            }

            if (decision != null || chapterMemoChanged || bumpedVersion != null || nextCustomOrder != null) {
                if (decision?.translatedName != null) {
                    translationsUpdated++
                }
                chapterUpdates.add(
                    ChapterUpdate(
                        id = chapter.id,
                        read = decision?.read,
                        bookmark = decision?.bookmark,
                        lastPageRead = decision?.lastPageRead,
                        totalPages = decision?.totalPages,
                        customOrder = nextCustomOrder,
                        translatedName = decision?.translatedName,
                        markedReadAt = decision?.markedReadAt,
                        version = bumpedVersion,
                        memo = if (chapterMemoChanged) workingChapterMemo else null,
                    ),
                )
                decision?.historyLastReadAt?.let { ts ->
                    historyUpdates.add(
                        HistoryUpdate(
                            chapterId = chapter.id,
                            readAt = Date(ts),
                            sessionReadDuration = 0L,
                        ),
                    )
                }
                if (decision?.hideHistory == true) {
                    hist?.historyId?.let(historyIdsToHide::add)
                }
            }
        }
    }

    if (chapterUpdates.isNotEmpty()) {
        chapterRepository.updateAll(chapterUpdates)
    }
    for (hu in historyUpdates) {
        historyRepository.upsertHistory(hu)
    }
    if (historyIdsToHide.isNotEmpty()) {
        historyRepository.hideHistory(historyIdsToHide)
    }
    return ChapterApplyResult(
        chapterUpdates.size,
        translationsUpdated,
        coversUpdated,
        failedCoverDownloads,
        byKey,
    )
}
