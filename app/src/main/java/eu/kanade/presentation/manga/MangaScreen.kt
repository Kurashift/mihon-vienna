package eu.kanade.presentation.manga

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.zIndex
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.components.BottomNavFabLift
import eu.kanade.presentation.components.RandomGestureFab
import eu.kanade.presentation.components.TitleSelectionController
import eu.kanade.presentation.components.rememberAtListEnd
import eu.kanade.presentation.manga.components.BottomBarMoveAction
import eu.kanade.presentation.manga.components.ChapterCardFolderDropState
import eu.kanade.presentation.manga.components.ChapterCardPulseKind
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterGridDragState
import eu.kanade.presentation.manga.components.ChapterHeader
import eu.kanade.presentation.manga.components.CreateLocalFolderDialog
import eu.kanade.presentation.manga.components.EditFolderTranslatedTitleDialog
import eu.kanade.presentation.manga.components.ExpandableMangaDescription
import eu.kanade.presentation.manga.components.FolderSwipeConfirmDialog
import eu.kanade.presentation.manga.components.LocalFolderCoverDialog
import eu.kanade.presentation.manga.components.LocalFolderInlineHeader
import eu.kanade.presentation.manga.components.LocalFolderUiGroup
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.presentation.manga.components.MangaChapterGridItem
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.manga.components.MangaDetailDropCoordinator
import eu.kanade.presentation.manga.components.MangaDetailDropTarget
import eu.kanade.presentation.manga.components.MangaDetailTopDragBar
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.presentation.manga.components.MangaToolbar
import eu.kanade.presentation.manga.components.PartitionedLocalChapters
import eu.kanade.presentation.manga.components.PickFolderCoverChapterDialog
import eu.kanade.presentation.manga.components.PickTargetLocalFolderDialog
import eu.kanade.presentation.manga.components.ReadRangeActions
import eu.kanade.presentation.manga.components.chapterGridDragSource
import eu.kanade.presentation.manga.components.chapterGridSlotBounds
import eu.kanade.presentation.manga.components.collapseSelectedStackOrder
import eu.kanade.presentation.manga.components.expandSelectedStackOrder
import eu.kanade.presentation.manga.components.partitionLocalChaptersByFolder
import eu.kanade.presentation.mylists.PersonalListBatchPickerSheet
import eu.kanade.presentation.mylists.PersonalListPickerSheet
import eu.kanade.presentation.mylists.PickerGranularity
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.data.coil.MiennaRemoteCover
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.local.suggestLocalFolderName
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.data.mienna.MiennaChapterMemoKeys
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.data.undo.UndoPillService
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.source.mienna.isLocalLike
import eu.kanade.tachiyomi.source.mienna.isMienna
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaViewModel
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.AutoDismissSnackbarHost
import tachiyomi.presentation.core.components.material.FabPosition
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import tachiyomi.source.local.image.LocalChapterCover
import tachiyomi.source.local.io.isSingleChapterChapterUrl
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Instant
import tachiyomi.presentation.core.util.collectAsState as collectPreferenceAsState

