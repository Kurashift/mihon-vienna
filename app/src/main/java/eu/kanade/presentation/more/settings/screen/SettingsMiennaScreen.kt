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
import eu.kanade.tachiyomi.data.mienna.MiennaLanError
import eu.kanade.tachiyomi.data.mienna.MiennaLanFailureKind
import eu.kanade.tachiyomi.data.mienna.MiennaLanProbeResult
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

internal enum class SyncTab {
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

        val cloudEnabled by preferences.cloudRelayEnabled.collectAsState()
        val cloudUrlPref by preferences.cloudRelayUrl.collectAsState()
        val cloudPassPref by preferences.cloudRelayPassphrase.collectAsState()
        val lastCloudSyncAt by preferences.lastCloudSyncAt.collectAsState()
        val cloudPendingChanges by preferences.cloudPendingLocalChanges.collectAsState()
        val cloudLastError by preferences.cloudLastError.collectAsState()
        val hasUsedDesktop by preferences.hasUsedDesktopCompanion.collectAsState()

        val isLanPaired = baseUrl.isNotBlank() && bearerToken.isNotBlank()
        val showDownloadDesktopHint = !isLanPaired &&
            !hasUsedDesktop &&
            lastSyncAt <= 0L &&
            lastCloudSyncAt <= 0L &&
            !cloudEnabled
        var cloudUrlDraft by remember(cloudUrlPref) { mutableStateOf(cloudUrlPref) }
        var cloudPassDraft by remember(cloudPassPref) { mutableStateOf(cloudPassPref) }
        var showCloudPass by remember { mutableStateOf(false) }

        val isCloudInputReady = cloudUrlDraft.trim().isNotEmpty() && cloudPassDraft.trim().length >= 4
        val isCloudSyncing = activeChannel == MiennaSyncChannel.CLOUD
        val isLanSyncing = activeChannel == MiennaSyncChannel.LAN
        val cloudDraftChanged =
            MiennaPairUriParser.normalizeBaseUrl(cloudUrlDraft) !=
                MiennaPairUriParser.normalizeBaseUrl(cloudUrlPref) ||
                cloudPassDraft.trim() != cloudPassPref.trim()

        var activeTab by remember {
            mutableStateOf(
                if (cloudEnabled && !isLanPaired && !shareState.running) SyncTab.CLOUD else SyncTab.LAN,
            )
        }
        var isTestingLan by remember { mutableStateOf(false) }
        var isProbingLan by remember(isLanPaired, baseUrl, bearerToken) { mutableStateOf(isLanPaired) }
        var lanProbe by remember(isLanPaired, baseUrl, bearerToken) {
            mutableStateOf<MiennaLanProbeResult?>(null)
        }
        val lanOnline = lanProbe?.online == true
        var showLanPairDialog by remember { mutableStateOf(false) }
        var showCloudCodeDialog by remember { mutableStateOf(false) }
        var showQrScanner by remember { mutableStateOf(false) }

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

        fun runProbeLan() {
            if (!preferences.isConfigured()) {
                isProbingLan = false
                lanProbe = null
                return
            }
            scope.launch {
                isProbingLan = true
                lanProbe = runCatching { syncService.probeLanStatus() }.getOrElse { err ->
                    val kind = MiennaLanError.classifySingle(err)
                    MiennaLanProbeResult(
                        online = false,
                        failureKind = kind,
                        detailMessage = MiennaLanError.toUserMessage(err),
                    )
                }
                isProbingLan = false
            }
        }

