package eu.kanade.tachiyomi.data.mienna

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.ui.reader.loader.PageExtentProbe
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalPageOrder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.isChapterCoverName
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// ============================================================
// 阅读器页面探测、原图流与封面
// ============================================================

internal fun MiennaLanServer.resolveLocalChapterFormat(ch: Chapter): Format? {
    val localSource = sourceManager.get(LocalSource.ID) as? LocalSource ?: return null
    val sChapter = SChapter.create().apply {
        url = ch.url
        name = ch.name
    }
    return runCatching { localSource.getFormat(sChapter) }.getOrNull()
}

internal fun MiennaLanServer.probePages(ch: Chapter): List<CachedPageEntry> {
    pageCache[ch.id]?.let { if (it.isNotEmpty()) return it }
    val format = resolveLocalChapterFormat(ch) ?: return emptyList()
    val entries = when (format) {
        is Format.Directory -> {
            val isSingleDir = !ch.url.contains('/')
            localFileSystem.getFreshFilesInDirectory(format.file)
                .filter {
                    !it.isDirectory && ImageUtil.isImagePage(it.name) { it.openInputStream() } &&
                        !(isSingleDir && isChapterCoverName(it.name.orEmpty()))
                }
                .sortedWith { f1, f2 ->
                    f1.name.orEmpty().compareToCaseInsensitiveNaturalPageOrder(f2.name.orEmpty())
                }
                .mapIndexed { idx, file ->
                    val extent = runCatching {
                        PageExtentProbe.readHeader { file.openInputStream() }?.let(PageExtentProbe::measureHeader)
                    }.getOrNull()
                    CachedPageEntry(idx, file.name.orEmpty(), extent?.first ?: 0, extent?.second ?: 0)
                }
        }
        is Format.Archive -> {
            format.file.archiveReader(context).use { reader ->
                reader.useEntries { seq ->
                    seq.filter { Archive.isPageEntry(it.name, it.isFile) }
                        .mapNotNull { entry ->
                            val header = PageExtentProbe.readHeader { reader.getInputStream(entry.name)!! }
                                ?: return@mapNotNull null
                            if (!PageExtentProbe.isImagePage(entry.name, header)) return@mapNotNull null
                            val extent = PageExtentProbe.measureHeader(header)
                            Triple(entry.name, extent?.first ?: 0, extent?.second ?: 0)
                        }
                        .sortedWith { a, b -> a.first.compareToCaseInsensitiveNaturalPageOrder(b.first) }
                        .mapIndexed { idx, (name, w, h) -> CachedPageEntry(idx, name, w, h) }
                        .toList()
                }
            }
        }
        is Format.Epub, is Format.Pdf -> emptyList()
    }
    if (entries.isNotEmpty()) {
        pageCache[ch.id] = entries
    }
    return entries
}

internal suspend fun MiennaLanServer.handleChapterPages(chapterId: Long): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目 id=$chapterId")
    val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
        ?: return jsonError(404, "Not Found", "未找到所属作品")
    val ctx = loadLocalLibraryContext()
    val pages = probePages(ch)
    if (ch.totalPages <= 0L && pages.isNotEmpty()) {
        chapterRepository.update(ChapterUpdate(id = ch.id, totalPages = pages.size.toLong()))
    }
    val workChapters = ctx.chaptersByManga[manga.id].orEmpty().sortedBy { it.sourceOrder }
    return jsonOk(
        buildJsonObject {
            put("chapter", buildChapterJson(ch.copy(totalPages = pages.size.toLong()), manga, ctx))
            put("work_reading_mode", "smart_spread")
            put("work_spread_offset", 1)
            put("work_favorite", manga.favorite)
            put("work_chapters", JsonArray(workChapters.map { buildChapterJson(it, manga, ctx) }))
            put(
                "pages",
                JsonArray(
                    pages.map { p ->
                        buildJsonObject {
                            put("index", p.index)
                            put("entry_name", p.entryName)
                            put("width", p.width)
                            put("height", p.height)
                            put("is_landscape", p.height > 0 && p.width > p.height * 1.05)
                        }
                    },
                ),
            )
        },
    )
}

