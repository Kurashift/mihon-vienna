package eu.kanade.tachiyomi.data.mienna

import android.os.Build
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.MangaCoverUpdateStore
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
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.PermanentReadingRecord
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class MiennaSyncChannel {
    CLOUD,
    LAN,
    WEBDAV,
}

data class MiennaSyncReport(
    val serverTime: Long,
    val pushedWorksApplied: Int,
    val pushedChaptersApplied: Int,
    val pushedMarksApplied: Int = 0,
    val pushedCollectionsApplied: Int = 0,
    val pulledWorksUpdated: Int,
    val pulledChaptersUpdated: Int,
    val pulledTranslationsUpdated: Int,
    val pulledMarksUpdated: Int = 0,
    val pulledCollectionsUpdated: Int = 0,
    val pulledCoversUpdated: Int = 0,
    val unmatchedWorks: Int,
    val unmatchedChapters: Int,
    val unmatchedDetails: List<UnmatchedSyncItem> = emptyList(),
    val skippedUnchangedPeers: Int = 0,
    val skippedUpload: Boolean = false,
    val partialFailure: Boolean = false,
    val skippedPeerReasons: List<String> = emptyList(),
)

internal data class ChapterHistorySummary(
    val historyId: Long? = null,
    val lastReadAt: Long,
    val readDuration: Long,
    val hidden: Boolean = false,
    val visibilityUpdatedAt: Long = 0L,
)

internal data class OutgoingSyncBundle(
    val works: List<WorkSyncDelta>,
    val folders: List<FolderSyncDelta> = emptyList(),
    val chapters: List<ChapterSyncDelta>,
    val marks: List<MarkSyncRecord>,
    val collections: List<CollectionSyncRecord>,
    val collectionItems: List<CollectionItemSyncRecord>,
    val durations: List<DurationBucketSyncRecord>,
    val personalLists: List<PersonalListSyncRecord>,
    val personalListItems: List<PersonalListItemSyncRecord>,
    val ledgerRecords: List<ReadingLedgerSyncRecord>,
    val randomCooldowns: List<RandomCooldownSyncRecord>,
    val coverBytesByHash: Map<String, ByteArray>,
)

/**
 * Mienna PC ↔ Mihon Vienna 对称全量同步服务（Sync Protocol v2 + WebDAV 离线错峰中转）：
 * - 配对校验与设备登记
 * - 阅读器实时回写单篇进度
 * - 基于 `sync_uid` / `rel_path` / `updated_at` 的全量增量双向合并（进度、译名、好本子、自定义个人清单、永久阅读账本、冷却池、分类、书签、时长与自定义封面）
 * - WebDAV / 云中继离线错峰中转（设备不必同时在线）
 */
