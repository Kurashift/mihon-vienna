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

private enum class SyncTab {
    LAN,
    CLOUD,
}

object SettingsMiennaScreen : SearchableSettings {

    private val pendingAutoVerify = AtomicBoolean(false)
    private val pendingAutoCloudSync = AtomicBoolean(false)

    fun requestAutoVerifyOnOpen() {
        pendingAutoVerify.set(true)
    }

    fun requestAutoCloudSyncOnOpen() {
        pendingAutoCloudSync.set(true)
    }

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_mienna_pc

    /** 供设置搜索建立索引（本页主体已重构为自定义卡片界面）。 */
    @Composable
    override fun getPreferences(): List<Preference> = listOf(
        Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.mienna_tab_cloud),
        ),
        Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.mienna_tab_lan),
        ),
    )

    @Composable
    override fun Content() {
        val preferences = remember { Injekt.get<MiennaPreferences>() }
        val syncService = remember { Injekt.get<MiennaSyncService>() }
        val lanServer = remember { Injekt.get<MiennaLanServer>() }
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current
        val navigator = LocalNavigator.currentOrThrow
        val handleBack = LocalBackPress.current
        val scope = rememberCoroutineScope()

        val activeChannel by syncService.activeSyncChannel.collectAsState()
        val shareState by lanServer.state.collectAsState()
        val baseUrl by preferences.baseUrl.collectAsState()
        val bearerToken by preferences.bearerToken.collectAsState()
        val deviceName by preferences.deviceName.collectAsState()
        val lastSyncAt by preferences.lastSyncAt.collectAsState()
        val lastUnmatchedReport by preferences.lastUnmatchedReport.collectAsState()
        val mobileMaxWidth by preferences.mobileMaxWidth.collectAsState()

        val cloudEnabled by preferences.cloudRelayEnabled.collectAsState()
        val cloudUrlPref by preferences.cloudRelayUrl.collectAsState()
        val cloudPassPref by preferences.cloudRelayPassphrase.collectAsState()
        val lastCloudSyncAt by preferences.lastCloudSyncAt.collectAsState()
        val cloudPendingChanges by preferences.cloudPendingLocalChanges.collectAsState()
        val cloudLastError by preferences.cloudLastError.collectAsState()

        val webdavUrlPref by preferences.webdavUrl.collectAsState()
        val webdavUserPref by preferences.webdavUsername.collectAsState()
        val webdavPassPref by preferences.webdavPassword.collectAsState()
        val lastRelaySyncAt by preferences.lastRelaySyncAt.collectAsState()

        val isLanPaired = baseUrl.isNotBlank() && bearerToken.isNotBlank()
        var cloudUrlDraft by remember(cloudUrlPref) { mutableStateOf(cloudUrlPref) }
        var cloudPassDraft by remember(cloudPassPref) { mutableStateOf(cloudPassPref) }
        var showCloudPass by remember { mutableStateOf(false) }

        val isCloudInputReady = cloudUrlDraft.trim().isNotEmpty() && cloudPassDraft.trim().length >= 4
        val isCloudSyncing = activeChannel == MiennaSyncChannel.CLOUD
        val isLanSyncing = activeChannel == MiennaSyncChannel.LAN
        val isWebdavSyncing = activeChannel == MiennaSyncChannel.WEBDAV

        var activeTab by remember {
            mutableStateOf(
                if (cloudEnabled && !isLanPaired && !shareState.running) SyncTab.CLOUD else SyncTab.LAN,
            )
        }
        var isTestingLan by remember { mutableStateOf(false) }
        var showLanPairDialog by remember { mutableStateOf(false) }
        var showCloudCodeDialog by remember { mutableStateOf(false) }
        var showQrScanner by remember { mutableStateOf(false) }
        var showAdvancedDialog by remember { mutableStateOf(false) }
        var showUnmatchedDialog by remember { mutableStateOf(false) }

        val cameraPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (granted) {
                showQrScanner = true
            } else {
                context.toast(MR.strings.mienna_camera_permission_denied)
            }
        }

        fun openQrScanner() {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                showQrScanner = true
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        fun runVerifyLan() {
            if (isTestingLan || !preferences.isConfigured()) return
            scope.launch {
                isTestingLan = true
                runCatching { syncService.verifyPair() }
                    .onSuccess { res ->
                        context.toast(context.stringResource(MR.strings.mienna_connected_to, res.deviceName))
                    }
                    .onFailure { err ->
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_connection_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                        )
                    }
                isTestingLan = false
            }
        }

        fun runLanSync(fullResync: Boolean) {
            if (isLanSyncing || !preferences.isConfigured()) return
            scope.launch {
                runCatching { syncService.syncBidirectional(fullResync = fullResync) }
                    .onSuccess { report ->
                        val pushed =
                            report.pushedWorksApplied + report.pushedChaptersApplied + report.pushedMarksApplied
                        val pulled =
                            report.pulledWorksUpdated + report.pulledChaptersUpdated + report.pulledMarksUpdated
                        context.toast(context.stringResource(MR.strings.mienna_sync_done, pushed, pulled))
                    }
                    .onFailure { err ->
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_sync_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                        )
                    }
            }
        }

        fun runCloudSync() {
            val normalizedUrl = MiennaPairUriParser.normalizeBaseUrl(cloudUrlDraft)
            val trimmedPass = cloudPassDraft.trim()
            if (isCloudSyncing || normalizedUrl.isEmpty() || trimmedPass.length < 4) return
            preferences.cloudRelayUrl.set(normalizedUrl)
            preferences.cloudRelayPassphrase.set(trimmedPass)
            scope.launch {
                runCatching { syncService.syncViaCloudRelay(forceCheckLocal = true) }
                    .onSuccess { report ->
                        val pulled =
                            report.pulledWorksUpdated + report.pulledChaptersUpdated + report.pulledMarksUpdated
                        if (report.skippedUpload && pulled == 0) {
                            context.toast(MR.strings.mienna_sync_up_to_date)
                        } else {
                            context.toast(
                                context.stringResource(
                                    MR.strings.mienna_sync_done,
                                    report.pushedChaptersApplied,
                                    pulled,
                                ),
                            )
                        }
                    }
                    .onFailure { err ->
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_sync_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                        )
                    }
            }
        }

        fun runWebdavSync() {
            if (isWebdavSyncing || !preferences.isWebdavConfigured()) return
            scope.launch {
                runCatching { syncService.syncViaWebdavRelay() }
                    .onSuccess { report ->
                        val pulled =
                            report.pulledWorksUpdated + report.pulledChaptersUpdated + report.pulledMarksUpdated
                        context.toast(
                            context.stringResource(MR.strings.mienna_sync_done, report.pushedChaptersApplied, pulled),
                        )
                    }
                    .onFailure { err ->
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_sync_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                        )
                    }
            }
        }

        LaunchedEffect(isLanPaired) {
            if (isLanPaired && pendingAutoVerify.compareAndSet(true, false)) {
                activeTab = SyncTab.LAN
                runVerifyLan()
            }
        }

        LaunchedEffect(cloudUrlPref, cloudPassPref) {
            if (cloudUrlPref.isNotBlank() &&
                cloudPassPref.trim().length >= 4 &&
                pendingAutoCloudSync.compareAndSet(true, false)
            ) {
                activeTab = SyncTab.CLOUD
                runCloudSync()
            }
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.pref_category_mienna_pc),
                    navigateUp = if (handleBack != null) handleBack::invoke else null,
                    actions = {
                        IconButton(onClick = { uriHandler.openUri(MiennaPreferences.MIENNA_PC_RELEASES_URL) }) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = stringResource(MR.strings.mienna_companion_download_title),
                            )
                        }
                        IconButton(onClick = { showAdvancedDialog = true }) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = stringResource(MR.strings.mienna_advanced_toggle),
                            )
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SyncModeSegmentedSwitch(
                    selected = activeTab,
                    cloudActive = cloudEnabled,
                    lanActive = isLanPaired || shareState.running,
                    onSelect = { activeTab = it },
                )

                AnimatedContent(
                    targetState = activeTab,
                    label = "sync-tab-content",
                ) { tab ->
                    when (tab) {
                        SyncTab.CLOUD -> CloudSyncTabContent(
                            enabled = cloudEnabled,
                            isSyncing = isCloudSyncing,
                            pendingSync = cloudEnabled && cloudPendingChanges,
                            lastError = if (cloudEnabled) cloudLastError else "",
                            lastSyncAt = lastCloudSyncAt,
                            urlDraft = cloudUrlDraft,
                            onUrlChange = { cloudUrlDraft = it },
                            passDraft = cloudPassDraft,
                            onPassChange = { cloudPassDraft = it },
                            showPass = showCloudPass,
                            onToggleShowPass = { showCloudPass = !showCloudPass },
                            canSync = isCloudInputReady && !isCloudSyncing,
                            onSyncNow = ::runCloudSync,
                            onDisable = {
                                preferences.cloudRelayEnabled.set(false)
                                preferences.cloudLastError.set("")
                                context.toast(MR.strings.mienna_cloud_disabled)
                            },
                            onScanQr = ::openQrScanner,
                            onImportCode = { showCloudCodeDialog = true },
                        )

                        SyncTab.LAN -> LanSyncTabContent(
                            isPaired = isLanPaired,
                            deviceName = deviceName.ifBlank { "Mienna" },
                            baseUrl = baseUrl,
                            isSyncing = isLanSyncing,
                            lastSyncAt = lastSyncAt,
                            shareRunning = shareState.running,
                            shareUrl = shareState.baseUrl,
                            onScanQr = ::openQrScanner,
                            onPastePairCode = { showLanPairDialog = true },
                            onOpenLibrary = {
                                (navigator.parent ?: navigator).push(BrowseSourceScreen(MiennaLanSource.ID, null))
                            },
                            onSyncLan = { runLanSync(fullResync = false) },
                            onDisconnect = {
                                preferences.clearPairing()
                                context.toast(MR.strings.mienna_unpaired)
                            },
                            onToggleShare = { checked ->
                                if (checked) {
                                    MiennaLanShareService.start(context)
                                } else {
                                    MiennaLanShareService.stop(context)
                                }
                            },
                            onCopyShareCode = {
                                val host = if (shareState.running) {
                                    shareState.hostIp
                                } else {
                                    MiennaPreferences.detectLocalLanIp()
                                }
                                val name = Build.MODEL?.trim().takeUnless { it.isNullOrEmpty() } ?: "Mihon"
                                val uri = preferences.buildPhonePairUri(host, name)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("mienna-phone-pair", uri))
                                context.toast(MR.strings.mienna_share_copied)
                            },
                        )
                    }
                }
            }
        }

        if (showQrScanner) {
            MiennaQrScannerDialog(
                onDismiss = { showQrScanner = false },
                onResult = { raw ->
                    showQrScanner = false
                    val cloudParsed = MiennaPairUriParser.parseCloudShareUri(raw)
                    if (cloudParsed != null) {
                        preferences.applyCloudConfig(cloudParsed)
                        cloudUrlDraft = cloudParsed.baseUrl
                        cloudPassDraft = cloudParsed.passphrase
                        activeTab = SyncTab.CLOUD
                        context.toast(MR.strings.mienna_cloud_applied)
                        runCloudSync()
                        return@MiennaQrScannerDialog
                    }
                    val lanParsed = MiennaPairUriParser.parse(raw)
                    if (lanParsed != null) {
                        preferences.applyPairConfig(lanParsed)
                        activeTab = SyncTab.LAN
                        runVerifyLan()
                        return@MiennaQrScannerDialog
                    }
                    context.toast(MR.strings.mienna_pair_uri_invalid)
                },
            )
        }

        if (showCloudCodeDialog) {
            SingleCodeInputDialog(
                title = stringResource(MR.strings.mienna_paste_cloud_code),
                placeholder = stringResource(MR.strings.mienna_paste_cloud_code_hint),
                onDismiss = { showCloudCodeDialog = false },
                onConfirm = { raw ->
                    val parsed = MiennaPairUriParser.parseCloudShareUri(raw)
                    if (parsed == null) {
                        context.toast(MR.strings.mienna_pair_uri_invalid)
                    } else {
                        preferences.applyCloudConfig(parsed)
                        cloudUrlDraft = parsed.baseUrl
                        cloudPassDraft = parsed.passphrase
                        showCloudCodeDialog = false
                        context.toast(MR.strings.mienna_cloud_applied)
                        runCloudSync()
                    }
                },
            )
        }

        if (showLanPairDialog) {
            SingleCodeInputDialog(
                title = stringResource(MR.strings.mienna_paste_pair_uri),
                placeholder = stringResource(MR.strings.mienna_paste_pair_uri_hint),
                onDismiss = { showLanPairDialog = false },
                onConfirm = { raw ->
                    val parsed = MiennaPairUriParser.parse(raw)
                    if (parsed == null) {
                        context.toast(MR.strings.mienna_pair_uri_invalid)
                    } else {
                        preferences.applyPairConfig(parsed)
                        showLanPairDialog = false
                        runVerifyLan()
                    }
                },
            )
        }

        if (showAdvancedDialog) {
            val selfFileName = remember {
                "${MiennaSyncMapper.sanitizeFilename(preferences.getOrCreateClientId())}.json.gz"
            }
            AdvancedSyncDialog(
                lanUrl = baseUrl,
                lanToken = bearerToken,
                mobileMaxWidth = mobileMaxWidth,
                isLanPaired = isLanPaired,
                isLanBusy = isLanSyncing || isTestingLan,
                unmatchedCount = lastUnmatchedReport.lines().count { it.isNotBlank() },
                cloudEnabled = cloudEnabled && cloudUrlPref.isNotBlank() && cloudPassPref.trim().length >= 4,
                selfCloudFileName = selfFileName,
                onLoadCloudDevices = { syncService.listCloudRoomDevices() },
                onDeleteCloudDevice = { fname -> syncService.deleteCloudRoomDevice(fname) },
                webdavUrl = webdavUrlPref,
                webdavUser = webdavUserPref,
                webdavPass = webdavPassPref,
                isWebdavSyncing = isWebdavSyncing,
                lastWebdavSyncAt = lastRelaySyncAt,
                onDismiss = { showAdvancedDialog = false },
                onSaveLanManual = { url, token ->
                    preferences.baseUrl.set(MiennaPairUriParser.normalizeBaseUrl(url))
                    preferences.bearerToken.set(token.trim())
                    runVerifyLan()
                },
                onSelectQuality = { preferences.mobileMaxWidth.set(it) },
                onFullResync = {
                    showAdvancedDialog = false
                    runLanSync(fullResync = true)
                },
                onViewUnmatched = {
                    showAdvancedDialog = false
                    showUnmatchedDialog = true
                },
                onRotateShareKey = {
                    preferences.rotateShareToken()
                    context.toast(MR.strings.mienna_share_token_rotated)
                },
                onRunWebdav = { url, user, pass ->
                    preferences.webdavUrl.set(url.trim())
                    preferences.webdavUsername.set(user.trim())
                    preferences.webdavPassword.set(pass)
                    runWebdavSync()
                },
            )
        }

        if (showUnmatchedDialog) {
            AlertDialog(
                onDismissRequest = { showUnmatchedDialog = false },
                title = { Text(text = stringResource(MR.strings.mienna_unmatched_paths)) },
                text = {
                    Text(
                        text = lastUnmatchedReport.ifBlank { stringResource(MR.strings.mienna_unmatched_none) },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showUnmatchedDialog = false }) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
    }
}

