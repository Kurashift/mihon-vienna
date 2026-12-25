package eu.kanade.tachiyomi.data.mienna

import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.manga.model.Manga

// ============================================================
// 书库浏览、详情与状态写回（100% 对齐 Mienna PC JSON 契约）
// ============================================================

internal suspend fun MiennaLanServer.loadLocalLibraryContext(): LocalLibContext {
    val ids = mangaRepository.getLocalMangaIds()
    val mangas = ids.mapNotNull { mangaRepository.getMangaByIdOrNull(it) }
    val chapters = ids.chunked(500).flatMap { chapterRepository.getChaptersByMangaIds(it) }
    val chaptersByManga = chapters.groupBy { it.mangaId }
    val goodMap = goodDoujinStore.marks.value.associateBy { it.chapterId }
    val defaultMarksListId = personalListStore.lists.value
        .firstOrNull { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
        ?.id
    val flagMap = if (defaultMarksListId != null) {
        personalListStore.items.value
            .filter { it.listId == defaultMarksListId && it.chapterId != null }
            .associate { item ->
                item.chapterId!! to MangaMark(
                    mangaId = item.mangaId,
                    mangaTitle = item.mangaTitle,
                    chapterId = item.chapterId,
                    chapterName = item.chapterName.orEmpty(),
                    markedAt = item.addedAt,
                )
            }
    } else {
        emptyMap()
    }
    val historyMap = HashMap<Long, Long>()
    for (m in mangas) {
        for (h in historyRepository.getHistoryByMangaId(m.id)) {
            val ts = h.readAt?.time ?: continue
            if (ts > (historyMap[h.chapterId] ?: 0L)) historyMap[h.chapterId] = ts
        }
    }
    return LocalLibContext(mangas, chaptersByManga, goodMap, flagMap, historyMap)
}

internal data class LocalLibContext(
    val mangas: List<Manga>,
    val chaptersByManga: Map<Long, List<Chapter>>,
    val goodMap: Map<Long, MangaMark>,
    val flagMap: Map<Long, MangaMark>,
    val historyMap: Map<Long, Long>,
)

internal fun MiennaLanServer.buildWorkSummaryJson(
    manga: Manga,
    chapters: List<Chapter>,
    ctx: LocalLibContext,
): JsonObject {
    val sorted = chapters.sortedBy { it.sourceOrder }
    val total = sorted.size
    val readCount = sorted.count { it.read }
    val startedCount = sorted.count { it.read || it.lastPageRead >= 2L }
    val unreadCount = (total - readCount).coerceAtLeast(0)
    val goodCount = sorted.count { it.id in ctx.goodMap }
    val flagCount = sorted.count { it.id in ctx.flagMap }
    val readStatus = when {
        total > 0 && readCount == total -> "finished"
        startedCount > 0 -> "in_progress"
        else -> "unread"
    }
    val lastReadAt = sorted.mapNotNull { ch ->
        val ts = maxOf(ctx.historyMap[ch.id] ?: 0L, ch.markedReadAt).takeIf { it > 0L }
        if (ch.read || ch.lastPageRead >= 2L) ts else null
    }.maxOrNull()
    val lastOpenedAt = sorted.mapNotNull { ch ->
        maxOf(ctx.historyMap[ch.id] ?: 0L, ch.markedReadAt).takeIf { it > 0L }
    }.maxOrNull()
    val finishedAt = if (total > 0 && readCount == total) {
        sorted.mapNotNull { ch ->
            maxOf(ch.markedReadAt, ctx.historyMap[ch.id] ?: 0L).takeIf { it > 0L }
        }.maxOrNull()
    } else {
        null
    }
    val goodAt = sorted.mapNotNull { ctx.goodMap[it.id]?.markedAt }.maxOrNull()
    val flagAt = sorted.mapNotNull { ctx.flagMap[it.id]?.markedAt }.maxOrNull()
    val firstChapterId = sorted.firstOrNull()?.id ?: 0L
    val resumeChapterId = sorted.firstOrNull { !it.read && (ctx.historyMap[it.id] ?: 0L) > 0L }?.id
        ?: sorted.firstOrNull { !it.read }?.id
        ?: firstChapterId
    val singleChapter = total <= 1
    val singleTrans = if (singleChapter) sorted.firstOrNull()?.translatedNameOrNull else null
    val displayTitle = singleTrans ?: manga.title
    val updatedMs = MiennaSyncMapper.normalizeToMillis(manga.lastModifiedAt).coerceAtLeast(manga.dateAdded)

    val workSyncUid = MiennaSyncMapper.readMemoString(
        manga.memo,
        MiennaSyncMapper.MEMO_KEY_SYNC_UID,
    ) ?: "mihon-m-${manga.id}"
    return buildJsonObject {
        put("id", manga.id)
        put("sync_uid", workSyncUid)
        put("root_id", 0L)
        put("rel_path", MiennaSyncMapper.normalizeRelPath(manga.url))
        put("is_single_chapter", singleChapter)
        put("original_title", manga.title)
        put("translated_title", singleTrans)
        put("display_title", displayTitle)
        put("artist", manga.artist ?: manga.author)
        put("circle", manga.author)
        put("rating", JsonNull)
        put("favorite", manga.favorite)
        put("reading_mode", "smart_spread")
        put("spread_offset", 1)
        put("chapter_count", total)
        put("read_chapter_count", readCount)
        put("unread_count", unreadCount)
        put("good_doujin_count", goodCount)
        put("flagged_count", flagCount)
        put("read_status", readStatus)
        put("last_read_at", lastReadAt)
        put("last_opened_at", lastOpenedAt)
        put("finished_at", finishedAt)
        put("good_doujin_at", goodAt)
        put("flagged_at", flagAt)
        put("hidden_at", JsonNull)
        put("first_chapter_id", firstChapterId)
        put("resume_chapter_id", resumeChapterId)
        put("cover_version", manga.coverLastModified)
        put("updated_at", updatedMs)
    }
}

internal fun MiennaLanServer.buildChapterJson(ch: Chapter, manga: Manga, ctx: LocalLibContext): JsonObject {
    val readPageZeroBased = MiennaSyncMapper.mihonToMiennaReadPage(ch.read, ch.lastPageRead, ch.totalPages)
    val lastReadAt = maxOf(ctx.historyMap[ch.id] ?: 0L, ch.markedReadAt).takeIf { it > 0L }
    val gd = ctx.goodMap[ch.id]
    val fl = ctx.flagMap[ch.id]
    val updatedMs = MiennaSyncMapper.normalizeToMillis(ch.lastModifiedAt).coerceAtLeast(ch.dateUpload)
    val chapterSyncUid = MiennaSyncMapper.readMemoString(
        ch.memo,
        MiennaSyncMapper.MEMO_KEY_SYNC_UID,
    ) ?: "mihon-c-${ch.id}"
    return buildJsonObject {
        put("id", ch.id)
        put("sync_uid", chapterSyncUid)
        put("work_id", manga.id)
        put("root_id", 0L)
        put("work_title", manga.title)
        put("rel_path", MiennaSyncMapper.normalizeRelPath(ch.url))
        put("source_type", if (ch.url.endsWith(".cbz", true) || ch.url.endsWith(".zip", true)) "zip" else "dir")
        put("original_title", ch.name)
        put("translated_title", ch.translatedNameOrNull)
        put("display_title", ch.translatedNameOrNull ?: ch.name)
        put("page_count", ch.totalPages)
        put("read_page", readPageZeroBased)
        put("is_read", ch.read)
        put("last_read_at", lastReadAt)
        put("marked_read_at", ch.markedReadAt.takeIf { it > 0L })
        put("last_opened_at", lastReadAt)
        put("is_good_doujin", gd != null)
        put("good_doujin_at", gd?.markedAt)
        put("is_flagged", fl != null)
        put("flagged_at", fl?.markedAt)
        put("file_size", 0L)
        put("file_mtime", ch.dateUpload)
        put("updated_at", updatedMs)
    }
}

internal suspend fun MiennaLanServer.handleListWorks(req: HttpRequest): HttpResponse {
    val ctx = loadLocalLibraryContext()
    val q = req.query["q"]?.trim()?.lowercase().orEmpty()
    val status = req.query["status"]?.trim()?.lowercase().orEmpty()
    val markMode = req.query["mark_mode"]?.trim()?.lowercase().orEmpty()
    val favOnly = req.query["favorite_only"]?.equals("true", true) == true
    val collectionId = req.query["collection_id"]?.toLongOrNull()
    val artist = req.query["artist"]?.trim().orEmpty()
    val sort = req.query["sort"]?.trim()?.lowercase().orEmpty().ifEmpty { "updated" }
    val sortDir = req.query["sort_dir"]?.trim()?.lowercase()
    val limit = (req.query["limit"]?.toIntOrNull() ?: 60).coerceIn(1, 500)
    val offset = (req.query["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)

    val allowedMangaIds = collectionId?.let { categoryRepository.getMangaIdsByCategoryId(it).toSet() }

    val scoped = ctx.mangas.mapNotNull { manga ->
        if (allowedMangaIds != null && manga.id !in allowedMangaIds) return@mapNotNull null
        val chs = ctx.chaptersByManga[manga.id].orEmpty()
        if (artist.isNotEmpty()) {
            val a = (manga.artist ?: manga.author).orEmpty().ifBlank { "未分类" }
            if (a != artist) return@mapNotNull null
        }
        if (q.isNotEmpty()) {
            val matched = manga.title.lowercase().contains(q) ||
                manga.url.lowercase().contains(q) ||
                (manga.artist ?: "").lowercase().contains(q) ||
                chs.any { it.name.lowercase().contains(q) || (it.translatedName ?: "").lowercase().contains(q) }
            if (!matched) return@mapNotNull null
        }
        buildWorkSummaryJson(manga, chs, ctx)
    }

    val counts = buildJsonObject {
        put("all", scoped.size)
        put("remaining", scoped.count { it["read_status"]?.jsonPrimitive?.content != "finished" })
        put("in_progress", scoped.count { it["read_status"]?.jsonPrimitive?.content == "in_progress" })
        put("finished", scoped.count { it["read_status"]?.jsonPrimitive?.content == "finished" })
        put("good_doujin", scoped.count { (it["good_doujin_count"]?.jsonPrimitive?.intOrNull ?: 0) > 0 })
        put("flagged", scoped.count { (it["flagged_count"]?.jsonPrimitive?.intOrNull ?: 0) > 0 })
        put("favorite", scoped.count { it["favorite"]?.jsonPrimitive?.booleanOrNull == true })
    }

    var filtered = scoped.filter { w ->
        val st = w["read_status"]?.jsonPrimitive?.content
        val okStatus = when (status) {
            "remaining", "unread" -> st != "finished"
            "in_progress", "reading" -> st == "in_progress"
            "finished", "read" -> st == "finished"
            else -> true
        }
        val okMark = when (markMode) {
            "good_doujin" -> (w["good_doujin_count"]?.jsonPrimitive?.intOrNull ?: 0) > 0
            "flagged" -> (w["flagged_count"]?.jsonPrimitive?.intOrNull ?: 0) > 0
            else -> true
        }
        val okFav = !favOnly || w["favorite"]?.jsonPrimitive?.booleanOrNull == true
        okStatus && okMark && okFav
    }

    val asc = sortDir == "asc" || (sortDir == null && (sort == "title" || sort == "title_asc"))
    val titleComparator = Comparator<JsonObject> { a, b ->
        val ta = a["display_title"]?.jsonPrimitive?.content.orEmpty()
        val tb = b["display_title"]?.jsonPrimitive?.content.orEmpty()
        ta.compareToCaseInsensitiveNaturalOrder(tb)
    }
    filtered = when (sort) {
        "title", "title_asc" -> filtered.sortedWith(titleComparator)
        "last_read", "recent_read_desc" -> filtered.sortedWith(
            compareBy<JsonObject> { it["last_read_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "last_opened" -> filtered.sortedWith(
            compareBy<JsonObject> { it["last_opened_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "finished_at" -> filtered.sortedWith(
            compareBy<JsonObject> { it["finished_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "good_doujin_at" -> filtered.sortedWith(
            compareBy<JsonObject> { it["good_doujin_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "flagged_at" -> filtered.sortedWith(
            compareBy<JsonObject> { it["flagged_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "chapters", "chapters_desc" -> filtered.sortedWith(
            compareBy<JsonObject> { it["chapter_count"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        else -> filtered.sortedWith(
            compareBy<JsonObject> { it["updated_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
    }.let { if (asc) it else it.reversed() }

    val total = filtered.size
    val pageItems = filtered.drop(offset).take(limit)
    val latestOpened = scoped.maxByOrNull { it["last_opened_at"]?.jsonPrimitive?.longOrNull ?: 0L }
        ?.takeIf { (it["last_opened_at"]?.jsonPrimitive?.longOrNull ?: 0L) > 0L }
        ?.get("id")?.jsonPrimitive?.longOrNull

    return jsonOk(
        buildJsonObject {
            put("items", JsonArray(pageItems))
            put("total", total)
            put("counts", counts)
            put("latest_opened_work_id", latestOpened)
        },
    )
}

internal suspend fun MiennaLanServer.handleWorkDetail(workId: Long): HttpResponse {
    val manga = mangaRepository.getMangaByIdOrNull(workId)
        ?: return jsonError(404, "Not Found", "未找到作品 id=$workId")
    val ctx = loadLocalLibraryContext()
    val chapters = ctx.chaptersByManga[manga.id].orEmpty().sortedWith(getChapterSort(manga))
    val cats = categoryRepository.getCategoriesByMangaId(manga.id).filterNot { it.isSystemCategory }
    return jsonOk(
        buildJsonObject {
            put("work", buildWorkSummaryJson(manga, chapters, ctx))
            put("root_path", "手机本地库 (Mihon Vienna)")
            put("chapters", JsonArray(chapters.map { buildChapterJson(it, manga, ctx) }))
            put("tags", JsonArray(emptyList()))
            put("collection_ids", JsonArray(cats.map { JsonPrimitive(it.id) }))
        },
    )
}

internal suspend fun MiennaLanServer.handleWorkChapters(workId: Long): HttpResponse {
    val manga = mangaRepository.getMangaByIdOrNull(workId)
        ?: return jsonError(404, "Not Found", "未找到作品 id=$workId")
    val ctx = loadLocalLibraryContext()
    val chapters = ctx.chaptersByManga[manga.id].orEmpty().sortedWith(getChapterSort(manga))
    return jsonOk(JsonArray(chapters.map { buildChapterJson(it, manga, ctx) }))
}

internal suspend fun MiennaLanServer.handleListChaptersFlat(req: HttpRequest): HttpResponse {
    val ctx = loadLocalLibraryContext()
    val q = req.query["q"]?.trim()?.lowercase().orEmpty()
    val status = req.query["status"]?.trim()?.lowercase().orEmpty()
    val markMode = req.query["mark_mode"]?.trim()?.lowercase().orEmpty()
    val sort = req.query["sort"]?.trim()?.lowercase().orEmpty()
    val sortDir = req.query["sort_dir"]?.trim()?.lowercase()
    val limit = (req.query["limit"]?.toIntOrNull() ?: 60).coerceIn(1, 500)
    val offset = (req.query["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)

    val all = ArrayList<JsonObject>()
    for (manga in ctx.mangas) {
        for (ch in ctx.chaptersByManga[manga.id].orEmpty()) {
            if (q.isNotEmpty()) {
                val m = ch.name.lowercase().contains(q) ||
                    (ch.translatedName ?: "").lowercase().contains(q) ||
                    manga.title.lowercase().contains(q)
                if (!m) continue
            }
            if (markMode == "good_doujin" && ch.id !in ctx.goodMap) continue
            if (markMode == "flagged" && ch.id !in ctx.flagMap) continue
            all.add(buildChapterJson(ch, manga, ctx))
        }
    }
    val counts = buildJsonObject {
        put("all", all.size)
        put("remaining", all.count { it["is_read"]?.jsonPrimitive?.booleanOrNull != true })
        put(
            "in_progress",
            all.count {
                it["is_read"]?.jsonPrimitive?.booleanOrNull != true &&
                    (it["read_page"]?.jsonPrimitive?.intOrNull ?: 0) >= 2
            },
        )
        put("finished", all.count { it["is_read"]?.jsonPrimitive?.booleanOrNull == true })
        put("good_doujin", all.count { it["is_good_doujin"]?.jsonPrimitive?.booleanOrNull == true })
        put("flagged", all.count { it["is_flagged"]?.jsonPrimitive?.booleanOrNull == true })
        put("favorite", 0)
    }

    var filtered = all.filter { item ->
        val isRead = item["is_read"]?.jsonPrimitive?.booleanOrNull == true
        val readPage = item["read_page"]?.jsonPrimitive?.intOrNull ?: 0
        when (status) {
            "remaining", "unread" -> !isRead
            "in_progress", "reading" -> !isRead && readPage >= 2
            "finished", "read" -> isRead
            else -> true
        }
    }
    val asc = sortDir == "asc" || (sortDir == null && (sort == "title" || sort == "title_asc"))
    val titleComparator = Comparator<JsonObject> { a, b ->
        val ta = a["display_title"]?.jsonPrimitive?.content.orEmpty()
        val tb = b["display_title"]?.jsonPrimitive?.content.orEmpty()
        ta.compareToCaseInsensitiveNaturalOrder(tb)
    }
    filtered = when (sort) {
        "title", "title_asc" -> filtered.sortedWith(titleComparator)
        "last_read", "recent_read_desc" -> filtered.sortedWith(
            compareBy<JsonObject> { it["last_read_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "last_opened" -> filtered.sortedWith(
            compareBy<JsonObject> { it["last_opened_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "finished_at" -> filtered.sortedWith(
            compareBy<JsonObject> { it["marked_read_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "good_doujin_at" -> filtered.sortedWith(
            compareBy<JsonObject> { it["good_doujin_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        "flagged_at" -> filtered.sortedWith(
            compareBy<JsonObject> { it["flagged_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
        else -> filtered.sortedWith(
            compareBy<JsonObject> { it["updated_at"]?.jsonPrimitive?.longOrNull ?: 0L }.then(titleComparator),
        )
    }.let { if (asc) it else it.reversed() }

    return jsonOk(
        buildJsonObject {
            put("items", JsonArray(filtered.drop(offset).take(limit)))
            put("total", filtered.size)
            put("counts", counts)
        },
    )
}

internal suspend fun MiennaLanServer.handleListCollections(): HttpResponse {
    val cats = categoryRepository.getAll().filterNot { it.isSystemCategory }
    val arr = buildJsonArray {
        for (c in cats) {
            val count = categoryRepository.getMangaIdsByCategoryId(c.id).size
            add(
                buildJsonObject {
                    put("id", c.id)
                    put("sync_uid", "mihon-cat-${c.id}")
                    put("name", c.name)
                    put("sort_order", c.order)
                    put("work_count", count)
                },
            )
        }
    }
    return jsonOk(arr)
}

internal suspend fun MiennaLanServer.handleListAuthors(): HttpResponse {
    val ctx = loadLocalLibraryContext()
    val grouped = ctx.mangas.groupBy { (it.artist ?: it.author).orEmpty().ifBlank { "未分类" } }
    val arr = buildJsonArray {
        for ((name, list) in grouped.entries.sortedByDescending { it.value.size }) {
            val chs = list.flatMap { ctx.chaptersByManga[it.id].orEmpty() }
            val first = list.first()
            add(
                buildJsonObject {
                    put("name", name)
                    put("work_count", list.size)
                    put("chapter_count", chs.size)
                    put("unread_count", chs.count { !it.read })
                    put("cover_work_id", first.id)
                    put("cover_version", first.coverLastModified)
                },
            )
        }
    }
    return jsonOk(arr)
}

internal suspend fun MiennaLanServer.handleListHistory(req: HttpRequest): HttpResponse {
    val limit = (req.query["limit"]?.toIntOrNull() ?: 80).coerceIn(1, 300)
    val ctx = loadLocalLibraryContext()
    val items = ArrayList<Pair<Long, JsonObject>>()
    for (manga in ctx.mangas) {
        for (ch in ctx.chaptersByManga[manga.id].orEmpty()) {
            val ts = maxOf(ctx.historyMap[ch.id] ?: 0L, ch.markedReadAt)
            if (ts > 0L) items.add(ts to buildChapterJson(ch, manga, ctx))
        }
    }
    val sorted = items.sortedByDescending { it.first }.take(limit).map { it.second }
    return jsonOk(JsonArray(sorted))
}

internal suspend fun MiennaLanServer.handleRandomPick(): HttpResponse {
    val ctx = loadLocalLibraryContext()
    val candidates = ArrayList<Pair<Manga, Chapter>>()
    for (manga in ctx.mangas) {
        for (ch in ctx.chaptersByManga[manga.id].orEmpty()) {
            candidates.add(manga to ch)
        }
    }
    val picked = candidates.randomOrNull()
        ?: return jsonError(404, "Not Found", "手机本地库暂无可抽取篇目")
    val (manga, ch) = picked
    return jsonOk(
        buildJsonObject {
            put("work_id", manga.id)
            put("chapter_id", ch.id)
            put("work_title", manga.title)
            put("chapter_title", ch.translatedNameOrNull ?: ch.name)
            put("read_page", MiennaSyncMapper.mihonToMiennaReadPage(ch.read, ch.lastPageRead, ch.totalPages))
            put("page_count", ch.totalPages)
            put("is_read", ch.read)
            put("cooldown_reset", false)
            put("candidate_count", candidates.size)
        },
    )
}
