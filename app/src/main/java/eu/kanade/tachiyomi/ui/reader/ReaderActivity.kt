package eu.kanade.tachiyomi.ui.reader

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.LAYER_TYPE_HARDWARE
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.graphics.Insets
import androidx.core.net.toUri
import androidx.core.transition.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.google.android.material.transition.platform.MaterialContainerTransform
import com.hippo.unifile.UniFile
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.audio.AudioQuickPlaySheet
import eu.kanade.presentation.audio.AudioReaderFloatingBar
import eu.kanade.presentation.components.ReaderPageDeletionSnackbar
import eu.kanade.presentation.components.TransientNoticeHost
import eu.kanade.presentation.components.TransientNoticeState
import eu.kanade.presentation.mylists.PersonalListPickerSheet
import eu.kanade.presentation.mylists.PickerGranularity
import eu.kanade.presentation.reader.DisplayRefreshHost
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.presentation.reader.ReaderPageActionsDialog
import eu.kanade.presentation.reader.ReaderPageIndicator
import eu.kanade.presentation.reader.appbars.ReaderAppBars
import eu.kanade.presentation.reader.components.ChapterNavigatorType
import eu.kanade.presentation.reader.settings.ReaderSettingsDialog
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.databinding.ReaderActivityBinding
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.audio.AudioPlayerController
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.AddToLibraryFirst
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Error
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Success
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.pager.R2LPagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.isBenchmarkBuildType
import eu.kanade.tachiyomi.util.system.isNightMode
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

class ReaderActivity : BaseActivity() {

