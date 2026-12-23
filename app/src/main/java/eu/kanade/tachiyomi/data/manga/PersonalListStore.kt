package eu.kanade.tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.data.Database
import tachiyomi.data.subscribeToOne
import tachiyomi.source.local.LocalSource

enum class PersonalListColor(val key: String) {
    AMBER("amber"),
    CORAL("coral"),
    TEAL("teal"),
    BLUE("blue"),
    PURPLE("purple"),
    GREEN("green"),
    ROSE("rose"),
    SLATE("slate"),
    ;

    companion object {
        fun fromKey(key: String?): PersonalListColor =
            entries.firstOrNull { it.key == key } ?: AMBER
    }
}

enum class PersonalListIcon(val key: String) {
    FLAG("flag"),
    BLOCK("block"),
    PERSON("person"),
    BOOKMARK("bookmark"),
    STAR("star"),
    FOLDER("folder"),
    SCHEDULE("schedule"),
    LABEL("label"),
    ;

    companion object {
        fun fromKey(key: String?): PersonalListIcon =
            entries.firstOrNull { it.key == key } ?: FLAG
    }
}

data class PersonalList(
    val id: Long,
    val slug: String?,
    val name: String,
    val colorKey: String,
    val iconKey: String,
    val sortOrder: Int,
    val createdAt: Long,
) {
    val color: PersonalListColor get() = PersonalListColor.fromKey(colorKey)
    val icon: PersonalListIcon get() = PersonalListIcon.fromKey(iconKey)
}

data class PersonalListItem(
    val id: Long,
    val listId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val mangaSource: Long,
    val mangaUrl: String,
    val mangaThumbnailUrl: String?,
    val mangaFavorite: Boolean,
    val mangaCoverLastModified: Long,
    val mangaChapterFlags: Long,
    val chapterId: Long?,
    val chapterName: String?,
    val chapterTranslatedName: String?,
    val chapterUrl: String?,
    val chapterVersion: Long?,
    val chapterDateUpload: Long?,
    val note: String,
    val addedAt: Long,
) {
    val isMangaLevel: Boolean get() = chapterId == null
    val isLocal: Boolean get() = mangaSource == LocalSource.ID

    fun toDraft(): PersonalListItemDraft = PersonalListItemDraft(
        listId = listId,
        mangaId = mangaId,
        chapterId = chapterId,
        note = note,
        addedAt = addedAt,
    )
}

data class PersonalListItemDraft(
    val listId: Long,
    val mangaId: Long,
    val chapterId: Long?,
    val note: String = "",
    val addedAt: Long = System.currentTimeMillis(),
)

data class PersonalListSnapshot(
    val lists: List<PersonalList>,
    val items: List<PersonalListItem>,
)

@Serializable
data class PersonalListTombstoneState(
    val deletedLists: Map<String, Long> = emptyMap(),
    val deletedItems: Map<String, Long> = emptyMap(),
)

/**
 * 数据库驱动的自定义个人清单仓库。
 *
 * 统一承载用户自由创建的清单（含从旧版 `marked_chapters` 无损迁入的默认「标记清单」
 * 以及首次初始化预置的「已放弃」「关注作者」），每张清单同时支持整部作品/作者（`chapterId == null`）
 * 与单篇篇目（`chapterId != null`）两种粒度，并可附带简短备注。
 */
