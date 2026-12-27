package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.presentation.audio.AudioQuickPlaySheet
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.ClearHistoryDialog
import eu.kanade.presentation.components.DeleteLocalChaptersDialog
import eu.kanade.presentation.components.DeleteLocalEntriesDialog
import eu.kanade.presentation.components.NavigatorAdaptiveSheet
import eu.kanade.presentation.manga.ChapterSettingsDialog
import eu.kanade.presentation.manga.ChapterTitleTranslationDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.presentation.manga.EditChapterTranslatedTitleDialog
import eu.kanade.presentation.manga.EditCoverAction
import eu.kanade.presentation.manga.MangaScreen
import eu.kanade.presentation.manga.components.DeleteChaptersDialog
import eu.kanade.presentation.manga.components.MangaCoverDialog
import eu.kanade.presentation.manga.components.ScanlatorFilterDialog
import eu.kanade.presentation.manga.components.SetIntervalDialog
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.data.audio.toWorkSnapshot
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isLocalOrStub
import eu.kanade.tachiyomi.source.mienna.isLocalLike
import eu.kanade.tachiyomi.source.mienna.isMienna
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.audio.AudioDetailScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.local.LocalChapterMoveScreen
import eu.kanade.tachiyomi.ui.local.LocalImportScreen
import eu.kanade.tachiyomi.ui.manga.notes.MangaNotesScreen
import eu.kanade.tachiyomi.ui.manga.track.TrackInfoDialogHomeScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.showSnackbarReplacing
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.feature.migration.config.MigrationConfigScreen
import mihon.feature.migration.dialog.MigrateMangaDialog
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.isSingleChapterChapterUrl
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MangaScreen(
    val mangaId: Long,
    val fromSource: Boolean = false,
    val randomCandidates: List<Long> = emptyList(),
    val chapterScope: ChapterScope = ChapterScope.ALL,
) : Screen(), AssistContentScreen {

    private var assistUrl: String? = null

    override fun onProvideAssistUrl() = assistUrl

    companion object {
        /**
         * How many detail pages a run of random hops leaves on the backstack.
         *
         * Back has to walk the user through the manga they just came from, so a random hop is a
         * real push and not a swap. Left unbounded though, every visited manga stays alive with
         * its ViewModel and its database subscriptions running, and the trip home has to unwind
         * one screen per hop. This cap keeps that work constant while still leaving far more
         * history than anyone walks back through.
         */
        private const val MAX_DETAIL_HISTORY = 10
    }

    @Composable
    override fun Content() {
        if (!ifSourcesLoaded()) {
            LoadingScreen()
            return
        }

        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val viewModel = viewModel<MangaViewModel>(
            factory = MangaViewModel.Factory,
            extras = CreationExtras {
                set(MangaViewModel.MANGA_ID_KEY, mangaId)
                set(MangaViewModel.IS_FROM_SOURCE_KEY, fromSource)
                set(MangaViewModel.RANDOM_CANDIDATES_KEY, randomCandidates)
                set(MangaViewModel.CHAPTER_SCOPE_KEY, chapterScope)
            },
        )

        val state by viewModel.state.collectAsStateWithLifecycle()

        // Collected before the loading branch: the row can already be gone while the screen is
        // still waiting for its first read.
        LaunchedEffect(Unit) {
            viewModel.mangaMissing.collect {
                navigator.pop()
            }
        }

        if (state is MangaViewModel.State.Loading) {
            LoadingScreen()
            return
        }

        val successState = state as MangaViewModel.State.Success
        val isHttpSource = remember { successState.source is HttpSource }
        // Remembered between the format dialog and the document picker result so the launcher
        // callbacks can forward the "only untranslated" choice to the exporter.
        var pendingExportOnlyUntranslated by remember { mutableStateOf(false) }
        val exportChapterTitlesJson = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(ChapterTitleTranslationFormat.JSON.mimeType),
        ) { uri ->
            uri?.let {
                viewModel.exportChapterTitles(
                    it,
                    ChapterTitleTranslationFormat.JSON,
                    pendingExportOnlyUntranslated,
                )
            }
        }
        val exportChapterTitlesCsv = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(ChapterTitleTranslationFormat.CSV.mimeType),
        ) { uri ->
            uri?.let {
                viewModel.exportChapterTitles(
                    it,
                    ChapterTitleTranslationFormat.CSV,
                    pendingExportOnlyUntranslated,
                )
            }
        }
        val importChapterTitles = rememberLauncherForActivityResult(
            ActivityResultContracts.GetContent(),
        ) { uri ->
            uri?.let(viewModel::importChapterTitles)
        }

        LaunchedEffect(successState.manga, viewModel.source) {
            if (isHttpSource) {
                try {
                    withIOContext {
                        assistUrl = getMangaUrl(viewModel.manga, viewModel.source)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to get manga URL" }
                }
            }
        }

        // Quick audio (moan track) sheet opened from the toolbar shortcut.
        var showAudioSheet by remember { mutableStateOf(false) }
        var showChapterTitleTranslationDialog by remember { mutableStateOf(false) }
        var editTranslatedTitleChapterId by remember { mutableStateOf<Long?>(null) }

        // Guards against double taps: while a random pick is in flight, further
        // clicks are ignored so the navigation transition only happens once.
        var randomInProgress by remember { mutableStateOf(false) }
        val onRandomClicked: (() -> Unit)? = if (successState.manga.isLocalLike()) {
            {
                if (!randomInProgress) {
                    randomInProgress = true
                    scope.launch {
                        try {
                            val randomId = viewModel.getRandomLocalMangaId()
                            if (randomId != null) {
                                // Carry the browse list the user came from into the next
                                // details screen. Without it the second hop onwards would
                                // fall back to the whole library and leave the search or
                                // filter the user was browsing in.
                                pushDetail(
                                    navigator,
                                    MangaScreen(
                                        mangaId = randomId,
                                        fromSource = true,
                                        randomCandidates = viewModel.randomCandidates,
                                        chapterScope = successState.chapterScope,
                                    ),
                                )
                            } else {
                                viewModel.snackbarHostState.showSnackbarReplacing(
                                    context.stringResource(
                                        // Under a mark scope an empty result means there is no
                                        // other work carrying that mark, not that the shelf is
                                        // empty - the message has to name the reason the reader
                                        // can act on.
                                        when (successState.chapterScope) {
                                            is ChapterScope.PERSONAL_LIST -> MR.strings.marks_list_no_others
                                            ChapterScope.GOOD_DOUJIN -> MR.strings.good_doujin_list_no_others
                                            ChapterScope.ALL -> MR.strings.information_no_entries_found
                                        },
                                    ),
                                )
                            }
                        } finally {
                            randomInProgress = false
                        }
                    }
                }
            }
        } else {
            null
        }

        // Random pick from the good doujin list; double taps are ignored while
        // a pick is in flight so the transition only happens once. The currently
        // open manga is excluded so the button never randomizes into itself.
        var randomGoodDoujinInProgress by remember { mutableStateOf(false) }
        val onRandomGoodDoujinClicked: (() -> Unit)? = if (successState.manga.isLocalLike()) {
            {
                if (!randomGoodDoujinInProgress) {
                    randomGoodDoujinInProgress = true
                    scope.launch {
                        try {
                            val result = viewModel.getRandomGoodDoujinManga()
                            if (result.mangaId != null) {
                                // Drawn from the good-doujin list rather than from what this screen
                                // shows, so the destination keeps that scope only when this screen
                                // is already narrowed to it - see opensGoodDoujinJump.
                                pushDetail(
                                    navigator,
                                    MangaScreen(
                                        mangaId = result.mangaId,
                                        fromSource = true,
                                        chapterScope = successState.chapterScope.opensGoodDoujinJump(),
                                    ),
                                )
                            } else if (!result.hasEntries) {
                                viewModel.snackbarHostState.showSnackbarReplacing(
                                    context.stringResource(MR.strings.good_doujin_list_empty),
                                )
                            } else {
                                viewModel.snackbarHostState.showSnackbarReplacing(
                                    context.stringResource(MR.strings.good_doujin_list_no_others),
                                )
                            }
                        } finally {
                            randomGoodDoujinInProgress = false
                        }
                    }
                }
            }
        } else {
            null
        }

        MangaScreen(
            state = successState,
            snackbarHostState = viewModel.snackbarHostState,
            nextUpdate = successState.manga.expectedNextUpdate,
            isTabletUi = isTabletUi(),
            chapterSwipeStartAction = viewModel.chapterSwipeStartAction,
            chapterSwipeEndAction = viewModel.chapterSwipeEndAction,
            navigateUp = navigator::pop,
            onChapterClicked = { openChapter(context, it) },
            onDownloadChapter = viewModel::runChapterDownloadActions.takeIf { !successState.source.isLocalOrStub() },
            onAddToLibraryClicked = {
                viewModel.toggleFavorite()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            onWebViewClicked = {
                openMangaInWebView(
                    navigator,
                    viewModel.manga,
                    viewModel.source,
                )
            }.takeIf { isHttpSource && !successState.manga.isMienna() },
            onWebViewLongClicked = {
                copyMangaUrl(
                    context,
                    viewModel.manga,
                    viewModel.source,
                )
            }.takeIf { isHttpSource && !successState.manga.isMienna() },
            onTrackingClicked = {
                if (!successState.hasLoggedInTrackers) {
                    navigator.push(SettingsScreen(SettingsScreen.Destination.Tracking))
                } else {
                    viewModel.showTrackDialog()
                }
            },
            onTagSearch = { scope.launch { performGenreSearch(navigator, it, viewModel.source!!) } },
            onRandomClicked = onRandomClicked,
            onClickRandomGoodDoujin = onRandomGoodDoujinClicked,
            onAudioClicked = { showAudioSheet = true }.takeIf { successState.manga.isLocal() },
            onFilterButtonClicked = viewModel::showSettingsDialog,
            onRefresh = viewModel::fetchAllFromSource,
            onContinueReading = { scope.launch { continueReading(context, viewModel.getNextUnreadChapter()) } },
            onSearch = { query, global -> scope.launch { performSearch(navigator, query, global) } },
            onLocalSearch = { query -> scope.launch { performLocalSearch(navigator, query) } },
            onOpenSource = {
                viewModel.source?.let { navigator.push(BrowseSourceScreen(it.id, null)) }
            },
            onClickHome = {
                navigator.popUntil { it is BrowseSourceScreen }
            },
            onCoverClicked = viewModel::showCoverDialog,
            onShareClicked = { shareManga(context, viewModel.manga, viewModel.source) }.takeIf { isHttpSource },
            onDownloadActionClicked = viewModel::runDownloadAction.takeIf { !successState.source.isLocalOrStub() },
            onEditCategoryClicked = viewModel::showChangeCategoryDialog.takeIf { successState.manga.favorite },
            onEditFetchIntervalClicked = viewModel::showSetFetchIntervalDialog.takeIf {
                successState.manga.favorite
            },
            onMigrateClicked = {
                navigator.push(MigrationConfigScreen(successState.manga.id))
            }.takeIf { successState.manga.favorite },
            onChapterTitleTranslationsClicked = {
                showChapterTitleTranslationDialog = true
            }.takeIf { successState.manga.isLocal() },
            onImportLocalChaptersClicked = {
                navigator.push(LocalImportScreen(successState.manga.id))
            }.takeIf { successState.manga.isLocal() },
            onClearHistoryClicked = viewModel::showClearHistoryDialog,
            onEditNotesClicked = { navigator.push(MangaNotesScreen(manga = successState.manga)) },
            onDeleteLocalMangaClicked = viewModel::showDeleteLocalMangaDialog.takeIf {
                successState.manga.isLocal()
            },
            onMultiBookmarkClicked = viewModel::bookmarkChapters,
            onMultiGoodDoujinClicked = viewModel::setGoodDoujinChapters,
            onMiennaSaveWorkPersonalLists = viewModel::setMiennaWorkPersonalLists,
            onMiennaSaveChaptersPersonalLists = viewModel::setMiennaChaptersPersonalLists,
            onMultiMarkAsReadClicked = viewModel::markChaptersRead,
            onMultiDeleteClicked = viewModel::showDeleteChapterDialog,
            onDeleteLocalChaptersClicked = viewModel::showDeleteLocalChaptersDialog,
            onMoveChaptersClicked = { chapters ->
                navigator.push(
                    LocalChapterMoveScreen(
                        successState.manga.id,
                        chapters.filterNot { it.url.isSingleChapterChapterUrl() }.map { it.id },
                    ),
                )
            },
            onChapterSwipe = viewModel::chapterSwipe,
            onReorderChapters = viewModel::reorderChapters,
            onEditChapterTranslatedTitle = { item ->
                viewModel.toggleSelection(item, false)
                editTranslatedTitleChapterId = item.chapter.id
            },
            onEditFolderTranslatedTitle = viewModel::updateFolderTranslatedTitle,
            onUpdateMangaCoverFromChapter = viewModel::updateMangaCoverFromChapter,
            onUpdateFolderCover = viewModel::updateFolderCoverFromUri,
            onUpdateFolderCoverFromChapter = viewModel::updateFolderCoverFromChapter,
            onResetFolderCover = viewModel::resetFolderCover,
            onAbsorbChaptersIntoFolder = viewModel::absorbChaptersIntoFolder,
            onCreateFolderFromChapters = viewModel::createFolderFromChapters,
            onEjectChaptersFromFolder = viewModel::ejectChaptersFromFolder,
            onDissolveFolder = viewModel::dissolveFolder,
            onChapterSelected = viewModel::toggleSelection,
            onChaptersSelected = viewModel::toggleChaptersSelection,
            onInvertChaptersSelection = viewModel::invertChaptersSelection,
            onAllChapterSelected = viewModel::toggleAllSelection,
            onInvertSelection = viewModel::invertSelection,
        )

        if (showChapterTitleTranslationDialog) {
            ChapterTitleTranslationDialog(
                displayMode = successState.manga.displayMode,
                onDisplayModeChanged = viewModel::setDisplayMode,
                onDismissRequest = { showChapterTitleTranslationDialog = false },
                onExportCurrentManga = { format, onlyUntranslated ->
                    showChapterTitleTranslationDialog = false
                    pendingExportOnlyUntranslated = onlyUntranslated
                    val fileName = successState.manga.title
                        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        .take(80)
                        .ifBlank { "chapter_titles" }
                    val scopeSuffix = if (onlyUntranslated) {
                        context.stringResource(MR.strings.chapter_title_export_untranslated_suffix)
                    } else {
                        ""
                    }
                    when (format) {
                        ChapterTitleTranslationFormat.JSON -> {
                            exportChapterTitlesJson.launch("${fileName}_zh$scopeSuffix.${format.fileExtension}")
                        }
                        ChapterTitleTranslationFormat.CSV -> {
                            exportChapterTitlesCsv.launch("${fileName}_zh$scopeSuffix.${format.fileExtension}")
                        }
                    }
                },
                onImportCurrentManga = {
                    showChapterTitleTranslationDialog = false
                    // Some Android document providers expose JSON/CSV files as an unknown binary
                    // MIME type. Keep the picker broad and let the importer validate the content.
                    importChapterTitles.launch("*/*")
                },
            )
        }

        editTranslatedTitleChapterId?.let { chapterId ->
            val chapter = successState.chapters.firstOrNull { it.chapter.id == chapterId }?.chapter
                ?: return@let
            EditChapterTranslatedTitleDialog(
                chapter = chapter,
                onDismissRequest = { editTranslatedTitleChapterId = null },
                onSave = { value ->
                    viewModel.updateChapterTranslatedTitle(chapter, value)
                    editTranslatedTitleChapterId = null
                },
            )
        }

        if (showAudioSheet) {
            AudioQuickPlaySheet(
                onDismiss = { showAudioSheet = false },
                onOpenWork = { item ->
                    showAudioSheet = false
                    navigator.push(AudioDetailScreen(item.toWorkSnapshot()))
                },
            )
        }

        var showScanlatorsDialog by remember { mutableStateOf(false) }

        val onDismissRequest = { viewModel.dismissDialog() }
        when (val dialog = successState.dialog) {
            null -> {}
            MangaViewModel.Dialog.ClearHistory -> {
                ClearHistoryDialog(
                    title = context.stringResource(MR.strings.confirm_clear_reading_history_title),
                    message = context.stringResource(MR.strings.clear_manga_history_confirmation),
                    onDismissRequest = onDismissRequest,
                    onConfirm = viewModel::clearHistory,
                )
            }
            is MangaViewModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = { navigator.push(CategoryScreen()) },
                    onConfirm = { include, _ ->
                        viewModel.moveMangaToCategoriesAndAddToLibrary(dialog.manga, include)
                    },
                    subtitle = dialog.manga.title,
                )
            }
            is MangaViewModel.Dialog.DeleteChapters -> {
                DeleteChaptersDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        viewModel.toggleAllSelection(false)
                        viewModel.deleteChapters(dialog.chapters)
                    },
                )
            }
            is MangaViewModel.Dialog.DeleteLocalChapters -> {
                DeleteLocalChaptersDialog(
                    title = context.stringResource(MR.strings.local_delete_chapter_title),
                    targets = viewModel.localChapterDeletionTargets(dialog.chapters),
                    onDismissRequest = onDismissRequest,
                    onConfirm = { folders -> viewModel.deleteLocalChapters(dialog.chapters, folders) },
                )
            }
            is MangaViewModel.Dialog.DeleteLocalManga -> {
                DeleteLocalEntriesDialog(
                    title = context.stringResource(MR.strings.local_delete_collection_title),
                    // The short title names nothing, so the body lists the work. The dialog also
                    // needs a non-empty list to enable its confirm button.
                    entryNames = listOf(dialog.manga.title),
                    onDismissRequest = onDismissRequest,
                    onConfirm = { viewModel.deleteLocalManga() },
                )
            }

            is MangaViewModel.Dialog.DuplicateManga -> {
                DuplicateMangaDialog(
                    duplicates = dialog.duplicates,
                    onDismissRequest = onDismissRequest,
                    onConfirm = { viewModel.toggleFavorite(onRemoved = { _ -> }, checkDuplicate = false) },
                    onOpenManga = { navigator.push(MangaScreen(it.id)) },
                    onMigrate = { viewModel.showMigrateDialog(it) },
                )
            }

            is MangaViewModel.Dialog.Migrate -> {
                MigrateMangaDialog(
                    current = dialog.current,
                    target = dialog.target,
                    // Initiated from the context of [dialog.target] so we show [dialog.current].
                    onClickTitle = { navigator.push(MangaScreen(dialog.current.id)) },
                    onDismissRequest = onDismissRequest,
                )
            }
            MangaViewModel.Dialog.SettingsSheet -> ChapterSettingsDialog(
                onDismissRequest = onDismissRequest,
                manga = successState.manga,
                chapterScope = successState.chapterScope,
                personalLists = successState.personalLists,
                onChapterScopeChanged = viewModel::setChapterScope,
                onDownloadFilterChanged = viewModel::setDownloadedFilter,
                onUnreadFilterChanged = viewModel::setUnreadFilter,
                onBookmarkedFilterChanged = viewModel::setBookmarkedFilter,
                onSortModeChanged = viewModel::setSorting,
                onDisplayModeChanged = viewModel::setDisplayMode,
                onSetAsDefault = viewModel::setCurrentSettingsAsDefault,
                onResetToDefault = viewModel::resetToDefaultSettings,
                scanlatorFilterActive = successState.scanlatorFilterActive,
                onScanlatorFilterClicked = { showScanlatorsDialog = true },
            )
            MangaViewModel.Dialog.TrackSheet -> {
                NavigatorAdaptiveSheet(
                    screen = TrackInfoDialogHomeScreen(
                        mangaId = successState.manga.id,
                        mangaTitle = successState.manga.title,
                        sourceId = successState.source.id,
                    ),
                    enableSwipeDismiss = { it.lastItem is TrackInfoDialogHomeScreen },
                    onDismissRequest = onDismissRequest,
                )
            }
            MangaViewModel.Dialog.FullCover -> {
                val sm = viewModel<MangaCoverViewModel>(
                    factory = MangaCoverViewModel.Factory,
                    extras = CreationExtras {
                        set(MangaCoverViewModel.MANGA_ID_KEY, successState.manga.id)
                        set(MangaCoverViewModel.INITIAL_MANGA_KEY, successState.manga)
                    },
                )
                val manga by sm.state.collectAsStateWithLifecycle()
                if (manga != null) {
                    val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
                        if (it == null) return@rememberLauncherForActivityResult
                        sm.editCover(context, it)
                    }
                    MangaCoverDialog(
                        manga = manga!!,
                        snackbarHostState = sm.snackbarHostState,
                        isCustomCover = remember(manga) { manga!!.hasCustomCover() },
                        onShareClick = { sm.shareCover(context) },
                        onSaveClick = { sm.saveCover(context) },
                        onEditClick = {
                            when (it) {
                                EditCoverAction.EDIT -> getContent.launch("image/*")
                                EditCoverAction.DELETE -> sm.deleteCustomCover(context)
                            }
                        },
                        onDismissRequest = onDismissRequest,
                    )
                } else {
                    LoadingScreen(Modifier.systemBarsPadding())
                }
            }
            is MangaViewModel.Dialog.SetFetchInterval -> {
                SetIntervalDialog(
                    interval = dialog.manga.fetchInterval,
                    nextUpdate = dialog.manga.expectedNextUpdate,
                    onDismissRequest = onDismissRequest,
                    onValueChanged = { interval: Int -> viewModel.setFetchInterval(dialog.manga, interval) }
                        .takeIf { viewModel.isUpdateIntervalEnabled },
                )
            }
        }

        if (showScanlatorsDialog) {
            ScanlatorFilterDialog(
                availableScanlators = successState.availableScanlators,
                excludedScanlators = successState.excludedScanlators,
                onDismissRequest = { showScanlatorsDialog = false },
                onConfirm = viewModel::setExcludedScanlators,
            )
        }
    }

    /**
     * Pushes the next random pick onto the backstack, dropping the oldest detail page once the
     * history is full.
     *
     * Voyager can only pop from the top, so trimming the bottom means rewriting the stack in one
     * go. That rewrite is still a single navigation event: the transition plays and the dropped
     * page is disposed exactly as it would be after a pop.
     */
    private fun pushDetail(navigator: Navigator, screen: MangaScreen) {
        val items = navigator.items
        val oldest = items.indexOfFirst { it is MangaScreen }
        val detailCount = items.count { it is MangaScreen }
        if (oldest >= 0 && detailCount >= MAX_DETAIL_HISTORY) {
            navigator.replaceAll(items.toMutableList().apply { removeAt(oldest) } + screen)
        } else {
            navigator.push(screen)
        }
    }

    private fun continueReading(context: Context, unreadChapter: Chapter?) {
        if (unreadChapter != null) openChapter(context, unreadChapter)
    }

    private fun openChapter(context: Context, chapter: Chapter) {
        // The details screen is the reader's parent here, so back belongs to it rather than to
        // whatever is under this screen.
        context.startActivity(
            ReaderActivity.newIntent(context, chapter.mangaId, chapter.id, returnToManga = true),
        )
    }

    private fun getMangaUrl(manga_: Manga?, source_: Source?): String? {
        val manga = manga_ ?: return null
        val source = source_ as? HttpSource ?: return null

        return try {
            source.getMangaUrl(manga.toSManga())
        } catch (e: Exception) {
            null
        }
    }

    private fun openMangaInWebView(navigator: Navigator, manga_: Manga?, source_: Source?) {
        getMangaUrl(manga_, source_)?.let { url ->
            navigator.push(
                WebViewScreen(
                    url = url,
                    initialTitle = manga_?.title,
                    sourceId = source_?.id,
                ),
            )
        }
    }

    private fun shareManga(context: Context, manga_: Manga?, source_: Source?) {
        try {
            getMangaUrl(manga_, source_)?.let { url ->
                val intent = url.toUri().toShareIntent(context, type = "text/plain")
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            context.toast(e.message)
        }
    }

    private suspend fun performLocalSearch(navigator: Navigator, query: String) {
        val previousScreen = navigator.items.getOrNull(navigator.size - 2)
        if (previousScreen is BrowseSourceScreen && previousScreen.sourceId == LocalSource.ID) {
            navigator.pop()
            previousScreen.search(query)
        } else {
            navigator.push(BrowseSourceScreen(LocalSource.ID, query))
        }
    }

    /**
     * Perform a search using the provided query.
     *
     * @param query the search query to the parent controller
     */
    private suspend fun performSearch(navigator: Navigator, query: String, global: Boolean) {
        if (global) {
            navigator.push(GlobalSearchScreen(query))
            return
        }

        if (navigator.size < 2) {
            return
        }

        when (val previousController = navigator.items[navigator.size - 2]) {
            is HomeScreen -> {
                navigator.pop()
                previousController.search(query)
            }
            is BrowseSourceScreen -> {
                navigator.pop()
                previousController.search(query)
            }
        }
    }

    /**
     * Performs a genre search using the provided genre name.
     *
     * @param genreName the search genre to the parent controller
     */
    private suspend fun performGenreSearch(navigator: Navigator, genreName: String, source: Source) {
        if (navigator.size < 2) {
            return
        }

        val previousController = navigator.items[navigator.size - 2]
        if (previousController is BrowseSourceScreen && source is HttpSource) {
            navigator.pop()
            previousController.searchGenre(genreName)
        } else {
            performSearch(navigator, genreName, global = false)
        }
    }

    /**
     * Copy Manga URL to Clipboard
     */
    private fun copyMangaUrl(context: Context, manga_: Manga?, source_: Source?) {
        val manga = manga_ ?: return
        val source = source_ as? HttpSource ?: return
        val url = source.getMangaUrl(manga.toSManga())
        context.copyToClipboard(url, url)
    }
}