@Composable
fun MangaScreen(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onClickHome: (() -> Unit)? = null,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,

    onRandomClicked: (() -> Unit)? = null,
    onClickRandomGoodDoujin: (() -> Unit)? = null,
    onAudioClicked: (() -> Unit)? = null,
    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,
    onLocalSearch: (query: String) -> Unit,
    onOpenSource: () -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onChapterTitleTranslationsClicked: (() -> Unit)?,
    onImportLocalChaptersClicked: (() -> Unit)?,
    onClearHistoryClicked: () -> Unit,
    onEditNotesClicked: () -> Unit,
    onDeleteLocalMangaClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiGoodDoujinClicked: (List<Chapter>, marked: Boolean) -> Unit,
    onMiennaSaveWorkPersonalLists: (Set<Long>) -> Unit = {},
    onMiennaSaveChaptersPersonalLists: (List<Chapter>, Set<Long>) -> Unit = { _, _ -> },
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onDeleteLocalChaptersClicked: (List<Chapter>) -> Unit,
    onMoveChaptersClicked: (List<Chapter>) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onReorderChapters: (List<Long>) -> Unit,
    onEditChapterTranslatedTitle: (ChapterList.Item) -> Unit,

    // For local 3-level folder actions
    onEditFolderTranslatedTitle: (folderRelPath: String, translatedTitle: String) -> Unit = { _, _ -> },
    onUpdateMangaCoverFromChapter: (chapter: Chapter) -> Unit = {},
    onUpdateFolderCover: (folderRelPath: String, uri: Uri) -> Unit = { _, _ -> },
    onUpdateFolderCoverFromChapter: (folderRelPath: String, chapter: Chapter) -> Unit = { _, _ -> },
    onResetFolderCover: (folderRelPath: String) -> Unit = {},
    onAbsorbChaptersIntoFolder: (
        chapters: List<Chapter>,
        folderRelPath: String,
        folderTitle: String,
        sourceFolderRelPath: String?,
        onSourceFolderEmptied: (() -> Unit)?,
        onSourceFolderRestored: ((String) -> Unit)?,
    ) -> Unit = { _, _, _, _, _, _ -> },
    onCreateFolderFromChapters: (
        chapters: List<Chapter>,
        folderName: String,
        targetCustomOrder: Long?,
    ) -> Unit = { _, _, _ -> },
    onEjectChaptersFromFolder: (
        folderRelPath: String,
        folderTitle: String,
        chapters: List<Chapter>,
        onFolderEmptied: () -> Unit,
        onFolderRestored: (String) -> Unit,
    ) -> Unit = { _, _, _, _, _ -> },
    onDissolveFolder: (
        folderRelPath: String,
        folderTitle: String,
        chapters: List<Chapter>,
        onFolderEmptied: () -> Unit,
        onFolderRestored: (String) -> Unit,
    ) -> Unit = { _, _, _, _, _ -> },

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChaptersSelected: (Collection<Long>, Boolean) -> Unit = { _, _ -> },
    onInvertChaptersSelection: (Collection<Long>) -> Unit = {},
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onCopyTagToClipboard: (tag: String) -> Unit = {
        if (it.isNotEmpty()) {
            context.copyToClipboard(it, it)
        }
    }

    val chapterPersonalLists = state.chapterPersonalLists
    val goodDoujinChapterIds = state.goodDoujinChapterIds
    val personalListStore = remember { Injekt.get<PersonalListStore>() }
    val basePreferences = remember { Injekt.get<BasePreferences>() }
    val chapterCoversEnabled by basePreferences.localChapterCoversEnabled.collectPreferenceAsState()
    val chapterCoverGridEnabled by basePreferences.localChapterCoverGridEnabled.collectPreferenceAsState()
    val chapterLayoutAvailable = state.manga.isLocalLike() && chapterCoversEnabled

    var showMangaPersonalListSheet by remember { mutableStateOf(false) }
    var pendingChaptersForPersonalList by remember { mutableStateOf<List<Chapter>?>(null) }

    // 三层作品子文件夹原地钻入状态、译名编辑与滑动手势防误触确认
    val partitionedFolders = remember(
        state.manga,
        state.processedChapters,
        state.localFolders,
        goodDoujinChapterIds,
        chapterPersonalLists,
    ) {
        partitionLocalChaptersByFolder(
            manga = state.manga,
            chapters = state.processedChapters,
            localFolders = state.localFolders,
            goodDoujinChapterIds = goodDoujinChapterIds,
            chapterPersonalLists = chapterPersonalLists,
        )
    }
    var activeFolderRelPath by rememberSaveable(state.manga.id) { mutableStateOf<String?>(null) }
    var exitingFolderHold by remember(state.manga.id) {
        mutableStateOf<Pair<LocalFolderUiGroup, Set<Long>>?>(null)
    }
    var exitCatchPulse by remember(state.manga.id) { mutableStateOf<Pair<Int, Long>?>(null) }
    var folderExitTransition by remember(state.manga.id) {
        mutableStateOf(FolderExitTransitionPhase.IDLE)
    }
    var landedChapterPulse by remember(state.manga.id) {
        mutableStateOf<Pair<Set<Long>, Long>?>(null)
    }
    val rawActiveFolder = remember(activeFolderRelPath, partitionedFolders) {
        activeFolderRelPath?.let { rel ->
            partitionedFolders.folders.firstOrNull { it.folderRelPath == rel }
        }
    }
    val activeFolder = rawActiveFolder ?: exitingFolderHold?.first
    LaunchedEffect(activeFolderRelPath, activeFolder) {
        if (activeFolderRelPath != null && activeFolder == null) {
            activeFolderRelPath = null
        }
    }
    LaunchedEffect(exitingFolderHold) {
        val hold = exitingFolderHold ?: return@LaunchedEffect
        // 仅当由拖拽触发顶栏接住脉冲时等待前拍（185ms）；菜单触发解散/移出时无需等顶栏动效，直接柔和淡出切回顶层
        if (exitCatchPulse != null) {
            kotlinx.coroutines.delay(185L)
        }
        folderExitTransition = FolderExitTransitionPhase.EXITING
        kotlinx.coroutines.delay(160L)
        exitCatchPulse = null
        activeFolderRelPath = null
        exitingFolderHold = null
        folderExitTransition = FolderExitTransitionPhase.ENTERING
        landedChapterPulse = hold.second to System.currentTimeMillis()
        kotlinx.coroutines.delay(240L)
        folderExitTransition = FolderExitTransitionPhase.IDLE
    }
    LaunchedEffect(activeFolderRelPath) {
        if (activeFolderRelPath == null) {
            exitCatchPulse = null
        }
    }
    LaunchedEffect(landedChapterPulse?.second) {
        if (landedChapterPulse == null) return@LaunchedEffect
        kotlinx.coroutines.delay(620L)
        landedChapterPulse = null
    }
    var editingTitleFolder by remember { mutableStateOf<LocalFolderUiGroup?>(null) }
    var showFolderCoverDialog by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    var showPickFolderCoverChapterDialog by remember { mutableStateOf(false) }
    val folderCoverPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetFolderRel = activeFolder?.folderRelPath
        if (uri != null && targetFolderRel != null) {
            onUpdateFolderCover(targetFolderRel, uri)
        }
    }
    LaunchedEffect(activeFolder?.folderRelPath) {
        if (activeFolder == null) {
            showFolderCoverDialog = false
            showPickFolderCoverChapterDialog = false
        }
    }
    var pendingFolderSwipe by remember {
        mutableStateOf<Pair<LocalFolderUiGroup, LibraryPreferences.ChapterSwipeAction>?>(null)
    }
    var pendingCreateFolderRequest by remember {
        mutableStateOf<PendingCreateLocalFolder?>(null)
    }
    var pendingPickTargetFolder by remember {
        mutableStateOf<PendingPickTargetLocalFolder?>(null)
    }
    // 异步移出/移入/新建合集 I/O 期间的乐观隐藏集合，避免后台尚未刷新 Flow 前卡片闪回原位露脸再消失。
    var pendingMutationHiddenIds by remember(state.manga.id, activeFolderRelPath) {
        mutableStateOf<Set<Long>>(emptySet())
    }
    LaunchedEffect(pendingMutationHiddenIds, partitionedFolders, activeFolder) {
        if (pendingMutationHiddenIds.isEmpty()) return@LaunchedEffect
        val currentVisibleIds = (activeFolder?.chapters ?: partitionedFolders.topLevelItems)
            .mapTo(hashSetOf()) { it.id }
        val stillPresent = pendingMutationHiddenIds.intersect(currentVisibleIds)
        if (stillPresent.isEmpty()) {
            pendingMutationHiddenIds = emptySet()
            return@LaunchedEffect
        }
        // 兜底超时：若底层文件操作失败/被取消，最长 2.5 秒自动解除隐藏防止卡片失踪。
        kotlinx.coroutines.delay(2500L)
        pendingMutationHiddenIds = emptySet()
    }
    // 方向 A：新建合集待命期间原槽保持虚线占位，绝不提前从可见列表移除卡片；
    // 只有已确认的移出/移入/新建异步 I/O 期间才压入隐藏集避免闪回。
    val suppressedDragVisibleIds = pendingMutationHiddenIds
    val activeGridDragStateRef = remember { arrayOfNulls<ChapterGridDragState>(1) }
    val hapticRoot = LocalHapticFeedback.current
    var folderPulseEvent by remember(state.manga.id) { mutableStateOf<FolderPulseEvent?>(null) }
    var pendingBornFolderName by remember(state.manga.id) { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(folderPulseEvent?.key) {
        val pulse = folderPulseEvent ?: return@LaunchedEffect
        if (pulse.kind == ChapterCardPulseKind.SWALLOW) {
            kotlinx.coroutines.delay(105L)
            hapticRoot.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        kotlinx.coroutines.delay(740L)
        folderPulseEvent = null
    }
    LaunchedEffect(exitCatchPulse?.second) {
        if (exitCatchPulse == null) return@LaunchedEffect
        kotlinx.coroutines.delay(105L)
        hapticRoot.performHapticFeedback(HapticFeedbackType.LongPress)
        kotlinx.coroutines.delay(375L)
        exitCatchPulse = null
    }
    LaunchedEffect(pendingBornFolderName, partitionedFolders) {
        val (targetName, count) = pendingBornFolderName ?: return@LaunchedEffect
        val matched = partitionedFolders.folders.firstOrNull {
            it.originalTitle.equals(targetName, ignoreCase = true) ||
                it.displayTitle.equals(targetName, ignoreCase = true)
        }
        if (matched != null) {
            pendingBornFolderName = null
            folderPulseEvent = FolderPulseEvent(
                folderRelPath = matched.folderRelPath,
                kind = ChapterCardPulseKind.BORN,
                count = count,
                key = System.currentTimeMillis(),
            )
            hapticRoot.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    val effectiveCoverClicked: () -> Unit = {
        if (activeFolder != null) {
            showFolderCoverDialog = true
        } else {
            onCoverClicked()
        }
    }
    val onOpenFolder: (LocalFolderUiGroup) -> Unit = { folder ->
        if (state.isAnySelected) onAllChapterSelected(false)
        activeFolderRelPath = folder.folderRelPath
    }
    val onExitFolder: () -> Unit = {
        if (state.isAnySelected) onAllChapterSelected(false)
        activeFolderRelPath = null
    }
    val effectiveNavigateUp: () -> Unit = {
        if (activeFolder != null) {
            onExitFolder()
        } else {
            navigateUp()
        }
    }
    val effectiveContinueReading: () -> Unit = {
        val folder = activeFolder
        if (folder != null) {
            val ordered = folder.chapters.sortedBy { it.chapter.sourceOrder }
            val target = ordered.firstOrNull { !it.chapter.read } ?: ordered.firstOrNull()
            if (target != null) {
                onChapterClicked(target.chapter)
            }
        } else {
            onContinueReading()
        }
    }
    val onEditFolderTitleFromSelection: (LocalFolderUiGroup) -> Unit = { folder ->
        onAllChapterSelected(false)
        editingTitleFolder = folder
    }
    val onRequestDirectCreateFolder: (List<Chapter>) -> Unit = { selectedChapters ->
        val unique = selectedChapters.distinctBy { it.id }
        // 严格要求 >= 2 篇才允许新建合集，避免手滑建出单篇合集
        if (unique.size >= 2) {
            val displayTitleOf: (Chapter) -> String = { ch ->
                ch.translatedName?.takeIf { it.isNotBlank() } ?: ch.name
            }
            val initial = suggestLocalFolderName(
                titles = unique.map(displayTitleOf),
                fallbackTitle = displayTitleOf(unique.first()),
            )
            pendingCreateFolderRequest = PendingCreateLocalFolder(
                chapters = unique,
                draggedIds = emptySet(),
                targetChapterId = null,
                initialName = initial,
                targetCustomOrder = unique.first().sourceOrder.toLong(),
                clearSelectionOnConfirm = true,
            )
        }
    }
    val onDissolveLocalFolder: (LocalFolderUiGroup) -> Unit = { folder ->
        val chaptersToEject = folder.chapters.map { it.chapter }
        if (chaptersToEject.isNotEmpty()) {
            val ejectedIds = folder.chapters.mapTo(hashSetOf()) { it.id }
            val isInsideTarget = activeFolder?.folderRelPath == folder.folderRelPath
            if (state.isAnySelected) {
                onAllChapterSelected(false)
            }
            if (isInsideTarget) {
                pendingMutationHiddenIds = pendingMutationHiddenIds + ejectedIds
                exitingFolderHold = folder.copy(chapters = emptyList()) to ejectedIds
            }
            onDissolveFolder(
                folder.folderRelPath,
                folder.displayTitle,
                chaptersToEject,
                {
                    if (isInsideTarget && exitingFolderHold == null) {
                        exitingFolderHold = folder.copy(chapters = emptyList()) to ejectedIds
                    } else if (!isInsideTarget) {
                        landedChapterPulse = ejectedIds to System.currentTimeMillis()
                    }
                },
                { restoredRel ->
                    exitingFolderHold = null
                    folderExitTransition = FolderExitTransitionPhase.IDLE
                    if (isInsideTarget) {
                        activeFolderRelPath = restoredRel
                    }
                },
            )
        }
    }
    val onEjectSelectedFromActiveFolder: (List<Chapter>) -> Unit = { chapters ->
        val curFolder = activeFolder
        if (curFolder != null && chapters.isNotEmpty()) {
            val ejectedIds = chapters.mapTo(hashSetOf()) { it.id }
            val willEmpty = chapters.size >= curFolder.chapters.size
            pendingMutationHiddenIds = pendingMutationHiddenIds + ejectedIds
            if (willEmpty) {
                exitingFolderHold = curFolder.copy(chapters = emptyList()) to ejectedIds
            }
            if (state.isAnySelected) {
                onAllChapterSelected(false)
            }
            onEjectChaptersFromFolder(
                curFolder.folderRelPath,
                curFolder.displayTitle,
                chapters,
                {
                    if (exitingFolderHold == null) {
                        exitingFolderHold = curFolder.copy(chapters = emptyList()) to ejectedIds
                    }
                },
                { restoredRel ->
                    exitingFolderHold = null
                    folderExitTransition = FolderExitTransitionPhase.IDLE
                    activeFolderRelPath = restoredRel
                },
            )
        }
    }
    val onOpenPickTargetFolder: (String, List<Chapter>, Set<String>, String?) -> Unit = {
            title,
            chapters,
            excludedRels,
            sourceFolderRel,
        ->
        val candidates = partitionedFolders.folders.filter { it.folderRelPath !in excludedRels }
        if (candidates.isNotEmpty() && chapters.isNotEmpty()) {
            pendingPickTargetFolder = PendingPickTargetLocalFolder(
                title = title,
                chapters = chapters.distinctBy { it.id },
                candidateFolders = candidates,
                sourceFolderRelPath = sourceFolderRel,
            )
        }
    }

    val onPersonalListsChaptersClicked: (List<Chapter>) -> Unit = { chapters ->
        if (chapters.isNotEmpty()) {
            pendingChaptersForPersonalList = chapters
        }
    }
    val onDropExternalForItems: (List<ChapterList.Item>, LocalFolderUiGroup?, MangaDetailDropTarget) -> Unit = {
            items,
            singleFolder,
            target,
        ->
        if (items.isNotEmpty()) {
            when (target) {
                MangaDetailDropTarget.WORK_COVER -> {
                    if (items.size == 1) {
                        val sourceChapter = singleFolder?.chapters?.minByOrNull { it.chapter.sourceOrder }?.chapter
                            ?: items.single().chapter
                        onUpdateMangaCoverFromChapter(sourceChapter)
                    }
                }
                MangaDetailDropTarget.FOLDER_COVER -> {
                    if (items.size == 1) {
                        val sourceChapter = singleFolder?.chapters?.minByOrNull { it.chapter.sourceOrder }?.chapter
                            ?: items.single().chapter
                        activeFolder?.folderRelPath?.let { rel ->
                            onUpdateFolderCoverFromChapter(rel, sourceChapter)
                        }
                    }
                }
                MangaDetailDropTarget.EXIT_FOLDER -> {
                    val curFolder = activeFolder
                    if (curFolder != null && singleFolder == null) {
                        val chaptersToEject = items.map { it.chapter }
                        val ejectedIds = items.mapTo(hashSetOf()) { it.id }
                        val willEmpty = items.size >= curFolder.chapters.size
                        pendingMutationHiddenIds = pendingMutationHiddenIds + ejectedIds
                        exitCatchPulse = items.size to System.currentTimeMillis()
                        if (willEmpty) {
                            exitingFolderHold = curFolder.copy(chapters = emptyList()) to ejectedIds
                        }
                        if (items.size > 1 && state.isAnySelected) {
                            onAllChapterSelected(false)
                        }
                        onEjectChaptersFromFolder(
                            curFolder.folderRelPath,
                            curFolder.displayTitle,
                            chaptersToEject,
                            {
                                if (exitingFolderHold == null) {
                                    exitingFolderHold = curFolder.copy(chapters = emptyList()) to ejectedIds
                                }
                            },
                            { restoredRel ->
                                exitingFolderHold = null
                                folderExitTransition = FolderExitTransitionPhase.IDLE
                                activeFolderRelPath = restoredRel
                            },
                        )
                    }
                }
                MangaDetailDropTarget.CREATE_FOLDER -> {
                    if (items.size >= 2 && singleFolder == null) {
                        onRequestDirectCreateFolder(items.map { it.chapter })
                    }
                }
                MangaDetailDropTarget.CANCEL_DRAG,
                MangaDetailDropTarget.NONE,
                -> Unit
            }
        }
    }
    val onAbsorbItemsIntoFolder: (List<ChapterList.Item>, LocalFolderUiGroup) -> Unit = { draggedItems, targetFolder ->
        if (draggedItems.isNotEmpty()) {
            pendingMutationHiddenIds = pendingMutationHiddenIds + draggedItems.map { it.id }
            folderPulseEvent = FolderPulseEvent(
                folderRelPath = targetFolder.folderRelPath,
                kind = ChapterCardPulseKind.SWALLOW,
                count = draggedItems.size,
                key = System.currentTimeMillis(),
            )
            if (draggedItems.size > 1 && state.isAnySelected) {
                onAllChapterSelected(false)
            }
            onAbsorbChaptersIntoFolder(
                draggedItems.map { it.chapter },
                targetFolder.folderRelPath,
                targetFolder.displayTitle,
                null,
                null,
                null,
            )
        }
    }
    val onRequestStackCreateFolder: (List<ChapterList.Item>, ChapterList.Item) -> Unit = { draggedItems, target ->
        val displayTitleOf: (Chapter) -> String = { ch ->
            ch.translatedName?.takeIf { it.isNotBlank() } ?: ch.name
        }
        val draggedOnlyIds = draggedItems.mapTo(hashSetOf()) { it.id } - target.id
        val combinedIds = buildSet {
            add(target.id)
            draggedItems.forEach { add(it.id) }
        }
        val orderedInView = (activeFolder?.chapters ?: partitionedFolders.topLevelItems)
            .filter { it.id in combinedIds }
            .map { it.chapter }
        val finalChapters = orderedInView.ifEmpty {
            (listOf(target) + draggedItems).distinctBy { it.id }.map { it.chapter }
        }
        val targetTitle = displayTitleOf(target.chapter)
        val initial = suggestLocalFolderName(
            titles = finalChapters.map(displayTitleOf),
            fallbackTitle = targetTitle,
        )
        pendingCreateFolderRequest = PendingCreateLocalFolder(
            chapters = finalChapters,
            draggedIds = draggedOnlyIds,
            targetChapterId = target.id,
            initialName = initial,
            targetCustomOrder = target.chapter.sourceOrder.toLong(),
            clearSelectionOnConfirm = draggedItems.size > 1,
        )
    }
    if (!isTabletUi) {
        MangaScreenSmallImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            nextUpdate = nextUpdate,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            navigateUp = effectiveNavigateUp,
            onClickHome = onClickHome,
            onChapterClicked = onChapterClicked,
            onDownloadChapter = onDownloadChapter,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            onCopyTagToClipboard = onCopyTagToClipboard,
            onRandomClicked = onRandomClicked,
            onClickRandomGoodDoujin = onClickRandomGoodDoujin,
            onAudioClicked = onAudioClicked,
            onFilterClicked = onFilterButtonClicked,
            onRefresh = onRefresh,
            onContinueReading = effectiveContinueReading,
            onSearch = onSearch,
            onLocalSearch = onLocalSearch,
            onOpenSource = onOpenSource,
            onCoverClicked = effectiveCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            onChapterTitleTranslationsClicked = onChapterTitleTranslationsClicked,
            onImportLocalChaptersClicked = onImportLocalChaptersClicked,
            onClearHistoryClicked = onClearHistoryClicked,
            onEditNotesClicked = onEditNotesClicked,
            onDeleteLocalMangaClicked = onDeleteLocalMangaClicked,
            chapterLayoutAvailable = chapterLayoutAvailable,
            chapterLayoutGridEnabled = chapterCoverGridEnabled,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiGoodDoujinClicked = onMultiGoodDoujinClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onDeleteLocalChaptersClicked = onDeleteLocalChaptersClicked,
            onMoveChaptersClicked = onMoveChaptersClicked,
            onChapterSwipe = onChapterSwipe,
            onFolderSwipe = { folder, action -> pendingFolderSwipe = folder to action },
            onReorderChapters = onReorderChapters,
            onDropExternalForItems = onDropExternalForItems,
            onAbsorbItemsIntoFolder = onAbsorbItemsIntoFolder,
            onRequestStackCreateFolder = onRequestStackCreateFolder,
            onRequestDirectCreateFolder = onRequestDirectCreateFolder,
            onDissolveLocalFolder = onDissolveLocalFolder,
            onEjectSelectedFromActiveFolder = onEjectSelectedFromActiveFolder,
            onOpenPickTargetFolder = onOpenPickTargetFolder,
            onEditChapterTranslatedTitle = onEditChapterTranslatedTitle,
            onEditFolderTranslatedTitle = onEditFolderTitleFromSelection,
            onChapterSelected = onChapterSelected,
            onChaptersSelected = onChaptersSelected,
            onInvertChaptersSelection = onInvertChaptersSelection,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            chapterPersonalLists = chapterPersonalLists,
            goodDoujinChapterIds = goodDoujinChapterIds,
            onMangaPersonalListsClicked = { showMangaPersonalListSheet = true },
            onChaptersPersonalListsClicked = onPersonalListsChaptersClicked,
            partitionedFolders = partitionedFolders,
            activeFolder = activeFolder,
            suppressedDragVisibleIds = suppressedDragVisibleIds,
            pendingCreateStandby = pendingCreateFolderRequest,
            folderPulseEvent = folderPulseEvent,
            exitCatchPulse = exitCatchPulse,
            folderExitTransition = folderExitTransition,
            landedChapterPulse = landedChapterPulse,
            onActiveGridDragStateChanged = { activeGridDragStateRef[0] = it },
            onOpenFolder = onOpenFolder,
            onExitFolder = onExitFolder,
        )
    } else {
        MangaScreenLargeImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            nextUpdate = nextUpdate,
            navigateUp = effectiveNavigateUp,
            onClickHome = onClickHome,
            onChapterClicked = onChapterClicked,
            onDownloadChapter = onDownloadChapter,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            onCopyTagToClipboard = onCopyTagToClipboard,
            onRandomClicked = onRandomClicked,
            onClickRandomGoodDoujin = onClickRandomGoodDoujin,
            onAudioClicked = onAudioClicked,
            onFilterButtonClicked = onFilterButtonClicked,
            onRefresh = onRefresh,
            onContinueReading = effectiveContinueReading,
            onSearch = onSearch,
            onLocalSearch = onLocalSearch,
            onOpenSource = onOpenSource,
            onCoverClicked = effectiveCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            onChapterTitleTranslationsClicked = onChapterTitleTranslationsClicked,
            onImportLocalChaptersClicked = onImportLocalChaptersClicked,
            onClearHistoryClicked = onClearHistoryClicked,
            onEditNotesClicked = onEditNotesClicked,
            onDeleteLocalMangaClicked = onDeleteLocalMangaClicked,
            chapterLayoutAvailable = chapterLayoutAvailable,
            chapterLayoutGridEnabled = chapterCoverGridEnabled,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiGoodDoujinClicked = onMultiGoodDoujinClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onDeleteLocalChaptersClicked = onDeleteLocalChaptersClicked,
            onMoveChaptersClicked = onMoveChaptersClicked,
            onChapterSwipe = onChapterSwipe,
            onFolderSwipe = { folder, action -> pendingFolderSwipe = folder to action },
            onReorderChapters = onReorderChapters,
            onDropExternalForItems = onDropExternalForItems,
            onAbsorbItemsIntoFolder = onAbsorbItemsIntoFolder,
            onRequestStackCreateFolder = onRequestStackCreateFolder,
            onRequestDirectCreateFolder = onRequestDirectCreateFolder,
            onDissolveLocalFolder = onDissolveLocalFolder,
            onEjectSelectedFromActiveFolder = onEjectSelectedFromActiveFolder,
            onOpenPickTargetFolder = onOpenPickTargetFolder,
            onEditChapterTranslatedTitle = onEditChapterTranslatedTitle,
            onEditFolderTranslatedTitle = onEditFolderTitleFromSelection,
            onChapterSelected = onChapterSelected,
            onChaptersSelected = onChaptersSelected,
            onInvertChaptersSelection = onInvertChaptersSelection,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            chapterPersonalLists = chapterPersonalLists,
            goodDoujinChapterIds = goodDoujinChapterIds,
            onMangaPersonalListsClicked = { showMangaPersonalListSheet = true },
            onChaptersPersonalListsClicked = onPersonalListsChaptersClicked,
            partitionedFolders = partitionedFolders,
            activeFolder = activeFolder,
            suppressedDragVisibleIds = suppressedDragVisibleIds,
            pendingCreateStandby = pendingCreateFolderRequest,
            folderPulseEvent = folderPulseEvent,
            exitCatchPulse = exitCatchPulse,
            folderExitTransition = folderExitTransition,
            landedChapterPulse = landedChapterPulse,
            onActiveGridDragStateChanged = { activeGridDragStateRef[0] = it },
            onOpenFolder = onOpenFolder,
            onExitFolder = onExitFolder,
        )
    }

    pendingFolderSwipe?.let { (folder, action) ->
        FolderSwipeConfirmDialog(
            folder = folder,
            action = action,
            onDismissRequest = { pendingFolderSwipe = null },
            onConfirm = {
                pendingFolderSwipe = null
                val folderChapters = folder.chapters.map { it.chapter }
                when (action) {
                    LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
                        onMultiMarkAsReadClicked(folderChapters, !folder.allRead)
                    }
                    LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin,
                    LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
                    -> {
                        onMultiGoodDoujinClicked(folderChapters, !folder.allGoodDoujin)
                    }
                    else -> Unit
                }
            },
        )
    }

    editingTitleFolder?.let { folder ->
        EditFolderTranslatedTitleDialog(
            folder = folder,
            onDismissRequest = { editingTitleFolder = null },
            onSave = { value ->
                onEditFolderTranslatedTitle(folder.folderRelPath, value)
                editingTitleFolder = null
            },
        )
    }

    pendingCreateFolderRequest?.let { req ->
        CreateLocalFolderDialog(
            initialName = req.initialName,
            chapterCount = req.chapters.size,
            onDismissRequest = {
                req.targetChapterId?.let { targetId ->
                    activeGridDragStateRef[0]?.cancelCreateStandby(req.draggedIds, targetId)
                }
                pendingCreateFolderRequest = null
            },
            onConfirm = { name ->
                if (req.draggedIds.isNotEmpty()) {
                    activeGridDragStateRef[0]?.confirmCreateStandby(req.draggedIds)
                }
                pendingCreateFolderRequest = null
                val cleanName = name.trim()
                if (cleanName.isNotEmpty()) {
                    pendingBornFolderName = cleanName to req.chapters.size
                }
                if (req.draggedIds.isNotEmpty()) {
                    pendingMutationHiddenIds = pendingMutationHiddenIds + req.draggedIds
                }
                if (req.clearSelectionOnConfirm && state.isAnySelected) {
                    onAllChapterSelected(false)
                }
                onCreateFolderFromChapters(req.chapters, name, req.targetCustomOrder)
            },
        )
    }

    pendingPickTargetFolder?.let { req ->
        PickTargetLocalFolderDialog(
            title = req.title,
            folders = req.candidateFolders,
            onDismissRequest = { pendingPickTargetFolder = null },
            onSelectFolder = { targetFolder ->
                pendingPickTargetFolder = null
                if (state.isAnySelected) {
                    onAllChapterSelected(false)
                }
                folderPulseEvent = FolderPulseEvent(
                    folderRelPath = targetFolder.folderRelPath,
                    kind = ChapterCardPulseKind.SWALLOW,
                    count = req.chapters.size,
                    key = System.currentTimeMillis(),
                )
                val srcRel = req.sourceFolderRelPath
                onAbsorbChaptersIntoFolder(
                    req.chapters,
                    targetFolder.folderRelPath,
                    targetFolder.displayTitle,
                    srcRel,
                    if (srcRel != null) {
                        {
                            if (activeFolderRelPath == srcRel) {
                                activeFolderRelPath = null
                                folderExitTransition = FolderExitTransitionPhase.ENTERING
                            }
                        }
                    } else {
                        null
                    },
                    if (srcRel != null) {
                        { restoredRel ->
                            exitingFolderHold = null
                            folderExitTransition = FolderExitTransitionPhase.IDLE
                            activeFolderRelPath = restoredRel
                        }
                    } else {
                        null
                    },
                )
            },
        )
    }

    if (showFolderCoverDialog && activeFolder != null) {
        LocalFolderCoverDialog(
            folder = activeFolder,
            onPickFromGallery = { folderCoverPicker.launch("image/*") },
            onPickFromChapter = { showPickFolderCoverChapterDialog = true },
            onResetCover = { onResetFolderCover(activeFolder.folderRelPath) },
            onDismissRequest = {
                showPickFolderCoverChapterDialog = false
                showFolderCoverDialog = false
            },
        )
    }

    if (showPickFolderCoverChapterDialog && activeFolder != null) {
        PickFolderCoverChapterDialog(
            folder = activeFolder,
            displayMode = state.manga.displayMode,
            onSelectChapter = { chapter ->
                showPickFolderCoverChapterDialog = false
                onUpdateFolderCoverFromChapter(activeFolder.folderRelPath, chapter)
            },
            onDismissRequest = { showPickFolderCoverChapterDialog = false },
        )
    }

    if (showMangaPersonalListSheet) {
        if (state.manga.isMienna()) {
            val initialIds = remember(state.mangaPersonalListBadges) {
                state.mangaPersonalListBadges.mapTo(hashSetOf()) { it.first.id }
            }
            PersonalListBatchPickerSheet(
                store = personalListStore,
                title = state.manga.title,
                initialSelectedListIds = initialIds,
                listsOverride = state.personalLists,
                onDismissRequest = { showMangaPersonalListSheet = false },
                onConfirm = { targetIds, _ ->
                    showMangaPersonalListSheet = false
                    onMiennaSaveWorkPersonalLists(targetIds)
                },
            )
        } else {
            PersonalListPickerSheet(
                store = personalListStore,
                title = state.manga.title,
                mangaId = state.manga.id,
                chapterId = null,
                initialScope = PickerGranularity.MANGA,
                allowScopeSwitch = false,
                onDismissRequest = { showMangaPersonalListSheet = false },
                onSaved = {},
            )
        }
    }

    pendingChaptersForPersonalList?.let { chapters ->
        if (state.manga.isMienna()) {
            val initialCommon = remember(chapters, chapterPersonalLists) {
                chapters
                    .map { ch -> chapterPersonalLists[ch.id].orEmpty().mapTo(hashSetOf()) { it.id } }
                    .reduceOrNull { acc, set -> acc.intersect(set).toHashSet() }
                    .orEmpty()
            }
            val pickerTitle = if (chapters.size == 1) {
                val single = chapters.single()
                single.translatedName?.takeIf { it.isNotBlank() } ?: single.name
            } else {
                stringResource(MR.strings.personal_list_item_count, chapters.size)
            }
            PersonalListBatchPickerSheet(
                store = personalListStore,
                title = pickerTitle,
                initialSelectedListIds = initialCommon,
                listsOverride = state.personalLists,
                onDismissRequest = { pendingChaptersForPersonalList = null },
                onConfirm = { targetIds, _ ->
                    pendingChaptersForPersonalList = null
                    onAllChapterSelected(false)
                    onMiennaSaveChaptersPersonalLists(chapters, targetIds)
                },
            )
        } else if (chapters.size == 1) {
            val single = chapters.single()
            PersonalListPickerSheet(
                store = personalListStore,
                title = single.translatedName?.takeIf { it.isNotBlank() } ?: single.name,
                subtitle = state.manga.title,
                mangaId = state.manga.id,
                chapterId = single.id,
                initialScope = PickerGranularity.CHAPTER,
                allowScopeSwitch = false,
                onDismissRequest = { pendingChaptersForPersonalList = null },
                onSaved = { onAllChapterSelected(false) },
            )
        } else {
            val initialCommon = remember(chapters, chapterPersonalLists) {
                chapters
                    .map { ch -> chapterPersonalLists[ch.id].orEmpty().mapTo(hashSetOf()) { it.id } }
                    .reduceOrNull { acc, set -> acc.intersect(set).toHashSet() }
                    .orEmpty()
            }
            PersonalListBatchPickerSheet(
                store = personalListStore,
                title = stringResource(MR.strings.personal_list_item_count, chapters.size),
                initialSelectedListIds = initialCommon,
                onDismissRequest = { pendingChaptersForPersonalList = null },
                onConfirm = { targetIds, note ->
                    onAllChapterSelected(false)
                    scope.launch {
                        personalListStore.setChaptersLists(
                            mangaId = state.manga.id,
                            chapterIds = chapters.map { it.id },
                            targetListIds = targetIds,
                            note = note.takeIf { it.isNotBlank() },
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun MangaScreenSmallImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onClickHome: (() -> Unit)? = null,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onRandomClicked: (() -> Unit)? = null,
    onClickRandomGoodDoujin: (() -> Unit)? = null,
    onAudioClicked: (() -> Unit)? = null,
    onFilterClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,
    onLocalSearch: (query: String) -> Unit,
    onOpenSource: () -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onChapterTitleTranslationsClicked: (() -> Unit)?,
    onImportLocalChaptersClicked: (() -> Unit)?,
    onClearHistoryClicked: () -> Unit,
    onEditNotesClicked: () -> Unit,
    onDeleteLocalMangaClicked: (() -> Unit)? = null,

    // For chapter layout action
    chapterLayoutAvailable: Boolean,
    chapterLayoutGridEnabled: Boolean,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiGoodDoujinClicked: (List<Chapter>, marked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onDeleteLocalChaptersClicked: (List<Chapter>) -> Unit,
    onMoveChaptersClicked: (List<Chapter>) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onFolderSwipe: (LocalFolderUiGroup, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onReorderChapters: (List<Long>) -> Unit,
    onDropExternalForItems: (List<ChapterList.Item>, LocalFolderUiGroup?, MangaDetailDropTarget) -> Unit,
    onAbsorbItemsIntoFolder: (List<ChapterList.Item>, LocalFolderUiGroup) -> Unit,
    onRequestStackCreateFolder: (List<ChapterList.Item>, ChapterList.Item) -> Unit,
    onRequestDirectCreateFolder: (List<Chapter>) -> Unit,
    onDissolveLocalFolder: (LocalFolderUiGroup) -> Unit,
    onEjectSelectedFromActiveFolder: (List<Chapter>) -> Unit,
    onOpenPickTargetFolder: (String, List<Chapter>, Set<String>, String?) -> Unit,
    onEditChapterTranslatedTitle: (ChapterList.Item) -> Unit,
    onEditFolderTranslatedTitle: (LocalFolderUiGroup) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChaptersSelected: (Collection<Long>, Boolean) -> Unit,
    onInvertChaptersSelection: (Collection<Long>) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,

    // Personal lists & good doujins
    chapterPersonalLists: Map<Long, List<PersonalList>>,
    goodDoujinChapterIds: Set<Long>,
    onMangaPersonalListsClicked: () -> Unit,
    onChaptersPersonalListsClicked: (List<Chapter>) -> Unit,

    // Local 3-level folders
    partitionedFolders: PartitionedLocalChapters,
    activeFolder: LocalFolderUiGroup?,
    suppressedDragVisibleIds: Set<Long> = emptySet(),
    pendingCreateStandby: PendingCreateLocalFolder? = null,
    folderPulseEvent: FolderPulseEvent? = null,
    exitCatchPulse: Pair<Int, Long>? = null,
    folderExitTransition: FolderExitTransitionPhase = FolderExitTransitionPhase.IDLE,
    landedChapterPulse: Pair<Set<Long>, Long>? = null,
    onActiveGridDragStateChanged: (ChapterGridDragState) -> Unit = {},
    onOpenFolder: (LocalFolderUiGroup) -> Unit,
    onExitFolder: () -> Unit,
) {
    val context = LocalContext.current
    val folderScopeKey = activeFolder?.folderRelPath
    // 顶层列表与合集子列表各自持有独立的 LazyListState：进入合集时从 (0, 0) 首帧直出，
    // 退出合集时无需等待 withFrameNanos 再 scrollToItem，首帧即精确落回离开前的像素位置。
    val topListState = rememberLazyListState()
    val folderListState = rememberSaveable(
        state.manga.id,
        folderScopeKey,
        saver = LazyListState.Saver,
    ) {
        LazyListState(0, 0)
    }
    val chapterListState = if (folderScopeKey != null) folderListState else topListState
    val atListEnd = rememberAtListEnd(chapterListState)
    val handleOpenFolder: (LocalFolderUiGroup) -> Unit = onOpenFolder

    val selection = rememberMangaVisibleSelectionState(
        state = state,
        partitionedFolders = partitionedFolders,
        activeFolder = activeFolder,
        onChapterSelected = onChapterSelected,
        onChaptersSelected = onChaptersSelected,
        onAllChapterSelected = onAllChapterSelected,
        onInvertSelection = onInvertSelection,
        onInvertChaptersSelection = onInvertChaptersSelection,
    )
    val folderByRepId = selection.folderByRepId
    val chapters = remember(selection.chapters, suppressedDragVisibleIds) {
        if (suppressedDragVisibleIds.isEmpty()) {
            selection.chapters
        } else {
            selection.chapters.filterNot { it.id in suppressedDragVisibleIds }
        }
    }
    val isAnySelected = selection.isAnySelected
    val isAnyChapterSelected = selection.isAnyChapterSelected
    val onToggleVisibleItemSelection = selection.onToggleVisibleItemSelection

    // Both the bottom bar and the content padding need to know that a chapter is travelling, not
    // merely held: a long press that never moves must keep the bar where it is, or the bar would
    // duck out and bounce back on every plain long press. The grid reports it from its own drag
    // state, the list from the gesture observer in sharedChapterItems.
    var gridDragging by remember { mutableStateOf(false) }
    var chapterDragMoved by remember { mutableStateOf(false) }
    var listDraggingItemId by remember(folderScopeKey) { mutableStateOf<Long?>(null) }
    val isDraggingChapter = gridDragging || chapterDragMoved
    val coverDropEnabled = state.manga.isLocal()
    val dropCoordinator = remember(folderScopeKey) { MangaDetailDropCoordinator() }
    val coverDropTargetKind = when {
        !coverDropEnabled -> MangaDetailDropTarget.NONE
        activeFolder != null -> MangaDetailDropTarget.FOLDER_COVER
        else -> MangaDetailDropTarget.WORK_COVER
    }
    val folderOrgEnabled = coverDropEnabled &&
        state.chapters.none { it.chapter.url.isSingleChapterChapterUrl() }
    val exitFolderDropEnabled = folderOrgEnabled && activeFolder != null
    val folderCenterInteractEnabled = folderOrgEnabled && activeFolder == null
    dropCoordinator.updateTargetKind(coverDropTargetKind)
    dropCoordinator.updateExitFolderEnabled(exitFolderDropEnabled)
    dropCoordinator.updateCreateFolderEnabled(folderCenterInteractEnabled)
    val coverDropHintLabel = stringResource(
        if (activeFolder != null) MR.strings.local_folder_cover_drop_hint else MR.strings.manga_cover_drop_hint,
    )
    val coverDropReleaseLabel = stringResource(
        if (activeFolder != null) MR.strings.local_folder_cover_drop_release else MR.strings.manga_cover_drop_release,
    )
    val coverDropDockLabel = stringResource(
        if (activeFolder != null) {
            MR.strings.local_folder_cover_drop_dock_label
        } else {
            MR.strings.manga_cover_drop_dock_label
        },
    )
    val exitFolderHintLabel = stringResource(MR.strings.local_folder_drag_exit_hint)
    val exitFolderReleaseLabel = stringResource(MR.strings.local_folder_drag_exit_release)
    val exitFolderDockLabel = stringResource(MR.strings.local_folder_drag_exit_dock_label)
    val cancelDragDockLabel = stringResource(MR.strings.manga_drag_cancel_dock_label)
    val absorbFolderReleaseLabel = stringResource(MR.strings.local_folder_drag_absorb_release)
    val createFolderReleaseLabel = stringResource(MR.strings.local_folder_drag_create_release)
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dropSlopPx = with(density) { COVER_DROP_HIT_SLOP.toPx() }
    var listTopLeft by remember { mutableStateOf(Offset.Zero) }
    var overlayRootOrigin by remember { mutableStateOf(Offset.Zero) }
    var overlayGridDragState by remember(folderScopeKey) { mutableStateOf<ChapterGridDragState?>(null) }

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    // 标题选区由原生 TextView 的 ActionMode 管理。原生 TextView 点击同窗口内其它非可聚焦
    // 区域时不会自动收掉选区，所以「点外部关闭」得自己补：返回键走 BackHandler，点空白处
    // 走下面 Scaffold 上的 pointerInput（只在选区激活时运行，点标题内让位、点标题外 clear）。
    val titleSelection = remember { TitleSelectionController() }
    BackHandler(enabled = titleSelection.isActive) { titleSelection.clear() }
    BackHandler(enabled = activeFolder != null && !isAnySelected && !titleSelection.isActive) {
        onExitFolder()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayRootOrigin = it.positionInRoot() },
    ) {
        Scaffold(
            modifier = Modifier.pointerInput(titleSelection.isActive) {
                if (!titleSelection.isActive) return@pointerInput
                awaitEachGesture {
                    if (titleSelection.isOutsideTitle(awaitFirstDown(requireUnconsumed = false).position)) {
                        titleSelection.clear()
                    }
                }
            },
            floatingActionButtonPosition = FabPosition.Start,
            topBar = {
                // 按层级隔离顶栏透明度动画：同层级滚动时平滑渐变，进出合集时首帧直接匹配目标列表位置，
                // 避免合集名在顶部短暂淡出或退回深处时顶栏先透明一帧再淡入。
                val (titleAlpha, backgroundAlpha) = key(folderScopeKey) {
                    val isFirstItemVisible by remember(chapterListState) {
                        derivedStateOf { chapterListState.firstVisibleItemIndex == 0 }
                    }
                    val isFirstItemScrolled by remember(chapterListState) {
                        derivedStateOf { chapterListState.firstVisibleItemScrollOffset > 0 }
                    }
                    val animatedTitleAlpha by animateFloatAsState(
                        if (!isFirstItemVisible) 1f else 0f,
                        label = "Top Bar Title",
                    )
                    val animatedBackgroundAlpha by animateFloatAsState(
                        if (!isFirstItemVisible || isFirstItemScrolled) 1f else 0f,
                        label = "Top Bar Background",
                    )
                    animatedTitleAlpha to animatedBackgroundAlpha
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    MangaToolbar(
                        title = activeFolder?.displayTitle ?: state.manga.title,
                        hasFilters = state.filterActive,
                        navigateUp = navigateUp,
                        onClickHome = onClickHome,
                        onClickAudio = onAudioClicked,
                        onClickFilter = onFilterClicked,
                        onClickShare = onShareClicked,
                        onClickDownload = onDownloadActionClicked,
                        onClickEditCategory = onEditCategoryClicked,
                        onClickRefresh = onRefresh,
                        onClickMigrate = onMigrateClicked,
                        onClickChapterTitleTranslations = onChapterTitleTranslationsClicked,
                        onClickImportLocalChapters = onImportLocalChaptersClicked,
                        onClickClearHistory = onClearHistoryClicked,
                        onClickEditNotes = onEditNotesClicked,
                        onClickDeleteLocalFiles = onDeleteLocalMangaClicked,
                        onClickEditFolderTitle = activeFolder
                            ?.takeIf { folderOrgEnabled }
                            ?.let { folder -> { onEditFolderTranslatedTitle(folder) } },
                        onClickDissolveFolder = activeFolder
                            ?.takeIf { folderOrgEnabled }
                            ?.let { folder -> { onDissolveLocalFolder(folder) } },
                        actionModeCounter = selection.selectedChapterCount,
                        onCancelActionMode = { onAllChapterSelected(false) },
                        onSelectAll = selection.onSelectAllVisible,
                        onInvertSelection = selection.onInvertVisibleSelection,
                        titleAlphaProvider = { titleAlpha },
                        backgroundAlphaProvider = { backgroundAlpha },
                    )
                    if (coverDropEnabled) {
                        MangaDetailTopDragBar(
                            visible = dropCoordinator.showTopDragBar,
                            showCoverSlot = dropCoordinator.showTopBarCoverSlot,
                            coverHighlighted = dropCoordinator.isTopBarCoverHighlighted,
                            coverModel = activeFolder?.buildCoverRequest(context) ?: state.manga,
                            coverLabel = coverDropDockLabel,
                            onCoverPlaced = dropCoordinator::onFloatingCoverPlaced,
                            onCoverDisposed = dropCoordinator::clearFloatingCoverBounds,
                            showExitSlot = dropCoordinator.showTopBarExitSlot,
                            exitHighlighted = dropCoordinator.isTopBarExitHighlighted,
                            exitLabel = exitFolderDockLabel,
                            onExitPlaced = dropCoordinator::onFloatingExitPlaced,
                            onExitDisposed = dropCoordinator::clearFloatingExitBounds,
                            showCreateSlot = dropCoordinator.showTopBarCreateSlot,
                            createHighlighted = dropCoordinator.isTopBarCreateHighlighted,
                            createLabel = createFolderReleaseLabel,
                            onCreatePlaced = dropCoordinator::onFloatingCreatePlaced,
                            onCreateDisposed = dropCoordinator::clearFloatingCreateBounds,
                            cancelHighlighted = dropCoordinator.isTopBarCancelHighlighted,
                            cancelLabel = cancelDragDockLabel,
                            onCancelPlaced = dropCoordinator::onFloatingCancelPlaced,
                            onCancelDisposed = dropCoordinator::clearFloatingCancelBounds,
                            exitCatchCount = exitCatchPulse?.first ?: 0,
                            exitCatchKey = exitCatchPulse?.second ?: 0L,
                            exitCatchLabel = when (val count = exitCatchPulse?.first ?: 0) {
                                0 -> ""
                                1 -> stringResource(MR.strings.local_folder_ejected_one_undo)
                                else -> stringResource(MR.strings.local_folder_ejected_many_undo, count)
                            },
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            },
            bottomBar = {
                SharedMangaBottomActionMenu(
                    selected = selection.selectedChapters,
                    selectedVisibleItems = selection.selectedVisibleItems,
                    folderByRepId = selection.folderByRepId,
                    singleSelectedFolder = selection.singleSelectedFolder,
                    activeFolder = activeFolder,
                    allFolders = partitionedFolders.folders,
                    folderOrgEnabled = folderOrgEnabled,
                    suppressed = isDraggingChapter,
                    goodDoujinEnabled = state.manga.isLocalLike(),
                    isLocalManga = state.manga.isLocal(),
                    onMultiBookmarkClicked = onMultiBookmarkClicked,
                    onMultiGoodDoujinClicked = onMultiGoodDoujinClicked,
                    onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                    chapterList = chapters,
                    onDownloadChapter = onDownloadChapter,
                    onMultiDeleteClicked = onMultiDeleteClicked,
                    onDeleteLocalChaptersClicked = onDeleteLocalChaptersClicked,
                    onMoveChaptersClicked = onMoveChaptersClicked,
                    onRequestDirectCreateFolder = onRequestDirectCreateFolder,
                    onDissolveLocalFolder = onDissolveLocalFolder,
                    onEjectSelectedFromActiveFolder = onEjectSelectedFromActiveFolder,
                    onOpenPickTargetFolder = onOpenPickTargetFolder,
                    goodDoujinChapterIds = goodDoujinChapterIds,
                    onPersonalListsClicked = onChaptersPersonalListsClicked,
                    onEditChapterTranslatedTitle = onEditChapterTranslatedTitle,
                    onEditFolderTranslatedTitle = onEditFolderTranslatedTitle,
                    fillFraction = 1f,
                )
            },
            snackbarHost = { AutoDismissSnackbarHost(hostState = snackbarHostState) },
            // Deliberately no floatingActionButton slot: the scaffold reserves a bottom band
            // for it and hands that band to the content padding, which would leave the chapter
            // list short of the bottom edge. The button is anchored over the list instead, with
            // the same formula as the one on the local source listing, so it rests at the same
            // spot on both screens.
        ) { contentPadding ->
            val topPadding = contentPadding.calculateTopPadding()
            val layoutDirection = LocalLayoutDirection.current
            // The bottom bar hands its height back to the content padding when it steps aside for a
            // drag, which would slide the whole list up under the finger mid-gesture. Holding on to
            // the height the list already had keeps the rows still until the drag is over. The value
            // is captured on the frame the drag starts, before the bar has been re-measured away, so
            // nothing moves on the way in either.
            val liveBottomPadding = contentPadding.calculateBottomPadding()
            val dragStartBottomPadding = remember(isDraggingChapter) { liveBottomPadding }
            val bottomPadding = if (isDraggingChapter) {
                maxOf(liveBottomPadding, dragStartBottomPadding)
            } else {
                liveBottomPadding
            }
            val chapterContentPadding = PaddingValues(
                start = contentPadding.calculateStartPadding(layoutDirection),
                end = contentPadding.calculateEndPadding(layoutDirection),
                bottom = bottomPadding,
            )
            val reorderScrollPadding = PaddingValues(
                start = contentPadding.calculateStartPadding(layoutDirection),
                top = topPadding,
                end = contentPadding.calculateEndPadding(layoutDirection),
                bottom = bottomPadding,
            )
            val reorderController = rememberMangaChapterReorderController(
                folderScopeKey = folderScopeKey,
                chapters = chapters,
                folderByRepId = folderByRepId,
                mangaSorting = state.manga.sorting,
                chapterListState = chapterListState,
                scrollPadding = reorderScrollPadding,
                onReorderChapters = onReorderChapters,
                onGridDraggingChanged = { gridDragging = it },
                onResetChapterDragMoved = {
                    chapterDragMoved = false
                    listDraggingItemId = null
                    dropCoordinator.resetDrag()
                },
                dropCoordinator = dropCoordinator,
                coverDropEnabled = coverDropEnabled,
                folderCenterInteractEnabled = folderCenterInteractEnabled,
                freezeSync = pendingCreateStandby != null,
                dropSlopPx = dropSlopPx,
                onDropTargetEntered = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                onDropExternalForItems = onDropExternalForItems,
                onAbsorbItemsIntoFolder = onAbsorbItemsIntoFolder,
                onRequestStackCreateFolder = onRequestStackCreateFolder,
                onClearSelection = { onAllChapterSelected(false) },
            )
            val chapterItems = reorderController.chapterItems
            val reorderableState = reorderController.reorderableState
            val gridDragState = reorderController.gridDragState
            SideEffect {
                overlayGridDragState = gridDragState
                onActiveGridDragStateChanged(gridDragState)
            }
            val commitReorder = reorderController.commitReorder
            val topPaddingPx = with(density) { topPadding.toPx() }
            val bottomPaddingPx = with(density) { bottomPadding.toPx() }
            // 顶栏动作栏已收进 MangaToolbar 区域，顶栏下方整片区域全部留给纯净向上自动滚动
            gridDragState.updateScrollInsets(topPaddingPx, bottomPaddingPx)
            val transitionAlpha = remember { Animatable(1f) }
            val transitionSlideDp = remember { Animatable(0f) }
            LaunchedEffect(folderExitTransition) {
                when (folderExitTransition) {
                    FolderExitTransitionPhase.EXITING -> {
                        launch { transitionAlpha.animateTo(0f, tween(165, easing = FastOutSlowInEasing)) }
                        launch { transitionSlideDp.animateTo(14f, tween(165, easing = FastOutSlowInEasing)) }
                    }
                    FolderExitTransitionPhase.ENTERING -> {
                        transitionAlpha.snapTo(0f)
                        transitionSlideDp.snapTo(-14f)
                        launch { transitionAlpha.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
                        launch { transitionSlideDp.animateTo(0f, tween(220, easing = FastOutSlowInEasing)) }
                    }
                    FolderExitTransitionPhase.IDLE -> {
                        transitionAlpha.snapTo(1f)
                        transitionSlideDp.snapTo(0f)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = transitionAlpha.value
                        translationX = transitionSlideDp.value.dp.toPx()
                    },
            ) {
                PullRefresh(
                    refreshing = state.isRefreshingData,
                    onRefresh = onRefresh,
                    enabled = !isAnySelected,
                    indicatorPadding = PaddingValues(top = topPadding),
                ) {
                    VerticalFastScroller(
                        listState = chapterListState,
                        proportionalThumb = true,
                        listKey = folderScopeKey to chapterLayoutGridEnabled,
                        topContentPadding = topPadding,
                        endContentPadding = contentPadding.calculateEndPadding(layoutDirection),
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxHeight()
                                .onGloballyPositioned { coords ->
                                    gridDragState.onListPlaced(coords)
                                    val topLeft = coords.positionInRoot()
                                    listTopLeft = topLeft
                                    dropCoordinator.onViewportTopChanged(topLeft.y + topPaddingPx)
                                }
                                .chapterGridDragSource(
                                    state = gridDragState,
                                    enabled = chapterLayoutAvailable && chapterLayoutGridEnabled,
                                    onLongPressInPlace = { itemId, onTitle ->
                                        val targetItem = chapterItems.firstOrNull { it.id == itemId }
                                        val targetFolder = targetItem?.let { folderByRepId[it.id] }
                                        onChapterGridLongPress(
                                            item = targetItem,
                                            folder = targetFolder,
                                            onTitle = onTitle && !isAnyChapterSelected,
                                            context = context,
                                            onSelect = { item ->
                                                onToggleVisibleItemSelection(item, !item.selected, true)
                                            },
                                        )
                                    },
                                )
                                .observeListDragDropTarget(
                                    enabled = coverDropEnabled && !(chapterLayoutAvailable && chapterLayoutGridEnabled),
                                    isListDragging = { listDraggingItemId != null },
                                    listTopLeftProvider = { listTopLeft },
                                    dropCoordinator = dropCoordinator,
                                    slopPx = dropSlopPx,
                                    onEnterTarget = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                )
                                .twoFingerScrollDuringReorder(
                                    reorderableState = reorderableState,
                                    listState = chapterListState,
                                    extraDragging = { gridDragState.isDragging },
                                    onScrollingChanged = gridDragState::updateExternalScrolling,
                                ),
                            state = chapterListState,
                            contentPadding = chapterContentPadding,
                        ) {
                            item(
                                key = MangaScreenItem.INFO_BOX,
                                contentType = MangaScreenItem.INFO_BOX,
                            ) {
                                MangaInfoBox(
                                    isTabletUi = false,
                                    appBarPadding = topPadding,
                                    manga = state.manga,
                                    sourceName = remember { state.source.getNameForMangaInfo() },
                                    isStubSource = remember { state.source is StubSource },
                                    onCoverClick = onCoverClicked,
                                    doSearch = onSearch,
                                    searchLocal = onLocalSearch,
                                    onOpenSource = if (activeFolder != null) onExitFolder else onOpenSource,
                                    titleSelection = titleSelection,
                                    coverModelOverride = activeFolder?.coverModel,
                                    coverCacheKey = activeFolder?.coverCacheKey,
                                    titleOverride = activeFolder?.displayTitle,
                                    sourceNameOverride = activeFolder?.let { state.manga.title },
                                    onCoverBoundsChanged = if (coverDropEnabled) {
                                        dropCoordinator::onInlineCoverPlaced
                                    } else {
                                        null
                                    },
                                    onCoverDisposed = if (coverDropEnabled) {
                                        dropCoordinator::clearInlineCoverBounds
                                    } else {
                                        null
                                    },
                                    isCoverDropAvailable = dropCoordinator.isInlineCoverDropAvailable,
                                    isCoverDropHighlighted = dropCoordinator.isInlineCoverHighlighted,
                                    coverDropHintLabel = coverDropHintLabel,
                                    coverDropActiveLabel = coverDropReleaseLabel,
                                )
                            }

                            item(
                                key = MangaScreenItem.ACTION_ROW,
                                contentType = MangaScreenItem.ACTION_ROW,
                            ) {
                                MangaActionRow(
                                    favorite = state.manga.favorite,
                                    trackingCount = state.trackingCount,
                                    nextUpdate = nextUpdate,
                                    isUserIntervalMode = state.manga.fetchInterval < 0,
                                    isLocalSource = state.manga.isLocalLike(),
                                    onAddToLibraryClicked = onAddToLibraryClicked,
                                    onWebViewClicked = onWebViewClicked,
                                    onWebViewLongClicked = onWebViewLongClicked,
                                    onTrackingClicked = onTrackingClicked,
                                    onEditIntervalClicked = onEditIntervalClicked,
                                    onEditCategory = onEditCategoryClicked,
                                    personalListBadges = state.mangaPersonalListBadges,
                                    onPersonalListsClicked = onMangaPersonalListsClicked,
                                )
                            }

                            item(
                                key = MangaScreenItem.DESCRIPTION_WITH_TAG,
                                contentType = MangaScreenItem.DESCRIPTION_WITH_TAG,
                            ) {
                                ExpandableMangaDescription(
                                    defaultExpandState = state.isFromSource,
                                    description = state.manga.description,
                                    tagsProvider = { state.manga.genre },
                                    notes = state.manga.notes,
                                    isLocalSource = state.manga.isLocalLike(),
                                    onTagSearch = onTagSearch,
                                    onCopyTagToClipboard = onCopyTagToClipboard,
                                    onEditNotes = onEditNotesClicked,
                                )
                            }

                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                Column {
                                    // Separates the chapter list from everything above it. Local entries
                                    // have no description to break up the page, so the line is what
                                    // keeps the header from running straight into the action row.
                                    //
                                    // Inset to the content margin so the line, the count text under it
                                    // and the chapter rows all share one left edge; a full-bleed line
                                    // overshoots the text it belongs to and reads as detached.
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp),
                                    )
                                    if (activeFolder != null) {
                                        LocalFolderInlineHeader(
                                            mangaTitle = state.manga.title,
                                            folder = activeFolder,
                                            enabled = !isAnySelected,
                                            onBackToAuthor = onExitFolder,
                                            onBoundsChanged = if (exitFolderDropEnabled) {
                                                dropCoordinator::onInlineExitPlaced
                                            } else {
                                                null
                                            },
                                            onDisposed = if (exitFolderDropEnabled) {
                                                dropCoordinator::clearInlineExitBounds
                                            } else {
                                                null
                                            },
                                            isExitDropAvailable = dropCoordinator.isInlineExitDropAvailable,
                                            isExitDropHighlighted = dropCoordinator.isInlineExitHighlighted,
                                            exitHintLabel = exitFolderHintLabel,
                                            exitReleaseLabel = exitFolderReleaseLabel,
                                        )
                                    } else {
                                        ChapterHeader(
                                            enabled = !isAnySelected,
                                            chapterCount = partitionedFolders.topLevelCount,
                                            onClick = onFilterClicked,
                                        )
                                    }
                                }
                            }

                            // A narrowed list can legitimately come out empty - a scope the work
                            // carries no chapters for, or a filter nothing matches - and a page that
                            // just stops after its header reads as still loading. `state.chapters` is
                            // the unfiltered list, so it tells the two causes apart.
                            //
                            // Held back while a fetch is in flight: an empty list then means "not read
                            // yet", not "nothing here", and saying so would flash on every first open.
                            if (
                                chapterItems.isEmpty() &&
                                !state.isRefreshingData &&
                                suppressedDragVisibleIds.isEmpty() &&
                                folderExitTransition != FolderExitTransitionPhase.EXITING
                            ) {
                                item(
                                    key = MangaScreenItem.EMPTY_CHAPTERS,
                                    contentType = MangaScreenItem.EMPTY_CHAPTERS,
                                ) {
                                    ChapterListEmptyState(
                                        hasChapters = state.chapters.isNotEmpty(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            sharedChapterItems(
                                manga = state.manga,
                                chapters = chapterItems,
                                allVisibleChapters = selection.chapters,
                                folderByRepId = folderByRepId,
                                pendingCreateStandby = pendingCreateStandby,
                                folderPulseEvent = folderPulseEvent,
                                landedChapterPulse = landedChapterPulse,
                                localChapterCoversEnabled = chapterLayoutAvailable,
                                localChapterCoverGridEnabled = chapterLayoutGridEnabled,
                                reorderableState = reorderableState,
                                gridDragState = gridDragState,
                                dropCoordinator = dropCoordinator,
                                coverDropEnabled = coverDropEnabled,
                                coverDropReleaseLabel = coverDropReleaseLabel,
                                exitFolderReleaseLabel = exitFolderReleaseLabel,
                                absorbFolderReleaseLabel = absorbFolderReleaseLabel,
                                createFolderReleaseLabel = createFolderReleaseLabel,
                                listDraggingItemId = listDraggingItemId,
                                listDraggingStackCount = reorderController.listDraggingStackCount,
                                onListDragStarted = { itemId ->
                                    listDraggingItemId = itemId
                                    reorderController.startListDrag(itemId)
                                },
                                onListDragStopped = { item, folder ->
                                    val dropped = dropCoordinator.activeTarget
                                    listDraggingItemId = null
                                    dropCoordinator.resetDrag()
                                    reorderController.finishListDrag(item, folder, dropped)
                                },
                                onReorder = { commitReorder() },
                                isAnyChapterSelected = isAnyChapterSelected,
                                isDraggingChapter = isDraggingChapter,
                                onChapterDragMovedChanged = { chapterDragMoved = it },
                                chapterSwipeStartAction = chapterSwipeStartAction,
                                chapterSwipeEndAction = chapterSwipeEndAction,
                                chapterPersonalLists = chapterPersonalLists,
                                goodDoujinChapterIds = goodDoujinChapterIds,
                                onChapterClicked = onChapterClicked,
                                onOpenFolder = handleOpenFolder,
                                onDownloadChapter = onDownloadChapter,
                                onChapterSelected = selection.onToggleVisibleItemSelection,
                                onChapterSwipe = onChapterSwipe,
                                onFolderSwipe = onFolderSwipe,
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = state.processedChapters.isNotEmpty() && !isAnySelected && !isDraggingChapter,
                    enter = fadeIn(tween(140)),
                    exit = fadeOut(tween(100)),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .windowInsetsPadding(
                            WindowInsets.systemBars
                                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Start),
                        )
                        .padding(start = 16.dp, bottom = 16.dp + BottomNavFabLift),
                ) {
                    RandomGestureFab(
                        gesturesEnabled = onRandomClicked != null || onClickRandomGoodDoujin != null,
                        atListEnd = atListEnd,
                        idleIcon = Icons.Filled.PlayArrow,
                        onTap = onContinueReading,
                        onRandomManga = { onRandomClicked?.invoke() },
                        onRandomGoodDoujin = { onClickRandomGoodDoujin?.invoke() },
                    )
                }
            }
        }
        overlayGridDragState?.let { activeDrag ->
            MangaGridDragFloatingOverlay(
                gridDragState = activeDrag,
                overlayRootOrigin = overlayRootOrigin,
                manga = state.manga,
                chapters = chapters,
                folderByRepId = folderByRepId,
                chapterPersonalLists = chapterPersonalLists,
                goodDoujinChapterIds = goodDoujinChapterIds,
                coverDropReleaseLabel = coverDropReleaseLabel,
                exitFolderReleaseLabel = exitFolderReleaseLabel,
                absorbFolderReleaseLabel = absorbFolderReleaseLabel,
                createFolderReleaseLabel = createFolderReleaseLabel,
            )
        }
    }
}

@Composable
fun MangaScreenLargeImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onClickHome: (() -> Unit)? = null,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onRandomClicked: (() -> Unit)? = null,
    onClickRandomGoodDoujin: (() -> Unit)? = null,
    onAudioClicked: (() -> Unit)? = null,
    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,
    onLocalSearch: (query: String) -> Unit,
    onOpenSource: () -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onChapterTitleTranslationsClicked: (() -> Unit)?,
    onImportLocalChaptersClicked: (() -> Unit)?,
    onClearHistoryClicked: () -> Unit,
    onEditNotesClicked: () -> Unit,
    onDeleteLocalMangaClicked: (() -> Unit)? = null,

    // For chapter layout action
    chapterLayoutAvailable: Boolean,
    chapterLayoutGridEnabled: Boolean,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiGoodDoujinClicked: (List<Chapter>, marked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onDeleteLocalChaptersClicked: (List<Chapter>) -> Unit,
    onMoveChaptersClicked: (List<Chapter>) -> Unit,

    // For swipe actions
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onFolderSwipe: (LocalFolderUiGroup, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onReorderChapters: (List<Long>) -> Unit,
    onDropExternalForItems: (List<ChapterList.Item>, LocalFolderUiGroup?, MangaDetailDropTarget) -> Unit,
    onAbsorbItemsIntoFolder: (List<ChapterList.Item>, LocalFolderUiGroup) -> Unit,
    onRequestStackCreateFolder: (List<ChapterList.Item>, ChapterList.Item) -> Unit,
    onRequestDirectCreateFolder: (List<Chapter>) -> Unit,
    onDissolveLocalFolder: (LocalFolderUiGroup) -> Unit,
    onEjectSelectedFromActiveFolder: (List<Chapter>) -> Unit,
    onOpenPickTargetFolder: (String, List<Chapter>, Set<String>, String?) -> Unit,
    onEditChapterTranslatedTitle: (ChapterList.Item) -> Unit,
    onEditFolderTranslatedTitle: (LocalFolderUiGroup) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChaptersSelected: (Collection<Long>, Boolean) -> Unit,
    onInvertChaptersSelection: (Collection<Long>) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,

    // Personal lists & good doujins
    chapterPersonalLists: Map<Long, List<PersonalList>>,
    goodDoujinChapterIds: Set<Long>,
    onMangaPersonalListsClicked: () -> Unit,
    onChaptersPersonalListsClicked: (List<Chapter>) -> Unit,

    // Local 3-level folders
    partitionedFolders: PartitionedLocalChapters,
    activeFolder: LocalFolderUiGroup?,
    suppressedDragVisibleIds: Set<Long> = emptySet(),
    pendingCreateStandby: PendingCreateLocalFolder? = null,
    folderPulseEvent: FolderPulseEvent? = null,
    exitCatchPulse: Pair<Int, Long>? = null,
    folderExitTransition: FolderExitTransitionPhase = FolderExitTransitionPhase.IDLE,
    landedChapterPulse: Pair<Set<Long>, Long>? = null,
    onActiveGridDragStateChanged: (ChapterGridDragState) -> Unit = {},
    onOpenFolder: (LocalFolderUiGroup) -> Unit,
    onExitFolder: () -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val selection = rememberMangaVisibleSelectionState(
        state = state,
        partitionedFolders = partitionedFolders,
        activeFolder = activeFolder,
        onChapterSelected = onChapterSelected,
        onChaptersSelected = onChaptersSelected,
        onAllChapterSelected = onAllChapterSelected,
        onInvertSelection = onInvertSelection,
        onInvertChaptersSelection = onInvertChaptersSelection,
    )
    val folderByRepId = selection.folderByRepId
    val chapters = remember(selection.chapters, suppressedDragVisibleIds) {
        if (suppressedDragVisibleIds.isEmpty()) {
            selection.chapters
        } else {
            selection.chapters.filterNot { it.id in suppressedDragVisibleIds }
        }
    }
    val isAnySelected = selection.isAnySelected
    val isAnyChapterSelected = selection.isAnyChapterSelected
    val onToggleVisibleItemSelection = selection.onToggleVisibleItemSelection

    // See the small layout: the bottom bar and the content padding only react once a chapter is
    // actually travelling, so a long press released in place leaves the bar alone.
    var gridDragging by remember { mutableStateOf(false) }
    var chapterDragMoved by remember { mutableStateOf(false) }
    val isDraggingChapter = gridDragging || chapterDragMoved

    val context = LocalContext.current
    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }

    val folderScopeKey = activeFolder?.folderRelPath
    var listDraggingItemId by remember(folderScopeKey) { mutableStateOf<Long?>(null) }
    val coverDropEnabled = state.manga.isLocal()
    val dropCoordinator = remember(folderScopeKey) { MangaDetailDropCoordinator() }
    val coverDropTargetKind = when {
        !coverDropEnabled -> MangaDetailDropTarget.NONE
        activeFolder != null -> MangaDetailDropTarget.FOLDER_COVER
        else -> MangaDetailDropTarget.WORK_COVER
    }
    val folderOrgEnabled = coverDropEnabled &&
        state.chapters.none { it.chapter.url.isSingleChapterChapterUrl() }
    val exitFolderDropEnabled = folderOrgEnabled && activeFolder != null
    val folderCenterInteractEnabled = folderOrgEnabled && activeFolder == null
    dropCoordinator.updateTargetKind(coverDropTargetKind)
    dropCoordinator.updateExitFolderEnabled(exitFolderDropEnabled)
    dropCoordinator.updateCreateFolderEnabled(folderCenterInteractEnabled)
    val coverDropHintLabel = stringResource(
        if (activeFolder != null) MR.strings.local_folder_cover_drop_hint else MR.strings.manga_cover_drop_hint,
    )
    val coverDropReleaseLabel = stringResource(
        if (activeFolder != null) MR.strings.local_folder_cover_drop_release else MR.strings.manga_cover_drop_release,
    )
    val coverDropDockLabel = stringResource(
        if (activeFolder != null) {
            MR.strings.local_folder_cover_drop_dock_label
        } else {
            MR.strings.manga_cover_drop_dock_label
        },
    )
    val exitFolderHintLabel = stringResource(MR.strings.local_folder_drag_exit_hint)
    val exitFolderReleaseLabel = stringResource(MR.strings.local_folder_drag_exit_release)
    val exitFolderDockLabel = stringResource(MR.strings.local_folder_drag_exit_dock_label)
    val cancelDragDockLabel = stringResource(MR.strings.manga_drag_cancel_dock_label)
    val absorbFolderReleaseLabel = stringResource(MR.strings.local_folder_drag_absorb_release)
    val createFolderReleaseLabel = stringResource(MR.strings.local_folder_drag_create_release)
    val haptic = LocalHapticFeedback.current
    val dropSlopPx = with(density) { COVER_DROP_HIT_SLOP.toPx() }
    var listTopLeft by remember { mutableStateOf(Offset.Zero) }
    var overlayRootOrigin by remember { mutableStateOf(Offset.Zero) }
    var overlayGridDragState by remember(folderScopeKey) { mutableStateOf<ChapterGridDragState?>(null) }
    val topListState = rememberLazyListState()
    val folderListState = rememberSaveable(
        state.manga.id,
        folderScopeKey,
        saver = LazyListState.Saver,
    ) {
        LazyListState(0, 0)
    }
    val chapterListState = if (folderScopeKey != null) folderListState else topListState
    val atListEnd = rememberAtListEnd(chapterListState)
    val handleOpenFolder: (LocalFolderUiGroup) -> Unit = onOpenFolder

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    // 同 SmallImpl：返回键 + 点外部关闭各补一路，其余交给系统的 ActionMode。
    val titleSelection = remember { TitleSelectionController() }
    BackHandler(enabled = titleSelection.isActive) { titleSelection.clear() }
    BackHandler(enabled = activeFolder != null && !isAnySelected && !titleSelection.isActive) {
        onExitFolder()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayRootOrigin = it.positionInRoot() },
    ) {
        Scaffold(
            modifier = Modifier.pointerInput(titleSelection.isActive) {
                if (!titleSelection.isActive) return@pointerInput
                awaitEachGesture {
                    if (titleSelection.isOutsideTitle(awaitFirstDown(requireUnconsumed = false).position)) {
                        titleSelection.clear()
                    }
                }
            },
            // 与小屏一致放在左下角，随机手势才有一致的触发位置。
            floatingActionButtonPosition = FabPosition.Start,
            topBar = {
                Box(modifier = Modifier.fillMaxWidth()) {
                    MangaToolbar(
                        modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                        title = activeFolder?.displayTitle ?: state.manga.title,
                        hasFilters = state.filterActive,
                        navigateUp = navigateUp,
                        onClickHome = onClickHome,
                        onClickAudio = onAudioClicked,
                        onClickFilter = onFilterButtonClicked,
                        onClickShare = onShareClicked,
                        onClickDownload = onDownloadActionClicked,
                        onClickEditCategory = onEditCategoryClicked,
                        onClickRefresh = onRefresh,
                        onClickMigrate = onMigrateClicked,
                        onClickChapterTitleTranslations = onChapterTitleTranslationsClicked,
                        onClickImportLocalChapters = onImportLocalChaptersClicked,
                        onClickClearHistory = onClearHistoryClicked,
                        onClickEditNotes = onEditNotesClicked,
                        onClickDeleteLocalFiles = onDeleteLocalMangaClicked,
                        onClickEditFolderTitle = activeFolder
                            ?.takeIf { folderOrgEnabled }
                            ?.let { folder -> { onEditFolderTranslatedTitle(folder) } },
                        onClickDissolveFolder = activeFolder
                            ?.takeIf { folderOrgEnabled }
                            ?.let { folder -> { onDissolveLocalFolder(folder) } },
                        onCancelActionMode = { onAllChapterSelected(false) },
                        actionModeCounter = selection.selectedChapterCount,
                        onSelectAll = selection.onSelectAllVisible,
                        onInvertSelection = selection.onInvertVisibleSelection,
                        titleAlphaProvider = { 1f },
                        backgroundAlphaProvider = { 1f },
                    )
                    if (coverDropEnabled) {
                        MangaDetailTopDragBar(
                            visible = dropCoordinator.showTopDragBar,
                            showCoverSlot = dropCoordinator.showTopBarCoverSlot,
                            coverHighlighted = dropCoordinator.isTopBarCoverHighlighted,
                            coverModel = activeFolder?.buildCoverRequest(context) ?: state.manga,
                            coverLabel = coverDropDockLabel,
                            onCoverPlaced = dropCoordinator::onFloatingCoverPlaced,
                            onCoverDisposed = dropCoordinator::clearFloatingCoverBounds,
                            showExitSlot = dropCoordinator.showTopBarExitSlot,
                            exitHighlighted = dropCoordinator.isTopBarExitHighlighted,
                            exitLabel = exitFolderDockLabel,
                            onExitPlaced = dropCoordinator::onFloatingExitPlaced,
                            onExitDisposed = dropCoordinator::clearFloatingExitBounds,
                            showCreateSlot = dropCoordinator.showTopBarCreateSlot,
                            createHighlighted = dropCoordinator.isTopBarCreateHighlighted,
                            createLabel = createFolderReleaseLabel,
                            onCreatePlaced = dropCoordinator::onFloatingCreatePlaced,
                            onCreateDisposed = dropCoordinator::clearFloatingCreateBounds,
                            cancelHighlighted = dropCoordinator.isTopBarCancelHighlighted,
                            cancelLabel = cancelDragDockLabel,
                            onCancelPlaced = dropCoordinator::onFloatingCancelPlaced,
                            onCancelDisposed = dropCoordinator::clearFloatingCancelBounds,
                            exitCatchCount = exitCatchPulse?.first ?: 0,
                            exitCatchKey = exitCatchPulse?.second ?: 0L,
                            exitCatchLabel = when (val count = exitCatchPulse?.first ?: 0) {
                                0 -> ""
                                1 -> stringResource(MR.strings.local_folder_ejected_one_undo)
                                else -> stringResource(MR.strings.local_folder_ejected_many_undo, count)
                            },
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            },
            bottomBar = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    SharedMangaBottomActionMenu(
                        selected = selection.selectedChapters,
                        selectedVisibleItems = selection.selectedVisibleItems,
                        folderByRepId = selection.folderByRepId,
                        singleSelectedFolder = selection.singleSelectedFolder,
                        activeFolder = activeFolder,
                        allFolders = partitionedFolders.folders,
                        folderOrgEnabled = folderOrgEnabled,
                        suppressed = isDraggingChapter,
                        goodDoujinEnabled = state.manga.isLocalLike(),
                        isLocalManga = state.manga.isLocal(),
                        onMultiBookmarkClicked = onMultiBookmarkClicked,
                        onMultiGoodDoujinClicked = onMultiGoodDoujinClicked,
                        onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                        chapterList = chapters,
                        onDownloadChapter = onDownloadChapter,
                        onMultiDeleteClicked = onMultiDeleteClicked,
                        onDeleteLocalChaptersClicked = onDeleteLocalChaptersClicked,
                        onMoveChaptersClicked = onMoveChaptersClicked,
                        onRequestDirectCreateFolder = onRequestDirectCreateFolder,
                        onDissolveLocalFolder = onDissolveLocalFolder,
                        onEjectSelectedFromActiveFolder = onEjectSelectedFromActiveFolder,
                        onOpenPickTargetFolder = onOpenPickTargetFolder,
                        goodDoujinChapterIds = goodDoujinChapterIds,
                        onPersonalListsClicked = onChaptersPersonalListsClicked,
                        onEditChapterTranslatedTitle = onEditChapterTranslatedTitle,
                        onEditFolderTranslatedTitle = onEditFolderTranslatedTitle,
                        fillFraction = 0.5f,
                    )
                }
            },
            snackbarHost = { AutoDismissSnackbarHost(hostState = snackbarHostState) },
            floatingActionButton = {
                val isFABVisible = remember(chapters, isAnySelected, isDraggingChapter) {
                    chapters.isNotEmpty() && !isAnySelected && !isDraggingChapter
                }
                AnimatedVisibility(
                    visible = isFABVisible,
                    enter = fadeIn(tween(140)),
                    exit = fadeOut(tween(100)),
                ) {
                    RandomGestureFab(
                        gesturesEnabled = onRandomClicked != null || onClickRandomGoodDoujin != null,
                        atListEnd = atListEnd,
                        idleIcon = Icons.Filled.PlayArrow,
                        onTap = onContinueReading,
                        onRandomManga = { onRandomClicked?.invoke() },
                        onRandomGoodDoujin = { onClickRandomGoodDoujin?.invoke() },
                        // No lift here: the scaffold already reserves a bottom slot for this
                        // control. Lifting it would leave that slot as dead space under the
                        // list while the button floats over the last chapters instead.
                    )
                }
            },
        ) { contentPadding ->
            // The bottom bar hands its height back to the content padding when it steps aside for a
            // drag, which would slide both panels up under the finger. Keeping the height they
            // already had holds them still until the drag is over. The value is captured on the
            // frame the drag starts, before the bar has been re-measured away, so nothing moves on
            // the way in either.
            val liveBottomPadding = contentPadding.calculateBottomPadding()
            val dragStartBottomPadding = remember(isDraggingChapter) { liveBottomPadding }
            val bottomPadding = if (isDraggingChapter) {
                maxOf(liveBottomPadding, dragStartBottomPadding)
            } else {
                liveBottomPadding
            }
            Box(modifier = Modifier.fillMaxSize()) {
                PullRefresh(
                    refreshing = state.isRefreshingData,
                    onRefresh = onRefresh,
                    enabled = !isAnySelected,
                    indicatorPadding = PaddingValues(
                        start = insetPadding.calculateStartPadding(layoutDirection),
                        top = with(density) { topBarHeight.toDp() },
                        end = insetPadding.calculateEndPadding(layoutDirection),
                    ),
                ) {
                    val topPaddingPx = with(density) { contentPadding.calculateTopPadding().toPx() }
                    TwoPanelBox(
                        modifier = Modifier
                            .padding(
                                start = contentPadding.calculateStartPadding(layoutDirection),
                                end = contentPadding.calculateEndPadding(layoutDirection),
                            )
                            .onGloballyPositioned { coords ->
                                dropCoordinator.onViewportTopChanged(coords.positionInRoot().y + topPaddingPx)
                            },
                        startContent = {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(bottom = bottomPadding),
                            ) {
                                MangaInfoBox(
                                    isTabletUi = true,
                                    appBarPadding = contentPadding.calculateTopPadding(),
                                    manga = state.manga,
                                    sourceName = remember { state.source.getNameForMangaInfo() },
                                    isStubSource = remember { state.source is StubSource },
                                    onCoverClick = onCoverClicked,
                                    doSearch = onSearch,
                                    searchLocal = onLocalSearch,
                                    onOpenSource = if (activeFolder != null) onExitFolder else onOpenSource,
                                    titleSelection = titleSelection,
                                    coverModelOverride = activeFolder?.coverModel,
                                    coverCacheKey = activeFolder?.coverCacheKey,
                                    titleOverride = activeFolder?.displayTitle,
                                    sourceNameOverride = activeFolder?.let { state.manga.title },
                                    onCoverBoundsChanged = if (coverDropEnabled) {
                                        dropCoordinator::onInlineCoverPlaced
                                    } else {
                                        null
                                    },
                                    onCoverDisposed = if (coverDropEnabled) {
                                        dropCoordinator::clearInlineCoverBounds
                                    } else {
                                        null
                                    },
                                    isCoverDropAvailable = dropCoordinator.isInlineCoverDropAvailable,
                                    isCoverDropHighlighted = dropCoordinator.isInlineCoverHighlighted,
                                    coverDropHintLabel = coverDropHintLabel,
                                    coverDropActiveLabel = coverDropReleaseLabel,
                                )
                                MangaActionRow(
                                    favorite = state.manga.favorite,
                                    trackingCount = state.trackingCount,
                                    nextUpdate = nextUpdate,
                                    isUserIntervalMode = state.manga.fetchInterval < 0,
                                    isLocalSource = state.manga.isLocalLike(),
                                    onAddToLibraryClicked = onAddToLibraryClicked,
                                    onWebViewClicked = onWebViewClicked,
                                    onWebViewLongClicked = onWebViewLongClicked,
                                    onTrackingClicked = onTrackingClicked,
                                    onEditIntervalClicked = onEditIntervalClicked,
                                    onEditCategory = onEditCategoryClicked,
                                    personalListBadges = state.mangaPersonalListBadges,
                                    onPersonalListsClicked = onMangaPersonalListsClicked,
                                )
                                ExpandableMangaDescription(
                                    defaultExpandState = true,
                                    description = state.manga.description,
                                    tagsProvider = { state.manga.genre },
                                    notes = state.manga.notes,
                                    isLocalSource = state.manga.isLocalLike(),
                                    onTagSearch = onTagSearch,
                                    onCopyTagToClipboard = onCopyTagToClipboard,
                                    onEditNotes = onEditNotesClicked,
                                )
                            }
                        },
                        endContent = {
                            val chapterContentPadding = PaddingValues(
                                top = contentPadding.calculateTopPadding(),
                                bottom = bottomPadding,
                            )
                            val reorderController = rememberMangaChapterReorderController(
                                folderScopeKey = folderScopeKey,
                                chapters = chapters,
                                folderByRepId = folderByRepId,
                                mangaSorting = state.manga.sorting,
                                chapterListState = chapterListState,
                                scrollPadding = chapterContentPadding,
                                onReorderChapters = onReorderChapters,
                                onGridDraggingChanged = { gridDragging = it },
                                onResetChapterDragMoved = {
                                    chapterDragMoved = false
                                    listDraggingItemId = null
                                    dropCoordinator.resetDrag()
                                },
                                dropCoordinator = dropCoordinator,
                                coverDropEnabled = coverDropEnabled,
                                folderCenterInteractEnabled = folderCenterInteractEnabled,
                                freezeSync = pendingCreateStandby != null,
                                dropSlopPx = dropSlopPx,
                                onDropTargetEntered = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                },
                                onDropExternalForItems = onDropExternalForItems,
                                onAbsorbItemsIntoFolder = onAbsorbItemsIntoFolder,
                                onRequestStackCreateFolder = onRequestStackCreateFolder,
                                onClearSelection = { onAllChapterSelected(false) },
                            )
                            val chapterItems = reorderController.chapterItems
                            val reorderableState = reorderController.reorderableState
                            val gridDragState = reorderController.gridDragState
                            SideEffect { onActiveGridDragStateChanged(gridDragState) }
                            val commitReorder = reorderController.commitReorder
                            val bottomPaddingPx = with(density) { bottomPadding.toPx() }
                            gridDragState.updateScrollInsets(topPaddingPx, bottomPaddingPx)
                            val transitionAlpha = remember { Animatable(1f) }
                            val transitionSlideDp = remember { Animatable(0f) }
                            LaunchedEffect(folderExitTransition) {
                                when (folderExitTransition) {
                                    FolderExitTransitionPhase.EXITING -> {
                                        launch {
                                            transitionAlpha.animateTo(
                                                0f,
                                                tween(165, easing = FastOutSlowInEasing),
                                            )
                                        }
                                        launch {
                                            transitionSlideDp.animateTo(
                                                14f,
                                                tween(165, easing = FastOutSlowInEasing),
                                            )
                                        }
                                    }
                                    FolderExitTransitionPhase.ENTERING -> {
                                        transitionAlpha.snapTo(0f)
                                        transitionSlideDp.snapTo(-14f)
                                        launch {
                                            transitionAlpha.animateTo(
                                                1f,
                                                tween(220, easing = FastOutSlowInEasing),
                                            )
                                        }
                                        launch {
                                            transitionSlideDp.animateTo(
                                                0f,
                                                tween(220, easing = FastOutSlowInEasing),
                                            )
                                        }
                                    }
                                    FolderExitTransitionPhase.IDLE -> {
                                        transitionAlpha.snapTo(1f)
                                        transitionSlideDp.snapTo(0f)
                                    }
                                }
                            }
                            VerticalFastScroller(
                                listState = chapterListState,
                                proportionalThumb = true,
                                listKey = folderScopeKey to chapterLayoutGridEnabled,
                                topContentPadding = contentPadding.calculateTopPadding(),
                            ) {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .graphicsLayer {
                                            alpha = transitionAlpha.value
                                            translationX = transitionSlideDp.value.dp.toPx()
                                        }
                                        .onGloballyPositioned { coords ->
                                            gridDragState.onListPlaced(coords)
                                            listTopLeft = coords.positionInRoot()
                                        }
                                        .chapterGridDragSource(
                                            state = gridDragState,
                                            enabled = chapterLayoutAvailable && chapterLayoutGridEnabled,
                                            onLongPressInPlace = { itemId, onTitle ->
                                                val targetItem = chapterItems.firstOrNull { it.id == itemId }
                                                val targetFolder = targetItem?.let { folderByRepId[it.id] }
                                                onChapterGridLongPress(
                                                    item = targetItem,
                                                    folder = targetFolder,
                                                    onTitle = onTitle && !isAnyChapterSelected,
                                                    context = context,
                                                    onSelect = { item ->
                                                        onToggleVisibleItemSelection(item, !item.selected, true)
                                                    },
                                                )
                                            },
                                        )
                                        .observeListDragDropTarget(
                                            enabled =
                                            coverDropEnabled && !(chapterLayoutAvailable && chapterLayoutGridEnabled),
                                            isListDragging = { listDraggingItemId != null },
                                            listTopLeftProvider = { listTopLeft },
                                            dropCoordinator = dropCoordinator,
                                            slopPx = dropSlopPx,
                                            onEnterTarget = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            },
                                        )
                                        .twoFingerScrollDuringReorder(
                                            reorderableState = reorderableState,
                                            listState = chapterListState,
                                            extraDragging = { gridDragState.isDragging },
                                            onScrollingChanged = gridDragState::updateExternalScrolling,
                                        ),
                                    state = chapterListState,
                                    contentPadding = chapterContentPadding,
                                ) {
                                    item(
                                        key = MangaScreenItem.CHAPTER_HEADER,
                                        contentType = MangaScreenItem.CHAPTER_HEADER,
                                    ) {
                                        if (activeFolder != null) {
                                            LocalFolderInlineHeader(
                                                mangaTitle = state.manga.title,
                                                folder = activeFolder,
                                                enabled = !isAnySelected,
                                                onBackToAuthor = onExitFolder,
                                                onBoundsChanged = if (exitFolderDropEnabled) {
                                                    dropCoordinator::onInlineExitPlaced
                                                } else {
                                                    null
                                                },
                                                onDisposed = if (exitFolderDropEnabled) {
                                                    dropCoordinator::clearInlineExitBounds
                                                } else {
                                                    null
                                                },
                                                isExitDropAvailable = dropCoordinator.isInlineExitDropAvailable,
                                                isExitDropHighlighted = dropCoordinator.isInlineExitHighlighted,
                                                exitHintLabel = exitFolderHintLabel,
                                                exitReleaseLabel = exitFolderReleaseLabel,
                                            )
                                        } else {
                                            ChapterHeader(
                                                enabled = !isAnySelected,
                                                chapterCount = partitionedFolders.topLevelCount,
                                                onClick = onFilterButtonClicked,
                                            )
                                        }
                                    }

                                    // See the small layout: a narrowed list can come out empty, and
                                    // `state.chapters` tells an empty work from a filtered one. Held back
                                    // while a fetch is in flight, when empty only means "not read yet".
                                    if (
                                        chapterItems.isEmpty() &&
                                        !state.isRefreshingData &&
                                        suppressedDragVisibleIds.isEmpty() &&
                                        folderExitTransition != FolderExitTransitionPhase.EXITING
                                    ) {
                                        item(
                                            key = MangaScreenItem.EMPTY_CHAPTERS,
                                            contentType = MangaScreenItem.EMPTY_CHAPTERS,
                                        ) {
                                            ChapterListEmptyState(
                                                hasChapters = state.chapters.isNotEmpty(),
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }

                                    sharedChapterItems(
                                        manga = state.manga,
                                        chapters = chapterItems,
                                        allVisibleChapters = selection.chapters,
                                        folderByRepId = folderByRepId,
                                        pendingCreateStandby = pendingCreateStandby,
                                        folderPulseEvent = folderPulseEvent,
                                        landedChapterPulse = landedChapterPulse,
                                        localChapterCoversEnabled = chapterLayoutAvailable,
                                        localChapterCoverGridEnabled = chapterLayoutGridEnabled,
                                        reorderableState = reorderableState,
                                        gridDragState = gridDragState,
                                        dropCoordinator = dropCoordinator,
                                        coverDropEnabled = coverDropEnabled,
                                        coverDropReleaseLabel = coverDropReleaseLabel,
                                        exitFolderReleaseLabel = exitFolderReleaseLabel,
                                        absorbFolderReleaseLabel = absorbFolderReleaseLabel,
                                        createFolderReleaseLabel = createFolderReleaseLabel,
                                        listDraggingItemId = listDraggingItemId,
                                        listDraggingStackCount = reorderController.listDraggingStackCount,
                                        onListDragStarted = { itemId ->
                                            listDraggingItemId = itemId
                                            reorderController.startListDrag(itemId)
                                        },
                                        onListDragStopped = { item, folder ->
                                            val dropped = dropCoordinator.activeTarget
                                            listDraggingItemId = null
                                            dropCoordinator.resetDrag()
                                            reorderController.finishListDrag(item, folder, dropped)
                                        },
                                        onReorder = { commitReorder() },
                                        isAnyChapterSelected = isAnyChapterSelected,
                                        isDraggingChapter = isDraggingChapter,
                                        onChapterDragMovedChanged = { chapterDragMoved = it },
                                        chapterSwipeStartAction = chapterSwipeStartAction,
                                        chapterSwipeEndAction = chapterSwipeEndAction,
                                        chapterPersonalLists = chapterPersonalLists,
                                        goodDoujinChapterIds = goodDoujinChapterIds,
                                        onChapterClicked = onChapterClicked,
                                        onOpenFolder = handleOpenFolder,
                                        onDownloadChapter = onDownloadChapter,
                                        onChapterSelected = selection.onToggleVisibleItemSelection,
                                        onChapterSwipe = onChapterSwipe,
                                        onFolderSwipe = onFolderSwipe,
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
        overlayGridDragState?.let { activeDrag ->
            MangaGridDragFloatingOverlay(
                gridDragState = activeDrag,
                overlayRootOrigin = overlayRootOrigin,
                manga = state.manga,
                chapters = chapters,
                folderByRepId = folderByRepId,
                chapterPersonalLists = chapterPersonalLists,
                goodDoujinChapterIds = goodDoujinChapterIds,
                coverDropReleaseLabel = coverDropReleaseLabel,
                exitFolderReleaseLabel = exitFolderReleaseLabel,
                absorbFolderReleaseLabel = absorbFolderReleaseLabel,
                createFolderReleaseLabel = createFolderReleaseLabel,
            )
        }
    }
}

private class MangaVisibleSelectionState(
    val folderByRepId: Map<Long, LocalFolderUiGroup>,
    val chapters: List<ChapterList.Item>,
    val isAnySelected: Boolean,
    val isAnyChapterSelected: Boolean,
    val selectedChapterCount: Int,
    val selectedVisibleItems: List<ChapterList.Item>,
    val selectedChapters: List<ChapterList.Item>,
    val singleSelectedFolder: LocalFolderUiGroup?,
    val onToggleVisibleItemSelection: (ChapterList.Item, Boolean, Boolean) -> Unit,
    val onSelectAllVisible: () -> Unit,
    val onInvertVisibleSelection: () -> Unit,
)

@Composable
private fun rememberMangaVisibleSelectionState(
    state: MangaViewModel.State.Success,
    partitionedFolders: PartitionedLocalChapters,
    activeFolder: LocalFolderUiGroup?,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChaptersSelected: (List<Long>, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onInvertChaptersSelection: (List<Long>) -> Unit,
): MangaVisibleSelectionState {
    val folderByRepId = remember(partitionedFolders, activeFolder) {
        if (activeFolder != null) emptyMap() else partitionedFolders.folderByRepId
    }
    val chapters = remember(state, partitionedFolders, activeFolder) {
        when {
            activeFolder != null -> activeFolder.chapters
            partitionedFolders.hasFolders -> partitionedFolders.topLevelItems
            else -> state.processedChapters
        }
    }
    val isAnyChapterSelected = chapters.fastAny { it.selected }
    val selectedVisibleItems = remember(chapters) { chapters.filter { it.selected } }
    val selectedChapters = remember(selectedVisibleItems, folderByRepId) {
        selectedVisibleItems.flatMap { item ->
            folderByRepId[item.id]?.chapters ?: listOf(item)
        }
    }
    val singleSelectedFolder = remember(selectedVisibleItems, folderByRepId) {
        selectedVisibleItems.singleOrNull()?.let { folderByRepId[it.id] }
    }
    val onToggleVisibleItemSelection: (ChapterList.Item, Boolean, Boolean) -> Unit = { item, selected, fromLongPress ->
        val folder = folderByRepId[item.id]
        if (folder != null) {
            onChaptersSelected(folder.chapters.map { it.id }, selected)
        } else {
            onChapterSelected(item, selected, fromLongPress)
        }
    }
    val onSelectAllVisible: () -> Unit = {
        val folder = activeFolder
        if (folder != null) {
            onChaptersSelected(folder.chapters.map { it.id }, true)
        } else {
            onAllChapterSelected(true)
        }
    }
    val onInvertVisibleSelection: () -> Unit = {
        val folder = activeFolder
        if (folder != null) {
            onInvertChaptersSelection(folder.chapters.map { it.id })
        } else {
            onInvertSelection()
        }
    }
    return MangaVisibleSelectionState(
        folderByRepId = folderByRepId,
        chapters = chapters,
        isAnySelected = state.isAnySelected,
        isAnyChapterSelected = isAnyChapterSelected,
        selectedChapterCount = selectedVisibleItems.size,
        selectedVisibleItems = selectedVisibleItems,
        selectedChapters = selectedChapters,
        singleSelectedFolder = singleSelectedFolder,
        onToggleVisibleItemSelection = onToggleVisibleItemSelection,
        onSelectAllVisible = onSelectAllVisible,
        onInvertVisibleSelection = onInvertVisibleSelection,
    )
}

private class MangaChapterReorderController(
    val chapterItems: SnapshotStateList<ChapterList.Item>,
    val reorderableState: ReorderableLazyListState,
    val gridDragState: ChapterGridDragState,
    val commitReorder: () -> Boolean,
    val listDraggingStackCount: Int,
    val startListDrag: (Long) -> Unit,
    val finishListDrag: (ChapterList.Item, LocalFolderUiGroup?, MangaDetailDropTarget) -> Boolean,
)

@Composable
private fun rememberMangaChapterReorderController(
    folderScopeKey: String?,
    chapters: List<ChapterList.Item>,
    folderByRepId: Map<Long, LocalFolderUiGroup>,
    mangaSorting: Long,
    chapterListState: LazyListState,
    scrollPadding: PaddingValues,
    onReorderChapters: (List<Long>) -> Unit,
    onGridDraggingChanged: (Boolean) -> Unit,
    onResetChapterDragMoved: () -> Unit,
    dropCoordinator: MangaDetailDropCoordinator,
    coverDropEnabled: Boolean,
    folderCenterInteractEnabled: Boolean,
    freezeSync: Boolean = false,
    dropSlopPx: Float,
    onDropTargetEntered: () -> Unit,
    onDropExternalForItems: (List<ChapterList.Item>, LocalFolderUiGroup?, MangaDetailDropTarget) -> Unit,
    onAbsorbItemsIntoFolder: (List<ChapterList.Item>, LocalFolderUiGroup) -> Unit,
    onRequestStackCreateFolder: (List<ChapterList.Item>, ChapterList.Item) -> Unit,
    onClearSelection: () -> Unit,
): MangaChapterReorderController {
    val chapterItems = remember(folderScopeKey) { chapters.toMutableStateList() }
    val reorderFlags = remember(folderScopeKey) { ChapterReorderFlags() }
    val scrollScope = rememberCoroutineScope()
    val currentChapters by rememberUpdatedState(chapters)
    val currentFolderByRepId by rememberUpdatedState(folderByRepId)
    val currentCoverDropEnabled by rememberUpdatedState(coverDropEnabled)
    val currentFolderCenterInteractEnabled by rememberUpdatedState(folderCenterInteractEnabled)
    val currentDropSlopPx by rememberUpdatedState(dropSlopPx)
    val currentOnDropTargetEntered by rememberUpdatedState(onDropTargetEntered)
    val currentOnDropExternalForItems by rememberUpdatedState(onDropExternalForItems)
    val currentOnAbsorbItemsIntoFolder by rememberUpdatedState(onAbsorbItemsIntoFolder)
    val currentOnRequestStackCreateFolder by rememberUpdatedState(onRequestStackCreateFolder)
    val currentOnClearSelection by rememberUpdatedState(onClearSelection)
    val commitReorder: () -> Boolean = {
        if (!reorderFlags.reorderChanged) {
            false
        } else {
            reorderFlags.reorderChanged = false
            // 拖出去又拖回原位：净顺序和数据层一致，等于没改过。这里不能再写库——那会把
            // 排序方式切成「手动」并重写整份 custom_order，用户选的排序就这么没了，
            // 而屏幕上什么都没变。
            if (chapterItems.matchesVisibleChapterOrder(currentChapters)) {
                false
            } else {
                reorderFlags.pendingReorder = true
                val expandedIds = chapterItems.flatMap { item ->
                    currentFolderByRepId[item.id]?.chapters?.map { it.chapter.id }
                        ?: listOf(item.chapter.id)
                }
                onReorderChapters(expandedIds)
                true
            }
        }
    }
    val cancelListReorderAndRestore: (Boolean) -> Unit = { scrollBack ->
        reorderFlags.reorderChanged = false
        val snapshot = reorderFlags.listPressSnapshot
        if (snapshot.isNotEmpty()) {
            val latestById = chapterItems.associateBy { it.id }
            val restored = snapshot.map { latestById[it.id] ?: it }
            chapterItems.clear()
            chapterItems.addAll(restored)
        }
        val targetIndex = reorderFlags.listPressScrollIndex
        val targetOffset = reorderFlags.listPressScrollOffset
        reorderFlags.listPressSnapshot = emptyList()
        reorderFlags.listStackItems = emptyList()
        reorderFlags.listStackCount = 1
        if (scrollBack) {
            scrollScope.launch {
                chapterListState.animateScrollToItem(targetIndex, targetOffset)
            }
        }
    }
    val startListDrag: (Long) -> Unit = { leadId ->
        val snapshot = chapterItems.toList()
        reorderFlags.listPressSnapshot = snapshot
        reorderFlags.listPressScrollIndex = chapterListState.firstVisibleItemIndex
        reorderFlags.listPressScrollOffset = chapterListState.firstVisibleItemScrollOffset
        reorderFlags.reorderChanged = false
        val selectedVisibleIds = snapshot.filter { it.selected }.mapTo(hashSetOf()) { it.id }
        val (collapsedIds, stackIds) = collapseSelectedStackOrder(
            order = snapshot.map { it.id },
            leadId = leadId,
            selectedIds = selectedVisibleIds,
        )
        val byId = snapshot.associateBy { it.id }
        val stackItems = stackIds.mapNotNull { byId[it] }
        reorderFlags.listStackItems = stackItems
        reorderFlags.listStackCount = maxOf(1, stackItems.size)
        if (stackItems.size > 1) {
            val collapsedItems = collapsedIds.mapNotNull { byId[it] }
            chapterItems.clear()
            chapterItems.addAll(collapsedItems)
        }
        val isMulti = stackItems.size > 1
        val stackHasFolder = stackItems.any { currentFolderByRepId.containsKey(it.id) }
        dropCoordinator.updateDragging(
            dragging = currentCoverDropEnabled,
            allowCoverDrop = currentCoverDropEnabled && !isMulti,
            allowExitDrop = currentCoverDropEnabled && !stackHasFolder,
            allowCreateDrop = currentFolderCenterInteractEnabled && isMulti && !stackHasFolder,
        )
    }
    val finishListDrag: (ChapterList.Item, LocalFolderUiGroup?, MangaDetailDropTarget) -> Boolean = {
            leadItem,
            leadFolder,
            dropped,
        ->
        val stackItems = reorderFlags.listStackItems.ifEmpty { listOf(leadItem) }
        val isMulti = stackItems.size > 1
        val stackHasFolder = stackItems.any { currentFolderByRepId.containsKey(it.id) }
        reorderFlags.listStackCount = 1
        when {
            dropped == MangaDetailDropTarget.CANCEL_DRAG -> {
                cancelListReorderAndRestore(true)
                true
            }
            dropped != MangaDetailDropTarget.NONE -> {
                cancelListReorderAndRestore(false)
                currentOnDropExternalForItems(
                    stackItems,
                    if (isMulti) null else leadFolder,
                    dropped,
                )
                true
            }
            isMulti -> {
                if (reorderFlags.reorderChanged) {
                    val snapshotById = reorderFlags.listPressSnapshot.associateBy { it.id }
                    val currentById = chapterItems.associateBy { it.id }
                    val expandedIds = expandSelectedStackOrder(
                        collapsedOrder = chapterItems.map { it.id },
                        leadId = leadItem.id,
                        stackIds = stackItems.map { it.id },
                    )
                    val expandedItems = expandedIds.mapNotNull { currentById[it] ?: snapshotById[it] }
                    chapterItems.clear()
                    chapterItems.addAll(expandedItems)
                    reorderFlags.listPressSnapshot = emptyList()
                    reorderFlags.listStackItems = emptyList()
                    if (commitReorder()) {
                        currentOnClearSelection()
                    }
                    true
                } else {
                    cancelListReorderAndRestore(false)
                    false
                }
            }
            else -> {
                reorderFlags.listPressSnapshot = emptyList()
                reorderFlags.listStackItems = emptyList()
                if (stackHasFolder) Unit
                false
            }
        }
    }
    val reorderableState = rememberReorderableLazyListState(chapterListState, scrollPadding) { from, to ->
        if (dropCoordinator.activeTarget != MangaDetailDropTarget.NONE) return@rememberReorderableLazyListState
        val fromIndex = chapterItems.indexOfFirst { chapterListItemKey(it, currentFolderByRepId) == from.key }
        val toIndex = chapterItems.indexOfFirst { chapterListItemKey(it, currentFolderByRepId) == to.key }
        if (fromIndex >= 0 && toIndex >= 0 && fromIndex != toIndex) {
            val item = chapterItems.removeAt(fromIndex)
            chapterItems.add(toIndex, item)
            reorderFlags.reorderChanged = true
        }
    }
    val gridDragState = remember(chapterListState, chapterItems, dropCoordinator) {
        ChapterGridDragState(
            listState = chapterListState,
            items = chapterItems,
            columns = LOCAL_CHAPTER_GRID_COLUMNS,
            onCommit = {
                reorderFlags.reorderChanged = true
                commitReorder()
            },
            resolveExternalDrop = { pointerRoot ->
                if (currentCoverDropEnabled) {
                    dropCoordinator.hitTest(pointerRoot, currentDropSlopPx)
                } else {
                    MangaDetailDropTarget.NONE
                }
            },
            selectedIdsProvider = {
                currentChapters.filter { it.selected }.mapTo(hashSetOf()) { it.id }
            },
            onStackDragStateChanged = { active, stackIds ->
                val isMulti = stackIds.size > 1
                val stackHasFolder = stackIds.any { currentFolderByRepId.containsKey(it) }
                dropCoordinator.updateDragging(
                    dragging = active && currentCoverDropEnabled,
                    allowCoverDrop = active && currentCoverDropEnabled && !isMulti,
                    allowExitDrop = active && currentCoverDropEnabled && !stackHasFolder,
                    allowCreateDrop = active && currentFolderCenterInteractEnabled && isMulti && !stackHasFolder,
                )
            },
            onExternalDropChanged = { target ->
                val prev = dropCoordinator.activeTarget
                dropCoordinator.updateActiveTarget(target)
                if (prev == MangaDetailDropTarget.NONE && target != MangaDetailDropTarget.NONE) {
                    currentOnDropTargetEntered()
                }
            },
            onExternalDropCommit = { draggedIds, target ->
                val byId = currentChapters.associateBy { it.id }
                val draggedItems = draggedIds.mapNotNull { id ->
                    byId[id] ?: chapterItems.firstOrNull { it.id == id }
                }
                if (draggedItems.isNotEmpty()) {
                    val singleFolder = if (draggedItems.size == 1) {
                        currentFolderByRepId[draggedItems.single().id]
                    } else {
                        null
                    }
                    currentOnDropExternalForItems(draggedItems, singleFolder, target)
                }
            },
            isFolderCenterInteractEnabled = { currentFolderCenterInteractEnabled },
            isFolderItem = { id -> currentFolderByRepId.containsKey(id) },
            onFolderDwellLocked = { currentOnDropTargetEntered() },
            onAbsorbIntoFolderCommit = { draggedIds, targetFolderRepId ->
                val byId = currentChapters.associateBy { it.id }
                val draggedItems = draggedIds.mapNotNull { id ->
                    byId[id] ?: chapterItems.firstOrNull { it.id == id }
                }
                val targetFolder = currentFolderByRepId[targetFolderRepId]
                val hasFolderInStack = draggedItems.any { currentFolderByRepId.containsKey(it.id) }
                if (draggedItems.isNotEmpty() && targetFolder != null && !hasFolderInStack) {
                    currentOnAbsorbItemsIntoFolder(draggedItems, targetFolder)
                }
            },
            onStackCreateFolderCommit = { draggedIds, targetChapterId ->
                val byId = currentChapters.associateBy { it.id }
                val draggedItems = draggedIds.mapNotNull { id ->
                    byId[id] ?: chapterItems.firstOrNull { it.id == id }
                }
                val target = byId[targetChapterId] ?: chapterItems.firstOrNull { it.id == targetChapterId }
                val hasFolderInStack = draggedItems.any { currentFolderByRepId.containsKey(it.id) }
                if (draggedItems.isNotEmpty() &&
                    target != null &&
                    !hasFolderInStack &&
                    !currentFolderByRepId.containsKey(targetChapterId)
                ) {
                    currentOnRequestStackCreateFolder(draggedItems, target)
                }
            },
            onBatchReorderCommitted = { wasMultiStack ->
                if (wasMultiStack) {
                    currentOnClearSelection()
                }
            },
            onDragCancelled = { startIndex, startOffset ->
                scrollScope.launch {
                    chapterListState.animateScrollToItem(startIndex, startOffset)
                }
            },
        )
    }
    LaunchedEffect(gridDragState, gridDragState.isDragging) {
        onGridDraggingChanged(gridDragState.isDragging)
    }
    LaunchedEffect(folderScopeKey) {
        onResetChapterDragMoved()
    }
    // 在组合阶段就地对齐 chapterItems 与 chapters，消除 LaunchedEffect 跨帧滞后造成的
    // 头部与列表内容错配、空态误闪和筛选/排序切帧闪烁。
    if (reorderFlags.pendingReorder) {
        if (mangaSorting == Manga.CHAPTER_SORTING_CUSTOM &&
            chapterItems.matchesVisibleChapterOrder(chapters)
        ) {
            syncChapterItems(chapterItems, chapters)
            reorderFlags.pendingReorder = false
        }
    } else if (!reorderableState.isAnyItemDragging && !gridDragState.isDragging && !freezeSync) {
        // 网格拖拽或方向 A 新建合集待命时保持冻结，避免把暂留顺序冲回原序引起背景闪烁。
        syncChapterItems(chapterItems, chapters)
    }
    return MangaChapterReorderController(
        chapterItems = chapterItems,
        reorderableState = reorderableState,
        gridDragState = gridDragState,
        commitReorder = commitReorder,
        listDraggingStackCount = reorderFlags.listStackCount,
        startListDrag = startListDrag,
        finishListDrag = finishListDrag,
    )
}

@Composable
private fun SharedMangaBottomActionMenu(
    selected: List<ChapterList.Item>,
    selectedVisibleItems: List<ChapterList.Item> = emptyList(),
    folderByRepId: Map<Long, LocalFolderUiGroup> = emptyMap(),
    singleSelectedFolder: LocalFolderUiGroup? = null,
    activeFolder: LocalFolderUiGroup? = null,
    allFolders: List<LocalFolderUiGroup> = emptyList(),
    folderOrgEnabled: Boolean = false,
    suppressed: Boolean,
    goodDoujinEnabled: Boolean,
    isLocalManga: Boolean,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiGoodDoujinClicked: (List<Chapter>, marked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    chapterList: List<ChapterList.Item>,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onDeleteLocalChaptersClicked: (List<Chapter>) -> Unit,
    onMoveChaptersClicked: (List<Chapter>) -> Unit,
    onRequestDirectCreateFolder: (List<Chapter>) -> Unit = {},
    onDissolveLocalFolder: (LocalFolderUiGroup) -> Unit = {},
    onEjectSelectedFromActiveFolder: (List<Chapter>) -> Unit = {},
    onOpenPickTargetFolder: (String, List<Chapter>, Set<String>, String?) -> Unit = { _, _, _, _ -> },
    goodDoujinChapterIds: Set<Long>,
    onPersonalListsClicked: ((List<Chapter>) -> Unit)?,
    onEditChapterTranslatedTitle: (ChapterList.Item) -> Unit,
    onEditFolderTranslatedTitle: (LocalFolderUiGroup) -> Unit = {},
    fillFraction: Float,
    modifier: Modifier = Modifier,
) {
    val lastSelection = remember { SelectionMemory() }
    val liveRanges = remember(selected, chapterList, singleSelectedFolder, goodDoujinEnabled) {
        if (!goodDoujinEnabled && singleSelectedFolder == null && selected.size == 1) {
            readRangeActions(chapterList, selected[0])
        } else {
            null
        }
    }
    if (selected.isNotEmpty()) {
        lastSelection.items = selected
        lastSelection.visibleItems = selectedVisibleItems
        lastSelection.singleSelectedFolder = singleSelectedFolder
        lastSelection.readRanges = liveRanges
    }
    val actedOn = if (selected.isNotEmpty()) selected else lastSelection.items
    val actedVisible = if (selected.isNotEmpty()) selectedVisibleItems else lastSelection.visibleItems
    val effectiveSingleFolder = if (selected.isNotEmpty()) singleSelectedFolder else lastSelection.singleSelectedFolder
    val ranges = if (selected.isNotEmpty()) liveRanges else lastSelection.readRanges

    val selectedFolderRels = actedVisible.mapNotNull { folderByRepId[it.id]?.folderRelPath }.toSet()
    val selectionHasFolder = selectedFolderRels.isNotEmpty()
    val actedChapters = actedOn.fastMap { it.chapter }
    val canMoveOtherAuthor = isLocalManga && actedOn.fastAny { !it.chapter.url.isSingleChapterChapterUrl() }
    val createFolderLabel = stringResource(MR.strings.local_folder_action_create)
    val moveIntoLabel = stringResource(MR.strings.local_folder_action_move_into)
    val moveOtherFolderLabel = stringResource(MR.strings.local_folder_action_move_to_other)
    val mergeFolderLabel = stringResource(MR.strings.local_folder_action_merge_into)
    val ejectRootLabel = stringResource(MR.strings.local_folder_action_eject_to_root)
    val dissolveLabel = stringResource(MR.strings.local_folder_action_dissolve)
    val moveOtherAuthorLabel = stringResource(MR.strings.local_folder_action_move_other_author)
    val pickTargetTitle = stringResource(MR.strings.local_folder_pick_target_title)

    val moveMenuActions = buildList {
        if (!isLocalManga) return@buildList
        if (folderOrgEnabled) {
            when {
                activeFolder != null -> {
                    add(
                        BottomBarMoveAction(
                            title = ejectRootLabel,
                            icon = Icons.AutoMirrored.Outlined.ArrowBack,
                            onClick = { onEjectSelectedFromActiveFolder(actedChapters) },
                        ),
                    )
                    val otherFolders = allFolders.filter { it.folderRelPath != activeFolder.folderRelPath }
                    if (otherFolders.isNotEmpty()) {
                        add(
                            BottomBarMoveAction(
                                title = moveOtherFolderLabel,
                                icon = Icons.Outlined.Folder,
                                onClick = {
                                    onOpenPickTargetFolder(
                                        pickTargetTitle,
                                        actedChapters,
                                        setOf(activeFolder.folderRelPath),
                                        activeFolder.folderRelPath,
                                    )
                                },
                            ),
                        )
                    }
                }
                effectiveSingleFolder != null -> {
                    add(
                        BottomBarMoveAction(
                            title = dissolveLabel,
                            icon = Icons.Outlined.FolderOpen,
                            onClick = { onDissolveLocalFolder(effectiveSingleFolder) },
                        ),
                    )
                    val otherFolders = allFolders.filter { it.folderRelPath != effectiveSingleFolder.folderRelPath }
                    if (otherFolders.isNotEmpty()) {
                        add(
                            BottomBarMoveAction(
                                title = mergeFolderLabel,
                                icon = Icons.Outlined.Folder,
                                onClick = {
                                    onOpenPickTargetFolder(
                                        pickTargetTitle,
                                        actedChapters,
                                        setOf(effectiveSingleFolder.folderRelPath),
                                        null,
                                    )
                                },
                            ),
                        )
                    }
                }
                else -> {
                    if (!selectionHasFolder && actedChapters.size >= 2) {
                        add(
                            BottomBarMoveAction(
                                title = createFolderLabel,
                                icon = Icons.Outlined.CreateNewFolder,
                                onClick = { onRequestDirectCreateFolder(actedChapters) },
                            ),
                        )
                    }
                    val targetFolders = allFolders.filter { it.folderRelPath !in selectedFolderRels }
                    if (targetFolders.isNotEmpty()) {
                        add(
                            BottomBarMoveAction(
                                title = moveIntoLabel,
                                icon = Icons.Outlined.Folder,
                                onClick = {
                                    onOpenPickTargetFolder(
                                        pickTargetTitle,
                                        actedChapters,
                                        selectedFolderRels,
                                        null,
                                    )
                                },
                            ),
                        )
                    }
                }
            }
        }
        if (canMoveOtherAuthor) {
            add(
                BottomBarMoveAction(
                    title = moveOtherAuthorLabel,
                    icon = Icons.Outlined.DriveFileMove,
                    onClick = { onMoveChaptersClicked(actedChapters) },
                    showDividerBefore = isNotEmpty(),
                ),
            )
        }
    }

    MangaBottomActionMenu(
        // A chapter is on the move: the bar would cover the row being dragged over.
        visible = selected.isNotEmpty() && !suppressed,
        modifier = modifier.fillMaxWidth(fillFraction),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(actedOn.fastMap { it.chapter }, true)
        }.takeIf { !goodDoujinEnabled && actedOn.fastAny { !it.chapter.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(actedOn.fastMap { it.chapter }, false)
        }.takeIf { !goodDoujinEnabled && actedOn.fastAll { it.chapter.bookmark } },
        onAddToGoodDoujinClicked = {
            onMultiGoodDoujinClicked.invoke(actedOn.fastMap { it.chapter }, true)
        }.takeIf { goodDoujinEnabled && actedOn.fastAny { it.chapter.id !in goodDoujinChapterIds } },
        onRemoveFromGoodDoujinClicked = {
            onMultiGoodDoujinClicked.invoke(actedOn.fastMap { it.chapter }, false)
        }.takeIf { goodDoujinEnabled && actedOn.fastAll { it.chapter.id in goodDoujinChapterIds } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(actedOn.fastMap { it.chapter }, true)
        }.takeIf { actedOn.fastAny { !it.chapter.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(actedOn.fastMap { it.chapter }, false)
        }.takeIf {
            if (goodDoujinEnabled) {
                actedOn.fastAll { it.chapter.read }
            } else {
                actedOn.fastAny { it.chapter.read }
            }
        },
        directReadToggle = goodDoujinEnabled,
        readRanges = ranges,
        onMarkRangeClicked = onMultiMarkAsReadClicked,
        onDownloadClicked = {
            onDownloadChapter!!(actedOn.toList(), ChapterDownloadAction.START)
        }.takeIf {
            onDownloadChapter != null && actedOn.fastAny { it.downloadState != Download.State.DOWNLOADED }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(actedOn.fastMap { it.chapter })
        }.takeIf {
            !isLocalManga && actedOn.fastAny { it.downloadState == Download.State.DOWNLOADED }
        },
        onDeleteLocalFilesClicked = {
            onDeleteLocalChaptersClicked(actedOn.fastMap { it.chapter })
        }.takeIf {
            isLocalManga
        },
        moveMenuActions = moveMenuActions,
        onEditTranslatedTitleClicked = when {
            effectiveSingleFolder != null -> {
                { onEditFolderTranslatedTitle(effectiveSingleFolder) }
            }
            goodDoujinEnabled && actedOn.size == 1 -> {
                { onEditChapterTranslatedTitle(actedOn.single()) }
            }
            else -> null
        },
        onPersonalListsClicked = onPersonalListsClicked?.let { action ->
            { action(actedOn.fastMap { it.chapter }) }
        }.takeIf { actedOn.isNotEmpty() },
        selectedCount = actedOn.size,
    )
}

/**
 * The chapters the before/after read entries would touch, taken in the order they are listed in.
 *
 * Both sides include the pointer chapter so the two directions stay symmetrical. A side whose only
 * member would be the pointer itself is dropped instead: selecting the first or the last chapter
 * leaves that direction to the selection entry, which already does the same thing. Each remaining
 * side is narrowed down with the same predicate SetReadStatus uses when it writes, so an entry that
 * would change nothing comes back empty and is dropped from the menu rather than sitting there and
 * doing nothing when tapped — and when all four are empty the read slot stays a plain button, since
 * there is nothing left for a menu to hold.
 */
private fun readRangeActions(
    chapterList: List<ChapterList.Item>,
    pointer: ChapterList.Item,
): ReadRangeActions? {
    val pointerPos = chapterList.indexOfFirst { it.id == pointer.id }
    if (pointerPos == -1) return null
    // A side that would hold nothing but the pointer has no range to speak of — selecting the first
    // or the last chapter leaves that direction to the selection entry, which already covers it.
    val before = if (pointerPos > 0) {
        chapterList.subList(0, pointerPos + 1).map { it.chapter }
    } else {
        emptyList()
    }
    val after = if (pointerPos < chapterList.lastIndex) {
        chapterList.subList(pointerPos, chapterList.size).map { it.chapter }
    } else {
        emptyList()
    }
    return ReadRangeActions(
        beforeToRead = before.filter { !it.read },
        beforeToUnread = before.filter { it.read || it.lastPageRead > 0 },
        afterToRead = after.filter { !it.read },
        afterToUnread = after.filter { it.read || it.lastPageRead > 0 },
    )
}

/**
 * Remembers the selection the bottom bar last acted on, across recompositions.
 */
private class SelectionMemory {
    var items: List<ChapterList.Item> = emptyList()
    var visibleItems: List<ChapterList.Item> = emptyList()
    var singleSelectedFolder: LocalFolderUiGroup? = null
    var readRanges: ReadRangeActions? = null
}

private class ChapterReorderFlags {
    var pendingReorder: Boolean = false
    var reorderChanged: Boolean = false
    var listPressSnapshot: List<ChapterList.Item> = emptyList()
    var listStackItems: List<ChapterList.Item> = emptyList()
    var listStackCount by mutableIntStateOf(1)
    var listPressScrollIndex: Int = 0
    var listPressScrollOffset: Int = 0
}

/**
 * 区分合集代表卡与合集内单话的 Compose item key：合集代表条目复用首个子话的 id，
 * 若两者共用同一 key，进出合集时会被当成同一张卡片并沿用旧已读透明度动画。
 */
private fun chapterListItemKey(
    item: ChapterList.Item,
    folderByRepId: Map<Long, LocalFolderUiGroup>,
): String = folderByRepId[item.id]?.let { "folder-${it.folderRelPath}" } ?: "chapter-${item.id}"

private fun List<ChapterList.Item>.matchesVisibleChapterOrder(
    visibleChapters: List<ChapterList.Item>,
): Boolean {
    val visibleIds = visibleChapters.mapTo(hashSetOf()) { it.id }
    val retainedIds = asSequence()
        .map { it.id }
        .filter { it in visibleIds }
        .toList()
    return retainedIds.size == visibleChapters.size &&
        visibleChapters.indices.all { visibleChapters[it].id == retainedIds[it] }
}

/**
 * Folds [source] into [target] without rebuilding it, so that a single chapter changing only
 * touches that one chapter.
 *
 * The chapter list is a fresh instance on every state emission — a download ticking over is enough
 * — and replacing the whole list makes every visible cell recompose. That is what a swipe used to
 * look like: mark one chapter read and the whole grid flashed. As long as the chapters are still in
 * the same order, the entries are compared by value and only the ones that really changed are
 * written, which also leaves whatever order the user dragged them into alone.
 *
 * A different size or a different order means the sort or the filter changed, and then there is no
 * saving it: the list is replaced outright.
 */
private fun syncChapterItems(
    target: SnapshotStateList<ChapterList.Item>,
    source: List<ChapterList.Item>,
) {
    val sameOrder = target.size == source.size && target.indices.all { target[it].id == source[it].id }
    if (!sameOrder) {
        target.clear()
        target.addAll(source)
        return
    }
    for (i in source.indices) {
        if (target[i] != source[i]) target[i] = source[i]
    }
}

/**
 * Shown in place of the chapter rows when the list comes out empty.
 *
 * Which of the two reasons it names matters. A work with no chapters at all and a work whose
 * chapters are all hidden by the filters or the display scope both leave this list empty, and only
 * the second is something the reader can undo - so [hasChapters] picks the wording. Calling the
 * second one "no chapters" would read as the work's files having gone missing.
 *
 * The count in the header above already reads 0; what it cannot say is why. The filter sheet is
 * one tap away from here either way, so this stays out of the way rather than adding a control.
 *
 * Deliberately not the shared full-screen empty state: that one fills and scrolls the whole screen,
 * which it can only do as a screen's only content. This sits inside the chapter list, where the
 * height is unbounded and a nested scroll container is not allowed. It borrows the same face and
 * secondary-alpha text so the two read as one design, at the size a row of the list can hold.
 */
@Composable
private fun ChapterListEmptyState(
    hasChapters: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = remember { emptyListFace() },
                modifier = Modifier.secondaryItemAlpha(),
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        Text(
            text = stringResource(
                if (hasChapters) {
                    MR.strings.chapter_list_empty_filtered
                } else {
                    MR.strings.no_chapters_error
                },
            ),
            modifier = Modifier.secondaryItemAlpha(),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

/** The same faces the full-screen empty state uses, so an empty list reads the same way. */
private val EmptyListFaces = listOf(
    "(･o･;)",
    "Σ(ಠ_ಠ)",
    "ಥ_ಥ",
    "(˘･_･˘)",
    "(；￣Д￣)",
    "(･Д･。",
    "(╬ಠ益ಠ)",
    "(╥﹏╥)",
    "(⋟﹏⋞)",
    "Ò︵Ó",
    " ˙ᯅ˙)",
    "(¬_¬)",
)

private fun emptyListFace(): String = EmptyListFaces[Random.nextInt(EmptyListFaces.size)]

private fun LazyListScope.sharedChapterItems(
    manga: Manga,
    chapters: SnapshotStateList<ChapterList.Item>,
    allVisibleChapters: List<ChapterList.Item>,
    folderByRepId: Map<Long, LocalFolderUiGroup>,
    pendingCreateStandby: PendingCreateLocalFolder? = null,
    folderPulseEvent: FolderPulseEvent? = null,
    landedChapterPulse: Pair<Set<Long>, Long>? = null,
    localChapterCoversEnabled: Boolean,
    localChapterCoverGridEnabled: Boolean,
    reorderableState: ReorderableLazyListState,
    gridDragState: ChapterGridDragState,
    dropCoordinator: MangaDetailDropCoordinator,
    coverDropEnabled: Boolean,
    coverDropReleaseLabel: String,
    exitFolderReleaseLabel: String,
    absorbFolderReleaseLabel: String,
    createFolderReleaseLabel: String,
    listDraggingItemId: Long?,
    listDraggingStackCount: Int,
    onListDragStarted: (Long) -> Unit,
    onListDragStopped: (ChapterList.Item, LocalFolderUiGroup?) -> Boolean,
    onReorder: () -> Boolean,
    isAnyChapterSelected: Boolean,
    isDraggingChapter: Boolean,
    onChapterDragMovedChanged: (Boolean) -> Unit,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterClicked: (Chapter) -> Unit,
    onOpenFolder: (LocalFolderUiGroup) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onFolderSwipe: (LocalFolderUiGroup, LibraryPreferences.ChapterSwipeAction) -> Unit,
    chapterPersonalLists: Map<Long, List<PersonalList>>,
    goodDoujinChapterIds: Set<Long>,
) {
    val localLike = manga.isLocalLike()
    val showLocalChapterCovers = localChapterCoversEnabled
    val normalizeSwipeAction: (
        LibraryPreferences.ChapterSwipeAction,
    ) -> LibraryPreferences.ChapterSwipeAction = { action ->
        when {
            localLike && action == LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> {
                LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin
            }
            !localLike && action == LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin -> {
                LibraryPreferences.ChapterSwipeAction.Disabled
            }
            else -> action
        }
    }
    val effectiveSwipeStart = normalizeSwipeAction(chapterSwipeStartAction)
    val effectiveSwipeEnd = normalizeSwipeAction(chapterSwipeEndAction)
    if (showLocalChapterCovers && localChapterCoverGridEnabled) {
        sharedChapterGridItems(
            manga = manga,
            chapters = chapters,
            allVisibleChapters = allVisibleChapters,
            folderByRepId = folderByRepId,
            pendingCreateStandby = pendingCreateStandby,
            folderPulseEvent = folderPulseEvent,
            landedChapterPulse = landedChapterPulse,
            isAnyChapterSelected = isAnyChapterSelected,
            gridDragState = gridDragState,
            coverDropReleaseLabel = coverDropReleaseLabel,
            exitFolderReleaseLabel = exitFolderReleaseLabel,
            absorbFolderReleaseLabel = absorbFolderReleaseLabel,
            createFolderReleaseLabel = createFolderReleaseLabel,
            onChapterClicked = onChapterClicked,
            onOpenFolder = onOpenFolder,
            onChapterSelected = onChapterSelected,
            chapterPersonalLists = chapterPersonalLists,
            goodDoujinChapterIds = goodDoujinChapterIds,
            chapterSwipeStartAction = effectiveSwipeStart,
            chapterSwipeEndAction = effectiveSwipeEnd,
            onChapterSwipe = onChapterSwipe,
            onFolderSwipe = onFolderSwipe,
        )
        return
    }
    items(
        items = chapters,
        key = { item -> chapterListItemKey(item, folderByRepId) },
        contentType = { MangaScreenItem.CHAPTER },
    ) { item ->
        val haptic = LocalHapticFeedback.current
        val folder = folderByRepId[item.id]
        val rowKey = chapterListItemKey(item, folderByRepId)

        val isRead = folder?.allRead ?: item.chapter.read
        val chapterProgress = if (folder == null) item.chapter.toChapterProgressUi() else null
        val displayTitle = if (folder == null) {
            resolveChapterDisplayTitle(
                chapter = item.chapter,
                displayMode = manga.displayMode,
                showOriginalTitle = true,
                chapterNumberLabel = if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                    stringResource(
                        MR.strings.display_mode_chapter,
                        formatChapterNumber(item.chapter.chapterNumber),
                    )
                } else {
                    null
                },
            )
        } else {
            null
        }
        val rowTitle = folder?.displayTitle ?: displayTitle!!.title
        val rowSubtitle = if (folder != null) {
            if (manga.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL &&
                folder.displayTitle != folder.originalTitle
            ) {
                folder.originalTitle
            } else {
                null
            }
        } else {
            displayTitle!!.originalTitle
        }
        val rowProgress = if (folder != null) {
            stringResource(MR.strings.local_folder_progress_chapters, folder.readCount, folder.totalCount)
        } else {
            chapterProgress?.let { progress ->
                stringResource(
                    MR.strings.chapter_progress_ratio,
                    progress.readPages,
                    progress.totalPages,
                )
            }
        }
        ReorderableItem(reorderableState, rowKey) {
            var dragMoved by remember { mutableStateOf(false) }
            val selectFromLongPress = {
                onChapterSelected(item, !item.selected, true)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            // The arbiter stays in charge while a selection is open. Disabling it there used to
            // hand the long press back to the row, whose timer knows nothing about the swipe
            // gesture hanging off the same press: a slow swipe would spend 400 ms inside the
            // slop, land the long press and fire it, which is what buzzed the device.
            val dragDetectionEnabled = manga.isLocal()
            val hoveringCancelDrop = coverDropEnabled &&
                listDraggingItemId == item.id &&
                dropCoordinator.activeTarget == MangaDetailDropTarget.CANCEL_DRAG
            val hoveringCoverDrop = coverDropEnabled &&
                listDraggingItemId == item.id &&
                dropCoordinator.activeTarget != MangaDetailDropTarget.NONE
            MangaChapterListItem(
                modifier = Modifier
                    .graphicsLayer {
                        if (hoveringCancelDrop) {
                            scaleX = 0.82f
                            scaleY = 0.82f
                            alpha = 0.48f
                        } else if (hoveringCoverDrop) {
                            scaleX = 0.90f
                            scaleY = 0.90f
                            alpha = 0.80f
                        }
                    }
                    .then(
                        if (dragDetectionEnabled) {
                            // Observe the pointer without consuming it: once the finger really
                            // moves, the gesture is a drag and must never be read back as a long
                            // press, however little the order ends up changing.
                            //
                            // 距离要在帧与帧之间累加，不能直接拿当前坐标和按下点比：行从长按成立
                            // 那一刻起就跟着手指走，本行坐标系里每帧只剩这一帧的位移，和按下点比
                            // 永远差一截——慢慢拖过大半行也判不出"移动过"，松手就退回选中。网格那
                            // 边量的是不跟着动的列表节点，本来就没这问题，两边因此对不齐。
                            Modifier.pointerInput(item.id) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(
                                        requireUnconsumed = false,
                                        pass = PointerEventPass.Initial,
                                    )
                                    // Reset per gesture here rather than in onDragStarted:
                                    // the long-press callback may fire after the finger has
                                    // already moved, and resetting there would classify a real
                                    // drag as a long-press. While a drag is under way the flag
                                    // is left alone, otherwise the second finger of a two-finger
                                    // scroll would bring the bottom bar back mid-gesture.
                                    if (!reorderableState.isAnyItemDragging) {
                                        onChapterDragMovedChanged(false)
                                    }
                                    dragMoved = false
                                    var moved = false
                                    // 净位移的最大值：来回抖动会互相抵消，拖出去再拖回来仍算移动过。
                                    var travel = Offset.Zero
                                    var reach = 0f
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            // Long-press in place: consume the up event so the
                                            // row's clickable handler does not mistake it for a
                                            // tap and open the reader.
                                            if (!moved &&
                                                change.uptimeMillis - down.uptimeMillis >=
                                                viewConfiguration.longPressTimeoutMillis
                                            ) {
                                                change.consume()
                                            }
                                            break
                                        }
                                        travel += change.positionChange()
                                        reach = maxOf(reach, travel.getDistance())
                                        if (!moved && reach > viewConfiguration.touchSlop) {
                                            moved = true
                                            dragMoved = true
                                            // Past the long-press timeout the reorderable
                                            // handle owns the gesture, so this is a real drag
                                            // rather than a swipe or a scroll.
                                            if (change.uptimeMillis - down.uptimeMillis >=
                                                viewConfiguration.longPressTimeoutMillis
                                            ) {
                                                onChapterDragMovedChanged(true)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    .longPressDraggableHandle(
                        // Manual chapter order only makes sense for the local library; cloud
                        // series keep their source ordering and long-press selects instead.
                        enabled = dragDetectionEnabled,
                        onDragStarted = {
                            // Vibrate as soon as the long-press registers so the user
                            // feels it immediately instead of waiting for the release.
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onListDragStarted(item.id)
                        },
                        onDragStopped = {
                            onChapterDragMovedChanged(false)
                            if (onListDragStopped(item, folder)) {
                                return@longPressDraggableHandle
                            }
                            // 动过手指就只是拖：松手要么落成排序，要么换位没成、行自己弹回去。
                            // 选中只属于"完全没动"的那一次长按——行都已经跟着手指走了，再退回
                            // 去选中等于否掉用户刚看到的画面。没换位时不写库，由 onReorder 判断。
                            if (!onReorder() && !dragMoved) {
                                onChapterSelected(item, !item.selected, true)
                            }
                        },
                    ),
                title = rowTitle,
                subtitle = rowSubtitle,
                readProgress = rowProgress,
                scanlator = if (folder != null) null else item.chapter.scanlator.takeIf { !it.isNullOrBlank() },
                read = isRead,
                // Local chapters have no bookmark concept: the swipe gesture and the bottom
                // bar both route bookmarking to the good doujin list, so hide the legacy
                // bookmark badge instead of showing two marks for the same intent.
                bookmark = folder == null && item.chapter.bookmark && !localLike,
                // A drag hides the selection tint on every row: with the dragged row and the
                // selected ones all washed in the same colour there is nothing to tell apart.
                selected = item.selected && !isDraggingChapter,
                downloadIndicatorEnabled = !isAnyChapterSelected && !manga.isLocal(),
                downloadStateProvider = { item.downloadState },
                downloadProgressProvider = { item.downloadProgress },
                chapterSwipeStartAction = effectiveSwipeStart,
                chapterSwipeEndAction = effectiveSwipeEnd,
                goodDoujinMarked = folder?.let { it.goodDoujinCount > 0 } ?: (item.chapter.id in goodDoujinChapterIds),
                personalLists = folder?.personalLists ?: chapterPersonalLists[item.chapter.id].orEmpty(),
                isFolder = folder != null,
                cover = if (showLocalChapterCovers) {
                    val context = LocalContext.current
                    folder?.let { f ->
                        remember(context, f.coverModel, f.coverUpdatedAt, f.hasCustomCover) {
                            f.buildCoverRequest(context)
                        }
                    } ?: buildChapterCoverModel(manga, item.chapter)
                } else {
                    null
                },
                dragStackCount = if (listDraggingItemId == item.id) listDraggingStackCount else 1,
                // Local chapters let the drag handle own the long press in every case; the row
                // must not run a second timer of its own or the two race for the same press.
                onLongClick = if (manga.isLocal()) {
                    null
                } else {
                    selectFromLongPress
                },
                onClick = {
                    if (folder != null) {
                        when {
                            item.selected -> onChapterSelected(item, false, false)
                            isAnyChapterSelected -> onChapterSelected(item, true, false)
                            else -> onOpenFolder(folder)
                        }
                    } else {
                        onChapterItemClick(
                            chapterItem = item,
                            isAnyChapterSelected = isAnyChapterSelected,
                            onToggleSelection = { onChapterSelected(item, !item.selected, false) },
                            onChapterClicked = onChapterClicked,
                        )
                    }
                },
                onDownloadClick = if (onDownloadChapter != null && folder == null) {
                    { onDownloadChapter(listOf(item), it) }
                } else {
                    null
                },
                onChapterSwipe = { action ->
                    if (folder != null) {
                        onFolderSwipe(folder, action)
                    } else {
                        onChapterSwipe(item, action)
                    }
                },
            )
        }
    }
}

private fun LazyListScope.sharedChapterGridItems(
    manga: Manga,
    chapters: SnapshotStateList<ChapterList.Item>,
    allVisibleChapters: List<ChapterList.Item>,
    folderByRepId: Map<Long, LocalFolderUiGroup>,
    pendingCreateStandby: PendingCreateLocalFolder? = null,
    folderPulseEvent: FolderPulseEvent? = null,
    landedChapterPulse: Pair<Set<Long>, Long>? = null,
    isAnyChapterSelected: Boolean,
    gridDragState: ChapterGridDragState,
    coverDropReleaseLabel: String,
    exitFolderReleaseLabel: String,
    absorbFolderReleaseLabel: String,
    createFolderReleaseLabel: String,
    onChapterClicked: (Chapter) -> Unit,
    onOpenFolder: (LocalFolderUiGroup) -> Unit,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    chapterPersonalLists: Map<Long, List<PersonalList>>,
    goodDoujinChapterIds: Set<Long>,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onFolderSwipe: (LocalFolderUiGroup, LibraryPreferences.ChapterSwipeAction) -> Unit,
) {
    // 与列表一致：只有本地条目才有手动顺序可言。多选态不再把它关掉——一关掉，长按就回到卡片
    // 自己的计时器上，而那个计时器和同一按下里的横向滑动互不知情，慢一点右滑必然先撞上
    // 400ms 的长按；震动和选中态翻转就是从这里来的。
    val dragEnabled = manga.isLocal()
    // 按行号发牌，不再每次重组把整份章节列表切成一行行的子列表。切分每次都要重跑一遍全表：
    // 三千话就是新建一千个子列表、搬三千个引用，全在主线程。快滑标记只改一章也要付一次，
    // 这是「顿一下」的一半来源。行里按 slot 直接取章节，改动因此只落在真正变了的那一格上。
    val rowCount = (chapters.size + LOCAL_CHAPTER_GRID_COLUMNS - 1) / LOCAL_CHAPTER_GRID_COLUMNS
    items(
        count = rowCount,
        // 按位置做 key，不按内容。排序只换格子里装的是哪一章，按内容做 key 的话换章就等于
        // 整格重建：卡片刚拿到的滑入动画和它自己的位置状态会一起被丢掉，表现就是「弹一下」。
        key = { rowIndex -> "chapter-grid-row-$rowIndex" },
        contentType = { "chapter_grid_row" },
    ) { rowIndex ->
        val rowStart = rowIndex * LOCAL_CHAPTER_GRID_COLUMNS
        // 被拖起及松手/取消回弹中的卡片都要持续盖在整张网格之上，绝不能在归位瞬间钻到邻居行下面。
        val rowHoldsDraggedCard = dragEnabled &&
            (0 until LOCAL_CHAPTER_GRID_COLUMNS).any { columnIndex ->
                val id = chapters.getOrNull(rowStart + columnIndex)?.id ?: return@any false
                id == gridDragState.draggingId ||
                    id == gridDragState.settlingDraggedId ||
                    id in gridDragState.settlingCardIds
            }
        Row(
            modifier = Modifier
                .zIndex(if (rowHoldsDraggedCard) 1f else 0f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (columnIndex in 0 until LOCAL_CHAPTER_GRID_COLUMNS) {
                val slot = rowStart + columnIndex
                val item = chapters.getOrNull(slot)
                if (item == null) {
                    // 末行凑不满整排，空位照样占一份宽度，剩下的卡片才不会被拉宽。
                    Spacer(modifier = Modifier.weight(1f))
                    continue
                }
                // 格子按篇目/合集身份做 key，不按位置。换位时这一格的 composable 跟着那一章一起走：
                // 封面不会被当成"换了一张图"重新请求（那会闪一帧占位色），抬起状态也不会从
                // 一张卡转交给另一张；合集卡与合集首话也各自独立，避免进出合集时复用已读淡入淡出状态。
                // 行的 key 仍然按位置，见上面的说明。
                val folder = folderByRepId[item.id]
                key(folder?.folderRelPath ?: item.id) {
                    ChapterGridCard(
                        modifier = Modifier.weight(1f),
                        manga = manga,
                        item = item,
                        allVisibleChapters = allVisibleChapters,
                        folderByRepId = folderByRepId,
                        pendingCreateStandby = pendingCreateStandby,
                        folderPulseEvent = folderPulseEvent,
                        landedChapterPulse = landedChapterPulse,
                        folder = folder,
                        slot = slot,
                        gridDragState = gridDragState,
                        coverDropReleaseLabel = coverDropReleaseLabel,
                        exitFolderReleaseLabel = exitFolderReleaseLabel,
                        absorbFolderReleaseLabel = absorbFolderReleaseLabel,
                        createFolderReleaseLabel = createFolderReleaseLabel,
                        isAnyChapterSelected = isAnyChapterSelected,
                        dragEnabled = dragEnabled,
                        personalLists = folder?.personalLists ?: chapterPersonalLists[item.chapter.id].orEmpty(),
                        goodDoujinMarked = folder?.let { it.goodDoujinCount > 0 }
                            ?: (item.chapter.id in goodDoujinChapterIds),
                        chapterSwipeStartAction = chapterSwipeStartAction,
                        chapterSwipeEndAction = chapterSwipeEndAction,
                        onChapterClicked = onChapterClicked,
                        onOpenFolder = onOpenFolder,
                        onChapterSelected = onChapterSelected,
                        onChapterSwipe = onChapterSwipe,
                        onFolderSwipe = onFolderSwipe,
                    )
                }
            }
        }
    }
}

/**
 * 一格的完整内容。拆成一个可组合函数是为了让 Compose 能跳过没变的格子。
 *
 * 章节列表是快照列表，读它的地方在整表任一格被改写时都会失效，所以一章变完，屏幕上每一行的
 * Row 都要重组一次、把三格全部重新叫起来。真正决定代价的是叫起来之后能不能跳过：参数全都比得
 * 上的一格会被原地跳过，一帧就只剩一次便宜的参数比对；比不上就得整格重画，连同封面重走一遍
 * 加载。回调每次重组现造的话永远比不上，所以这里全按 [item] 缓存住，标记一章就只重画一格。
 */
@Composable
private fun ChapterGridCard(
    manga: Manga,
    item: ChapterList.Item,
    allVisibleChapters: List<ChapterList.Item>,
    folderByRepId: Map<Long, LocalFolderUiGroup>,
    pendingCreateStandby: PendingCreateLocalFolder?,
    folderPulseEvent: FolderPulseEvent?,
    landedChapterPulse: Pair<Set<Long>, Long>?,
    folder: LocalFolderUiGroup?,
    slot: Int,
    gridDragState: ChapterGridDragState,
    coverDropReleaseLabel: String,
    exitFolderReleaseLabel: String,
    absorbFolderReleaseLabel: String,
    createFolderReleaseLabel: String,
    isAnyChapterSelected: Boolean,
    dragEnabled: Boolean,
    personalLists: List<PersonalList>,
    goodDoujinMarked: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterClicked: (Chapter) -> Unit,
    onOpenFolder: (LocalFolderUiGroup) -> Unit,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onFolderSwipe: (LocalFolderUiGroup, LibraryPreferences.ChapterSwipeAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayTitleText = if (folder != null) {
        folder.displayTitle
    } else {
        resolveChapterDisplayTitle(
            chapter = item.chapter,
            displayMode = manga.displayMode,
            // 网格三列只放得下一行名字，这里让「译名与原名」暂时退化成「仅译名」。
            // 布局放不下才降级，用户选的设置值不动，切回列表模式原名副行就回来了。
            showOriginalTitle = false,
            chapterNumberLabel = if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                stringResource(
                    MR.strings.display_mode_chapter,
                    formatChapterNumber(item.chapter.chapterNumber),
                )
            } else {
                null
            },
        ).title
    }
    val chapterProgress = if (folder == null) item.chapter.toChapterProgressUi() else null
    val progressLabel = if (folder != null) {
        stringResource(MR.strings.local_folder_progress_chapters, folder.readCount, folder.totalCount)
    } else {
        chapterProgress?.let { progress ->
            stringResource(
                MR.strings.chapter_progress_ratio,
                progress.readPages,
                progress.totalPages,
            )
        }
    }
    // 每个回调都按 item 缓存：见上面的说明，实例一换同排另两格就再也跳不过去。
    //
    // 上层传进来的回调每次重组都是新实例，直接拿它们当缓存键等于没缓存。走 updated state 把
    // 它们摘出键之外：lambda 只在 item 或选中态变了才重建，回调换实例不影响，调用时读到的
    // 仍然是最新的那一个。
    val currentOnChapterClicked by rememberUpdatedState(onChapterClicked)
    val currentOnOpenFolder by rememberUpdatedState(onOpenFolder)
    val currentOnChapterSelected by rememberUpdatedState(onChapterSelected)
    val currentOnChapterSwipe by rememberUpdatedState(onChapterSwipe)
    val currentOnFolderSwipe by rememberUpdatedState(onFolderSwipe)
    val downloadStateProvider = remember(item) { { item.downloadState } }
    val onClick = remember(item, folder, isAnyChapterSelected) {
        {
            if (folder != null) {
                when {
                    item.selected -> currentOnChapterSelected(item, false, false)
                    isAnyChapterSelected -> currentOnChapterSelected(item, true, false)
                    else -> currentOnOpenFolder(folder)
                }
            } else {
                onChapterItemClick(
                    chapterItem = item,
                    isAnyChapterSelected = isAnyChapterSelected,
                    onToggleSelection = { currentOnChapterSelected(item, !item.selected, false) },
                    onChapterClicked = currentOnChapterClicked,
                )
            }
        }
    }
    val onSwipe = remember(item, folder) {
        { action: LibraryPreferences.ChapterSwipeAction ->
            if (folder != null) {
                currentOnFolderSwipe(folder, action)
            } else {
                currentOnChapterSwipe(item, action)
            }
        }
    }
    val haptic = LocalHapticFeedback.current
    // 拖拽可用时改由网格的拖拽控制器接管长按，卡片自己不再触发，
    // 否则同一次长按会既选中又排序。
    val onLongClick = remember<(() -> Unit)?>(item, dragEnabled) {
        if (dragEnabled) {
            null
        } else {
            {
                currentOnChapterSelected(item, !item.selected, true)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
        }
    }
    val onTitlePlaced = remember<((LayoutCoordinates) -> Unit)?>(item, dragEnabled) {
        if (dragEnabled) {
            { coordinates -> gridDragState.onTitlePlaced(item.id, coordinates) }
        } else {
            null
        }
    }
    // 这两个每帧都在绘制层被调用，缓存住同样是为了让没变的格子能跳过。
    val dragOffset = remember(item, dragEnabled) {
        { if (dragEnabled) gridDragState.offsetFor(item.id) else Offset.Zero }
    }
    val settleOffset = remember(slot, dragEnabled) {
        { if (dragEnabled) gridDragState.settleFor(slot) else Offset.Zero }
    }
    val isThisCardDragging = dragEnabled && gridDragState.draggingId == item.id
    val dragStackCount = if (isThisCardDragging) gridDragState.draggingStackCount else 1
    val isCreateStandbySlot = pendingCreateStandby != null && item.id in pendingCreateStandby.draggedIds
    val isCreateStandbyTarget = pendingCreateStandby?.targetChapterId == item.id
    val createStandbyBadge = if (isCreateStandbyTarget) {
        stringResource(MR.strings.local_folder_drag_create_standby, pendingCreateStandby!!.chapters.size)
    } else {
        null
    }
    val context = LocalContext.current
    val createStandbyCovers = if (isCreateStandbyTarget) {
        val standbyDraggedIds = pendingCreateStandby!!.draggedIds
        remember(context, manga, standbyDraggedIds, allVisibleChapters, folderByRepId) {
            standbyDraggedIds
                .asSequence()
                .take(2)
                .mapNotNull { draggedId ->
                    folderByRepId[draggedId]?.buildCoverRequest(context)
                        ?: allVisibleChapters.firstOrNull { it.id == draggedId }?.let {
                            buildChapterCoverModel(manga, it.chapter)
                        }
                }
                .toList()
        }
    } else {
        emptyList()
    }
    val stackPreviewCovers = if (isThisCardDragging && dragStackCount > 1) {
        val stackIds = gridDragState.draggingStackIds
        remember(context, manga, stackIds, item.id, allVisibleChapters, folderByRepId) {
            stackIds
                .asSequence()
                .filter { it != item.id }
                .take(2)
                .mapNotNull { stackedId ->
                    folderByRepId[stackedId]?.buildCoverRequest(context)
                        ?: allVisibleChapters.firstOrNull { it.id == stackedId }?.let {
                            buildChapterCoverModel(manga, it.chapter)
                        }
                }
                .toList()
        }
    } else {
        emptyList()
    }
    MangaChapterGridItem(
        modifier = modifier.then(
            if (dragEnabled) {
                Modifier.chapterGridSlotBounds(gridDragState, slot)
            } else {
                Modifier
            },
        ),
        title = displayTitleText,
        cover = if (folder != null) {
            remember(context, folder.coverModel, folder.coverUpdatedAt, folder.hasCustomCover) {
                folder.buildCoverRequest(context)
            }
        } else {
            buildChapterCoverModel(manga, item.chapter)
        },
        readProgress = progressLabel,
        read = folder?.allRead ?: item.chapter.read,
        // 拖拽期间统一还原成未选中外观：被拖走的卡片和其余选中项如果都是同一片
        // 选中色，移动时根本分不清谁是谁。同一个 isDragging 也只在真正开始移动
        // 之后才置位，所以「长按原地松手改选中」不会让整格闪一下。
        selected = item.selected && !gridDragState.isDragging,
        bookmark = folder == null && item.chapter.bookmark && !manga.isLocalLike(),
        goodDoujinMarked = goodDoujinMarked,
        personalLists = personalLists,
        isFolder = folder != null,
        chapterSwipeStartAction = chapterSwipeStartAction,
        chapterSwipeEndAction = chapterSwipeEndAction,
        downloadStateProvider = downloadStateProvider,
        dragging = isThisCardDragging,
        elevated = dragEnabled && (
            gridDragState.draggingId == item.id ||
                gridDragState.settlingDraggedId == item.id ||
                item.id in gridDragState.settlingCardIds
            ),
        stackCount = dragStackCount,
        stackPreviewCovers = stackPreviewCovers,
        dropTargetIsCancel = isThisCardDragging &&
            gridDragState.activeExternalDrop == MangaDetailDropTarget.CANCEL_DRAG,
        dropTargetIsExternal = isThisCardDragging &&
            gridDragState.activeExternalDrop != MangaDetailDropTarget.NONE,
        hiddenForOverlay = isThisCardDragging && gridDragState.isOverlayActiveFor(item.id),
        dropTargetLabel = if (isThisCardDragging) {
            when {
                gridDragState.activeExternalDrop == MangaDetailDropTarget.CANCEL_DRAG ->
                    stringResource(MR.strings.manga_drag_cancel_dock_label)
                gridDragState.activeExternalDrop == MangaDetailDropTarget.EXIT_FOLDER -> exitFolderReleaseLabel
                gridDragState.activeExternalDrop == MangaDetailDropTarget.CREATE_FOLDER -> createFolderReleaseLabel
                gridDragState.activeExternalDrop != MangaDetailDropTarget.NONE -> coverDropReleaseLabel
                gridDragState.absorbingTargetId != null -> absorbFolderReleaseLabel
                gridDragState.creatingFolderTargetId != null -> createFolderReleaseLabel
                else -> null
            }
        } else {
            null
        },
        folderDropState = if (dragEnabled && gridDragState.draggingId != item.id) {
            when {
                gridDragState.absorbingTargetId == item.id -> ChapterCardFolderDropState.ABSORB_FOLDER
                gridDragState.creatingFolderTargetId == item.id ||
                    isCreateStandbyTarget -> ChapterCardFolderDropState.STACK_CREATE
                gridDragState.dwellCandidateId == item.id -> ChapterCardFolderDropState.DWELL_PENDING
                else -> ChapterCardFolderDropState.NONE
            }
        } else {
            ChapterCardFolderDropState.NONE
        },
        folderDwellProgress = if (dragEnabled && gridDragState.dwellCandidateId == item.id) {
            gridDragState.dwellProgress
        } else {
            0f
        },
        folderTargetBadge = when {
            isCreateStandbyTarget -> createStandbyBadge
            gridDragState.absorbingTargetId == item.id -> absorbFolderReleaseLabel
            gridDragState.creatingFolderTargetId == item.id -> createFolderReleaseLabel
            else -> null
        },
        isCreateStandbySlot = isCreateStandbySlot,
        createStandbyCovers = createStandbyCovers,
        folderPulseKey = when {
            folder != null && folderPulseEvent?.folderRelPath == folder.folderRelPath -> folderPulseEvent.key
            folder == null && landedChapterPulse != null && item.id in landedChapterPulse.first ->
                landedChapterPulse.second
            else -> 0L
        },
        folderPulseKind = when {
            folder != null && folderPulseEvent?.folderRelPath == folder.folderRelPath -> folderPulseEvent.kind
            folder == null && landedChapterPulse != null && item.id in landedChapterPulse.first ->
                ChapterCardPulseKind.LANDED
            else -> ChapterCardPulseKind.NONE
        },
        folderPulseCount = if (folder != null && folderPulseEvent?.folderRelPath == folder.folderRelPath) {
            folderPulseEvent.count
        } else {
            0
        },
        dragOffset = dragOffset,
        // 被挤开的卡片从它原来那格滑到新格子，而不是直接跳过去。
        settleOffset = settleOffset,
        onLongClick = onLongClick,
        onChapterSwipe = onSwipe,
        onTitlePlaced = onTitlePlaced,
        onClick = onClick,
    )
}

private fun buildChapterCoverModel(manga: Manga, chapter: Chapter): Any {
    if (manga.isMienna()) {
        val remoteChapterId = MiennaSyncMapper.extractMiennaChapterId(chapter.url) ?: 0L
        val coverVersion = MiennaSyncMapper.readMemoLong(chapter.memo, MiennaChapterMemoKeys.COVER_VERSION) ?: 0L
        return MiennaRemoteCover.forChapter(remoteChapterId, coverVersion)
    }
    return LocalChapterCover(
        chapterId = chapter.id,
        chapterUrl = chapter.url,
        version = LocalChapterCover.versionOf(
            chapterVersion = chapter.version,
            dateUpload = chapter.dateUpload,
        ),
    )
}

@Composable
private fun Modifier.twoFingerScrollDuringReorder(
    reorderableState: ReorderableLazyListState,
    listState: LazyListState,
    extraDragging: () -> Boolean = { false },
    onScrollingChanged: (Boolean) -> Unit = {},
): Modifier {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val currentExtraDragging by rememberUpdatedState(extraDragging)
    val currentOnScrollingChanged by rememberUpdatedState(onScrollingChanged)
    return pointerInput(reorderableState, listState, density) {
        var flingJob: Job? = null
        val minFlingPxPerSec = with(density) { 48.dp.toPx() }
        val decaySpec = splineBasedDecay<Float>(density)

        fun stopFling() {
            flingJob?.cancel()
            flingJob = null
        }

        awaitEachGesture {
            val dragPointerId = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            ).id
            var secondPointerId: PointerId? = null
            var velocityTracker: VelocityTracker? = null
            var isSecondDragging = false

            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressedChanges = event.changes.filter { it.pressed }
                    if (pressedChanges.isEmpty()) break

                    if (!reorderableState.isAnyItemDragging && !currentExtraDragging()) {
                        if (isSecondDragging || flingJob != null) {
                            stopFling()
                            isSecondDragging = false
                            currentOnScrollingChanged(false)
                        }
                        secondPointerId = null
                        velocityTracker = null
                        continue
                    }

                    val second = secondPointerId
                        ?.let { id -> pressedChanges.firstOrNull { it.id == id } }
                        ?: pressedChanges.firstOrNull { it.id != dragPointerId }
                            ?.also {
                                secondPointerId = it.id
                                stopFling()
                                velocityTracker = VelocityTracker().apply {
                                    addPosition(it.uptimeMillis, it.position)
                                }
                                isSecondDragging = true
                                currentOnScrollingChanged(true)
                            }

                    if (second == null) {
                        if (isSecondDragging) {
                            isSecondDragging = false
                            val velocityY = velocityTracker?.calculateVelocity()?.y ?: 0f
                            velocityTracker = null
                            secondPointerId = null
                            if (abs(velocityY) > minFlingPxPerSec) {
                                stopFling()
                                flingJob = scope.launch {
                                    try {
                                        var lastValue = 0f
                                        AnimationState(initialValue = 0f, initialVelocity = -velocityY)
                                            .animateDecay(decaySpec) {
                                                val delta = value - lastValue
                                                lastValue = value
                                                val consumed = listState.dispatchRawDelta(delta)
                                                if (abs(delta) > 0.5f && abs(consumed) < 0.1f) {
                                                    cancelAnimation()
                                                }
                                            }
                                    } finally {
                                        if (!isSecondDragging) {
                                            currentOnScrollingChanged(false)
                                        }
                                    }
                                }
                            } else {
                                currentOnScrollingChanged(false)
                            }
                        } else {
                            secondPointerId = null
                            velocityTracker = null
                        }
                        continue
                    }

                    velocityTracker?.addPosition(second.uptimeMillis, second.position)
                    val deltaY = second.position.y - second.previousPosition.y
                    if (deltaY != 0f) {
                        listState.dispatchRawDelta(-deltaY)
                        second.consume()
                    }
                }
            } finally {
                stopFling()
                currentOnScrollingChanged(false)
            }
        }
    }
}

/**
 * 网格里长按后手指没有移动的落点分支，和列表视图同一套语义：按在标题上复制标题，
 * 按在封面（格子其余部分）上选中并唤出底部操作栏。震动在长按成立那一刻就已经发出。
 */
private fun onChapterGridLongPress(
    item: ChapterList.Item?,
    folder: LocalFolderUiGroup?,
    onTitle: Boolean,
    context: Context,
    onSelect: (ChapterList.Item) -> Unit,
) {
    if (item == null) return
    if (onTitle) {
        val copyText = folder?.displayTitle ?: item.chapter.name
        context.copyToClipboard(copyText, copyText)
    } else {
        onSelect(item)
    }
}

private fun onChapterItemClick(
    chapterItem: ChapterList.Item,
    isAnyChapterSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onChapterClicked: (Chapter) -> Unit,
) {
    when {
        chapterItem.selected -> onToggleSelection(false)
        isAnyChapterSelected -> onToggleSelection(true)
        else -> onChapterClicked(chapterItem.chapter)
    }
}

/**
 * 列表模式下在固定坐标系（LazyColumn）监听长按拖拽指针，实时驱动顶部原位封面或离屏磁吸槽高亮。
 */
private fun Modifier.observeListDragDropTarget(
    enabled: Boolean,
    isListDragging: () -> Boolean,
    listTopLeftProvider: () -> Offset,
    dropCoordinator: MangaDetailDropCoordinator,
    slopPx: Float,
    onEnterTarget: () -> Unit,
): Modifier {
    if (!enabled) return this
    return pointerInput(dropCoordinator, slopPx) {
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (isListDragging()) {
                    val prev = dropCoordinator.activeTarget
                    val next = dropCoordinator.updateHover(
                        pointerRoot = listTopLeftProvider() + change.position,
                        slopPx = slopPx,
                    )
                    if (prev == MangaDetailDropTarget.NONE && next != MangaDetailDropTarget.NONE) {
                        onEnterTarget()
                    }
                }
            }
        }
    }
}

enum class FolderExitTransitionPhase {
    IDLE,
    EXITING,
    ENTERING,
}

data class FolderPulseEvent(
    val folderRelPath: String,
    val kind: ChapterCardPulseKind,
    val count: Int,
    val key: Long,
)

data class PendingCreateLocalFolder(
    val chapters: List<Chapter>,
    val draggedIds: Set<Long>,
    val targetChapterId: Long?,
    val initialName: String,
    val targetCustomOrder: Long?,
    val clearSelectionOnConfirm: Boolean = false,
)

private data class PendingPickTargetLocalFolder(
    val title: String,
    val chapters: List<Chapter>,
    val candidateFolders: List<LocalFolderUiGroup>,
    val sourceFolderRelPath: String?,
)

/**
 * 网格拖拽顶层浮空预览层（绘制在 Scaffold 与顶栏之上，与桌面端 z-[70] 完全对齐）：
 * 卡片拖入顶栏区域时绝不被顶栏横条腰斩截断，同时悬停取消/外部落点时缩为轻盈半透明小缩影。
 */
@Composable
private fun MangaGridDragFloatingOverlay(
    gridDragState: ChapterGridDragState,
    overlayRootOrigin: Offset,
    manga: Manga,
    chapters: List<ChapterList.Item>,
    folderByRepId: Map<Long, LocalFolderUiGroup>,
    chapterPersonalLists: Map<Long, List<PersonalList>>,
    goodDoujinChapterIds: Set<Long>,
    coverDropReleaseLabel: String,
    exitFolderReleaseLabel: String,
    absorbFolderReleaseLabel: String,
    createFolderReleaseLabel: String,
) {
    val dragId = gridDragState.draggingId ?: return
    if (!gridDragState.isOverlayActiveFor(dragId)) return
    val item = chapters.firstOrNull { it.id == dragId } ?: return
    val folder = folderByRepId[item.id]
    val context = LocalContext.current
    val density = LocalDensity.current
    val cardSizePx = gridDragState.draggedCardSizePx
    val widthDp = with(density) { cardSizePx.width.toDp() }
    val heightDp = with(density) { cardSizePx.height.toDp() }
    val displayTitleText = if (folder != null) {
        folder.displayTitle
    } else {
        resolveChapterDisplayTitle(
            chapter = item.chapter,
            displayMode = manga.displayMode,
            showOriginalTitle = false,
            chapterNumberLabel = if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                stringResource(
                    MR.strings.display_mode_chapter,
                    formatChapterNumber(item.chapter.chapterNumber),
                )
            } else {
                null
            },
        ).title
    }
    val chapterProgress = if (folder == null) item.chapter.toChapterProgressUi() else null
    val progressLabel = if (folder != null) {
        stringResource(MR.strings.local_folder_progress_chapters, folder.readCount, folder.totalCount)
    } else {
        chapterProgress?.let { progress ->
            stringResource(
                MR.strings.chapter_progress_ratio,
                progress.readPages,
                progress.totalPages,
            )
        }
    }
    val stackIds = gridDragState.draggingStackIds
    val dragStackCount = gridDragState.draggingStackCount.coerceAtLeast(1)
    val stackPreviewCovers = remember(stackIds, dragId, chapters, folderByRepId) {
        if (dragStackCount > 1) {
            stackIds.asSequence()
                .filter { it != dragId }
                .take(2)
                .mapNotNull { stackedId ->
                    folderByRepId[stackedId]?.buildCoverRequest(context)
                        ?: chapters.firstOrNull { it.id == stackedId }?.let {
                            buildChapterCoverModel(manga, it.chapter)
                        }
                }
                .toList()
        } else {
            emptyList()
        }
    }
    val dropTargetLabel = when {
        gridDragState.activeExternalDrop == MangaDetailDropTarget.CANCEL_DRAG ->
            stringResource(MR.strings.manga_drag_cancel_dock_label)
        gridDragState.activeExternalDrop == MangaDetailDropTarget.EXIT_FOLDER -> exitFolderReleaseLabel
        gridDragState.activeExternalDrop == MangaDetailDropTarget.CREATE_FOLDER -> createFolderReleaseLabel
        gridDragState.activeExternalDrop != MangaDetailDropTarget.NONE -> coverDropReleaseLabel
        gridDragState.absorbingTargetId != null -> absorbFolderReleaseLabel
        gridDragState.creatingFolderTargetId != null -> createFolderReleaseLabel
        else -> null
    }
    Box(
        modifier = Modifier
            .size(width = widthDp, height = heightDp)
            .graphicsLayer {
                val center = gridDragState.draggingCenterInRoot()
                if (center != null) {
                    translationX = center.x - overlayRootOrigin.x - cardSizePx.width / 2f
                    translationY = center.y - overlayRootOrigin.y - cardSizePx.height / 2f
                }
            },
    ) {
        MangaChapterGridItem(
            modifier = Modifier.fillMaxSize(),
            title = displayTitleText,
            cover = if (folder != null) {
                remember(context, folder.coverModel, folder.coverUpdatedAt, folder.hasCustomCover) {
                    folder.buildCoverRequest(context)
                }
            } else {
                buildChapterCoverModel(manga, item.chapter)
            },
            readProgress = progressLabel,
            read = folder?.allRead ?: item.chapter.read,
            selected = false,
            bookmark = folder == null && item.chapter.bookmark && !manga.isLocalLike(),
            goodDoujinMarked = if (folder != null) {
                folder.goodDoujinCount > 0
            } else {
                item.chapter.id in goodDoujinChapterIds
            },
            personalLists = folder?.personalLists ?: chapterPersonalLists[item.chapter.id].orEmpty(),
            isFolder = folder != null,
            chapterSwipeStartAction = LibraryPreferences.ChapterSwipeAction.Disabled,
            chapterSwipeEndAction = LibraryPreferences.ChapterSwipeAction.Disabled,
            downloadStateProvider = { Download.State.NOT_DOWNLOADED },
            dragging = true,
            elevated = true,
            stackCount = dragStackCount,
            stackPreviewCovers = stackPreviewCovers,
            dropTargetIsCancel = gridDragState.activeExternalDrop == MangaDetailDropTarget.CANCEL_DRAG,
            dropTargetIsExternal = gridDragState.activeExternalDrop != MangaDetailDropTarget.NONE,
            dropTargetLabel = dropTargetLabel,
            onClick = {},
            onLongClick = {},
            onChapterSwipe = {},
        )
    }
}

private const val LOCAL_CHAPTER_GRID_COLUMNS = 3
private val COVER_DROP_HIT_SLOP = 12.dp
