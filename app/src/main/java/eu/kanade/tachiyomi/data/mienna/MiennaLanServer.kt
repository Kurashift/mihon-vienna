package eu.kanade.tachiyomi.data.mienna

import android.content.Context
import android.os.Build
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.ui.reader.loader.PageExtentProbe
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalPageOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.repository.CategoryRepository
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
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.image.isChapterCoverName
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class MiennaLanServerState(
    val running: Boolean = false,
    val port: Int = MiennaPreferences.DEFAULT_SHARE_PORT,
    val hostIp: String = "127.0.0.1",
    val error: String? = null,
) {
    val baseUrl: String get() = "http://$hostIp:$port"
}

private data class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remoteAddress: InetAddress,
)

private data class HttpResponse(
    val status: Int,
    val statusText: String,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
)

private data class CachedPageEntry(
    val index: Int,
    val entryName: String,
    val width: Int,
    val height: Int,
)

/**
 * 手机端内置轻量局域网 HTTP 服务端（阶段 B + C）：
 * - 零额外第三方依赖，基于标准 `ServerSocket` + 线程池并发处理；
 * - 强制校验内网 IP 白名单（RFC1918 / Tailscale / 环回）与 Bearer Token 常量时间鉴权；
 * - 暴露与 Mienna PC 100% 同构的 `/api/v1/` 书库/阅读/写回/精选传输接口，让电脑直接串流阅读手机主库。
 */
