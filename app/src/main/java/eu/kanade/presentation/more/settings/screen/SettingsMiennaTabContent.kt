package eu.kanade.presentation.more.settings.screen

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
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
import eu.kanade.tachiyomi.data.mienna.MiennaLanFailureKind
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
internal fun SyncModeSegmentedSwitch(
    selected: SyncTab,
    cloudActive: Boolean,
    lanActive: Boolean,
    onSelect: (SyncTab) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SegmentTabButton(
                label = stringResource(MR.strings.mienna_tab_lan),
                icon = Icons.Outlined.Wifi,
                selected = selected == SyncTab.LAN,
                hasDot = lanActive,
                onClick = { onSelect(SyncTab.LAN) },
                modifier = Modifier.weight(1f),
            )
            SegmentTabButton(
                label = stringResource(MR.strings.mienna_tab_cloud),
                icon = Icons.Outlined.Cloud,
                selected = selected == SyncTab.CLOUD,
                hasDot = cloudActive,
                onClick = { onSelect(SyncTab.CLOUD) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SegmentTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    hasDot: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val fg = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = fg,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
        if (hasDot) {
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiary),
            )
        }
    }
}

@Composable
internal fun LivePulseIndicator(
    active: Boolean,
    syncing: Boolean,
    pending: Boolean = false,
    hasError: Boolean = false,
) {
    if (syncing) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.primary,
        )
        return
    }
    if (hasError) {
        Box(
            modifier = Modifier.size(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error),
            )
        }
        return
    }
    if (pending) {
        Box(
            modifier = Modifier.size(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondary),
            )
        }
        return
    }
    if (!active) {
        Box(
            modifier = Modifier
                .size(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        }
        return
    }
    val dotColor = MaterialTheme.colorScheme.tertiary
    Box(
        modifier = Modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
    }
}

