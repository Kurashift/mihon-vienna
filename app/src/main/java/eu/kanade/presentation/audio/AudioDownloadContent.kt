package eu.kanade.presentation.audio

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.audio.components.AudioActiveTaskRow
import eu.kanade.presentation.audio.components.AudioActiveWorkGroupHeader
import eu.kanade.presentation.audio.components.AudioBottomAction
import eu.kanade.presentation.audio.components.AudioBottomActionMenu
import eu.kanade.presentation.audio.components.AudioDownloadedWorkListItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadQueueCommand
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.ui.audio.AudioDownloadScreenState
import eu.kanade.tachiyomi.ui.audio.AudioDownloadSort
import eu.kanade.tachiyomi.ui.audio.AudioDownloadTab
import eu.kanade.tachiyomi.ui.audio.AudioDownloadUiAction
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

@Composable
fun AudioDownloadContent(
    state: AudioDownloadScreenState,
    bottomBar: @Composable () -> Unit,
    navigateUp: () -> Unit,
    onOpenWork: (Work) -> Unit,
    onOpenSettings: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    val uiState = remember { AudioDownloadLocalUiState() }
    val visibleWorkIds = remember(state.downloadedWorks) {
        state.downloadedWorks.mapTo(mutableSetOf()) { it.work.id }
    }

    LaunchedEffect(state.tab) {
        if (state.tab != AudioDownloadTab.DOWNLOADED) {
            uiState.exitSelection()
            if (uiState.searchQuery != null) {
                uiState.searchQuery = null
                onAction(AudioDownloadUiAction.ChangeSearchQuery(""))
            }
        }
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
        onOpenWork = onOpenWork,
        onOpenSettings = onOpenSettings,
        onVerifyLocalFiles = onVerifyLocalFiles,
        onAction = onAction,
    )

    AudioDownloadDialogs(
        state = state,
        uiState = uiState,
        onAction = onAction,
    )
}

private class AudioDownloadLocalUiState {
    var searchQuery by mutableStateOf<String?>(null)
    var selectionMode by mutableStateOf(false)
    var selectedWorkIds by mutableStateOf(emptySet<Long>())
    var expandedWorkIds by mutableStateOf(emptySet<Long>())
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

    fun toggleExpand(workId: Long) {
        expandedWorkIds = if (workId in expandedWorkIds) expandedWorkIds - workId else expandedWorkIds + workId
    }
}

@Composable
private fun AudioDownloadScaffold(
    state: AudioDownloadScreenState,
    uiState: AudioDownloadLocalUiState,
    visibleWorkIds: Set<Long>,
    bottomBar: @Composable () -> Unit,
    navigateUp: () -> Unit,
    onOpenWork: (Work) -> Unit,
    onOpenSettings: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AudioDownloadTopBar(
                state = state,
                searchQuery = uiState.searchQuery,
                selectionMode = uiState.selectionMode,
                selectedCount = uiState.selectedWorkIds.size,
                scrollBehavior = scrollBehavior,
                navigateUp = navigateUp,
                onChangeSearchQuery = { query ->
                    uiState.searchQuery = query
                    onAction(AudioDownloadUiAction.ChangeSearchQuery(query.orEmpty()))
                },
                onCancelSelection = uiState::exitSelection,
                onSelectAll = { uiState.selectedWorkIds = visibleWorkIds.toSet() },
                onInvertSelection = { uiState.selectedWorkIds = visibleWorkIds - uiState.selectedWorkIds },
                onVerifyLocalFiles = onVerifyLocalFiles,
                onOpenSettings = onOpenSettings,
                onRequestCancelAll = { uiState.showCancelAllDialog = true },
                onAction = onAction,
            )
        },
        bottomBar = {
            AudioDownloadBottomBar(
                selectionMode = uiState.selectionMode,
                hasSelection = uiState.selectedWorkIds.isNotEmpty(),
                onRequestDelete = { uiState.showDeleteDialog = true },
                bottomBar = bottomBar,
            )
        },
        floatingActionButton = {
            if (state.tab == AudioDownloadTab.ACTIVE && state.activeGroups.isNotEmpty()) {
                AudioDownloadQueueFab(
                    hasRunningOrQueued = state.hasRunningOrQueued,
                    onClick = {
                        val command = if (state.hasRunningOrQueued) {
                            AudioDownloadQueueCommand.PauseAll()
                        } else {
                            AudioDownloadQueueCommand.StartAll
                        }
                        onAction(AudioDownloadUiAction.DispatchQueue(command))
                    },
                )
            }
        },
    ) { contentPadding ->
        AudioDownloadTabContent(
            state = state,
            contentPadding = contentPadding,
            selectionMode = uiState.selectionMode,
            selectedWorkIds = uiState.selectedWorkIds,
            expandedWorkIds = uiState.expandedWorkIds,
            onToggleWorkSelection = uiState::toggleWorkSelection,
            onToggleExpand = uiState::toggleExpand,
            onOpenWork = onOpenWork,
            onAction = onAction,
        )
    }
}