class PersonalListStore(
    private val database: Database,
    private val initializedPreference: Preference<Boolean>,
    private val legacyMarksPreference: Preference<String>,
    private val defaultMarksName: String,
    private val defaultDroppedName: String,
    private val defaultAuthorsName: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val deletionTombstonePreference: Preference<String>? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val tombstoneJson = Json { ignoreUnknownKeys = true }
    private val writeMutex = Mutex()
    private val _lists = MutableStateFlow<List<PersonalList>>(emptyList())
    val lists: StateFlow<List<PersonalList>> = _lists.asStateFlow()

    private val _items = MutableStateFlow<List<PersonalListItem>>(emptyList())
    val items: StateFlow<List<PersonalListItem>> = _items.asStateFlow()

    init {
        scope.launch {
            ensureInitialized()
            database.personal_listsQueries
                .watchChanges()
                .subscribeToOne(ioDispatcher)
                .collectLatest { refresh() }
        }
    }

    private suspend fun <T> withWriteLock(block: suspend () -> T): T =
        withContext(ioDispatcher) {
            writeMutex.withLock { block() }
        }

    suspend fun ensureInitialized() {
        withWriteLock {
            ensureInitializedLocked()
            refreshLocked()
        }
    }

    private suspend fun ensureInitializedLocked() {
        val legacy = loadMarks(legacyMarksPreference.get())
        val alreadyInitialized = initializedPreference.get()
        val existingLists = readLists()

        if (!alreadyInitialized && existingLists.isEmpty()) {
            val now = System.currentTimeMillis()
            database.transaction {
                database.personal_listsQueries.insertList(
                    slug = DEFAULT_MARKS_LIST_SLUG,
                    name = defaultMarksName,
                    colorKey = PersonalListColor.AMBER.key,
                    iconKey = PersonalListIcon.FLAG.key,
                    sortOrder = 0L,
                    createdAt = now,
                )
                database.personal_listsQueries.insertList(
                    slug = PRESET_DROPPED_SLUG,
                    name = defaultDroppedName,
                    colorKey = PersonalListColor.CORAL.key,
                    iconKey = PersonalListIcon.BLOCK.key,
                    sortOrder = 1L,
                    createdAt = now,
                )
                database.personal_listsQueries.insertList(
                    slug = PRESET_AUTHORS_SLUG,
                    name = defaultAuthorsName,
                    colorKey = PersonalListColor.TEAL.key,
                    iconKey = PersonalListIcon.PERSON.key,
                    sortOrder = 2L,
                    createdAt = now,
                )
            }
        }

        if (legacy.isNotEmpty()) {
            val defaultListId = getOrCreateDefaultMarksListLocked(defaultMarksName)
            database.transaction {
                legacy.forEach { mark ->
                    database.personal_listsQueries.upsertChapterItem(
                        listId = defaultListId,
                        mangaId = mark.mangaId,
                        chapterId = mark.chapterId,
                        note = "",
                        addedAt = mark.markedAt,
                    )
                }
            }
            legacyMarksPreference.delete()
        } else if (legacyMarksPreference.isSet()) {
            legacyMarksPreference.delete()
        }

        if (!alreadyInitialized) {
            initializedPreference.set(true)
        }
    }

    suspend fun createList(
        name: String,
        colorKey: String = PersonalListColor.AMBER.key,
        iconKey: String = PersonalListIcon.FLAG.key,
        slug: String? = null,
        createdAt: Long = System.currentTimeMillis(),
    ): PersonalList = withWriteLock {
        ensureInitializedLocked()
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Personal list name cannot be empty" }
        val normalizedColor = PersonalListColor.fromKey(colorKey).key
        val normalizedIcon = PersonalListIcon.fromKey(iconKey).key
        val nextOrder = (readLists().maxOfOrNull { it.sortOrder } ?: -1) + 1
        val id = database.transactionWithResult {
            database.personal_listsQueries.insertListReturningId(
                slug = slug,
                name = trimmed,
                colorKey = normalizedColor,
                iconKey = normalizedIcon,
                sortOrder = nextOrder.toLong(),
                createdAt = createdAt,
            ).awaitAsOne()
        }
        removeListTombstoneLocked(slug, trimmed)
        refreshLocked()
        _lists.value.firstOrNull { it.id == id } ?: PersonalList(
            id = id,
            slug = slug,
            name = trimmed,
            colorKey = normalizedColor,
            iconKey = normalizedIcon,
            sortOrder = nextOrder,
            createdAt = createdAt,
        )
    }

    suspend fun updateList(
        listId: Long,
        name: String,
        colorKey: String,
        iconKey: String,
    ) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            database.personal_listsQueries.updateList(
                name = trimmed,
                colorKey = PersonalListColor.fromKey(colorKey).key,
                iconKey = PersonalListIcon.fromKey(iconKey).key,
                listId = listId,
            )
            refreshLocked()
        }
    }

    suspend fun reorderLists(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            database.transaction {
                orderedIds.forEachIndexed { index, listId ->
                    database.personal_listsQueries.updateListOrder(
                        sortOrder = index.toLong(),
                        listId = listId,
                    )
                }
            }
            refreshLocked()
        }
    }

    suspend fun deleteList(listId: Long, recordTombstone: Boolean = true) {
        withWriteLock {
            ensureInitializedLocked()
            if (recordTombstone) {
                val target = readLists().firstOrNull { it.id == listId }
                if (target != null) {
                    recordListTombstoneLocked(target.slug, target.name, System.currentTimeMillis())
                }
            }
            database.personal_listsQueries.deleteList(listId)
            refreshLocked()
        }
    }

    /**
     * 更新整部作品在所有自定义清单中的归属。
     *
     * @param note 非空时将所选清单的备注更新为该值（自动 trim）；为 null 时保留既有条目的原备注。
     */
    suspend fun setMangaLists(
        mangaId: Long,
        targetListIds: Set<Long>,
        note: String? = null,
    ) {
        withWriteLock {
            ensureInitializedLocked()
            val currentByList = readItems()
                .filter { it.mangaId == mangaId && it.chapterId == null }
                .associateBy { it.listId }
            val toRemove = currentByList.keys - targetListIds
            val now = System.currentTimeMillis()
            val cleanedNote = note?.trim()

            database.transaction {
                toRemove.forEach { listId ->
                    database.personal_listsQueries.removeMangaFromList(listId, mangaId)
                }
                targetListIds.forEach { listId ->
                    val existing = currentByList[listId]
                    database.personal_listsQueries.upsertMangaItem(
                        listId = listId,
                        mangaId = mangaId,
                        note = cleanedNote ?: existing?.note.orEmpty(),
                        addedAt = existing?.addedAt ?: now,
                    )
                }
            }
            val listById = readLists().associateBy { it.id }
            if (toRemove.isNotEmpty()) {
                val removedItems = toRemove.mapNotNull { currentByList[it] }
                recordRemovedItemsTombstonesLocked(removedItems, listById, now)
            }
            if (targetListIds.isNotEmpty()) {
                val updatedItems = readItems().filter {
                    it.mangaId == mangaId && it.chapterId == null &&
                        it.listId in targetListIds
                }
                clearActiveItemsTombstonesLocked(updatedItems, listById)
            }
            refreshLocked()
        }
    }

    /**
     * 批量将多部作品加入指定清单集合（仅追加/更新，不移除未勾选的旧归属；适合本地库多选批量加清单）。
     */
    suspend fun addMangasToLists(
        mangaIds: Collection<Long>,
        targetListIds: Set<Long>,
        note: String = "",
    ) {
        if (mangaIds.isEmpty() || targetListIds.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            val existingMap = readItems()
                .filter { it.chapterId == null && it.mangaId in mangaIds }
                .associateBy { it.listId to it.mangaId }
            val now = System.currentTimeMillis()
            val cleanedNote = note.trim()

            database.transaction {
                targetListIds.forEach { listId ->
                    mangaIds.forEach { mangaId ->
                        val existing = existingMap[listId to mangaId]
                        database.personal_listsQueries.upsertMangaItem(
                            listId = listId,
                            mangaId = mangaId,
                            note = cleanedNote.ifEmpty { existing?.note.orEmpty() },
                            addedAt = existing?.addedAt ?: now,
                        )
                    }
                }
            }
            val listById = readLists().associateBy { it.id }
            val mangaIdSet = mangaIds.toHashSet()
            val activeItems = readItems().filter {
                it.chapterId == null && it.mangaId in mangaIdSet && it.listId in targetListIds
            }
            clearActiveItemsTombstonesLocked(activeItems, listById)
            refreshLocked()
        }
    }

    /**
     * 更新单个或多个篇目在所有自定义清单中的归属。
     *
     * @param note 非空时写入该备注；为 null 时保留既有条目的原备注。
     */
    suspend fun setChaptersLists(
        mangaId: Long,
        chapterIds: Collection<Long>,
        targetListIds: Set<Long>,
        note: String? = null,
    ) {
        if (chapterIds.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            val chapterIdSet = chapterIds.toHashSet()
            val existingByKey = readItems()
                .filter { it.mangaId == mangaId && it.chapterId in chapterIdSet }
                .associateBy { it.listId to it.chapterId!! }
            val currentListIds = existingByKey.keys.mapTo(HashSet()) { it.first }
            val toRemove = currentListIds - targetListIds
            val now = System.currentTimeMillis()
            val cleanedNote = note?.trim()

            database.transaction {
                toRemove.forEach { listId ->
                    chapterIdSet.forEach { chapterId ->
                        database.personal_listsQueries.removeChapterFromList(listId, chapterId)
                    }
                }
                targetListIds.forEach { listId ->
                    chapterIdSet.forEach { chapterId ->
                        val existing = existingByKey[listId to chapterId]
                        database.personal_listsQueries.upsertChapterItem(
                            listId = listId,
                            mangaId = mangaId,
                            chapterId = chapterId,
                            note = cleanedNote ?: existing?.note.orEmpty(),
                            addedAt = existing?.addedAt ?: now,
                        )
                    }
                }
            }
            val listById = readLists().associateBy { it.id }
            if (toRemove.isNotEmpty()) {
                val removedItems = existingByKey.values.filter { it.listId in toRemove }
                recordRemovedItemsTombstonesLocked(removedItems, listById, now)
            }
            if (targetListIds.isNotEmpty()) {
                val activeItems = readItems().filter {
                    it.mangaId == mangaId && it.chapterId in chapterIdSet && it.listId in targetListIds
                }
                clearActiveItemsTombstonesLocked(activeItems, listById)
            }
            refreshLocked()
        }
    }

    suspend fun addDrafts(drafts: Collection<PersonalListItemDraft>) {
        if (drafts.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            database.transaction {
                drafts.forEach { draft ->
                    if (draft.chapterId == null) {
                        database.personal_listsQueries.upsertMangaItem(
                            listId = draft.listId,
                            mangaId = draft.mangaId,
                            note = draft.note.trim(),
                            addedAt = draft.addedAt,
                        )
                    } else {
                        database.personal_listsQueries.upsertChapterItem(
                            listId = draft.listId,
                            mangaId = draft.mangaId,
                            chapterId = draft.chapterId,
                            note = draft.note.trim(),
                            addedAt = draft.addedAt,
                        )
                    }
                }
            }
            val listById = readLists().associateBy { it.id }
            val draftKeys = drafts.mapTo(HashSet()) { Triple(it.listId, it.mangaId, it.chapterId) }
            val activeItems = readItems().filter { Triple(it.listId, it.mangaId, it.chapterId) in draftKeys }
            clearActiveItemsTombstonesLocked(activeItems, listById)
            refreshLocked()
        }
    }

    suspend fun updateItemNote(itemId: Long, note: String) {
        withWriteLock {
            ensureInitializedLocked()
            database.personal_listsQueries.updateItemNote(
                note = note.trim(),
                itemId = itemId,
            )
            refreshLocked()
        }
    }

    suspend fun removeItems(itemIds: Collection<Long>, recordTombstone: Boolean = true) {
        if (itemIds.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            if (recordTombstone) {
                val idSet = itemIds.toHashSet()
                val removed = readItems().filter { it.id in idSet }
                if (removed.isNotEmpty()) {
                    recordRemovedItemsTombstonesLocked(
                        items = removed,
                        listById = readLists().associateBy { it.id },
                        deletedAt = System.currentTimeMillis(),
                    )
                }
            }
            database.personal_listsQueries.removeItemsByIds(itemIds)
            refreshLocked()
        }
    }

    suspend fun moveItems(items: Collection<PersonalListItem>, targetListId: Long) {
        val movable = items.filter { it.listId != targetListId }
        if (movable.isEmpty()) return
        withWriteLock {
            ensureInitializedLocked()
            val now = System.currentTimeMillis()
            val listById = readLists().associateBy { it.id }
            database.transaction {
                movable.forEach { item ->
                    if (item.chapterId == null) {
                        database.personal_listsQueries.upsertMangaItem(
                            listId = targetListId,
                            mangaId = item.mangaId,
                            note = item.note,
                            addedAt = item.addedAt,
                        )
                    } else {
                        database.personal_listsQueries.upsertChapterItem(
                            listId = targetListId,
                            mangaId = item.mangaId,
                            chapterId = item.chapterId,
                            note = item.note,
                            addedAt = item.addedAt,
                        )
                    }
                }
                database.personal_listsQueries.removeItemsByIds(movable.map { it.id })
            }
            recordRemovedItemsTombstonesLocked(movable, listById, now)
            val targetList = listById[targetListId]
            if (targetList != null) {
                val movedToTarget = movable.map { it.copy(listId = targetListId) }
                clearActiveItemsTombstonesLocked(movedToTarget, listById)
            }
            refreshLocked()
        }
    }

    suspend fun clearList(listId: Long, recordTombstone: Boolean = true) {
        withWriteLock {
            ensureInitializedLocked()
            if (recordTombstone) {
                val removed = readItems().filter { it.listId == listId }
                if (removed.isNotEmpty()) {
                    recordRemovedItemsTombstonesLocked(
                        items = removed,
                        listById = readLists().associateBy { it.id },
                        deletedAt = System.currentTimeMillis(),
                    )
                }
            }
            database.personal_listsQueries.clearList(listId)
            refreshLocked()
        }
    }

    /** 查找或重建默认「标记清单」（用于还原旧版 `BackupMarks(listType = 0)`）。 */
    suspend fun getOrCreateDefaultMarksList(name: String = defaultMarksName): Long = withWriteLock {
        ensureInitializedLocked()
        val id = getOrCreateDefaultMarksListLocked(name)
        refreshLocked()
        id
    }

    private suspend fun getOrCreateDefaultMarksListLocked(name: String): Long {
        val existing = database.personal_listsQueries
            .getListBySlug(DEFAULT_MARKS_LIST_SLUG)
            .awaitAsOneOrNull()
        if (existing != null) return existing._id
        val minOrder = (readLists().minOfOrNull { it.sortOrder } ?: 1) - 1
        return database.transactionWithResult {
            database.personal_listsQueries.insertListReturningId(
                slug = DEFAULT_MARKS_LIST_SLUG,
                name = name.ifBlank { defaultMarksName },
                colorKey = PersonalListColor.AMBER.key,
                iconKey = PersonalListIcon.FLAG.key,
                sortOrder = minOrder.toLong(),
                createdAt = System.currentTimeMillis(),
            ).awaitAsOne()
        }
    }

    suspend fun snapshot(): PersonalListSnapshot = withWriteLock {
        ensureInitializedLocked()
        PersonalListSnapshot(
            lists = readLists(),
            items = readItems(),
        )
    }

    suspend fun exportTombstones(): PersonalListTombstoneState = withWriteLock {
        readTombstonesLocked()
    }

    suspend fun recordExternalListDeletion(slug: String?, name: String, deletedAt: Long) = withWriteLock {
        recordListTombstoneLocked(slug, name, deletedAt)
    }

    suspend fun recordExternalItemDeletion(
        listSlug: String?,
        listName: String,
        workRelPath: String?,
        chapterRelPath: String?,
        deletedAt: Long,
    ) = withWriteLock {
        val pref = deletionTombstonePreference ?: return@withWriteLock
        val listKey = tombstoneListKey(listSlug, listName)
        val itemKey = tombstoneItemKeyFromRel(listKey, workRelPath, chapterRelPath) ?: return@withWriteLock
        val state = readTombstonesLocked()
        val next = state.deletedItems.toMutableMap()
        val prev = next[itemKey] ?: 0L
        if (deletedAt > prev) {
            next[itemKey] = deletedAt
            writeTombstonesLocked(pref, state.copy(deletedItems = next))
        }
    }

    suspend fun clearExternalItemTombstone(
        listSlug: String?,
        listName: String,
        workRelPath: String?,
        chapterRelPath: String?,
    ) = withWriteLock {
        val pref = deletionTombstonePreference ?: return@withWriteLock
        val listKey = tombstoneListKey(listSlug, listName)
        val itemKey = tombstoneItemKeyFromRel(listKey, workRelPath, chapterRelPath) ?: return@withWriteLock
        val state = readTombstonesLocked()
        if (itemKey in state.deletedItems) {
            val next = state.deletedItems.toMutableMap()
            next.remove(itemKey)
            writeTombstonesLocked(pref, state.copy(deletedItems = next))
        }
    }

    private fun readTombstonesLocked(): PersonalListTombstoneState {
        val raw = deletionTombstonePreference?.get()?.trim().orEmpty()
        if (raw.isEmpty()) return PersonalListTombstoneState()
        return runCatching {
            tombstoneJson.decodeFromString<PersonalListTombstoneState>(raw)
        }.getOrDefault(PersonalListTombstoneState())
    }

    private fun writeTombstonesLocked(pref: Preference<String>, state: PersonalListTombstoneState) {
        if (state.deletedLists.isEmpty() && state.deletedItems.isEmpty()) {
            pref.set("")
            return
        }
        val trimmedLists = if (state.deletedLists.size > 200) {
            state.deletedLists.entries.sortedByDescending { it.value }.take(200).associate { it.key to it.value }
        } else {
            state.deletedLists
        }
        val trimmedItems = if (state.deletedItems.size > 2000) {
            state.deletedItems.entries.sortedByDescending { it.value }.take(2000).associate { it.key to it.value }
        } else {
            state.deletedItems
        }
        pref.set(tombstoneJson.encodeToString(PersonalListTombstoneState(trimmedLists, trimmedItems)))
    }

    private fun recordListTombstoneLocked(slug: String?, name: String, deletedAt: Long) {
        val pref = deletionTombstonePreference ?: return
        val key = tombstoneListKey(slug, name)
        val state = readTombstonesLocked()
        val next = state.deletedLists.toMutableMap()
        if (deletedAt > (next[key] ?: 0L)) {
            next[key] = deletedAt
            writeTombstonesLocked(pref, state.copy(deletedLists = next))
        }
    }

    private fun removeListTombstoneLocked(slug: String?, name: String) {
        val pref = deletionTombstonePreference ?: return
        val key = tombstoneListKey(slug, name)
        val state = readTombstonesLocked()
        if (key in state.deletedLists) {
            val next = state.deletedLists.toMutableMap()
            next.remove(key)
            writeTombstonesLocked(pref, state.copy(deletedLists = next))
        }
    }

    private fun recordRemovedItemsTombstonesLocked(
        items: Collection<PersonalListItem>,
        listById: Map<Long, PersonalList>,
        deletedAt: Long,
    ) {
        val pref = deletionTombstonePreference ?: return
        val state = readTombstonesLocked()
        val next = state.deletedItems.toMutableMap()
        var changed = false
        for (item in items) {
            if (item.mangaSource != LocalSource.ID) continue
            val list = listById[item.listId] ?: continue
            val listKey = tombstoneListKey(list.slug, list.name)
            val itemKey = tombstoneItemKeyFromRel(listKey, item.mangaUrl, item.chapterUrl) ?: continue
            if (deletedAt > (next[itemKey] ?: 0L)) {
                next[itemKey] = deletedAt
                changed = true
            }
        }
        if (changed) {
            writeTombstonesLocked(pref, state.copy(deletedItems = next))
        }
    }

    private fun clearActiveItemsTombstonesLocked(
        items: Collection<PersonalListItem>,
        listById: Map<Long, PersonalList>,
    ) {
        val pref = deletionTombstonePreference ?: return
        val state = readTombstonesLocked()
        if (state.deletedItems.isEmpty()) return
        val next = state.deletedItems.toMutableMap()
        var changed = false
        for (item in items) {
            if (item.mangaSource != LocalSource.ID) continue
            val list = listById[item.listId] ?: continue
            val listKey = tombstoneListKey(list.slug, list.name)
            val itemKey = tombstoneItemKeyFromRel(listKey, item.mangaUrl, item.chapterUrl) ?: continue
            if (next.remove(itemKey) != null) {
                changed = true
            }
        }
        if (changed) {
            writeTombstonesLocked(pref, state.copy(deletedItems = next))
        }
    }

    private suspend fun refresh() {
        withWriteLock {
            refreshLocked()
        }
    }

    private suspend fun refreshLocked() {
        _lists.value = readLists()
        _items.value = readItems()
    }

    private suspend fun readLists(): List<PersonalList> =
        database.personal_listsQueries
            .getAllLists(::mapPersonalList)
            .awaitAsList()

    private suspend fun readItems(): List<PersonalListItem> =
        database.personal_listsQueries
            .getAllItemsWithMeta(::mapPersonalListItem)
            .awaitAsList()

    private fun mapPersonalList(
        id: Long,
        slug: String?,
        name: String,
        colorKey: String,
        iconKey: String,
        sortOrder: Long,
        createdAt: Long,
    ) = PersonalList(
        id = id,
        slug = slug,
        name = name,
        colorKey = colorKey,
        iconKey = iconKey,
        sortOrder = sortOrder.toInt(),
        createdAt = createdAt,
    )

    private fun mapPersonalListItem(
        id: Long,
        listId: Long,
        mangaId: Long,
        mangaTitle: String,
        mangaSource: Long,
        mangaUrl: String,
        mangaThumbnailUrl: String?,
        mangaFavorite: Boolean,
        mangaCoverLastModified: Long,
        mangaChapterFlags: Long,
        chapterId: Long?,
        chapterName: String?,
        chapterTranslatedName: String?,
        chapterUrl: String?,
        chapterVersion: Long?,
        chapterDateUpload: Long?,
        note: String,
        addedAt: Long,
    ) = PersonalListItem(
        id = id,
        listId = listId,
        mangaId = mangaId,
        mangaTitle = mangaTitle,
        mangaSource = mangaSource,
        mangaUrl = mangaUrl,
        mangaThumbnailUrl = mangaThumbnailUrl,
        mangaFavorite = mangaFavorite,
        mangaCoverLastModified = mangaCoverLastModified,
        mangaChapterFlags = mangaChapterFlags,
        chapterId = chapterId,
        chapterName = chapterName,
        chapterTranslatedName = chapterTranslatedName,
        chapterUrl = chapterUrl,
        chapterVersion = chapterVersion,
        chapterDateUpload = chapterDateUpload,
        note = note,
        addedAt = addedAt,
    )

    companion object {
        const val DEFAULT_MARKS_LIST_SLUG = "default_marks"
        const val PRESET_DROPPED_SLUG = "preset_dropped"
        const val PRESET_AUTHORS_SLUG = "preset_authors"

        private fun normalizeRel(raw: String): String =
            raw.trim().replace('\\', '/').trim('/')

        fun tombstoneListKey(slug: String?, name: String): String {
            val cleanSlug = slug?.trim().orEmpty()
            return if (cleanSlug.isNotEmpty()) "slug:$cleanSlug" else "name:${name.trim()}"
        }

        fun tombstoneItemKeyFromRel(
            listKey: String,
            workRelPath: String?,
            chapterRelPath: String?,
        ): String? {
            val cleanCh = chapterRelPath?.let(::normalizeRel)?.takeIf { it.isNotEmpty() }
            if (cleanCh != null) return "$listKey|c:$cleanCh"
            val cleanW = workRelPath?.let(::normalizeRel)?.takeIf { it.isNotEmpty() }
            if (cleanW != null) return "$listKey|w:$cleanW"
            return null
        }
    }
}
