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

/**
 * 手机端内置轻量局域网 HTTP 服务端（阶段 B + C）：
 * - 零额外第三方依赖，基于标准 `ServerSocket` + 线程池并发处理；
 * - 强制校验内网 IP 白名单（RFC1918 / Tailscale / 环回）与 Bearer Token 常量时间鉴权；
 * - 暴露与 Mienna PC 100% 同构的 `/api/v1/` 书库/阅读/写回/精选传输接口，让电脑直接串流阅读手机主库。
 */
class MiennaLanServer(
    internal val context: Context,
    internal val preferences: MiennaPreferences,
    internal val sourceManager: SourceManager,
    internal val mangaRepository: MangaRepository,
    internal val chapterRepository: ChapterRepository,
    internal val historyRepository: HistoryRepository,
    internal val categoryRepository: CategoryRepository,
    internal val goodDoujinStore: GoodDoujinStore,
    internal val personalListStore: PersonalListStore,
    internal val localCoverManager: LocalCoverManager,
    internal val localChapterCoverManager: LocalChapterCoverManager,
    internal val localFileSystem: LocalSourceFileSystem,
) {
    internal val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(MiennaLanServerState())
    val state: StateFlow<MiennaLanServerState> = _state.asStateFlow()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var workerPool: ExecutorService? = null

    internal val pageCache = ConcurrentHashMap<Long, List<CachedPageEntry>>()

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
