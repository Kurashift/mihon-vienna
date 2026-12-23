package eu.kanade.tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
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
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.preference.Preference
import tachiyomi.data.Database
import tachiyomi.data.subscribeToOne

data class MangaMark(
    val mangaId: Long,
    val mangaTitle: String,
    val chapterId: Long,
    val chapterName: String,
    val markedAt: Long,
) {
    companion object {
        fun fromJson(json: JSONObject): MangaMark? = runCatching {
            MangaMark(
                mangaId = json.getLong("mangaId"),
                mangaTitle = json.getString("mangaTitle"),
                chapterId = json.getLong("chapterId"),
                chapterName = json.getString("chapterName"),
                markedAt = json.getLong("markedAt"),
            )
        }.getOrNull()
    }
}

/** Database-backed good-doujin state. The old JSON preference is imported once on startup. */
class GoodDoujinStore(
    private val database: Database,
    private val legacyPreference: Preference<String>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val writeMutex = Mutex()
    private val _marks = MutableStateFlow<List<MangaMark>>(emptyList())
    val marks: StateFlow<List<MangaMark>> = _marks.asStateFlow()

    init {
        scope.launch {
            migrateLegacyMarks()
            database.good_doujinsQueries
                .watchChanges()
                .subscribeToOne(Dispatchers.IO)
                .collectLatest { refreshMarks() }
        }
    }

    suspend fun toggle(mark: MangaMark): Boolean = writeMutex.withLock {
        val current = readMarks()
        val added = current.none { it.chapterId == mark.chapterId }
        val result = if (added) {
            database.good_doujinsQueries.upsert(mark.chapterId, mark.mangaId, mark.markedAt) > 0L
        } else {
            removeByChapterIds(setOf(mark.chapterId))
            false
        }
        refreshMarks()
        result
    }

    suspend fun add(mark: MangaMark) = setAll(listOf(mark), true)

    suspend fun remove(mark: MangaMark) = setAll(listOf(mark), false)

    suspend fun setAll(marks: List<MangaMark>, marked: Boolean) {
        if (marks.isEmpty()) return
        writeMutex.withLock {
            if (marked) {
                database.transaction {
                    marks.forEach { mark ->
                        database.good_doujinsQueries.upsert(mark.chapterId, mark.mangaId, mark.markedAt)
                    }
                }
            } else {
                removeByChapterIds(marks.mapTo(HashSet()) { it.chapterId })
            }
            refreshMarks()
        }
    }

    suspend fun clearManga(mangaId: Long) {
        writeMutex.withLock {
            database.good_doujinsQueries.clearManga(mangaId)
            refreshMarks()
        }
    }

    suspend fun clear() {
        writeMutex.withLock {
            database.good_doujinsQueries.clear()
            refreshMarks()
        }
    }

    private suspend fun migrateLegacyMarks() = writeMutex.withLock {
        val legacy = loadMarks(legacyPreference.get())
        if (legacy.isNotEmpty()) {
            database.transaction {
                legacy.forEach { mark ->
                    database.good_doujinsQueries.upsert(mark.chapterId, mark.mangaId, mark.markedAt)
                }
            }
        }
        legacyPreference.delete()
        database.good_doujinsQueries.removeNonLocal()
    }

    private suspend fun removeByChapterIds(chapterIds: Set<Long>) {
        database.good_doujinsQueries.removeMany(chapterIds)
    }

    suspend fun snapshot(): List<MangaMark> {
        migrateLegacyMarks()
        return writeMutex.withLock { readMarks() }
    }

    private suspend fun readMarks(): List<MangaMark> =
        database.good_doujinsQueries
            .getAll(::mapGoodDoujin)
            .awaitAsList()

    private suspend fun refreshMarks() {
        _marks.value = readMarks()
    }

    private fun mapGoodDoujin(
        manga_id: Long,
        manga_title: String,
        chapter_id: Long,
        chapter_name: String,
        marked_at: Long,
    ) = MangaMark(manga_id, manga_title, chapter_id, chapter_name, marked_at)
}

internal fun loadMarks(raw: String): List<MangaMark> {
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let(MangaMark::fromJson)?.let(::add)
            }
        }
    }.getOrDefault(emptyList())
}
