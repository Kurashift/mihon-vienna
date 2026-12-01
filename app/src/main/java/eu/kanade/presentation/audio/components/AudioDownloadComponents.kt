package eu.kanade.presentation.audio.components

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadPauseReason
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadTask
import eu.kanade.tachiyomi.ui.audio.AudioActiveWorkGroup
import eu.kanade.tachiyomi.ui.audio.AudioDownloadBadgeInfo
import eu.kanade.tachiyomi.ui.audio.AudioDownloadBadgeState
import eu.kanade.tachiyomi.ui.audio.AudioDownloadedWorkRow
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Compact download status icon shared by work headers, folder rows and track rows.
 */
@Composable
fun AudioDownloadStatusButton(
    badge: AudioDownloadBadgeInfo,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
    onRedownloadQuality: (() -> Unit)? = null,
    onDeleteLocal: (() -> Unit)? = null,
    onPause: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    onViewQueue: (() -> Unit)? = null,
    downloadLabel: String = stringResource(MR.strings.audio_download_track),
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        IconButton(
            onClick = {
                when (badge.state) {
                    AudioDownloadBadgeState.NOT_DOWNLOADED -> onDownload()
                    AudioDownloadBadgeState.FAILED -> onRetry()
                    AudioDownloadBadgeState.QUEUED,
                    AudioDownloadBadgeState.DOWNLOADING,
                    AudioDownloadBadgeState.PAUSED,
                    AudioDownloadBadgeState.PARTIAL,
                    AudioDownloadBadgeState.DOWNLOADED,
                    -> menuExpanded = true
                }
            },
        ) {
            AudioDownloadBadgeIcon(badge = badge, downloadLabel = downloadLabel)
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            AudioDownloadStatusMenuItems(
                badge = badge,
                onDismiss = { menuExpanded = false },
                onDownload = onDownload,
                onRedownloadQuality = onRedownloadQuality,
                onDeleteLocal = onDeleteLocal,
                onPause = onPause,
                onResume = onResume,
                onCancel = onCancel,
                onViewQueue = onViewQueue,
            )
        }
    }
}

@Composable
private fun AudioDownloadBadgeIcon(
    badge: AudioDownloadBadgeInfo,
    downloadLabel: String,
) {
    when (badge.state) {
        AudioDownloadBadgeState.NOT_DOWNLOADED -> Icon(
            imageVector = Icons.Outlined.Download,
            contentDescription = downloadLabel,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        AudioDownloadBadgeState.QUEUED -> Icon(
            imageVector = Icons.Outlined.Schedule,
            contentDescription = stringResource(MR.strings.audio_downloads_status_queued),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        AudioDownloadBadgeState.DOWNLOADING -> {
            if (badge.progress > 0f) {
                CircularProgressIndicator(
                    progress = { badge.progress.coerceIn(0.05f, 1f) },
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
        AudioDownloadBadgeState.PAUSED -> Icon(
            imageVector = Icons.Outlined.PauseCircleOutline,
            contentDescription = stringResource(MR.strings.audio_downloads_status_paused),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        AudioDownloadBadgeState.FAILED -> Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = stringResource(MR.strings.audio_downloads_retry),
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp),
        )
        AudioDownloadBadgeState.PARTIAL -> Icon(
            imageVector = Icons.Outlined.Download,
            contentDescription = downloadLabel,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        AudioDownloadBadgeState.DOWNLOADED -> Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = stringResource(MR.strings.audio_download_downloaded),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun AudioDownloadStatusMenuItems(
    badge: AudioDownloadBadgeInfo,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onRedownloadQuality: (() -> Unit)?,
    onDeleteLocal: (() -> Unit)?,
    onPause: (() -> Unit)?,
    onResume: (() -> Unit)?,
    onCancel: (() -> Unit)?,
    onViewQueue: (() -> Unit)?,
) {
    when (badge.state) {
        AudioDownloadBadgeState.QUEUED,
        AudioDownloadBadgeState.DOWNLOADING,
        AudioDownloadBadgeState.PAUSED,
        -> ActiveStatusMenuItems(
            isPaused = badge.state == AudioDownloadBadgeState.PAUSED,
            onDismiss = onDismiss,
            onPause = onPause,
            onResume = onResume,
            onCancel = onCancel,
            onViewQueue = onViewQueue,
        )
        AudioDownloadBadgeState.PARTIAL,
        AudioDownloadBadgeState.DOWNLOADED,
        -> CompletedStatusMenuItems(
            isPartial = badge.state == AudioDownloadBadgeState.PARTIAL,
            hasUpgradeable = badge.hasUpgradeable,
            onDismiss = onDismiss,
            onDownload = onDownload,
            onRedownloadQuality = onRedownloadQuality,
            onDeleteLocal = onDeleteLocal,
        )
        AudioDownloadBadgeState.NOT_DOWNLOADED,
        AudioDownloadBadgeState.FAILED,
        -> Unit
    }
}

@Composable
private fun ActiveStatusMenuItems(
    isPaused: Boolean,
    onDismiss: () -> Unit,
    onPause: (() -> Unit)?,
    onResume: (() -> Unit)?,
    onCancel: (() -> Unit)?,
    onViewQueue: (() -> Unit)?,
) {
    val toggleAction = if (isPaused) onResume else onPause
    val toggleLabel = if (isPaused) MR.strings.audio_downloads_resume else MR.strings.audio_downloads_pause
    if (toggleAction != null) {
        DropdownMenuItem(
            text = { Text(stringResource(toggleLabel)) },
            onClick = {
                onDismiss()
                toggleAction()
            },
        )
    }
    if (onCancel != null) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.strings.audio_downloads_cancel)) },
            onClick = {
                onDismiss()
                onCancel()
            },
        )
    }
    if (onViewQueue != null) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.strings.audio_download_view_queue)) },
            onClick = {
                onDismiss()
                onViewQueue()
            },
        )
    }
}

