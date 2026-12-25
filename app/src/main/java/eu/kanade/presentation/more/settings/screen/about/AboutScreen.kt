package eu.kanade.presentation.more.settings.screen.about

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.LogoHeader
import eu.kanade.presentation.more.UpdateBottomSheet
import eu.kanade.presentation.more.settings.widget.PreferenceGroupHeader
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.updater.AppUpdateChecker
import eu.kanade.tachiyomi.data.updater.AppUpdateDownloadService
import eu.kanade.tachiyomi.data.updater.AppUpdateDownloadState
import eu.kanade.tachiyomi.data.updater.AppUpdateProgress
import eu.kanade.tachiyomi.data.updater.AppUpdateState
import eu.kanade.tachiyomi.data.updater.MIENNA_PC_GITHUB_URL
import eu.kanade.tachiyomi.data.updater.PROJECT_GITHUB_URL
import eu.kanade.tachiyomi.data.updater.PROJECT_ISSUES_URL
import eu.kanade.tachiyomi.data.updater.PROJECT_RELEASES_URL
import eu.kanade.tachiyomi.util.CrashLogUtil
import eu.kanade.tachiyomi.util.lang.toDateTimestampString
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isPreviewBuildType
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import mihon.feature.support.SupportUsScreen
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.icons.CustomIcons
import tachiyomi.presentation.core.icons.Github
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Instant

object AboutScreen : Screen() {

