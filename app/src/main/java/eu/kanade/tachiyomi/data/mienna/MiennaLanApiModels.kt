package eu.kanade.tachiyomi.data.mienna

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

/**
 * 电脑端 Mienna PC `/api/v1/` 完整结构化 DTO（与 `D:\DATA\Mienna-pc\crates\mienna-core\src\db\queries.rs` 对齐）。
 */

@Serializable
data class MiennaFilterCountsDto(
    val all: Long = 0,
    val remaining: Long = 0,
    @SerialName("in_progress") val inProgress: Long = 0,
    val finished: Long = 0,
    @SerialName("good_doujin") val goodDoujin: Long = 0,
    val flagged: Long = 0,
    val favorite: Long = 0,
)

@Serializable
data class MiennaWorkSummaryDto(
    val id: Long,
    @SerialName("sync_uid") val syncUid: String = "",
    @SerialName("root_id") val rootId: Long = 0,
    @SerialName("rel_path") val relPath: String = "",
    @SerialName("is_single_chapter") val isSingleChapter: Boolean = false,
    @SerialName("original_title") val originalTitle: String = "",
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("display_title") val displayTitle: String,
    val artist: String? = null,
    val circle: String? = null,
    val rating: Double? = null,
    val favorite: Boolean = false,
    @SerialName("reading_mode") val readingMode: String = "rtl",
    @SerialName("spread_offset") val spreadOffset: Long = 0,
    @SerialName("chapter_sort_mode") val chapterSortMode: String = "name",
    @SerialName("chapter_sort_dir") val chapterSortDir: String = "asc",
    @SerialName("chapter_display_mode") val chapterDisplayMode: String = "original",
    @SerialName("chapter_count") val chapterCount: Long = 0,
    @SerialName("read_chapter_count") val readChapterCount: Long = 0,
    @SerialName("unread_count") val unreadCount: Long = 0,
    @SerialName("good_doujin_count") val goodDoujinCount: Long = 0,
    @SerialName("flagged_count") val flaggedCount: Long = 0,
    @SerialName("read_status") val readStatus: String = "remaining",
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("last_opened_at") val lastOpenedAt: Long? = null,
    @SerialName("finished_at") val finishedAt: Long? = null,
    @SerialName("good_doujin_at") val goodDoujinAt: Long? = null,
    @SerialName("flagged_at") val flaggedAt: Long? = null,
    @SerialName("first_chapter_id") val firstChapterId: Long = 0,
    @SerialName("resume_chapter_id") val resumeChapterId: Long = 0,
    @SerialName("cover_version") val coverVersion: Long = 0,
    @SerialName("date_added") val dateAdded: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("matched_chapter_title") val matchedChapterTitle: String? = null,
)

@Serializable
data class MiennaWorksListDto(
    val items: List<MiennaWorkSummaryDto> = emptyList(),
    val total: Long = 0,
    val counts: MiennaFilterCountsDto = MiennaFilterCountsDto(),
    @SerialName("latest_opened_work_id") val latestOpenedWorkId: Long? = null,
)

@Serializable
data class MiennaTagDto(
    val id: Long = 0,
    val namespace: String = "",
    val name: String = "",
    @SerialName("work_count") val workCount: Long = 0,
) {
    /** 展示给用户的干净标签名：去掉原始命名空间前缀（如 `genre:456` -> `456`）。 */
    fun displayName(): String = name.trim().ifEmpty { namespace.trim() }
}

@Serializable
data class MiennaChapterPersonalListBadgeDto(
    val id: Long,
    val name: String,
    @SerialName("color_key") val colorKey: String = "amber",
    @SerialName("icon_key") val iconKey: String = "flag",
)