@Composable
private fun CompletedStatusMenuItems(
    isPartial: Boolean,
    hasUpgradeable: Boolean,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onRedownloadQuality: (() -> Unit)?,
    onDeleteLocal: (() -> Unit)?,
) {
    if (isPartial) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.strings.audio_download_remaining)) },
            onClick = {
                onDismiss()
                onDownload()
            },
        )
    }
    if (hasUpgradeable && onRedownloadQuality != null) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.strings.audio_download_redownload_quality)) },
            onClick = {
                onDismiss()
                onRedownloadQuality()
            },
        )
    }
    if (onDeleteLocal != null) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.strings.audio_download_delete_local)) },
            onClick = {
                onDismiss()
                onDeleteLocal()
            },
        )
    }
}

@Composable
fun AudioDownloadedWorkListItem(
    row: AudioDownloadedWorkRow,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val sizeText = remember(row.totalSizeBytes) { Formatter.formatShortFileSize(context, row.totalSizeBytes) }
    val statsText = if (row.totalCatalogTrackCount > 0) {
        stringResource(
            MR.strings.audio_downloads_work_stats,
            row.downloadedTrackCount,
            row.totalCatalogTrackCount,
            sizeText,
        )
    } else {
        stringResource(
            MR.strings.audio_downloads_work_stats_only,
            row.downloadedTrackCount,
            sizeText,
        )
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
                } else {
                    Modifier
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                modifier = Modifier.padding(end = 10.dp),
            )
        }
        AudioCover(
            coverUrl = row.coverUri,
            contentDescription = row.work.title,
            modifier = Modifier.size(56.dp),
        )
        DownloadedWorkInfoColumn(
            row = row,
            statsText = statsText,
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        )
    }
}

@Composable
private fun DownloadedWorkInfoColumn(
    row: AudioDownloadedWorkRow,
    statsText: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = row.work.title.ifBlank { "RJ${row.work.id}" },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (row.work.name.isNotBlank()) {
            Text(
                text = row.work.name,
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
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            row.formatBadges.forEach { format ->
                FormatBadgeChip(text = format)
            }
        }
    }
}

@Composable
fun AudioActiveWorkGroupHeader(
    group: AudioActiveWorkGroup,
    expanded: Boolean,
    pauseReason: AudioDownloadPauseReason?,
    onToggleExpand: () -> Unit,
    onOpenWork: () -> Unit,
    onPauseOrResume: () -> Unit,
    onMoveToTop: () -> Unit,
    onRetryWork: () -> Unit,
    onCancelWork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coverUrl = group.work.mainCoverUrl ?: group.work.thumbnailCoverUrl ?: group.work.samCoverUrl
    val summaryLine = buildGroupSummaryText(context, group, pauseReason)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (expanded) {
                    Icons.Outlined.KeyboardArrowDown
                } else {
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(6.dp))
            AudioCover(
                coverUrl = coverUrl,
                contentDescription = group.work.title,
                modifier = Modifier
                    .size(44.dp)
                    .clickable(onClick = onOpenWork),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp),
            ) {
                Text(
                    text = group.work.title.ifBlank { "RJ${group.work.id}" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = summaryLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (group.hasFailed && !group.hasDownloading) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ActiveWorkGroupActions(
                group = group,
                onPauseOrResume = onPauseOrResume,
                onMoveToTop = onMoveToTop,
                onRetryWork = onRetryWork,
                onCancelWork = onCancelWork,
            )
        }
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { group.progress },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 26.dp, end = 12.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun ActiveWorkGroupActions(
    group: AudioActiveWorkGroup,
    onPauseOrResume: () -> Unit,
    onMoveToTop: () -> Unit,
    onRetryWork: () -> Unit,
    onCancelWork: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val pauseLabelRes = if (group.hasDownloading) {
        MR.strings.audio_downloads_pause
    } else {
        MR.strings.audio_downloads_resume
    }
    IconButton(onClick = onPauseOrResume) {
        Icon(
            imageVector = if (group.hasDownloading) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
            contentDescription = stringResource(pauseLabelRes),
            modifier = Modifier.size(20.dp),
        )
    }
    Box {
        IconButton(onClick = { menuExpanded = true }) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.audio_downloads_move_top)) },
                onClick = {
                    menuExpanded = false
                    onMoveToTop()
                },
            )
            if (group.hasFailed) {
                DropdownMenuItem(
                    text = { Text(stringResource(MR.strings.audio_downloads_retry)) },
                    onClick = {
                        menuExpanded = false
                        onRetryWork()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.audio_downloads_cancel)) },
                onClick = {
                    menuExpanded = false
                    onCancelWork()
                },
            )
        }
    }
}

