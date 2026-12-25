package eu.kanade.tachiyomi.data.mienna

import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import java.util.Date

/**
 * 双库并存（手机已有镜像本地藏库 + 电脑局域网书库 + 云同步）防冲突纯逻辑护栏。
 */
object MiennaDualLibraryGuardrails {
    /**
     * 同一 `rel_path` 若已在手机本地藏库存在，`MiennaLanSource` 壳子不得发射 work delta，
     * 防止未加入手机书架的电脑书库行将 `favorite = false` 或空偏好推上云端冲掉本地/电脑状态。
     */
    fun shouldSkipMiennaWorkOutgoing(
        workRelPath: String,
        localWorkRelPaths: Set<String>,
    ): Boolean {
        val norm = MiennaSyncMapper.normalizeRelPath(workRelPath)
        return norm.isNotEmpty() && norm in localWorkRelPaths
    }

    /**
     * 同一 `rel_path` 若已在手机本地藏库存在，仅当 `MiennaLanSource` 侧记录了严格更新的阅读时间
     * （例如刚通过局域网读了新页）才允许参与出站合并；否则跳过以防旧壳覆盖本地。
     */
    fun shouldSkipMiennaChapterOutgoing(
        chapterRelPath: String,
        miennaLastReadAtMs: Long,
        localChapterLastReadAtByRel: Map<String, Long>,
    ): Boolean {
        val norm = MiennaSyncMapper.normalizeRelPath(chapterRelPath)
        if (norm.isEmpty()) return false
        val localLastRead = localChapterLastReadAtByRel[norm] ?: return false
        return miennaLastReadAtMs <= localLastRead
    }

    /**
     * 主「历史」Tab 去重：当本地藏库已存在同一 `rel_path` 的篇目时，
     * 仅更新本地藏库条目的历史记录，禁止在 `MiennaLanSource` 上生成重复历史行。
     */
    fun shouldSuppressMiennaHistoryWrite(
        chapterRelPath: String,
        localChapterRelPaths: Set<String>,
    ): Boolean {
        val norm = MiennaSyncMapper.normalizeRelPath(chapterRelPath)
        return norm.isNotEmpty() && norm in localChapterRelPaths
    }

    /**
     * 入站双库去重（作品级）：若同一作品在手机本地藏库已有镜像，
     * 仅保留 `LocalSource` 候选，避免把书架分类/个人清单/冷却同时写入双份；
     * 若仅存在于 `MiennaLanSource`（电脑独有作品），原样保留。
     */
    fun preferLocalMirrorWorks(candidates: Collection<Manga>): List<Manga> {
        val localOnly = candidates.filter { it.source == LocalSource.ID }
        return if (localOnly.isNotEmpty()) localOnly else candidates.toList()
    }

    /**
     * 入站双库去重（篇目级）：若同一篇目在手机本地藏库已有镜像，
     * 仅保留 `LocalSource` 候选，避免把标记/个人清单/阅读时长同时写入双份；
     * 若仅存在于 `MiennaLanSource`（电脑独有篇目），原样保留。
     */
    fun preferLocalMirrorChapters(
        candidates: Collection<Chapter>,
        mangaById: Map<Long, Manga>,
    ): List<Chapter> {
        val localOnly = candidates.filter { mangaById[it.mangaId]?.source == LocalSource.ID }
        return if (localOnly.isNotEmpty()) localOnly else candidates.toList()
    }

    /**
     * 永久阅读账本出站去重：若 `MiennaLanSource` 账本记录对应篇目已在手机本地藏库存在，
     * 跳过出站避免把同一篇目的冗余账本带上云端。
     */
    fun shouldSkipMiennaLedgerOutgoing(
        sourceId: Long,
        chapterUrl: String,
        miennaChapterUrlToRel: Map<String, String>,
        localChapterRelPaths: Set<String>,
    ): Boolean {
        if (sourceId != MiennaLanSource.ID) return false
        val rel = miennaChapterUrlToRel[chapterUrl] ?: return false
        val norm = MiennaSyncMapper.normalizeRelPath(rel)
        return norm.isNotEmpty() && norm in localChapterRelPaths
    }
}

data class MiennaReconciledDetail(
    val detail: MiennaWorkDetailDto,
    val remoteFolders: List<LocalFolder>,
    val goodDoujinChapterIds: Set<Long>,
    val workPersonalLists: List<PersonalList>,
    val chapterPersonalLists: Map<Long, List<PersonalList>>,
)

/**
 * 负责将 Mienna PC 局域网接口的真实进度、三层子文件夹、好本子、个人清单与阅读历史
 * 实时回填到手机本地数据库（含双库 `rel_path` 严格去重）。
 */