@Serializable
data class MiennaChapterDto(
    val id: Long,
    @SerialName("sync_uid") val syncUid: String = "",
    @SerialName("work_id") val workId: Long = 0,
    @SerialName("work_title") val workTitle: String = "",
    @SerialName("rel_path") val relPath: String = "",
    @SerialName("folder_id") val folderId: Long? = null,
    @SerialName("folder_rel_path") val folderRelPath: String? = null,
    @SerialName("folder_display_title") val folderDisplayTitle: String? = null,
    @SerialName("source_type") val sourceType: String = "zip",
    @SerialName("original_title") val originalTitle: String = "",
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("display_title") val displayTitle: String,
    @SerialName("page_count") val pageCount: Long = 0,
    @SerialName("read_page") val readPage: Long = 0,
    @SerialName("is_read") val isRead: Boolean = false,
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("marked_read_at") val markedReadAt: Long? = null,
    @SerialName("last_opened_at") val lastOpenedAt: Long? = null,
    @SerialName("is_good_doujin") val isGoodDoujin: Boolean = false,
    @SerialName("good_doujin_at") val goodDoujinAt: Long? = null,
    @SerialName("is_flagged") val isFlagged: Boolean = false,
    @SerialName("flagged_at") val flaggedAt: Long? = null,
    @SerialName("file_size") val fileSize: Long = 0,
    @SerialName("file_mtime") val fileMtime: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("cover_version") val coverVersion: Long = 0,
    @SerialName("custom_order") val customOrder: Long = 0,
    @SerialName("personal_lists") val personalLists: List<MiennaChapterPersonalListBadgeDto> = emptyList(),
)

@Serializable
data class MiennaChapterFolderDto(
    val id: Long,
    @SerialName("sync_uid") val syncUid: String = "",
    @SerialName("work_id") val workId: Long = 0,
    @SerialName("rel_path") val relPath: String = "",
    @SerialName("original_title") val originalTitle: String = "",
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("display_title") val displayTitle: String,
    @SerialName("episode_count") val episodeCount: Long = 0,
    @SerialName("read_episode_count") val readEpisodeCount: Long = 0,
    @SerialName("unread_episode_count") val unreadEpisodeCount: Long = 0,
    @SerialName("in_progress_episode_count") val inProgressEpisodeCount: Long = 0,
    @SerialName("good_doujin_count") val goodDoujinCount: Long = 0,
    @SerialName("flagged_count") val flaggedCount: Long = 0,
    @SerialName("latest_file_mtime") val latestFileMtime: Long = 0,
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("last_opened_at") val lastOpenedAt: Long? = null,
    @SerialName("cover_version") val coverVersion: Long = 0,
    @SerialName("custom_order") val customOrder: Long = 0,
    @SerialName("first_chapter_id") val firstChapterId: Long = 0,
    @SerialName("resume_chapter_id") val resumeChapterId: Long = 0,
    @SerialName("personal_lists") val personalLists: List<MiennaChapterPersonalListBadgeDto> = emptyList(),
)

@Serializable
data class MiennaWorkDetailDto(
    val work: MiennaWorkSummaryDto,
    @SerialName("root_path") val rootPath: String = "",
    val chapters: List<MiennaChapterDto> = emptyList(),
    val folders: List<MiennaChapterFolderDto> = emptyList(),
    val tags: List<MiennaTagDto> = emptyList(),
    @SerialName("collection_ids") val collectionIds: List<Long> = emptyList(),
    @SerialName("work_personal_lists") val workPersonalLists: List<MiennaChapterPersonalListBadgeDto> = emptyList(),
)

@Serializable
data class MiennaPersonalListSummaryDto(
    val id: Long,
    @SerialName("sync_uid") val syncUid: String = "",
    val slug: String? = null,
    val name: String,
    @SerialName("color_key") val colorKey: String = "amber",
    @SerialName("icon_key") val iconKey: String = "flag",
    @SerialName("sort_order") val sortOrder: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("item_count") val itemCount: Long = 0,
    @SerialName("work_count") val workCount: Long? = null,
)