@Composable
private fun AudioDownloadDialogs(
    state: AudioDownloadScreenState,
    uiState: AudioDownloadLocalUiState,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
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
private fun AudioDownloadBottomBar(
    selectionMode: Boolean,
    hasSelection: Boolean,
    onRequestDelete: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    if (selectionMode) {
        AudioBottomActionMenu(
            visible = true,
            actions = listOf(
                AudioBottomAction(
                    title = stringResource(MR.strings.audio_download_delete_local),
                    icon = Icons.Outlined.Delete,
                    enabled = hasSelection,
                    onClick = onRequestDelete,
                ),
            ),
        )
    } else {
        bottomBar()
    }
}

@Composable
private fun AudioDownloadTabContent(
    state: AudioDownloadScreenState,
    contentPadding: PaddingValues,
    selectionMode: Boolean,
    selectedWorkIds: Set<Long>,
    expandedWorkIds: Set<Long>,
    onToggleWorkSelection: (Long) -> Unit,
    onToggleExpand: (Long) -> Unit,
    onOpenWork: (Work) -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    when (state.tab) {
        AudioDownloadTab.DOWNLOADED -> DownloadedTabBody(
            state = state,
            contentPadding = contentPadding,
            selectionMode = selectionMode,
            selectedWorkIds = selectedWorkIds,
            onSelectSort = { onAction(AudioDownloadUiAction.SelectSort(it)) },
            onClickWork = { work ->
                if (selectionMode) onToggleWorkSelection(work.id) else onOpenWork(work)
            },
            onLongClickWork = { work -> onToggleWorkSelection(work.id) },
        )
        AudioDownloadTab.ACTIVE -> ActiveTabBody(
            state = state,
            contentPadding = contentPadding,
            expandedWorkIds = expandedWorkIds,
            onToggleExpand = onToggleExpand,
            onOpenWork = onOpenWork,
            onDispatch = { onAction(AudioDownloadUiAction.DispatchQueue(it)) },
        )
    }
}

@Composable
private fun AudioDownloadTopBar(
    state: AudioDownloadScreenState,
    searchQuery: String?,
    selectionMode: Boolean,
    selectedCount: Int,
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
    navigateUp: () -> Unit,
    onChangeSearchQuery: (String?) -> Unit,
    onCancelSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestCancelAll: () -> Unit,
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
        if (state.tab == AudioDownloadTab.DOWNLOADED) {
            DownloadedTabToolbar(
                searchQuery = searchQuery,
                selectionMode = selectionMode,
                selectedCount = selectedCount,
                qualityMenuLabel = qualityMenuLabel,
                scrollBehavior = scrollBehavior,
                navigateUp = navigateUp,
                onChangeSearchQuery = onChangeSearchQuery,
                onCancelSelection = onCancelSelection,
                onSelectAll = onSelectAll,
                onInvertSelection = onInvertSelection,
                onVerifyLocalFiles = onVerifyLocalFiles,
                onOpenSettings = onOpenSettings,
                onAction = onAction,
            )
        } else {
            ActiveTabToolbar(
                state = state,
                qualityMenuLabel = qualityMenuLabel,
                scrollBehavior = scrollBehavior,
                navigateUp = navigateUp,
                onOpenSettings = onOpenSettings,
                onRequestCancelAll = onRequestCancelAll,
                onAction = onAction,
            )
        }
        AudioDownloadTabs(
            selected = state.tab,
            activeCount = state.activeTaskCount,
            onSelect = { onAction(AudioDownloadUiAction.SelectTab(it)) },
        )
        if (state.isVerifying) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun DownloadedTabToolbar(
    searchQuery: String?,
    selectionMode: Boolean,
    selectedCount: Int,
    qualityMenuLabel: String,
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
    navigateUp: () -> Unit,
    onChangeSearchQuery: (String?) -> Unit,
    onCancelSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onVerifyLocalFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    SearchToolbar(
        searchQuery = searchQuery,
        onChangeSearchQuery = onChangeSearchQuery,
        onSearch = { onAction(AudioDownloadUiAction.ChangeSearchQuery(it)) },
        placeholderText = stringResource(MR.strings.audio_downloads_search_hint),
        titleContent = { AppBarTitle(stringResource(MR.strings.audio_downloads)) },
        navigateUp = navigateUp,
        actionModeCounter = selectedCount,
        actionMode = selectionMode,
        onCancelActionMode = onCancelSelection,
        actionModeActions = {
            AppBarActions(
                listOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = Icons.Outlined.SelectAll,
                        onClick = onSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = Icons.Outlined.FlipToBack,
                        onClick = onInvertSelection,
                    ),
                ),
            )
        },
        actions = {
            if (selectionMode) return@SearchToolbar
            AppBarActions(
                listOf(
                    AppBar.OverflowAction(
                        title = qualityMenuLabel,
                        onClick = { onAction(AudioDownloadUiAction.ToggleDownloadQuality) },
                    ),
                    AppBar.OverflowAction(
                        title = stringResource(MR.strings.audio_downloads_verify_local),
                        onClick = onVerifyLocalFiles,
                    ),
                    AppBar.OverflowAction(
                        title = stringResource(MR.strings.audio_downloads_settings),
                        onClick = onOpenSettings,
                    ),
                ),
            )
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun ActiveTabToolbar(
    state: AudioDownloadScreenState,
    qualityMenuLabel: String,
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
    navigateUp: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestCancelAll: () -> Unit,
    onAction: (AudioDownloadUiAction) -> Unit,
) {
    AppBar(
        title = stringResource(MR.strings.audio_downloads),
        navigateUp = navigateUp,
        scrollBehavior = scrollBehavior,
        actions = {
            AppBarActions(
                listOfNotNull(
                    AppBar.OverflowAction(
                        title = qualityMenuLabel,
                        onClick = { onAction(AudioDownloadUiAction.ToggleDownloadQuality) },
                    ),
                    if (state.failedTaskCount > 0) {
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.audio_downloads_retry_all),
                            onClick = {
                                onAction(
                                    AudioDownloadUiAction.DispatchQueue(
                                        AudioDownloadQueueCommand.RetryAllFailed,
                                    ),
                                )
                            },
                        )
                    } else {
                        null
                    },
                    if (state.activeTaskCount > 0) {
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
                ),
            )
        },
    )
}

@Composable
private fun AudioDownloadTabs(
    selected: AudioDownloadTab,
    activeCount: Int,
    onSelect: (AudioDownloadTab) -> Unit,
) {
    val tabs = AudioDownloadTab.entries
    PrimaryTabRow(selectedTabIndex = tabs.indexOf(selected).coerceAtLeast(0)) {
        tabs.forEach { tab ->
            val label = stringResource(tab.label)
            val title = if (tab == AudioDownloadTab.ACTIVE && activeCount > 0) {
                "$label ($activeCount)"
            } else {
                label
            }
            Tab(
                selected = tab == selected,
                onClick = { if (tab != selected) onSelect(tab) },
                text = { Text(title) },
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
    onSelectSort: (AudioDownloadSort) -> Unit,
    onClickWork: (Work) -> Unit,
    onLongClickWork: (Work) -> Unit,
) {
    val context = LocalContext.current
    if (state.totalWorkCount == 0) {
        EmptyScreen(
            stringRes = MR.strings.audio_downloads_empty_downloaded,
            modifier = Modifier.padding(contentPadding),
        )
        return
    }
    val totalSize = remember(state.totalSizeBytes) {
        Formatter.formatShortFileSize(context, state.totalSizeBytes)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item(key = "downloaded_summary") {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(
                    text = stringResource(MR.strings.audio_downloads_summary, state.totalWorkCount, totalSize),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AudioDownloadSort.entries.forEach { sort ->
                        FilterChip(
                            selected = state.sort == sort,
                            onClick = { onSelectSort(sort) },
                            label = { Text(stringResource(sort.label)) },
                        )
                    }
                }
            }
            HorizontalDivider()
        }
        if (state.downloadedWorks.isEmpty()) {
            item(key = "downloaded_filtered_empty") {
                EmptyScreen(
                    stringRes = MR.strings.audio_empty,
                    modifier = Modifier.padding(top = 48.dp),
                )
            }
        } else {
            items(state.downloadedWorks, key = { it.work.id }) { row ->
                AudioDownloadedWorkListItem(
                    row = row,
                    selectionMode = selectionMode,
                    selected = row.work.id in selectedWorkIds,
                    onClick = { onClickWork(row.work) },
                    onLongClick = { onLongClickWork(row.work) },
                )
            }
        }
    }
}

@Composable
private fun ActiveTabBody(
    state: AudioDownloadScreenState,
    contentPadding: PaddingValues,
    expandedWorkIds: Set<Long>,
    onToggleExpand: (Long) -> Unit,
    onOpenWork: (Work) -> Unit,
    onDispatch: (AudioDownloadQueueCommand) -> Unit,
) {
    if (state.activeGroups.isEmpty()) {
        EmptyScreen(
            stringRes = MR.strings.audio_downloads_empty_active,
            modifier = Modifier.padding(contentPadding),
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        state.activeGroups.forEach { group ->
            val isExpanded = group.work.id in expandedWorkIds || state.activeGroups.size == 1
            item(key = "group_${group.work.id}") {
                AudioActiveWorkGroupHeader(
                    group = group,
                    expanded = isExpanded,
                    pauseReason = state.pauseReason,
                    onToggleExpand = { onToggleExpand(group.work.id) },
                    onOpenWork = { onOpenWork(group.work) },
                    onPauseOrResume = {
                        val command = if (group.hasDownloading) {
                            AudioDownloadQueueCommand.PauseWork(group.work.id)
                        } else {
                            AudioDownloadQueueCommand.ResumeWork(group.work.id)
                        }
                        onDispatch(command)
                    },
                    onMoveToTop = { onDispatch(AudioDownloadQueueCommand.MoveWorkToTop(group.work.id)) },
                    onRetryWork = { onDispatch(AudioDownloadQueueCommand.ResumeWork(group.work.id)) },
                    onCancelWork = { onDispatch(AudioDownloadQueueCommand.CancelWork(group.work.id)) },
                )
            }
            if (isExpanded) {
                items(group.tasks, key = { "task_${it.id}" }) { task ->
                    AudioActiveTaskRow(
                        task = task,
                        pauseReason = state.pauseReason,
                        onPauseOrResume = {
                            val command = when (task.status) {
                                AudioDownloadStatus.DOWNLOADING, AudioDownloadStatus.QUEUED ->
                                    AudioDownloadQueueCommand.PauseTask(task.id)
                                AudioDownloadStatus.PAUSED,
                                AudioDownloadStatus.FAILED,
                                AudioDownloadStatus.COMPLETED,
                                -> AudioDownloadQueueCommand.ResumeTask(task.id)
                            }
                            onDispatch(command)
                        },
                        onCancel = { onDispatch(AudioDownloadQueueCommand.CancelTask(task.id)) },
                    )
                }
            }
            item(key = "divider_${group.work.id}") {
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun AudioDownloadQueueFab(
    hasRunningOrQueued: Boolean,
    onClick: () -> Unit,
) {
    SmallExtendedFloatingActionButton(
        onClick = onClick,
        icon = {
            Icon(
                imageVector = if (hasRunningOrQueued) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        },
        text = {
            Text(
                stringResource(
                    if (hasRunningOrQueued) {
                        MR.strings.audio_downloads_pause_all
                    } else {
                        MR.strings.audio_downloads_resume_all
                    },
                ),
            )
        },
    )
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
