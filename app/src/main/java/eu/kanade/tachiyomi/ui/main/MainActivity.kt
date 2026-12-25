package eu.kanade.tachiyomi.ui.main

import android.animation.ValueAnimator
import android.app.SearchManager
import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.util.Consumer
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.interpolator.view.animation.LinearOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.NavigatorDisposeBehavior
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.AppStateBanners
import eu.kanade.presentation.components.BottomNavFabLift
import eu.kanade.presentation.components.DownloadedOnlyBannerBackgroundColor
import eu.kanade.presentation.components.IndexingBannerBackgroundColor
import eu.kanade.presentation.components.LocalDeletionHost
import eu.kanade.presentation.components.ReaderPageDeletionHost
import eu.kanade.presentation.components.UndoPillHost
import eu.kanade.presentation.more.UpdateBottomSheet
import eu.kanade.presentation.more.settings.screen.SettingsMiennaScreen
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.DefaultNavigatorScreenTransition
import eu.kanade.presentation.util.ReturnAnchorTracker
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.AppStartupState
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.toWorkSnapshot
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.mienna.MiennaPairUriParser
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.updater.AppUpdateChecker
import eu.kanade.tachiyomi.data.updater.AppUpdateDownloadService
import eu.kanade.tachiyomi.data.updater.AppUpdateDownloadState
import eu.kanade.tachiyomi.data.updater.AppUpdateProgress
import eu.kanade.tachiyomi.data.updater.AppUpdateState
import eu.kanade.tachiyomi.extension.api.ExtensionApi
import eu.kanade.tachiyomi.ui.audio.AudioDetailScreen
import eu.kanade.tachiyomi.ui.audio.AudioDownloadScreen
import eu.kanade.tachiyomi.ui.audio.AudioDownloadTab
import eu.kanade.tachiyomi.ui.audio.AudioPlayerScreen
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.deeplink.DeepLinkScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getSerializableExtraCompat
import eu.kanade.tachiyomi.util.system.isBenchmarkBuildType
import eu.kanade.tachiyomi.util.system.isNavigationBarNeedsScrim
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.feature.support.SupportUsScreen
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.injectLazy
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.time.times

class MainActivity : BaseActivity() {

    private val libraryPreferences: LibraryPreferences by injectLazy()
    private val preferences: BasePreferences by injectLazy()
    private val miennaPreferences: MiennaPreferences by injectLazy()
    private val miennaSyncService: MiennaSyncService by injectLazy()

    private val downloadCache: DownloadCache by injectLazy()
    private val chapterCache: ChapterCache by injectLazy()
    private val startupState: AppStartupState
        get() = (application as App).startupState
    private var startupIndicatorVisible = false

    // To be checked by splash screen. If true then splash screen will be removed.
    var ready = false

    private var navigator: Navigator? = null

    /**
     * Key of the screen the reader is handing back, which has to appear without the shared-axis
     * slide because the change happens while the reader still covers this activity.
     *
     * Read from composition, so it has to be snapshot state: the value is set immediately
     * before the push that triggers the recomposition which decides the transition.
     */
    private val instantScreenKey = mutableStateOf<ScreenKey?>(null)

    /** Whether the exit hint pill is on screen; the back callback below owns it. */
    private val exitHintVisible = mutableStateOf(false)

    private var exitHintJob: Job? = null

    /** When the root-level back press last showed the exit hint, as returned by [SystemClock]. */
    private var lastRootBackPressAt = 0L

    init {
        registerSecureActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val isLaunch = savedInstanceState == null
        val isLauncherStart = isLaunch &&
            intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_LAUNCHER)

        // Prevent splash screen showing up on configuration changes
        val splashScreen = if (isLaunch) installSplashScreen() else null

        super.onCreate(savedInstanceState)

