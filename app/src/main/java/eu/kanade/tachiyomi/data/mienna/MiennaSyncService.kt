package eu.kanade.tachiyomi.data.mienna

import android.os.Build
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import java.io.IOException
import java.util.Date

data class MiennaSyncReport(
    val serverTime: Long,
    val pushedWorksApplied: Int,
    val pushedChaptersApplied: Int,
    val pulledWorksUpdated: Int,
    val pulledChaptersUpdated: Int,
    val pulledTranslationsUpdated: Int,
    val unmatchedWorks: Int,
    val unmatchedChapters: Int,
)

/**
 * Mienna PC ↔ Mihon Vienna 原生联动服务：
 * - 配对校验与设备登记
 * - 阅读器实时回写单篇进度
 * - 基于 `sync_uid` / `rel_path` / `updated_at` 的增量双向合并（覆盖 Mienna 局域网源与手机本地库）
 */
class MiennaSyncService(
    private val preferences: MiennaPreferences,
    private val client: MiennaSyncClient,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private fun currentPhoneDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        return when {
            model.isEmpty() -> "Mihon Vienna"
            manufacturer.isNotEmpty() && !model.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $model"
            else -> model
        }
    }

    private fun requireCredentials(): Pair<String, String> {
        val baseUrl = preferences.normalizedBaseUrl()
        val token = preferences.bearerToken.get().trim()
        if (baseUrl.isEmpty() || token.isEmpty()) {
            throw IOException("请先配置 Mienna PC 地址与 Bearer Token")
        }
        return baseUrl to token
    }

    /** 校验配对并在电脑端登记当前手机设备。 */
    suspend fun verifyPair(): PairVerifyResult = withContext(Dispatchers.IO) {
        val (baseUrl, token) = requireCredentials()
        val result = client.verifyPair(
            baseUrl = baseUrl,
            bearerToken = token,
            clientId = preferences.getOrCreateClientId(),
            deviceName = currentPhoneDeviceName(),
        )
        if (result.deviceName.isNotBlank()) {
            preferences.deviceName.set(result.deviceName.trim())
        }
        result
    }

    /**
     * 在阅读器翻页或读完时非阻塞回写进度到 Mienna PC。
     * 仅对 `MiennaLanSource` 章节生效，网络异常静默记录日志不打断阅读。
     */
    fun pushReaderProgressAsync(
        chapterUrl: String,
        pageIndexZeroBased: Int,
        isRead: Boolean,
    ) {
        if (!preferences.autoPushProgress.get() || !preferences.isConfigured()) return
        val chapterId = MiennaSyncMapper.extractMiennaChapterId(chapterUrl) ?: return
        val baseUrl = preferences.normalizedBaseUrl()
        val token = preferences.bearerToken.get().trim()
        if (baseUrl.isEmpty() || token.isEmpty()) return

        scope.launch {
            runCatching {
                client.pushChapterProgress(
                    baseUrl = baseUrl,
                    bearerToken = token,
                    chapterId = chapterId,
                    readPage = pageIndexZeroBased.coerceAtLeast(0),
                    isRead = if (isRead) true else null,
                    completed = if (isRead) true else null,
                )
            }.onFailure { err ->
                logcat(LogPriority.WARN, err) {
                    "Mienna PC 进度回写失败: chapterId=$chapterId page=$pageIndexZeroBased"
                }
            }
        }
    }

    /**
     * 单往返增量双向同步：
     * 1. 上推手机端（LocalSource + MiennaLanSource）的作品收藏、篇目页级进度、已读态与中文译名壳；
     * 2. 拉取电脑端增量变更并确定性合并写回手机 SQLite。
     */
    suspend fun syncBidirectional(fullResync: Boolean = false): MiennaSyncReport =
        syncMutex.withLock {
            withContext(Dispatchers.IO) {
                val (baseUrl, token) = requireCredentials()
                val since = if (fullResync) 0L else preferences.lastSyncAt.get()

                val allMangas = loadSyncableMangas()
                val mangaById = allMangas.associateBy { it.id }
                val allChapters = allMangas.keysChunkedLoadChapters()
                val historyByChapterId = loadHistoryByChapterId(allMangas)

                // 1) 构造上推增量
                val outgoingWorks = allMangas.mapNotNull { manga ->
                    buildOutgoingWorkDelta(manga, since)
                }
                val outgoingChapters = allChapters.mapNotNull { chapter ->
                    val parentManga = mangaById[chapter.mangaId] ?: return@mapNotNull null
                    val lastReadAt = historyByChapterId[chapter.id] ?: 0L
                    buildOutgoingChapterDelta(chapter, parentManga, lastReadAt, since)
                }

                // 2) 调用电脑端单往返双向合并接口
                val mergeResult = client.mergeBidirectional(
                    baseUrl = baseUrl,
                    bearerToken = token,
                    request = SyncMergePayload(
                        clientId = preferences.getOrCreateClientId(),
                        deviceName = currentPhoneDeviceName(),
                        since = since,
                        works = outgoingWorks,
                        chapters = outgoingChapters,
                    ),
                )

                // 3) 将电脑端最新状态回写到手机数据库
                val (pulledWorksUpdated, workIdentityIndex) = applyServerWorks(
                    localMangas = allMangas,
                    serverWorks = mergeResult.serverWorks,
                )
                val (pulledChaptersUpdated, pulledTranslationsUpdated) = applyServerChapters(
                    localChapters = allChapters,
                    mangaById = mangaById,
                    workIdentityIndex = workIdentityIndex,
                    historyByChapterId = historyByChapterId,
                    serverChapters = mergeResult.serverChapters,
                )

                preferences.lastSyncAt.set(mergeResult.serverTime)
                val report = MiennaSyncReport(
                    serverTime = mergeResult.serverTime,
                    pushedWorksApplied = mergeResult.appliedWorks,
                    pushedChaptersApplied = mergeResult.appliedChapters,
                    pulledWorksUpdated = pulledWorksUpdated,
                    pulledChaptersUpdated = pulledChaptersUpdated,
                    pulledTranslationsUpdated = pulledTranslationsUpdated,
                    unmatchedWorks = mergeResult.unmatchedWorks,
                    unmatchedChapters = mergeResult.unmatchedChapters,
                )
                preferences.lastSyncSummary.set(
                    "上传 ${report.pushedWorksApplied + report.pushedChaptersApplied} · " +
                        "回写 ${report.pulledWorksUpdated + report.pulledChaptersUpdated}",
                )
                report
            }
        }

    private suspend fun loadSyncableMangas(): List<Manga> {
        val miennaIds = mangaRepository.getMangaIdsBySourceId(MiennaLanSource.ID).values
        val localIds = mangaRepository.getMangaIdsBySourceId(LocalSource.ID).values
        val allIds = (miennaIds + localIds).distinct()
        return allIds.mapNotNull { id -> mangaRepository.getMangaByIdOrNull(id) }
    }

    private suspend fun List<Manga>.keysChunkedLoadChapters(): List<Chapter> {
        if (isEmpty()) return emptyList()
        return map { it.id }
            .chunked(500)
            .flatMap { chunk -> chapterRepository.getChaptersByMangaIds(chunk) }
    }

    private suspend fun loadHistoryByChapterId(mangas: List<Manga>): Map<Long, Long> {
        val result = HashMap<Long, Long>()
        for (manga in mangas) {
            val histories = historyRepository.getHistoryByMangaId(manga.id)
            for (h in histories) {
                val readAt = h.readAt?.time ?: continue
                if (readAt > (result[h.chapterId] ?: 0L)) {
                    result[h.chapterId] = readAt
                }
            }
        }
        return result
    }

    private fun resolveMangaIdentity(manga: Manga): MiennaIdentity? {
        val memoUid = MiennaSyncMapper.readMemoString(manga.memo, MiennaSyncMapper.MEMO_KEY_SYNC_UID)
        val memoRel = MiennaSyncMapper.readMemoString(manga.memo, MiennaSyncMapper.MEMO_KEY_REL_PATH)
        if (memoUid != null || memoRel != null) {
            return MiennaIdentity(memoUid.orEmpty(), memoRel.orEmpty())
        }
        if (manga.source == MiennaLanSource.ID) {
            val workId = MiennaSyncMapper.extractMiennaWorkId(manga.url)
            if (workId != null) {
                MiennaIdentityCache.getWork(workId)?.let { return it }
            }
            return null
        }
        if (manga.source == LocalSource.ID) {
            val rel = MiennaSyncMapper.normalizeRelPath(manga.url)
            if (rel.isNotEmpty()) {
                return MiennaIdentity("", rel)
            }
        }
        return null
    }

    private fun resolveChapterIdentity(chapter: Chapter, parentManga: Manga): MiennaIdentity? {
        val memoUid = MiennaSyncMapper.readMemoString(chapter.memo, MiennaSyncMapper.MEMO_KEY_SYNC_UID)
        val memoRel = MiennaSyncMapper.readMemoString(chapter.memo, MiennaSyncMapper.MEMO_KEY_REL_PATH)
        if (memoUid != null || memoRel != null) {
            return MiennaIdentity(memoUid.orEmpty(), memoRel.orEmpty())
        }
        if (parentManga.source == MiennaLanSource.ID) {
            val chapterId = MiennaSyncMapper.extractMiennaChapterId(chapter.url)
            if (chapterId != null) {
                MiennaIdentityCache.getChapter(chapterId)?.let { return it }
            }
            return null
        }
        if (parentManga.source == LocalSource.ID) {
            val rel = MiennaSyncMapper.normalizeRelPath(chapter.url)
            if (rel.isNotEmpty()) {
                return MiennaIdentity("", rel)
            }
        }
        return null
    }

    private fun buildOutgoingWorkDelta(manga: Manga, since: Long): WorkSyncDelta? {
        val identity = resolveMangaIdentity(manga) ?: return null
        val favModifiedMs = MiennaSyncMapper.normalizeToMillis(manga.favoriteModifiedAt ?: 0L)
        val lastModifiedMs = MiennaSyncMapper.normalizeToMillis(manga.lastModifiedAt)
        val updatedAt = maxOf(favModifiedMs, lastModifiedMs, manga.dateAdded)
        if (since > 0L && updatedAt <= since) return null

        return WorkSyncDelta(
            syncUid = identity.syncUid.ifEmpty { null },
            relPath = identity.relPath.ifEmpty { null },
            translatedTitle = null,
            favorite = manga.favorite,
            updatedAt = updatedAt.coerceAtLeast(1L),
        )
    }

    private fun buildOutgoingChapterDelta(
        chapter: Chapter,
        parentManga: Manga,
        historyLastReadAt: Long,
        since: Long,
    ): ChapterSyncDelta? {
        val identity = resolveChapterIdentity(chapter, parentManga) ?: return null
        val lastModifiedMs = MiennaSyncMapper.normalizeToMillis(chapter.lastModifiedAt)
        val lastReadAt = maxOf(historyLastReadAt, chapter.markedReadAt)
        val updatedAt = maxOf(lastModifiedMs, lastReadAt)
        val hasLocalState = chapter.read || chapter.lastPageRead > 0L || !chapter.translatedNameOrNull.isNullOrEmpty()
        if (!hasLocalState) return null
        if (since > 0L && updatedAt <= since) return null

        val readPageZeroBased = MiennaSyncMapper.mihonToMiennaReadPage(
            read = chapter.read,
            lastPageRead = chapter.lastPageRead,
            totalPages = chapter.totalPages,
        )

        return ChapterSyncDelta(
            syncUid = identity.syncUid.ifEmpty { null },
            relPath = identity.relPath.ifEmpty { null },
            translatedTitle = chapter.translatedNameOrNull,
            readPage = readPageZeroBased,
            isRead = chapter.read,
            lastReadAt = lastReadAt.takeIf { it > 0L },
            updatedAt = updatedAt.coerceAtLeast(1L),
        )
    }

    private suspend fun applyServerWorks(
        localMangas: List<Manga>,
        serverWorks: List<ServerWorkSnapshot>,
    ): Pair<Int, Map<Long, String>> {
        if (serverWorks.isEmpty() || localMangas.isEmpty()) return 0 to emptyMap()

        val bySyncUid = HashMap<String, MutableList<Manga>>()
        val byRelPath = HashMap<String, MutableList<Manga>>()
        val miennaByTitle = HashMap<String, MutableList<Manga>>()

        for (manga in localMangas) {
            val identity = resolveMangaIdentity(manga)
            if (identity != null) {
                if (identity.syncUid.isNotEmpty()) {
                    bySyncUid.getOrPut(identity.syncUid) { mutableListOf() }.add(manga)
                }
                if (identity.relPath.isNotEmpty()) {
                    byRelPath.getOrPut(identity.relPath) { mutableListOf() }.add(manga)
                }
            }
            if (manga.source == MiennaLanSource.ID) {
                val key = manga.title.trim()
                if (key.isNotEmpty()) {
                    miennaByTitle.getOrPut(key) { mutableListOf() }.add(manga)
                }
            }
        }

        val updates = ArrayList<MangaUpdate>()
        val matchedMangaSyncUid = HashMap<Long, String>()

        for (sw in serverWorks) {
            if (sw.deletedAt != null) continue
            val normRel = MiennaSyncMapper.normalizeRelPath(sw.relPath)
            val candidates = LinkedHashSet<Manga>()
            bySyncUid[sw.syncUid]?.let(candidates::addAll)
            if (normRel.isNotEmpty()) {
                byRelPath[normRel]?.let(candidates::addAll)
            }
            if (candidates.isEmpty()) {
                val displayTitle = sw.translatedTitle?.trim()?.takeIf { it.isNotEmpty() } ?: sw.originalTitle.trim()
                miennaByTitle[displayTitle]?.let(candidates::addAll)
                miennaByTitle[sw.originalTitle.trim()]?.let(candidates::addAll)
            }

            for (manga in candidates) {
                matchedMangaSyncUid[manga.id] = sw.syncUid
                val localUpdatedMs = maxOf(
                    MiennaSyncMapper.normalizeToMillis(manga.favoriteModifiedAt ?: 0L),
                    MiennaSyncMapper.normalizeToMillis(manga.lastModifiedAt),
                )
                val nextFav = if (sw.updatedAt > localUpdatedMs && sw.favorite != manga.favorite) {
                    sw.favorite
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
                val nextMemo = MiennaSyncMapper.withMiennaIdentity(manga.memo, sw.syncUid, normRel)

                if (nextFav != null || nextTitle != null || nextMemo != null) {
                    updates.add(
                        MangaUpdate(
                            id = manga.id,
                            favorite = nextFav,
                            title = nextTitle,
                            memo = nextMemo,
                        ),
                    )
                }
            }
        }

        if (updates.isNotEmpty()) {
            mangaRepository.updateAll(updates)
        }
        return updates.size to matchedMangaSyncUid
    }

    private suspend fun applyServerChapters(
        localChapters: List<Chapter>,
        mangaById: Map<Long, Manga>,
        workIdentityIndex: Map<Long, String>,
        historyByChapterId: Map<Long, Long>,
        serverChapters: List<ServerChapterSnapshot>,
    ): Pair<Int, Int> {
        if (serverChapters.isEmpty() || localChapters.isEmpty()) return 0 to 0

        val bySyncUid = HashMap<String, MutableList<Chapter>>()
        val byRelPath = HashMap<String, MutableList<Chapter>>()
        val byWorkUidAndName = HashMap<Pair<String, String>, MutableList<Chapter>>()

        for (chapter in localChapters) {
            val parent = mangaById[chapter.mangaId] ?: continue
            val identity = resolveChapterIdentity(chapter, parent)
            if (identity != null) {
                if (identity.syncUid.isNotEmpty()) {
                    bySyncUid.getOrPut(identity.syncUid) { mutableListOf() }.add(chapter)
                }
                if (identity.relPath.isNotEmpty()) {
                    byRelPath.getOrPut(identity.relPath) { mutableListOf() }.add(chapter)
                }
            }
            val workUid = workIdentityIndex[parent.id]
                ?: MiennaSyncMapper.readMemoString(parent.memo, MiennaSyncMapper.MEMO_KEY_SYNC_UID)
            if (workUid != null) {
                byWorkUidAndName.getOrPut(workUid to chapter.name.trim()) { mutableListOf() }.add(chapter)
            }
        }

        val chapterUpdates = ArrayList<ChapterUpdate>()
        val historyUpdates = ArrayList<HistoryUpdate>()
        var translationsUpdated = 0

        for (sc in serverChapters) {
            if (sc.deletedAt != null) continue
            val normRel = MiennaSyncMapper.normalizeRelPath(sc.relPath)
            val candidates = LinkedHashSet<Chapter>()
            bySyncUid[sc.syncUid]?.let(candidates::addAll)
            if (normRel.isNotEmpty()) {
                byRelPath[normRel]?.let(candidates::addAll)
            }
            if (candidates.isEmpty()) {
                val displayName = sc.translatedTitle?.trim()?.takeIf { it.isNotEmpty() } ?: sc.originalTitle.trim()
                byWorkUidAndName[sc.workSyncUid to displayName]?.let(candidates::addAll)
                byWorkUidAndName[sc.workSyncUid to sc.originalTitle.trim()]?.let(candidates::addAll)
            }

            for (chapter in candidates) {
                val localLastReadAt = maxOf(historyByChapterId[chapter.id] ?: 0L, chapter.markedReadAt)
                val localUpdatedMs = maxOf(
                    MiennaSyncMapper.normalizeToMillis(chapter.lastModifiedAt),
                    localLastReadAt,
                )
                val decision = MiennaSyncMapper.resolveChapterMerge(
                    local = LocalChapterSnapshot(
                        read = chapter.read,
                        lastPageRead = chapter.lastPageRead,
                        totalPages = chapter.totalPages,
                        translatedName = chapter.translatedName,
                        lastReadAtMs = localLastReadAt,
                        updatedAtMs = localUpdatedMs,
                    ),
                    server = sc,
                )
                val nextMemo = MiennaSyncMapper.withMiennaIdentity(chapter.memo, sc.syncUid, normRel)

                if (decision != null || nextMemo != null) {
                    if (decision?.translatedName != null) {
                        translationsUpdated++
                    }
                    chapterUpdates.add(
                        ChapterUpdate(
                            id = chapter.id,
                            read = decision?.read,
                            lastPageRead = decision?.lastPageRead,
                            totalPages = decision?.totalPages,
                            translatedName = decision?.translatedName,
                            markedReadAt = decision?.markedReadAt,
                            memo = nextMemo,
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
                }
            }
        }

        if (chapterUpdates.isNotEmpty()) {
            chapterRepository.updateAll(chapterUpdates)
        }
        for (hu in historyUpdates) {
            historyRepository.upsertHistory(hu)
        }
        return chapterUpdates.size to translationsUpdated
    }
}
