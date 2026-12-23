package eu.kanade.tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.data.Database
import tachiyomi.data.Local_folders
import tachiyomi.data.subscribeToOne

/**
 * 本地三层作品子文件夹（`<作者>/<作品目录>`）轻量附属元信息壳：
 * - 存储独立中文译名、自定义封面元数据（哈希 + 页指针）及作者顶层手动排序权重；
 * - 进度、珍藏、个人清单等状态始终由下属各话实时聚合，不改动核心外键。
 */
data class LocalFolder(
    val id: Long,
    val mangaId: Long,
    val folderRelPath: String,
    val originalTitle: String,
    val translatedTitle: String?,
    val titleUpdatedAt: Long,
    val customCoverHash: String?,
    val coverSourceChapterRel: String?,
    val coverSourcePageIndex: Long?,
    val customCoverUpdatedAt: Long,
    val customOrder: Long,
    val customOrderUpdatedAt: Long,
    val updatedAt: Long,
) {
    val displayTitle: String
        get() = translatedTitle?.trim()?.takeIf { it.isNotEmpty() } ?: originalTitle

    val folderName: String
        get() = folderRelPath.substringAfterLast('/')
}

class LocalFolderStore(
    private val database: Database,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _folders = MutableStateFlow<List<LocalFolder>>(emptyList())
    val folders: StateFlow<List<LocalFolder>> = _folders.asStateFlow()

    init {
        scope.launch {
            runCatching { refresh() }
            database.local_foldersQueries.watchChanges()
                .subscribeToOne(Dispatchers.IO)
                .collectLatest {
                    runCatching { refresh() }
                }
        }
    }

    suspend fun refresh(): List<LocalFolder> {
        val list = database.local_foldersQueries.getAll().awaitAsList().map(::mapRow)
        _folders.value = list
        return list
    }

    suspend fun getAll(): List<LocalFolder> {
        val list = database.local_foldersQueries.getAll().awaitAsList().map(::mapRow)
        _folders.value = list
        return list
    }

    suspend fun getByMangaId(mangaId: Long): List<LocalFolder> {
        return database.local_foldersQueries.getByMangaId(mangaId).awaitAsList().map(::mapRow)
    }

    suspend fun getByRelPath(folderRelPath: String): LocalFolder? {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return null
        return database.local_foldersQueries.getByRelPath(norm).awaitAsOneOrNull()?.let(::mapRow)
    }

    suspend fun ensureFolder(
        mangaId: Long,
        folderRelPath: String,
        originalTitle: String = folderRelPath.substringAfterLast('/'),
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return
        database.local_foldersQueries.ensureFolder(
            mangaId = mangaId,
            folderRelPath = norm,
            originalTitle = originalTitle.ifBlank { norm.substringAfterLast('/') },
            updatedAt = nowMs,
        )
    }

    suspend fun ensureFoldersForChapters(
        mangaId: Long,
        mangaUrl: String,
        chapterUrls: Collection<String>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val folderRels = LinkedHashSet<String>()
        for (url in chapterUrls) {
            extractFolderRelPath(mangaUrl, url)?.let(folderRels::add)
        }
        if (folderRels.isEmpty()) return
        val existing = getByMangaId(mangaId).associateBy { it.folderRelPath }
        for (rel in folderRels) {
            if (rel !in existing) {
                ensureFolder(
                    mangaId = mangaId,
                    folderRelPath = rel,
                    originalTitle = rel.substringAfterLast('/'),
                    nowMs = nowMs,
                )
            }
        }
        refresh()
    }

    suspend fun setTranslatedTitle(
        mangaId: Long,
        folderRelPath: String,
        translatedTitle: String?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return
        ensureFolder(mangaId, norm, norm.substringAfterLast('/'), nowMs)
        val clean = translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        database.local_foldersQueries.updateTranslatedTitle(
            translatedTitle = clean,
            updatedAt = nowMs,
            folderRelPath = norm,
        )
        refresh()
    }

    suspend fun setCustomCover(
        mangaId: Long,
        folderRelPath: String,
        customCoverHash: String?,
        coverSourceChapterRel: String? = null,
        coverSourcePageIndex: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return
        ensureFolder(mangaId, norm, norm.substringAfterLast('/'), nowMs)
        database.local_foldersQueries.updateCover(
            customCoverHash = customCoverHash?.trim()?.takeIf { it.isNotEmpty() },
            coverSourceChapterRel = coverSourceChapterRel?.let(::normalizeRelPath)?.takeIf { it.isNotEmpty() },
            coverSourcePageIndex = coverSourcePageIndex?.takeIf { it >= 0L },
            updatedAt = nowMs,
            folderRelPath = norm,
        )
        refresh()
    }

    suspend fun resetCustomCover(
        mangaId: Long,
        folderRelPath: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return
        ensureFolder(mangaId, norm, norm.substringAfterLast('/'), nowMs)
        database.local_foldersQueries.resetCover(
            updatedAt = nowMs,
            folderRelPath = norm,
        )
        refresh()
    }

    suspend fun setCustomOrder(
        mangaId: Long,
        folderRelPath: String,
        customOrder: Long,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return
        ensureFolder(mangaId, norm, norm.substringAfterLast('/'), nowMs)
        database.local_foldersQueries.updateCustomOrder(
            customOrder = customOrder,
            updatedAt = nowMs,
            folderRelPath = norm,
        )
        refresh()
    }

    suspend fun upsertFull(folder: LocalFolder) {
        val norm = normalizeRelPath(folder.folderRelPath)
        if (norm.isEmpty()) return
        database.local_foldersQueries.upsertFull(
            mangaId = folder.mangaId,
            folderRelPath = norm,
            originalTitle = folder.originalTitle.ifBlank { norm.substringAfterLast('/') },
            translatedTitle = folder.translatedTitle?.trim()?.takeIf { it.isNotEmpty() },
            titleUpdatedAt = folder.titleUpdatedAt,
            customCoverHash = folder.customCoverHash?.trim()?.takeIf { it.isNotEmpty() },
            coverSourceChapterRel = folder.coverSourceChapterRel?.let(::normalizeRelPath)?.takeIf { it.isNotEmpty() },
            coverSourcePageIndex = folder.coverSourcePageIndex?.takeIf { it >= 0L },
            customCoverUpdatedAt = folder.customCoverUpdatedAt,
            customOrder = folder.customOrder,
            customOrderUpdatedAt = folder.customOrderUpdatedAt,
            updatedAt = folder.updatedAt,
        )
        refresh()
    }

    suspend fun deleteByRelPath(folderRelPath: String) {
        val norm = normalizeRelPath(folderRelPath)
        if (norm.isEmpty()) return
        database.local_foldersQueries.deleteByRelPath(norm)
        refresh()
    }

    private fun mapRow(row: Local_folders): LocalFolder = LocalFolder(
        id = row._id,
        mangaId = row.manga_id,
        folderRelPath = row.folder_rel_path,
        originalTitle = row.original_title,
        translatedTitle = row.translated_title,
        titleUpdatedAt = row.title_updated_at,
        customCoverHash = row.custom_cover_hash,
        coverSourceChapterRel = row.cover_source_chapter_rel,
        coverSourcePageIndex = row.cover_source_page_index,
        customCoverUpdatedAt = row.custom_cover_updated_at,
        customOrder = row.custom_order,
        customOrderUpdatedAt = row.custom_order_updated_at,
        updatedAt = row.updated_at,
    )

    companion object {
        fun normalizeRelPath(raw: String): String {
            return raw.trim().replace('\\', '/').trim('/')
        }

        /**
         * 从本地章节 `chapterUrl` 中提取三层作品子文件夹相对路径（`<作者>/<作品目录>`）；
         * 若章节直属作者目录（2 层，如 `ArtistA/Book.cbz`），返回 `null`。
         */
        fun extractFolderRelPath(mangaUrl: String, chapterUrl: String): String? {
            val normManga = normalizeRelPath(mangaUrl)
            val normChapter = normalizeRelPath(chapterUrl)
            if (normManga.isEmpty() || normChapter.isEmpty()) return null
            val prefix = "$normManga/"
            val remainder = if (normChapter.startsWith(prefix)) {
                normChapter.removePrefix(prefix)
            } else {
                // 兼容仅传相对章节名的场景
                val firstSlash = normChapter.indexOf('/')
                if (firstSlash < 0) return null
                normChapter.substring(firstSlash + 1)
            }
            val slashIdx = remainder.indexOf('/')
            if (slashIdx <= 0) return null
            val folderName = remainder.substring(0, slashIdx).trim()
            if (folderName.isEmpty()) return null
            return "$normManga/$folderName"
        }

        fun extractFolderName(mangaUrl: String, chapterUrl: String): String? {
            return extractFolderRelPath(mangaUrl, chapterUrl)?.substringAfterLast('/')
        }

        /** 用于作者顶层计数与三段公平随机：多话文件夹折叠为 1 个顶层条目。 */
        fun topLevelEntryKey(mangaUrl: String, chapterUrl: String): String {
            val folderRel = extractFolderRelPath(mangaUrl, chapterUrl)
            return if (folderRel != null) "folder:$folderRel" else "chapter:${normalizeRelPath(chapterUrl)}"
        }

        /**
         * 仅凭本地章节 URL（格式 `<作者>/<作品目录>/<分话>`）提取三层子文件夹路径；
         * 两层路径（`<作者>/<单篇>` 或 `<作者>`）返回 `null`。
         */
        fun extractFolderRelPathFromChapterUrl(chapterUrl: String): String? {
            val norm = normalizeRelPath(chapterUrl)
            if (norm.isEmpty()) return null
            val firstSlash = norm.indexOf('/')
            if (firstSlash <= 0) return null
            val secondSlash = norm.indexOf('/', firstSlash + 1)
            if (secondSlash <= firstSlash + 1) return null
            return norm.substring(0, secondSlash)
        }

        /** 仅凭本地章节 URL 生成顶层条目唯一键（多话文件夹折叠为 1 个条目）。 */
        fun topLevelEntryKeyFromChapterUrl(chapterUrl: String): String {
            val folderRel = extractFolderRelPathFromChapterUrl(chapterUrl)
            return if (folderRel != null) "folder:$folderRel" else "chapter:${normalizeRelPath(chapterUrl)}"
        }
    }
}
