package eu.kanade.presentation.more.settings.screen

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.mienna.CloudDeviceItem
import eu.kanade.tachiyomi.data.mienna.MiennaLanServer
import eu.kanade.tachiyomi.data.mienna.MiennaLanShareService
import eu.kanade.tachiyomi.data.mienna.MiennaPairUriParser
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.data.mienna.MiennaSyncChannel
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicBoolean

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
internal fun AdvancedSyncDialog(
    lanUrl: String,
    lanToken: String,
    mobileMaxWidth: Int,
    isLanPaired: Boolean,
    isLanBusy: Boolean,
    unmatchedCount: Int,
    cloudEnabled: Boolean,
    selfCloudFileName: String,
    onLoadCloudDevices: suspend () -> List<CloudDeviceItem>,
    onDeleteCloudDevice: suspend (String) -> Boolean,
    webdavUrl: String,
    webdavUser: String,
    webdavPass: String,
    isWebdavSyncing: Boolean,
    lastWebdavSyncAt: Long,
    onDismiss: () -> Unit,
    onSaveLanManual: (String, String) -> Unit,
    onSelectQuality: (Int) -> Unit,
    onFullResync: () -> Unit,
    onViewUnmatched: () -> Unit,
    onRotateShareKey: () -> Unit,
    onRunWebdav: (String, String, String) -> Unit,
    onOpenDesktopReleases: () -> Unit,
    onOpenRelayGuide: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var urlDraft by remember(lanUrl) { mutableStateOf(lanUrl) }
    var tokenDraft by remember(lanToken) { mutableStateOf(lanToken) }
    var davUrlDraft by remember(webdavUrl) { mutableStateOf(webdavUrl) }
    var davUserDraft by remember(webdavUser) { mutableStateOf(webdavUser) }
    var davPassDraft by remember(webdavPass) { mutableStateOf(webdavPass) }
    var roomDevices by remember { mutableStateOf<List<CloudDeviceItem>>(emptyList()) }
    var devicesLoading by remember { mutableStateOf(false) }
    var devicesError by remember { mutableStateOf<String?>(null) }
    var deletingFile by remember { mutableStateOf<String?>(null) }

    fun reloadDevices() {
        if (!cloudEnabled) return
        scope.launch {
            devicesLoading = true
            devicesError = null
            runCatching { onLoadCloudDevices() }
                .onSuccess { roomDevices = it }
                .onFailure { devicesError = it.message ?: it.javaClass.simpleName }
            devicesLoading = false
        }
    }

    LaunchedEffect(cloudEnabled) {
        if (cloudEnabled) reloadDevices()
    }

    val qualityOptions = listOf(
        0 to stringResource(MR.strings.mienna_quality_original),
        1600 to stringResource(MR.strings.mienna_quality_1600),
        1280 to stringResource(MR.strings.mienna_quality_1280),
        960 to stringResource(MR.strings.mienna_quality_960),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.mienna_advanced_toggle)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 手动局域网连接
                Text(
                    text = stringResource(MR.strings.mienna_tab_lan),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_base_url)) },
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { onSaveLanManual(urlDraft, tokenDraft) },
                        enabled = urlDraft.isNotBlank() && tokenDraft.isNotBlank() && !isLanBusy,
                    ) {
                        Text(text = stringResource(MR.strings.mienna_test_connection))
                    }
                    if (isLanPaired) {
                        OutlinedButton(
                            onClick = onFullResync,
                            enabled = !isLanBusy,
                        ) {
                            Text(text = stringResource(MR.strings.mienna_full_resync))
                        }
                    }
                }

                // 图流画质
                Text(
                    text = stringResource(MR.strings.mienna_mobile_max_width),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    qualityOptions.forEach { (width, label) ->
                        val selected = mobileMaxWidth == width
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectQuality(width) },
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRotateShareKey) {
                        Text(text = stringResource(MR.strings.mienna_share_rotate_token))
                    }
                    if (unmatchedCount > 0) {
                        OutlinedButton(onClick = onViewUnmatched) {
                            Text(text = stringResource(MR.strings.mienna_unmatched_count, unmatchedCount))
                        }
                    }
                }

                if (cloudEnabled) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(MR.strings.mienna_room_devices),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        IconButton(
                            onClick = { reloadDevices() },
                            enabled = !devicesLoading,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (!devicesError.isNullOrBlank()) {
                        Text(
                            text = devicesError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    for (dev in roomDevices) {
                        val isSelf = dev.filename == selfCloudFileName
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = dev.filename.removeSuffix(".json.gz") +
                                        if (isSelf) " (${stringResource(MR.strings.mienna_device_self)})" else "",
                                    style = MaterialTheme.typography.bodySmall,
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
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!isSelf) {
                                IconButton(
                                    enabled = deletingFile != dev.filename,
                                    onClick = {
                                        scope.launch {
                                            deletingFile = dev.filename
                                            devicesError = null
                                            runCatching { onDeleteCloudDevice(dev.filename) }
                                                .onSuccess {
                                                    roomDevices = roomDevices.filterNot { it.filename == dev.filename }
                                                }
                                                .onFailure {
                                                    devicesError = it.message ?: it.javaClass.simpleName
                                                }
                                            deletingFile = null
                                        }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                // WebDAV 备用
                Text(
                    text = stringResource(MR.strings.mienna_group_relay),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = davUrlDraft,
                    onValueChange = { davUrlDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_webdav_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = davUserDraft,
                    onValueChange = { davUserDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_webdav_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = davPassDraft,
                    onValueChange = { davPassDraft = it },
                    label = { Text(text = stringResource(MR.strings.mienna_webdav_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = { onRunWebdav(davUrlDraft, davUserDraft, davPassDraft) },
                        enabled = davUrlDraft.isNotBlank() && !isWebdavSyncing,
                    ) {
                        Text(
                            text = if (isWebdavSyncing) {
                                stringResource(MR.strings.mienna_syncing)
                            } else {
                                stringResource(MR.strings.mienna_webdav_sync_now)
                            },
                        )
                    }
                    if (lastWebdavSyncAt > 0L) {
                        Text(
                            text = relativeTimeSpanString(lastWebdavSyncAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HorizontalDivider()

                // 获取 Mienna 相关链接
                Text(
                    text = stringResource(MR.strings.mienna_companion_download_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenDesktopReleases) {
                        Text(text = stringResource(MR.strings.mienna_link_desktop_releases))
                    }
                    OutlinedButton(onClick = onOpenRelayGuide) {
                        Text(text = stringResource(MR.strings.mienna_link_relay_guide))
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
}