class MiennaRemoteStateReconciler(
    private val apiClient: MiennaLanApiClient,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val sourceManager: SourceManager,
) {
    /**
     * 打开或刷新电脑书库作品详情时调用：拉取完整 `GET /api/v1/works/{id}`，
     * 一次性同步作品信息、全部篇目的真实已读/页码/总页数/封面版本/子文件夹归属，
     * 并返回远程子文件夹、好本子与个人清单徽章供详情页直接渲染。
     */
    suspend fun reconcileWorkDetail(manga: Manga): MiennaReconciledDetail? {
        if (manga.source != MiennaLanSource.ID) return null
        val workId = MiennaSyncMapper.extractMiennaWorkId(manga.url) ?: return null
        val detail = apiClient.fetchWorkDetail(workId)
        val w = detail.work
        val miennaSource = sourceManager.get(MiennaLanSource.ID) as? MiennaLanSource
        val coverUrl = miennaSource?.buildWorkCoverUrl(w.id, w.coverVersion) ?: manga.thumbnailUrl

        val cleanTags = detail.tags
            .map { it.displayName() }
            .filter { it.isNotEmpty() }
            .distinct()
        val cleanDescription = if (!w.translatedTitle.isNullOrBlank() && w.translatedTitle != w.originalTitle) {
            w.originalTitle
        } else {
            ""
        }
        val nextMemo = MiennaSyncMapper.withMiennaIdentity(manga.memo, w.syncUid, w.relPath)
            ?: manga.memo
        mangaRepository.update(
            MangaUpdate(
                id = manga.id,
                title = w.displayTitle,
                author = w.circle ?: w.artist,
                artist = w.artist,
                description = cleanDescription,
                genre = cleanTags,
                status = SManga.UNKNOWN.toLong(),
                thumbnailUrl = coverUrl,
                initialized = true,
                memo = nextMemo,
            ),
        )

        val existingChapters = chapterRepository.getChapterByMangaId(manga.id, applyScanlatorFilter = false)
        val existingByUrl = existingChapters.associateBy { it.url }
        val remoteUrls = HashSet<String>(detail.chapters.size)
        val toInsert = ArrayList<Chapter>()
        val toUpdate = ArrayList<ChapterUpdate>()
        val now = System.currentTimeMillis()
        val totalRemote = detail.chapters.size

        detail.chapters.forEachIndexed { idx, ch ->
            val chUrl = "/api/v1/chapters/${ch.id}"
            remoteUrls.add(chUrl)
            val existing = existingByUrl[chUrl]
            val targetLastPage = MiennaSyncMapper.miennaToMihonLastPageRead(
                serverReadPage = ch.readPage,
                serverIsRead = ch.isRead,
                serverPageCount = ch.pageCount,
                serverLastReadAt = ch.lastReadAt,
                localTotalPages = existing?.totalPages ?: 0L,
                serverLastOpenedAt = ch.lastOpenedAt,
            )
            val uploadMs = ch.fileMtime.takeIf { it > 0L }?.let(MiennaSyncMapper::normalizeToMillis)
                ?: ch.updatedAt
            val sourceOrder = (totalRemote - 1 - idx).toLong().coerceAtLeast(0L)
            val memo = buildChapterMemo(existing?.memo ?: JsonObject(emptyMap()), ch)

            if (existing == null) {
                toInsert.add(
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = chUrl,
                        name = ch.originalTitle.ifBlank { ch.displayTitle },
                        translatedName = ch.translatedTitle?.trim()?.takeIf { it.isNotEmpty() },
                        chapterNumber = (idx + 1).toDouble(),
                        sourceOrder = sourceOrder,
                        dateFetch = now,
                        dateUpload = uploadMs,
                        read = ch.isRead,
                        lastPageRead = targetLastPage,
                        totalPages = ch.pageCount.coerceAtLeast(0L),
                        customOrder = ch.customOrder.coerceAtLeast(0L),
                        markedReadAt = ch.markedReadAt ?: 0L,
                        memo = memo,
                    ),
                )
            } else {
                toUpdate.add(
                    ChapterUpdate(
                        id = existing.id,
                        name = ch.originalTitle.ifBlank { ch.displayTitle },
                        translatedName = ch.translatedTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "",
                        chapterNumber = (idx + 1).toDouble(),
                        sourceOrder = sourceOrder,
                        dateUpload = uploadMs,
                        read = ch.isRead,
                        lastPageRead = targetLastPage,
                        totalPages = ch.pageCount.takeIf { it > 0L },
                        customOrder = ch.customOrder.coerceAtLeast(0L),
                        markedReadAt = ch.markedReadAt ?: existing.markedReadAt,
                        memo = memo,
                    ),
                )
            }
        }

        if (toInsert.isNotEmpty()) {
            chapterRepository.addAll(toInsert)
        }
        if (toUpdate.isNotEmpty()) {
            chapterRepository.updateAll(toUpdate)
        }
        val staleIds = existingChapters
            .filter { it.url !in remoteUrls }
            .map { it.id }
        if (staleIds.isNotEmpty()) {
            chapterRepository.removeChaptersWithIds(staleIds)
        }

        // 回查落库后的章节 ID 以构造精确的 chapterId -> 好本子 / 清单映射
        val freshChapters = chapterRepository.getChapterByMangaId(manga.id, applyScanlatorFilter = false)
        val chapterIdByRemoteId = HashMap<Long, Long>(freshChapters.size)
        for (ch in freshChapters) {
            val remoteId = MiennaSyncMapper.extractMiennaChapterId(ch.url) ?: continue
            chapterIdByRemoteId[remoteId] = ch.id
        }

        val goodDoujinIds = HashSet<Long>()
        val chapterListsMap = HashMap<Long, List<PersonalList>>()
        for (ch in detail.chapters) {
            val localChId = chapterIdByRemoteId[ch.id] ?: continue
            if (ch.isGoodDoujin) goodDoujinIds.add(localChId)
            if (ch.personalLists.isNotEmpty()) {
                chapterListsMap[localChId] = ch.personalLists.map { it.toUiPersonalList() }
            }
        }
        val workLists = detail.workPersonalLists.map { it.toUiPersonalList() }
        val remoteFolders = detail.folders.map { f ->
            LocalFolder(
                id = f.id,
                mangaId = manga.id,
                folderRelPath = MiennaSyncMapper.normalizeRelPath(f.relPath),
                originalTitle = f.originalTitle.ifBlank { f.displayTitle },
                translatedTitle = f.translatedTitle?.trim()?.takeIf { it.isNotEmpty() },
                titleUpdatedAt = 0L,
                customCoverHash = null,
                coverSourceChapterRel = null,
                coverSourcePageIndex = null,
                customCoverUpdatedAt = f.coverVersion,
                customOrder = f.customOrder,
                customOrderUpdatedAt = 0L,
                updatedAt = f.latestFileMtime,
            )
        }

        return MiennaReconciledDetail(
            detail = detail,
            remoteFolders = remoteFolders,
            goodDoujinChapterIds = goodDoujinIds,
            workPersonalLists = workLists,
            chapterPersonalLists = chapterListsMap,
        )
    }

    /**
     * 拉取电脑端阅读历史 `GET /api/v1/history` 并按 `rel_path` 严格去重写入手机历史表：
     * - 若手机本地藏库已有同 `rel_path` 篇目：仅更新本地藏库该条目的进度与历史，绝不重复建电脑历史；
     * - 若手机本地藏库没有该篇目：幂等创建 `MiennaLanSource` 作品/篇目行并写入主「历史」Tab，点开即可局域网续读。
     */
    suspend fun syncRemoteHistoryToLocalDb(limit: Int = 150): Int {
        val remoteHistory = runCatching { apiClient.fetchHistory(limit) }
            .onFailure { err ->
                logcat(LogPriority.DEBUG, err) { "拉取电脑端阅读历史跳过（离线或未配对）" }
            }
            .getOrNull()
            ?: return 0
        if (remoteHistory.isEmpty()) return 0

        val localMangaIds = mangaRepository.getMangaIdsBySourceId(LocalSource.ID).values.distinct()
        val localChapters = if (localMangaIds.isEmpty()) {
            emptyList()
        } else {
            localMangaIds.chunked(500).flatMap { chapterRepository.getChaptersByMangaIds(it) }
        }
        val localChapterByRel = HashMap<String, Chapter>(localChapters.size)
        for (ch in localChapters) {
            val norm = MiennaSyncMapper.normalizeRelPath(ch.url)
            if (norm.isNotEmpty()) localChapterByRel[norm] = ch
        }
        val localHistoryByChapterId = HashMap<Long, Long>()
        for (mid in localMangaIds) {
            for (h in historyRepository.getHistoryByMangaId(mid)) {
                val t = h.readAt?.time ?: 0L
                if (t > (localHistoryByChapterId[h.chapterId] ?: 0L)) {
                    localHistoryByChapterId[h.chapterId] = t
                }
            }
        }

        val permanentRecords = runCatching { historyRepository.exportPermanentRecords() }.getOrDefault(emptyList())
        val hiddenLocalReadAtByRel = HashMap<String, Long>()
        val explicitUnreadLocalRels = HashSet<String>()
        for (rec in permanentRecords) {
            if (rec.sourceId != LocalSource.ID) continue
            val norm = MiennaSyncMapper.normalizeRelPath(rec.chapterUrl)
            if (norm.isEmpty()) continue
            if (rec.hidden) {
                val hideBoundary = maxOf(rec.visibilityUpdatedAt, rec.readAt)
                val prev = hiddenLocalReadAtByRel[norm] ?: 0L
                if (hideBoundary >= prev) hiddenLocalReadAtByRel[norm] = hideBoundary
            }
            if (rec.stateVersion > 0L && !rec.completed) {
                explicitUnreadLocalRels.add(norm)
            }
        }

        val miennaSource = sourceManager.get(MiennaLanSource.ID) as? MiennaLanSource
        val localChapterUpdates = ArrayList<ChapterUpdate>()
        val historyUpdates = ArrayList<HistoryUpdate>()
        var syncedCount = 0

        for (rc in remoteHistory) {
            // H4 修复：绝不把纯手动标已读时间 markedReadAt 混入阅读历史时间
            val readAtMs = maxOf(rc.lastReadAt ?: 0L, rc.lastOpenedAt ?: 0L)
            if (readAtMs <= 0L) continue
            val normRel = MiennaSyncMapper.normalizeRelPath(rc.relPath)
            val targetLastPage = MiennaSyncMapper.miennaToMihonLastPageRead(
                serverReadPage = rc.readPage,
                serverIsRead = rc.isRead,
                serverPageCount = rc.pageCount,
                serverLastReadAt = rc.lastReadAt,
                localTotalPages = 0L,
                serverLastOpenedAt = rc.lastOpenedAt,
            )

            val localMatch = if (normRel.isNotEmpty()) localChapterByRel[normRel] else null
            if (localMatch != null) {
                val existingReadAt = localHistoryByChapterId[localMatch.id] ?: 0L
                val isExplicitUnread = normRel in explicitUnreadLocalRels
                val hiddenAtOrReadAt = hiddenLocalReadAtByRel[normRel]
                val blockedByLocalHidden = hiddenAtOrReadAt != null && readAtMs <= hiddenAtOrReadAt

                val mergedRead = when {
                    isExplicitUnread -> false
                    rc.isRead -> true
                    else -> localMatch.read
                }
                val mergedPage = when {
                    mergedRead -> maxOf(localMatch.lastPageRead, targetLastPage)
                    readAtMs > existingReadAt && targetLastPage > 0L -> targetLastPage
                    else -> maxOf(localMatch.lastPageRead, targetLastPage)
                }
                val chapterChanged = mergedRead != localMatch.read ||
                    mergedPage != localMatch.lastPageRead ||
                    (rc.pageCount > 0L && localMatch.totalPages <= 0L)
                val shouldUpdateHistory = !blockedByLocalHidden && readAtMs > existingReadAt

                if (chapterChanged) {
                    localChapterUpdates.add(
                        ChapterUpdate(
                            id = localMatch.id,
                            read = mergedRead,
                            lastPageRead = mergedPage,
                            totalPages = rc.pageCount.takeIf { it > 0L },
                        ),
                    )
                }
                if (shouldUpdateHistory) {
                    historyUpdates.add(
                        HistoryUpdate(
                            chapterId = localMatch.id,
                            readAt = Date(readAtMs),
                            sessionReadDuration = 0L,
                        ),
                    )
                }
                if (chapterChanged || shouldUpdateHistory) {
                    syncedCount++
                }
                continue
            }

            // 手机本地藏库没有该篇目：幂等落库 MiennaLanSource 作品与篇目，打通主「历史」Tab
            val workUrl = "/api/v1/works/${rc.workId}"
            val existingManga = mangaRepository.getMangaByUrlAndSourceId(workUrl, MiennaLanSource.ID)
            val manga = existingManga ?: run {
                val coverUrl = miennaSource?.buildWorkCoverUrl(rc.workId, rc.coverVersion)
                val inserted = mangaRepository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = MiennaLanSource.ID,
                            url = workUrl,
                            title = rc.workTitle.ifBlank { normRel.substringBefore('/').ifBlank { "Mienna PC" } },
                            thumbnailUrl = coverUrl,
                            status = SManga.UNKNOWN.toLong(),
                            memo = MiennaSyncMapper.withMiennaIdentity(
                                JsonObject(emptyMap()),
                                "",
                                normRel.substringBefore('/', ""),
                            ) ?: JsonObject(emptyMap()),
                        ),
                    ),
                )
                inserted.firstOrNull()
            } ?: continue

            val chUrl = "/api/v1/chapters/${rc.id}"
            val existingCh = chapterRepository.getChapterByUrlAndMangaId(chUrl, manga.id)
            val chapterId = if (existingCh != null) {
                val memo = buildChapterMemo(existingCh.memo, rc)
                chapterRepository.update(
                    ChapterUpdate(
                        id = existingCh.id,
                        name = rc.originalTitle.ifBlank { rc.displayTitle },
                        translatedName = rc.translatedTitle?.trim()?.takeIf { it.isNotEmpty() },
                        read = existingCh.read || rc.isRead,
                        lastPageRead = maxOf(existingCh.lastPageRead, targetLastPage),
                        totalPages = rc.pageCount.takeIf { it > 0L },
                        memo = memo,
                    ),
                )
                existingCh.id
            } else {
                val inserted = chapterRepository.addAll(
                    listOf(
                        Chapter.create().copy(
                            mangaId = manga.id,
                            url = chUrl,
                            name = rc.originalTitle.ifBlank { rc.displayTitle },
                            translatedName = rc.translatedTitle?.trim()?.takeIf { it.isNotEmpty() },
                            read = rc.isRead,
                            lastPageRead = targetLastPage,
                            totalPages = rc.pageCount.coerceAtLeast(0L),
                            dateUpload = rc.fileMtime.takeIf { it > 0L }?.let(MiennaSyncMapper::normalizeToMillis)
                                ?: rc.updatedAt,
                            memo = buildChapterMemo(JsonObject(emptyMap()), rc),
                        ),
                    ),
                )
                inserted.firstOrNull()?.id ?: continue
            }

            historyUpdates.add(
                HistoryUpdate(
                    chapterId = chapterId,
                    readAt = Date(readAtMs),
                    sessionReadDuration = 0L,
                ),
            )
            syncedCount++
        }

        if (localChapterUpdates.isNotEmpty()) {
            chapterRepository.updateAll(localChapterUpdates)
        }
        for (hu in historyUpdates) {
            historyRepository.upsertHistory(hu)
        }
        return syncedCount
    }

    private fun buildChapterMemo(base: JsonObject, ch: MiennaChapterDto): JsonObject {
        val map = base.toMutableMap()
        val normRel = MiennaSyncMapper.normalizeRelPath(ch.relPath)
        if (ch.syncUid.isNotBlank()) {
            map[MiennaSyncMapper.MEMO_KEY_SYNC_UID] = JsonPrimitive(ch.syncUid.trim())
        }
        if (normRel.isNotEmpty()) {
            map[MiennaSyncMapper.MEMO_KEY_REL_PATH] = JsonPrimitive(normRel)
        }
        map[MiennaChapterMemoKeys.COVER_VERSION] = JsonPrimitive(ch.coverVersion)
        if (ch.sourceType.isNotBlank()) {
            map[MiennaChapterMemoKeys.SOURCE_TYPE] = JsonPrimitive(ch.sourceType)
        }
        val folderRel = ch.folderRelPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf { it.isNotEmpty() }
        if (folderRel != null) {
            map[MiennaChapterMemoKeys.FOLDER_REL] = JsonPrimitive(folderRel)
            ch.folderId?.let { map[MiennaChapterMemoKeys.FOLDER_ID] = JsonPrimitive(it) }
            ch.folderDisplayTitle?.takeIf { it.isNotBlank() }?.let {
                map[MiennaChapterMemoKeys.FOLDER_TITLE] = JsonPrimitive(it)
            }
        } else {
            map.remove(MiennaChapterMemoKeys.FOLDER_REL)
            map.remove(MiennaChapterMemoKeys.FOLDER_ID)
            map.remove(MiennaChapterMemoKeys.FOLDER_TITLE)
        }
        return JsonObject(map)
    }
}

internal fun MiennaChapterPersonalListBadgeDto.toUiPersonalList(): PersonalList =
    PersonalList(
        id = id,
        name = name,
        colorKey = colorKey,
        iconKey = iconKey,
        sortOrder = 0,
        createdAt = 0L,
        slug = null,
    )

internal fun MiennaPersonalListSummaryDto.toUiPersonalList(): PersonalList =
    PersonalList(
        id = id,
        name = name,
        colorKey = colorKey,
        iconKey = iconKey,
        sortOrder = sortOrder.toInt(),
        createdAt = createdAt,
        slug = slug,
    )
