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

internal fun MiennaSyncService.loadConsumedPeerDigests(): MutableMap<String, String> {
    val raw = preferences.cloudConsumedPeerDigestsJson.get().trim()
    if (raw.isEmpty()) return LinkedHashMap()
    return runCatching {
        digestJson.decodeFromString<Map<String, String>>(raw).toMutableMap()
    }.getOrElse { LinkedHashMap() }
}

internal fun MiennaSyncService.saveConsumedPeerDigests(map: Map<String, String>) {
    runCatching {
        preferences.cloudConsumedPeerDigestsJson.set(digestJson.encodeToString(map))
    }
}

/**
 * 通过免注册轻量云中继（`mienna-relay`）执行跨公网/错峰对称同步。
 * 支持 SHA-256 零浪费跳过未变更设备包、时钟偏移护栏、部分失败可见及服务器重建自动补传。
 */
internal suspend fun MiennaSyncService.syncViaCloudRelayImpl(forceCheckLocal: Boolean = false): MiennaSyncReport =
    syncMutex.withLock {
        setActiveSyncChannel(MiennaSyncChannel.CLOUD)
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
                    val versionedFp = "${MiennaSyncMapper.CLOUD_DIGEST_PROTOCOL_PREFIX}$fp"
                    if (consumedMap[dev.filename] == versionedFp) {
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
                    val peerFolders = env.folders.mapNotNull { f ->
                        val rel = f.relPath ?: return@mapNotNull null
                        ServerFolderSnapshot(
                            syncUid = f.syncUid ?: "",
                            relPath = rel,
                            originalTitle = rel.substringAfterLast('/'),
                            translatedTitle = f.translatedTitle,
                            titleUpdatedAt = f.titleUpdatedAt ?: 0L,
                            customCoverHash = f.customCoverHash,
                            coverSourceChapterRel = f.coverSourceChapterRel,
                            coverSourcePageIndex = f.coverSourcePageIndex,
                            customCoverUpdatedAt = f.customCoverUpdatedAt ?: 0L,
                            customOrder = f.customOrder ?: 0L,
                            customOrderUpdatedAt = f.customOrderUpdatedAt ?: 0L,
                            updatedAt = f.updatedAt,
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
                            pageCount = c.pageCount ?: 0L,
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
                            serverFolders = peerFolders,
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
                    if (stats.failedCoverDownloads == 0) {
                        consumedMap[dev.filename] = versionedFp
                    } else {
                        skippedReasons.add("${dev.filename}: ${stats.failedCoverDownloads} 张自定义封面待补拉")
                    }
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
                    totalMarksUpdated + totalCollectionsUpdated + totalCoversUpdated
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
            setActiveSyncChannel(null)
        }
    }

/**
 * 通过 WebDAV 执行离线错峰同步（与 Mienna 共用 `devices/<clientId>.json.gz` 与 `covers/<sha256>.webp` 布局）。
 * 手机与电脑完全不必同时开机或处在同一局域网。
 */
internal suspend fun MiennaSyncService.syncViaWebdavRelayImpl(): MiennaSyncReport =
    syncMutex.withLock {
        setActiveSyncChannel(MiennaSyncChannel.WEBDAV)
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
            setActiveSyncChannel(null)
        }
    }

internal suspend fun MiennaSyncService.runRelayTransportSync(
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
        val peerFolders = env.folders.mapNotNull { f ->
            val rel = f.relPath ?: return@mapNotNull null
            ServerFolderSnapshot(
                syncUid = f.syncUid ?: "",
                relPath = rel,
                originalTitle = rel.substringAfterLast('/'),
                translatedTitle = f.translatedTitle,
                titleUpdatedAt = f.titleUpdatedAt ?: 0L,
                customCoverHash = f.customCoverHash,
                coverSourceChapterRel = f.coverSourceChapterRel,
                coverSourcePageIndex = f.coverSourcePageIndex,
                customCoverUpdatedAt = f.customCoverUpdatedAt ?: 0L,
                customOrder = f.customOrder ?: 0L,
                customOrderUpdatedAt = f.customOrderUpdatedAt ?: 0L,
                updatedAt = f.updatedAt,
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
                pageCount = c.pageCount ?: 0L,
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
            serverFolders = peerFolders,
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