    @Composable
    override fun Content() {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current
        val handleBack = LocalBackPress.current
        val navigator = LocalNavigator.currentOrThrow
        var isCheckingUpdates by remember { mutableStateOf(false) }
        var manualUpdateRelease by remember { mutableStateOf<Release?>(null) }
        val hasAppUpdate by AppUpdateState.availableRelease.collectAsState()
        val downloadProgress by AppUpdateDownloadState.progress.collectAsState()
        val basePreferences = remember { Injekt.get<BasePreferences>() }
        val updatePromptEnabled by remember { basePreferences.updatePromptEnabled.changes() }
            .collectAsState(initial = basePreferences.updatePromptEnabled.get())
        val ignoredUpdateVersion by remember { basePreferences.ignoredUpdateVersion.changes() }
            .collectAsState(initial = basePreferences.ignoredUpdateVersion.get())
        val isCurrentReleaseSkipped = hasAppUpdate?.version == ignoredUpdateVersion

        LaunchedEffect(manualUpdateRelease, downloadProgress) {
            if (manualUpdateRelease != null && downloadProgress == AppUpdateProgress.Ready) {
                AppUpdateDownloadState.readyApk?.let { AppUpdateDownloadState.install(context, it) }
            }
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.pref_category_about),
                    navigateUp = if (handleBack != null) handleBack::invoke else null,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            ScrollbarLazyColumn(
                contentPadding = contentPadding,
            ) {
                item {
                    LogoHeader(
                        iconPadding = PaddingValues(vertical = 56.dp),
                    )
                }

                item {
                    PreferenceGroupHeader(title = stringResource(MR.strings.about_section_version))
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.version),
                        subtitle = getVersionName(withBuildDate = true),
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.copy_debug_info),
                        onPreferenceClick = {
                            val deviceInfo = CrashLogUtil(context).getDebugInfo()
                            context.copyToClipboard("Debug information", deviceInfo)
                        },
                    )
                }

                if (updaterEnabled) {
                    item {
                        // One switch, and its state is the answer to "will a dialog appear?":
                        // 不再提示 turns it off for good, 跳过这版 turns it off for that release only,
                        // and turning it back on clears the skip so the next check speaks again.
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.pref_update_prompt),
                            checked = updatePromptEnabled && !isCurrentReleaseSkipped,
                            onCheckedChanged = { enabled ->
                                basePreferences.updatePromptEnabled.set(enabled)
                                if (enabled) basePreferences.ignoredUpdateVersion.set("")
                            },
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.check_for_updates),
                            widget = {
                                if (hasAppUpdate != null && !isCheckingUpdates) {
                                    UpdateAvailableDot()
                                }
                                AnimatedVisibility(visible = isCheckingUpdates) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(28.dp),
                                        strokeWidth = 3.dp,
                                    )
                                }
                            },
                            onPreferenceClick = {
                                if (!isCheckingUpdates) {
                                    scope.launch {
                                        isCheckingUpdates = true

                                        checkVersion(
                                            context = context,
                                            onAvailableUpdate = { result ->
                                                manualUpdateRelease = result.release
                                            },
                                            onFinish = {
                                                isCheckingUpdates = false
                                            },
                                        )
                                    }
                                }
                            },
                        )
                    }
                }

                if (!BuildConfig.DEBUG) {
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.whats_new),
                            onPreferenceClick = { uriHandler.openUri(PROJECT_RELEASES_URL) },
                        )
                    }
                }

                item {
                    PreferenceGroupHeader(title = stringResource(MR.strings.about_section_project))
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.about_mienna_pc),
                        widget = {
                            Icon(
                                imageVector = Icons.Outlined.Computer,
                                tint = MaterialTheme.colorScheme.primary,
                                contentDescription = null,
                            )
                        },
                        onPreferenceClick = { uriHandler.openUri(MIENNA_PC_GITHUB_URL) },
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = "GitHub",
                        widget = {
                            Icon(
                                imageVector = CustomIcons.Github,
                                tint = MaterialTheme.colorScheme.primary,
                                contentDescription = null,
                            )
                        },
                        onPreferenceClick = { uriHandler.openUri(PROJECT_GITHUB_URL) },
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.about_feedback),
                        onPreferenceClick = { uriHandler.openUri(PROJECT_ISSUES_URL) },
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.label_help),
                        onPreferenceClick = { navigator.push(HelpScreen) },
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.support_mihon),
                        onPreferenceClick = { navigator.push(SupportUsScreen()) },
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.licenses),
                        onPreferenceClick = { navigator.push(OpenSourceLicensesScreen()) },
                    )
                }
            }
        }

        manualUpdateRelease?.let { release ->
            UpdateBottomSheet(
                versionName = release.version,
                changelogInfo = release.info,
                progress = downloadProgress,
                showPromptActions = false,
                onPrimary = { AppUpdateDownloadState.startOrInstall(context, release) },
                onCancel = {
                    AppUpdateDownloadService.stop(context)
                    AppUpdateDownloadState.clear()
                },
                onOpenInBrowser = { context.openInBrowser(release.releaseLink) },
                onDismiss = {
                    AppUpdateDownloadState.clear()
                    manualUpdateRelease = null
                },
            )
        }
    }

    @Composable
    private fun UpdateAvailableDot() {
        Spacer(
            modifier = Modifier
                .size(10.dp)
                .background(MaterialTheme.colorScheme.error, CircleShape),
        )
    }

    /**
     * Checks version and shows a user prompt if an update is available.
     */
    private suspend fun checkVersion(
        context: Context,
        onAvailableUpdate: (GetApplicationRelease.Result.NewUpdate) -> Unit,
        onFinish: () -> Unit,
    ) {
        val updateChecker = AppUpdateChecker()
        withUIContext {
            try {
                when (val result = withIOContext { updateChecker.checkForUpdate(forceCheck = true) }) {
                    is GetApplicationRelease.Result.NewUpdate -> {
                        onAvailableUpdate(result)
                    }
                    is GetApplicationRelease.Result.NoNewUpdate -> {
                        context.toast(MR.strings.update_check_no_new_updates)
                    }
                    is GetApplicationRelease.Result.OsTooOld -> {
                        context.toast(MR.strings.update_check_eol)
                    }
                }
            } catch (e: Exception) {
                context.toast(e.message)
                logcat(LogPriority.ERROR, e)
            } finally {
                onFinish()
            }
        }
    }

    fun getVersionName(withBuildDate: Boolean): String {
        return when {
            BuildConfig.DEBUG -> {
                "Debug ${BuildConfig.COMMIT_SHA}".let {
                    if (withBuildDate) {
                        "$it (${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
            isPreviewBuildType -> {
                "Beta r${BuildConfig.COMMIT_COUNT}".let {
                    if (withBuildDate) {
                        "$it (${BuildConfig.COMMIT_SHA}, ${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
            else -> {
                "Stable ${BuildConfig.VERSION_NAME}".let {
                    if (withBuildDate) {
                        "$it (${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
        }
    }

    internal fun getFormattedBuildTime(): String {
        return try {
            Instant.parse(BuildConfig.BUILD_TIME)
                .toLocalDateTime(TimeZone.currentSystemDefault())
                .toDateTimestampString(
                    UiPreferences.dateFormat(
                        Injekt.get<UiPreferences>().dateFormat.get(),
                    ),
                )
        } catch (_: Exception) {
            BuildConfig.BUILD_TIME
        }
    }
}