@Composable
internal fun CloudSyncTabContent(
    enabled: Boolean,
    isSyncing: Boolean,
    pendingSync: Boolean,
    lastError: String,
    lastSyncAt: Long,
    urlDraft: String,
    onUrlChange: (String) -> Unit,
    passDraft: String,
    onPassChange: (String) -> Unit,
    showPass: Boolean,
    onToggleShowPass: () -> Unit,
    canSync: Boolean,
    canCancel: Boolean,
    onSyncNow: () -> Unit,
    onCancelSync: () -> Unit,
    onDisable: () -> Unit,
    onScanQr: () -> Unit,
    onImportCode: () -> Unit,
    onOpenRelayGuide: () -> Unit,
) {
    val hasError = lastError.isNotBlank()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 运行状态卡
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        LivePulseIndicator(
                            active = enabled,
                            syncing = isSyncing,
                            pending = pendingSync,
                            hasError = hasError,
                        )
                        Column {
                            Text(
                                text = when {
                                    isSyncing -> stringResource(MR.strings.mienna_syncing)
                                    hasError -> stringResource(MR.strings.mienna_status_error)
                                    pendingSync -> stringResource(MR.strings.mienna_status_pending)
                                    enabled -> stringResource(MR.strings.mienna_status_synced)
                                    else -> stringResource(MR.strings.mienna_status_off)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (!isSyncing) {
                                val sub = when {
                                    pendingSync -> stringResource(MR.strings.mienna_status_pending_hint)
                                    lastSyncAt > 0L -> relativeTimeSpanString(lastSyncAt)
                                    else -> null
                                }
                                if (sub != null) {
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (enabled && !isSyncing) {
                            TextButton(onClick = onDisable) {
                                Text(text = stringResource(MR.strings.mienna_cloud_disable))
                            }
                        }
                        if (canCancel) {
                            FilledTonalButton(
                                onClick = onCancelSync,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text(text = stringResource(MR.strings.action_cancel))
                            }
                        } else {
                            Button(
                                onClick = onSyncNow,
                                enabled = canSync,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text(text = stringResource(MR.strings.mienna_sync_now))
                            }
                        }
                    }
                }

                if (hasError && !isSyncing) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = lastError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }

        // 服务器与口令配置卡
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = onUrlChange,
                    label = { Text(text = stringResource(MR.strings.mienna_cloud_url)) },
                    placeholder = { Text(text = "https://IP:端口#pin=…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = passDraft,
                    onValueChange = onPassChange,
                    label = { Text(text = stringResource(MR.strings.mienna_cloud_passphrase)) },
                    singleLine = true,
                    visualTransformation = if (showPass) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = onToggleShowPass) {
                            Icon(
                                imageVector = if (showPass) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onScanQr,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(text = stringResource(MR.strings.mienna_scan_qr))
                    }
                    OutlinedButton(
                        onClick = onImportCode,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(text = stringResource(MR.strings.mienna_paste_cloud_code))
                    }
                }
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    TextButton(
                        onClick = onOpenRelayGuide,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.mienna_link_relay_guide),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }

        Text(
            text = stringResource(MR.strings.mienna_cloud_footnote),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
        )
    }
}

@Composable
internal fun LanSyncTabContent(
    isPaired: Boolean,
    lanOnline: Boolean,
    lanFailureKind: MiennaLanFailureKind?,
    isCheckingLan: Boolean,
    deviceName: String,
    baseUrl: String,
    isSyncing: Boolean,
    lastSyncAt: Long,
    shareRunning: Boolean,
    shareUrl: String,
    showDownloadDesktopHint: Boolean,
    onScanQr: () -> Unit,
    onPastePairCode: () -> Unit,
    onOpenLibrary: () -> Unit,
    onSyncLan: () -> Unit,
    onRefreshProbe: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleShare: (Boolean) -> Unit,
    onCopyShareCode: () -> Unit,
    onDownloadDesktop: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 卡片 1：连接电脑端 Mienna
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        LivePulseIndicator(
                            active = isPaired && lanOnline,
                            syncing = isSyncing || isCheckingLan,
                        )
                        Column {
                            Text(
                                text = if (isPaired) deviceName else stringResource(MR.strings.mienna_connect_desktop),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isPaired) {
                                Text(
                                    text = when {
                                        isCheckingLan -> stringResource(MR.strings.mienna_status_checking)
                                        !lanOnline -> when (lanFailureKind) {
                                            MiennaLanFailureKind.NO_WIFI ->
                                                stringResource(MR.strings.mienna_status_offline_no_wifi)
                                            MiennaLanFailureKind.TIMEOUT ->
                                                stringResource(MR.strings.mienna_status_offline_timeout)
                                            MiennaLanFailureKind.UNAUTHORIZED ->
                                                stringResource(MR.strings.mienna_status_offline_unauthorized)
                                            MiennaLanFailureKind.FORBIDDEN_NETWORK ->
                                                stringResource(MR.strings.mienna_status_offline_forbidden)
                                            MiennaLanFailureKind.STREAM_INTERRUPTED ->
                                                stringResource(MR.strings.mienna_status_offline_interrupted)
                                            MiennaLanFailureKind.NO_ROUTE ->
                                                stringResource(MR.strings.mienna_status_offline_unreachable)
                                            MiennaLanFailureKind.INVALID_HOST ->
                                                stringResource(MR.strings.mienna_status_offline_invalid_host)
                                            else -> stringResource(MR.strings.mienna_status_offline)
                                        }
                                        lastSyncAt > 0L -> relativeTimeSpanString(lastSyncAt)
                                        else -> baseUrl
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (isPaired) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onRefreshProbe,
                                enabled = !isCheckingLan && !isSyncing,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = stringResource(MR.strings.mienna_probe_refresh),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = onDisconnect) {
                                Icon(
                                    imageVector = Icons.Outlined.LinkOff,
                                    contentDescription = stringResource(MR.strings.mienna_disconnect),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (isPaired) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onOpenLibrary,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(text = stringResource(MR.strings.mienna_open_pc_library))
                        }
                        FilledTonalButton(
                            onClick = onSyncLan,
                            enabled = !isSyncing,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(text = stringResource(MR.strings.mienna_sync_now))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onScanQr,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(text = stringResource(MR.strings.mienna_scan_qr))
                        }
                        OutlinedButton(
                            onClick = onPastePairCode,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(text = stringResource(MR.strings.mienna_paste_pair_uri))
                        }
                    }
                    if (showDownloadDesktopHint) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            TextButton(
                                onClick = onDownloadDesktop,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(MR.strings.mienna_download_desktop_hint),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 卡片 2：共享本机书库给电脑
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        LivePulseIndicator(active = shareRunning, syncing = false)
                        Column {
                            Text(
                                text = stringResource(MR.strings.mienna_group_share_phone),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (shareRunning) {
                                Text(
                                    text = stringResource(MR.strings.mienna_share_waiting, shareUrl),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Switch(
                        checked = shareRunning,
                        onCheckedChange = onToggleShare,
                    )
                }

                AnimatedVisibility(visible = shareRunning) {
                    OutlinedButton(
                        onClick = onCopyShareCode,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(text = stringResource(MR.strings.mienna_share_copy_pair))
                    }
                }
            }
        }

        Text(
            text = stringResource(MR.strings.mienna_lan_footnote),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
        )
    }
}