@Composable
fun AudioActiveTaskRow(
    task: AudioDownloadTask,
    pauseReason: AudioDownloadPauseReason?,
    onPauseOrResume: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val subtitle = buildTaskStatusText(context, task, pauseReason)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 38.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = task.trackTitle,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (task.formatExtension.isNotBlank()) {
                        FormatBadgeChip(text = task.formatExtension.uppercase())
                    }
                    if (task.isReplacement) {
                        FormatBadgeChip(text = stringResource(MR.strings.audio_downloads_replacing))
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (task.status == AudioDownloadStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onPauseOrResume) {
                val (icon, labelRes) = when (task.status) {
                    AudioDownloadStatus.DOWNLOADING, AudioDownloadStatus.QUEUED ->
                        Icons.Outlined.Pause to MR.strings.audio_downloads_pause
                    AudioDownloadStatus.PAUSED, AudioDownloadStatus.COMPLETED ->
                        Icons.Outlined.PlayArrow to MR.strings.audio_downloads_resume
                    AudioDownloadStatus.FAILED ->
                        Icons.Outlined.Refresh to MR.strings.audio_downloads_retry
                }
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(labelRes),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onCancel) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(MR.strings.audio_downloads_cancel),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (task.status == AudioDownloadStatus.DOWNLOADING || task.downloadedBytes > 0L) {
            LinearProgressIndicator(
                progress = { task.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 12.dp, top = 4.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun FormatBadgeChip(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

@Composable
private fun buildGroupSummaryText(
    context: android.content.Context,
    group: AudioActiveWorkGroup,
    pauseReason: AudioDownloadPauseReason?,
): String {
    val parts = mutableListOf("${group.tasks.size}")
    if (group.totalBytes > 0L) {
        val done = Formatter.formatShortFileSize(context, group.downloadedBytes)
        val total = Formatter.formatShortFileSize(context, group.totalBytes)
        parts += "$done / $total"
    }
    when {
        group.speedBytesPerSec > 0L -> {
            parts += "${Formatter.formatShortFileSize(context, group.speedBytesPerSec)}/s"
        }
        group.allPaused -> parts += pauseReasonLabel(pauseReason)
        group.hasFailed && !group.hasDownloading -> parts += stringResource(MR.strings.audio_downloads_status_failed)
        !group.hasDownloading -> parts += stringResource(MR.strings.audio_downloads_status_paused)
    }
    return parts.joinToString(" · ")
}

@Composable
private fun buildTaskStatusText(
    context: android.content.Context,
    task: AudioDownloadTask,
    pauseReason: AudioDownloadPauseReason?,
): String {
    return when (task.status) {
        AudioDownloadStatus.QUEUED -> stringResource(MR.strings.audio_downloads_status_queued)
        AudioDownloadStatus.PAUSED -> pauseReasonLabel(pauseReason)
        AudioDownloadStatus.COMPLETED -> stringResource(MR.strings.audio_download_downloaded)
        AudioDownloadStatus.FAILED -> task.errorMessage?.takeIf { it.isNotBlank() }
            ?: stringResource(MR.strings.audio_downloads_status_failed)
        AudioDownloadStatus.DOWNLOADING -> {
            val done = Formatter.formatShortFileSize(context, task.downloadedBytes)
            val progress = if (task.totalBytes > 0L) {
                "$done / ${Formatter.formatShortFileSize(context, task.totalBytes)}"
            } else {
                done
            }
            if (task.bytesPerSec > 0L) {
                "$progress · ${Formatter.formatShortFileSize(context, task.bytesPerSec)}/s"
            } else {
                progress
            }
        }
    }
}

@Composable
private fun pauseReasonLabel(reason: AudioDownloadPauseReason?): String = when (reason) {
    AudioDownloadPauseReason.WIFI_REQUIRED -> stringResource(MR.strings.audio_downloads_status_wifi_required)
    AudioDownloadPauseReason.NO_NETWORK -> stringResource(MR.strings.audio_downloads_status_no_network)
    AudioDownloadPauseReason.STORAGE_LOW -> stringResource(MR.strings.audio_downloads_status_storage_low)
    AudioDownloadPauseReason.USER, null -> stringResource(MR.strings.audio_downloads_status_paused)
}
