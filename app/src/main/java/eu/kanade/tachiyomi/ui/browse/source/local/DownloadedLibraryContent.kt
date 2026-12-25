package eu.kanade.tachiyomi.ui.browse.source.local

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import eu.kanade.presentation.util.ReturnAnchorTracker
import eu.kanade.presentation.util.ensureReturnItemVisible
import eu.kanade.presentation.util.returnAnchorPulse
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.ADAPTIVE_MIN_CELL_WIDTH
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.ConfirmDialog
import eu.kanade.presentation.components.GRID_CONTENT_PADDING
import eu.kanade.presentation.components.PinchColumns
import eu.kanade.presentation.components.RadioMenuItem
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.SelectionToolbar
import eu.kanade.presentation.library.components.CommonMangaItemDefaults
import eu.kanade.presentation.library.components.DownloadsBadge
import eu.kanade.presentation.library.components.MangaComfortableGridItem
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.presentation.library.components.MangaListItem
import eu.kanade.tachiyomi.ui.browse.OnlineSourceCenterScreen
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen

data class LocalVaultModeController(
    val mode: LocalVaultMode,
    val miennaAvailable: Boolean,
    val downloadedCount: Int,
    val onSelectMode: (LocalVaultMode) -> Unit,
)

/**
 * 由 [LocalSourceTab] 提供的顶栏「藏库 / Mienna / 已下载」轻切换上下文，避免改变 Voyager Screen 序列化参数。
 */
val LocalVaultModeState = staticCompositionLocalOf<LocalVaultModeController?> { null }

/**
 * 极克制的「藏库 / Mienna / 已下载」标题切换器：
 * 保持原生标题字号与留白，仅在标题右侧附一枚柔和的小箭头，点击展开轻菜单原地切换，无胶囊或突兀色块。
 */
@Composable
fun LocalVaultTitleSwitcher(
    controller: LocalVaultModeController,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val titleText = when (controller.mode) {
        LocalVaultMode.LOCAL -> stringResource(MR.strings.label_local_library)
        LocalVaultMode.MIENNA -> "Mienna"
        LocalVaultMode.DOWNLOADED -> stringResource(MR.strings.label_downloaded)
    }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { expanded = true },
                )
                .padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = titleText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.Outlined.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.size(20.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.label_local_library)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                modifier = if (controller.mode == LocalVaultMode.LOCAL) {
                    Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
                } else {
                    Modifier
                },
                onClick = {
                    expanded = false
                    controller.onSelectMode(LocalVaultMode.LOCAL)
                },
            )
            if (controller.miennaAvailable) {
                DropdownMenuItem(
                    text = { Text("Mienna") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Computer,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    modifier = if (controller.mode == LocalVaultMode.MIENNA) {
                        Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
                    } else {
                        Modifier
                    },
                    onClick = {
                        expanded = false
                        controller.onSelectMode(LocalVaultMode.MIENNA)
                    },
                )
            }
            val downloadedLabel = if (controller.downloadedCount > 0) {
                "${stringResource(MR.strings.label_downloaded)} (${controller.downloadedCount})"
            } else {
                stringResource(MR.strings.label_downloaded)
            }
            DropdownMenuItem(
                text = { Text(downloadedLabel) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                modifier = if (controller.mode == LocalVaultMode.DOWNLOADED) {
                    Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
                } else {
                    Modifier
                },
                onClick = {
                    expanded = false
                    controller.onSelectMode(LocalVaultMode.DOWNLOADED)
                },
            )
        }
    }
}