    companion object {
        private const val SWIPE_DIRECTION_EXTRA = "swipe_direction"
        private const val RETURN_TO_MANGA_EXTRA = "return_to_manga"

        /**
         * @param returnToManga whether leaving the reader belongs on the manga details screen.
         * Only the details screen itself sets this: back then continues to the screen the reader
         * was opened from. Everywhere else (history, personal lists, updates, the library grid…)
         * the reader is opened straight from a list, and that list is still underneath in the
         * task — sending back through the details screen would bury it under an extra layer.
         */
        fun newIntent(
            context: Context,
            mangaId: Long?,
            chapterId: Long?,
            swipeJump: Boolean = false,
            pageIndex: Int? = null,
            returnToManga: Boolean = false,
        ): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("manga", mangaId)
                putExtra("chapter", chapterId)
                putExtra("swipe_jump", swipeJump)
                putExtra(RETURN_TO_MANGA_EXTRA, returnToManga)
                if (chapterId != null && pageIndex != null) {
                    putExtra("chapter_id", chapterId)
                    putExtra("page_index", pageIndex)
                }
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    private val readerPreferences = Injekt.get<ReaderPreferences>()
    private val preferences = Injekt.get<BasePreferences>()

    lateinit var binding: ReaderActivityBinding

    val viewModel by viewModels<ReaderViewModel>()
    private var assistUrl: String? = null

    /**
     * Whether leaving the reader belongs on the manga details screen, i.e. the reader was opened
     * from there. Read off the intent rather than kept in a field so it survives the reader
     * relaunching itself for a chapter jump, and so a jump inherits it from the chapter it
     * jumped from instead of silently switching where back lands.
     */
    private val returnToMangaScreen: Boolean
        get() = intent.getBooleanExtra(RETURN_TO_MANGA_EXTRA, false)

    /**
     * Configuration at reader level, like background color or forced orientation.
     */
    private var config: ReaderConfig? = null

    private val grayBackgroundColor = Color.rgb(0x20, 0x21, 0x25)

    /**
     * Background of the reader behind a page, and of the window while nothing is drawn yet.
     *
     * The window has to wear this colour too. The first frame is deliberately held back, and
     * what shows through in the meantime is the window background — leaving it on the theme's
     * default near-white made the reader flash white before its usual black appeared.
     */
    private fun readerBackgroundColor(theme: Int): Int {
        return when (theme) {
            0 -> Color.WHITE
            2 -> grayBackgroundColor
            3 -> automaticBackgroundColor()
            else -> Color.BLACK
        }
    }

    private fun automaticBackgroundColor(): Int {
        return if (baseContext.isNightMode()) {
            grayBackgroundColor
        } else {
            Color.WHITE
        }
    }

    private val displayRefreshHost = DisplayRefreshHost()
    private val transientNoticeState = TransientNoticeState()

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    private var loadingIndicator: ReaderProgressIndicator? = null

    private var randomJumping = false

    /** The intent that must relaunch the reader once this finishing instance is destroyed. */
    private var pendingJumpIntent: Intent? = null

    /**
     * Until this uptime, taps on the viewer are ignored right after a swipe jump,
     * so the activity re-creation that follows the jump cannot mis-open the menu.
     */
    private var swipeJumpTapSuppressUntil = 0L

    fun isSwipeJumpTapSuppressed(): Boolean =
        SystemClock.uptimeMillis() < swipeJumpTapSuppressUntil

    var isScrollingThroughPages = false
        private set

    /**
     * Set while a seek bar drag is in flight. The viewport follows the finger, but reading progress
     * is only persisted once the drag ends, so scrubbing across a long chapter does not write
     * hundreds of intermediate positions.
     */
    private var isSeekingThroughPages = false

    /**
     * Called when the activity is created. Initializes the presenter and configuration.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        registerSecureActivity(this)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        // A swipe jump relaunches the reader and slides along the direction of the swipe, so the
        // jump reads as moving through the chapters — the direction is the point of that gesture.
        //
        // A normal entry from the chapter list cross-fades instead. The platform default pairs a
        // short 83ms fade with a 450ms slide, and that slide is what reads as pages being
        // shuffled; it also drags the manga screen sideways long after the fade has finished,
        // which is what made the transition feel slow. Both halves are overridden so the manga
        // screen holds still and only the reader fades.
        val openTransition = when (intent.getStringExtra(SWIPE_DIRECTION_EXTRA)) {
            "left" -> R.anim.shared_axis_x_push_enter to R.anim.shared_axis_x_push_exit
            "right" -> R.anim.shared_axis_x_pop_enter to R.anim.shared_axis_x_pop_exit
            "up" -> R.anim.shared_axis_y_push_enter to R.anim.shared_axis_y_push_exit
            "down" -> R.anim.shared_axis_y_pop_enter to R.anim.shared_axis_y_pop_exit
            else -> R.anim.reader_open_enter to R.anim.reader_open_exit
        }
        val (openEnter, openExit) = openTransition
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, openEnter, openExit)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(openEnter, openExit)
        }

        binding = ReaderActivityBinding.inflate(layoutInflater)
        // The window keeps the theme's background, i.e. the colour of the screen the reader was
        // opened from, so the transition lands on that colour rather than cutting to the reader's
        // own before any page exists.
        //
        // The reader content used to start transparent and be held back until the viewer reported
        // its first frame, so colour and pages would fade in together. That hold turned out to be
        // a trap: the gate is an OnPreDrawListener returning false, which cancels the traversal
        // and leaves the window at DRAW_PENDING. When the release did not land on a fresh
        // traversal, the window never drew at all — a black screen, and worse, an uncommitted
        // first transaction that keeps WindowManager's sync group open, which in turn blocks the
        // notification shade and other windows from being composed. The window is therefore never
        // held; the viewer keeps its own pages transparent until the first one is aligned, and the
        // loading indicator starts hidden so a fast open shows nothing but the theme colour.
        setContentView(binding.root)
        binding.setComposeOverlay()

        if (!viewModel.hasValidArgs) {
            finish()
            return
        }

        NotificationReceiver.dismissNotification(
            this,
            viewModel.mangaId.hashCode(),
            Notifications.ID_NEW_CHAPTERS,
        )

        if (intent.getBooleanExtra("swipe_jump", false)) {
            swipeJumpTapSuppressUntil = SystemClock.uptimeMillis() + 400
        } else {
            RandomReaderHistory.clear()
        }

        onBackPressedDispatcher.addCallback(this) {
            val previous = RandomReaderHistory.pop()
            if (previous == null) {
                if (!returnToMangaScreen) {
                    returnToOriginScreen()
                } else if (!openMangaScreen()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            } else {
                // Popping the last entry returns to the manga the reader originally opened,
                // which should look like a normal entry (no random-jump details button).
                val returnToRoot = RandomReaderHistory.size() == 0
                navigateToRandomHistory(previous, swipeJump = !returnToRoot)
            }
        }

        config = ReaderConfig()
        setMenuVisibility(viewModel.state.value.menuVisible)

        // Finish when incognito mode is disabled
        preferences.incognitoMode.changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.initError }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setInitialChapterError)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.isLoadingAdjacentChapter }
            .distinctUntilChanged()
            .onEach(::setProgressDialog)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.manga }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { updateViewer() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.viewerChapters }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setChapters)
            .launchIn(lifecycleScope)

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    ReaderViewModel.Event.ReloadViewerChapters -> {
                        viewModel.state.value.viewerChapters?.let(::setChapters)
                    }
                    ReaderViewModel.Event.ReloadViewer -> {
                        updateViewer()
                    }
                    ReaderViewModel.Event.PageChanged -> {
                        displayRefreshHost.flash()
                    }
                    is ReaderViewModel.Event.SetOrientation -> {
                        setOrientation(event.orientation)
                    }
                    is ReaderViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is ReaderViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.page)
                    }
                    is ReaderViewModel.Event.CopyImage -> {
                        onCopyImageResult(event.uri)
                    }
                    is ReaderViewModel.Event.SetCoverResult -> {
                        onSetAsCoverResult(event.result)
                    }
                    is ReaderViewModel.Event.SetChapterCoverResult -> {
                        onSetChapterCoverResult(event.result)
                    }
                    is ReaderViewModel.Event.PageDeletionFailed -> {
                        toast(MR.strings.reader_page_delete_failed)
                    }
                    ReaderViewModel.Event.AllChaptersRead -> {
                        transientNoticeState.show(stringResource(MR.strings.reader_all_chapters_read))
                    }
                    is ReaderViewModel.Event.MoveToPage -> {
                        moveToPageIndex(event.pageIndex)
                    }
                }
            }
            .launchIn(lifecycleScope)
    }

    private fun ReaderActivityBinding.setComposeOverlay(): Unit = composeOverlay.setComposeContent {
        val state by viewModel.state.collectAsState()
        val showPageNumber by readerPreferences.showPageNumber.collectAsState()
        val settingsviewModel = remember {
            ReaderSettingsViewModel(
                readerState = viewModel.state,
                onChangeReadingMode = viewModel::setMangaReadingMode,
                onChangeOrientation = viewModel::setMangaOrientationType,
            )
        }
        val audioController = remember { Injekt.get<AudioPlayerController>() }
        val hasAudioSession = audioController.state.item != null
        val audioVisible = audioController.readerControlsVisible
        var showAudioSheet by rememberSaveable { mutableStateOf(false) }
        val configuration = LocalConfiguration.current
        val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        // Where the audio bar was left is remembered across leaving the manga and restarting the
        // app, and it is shared by the two forms the bar takes: the compact one and the full one
        // in the app bar are the same block, so it stays put when the menu is toggled.
        var barOffsetFraction by remember {
            mutableStateOf(preferences.audioReaderBarOffsetFraction.get().coerceIn(0f, 1f))
        }
        var miniBarWidthPx by remember { mutableStateOf(0) }
        var fullBarWidthPx by remember { mutableStateOf(0) }

        LaunchedEffect(hasAudioSession) {
            if (!hasAudioSession) showAudioSheet = false
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val readerWidthPx = constraints.maxWidth
            // The drag callbacks are installed once, so the width they read has to be kept
            // current: this activity handles rotation itself and is never rebuilt to reinstall
            // them, and a width frozen at the old orientation would misjudge every drag.
            val currentReaderWidthPx by rememberUpdatedState(readerWidthPx)

            if (!state.menuVisible && showPageNumber) {
                ReaderPageIndicator(
                    currentPage = state.currentPage,
                    totalPages = state.totalPages,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                    onClick = { toggleMenu() },
                )
            }

            ContentOverlay(state = state)

            ReaderPageDeletionSnackbar(
                count = state.pendingPageDeletionCount,
                onUndo = viewModel::undoPageDeletion,
                onSwipeDismiss = viewModel::commitPageDeletion,
                onPressedChange = viewModel::setPageDeletionPressed,
                modifier = Modifier.align(Alignment.BottomCenter),
            )

            // 跨端新进度轻提示胶囊（对称 PC 端 Mienna）：左右滑走或点 × 即关，阅读器画面保持不动
            state.remoteProgressPrompt?.let { prompt ->
                val scope = rememberCoroutineScope()
                val dismissOffset = remember(prompt.chapterId) { Animatable(0f) }
                val dismissThresholdPx = with(LocalDensity.current) { 96.dp.toPx() }
                BackHandler(onBack = viewModel::dismissRemoteProgressPrompt)
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
                    border = BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    ),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 56.dp, start = 16.dp, end = 16.dp)
                        .offset { IntOffset(dismissOffset.value.roundToInt(), 0) }
                        .alpha((1f - abs(dismissOffset.value) / (dismissThresholdPx * 1.6f)).coerceIn(0f, 1f))
                        .pointerInput(prompt.chapterId) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (abs(dismissOffset.value) > dismissThresholdPx) {
                                        viewModel.dismissRemoteProgressPrompt()
                                        scope.launch { dismissOffset.snapTo(0f) }
                                    } else {
                                        scope.launch { dismissOffset.animateTo(0f, spring()) }
                                    }
                                },
                                onDragCancel = {
                                    scope.launch { dismissOffset.animateTo(0f, spring()) }
                                },
                            ) { change, dragAmount ->
                                change.consume()
                                scope.launch {
                                    dismissOffset.snapTo((dismissOffset.value + dragAmount).coerceIn(-600f, 600f))
                                }
                            }
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    ) {
                        Text(
                            text = if (prompt.read) {
                                stringResource(MR.strings.reader_remote_progress_finished)
                            } else {
                                stringResource(
                                    MR.strings.reader_remote_progress_page,
                                    prompt.lastPageRead.toInt().coerceIn(1, prompt.totalPages),
                                    prompt.totalPages,
                                )
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Button(
                            onClick = viewModel::acceptRemoteProgressPrompt,
                            shape = CircleShape,
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    when {
                                        prompt.read -> MR.strings.label_read_chapters
                                        else -> MR.strings.reader_remote_progress_go
                                    },
                                ),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        IconButton(
                            onClick = viewModel::dismissRemoteProgressPrompt,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(MR.strings.action_close),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            TransientNoticeHost(
                state = transientNoticeState,
                duration = 2.seconds,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 48.dp, start = 16.dp, end = 16.dp),
            )

            AppBars(
                state = state,
                audioAvailable = hasAudioSession,
                audioVisible = audioVisible,
                onToggleAudio = {
                    if (audioVisible) {
                        audioController.hideReaderControls()
                    } else {
                        audioController.showReaderControls()
                    }
                },
                audioControls = if (hasAudioSession && audioVisible) {
                    {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            AudioReaderFloatingBar(
                                compact = false,
                                onDismiss = audioController::hideReaderControls,
                                onOpenWork = {
                                    if (audioController.state.item != null) openAudioPlayer()
                                },
                                onOpenPlaylist = { showAudioSheet = true },
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .offset {
                                        IntOffset(
                                            (barOffsetFraction * travelPx(readerWidthPx, fullBarWidthPx))
                                                .roundToInt(),
                                            0,
                                        )
                                    }
                                    .onSizeChanged { fullBarWidthPx = it.width }
                                    .fillMaxWidth(if (isLandscape) 0.5f else 1f)
                                    .padding(horizontal = 12.dp)
                                    .pointerInput(Unit) {
                                        detectDragGestures(
                                            onDragEnd = {
                                                preferences.audioReaderBarOffsetFraction.set(barOffsetFraction)
                                            },
                                            onDragCancel = {
                                                preferences.audioReaderBarOffsetFraction.set(barOffsetFraction)
                                            },
                                        ) { change, dragAmount ->
                                            change.consume()
                                            barOffsetFraction = draggedBarFraction(
                                                current = barOffsetFraction,
                                                dragX = dragAmount.x,
                                                readerWidthPx = currentReaderWidthPx,
                                                barWidthPx = fullBarWidthPx,
                                            )
                                        }
                                    },
                            )
                        }
                    }
                } else {
                    null
                },
            )

            if (!state.menuVisible && hasAudioSession && audioVisible) {
                AudioReaderFloatingBar(
                    compact = true,
                    onDismiss = audioController::hideReaderControls,
                    onOpenWork = {
                        if (audioController.state.item != null) openAudioPlayer()
                    },
                    onOpenPlaylist = { showAudioSheet = true },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .offset {
                            IntOffset(
                                (barOffsetFraction * travelPx(readerWidthPx, miniBarWidthPx)).roundToInt(),
                                0,
                            )
                        }
                        .onSizeChanged { miniBarWidthPx = it.width }
                        .navigationBarsPadding()
                        .padding(12.dp)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragEnd = {
                                    preferences.audioReaderBarOffsetFraction.set(barOffsetFraction)
                                },
                                onDragCancel = {
                                    preferences.audioReaderBarOffsetFraction.set(barOffsetFraction)
                                },
                            ) { change, dragAmount ->
                                change.consume()
                                barOffsetFraction = draggedBarFraction(
                                    current = barOffsetFraction,
                                    dragX = dragAmount.x,
                                    readerWidthPx = currentReaderWidthPx,
                                    barWidthPx = miniBarWidthPx,
                                )
                            }
                        },
                )
            }
        }

        if (showAudioSheet) {
            AudioQuickPlaySheet(
                onDismiss = { showAudioSheet = false },
                onOpenWork = { item ->
                    showAudioSheet = false
                    openAudioWork(item)
                },
            )
        }

        val onDismissRequest = viewModel::closeDialog
        when (state.dialog) {
            is ReaderViewModel.Dialog.Loading -> {
                AlertDialog(
                    onDismissRequest = {},
                    confirmButton = {},
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator()
                            Text(stringResource(MR.strings.loading))
                        }
                    },
                )
            }
            is ReaderViewModel.Dialog.Settings -> {
                ReaderSettingsDialog(
                    onDismissRequest = onDismissRequest,
                    onShowMenus = { setMenuVisibility(true) },
                    onHideMenus = { setMenuVisibility(false) },
                    viewModel = settingsviewModel,
                )
            }
            is ReaderViewModel.Dialog.PageActions -> {
                val currentManga = viewModel.manga
                val pageChapterUrl = (state.dialog as? ReaderViewModel.Dialog.PageActions)?.page?.chapter?.chapter?.url
                val inLocalFolder = currentManga?.isLocal() == true &&
                    pageChapterUrl != null &&
                    LocalFolderStore.extractFolderRelPath(currentManga.url, pageChapterUrl) != null
                ReaderPageActionsDialog(
                    onDismissRequest = onDismissRequest,
                    onSetAsCover = viewModel::setAsCover,
                    onSetAsChapterCover = viewModel::setAsChapterCover.takeIf {
                        currentManga?.isLocal() == true
                    },
                    onSetAsFolderCover = viewModel::setAsFolderCover.takeIf { inLocalFolder },
                    onShare = viewModel::shareImage,
                    onSave = viewModel::saveImage,
                    onDelete = if ((state.dialog as? ReaderViewModel.Dialog.PageActions)?.page?.let {
                            it.deletionTarget != null && (it.chapter.pages?.size ?: 0) > 1
                        } == true
                    ) {
                        viewModel::deletePage
                    } else {
                        null
                    },
                )
            }
            null -> {}
        }
    }

    /**
     * Called when a new intent is delivered to this singleTask activity, e.g. the user opens a
     * different chapter while the reader is already alive in the task. The existing instance keeps
     * its old ViewModel, so restart it with the new intent to load the requested chapter and its
     * stored progress instead of silently showing the previous chapter.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Guard against re-entry: once finish() is called this instance is finishing,
        // and some Android versions may re-deliver the intent to the finishing instance
        // before the fresh one is created. Without this the finish+start can loop.
        if (isFinishing) return
        pendingJumpIntent = intent
        finish()
    }

    /**
     * Called when the user swipes horizontally in the webtoon viewer and routes the gesture to
     * the shared random pools.
     */
    fun onHorizontalSwipe(leftSwipe: Boolean) {
        // Left swipe picks from the current source's in-progress manga, right swipe from
        // the good doujin list, so both swipe directions jump somewhere useful.
        if (leftSwipe) {
            jumpToRandomManga(
                direction = "left",
                targetSelector = viewModel::getRandomInProgressTarget,
            )
        } else {
            jumpToRandomManga(
                direction = "right",
                targetSelector = viewModel::getRandomGoodDoujinTarget,
            )
        }
    }

    /**
     * Called when the user swipes vertically in a horizontal pager viewer and routes the gesture
     * to the same random pools used by the webtoon viewer.
     */
    fun onVerticalSwipe(upSwipe: Boolean) {
        // Same split as the webtoon swipe: forward direction picks from the current
        // source's in-progress manga, backward direction from the good doujin list.
        if (upSwipe) {
            jumpToRandomManga(
                direction = "up",
                targetSelector = viewModel::getRandomInProgressTarget,
            )
        } else {
            jumpToRandomManga(
                direction = "down",
                targetSelector = viewModel::getRandomGoodDoujinTarget,
            )
        }
    }

    private fun jumpToRandomManga(
        direction: String,
        targetSelector: suspend () -> Pair<Long, Long>?,
    ) {
        if (randomJumping) return
        randomJumping = true
        lifecycleScope.launch {
            val target = try {
                targetSelector()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Random manga jump failed" }
                null
            }
            if (target != null) {
                // Cool the work we jumped from, not just the chapter, so the next jump cannot land
                // on the same work wearing one of its other unread chapters.
                val currentChapterId = viewModel.getCurrentChapterId()
                if (currentChapterId != null) {
                    viewModel.rememberSkippedManga(viewModel.mangaId)
                    RandomReaderHistory.push(
                        RandomReaderHistory.Entry(
                            mangaId = viewModel.mangaId,
                            chapterId = currentChapterId,
                            pageIndex = viewModel.getCurrentPageIndex(),
                            returnDirection = direction.oppositeSwipeDirection(),
                        ),
                    )
                }
                val intent = ReaderActivity.newIntent(
                    context = this@ReaderActivity,
                    mangaId = target.first,
                    chapterId = target.second,
                    swipeJump = true,
                    returnToManga = returnToMangaScreen,
                )
                intent.putExtra(SWIPE_DIRECTION_EXTRA, direction)
                startActivity(intent)
            } else {
                randomJumping = false
                Toast.makeText(
                    this@ReaderActivity,
                    if (direction == "right" || direction == "down") {
                        stringResource(MR.strings.good_doujin_list_empty)
                    } else {
                        stringResource(MR.strings.information_no_entries_found)
                    },
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun navigateToRandomHistory(entry: RandomReaderHistory.Entry, swipeJump: Boolean = true) {
        randomJumping = true
        val intent = ReaderActivity.newIntent(
            context = this,
            mangaId = entry.mangaId,
            chapterId = entry.chapterId,
            swipeJump = swipeJump,
            pageIndex = entry.pageIndex,
            returnToManga = returnToMangaScreen,
        ).apply {
            putExtra(SWIPE_DIRECTION_EXTRA, entry.returnDirection)
        }
        startActivity(intent)
    }

    private fun String.oppositeSwipeDirection(): String = when (this) {
        "left" -> "right"
        "right" -> "left"
        "up" -> "down"
        "down" -> "up"
        else -> this
    }

    /**
     * Called when the activity is destroyed. Cleans up the viewer, configuration and any view.
     */
    override fun onDestroy() {
        super.onDestroy()
        viewModel.state.value.viewer?.destroy()
        config = null
        // Relaunch the reader for an onNewIntent-delivered jump only after this instance has
        // fully finished, so singleTask routes the intent to a brand-new activity instead of
        // re-delivering it to this finishing instance (which would swallow it and leave the
        // wrong chapter open).
        val jumpIntent = pendingJumpIntent
        pendingJumpIntent = null
        if (jumpIntent != null) {
            Handler(Looper.getMainLooper()).post {
                startActivity(jumpIntent)
            }
        }
    }

    override fun onPause() {
        viewModel.pauseReading()
        super.onPause()
    }

    /**
     * Set menu visibility again on activity resume to apply immersive mode again if needed.
     * Helps with rotations.
     */
    override fun onResume() {
        super.onResume()
        viewModel.restartReadTimer()
        setMenuVisibility(viewModel.state.value.menuVisible)
    }

    /**
     * Called when the window focus changes. It sets the menu visibility to the last known state
     * to apply immersive mode again if needed.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setMenuVisibility(viewModel.state.value.menuVisible)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        assistUrl?.let { outContent.webUri = it.toUri() }
    }

    /**
     * Called when the user clicks the back key or the button on the toolbar. The call is
     * delegated to the presenter.
     */
    override fun finish() {
        viewModel.onActivityFinish()
        // Before the window starts fading: the main window draws the same pill from here on, so
        // the undo survives the hand-off without blinking out and back in.
        viewModel.handOffPendingPageDeletion()
        super.finish()
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_N) {
            loadNextChapter()
            return true
        } else if (keyCode == KeyEvent.KEYCODE_P) {
            loadPreviousChapter()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Dispatches a key event. If the viewer doesn't handle it, call the default implementation.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = viewModel.state.value.viewer?.handleKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
    }

    /**
     * Dispatches a generic motion event. If the viewer doesn't handle it, call the default
     * implementation.
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val handled = viewModel.state.value.viewer?.handleGenericMotionEvent(event) ?: false
        return handled || super.dispatchGenericMotionEvent(event)
    }

    @Composable
    private fun ContentOverlay(state: ReaderViewModel.State) {
        val flashOnPageChange by readerPreferences.flashOnPageChange.collectAsState()

        val colorOverlayEnabled by readerPreferences.colorFilter.collectAsState()
        val colorOverlay by readerPreferences.colorFilterValue.collectAsState()
        val colorOverlayMode by readerPreferences.colorFilterMode.collectAsState()
        val colorOverlayBlendMode = remember(colorOverlayMode) {
            ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
        }

        ReaderContentOverlay(
            brightness = state.brightnessOverlayValue,
            color = colorOverlay.takeIf { colorOverlayEnabled },
            colorBlendMode = colorOverlayBlendMode,
        )

        if (flashOnPageChange) {
            DisplayRefreshHost(hostState = displayRefreshHost)
        }
    }

    @Composable
    fun AppBars(
        state: ReaderViewModel.State,
        audioAvailable: Boolean,
        audioVisible: Boolean,
        onToggleAudio: () -> Unit,
        audioControls: (@Composable () -> Unit)?,
    ) {
        if (!ifSourcesLoaded()) {
            return
        }

        val isHttpSource = viewModel.getSource() is HttpSource

        val verticalNavigatorModes by readerPreferences.verticalNavigator.collectAsState()
        val verticalNavigator = verticalNavigatorModes.contains(
            ReadingMode.fromPreference(viewModel.getMangaReadingMode()),
        )
        val verticalNavigatorOnLeft by readerPreferences.verticalNavigatorOnLeft.collectAsState()
        val verticalNavigatorHeight by readerPreferences.verticalNavigatorHeight.collectAsState()

        // Horizontal position of the chapter jump pad. Hoisted out of the bars because the reader
        // hides its menu on every page turn: state inside the bar would reset the pad to the left
        // edge each time the menu came back. It is also remembered across leaving the manga and
        // restarting the app, as a fraction of the pad's travel so a rotation keeps the spot.
        var chapterPadOffsetFraction by remember {
            mutableStateOf(readerPreferences.chapterPadOffsetFraction.get().coerceIn(0f, 1f))
        }

        // The top bar chapter name follows the same display mode as the chapter list: translated
        // title modes show the translation and only fall back to the original name when missing.
        // 三层作品分话拼显「作品显示名 · 话显示名」，帮助读者明确当前所处作品。
        val localFolderStore = remember { Injekt.get<LocalFolderStore>() }
        val localFolders by localFolderStore.folders.collectAsState()
        val chapterTitle = state.currentChapter?.let { readerChapter ->
            val useTranslated = state.manga?.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY ||
                state.manga?.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL
            val epTitle = if (useTranslated) {
                readerChapter.translatedNameOrNull ?: readerChapter.chapter.name
            } else {
                readerChapter.chapter.name
            }
            val currentManga = state.manga
            val folderRel = if (currentManga?.isLocal() == true) {
                LocalFolderStore.extractFolderRelPath(currentManga.url, readerChapter.chapter.url)
            } else {
                null
            }
            if (folderRel != null) {
                val folderRow = localFolders.firstOrNull { it.folderRelPath == folderRel }
                val folderTitle = if (useTranslated) {
                    folderRow?.displayTitle ?: folderRel.substringAfterLast('/')
                } else {
                    folderRow?.originalTitle ?: folderRel.substringAfterLast('/')
                }
                "$folderTitle · $epTitle"
            } else {
                epTitle
            }
        }

        var showPersonalListSheet by remember { mutableStateOf(false) }

        ReaderAppBars(
            visible = state.menuVisible,
            audioControls = audioControls,

            mangaTitle = state.manga?.title,
            chapterTitle = chapterTitle,
            chapterProgressText = state.totalChaptersCount
                .takeIf { it > 0 }
                ?.let { "${state.readChaptersCount}/$it" },
            navigateUp = onBackPressedDispatcher::onBackPressed,
            goodDoujinMarked = state.goodDoujinMarked,
            inPersonalLists = state.inPersonalLists,
            onToggleGoodDoujin = viewModel::toggleCurrentChapterGoodDoujin.takeIf { state.manga?.isLocal() == true },
            onOpenPersonalLists = { showPersonalListSheet = true }.takeIf { state.manga != null },
            onOpenManga = { openMangaScreen() },
            onOpenInWebView = ::openChapterInWebView.takeIf { isHttpSource },
            onOpenInBrowser = ::openChapterInBrowser.takeIf { isHttpSource },
            onShare = ::shareChapter.takeIf { isHttpSource },

            chapterNavigatorType = if (!verticalNavigator) {
                if (state.viewer is R2LPagerViewer) {
                    ChapterNavigatorType.HORIZONTAL_RTL
                } else {
                    ChapterNavigatorType.HORIZONTAL_LTR
                }
            } else {
                if (verticalNavigatorOnLeft) {
                    ChapterNavigatorType.VERTICAL_LEFT
                } else {
                    ChapterNavigatorType.VERTICAL_RIGHT
                }
            },
            verticalNavigatorHeight = verticalNavigatorHeight / 100f,
            chapterPadOffsetFraction = chapterPadOffsetFraction,
            onChapterPadOffsetFractionChange = { chapterPadOffsetFraction = it },
            onChapterPadOffsetCommitted = {
                readerPreferences.chapterPadOffsetFraction.set(chapterPadOffsetFraction)
            },
            onNextChapter = ::loadNextChapter,
            enabledNext = state.viewerChapters?.nextChapter != null,
            onPreviousChapter = ::loadPreviousChapter,
            enabledPrevious = state.viewerChapters?.prevChapter != null,
            currentPage = state.currentPage,
            totalPages = state.totalPages,
            onPageIndexChange = {
                isScrollingThroughPages = true
                // Jump the viewport immediately so the pages are visible while scrubbing, but hold
                // off persisting: a drag across a long chapter lands on hundreds of intermediate
                // pages, and each one used to write reading progress. The final position is
                // committed once below, so the stored progress and read state are the same as if
                // the user had paged there.
                isSeekingThroughPages = true
                moveToPageIndex(it)
            },
            onPageIndexChangeFinished = {
                isScrollingThroughPages = false
                if (isSeekingThroughPages) {
                    isSeekingThroughPages = false
                    onSeekSettled()
                }
            },

            audioAvailable = audioAvailable,
            audioVisible = audioVisible,
            onClickAudio = onToggleAudio,
            onClickSettings = viewModel::openSettingsDialog,
        )

        if (showPersonalListSheet) {
            val currentManga = state.manga
            val currentChapterId = state.currentChapter?.chapter?.id
            if (currentManga != null) {
                PersonalListPickerSheet(
                    store = viewModel.personalListStore,
                    title = chapterTitle ?: currentManga.title,
                    subtitle = if (chapterTitle != null) currentManga.title else null,
                    mangaId = currentManga.id,
                    chapterId = currentChapterId,
                    initialScope = if (currentChapterId != null) {
                        PickerGranularity.CHAPTER
                    } else {
                        PickerGranularity.MANGA
                    },
                    allowScopeSwitch = false,
                    onDismissRequest = { showPersonalListSheet = false },
                    onSaved = {},
                )
            }
        }
    }

    /**
     * Sets the visibility of the menu according to [visible].
     */
    private fun setMenuVisibility(visible: Boolean) {
        viewModel.showMenus(visible)
        if (visible) {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else if (readerPreferences.fullscreen.get()) {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * Called from the presenter when a manga is ready. Used to instantiate the appropriate viewer.
     */
    private fun updateViewer() {
        val prevViewer = viewModel.state.value.viewer
        val newViewer = ReadingMode.toViewer(viewModel.getMangaReadingMode(), this)

        if (window.sharedElementEnterTransition is MaterialContainerTransform) {
            // Wait until transition is complete to avoid crash on API 26
            window.sharedElementEnterTransition.doOnEnd {
                setOrientation(viewModel.getMangaOrientation())
            }
        } else {
            setOrientation(viewModel.getMangaOrientation())
        }

        // Destroy previous viewer if there was one
        if (prevViewer != null) {
            prevViewer.destroy()
            binding.viewerContainer.removeAllViews()
        }
        removeLoadingIndicator()
        viewModel.onViewerLoaded(newViewer)
        updateViewerInset(readerPreferences.fullscreen.get(), readerPreferences.drawUnderCutout.get())
        binding.viewerContainer.addView(newViewer.getView())

        loadingIndicator = ReaderProgressIndicator(this).apply {
            // A fast chapter open should not flash a spinner over the theme's colour; viewers ask
            // for it only once the first frame is taking long enough to notice.
            visibility = View.INVISIBLE
        }
        binding.readerContainer.addView(loadingIndicator)
    }

    /**
     * Hands the screen back to whatever opened the reader — history, a personal list, updates,
     * the library grid. That screen is still underneath in the task, so lifting MainActivity
     * above the reader is all it takes to show it again; no screen is pushed and nothing is
     * popped, so the list keeps its scroll position and selection the way it was left.
     *
     * Going through MainActivity rather than just finishing keeps the same cross-fade the
     * details-screen return plays (see [openMangaScreen]) and keeps the app in front even when
     * the reader was started from outside it.
     */
    private fun returnToOriginScreen() {
        val mangaId = viewModel.manga?.id ?: viewModel.mangaId
        val chapterId = viewModel.getCurrentChapterId()
        val options = ActivityOptions.makeCustomAnimation(
            this,
            R.anim.reader_close_enter,
            R.anim.reader_close_exit,
        )
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Constants.RETURN_FROM_READER
                if (mangaId > 0L) putExtra(Constants.MANGA_EXTRA, mangaId)
                if (chapterId != null && chapterId > 0L) putExtra(Constants.CHAPTER_EXTRA, chapterId)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
            options.toBundle(),
        )
        finish()
    }

    private fun openMangaScreen(): Boolean {
        val id = viewModel.manga?.id ?: viewModel.mangaId.takeIf { it >= 0 } ?: return false
        // Mirror of the fade that plays on the way in, except the two windows swap roles.
        // Opening the reader puts the reader on top of the manga screen, so the reader's own
        // fade in is the visible half there. Closing it lifts the manga screen above the
        // reader, so here it is the manga screen fading in that is visible and the reader
        // underneath has to stay put. Fading the reader instead — the obvious mirror — is
        // invisible, which is what made this look like a hard cut.
        //
        // The animation has to be handed to startActivity, not to finish(). Bringing the manga
        // screen forward with REORDER_TO_FRONT is an *open* transition for the destination, so
        // overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE) is ignored here — only options
        // passed to startActivity can override this transition.
        //
        // Neither window moves. Moving one vacates a strip of screen that the other has to
        // fill while it is still being brought back to the front, which is what showed as a
        // black edge along that strip.
        val options = ActivityOptions.makeCustomAnimation(
            this,
            R.anim.reader_close_enter,
            R.anim.reader_close_exit,
        )
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Constants.SHOW_MANGA_PRESERVE_STACK
                putExtra(Constants.MANGA_EXTRA, id)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
            options.toBundle(),
        )
        // The details screen is the reader's parent. Keeping this reader below it means the
        // next chapter launch clears MainActivity and leaves later returns rebuilding the UI.
        finish()
        return true
    }

    // Opens the player rather than the work details: tapping the floating bar while listening
    // means "show me what is playing", and the details are still one tap away from there.
    private fun openAudioPlayer() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Constants.SHOW_AUDIO_PLAYER
                putExtra(Constants.AUDIO_RETURN_TO_READER_EXTRA, true)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
        )
    }

    private fun openAudioWork(item: AudioPlayItem) {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = Constants.SHOW_AUDIO_DETAIL
                putExtra(Constants.AUDIO_WORK_EXTRA, item)
                putExtra(Constants.AUDIO_RETURN_TO_READER_EXTRA, true)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
        )
    }

    private fun openChapterInWebView() {
        val manga = viewModel.manga ?: return
        val source = viewModel.getSource() ?: return
        assistUrl?.let {
            val intent = WebViewActivity.newIntent(this@ReaderActivity, it, source.id, manga.title)
            startActivity(intent)
        }
    }

    private fun openChapterInBrowser() {
        assistUrl?.let {
            openInBrowser(it.toUri(), forceDefaultBrowser = false)
        }
    }

    private fun shareChapter() {
        assistUrl?.let {
            val intent = it.toUri().toShareIntent(this, type = "text/plain")
            startActivity(intent)
        }
    }

    /**
     * Called from the presenter whenever a new [viewerChapters] have been set. It delegates the
     * method to the current viewer, but also set the subtitle on the toolbar, and
     * hides or disables the reader prev/next buttons if there's a prev or next chapter
     */
    @SuppressLint("RestrictedApi")
    private fun setChapters(viewerChapters: ViewerChapters) {
        viewModel.state.value.viewer?.let { viewer ->
            viewer.setChapters(viewerChapters)
            if (viewer !is WebtoonViewer) {
                onViewerContentReady()
            }
        }

        lifecycleScope.launchIO {
            viewModel.getChapterUrl()?.let { url ->
                assistUrl = url
            }
        }
    }

    /** Called by a viewer after its first visible frame is fully positioned. */
    fun onViewerContentReady() {
        val container = binding.readerContainer
        if (container.isInLayout) {
            container.post { removeLoadingIndicator() }
        } else {
            removeLoadingIndicator()
        }
    }

    /**
     * Shows the loading indicator when the first page is still decoding or aligning.
     *
     * The indicator is created hidden so a fast chapter open stays silent; it only appears once a
     * viewer reports that the first frame is taking long enough to notice.
     */
    fun onViewerLoadingDelayed() {
        loadingIndicator?.visibility = View.VISIBLE
    }

    /**
     * Hides the loading indicator once the pages it was standing in for are about to appear.
     *
     * Hidden rather than removed: the indicator keeps [binding.readerContainer] occupied for one
     * more frame, so removing it here would let the container measure a frame without it.
     */
    fun hideLoadingIndicator() {
        loadingIndicator?.visibility = View.INVISIBLE
    }

    private fun removeLoadingIndicator() {
        val container = binding.readerContainer
        val indicator = loadingIndicator ?: return
        if (container.indexOfChild(indicator) != -1) {
            container.removeView(indicator)
        }
        loadingIndicator = null
    }

    /**
     * Called from the presenter if the initial load couldn't load the pages of the chapter. In
     * this case the activity is closed and a toast is shown to the user.
     */
    private fun setInitialChapterError(error: Throwable) {
        logcat(LogPriority.ERROR, error)
        finish()
        toast(error.message)
    }

    /**
     * Called from the presenter whenever it's loading the next or previous chapter. It shows or
     * dismisses a non-cancellable dialog to prevent user interaction according to the value of
     * [show]. This is only used when the next/previous buttons on the toolbar are clicked; the
     * other cases are handled with chapter transitions on the viewers and chapter preloading.
     */
    private fun setProgressDialog(show: Boolean) {
        if (show) {
            viewModel.showLoadingDialog()
        } else {
            viewModel.closeDialog()
        }
    }

    /**
     * Moves the viewer to the given page [index]. It does nothing if the viewer is null or the
     * page is not found.
     */
    private fun moveToPageIndex(index: Int) {
        val viewer = viewModel.state.value.viewer ?: return
        val currentChapter = viewModel.state.value.currentChapter ?: return
        val page = currentChapter.pages?.getOrNull(index) ?: return
        viewer.moveToPage(page)
    }

    /**
     * Tells the presenter to load the next chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadNextChapter() {
        lifecycleScope.launch {
            viewModel.loadNextChapter()
            val targetIndex = viewModel.state.value.currentChapter?.requestedPage?.coerceAtLeast(0) ?: 0
            moveToPageIndex(targetIndex)
        }
    }

    /**
     * Tells the presenter to load the previous chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadPreviousChapter() {
        lifecycleScope.launch {
            viewModel.loadPreviousChapter()
            val targetIndex = viewModel.state.value.currentChapter?.requestedPage?.coerceAtLeast(0) ?: 0
            moveToPageIndex(targetIndex)
        }
    }

    /**
     * Called from the viewer whenever a [page] is marked as active. It updates the values of the
     * bottom menu and delegates the change to the presenter.
     */
    internal fun onPageSelected(
        page: ReaderPage,
        userInitiated: Boolean = false,
        entryDirectionHint: ChapterEntryDirection? = null,
    ) {
        viewModel.onPageSelected(page, userInitiated, entryDirectionHint)
    }

    /**
     * Called from the viewer once the first frame is aligned on [page]. Records the session
     * position without the display refresh a normal page selection triggers.
     */
    fun onInitialPageSelected(page: ReaderPage) {
        viewModel.onInitialPageSelected(page)
    }

    /**
     * The swipe-to-jump directions drawn onto the tap-zone overlay, so the first-use education
     * is one overlay instead of a second guide chasing it. The pools are local-only, so online
     * sources get nothing; the direction differs between the continuous and the paged viewer.
     */
    fun swipeHintText(isWebtoon: Boolean): String? {
        if (viewModel.state.value.manga?.isLocal() != true) return null
        return stringResource(
            if (isWebtoon) MR.strings.reader_swipe_hint_webtoon else MR.strings.reader_swipe_hint_pager,
        )
    }

    /**
     * Called from the viewer once the scroll has settled on [page] (webtoon) or a page has been
     * fully displayed (pager). The presenter persists the reading progress at this point.
     *
     * While a seek drag is in flight the viewport still moves, but the write is skipped: a scrub
     * across a long chapter passes through hundreds of pages and each one would otherwise be
     * persisted. [onSeekSettled] commits the single final position instead.
     */
    fun onScrollSettled(page: ReaderPage, userInitiated: Boolean = false) {
        if (isSeekingThroughPages) return
        viewModel.onScrollSettled(page, userInitiated)
    }

    /**
     * Commits the reading position a seek drag ended on, once the finger is lifted.
     *
     * The pages passed through during the drag were shown but never persisted, so this is the only
     * write for the whole gesture. It goes through the same path as a normal settle, which means
     * the read/completion rules still decide everything: landing on the last page marks the
     * chapter read, landing near the start of an already-read chapter keeps its read state, and no
     * intermediate position is ever stored.
     */
    private fun onSeekSettled() {
        val page = viewModel.currentReaderPageForSeek() ?: return
        viewModel.onScrollSettled(page)
    }

    /**
     * Called from the viewer whenever a [page] is long clicked. A bottom sheet with a list of
     * actions to perform is shown.
     */
    fun onPageLongTap(page: ReaderPage) {
        viewModel.openPageDialog(page)
    }

    /**
     * Called from the viewer when the given [chapter] should be preloaded. It should be called when
     * the viewer is reaching the beginning or end of a chapter or the transition page is active.
     */
    fun requestPreloadChapter(chapter: ReaderChapter) {
        lifecycleScope.launchIO { viewModel.preload(chapter) }
    }

    /**
     * Called from the viewer to toggle the visibility of the menu. It's implemented on the
     * viewer because each one implements its own touch and key events.
     */
    fun toggleMenu() {
        setMenuVisibility(!viewModel.state.value.menuVisible)
    }

    /**
     * Called from the viewer to show the menu.
     */
    fun showMenu() {
        if (!viewModel.state.value.menuVisible) {
            setMenuVisibility(true)
        }
    }

    /**
     * Called from the viewer to hide the menu.
     */
    fun hideMenu() {
        if (viewModel.state.value.menuVisible) {
            setMenuVisibility(false)
        }
    }

    /**
     * Called from the presenter when a page is ready to be shared. It shows Android's default
     * sharing tool.
     */
    private fun onShareImageResult(uri: Uri, page: ReaderPage) {
        val manga = viewModel.manga ?: return
        val chapter = page.chapter.chapter

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = stringResource(MR.strings.share_page_info, manga.title, chapter.name, page.number),
        )
        startActivity(intent)
    }

    private fun onCopyImageResult(uri: Uri) {
        val clipboardManager = applicationContext.getSystemService<ClipboardManager>() ?: return
        val clipData = ClipData.newUri(applicationContext.contentResolver, "", uri)
        clipboardManager.setPrimaryClip(clipData)
    }

    /**
     * Called from the presenter when a page is saved or fails. It shows a message or logs the
     * event depending on the [result].
     */
    private fun onSaveImageResult(result: ReaderViewModel.SaveImageResult) {
        when (result) {
            is ReaderViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is ReaderViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a page is set as cover or fails. It shows a different message
     * depending on the [result].
     */
    private fun onSetAsCoverResult(result: ReaderViewModel.SetAsCoverResult) {
        toast(
            when (result) {
                Success -> MR.strings.cover_updated
                AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    private fun onSetChapterCoverResult(result: ReaderViewModel.SetChapterCoverStatus) {
        toast(
            when (result) {
                ReaderViewModel.SetChapterCoverStatus.Success -> MR.strings.chapter_cover_updated
                ReaderViewModel.SetChapterCoverStatus.Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    /**
     * Forces the user preferred [orientation] on the activity.
     */
    private fun setOrientation(orientation: Int) {
        val newOrientation = ReaderOrientation.fromPreference(orientation)
        if (newOrientation.flag != requestedOrientation) {
            requestedOrientation = newOrientation.flag
        }
    }

    /**
     * Updates viewer inset depending on fullscreen reader preferences.
     */
    private fun updateViewerInset(fullscreen: Boolean, drawUnderCutout: Boolean) {
        if (!::binding.isInitialized) return
        val view = binding.viewerContainer

        view.applyInsetsPadding(ViewCompat.getRootWindowInsets(view), fullscreen, drawUnderCutout)
        ViewCompat.setOnApplyWindowInsetsListener(view) { view, windowInsets ->
            view.applyInsetsPadding(windowInsets, fullscreen, drawUnderCutout)
            windowInsets
        }
    }

    private fun View.applyInsetsPadding(
        windowInsets: WindowInsetsCompat?,
        fullscreen: Boolean,
        drawUnderCutout: Boolean,
    ) {
        val insets = when {
            !fullscreen -> windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars())
            !drawUnderCutout -> windowInsets?.getInsets(WindowInsetsCompat.Type.displayCutout())
            else -> null
        }
            ?: Insets.NONE

        setPadding(insets.left, insets.top, insets.right, insets.bottom)
    }

    /**
     * Class that handles the user preferences of the reader.
     */
    private inner class ReaderConfig {

        private fun getCombinedPaint(grayscale: Boolean, invertedColors: Boolean): Paint {
            return Paint().apply {
                colorFilter = ColorMatrixColorFilter(
                    ColorMatrix().apply {
                        if (grayscale) {
                            setSaturation(0f)
                        }
                        if (invertedColors) {
                            postConcat(
                                ColorMatrix(
                                    floatArrayOf(
                                        -1f, 0f, 0f, 0f, 255f,
                                        0f, -1f, 0f, 0f, 255f,
                                        0f, 0f, -1f, 0f, 255f,
                                        0f, 0f, 0f, 1f, 0f,
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        /*
         * Initializes the reader subscriptions.
         */
        init {
            binding.readerContainer.setBackgroundColor(
                readerBackgroundColor(readerPreferences.readerTheme.get()),
            )
            readerPreferences.readerTheme.changes()
                .onEach { theme ->
                    binding.readerContainer.setBackgroundColor(readerBackgroundColor(theme))
                }
                .launchIn(lifecycleScope)

            preferences.displayProfile.changes()
                .onEach { setDisplayProfile(it) }
                .launchIn(lifecycleScope)

            readerPreferences.keepScreenOn.changes()
                .onEach(::setKeepScreenOn)
                .launchIn(lifecycleScope)

            readerPreferences.customBrightness.changes()
                .onEach(::setCustomBrightness)
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.grayscale.changes(),
                readerPreferences.invertedColors.changes(),
            ) { grayscale, invertedColors -> grayscale to invertedColors }
                .onEach { (grayscale, invertedColors) ->
                    setLayerPaint(grayscale, invertedColors)
                }
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.fullscreen.changes(),
                readerPreferences.drawUnderCutout.changes(),
            ) { fullscreen, drawUnderCutout -> fullscreen to drawUnderCutout }
                .onEach { (fullscreen, drawUnderCutout) ->
                    updateViewerInset(fullscreen, drawUnderCutout)
                }
                .launchIn(lifecycleScope)
        }

        /**
         * Sets the display profile to [path].
         */
        private fun setDisplayProfile(path: String) {
            val file = UniFile.fromUri(baseContext, path.toUri())
            if (file != null && file.exists()) {
                val inputStream = file.openInputStream()
                val outputStream = ByteArrayOutputStream()
                inputStream.use { input ->
                    outputStream.use { output ->
                        input.copyTo(output)
                    }
                }
                val data = outputStream.toByteArray()
                SubsamplingScaleImageView.setDisplayProfile(data)
                TachiyomiImageDecoder.displayProfile = data
            }
        }

        /**
         * Sets the keep screen on mode according to [enabled].
         */
        private fun setKeepScreenOn(enabled: Boolean) {
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        /**
         * Sets the custom brightness overlay according to [enabled].
         */
        private fun setCustomBrightness(enabled: Boolean) {
            if (enabled) {
                readerPreferences.customBrightnessValue.changes()
                    .sample(0.1.seconds)
                    .onEach(::setCustomBrightnessValue)
                    .launchIn(lifecycleScope)
            } else {
                setCustomBrightnessValue(0)
            }
        }

        /**
         * Sets the brightness of the screen. Range is [-75, 100].
         * From -75 to -1 a semi-transparent black view is overlaid with the minimum brightness.
         * From 1 to 100 it sets that value as brightness.
         * 0 sets system brightness and hides the overlay.
         */
        private fun setCustomBrightnessValue(value: Int) {
            // Calculate and set reader brightness.
            val readerBrightness = when {
                value > 0 -> {
                    value / 100f
                }
                value < 0 -> {
                    0.01f
                }
                else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = window.attributes.apply { screenBrightness = readerBrightness }

            viewModel.setBrightnessOverlayValue(value)
        }
        private fun setLayerPaint(grayscale: Boolean, invertedColors: Boolean) {
            val paint = if (grayscale || invertedColors) getCombinedPaint(grayscale, invertedColors) else null
            binding.viewerContainer.setLayerType(LAYER_TYPE_HARDWARE, paint)
        }
    }
}

/** How far the audio bar can travel, which is whatever its own width leaves of the reader. */
private fun travelPx(readerWidthPx: Int, barWidthPx: Int): Float =
    // A bar that has not been measured yet has no travel, and treating its placeholder zero width
    // as a real one would put the restored offset at the far edge for the first frame.
    if (barWidthPx <= 0) {
        0f
    } else {
        (readerWidthPx - barWidthPx).coerceAtLeast(0).toFloat()
    }

/**
 * Where the audio bar lands after being dragged by [dragX], as a fraction of its travel.
 *
 * Kept as a fraction of the distance it can move rather than a pixel offset, because that distance
 * changes with the reader's width: a spot picked in landscape would come back clamped to an edge in
 * portrait, and the other way round.
 */
private fun draggedBarFraction(
    current: Float,
    dragX: Float,
    readerWidthPx: Int,
    barWidthPx: Int,
): Float {
    val travel = travelPx(readerWidthPx, barWidthPx)
    // Nothing to travel means nothing to remember; keeping the fraction would let a drag on a
    // full-width bar move the compact one.
    if (travel <= 0f) return current
    return (current + dragX / travel).coerceIn(0f, 1f)
}