        // Registered before any composition, so every screen-level back handler outranks this
        // one: it only fires once they have all declined, i.e. on the shelf tab with nothing
        // stacked on it. The first press shows the exit hint, a second press inside the window
        // actually leaves the app.
        onBackPressedDispatcher.addCallback(this) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastRootBackPressAt <= EXIT_DOUBLE_PRESS_INTERVAL_MS) {
                finish()
            } else {
                lastRootBackPressAt = now
                showExitHint()
            }
        }

        // Ignore only duplicate launcher starts. App-internal actions may legitimately open this
        // activity above the reader when the original main activity is no longer in the task.
        if (!isTaskRoot && isLauncherStart) {
            finish()
            return
        }

        setComposeContent {
            val startupStatus by startupState.status.collectAsState()
            var showMigrationSpinner by remember { mutableStateOf(false) }
            LaunchedEffect(startupStatus.databaseMigrationInProgress, startupStatus.ready) {
                if (startupStatus.databaseMigrationInProgress && !startupStatus.ready) {
                    delay(STARTUP_SPINNER_DELAY_MS)
                    if (startupState.status.value.databaseMigrationInProgress) {
                        startupIndicatorVisible = true
                        showMigrationSpinner = true
                    }
                } else if (startupStatus.ready) {
                    startupIndicatorVisible = false
                    showMigrationSpinner = false
                }
            }

            if (!startupStatus.ready) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    if (showMigrationSpinner) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            } else {
                val context = LocalContext.current

                LaunchedEffect(Unit) {
                    miennaSyncService.triggerLifecycleSyncAsync(minIntervalMs = 0L)
                }

                val downloadOnly by preferences.downloadedOnly.collectAsState()
                val indexing by downloadCache.isInitializing.collectAsState()

                val isSystemInDarkTheme = isSystemInDarkTheme()
                val statusBarBackgroundColor = when {
                    indexing -> IndexingBannerBackgroundColor
                    downloadOnly -> DownloadedOnlyBannerBackgroundColor
                    else -> MaterialTheme.colorScheme.surface
                }
                LaunchedEffect(isSystemInDarkTheme, statusBarBackgroundColor) {
                    // Draw edge-to-edge and set system bars color to transparent
                    val lightStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK)
                    val darkStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                    enableEdgeToEdge(
                        statusBarStyle = if (statusBarBackgroundColor.luminance() > 0.5) lightStyle else darkStyle,
                        navigationBarStyle = if (isSystemInDarkTheme) darkStyle else lightStyle,
                    )
                }

                Navigator(
                    screen = HomeScreen,
                    disposeBehavior = NavigatorDisposeBehavior(disposeNestedNavigators = false, disposeSteps = true),
                ) { navigator ->
                    LaunchedEffect(navigator) {
                        this@MainActivity.navigator = navigator

                        if (isLaunch) {
                            // Set start screen
                            handleIntentAction(intent, navigator)
                        }
                    }
                    // 退回列表页时广播刚离开的 MangaScreen 作品 ID，让下方列表自动归位脉冲
                    val lastTopScreen = remember { mutableStateOf<cafe.adriel.voyager.core.screen.Screen?>(null) }
                    LaunchedEffect(navigator.lastItem.key) {
                        val prev = lastTopScreen.value
                        val current = navigator.lastItem
                        if (prev is MangaScreen && current !is MangaScreen) {
                            ReturnAnchorTracker.emit(mangaId = prev.mangaId)
                        }
                        lastTopScreen.value = current
                    }
                    val scaffoldInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)
                    Scaffold(
                        snackbarHost = {
                            ExitHintPill(visible = exitHintVisible.value)
                        },
                        topBar = {
                            AppStateBanners(
                                downloadedOnlyMode = downloadOnly,
                                indexing = indexing,
                                modifier = Modifier.windowInsetsPadding(scaffoldInsets),
                            )
                        },
                        contentWindowInsets = scaffoldInsets,
                    ) { contentPadding ->
                        // Consume insets already used by app state banners
                        Box {
                            // Shows current screen
                            DefaultNavigatorScreenTransition(
                                navigator = navigator,
                                instantScreenKey = instantScreenKey.value,
                                modifier = Modifier
                                    .padding(contentPadding)
                                    .consumeWindowInsets(contentPadding),
                            )

                            // Draw navigation bar scrim when needed
                            if (remember { isNavigationBarNeedsScrim() }) {
                                Spacer(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsBottomHeight(WindowInsets.navigationBars)
                                        .alpha(0.8f)
                                        .background(MaterialTheme.colorScheme.surfaceContainer),
                                )
                            }

                            // Local deletes run on a scope that outlives the page, so their progress
                            // and receipt are hosted here rather than inside the screen that started
                            // them.
                            LocalDeletionHost { removedFolders ->
                                val details = navigator.lastItem as? MangaScreen
                                if (details != null && details.mangaId in removedFolders) {
                                    navigator.popUntilRoot()
                                    HomeScreen.openTab(HomeScreen.Tab.Local)
                                }
                            }
                            ReaderPageDeletionHost(modifier = Modifier.align(Alignment.BottomCenter))
                            UndoPillHost(modifier = Modifier.align(Alignment.BottomCenter))
                        }
                    }

                    // Pop source-related screens when incognito mode is turned off
                    LaunchedEffect(Unit) {
                        preferences.incognitoMode.changes()
                            .drop(1)
                            .filter { !it }
                            .onEach {
                                val currentScreen = navigator.lastItem
                                if (currentScreen is BrowseSourceScreen ||
                                    (currentScreen is MangaScreen && currentScreen.fromSource)
                                ) {
                                    navigator.popUntilRoot()
                                }
                            }
                            .launchIn(this)
                    }

                    HandleOnNewIntent(context = context, navigator = navigator)

                    if (!isBenchmarkBuildType) {
                        if (isLaunch) CheckForUpdates()
                        ShowUpdatePrompt(navigator)
                        ShowOnboarding()
                        ShowDonationCampaign()
                    }
                }
            }
        }

        val startTime = System.currentTimeMillis()
        splashScreen?.setKeepOnScreenCondition {
            val elapsed = System.currentTimeMillis() - startTime
            // Launcher starts keep the branded splash for the minimum duration. App-internal
            // navigation (for example returning from the reader to manga details) may create a
            // fresh MainActivity above the reader; it must not be held back by the same minimum.
            elapsed <= (if (isLauncherStart) SPLASH_MIN_DURATION.toLong() else 0L) ||
                (!ready && !startupIndicatorVisible && elapsed <= SPLASH_MAX_DURATION)
        }
        setSplashScreenExitAnimation(splashScreen)

        if (isLaunch && libraryPreferences.autoClearChapterCache.get()) {
            lifecycleScope.launchIO {
                chapterCache.clear()
            }
        }
    }

    /**
     * Shows the exit hint pill for exactly the double-press window: while it is up, the next
     * back press exits; once it is gone the next press starts a fresh window.
     */
    private fun showExitHint() {
        exitHintJob?.cancel()
        exitHintJob = lifecycleScope.launch {
            exitHintVisible.value = true
            delay(EXIT_DOUBLE_PRESS_INTERVAL_MS)
            exitHintVisible.value = false
        }
    }

    /**
     * The root-level back hint: a short centered capsule floating above the bottom navigation
     * bar. It deliberately carries no pointer-input modifiers, so taps fall through to whatever
     * sits underneath — it is a notice, not a control.
     */
    @Composable
    private fun ExitHintPill(visible: Boolean) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(90)) + scaleIn(initialScale = 0.9f, animationSpec = tween(90)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .navigationBarsPadding()
                .padding(bottom = BottomNavFabLift + 12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 3.dp,
            ) {
                Text(
                    text = stringResource(MR.strings.press_back_again_to_exit),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        when (val screen = navigator?.lastItem) {
            is AssistContentScreen -> {
                screen.onProvideAssistUrl()?.let { outContent.webUri = it.toUri() }
            }
        }
    }

    @Composable
    private fun HandleOnNewIntent(context: Context, navigator: Navigator) {
        LaunchedEffect(Unit) {
            callbackFlow {
                val componentActivity = context as ComponentActivity
                val consumer = Consumer<Intent> { trySend(it) }
                componentActivity.addOnNewIntentListener(consumer)
                awaitClose { componentActivity.removeOnNewIntentListener(consumer) }
            }
                .collectLatest { handleIntentAction(it, navigator) }
        }
    }

    @Composable
    private fun CheckForUpdates() {
        val context = LocalContext.current

        // App updates
        // The check only records the result: the "More" tab shows a red dot when an
        // update exists. Pushing the update screen on start-up is intrusive, so the
        // user opts in by opening the check themselves in About.
        LaunchedEffect(Unit) {
            if (updaterEnabled) {
                try {
                    AppUpdateChecker().checkForUpdate()
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                }
            }
        }

        // Extensions updates
        LaunchedEffect(Unit) {
            try {
                ExtensionApi().checkForUpdates(context)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Asks, once per launch, whether to install the release the background check found.
     *
     * The check itself only records the result, and the More tab carries the red dot for it. This
     * is the louder half, and each answer is remembered somewhere different: 忽略更新 writes the
     * release's version to preferences, 知道了 keeps it in memory for this process only, and
     * 更新日志 opens the same release-notes dialog the About screen's own check opens.
     *
     * 下载并安装 does the whole job here instead of sending the reader to a browser: the APK is
     * fetched with the app's own client, checked against the release's SHA-256, and handed to the
     * system installer. The verified file is remembered so the one-time "allow installs" detour
     * does not download it a second time.
     *
     * Skipped while the first-use onboarding is on screen, so two full-screen surfaces never
     * compete on the very first launch.
     */
    @Composable
    private fun ShowUpdatePrompt(navigator: Navigator) {
        if (!updaterEnabled) return

        val context = LocalContext.current
        val release by AppUpdateState.availableRelease.collectAsState()
        val answered by AppUpdateState.promptAnswered.collectAsState()
        val progress by AppUpdateDownloadState.progress.collectAsState()
        val ignoredVersions = remember { preferences.ignoredUpdateVersion.changes() }
        val ignoredVersion by ignoredVersions.collectAsState(
            initial = preferences.ignoredUpdateVersion.get(),
        )
        val promptEnabled by remember { preferences.updatePromptEnabled.changes() }
            .collectAsState(initial = preferences.updatePromptEnabled.get())

        val current = release ?: return
        if (!promptEnabled || answered || ignoredVersion == current.version) return
        // Only on the main surface. The check finishes whenever the network answers, so the prompt
        // used to appear on top of whatever was open — the about screen, where the reader is
        // toggling update settings, was the worst case: the dialog landed under their finger and the
        // next touch dismissed it before it could be read. Onboarding and every pushed screen are
        // excluded by the same test.
        if (navigator.lastItem !is HomeScreen) return

        // The download runs in a foreground service, so this prompt is only a view over it: it can
        // be dismissed mid-download without losing anything, and coming back shows the same numbers.
        LaunchedEffect(progress) {
            when (progress) {
                AppUpdateProgress.Ready -> {
                    AppUpdateDownloadState.readyApk?.let { AppUpdateDownloadState.install(context, it) }
                }
                AppUpdateProgress.Installing -> AppUpdateState.dismissPrompt()
                else -> Unit
            }
        }

        UpdateBottomSheet(
            versionName = current.version,
            changelogInfo = current.info,
            progress = progress,
            showPromptActions = true,
            onPrimary = {
                AppUpdateDownloadState.startOrInstall(context, current)
            },
            onCancel = {
                AppUpdateDownloadService.stop(context)
                AppUpdateState.dismissPrompt()
            },
            onOpenInBrowser = {
                context.openInBrowser(current.releaseLink)
            },
            onSkipVersion = {
                preferences.ignoredUpdateVersion.set(current.version)
                AppUpdateState.dismissPrompt()
            },
            onDisablePrompt = {
                preferences.updatePromptEnabled.set(false)
                AppUpdateState.dismissPrompt()
                // The switch lives in the about screen, and a prompt that never comes back with no
                // word about where it went is worse than the prompt itself.
                context.toast(MR.strings.update_prompt_disabled)
            },
            onDismiss = {
                AppUpdateState.dismissPrompt()
            },
        )
    }

    @Composable
    private fun ShowOnboarding() {
        val navigator = LocalNavigator.currentOrThrow

        LaunchedEffect(Unit) {
            if (!preferences.shownOnboardingFlow.get() && navigator.lastItem !is OnboardingScreen) {
                navigator.push(OnboardingScreen())
            }
        }
    }

    @Composable
    private fun ShowDonationCampaign() {
        val navigator = LocalNavigator.currentOrThrow

        var showCampaign by remember { mutableStateOf(false) }
        if (showCampaign) {
            val uriHandler = LocalUriHandler.current
            val dismissSupportMessage = {
                preferences.donationCampaignShown.set(true)
                showCampaign = false
            }
            AdaptiveSheet(
                onDismissRequest = dismissSupportMessage,
                enableImplicitDismiss = false,
            ) {
                Column {
                    Spacer(modifier = Modifier.height(16.dp))
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp)
                            .weight(1f, fill = false)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.donationCampaign_title),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            text = stringResource(MR.strings.donationCampaign_paragraph1),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(MR.strings.donationCampaign_paragraph2),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(MR.strings.donationCampaign_paragraph3),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    HorizontalDivider()

                    Button(
                        modifier = Modifier
                            .padding(top = MaterialTheme.padding.small)
                            .padding(horizontal = MaterialTheme.padding.medium)
                            .fillMaxWidth(),
                        onClick = {
                            navigator.push(SupportUsScreen())
                            dismissSupportMessage()
                        },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            Icon(
                                imageVector = Icons.Default.VolunteerActivism,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(MR.strings.label_support_us),
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        modifier = Modifier
                            .padding(bottom = MaterialTheme.padding.small)
                            .padding(horizontal = MaterialTheme.padding.medium),
                    ) {
                        OutlinedButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            onClick = { uriHandler.openUri(Constants.URL_DISCORD) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = stringResource(MR.strings.donationCampaign_contactPlatform),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Default.OpenInNew,
                                    contentDescription = null,
                                )
                            }
                        }
                        OutlinedButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            onClick = dismissSupportMessage,
                        ) {
                            Text(
                                text = stringResource(MR.strings.donationCampaign_dismiss),
                            )
                        }
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            try {
                val firstInstallTime = packageManager.getPackageInfo(packageName, 0).firstInstallTime
                val eligibleTime = Instant.fromEpochMilliseconds(firstInstallTime).plus(6 * 30.days)
                showCampaign = (Clock.System.now() >= eligibleTime && !preferences.donationCampaignShown.get())
            } catch (_: PackageManager.NameNotFoundException) {
            }
        }
    }

    /**
     * Sets custom splash screen exit animation on devices prior to Android 12.
     *
     * When custom animation is used, status and navigation bar color will be set to transparent and will be restored
     * after the animation is finished.
     */
    @Suppress("Deprecation")
    private fun setSplashScreenExitAnimation(splashScreen: SplashScreen?) {
        val root = findViewById<View>(android.R.id.content)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && splashScreen != null) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            splashScreen.setOnExitAnimationListener { splashProvider ->
                // For some reason the SplashScreen applies (incorrect) Y translation to the iconView
                splashProvider.iconView.translationY = 0F

                val activityAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = LinearOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        root.translationY = value * 16.dpToPx
                    }
                }

                val splashAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = FastOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        splashProvider.view.alpha = value
                    }
                    doOnEnd {
                        splashProvider.remove()
                    }
                }

                activityAnim.start()
                splashAnim.start()
            }
        }
    }

    private fun handleIntentAction(intent: Intent, navigator: Navigator): Boolean {
        val notificationId = intent.getIntExtra("notificationId", -1)
        if (notificationId > -1) {
            NotificationReceiver.dismissNotification(
                applicationContext,
                notificationId,
                intent.getIntExtra("groupId", 0),
            )
        }

        val tabToOpen = when (intent.action) {
            Constants.SHORTCUT_LOCAL_SOURCE -> HomeScreen.Tab.Local
            Constants.SHORTCUT_LIBRARY -> HomeScreen.Tab.Library()
            Constants.SHORTCUT_MANGA -> {
                val idToOpen = intent.extras?.getLong(Constants.MANGA_EXTRA) ?: return false
                navigator.popUntilRoot()
                HomeScreen.Tab.Library(idToOpen)
            }
            // The reader was opened straight from a list (history, personal lists, updates, the
            // library grid) and is now closing. That list is already on top of this stack, so
            // there is nothing to navigate to — only this activity has to come back to the
            // front. Opening the details screen here is what used to bury the list under an
            // extra layer the user then had to back out of.
            Constants.RETURN_FROM_READER -> {
                val mangaId = intent.getLongExtra(Constants.MANGA_EXTRA, -1L)
                val chapterId = intent.getLongExtra(Constants.CHAPTER_EXTRA, -1L).takeIf { it > 0L }
                if (mangaId > 0L || chapterId != null) {
                    ReturnAnchorTracker.emit(mangaId = mangaId, chapterId = chapterId)
                }
                null
            }
            Constants.SHOW_MANGA_PRESERVE_STACK -> {
                val idToOpen = intent.extras?.getLong(Constants.MANGA_EXTRA) ?: return false
                val currentScreen = navigator.lastItem
                val screen = when (currentScreen) {
                    is MangaScreen -> {
                        // Reusing the existing details screen keeps its scroll position, loaded
                        // chapter list, and ViewModel state. Replacing it on every reader
                        // return discarded that state for no reason.
                        if (currentScreen.mangaId == idToOpen) {
                            null
                        } else {
                            MangaScreen(idToOpen, currentScreen.fromSource, currentScreen.randomCandidates)
                        }
                    }
                    is BrowseSourceScreen -> MangaScreen(idToOpen, true)
                    else -> MangaScreen(idToOpen)
                }
                if (screen != null) {
                    // The reader is still the activity on top, so this activity is stopped and
                    // not producing frames. An animated push would only start once it is on
                    // screen again and would read as a flash of the previous screen followed
                    // by the manga screen sliding in — worse still, it would play underneath
                    // the reader's fade instead of being revealed by it.
                    instantScreenKey.value = screen.key
                    if (currentScreen is MangaScreen) {
                        navigator.replace(screen)
                    } else {
                        navigator.push(screen)
                    }
                }
                null
            }
            Constants.SHOW_AUDIO_PLAYER -> {
                if (navigator.lastItem !is AudioPlayerScreen) {
                    navigator.push(
                        AudioPlayerScreen.current(
                            finishActivityOnBack = intent.getBooleanExtra(
                                Constants.AUDIO_RETURN_TO_READER_EXTRA,
                                false,
                            ),
                        ),
                    )
                }
                null
            }
            Constants.SHOW_AUDIO_DETAIL -> {
                val item = intent.getSerializableExtraCompat<AudioPlayItem>(Constants.AUDIO_WORK_EXTRA)
                    ?: return false
                navigator.push(
                    AudioDetailScreen(
                        work = item.toWorkSnapshot(),
                        finishActivityOnBack = intent.getBooleanExtra(Constants.AUDIO_RETURN_TO_READER_EXTRA, false),
                    ),
                )
                null
            }
            Constants.SHOW_AUDIO_DOWNLOADS -> {
                if (navigator.lastItem !is AudioDownloadScreen) {
                    navigator.push(AudioDownloadScreen(initialTab = AudioDownloadTab.ACTIVE))
                }
                null
            }
            Constants.SHORTCUT_UPDATES -> HomeScreen.Tab.Updates
            Constants.SHORTCUT_HISTORY -> HomeScreen.Tab.History
            Constants.SHORTCUT_SOURCES -> HomeScreen.Tab.Browse(false)
            Constants.SHORTCUT_EXTENSIONS -> HomeScreen.Tab.Browse(true)
            Constants.SHORTCUT_DOWNLOADS -> {
                navigator.popUntilRoot()
                HomeScreen.Tab.More(toDownloads = true)
            }
            Intent.ACTION_APPLICATION_PREFERENCES -> {
                navigator.popUntilRoot()
                navigator.push(SettingsScreen())
                null
            }
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                // If the intent match the "standard" Android search intent
                // or the Google-specific search intent (triggered by saying or typing "search *query* on *Tachiyomi*" in Google Search/Google Assistant)

                // Get the search query provided in extras, and if not null, perform a global search with it.
                val query = intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!query.isNullOrEmpty()) {
                    navigator.popUntilRoot()
                    navigator.push(DeepLinkScreen(query))
                }
                null
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)
                if (!query.isNullOrEmpty()) {
                    val filter = intent.getStringExtra(INTENT_SEARCH_FILTER)
                    navigator.popUntilRoot()
                    navigator.push(GlobalSearchScreen(query, filter))
                }
                null
            }
            Intent.ACTION_VIEW -> {
                // Handling opening of backup files
                if (intent.data.toString().endsWith(".tachibk")) {
                    navigator.popUntilRoot()
                    navigator.push(RestoreBackupScreen(intent.data.toString()))
                }
                // Deep link to add extension store
                else if (intent.isAddExtensionStoreIntent()) {
                    intent.data?.getQueryParameter("url")?.let { repoUrl ->
                        navigator.popUntilRoot()
                        navigator.push(ExtensionStoresScreen(repoUrl))
                    }
                }
                // Deep link to pair with Mienna PC
                else if (intent.isMiennaPairIntent()) {
                    val rawUri = intent.data?.toString().orEmpty()
                    val parsed = MiennaPairUriParser.parse(rawUri)
                    if (parsed != null) {
                        miennaPreferences.applyPairConfig(parsed)
                        SettingsMiennaScreen.requestAutoVerifyOnOpen()
                        navigator.popUntilRoot()
                        navigator.push(SettingsScreen(SettingsScreen.Destination.Mienna))
                    } else {
                        toast(MR.strings.mienna_pair_uri_invalid)
                    }
                }
                // Deep link to apply Mienna cloud sync config
                else if (intent.isMiennaCloudIntent()) {
                    val rawUri = intent.data?.toString().orEmpty()
                    val parsed = MiennaPairUriParser.parseCloudShareUri(rawUri)
                    if (parsed != null) {
                        miennaPreferences.applyCloudConfig(parsed)
                        SettingsMiennaScreen.requestAutoCloudSyncOnOpen()
                        navigator.popUntilRoot()
                        navigator.push(SettingsScreen(SettingsScreen.Destination.Mienna))
                    } else {
                        toast(MR.strings.mienna_pair_uri_invalid)
                    }
                }
                null
            }
            else -> return false
        }

        if (tabToOpen != null) {
            lifecycleScope.launch { HomeScreen.openTab(tabToOpen) }
        }

        ready = true
        return true
    }

    private fun Intent.isAddExtensionStoreIntent(): Boolean {
        return (scheme == "tachiyomi" && data?.host == "add-repo") ||
            (scheme == "mihon" && data?.host == "extension-store")
    }

    private fun Intent.isMiennaPairIntent(): Boolean {
        return scheme.equals("mienna", ignoreCase = true) &&
            data?.host.equals("pair", ignoreCase = true)
    }

    private fun Intent.isMiennaCloudIntent(): Boolean {
        return scheme.equals("mienna-cloud", ignoreCase = true) &&
            data?.host.equals("sync", ignoreCase = true)
    }

    companion object {
        const val INTENT_SEARCH = "eu.kanade.tachiyomi.SEARCH"
        const val INTENT_SEARCH_QUERY = "query"
        const val INTENT_SEARCH_FILTER = "filter"
    }
}

// Splash screen
private const val STARTUP_SPINNER_DELAY_MS = 650L
private const val SPLASH_MIN_DURATION = 500 // ms
private const val SPLASH_MAX_DURATION = 5000 // ms
private const val SPLASH_EXIT_ANIM_DURATION = 400L // ms

// Window in which a second root-level back press confirms the exit
private const val EXIT_DOUBLE_PRESS_INTERVAL_MS = 2_000L
