package eu.kanade.tachiyomi.data.mienna

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.PermanentReadingRecord
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource
import java.io.ByteArrayOutputStream

private const val SYNC_COVER_MAX_WIDTH = 420
private const val SYNC_COVER_MAX_HEIGHT = 630
private const val SYNC_COVER_WEBP_QUALITY = 78
private const val MAX_SYNC_COVER_BYTES = 512 * 1024

internal suspend fun MiennaSyncService.buildOutgoingBundle(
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

    val localWorkRelPaths = allMangas
        .asSequence()
        .filter { it.source == LocalSource.ID }
        .map { MiennaSyncMapper.normalizeRelPath(it.url) }
        .filter { it.isNotEmpty() }
        .toHashSet()

    val works = allMangas.mapNotNull { manga ->
        if (manga.source == MiennaLanSource.ID) {
            val workRel = resolveMangaIdentity(manga)?.relPath.orEmpty()
            if (MiennaDualLibraryGuardrails.shouldSkipMiennaWorkOutgoing(workRel, localWorkRelPaths)) {
                return@mapNotNull null
            }
        }
        buildOutgoingWorkDelta(manga, since, coverBytesByHash)
    }

    // 三层本地作品子文件夹元数据（译名、自定义封面哈希/页指针、顶层手动排序）
    val folders = ArrayList<FolderSyncDelta>()
    val folderStore = localFolderStore
    if (folderStore != null) {
        val allFolders = runCatching { folderStore.getAll() }.getOrDefault(emptyList())
        for (folder in allFolders) {
            if (since > 0L && folder.updatedAt <= since) continue
            var coverHash = folder.customCoverHash?.trim()?.takeIf { it.isNotEmpty() }
            if (coverHash != null && coverHash !in coverBytesByHash) {
                val diskFile = runCatching { localCoverManager?.findFolderCover(folder.folderRelPath) }.getOrNull()
                val rawBytes = diskFile?.let { f ->
                    runCatching { f.openInputStream().use { it.readBytes() } }.getOrNull()
                }
                val webp = rawBytes?.let { encodeLightweightCoverWebp(it) }
                if (webp != null && webp.isNotEmpty()) {
                    coverBytesByHash.putIfAbsent(coverHash, webp)
                }
            } else if (coverHash == null) {
                val diskFile = runCatching { localCoverManager?.findFolderCover(folder.folderRelPath) }.getOrNull()
                val rawBytes = diskFile?.let { f ->
                    runCatching { f.openInputStream().use { it.readBytes() } }.getOrNull()
                }
                val webp = rawBytes?.let { encodeLightweightCoverWebp(it) }
                if (webp != null && webp.isNotEmpty()) {
                    val h = MiennaSyncMapper.sha256Hex(webp)
                    coverHash = h
                    coverBytesByHash.putIfAbsent(h, webp)
                }
            }
            folders.add(
                FolderSyncDelta(
                    relPath = folder.folderRelPath,
                    translatedTitle = folder.translatedTitle,
                    titleUpdatedAt = folder.titleUpdatedAt.takeIf { it > 0L },
                    customCoverHash = coverHash,
                    coverSourceChapterRel = folder.coverSourceChapterRel,
                    coverSourcePageIndex = folder.coverSourcePageIndex,
                    customCoverUpdatedAt = folder.customCoverUpdatedAt.takeIf { it > 0L },
                    customOrder = folder.customOrder.takeIf { it > 0L },
                    customOrderUpdatedAt = folder.customOrderUpdatedAt.takeIf { it > 0L },
                    updatedAt = folder.updatedAt.coerceAtLeast(1L),
                ),
            )
        }
    }

    val localChapterLastReadAtByRel = HashMap<String, Long>()
    val miennaChapterUrlToRel = HashMap<String, String>()
    for (ch in allChapters) {
        val parent = mangaById[ch.mangaId] ?: continue
        if (parent.source == LocalSource.ID) {
            val norm = MiennaSyncMapper.normalizeRelPath(ch.url)
            if (norm.isEmpty()) continue
            val hist = historyByChapterId[ch.id]
            val ts = maxOf(hist?.lastReadAt ?: 0L, ch.markedReadAt)
            val prev = localChapterLastReadAtByRel[norm]
            if (prev == null || ts > prev) {
                localChapterLastReadAtByRel[norm] = ts
            }
        } else if (parent.source == MiennaLanSource.ID) {
            val rel = resolveChapterIdentity(ch, parent)?.relPath.orEmpty()
            if (rel.isNotEmpty()) {
                miennaChapterUrlToRel[ch.url] = rel
            }
        }
    }
    val localChapterRelPaths = localChapterLastReadAtByRel.keys

    val chapters = ArrayList<ChapterSyncDelta>()
    val durations = ArrayList<DurationBucketSyncRecord>()
    val chapterById = HashMap<Long, Chapter>(allChapters.size)

    for (chapter in allChapters) {
        chapterById[chapter.id] = chapter
        val parentManga = mangaById[chapter.mangaId] ?: continue
        val identity = resolveChapterIdentity(chapter, parentManga) ?: continue
        val hist = historyByChapterId[chapter.id]
        val lastReadAt = maxOf(hist?.lastReadAt ?: 0L, chapter.markedReadAt)
        if (parentManga.source == MiennaLanSource.ID &&
            MiennaDualLibraryGuardrails.shouldSkipMiennaChapterOutgoing(
                chapterRelPath = identity.relPath,
                miennaLastReadAtMs = lastReadAt,
                localChapterLastReadAtByRel = localChapterLastReadAtByRel,
            )
        ) {
            continue
        }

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
            historyVisibilityUpdatedAt = hist?.visibilityUpdatedAt ?: 0L,
            customCoverHash = customCoverHash,
            since = since,
        )?.let(chapters::add)

        val durMs = hist?.readDuration ?: 0L
        if (durMs > 0L) {
            val bucketUpdatedAt = lastReadAt.takeIf { it > 0L }
                ?: MiennaSyncMapper.normalizeToMillis(chapter.lastModifiedAt).coerceAtLeast(1L)
            durations.add(
                DurationBucketSyncRecord(
                    chapterSyncUid = identity.syncUid.ifEmpty { null },
                    relPath = identity.relPath.ifEmpty { null },
                    clientId = clientId,
                    durationMs = durMs,
                    updatedAt = bucketUpdatedAt,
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
        if (parent.source == MiennaLanSource.ID &&
            MiennaDualLibraryGuardrails.shouldSuppressMiennaHistoryWrite(identity.relPath, localChapterRelPaths)
        ) {
            continue
        }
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
            if (parent.source == MiennaLanSource.ID &&
                MiennaDualLibraryGuardrails.shouldSuppressMiennaHistoryWrite(chIdentity.relPath, localChapterRelPaths)
            ) {
                continue
            }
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
            if (parent.source == MiennaLanSource.ID &&
                MiennaDualLibraryGuardrails.shouldSkipMiennaWorkOutgoing(workIdentity.relPath, localWorkRelPaths)
            ) {
                continue
            }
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

    // 永久阅读账本（含本地源与线上源历史记录与隐藏态；跳过已有本地镜像的 MiennaLanSource 冗余账本）
    val ledgerRecords = permanentRecords.mapNotNull { rec ->
        if (rec.recordKey.isBlank() || rec.workKey.isBlank()) return@mapNotNull null
        if (MiennaDualLibraryGuardrails.shouldSkipMiennaLedgerOutgoing(
                sourceId = rec.sourceId,
                chapterUrl = rec.chapterUrl,
                miennaChapterUrlToRel = miennaChapterUrlToRel,
                localChapterRelPaths = localChapterRelPaths,
            )
        ) {
            return@mapNotNull null
        }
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
        // 优先使用数据库记录的真实毫秒级 visibility_updated_at；旧数据缺失或仅经由 upsert 更新时回退/取大于 readAt。
        val visTs = when {
            rec.hidden -> maxOf(rec.visibilityUpdatedAt, rec.readAt + 1L, 1L)
            else -> maxOf(rec.visibilityUpdatedAt, rec.readAt)
        }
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
            if (manga.source == MiennaLanSource.ID &&
                MiennaDualLibraryGuardrails.shouldSkipMiennaWorkOutgoing(identity.relPath, localWorkRelPaths)
            ) {
                return@mapNotNull null
            }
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
        if (manga.source == MiennaLanSource.ID &&
            MiennaDualLibraryGuardrails.shouldSkipMiennaWorkOutgoing(identity.relPath, localWorkRelPaths)
        ) {
            continue
        }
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
        folders = folders,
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

internal fun MiennaSyncService.encodeLightweightCoverWebp(rawBytes: ByteArray): ByteArray? {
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

internal fun MiennaSyncService.buildOutgoingWorkDelta(
    manga: Manga,
    since: Long,
    coverBytesByHash: MutableMap<String, ByteArray>,
): WorkSyncDelta? {
    val identity = resolveMangaIdentity(manga) ?: return null
    val favModifiedMs = MiennaSyncMapper.normalizeToMillis(manga.favoriteModifiedAt ?: 0L)
    val lastModifiedMs = MiennaSyncMapper.normalizeToMillis(manga.lastModifiedAt)
    val memoCoverAt = MiennaSyncMapper.readMemoLong(manga.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT) ?: 0L
    val memoCoverResetAt =
        MiennaSyncMapper.readMemoLong(manga.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_RESET_AT) ?: 0L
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
    } else if (memoCoverResetAt > 0L) {
        // 显式还原默认封面：携带 reset 时间戳与空 hash，通知对端同步还原默认封面
        customCoverUpdatedAt = memoCoverResetAt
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

internal fun MiennaSyncService.buildOutgoingChapterDelta(
    chapter: Chapter,
    identity: MiennaIdentity,
    lastReadAt: Long,
    historyHidden: Boolean,
    customCoverHash: String?,
    since: Long,
    historyVisibilityUpdatedAt: Long = 0L,
): ChapterSyncDelta? {
    val lastModifiedMs = MiennaSyncMapper.normalizeToMillis(chapter.lastModifiedAt)
    val memoCoverAt = MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT) ?: 0L
    val memoCoverResetAt =
        MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_RESET_AT) ?: 0L
    val memoCustomOrderAt =
        MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_CUSTOM_ORDER_AT) ?: 0L
    val coverSourcePageIndex =
        MiennaSyncMapper.readMemoLong(chapter.memo, MiennaSyncMapper.MEMO_KEY_COVER_PAGE_INDEX)
    val visibilityTs = when {
        historyHidden -> maxOf(historyVisibilityUpdatedAt, lastReadAt + 1L, 1L)
        else -> maxOf(historyVisibilityUpdatedAt, lastReadAt)
    }
    val updatedAt = maxOf(lastModifiedMs, lastReadAt, visibilityTs, memoCoverAt, memoCoverResetAt, memoCustomOrderAt)
    val hasCustomCover = customCoverHash != null || coverSourcePageIndex != null
    val hasCoverReset = !hasCustomCover && memoCoverResetAt > 0L
    val hasCustomOrder = chapter.customOrder > 0L || memoCustomOrderAt > 0L
    val hasLocalState = chapter.read ||
        chapter.lastPageRead > 0L ||
        lastReadAt > 0L ||
        historyHidden ||
        chapter.bookmark ||
        !chapter.translatedNameOrNull.isNullOrEmpty() ||
        hasCustomCover ||
        hasCoverReset ||
        hasCustomOrder
    if (!hasLocalState) return null
    if (since > 0L && updatedAt <= since) return null

    val readPageZeroBased = MiennaSyncMapper.mihonToMiennaReadPage(
        read = chapter.read,
        lastPageRead = chapter.lastPageRead,
        totalPages = chapter.totalPages,
    )
    val effectiveCoverTs = when {
        hasCustomCover -> maxOf(memoCoverAt, updatedAt).coerceAtLeast(1L)
        hasCoverReset -> memoCoverResetAt
        else -> null
    }
    val effectiveCustomOrderTs = if (hasCustomOrder) {
        maxOf(memoCustomOrderAt, lastModifiedMs).coerceAtLeast(1L)
    } else {
        null
    }

    // 区分「真实阅读进度时间」与「仅打开未翻页时间」：
    // lastPageRead 为 1-based（0 或 1 均对应 0-based 第 0 页未翻页），此时只上报 lastOpenedAt 不冒充 lastReadAt，
    // 防止仅打开未翻页在 PC 端写入 read_page=0 && last_read_at>0 造成总览在读数虚高或覆盖真实进度。
    val hasRealReadProgress = chapter.read || chapter.lastPageRead > 1L

    return ChapterSyncDelta(
        syncUid = identity.syncUid.ifEmpty { null },
        relPath = identity.relPath.ifEmpty { null },
        translatedTitle = chapter.translatedNameOrNull,
        pageCount = chapter.totalPages.takeIf { it > 0L },
        readPage = readPageZeroBased,
        isRead = chapter.read,
        bookmark = chapter.bookmark,
        bookmarkUpdatedAt = updatedAt.coerceAtLeast(1L),
        lastReadAt = lastReadAt.takeIf { it > 0L && hasRealReadProgress },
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