@Composable
fun DownloadedLibraryContent(
    viewModel: DownloadedLibraryViewModel,
    controller: LocalVaultModeController,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigator = LocalNavigator.currentOrThrow
    val visibleItems = remember(state.allItems, state.selectedSourceId, state.searchQuery, state.sortMode) {
        state.visibleItems
    }
    val selectionMode = state.selection.isNotEmpty()

    BackHandler(enabled = state.searchQuery != null) {
        viewModel.setSearchQuery(null)
    }
    BackHandler(enabled = state.searchQuery == null && selectionMode) {
        viewModel.clearSelection()
    }

    if (state.showConfirmDelete) {
        ConfirmDialog(
            title = "清除已下载缓存",
            text = "将删除所选 ${state.selection.size} 部作品的在线下载缓存文件，不影响阅读进度与书架收藏。",
            confirmText = stringResource(MR.strings.action_delete),
            onConfirm = viewModel::confirmDeleteSelectedDownloads,
            onDismiss = viewModel::dismissDeleteDialog,
        )
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
                if (selectionMode) {
                    SelectionToolbar(
                        selectedCount = state.selection.size,
                        onClickUnselectAll = viewModel::clearSelection,
                        onClickSelectAll = viewModel::selectAllVisible,
                        onClickInvertSelection = viewModel::invertSelection,
                    )
                } else {
                    SearchToolbar(
                        titleContent = { LocalVaultTitleSwitcher(controller = controller) },
                        searchQuery = state.searchQuery,
                        onChangeSearchQuery = viewModel::setSearchQuery,
                        onSearch = viewModel::setSearchQuery,
                        onClickCloseSearch = { viewModel.setSearchQuery(null) },
                        actions = {
                            AppBarActions(
                                actions = listOf(
                                    AppBar.Action(
                                        title = stringResource(MR.strings.browse),
                                        icon = Icons.Outlined.Explore,
                                        onClick = { navigator.push(OnlineSourceCenterScreen) },
                                    ),
                                    AppBar.MenuAction(
                                        title = stringResource(MR.strings.action_display_mode),
                                        icon = if (viewModel.displayMode == LibraryDisplayMode.List) {
                                            Icons.AutoMirrored.Filled.ViewList
                                        } else {
                                            Icons.Filled.ViewModule
                                        },
                                        content = { dismiss ->
                                            RadioMenuItem(
                                                text = { Text(stringResource(MR.strings.action_display_grid)) },
                                                isChecked = viewModel.displayMode == LibraryDisplayMode.CompactGrid,
                                            ) {
                                                dismiss()
                                                viewModel.displayMode = LibraryDisplayMode.CompactGrid
                                            }
                                            RadioMenuItem(
                                                text = {
                                                    Text(stringResource(MR.strings.action_display_comfortable_grid))
                                                },
                                                isChecked = viewModel.displayMode == LibraryDisplayMode.ComfortableGrid,
                                            ) {
                                                dismiss()
                                                viewModel.displayMode = LibraryDisplayMode.ComfortableGrid
                                            }
                                            RadioMenuItem(
                                                text = { Text(stringResource(MR.strings.action_display_list)) },
                                                isChecked = viewModel.displayMode == LibraryDisplayMode.List,
                                            ) {
                                                dismiss()
                                                viewModel.displayMode = LibraryDisplayMode.List
                                            }
                                        },
                                    ),
                                    AppBar.MenuAction(
                                        title = stringResource(MR.strings.label_more),
                                        icon = Icons.Outlined.MoreVert,
                                        content = { dismiss ->
                                            DropdownMenuItem(
                                                text = { Text(stringResource(MR.strings.label_download_queue)) },
                                                onClick = {
                                                    dismiss()
                                                    navigator.push(DownloadQueueScreen)
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(MR.strings.action_webview_refresh)) },
                                                onClick = {
                                                    dismiss()
                                                    viewModel.refreshCache()
                                                },
                                            )
                                        },
                                    ),
                                ),
                            )
                        },
                    )
                }

                DownloadedControlBar(
                    sources = state.sources,
                    selectedSourceId = state.selectedSourceId,
                    sortMode = state.sortMode,
                    totalCount = visibleItems.size,
                    onSelectSource = viewModel::selectSource,
                    onSelectSortMode = viewModel::setSortMode,
                )
                HorizontalDivider()
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = selectionMode,
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                    tonalElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .clickable(onClick = viewModel::requestDeleteSelected)
                            .padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "清除已下载缓存 (${state.selection.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
    ) { contentPadding ->
        when {
            state.isLoading -> {
                LoadingScreen(Modifier.padding(contentPadding))
            }
            visibleItems.isEmpty() -> {
                EmptyScreen(
                    modifier = Modifier.padding(contentPadding),
                    message = if (state.allItems.isEmpty()) {
                        "暂无在线已下载漫画"
                    } else {
                        stringResource(MR.strings.no_results_found)
                    },
                    actions = if (state.allItems.isEmpty()) {
                        listOf(
                            EmptyScreenAction(
                                stringRes = MR.strings.label_download_queue,
                                icon = Icons.Outlined.Download,
                                onClick = { navigator.push(DownloadQueueScreen) },
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
            }
            else -> {
                val orientation = LocalConfiguration.current.orientation
                val columnsState = remember(orientation) { viewModel.columnsPreference(orientation) }
                val layoutDirection = LocalLayoutDirection.current
                PinchColumns(
                    rawColumns = columnsState.value,
                    onColumnsCommit = { columnsState.value = it },
                    enabled = viewModel.displayMode != LibraryDisplayMode.List,
                    horizontalContentInset = contentPadding.calculateStartPadding(layoutDirection) +
                        contentPadding.calculateEndPadding(layoutDirection) +
                        GRID_CONTENT_PADDING * 2,
                    horizontalSpacing = CommonMangaItemDefaults.GridHorizontalSpacer,
                ) { effectiveColumns ->
                    val cells = if (effectiveColumns == 0) {
                        GridCells.Adaptive(ADAPTIVE_MIN_CELL_WIDTH)
                    } else {
                        GridCells.Fixed(effectiveColumns)
                    }
                    val onItemClick: (DownloadedMangaItem) -> Unit = { item ->
                        if (selectionMode) {
                            viewModel.toggleSelection(item.manga.id)
                        } else {
                            navigator.push(MangaScreen(item.manga.id, fromSource = true))
                        }
                    }
                    val onItemLongClick: (DownloadedMangaItem) -> Unit = { item ->
                        viewModel.toggleSelection(item.manga.id)
                    }

                    val listState = rememberLazyListState()
                    val gridState = rememberLazyGridState()
                    val returnAnchorEvent by ReturnAnchorTracker.latestEvent.collectAsState()
                    var returnPulseMangaId by remember { mutableStateOf<Long?>(null) }
                    var returnPulseToken by remember { mutableLongStateOf(0L) }
                    LaunchedEffect(returnAnchorEvent?.token, visibleItems.size, viewModel.displayMode) {
                        val event = returnAnchorEvent ?: return@LaunchedEffect
                        if (!ReturnAnchorTracker.isFreshUnconsumed(event)) return@LaunchedEffect
                        val index = visibleItems.indexOfFirst { it.manga.id == event.mangaId }
                        if (index < 0) return@LaunchedEffect
                        ReturnAnchorTracker.consume(event.token)
                        if (viewModel.displayMode == LibraryDisplayMode.List) {
                            listState.ensureReturnItemVisible(index)
                        } else {
                            gridState.ensureReturnItemVisible(index)
                        }
                        returnPulseMangaId = event.mangaId
                        returnPulseToken = event.token
                        delay(1120L)
                        if (returnPulseToken == event.token) {
                            returnPulseMangaId = null
                        }
                    }

                    when (viewModel.displayMode) {
                        LibraryDisplayMode.List -> {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = contentPadding,
                            ) {
                                items(visibleItems, key = { it.manga.id }) { item ->
                                    Box(
                                        modifier = Modifier.returnAnchorPulse(
                                            active = item.manga.id == returnPulseMangaId,
                                            token = returnPulseToken,
                                            cornerRadius = 6.dp,
                                        ),
                                    ) {
                                        MangaListItem(
                                            coverData = item.manga.asMangaCover(),
                                            title = item.manga.title,
                                            subtitle = item.sourceName,
                                            isSelected = item.manga.id in state.selection,
                                            badge = { DownloadsBadge(count = item.downloadedCount) },
                                            onClick = { onItemClick(item) },
                                            onLongClick = { onItemLongClick(item) },
                                        )
                                    }
                                }
                            }
                        }
                        LibraryDisplayMode.ComfortableGrid -> {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = cells,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = contentPadding.calculateStartPadding(
                                        layoutDirection,
                                    ) + GRID_CONTENT_PADDING,
                                    top = contentPadding.calculateTopPadding() + GRID_CONTENT_PADDING,
                                    end = contentPadding.calculateEndPadding(layoutDirection) + GRID_CONTENT_PADDING,
                                    bottom = contentPadding.calculateBottomPadding() + GRID_CONTENT_PADDING,
                                ),
                                verticalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridVerticalSpacer),
                                horizontalArrangement = Arrangement.spacedBy(
                                    CommonMangaItemDefaults.GridHorizontalSpacer,
                                ),
                            ) {
                                items(visibleItems, key = { it.manga.id }) { item ->
                                    Box(
                                        modifier = Modifier.returnAnchorPulse(
                                            active = item.manga.id == returnPulseMangaId,
                                            token = returnPulseToken,
                                            cornerRadius = 8.dp,
                                        ),
                                    ) {
                                        MangaComfortableGridItem(
                                            coverData = item.manga.asMangaCover(),
                                            title = item.manga.title,
                                            isSelected = item.manga.id in state.selection,
                                            coverBadgeStart = { DownloadsBadge(count = item.downloadedCount) },
                                            onClick = { onItemClick(item) },
                                            onLongClick = { onItemLongClick(item) },
                                        )
                                    }
                                }
                            }
                        }
                        LibraryDisplayMode.CompactGrid, LibraryDisplayMode.CoverOnlyGrid -> {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = cells,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = contentPadding.calculateStartPadding(
                                        layoutDirection,
                                    ) + GRID_CONTENT_PADDING,
                                    top = contentPadding.calculateTopPadding() + GRID_CONTENT_PADDING,
                                    end = contentPadding.calculateEndPadding(layoutDirection) + GRID_CONTENT_PADDING,
                                    bottom = contentPadding.calculateBottomPadding() + GRID_CONTENT_PADDING,
                                ),
                                verticalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridVerticalSpacer),
                                horizontalArrangement = Arrangement.spacedBy(
                                    CommonMangaItemDefaults.GridHorizontalSpacer,
                                ),
                            ) {
                                items(visibleItems, key = { it.manga.id }) { item ->
                                    Box(
                                        modifier = Modifier.returnAnchorPulse(
                                            active = item.manga.id == returnPulseMangaId,
                                            token = returnPulseToken,
                                            cornerRadius = 8.dp,
                                        ),
                                    ) {
                                        MangaCompactGridItem(
                                            coverData = item.manga.asMangaCover(),
                                            title = item.manga.title,
                                            isSelected = item.manga.id in state.selection,
                                            coverBadgeStart = { DownloadsBadge(count = item.downloadedCount) },
                                            onClick = { onItemClick(item) },
                                            onLongClick = { onItemLongClick(item) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadedControlBar(
    sources: List<DownloadedSourceOption>,
    selectedSourceId: Long?,
    sortMode: DownloadedSortMode,
    totalCount: Int,
    onSelectSource: (Long?) -> Unit,
    onSelectSortMode: (DownloadedSortMode) -> Unit,
) {
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val selectedSourceName = remember(sources, selectedSourceId) {
        selectedSourceId?.let { id -> sources.firstOrNull { it.sourceId == id }?.name } ?: "全部图源"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (sources.size > 1) {
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                        Box {
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { sourceMenuExpanded = true },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .height(36.dp)
                                        .padding(horizontal = 10.dp),
                                ) {
                                    Text(
                                        text = selectedSourceName,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = sourceMenuExpanded,
                                onDismissRequest = { sourceMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("全部图源") },
                                    onClick = {
                                        sourceMenuExpanded = false
                                        onSelectSource(null)
                                    },
                                )
                                sources.forEach { src ->
                                    DropdownMenuItem(
                                        text = { Text("${src.name} (${src.count})") },
                                        onClick = {
                                            sourceMenuExpanded = false
                                            onSelectSource(src.sourceId)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Box {
                        Surface(
                            shape = RoundedCornerShape(7.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { sortMenuExpanded = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .height(36.dp)
                                    .padding(horizontal = 10.dp),
                            ) {
                                Icon(
                                    imageVector = when (sortMode) {
                                        DownloadedSortMode.CHAPTER_COUNT_DESC -> Icons.Outlined.FormatListNumbered
                                        DownloadedSortMode.TITLE_ASC -> Icons.Outlined.SortByAlpha
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = when (sortMode) {
                                        DownloadedSortMode.CHAPTER_COUNT_DESC -> "已下篇数"
                                        DownloadedSortMode.TITLE_ASC -> "标题"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("按已下篇数") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.FormatListNumbered, contentDescription = null)
                                },
                                onClick = {
                                    sortMenuExpanded = false
                                    onSelectSortMode(DownloadedSortMode.CHAPTER_COUNT_DESC)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("按标题") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.SortByAlpha, contentDescription = null)
                                },
                                onClick = {
                                    sortMenuExpanded = false
                                    onSelectSortMode(DownloadedSortMode.TITLE_ASC)
                                },
                            )
                        }
                    }
                }
            }

            Text(
                text = stringResource(MR.strings.label_manga_count, totalCount),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
            )
        }
    }
}