internal suspend fun MiennaLanServer.handleChapterPageImage(chapterId: Long, pageIndex: Int): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目")
    val pages = probePages(ch)
    val entry = pages.getOrNull(pageIndex)
        ?: return jsonError(404, "Not Found", "页码 $pageIndex 超出范围")
    val format = resolveLocalChapterFormat(ch)
        ?: return jsonError(404, "Not Found", "无法定位本地文件")

    val bytes: ByteArray = when (format) {
        is Format.Directory -> {
            val file = format.file.findFile(entry.entryName)
                ?: localFileSystem.getFreshFilesInDirectory(format.file).firstOrNull { it.name == entry.entryName }
                ?: return jsonError(404, "Not Found", "图片文件丢失")
            file.openInputStream().use { it.readBytes() }
        }
        is Format.Archive -> {
            format.file.archiveReader(context).use { reader ->
                reader.getInputStream(entry.entryName)?.use { it.readBytes() }
                    ?: return jsonError(404, "Not Found", "归档条目丢失")
            }
        }
        is Format.Epub, is Format.Pdf -> return jsonError(400, "Bad Request", "暂不支持直读 EPUB/PDF 内部页，可使用存到电脑功能")
    }

    return HttpResponse(
        status = 200,
        statusText = "OK",
        contentType = guessMimeType(entry.entryName),
        body = bytes,
        extraHeaders = mapOf("Cache-Control" to "public, max-age=86400"),
    )
}

internal suspend fun MiennaLanServer.handleWorkCover(workId: Long): HttpResponse {
    val manga = mangaRepository.getMangaByIdOrNull(workId)
        ?: return jsonError(404, "Not Found", "未找到作品")
    val coverFile = localCoverManager.find(manga.url)
    if (coverFile != null) {
        val bytes = coverFile.openInputStream().use { it.readBytes() }
        if (bytes.isNotEmpty()) {
            return HttpResponse(200, "OK", guessMimeType(coverFile.name.orEmpty()), bytes)
        }
    }
    val firstChapter = chapterRepository.getChapterByMangaId(manga.id).minByOrNull { it.sourceOrder }
        ?: return jsonError(404, "Not Found", "无可用封面")
    return handleChapterCover(firstChapter.id)
}

internal suspend fun MiennaLanServer.handleChapterCover(chapterId: Long): HttpResponse {
    val custom = localChapterCoverManager.exportCustom(chapterId)
    if (custom != null && custom.isNotEmpty()) {
        return HttpResponse(200, "OK", "image/webp", custom)
    }
    return handleChapterPageImage(chapterId, 0)
}

// ============================================================
// 电脑端操作实时写回手机数据库
// ============================================================

internal suspend fun MiennaLanServer.handleChapterOpen(chapterId: Long): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目")
    val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
        ?: return jsonError(404, "Not Found", "未找到作品")
    historyRepository.upsertHistory(HistoryUpdate(ch.id, Date(System.currentTimeMillis()), 0L))
    return jsonOk(buildChapterJson(ch, manga, loadLocalLibraryContext()))
}