class MiennaSyncService(
    internal val preferences: MiennaPreferences,
    internal val client: MiennaSyncClient,
    internal val mangaRepository: MangaRepository,
    internal val chapterRepository: ChapterRepository,
    internal val historyRepository: HistoryRepository,
    internal val goodDoujinStore: GoodDoujinStore,
    internal val personalListStore: PersonalListStore,
    internal val localFolderStore: LocalFolderStore? = null,
    internal val categoryRepository: CategoryRepository,
    internal val localChapterCoverManager: LocalChapterCoverManager,
    internal val randomSelectionCooldown: RandomSelectionCooldown? = null,
    internal val localCoverManager: LocalCoverManager? = null,
    internal val coverCache: CoverCache? = null,
    internal val coverUpdateStore: MangaCoverUpdateStore? = null,
    internal val sourceManager: SourceManager? = null,
    internal val remoteStateReconciler: MiennaRemoteStateReconciler? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val syncMutex = Mutex()
    internal val digestJson = Json { ignoreUnknownKeys = true }
    private val lastLifecycleSyncAt = AtomicLong(0L)
    private val dirtyGeneration = AtomicLong(0L)
    internal val isApplyingRemote = AtomicBoolean(false)
    private val dirtyLock = Any()
    private var debounceSyncJob: Job? = null
    internal val activeCloudJob = AtomicReference<Job?>(null)
    internal val cloudCancelRequested = AtomicBoolean(false)
    internal val uploadedCoverHashes: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val _activeSyncChannel = MutableStateFlow<MiennaSyncChannel?>(null)
    val activeSyncChannel: StateFlow<MiennaSyncChannel?> = _activeSyncChannel.asStateFlow()
    private val _remoteChapterRevision = MutableStateFlow(0L)
    val remoteChapterRevision: StateFlow<Long> = _remoteChapterRevision.asStateFlow()

    internal fun setActiveSyncChannel(channel: MiennaSyncChannel?) {
        _activeSyncChannel.value = channel
    }

    /** 主动取消正在进行中的云同步任务（换服务器地址、扫码或手动点取消时立即释放状态）。 */
    fun cancelActiveCloudSync() {
        cloudCancelRequested.set(true)
        synchronized(dirtyLock) {
            debounceSyncJob?.cancel()
            debounceSyncJob = null
        }
        activeCloudJob.getAndSet(null)?.cancel()
        client.cancelActiveCloudCall()
        if (_activeSyncChannel.value == MiennaSyncChannel.CLOUD) {
            _activeSyncChannel.value = null
        }
    }

    internal fun notifyRemoteChaptersApplied() {
        _remoteChapterRevision.value = _remoteChapterRevision.value + 1L
    }

    init {
        observeLocalMutationsForDebouncedSync()
    }

    private fun observeLocalMutationsForDebouncedSync() {
        fun attachFlow(block: suspend () -> Unit) {
            scope.launch {
                runCatching { block() }.onFailure { err ->
                    logcat(LogPriority.DEBUG, err) { "Mienna 本地变更监听结束" }
                }
            }
        }
        attachFlow {
            personalListStore.lists.drop(1).collect {
                if (!isApplyingRemote.get()) markLocalDirtyAndScheduleSync()
            }
        }
        attachFlow {
            personalListStore.items.drop(1).collect {
                if (!isApplyingRemote.get()) markLocalDirtyAndScheduleSync()
            }
        }
        attachFlow {
            goodDoujinStore.marks.drop(1).collect {
                if (!isApplyingRemote.get()) markLocalDirtyAndScheduleSync()
            }
        }
        if (localFolderStore != null) {
            attachFlow {
                localFolderStore.folders.drop(1).collect {
                    if (!isApplyingRemote.get()) markLocalDirtyAndScheduleSync()
                }
            }
        }
        attachFlow {
            categoryRepository.getAllAsFlow().drop(1).collect {
                if (!isApplyingRemote.get()) markLocalDirtyAndScheduleSync()
            }
        }
    }

    /**
     * 标记本机有尚未推送的同步数据，并启动 8 秒防抖后台静默同步；
     * 连续修改清单、好本子、分类时只会在停手后打包上传一次。
     */
    fun markLocalDirtyAndScheduleSync(debounceMs: Long = 8_000L) {
        if (!preferences.isCloudRelayConfigured() &&
            !preferences.isConfigured() &&
            !preferences.isWebdavConfigured()
        ) {
            return
        }
        dirtyGeneration.incrementAndGet()
        preferences.cloudPendingLocalChanges.set(true)
        synchronized(dirtyLock) {
            debounceSyncJob?.cancel()
            debounceSyncJob = scope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                runBestEffortAutoSync()
            }
        }
    }

    /** App 切入后台时立即冲刷未推送的脏标改动，避免等不到 8 秒防抖就被系统回收。 */
    fun flushPendingSyncAsync() {
        if (!preferences.cloudPendingLocalChanges.get()) return
        if (!preferences.isCloudRelayConfigured() &&
            !preferences.isConfigured() &&
            !preferences.isWebdavConfigured()
        ) {
            return
        }
        synchronized(dirtyLock) {
            debounceSyncJob?.cancel()
            debounceSyncJob = scope.launch {
                runBestEffortAutoSync()
            }
        }
    }

    private suspend fun runBestEffortAutoSync() {
        runCatching {
            when {
                preferences.isCloudRelayConfigured() -> syncViaCloudRelay()
                preferences.isConfigured() -> syncBidirectional(fullResync = false)
                preferences.isWebdavConfigured() -> syncViaWebdavRelay()
            }
        }.onFailure { err ->
            logcat(LogPriority.DEBUG, err) { "Mienna 后台自动同步跳过（可能离线或未开启）" }
        }
    }

    internal fun currentDirtyGeneration(): Long = dirtyGeneration.get()

    internal fun clearPendingChangesIfUnchanged(startedGeneration: Long) {
        if (dirtyGeneration.get() == startedGeneration) {
            preferences.cloudPendingLocalChanges.set(false)
        }
    }

    internal fun currentPhoneDeviceName(): String {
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
            throw IOException("请先配置 Mienna 地址与配对密钥")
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
        preferences.hasUsedDesktopCompanion.set(true)
        result
    }

    /** 轻量探活已配对的电脑端状态与失败原因（2.5 秒超时，不抛异常）。 */
    suspend fun probeLanStatus(): MiennaLanProbeResult = withContext(Dispatchers.IO) {
        val baseUrl = preferences.normalizedBaseUrl()
        val token = preferences.bearerToken.get().trim()
        if (baseUrl.isEmpty() || token.isEmpty()) {
            return@withContext MiennaLanProbeResult(online = false, failureKind = MiennaLanFailureKind.INVALID_HOST)
        }
        client.probeLanStatus(baseUrl, token)
    }

    /** 轻量探活已配对的电脑端是否在线可达（2.5 秒超时，不抛异常）。 */
    suspend fun probeLanReachable(): Boolean = probeLanStatus().online

    /** 在阅读器翻页或读完时非阻塞回写进度到 Mienna PC（配对后默认开启）。 */
    fun pushReaderProgressAsync(
        chapterUrl: String,
        pageIndexZeroBased: Int,
        isRead: Boolean,
    ) {
        if (!preferences.isConfigured()) return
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

    /** 局域网直连双向增量合并（Sync Protocol v2）。 */
    suspend fun syncBidirectional(fullResync: Boolean = false): MiennaSyncReport =
        syncMutex.withLock {
            _activeSyncChannel.value = MiennaSyncChannel.LAN
            val dirtyGenAtStart = currentDirtyGeneration()
            try {
                withContext(Dispatchers.IO) {
                    val (baseUrl, token) = requireCredentials()
                    val since = if (fullResync) 0L else preferences.lastSyncAt.get()

                    val allMangas = loadSyncableMangas()
                    val mangaById = allMangas.associateBy { it.id }
                    val allChapters = allMangas.keysChunkedLoadChapters()
                    val permanentRecords = runCatching {
                        historyRepository.exportPermanentRecords()
                    }.getOrDefault(emptyList())
                    val historyByChapterId = loadHistoryByChapterId(allMangas, allChapters, permanentRecords)

                    val outgoing = buildOutgoingBundle(
                        allMangas = allMangas,
                        mangaById = mangaById,
                        allChapters = allChapters,
                        historyByChapterId = historyByChapterId,
                        permanentRecords = permanentRecords,
                        since = since,
                    )

                    // 先上传手机新增的自定义封面（内容寻址去重 + 进程内跳过已传哈希）
                    for ((hash, bytes) in outgoing.coverBytesByHash) {
                        if (hash in uploadedCoverHashes) continue
                        val ok = runCatching { client.uploadSyncCover(baseUrl, token, hash, bytes) }.getOrDefault(false)
                        if (ok) uploadedCoverHashes.add(hash)
                    }

                    val mergeResult = client.mergeBidirectional(
                        baseUrl = baseUrl,
                        bearerToken = token,
                        request = SyncMergePayload(
                            clientId = preferences.getOrCreateClientId(),
                            deviceName = currentPhoneDeviceName(),
                            since = since,
                            works = outgoing.works,
                            folders = outgoing.folders,
                            chapters = outgoing.chapters,
                            marks = outgoing.marks,
                            collections = outgoing.collections,
                            collectionItems = outgoing.collectionItems,
                            durations = outgoing.durations,
                            personalLists = outgoing.personalLists,
                            personalListItems = outgoing.personalListItems,
                            ledgerRecords = outgoing.ledgerRecords,
                            randomCooldowns = outgoing.randomCooldowns,
                        ),
                    )

                    val pullStats = applyIncomingState(
                        allMangas = allMangas,
                        mangaById = mangaById,
                        serverWorks = mergeResult.serverWorks,
                        serverFolders = mergeResult.serverFolders,
                        serverChapters = mergeResult.serverChapters,
                        serverMarks = mergeResult.serverMarks,
                        serverCollections = mergeResult.serverCollections,
                        serverCollectionItems = mergeResult.serverCollectionItems,
                        serverDurations = mergeResult.serverDurations,
                        serverPersonalLists = mergeResult.serverPersonalLists,
                        serverPersonalListItems = mergeResult.serverPersonalListItems,
                        serverLedgerRecords = mergeResult.serverLedgerRecords,
                        serverRandomCooldowns = mergeResult.serverRandomCooldowns,
                        coverDownloader = { hash -> client.downloadSyncCover(baseUrl, token, hash) },
                    )

                    val allUnmatched = mergeResult.unmatchedDetails + pullStats.unmatchedDetails
                    saveUnmatchedReport(allUnmatched)

                    val historySynced = runCatching {
                        remoteStateReconciler?.syncRemoteHistoryToLocalDb() ?: 0
                    }.getOrDefault(0)
                    if (historySynced > 0) {
                        notifyRemoteChaptersApplied()
                    }

                    preferences.lastSyncAt.set(mergeResult.serverTime)
                    clearPendingChangesIfUnchanged(dirtyGenAtStart)
                    MiennaSyncReport(
                        serverTime = mergeResult.serverTime,
                        pushedWorksApplied = mergeResult.appliedWorks,
                        pushedChaptersApplied = mergeResult.appliedChapters,
                        pushedMarksApplied = mergeResult.appliedMarks,
                        pushedCollectionsApplied = mergeResult.appliedCollections,
                        pulledWorksUpdated = pullStats.worksUpdated,
                        pulledChaptersUpdated = pullStats.chaptersUpdated,
                        pulledTranslationsUpdated = pullStats.translationsUpdated,
                        pulledMarksUpdated = pullStats.marksUpdated,
                        pulledCollectionsUpdated = pullStats.collectionsUpdated,
                        pulledCoversUpdated = pullStats.coversUpdated,
                        unmatchedWorks = mergeResult.unmatchedWorks,
                        unmatchedChapters = mergeResult.unmatchedChapters,
                        unmatchedDetails = allUnmatched,
                    )
                }
            } finally {
                _activeSyncChannel.value = null
            }
        }

    /**
     * 关键时机（应用启动 / 退出阅读器）在后台静默同步一次；
     * 离线或未配置时静默跳过，绝不弹窗或打扰阅读。
     */
    fun triggerLifecycleSyncAsync(minIntervalMs: Long = 15_000L) {
        val now = System.currentTimeMillis()
        val prev = lastLifecycleSyncAt.get()
        if (minIntervalMs > 0L && now - prev < minIntervalMs) return
        if (!lastLifecycleSyncAt.compareAndSet(prev, now)) return

        scope.launch {
            runBestEffortAutoSync()
        }
    }

    /** 列举当前云同步房间内所有设备槽位（供高级设置清理旧设备）。 */
    suspend fun listCloudRoomDevices(): List<CloudDeviceItem> = withContext(Dispatchers.IO) {
        val endpoint = MiennaSyncClient.parseCloudUrlAndPin(preferences.cloudRelayUrl.get())
        val pass = preferences.cloudRelayPassphrase.get().trim()
        if (pass.length < 4) {
            throw IOException("同步口令至少需要 4 个字符")
        }
        val (roomId, authToken) = MiennaSyncClient.deriveCloudRoomAndToken(pass)
        client.listCloudRoom(endpoint.baseUrl, roomId, authToken, endpoint.certPinSha256).devices
    }

    /** 删除当前云同步房间中已退役的旧设备槽位（禁止删除当前手机自身槽位）。 */
    suspend fun deleteCloudRoomDevice(filename: String): Boolean = withContext(Dispatchers.IO) {
        val selfFileName = "${MiennaSyncMapper.sanitizeFilename(preferences.getOrCreateClientId())}.json.gz"
        if (filename == selfFileName) {
            throw IOException("不能删除当前设备的同步槽位")
        }
        val endpoint = MiennaSyncClient.parseCloudUrlAndPin(preferences.cloudRelayUrl.get())
        val pass = preferences.cloudRelayPassphrase.get().trim()
        if (pass.length < 4) {
            throw IOException("同步口令至少需要 4 个字符")
        }
        val (roomId, authToken) = MiennaSyncClient.deriveCloudRoomAndToken(pass)
        client.deleteCloudDevice(endpoint.baseUrl, roomId, filename, authToken, endpoint.certPinSha256)
    }

    /**
     * 通过免注册轻量云中继（`mienna-relay`）执行跨公网/错峰对称同步。
     * 支持 SHA-256 零浪费跳过未变更设备包、时钟偏移护栏、部分失败可见及服务器重建自动补传。
     */
    suspend fun syncViaCloudRelay(forceCheckLocal: Boolean = false): MiennaSyncReport =
        syncViaCloudRelayImpl(forceCheckLocal)

    /**
     * 通过 WebDAV 执行离线错峰同步（与 Mienna 共用 `devices/<clientId>.json.gz` 与 `covers/<sha256>.webp` 布局）。
     * 手机与电脑完全不必同时开机或处在同一局域网。
     */
    suspend fun syncViaWebdavRelay(): MiennaSyncReport = syncViaWebdavRelayImpl()

    internal fun saveUnmatchedReport(items: List<UnmatchedSyncItem>) {
        if (items.isEmpty()) {
            preferences.lastUnmatchedReport.set("")
            return
        }
        val text = items.take(80).joinToString("\n") { u ->
            "[${u.kind}] ${u.relPath ?: u.syncUid ?: "-"} — ${u.reason}"
        }
        preferences.lastUnmatchedReport.set(text)
    }

    internal suspend fun loadSyncableMangas(): List<Manga> {
        val miennaIds = mangaRepository.getMangaIdsBySourceId(MiennaLanSource.ID).values
        val localIds = mangaRepository.getMangaIdsBySourceId(LocalSource.ID).values
        val allIds = (miennaIds + localIds).distinct()
        return allIds.mapNotNull { id -> mangaRepository.getMangaByIdOrNull(id) }
    }

    internal suspend fun List<Manga>.keysChunkedLoadChapters(): List<Chapter> {
        if (isEmpty()) return emptyList()
        return map { it.id }
            .chunked(500)
            .flatMap { chunk -> chapterRepository.getChaptersByMangaIds(chunk) }
    }

    internal suspend fun loadHistoryByChapterId(
        mangas: List<Manga>,
        chapters: List<Chapter>,
        permanentRecords: List<PermanentReadingRecord>,
    ): Map<Long, ChapterHistorySummary> {
        val hiddenByLocation = HashSet<String>()
        val visUpdatedAtByLocation = HashMap<String, Long>()
        for (rec in permanentRecords) {
            val normCh = if (rec.sourceId == LocalSource.ID) {
                MiennaSyncMapper.normalizeRelPath(rec.chapterUrl)
            } else {
                rec.chapterUrl
            }
            val locKey = "${rec.sourceId}|$normCh"
            if (rec.hidden) {
                hiddenByLocation.add(locKey)
            }
            val effVis = when {
                rec.visibilityUpdatedAt > 0L -> rec.visibilityUpdatedAt
                rec.hidden -> maxOf(rec.readAt + 1L, 1L)
                else -> rec.readAt
            }
            val prevVis = visUpdatedAtByLocation[locKey] ?: 0L
            if (effVis > prevVis) {
                visUpdatedAtByLocation[locKey] = effVis
            }
        }
        val mangaById = mangas.associateBy { it.id }
        val chapterById = chapters.associateBy { it.id }
        val result = HashMap<Long, ChapterHistorySummary>()
        for (manga in mangas) {
            val histories = historyRepository.getHistoryByMangaId(manga.id)
            for (h in histories) {
                val readAt = h.readAt?.time ?: 0L
                val dur = h.readDuration.coerceAtLeast(0L)
                val ch = chapterById[h.chapterId]
                val normChUrl = if (ch != null) {
                    if (manga.source == LocalSource.ID) MiennaSyncMapper.normalizeRelPath(ch.url) else ch.url
                } else {
                    ""
                }
                val locKey = if (normChUrl.isNotEmpty()) "${manga.source}|$normChUrl" else ""
                val isHidden = locKey.isNotEmpty() && locKey in hiddenByLocation
                val visTs = if (locKey.isNotEmpty()) visUpdatedAtByLocation[locKey] ?: 0L else 0L
                val prev = result[h.chapterId]
                result[h.chapterId] = ChapterHistorySummary(
                    historyId = h.id,
                    lastReadAt = maxOf(prev?.lastReadAt ?: 0L, readAt),
                    readDuration = maxOf(prev?.readDuration ?: 0L, dur),
                    hidden = isHidden || (prev?.hidden ?: false),
                    visibilityUpdatedAt = maxOf(prev?.visibilityUpdatedAt ?: 0L, visTs),
                )
            }
        }
        return result
    }

    internal fun resolveMangaIdentity(manga: Manga): MiennaIdentity? {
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

    internal fun resolveChapterIdentity(chapter: Chapter, parentManga: Manga): MiennaIdentity? {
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
}
