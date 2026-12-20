package eu.kanade.tachiyomi.data.mienna

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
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

private data class ChapterHistorySummary(
    val historyId: Long? = null,
    val lastReadAt: Long,
    val readDuration: Long,
    val hidden: Boolean = false,
)

private data class OutgoingSyncBundle(
    val works: List<WorkSyncDelta>,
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
    private val preferences: MiennaPreferences,
    private val client: MiennaSyncClient,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val goodDoujinStore: GoodDoujinStore,
    private val personalListStore: PersonalListStore,
    private val categoryRepository: CategoryRepository,
    private val localChapterCoverManager: LocalChapterCoverManager,
    private val randomSelectionCooldown: RandomSelectionCooldown? = null,
    private val localCoverManager: LocalCoverManager? = null,
    private val coverCache: CoverCache? = null,
    private val coverUpdateStore: MangaCoverUpdateStore? = null,
    private val sourceManager: SourceManager? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val digestJson = Json { ignoreUnknownKeys = true }
    private val lastLifecycleSyncAt = AtomicLong(0L)
    private val isApplyingRemote = AtomicBoolean(false)
    private val dirtyLock = Any()
    private var debounceSyncJob: Job? = null
    private val uploadedCoverHashes: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val _activeSyncChannel = MutableStateFlow<MiennaSyncChannel?>(null)
    val activeSyncChannel: StateFlow<MiennaSyncChannel?> = _activeSyncChannel.asStateFlow()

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
        result
    }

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
                        allChapters = allChapters,
                        historyByChapterId = historyByChapterId,
                        serverWorks = mergeResult.serverWorks,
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

                    preferences.lastSyncAt.set(mergeResult.serverTime)
                    val report = MiennaSyncReport(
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
                    val pushedTotal =
                        report.pushedWorksApplied + report.pushedChaptersApplied + report.pushedMarksApplied
                    val pulledTotal =
                        report.pulledWorksUpdated + report.pulledChaptersUpdated + report.pulledMarksUpdated
                    preferences.lastSyncSummary.set(
                        "上传 $pushedTotal · 回写 $pulledTotal" +
                            if (allUnmatched.isNotEmpty()) " · 未匹配 ${allUnmatched.size}" else "",
                    )
                    report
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

    private fun loadConsumedPeerDigests(): MutableMap<String, String> {
        val raw = preferences.cloudConsumedPeerDigestsJson.get().trim()
        if (raw.isEmpty()) return LinkedHashMap()
        return runCatching {
            digestJson.decodeFromString<Map<String, String>>(raw).toMutableMap()
        }.getOrElse { LinkedHashMap() }
    }

    private fun saveConsumedPeerDigests(map: Map<String, String>) {
        runCatching {
            preferences.cloudConsumedPeerDigestsJson.set(digestJson.encodeToString(map))
        }
    }

    /**
     * 通过免注册轻量云中继（`mienna-relay`）执行跨公网/错峰对称同步。
     * 支持 SHA-256 零浪费跳过未变更设备包、时钟偏移护栏、部分失败可见及服务器重建自动补传。
     */
    suspend fun syncViaCloudRelay(forceCheckLocal: Boolean = false): MiennaSyncReport =
        syncMutex.withLock {
            _activeSyncChannel.value = MiennaSyncChannel.CLOUD
            try {
                withContext(Dispatchers.IO) {
                    val endpoint = MiennaSyncClient.parseCloudUrlAndPin(preferences.cloudRelayUrl.get())
                    val base = endpoint.baseUrl
                    val certPin = endpoint.certPinSha256
                    val pass = preferences.cloudRelayPassphrase.get().trim()
                    if (pass.length < 4) {
                        throw IOException("同步口令至少需要 4 个字符")
                    }
                    val (roomId, authToken) = MiennaSyncClient.deriveCloudRoomAndToken(pass)

                    val roomResp = client.listCloudRoom(base, roomId, authToken, certPin)
                    if (roomResp.serverTime > 0L) {
                        val skew = System.currentTimeMillis() - roomResp.serverTime
                        if (abs(skew) > MiennaSyncMapper.MAX_FUTURE_SKEW_MS) {
                            val mins = (abs(skew) + 30_000L) / 60_000L
                            val msg = "本机系统时间与服务器相差约 $mins 分钟，已暂停同步以保护数据，请先校准系统时间"
                            preferences.cloudLastError.set(msg)
                            throw IOException(msg)
                        }
                    }

                    val selfClientId = preferences.getOrCreateClientId()
                    val selfFileName = "${MiennaSyncMapper.sanitizeFilename(selfClientId)}.json.gz"
                    val remoteSelfItem = roomResp.devices.firstOrNull { it.filename == selfFileName }
                    val remoteSelfFp = remoteSelfItem?.fingerprint()
                    val consumedMap = loadConsumedPeerDigests()

                    var skippedUnchanged = 0
                    val skippedReasons = ArrayList<String>()
                    var attemptedPeers = 0
                    var mergedPeers = 0

                    val allMangas = loadSyncableMangas()
                    val mangaById = allMangas.associateBy { it.id }
                    val allChapters = allMangas.keysChunkedLoadChapters()
                    val initialPermanent =
                        runCatching { historyRepository.exportPermanentRecords() }.getOrDefault(emptyList())
                    val historyByChapterId = loadHistoryByChapterId(allMangas, allChapters, initialPermanent)

                    var totalWorksUpdated = 0
                    var totalChaptersUpdated = 0
                    var totalTranslationsUpdated = 0
                    var totalMarksUpdated = 0
                    var totalCollectionsUpdated = 0
                    var totalCoversUpdated = 0
                    val allUnmatched = ArrayList<UnmatchedSyncItem>()

                    val downloadCover: (String) -> ByteArray? = { hash ->
                        client.downloadCloudBytes("$base/v1/rooms/$roomId/covers/$hash.webp", authToken, certPin)
                    }

                    for (dev in roomResp.devices) {
                        if (dev.filename == selfFileName || !dev.filename.endsWith(".json.gz")) continue
                        val fp = dev.fingerprint()
                        if (consumedMap[dev.filename] == fp) {
                            skippedUnchanged += 1
                            continue
                        }
                        attemptedPeers += 1
                        val raw = runCatching {
                            client.downloadCloudBytes(
                                "$base/v1/rooms/$roomId/devices/${dev.filename}",
                                authToken,
                                certPin,
                            )
                        }.getOrNull()
                        if (raw == null) {
                            skippedReasons.add("${dev.filename}: 下载失败")
                            continue
                        }
                        val env = runCatching { client.decodeEnvelopeGzip(raw) }.getOrElse { err ->
                            skippedReasons.add("${dev.filename}: 解析失败（${err.message ?: err.javaClass.simpleName}）")
                            null
                        } ?: continue
                        if (env.clientId == selfClientId) continue

                        val peerWorks = env.works.mapNotNull { w ->
                            val rel = w.relPath ?: return@mapNotNull null
                            ServerWorkSnapshot(
                                syncUid = w.syncUid ?: "",
                                relPath = rel,
                                originalTitle = rel.substringAfterLast('/'),
                                translatedTitle = w.translatedTitle,
                                favorite = w.favorite ?: false,
                                rating = w.rating,
                                notes = w.notes.orEmpty(),
                                readingMode = w.readingMode ?: "smart_spread",
                                spreadOffset = w.spreadOffset ?: 1L,
                                hiddenAt = w.hiddenAt,
                                hiddenUpdatedAt = w.hiddenUpdatedAt ?: 0L,
                                customCoverHash = w.customCoverHash,
                                coverSourceChapterRel = w.coverSourceChapterRel,
                                coverSourcePageIndex = w.coverSourcePageIndex,
                                customCoverUpdatedAt = w.customCoverUpdatedAt ?: 0L,
                                dateAdded = w.dateAdded ?: 0L,
                                chapterSortMode = w.chapterSortMode,
                                chapterSortDir = w.chapterSortDir,
                                chapterDisplayMode = w.chapterDisplayMode,
                                chapterPrefsUpdatedAt = w.chapterPrefsUpdatedAt ?: 0L,
                                updatedAt = w.updatedAt,
                            )
                        }
                        val peerChapters = env.chapters.mapNotNull { c ->
                            val rel = c.relPath ?: return@mapNotNull null
                            ServerChapterSnapshot(
                                syncUid = c.syncUid ?: "",
                                workSyncUid = "",
                                relPath = rel,
                                contentHash = c.contentHash,
                                originalTitle = rel.substringAfterLast('/'),
                                translatedTitle = c.translatedTitle,
                                pageCount = 0L,
                                readPage = c.readPage ?: 0L,
                                isRead = c.isRead ?: false,
                                bookmark = c.bookmark ?: false,
                                bookmarkUpdatedAt = c.bookmarkUpdatedAt ?: 0L,
                                lastReadAt = c.lastReadAt,
                                markedReadAt = c.markedReadAt,
                                lastOpenedAt = c.lastOpenedAt,
                                historyHiddenAt = c.historyHiddenAt,
                                historyVisibilityUpdatedAt = c.historyVisibilityUpdatedAt ?: 0L,
                                customCoverHash = c.customCoverHash,
                                coverSourcePageIndex = c.coverSourcePageIndex,
                                customCoverUpdatedAt = c.customCoverUpdatedAt ?: 0L,
                                customOrder = c.customOrder ?: 0L,
                                customOrderUpdatedAt = c.customOrderUpdatedAt ?: 0L,
                                updatedAt = c.updatedAt,
                            )
                        }

                        isApplyingRemote.set(true)
                        val stats = try {
                            applyIncomingState(
                                allMangas = allMangas,
                                mangaById = mangaById,
                                allChapters = allChapters,
                                historyByChapterId = historyByChapterId,
                                serverWorks = peerWorks,
                                serverChapters = peerChapters,
                                serverMarks = env.marks,
                                serverCollections = env.collections,
                                serverCollectionItems = env.collectionItems,
                                serverDurations = env.durations,
                                serverPersonalLists = env.personalLists,
                                serverPersonalListItems = env.personalListItems,
                                serverLedgerRecords = env.ledgerRecords,
                                serverRandomCooldowns = env.randomCooldowns,
                                coverDownloader = downloadCover,
                            )
                        } finally {
                            isApplyingRemote.set(false)
                        }
                        totalWorksUpdated += stats.worksUpdated
                        totalChaptersUpdated += stats.chaptersUpdated
                        totalTranslationsUpdated += stats.translationsUpdated
                        totalMarksUpdated += stats.marksUpdated
                        totalCollectionsUpdated += stats.collectionsUpdated
                        totalCoversUpdated += stats.coversUpdated
                        allUnmatched.addAll(stats.unmatchedDetails)
                        consumedMap[dev.filename] = fp
                        mergedPeers += 1
                    }

                    if (mergedPeers > 0) {
                        saveConsumedPeerDigests(consumedMap)
                    }

                    // 所有有变化的对端均失败时，绝不静默假成功
                    if (attemptedPeers > 0 && mergedPeers == 0 && skippedReasons.isNotEmpty()) {
                        val msg = "拉取对端同步包失败（${skippedReasons.first()}）"
                        preferences.cloudLastError.set(msg)
                        throw IOException(msg)
                    }

                    val pulledTotal = totalWorksUpdated + totalChaptersUpdated +
                        totalMarksUpdated + totalCollectionsUpdated
                    val lastUploaded = preferences.cloudLastUploadedSha256.get().trim()
                    val selfSlotMatches = remoteSelfFp != null &&
                        lastUploaded.isNotEmpty() &&
                        remoteSelfFp == lastUploaded
                    val needUpload = forceCheckLocal ||
                        preferences.cloudPendingLocalChanges.get() ||
                        pulledTotal > 0 ||
                        !selfSlotMatches

                    var pushedWorks = 0
                    var pushedChapters = 0
                    var pushedMarks = 0
                    var pushedCollections = 0
                    var skippedUpload = false
                    val now = System.currentTimeMillis()

                    if (needUpload) {
                        val refreshedMangas = loadSyncableMangas()
                        val refreshedById = refreshedMangas.associateBy { it.id }
                        val refreshedChapters = refreshedMangas.keysChunkedLoadChapters()
                        val refreshedPermanent =
                            runCatching { historyRepository.exportPermanentRecords() }.getOrDefault(emptyList())
                        val refreshedHistory =
                            loadHistoryByChapterId(refreshedMangas, refreshedChapters, refreshedPermanent)
                        val outgoing = buildOutgoingBundle(
                            allMangas = refreshedMangas,
                            mangaById = refreshedById,
                            allChapters = refreshedChapters,
                            historyByChapterId = refreshedHistory,
                            permanentRecords = refreshedPermanent,
                            since = 0L,
                        )
                        // 若服务器槽位已被重建，清空本进程封面已上传缓存以便补传
                        if (!selfSlotMatches) {
                            uploadedCoverHashes.clear()
                        }
                        for ((hash, bytes) in outgoing.coverBytesByHash) {
                            if (hash in uploadedCoverHashes) continue
                            val exists = client.cloudCoverExists(
                                "$base/v1/rooms/$roomId/covers/$hash.webp",
                                authToken,
                                certPin,
                            )
                            if (exists) {
                                uploadedCoverHashes.add(hash)
                                continue
                            }
                            val ok = runCatching {
                                client.uploadCloudBytes(
                                    "$base/v1/rooms/$roomId/covers/$hash.webp",
                                    authToken,
                                    bytes,
                                    isWebp = true,
                                    certPinSha256 = certPin,
                                )
                                true
                            }.getOrDefault(false)
                            if (ok) uploadedCoverHashes.add(hash)
                        }
                        val envelope = SyncRelayEnvelope(
                            schemaVersion = 2,
                            clientId = selfClientId,
                            deviceName = currentPhoneDeviceName(),
                            generatedAt = now,
                            works = outgoing.works,
                            chapters = outgoing.chapters,
                            marks = outgoing.marks,
                            collections = outgoing.collections,
                            collectionItems = outgoing.collectionItems,
                            durations = outgoing.durations,
                            personalLists = outgoing.personalLists,
                            personalListItems = outgoing.personalListItems,
                            ledgerRecords = outgoing.ledgerRecords,
                            randomCooldowns = outgoing.randomCooldowns,
                        )
                        val gzPayload = client.encodeEnvelopeGzip(envelope)
                        val confirmedSha = client.uploadCloudBytes(
                            "$base/v1/rooms/$roomId/devices/$selfFileName",
                            authToken,
                            gzPayload,
                            isWebp = false,
                            certPinSha256 = certPin,
                        )
                        preferences.cloudLastUploadedSha256.set(confirmedSha)
                        pushedWorks = outgoing.works.size
                        pushedChapters = outgoing.chapters.size
                        pushedMarks = outgoing.marks.size
                        pushedCollections = outgoing.collections.size
                    } else {
                        skippedUpload = true
                    }

                    saveUnmatchedReport(allUnmatched)
                    preferences.cloudRelayEnabled.set(true)
                    preferences.cloudPendingLocalChanges.set(false)
                    val partialFailure = skippedReasons.isNotEmpty()
                    if (!partialFailure) {
                        preferences.lastCloudSyncAt.set(now)
                        preferences.cloudLastError.set("")
                    } else {
                        preferences.cloudLastError.set("部分设备包拉取失败（${skippedReasons.first()}），下次将自动重试")
                    }
                    preferences.lastCloudSyncSummary.set(
                        if (skippedUpload && pulledTotal == 0) {
                            "已是最新（无需传输）"
                        } else {
                            "上传 $pushedChapters 篇 · 回写 $pulledTotal 项" +
                                if (allUnmatched.isNotEmpty()) " · 未匹配 ${allUnmatched.size}" else ""
                        },
                    )
                    MiennaSyncReport(
                        serverTime = now,
                        pushedWorksApplied = pushedWorks,
                        pushedChaptersApplied = pushedChapters,
                        pushedMarksApplied = pushedMarks,
                        pushedCollectionsApplied = pushedCollections,
                        pulledWorksUpdated = totalWorksUpdated,
                        pulledChaptersUpdated = totalChaptersUpdated,
                        pulledTranslationsUpdated = totalTranslationsUpdated,
                        pulledMarksUpdated = totalMarksUpdated,
                        pulledCollectionsUpdated = totalCollectionsUpdated,
                        pulledCoversUpdated = totalCoversUpdated,
                        unmatchedWorks = allUnmatched.count { it.kind == "work" },
                        unmatchedChapters = allUnmatched.count { it.kind == "chapter" },
                        unmatchedDetails = allUnmatched,
                        skippedUnchangedPeers = skippedUnchanged,
                        skippedUpload = skippedUpload,
                        partialFailure = partialFailure,
                        skippedPeerReasons = skippedReasons,
                    )
                }
            } catch (err: Throwable) {
                val (_, friendly) = MiennaSyncClient.classifyCloudError(err)
                preferences.cloudLastError.set(friendly)
                throw IOException(friendly, err)
            } finally {
                _activeSyncChannel.value = null
            }
        }

    /**
     * 通过 WebDAV 执行离线错峰同步（与 Mienna 共用 `devices/<clientId>.json.gz` 与 `covers/<sha256>.webp` 布局）。
     * 手机与电脑完全不必同时开机或处在同一局域网。
     */
    suspend fun syncViaWebdavRelay(): MiennaSyncReport =
        syncMutex.withLock {
            _activeSyncChannel.value = MiennaSyncChannel.WEBDAV
            try {
                withContext(Dispatchers.IO) {
                    val base = preferences.webdavUrl.get().trim().trimEnd('/')
                    if (base.isEmpty()) {
                        throw IOException("请先填写 WebDAV 目录地址")
                    }
                    val user = preferences.webdavUsername.get().trim()
                    val pass = preferences.webdavPassword.get()
                    client.ensureWebdavDirs(base, user, pass)

                    val report = runRelayTransportSync(
                        listPeerFiles = { client.listWebdavPeerFiles(base, user, pass) },
                        downloadPeerFile = { fname -> client.downloadWebdavBytes("$base/devices/$fname", user, pass) },
                        downloadCover = { hash -> client.downloadWebdavBytes("$base/covers/$hash.webp", user, pass) },
                        coverExists = { hash -> client.webdavExists("$base/covers/$hash.webp", user, pass) },
                        uploadCover = { hash, bytes ->
                            client.uploadWebdavBytes("$base/covers/$hash.webp", user, pass, bytes, isWebp = true)
                        },
                        uploadSelfFile = { fname, bytes ->
                            client.uploadWebdavBytes("$base/devices/$fname", user, pass, bytes, isWebp = false)
                        },
                    )

                    preferences.lastRelaySyncAt.set(report.serverTime)
                    val pulledTotal = report.pulledWorksUpdated + report.pulledChaptersUpdated +
                        report.pulledMarksUpdated + report.pulledCollectionsUpdated
                    preferences.lastRelaySyncSummary.set(
                        "上传 ${report.pushedChaptersApplied} 篇 · 回写 $pulledTotal 项" +
                            if (report.unmatchedDetails.isNotEmpty()) " · 未匹配 ${report.unmatchedDetails.size}" else "",
                    )
                    report
                }
            } finally {
                _activeSyncChannel.value = null
            }
        }

    private suspend fun runRelayTransportSync(
        listPeerFiles: () -> List<String>,
        downloadPeerFile: (String) -> ByteArray?,
        downloadCover: (String) -> ByteArray?,
        coverExists: (String) -> Boolean,
        uploadCover: (String, ByteArray) -> Unit,
        uploadSelfFile: (String, ByteArray) -> Unit,
    ): MiennaSyncReport {
        val selfClientId = preferences.getOrCreateClientId()
        val selfFileName = "${MiennaSyncMapper.sanitizeFilename(selfClientId)}.json.gz"

        val allMangas = loadSyncableMangas()
        val mangaById = allMangas.associateBy { it.id }
        val allChapters = allMangas.keysChunkedLoadChapters()
        val initialPermanent = runCatching { historyRepository.exportPermanentRecords() }.getOrDefault(emptyList())
        val historyByChapterId = loadHistoryByChapterId(allMangas, allChapters, initialPermanent)

        var totalWorksUpdated = 0
        var totalChaptersUpdated = 0
        var totalTranslationsUpdated = 0
        var totalMarksUpdated = 0
        var totalCollectionsUpdated = 0
        var totalCoversUpdated = 0
        val allUnmatched = ArrayList<UnmatchedSyncItem>()

        // 1) 拉取并合并对端设备的同步包
        val peerFiles = listPeerFiles()
        for (fname in peerFiles) {
            if (fname == selfFileName) continue
            val raw = downloadPeerFile(fname) ?: continue
            val env = runCatching { client.decodeEnvelopeGzip(raw) }.getOrNull() ?: continue
            if (env.clientId == selfClientId) continue

            val peerWorks = env.works.mapNotNull { w ->
                val rel = w.relPath ?: return@mapNotNull null
                ServerWorkSnapshot(
                    syncUid = w.syncUid ?: "",
                    relPath = rel,
                    originalTitle = rel.substringAfterLast('/'),
                    translatedTitle = w.translatedTitle,
                    favorite = w.favorite ?: false,
                    rating = w.rating,
                    notes = w.notes.orEmpty(),
                    readingMode = w.readingMode ?: "smart_spread",
                    spreadOffset = w.spreadOffset ?: 1L,
                    hiddenAt = w.hiddenAt,
                    hiddenUpdatedAt = w.hiddenUpdatedAt ?: 0L,
                    customCoverHash = w.customCoverHash,
                    coverSourceChapterRel = w.coverSourceChapterRel,
                    coverSourcePageIndex = w.coverSourcePageIndex,
                    customCoverUpdatedAt = w.customCoverUpdatedAt ?: 0L,
                    dateAdded = w.dateAdded ?: 0L,
                    chapterSortMode = w.chapterSortMode,
                    chapterSortDir = w.chapterSortDir,
                    chapterDisplayMode = w.chapterDisplayMode,
                    chapterPrefsUpdatedAt = w.chapterPrefsUpdatedAt ?: 0L,
                    updatedAt = w.updatedAt,
                )
            }
            val peerChapters = env.chapters.mapNotNull { c ->
                val rel = c.relPath ?: return@mapNotNull null
                ServerChapterSnapshot(
                    syncUid = c.syncUid ?: "",
                    workSyncUid = "",
                    relPath = rel,
                    contentHash = c.contentHash,
                    originalTitle = rel.substringAfterLast('/'),
                    translatedTitle = c.translatedTitle,
                    pageCount = 0L,
                    readPage = c.readPage ?: 0L,
                    isRead = c.isRead ?: false,
                    bookmark = c.bookmark ?: false,
                    bookmarkUpdatedAt = c.bookmarkUpdatedAt ?: 0L,
                    lastReadAt = c.lastReadAt,
                    markedReadAt = c.markedReadAt,
                    lastOpenedAt = c.lastOpenedAt,
                    historyHiddenAt = c.historyHiddenAt,
                    historyVisibilityUpdatedAt = c.historyVisibilityUpdatedAt ?: 0L,
                    customCoverHash = c.customCoverHash,
                    coverSourcePageIndex = c.coverSourcePageIndex,
                    customCoverUpdatedAt = c.customCoverUpdatedAt ?: 0L,
                    customOrder = c.customOrder ?: 0L,
                    customOrderUpdatedAt = c.customOrderUpdatedAt ?: 0L,
                    updatedAt = c.updatedAt,
                )
            }

            val stats = applyIncomingState(
                allMangas = allMangas,
                mangaById = mangaById,
                allChapters = allChapters,
                historyByChapterId = historyByChapterId,
                serverWorks = peerWorks,
                serverChapters = peerChapters,
                serverMarks = env.marks,
                serverCollections = env.collections,
                serverCollectionItems = env.collectionItems,
                serverDurations = env.durations,
                serverPersonalLists = env.personalLists,
                serverPersonalListItems = env.personalListItems,
                serverLedgerRecords = env.ledgerRecords,
                serverRandomCooldowns = env.randomCooldowns,
                coverDownloader = downloadCover,
            )
            totalWorksUpdated += stats.worksUpdated
            totalChaptersUpdated += stats.chaptersUpdated
            totalTranslationsUpdated += stats.translationsUpdated
            totalMarksUpdated += stats.marksUpdated
            totalCollectionsUpdated += stats.collectionsUpdated
            totalCoversUpdated += stats.coversUpdated
            allUnmatched.addAll(stats.unmatchedDetails)
        }

        // 2) 重新采样合并后的最新全量状态并上传本设备槽位
        val refreshedMangas = loadSyncableMangas()
        val refreshedById = refreshedMangas.associateBy { it.id }
        val refreshedChapters = refreshedMangas.keysChunkedLoadChapters()
        val refreshedPermanent = runCatching { historyRepository.exportPermanentRecords() }.getOrDefault(emptyList())
        val refreshedHistory = loadHistoryByChapterId(refreshedMangas, refreshedChapters, refreshedPermanent)
        val outgoing = buildOutgoingBundle(
            allMangas = refreshedMangas,
            mangaById = refreshedById,
            allChapters = refreshedChapters,
            historyByChapterId = refreshedHistory,
            permanentRecords = refreshedPermanent,
            since = 0L,
        )

        for ((hash, bytes) in outgoing.coverBytesByHash) {
            if (!coverExists(hash)) {
                runCatching { uploadCover(hash, bytes) }
            }
        }

        val now = System.currentTimeMillis()
        val envelope = SyncRelayEnvelope(
            schemaVersion = 2,
            clientId = selfClientId,
            deviceName = currentPhoneDeviceName(),
            generatedAt = now,
            works = outgoing.works,
            chapters = outgoing.chapters,
            marks = outgoing.marks,
            collections = outgoing.collections,
            collectionItems = outgoing.collectionItems,
            durations = outgoing.durations,
            personalLists = outgoing.personalLists,
            personalListItems = outgoing.personalListItems,
            ledgerRecords = outgoing.ledgerRecords,
            randomCooldowns = outgoing.randomCooldowns,
        )
        val gzPayload = client.encodeEnvelopeGzip(envelope)
        uploadSelfFile(selfFileName, gzPayload)

        saveUnmatchedReport(allUnmatched)

        return MiennaSyncReport(
            serverTime = now,
            pushedWorksApplied = outgoing.works.size,
            pushedChaptersApplied = outgoing.chapters.size,
            pushedMarksApplied = outgoing.marks.size,
            pushedCollectionsApplied = outgoing.collections.size,
            pulledWorksUpdated = totalWorksUpdated,
            pulledChaptersUpdated = totalChaptersUpdated,
            pulledTranslationsUpdated = totalTranslationsUpdated,
            pulledMarksUpdated = totalMarksUpdated,
            pulledCollectionsUpdated = totalCollectionsUpdated,
            pulledCoversUpdated = totalCoversUpdated,
            unmatchedWorks = allUnmatched.count { it.kind == "work" },
            unmatchedChapters = allUnmatched.count { it.kind == "chapter" },
            unmatchedDetails = allUnmatched,
        )
    }

    private fun saveUnmatchedReport(items: List<UnmatchedSyncItem>) {
        if (items.isEmpty()) {
            preferences.lastUnmatchedReport.set("")
            return
        }
        val text = items.take(80).joinToString("\n") { u ->
            "[${u.kind}] ${u.relPath ?: u.syncUid ?: "-"} — ${u.reason}"
        }
        preferences.lastUnmatchedReport.set(text)
    }

    private suspend fun buildOutgoingBundle(
        allMangas: List<Manga>,
        mangaById: Map<Long, Manga>,
        allChapters: List<Chapter>,
        historyByChapterId: Map<Long, ChapterHistorySummary>,
        permanentRecords: List<PermanentReadingRecord>,
        since: Long,
    ): OutgoingSyncBundle {
        val now = System.currentTimeMillis()
        val clientId = preferences.getOrCreateClientId()
        val coverBytesByHash = HashMap<String, ByteArray>()

        val works = allMangas.mapNotNull { manga ->
            buildOutgoingWorkDelta(manga, since, coverBytesByHash)
        }

        val chapters = ArrayList<ChapterSyncDelta>()
        val durations = ArrayList<DurationBucketSyncRecord>()
        val chapterById = HashMap<Long, Chapter>(allChapters.size)

        for (chapter in allChapters) {
            chapterById[chapter.id] = chapter
            val parentManga = mangaById[chapter.mangaId] ?: continue
            val identity = resolveChapterIdentity(chapter, parentManga) ?: continue
            val hist = historyByChapterId[chapter.id]
            val lastReadAt = maxOf(hist?.lastReadAt ?: 0L, chapter.markedReadAt)

            var customCoverHash: String? = null
            if (parentManga.source == LocalSource.ID) {
                val coverBytes = localChapterCoverManager.exportCustom(chapter.id)
                if (coverBytes != null && coverBytes.isNotEmpty()) {
                    val h = MiennaSyncMapper.sha256Hex(coverBytes)
                    customCoverHash = h
                    coverBytesByHash.putIfAbsent(h, coverBytes)
                }
            }

            buildOutgoingChapterDelta(
                chapter = chapter,
                identity = identity,
                lastReadAt = lastReadAt,
                historyHidden = hist?.hidden ?: false,
                customCoverHash = customCoverHash,
                since = since,
            )?.let(chapters::add)

            val durMs = hist?.readDuration ?: 0L
            if (durMs > 0L) {
                durations.add(
                    DurationBucketSyncRecord(
                        chapterSyncUid = identity.syncUid.ifEmpty { null },
                        relPath = identity.relPath.ifEmpty { null },
                        clientId = clientId,
                        durationMs = durMs,
                        updatedAt = maxOf(lastReadAt, now),
                    ),
                )
            }
        }

        // 好本子 & 旧版兼容标记
        val marks = ArrayList<MarkSyncRecord>()
        for (mark in goodDoujinStore.marks.value) {
            val ch = chapterById[mark.chapterId] ?: continue
            val parent = mangaById[ch.mangaId] ?: continue
            val identity = resolveChapterIdentity(ch, parent) ?: continue
            marks.add(
                MarkSyncRecord(
                    chapterSyncUid = identity.syncUid.ifEmpty { null },
                    relPath = identity.relPath.ifEmpty { null },
                    listType = "good_doujin",
                    markedAt = mark.markedAt.coerceAtLeast(1L),
                    deletedAt = null,
                    updatedAt = mark.markedAt.coerceAtLeast(1L),
                ),
            )
        }

        // 完整自定义个人清单（PersonalListStore）+ 作品级/篇目级条目 + 轻量删除墓碑
        val personalSnapshot = personalListStore.snapshot()
        val tombstones = personalListStore.exportTombstones()
        val listById = personalSnapshot.lists.associateBy { it.id }
        val activeListKeys = HashSet<String>()
        val personalLists =
            ArrayList<PersonalListSyncRecord>(personalSnapshot.lists.size + tombstones.deletedLists.size)
        for (pl in personalSnapshot.lists) {
            val key = PersonalListStore.tombstoneListKey(pl.slug, pl.name)
            activeListKeys.add(key)
            personalLists.add(
                PersonalListSyncRecord(
                    syncUid = pl.slug?.let { "preset:$it" },
                    slug = pl.slug,
                    name = pl.name,
                    colorKey = pl.colorKey,
                    iconKey = pl.iconKey,
                    sortOrder = pl.sortOrder.toLong(),
                    createdAt = pl.createdAt.coerceAtLeast(1L),
                    updatedAt = pl.createdAt.coerceAtLeast(1L),
                    deletedAt = null,
                ),
            )
        }
        for ((listKey, deletedAt) in tombstones.deletedLists) {
            if (listKey in activeListKeys || deletedAt <= 0L) continue
            val (slug, name) = if (listKey.startsWith("slug:")) {
                val s = listKey.removePrefix("slug:")
                s to s
            } else {
                null to listKey.removePrefix("name:")
            }
            if (name.isBlank()) continue
            personalLists.add(
                PersonalListSyncRecord(
                    syncUid = slug?.let { "preset:$it" },
                    slug = slug,
                    name = name,
                    createdAt = deletedAt,
                    updatedAt = deletedAt,
                    deletedAt = deletedAt,
                ),
            )
        }

        val personalListItems = ArrayList<PersonalListItemSyncRecord>()
        val activeItemKeys = HashSet<String>()
        val defaultMarksListId = personalSnapshot.lists
            .firstOrNull { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
            ?.id

        for (item in personalSnapshot.items) {
            val list = listById[item.listId] ?: continue
            val parent = mangaById[item.mangaId] ?: continue
            val workIdentity = resolveMangaIdentity(parent) ?: continue
            val listKey = PersonalListStore.tombstoneListKey(list.slug, list.name)
            val chapterId = item.chapterId
            if (chapterId != null) {
                val ch = chapterById[chapterId] ?: continue
                val chIdentity = resolveChapterIdentity(ch, parent) ?: continue
                PersonalListStore.tombstoneItemKeyFromRel(listKey, workIdentity.relPath, chIdentity.relPath)
                    ?.let(activeItemKeys::add)
                personalListItems.add(
                    PersonalListItemSyncRecord(
                        listSyncUid = list.slug?.let { "preset:$it" },
                        listSlug = list.slug,
                        listName = list.name,
                        workSyncUid = workIdentity.syncUid.ifEmpty { null },
                        workRelPath = workIdentity.relPath.ifEmpty { null },
                        chapterSyncUid = chIdentity.syncUid.ifEmpty { null },
                        chapterRelPath = chIdentity.relPath.ifEmpty { null },
                        note = item.note,
                        addedAt = item.addedAt.coerceAtLeast(1L),
                        updatedAt = item.addedAt.coerceAtLeast(1L),
                        deletedAt = null,
                    ),
                )
                if (item.listId == defaultMarksListId) {
                    marks.add(
                        MarkSyncRecord(
                            chapterSyncUid = chIdentity.syncUid.ifEmpty { null },
                            relPath = chIdentity.relPath.ifEmpty { null },
                            listType = "flag",
                            markedAt = item.addedAt.coerceAtLeast(1L),
                            deletedAt = null,
                            updatedAt = item.addedAt.coerceAtLeast(1L),
                        ),
                    )
                }
            } else {
                PersonalListStore.tombstoneItemKeyFromRel(listKey, workIdentity.relPath, null)
                    ?.let(activeItemKeys::add)
                personalListItems.add(
                    PersonalListItemSyncRecord(
                        listSyncUid = list.slug?.let { "preset:$it" },
                        listSlug = list.slug,
                        listName = list.name,
                        workSyncUid = workIdentity.syncUid.ifEmpty { null },
                        workRelPath = workIdentity.relPath.ifEmpty { null },
                        chapterSyncUid = null,
                        chapterRelPath = null,
                        note = item.note,
                        addedAt = item.addedAt.coerceAtLeast(1L),
                        updatedAt = item.addedAt.coerceAtLeast(1L),
                        deletedAt = null,
                    ),
                )
            }
        }
        for ((itemKey, deletedAt) in tombstones.deletedItems) {
            if (itemKey in activeItemKeys || deletedAt <= 0L) continue
            val sepIdx = itemKey.indexOf('|')
            if (sepIdx <= 0) continue
            val listKey = itemKey.substring(0, sepIdx)
            val targetPart = itemKey.substring(sepIdx + 1)
            val (listSlug, listName) = if (listKey.startsWith("slug:")) {
                val s = listKey.removePrefix("slug:")
                s to (personalSnapshot.lists.firstOrNull { it.slug == s }?.name ?: s)
            } else {
                null to listKey.removePrefix("name:")
            }
            val (workRel, chapterRel) = when {
                targetPart.startsWith("c:") -> null to targetPart.removePrefix("c:")
                targetPart.startsWith("w:") -> targetPart.removePrefix("w:") to null
                else -> continue
            }
            personalListItems.add(
                PersonalListItemSyncRecord(
                    listSyncUid = listSlug?.let { "preset:$it" },
                    listSlug = listSlug,
                    listName = listName,
                    workRelPath = workRel,
                    chapterRelPath = chapterRel,
                    note = "",
                    addedAt = deletedAt,
                    updatedAt = deletedAt,
                    deletedAt = deletedAt,
                ),
            )
        }

        // 永久阅读账本（含本地源与线上源历史记录与隐藏态）
        val ledgerRecords = permanentRecords.mapNotNull { rec ->
            if (rec.recordKey.isBlank() || rec.workKey.isBlank()) return@mapNotNull null
            val normMangaUrl = if (rec.sourceId == LocalSource.ID) {
                MiennaSyncMapper.normalizeRelPath(rec.mangaUrl)
            } else {
                rec.mangaUrl
            }
            val normChapterUrl = if (rec.sourceId == LocalSource.ID) {
                MiennaSyncMapper.normalizeRelPath(rec.chapterUrl)
            } else {
                rec.chapterUrl
            }
            // 若在手机端被隐藏，将 visibilityUpdatedAt 置为 readAt + 1 以覆盖尚未隐藏时的旧 readAt，
            // 同时不阻挡未来更新的阅读活动（T_new > readAt + 1）自动重新显示。
            val visTs = if (rec.hidden) maxOf(rec.readAt + 1L, 1L) else rec.readAt
            ReadingLedgerSyncRecord(
                recordKey = rec.recordKey,
                workKey = rec.workKey,
                sourceId = rec.sourceId,
                mangaUrl = normMangaUrl,
                mangaTitle = rec.mangaTitle,
                chapterUrl = normChapterUrl,
                chapterName = rec.chapterName,
                readAt = rec.readAt.coerceAtLeast(0L),
                readDuration = rec.readDuration.coerceAtLeast(0L),
                hasReadActivity = rec.hasReadActivity,
                completed = rec.completed,
                stateVersion = rec.stateVersion.coerceAtLeast(0L),
                stateActor = rec.stateActor,
                hidden = rec.hidden,
                visibilityUpdatedAt = visTs,
                updatedAt = maxOf(rec.readAt, visTs, 1L),
            )
        }

        // 50 部 / 1 小时随机冷却池
        val randomCooldowns = randomSelectionCooldown
            ?.exportActiveEntries()
            .orEmpty()
            .mapNotNull { (mangaId, pickedAt) ->
                val manga = mangaById[mangaId] ?: return@mapNotNull null
                val identity = resolveMangaIdentity(manga) ?: return@mapNotNull null
                RandomCooldownSyncRecord(
                    workSyncUid = identity.syncUid.ifEmpty { null },
                    workRelPath = identity.relPath.ifEmpty { null },
                    pickedAt = pickedAt,
                )
            }

        // 书架分类与归属
        val allCategories = categoryRepository.getAll().filterNot { it.isSystemCategory }
        val collections = allCategories.map { cat ->
            CollectionSyncRecord(
                syncUid = null,
                name = cat.name,
                sortOrder = cat.order,
                deletedAt = null,
                updatedAt = now,
            )
        }
        val collectionItems = ArrayList<CollectionItemSyncRecord>()
        for (manga in allMangas) {
            val identity = resolveMangaIdentity(manga) ?: continue
            val cats = categoryRepository.getCategoriesByMangaId(manga.id).filterNot { it.isSystemCategory }
            for (cat in cats) {
                collectionItems.add(
                    CollectionItemSyncRecord(
                        collectionSyncUid = null,
                        collectionName = cat.name,
                        workSyncUid = identity.syncUid.ifEmpty { null },
                        workRelPath = identity.relPath.ifEmpty { null },
                        deletedAt = null,
                        updatedAt = now,
                    ),
                )
            }
        }

        return OutgoingSyncBundle(
            works = works,
            chapters = chapters,
            marks = marks,
            collections = collections,
            collectionItems = collectionItems,
            durations = durations,
            personalLists = personalLists,
            personalListItems = personalListItems,
            ledgerRecords = ledgerRecords,
            randomCooldowns = randomCooldowns,
            coverBytesByHash = coverBytesByHash,
        )
    }

    private data class PullApplyStats(
        val worksUpdated: Int,
        val chaptersUpdated: Int,
        val translationsUpdated: Int,
        val marksUpdated: Int,
        val collectionsUpdated: Int,
        val coversUpdated: Int,
        val unmatchedDetails: List<UnmatchedSyncItem>,
    )

    private suspend fun applyIncomingState(
        allMangas: List<Manga>,
        mangaById: Map<Long, Manga>,
        allChapters: List<Chapter>,
        historyByChapterId: Map<Long, ChapterHistorySummary>,
        serverWorks: List<ServerWorkSnapshot>,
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

        val (worksUpdated, workCoversUpdated, workIdentityIndex, matchedMangaByKey) = applyServerWorks(
            localMangas = allMangas,
            serverWorks = serverWorks,
            coverDownloader = coverDownloader,
            unmatched = unmatched,
        )
        val (chaptersUpdated, translationsUpdated, chapterCoversUpdated, matchedChapterByKey) = applyServerChapters(
            localChapters = freshChapters,
            mangaById = mangaById,
            workIdentityIndex = workIdentityIndex,
            historyByChapterId = freshHistoryByChapterId,
            serverChapters = serverChapters,
            explicitUnreadRelPaths = explicitUnreadRelPaths,
            coverDownloader = coverDownloader,
            unmatched = unmatched,
        )
        val coversUpdated = workCoversUpdated + chapterCoversUpdated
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
            unmatchedDetails = unmatched,
        )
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

    private suspend fun loadHistoryByChapterId(
        mangas: List<Manga>,
        chapters: List<Chapter>,
        permanentRecords: List<PermanentReadingRecord>,
    ): Map<Long, ChapterHistorySummary> {
        val hiddenByLocation = HashSet<String>()
        for (rec in permanentRecords) {
            if (!rec.hidden) continue
            val normCh = if (rec.sourceId == LocalSource.ID) {
                MiennaSyncMapper.normalizeRelPath(rec.chapterUrl)
            } else {
                rec.chapterUrl
            }
            hiddenByLocation.add("${rec.sourceId}|$normCh")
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
                val isHidden = normChUrl.isNotEmpty() && "${manga.source}|$normChUrl" in hiddenByLocation
                val prev = result[h.chapterId]
                result[h.chapterId] = ChapterHistorySummary(
                    historyId = h.id,
                    lastReadAt = maxOf(prev?.lastReadAt ?: 0L, readAt),
                    readDuration = maxOf(prev?.readDuration ?: 0L, dur),
                    hidden = isHidden || (prev?.hidden ?: false),
                )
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

    private fun encodeLightweightCoverWebp(rawBytes: ByteArray): ByteArray? {
        if (rawBytes.isEmpty()) return null
        val isWebp = rawBytes.size >= 12 &&
            rawBytes[0] == 'R'.code.toByte() &&
            rawBytes[1] == 'I'.code.toByte() &&
            rawBytes[2] == 'F'.code.toByte() &&
            rawBytes[3] == 'F'.code.toByte() &&
            rawBytes[8] == 'W'.code.toByte() &&
            rawBytes[9] == 'E'.code.toByte() &&
            rawBytes[10] == 'B'.code.toByte() &&
            rawBytes[11] == 'P'.code.toByte()
        if (isWebp && rawBytes.size <= MAX_SYNC_COVER_BYTES) {
            return rawBytes
        }
        val transcoded = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null
            var sample = 1
            while (srcW / (sample * 2) >= SYNC_COVER_MAX_WIDTH && srcH / (sample * 2) >= SYNC_COVER_MAX_HEIGHT) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: return@runCatching null
            val scaled = if (decoded.width > SYNC_COVER_MAX_WIDTH || decoded.height > SYNC_COVER_MAX_HEIGHT) {
                val scale = minOf(
                    SYNC_COVER_MAX_WIDTH.toFloat() / decoded.width.toFloat(),
                    SYNC_COVER_MAX_HEIGHT.toFloat() / decoded.height.toFloat(),
                )
                val dstW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val dstH = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
            val out = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            val ok = scaled.compress(fmt, SYNC_COVER_WEBP_QUALITY, out)
            scaled.recycle()
            if (ok && out.size() in 1..MAX_SYNC_COVER_BYTES) out.toByteArray() else null
        }.getOrNull()
        if (transcoded != null) return transcoded
        return rawBytes.takeIf { it.size <= MAX_SYNC_COVER_BYTES }
    }

    private fun buildOutgoingWorkDelta(
        manga: Manga,
        since: Long,
        coverBytesByHash: MutableMap<String, ByteArray>,
    ): WorkSyncDelta? {
        val identity = resolveMangaIdentity(manga) ?: return null
        val favModifiedMs = MiennaSyncMapper.normalizeToMillis(manga.favoriteModifiedAt ?: 0L)
        val lastModifiedMs = MiennaSyncMapper.normalizeToMillis(manga.lastModifiedAt)
        val memoCoverAt = MiennaSyncMapper.readMemoLong(manga.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT) ?: 0L
        val customCacheFile = coverCache?.getCustomCoverFile(manga.id)?.takeIf { it.isFile && it.length() > 0L }
        val isCustomCover = MiennaSyncMapper.isExplicitCustomCover(manga.memo, customCacheFile != null)

        var customCoverHash: String? = null
        var coverSourceChapterRel: String? = null
        var coverSourcePageIndex: Long? = null
        var customCoverUpdatedAt: Long? = null

        if (isCustomCover) {
            coverSourceChapterRel =
                MiennaSyncMapper.readMemoString(manga.memo, MiennaSyncMapper.MEMO_KEY_COVER_CHAPTER_REL)
            coverSourcePageIndex =
                MiennaSyncMapper.readMemoLong(manga.memo, MiennaSyncMapper.MEMO_KEY_COVER_PAGE_INDEX)
            val coverTs = maxOf(
                memoCoverAt,
                if (customCacheFile != null) manga.coverLastModified else 0L,
            ).coerceAtLeast(1L)
            customCoverUpdatedAt = coverTs

            val rawCoverBytes = runCatching {
                when {
                    customCacheFile != null -> customCacheFile.readBytes()
                    manga.source == LocalSource.ID -> localCoverManager?.find(manga.url)
                        ?.openInputStream()
                        ?.use { it.readBytes() }
                    else -> null
                }
            }.getOrNull()
            val webpBytes = rawCoverBytes?.let(::encodeLightweightCoverWebp)
            if (webpBytes != null && webpBytes.isNotEmpty()) {
                val hash = MiennaSyncMapper.sha256Hex(webpBytes)
                customCoverHash = hash
                coverBytesByHash.putIfAbsent(hash, webpBytes)
            } else {
                customCoverHash =
                    MiennaSyncMapper.readMemoString(manga.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_HASH)
            }
        }

        val memoChapterPrefsAt = MiennaSyncMapper.readMemoLong(manga.memo, MiennaSyncMapper.MEMO_KEY_CHAPTER_PREFS_AT) ?: 0L
        val hasExplicitChapterPrefs = manga.chapterFlags != 0L || memoChapterPrefsAt > 0L
        val (chapterSortMode, chapterSortDir, chapterDisplayMode) = if (hasExplicitChapterPrefs) {
            MiennaSyncMapper.chapterFlagsToMiennaPrefs(manga.chapterFlags)
        } else {
            Triple(null, null, null)
        }
        val chapterPrefsUpdatedAt = if (hasExplicitChapterPrefs) {
            maxOf(memoChapterPrefsAt, lastModifiedMs).coerceAtLeast(1L)
        } else {
            null
        }

        val updatedAt = maxOf(
            favModifiedMs,
            lastModifiedMs,
            manga.dateAdded,
            customCoverUpdatedAt ?: 0L,
            chapterPrefsUpdatedAt ?: 0L,
        )
        if (since > 0L && updatedAt <= since) return null

        return WorkSyncDelta(
            syncUid = identity.syncUid.ifEmpty { null },
            relPath = identity.relPath.ifEmpty { null },
            translatedTitle = null,
            favorite = manga.favorite,
            notes = manga.notes.takeIf { it.isNotBlank() },
            customCoverHash = customCoverHash,
            coverSourceChapterRel = coverSourceChapterRel,
            coverSourcePageIndex = coverSourcePageIndex,
            customCoverUpdatedAt = customCoverUpdatedAt,
            dateAdded = manga.dateAdded.takeIf { it > 0L },
            chapterSortMode = chapterSortMode,
            chapterSortDir = chapterSortDir,
            chapterDisplayMode = chapterDisplayMode,
            chapterPrefsUpdatedAt = chapterPrefsUpdatedAt,
            updatedAt = updatedAt.coerceAtLeast(1L),
        )
    }

    private fun buildOutgoingChapterDelta(
        chapter: Chapter,
        identity: MiennaIdentity,
        lastReadAt: Long,
        historyHidden: Boolean,
        customCoverHash: String?,
        since: Long,
    ): ChapterSyncDelta? {
        val lastModifiedMs = MiennaSyncMapper.normalizeToMillis(chapter.lastModifiedAt)
        val memoCoverAt = MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT) ?: 0L
        val memoCustomOrderAt =
            MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_ORDER_AT) ?: 0L
        val coverSourcePageIndex =
            MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_COVER_PAGE_INDEX)
        val visibilityTs = if (historyHidden) maxOf(lastReadAt + 1L, 1L) else lastReadAt
        val updatedAt = maxOf(lastModifiedMs, lastReadAt, visibilityTs, memoCoverAt, memoCustomOrderAt)
        val hasCustomCover = customCoverHash != null || coverSourcePageIndex != null
        val hasCustomOrder = chapter.customOrder > 0L || memoCustomOrderAt > 0L
        val hasLocalState = chapter.read ||
            chapter.lastPageRead > 0L ||
            lastReadAt > 0L ||
            historyHidden ||
            chapter.bookmark ||
            !chapter.translatedNameOrNull.isNullOrEmpty() ||
            hasCustomCover ||
            hasCustomOrder
        if (!hasLocalState) return null
        if (since > 0L && updatedAt <= since) return null

        val readPageZeroBased = MiennaSyncMapper.mihonToMiennaReadPage(
            read = chapter.read,
            lastPageRead = chapter.lastPageRead,
            totalPages = chapter.totalPages,
        )
        val effectiveCoverTs = if (hasCustomCover) {
            maxOf(memoCoverAt, updatedAt).coerceAtLeast(1L)
        } else {
            null
        }
        val effectiveCustomOrderTs = if (hasCustomOrder) {
            maxOf(memoCustomOrderAt, lastModifiedMs).coerceAtLeast(1L)
        } else {
            null
        }

        return ChapterSyncDelta(
            syncUid = identity.syncUid.ifEmpty { null },
            relPath = identity.relPath.ifEmpty { null },
            translatedTitle = chapter.translatedNameOrNull,
            readPage = readPageZeroBased,
            isRead = chapter.read,
            bookmark = chapter.bookmark,
            bookmarkUpdatedAt = updatedAt.coerceAtLeast(1L),
            lastReadAt = lastReadAt.takeIf { it > 0L },
            markedReadAt = chapter.markedReadAt.takeIf { it > 0L },
            lastOpenedAt = lastReadAt.takeIf { it > 0L },
            historyHiddenAt = if (historyHidden) visibilityTs else null,
            historyVisibilityUpdatedAt = visibilityTs.takeIf { it > 0L },
            customCoverHash = customCoverHash,
            coverSourcePageIndex = coverSourcePageIndex,
            customCoverUpdatedAt = effectiveCoverTs,
            customOrder = if (hasCustomOrder) chapter.customOrder else null,
            customOrderUpdatedAt = effectiveCustomOrderTs,
            updatedAt = updatedAt.coerceAtLeast(1L),
        )
    }

    private data class WorkApplyResult(
        val updatedCount: Int,
        val coversUpdated: Int,
        val syncUidByMangaId: Map<Long, String>,
        val lookupByKey: Map<String, List<Manga>>,
    )

    private suspend fun applyServerWorks(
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
            return WorkApplyResult(0, 0, emptyMap(), byKey)
        }

        val now = System.currentTimeMillis()
        val updates = ArrayList<MangaUpdate>()
        val matchedMangaSyncUid = HashMap<Long, String>()
        var coversUpdated = 0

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

                // 同步作品主自定义封面（仅当远端显式存在更新的自定义封面哈希或页指针时）
                var nextThumbnailUrl: String? = null
                var nextCoverLastModified: Long? = null
                val remoteHash = sw.customCoverHash?.trim().orEmpty()
                val remoteHasPointer =
                    !sw.coverSourceChapterRel.isNullOrBlank() && (sw.coverSourcePageIndex ?: -1L) >= 0L
                val localCoverAt = MiennaSyncMapper.readMemoLong(
                    workingMemo,
                    MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT,
                ) ?: 0L
                val localCoverHash = MiennaSyncMapper.readMemoString(
                    workingMemo,
                    MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_HASH,
                )
                if (
                    manga.source == LocalSource.ID &&
                    localCoverManager != null &&
                    MiennaSyncMapper.shouldApplyRemoteCover(
                        localCoverAtMs = localCoverAt,
                        localCoverHash = localCoverHash,
                        remoteCoverAtMs = sw.customCoverUpdatedAt,
                        remoteCoverHash = remoteHash,
                        remoteHasPagePointer = remoteHasPointer,
                        nowMs = now,
                    )
                ) {
                    val clampedCoverTs = MiennaSyncMapper.clampRemoteTs(sw.customCoverUpdatedAt, now)
                    val downloaded = if (remoteHash.length >= 16) {
                        runCatching { coverDownloader(remoteHash) }.getOrNull()
                    } else {
                        null
                    }
                    if (downloaded != null && downloaded.isNotEmpty()) {
                        val coverUri = runCatching {
                            localCoverManager?.update(manga.toSManga(), ByteArrayInputStream(downloaded))?.uri?.toString()
                        }.getOrNull()
                        if (coverUri != null) {
                            runCatching { coverCache?.deleteCustomCover(manga.id) }
                            runCatching {
                                (sourceManager?.get(LocalSource.ID) as? LocalSource)
                                    ?.refreshMangaCover(manga.url, coverUri)
                            }
                            coverUpdateStore?.publish(manga.id, MangaCoverUpdate(coverUri, clampedCoverTs))
                            nextThumbnailUrl = coverUri
                            nextCoverLastModified = clampedCoverTs
                            workingMemo = MiennaSyncMapper.withCustomCoverMeta(
                                memo = workingMemo,
                                updatedAtMs = clampedCoverTs,
                                coverHash = remoteHash,
                                sourceChapterRel = sw.coverSourceChapterRel,
                                sourcePageIndex = sw.coverSourcePageIndex,
                            )
                            memoChanged = true
                            coversUpdated++
                        }
                    } else if (remoteHasPointer) {
                        workingMemo = MiennaSyncMapper.withCustomCoverMeta(
                            memo = workingMemo,
                            updatedAtMs = clampedCoverTs,
                            coverHash = remoteHash.takeIf { it.length >= 16 },
                            sourceChapterRel = sw.coverSourceChapterRel,
                            sourcePageIndex = sw.coverSourcePageIndex,
                        )
                        memoChanged = true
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
        return WorkApplyResult(updates.size, coversUpdated, matchedMangaSyncUid, byKey)
    }

    private data class ChapterApplyResult(
        val updatedCount: Int,
        val translationsUpdated: Int,
        val coversUpdated: Int,
        val lookupByKey: Map<String, List<Chapter>>,
    )

    private suspend fun applyServerChapters(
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
            return ChapterApplyResult(0, 0, 0, byKey)
        }

        val chapterUpdates = ArrayList<ChapterUpdate>()
        val historyUpdates = ArrayList<HistoryUpdate>()
        val historyIdsToHide = LinkedHashSet<Long>()
        var translationsUpdated = 0
        var coversUpdated = 0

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

                // 按需拉取自定义篇目封面（仅本地库支持自定义篇目封面），并在落盘后递增 version 立即刷新界面
                var bumpedVersion: Long? = null
                val remoteHash = sc.customCoverHash?.trim().orEmpty()
                val remoteHasPagePtr = (sc.coverSourcePageIndex ?: -1L) >= 0L
                val localChapterCoverAt = MiennaSyncMapper.readMemoLong(
                    workingChapterMemo,
                    MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT,
                ) ?: 0L
                if (parent?.source == LocalSource.ID && (remoteHash.length >= 16 || remoteHasPagePtr)) {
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
                    if (
                        MiennaSyncMapper.shouldApplyRemoteCover(
                            localCoverAtMs = effectiveLocalCoverAt,
                            localCoverHash = localHash,
                            remoteCoverAtMs = sc.customCoverUpdatedAt,
                            remoteCoverHash = remoteHash,
                            remoteHasPagePointer = remoteHasPagePtr,
                        )
                    ) {
                        val clampedCoverTs = MiennaSyncMapper.clampRemoteTs(sc.customCoverUpdatedAt)
                        val downloaded = if (remoteHash.length >= 16) {
                            runCatching { coverDownloader(remoteHash) }.getOrNull()
                        } else {
                            null
                        }
                        if (downloaded != null && downloaded.isNotEmpty()) {
                            if (localChapterCoverManager.restoreCustom(chapter.id, downloaded)) {
                                coversUpdated++
                                bumpedVersion = chapter.version + 1L
                                workingChapterMemo = MiennaSyncMapper.withCustomCoverMeta(
                                    memo = workingChapterMemo,
                                    updatedAtMs = clampedCoverTs,
                                    coverHash = remoteHash,
                                    sourceChapterRel = null,
                                    sourcePageIndex = sc.coverSourcePageIndex,
                                )
                                chapterMemoChanged = true
                            }
                        } else if (remoteHasPagePtr) {
                            workingChapterMemo = MiennaSyncMapper.withCustomCoverMeta(
                                memo = workingChapterMemo,
                                updatedAtMs = clampedCoverTs,
                                coverHash = remoteHash.takeIf { it.length >= 16 },
                                sourceChapterRel = null,
                                sourcePageIndex = sc.coverSourcePageIndex,
                            )
                            chapterMemoChanged = true
                        }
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
        return ChapterApplyResult(chapterUpdates.size, translationsUpdated, coversUpdated, byKey)
    }

    private suspend fun applyServerMarks(
        serverMarks: List<MarkSyncRecord>,
        mangaById: Map<Long, Manga>,
        chapterLookup: Map<String, List<Chapter>>,
        allChapters: List<Chapter>,
        hasStructuredPersonalListItems: Boolean = false,
    ): Int {
        if (serverMarks.isEmpty() || allChapters.isEmpty()) return 0
        var updated = 0
        var defaultMarksListId: Long? = personalListStore.lists.value
            .firstOrNull { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
            ?.id
        for (mark in serverMarks) {
            if (mark.listType != "good_doujin" && mark.listType != "flag") continue
            if (mark.listType == "flag" && hasStructuredPersonalListItems) continue
            val candidates = LinkedHashSet<Chapter>()
            mark.chapterSyncUid?.takeIf { it.isNotBlank() }?.let { uid ->
                chapterLookup["uid:$uid"]?.let(candidates::addAll)
            }
            mark.relPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf { it.isNotEmpty() }?.let { rel ->
                chapterLookup["rel:$rel"]?.let(candidates::addAll)
            }
            for (ch in candidates) {
                val parent = mangaById[ch.mangaId] ?: continue
                if (mark.listType == "good_doujin") {
                    if (parent.source != LocalSource.ID) continue
                    val existing = goodDoujinStore.marks.value.firstOrNull { it.chapterId == ch.id }
                    val entry = MangaMark(
                        mangaId = parent.id,
                        mangaTitle = parent.title,
                        chapterId = ch.id,
                        chapterName = ch.name,
                        markedAt = mark.markedAt.coerceAtLeast(1L),
                    )
                    if (mark.deletedAt != null) {
                        if (existing != null && mark.updatedAt >= existing.markedAt) {
                            goodDoujinStore.remove(entry)
                            updated++
                        }
                    } else if (existing == null) {
                        goodDoujinStore.add(entry)
                        updated++
                    }
                } else {
                    val existing = defaultMarksListId?.let { listId ->
                        personalListStore.items.value.firstOrNull {
                            it.listId == listId && it.chapterId == ch.id
                        }
                    }
                    if (mark.deletedAt != null) {
                        if (existing != null && mark.updatedAt >= existing.addedAt) {
                            personalListStore.removeItems(listOf(existing.id))
                            updated++
                        }
                    } else if (existing == null) {
                        val listId = defaultMarksListId ?: personalListStore.getOrCreateDefaultMarksList().also {
                            defaultMarksListId = it
                        }
                        personalListStore.addDrafts(
                            listOf(
                                PersonalListItemDraft(
                                    listId = listId,
                                    mangaId = parent.id,
                                    chapterId = ch.id,
                                    addedAt = mark.markedAt.coerceAtLeast(1L),
                                ),
                            ),
                        )
                        updated++
                    }
                }
            }
        }
        return updated
    }

    private suspend fun applyServerCollections(
        serverCollections: List<CollectionSyncRecord>,
        serverCollectionItems: List<CollectionItemSyncRecord>,
        allMangas: List<Manga>,
        mangaLookup: Map<String, List<Manga>>,
    ): Int {
        if (serverCollections.isEmpty() && serverCollectionItems.isEmpty()) return 0
        var updated = 0
        val existingByName = categoryRepository.getAll()
            .filterNot { it.isSystemCategory }
            .associateBy { it.name.trim() }
            .toMutableMap()

        val catIdByUid = HashMap<String, Long>()
        for (col in serverCollections) {
            if (col.deletedAt != null) continue
            val clean = col.name.trim()
            if (clean.isEmpty()) continue
            val existing = existingByName[clean]
            val cid = if (existing != null) {
                existing.id
            } else {
                val insertedId = categoryRepository.insertReturningId(
                    Category(id = 0L, name = clean, order = col.sortOrder, flags = 0L),
                )
                existingByName[clean] = Category(id = insertedId, name = clean, order = col.sortOrder, flags = 0L)
                updated++
                insertedId
            }
            col.syncUid?.takeIf { it.isNotBlank() }?.let { catIdByUid[it] = cid }
        }

        if (allMangas.isEmpty()) return updated
        for (ci in serverCollectionItems) {
            if (ci.deletedAt != null) continue
            val cid = ci.collectionSyncUid?.let(catIdByUid::get)
                ?: ci.collectionName?.trim()?.let { existingByName[it]?.id }
                ?: continue
            val candidates = LinkedHashSet<Manga>()
            ci.workSyncUid?.takeIf { it.isNotBlank() }?.let { uid ->
                mangaLookup["uid:$uid"]?.let(candidates::addAll)
            }
            ci.workRelPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf { it.isNotEmpty() }?.let { rel ->
                mangaLookup["rel:$rel"]?.let(candidates::addAll)
            }
            for (manga in candidates) {
                categoryRepository.addMangaCategoryIfMissing(manga.id, cid)
                updated++
            }
        }
        return updated
    }

    private suspend fun applyServerDurations(
        serverDurations: List<DurationBucketSyncRecord>,
        chapterLookup: Map<String, List<Chapter>>,
        historyByChapterId: Map<Long, ChapterHistorySummary>,
    ) {
        if (serverDurations.isEmpty()) return
        val bucketsByChapterKey = HashMap<String, MutableList<Pair<String, Long>>>()
        for (bucket in serverDurations) {
            val key = bucket.chapterSyncUid?.takeIf { it.isNotBlank() }?.let { "uid:$it" }
                ?: bucket.relPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf {
                    it.isNotEmpty()
                }?.let { "rel:$it" }
                ?: continue
            bucketsByChapterKey.getOrPut(key) { ArrayList() }
                .add(bucket.clientId to bucket.durationMs.coerceAtLeast(0L))
        }
        for ((key, buckets) in bucketsByChapterKey) {
            val remoteTotalMs = MiennaSyncMapper.computeRemoteDurationTotal(buckets)
            val chapters = chapterLookup[key] ?: continue
            for (ch in chapters) {
                val summary = historyByChapterId[ch.id] ?: continue
                val delta = remoteTotalMs - summary.readDuration
                val preservedReadAt = MiennaSyncMapper.resolveDurationSyncReadAt(
                    localLastReadAt = summary.lastReadAt,
                    localHidden = summary.hidden,
                    remoteDurationDeltaMs = delta,
                ) ?: continue
                historyRepository.upsertHistory(
                    HistoryUpdate(
                        chapterId = ch.id,
                        readAt = Date(preservedReadAt),
                        sessionReadDuration = delta,
                    ),
                )
            }
        }
    }

    private suspend fun applyServerPersonalLists(
        serverPersonalLists: List<PersonalListSyncRecord>,
        serverPersonalListItems: List<PersonalListItemSyncRecord>,
        mangaById: Map<Long, Manga>,
        mangaLookup: Map<String, List<Manga>>,
        chapterLookup: Map<String, List<Chapter>>,
    ): Int {
        if (serverPersonalLists.isEmpty() && serverPersonalListItems.isEmpty()) return 0
        var updated = 0
        val tombstones = personalListStore.exportTombstones()
        val initialSnapshot = personalListStore.snapshot()
        val bySlug = initialSnapshot.lists.mapNotNull { pl -> pl.slug?.let { it to pl } }.toMap().toMutableMap()
        val byName = initialSnapshot.lists.associateBy { it.name.trim() }.toMutableMap()
        val bySyncUid = HashMap<String, PersonalList>()

        for (remote in serverPersonalLists) {
            val cleanName = remote.name.trim()
            val cleanSlug = remote.slug?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanName.isEmpty() && cleanSlug == null) continue
            val listKey = PersonalListStore.tombstoneListKey(cleanSlug, cleanName)
            val localDeletedAt = tombstones.deletedLists[listKey] ?: 0L

            val existing = cleanSlug?.let(bySlug::get) ?: byName[cleanName]

            if (remote.deletedAt != null) {
                val remoteDeletedAt = maxOf(remote.deletedAt, remote.updatedAt)
                personalListStore.recordExternalListDeletion(
                    cleanSlug,
                    cleanName.ifEmpty {
                        cleanSlug.orEmpty()
                    },
                    remoteDeletedAt,
                )
                if (existing != null && remoteDeletedAt >= existing.createdAt) {
                    personalListStore.deleteList(existing.id, recordTombstone = false)
                    cleanSlug?.let(bySlug::remove)
                    byName.remove(existing.name.trim())
                    updated++
                }
                continue
            }

            // 本机有更新的删除墓碑则不复活
            if (localDeletedAt > 0L && localDeletedAt >= remote.updatedAt) {
                continue
            }

            val resolved: PersonalList = if (existing == null) {
                val created = personalListStore.createList(
                    name = cleanName.ifEmpty { cleanSlug ?: "清单" },
                    colorKey = remote.colorKey,
                    iconKey = remote.iconKey,
                    slug = cleanSlug,
                    createdAt = remote.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
                cleanSlug?.let { bySlug[it] = created }
                byName[created.name.trim()] = created
                updated++
                created
            } else {
                if (
                    remote.updatedAt > existing.createdAt &&
                    (
                        (cleanName.isNotEmpty() && cleanName != existing.name) ||
                            remote.colorKey != existing.colorKey ||
                            remote.iconKey != existing.iconKey
                        )
                ) {
                    personalListStore.updateList(
                        listId = existing.id,
                        name = cleanName.ifEmpty { existing.name },
                        colorKey = remote.colorKey,
                        iconKey = remote.iconKey,
                    )
                    updated++
                }
                existing
            }
            remote.syncUid?.takeIf { it.isNotBlank() }?.let { bySyncUid[it] = resolved }
        }

        if (serverPersonalListItems.isEmpty()) return updated

        val refreshed = personalListStore.snapshot()
        val activeListsById = refreshed.lists.associateBy { it.id }
        val activeItemsByManga = refreshed.items
            .filter { it.chapterId == null }
            .associateBy { it.listId to it.mangaId }
            .toMutableMap()
        val activeItemsByChapter = refreshed.items
            .filter { it.chapterId != null }
            .associateBy { it.listId to it.chapterId!! }
            .toMutableMap()
        val draftsToAdd = ArrayList<PersonalListItemDraft>()
        val idsToRemove = LinkedHashSet<Long>()

        for (item in serverPersonalListItems) {
            val targetList = item.listSyncUid?.let(bySyncUid::get)
                ?: item.listSlug?.trim()?.let(bySlug::get)
                ?: item.listName?.trim()?.let(byName::get)
                ?: continue
            val liveList = activeListsById[targetList.id] ?: continue
            val listKey = PersonalListStore.tombstoneListKey(liveList.slug, liveList.name)

            val isChapterLevel = !item.chapterSyncUid.isNullOrBlank() || !item.chapterRelPath.isNullOrBlank()
            if (isChapterLevel) {
                val candidates = LinkedHashSet<Chapter>()
                item.chapterSyncUid?.takeIf {
                    it.isNotBlank()
                }?.let { chapterLookup["uid:$it"]?.let(candidates::addAll) }
                item.chapterRelPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf { it.isNotEmpty() }?.let {
                    chapterLookup["rel:$it"]?.let(candidates::addAll)
                }
                for (ch in candidates) {
                    val parent = mangaById[ch.mangaId] ?: continue
                    val chRel = resolveChapterIdentity(ch, parent)?.relPath ?: item.chapterRelPath
                    val itemKey = PersonalListStore.tombstoneItemKeyFromRel(listKey, item.workRelPath, chRel)
                    val localDelAt = itemKey?.let { tombstones.deletedItems[it] } ?: 0L
                    val existing = activeItemsByChapter[liveList.id to ch.id]

                    if (item.deletedAt != null) {
                        val delAt = maxOf(item.deletedAt, item.updatedAt)
                        personalListStore.recordExternalItemDeletion(liveList.slug, liveList.name, null, chRel, delAt)
                        if (existing != null && delAt >= existing.addedAt) {
                            idsToRemove.add(existing.id)
                            activeItemsByChapter.remove(liveList.id to ch.id)
                            updated++
                        }
                    } else if (localDelAt == 0L || item.updatedAt > localDelAt) {
                        if (existing == null) {
                            personalListStore.clearExternalItemTombstone(liveList.slug, liveList.name, null, chRel)
                            draftsToAdd.add(
                                PersonalListItemDraft(
                                    listId = liveList.id,
                                    mangaId = parent.id,
                                    chapterId = ch.id,
                                    note = item.note,
                                    addedAt = item.addedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                ),
                            )
                            updated++
                        } else if (item.note.trim() != existing.note.trim() && item.updatedAt > existing.addedAt &&
                            item.note.isNotBlank()
                        ) {
                            personalListStore.updateItemNote(existing.id, item.note)
                            updated++
                        }
                    }
                }
            } else {
                val candidates = LinkedHashSet<Manga>()
                item.workSyncUid?.takeIf { it.isNotBlank() }?.let { mangaLookup["uid:$it"]?.let(candidates::addAll) }
                item.workRelPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf { it.isNotEmpty() }?.let {
                    mangaLookup["rel:$it"]?.let(candidates::addAll)
                }
                for (manga in candidates) {
                    val wRel = resolveMangaIdentity(manga)?.relPath ?: item.workRelPath
                    val itemKey = PersonalListStore.tombstoneItemKeyFromRel(listKey, wRel, null)
                    val localDelAt = itemKey?.let { tombstones.deletedItems[it] } ?: 0L
                    val existing = activeItemsByManga[liveList.id to manga.id]

                    if (item.deletedAt != null) {
                        val delAt = maxOf(item.deletedAt, item.updatedAt)
                        personalListStore.recordExternalItemDeletion(liveList.slug, liveList.name, wRel, null, delAt)
                        if (existing != null && delAt >= existing.addedAt) {
                            idsToRemove.add(existing.id)
                            activeItemsByManga.remove(liveList.id to manga.id)
                            updated++
                        }
                    } else if (localDelAt == 0L || item.updatedAt > localDelAt) {
                        if (existing == null) {
                            personalListStore.clearExternalItemTombstone(liveList.slug, liveList.name, wRel, null)
                            draftsToAdd.add(
                                PersonalListItemDraft(
                                    listId = liveList.id,
                                    mangaId = manga.id,
                                    chapterId = null,
                                    note = item.note,
                                    addedAt = item.addedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                ),
                            )
                            updated++
                        } else if (item.note.trim() != existing.note.trim() && item.updatedAt > existing.addedAt &&
                            item.note.isNotBlank()
                        ) {
                            personalListStore.updateItemNote(existing.id, item.note)
                            updated++
                        }
                    }
                }
            }
        }

        if (idsToRemove.isNotEmpty()) {
            personalListStore.removeItems(idsToRemove, recordTombstone = false)
        }
        if (draftsToAdd.isNotEmpty()) {
            personalListStore.addDrafts(draftsToAdd)
        }
        return updated
    }

    private suspend fun importServerLedgerRecords(
        serverLedgerRecords: List<ReadingLedgerSyncRecord>,
    ) {
        if (serverLedgerRecords.isEmpty()) return
        val converted = serverLedgerRecords.mapNotNull { rec ->
            if (rec.recordKey.isBlank() || rec.workKey.isBlank()) return@mapNotNull null
            PermanentReadingRecord(
                recordKey = rec.recordKey,
                workKey = rec.workKey,
                sourceId = rec.sourceId,
                mangaUrl = rec.mangaUrl,
                mangaTitle = rec.mangaTitle,
                chapterUrl = rec.chapterUrl,
                chapterName = rec.chapterName,
                readAt = rec.readAt.coerceAtLeast(0L),
                readDuration = rec.readDuration.coerceAtLeast(0L),
                hasReadActivity = rec.hasReadActivity,
                completed = rec.completed,
                stateVersion = rec.stateVersion.coerceAtLeast(0L),
                stateActor = rec.stateActor,
                hidden = rec.hidden,
            )
        }
        if (converted.isNotEmpty()) {
            runCatching {
                historyRepository.importPermanentRecords(converted, legacyMode = false)
            }.onFailure { err ->
                logcat(LogPriority.WARN, err) { "回写永久阅读账本失败" }
            }
        }
    }

    private fun extractExplicitUnreadLocalRelPaths(
        records: List<PermanentReadingRecord>,
    ): Set<String> {
        if (records.isEmpty()) return emptySet()
        val result = HashSet<String>()
        for (rec in records) {
            if (rec.stateVersion <= 0L || rec.completed) continue
            if (rec.sourceId == LocalSource.ID) {
                val norm = MiennaSyncMapper.normalizeRelPath(rec.chapterUrl)
                if (norm.isNotEmpty()) result.add(norm)
            }
            for (loc in rec.locationAliases) {
                if (loc.sourceId == LocalSource.ID) {
                    val norm = MiennaSyncMapper.normalizeRelPath(loc.chapterUrl)
                    if (norm.isNotEmpty()) result.add(norm)
                }
            }
        }
        return result
    }

    private suspend fun applyServerLedgerHiddenMarks(
        serverLedgerRecords: List<ReadingLedgerSyncRecord>,
        chapterLookup: Map<String, List<Chapter>>,
        historyByChapterId: Map<Long, ChapterHistorySummary>,
    ) {
        if (serverLedgerRecords.isEmpty()) return
        // 若对端对某本地章节执行了较新的历史隐藏，确保手机端本地历史列表也同步隐藏
        val toHideIds = LinkedHashSet<Long>()
        for (rec in serverLedgerRecords) {
            if (!rec.hidden || rec.sourceId != LocalSource.ID) continue
            val normRel = MiennaSyncMapper.normalizeRelPath(rec.chapterUrl)
            if (normRel.isEmpty()) continue
            val chapters = chapterLookup["rel:$normRel"] ?: continue
            for (ch in chapters) {
                val summary = historyByChapterId[ch.id] ?: continue
                if (!summary.hidden && rec.visibilityUpdatedAt > summary.lastReadAt) {
                    summary.historyId?.let(toHideIds::add)
                }
            }
        }
        if (toHideIds.isNotEmpty()) {
            runCatching { historyRepository.hideHistory(toHideIds) }
        }
    }

    private fun applyServerRandomCooldowns(
        serverRandomCooldowns: List<RandomCooldownSyncRecord>,
        mangaLookup: Map<String, List<Manga>>,
    ) {
        val cooldown = randomSelectionCooldown ?: return
        if (serverRandomCooldowns.isEmpty()) return
        val pairs = ArrayList<Pair<Long, Long>>()
        for (item in serverRandomCooldowns) {
            if (item.pickedAt <= 0L) continue
            val candidates = LinkedHashSet<Manga>()
            item.workSyncUid?.takeIf { it.isNotBlank() }?.let { mangaLookup["uid:$it"]?.let(candidates::addAll) }
            item.workRelPath?.let(MiennaSyncMapper::normalizeRelPath)?.takeIf { it.isNotEmpty() }?.let {
                mangaLookup["rel:$it"]?.let(candidates::addAll)
            }
            for (m in candidates) {
                pairs.add(m.id to item.pickedAt)
            }
        }
        if (pairs.isNotEmpty()) {
            cooldown.mergeExternalEntries(pairs)
        }
    }

    companion object {
        private const val SYNC_COVER_MAX_WIDTH = 420
        private const val SYNC_COVER_MAX_HEIGHT = 630
        private const val SYNC_COVER_WEBP_QUALITY = 78
        private const val MAX_SYNC_COVER_BYTES = 512 * 1024
    }
}
