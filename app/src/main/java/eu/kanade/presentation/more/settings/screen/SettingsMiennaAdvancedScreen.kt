package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.mienna.MiennaLanError
import eu.kanade.tachiyomi.data.mienna.MiennaPairUriParser
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.data.mienna.MiennaSyncChannel
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsMiennaAdvancedScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.mienna_advanced_toggle

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<MiennaPreferences>() }
        val syncService = remember { Injekt.get<MiennaSyncService>() }
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current
        val scope = rememberCoroutineScope()

        val activeChannel by syncService.activeSyncChannel.collectAsState()
        val baseUrl by preferences.baseUrl.collectAsState()
        val bearerToken by preferences.bearerToken.collectAsState()
        val lastUnmatchedReport by preferences.lastUnmatchedReport.collectAsState()

        val cloudEnabled by preferences.cloudRelayEnabled.collectAsState()
        val cloudUrlPref by preferences.cloudRelayUrl.collectAsState()
        val cloudPassPref by preferences.cloudRelayPassphrase.collectAsState()

        val webdavUrlPref by preferences.webdavUrl.collectAsState()
        val webdavUserPref by preferences.webdavUsername.collectAsState()
        val webdavPassPref by preferences.webdavPassword.collectAsState()
        val lastRelaySyncAt by preferences.lastRelaySyncAt.collectAsState()

        val isLanPaired = baseUrl.isNotBlank() && bearerToken.isNotBlank()
        val isLanSyncing = activeChannel == MiennaSyncChannel.LAN
        val isWebdavSyncing = activeChannel == MiennaSyncChannel.WEBDAV
        val isCloudReady = cloudEnabled && cloudUrlPref.isNotBlank() && cloudPassPref.trim().length >= 4
        val unmatchedCount = remember(lastUnmatchedReport) {
            lastUnmatchedReport.lines().count { it.isNotBlank() }
        }

        var isTestingLan by remember { mutableStateOf(false) }
        var showManualLanDialog by remember { mutableStateOf(false) }
        var showCloudSnapshotsDialog by remember { mutableStateOf(false) }
        var showWebDavDialog by remember { mutableStateOf(false) }
        var showUnmatchedDialog by remember { mutableStateOf(false) }

        fun runFullResync() {
            if (isLanSyncing || !preferences.isConfigured()) return
            scope.launch {
                runCatching { syncService.syncBidirectional(fullResync = true) }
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
                                MiennaLanError.toUserMessage(err),
                            ),
                        )
                    }
            }
        }

        if (showManualLanDialog) {
            ManualLanConnectDialog(
                initialUrl = baseUrl,
                initialToken = bearerToken,
                isBusy = isLanSyncing || isTestingLan,
                onDismiss = { showManualLanDialog = false },
                onSaveAndTest = { url, token ->
                    preferences.baseUrl.set(MiennaPairUriParser.normalizeBaseUrl(url))
                    preferences.bearerToken.set(token.trim())
                    showManualLanDialog = false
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
                                        MiennaLanError.toUserMessage(err),
                                    ),
                                )
                            }
                        isTestingLan = false
                    }
                },
            )
        }

        if (showCloudSnapshotsDialog) {
            val selfFileName = remember {
                "${MiennaSyncMapper.sanitizeFilename(preferences.getOrCreateClientId())}.json.gz"
            }
            CloudSnapshotsDialog(
                selfCloudFileName = selfFileName,
                onLoadDevices = { syncService.listCloudRoomDevices() },
                onDeleteDevice = { fname -> syncService.deleteCloudRoomDevice(fname) },
                onDismiss = { showCloudSnapshotsDialog = false },
            )
        }

        if (showWebDavDialog) {
            WebDavSyncDialog(
                initialUrl = webdavUrlPref,
                initialUser = webdavUserPref,
                initialPass = webdavPassPref,
                isSyncing = isWebdavSyncing,
                lastSyncAt = lastRelaySyncAt,
                onDismiss = { showWebDavDialog = false },
                onRunSync = { url, user, pass ->
                    preferences.webdavUrl.set(url.trim())
                    preferences.webdavUsername.set(user.trim())
                    preferences.webdavPassword.set(pass)
                    showWebDavDialog = false
                    if (isWebdavSyncing || !preferences.isWebdavConfigured()) return@WebDavSyncDialog
                    scope.launch {
                        runCatching { syncService.syncViaWebdavRelay() }
                            .onSuccess { report ->
                                val pulled =
                                    report.pulledWorksUpdated + report.pulledChaptersUpdated + report.pulledMarksUpdated
                                context.toast(
                                    context.stringResource(
                                        MR.strings.mienna_sync_done,
                                        report.pushedChaptersApplied,
                                        pulled,
                                    ),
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

        val lanItems = buildList<Preference.PreferenceItem<out Any, out Any>> {
            add(
                Preference.PreferenceItem.ListPreference(
                    preference = preferences.mobileMaxWidth,
                    entries = persistentMapOf(
                        0 to stringResource(MR.strings.mienna_quality_original),
                        1600 to stringResource(MR.strings.mienna_quality_1600),
                        1280 to stringResource(MR.strings.mienna_quality_1280),
                        960 to stringResource(MR.strings.mienna_quality_960),
                    ),
                    title = stringResource(MR.strings.mienna_mobile_max_width),
                ),
            )
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.mienna_manual_lan_connect),
                    subtitle = baseUrl.ifBlank { stringResource(MR.strings.mienna_not_configured) },
                    onClick = { showManualLanDialog = true },
                ),
            )
            if (isLanPaired) {
                add(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_full_resync),
                        enabled = !isLanSyncing,
                        onClick = ::runFullResync,
                    ),
                )
            }
            if (unmatchedCount > 0) {
                add(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_unmatched_paths),
                        subtitle = stringResource(MR.strings.mienna_unmatched_count, unmatchedCount),
                        onClick = { showUnmatchedDialog = true },
                    ),
                )
            }
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.mienna_share_rotate_token),
                    onClick = {
                        preferences.rotateShareToken()
                        context.toast(MR.strings.mienna_share_token_rotated)
                    },
                ),
            )
        }

        val webdavSubtitle = when {
            isWebdavSyncing -> stringResource(MR.strings.mienna_syncing)
            webdavUrlPref.isBlank() -> stringResource(MR.strings.mienna_not_configured)
            lastRelaySyncAt > 0L -> "$webdavUrlPref · ${relativeTimeSpanString(lastRelaySyncAt)}"
            else -> webdavUrlPref
        }

        return buildList {
            add(
                Preference.PreferenceGroup(
                    title = stringResource(MR.strings.mienna_tab_lan),
                    preferenceItems = lanItems.toPersistentList(),
                ),
            )
            if (isCloudReady) {
                add(
                    Preference.PreferenceGroup(
                        title = stringResource(MR.strings.mienna_tab_cloud),
                        preferenceItems = listOf(
                            Preference.PreferenceItem.TextPreference(
                                title = stringResource(MR.strings.mienna_room_devices),
                                subtitle = stringResource(MR.strings.mienna_cloud_snapshots_subtitle),
                                onClick = { showCloudSnapshotsDialog = true },
                            ),
                        ).toPersistentList(),
                    ),
                )
            }
            add(
                Preference.PreferenceGroup(
                    title = stringResource(MR.strings.mienna_group_relay),
                    preferenceItems = listOf(
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(MR.strings.mienna_webdav_sync_title),
                            subtitle = webdavSubtitle,
                            onClick = { showWebDavDialog = true },
                        ),
                    ).toPersistentList(),
                ),
            )
            add(
                Preference.PreferenceGroup(
                    title = stringResource(MR.strings.mienna_about_section),
                    preferenceItems = listOf(
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(MR.strings.mienna_companion_download_title),
                            subtitle = stringResource(MR.strings.mienna_link_desktop_releases),
                            onClick = { uriHandler.openUri(MiennaPreferences.MIENNA_PC_RELEASES_URL) },
                        ),
                    ).toPersistentList(),
                ),
            )
        }
    }
}
