package eu.kanade.presentation.mylists

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

enum class WorkbenchViewMode(val prefValue: String) {
    LIST("list"),
    GRID("grid"),
    ;

    companion object {
        fun fromPref(value: String?): WorkbenchViewMode =
            entries.firstOrNull { it.prefValue == value } ?: LIST
    }
}

enum class WorkbenchSortMode(val prefValue: String, val labelRes: StringResource) {
    RECENT("recent", MR.strings.personal_list_sort_recent),
    TITLE("title", MR.strings.personal_list_sort_title),
    BY_MANGA("manga", MR.strings.personal_list_sort_manga),
    ;

    companion object {
        fun fromPref(value: String?): WorkbenchSortMode =
            entries.firstOrNull { it.prefValue == value } ?: RECENT
    }
}

enum class WorkbenchGranularityFilter(val labelRes: StringResource) {
    ALL(MR.strings.personal_list_filter_all),
    WORKS(MR.strings.personal_list_filter_works),
    CHAPTERS(MR.strings.personal_list_filter_chapters),
}

/**
 * 工作台列表与网格共用的标准展示行模型，屏蔽自定义清单 / 好本子 / 已读完的数据差异。
 */
data class WorkbenchEntryUi(
    val key: String,
    val selectionId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterId: Long?,
    val primaryTitle: String,
    val secondaryTitle: String?,
    val rawChapterName: String? = null,
    val chapterTranslatedName: String? = null,
    val note: String,
    val timestamp: Long,
    val coverModel: Any?,
    val isWorkLevel: Boolean,
    val isLocal: Boolean,
    val accentColor: Color? = null,
    val folderRelPath: String? = null,
    val folderBadgeText: String? = null,
    val collapsedChildren: List<WorkbenchEntryUi> = emptyList(),
) {
    /** 折叠合集卡原子对应其下全部命中子话的 selectionId，确保长按/多选一次作用于整组。 */
    val effectiveSelectionIds: Set<Long>
        get() = if (collapsedChildren.isNotEmpty()) {
            collapsedChildren.mapTo(linkedSetOf()) { it.selectionId }
        } else {
            setOf(selectionId)
        }
}