internal suspend fun MiennaLanServer.handleChapterProgress(chapterId: Long, req: HttpRequest): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目")
    val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
        ?: return jsonError(404, "Not Found", "未找到作品")
    val body = parseJsonBody(req.body)
    val readPageZeroBased = body["read_page"]?.jsonPrimitive?.longOrNull ?: 0L
    val isRead = body["is_read"]?.jsonPrimitive?.booleanOrNull
    val completedFlag = body["completed"]?.jsonPrimitive?.booleanOrNull == true
    val durationOnly = body["duration_only"]?.jsonPrimitive?.booleanOrNull == true
    val sessionDurationMs = (body["session_duration_ms"]?.jsonPrimitive?.longOrNull ?: 0L)
        .coerceIn(0L, 4L * 60L * 60L * 1000L)
    val expectedReadPage = body["expected_read_page"]?.jsonPrimitive?.longOrNull
    val expectedIsRead = body["expected_is_read"]?.jsonPrimitive?.booleanOrNull
    val now = System.currentTimeMillis()
    val total = ch.totalPages.takeIf { it > 0L } ?: probePages(ch).size.toLong()

    // 1) duration_only（PC 0 翻页停留退出）：绝不写 read_page / is_read，不复活隐藏历史，仅在已有可见历史时补齐时长
    if (durationOnly) {
        if (sessionDurationMs >= 1_000L) {
            val summary = historyRepository.getHistoryByMangaId(manga.id).firstOrNull { it.chapterId == ch.id }
            val existingReadAt = summary?.readAt?.time ?: 0L
            if (existingReadAt > 0L) {
                historyRepository.upsertHistory(
                    HistoryUpdate(
                        chapterId = ch.id,
                        readAt = Date(existingReadAt),
                        sessionReadDuration = sessionDurationMs,
                    ),
                )
            }
        }
        val latest = chapterRepository.getChapterById(ch.id) ?: ch
        return jsonOk(buildChapterJson(latest, manga, loadLocalLibraryContext()))
    }

    // 2) 乐观 CAS 保护（仅对阅读器普通翻页/自然完结生效，显式手动标已读/未读不拦截）
    if (isRead == null && expectedReadPage != null && expectedIsRead != null) {
        val currentZeroBased = MiennaSyncMapper.mihonToMiennaReadPage(
            read = ch.read,
            lastPageRead = ch.lastPageRead,
            totalPages = total,
        )
        val maxIdx = if (total > 0L) (total - 1L).coerceAtLeast(0L) else maxOf(currentZeroBased, expectedReadPage, 0L)
        val clampedExp = expectedReadPage.coerceIn(0L, maxIdx)
        val clampedCur = currentZeroBased.coerceIn(0L, maxIdx)
        if (ch.read != expectedIsRead || clampedCur != clampedExp) {
            val baseJson = buildChapterJson(ch, manga, loadLocalLibraryContext())
            val withStale = buildJsonObject {
                for ((k, v) in baseJson) put(k, v)
                put("stale_rejected", true)
            }
            return jsonOk(withStale)
        }
    }

    val fromReaderComplete = completedFlag
    val manualMarkRead = isRead == true && !fromReaderComplete
    val completed = fromReaderComplete || manualMarkRead
    val nextRead = when {
        isRead == false -> false
        completed -> true
        else -> ch.read
    }
    val nextLastPage1Based = when {
        isRead == false && readPageZeroBased == 0L -> 0L
        nextRead -> if (total > 0L) total else (readPageZeroBased + 1L).coerceAtLeast(1L)
        else -> (readPageZeroBased + 1L).coerceAtLeast(1L).let { if (total > 0L) it.coerceAtMost(total) else it }
    }
    // 首读完结锁定 markedReadAt（绝不覆盖已有的完结时间戳）；显式撤回未读清空为 0
    val nextMarkedReadAt = when {
        isRead == false -> 0L
        completed -> if (ch.markedReadAt > 0L) ch.markedReadAt else now
        else -> null
    }

    chapterRepository.update(
        ChapterUpdate(
            id = ch.id,
            read = nextRead,
            lastPageRead = nextLastPage1Based,
            totalPages = total.takeIf { it > 0L },
            markedReadAt = nextMarkedReadAt,
        ),
    )

    // 仅阅读器真实翻页 / 自然完结写入历史（手动标已读/未读绝不伪造或复活阅读历史）
    if (isRead == null || fromReaderComplete) {
        historyRepository.upsertHistory(
            HistoryUpdate(
                chapterId = ch.id,
                readAt = Date(now),
                sessionReadDuration = sessionDurationMs,
            ),
        )
    }
    val updated = chapterRepository.getChapterById(ch.id) ?: ch
    return jsonOk(buildChapterJson(updated, manga, loadLocalLibraryContext()))
}

internal suspend fun MiennaLanServer.handleChapterMark(
    chapterId: Long,
    isGoodDoujin: Boolean,
    req: HttpRequest,
): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目")
    val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
        ?: return jsonError(404, "Not Found", "未找到作品")
    val active = parseJsonBody(req.body)["active"]?.jsonPrimitive?.booleanOrNull ?: true
    val now = System.currentTimeMillis()
    if (isGoodDoujin) {
        val mark = MangaMark(manga.id, manga.title, ch.id, ch.name, now)
        if (active) goodDoujinStore.add(mark) else goodDoujinStore.remove(mark)
    } else {
        if (active) {
            val listId = personalListStore.getOrCreateDefaultMarksList()
            personalListStore.addDrafts(
                listOf(
                    PersonalListItemDraft(
                        listId = listId,
                        mangaId = manga.id,
                        chapterId = ch.id,
                        addedAt = now,
                    ),
                ),
            )
        } else {
            val defaultListId = personalListStore.lists.value
                .firstOrNull { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
                ?.id
            if (defaultListId != null) {
                val toRemove = personalListStore.items.value
                    .filter { it.listId == defaultListId && it.chapterId == ch.id }
                    .map { it.id }
                personalListStore.removeItems(toRemove)
            }
        }
    }
    return jsonOk(buildChapterJson(ch, manga, loadLocalLibraryContext()))
}