@Composable
private fun SyncModeSegmentedSwitch(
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
private fun LivePulseIndicator(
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
    val transition = rememberInfiniteTransition(label = "cloud-pulse")
    val ringScale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse-scale",
    )
    val ringAlpha by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse-alpha",
    )
    val dotColor = MaterialTheme.colorScheme.tertiary
    Box(
        modifier = Modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .scale(ringScale)
                .clip(CircleShape)
                .background(dotColor.copy(alpha = ringAlpha)),
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
    }
}

@Composable
private fun CloudSyncTabContent(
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
    onSyncNow: () -> Unit,
    onDisable: () -> Unit,
    onScanQr: () -> Unit,
    onImportCode: () -> Unit,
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
                        Button(
                            onClick = onSyncNow,
                            enabled = canSync,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(text = stringResource(MR.strings.mienna_sync_now))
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
private fun LanSyncTabContent(
    isPaired: Boolean,
    deviceName: String,
    baseUrl: String,
    isSyncing: Boolean,
    lastSyncAt: Long,
    shareRunning: Boolean,
    shareUrl: String,
    onScanQr: () -> Unit,
    onPastePairCode: () -> Unit,
    onOpenLibrary: () -> Unit,
    onSyncLan: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleShare: (Boolean) -> Unit,
    onCopyShareCode: () -> Unit,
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
                        LivePulseIndicator(active = isPaired, syncing = isSyncing)
                        Column {
                            Text(
                                text = if (isPaired) deviceName else stringResource(MR.strings.mienna_connect_desktop),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isPaired) {
                                Text(
                                    text = if (lastSyncAt > 0L) {
                                        relativeTimeSpanString(lastSyncAt)
                                    } else {
                                        baseUrl
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (isPaired) {
                        IconButton(onClick = onDisconnect) {
                            Icon(
                                imageVector = Icons.Outlined.LinkOff,
                                contentDescription = stringResource(MR.strings.mienna_disconnect),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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
                                    text = shareUrl,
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

                OutlinedButton(
                    onClick = onCopyShareCode,
                    modifier = Modifier.fillMaxWidth(),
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

@Composable
private fun SingleCodeInputDialog(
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
private fun AdvancedSyncDialog(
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
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
