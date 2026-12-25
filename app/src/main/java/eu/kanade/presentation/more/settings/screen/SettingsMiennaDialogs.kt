package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.mienna.CloudDeviceItem
import eu.kanade.tachiyomi.data.mienna.MiennaSyncClient
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun SingleCodeInputDialog(
    title: String,
    placeholder: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text(text = placeholder) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(input) },
                enabled = input.isNotBlank(),
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
internal fun ManualLanConnectDialog(
    initialUrl: String,
    initialToken: String,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onSaveAndTest: (String, String) -> Unit,
) {
    var urlDraft by remember(initialUrl) { mutableStateOf(initialUrl) }
    var tokenDraft by remember(initialToken) { mutableStateOf(initialToken) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.mienna_manual_lan_connect)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_base_url)) },
                    placeholder = { Text(text = "http://192.168.1.100:14280") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tokenDraft,
                    onValueChange = { tokenDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_bearer_token)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSaveAndTest(urlDraft, tokenDraft) },
                enabled = urlDraft.isNotBlank() && tokenDraft.isNotBlank() && !isBusy,
            ) {
                Text(text = stringResource(MR.strings.mienna_test_connection))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
internal fun CloudSnapshotsDialog(
    selfCloudFileName: String,
    onLoadDevices: suspend () -> List<CloudDeviceItem>,
    onDeleteDevice: suspend (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<CloudDeviceItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var deletingFile by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<CloudDeviceItem?>(null) }

    fun reload() {
        scope.launch {
            loading = true
            error = null
            runCatching { onLoadDevices() }
                .onSuccess { devices = it }
                .onFailure { error = MiennaSyncClient.classifyCloudError(it).second }
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = stringResource(MR.strings.mienna_room_devices))
                IconButton(
                    onClick = { reload() },
                    enabled = !loading,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.mienna_cloud_snapshots_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (loading) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                } else if (!error.isNullOrBlank()) {
                    Text(
                        text = error!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (devices.isEmpty()) {
                    Text(
                        text = stringResource(MR.strings.mienna_cloud_snapshots_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    for (dev in devices) {
                        val isSelf = dev.filename == selfCloudFileName
                        val displayName = dev.filename.removeSuffix(".json.gz")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = displayName +
                                        if (isSelf) " (${stringResource(MR.strings.mienna_device_self)})" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        append("${(dev.size / 1024L).coerceAtLeast(1L)} KB")
                                        if (dev.updatedAt > 0L) {
                                            append(" · ")
                                            append(relativeTimeSpanString(dev.updatedAt))
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!isSelf) {
                                IconButton(
                                    enabled = deletingFile != dev.filename,
                                    onClick = { pendingDelete = dev },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(MR.strings.action_delete),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )

    pendingDelete?.let { target ->
        val displayName = target.filename.removeSuffix(".json.gz")
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(text = stringResource(MR.strings.mienna_cloud_snapshot_delete_title)) },
            text = {
                Text(
                    text = stringResource(MR.strings.mienna_cloud_snapshot_delete_message, displayName),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val fileToDelete = target.filename
                        pendingDelete = null
                        scope.launch {
                            deletingFile = fileToDelete
                            error = null
                            runCatching { onDeleteDevice(fileToDelete) }
                                .onSuccess {
                                    devices = devices.filterNot { it.filename == fileToDelete }
                                }
                                .onFailure {
                                    error = MiennaSyncClient.classifyCloudError(it).second
                                }
                            deletingFile = null
                        }
                    },
                ) {
                    Text(
                        text = stringResource(MR.strings.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}

@Composable
internal fun WebDavSyncDialog(
    initialUrl: String,
    initialUser: String,
    initialPass: String,
    isSyncing: Boolean,
    lastSyncAt: Long,
    onDismiss: () -> Unit,
    onRunSync: (String, String, String) -> Unit,
) {
    var urlDraft by remember(initialUrl) { mutableStateOf(initialUrl) }
    var userDraft by remember(initialUser) { mutableStateOf(initialUser) }
    var passDraft by remember(initialPass) { mutableStateOf(initialPass) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.mienna_webdav_sync_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_webdav_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = userDraft,
                    onValueChange = { userDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_webdav_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = passDraft,
                    onValueChange = { passDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_webdav_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (lastSyncAt > 0L) {
                    Text(
                        text = relativeTimeSpanString(lastSyncAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onRunSync(urlDraft, userDraft, passDraft) },
                enabled = urlDraft.isNotBlank() && !isSyncing,
            ) {
                Text(
                    text = if (isSyncing) {
                        stringResource(MR.strings.mienna_syncing)
                    } else {
                        stringResource(MR.strings.mienna_webdav_sync_now)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
