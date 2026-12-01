package eu.kanade.presentation.audio

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.audio.components.AudioActiveWorkCard
import eu.kanade.presentation.audio.components.AudioBottomAction
import eu.kanade.presentation.audio.components.AudioBottomActionMenu
import eu.kanade.presentation.audio.components.AudioDownloadSortSheet
import eu.kanade.presentation.audio.components.AudioDownloadedWorkListItem
import eu.kanade.presentation.audio.components.pauseReasonLabel
import eu.kanade.presentation.audio.components.withTabularNums
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.RandomGestureFab
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.rememberAtListEnd
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadQueueCommand
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.ui.audio.AudioDownloadScreenState
import eu.kanade.tachiyomi.ui.audio.AudioDownloadTab
import eu.kanade.tachiyomi.ui.audio.AudioDownloadUiAction
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

@Composable
fun AudioDownloadContent(
    state: AudioDownloadScreenState,
    bottomBar: @Composable () -> Unit,
    navigateUp: () -> Unit,
    onOpenLocalWork: (Long) -> Unit,
    onOpenOnlineDetail: (Work) -> Unit,
    onRandomPlay: () -> Unit,
    onOpenSettings: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    val uiState = remember { AudioDownloadLocalUiState() }
    val visibleWorkIds = remember(state.downloadedWorks) {
        state.downloadedWorks.mapTo(mutableSetOf()) { it.work.id }
    }

    LaunchedEffect(state.tab) {
        if (state.tab != AudioDownloadTab.DOWNLOADED) uiState.exitSelection()
    }
    LaunchedEffect(visibleWorkIds) {
        uiState.pruneSelection(visibleWorkIds)
    }
    BackHandler(enabled = uiState.selectionMode) { uiState.exitSelection() }
    BackHandler(enabled = uiState.searchQuery != null && !uiState.selectionMode) {
        uiState.searchQuery = null
        onAction(AudioDownloadUiAction.ChangeSearchQuery(""))
    }

    AudioDownloadScaffold(
        state = state,
        uiState = uiState,
        visibleWorkIds = visibleWorkIds,
        bottomBar = bottomBar,
        navigateUp = navigateUp,
        onOpenLocalWork = onOpenLocalWork,
        onOpenOnlineDetail = onOpenOnlineDetail,
        onRandomPlay = onRandomPlay,
        onOpenSettings = onOpenSettings,
        onVerifyLocalFiles = onVerifyLocalFiles,
        onAction = onAction,
    )

    AudioDownloadDialogsAndSheets(
        state = state,
        uiState = uiState,
        onAction = onAction,
    )
}

private class AudioDownloadLocalUiState {
    var searchQuery by mutableStateOf<String?>(null)
    var selectionMode by mutableStateOf(false)
    var selectedWorkIds by mutableStateOf(emptySet<Long>())
    var collapsedWorkIds by mutableStateOf(emptySet<Long>())
    var showSortSheet by mutableStateOf(false)
    var showDeleteDialog by mutableStateOf(false)
    var showCancelAllDialog by mutableStateOf(false)

    fun exitSelection() {
        selectionMode = false
        selectedWorkIds = emptySet()
    }

    fun pruneSelection(visibleIds: Set<Long>) {
        if (selectionMode && selectedWorkIds.isNotEmpty() && selectedWorkIds.none { it in visibleIds }) {
            selectedWorkIds = emptySet()
        }
    }

    fun toggleWorkSelection(workId: Long) {
        selectionMode = true
        selectedWorkIds = if (workId in selectedWorkIds) selectedWorkIds - workId else selectedWorkIds + workId
    }

    fun toggleCollapse(workId: Long) {
        collapsedWorkIds = if (workId in collapsedWorkIds) collapsedWorkIds - workId else collapsedWorkIds + workId
    }
}