@Composable
fun WorkbenchControlBar(
    showGranularityFilter: Boolean,
    granularityFilter: WorkbenchGranularityFilter,
    allCount: Int,
    worksCount: Int,
    chaptersCount: Int,
    onGranularityChange: (WorkbenchGranularityFilter) -> Unit,
    sortMode: WorkbenchSortMode,
    onSortModeChange: (WorkbenchSortMode) -> Unit,
    viewMode: WorkbenchViewMode,
    onToggleViewMode: () -> Unit,
    onRandomGoodDoujin: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showGranularityFilter) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GranularityFilterPill(
                    label = stringResource(MR.strings.personal_list_filter_all),
                    count = allCount,
                    selected = granularityFilter == WorkbenchGranularityFilter.ALL,
                    onClick = { onGranularityChange(WorkbenchGranularityFilter.ALL) },
                )
                GranularityFilterPill(
                    label = stringResource(MR.strings.personal_list_filter_works),
                    count = worksCount,
                    selected = granularityFilter == WorkbenchGranularityFilter.WORKS,
                    onClick = { onGranularityChange(WorkbenchGranularityFilter.WORKS) },
                )
                GranularityFilterPill(
                    label = stringResource(MR.strings.personal_list_filter_chapters),
                    count = chaptersCount,
                    selected = granularityFilter == WorkbenchGranularityFilter.CHAPTERS,
                    onClick = { onGranularityChange(WorkbenchGranularityFilter.CHAPTERS) },
                )
            }
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }

        if (onRandomGoodDoujin != null) {
            IconButton(
                onClick = onRandomGoodDoujin,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shuffle,
                    contentDescription = stringResource(MR.strings.action_open_random_good_doujin),
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        Box {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { sortMenuExpanded = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Sort,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(sortMode.labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            DropdownMenu(
                expanded = sortMenuExpanded,
                onDismissRequest = { sortMenuExpanded = false },
            ) {
                WorkbenchSortMode.entries.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(option.labelRes),
                                fontWeight = if (option == sortMode) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (option == sortMode) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        },
                        onClick = {
                            sortMenuExpanded = false
                            onSortModeChange(option)
                        },
                    )
                }
            }
        }

        IconButton(
            onClick = onToggleViewMode,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = if (viewMode == WorkbenchViewMode.LIST) {
                    Icons.Outlined.GridView
                } else {
                    Icons.AutoMirrored.Outlined.ViewList
                },
                contentDescription = stringResource(
                    if (viewMode == WorkbenchViewMode.LIST) {
                        MR.strings.personal_list_view_grid
                    } else {
                        MR.strings.personal_list_view_list
                    },
                ),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun GranularityFilterPill(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = if (count > 0) "$label $count" else label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WorkbenchEntriesContent(
    entries: List<WorkbenchEntryUi>,
    viewMode: WorkbenchViewMode,
    groupedByManga: Boolean,
    selectedIds: Set<Long>,
    emptyRes: StringResource,
    contentPadding: PaddingValues,
    onEntryClick: (WorkbenchEntryUi) -> Unit,
    onOpenManga: (Long) -> Unit,
    onToggleSelection: (WorkbenchEntryUi) -> Unit,
    onEditNote: ((WorkbenchEntryUi) -> Unit)? = null,
) {
    if (entries.isEmpty()) {
        MyListEmptyState(stringRes = emptyRes, contentPadding = contentPadding)
        return
    }

    val selectionMode = selectedIds.isNotEmpty()
    val groups = remember(entries, groupedByManga) {
        if (!groupedByManga) {
            null
        } else {
            entries.groupBy { it.mangaId }
                .values
                .map { groupItems ->
                    groupItems.first().mangaId to (groupItems.first().mangaTitle to groupItems)
                }
        }
    }

    if (viewMode == WorkbenchViewMode.LIST) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = 4.dp,
                bottom = contentPadding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            if (groups != null) {
                groups.forEach { (mangaId, pair) ->
                    val (mangaTitle, groupItems) = pair
                    item(key = "header-$mangaId") {
                        WorkbenchMangaGroupHeader(
                            title = mangaTitle,
                            count = groupItems.size,
                            onClick = { onOpenManga(mangaId) },
                        )
                    }
                    items(groupItems, key = { it.key }) { entry ->
                        WorkbenchListRow(
                            entry = entry,
                            selectionMode = selectionMode,
                            selected = entry.effectiveSelectionIds.all { it in selectedIds },
                            showMangaSubtitle = false,
                            onClick = {
                                if (selectionMode) onToggleSelection(entry) else onEntryClick(entry)
                            },
                            onLongClick = { onToggleSelection(entry) },
                            onOpenManga = { onOpenManga(entry.mangaId) },
                            onEditNote = onEditNote?.let { cb -> { cb(entry) } },
                        )
                    }
                }
            } else {
                items(entries, key = { it.key }) { entry ->
                    WorkbenchListRow(
                        entry = entry,
                        selectionMode = selectionMode,
                        selected = entry.effectiveSelectionIds.all { it in selectedIds },
                        showMangaSubtitle = !entry.isWorkLevel,
                        onClick = {
                            if (selectionMode) onToggleSelection(entry) else onEntryClick(entry)
                        },
                        onLongClick = { onToggleSelection(entry) },
                        onOpenManga = { onOpenManga(entry.mangaId) },
                        onEditNote = onEditNote?.let { cb -> { cb(entry) } },
                    )
                }
            }
        }
    } else {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(112.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = 6.dp,
                bottom = contentPadding.calculateBottomPadding() + 16.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (groups != null) {
                groups.forEach { (mangaId, pair) ->
                    val (mangaTitle, groupItems) = pair
                    item(
                        key = "grid-header-$mangaId",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        WorkbenchMangaGroupHeader(
                            title = mangaTitle,
                            count = groupItems.size,
                            onClick = { onOpenManga(mangaId) },
                            horizontalPadding = 2.dp,
                        )
                    }
                    items(groupItems, key = { it.key }) { entry ->
                        WorkbenchGridCard(
                            entry = entry,
                            selectionMode = selectionMode,
                            selected = entry.effectiveSelectionIds.all { it in selectedIds },
                            onClick = {
                                if (selectionMode) onToggleSelection(entry) else onEntryClick(entry)
                            },
                            onLongClick = { onToggleSelection(entry) },
                        )
                    }
                }
            } else {
                items(entries, key = { it.key }) { entry ->
                    WorkbenchGridCard(
                        entry = entry,
                        selectionMode = selectionMode,
                        selected = entry.effectiveSelectionIds.all { it in selectedIds },
                        onClick = {
                            if (selectionMode) onToggleSelection(entry) else onEntryClick(entry)
                        },
                        onLongClick = { onToggleSelection(entry) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkbenchMangaGroupHeader(
    title: String,
    count: Int,
    onClick: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = stringResource(MR.strings.marks_list_open_manga),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkbenchListRow(
    entry: WorkbenchEntryUi,
    selectionMode: Boolean,
    selected: Boolean,
    showMangaSubtitle: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenManga: () -> Unit,
    onEditNote: (() -> Unit)?,
) {
    val rowBg = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            MyListSelectionIndicator(
                selected = selected,
                modifier = Modifier.padding(end = 12.dp),
            )
        }

        Box(modifier = Modifier.width(54.dp)) {
            MyListCover(
                model = entry.coverModel,
                contentDescription = entry.primaryTitle,
                modifier = Modifier.fillMaxWidth(),
                aspectRatio = MY_LIST_COVER_ASPECT_RATIO,
                onClick = if (!selectionMode && !entry.isWorkLevel) onOpenManga else null,
            )
            if (entry.isWorkLevel) {
                Surface(
                    shape = RoundedCornerShape(topStart = 4.dp, bottomEnd = 4.dp),
                    color = (entry.accentColor ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.9f),
                    modifier = Modifier.align(Alignment.TopStart),
                ) {
                    Text(
                        text = stringResource(MR.strings.personal_list_work_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            } else if (!entry.folderBadgeText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(topStart = 4.dp, bottomEnd = 4.dp),
                    color = Color.Black.copy(alpha = 0.78f),
                    modifier = Modifier.align(Alignment.TopStart),
                ) {
                    Text(
                        text = entry.folderBadgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = entry.primaryTitle,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (!entry.secondaryTitle.isNullOrBlank()) {
                Text(
                    text = entry.secondaryTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val timeText = formatListTime(entry.timestamp)
            val metaText = if (showMangaSubtitle) "${entry.mangaTitle} · $timeText" else timeText
            Text(
                text = metaText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (entry.note.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            if (!selectionMode && onEditNote != null) {
                                Modifier.clickable(onClick = onEditNote)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Text(
                        text = entry.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
        }

        if (!selectionMode && !entry.isWorkLevel) {
            IconButton(
                onClick = onOpenManga,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Book,
                    contentDescription = stringResource(MR.strings.marks_list_open_manga),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
    HorizontalDivider(
        modifier = Modifier.padding(start = 84.dp, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkbenchGridCard(
    entry: WorkbenchEntryUi,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .then(
                    if (selected) {
                        Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                    } else {
                        Modifier
                    },
                ),
        ) {
            MyListCover(
                model = entry.coverModel,
                contentDescription = entry.primaryTitle,
                modifier = Modifier.fillMaxWidth(),
                aspectRatio = MY_LIST_COVER_ASPECT_RATIO,
            )
            if (entry.isWorkLevel) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = (entry.accentColor ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.92f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp),
                ) {
                    Text(
                        text = stringResource(MR.strings.personal_list_work_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            } else if (!entry.folderBadgeText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.78f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp),
                ) {
                    Text(
                        text = entry.folderBadgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.65f)),
                ) {
                    MyListSelectionIndicator(
                        selected = selected,
                        tint = Color.White,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = entry.primaryTitle,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        val sub = when {
            entry.note.isNotBlank() -> entry.note
            !entry.isWorkLevel -> entry.mangaTitle
            else -> formatListTime(entry.timestamp)
        }
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp),
        )
    }
}

private class WorkbenchSelectionBarSnapshot(
    var exportEnabled: Boolean = false,
    var onExportClicked: () -> Unit = {},
    var onMoveClicked: (() -> Unit)? = null,
    var onAddToPersonalListClicked: (() -> Unit)? = null,
    var onRemoveClicked: (() -> Unit)? = null,
    var onMarkUnreadClicked: (() -> Unit)? = null,
    var onEditNoteClicked: (() -> Unit)? = null,
    var onDeleteLocalFilesClicked: (() -> Unit)? = null,
)

/**
 * 统一的多选底部操作栏：所有高频动作均有图标 + 明确短标签；
 * 破坏性「删除本地文件」收进「更多」溢出菜单，避免与「移出清单」混淆误触。
 */
@Composable
fun WorkbenchSelectionBottomBar(
    visible: Boolean,
    exportEnabled: Boolean,
    onExportClicked: () -> Unit,
    onMoveClicked: (() -> Unit)? = null,
    onAddToPersonalListClicked: (() -> Unit)? = null,
    onRemoveClicked: (() -> Unit)? = null,
    onMarkUnreadClicked: (() -> Unit)? = null,
    onEditNoteClicked: (() -> Unit)? = null,
    onDeleteLocalFilesClicked: (() -> Unit)? = null,
) {
    var moreExpanded by remember { mutableStateOf(false) }
    // 收起动画期间冻结上次可见时的按钮布局，避免退出多选首帧「更多」等按选中项计算的按钮突然消失并拉宽其余按钮。
    val snapshot = remember { WorkbenchSelectionBarSnapshot() }
    if (visible) {
        snapshot.exportEnabled = exportEnabled
        snapshot.onExportClicked = onExportClicked
        snapshot.onMoveClicked = onMoveClicked
        snapshot.onAddToPersonalListClicked = onAddToPersonalListClicked
        snapshot.onRemoveClicked = onRemoveClicked
        snapshot.onMarkUnreadClicked = onMarkUnreadClicked
        snapshot.onEditNoteClicked = onEditNoteClicked
        snapshot.onDeleteLocalFilesClicked = onDeleteLocalFilesClicked
    } else if (moreExpanded) {
        moreExpanded = false
    }
    val effectiveExportEnabled = if (visible) exportEnabled else snapshot.exportEnabled
    val effectiveExportClick = if (visible) onExportClicked else snapshot.onExportClicked
    val effectiveMoveClick = if (visible) onMoveClicked else snapshot.onMoveClicked
    val effectiveAddToPersonalListClick =
        if (visible) onAddToPersonalListClicked else snapshot.onAddToPersonalListClicked
    val effectiveRemoveClick = if (visible) onRemoveClicked else snapshot.onRemoveClicked
    val effectiveMarkUnreadClick = if (visible) onMarkUnreadClicked else snapshot.onMarkUnreadClicked
    val effectiveEditNoteClick = if (visible) onEditNoteClicked else snapshot.onEditNoteClicked
    val effectiveDeleteLocalFilesClick =
        if (visible) onDeleteLocalFilesClicked else snapshot.onDeleteLocalFilesClicked
    val hasMoreMenu = effectiveEditNoteClick != null || effectiveDeleteLocalFilesClick != null

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(expandFrom = Alignment.Bottom),
        exit = shrinkVertically(shrinkTowards = Alignment.Bottom),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large.copy(bottomEnd = ZeroCornerSize, bottomStart = ZeroCornerSize),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectionBarAction(
                    label = stringResource(MR.strings.export),
                    icon = Icons.Outlined.FileUpload,
                    enabled = effectiveExportEnabled,
                    onClick = { if (visible) effectiveExportClick() },
                )
                if (effectiveMoveClick != null) {
                    SelectionBarAction(
                        label = stringResource(MR.strings.personal_list_move_to),
                        icon = Icons.AutoMirrored.Outlined.DriveFileMove,
                        onClick = { if (visible) effectiveMoveClick() },
                    )
                }
                if (effectiveAddToPersonalListClick != null) {
                    SelectionBarAction(
                        label = stringResource(MR.strings.personal_list_add_to),
                        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                        onClick = { if (visible) effectiveAddToPersonalListClick() },
                    )
                }
                if (effectiveRemoveClick != null) {
                    SelectionBarAction(
                        label = stringResource(MR.strings.marks_list_remove),
                        icon = Icons.Outlined.PlaylistRemove,
                        onClick = { if (visible) effectiveRemoveClick() },
                    )
                }
                if (effectiveMarkUnreadClick != null) {
                    SelectionBarAction(
                        label = stringResource(MR.strings.action_mark_as_unread),
                        icon = Icons.Outlined.RemoveDone,
                        onClick = { if (visible) effectiveMarkUnreadClick() },
                    )
                }
                if (hasMoreMenu) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { if (visible) moreExpanded = true }
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = stringResource(MR.strings.personal_list_more_actions),
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(MR.strings.personal_list_more_actions),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        }
                        DropdownMenu(
                            expanded = moreExpanded,
                            onDismissRequest = { moreExpanded = false },
                        ) {
                            effectiveEditNoteClick?.let { edit ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(MR.strings.personal_list_edit_note)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.EditNote,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        moreExpanded = false
                                        if (visible) edit()
                                    },
                                )
                            }
                            effectiveDeleteLocalFilesClick?.let { deleteLocal ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(MR.strings.action_delete_local_files),
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = {
                                        moreExpanded = false
                                        if (visible) deleteLocal()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.SelectionBarAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
) {
    val effectiveTint = if (enabled) tint else tint.copy(alpha = 0.38f)
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = effectiveTint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = effectiveTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
