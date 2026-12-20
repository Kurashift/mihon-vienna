package eu.kanade.presentation.more.settings.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.mienna.MiennaLanServer
import eu.kanade.tachiyomi.data.mienna.MiennaLanShareService
import eu.kanade.tachiyomi.data.mienna.MiennaPairUriParser
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicBoolean

object SettingsMiennaScreen : SearchableSettings {

    private val pendingAutoVerify = AtomicBoolean(false)

    fun requestAutoVerifyOnOpen() {
        pendingAutoVerify.set(true)
    }

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_mienna_pc

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<MiennaPreferences>() }
        val syncService = remember { Injekt.get<MiennaSyncService>() }
        val lanServer = remember { Injekt.get<MiennaLanServer>() }
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()

        val shareState by lanServer.state.collectAsState()
        val shareToken by preferences.shareToken.collectAsState()
        val baseUrl by preferences.baseUrl.collectAsState()
        val bearerToken by preferences.bearerToken.collectAsState()
        val deviceName by preferences.deviceName.collectAsState()
        val lastSyncAt by preferences.lastSyncAt.collectAsState()
        val lastSyncSummary by preferences.lastSyncSummary.collectAsState()
        val lastUnmatchedReport by preferences.lastUnmatchedReport.collectAsState()

        val webdavUrl by preferences.webdavUrl.collectAsState()
        val webdavUsername by preferences.webdavUsername.collectAsState()
        val webdavPassword by preferences.webdavPassword.collectAsState()
        val lastRelaySyncAt by preferences.lastRelaySyncAt.collectAsState()
        val lastRelaySyncSummary by preferences.lastRelaySyncSummary.collectAsState()

        val isConfigured = baseUrl.isNotBlank() && bearerToken.isNotBlank()
        val isWebdavConfigured = webdavUrl.isNotBlank()

        var isTesting by remember { mutableStateOf(false) }
        var connectionStatus by remember { mutableStateOf<String?>(null) }
        var isSyncing by remember { mutableStateOf(false) }
        var isRelaySyncing by remember { mutableStateOf(false) }
        var showPairDialog by remember { mutableStateOf(false) }
        var showUnmatchedDialog by remember { mutableStateOf(false) }

        fun runVerify() {
            if (isTesting || !preferences.isConfigured()) return
            scope.launch {
                isTesting = true
                connectionStatus = null
                runCatching { syncService.verifyPair() }
                    .onSuccess { res ->
                        val msg = context.stringResource(MR.strings.mienna_connected_to, res.deviceName)
                        connectionStatus = msg
                        context.toast(msg)
                    }
                    .onFailure { err ->
                        val msg = context.stringResource(
                            MR.strings.mienna_connection_failed,
                            err.message ?: err.javaClass.simpleName,
                        )
                        connectionStatus = msg
                        context.toast(msg)
                    }
                isTesting = false
            }
        }

        fun runSync(fullResync: Boolean) {
            if (isSyncing || !preferences.isConfigured()) return
            scope.launch {
                isSyncing = true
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
                isSyncing = false
            }
        }

        fun runRelaySync() {
            if (isRelaySyncing || !preferences.isWebdavConfigured()) return
            scope.launch {
                isRelaySyncing = true
                runCatching { syncService.syncViaWebdavRelay() }
                    .onSuccess { report ->
                        val pushed = report.pushedChaptersApplied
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
                isRelaySyncing = false
            }
        }

        LaunchedEffect(isConfigured) {
            if (isConfigured && pendingAutoVerify.compareAndSet(true, false)) {
                runVerify()
            }
        }

        if (showPairDialog) {
            PairUriInputDialog(
                onDismiss = { showPairDialog = false },
                onConfirm = { raw ->
                    val parsed = MiennaPairUriParser.parse(raw)
                    if (parsed == null) {
                        context.toast(MR.strings.mienna_pair_uri_invalid)
                    } else {
                        preferences.applyPairConfig(parsed)
                        showPairDialog = false
                        runVerify()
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

        val connectionSubtitle = when {
            !isConfigured -> stringResource(MR.strings.mienna_not_paired)
            deviceName.isNotBlank() -> "$deviceName · $baseUrl"
            else -> baseUrl
        }

        val syncSubtitle = when {
            isSyncing -> stringResource(MR.strings.mienna_syncing)
            lastSyncAt > 0L -> listOfNotNull(
                relativeTimeSpanString(lastSyncAt),
                lastSyncSummary.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            else -> stringResource(MR.strings.mienna_never_synced)
        }

        val relaySubtitle = when {
            isRelaySyncing -> stringResource(MR.strings.mienna_syncing)
            lastRelaySyncAt > 0L -> listOfNotNull(
                relativeTimeSpanString(lastRelaySyncAt),
                lastRelaySyncSummary.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            else -> stringResource(MR.strings.mienna_never_synced)
        }

        val tokenSubtitle = if (bearerToken.isBlank()) {
            stringResource(MR.strings.mienna_not_paired)
        } else {
            stringResource(MR.strings.mienna_token_configured, bearerToken.take(6))
        }

        val webdavPassSubtitle = if (webdavPassword.isBlank()) {
            stringResource(MR.strings.mienna_not_paired)
        } else {
            "••••••"
        }

        val unmatchedCount = lastUnmatchedReport.lines().count { it.isNotBlank() }
        val shareStatusSubtitle = when {
            shareState.running -> stringResource(MR.strings.mienna_share_running, shareState.baseUrl)
            shareState.error != null -> shareState.error
            else -> stringResource(MR.strings.mienna_share_stopped)
        }
        val effectiveShareToken = shareToken.ifBlank { preferences.getOrCreateShareToken() }

        return listOf(
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.mienna_group_share_phone),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_share_toggle),
                        subtitle = shareStatusSubtitle,
                        onClick = {
                            if (shareState.running) {
                                MiennaLanShareService.stop(context)
                            } else {
                                MiennaLanShareService.start(context)
                            }
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_share_copy_pair),
                        subtitle = if (shareState.running) {
                            "${shareState.baseUrl} · ${effectiveShareToken.take(6)}…"
                        } else {
                            "mienna-phone://pair?… (${effectiveShareToken.take(6)}…)"
                        },
                        onClick = {
                            val host = if (shareState.running) {
                                shareState.hostIp
                            } else {
                                MiennaPreferences.detectLocalLanIp()
                            }
                            val name = Build.MODEL?.trim().takeUnless { it.isNullOrEmpty() } ?: "Mihon Vienna"
                            val uri = preferences.buildPhonePairUri(host, name)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("mienna-phone-pair", uri))
                            context.toast(MR.strings.mienna_share_copied)
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_share_rotate_token),
                        subtitle = stringResource(MR.strings.mienna_token_configured, effectiveShareToken.take(6)),
                        onClick = {
                            preferences.rotateShareToken()
                            context.toast(MR.strings.mienna_share_token_rotated)
                        },
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.mienna_group_connection),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_open_pc_library),
                        subtitle = connectionSubtitle,
                        enabled = isConfigured,
                        onClick = {
                            (navigator.parent ?: navigator).push(BrowseSourceScreen(MiennaLanSource.ID, null))
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_paste_pair_uri),
                        subtitle = stringResource(MR.strings.mienna_paste_pair_uri_hint),
                        onClick = { showPairDialog = true },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.baseUrl,
                        title = stringResource(MR.strings.mienna_base_url),
                        subtitle = baseUrl.ifBlank { stringResource(MR.strings.mienna_not_paired) },
                        onValueChanged = { raw ->
                            val normalized = MiennaPairUriParser.normalizeBaseUrl(raw)
                            if (normalized != raw) {
                                preferences.baseUrl.set(normalized)
                                false
                            } else {
                                true
                            }
                        },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.bearerToken,
                        title = stringResource(MR.strings.mienna_bearer_token),
                        subtitle = tokenSubtitle,
                        onValueChanged = { raw ->
                            val trimmed = raw.trim()
                            if (trimmed != raw) {
                                preferences.bearerToken.set(trimmed)
                                false
                            } else {
                                true
                            }
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_test_connection),
                        subtitle = when {
                            isTesting -> stringResource(MR.strings.mienna_testing_connection)
                            connectionStatus != null -> connectionStatus
                            else -> null
                        },
                        enabled = isConfigured && !isTesting,
                        onClick = { runVerify() },
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.mienna_group_streaming),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = preferences.mobileMaxWidth,
                        entries = mapOf(
                            0 to stringResource(MR.strings.mienna_quality_original),
                            1600 to stringResource(MR.strings.mienna_quality_1600),
                            1280 to stringResource(MR.strings.mienna_quality_1280),
                            960 to stringResource(MR.strings.mienna_quality_960),
                        ),
                        title = stringResource(MR.strings.mienna_mobile_max_width),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.autoPushProgress,
                        title = stringResource(MR.strings.mienna_auto_push_progress),
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.mienna_group_sync),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_sync_now),
                        subtitle = syncSubtitle,
                        enabled = isConfigured && !isSyncing,
                        onClick = { runSync(fullResync = false) },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_full_resync),
                        enabled = isConfigured && !isSyncing,
                        onClick = { runSync(fullResync = true) },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_unmatched_paths),
                        subtitle = if (unmatchedCount == 0) {
                            stringResource(MR.strings.mienna_unmatched_none)
                        } else {
                            stringResource(MR.strings.mienna_unmatched_count, unmatchedCount)
                        },
                        enabled = unmatchedCount > 0,
                        onClick = { showUnmatchedDialog = true },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_disconnect),
                        enabled = isConfigured && !isSyncing && !isTesting,
                        onClick = {
                            preferences.clearPairing()
                            connectionStatus = null
                            context.toast(MR.strings.mienna_unpaired)
                        },
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.mienna_group_relay),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.webdavUrl,
                        title = stringResource(MR.strings.mienna_webdav_url),
                        subtitle = webdavUrl.ifBlank { stringResource(MR.strings.mienna_not_paired) },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.webdavUsername,
                        title = stringResource(MR.strings.mienna_webdav_username),
                        subtitle = webdavUsername.ifBlank { stringResource(MR.strings.mienna_not_paired) },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.webdavPassword,
                        title = stringResource(MR.strings.mienna_webdav_password),
                        subtitle = webdavPassSubtitle,
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.mienna_webdav_sync_now),
                        subtitle = relaySubtitle,
                        enabled = isWebdavConfigured && !isRelaySyncing,
                        onClick = { runRelaySync() },
                    ),
                ),
            ),
        )
    }
}

@Composable
private fun PairUriInputDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.mienna_paste_pair_uri)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text(text = stringResource(MR.strings.mienna_paste_pair_uri_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(input) }) {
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