@Composable
private fun AudioDownloadScaffold(
    state: AudioDownloadScreenState,
    uiState: AudioDownloadLocalUiState,
    visibleWorkIds: Set<Long>,
    bottomBar: @Composable () -> Unit,
    navigateUp: () -> Unit,
    onOpenLocalWork: (Long) -> Unit,
    onOpenOnlineDetail: (Work) -> Unit,
    onRandomPlay: () -> Unit,
    onOpenSettings: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AudioDownloadTopBar(
                state = state,
                uiState = uiState,
                visibleWorkIds = visibleWorkIds,
                scrollBehavior = scrollBehavior,
                navigateUp = navigateUp,
                onVerifyLocalFiles = onVerifyLocalFiles,
                onOpenSettings = onOpenSettings,
                onAction = onAction,
            )
        },
        bottomBar = {
            if (uiState.selectionMode) {
                AudioBottomActionMenu(
                    visible = true,
                    actions = listOf(
                        AudioBottomAction(
                            title = stringResource(MR.strings.audio_download_delete_local),
                            icon = Icons.Outlined.Delete,
                            enabled = uiState.selectedWorkIds.isNotEmpty(),
                            onClick = { uiState.showDeleteDialog = true },
                        ),
                    ),
                )
            } else {
                bottomBar()
            }
        },
    ) { contentPadding ->
        when (state.tab) {
            AudioDownloadTab.DOWNLOADED -> DownloadedTabBody(
                state = state,
                contentPadding = contentPadding,
                selectionMode = uiState.selectionMode,
                selectedWorkIds = uiState.selectedWorkIds,
                onClickWork = { work ->
                    if (uiState.selectionMode) uiState.toggleWorkSelection(work.id) else onOpenLocalWork(work.id)
                },
                onClickCover = onOpenOnlineDetail,
                onLongClickWork = { work -> uiState.toggleWorkSelection(work.id) },
                onRandomPlay = onRandomPlay,
            )
            AudioDownloadTab.ACTIVE -> ActiveTabBody(
                state = state,
                contentPadding = contentPadding,
                collapsedWorkIds = uiState.collapsedWorkIds,
                onToggleCollapse = uiState::toggleCollapse,
                onOpenWork = onOpenOnlineDetail,
                onDispatch = { onAction(AudioDownloadUiAction.DispatchQueue(it)) },
            )
        }
    }
}

