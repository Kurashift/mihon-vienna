package eu.kanade.tachiyomi.data.mienna

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

sealed interface MiennaLocalSaveState {
    data object NotSaved : MiennaLocalSaveState
    data object Queued : MiennaLocalSaveState
    data class Downloading(val progress: Int) : MiennaLocalSaveState
    data object SavedInLocal : MiennaLocalSaveState
    data class Error(val message: String) : MiennaLocalSaveState
}

data class MiennaLocalSaveEvent(
    val savedCount: Int,
    val skippedAlreadyLocal: Int,
    val failedCount: Int,
    val lastError: String? = null,
)

data class MiennaLocalTargetPath(
    val workDir: String,
    val subDirs: List<String>,
    val fileName: String,
) {
    /** 不含扩展名的逻辑键（用于兼容同名文件夹/CBZ 判重）。 */
    val baseRelKey: String
        get() {
            val baseFile = stripArchiveExtension(fileName)
            val prefix = (listOf(workDir) + subDirs).joinToString("/")
            return "$prefix/$baseFile".lowercase()
        }

    val chapterRelPath: String
        get() = (listOf(workDir) + subDirs + fileName).joinToString("/")

    companion object {
        private val ARCHIVE_EXTS = setOf("cbz", "zip", "cbr", "rar", "cb7", "7z", "cbt", "tar", "pdf", "epub")

        fun stripArchiveExtension(name: String): String {
            val dot = name.lastIndexOf('.')
            if (dot <= 0) return name
            val ext = name.substring(dot + 1).lowercase()
            return if (ext in ARCHIVE_EXTS) name.substring(0, dot) else name
        }

        fun normalizeBaseKeyFromRelPath(relPath: String): String {
            val norm = MiennaSyncMapper.normalizeRelPath(relPath)
            if (norm.isEmpty()) return ""
            val slash = norm.lastIndexOf('/')
            return if (slash < 0) {
                stripArchiveExtension(norm).lowercase()
            } else {
                val dir = norm.substring(0, slash)
                val leaf = stripArchiveExtension(norm.substring(slash + 1))
                "$dir/$leaf".lowercase()
            }
        }
    }
}

/**
 * 纯逻辑目标路径解析器（确保 2/3 层目录结构保留、无路径穿越、目录型篇目统一为 `.cbz`）。
 */
object MiennaLocalTargetPathResolver {
    private val INVALID_SEGMENT_CHARS = Regex("""[\\:*?"<>|\u0000-\u001F]""")
    private val KNOWN_FILE_EXTS = setOf("cbz", "zip", "cbr", "rar", "cb7", "7z", "cbt", "tar", "pdf", "epub")

    private fun sanitizeSegment(raw: String, fallback: String): String {
        val cleaned = raw.trim()
            .replace(INVALID_SEGMENT_CHARS, "_")
            .trim('.', ' ')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return fallback
        return cleaned
    }

    fun resolve(
        relPath: String?,
        sourceType: String?,
        fallbackWorkTitle: String,
        fallbackChapterName: String,
    ): MiennaLocalTargetPath {
        val norm = relPath?.let(MiennaSyncMapper::normalizeRelPath).orEmpty()
        val rawSegments = norm.split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }

        val workDir: String
        val subDirs: List<String>
        val rawLeaf: String
        if (rawSegments.size >= 2) {
            workDir = sanitizeSegment(rawSegments.first(), sanitizeSegment(fallbackWorkTitle, "Mienna"))
            subDirs = rawSegments.subList(1, rawSegments.size - 1)
                .map { sanitizeSegment(it, "folder") }
            rawLeaf = sanitizeSegment(rawSegments.last(), sanitizeSegment(fallbackChapterName, "chapter"))
        } else {
            workDir = sanitizeSegment(fallbackWorkTitle, "Mienna")
            subDirs = emptyList()
            rawLeaf = sanitizeSegment(
                rawSegments.firstOrNull() ?: fallbackChapterName,
                "chapter",
            )
        }

        val dotIdx = rawLeaf.lastIndexOf('.')
        val existingExt = if (dotIdx > 0) rawLeaf.substring(dotIdx + 1).lowercase() else ""
        val isDirSource = sourceType.equals("dir", ignoreCase = true)
        val fileName = when {
            isDirSource && existingExt != "cbz" -> "$rawLeaf.cbz"
            existingExt in KNOWN_FILE_EXTS -> rawLeaf
            else -> "$rawLeaf.cbz"
        }

        return MiennaLocalTargetPath(
            workDir = workDir,
            subDirs = subDirs,
            fileName = fileName,
        )
    }
}