class MiennaLanServer(
    private val context: Context,
    private val preferences: MiennaPreferences,
    private val sourceManager: SourceManager,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val categoryRepository: CategoryRepository,
    private val goodDoujinStore: GoodDoujinStore,
    private val personalListStore: PersonalListStore,
    private val localCoverManager: LocalCoverManager,
    private val localChapterCoverManager: LocalChapterCoverManager,
    private val localFileSystem: LocalSourceFileSystem,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(MiennaLanServerState())
    val state: StateFlow<MiennaLanServerState> = _state.asStateFlow()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var workerPool: ExecutorService? = null

    private val pageCache = ConcurrentHashMap<Long, List<CachedPageEntry>>()

    @Synchronized
    fun start(): MiennaLanServerState {
        if (_state.value.running && serverSocket?.isClosed == false) {
            return _state.value
        }
        stop()

        val port = preferences.sharePort.get().coerceIn(1024, 65535)
        preferences.getOrCreateShareToken()
        val hostIp = MiennaPreferences.detectLocalLanIp()

        return try {
            val socket = ServerSocket(port, 64, InetAddress.getByName("0.0.0.0"))
            socket.reuseAddress = true
            val pool = Executors.newFixedThreadPool(8)
            serverSocket = socket
            workerPool = pool

            val thread = Thread({
                while (!socket.isClosed) {
                    try {
                        val client = socket.accept()
                        pool.execute { handleSocket(client) }
                    } catch (_: Exception) {
                        if (socket.isClosed) break
                    }
                }
            }, "mienna-lan-accept").apply {
                isDaemon = true
                start()
            }
            acceptThread = thread

            val next = MiennaLanServerState(running = true, port = port, hostIp = hostIp, error = null)
            _state.value = next
            next
        } catch (err: Exception) {
            logcat(LogPriority.ERROR, err) { "启动手机局域网共享服务失败: port=$port" }
            val failed = MiennaLanServerState(
                running = false,
                port = port,
                hostIp = hostIp,
                error = err.message ?: err.javaClass.simpleName,
            )
            _state.value = failed
            failed
        }
    }

    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { workerPool?.shutdownNow() }
        workerPool = null
        acceptThread = null
        pageCache.clear()
        _state.value = _state.value.copy(running = false, error = null)
    }

    private fun handleSocket(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())
            val req = readHttpRequest(input, sock.inetAddress) ?: return
            val resp = try {
                dispatch(req)
            } catch (err: Exception) {
                logcat(LogPriority.WARN, err) { "MiennaLanServer 处理失败: ${req.method} ${req.path}" }
                jsonError(500, "Internal Server Error", err.message ?: "服务器内部错误")
            }
            writeHttpResponse(output, resp)
        }
    }

    private fun dispatch(req: HttpRequest): HttpResponse {
        if (!isPrivateOrLoopback(req.remoteAddress)) {
            return jsonError(403, "Forbidden", "仅允许局域网或内网设备访问")
        }
        if (req.method == "OPTIONS") {
            return HttpResponse(204, "No Content", "text/plain", ByteArray(0))
        }
        if (req.method == "GET" && req.path == "/api/v1/health") {
            return jsonOk(
                buildJsonObject {
                    put("status", "ok")
                    put("service", "mihon-vienna")
                    put("version", "2.4.4")
                    put("device_name", phoneDeviceName())
                    put("auth_required", true)
                },
            )
        }

        // Bearer Token 鉴权（Header 或 query ?token=）
        val expected = preferences.getOrCreateShareToken()
        val authHeader = req.headers["authorization"]?.trim().orEmpty()
        val headerToken = when {
            authHeader.startsWith("Bearer ", ignoreCase = true) -> authHeader.substring(7).trim()
            else -> ""
        }
        val queryToken = req.query["token"].orEmpty()
        val ok = constantTimeEquals(headerToken, expected) || constantTimeEquals(queryToken, expected)
        if (!ok) {
            return jsonError(401, "Unauthorized", "缺少或无效的手机共享 Bearer Token")
        }

        return runBlocking { routeAuthenticated(req) }
    }

    private suspend fun routeAuthenticated(req: HttpRequest): HttpResponse {
        val path = req.path.trimEnd('/')

        // 静态路由
        when {
            req.method == "GET" && path == "/api/v1/works" -> return handleListWorks(req)
            req.method == "GET" && path == "/api/v1/works/hidden" -> return jsonOk(JsonArray(emptyList()))
            req.method == "GET" && path == "/api/v1/chapters" -> return handleListChaptersFlat(req)
            req.method == "GET" && path == "/api/v1/collections" -> return handleListCollections()
            req.method == "GET" && path == "/api/v1/tags" -> return jsonOk(JsonArray(emptyList()))
            req.method == "GET" && path == "/api/v1/authors" -> return handleListAuthors()
            req.method == "GET" && path == "/api/v1/history" -> return handleListHistory(req)
            req.method == "GET" && path == "/api/v1/roots" -> return jsonOk(
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("id", 0L)
                            put("path", "手机本地库 (Mihon Vienna)")
                            put("name", phoneDeviceName())
                            put("watch_enabled", true)
                            put("last_scan_at", System.currentTimeMillis())
                            put("work_count", mangaRepository.getLocalMangaIds().size)
                            put("chapter_count", 0)
                            put("nested_under_root_id", JsonNull)
                        },
                    )
                },
            )
            req.method == "GET" && path == "/api/v1/scan/status" -> return jsonOk(
                buildJsonObject {
                    put("running", false)
                    put("current_root_id", JsonNull)
                    put("current_root_name", JsonNull)
                    put("scanned_entries", 0)
                    put("last_finished_at", System.currentTimeMillis())
                    put("last_error", JsonNull)
                },
            )
            req.method == "POST" && path == "/api/v1/random/pick" -> return handleRandomPick(req)
            req.method == "POST" && path == "/api/v1/transfer/upload" -> return handleTransferUpload(req)
        }

        // 动态 ID 路由
        WORK_DETAIL_RE.matchEntire(path)?.let { m ->
            val workId = m.groupValues[1].toLong()
            return when (req.method) {
                "GET" -> handleWorkDetail(workId)
                "PATCH" -> handlePatchWork(workId, req)
                else -> jsonError(405, "Method Not Allowed", "不支持的请求方法")
            }
        }
        WORK_CHAPTERS_RE.matchEntire(path)?.let { m ->
            if (req.method == "GET") return handleWorkChapters(m.groupValues[1].toLong())
        }
        WORK_GOOD_DOUJIN_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") return handleWorkMark(m.groupValues[1].toLong(), isGoodDoujin = true, req = req)
        }
        WORK_FLAG_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") return handleWorkMark(m.groupValues[1].toLong(), isGoodDoujin = false, req = req)
        }
        WORK_READ_STATE_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") return handleWorkReadState(m.groupValues[1].toLong(), req)
        }
        WORK_COVER_RE.matchEntire(path)?.let { m ->
            if (req.method == "GET") return handleWorkCover(m.groupValues[2].toLong())
        }
        CHAPTER_COVER_RE.matchEntire(path)?.let { m ->
            if (req.method == "GET") return handleChapterCover(m.groupValues[1].toLong())
        }
        CHAPTER_PAGES_RE.matchEntire(path)?.let { m ->
            if (req.method == "GET") return handleChapterPages(m.groupValues[1].toLong())
        }
        CHAPTER_PAGE_IMAGE_RE.matchEntire(path)?.let { m ->
            if (req.method == "GET") {
                return handleChapterPageImage(m.groupValues[1].toLong(), m.groupValues[2].toInt())
            }
        }
        CHAPTER_OPEN_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") return handleChapterOpen(m.groupValues[1].toLong())
        }
        CHAPTER_PROGRESS_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") return handleChapterProgress(m.groupValues[1].toLong(), req)
        }
        CHAPTER_GOOD_DOUJIN_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") {
                return handleChapterMark(m.groupValues[1].toLong(), isGoodDoujin = true, req = req)
            }
        }
        CHAPTER_FLAG_RE.matchEntire(path)?.let { m ->
            if (req.method == "POST") {
                return handleChapterMark(m.groupValues[1].toLong(), isGoodDoujin = false, req = req)
            }
        }
        CHAPTER_PATCH_RE.matchEntire(path)?.let { m ->
            if (req.method == "PATCH") return handlePatchChapter(m.groupValues[1].toLong(), req)
        }
        TRANSFER_DOWNLOAD_RE.matchEntire(path)?.let { m ->
            if (req.method == "GET") return handleTransferDownload(m.groupValues[1].toLong())
        }

        return jsonError(404, "Not Found", "未找到接口: $path")
    }

    // ============================================================
    // 书库浏览、详情与状态写回（100% 对齐 Mienna PC JSON 契约）
    // ============================================================

    private suspend fun loadLocalLibraryContext(): LocalLibContext {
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

    private data class LocalLibContext(
        val mangas: List<Manga>,
        val chaptersByManga: Map<Long, List<Chapter>>,
        val goodMap: Map<Long, MangaMark>,
        val flagMap: Map<Long, MangaMark>,
        val historyMap: Map<Long, Long>,
    )

    private fun buildWorkSummaryJson(manga: Manga, chapters: List<Chapter>, ctx: LocalLibContext): JsonObject {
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

    private fun buildChapterJson(ch: Chapter, manga: Manga, ctx: LocalLibContext): JsonObject {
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

    private suspend fun handleListWorks(req: HttpRequest): HttpResponse {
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
        filtered = when (sort) {
            "title", "title_asc" -> filtered.sortedBy {
                it["display_title"]?.jsonPrimitive?.content?.lowercase().orEmpty()
            }
            "last_read", "recent_read_desc" -> filtered.sortedBy { it["last_read_at"]?.jsonPrimitive?.longOrNull ?: 0L }
            "last_opened" -> filtered.sortedBy { it["last_opened_at"]?.jsonPrimitive?.longOrNull ?: 0L }
            "finished_at" -> filtered.sortedBy { it["finished_at"]?.jsonPrimitive?.longOrNull ?: 0L }
            "good_doujin_at" -> filtered.sortedBy { it["good_doujin_at"]?.jsonPrimitive?.longOrNull ?: 0L }
            "flagged_at" -> filtered.sortedBy { it["flagged_at"]?.jsonPrimitive?.longOrNull ?: 0L }
            "chapters", "chapters_desc" -> filtered.sortedBy { it["chapter_count"]?.jsonPrimitive?.longOrNull ?: 0L }
            else -> filtered.sortedBy { it["updated_at"]?.jsonPrimitive?.longOrNull ?: 0L }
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

    private suspend fun handleWorkDetail(workId: Long): HttpResponse {
        val manga = mangaRepository.getMangaByIdOrNull(workId)
            ?: return jsonError(404, "Not Found", "未找到作品 id=$workId")
        val ctx = loadLocalLibraryContext()
        val chapters = ctx.chaptersByManga[manga.id].orEmpty().sortedBy { it.sourceOrder }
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

    private suspend fun handleWorkChapters(workId: Long): HttpResponse {
        val manga = mangaRepository.getMangaByIdOrNull(workId)
            ?: return jsonError(404, "Not Found", "未找到作品 id=$workId")
        val ctx = loadLocalLibraryContext()
        val chapters = ctx.chaptersByManga[manga.id].orEmpty().sortedBy { it.sourceOrder }
        return jsonOk(JsonArray(chapters.map { buildChapterJson(it, manga, ctx) }))
    }

    private suspend fun handleListChaptersFlat(req: HttpRequest): HttpResponse {
        val ctx = loadLocalLibraryContext()
        val q = req.query["q"]?.trim()?.lowercase().orEmpty()
        val markMode = req.query["mark_mode"]?.trim()?.lowercase().orEmpty()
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
        return jsonOk(
            buildJsonObject {
                put("items", JsonArray(all.drop(offset).take(limit)))
                put("total", all.size)
                put("counts", counts)
            },
        )
    }

    private suspend fun handleListCollections(): HttpResponse {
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

    private suspend fun handleListAuthors(): HttpResponse {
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

    private suspend fun handleListHistory(req: HttpRequest): HttpResponse {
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

    private suspend fun handleRandomPick(req: HttpRequest): HttpResponse {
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

    // ============================================================
    // 阅读器页面探测、原图流与封面
    // ============================================================

    private fun resolveLocalChapterFormat(ch: Chapter): Format? {
        val localSource = sourceManager.get(LocalSource.ID) as? LocalSource ?: return null
        val sChapter = SChapter.create().apply {
            url = ch.url
            name = ch.name
        }
        return runCatching { localSource.getFormat(sChapter) }.getOrNull()
    }

    private fun probePages(ch: Chapter): List<CachedPageEntry> {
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

    private suspend fun handleChapterPages(chapterId: Long): HttpResponse {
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

    private suspend fun handleChapterPageImage(chapterId: Long, pageIndex: Int): HttpResponse {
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

    private suspend fun handleWorkCover(workId: Long): HttpResponse {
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

    private suspend fun handleChapterCover(chapterId: Long): HttpResponse {
        val custom = localChapterCoverManager.exportCustom(chapterId)
        if (custom != null && custom.isNotEmpty()) {
            return HttpResponse(200, "OK", "image/webp", custom)
        }
        return handleChapterPageImage(chapterId, 0)
    }

    // ============================================================
    // 电脑端操作实时写回手机数据库
    // ============================================================

    private suspend fun handleChapterOpen(chapterId: Long): HttpResponse {
        val ch = chapterRepository.getChapterById(chapterId)
            ?: return jsonError(404, "Not Found", "未找到篇目")
        val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
            ?: return jsonError(404, "Not Found", "未找到作品")
        historyRepository.upsertHistory(HistoryUpdate(ch.id, Date(System.currentTimeMillis()), 0L))
        return jsonOk(buildChapterJson(ch, manga, loadLocalLibraryContext()))
    }

    private suspend fun handleChapterProgress(chapterId: Long, req: HttpRequest): HttpResponse {
        val ch = chapterRepository.getChapterById(chapterId)
            ?: return jsonError(404, "Not Found", "未找到篇目")
        val manga = mangaRepository.getMangaByIdOrNull(ch.mangaId)
            ?: return jsonError(404, "Not Found", "未找到作品")
        val body = parseJsonBody(req.body)
        val readPageZeroBased = body["read_page"]?.jsonPrimitive?.longOrNull ?: 0L
        val isRead = body["is_read"]?.jsonPrimitive?.booleanOrNull
        val completed = body["completed"]?.jsonPrimitive?.booleanOrNull == true || isRead == true
        val now = System.currentTimeMillis()
        val total = ch.totalPages.takeIf { it > 0L } ?: probePages(ch).size.toLong()

        val nextRead = when {
            isRead == false -> false
            completed -> true
            else -> ch.read
        }
        val nextLastPage1Based = when {
            isRead == false && readPageZeroBased == 0L -> 0L
            nextRead -> if (total > 0L) total else (readPageZeroBased + 1L)
            else -> (readPageZeroBased + 1L).coerceAtLeast(1L).let { if (total > 0L) it.coerceAtMost(total) else it }
        }
        val nextMarkedReadAt = when {
            isRead == false -> 0L
            completed -> now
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
        historyRepository.upsertHistory(HistoryUpdate(ch.id, Date(now), 0L))
        val updated = chapterRepository.getChapterById(ch.id) ?: ch
        return jsonOk(buildChapterJson(updated, manga, loadLocalLibraryContext()))
    }

    private suspend fun handleChapterMark(chapterId: Long, isGoodDoujin: Boolean, req: HttpRequest): HttpResponse {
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

    private suspend fun handleWorkMark(workId: Long, isGoodDoujin: Boolean, req: HttpRequest): HttpResponse {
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

    private suspend fun handleWorkReadState(workId: Long, req: HttpRequest): HttpResponse {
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

    private suspend fun handlePatchWork(workId: Long, req: HttpRequest): HttpResponse {
        val body = parseJsonBody(req.body)
        val fav = body["favorite"]?.jsonPrimitive?.booleanOrNull
        val notes = body["notes"]?.jsonPrimitive?.contentOrNull
        if (fav != null || notes != null) {
            mangaRepository.update(MangaUpdate(id = workId, favorite = fav, notes = notes))
        }
        return handleWorkDetail(workId)
    }

    private suspend fun handlePatchChapter(chapterId: Long, req: HttpRequest): HttpResponse {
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

    private suspend fun handleTransferDownload(chapterId: Long): HttpResponse {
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

    private fun handleTransferUpload(req: HttpRequest): HttpResponse {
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

    // ============================================================
    // 底层 HTTP/1.1 解析与安全校验工具
    // ============================================================

    private fun readHttpRequest(input: InputStream, remote: InetAddress): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        while (headerBytes.size() < 64 * 1024) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                else -> 0
            }
            if (state == 4) break
        }
        val rawHeader = headerBytes.toString(StandardCharsets.UTF_8.name())
        val lines = rawHeader.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val parts = lines[0].split(' ')
        if (parts.size < 2) return null

        val method = parts[0].uppercase()
        val rawTarget = parts[1]
        val qIdx = rawTarget.indexOf('?')
        val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val query = if (qIdx >= 0) parseQuery(rawTarget.substring(qIdx + 1)) else emptyMap()

        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 256 * 1024 * 1024) ?: 0
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val n = input.read(buf, offset, contentLength - offset)
                if (n <= 0) break
                offset += n
            }
            if (offset == contentLength) buf else buf.copyOf(offset)
        } else {
            ByteArray(0)
        }

        return HttpRequest(method, path, query, headers, body, remote)
    }

    private fun writeHttpResponse(output: BufferedOutputStream, resp: HttpResponse) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(resp.status).append(' ').append(resp.statusText).append("\r\n")
        sb.append("Content-Type: ").append(resp.contentType).append("\r\n")
        sb.append("Content-Length: ").append(resp.body.size).append("\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Headers: Authorization, Content-Type, Accept\r\n")
        sb.append("Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS\r\n")
        sb.append("Access-Control-Expose-Headers: X-Mienna-Rel-Path, X-Mienna-Filename\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in resp.extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
        if (resp.body.isNotEmpty()) {
            output.write(resp.body)
        }
        output.flush()
    }

    private fun parseQuery(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val k = URLDecoder.decode(if (idx >= 0) pair.substring(0, idx) else pair, "UTF-8")
            val v = URLDecoder.decode(if (idx >= 0) pair.substring(idx + 1) else "", "UTF-8")
            if (k.isNotEmpty()) map[k] = v
        }
        return map
    }

    private fun parseJsonBody(body: ByteArray): JsonObject {
        if (body.isEmpty()) return JsonObject(emptyMap())
        return runCatching { json.parseToJsonElement(body.decodeToString()).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
    }

    private fun jsonOk(element: kotlinx.serialization.json.JsonElement): HttpResponse {
        val bytes = element.toString().toByteArray(StandardCharsets.UTF_8)
        return HttpResponse(200, "OK", "application/json; charset=utf-8", bytes)
    }

    private fun jsonError(status: Int, statusText: String, message: String): HttpResponse {
        val obj = buildJsonObject {
            put("error", statusText.lowercase().replace(' ', '_'))
            put("message", message)
        }
        return HttpResponse(status, statusText, "application/json; charset=utf-8", obj.toString().toByteArray())
    }

    private fun phoneDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val mfg = Build.MANUFACTURER?.trim().orEmpty()
        return when {
            model.isEmpty() -> "Mihon Vienna"
            mfg.isNotEmpty() && !model.startsWith(mfg, ignoreCase = true) -> "$mfg $model"
            else -> model
        }
    }

    private fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "avif" -> "image/avif"
        else -> "image/jpeg"
    }

    companion object {
        private val WORK_DETAIL_RE = Regex("""^/api/v1/works/(\d+)$""")
        private val WORK_CHAPTERS_RE = Regex("""^/api/v1/works/(\d+)/chapters$""")
        private val WORK_GOOD_DOUJIN_RE = Regex("""^/api/v1/works/(\d+)/good-doujin$""")
        private val WORK_FLAG_RE = Regex("""^/api/v1/works/(\d+)/flag$""")
        private val WORK_READ_STATE_RE = Regex("""^/api/v1/works/(\d+)/read-state$""")
        private val WORK_COVER_RE = Regex("""^/api/v1/covers/(works/)?(\d+)$""")
        private val CHAPTER_COVER_RE = Regex("""^/api/v1/covers/chapters/(\d+)$""")
        private val CHAPTER_PAGES_RE = Regex("""^/api/v1/chapters/(\d+)/pages$""")
        private val CHAPTER_PAGE_IMAGE_RE = Regex("""^/api/v1/chapters/(\d+)/pages/(\d+)$""")
        private val CHAPTER_OPEN_RE = Regex("""^/api/v1/chapters/(\d+)/open$""")
        private val CHAPTER_PROGRESS_RE = Regex("""^/api/v1/chapters/(\d+)/progress$""")
        private val CHAPTER_GOOD_DOUJIN_RE = Regex("""^/api/v1/chapters/(\d+)/good-doujin$""")
        private val CHAPTER_FLAG_RE = Regex("""^/api/v1/chapters/(\d+)/flag$""")
        private val CHAPTER_PATCH_RE = Regex("""^/api/v1/chapters/(\d+)$""")
        private val TRANSFER_DOWNLOAD_RE = Regex("""^/api/v1/transfer/chapters/(\d+)/download$""")

        fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            return MessageDigest.isEqual(
                a.toByteArray(StandardCharsets.UTF_8),
                b.toByteArray(StandardCharsets.UTF_8),
            )
        }

        fun isPrivateOrLoopback(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress) return true
            if (addr is Inet4Address) {
                val b = addr.address
                val o0 = b[0].toInt() and 0xFF
                val o1 = b[1].toInt() and 0xFF
                // RFC6598 / Tailscale CGNAT: 100.64.0.0/10
                if (o0 == 100 && o1 in 64..127) return true
            }
            if (addr is Inet6Address) {
                val first = addr.address[0].toInt() and 0xFE
                if (first == 0xFC) return true // ULA fc00::/7
            }
            return false
        }
    }
}