@Composable
private fun AudioDownloadTopBar(
    state: AudioDownloadScreenState,
    uiState: AudioDownloadLocalUiState,
    visibleWorkIds: Set<Long>,
    scrollBehavior: TopAppBarScrollBehavior,
    navigateUp: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    val qualityMenuLabel = stringResource(
        if (state.downloadQuality == AudioQualityMode.FLUENT_FIRST) {
            MR.strings.audio_downloads_quality_menu_fluent
        } else {
            MR.strings.audio_downloads_quality_menu_high
        },
    )
    Column {
        SearchToolbar(
            searchQuery = uiState.searchQuery,
            onChangeSearchQuery = { query ->
                uiState.searchQuery = query
                onAction(AudioDownloadUiAction.ChangeSearchQuery(query.orEmpty()))
            },
            onSearch = { onAction(AudioDownloadUiAction.ChangeSearchQuery(it)) },
            placeholderText = stringResource(MR.strings.audio_downloads_search_hint),
            titleContent = { AppBarTitle(stringResource(MR.strings.audio_downloads)) },
            navigateUp = navigateUp,
            actionModeCounter = uiState.selectedWorkIds.size,
            actionMode = uiState.selectionMode,
            onCancelActionMode = uiState::exitSelection,
            actionModeActions = {
                AppBarActions(
                    listOf(
                        AppBar.Action(
                            title = stringResource(MR.strings.action_select_all),
                            icon = Icons.Outlined.SelectAll,
                            onClick = { uiState.selectedWorkIds = visibleWorkIds.toSet() },
                        ),
                        AppBar.Action(
                            title = stringResource(MR.strings.action_select_inverse),
                            icon = Icons.Outlined.FlipToBack,
                            onClick = { uiState.selectedWorkIds = visibleWorkIds - uiState.selectedWorkIds },
                        ),
                    ),
                )
            },
            actions = {
                if (uiState.selectionMode) return@SearchToolbar
                AppBarActions(
                    buildOverflowActions(
                        state = state,
                        qualityMenuLabel = qualityMenuLabel,
                        onVerifyLocalFiles = onVerifyLocalFiles,
                        onOpenSettings = onOpenSettings,
                        onRequestCancelAll = { uiState.showCancelAllDialog = true },
                        onAction = onAction,
                    ),
                )
            },
            scrollBehavior = scrollBehavior,
        )
        AudioDownloadTabs(
            selected = state.tab,
            activeCount = state.activeTaskCount,
            onSelect = { onAction(AudioDownloadUiAction.SelectTab(it)) },
            onOpenSortSheet = { uiState.showSortSheet = true },
        )
        AudioDownloadInfoBar(
            state = state,
            onOpenSortSheet = { uiState.showSortSheet = true },
            onTogglePauseAll = {
                val cmd = if (state.hasRunningOrQueued) {
                    AudioDownloadQueueCommand.PauseAll()
                } else {
                    AudioDownloadQueueCommand.StartAll
                }
                onAction(AudioDownloadUiAction.DispatchQueue(cmd))
            },
        )
        if (state.isVerifying) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun buildOverflowActions(
    state: AudioDownloadScreenState,
    qualityMenuLabel: String,
    onVerifyLocalFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestCancelAll: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
): List<AppBar.OverflowAction> {
    return listOfNotNull(
        AppBar.OverflowAction(
            title = qualityMenuLabel,
            onClick = { onAction(AudioDownloadUiAction.ToggleDownloadQuality) },
        ),
        if (state.tab == AudioDownloadTab.DOWNLOADED) {
            AppBar.OverflowAction(
                title = stringResource(MR.strings.audio_downloads_verify_local),
                onClick = onVerifyLocalFiles,
            )
        } else {
            null
        },
        if (state.tab == AudioDownloadTab.ACTIVE && state.failedTaskCount > 0) {
            AppBar.OverflowAction(
                title = stringResource(MR.strings.audio_downloads_retry_all),
                onClick = {
                    onAction(AudioDownloadUiAction.DispatchQueue(AudioDownloadQueueCommand.RetryAllFailed))
                },
            )
        } else {
            null
        },
        if (state.tab == AudioDownloadTab.ACTIVE && state.activeTaskCount > 0) {
            AppBar.OverflowAction(
                title = stringResource(MR.strings.audio_downloads_cancel_all),
                onClick = onRequestCancelAll,
            )
        } else {
            null
        },
        AppBar.OverflowAction(
            title = stringResource(MR.strings.audio_downloads_settings),
            onClick = onOpenSettings,
        ),
    )
}

@Composable
private fun AudioDownloadTabs(
    selected: AudioDownloadTab,
    activeCount: Int,
    onSelect: (AudioDownloadTab) -> Unit,
    onOpenSortSheet: () -> Unit,
) {
    val tabs = AudioDownloadTab.entries
    PrimaryTabRow(selectedTabIndex = tabs.indexOf(selected).coerceAtLeast(0)) {
        tabs.forEachIndexed { index, tab ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val label = stringResource(tab.label)
                val title = if (tab == AudioDownloadTab.ACTIVE && activeCount > 0) {
                    "$label ($activeCount)"
                } else {
                    label
                }
                Tab(
                    selected = tab == selected,
                    onClick = {
                        if (tab == selected && tab == AudioDownloadTab.DOWNLOADED) {
                            onOpenSortSheet()
                        } else if (tab != selected) {
                            onSelect(tab)
                        }
                    },
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(title)
                            if (tab == AudioDownloadTab.DOWNLOADED) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                if (index < tabs.lastIndex) {
                    AudioTabDivider()
                }
            }
        }
    }
}

/**
 * Shared single-line status strip directly below the tab row so switching between Downloaded and
 * Downloading keeps an identical visual rhythm with zero layout jump.
 */
@Composable
private fun AudioDownloadInfoBar(
    state: AudioDownloadScreenState,
    onOpenSortSheet: () -> Unit,
    onTogglePauseAll: () -> Unit,
) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(INFO_BAR_HEIGHT)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (state.tab == AudioDownloadTab.DOWNLOADED) {
                    val totalSize = remember(state.totalSizeBytes) {
                        Formatter.formatShortFileSize(context, state.totalSizeBytes)
                    }
                    Text(
                        text = stringResource(MR.strings.audio_downloads_summary, state.totalWorkCount, totalSize),
                        style = MaterialTheme.typography.labelMedium.withTabularNums(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state.totalWorkCount > 0) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onOpenSortSheet)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(state.sort.label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Icon(
                                imageVector = Icons.Outlined.ArrowDropDown,
                                contentDescription = stringResource(MR.strings.audio_sort),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    ActiveInfoBarContent(
                        state = state,
                        onTogglePauseAll = onTogglePauseAll,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun ActiveInfoBarContent(
    state: AudioDownloadScreenState,
    onTogglePauseAll: () -> Unit,
) {
    val context = LocalContext.current
    val summary = if (state.activeTaskCount == 0) {
        stringResource(MR.strings.audio_downloads_empty_active)
    } else {
        buildList {
            add(stringResource(MR.strings.audio_downloads_active_count, state.activeTaskCount))
            if (state.totalActiveTotalBytes > 0L) {
                val done = Formatter.formatShortFileSize(context, state.totalActiveDownloadedBytes)
                val total = Formatter.formatShortFileSize(context, state.totalActiveTotalBytes)
                add("$done / $total")
            }
            if (state.totalActiveSpeedBytesPerSec > 0L) {
                add("${Formatter.formatShortFileSize(context, state.totalActiveSpeedBytesPerSec)}/s")
            } else if (!state.hasRunningOrQueued) {
                add(pauseReasonLabel(state.pauseReason))
            }
        }.joinToString(" · ")
    }
    Text(
        text = summary,
        style = MaterialTheme.typography.labelMedium.withTabularNums(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(end = 8.dp),
    )
    if (state.activeTaskCount > 0) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onTogglePauseAll)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (state.hasRunningOrQueued) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(
                    if (state.hasRunningOrQueued) {
                        MR.strings.audio_downloads_pause_all
                    } else {
                        MR.strings.audio_downloads_resume_all
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun DownloadedTabBody(
    state: AudioDownloadScreenState,
    contentPadding: PaddingValues,
    selectionMode: Boolean,
    selectedWorkIds: Set<Long>,
    onClickWork: (Work) -> Unit,
    onClickCover: (Work) -> Unit,
    onLongClickWork: (Work) -> Unit,
    onRandomPlay: () -> Unit,
) {
    if (state.totalWorkCount == 0) {
        EmptyScreen(
            stringRes = MR.strings.audio_downloads_empty_downloaded,
            modifier = Modifier.padding(contentPadding),
        )
        return
    }
    if (state.downloadedWorks.isEmpty()) {
        EmptyScreen(
            stringRes = MR.strings.audio_empty,
            modifier = Modifier.padding(contentPadding),
        )
        return
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 6.dp,
                bottom = contentPadding.calculateBottomPadding() + 80.dp,
            ),
        ) {
            items(state.downloadedWorks, key = { it.work.id }) { row ->
                AudioDownloadedWorkListItem(
                    row = row,
                    selectionMode = selectionMode,
                    selected = row.work.id in selectedWorkIds,
                    onClick = { onClickWork(row.work) },
                    onClickCover = { onClickCover(row.work) },
                    onLongClick = { onLongClickWork(row.work) },
                )
            }
        }
        if (!selectionMode) {
            AudioDownloadedFloatingFab(
                state = state,
                listState = listState,
                onLocate = { index -> scope.launch { listState.animateScrollToItem(index) } },
                onOpenWork = onClickWork,
                onRandomPlay = onRandomPlay,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(
                        start = 16.dp,
                        bottom = contentPadding.calculateBottomPadding() + 16.dp,
                    ),
            )
        }
    }
}

/**
 * Bottom-start floating control mirroring the local manga library's [RandomGestureFab]:
 * tap locates or opens the last-listened downloaded work, swipe right plays a random downloaded
 * work. When nothing in the downloaded list has play history yet, tapping also plays random.
 */
@Composable
private fun AudioDownloadedFloatingFab(
    state: AudioDownloadScreenState,
    listState: LazyListState,
    onLocate: (Int) -> Unit,
    onOpenWork: (Work) -> Unit,
    onRandomPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val atListEnd = rememberAtListEnd(listState)
    val lastIndex = remember(state.downloadedWorks, state.lastListenedWorkId) {
        val id = state.lastListenedWorkId ?: return@remember -1
        state.downloadedWorks.indexOfFirst { it.work.id == id }
    }
    val lastWork = state.downloadedWorks.getOrNull(lastIndex)?.work
    val isLastVisible by remember(listState, lastIndex) {
        derivedStateOf {
            lastIndex >= 0 && listState.layoutInfo.visibleItemsInfo.any { it.index == lastIndex }
        }
    }
    val randomLabel = stringResource(MR.strings.audio_downloads_random_play)

    RandomGestureFab(
        gesturesEnabled = true,
        enableUpGesture = false,
        atListEnd = atListEnd,
        idleIcon = if (lastWork != null) Icons.Outlined.Place else Icons.Outlined.Casino,
        idleContentDescription = if (lastWork != null) {
            stringResource(MR.strings.label_last_read)
        } else {
            randomLabel
        },
        randomRightLabel = randomLabel,
        onTap = {
            if (lastWork == null) {
                onRandomPlay()
            } else if (isLastVisible) {
                onOpenWork(lastWork)
            } else {
                onLocate(lastIndex)
            }
        },
        onRandomManga = onRandomPlay,
        modifier = modifier,
    )
}

@Composable
private fun ActiveTabBody(
    state: AudioDownloadScreenState,
    contentPadding: PaddingValues,
    collapsedWorkIds: Set<Long>,
    onToggleCollapse: (Long) -> Unit,
    onOpenWork: (Work) -> Unit,
    onDispatch: (AudioDownloadQueueCommand) -> Unit,
) {
    if (state.activeTaskCount == 0) {
        EmptyScreen(
            stringRes = MR.strings.audio_downloads_empty_active,
            modifier = Modifier.padding(contentPadding),
        )
        return
    }
    if (state.activeGroups.isEmpty()) {
        EmptyScreen(
            stringRes = MR.strings.audio_empty,
            modifier = Modifier.padding(contentPadding),
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 6.dp,
            bottom = contentPadding.calculateBottomPadding() + 12.dp,
        ),
    ) {
        items(state.activeGroups, key = { it.work.id }) { group ->
            AudioActiveWorkCard(
                group = group,
                expanded = group.work.id !in collapsedWorkIds,
                pauseReason = state.pauseReason,
                onToggleExpand = { onToggleCollapse(group.work.id) },
                onOpenWork = { onOpenWork(group.work) },
                onPauseOrResumeWork = {
                    val cmd = if (group.hasDownloading) {
                        AudioDownloadQueueCommand.PauseWork(group.work.id)
                    } else {
                        AudioDownloadQueueCommand.ResumeWork(group.work.id)
                    }
                    onDispatch(cmd)
                },
                onMoveToTop = { onDispatch(AudioDownloadQueueCommand.MoveWorkToTop(group.work.id)) },
                onRetryWork = { onDispatch(AudioDownloadQueueCommand.ResumeWork(group.work.id)) },
                onCancelWork = { onDispatch(AudioDownloadQueueCommand.CancelWork(group.work.id)) },
                onPauseOrResumeTask = { task ->
                    val cmd = when (task.status) {
                        AudioDownloadStatus.DOWNLOADING, AudioDownloadStatus.QUEUED ->
                            AudioDownloadQueueCommand.PauseTask(task.id)
                        AudioDownloadStatus.PAUSED,
                        AudioDownloadStatus.FAILED,
                        AudioDownloadStatus.COMPLETED,
                        -> AudioDownloadQueueCommand.ResumeTask(task.id)
                    }
                    onDispatch(cmd)
                },
                onCancelTask = { task -> onDispatch(AudioDownloadQueueCommand.CancelTask(task.id)) },
            )
        }
    }
}

@Composable
private fun AudioDownloadDialogsAndSheets(
    state: AudioDownloadScreenState,
    uiState: AudioDownloadLocalUiState,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    if (uiState.showSortSheet) {
        AudioDownloadSortSheet(
            current = state.sort,
            onDismiss = { uiState.showSortSheet = false },
            onSelect = { sort ->
                uiState.showSortSheet = false
                onAction(AudioDownloadUiAction.SelectSort(sort))
            },
        )
    }
    if (uiState.showDeleteDialog) {
        val selectedBytes = state.downloadedWorks
            .filter { it.work.id in uiState.selectedWorkIds }
            .sumOf { it.totalSizeBytes }
        DeleteLocalWorksDialog(
            count = uiState.selectedWorkIds.size,
            totalBytes = selectedBytes,
            onDismiss = { uiState.showDeleteDialog = false },
            onConfirm = {
                val ids = uiState.selectedWorkIds
                uiState.showDeleteDialog = false
                uiState.exitSelection()
                onAction(AudioDownloadUiAction.DeleteWorks(ids))
            },
        )
    }
    if (uiState.showCancelAllDialog) {
        CancelAllDownloadsDialog(
            onDismiss = { uiState.showCancelAllDialog = false },
            onConfirm = {
                uiState.showCancelAllDialog = false
                onAction(AudioDownloadUiAction.DispatchQueue(AudioDownloadQueueCommand.ClearAll))
            },
        )
    }
}

@Composable
private fun DeleteLocalWorksDialog(
    count: Int,
    totalBytes: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val context = LocalContext.current
    val sizeText = remember(totalBytes) { Formatter.formatShortFileSize(context, totalBytes) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.audio_download_delete_works_title)) },
        text = { Text(stringResource(MR.strings.audio_download_delete_works_confirm, count, sizeText)) },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(MR.strings.action_delete))
            }
        },
    )
}

@Composable
private fun CancelAllDownloadsDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.audio_downloads_cancel_all)) },
        text = { Text(stringResource(MR.strings.audio_download_cancel_all_confirm)) },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
    )
}

private val INFO_BAR_HEIGHT = 40.dp
