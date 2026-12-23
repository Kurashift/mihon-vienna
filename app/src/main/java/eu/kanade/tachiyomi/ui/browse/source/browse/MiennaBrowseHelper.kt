package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.paging.PagingSource
import androidx.paging.PagingState
import eu.kanade.tachiyomi.data.mienna.MiennaLanApiClient
import eu.kanade.tachiyomi.data.mienna.MiennaRandomPickRequestDto
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.data.mienna.MiennaWorkSummaryDto
import eu.kanade.tachiyomi.data.mienna.MiennaWorksListDto
import eu.kanade.tachiyomi.data.mienna.MiennaWorksQueryParams
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.MarkFilter
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.ReadingFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaProgress
import tachiyomi.source.local.LocalSource
import eu.kanade.tachiyomi.source.model.Filter as SourceModelFilter

/**
 * 将「藏库同款」顶部控制栏的筛选/排序状态无损映射为电脑端 Mienna PC `/api/v1/works` 查询参数。
 */
object MiennaBrowseMapper {

    fun toApiStatus(filter: ReadingFilter): String = when (filter) {
        ReadingFilter.ALL -> "all"
        ReadingFilter.UNREAD -> "remaining"
        ReadingFilter.IN_PROGRESS -> "in_progress"
        ReadingFilter.FINISHED -> "finished"
    }

    fun toApiSortAndDir(
        sort: SourceModelFilter.Sort.Selection?,
        dateAxis: LocalDateAxis,
        dateDirections: Map<LocalDateAxis, Boolean>,
    ): Pair<String, String> {
        val index = sort?.index ?: LocalSource.ORDER_BY_DATE
        return when (index) {
            LocalSource.ORDER_BY_TITLE -> {
                val asc = sort?.ascending ?: true
                "title" to if (asc) "asc" else "desc"
            }
            LocalSource.ORDER_BY_CHAPTER_COUNT -> {
                val asc = sort?.ascending ?: false
                "chapters" to if (asc) "asc" else "desc"
            }
            else -> {
                val asc = dateDirections[dateAxis] ?: false
                val apiSort = when (dateAxis) {
                    LocalDateAxis.Imported -> "updated"
                    LocalDateAxis.Opened -> "last_opened"
                    LocalDateAxis.Finished -> "finished_at"
                    LocalDateAxis.Flagged -> "flagged_at"
                    LocalDateAxis.GoodDoujin -> "good_doujin_at"
                }
                apiSort to if (asc) "asc" else "desc"
            }
        }
    }

    fun toWorksQuery(
        searchQuery: String?,
        readingFilter: ReadingFilter,
        markFilter: MarkFilter,
        sort: SourceModelFilter.Sort.Selection?,
        dateAxis: LocalDateAxis,
        dateDirections: Map<LocalDateAxis, Boolean>,
    ): MiennaWorksQueryParams {
        val (apiSort, apiDir) = toApiSortAndDir(sort, dateAxis, dateDirections)
        val markMode = when (markFilter) {
            MarkFilter.GOOD_DOUJIN -> "good_doujin"
            else -> "none"
        }
        val personalListId = (markFilter as? MarkFilter.PERSONAL_LIST)?.listId
        // 电脑书库复用藏库控制栏第三个位置图标：在电脑端对应「仅显示电脑收藏」
        val favoriteOnly = markFilter == MarkFilter.NOT_IN_LIBRARY
        return MiennaWorksQueryParams(
            query = searchQuery.orEmpty().trim(),
            status = toApiStatus(readingFilter),
            markMode = markMode,
            personalListId = personalListId,
            favoriteOnly = favoriteOnly,
            sort = apiSort,
            sortDir = apiDir,
        )
    }

    fun toRandomPickRequest(
        pool: String,
        worksQuery: MiennaWorksQueryParams,
        excludeWorkId: Long? = null,
    ): MiennaRandomPickRequestDto = MiennaRandomPickRequestDto(
        pool = pool,
        q = worksQuery.query.takeIf { it.isNotBlank() },
        status = worksQuery.status,
        markMode = worksQuery.markMode,
        favoriteOnly = worksQuery.favoriteOnly,
        personalListId = worksQuery.personalListId,
        excludeWorkId = excludeWorkId,
    )

    fun workSummaryToMangaProgress(work: MiennaWorkSummaryDto): MangaProgress {
        val total = work.chapterCount.coerceAtLeast(0L)
        val read = work.readChapterCount.coerceIn(0L, total)
        return MangaProgress(
            totalChapters = total,
            readCount = read,
            finishedCount = read,
            lastRead = work.lastReadAt ?: 0L,
            finishedAt = work.finishedAt ?: 0L,
            lastOpenedAt = work.lastOpenedAt ?: (work.lastReadAt ?: 0L),
        )
    }
}

/**
 * 电脑书库（Mienna PC）单一数据源分页器：
 * 直接请求 `GET /api/v1/works`（服务端完成筛选、排序与总数统计），落库轻量行并即时回传进度与总数。
 */
internal class MiennaWorksPagingSource(
    private val apiClient: MiennaLanApiClient,
    private val miennaSource: MiennaLanSource,
    private val networkToLocalManga: NetworkToLocalManga,
    private val query: MiennaWorksQueryParams,
    private val onPageLoaded: (MiennaWorksListDto, List<Manga>) -> Unit,
) : PagingSource<Int, Manga>() {

    override fun getRefreshKey(state: PagingState<Int, Manga>): Int? {
        return state.anchorPosition?.let { anchor ->
            val page = state.closestPageToPosition(anchor)
            page?.prevKey?.plus(1) ?: page?.nextKey?.minus(1)
        }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Manga> {
        val page = params.key ?: 1
        val limit = params.loadSize.coerceIn(20, MiennaLanSource.PAGE_SIZE)
        val offset = (page - 1) * MiennaLanSource.PAGE_SIZE
        return try {
            val response = withContext(Dispatchers.IO) {
                apiClient.fetchWorks(query = query, limit = limit, offset = offset)
            }
            val domainMangas = response.items.map { work ->
                val memo = MiennaSyncMapper.withMiennaIdentity(
                    JsonObject(emptyMap()),
                    work.syncUid,
                    work.relPath,
                ) ?: JsonObject(emptyMap())
                Manga.create().copy(
                    source = MiennaLanSource.ID,
                    url = "/api/v1/works/${work.id}",
                    title = work.displayTitle,
                    author = work.circle ?: work.artist,
                    artist = work.artist,
                    thumbnailUrl = miennaSource.buildWorkCoverUrl(work.id, work.coverVersion),
                    status = SManga.UNKNOWN.toLong(),
                    dateAdded = work.dateAdded.takeIf { it > 0L } ?: work.updatedAt,
                    memo = memo,
                )
            }
            val resolved = withContext(Dispatchers.IO) {
                networkToLocalManga(domainMangas)
            }
            onPageLoaded(response, resolved)
            val loadedSoFar = offset + response.items.size
            val hasNext = response.items.isNotEmpty() && loadedSoFar < response.total
            LoadResult.Page(
                data = resolved,
                prevKey = if (page > 1) page - 1 else null,
                nextKey = if (hasNext) page + 1 else null,
            )
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }
}
