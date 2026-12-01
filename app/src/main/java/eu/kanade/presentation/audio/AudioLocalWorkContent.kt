package eu.kanade.presentation.audio

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistAddCheck
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.audio.components.AudioBottomAction
import eu.kanade.presentation.audio.components.AudioBottomActionMenu
import eu.kanade.presentation.audio.components.AudioCover
import eu.kanade.presentation.audio.components.AudioFolderRow
import eu.kanade.presentation.audio.components.AudioTrackRow
import eu.kanade.presentation.audio.components.FormatBadgeChip
import eu.kanade.presentation.audio.components.withTabularNums
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.downloadKey
import eu.kanade.tachiyomi.data.audio.trackKey
import eu.kanade.tachiyomi.ui.audio.AudioLocalWorkAction
import eu.kanade.tachiyomi.ui.audio.AudioLocalWorkState
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

@Composable
fun AudioLocalWorkContent(
    state: AudioLocalWorkState,
    playlistUrls: Set<String>,
    currentTrackKey: String?,
    isCurrentTrackPlaying: Boolean,
    bottomBar: @Composable () -> Unit,
    navigateUp: () -> Unit,
    onOpenOnlineDetail: () -> Unit,
    onClickTrack: (Int) -> Unit,
    onAction: (AudioLocalWorkAction) -> Unit,
) {
    var expanded by remember(state.workId) {
        mutableStateOf(initialExpandedFolders(state.rootNodes))
    }
    var selectionMode by remember(state.workId) { mutableStateOf(false) }
    var selectedKeys by remember(state.workId) { mutableStateOf(emptySet<String>()) }
    var pendingDelete by remember { mutableStateOf<PendingLocalTrackDelete?>(null) }

    val audioIndexByUrl = remember(state.flatTracks) {
        state.flatTracks.mapIndexed { index, item -> item.mediaStreamUrl to index }.toMap()
    }
    val allTrackKeys = remember(state.flatTracks) {
        state.flatTracks.mapTo(mutableSetOf()) { it.downloadKey }
    }
    val visibleRows = remember(state.rootNodes, expanded) {
        buildVisibleRows(state.rootNodes, expanded)
    }

    fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
    }

    fun toggleKeys(keys: Collection<String>) {
        if (keys.isEmpty()) return
        selectionMode = true
        val keySet = keys.toSet()
        selectedKeys = if (keySet.all { it in selectedKeys }) selectedKeys - keySet else selectedKeys + keySet
    }

    LaunchedEffect(allTrackKeys) {
        if (allTrackKeys.isEmpty()) {
            exitSelection()
        } else if (selectedKeys.isNotEmpty() && selectedKeys.none { it in allTrackKeys }) {
            selectedKeys = emptySet()
        }
    }

    BackHandler(enabled = selectionMode) { exitSelection() }

    Scaffold(
        topBar = { scrollBehavior ->
            AudioLocalWorkTopBar(
                state = state,
                playlistUrls = playlistUrls,
                selectionMode = selectionMode,
                selectedCount = selectedKeys.size,
                scrollBehavior = scrollBehavior,
                navigateUp = navigateUp,
                onCancelSelection = ::exitSelection,
                onSelectAll = { selectedKeys = allTrackKeys.toSet() },
                onInvertSelection = { selectedKeys = allTrackKeys - selectedKeys },
                onOpenOnlineDetail = onOpenOnlineDetail,
                onToggleWorkPlaylist = { onAction(AudioLocalWorkAction.ToggleWorkPlaylist) },
                onRequestDeleteWork = {
                    pendingDelete = PendingLocalTrackDelete(
                        trackCount = state.downloadedTrackCount,
                        totalBytes = state.totalSizeBytes,
                    ) {
                        onAction(AudioLocalWorkAction.DeleteWork)
                    }
                },
            )
        },
        bottomBar = {
            if (selectionMode) {
                val selectedItems = state.flatTracks.filter { it.downloadKey in selectedKeys }
                AudioBottomActionMenu(
                    visible = true,
                    actions = listOf(
                        AudioBottomAction(
                            title = stringResource(MR.strings.audio_add_to_playlist),
                            icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                            enabled = selectedItems.isNotEmpty(),
                            onClick = {
                                onAction(AudioLocalWorkAction.EnqueueSelected(selectedItems))
                                exitSelection()
                            },
                        ),
                        AudioBottomAction(
                            title = stringResource(MR.strings.audio_download_delete_local),
                            icon = Icons.Outlined.Delete,
                            enabled = selectedKeys.isNotEmpty(),
                            onClick = {
                                val keysToDelete = selectedKeys.toSet()
                                val bytes = keysToDelete.sumOf { state.downloadedTrackSizes[it] ?: 0L }
                                pendingDelete = PendingLocalTrackDelete(keysToDelete.size, bytes) {
                                    onAction(AudioLocalWorkAction.DeleteTracks(keysToDelete))
                                    exitSelection()
                                }
                            },
                        ),
                    ),
                )
            } else {
                bottomBar()
            }
        },
    ) { contentPadding ->
        if (state.rootNodes.isEmpty()) {
            EmptyScreen(
                stringRes = MR.strings.audio_no_tracks,
                modifier = Modifier.padding(contentPadding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
            ) {
                item(key = "local_header") {
                    LocalWorkHeader(
                        state = state,
                        onClickCover = onOpenOnlineDetail,
                    )
                    HorizontalDivider()
                }
                items(visibleRows, key = { it.key }) { row ->
                    if (row.isFolder) {
                        val folderTracks = state.flatTracks.filter { it.isInFolder(row.key) }
                        val folderKeys = folderTracks.map { it.downloadKey }
                        val folderState = if (selectionMode) {
                            selectionStateFor(folderKeys, selectedKeys)
                        } else {
                            null
                        }
                        val allQueued = folderTracks.isNotEmpty() &&
                            folderTracks.all { it.mediaStreamUrl in playlistUrls }
                        AudioFolderRow(
                            title = row.title,
                            expanded = row.key in expanded,
                            depth = row.depth,
                            trackCount = folderTracks.size,
                            selectionState = folderState,
                            onToggleSelection = { toggleKeys(folderKeys) },
                            onLongClick = { toggleKeys(folderKeys) },
                            onClick = {
                                expanded = if (row.key in expanded) expanded - row.key else expanded + row.key
                            },
                            actions = if (selectionMode) {
                                null
                            } else {
                                {
                                    PlaylistToggleIcon(
                                        added = allQueued,
                                        onClick = { onAction(AudioLocalWorkAction.ToggleFolderPlaylist(row.key)) },
                                    )
                                }
                            },
                        )
                    } else {
                        val index = audioIndexByUrl[row.audioUrl] ?: -1
                        val item = state.flatTracks.getOrNull(index)
                        val downloadKey = item?.downloadKey
                        val itemTrackKey = item?.trackKey
                        val isActivePlayingTrack = itemTrackKey != null && itemTrackKey == currentTrackKey
                        val isLastListenedTrack = itemTrackKey != null &&
                            currentTrackKey == null &&
                            itemTrackKey == state.lastListenedTrackKey
                        val trackSelection = if (selectionMode && downloadKey != null) {
                            if (downloadKey in selectedKeys) ToggleableState.On else ToggleableState.Off
                        } else {
                            null
                        }
                        AudioTrackRow(
                            title = row.title,
                            durationMs = row.durationMs,
                            isCurrent = isActivePlayingTrack || isLastListenedTrack,
                            isPlaying = isActivePlayingTrack && isCurrentTrackPlaying,
                            depth = row.depth,
                            selectionState = trackSelection,
                            onToggleSelection = { downloadKey?.let { toggleKeys(listOf(it)) } },
                            onLongClick = { downloadKey?.let { toggleKeys(listOf(it)) } },
                            onClick = { if (index >= 0) onClickTrack(index) },
                            actions = if (selectionMode || item == null) {
                                null
                            } else {
                                {
                                    PlaylistToggleIcon(
                                        added = row.audioUrl in playlistUrls,
                                        onClick = { onAction(AudioLocalWorkAction.ToggleTrackPlaylist(item)) },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { request ->
        DeleteLocalTracksDialog(
            trackCount = request.trackCount,
            totalBytes = request.totalBytes,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                request.onConfirm()
            },
        )
    }
}

@Composable
private fun AudioLocalWorkTopBar(
    state: AudioLocalWorkState,
    playlistUrls: Set<String>,
    selectionMode: Boolean,
    selectedCount: Int,
    scrollBehavior: TopAppBarScrollBehavior,
    navigateUp: () -> Unit,
    onCancelSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onOpenOnlineDetail: () -> Unit,
    onToggleWorkPlaylist: () -> Unit,
    onRequestDeleteWork: () -> Unit,
) {
    AppBar(
        titleContent = {
            if (selectionMode) {
                AppBarTitle(selectedCount.toString())
            }
        },
        navigateUp = navigateUp,
        isActionMode = selectionMode,
        onCancelActionMode = onCancelSelection,
        scrollBehavior = scrollBehavior,
        actions = {
            if (selectionMode) {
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
            } else if (state.flatTracks.isNotEmpty()) {
                val queuedCount = state.flatTracks.count { it.mediaStreamUrl in playlistUrls }
                val allQueued = queuedCount == state.flatTracks.size
                IconButton(onClick = onOpenOnlineDetail) {
                    Icon(
                        imageVector = Icons.Outlined.Public,
                        contentDescription = stringResource(MR.strings.audio_local_open_online),
                    )
                }
                IconButton(onClick = onToggleWorkPlaylist) {
                    Icon(
                        imageVector = if (allQueued) {
                            Icons.AutoMirrored.Outlined.PlaylistAddCheck
                        } else {
                            Icons.AutoMirrored.Outlined.PlaylistAdd
                        },
                        contentDescription = stringResource(
                            if (allQueued) {
                                MR.strings.audio_playlist_remove_work
                            } else {
                                MR.strings.audio_add_work_to_playlist
                            },
                        ),
                        tint = if (queuedCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                AppBarActions(
                    listOf(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.audio_local_delete_work),
                            onClick = onRequestDeleteWork,
                        ),
                    ),
                )
            }
        },
    )
}

@Composable
private fun LocalWorkHeader(
    state: AudioLocalWorkState,
    onClickCover: () -> Unit,
) {
    val context = LocalContext.current
    val work = state.work ?: return
    val sizeText = remember(state.totalSizeBytes) { Formatter.formatShortFileSize(context, state.totalSizeBytes) }
    val statsText = if (state.totalCatalogTrackCount > 0) {
        stringResource(
            MR.strings.audio_downloads_work_stats,
            state.downloadedTrackCount,
            state.totalCatalogTrackCount,
            sizeText,
        )
    } else {
        stringResource(
            MR.strings.audio_downloads_work_stats_only,
            state.downloadedTrackCount,
            sizeText,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AudioCover(
            coverUrl = state.coverUri,
            contentDescription = stringResource(MR.strings.audio_local_open_online),
            cornerSize = 8.dp,
            modifier = Modifier
                .size(LOCAL_HEADER_COVER_SIZE)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClickCover),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = work.title.ifBlank { "RJ${work.id}" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (work.name.isNotBlank()) {
                Text(
                    text = work.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = statsText,
                    style = MaterialTheme.typography.labelSmall.withTabularNums(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                state.formatBadges.forEach { format ->
                    FormatBadgeChip(text = format)
                }
            }
        }
    }
}

/**
 * When a downloaded work contains only one top-level folder, expand it immediately so the user
 * lands directly on playable tracks without an extra tap.
 */
private fun initialExpandedFolders(rootNodes: List<TrackNode>): Set<String> {
    val topFolders = rootNodes.filter { it.type == "folder" }
    return if (topFolders.size == 1) setOf(topFolders.first().title) else emptySet()
}

private val LOCAL_HEADER_COVER_SIZE = 84.dp
