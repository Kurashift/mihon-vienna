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

internal suspend fun MiennaSyncService.applyServerMarks(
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

internal suspend fun MiennaSyncService.applyServerCollections(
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

internal suspend fun MiennaSyncService.applyServerDurations(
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

internal suspend fun MiennaSyncService.applyServerPersonalLists(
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

internal suspend fun MiennaSyncService.importServerLedgerRecords(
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

internal fun MiennaSyncService.extractExplicitUnreadLocalRelPaths(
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

internal suspend fun MiennaSyncService.applyServerLedgerHiddenMarks(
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

internal fun MiennaSyncService.applyServerRandomCooldowns(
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