internal suspend fun MiennaLanServer.handleWorkMark(
    workId: Long,
    isGoodDoujin: Boolean,
    req: HttpRequest,
): HttpResponse {
    val manga = mangaRepository.getMangaByIdOrNull(workId)
        ?: return jsonError(404, "Not Found", "未找到作品")
    val chapters = chapterRepository.getChapterByMangaId(workId).sortedBy { it.sourceOrder }
    val active = parseJsonBody(req.body)["active"]?.jsonPrimitive?.booleanOrNull ?: true
    val now = System.currentTimeMillis()
    if (isGoodDoujin) {
        if (active) {
            val target = chapters.firstOrNull { !it.read } ?: chapters.firstOrNull()
            if (target != null) {
                goodDoujinStore.add(MangaMark(manga.id, manga.title, target.id, target.name, now))
            }
        } else {
            goodDoujinStore.clearManga(workId)
        }
    } else {
        if (active) {
            val target = chapters.firstOrNull { !it.read } ?: chapters.firstOrNull()
            if (target != null) {
                val listId = personalListStore.getOrCreateDefaultMarksList()
                personalListStore.addDrafts(
                    listOf(
                        PersonalListItemDraft(
                            listId = listId,
                            mangaId = manga.id,
                            chapterId = target.id,
                            addedAt = now,
                        ),
                    ),
                )
            }
        } else {
            val defaultListId = personalListStore.lists.value
                .firstOrNull { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
                ?.id
            if (defaultListId != null) {
                val toRemove = personalListStore.items.value
                    .filter { it.listId == defaultListId && it.mangaId == workId }
                    .map { it.id }
                personalListStore.removeItems(toRemove)
            }
        }
    }
    return handleWorkDetail(workId)
}

internal suspend fun MiennaLanServer.handleWorkReadState(workId: Long, req: HttpRequest): HttpResponse {
    val read = parseJsonBody(req.body)["is_read"]?.jsonPrimitive?.booleanOrNull ?: true
    val chapters = chapterRepository.getChapterByMangaId(workId)
    val now = System.currentTimeMillis()
    val updates = chapters.map { ch ->
        ChapterUpdate(
            id = ch.id,
            read = read,
            lastPageRead = if (read) ch.totalPages.takeIf { it > 0L } ?: ch.lastPageRead else 0L,
            markedReadAt = if (read) now else 0L,
        )
    }
    chapterRepository.updateAll(updates)
    return handleWorkDetail(workId)
}

internal suspend fun MiennaLanServer.handlePatchWork(workId: Long, req: HttpRequest): HttpResponse {
    val body = parseJsonBody(req.body)
    val fav = body["favorite"]?.jsonPrimitive?.booleanOrNull
    val notes = body["notes"]?.jsonPrimitive?.contentOrNull
    if (fav != null || notes != null) {
        mangaRepository.update(MangaUpdate(id = workId, favorite = fav, notes = notes))
    }
    return handleWorkDetail(workId)
}

internal suspend fun MiennaLanServer.handlePatchChapter(chapterId: Long, req: HttpRequest): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目")
    val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
        ?: return jsonError(404, "Not Found", "未找到作品")
    val body = parseJsonBody(req.body)
    val translatedTitle = body["translated_title"]?.jsonPrimitive?.contentOrNull
    val bookmark = body["bookmark"]?.jsonPrimitive?.booleanOrNull
    if (translatedTitle != null || bookmark != null) {
        chapterRepository.update(
            ChapterUpdate(
                id = chapterId,
                translatedName = translatedTitle?.trim().orEmpty(),
                bookmark = bookmark,
            ),
        )
    }
    val updated = chapterRepository.getChapterById(chapterId) ?: ch
    return jsonOk(buildChapterJson(updated, manga, loadLocalLibraryContext()))
}

// ============================================================
// 阶段 C：精选单篇文件双向推拉（下载手机篇目 / 接收电脑推送）
// ============================================================