        fun runVerifyLan() {
            if (isTestingLan || !preferences.isConfigured()) return
            scope.launch {
                isTestingLan = true
                isProbingLan = true
                runCatching { syncService.verifyPair() }
                    .onSuccess { res ->
                        lanProbe = MiennaLanProbeResult.ONLINE
                        context.toast(context.stringResource(MR.strings.mienna_connected_to, res.deviceName))
                    }
                    .onFailure { err ->
                        val kind = MiennaLanError.classifySingle(err)
                        val friendly = MiennaLanError.toUserMessage(err)
                        lanProbe = MiennaLanProbeResult(
                            online = false,
                            failureKind = kind,
                            detailMessage = friendly,
                        )
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_connection_failed,
                                friendly,
                            ),
                        )
                    }
                isProbingLan = false
                isTestingLan = false
            }
        }

        fun runLanSync(fullResync: Boolean) {
            if (isLanSyncing || !preferences.isConfigured()) return
            scope.launch {
                runCatching { syncService.syncBidirectional(fullResync = fullResync) }
                    .onSuccess { report ->
                        lanProbe = MiennaLanProbeResult.ONLINE
                        val pushed =
                            report.pushedWorksApplied + report.pushedChaptersApplied + report.pushedMarksApplied
                        val pulled =
                            report.pulledWorksUpdated + report.pulledChaptersUpdated + report.pulledMarksUpdated
                        context.toast(context.stringResource(MR.strings.mienna_sync_done, pushed, pulled))
                    }
                    .onFailure { err ->
                        val kind = MiennaLanError.classifySingle(err)
                        val friendly = MiennaLanError.toUserMessage(err)
                        if (kind != MiennaLanFailureKind.SERVER_ERROR) {
                            lanProbe = MiennaLanProbeResult(
                                online = false,
                                failureKind = kind,
                                detailMessage = friendly,
                            )
                        }
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_sync_failed,
                                friendly,
                            ),
                        )
                    }
            }
        }

        fun runCloudSync(
            urlOverride: String? = null,
            passOverride: String? = null,
            interruptExisting: Boolean = false,
        ) {
            val normalizedUrl = MiennaPairUriParser.normalizeBaseUrl(urlOverride ?: cloudUrlDraft)
            val trimmedPass = (passOverride ?: cloudPassDraft).trim()
            if (normalizedUrl.isEmpty() || trimmedPass.length < 4) return
            val configChanged =
                normalizedUrl != MiennaPairUriParser.normalizeBaseUrl(cloudUrlPref) ||
                    trimmedPass != cloudPassPref.trim()
            if (isCloudSyncing && !interruptExisting && !configChanged) return
            if (isCloudSyncing) {
                syncService.cancelActiveCloudSync()
            }
            preferences.cloudRelayUrl.set(normalizedUrl)
            preferences.cloudRelayPassphrase.set(trimmedPass)
            if (configChanged) {
                preferences.cloudLastError.set("")
            }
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
                        if (err is kotlinx.coroutines.CancellationException) return@onFailure
                        context.toast(
                            context.stringResource(
                                MR.strings.mienna_sync_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                        )
                    }
            }
        }

        LaunchedEffect(isLanPaired, baseUrl, bearerToken) {
            if (isLanPaired && pendingAutoVerify.compareAndSet(true, false)) {
                activeTab = SyncTab.LAN
                runVerifyLan()
            } else if (isLanPaired) {
                runProbeLan()
            } else {
                isProbingLan = false
                lanProbe = null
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
                        IconButton(onClick = { navigator.push(SettingsMiennaAdvancedScreen) }) {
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
                    lanActive = (isLanPaired && lanOnline) || shareState.running,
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
                            canSync = isCloudInputReady && (!isCloudSyncing || cloudDraftChanged),
                            canCancel = isCloudSyncing && !cloudDraftChanged,
                            onSyncNow = { runCloudSync(interruptExisting = cloudDraftChanged) },
                            onCancelSync = { syncService.cancelActiveCloudSync() },
                            onDisable = {
                                syncService.cancelActiveCloudSync()
                                preferences.cloudRelayEnabled.set(false)
                                preferences.cloudLastError.set("")
                                context.toast(MR.strings.mienna_cloud_disabled)
                            },
                            onScanQr = ::openQrScanner,
                            onImportCode = { showCloudCodeDialog = true },
                            onOpenRelayGuide = { uriHandler.openUri(MiennaPreferences.RELAY_DEPLOY_GUIDE_URL) },
                        )

                        SyncTab.LAN -> LanSyncTabContent(
                            isPaired = isLanPaired,
                            lanOnline = lanOnline,
                            lanFailureKind = lanProbe?.failureKind,
                            isCheckingLan = isProbingLan || isTestingLan,
                            deviceName = deviceName.ifBlank { "Mienna" },
                            baseUrl = baseUrl,
                            isSyncing = isLanSyncing,
                            lastSyncAt = lastSyncAt,
                            shareRunning = shareState.running,
                            shareUrl = shareState.baseUrl,
                            showDownloadDesktopHint = showDownloadDesktopHint,
                            onScanQr = ::openQrScanner,
                            onPastePairCode = { showLanPairDialog = true },
                            onOpenLibrary = {
                                (navigator.parent ?: navigator).push(BrowseSourceScreen(MiennaLanSource.ID, null))
                            },
                            onSyncLan = { runLanSync(fullResync = false) },
                            onRefreshProbe = ::runProbeLan,
                            onDisconnect = {
                                preferences.clearPairing()
                                lanProbe = null
                                isProbingLan = false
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
                            onDownloadDesktop = { uriHandler.openUri(MiennaPreferences.MIENNA_PC_RELEASES_URL) },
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
                        syncService.cancelActiveCloudSync()
                        preferences.applyCloudConfig(cloudParsed)
                        cloudUrlDraft = cloudParsed.baseUrl
                        cloudPassDraft = cloudParsed.passphrase
                        activeTab = SyncTab.CLOUD
                        context.toast(MR.strings.mienna_cloud_applied)
                        runCloudSync(
                            urlOverride = cloudParsed.baseUrl,
                            passOverride = cloudParsed.passphrase,
                            interruptExisting = true,
                        )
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
                        syncService.cancelActiveCloudSync()
                        preferences.applyCloudConfig(parsed)
                        cloudUrlDraft = parsed.baseUrl
                        cloudPassDraft = parsed.passphrase
                        showCloudCodeDialog = false
                        context.toast(MR.strings.mienna_cloud_applied)
                        runCloudSync(
                            urlOverride = parsed.baseUrl,
                            passOverride = parsed.passphrase,
                            interruptExisting = true,
                        )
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
    }
}