@Serializable
data class MiennaPageItemDto(
    val index: Int,
    @SerialName("entry_name") val entryName: String = "",
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
data class MiennaChapterPagesDto(
    val chapter: MiennaChapterDto,
    val pages: List<MiennaPageItemDto> = emptyList(),
)

@Serializable
data class MiennaRandomPickRequestDto(
    val pool: String = "filtered",
    val q: String? = null,
    val status: String = "all",
    @SerialName("mark_mode") val markMode: String = "none",
    @SerialName("favorite_only") val favoriteOnly: Boolean = false,
    @SerialName("personal_list_id") val personalListId: Long? = null,
    @SerialName("exclude_work_id") val excludeWorkId: Long? = null,
)

@Serializable
data class MiennaRandomPickResponseDto(
    val pool: String = "filtered",
    @SerialName("work_id") val workId: Long,
    @SerialName("chapter_id") val chapterId: Long = 0,
    @SerialName("work_title") val workTitle: String = "",
    @SerialName("chapter_title") val chapterTitle: String = "",
    @SerialName("candidate_works") val candidateWorks: Int = 0,
)

@Serializable
data class MiennaBatchChaptersRequestDto(
    @SerialName("chapter_ids") val chapterIds: List<Long>,
    val action: String,
    @SerialName("is_read") val isRead: Boolean? = null,
    val active: Boolean? = null,
    @SerialName("list_ids") val listIds: List<Long> = emptyList(),
)

@Serializable
data class MiennaToggleActiveRequestDto(
    val active: Boolean,
)

@Serializable
data class MiennaSetReadStateRequestDto(
    @SerialName("is_read") val isRead: Boolean,
)

@Serializable
data class MiennaSetPersonalListsRequestDto(
    @SerialName("list_ids") val listIds: List<Long>,
)

@Serializable
data class MiennaWorkPatchRequestDto(
    val favorite: Boolean? = null,
    @SerialName("chapter_sort_mode") val chapterSortMode: String? = null,
    @SerialName("chapter_sort_dir") val chapterSortDir: String? = null,
    @SerialName("chapter_display_mode") val chapterDisplayMode: String? = null,
)

/**
 * 统一的电脑书库筛选与排序查询参数（直接映射至电脑端 `GET /api/v1/works`）。
 */
data class MiennaWorksQueryParams(
    val query: String = "",
    val status: String = "all",
    val markMode: String = "none",
    val personalListId: Long? = null,
    val favoriteOnly: Boolean = false,
    val sort: String = "updated",
    val sortDir: String = "desc",
)

/**
 * 进程内轻量缓存：保存最近拉取的电脑书库作品摘要（供网格角标、日期排序、筛选总数瞬时展示）
 * 以及远程篇目/文件夹的封面版本号与目录映射。
 */
object MiennaRemoteCatalogCache {
    private val workSummaryByUrl = ConcurrentHashMap<String, MiennaWorkSummaryDto>()
    private val workDetailById = ConcurrentHashMap<Long, MiennaWorkDetailDto>()

    fun recordWork(work: MiennaWorkSummaryDto) {
        workSummaryByUrl["/api/v1/works/${work.id}"] = work
        MiennaIdentityCache.recordWork(work.id, work.syncUid, work.relPath)
    }

    fun recordWorks(works: List<MiennaWorkSummaryDto>) {
        for (work in works) {
            recordWork(work)
        }
    }

    fun getWorkByUrl(url: String): MiennaWorkSummaryDto? = workSummaryByUrl[url]

    fun snapshotWorksByUrl(): Map<String, MiennaWorkSummaryDto> = HashMap(workSummaryByUrl)

    fun recordWorkDetail(detail: MiennaWorkDetailDto) {
        recordWork(detail.work)
        workDetailById[detail.work.id] = detail
        for (ch in detail.chapters) {
            MiennaIdentityCache.recordChapter(ch.id, ch.syncUid, ch.relPath)
        }
    }

    fun getWorkDetail(workId: Long): MiennaWorkDetailDto? = workDetailById[workId]

    fun clear() {
        workSummaryByUrl.clear()
        workDetailById.clear()
    }
}

/** 电脑书库章节 memo 字段常量（与 MiennaSyncMapper 的 sync_uid / rel_path 共存）。 */
object MiennaChapterMemoKeys {
    const val COVER_VERSION = "mienna_cover_v"
    const val FOLDER_ID = "mienna_folder_id"
    const val FOLDER_REL = "mienna_folder_rel"
    const val FOLDER_TITLE = "mienna_folder_title"
    const val SOURCE_TYPE = "mienna_source_type"
}