internal suspend fun MiennaLanServer.handleTransferDownload(chapterId: Long): HttpResponse {
    val ch = chapterRepository.getChapterById(chapterId)
        ?: return jsonError(404, "Not Found", "未找到篇目 id=$chapterId")
    val format = resolveLocalChapterFormat(ch)
        ?: return jsonError(404, "Not Found", "未找到手机本地文件")

    return when (format) {
        is Format.Archive -> {
            val bytes = format.file.openInputStream().use { it.readBytes() }
            val rel = MiennaSyncMapper.normalizeRelPath(ch.url)
            HttpResponse(
                status = 200,
                statusText = "OK",
                contentType = "application/octet-stream",
                body = bytes,
                extraHeaders = mapOf(
                    "X-Mienna-Rel-Path" to rel,
                    "X-Mienna-Filename" to (format.file.name ?: "${ch.name}.cbz"),
                ),
            )
        }
        is Format.Directory -> {
            // 松散图片目录现场无损 Store 打包为 CBZ 传给电脑
            val isSingleDir = !ch.url.contains('/')
            val files = localFileSystem.getFreshFilesInDirectory(format.file)
                .filter {
                    !it.isDirectory && ImageUtil.isImagePage(it.name) { it.openInputStream() } &&
                        !(isSingleDir && isChapterCoverName(it.name.orEmpty()))
                }
                .sortedWith { f1, f2 ->
                    f1.name.orEmpty().compareToCaseInsensitiveNaturalPageOrder(f2.name.orEmpty())
                }
            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zos ->
                for (file in files) {
                    val data = file.openInputStream().use { it.readBytes() }
                    val crc = CRC32().apply { update(data) }.value
                    val entry = ZipEntry(file.name ?: "page.jpg").apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        compressedSize = data.size.toLong()
                        this.crc = crc
                    }
                    zos.putNextEntry(entry)
                    zos.write(data)
                    zos.closeEntry()
                }
            }
            val baseRel = MiennaSyncMapper.normalizeRelPath(ch.url).trimEnd('/')
            val cbzRel = if (baseRel.endsWith(".cbz", true)) baseRel else "$baseRel.cbz"
            HttpResponse(
                status = 200,
                statusText = "OK",
                contentType = "application/octet-stream",
                body = baos.toByteArray(),
                extraHeaders = mapOf(
                    "X-Mienna-Rel-Path" to cbzRel,
                    "X-Mienna-Filename" to cbzRel.substringAfterLast('/'),
                ),
            )
        }
        is Format.Epub, is Format.Pdf -> {
            val file = when (format) {
                is Format.Epub -> format.file
                is Format.Pdf -> format.file
                else -> return jsonError(404, "Not Found", "文件不存在")
            }
            val bytes = file.openInputStream().use { it.readBytes() }
            HttpResponse(
                status = 200,
                statusText = "OK",
                contentType = "application/octet-stream",
                body = bytes,
                extraHeaders = mapOf(
                    "X-Mienna-Rel-Path" to MiennaSyncMapper.normalizeRelPath(ch.url),
                    "X-Mienna-Filename" to (file.name ?: ch.name),
                ),
            )
        }
    }
}

internal fun MiennaLanServer.handleTransferUpload(req: HttpRequest): HttpResponse {
    val rawRel = req.query["rel_path"]?.let(MiennaSyncMapper::normalizeRelPath).orEmpty()
    if (rawRel.isEmpty() || rawRel.contains("..") || rawRel.startsWith('/')) {
        return jsonError(400, "Bad Request", "无效的相对路径 rel_path")
    }
    if (req.body.isEmpty()) {
        return jsonError(400, "Bad Request", "上传文件内容为空")
    }
    val baseDir = localFileSystem.getBaseDirectory()
        ?: return jsonError(500, "Internal Server Error", "手机本地书库根目录不可访问")

    val segments = rawRel.split('/').filter { it.isNotBlank() }
    if (segments.isEmpty()) {
        return jsonError(400, "Bad Request", "路径段为空")
    }

    // 保证至少放在一个作品子目录下（兼容 Mihon LocalSource：Local/<作品名>/<篇目.cbz>）
    val dirSegments = if (segments.size == 1) {
        listOf(segments[0].substringBeforeLast('.').ifBlank { segments[0] })
    } else {
        segments.dropLast(1)
    }
    val fileName = segments.last()

    var current: UniFile = baseDir
    for (dirName in dirSegments) {
        current = current.findFile(dirName)?.takeIf { it.isDirectory }
            ?: current.createDirectory(dirName)
            ?: return jsonError(500, "Internal Server Error", "无法创建目录: $dirName")
    }

    val target = current.findFile(fileName)?.takeIf { it.isFile }
        ?: current.createFile(fileName)
        ?: return jsonError(500, "Internal Server Error", "无法创建文件: $fileName")

    target.openOutputStream().use { out ->
        out.write(req.body)
        out.flush()
    }
    val savedRel = (dirSegments + fileName).joinToString("/")
    return jsonOk(
        buildJsonObject {
            put("saved", true)
            put("rel_path", savedRel)
            put("size_bytes", req.body.size)
        },
    )
}