/**
 * 电脑书库（Mienna PC）「下载即存进手机本地藏库」服务：
 * - 严格按 `rel_path` 判重，手机本地藏库已有篇目直接显示「已在本地」、绝不重复覆盖；
 * - 优先走电脑端 `GET /api/v1/chapters/{id}/download` 原档直传（无损且保留原格式），
 *   遇到旧版电脑端返回 404 时自动降级走原图页流打包 `.cbz`；
 * - 全程 `.tmp` 原子落盘到 `LocalSourceFileSystem`，完成后刷新本地藏库索引并继承阅读进度。
 */
class MiennaToLocalDownloadService(
    private val context: Context,
    private val apiClient: MiennaLanApiClient,
    private val fileSystem: LocalSourceFileSystem,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val sourceManager: SourceManager,
) {
    private data class SaveTask(
        val manga: Manga,
        val chapter: Chapter,
        val batchKey: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val taskQueue = Channel<SaveTask>(Channel.UNLIMITED)

    private val _chapterStates = MutableStateFlow<Map<Long, MiennaLocalSaveState>>(emptyMap())
    val chapterStates: StateFlow<Map<Long, MiennaLocalSaveState>> = _chapterStates.asStateFlow()

    private val _events = MutableSharedFlow<MiennaLocalSaveEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<MiennaLocalSaveEvent> = _events.asSharedFlow()

    init {
        scope.launch {
            for (task in taskQueue) {
                executeTask(task)
            }
        }
    }

    /**
     * 检测给定电脑书库作品的哪些篇目已经存在于手机本地藏库中（同时核对数据库与磁盘目录，防重复下载覆盖）。
     */
    suspend fun scanPresentInLocal(
        manga: Manga,
        chapters: List<Chapter>,
    ): Set<Long> = withContext(Dispatchers.IO) {
        if (manga.source != MiennaLanSource.ID || chapters.isEmpty()) return@withContext emptySet()
        val localKeys = collectLocalBaseKeysForManga(manga, chapters)
        if (localKeys.isEmpty()) return@withContext emptySet()

        val present = HashSet<Long>()
        for (ch in chapters) {
            val target = resolveTargetForChapter(manga, ch)
            if (target.baseRelKey in localKeys) {
                present.add(ch.id)
            }
        }
        if (present.isNotEmpty()) {
            _chapterStates.update { prev ->
                val next = HashMap(prev)
                for (id in present) {
                    val cur = next[id]
                    if (cur == null || cur is MiennaLocalSaveState.NotSaved || cur is MiennaLocalSaveState.Error) {
                        next[id] = MiennaLocalSaveState.SavedInLocal
                    }
                }
                next
            }
        }
        present
    }

    /**
     * 将选中的电脑书库篇目加入「保存到本地藏库」队列；已在本地藏库的自动跳过。
     */
    fun enqueueSaveToLocal(manga: Manga, chapters: List<Chapter>) {
        if (manga.source != MiennaLanSource.ID || chapters.isEmpty()) return
        scope.launch {
            val alreadyLocal = scanPresentInLocal(manga, chapters)
            val missing = chapters.filter { it.id !in alreadyLocal }
            if (missing.isEmpty()) {
                _events.emit(
                    MiennaLocalSaveEvent(
                        savedCount = 0,
                        skippedAlreadyLocal = alreadyLocal.size,
                        failedCount = 0,
                    ),
                )
                return@launch
            }
            val batchKey = UUID.randomUUID().toString()
            _chapterStates.update { prev ->
                val next = HashMap(prev)
                for (ch in missing) {
                    if (next[ch.id] !is MiennaLocalSaveState.Downloading) {
                        next[ch.id] = MiennaLocalSaveState.Queued
                    }
                }
                next
            }
            for (ch in missing) {
                taskQueue.send(SaveTask(manga = manga, chapter = ch, batchKey = batchKey))
            }
        }
    }

    private suspend fun executeTask(task: SaveTask) {
        val ch = task.chapter
        val remoteChapterId = MiennaSyncMapper.extractMiennaChapterId(ch.url)
        if (remoteChapterId == null) {
            setState(ch.id, MiennaLocalSaveState.Error("无法识别电脑端篇目 ID"))
            return
        }
        val baseDir = fileSystem.getBaseDirectory()
        if (baseDir == null || !baseDir.canWrite()) {
            val msg = "手机本地藏库目录不可写，请先检查存储权限"
            setState(ch.id, MiennaLocalSaveState.Error(msg))
            _events.emit(MiennaLocalSaveEvent(0, 0, 1, msg))
            return
        }

        val initialTarget = resolveTargetForChapter(task.manga, ch)
        if (existsOnDisk(baseDir, initialTarget)) {
            setState(ch.id, MiennaLocalSaveState.SavedInLocal)
            _events.emit(MiennaLocalSaveEvent(0, 1, 0))
            return
        }

        setState(ch.id, MiennaLocalSaveState.Downloading(0))
        var tempFile: UniFile? = null
        try {
            val targetDir = ensureNestedDir(baseDir, listOf(initialTarget.workDir) + initialTarget.subDirs)
                ?: throw IOException("无法在本地藏库创建目录: ${initialTarget.workDir}")
            val stagedName = ".mienna-dl-${UUID.randomUUID()}.tmp"
            val staged = targetDir.createFile(stagedName)
                ?: throw IOException("无法创建本地临时文件")
            tempFile = staged

            var finalTarget = initialTarget
            try {
                val meta = staged.openOutputStream().use { out ->
                    apiClient.downloadChapterArchive(remoteChapterId, out) { copied, total ->
                        val pct = if (total > 0L) ((copied * 100L) / total).toInt().coerceIn(0, 99) else 0
                        setState(ch.id, MiennaLocalSaveState.Downloading(pct))
                    }
                }
                if (!meta.relPath.isNullOrBlank()) {
                    finalTarget = MiennaLocalTargetPathResolver.resolve(
                        relPath = meta.relPath,
                        sourceType = meta.sourceType,
                        fallbackWorkTitle = task.manga.title,
                        fallbackChapterName = ch.name,
                    )
                }
            } catch (_: MiennaDownloadEndpointNotSupportedException) {
                // 电脑端为旧版尚未支持 /download 时，自动降级为原图页流打包 CBZ
                downloadPagesToCbz(remoteChapterId, staged) { pct ->
                    setState(ch.id, MiennaLocalSaveState.Downloading(pct))
                }
                finalTarget = initialTarget.copy(
                    fileName = "${MiennaLocalTargetPath.stripArchiveExtension(initialTarget.fileName)}.cbz",
                )
            }

            if (staged.length() <= 0L) {
                throw IOException("下载结果为空文件")
            }

            // 落盘前再做一次防覆盖检查
            if (targetDir.findFile(finalTarget.fileName) != null) {
                staged.delete()
                tempFile = null
                setState(ch.id, MiennaLocalSaveState.SavedInLocal)
                _events.emit(MiennaLocalSaveEvent(0, 1, 0))
                return
            }

            if (!staged.renameTo(finalTarget.fileName)) {
                throw IOException("无法重命名临时文件到 ${finalTarget.fileName}")
            }
            tempFile = null

            // 刷新手机本地藏库该作品的目录索引，并同步迁移该篇目的阅读进度与译名
            val localSource = sourceManager.get(LocalSource.ID) as? LocalSource
            runCatching { localSource?.refreshMutatedWorks(setOf(finalTarget.workDir)) }
            syncProgressToNewLocalChapter(finalTarget, ch)

            setState(ch.id, MiennaLocalSaveState.SavedInLocal)
            _events.emit(MiennaLocalSaveEvent(savedCount = 1, skippedAlreadyLocal = 0, failedCount = 0))
        } catch (ce: CancellationException) {
            tempFile?.delete()
            setState(ch.id, MiennaLocalSaveState.NotSaved)
            throw ce
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "保存电脑篇目到本地藏库失败: ${ch.url}" }
            tempFile?.delete()
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "下载失败"
            setState(ch.id, MiennaLocalSaveState.Error(msg))
            _events.emit(MiennaLocalSaveEvent(0, 0, 1, msg))
        }
    }

    private fun downloadPagesToCbz(
        remoteChapterId: Long,
        staged: UniFile,
        onProgress: (Int) -> Unit,
    ) {
        val pagesResp = apiClient.fetchChapterPages(remoteChapterId)
        val pages = pagesResp.pages
        if (pages.isEmpty()) throw IOException("电脑端篇目没有可下载页面")
        staged.openOutputStream().use { rawOut ->
            ZipOutputStream(rawOut).use { zip ->
                zip.setLevel(0)
                pages.forEachIndexed { idx, page ->
                    val bytes = apiClient.downloadOriginalPageBytes(remoteChapterId, page.index)
                    val ext = page.entryName.substringAfterLast('.', "")
                        .takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
                        ?.lowercase()
                        ?: "jpg"
                    val entryName = "%04d.%s".format(idx + 1, ext)
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(bytes)
                    zip.closeEntry()
                    val pct = (((idx + 1) * 99) / pages.size).coerceIn(1, 99)
                    onProgress(pct)
                }
            }
        }
    }

    private suspend fun syncProgressToNewLocalChapter(
        target: MiennaLocalTargetPath,
        remoteChapter: Chapter,
    ) {
        val localManga = mangaRepository.getMangaByUrlAndSourceId(target.workDir, LocalSource.ID) ?: return
        val localChapter = chapterRepository.getChapterByUrlAndMangaId(target.chapterRelPath, localManga.id) ?: return
        if (!remoteChapter.read && remoteChapter.lastPageRead <= 0L && remoteChapter.translatedNameOrNull == null) {
            return
        }
        chapterRepository.update(
            ChapterUpdate(
                id = localChapter.id,
                read = remoteChapter.read || localChapter.read,
                lastPageRead = maxOf(remoteChapter.lastPageRead, localChapter.lastPageRead),
                totalPages = remoteChapter.totalPages.takeIf { it > 0L },
                translatedName = remoteChapter.translatedNameOrNull ?: localChapter.translatedNameOrNull,
                markedReadAt = maxOf(remoteChapter.markedReadAt, localChapter.markedReadAt),
            ),
        )
    }

    private fun resolveTargetForChapter(manga: Manga, chapter: Chapter): MiennaLocalTargetPath {
        val rel = MiennaSyncMapper.readMemoString(chapter.memo, MiennaSyncMapper.MEMO_KEY_REL_PATH)
            ?: MiennaSyncMapper.extractMiennaChapterId(chapter.url)?.let { MiennaIdentityCache.getChapter(it)?.relPath }
        val sourceType = MiennaSyncMapper.readMemoString(chapter.memo, MiennaChapterMemoKeys.SOURCE_TYPE)
        val fallbackWork = MiennaSyncMapper.readMemoString(manga.memo, MiennaSyncMapper.MEMO_KEY_REL_PATH)
            ?.substringBefore('/')
            ?.takeIf { it.isNotBlank() }
            ?: manga.title
        return MiennaLocalTargetPathResolver.resolve(
            relPath = rel,
            sourceType = sourceType,
            fallbackWorkTitle = fallbackWork,
            fallbackChapterName = chapter.name,
        )
    }

    private suspend fun collectLocalBaseKeysForManga(
        manga: Manga,
        chapters: List<Chapter>,
    ): Set<String> {
        val keys = HashSet<String>()
        val candidateWorkDirs = HashSet<String>()
        for (ch in chapters) {
            candidateWorkDirs.add(resolveTargetForChapter(manga, ch).workDir)
        }
        val baseDir = fileSystem.getBaseDirectory()
        for (workDir in candidateWorkDirs) {
            // 1) 检查本地数据库已有章节
            val localManga = mangaRepository.getMangaByUrlAndSourceId(workDir, LocalSource.ID)
            if (localManga != null) {
                val localChapters = chapterRepository.getChapterByMangaId(localManga.id, applyScanlatorFilter = false)
                for (lc in localChapters) {
                    val k = MiennaLocalTargetPath.normalizeBaseKeyFromRelPath(lc.url)
                    if (k.isNotEmpty()) keys.add(k)
                }
            }
            // 2) 检查本地磁盘目录（支持 2 层与 3 层子文件夹）
            val dir = baseDir?.findFile(workDir)?.takeIf { it.isDirectory } ?: continue
            for (child in dir.listFiles().orEmpty()) {
                val name = child.name ?: continue
                if (name.startsWith(".")) continue
                keys.add(MiennaLocalTargetPath.normalizeBaseKeyFromRelPath("$workDir/$name"))
                if (child.isDirectory) {
                    for (grand in child.listFiles().orEmpty()) {
                        val gName = grand.name ?: continue
                        if (gName.startsWith(".")) continue
                        keys.add(MiennaLocalTargetPath.normalizeBaseKeyFromRelPath("$workDir/$name/$gName"))
                    }
                }
            }
        }
        return keys
    }

    private fun existsOnDisk(baseDir: UniFile, target: MiennaLocalTargetPath): Boolean {
        var cur: UniFile = baseDir
        for (seg in listOf(target.workDir) + target.subDirs) {
            cur = cur.findFile(seg)?.takeIf { it.isDirectory } ?: return false
        }
        val targetBase = MiennaLocalTargetPath.stripArchiveExtension(target.fileName).lowercase()
        return cur.listFiles().orEmpty().any { f ->
            val n = f.name ?: return@any false
            !n.startsWith(".") && MiennaLocalTargetPath.stripArchiveExtension(n).lowercase() == targetBase
        }
    }

    private fun ensureNestedDir(baseDir: UniFile, segments: List<String>): UniFile? {
        var cur: UniFile = baseDir
        for (seg in segments) {
            cur = cur.findFile(seg)?.takeIf { it.isDirectory }
                ?: cur.createDirectory(seg)
                ?: return null
        }
        return cur
    }

    private fun setState(chapterId: Long, state: MiennaLocalSaveState) {
        _chapterStates.update { it + (chapterId to state) }
    }
}
