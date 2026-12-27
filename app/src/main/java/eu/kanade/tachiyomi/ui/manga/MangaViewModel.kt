package eu.kanade.tachiyomi.ui.manga

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.util.fastAny
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.core.preference.asState
import eu.kanade.core.util.addOrRemove
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.chaptersFiltered
import eu.kanade.domain.manga.model.downloadedFilter
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.data.backup.create.PreClearBackup
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.local.LocalChapterRefreshResult
import eu.kanade.tachiyomi.data.local.LocalEntryDeletionService
import eu.kanade.tachiyomi.data.local.LocalFolderOrganizationService
import eu.kanade.tachiyomi.data.local.LocalLibraryChapterRefreshService
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.LocalRandomScope
import eu.kanade.tachiyomi.data.manga.MangaCoverUpdate
import eu.kanade.tachiyomi.data.manga.MangaCoverUpdateStore
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListItem
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.data.manga.RandomSelectionCooldown
import eu.kanade.tachiyomi.data.mienna.MiennaLanApiClient
import eu.kanade.tachiyomi.data.mienna.MiennaLocalSaveState
import eu.kanade.tachiyomi.data.mienna.MiennaRandomPickRequestDto
import eu.kanade.tachiyomi.data.mienna.MiennaRemoteStateReconciler
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.data.mienna.MiennaToLocalDownloadService
import eu.kanade.tachiyomi.data.mienna.toUiPersonalList
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.undo.UndoPillService
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import eu.kanade.tachiyomi.source.mienna.isLocalLike
import eu.kanade.tachiyomi.source.mienna.isMienna
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.browse.source.browse.LocalReadingFilter
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.chapter.getFirstChapter
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.showSnackbarReplacing
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.pausedWhileUnsubscribed
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.mergeVisibleChapterOrder
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.manga.model.isTranslatedChapterDisplayMode
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.seconds

class MangaViewModel(
    private val context: Context,
    private val mangaId: Long,
    val randomCandidates: List<Long> = emptyList(),
    chapterScope: ChapterScope = ChapterScope.ALL,
    private val isFromSource: Boolean,
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
    trackPreferences: TrackPreferences = Injekt.get(),
    readerPreferences: ReaderPreferences = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val trackChapter: TrackChapter = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val getMangaAndChapters: GetMangaWithChapters = Injekt.get(),
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga = Injekt.get(),
    private val getAvailableScanlators: GetAvailableScanlators = Injekt.get(),
    private val getExcludedScanlators: GetExcludedScanlators = Injekt.get(),
    private val setExcludedScanlators: SetExcludedScanlators = Injekt.get(),
    private val setMangaChapterFlags: SetMangaChapterFlags = Injekt.get(),
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags = Injekt.get(),
    private val setReadStatus: SetReadStatus = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val getHistory: GetHistory = Injekt.get(),
    private val removeHistory: RemoveHistory = Injekt.get(),
    private val addTracks: AddTracks = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val personalListStore: PersonalListStore = Injekt.get(),
    private val goodDoujinStore: GoodDoujinStore = Injekt.get(),
    private val localFolderStore: LocalFolderStore? = runCatching { Injekt.get<LocalFolderStore>() }.getOrNull(),
    private val undoPill: UndoPillService = Injekt.get(),
    private val randomSelectionCooldown: RandomSelectionCooldown = Injekt.get(),
    private val localRandomScope: LocalRandomScope = Injekt.get(),
    private val filterChaptersForDownload: FilterChaptersForDownload = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    private val localLibraryChapterRefreshService: LocalLibraryChapterRefreshService? = runCatching {
        Injekt.get<LocalLibraryChapterRefreshService>()
    }.getOrNull(),
    private val deletionService: LocalEntryDeletionService = Injekt.get(),
    private val miennaLanApiClient: MiennaLanApiClient? = runCatching {
        Injekt.get<MiennaLanApiClient>()
    }.getOrNull(),
    private val miennaRemoteStateReconciler: MiennaRemoteStateReconciler? = runCatching {
        Injekt.get<MiennaRemoteStateReconciler>()
    }.getOrNull(),
    private val miennaToLocalDownloadService: MiennaToLocalDownloadService? = runCatching {
        Injekt.get<MiennaToLocalDownloadService>()
    }.getOrNull(),
    private val networkToLocalManga: NetworkToLocalManga? = runCatching {
        Injekt.get<NetworkToLocalManga>()
    }.getOrNull(),
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
) : StateViewModel<MangaViewModel.State>(State.Loading) {

    /** Emitted when the row behind [mangaId] is already gone, so the screen can go back. */
    private val _mangaMissing = MutableSharedFlow<Unit>(replay = 1)
    val mangaMissing: Flow<Unit> = _mangaMissing.asSharedFlow()

    companion object {
        val MANGA_ID_KEY = CreationExtras.Key<Long>()

        val IS_FROM_SOURCE_KEY = CreationExtras.Key<Boolean>()

        val RANDOM_CANDIDATES_KEY = CreationExtras.Key<List<Long>>()

        val CHAPTER_SCOPE_KEY = CreationExtras.Key<ChapterScope>()

        val Factory = viewModelFactory {
            initializer {
                MangaViewModel(
                    context = Injekt.get<Application>(),
                    mangaId = get(MANGA_ID_KEY)!!,
                    isFromSource = get(IS_FROM_SOURCE_KEY)!!,
                    randomCandidates = get(RANDOM_CANDIDATES_KEY) ?: emptyList(),
                    chapterScope = get(CHAPTER_SCOPE_KEY) ?: ChapterScope.ALL,
                )
            }
        }
    }

    private val subscriberGate = SubscriberGate()

    private val successState: State.Success?
        get() = state.value as? State.Success

    /**
     * Reads the row this screen is built on. A row that is gone is reported through
     * [mangaMissing] so the screen leaves instead of waiting for data that cannot arrive;
     * the manga flow itself never completes for a missing row.
     */
    private suspend fun awaitMangaOrReportMissing(id: Long): Manga? {
        val manga = getMangaAndChapters.awaitMangaOrNull(id)
        if (manga == null) _mangaMissing.tryEmit(Unit)
        return manga
    }

    val manga: Manga?
        get() = successState?.manga

    val source: Source?
        get() = successState?.source

    private val isFavorited: Boolean
        get() = manga?.favorite ?: false

    private val allChapters: List<ChapterList.Item>?
        get() = successState?.chapters

    private val filteredChapters: List<ChapterList.Item>?
        get() = successState?.processedChapters

    /**
     * Which part of this work the screen shows.
     *
     * The value the route arrived with only seeds this: the reader can change it from the filter
     * sheet, and the change has to reach the screens a random hop opens next rather than being
     * frozen at whatever the visit started as.
     */
    private val chapterScopeInternal = MutableStateFlow(chapterScope)

    private val chapterReorderMutex = Mutex()
    val chapterSwipeStartAction = libraryPreferences.swipeToEndAction.get()
    val chapterSwipeEndAction = libraryPreferences.swipeToStartAction.get()
    var autoTrackState = trackPreferences.autoUpdateTrackOnMarkRead.get()

    private val skipFiltered by readerPreferences.skipFiltered.asState(viewModelScope)

    val isUpdateIntervalEnabled =
        LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in libraryPreferences.autoUpdateMangaRestrictions.get()

    private val selectedPositions: Array<Int> = arrayOf(-1, -1) // first and last selected index in list
    private val selectedChapterIds: HashSet<Long> = HashSet()

    /**
     * Helper function to update the UI state only if it's currently in success state
     */
    private inline fun updateSuccessState(func: (State.Success) -> State.Success) {
        mutableState.update {
            when (it) {
                State.Loading -> it
                is State.Success -> func(it)
            }
        }
    }

    init {
        viewModelScope.launch {
            subscriberGate.observeSubscriptions(mutableState.subscriptionCount, 5.seconds)
        }
        // A local delete runs on the service's own scope, so the receipt - not this ViewModel's
        // coroutine - is what says the row is gone. Watching it keeps the back navigation working
        // even when the run outlives the page that started it.
        viewModelScope.launchIO {
            deletionService.lastReport.filterNotNull().collect { report ->
                val current = state.value as? State.Success ?: return@collect
                if (current.manga.id in report.deletedMangaIds) {
                    _mangaMissing.tryEmit(Unit)
                }
            }
        }

        // Both marks describe this screen: they badge the chapter rows, and the display scope the
        // reader arrived with narrows the list to one of them. Read together so a scope switch and
        // the marks it reads can never be a frame apart.
        viewModelScope.launch(Dispatchers.IO + subscriberGate) {
            combine(
                personalListStore.lists,
                personalListStore.items,
                goodDoujinStore.marks,
            ) { lists, items, doujins ->
                Triple(lists, items, doujins)
            }
                .pausedWhileUnsubscribed()
                .map { (lists, items, doujins) ->
                    val resolved = resolvePersonalListsForManga(mangaId, lists, items)
                    resolved to doujins.chapterIdsOf(mangaId)
                }
                .distinctUntilChanged()
                .collectLatest { (resolved, goodDoujinChapterIds) ->
                    updateSuccessState {
                        if (it.manga.isMienna()) {
                            it
                        } else {
                            it.copy(
                                personalLists = resolved.allLists,
                                mangaPersonalListBadges = resolved.mangaBadges,
                                chapterPersonalLists = resolved.chapterLists,
                                goodDoujinChapterIds = goodDoujinChapterIds,
                            )
                        }
                    }
                }
        }

        val folderStore = localFolderStore
        if (folderStore != null) {
            viewModelScope.launch(Dispatchers.IO + subscriberGate) {
                folderStore.folders
                    .pausedWhileUnsubscribed()
                    .map { all -> all.filter { it.mangaId == mangaId } }
                    .distinctUntilChanged()
                    .collectLatest { folders ->
                        updateSuccessState {
                            if (it.manga.isMienna()) it else it.copy(localFolders = folders)
                        }
                    }
            }
        }

        viewModelScope.launch(Dispatchers.IO + subscriberGate) {
            combine(
                getMangaAndChapters.subscribe(mangaId, applyScanlatorFilter = true).distinctUntilChanged(),
                downloadCache.changes,
                downloadManager.queueState,
            ) { mangaAndChapters, _, _ -> mangaAndChapters }
                .pausedWhileUnsubscribed()
                .catch { error ->
                    if (error is CancellationException) throw error
                    if (getMangaAndChapters.awaitMangaOrNull(mangaId) != null) throw error
                    _mangaMissing.emit(Unit)
                }
                .collectLatest { (manga, chapters) ->
                    if (manga.isLocal() && localFolderStore != null) {
                        runCatching {
                            localFolderStore.ensureFoldersForChapters(
                                mangaId = manga.id,
                                mangaUrl = manga.url,
                                chapterUrls = chapters.map(Chapter::url),
                            )
                        }
                    }
                    updateSuccessState {
                        it.copy(
                            manga = manga,
                            chapters = chapters.toChapterListItems(manga),
                        )
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO + subscriberGate) {
            getExcludedScanlators.subscribe(mangaId)
                .distinctUntilChanged()
                .collectLatest { excludedScanlators ->
                    updateSuccessState {
                        it.copy(excludedScanlators = excludedScanlators)
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO + subscriberGate) {
            getAvailableScanlators.subscribe(mangaId)
                .distinctUntilChanged()
                .collectLatest { availableScanlators ->
                    updateSuccessState {
                        it.copy(availableScanlators = availableScanlators)
                    }
                }
        }

        observeDownloads()
        observeMiennaLocalSaves()

        viewModelScope.launchIO {
            // A local cleanup can drop the row between opening this entry and reading it here.
            val initialManga = getMangaAndChapters.awaitMangaOrNull(mangaId)
            if (initialManga == null) {
                _mangaMissing.tryEmit(Unit)
                return@launchIO
            }
            var manga = initialManga
            val isLocalManga = manga.isLocal()
            val isMiennaManga = manga.isMienna()
            val needRefreshInfo = (!manga.initialized && !isLocalManga) || isMiennaManga

            val flagsChanged = if (!manga.favorite && !manga.initialized && manga.chapterFlags == 0L) {
                // A newly-created browse entry has no saved chapter settings yet. Existing
                // entries keep their own flags, including a manual order chosen before favoriting.
                setMangaDefaultChapterFlags.awaitIfChanged(manga)
            } else if (!manga.initialized && !manga.isLocal() && manga.sorting == Manga.CHAPTER_SORTING_SOURCE) {
                // Migrate untouched cloud manga to the cloud default once, on first open only,
                // so a user who later chooses "sort by source" isn't silently reset on every visit.
                setMangaChapterFlags.awaitSetSortingAndDirection(
                    manga,
                    libraryPreferences.sortCloudChapterBySourceOrNumber.get(),
                    libraryPreferences.sortCloudChapterByAscendingOrDescending.get(),
                )
            } else {
                false
            }

            if (flagsChanged) {
                manga = awaitMangaOrReportMissing(mangaId) ?: return@launchIO
            }

            // The translated-title shell is a local-library display preference, not per-manga
            // content. Keep every local detail page on the same mode without eagerly rewriting
            // the whole library when the user changes it.
            if (isLocalManga && setMangaDefaultChapterFlags.awaitDisplayModeIfChanged(manga)) {
                manga = awaitMangaOrReportMissing(mangaId) ?: return@launchIO
            }

            val chapters = getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = true)
                .toChapterListItems(manga)
            // Cloud manga retain their existing first-load behavior. Local manga use a cheap
            // filename-only check below and run a full sync only when that folder actually changed.
            // Mienna PC manga always reconcile live progress, covers, folders & marks from PC.
            val needRefreshChapter = (chapters.isEmpty() && !isLocalManga) || isMiennaManga

            val initialLists = resolvePersonalListsForManga(
                mangaId = mangaId,
                lists = personalListStore.lists.value,
                items = personalListStore.items.value,
            )
            // Show what we have earlier
            mutableState.update {
                State.Success(
                    manga = manga,
                    source = Injekt.get<SourceManager>().getOrStub(manga.source),
                    isFromSource = isFromSource,
                    chapters = chapters,
                    chapterScope = chapterScopeInternal.value,
                    personalLists = initialLists.allLists,
                    mangaPersonalListBadges = initialLists.mangaBadges,
                    chapterPersonalLists = initialLists.chapterLists,
                    goodDoujinChapterIds = goodDoujinStore.marks.value.chapterIdsOf(mangaId),
                    localFolders = localFolderStore?.folders?.value?.filter { it.mangaId == mangaId }.orEmpty(),
                    availableScanlators = getAvailableScanlators.await(mangaId),
                    excludedScanlators = getExcludedScanlators.await(mangaId),
                    isRefreshingData = needRefreshInfo || needRefreshChapter,
                    dialog = null,
                )
            }

            // Start observe tracking since it only needs mangaId
            observeTrackers()

            if (isLocalManga && viewModelScope.isActive) {
                val localSource = Injekt.get<SourceManager>().getOrStub(manga.source) as? LocalSource
                val allChapterUrls = getMangaAndChapters
                    .awaitChapters(mangaId, applyScanlatorFilter = false)
                    .map(Chapter::url)
                val localChapterFilesChanged = localSource?.hasChapterFileChanges(
                    mangaUrl = manga.url,
                    existingChapterUrls = allChapterUrls,
                ) == true
                if (localChapterFilesChanged) {
                    fetchAllFromSource(
                        manualFetch = false,
                        fetchDetails = false,
                        fetchChapters = true,
                    )
                }
            } else if ((needRefreshInfo || needRefreshChapter) && viewModelScope.isActive) {
                fetchAllFromSource(
                    manualFetch = false,
                    fetchDetails = needRefreshInfo,
                    fetchChapters = needRefreshChapter,
                )
            }

            // Initial loading finished
            updateSuccessState { it.copy(isRefreshingData = false) }
        }
    }

    fun fetchAllFromSource(manualFetch: Boolean = true) {
        viewModelScope.launch {
            updateSuccessState { it.copy(isRefreshingData = true) }
            try {
                fetchAllFromSource(
                    manualFetch = manualFetch,
                    fetchDetails = true,
                    fetchChapters = true,
                )
            } finally {
                updateSuccessState { it.copy(isRefreshingData = false) }
            }
        }
    }

    private suspend fun fetchAllFromSource(
        manualFetch: Boolean,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ) {
        val state = successState ?: return
        try {
            if (state.manga.isMienna()) {
                val reconciler = miennaRemoteStateReconciler ?: return
                val reconciled = withIOContext {
                    reconciler.reconcileWorkDetail(state.manga)
                }
                val remoteLists = withIOContext {
                    runCatching { miennaLanApiClient?.fetchPersonalLists().orEmpty() }
                        .getOrDefault(emptyList())
                        .map { it.toUiPersonalList() }
                }
                if (reconciled != null) {
                    val freshManga = getMangaAndChapters.awaitMangaOrNull(mangaId) ?: state.manga
                    val freshChapters = getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = true)
                    miennaToLocalDownloadService?.scanPresentInLocal(freshManga, freshChapters)
                    updateSuccessState { cur ->
                        cur.copy(
                            manga = freshManga,
                            chapters = freshChapters.toChapterListItems(freshManga),
                            localFolders = reconciled.remoteFolders,
                            goodDoujinChapterIds = reconciled.goodDoujinChapterIds,
                            personalLists = remoteLists,
                            mangaPersonalListBadges = reconciled.workPersonalLists.map { it to "" },
                            chapterPersonalLists = reconciled.chapterPersonalLists,
                        )
                    }
                }
                return
            }
            withUIContext {
                val update = updateMangaFromRemote(
                    source = state.source,
                    manga = state.manga,
                    fetchDetails = fetchDetails,
                    fetchChapters = fetchChapters,
                    manualFetch = manualFetch,
                )
                    .getOrThrow()

                if (manualFetch && fetchChapters && state.source is LocalSource && update.hasUnremovedLocalChapters) {
                    val refreshService = localLibraryChapterRefreshService
                    if (refreshService != null) {
                        val forcedUrls = setOf(state.manga.url)
                        val incrementalResult = refreshService.refresh(
                            local = state.source,
                            quiet = true,
                            forceObserveMangaUrls = forcedUrls,
                        )
                        val result = if (incrementalResult == LocalChapterRefreshResult.PARTIAL) {
                            refreshService.refresh(
                                local = state.source,
                                quiet = false,
                                forceObserveMangaUrls = forcedUrls,
                            )
                        } else {
                            incrementalResult
                        }
                        val refreshNotice = when (result) {
                            LocalChapterRefreshResult.STORAGE_UNAVAILABLE ->
                                MR.strings.local_source_refresh_unavailable
                            LocalChapterRefreshResult.PARTIAL,
                            LocalChapterRefreshResult.BUSY,
                            -> MR.strings.local_source_refresh_partial
                            LocalChapterRefreshResult.UPDATED,
                            LocalChapterRefreshResult.NO_CHANGES,
                            -> null
                        }
                        if (refreshNotice != null) {
                            viewModelScope.launch {
                                snackbarHostState.showSnackbarReplacing(
                                    message = context.stringResource(refreshNotice),
                                )
                            }
                        }
                    }
                }

                if (manualFetch) {
                    downloadNewChapters(update.newChapters)
                }
            }
        } catch (_: CancellationException) {
            // ignore
        } catch (e: Exception) {
            val message = if (e is NoChaptersException) {
                context.stringResource(MR.strings.no_chapters_error)
            } else {
                logcat(LogPriority.ERROR, e)
                with(context) { e.formattedMessage }
            }

            viewModelScope.launch {
                snackbarHostState.showSnackbarReplacing(message = message)
            }
        }
    }

    // Manga info - start

    fun toggleFavorite() {
        toggleFavorite(
            onRemoved = { restore ->
                val undone = undoPill.show(context.stringResource(MR.strings.undo_removed_from_library, 1), restore)
                    .await()
                // Back on the shelf: there is nothing to ask about its downloads.
                if (!undone && hasDownloads()) {
                    val result = snackbarHostState.showSnackbarReplacing(
                        message = context.stringResource(MR.strings.delete_downloads_for_manga),
                        actionLabel = context.stringResource(MR.strings.action_delete),
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        deleteDownloads()
                    }
                }
            },
        )
    }

    /**
     * Update favorite status of manga, (removes / adds) manga (to / from) library.
     *
     * @param onRemoved called after the work left the shelf, with the action that puts it back.
     */
    fun toggleFavorite(
        onRemoved: suspend (restore: suspend () -> Unit) -> Unit,
        checkDuplicate: Boolean = true,
    ) {
        val state = successState ?: return
        viewModelScope.launchIO {
            val manga = state.manga

            if (isFavorited) {
                // Remove from library
                // Captured before the removal: the undo puts the work back on the shelves it was
                // filed under and on the day it was added, not on today.
                val dateAdded = manga.dateAdded
                val categoryIds = getMangaCategoryIds(manga)
                if (updateManga.awaitUpdateFavorite(manga.id, false)) {
                    // Remove covers and update last modified in db
                    if (manga.removeCovers() != manga) {
                        updateManga.awaitUpdateCoverLastModified(manga.id)
                    }
                    // Shelf membership belongs to being in the library: rows left behind would
                    // resurface as pre-checked shelves when the manga is added again.
                    setMangaCategories.await(manga.id, emptyList())
                    val restore: suspend () -> Unit = {
                        // One write instead of awaitUpdateFavorite plus a fix-up: that helper dates
                        // the work as of now, which would move it to the top of the date-added
                        // sort and lose the day it was actually added. The local source keeps its
                        // own import date, so it is left untouched.
                        updateManga.await(
                            MangaUpdate(
                                id = manga.id,
                                favorite = true,
                                dateAdded = dateAdded.takeIf { !manga.isLocal() },
                            ),
                        )
                        setMangaCategories.await(manga.id, categoryIds)
                    }
                    withUIContext { onRemoved(restore) }
                }
            } else {
                // Add to library
                // First, check if duplicate exists if callback is provided
                if (checkDuplicate) {
                    val duplicates = getDuplicateLibraryManga(manga)

                    if (duplicates.isNotEmpty()) {
                        updateSuccessState { it.copy(dialog = Dialog.DuplicateManga(manga, duplicates)) }
                        return@launchIO
                    }
                }

                // Now check if user previously set categories, when available
                val categories = getCategories()
                val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
                val defaultCategory = categories.find { it.id == defaultCategoryId }
                when {
                    // Default category set
                    defaultCategory != null -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launchIO
                        moveMangaToCategory(defaultCategory)
                    }

                    // Automatic 'Default' or no categories
                    defaultCategoryId == 0L || categories.isEmpty() -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launchIO
                        moveMangaToCategory(null)
                    }

                    // Choose a category
                    else -> showChangeCategoryDialog()
                }

                // Finally match with enhanced tracking when available
                addTracks.bindEnhancedTrackers(manga, state.source)
            }
        }
    }

    fun showChangeCategoryDialog() {
        val manga = successState?.manga ?: return
        viewModelScope.launch {
            val categories = getCategories()
            val selection = getMangaCategoryIds(manga)
            updateSuccessState { successState ->
                successState.copy(
                    dialog = Dialog.ChangeCategory(
                        manga = manga,
                        initialSelection = categories.mapAsCheckboxState { it.id in selection },
                    ),
                )
            }
        }
    }

    fun showSetFetchIntervalDialog() {
        val manga = successState?.manga ?: return
        updateSuccessState {
            it.copy(dialog = Dialog.SetFetchInterval(manga))
        }
    }

    fun setFetchInterval(manga: Manga, interval: Int) {
        viewModelScope.launchIO {
            if (
                updateManga.awaitUpdateFetchInterval(
                    // Custom intervals are negative
                    manga.copy(fetchInterval = -interval),
                )
            ) {
                val updatedManga = awaitMangaOrReportMissing(manga.id) ?: return@launchIO
                updateSuccessState { it.copy(manga = updatedManga) }
            }
        }
    }

    /**
     * Returns true if the manga has any downloads.
     */
    private fun hasDownloads(): Boolean {
        val manga = successState?.manga ?: return false
        return downloadManager.getDownloadCount(manga) > 0
    }

    /**
     * Deletes all the downloads for the manga.
     */
    private fun deleteDownloads() {
        val state = successState ?: return
        downloadManager.deleteManga(state.manga, state.source)
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await().filterNot { it.isSystemCategory }
    }

    /**
     * Gets the category id's the manga is in, if the manga is not in a category, returns the default id.
     *
     * @param manga the manga to get categories from.
     * @return Array of category ids the manga is in, if none returns default id
     */
    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(categories)
        if (manga.favorite) return

        viewModelScope.launchIO {
            updateManga.awaitUpdateFavorite(manga.id, true)
        }
    }

    /**
     * Move the given manga to categories.
     *
     * @param categories the selected categories.
     */
    private fun moveMangaToCategories(categories: List<Category>) {
        val categoryIds = categories.map { it.id }
        moveMangaToCategory(categoryIds)
    }

    private fun moveMangaToCategory(categoryIds: List<Long>) {
        viewModelScope.launchIO {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    /**
     * Move the given manga to the category.
     *
     * @param category the selected category, or null for default category.
     */
    private fun moveMangaToCategory(category: Category?) {
        moveMangaToCategories(listOfNotNull(category))
    }

    // Manga info - end

    // Chapters list - start

    private fun observeDownloads() {
        viewModelScope.launchIO {
            downloadManager.statusFlow()
                .filter { subscriberGate.isOpen }
                .filter { it.manga.id == successState?.manga?.id }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateDownloadState(it)
                    }
                }
        }

        viewModelScope.launchIO {
            downloadManager.progressFlow()
                .filter { subscriberGate.isOpen }
                .filter { it.manga.id == successState?.manga?.id }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .collect {
                    withUIContext {
                        updateDownloadState(it)
                    }
                }
        }
    }

    private fun updateDownloadState(download: Download) {
        updateSuccessState { successState ->
            val modifiedIndex = successState.chapters.indexOfFirst { it.id == download.chapter.id }
            if (modifiedIndex < 0) return@updateSuccessState successState

            val newChapters = successState.chapters.toMutableList().apply {
                val item = removeAt(modifiedIndex)
                    .copy(downloadState = download.status, downloadProgress = download.progress)
                add(modifiedIndex, item)
            }
            successState.copy(chapters = newChapters)
        }
    }

    private fun observeMiennaLocalSaves() {
        val dlService = miennaToLocalDownloadService ?: return
        viewModelScope.launchIO {
            dlService.chapterStates
                .filter { subscriberGate.isOpen }
                .collect { stateMap ->
                    val current = successState ?: return@collect
                    if (!current.manga.isMienna()) return@collect
                    updateSuccessState { s ->
                        val updated = s.chapters.map { item ->
                            val saveState = stateMap[item.id] ?: return@map item
                            val (dlState, dlProgress) = saveState.toDownloadUiState()
                            if (item.downloadState == dlState && item.downloadProgress == dlProgress) {
                                item
                            } else {
                                item.copy(downloadState = dlState, downloadProgress = dlProgress)
                            }
                        }
                        s.copy(chapters = updated)
                    }
                }
        }
        viewModelScope.launchIO {
            dlService.events
                .filter { subscriberGate.isOpen }
                .collect { event ->
                    val current = successState ?: return@collect
                    if (!current.manga.isMienna()) return@collect
                    val msg = when {
                        event.failedCount > 0 ->
                            "保存到本地藏库失败：${event.lastError ?: "请检查网络或存储权限"}"
                        event.savedCount > 0 ->
                            "已保存到本地藏库（可在「藏库」离线阅读）"
                        event.skippedAlreadyLocal > 0 ->
                            "本地藏库已有该篇目，已跳过"
                        else -> null
                    }
                    if (msg != null) {
                        snackbarHostState.showSnackbarReplacing(msg)
                    }
                }
        }
    }

    private fun MiennaLocalSaveState.toDownloadUiState(): Pair<Download.State, Int> = when (this) {
        MiennaLocalSaveState.NotSaved -> Download.State.NOT_DOWNLOADED to 0
        MiennaLocalSaveState.Queued -> Download.State.QUEUE to 0
        is MiennaLocalSaveState.Downloading -> Download.State.DOWNLOADING to progress
        MiennaLocalSaveState.SavedInLocal -> Download.State.DOWNLOADED to 100
        is MiennaLocalSaveState.Error -> Download.State.ERROR to 0
    }

    private fun List<Chapter>.toChapterListItems(manga: Manga): List<ChapterList.Item> {
        val isLocal = manga.isLocal()
        val isMienna = manga.isMienna()
        val miennaStates = if (isMienna) {
            miennaToLocalDownloadService?.chapterStates?.value.orEmpty()
        } else {
            emptyMap()
        }
        return map { chapter ->
            if (isMienna) {
                val saveState = miennaStates[chapter.id] ?: MiennaLocalSaveState.NotSaved
                val (dlState, dlProgress) = saveState.toDownloadUiState()
                return@map ChapterList.Item(
                    chapter = chapter,
                    downloadState = dlState,
                    downloadProgress = dlProgress,
                    selected = chapter.id in selectedChapterIds,
                )
            }
            val activeDownload = if (isLocal) {
                null
            } else {
                downloadManager.getQueuedDownloadOrNull(chapter.id)
            }
            val downloaded = if (isLocal) {
                true
            } else {
                downloadManager.isChapterDownloaded(
                    chapter.name,
                    chapter.scanlator,
                    chapter.url,
                    manga.title,
                    manga.source,
                )
            }
            val downloadState = when {
                activeDownload != null -> activeDownload.status
                downloaded -> Download.State.DOWNLOADED
                else -> Download.State.NOT_DOWNLOADED
            }

            ChapterList.Item(
                chapter = chapter,
                downloadState = downloadState,
                downloadProgress = activeDownload?.progress ?: 0,
                selected = chapter.id in selectedChapterIds,
            )
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    fun chapterSwipe(chapterItem: ChapterList.Item, swipeAction: LibraryPreferences.ChapterSwipeAction) {
        viewModelScope.launch {
            executeChapterSwipeAction(chapterItem, swipeAction)
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    private fun executeChapterSwipeAction(
        chapterItem: ChapterList.Item,
        swipeAction: LibraryPreferences.ChapterSwipeAction,
    ) {
        val chapter = chapterItem.chapter
        when (swipeAction) {
            // A swipe acts on the row under the finger, not on the selection, so it leaves the
            // selection and its bottom bar alone. Only the bar's own buttons dismiss it.
            LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
                // The undo pill reports this change itself, with the count and an undo. A second
                // message here would be drawn by the screen's own snackbar host at the same time,
                // so the reader would see two pills for one action.
                markChaptersRead(listOf(chapter), !chapter.read, clearSelection = false)
            }
            LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> {
                bookmarkChapters(listOf(chapter), !chapter.bookmark, clearSelection = false)
            }
            LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin -> toggleGoodDoujin(chapter)
            LibraryPreferences.ChapterSwipeAction.Download -> {
                val downloadAction: ChapterDownloadAction = when (chapterItem.downloadState) {
                    Download.State.ERROR,
                    Download.State.NOT_DOWNLOADED,
                    -> ChapterDownloadAction.START_NOW
                    Download.State.QUEUE,
                    Download.State.DOWNLOADING,
                    -> ChapterDownloadAction.CANCEL
                    Download.State.DOWNLOADED -> ChapterDownloadAction.DELETE
                }
                runChapterDownloadActions(
                    items = listOf(chapterItem),
                    action = downloadAction,
                )
            }
            LibraryPreferences.ChapterSwipeAction.Disabled -> throw IllegalStateException()
        }
    }

    /**
     * Swipe action: add or remove the chapter from the good doujin list.
     */
    private fun toggleGoodDoujin(chapter: Chapter) {
        val state = successState ?: return
        val manga = state.manga
        if (!manga.isLocalLike()) return
        if (manga.isMienna()) {
            val remoteChapterId = MiennaSyncMapper.extractMiennaChapterId(chapter.url) ?: return
            val currentlyMarked = chapter.id in state.goodDoujinChapterIds
            val nextMarked = !currentlyMarked
            updateSuccessState { cur ->
                val nextSet = if (nextMarked) {
                    cur.goodDoujinChapterIds + chapter.id
                } else {
                    cur.goodDoujinChapterIds - chapter.id
                }
                cur.copy(goodDoujinChapterIds = nextSet)
            }
            viewModelScope.launchIO {
                runCatching { miennaLanApiClient?.setChapterGoodDoujin(remoteChapterId, nextMarked) }
                undoPill.show(
                    context.stringResource(
                        if (nextMarked) MR.strings.good_doujin_added else MR.strings.good_doujin_removed,
                    ),
                ) {
                    updateSuccessState { cur ->
                        val reverted = if (currentlyMarked) {
                            cur.goodDoujinChapterIds + chapter.id
                        } else {
                            cur.goodDoujinChapterIds - chapter.id
                        }
                        cur.copy(goodDoujinChapterIds = reverted)
                    }
                    runCatching { miennaLanApiClient?.setChapterGoodDoujin(remoteChapterId, currentlyMarked) }
                }
            }
            return
        }
        // The entry as it stood. Putting it back with its original timestamp keeps its place in a
        // list that is ordered by when the chapter was marked.
        val existing = goodDoujinStore.marks.value.firstOrNull { it.chapterId == chapter.id }
        viewModelScope.launch {
            val mark = MangaMark(
                mangaId = manga.id,
                mangaTitle = manga.title,
                chapterId = chapter.id,
                chapterName = chapter.name,
                markedAt = System.currentTimeMillis(),
            )
            val added = goodDoujinStore.toggle(mark)
            undoPill.show(
                context.stringResource(
                    if (added) MR.strings.good_doujin_added else MR.strings.good_doujin_removed,
                ),
            ) {
                when {
                    added -> goodDoujinStore.setAll(listOf(mark), false)
                    existing != null -> goodDoujinStore.setAll(listOf(existing), true)
                }
            }
        }
    }

    /**
     * Returns the chapter to continue reading: the next unread chapter, or - when everything
     * has been read - the first chapter so "continue" restarts from the beginning.
     */
    suspend fun getNextUnreadChapter(): Chapter? {
        val successState = successState ?: return null
        val history = getHistory.await(successState.manga.id)
        return successState.chapters.getNextUnread(
            successState.manga,
            history,
        )
            ?: successState.chapters.getFirstChapter(successState.manga)
    }

    /**
     * Picks a random local manga (preferring one different from the current manga) and
     * returns its id, or null when the current manga isn't local or there's nothing to pick.
     */
    suspend fun getRandomLocalMangaId(): Long? {
        val state = successState ?: return null
        val manga = state.manga
        if (manga.isMienna()) {
            val miennaSource = Injekt.get<SourceManager>().get(MiennaLanSource.ID) as? MiennaLanSource
                ?: return null
            val currentWorkId = MiennaSyncMapper.extractMiennaWorkId(manga.url)
            val picked = withIOContext {
                runCatching {
                    miennaLanApiClient?.pickRandom(
                        MiennaRandomPickRequestDto(
                            pool = "filtered",
                            excludeWorkId = currentWorkId,
                        ),
                    )
                }.getOrNull()
            } ?: return null
            val netToLocal = networkToLocalManga ?: return null
            return withIOContext {
                val url = "/api/v1/works/${picked.workId}"
                mangaRepository.getMangaByUrlAndSourceId(url, MiennaLanSource.ID)?.id
                    ?: netToLocal(
                        Manga.create().copy(
                            source = MiennaLanSource.ID,
                            url = url,
                            title = picked.workTitle.ifBlank { "Mienna PC #${picked.workId}" },
                            thumbnailUrl = miennaSource.buildWorkCoverUrl(picked.workId, 0L),
                            status = SManga.UNKNOWN.toLong(),
                        ),
                    ).id
            }
        }
        if (!manga.isLocal()) return null

        // Narrow every candidate pool below to the shelf this work sits on, including the
        // implicit default shelf for works that were never filed into a category. A null scope
        // means nothing could be derived, and the whole local source remains the pool.
        val scopedIds = withIOContext { localRandomScope.resolveLocalMangaIds(manga.id) }
        val allowed = scopedIds?.toHashSet()
        fun List<Long>.withinScope(): List<Long> {
            return if (allowed == null) this else filter { it in allowed }
        }

        // The mark scope can be switched from the filter sheet, so the candidates the browse page
        // handed over may no longer be the range on screen. Narrowing by the scope in force now
        // keeps a jump inside it: without this the pick could land on a work carrying none of the
        // marked chapters the destination then tries to show, which is an empty page.
        val markedIds = chapterScopeInternal.value.randomPoolMangaIds(
            personalListMangaIds = { listId ->
                personalListStore.items.value
                    .filter { it.listId == listId }
                    .map { it.mangaId }
            },
            goodDoujinMangaIds = goodDoujinStore.marks.value.map { it.mangaId },
        )
        fun List<Long>.withinMark(): List<Long> {
            return if (markedIds == null) this else filter { it in markedIds }
        }

        val emptyIds = withIOContext {
            val local = Injekt.get<SourceManager>().get(LocalSource.ID) as? LocalSource
            val emptyUrls = local?.listingSnapshot?.value?.chapterCounts.orEmpty().filterValues { it == 0L }.keys
            if (emptyUrls.isEmpty()) {
                emptySet()
            } else {
                mangaRepository.getMangaIdsBySourceId(LocalSource.ID).filterKeys { it in emptyUrls }.values.toSet()
            }
        }
        fun List<Long>.withChapters() = filterNot { it in emptyIds }

        // Prefer the filtered list the user came from (local source browse page), so
        // random keeps opening manga within the same search/filter result.
        if (randomCandidates.isNotEmpty()) {
            randomSelectionCooldown
                .pickManga(randomCandidates.withChapters().withinScope().withinMark(), manga.id)
                ?.let { return it }
        }

        // Fallback: pick from the whole local library (e.g. opened from home/updates), where
        // there is no browse list to inherit. Query the database directly instead of rescanning
        // the archive folders so the button stays responsive even with hundreds of local series.
        //
        // The reading filter is still honoured so "Unread" stays unread whichever screen the
        // user started from. Only rows with chapters come back, so a manga whose files were
        // deleted leaves no row and cannot be opened into an empty details page.
        val ids = withIOContext {
            runCatching { mangaRepository.getMangaProgressBySource(LocalSource.ID) }
                .getOrDefault(emptyList())
                .let { progress ->
                    LocalReadingFilter.randomPickIds(
                        progress,
                        LocalReadingFilter.read(LocalSource.ID),
                    )
                }
                .withinScope()
        }
        return randomSelectionCooldown.pickManga(ids.withChapters().withinMark(), manga.id)
    }

    /**
     * Picks a random work from the good-doujin list. It is the list itself that decides the pool,
     * so a jump always lands on a work carrying one of those chapters whatever this screen is
     * currently narrowed to.
     */
    internal suspend fun getRandomGoodDoujinManga(): RandomGoodDoujinResult {
        val state = successState ?: return RandomGoodDoujinResult(false, null)
        val currentMangaId = state.manga.id
        if (state.manga.isMienna()) {
            val miennaSource = Injekt.get<SourceManager>().get(MiennaLanSource.ID) as? MiennaLanSource
                ?: return RandomGoodDoujinResult(false, null)
            val currentWorkId = MiennaSyncMapper.extractMiennaWorkId(state.manga.url)
            val picked = withIOContext {
                runCatching {
                    miennaLanApiClient?.pickRandom(
                        MiennaRandomPickRequestDto(
                            pool = "good_doujin",
                            excludeWorkId = currentWorkId,
                        ),
                    )
                }.getOrNull()
            } ?: return RandomGoodDoujinResult(false, null)
            val netToLocal = networkToLocalManga ?: return RandomGoodDoujinResult(false, null)
            val pickedMangaId = withIOContext {
                val url = "/api/v1/works/${picked.workId}"
                mangaRepository.getMangaByUrlAndSourceId(url, MiennaLanSource.ID)?.id
                    ?: netToLocal(
                        Manga.create().copy(
                            source = MiennaLanSource.ID,
                            url = url,
                            title = picked.workTitle.ifBlank { "Mienna PC #${picked.workId}" },
                            thumbnailUrl = miennaSource.buildWorkCoverUrl(picked.workId, 0L),
                            status = SManga.UNKNOWN.toLong(),
                        ),
                    ).id
            }
            return RandomGoodDoujinResult(
                hasEntries = true,
                mangaId = pickedMangaId,
            )
        }
        val markedMangaIds = goodDoujinStore.marks.value
            .map { it.mangaId }
            .distinct()
        return RandomGoodDoujinResult(
            hasEntries = markedMangaIds.isNotEmpty(),
            mangaId = randomSelectionCooldown.pickManga(markedMangaIds, currentMangaId),
        )
    }

    private fun getUnreadChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> !chapter.read && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun getUnreadChaptersSorted(): List<Chapter> {
        val manga = successState?.manga ?: return emptyList()
        val chaptersSorted = getUnreadChapters().sortedWith(getChapterSort(manga))
        return if (manga.sortDescending()) chaptersSorted.reversed() else chaptersSorted
    }

    private fun getBookmarkedChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> chapter.bookmark && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun startDownload(
        chapters: List<Chapter>,
        startNow: Boolean,
    ) {
        val successState = successState ?: return
        if (successState.manga.isMienna()) {
            toggleAllSelection(false)
            miennaToLocalDownloadService?.enqueueSaveToLocal(successState.manga, chapters)
            return
        }

        viewModelScope.launchNonCancellable {
            if (startNow) {
                val chapterId = chapters.singleOrNull()?.id ?: return@launchNonCancellable
                downloadManager.startDownloadNow(chapterId)
            } else {
                downloadChapters(chapters)
            }

            if (!isFavorited && !successState.hasPromptedToAddBefore) {
                updateSuccessState { state ->
                    state.copy(hasPromptedToAddBefore = true)
                }
                val result = snackbarHostState.showSnackbarReplacing(
                    message = context.stringResource(MR.strings.snack_add_to_library),
                    actionLabel = context.stringResource(MR.strings.action_add),
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed && !isFavorited) {
                    toggleFavorite()
                }
            }
        }
    }

    fun runChapterDownloadActions(
        items: List<ChapterList.Item>,
        action: ChapterDownloadAction,
    ) {
        val manga = successState?.manga
        if (manga?.isMienna() == true) {
            when (action) {
                ChapterDownloadAction.START, ChapterDownloadAction.START_NOW -> {
                    toggleAllSelection(false)
                    miennaToLocalDownloadService?.enqueueSaveToLocal(manga, items.map { it.chapter })
                }
                ChapterDownloadAction.DELETE -> {
                    viewModelScope.launch {
                        snackbarHostState.showSnackbarReplacing(
                            "该篇目已保存在手机本地藏库，请前往「藏库」管理本地文件",
                        )
                    }
                }
                ChapterDownloadAction.CANCEL -> Unit
            }
            return
        }
        when (action) {
            ChapterDownloadAction.START -> {
                startDownload(items.map { it.chapter }, false)
                if (items.any { it.downloadState == Download.State.ERROR }) {
                    downloadManager.startDownloads()
                }
            }
            ChapterDownloadAction.START_NOW -> {
                val chapter = items.singleOrNull()?.chapter ?: return
                startDownload(listOf(chapter), true)
            }
            ChapterDownloadAction.CANCEL -> {
                val chapterId = items.singleOrNull()?.id ?: return
                cancelDownload(chapterId)
            }
            ChapterDownloadAction.DELETE -> {
                deleteChapters(items.map { it.chapter })
            }
        }
    }

    fun runDownloadAction(action: DownloadAction) {
        val chaptersToDownload = when (action) {
            DownloadAction.NEXT_1_CHAPTER -> getUnreadChaptersSorted().take(1)
            DownloadAction.NEXT_5_CHAPTERS -> getUnreadChaptersSorted().take(5)
            DownloadAction.NEXT_10_CHAPTERS -> getUnreadChaptersSorted().take(10)
            DownloadAction.NEXT_25_CHAPTERS -> getUnreadChaptersSorted().take(25)
            DownloadAction.UNREAD_CHAPTERS -> getUnreadChapters()
            DownloadAction.BOOKMARKED_CHAPTERS -> getBookmarkedChapters()
        }
        if (chaptersToDownload.isNotEmpty()) {
            startDownload(chaptersToDownload, false)
        }
    }

    private fun cancelDownload(chapterId: Long) {
        val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return
        downloadManager.cancelQueuedDownloads(listOf(activeDownload))
        updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
    }

    // The before/after read entries used to live here and rebuild the chapter order themselves.
    // They reversed the list whenever the manga carried the descending flag, which is a bit that
    // has nothing to do with the sort basis: a manual custom order ignores it, so those manga
    // ended up with both ranges backwards. The entries now cut the already-ordered list where it
    // is displayed, in MangaScreen, and hand the result to markChaptersRead below.

    /**
     * Persists a manual chapter order after the user drags chapters on the detail page.
     * Switches the manga to the custom chapter sort and rewrites each listed chapter's
     * custom_order so the new order survives reloads.
     */
    fun reorderChapters(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        if (successState == null) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(Dispatchers.IO + NonCancellable) {
                var didCommit = false
                var previousSorting = Manga.CHAPTER_SORTING_SOURCE
                var previousSortDirection = Manga.CHAPTER_SORT_DESC
                var previousChapterOrders: Map<Long, Long> = emptyMap()
                var previousFolderOrders: Map<String, Long> = emptyMap()
                chapterReorderMutex.withLock {
                    val manga = getMangaAndChapters.awaitMangaOrNull(mangaId)
                        ?: return@withContext
                    val allChapters = getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = false)
                    val currentIds = allChapters
                        .sortedWith(getChapterSort(manga))
                        .map { it.id }
                    val finalIds = mergeVisibleChapterOrder(currentIds, orderedIds)
                    if (finalIds == currentIds) return@withLock

                    previousSorting = manga.sorting
                    previousSortDirection = if (manga.sortDescending()) {
                        Manga.CHAPTER_SORT_DESC
                    } else {
                        Manga.CHAPTER_SORT_ASC
                    }
                    previousChapterOrders = allChapters.associate { it.id to it.customOrder }
                    val folderStore = localFolderStore
                    previousFolderOrders = if (folderStore != null && manga.isLocal()) {
                        folderStore.getByMangaId(mangaId).associate { it.folderRelPath to it.customOrder }
                    } else {
                        emptyMap()
                    }

                    // Save the selected mode before rewriting every chapter position. On large
                    // local series this prevents leaving the screen mid-save from retaining the
                    // previous alphabetical/source sort mode.
                    if (manga.sorting != Manga.CHAPTER_SORTING_CUSTOM || manga.sortDescending()) {
                        setMangaChapterFlags.awaitSetSortingAndDirection(
                            manga,
                            Manga.CHAPTER_SORTING_CUSTOM,
                            Manga.CHAPTER_SORT_ASC,
                        )
                    }
                    updateChapter.awaitAll(
                        finalIds.mapIndexed { index, id ->
                            ChapterUpdate(id = id, customOrder = (index + 1).toLong())
                        },
                    )
                    if (folderStore != null && manga.isLocal()) {
                        val chapterById = allChapters.associateBy { it.id }
                        val seenFolders = LinkedHashSet<String>()
                        var topRank = 0L
                        val nowMs = System.currentTimeMillis()
                        for (cid in finalIds) {
                            val ch = chapterById[cid] ?: continue
                            val folderRel = LocalFolderStore.extractFolderRelPath(manga.url, ch.url)
                            if (folderRel != null) {
                                if (seenFolders.add(folderRel)) {
                                    topRank += 1L
                                    folderStore.setCustomOrder(mangaId, folderRel, topRank, nowMs)
                                }
                            } else {
                                topRank += 1L
                            }
                        }
                    }
                    didCommit = true
                }
                if (didCommit) {
                    val undoMsg = context.stringResource(MR.strings.manga_chapters_reordered_undo)
                    withUIContext {
                        undoPill.show(undoMsg) {
                            withContext(Dispatchers.IO + NonCancellable) {
                                chapterReorderMutex.withLock {
                                    val latestManga = getMangaAndChapters.awaitMangaOrNull(mangaId)
                                        ?: return@withLock
                                    setMangaChapterFlags.awaitSetSortingAndDirection(
                                        latestManga,
                                        previousSorting,
                                        previousSortDirection,
                                    )
                                    if (previousChapterOrders.isNotEmpty()) {
                                        updateChapter.awaitAll(
                                            previousChapterOrders.map { (id, order) ->
                                                ChapterUpdate(id = id, customOrder = order)
                                            },
                                        )
                                    }
                                    val folderStore = localFolderStore
                                    if (folderStore != null && previousFolderOrders.isNotEmpty()) {
                                        val nowMs = System.currentTimeMillis()
                                        for ((rel, order) in previousFolderOrders) {
                                            folderStore.setCustomOrder(mangaId, rel, order, nowMs)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Mark the selected chapter list as read/unread.
     * @param chapters the list of selected chapters.
     * @param read whether to mark chapters as read or unread.
     * @param clearSelection whether the selection is over once the change is applied. The
     * bottom bar drops the selection after its own action; a swipe on a single row does not.
     */
    fun markChaptersRead(chapters: List<Chapter>, read: Boolean, clearSelection: Boolean = true) {
        if (clearSelection) toggleAllSelection(false)
        if (chapters.isEmpty()) return
        // Taken before the write: the undo has to put back the resume point and the finish
        // timestamp as they were, and only the chapters this edit will touch are kept.
        viewModelScope.launchIO {
            val snapshot = setReadStatus.captureReadStates(chapters, read)
            val editResult = setReadStatus.await(
                read = read,
                chapters = chapters.toTypedArray(),
            )
            val isMienna = successState?.manga?.isMienna() == true
            val remoteChapterIds = if (isMienna) {
                chapters.mapNotNull { MiennaSyncMapper.extractMiennaChapterId(it.url) }
            } else {
                emptyList()
            }
            if (isMienna && remoteChapterIds.isNotEmpty()) {
                runCatching { miennaLanApiClient?.setChaptersReadState(remoteChapterIds, read) }
            }

            if (snapshot.isEmpty()) return@launchIO

            val message = context.stringResource(
                if (read) MR.strings.undo_chapters_marked_read else MR.strings.undo_chapters_marked_unread,
                snapshot.size,
            )
            // 开了「标记为已读后删除下载」时，这次编辑把篇目文件一起删了；撤销只能恢复已读状态，
            // 文件回不来，所以这种情况不给撤销，只报一句结果。
            val removedDownloads = (editResult as? SetReadStatus.Result.Success)?.removedDownloads == true
            val undone = if (removedDownloads) {
                snackbarHostState.showSnackbarReplacing(message)
                false
            } else {
                undoPill.show(message) {
                    setReadStatus.restoreReadStates(snapshot)
                }.await()
            }
            // Chapters that were put back to unread have no progress to offer a tracker.
            if (undone) return@launchIO

            if (!read || successState?.hasLoggedInTrackers == false || autoTrackState == AutoTrackState.NEVER) {
                return@launchIO
            }

            refreshTrackers()

            val tracks = getTracks.await(mangaId)
            val maxChapterNumber = chapters.maxOf { it.chapterNumber }
            val shouldPromptTrackingUpdate = tracks.any { track -> maxChapterNumber > track.lastChapterRead }

            if (!shouldPromptTrackingUpdate) return@launchIO
            if (autoTrackState == AutoTrackState.ALWAYS) {
                trackChapter.await(context, mangaId, maxChapterNumber)
                withUIContext {
                    context.toast(context.stringResource(MR.strings.trackers_updated_summary, maxChapterNumber.toInt()))
                }
                return@launchIO
            }

            val result = snackbarHostState.showSnackbarReplacing(
                message = context.stringResource(MR.strings.confirm_tracker_update, maxChapterNumber.toInt()),
                actionLabel = context.stringResource(MR.strings.action_ok),
                duration = SnackbarDuration.Short,
                withDismissAction = true,
            )

            if (result == SnackbarResult.ActionPerformed) {
                trackChapter.await(context, mangaId, maxChapterNumber)
            }
        }
    }

    private suspend fun refreshTrackers(
        refreshTracks: RefreshTracks = Injekt.get(),
    ) {
        refreshTracks.await(mangaId)
            .filter { it.first != null }
            .forEach { (track, e) ->
                logcat(LogPriority.ERROR, e) {
                    "Failed to refresh track data mangaId=$mangaId for service ${track!!.id}"
                }
                withUIContext {
                    context.toast(
                        context.stringResource(
                            MR.strings.track_error,
                            track!!.name,
                            e.message ?: "",
                        ),
                    )
                }
            }
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param chapters the list of chapters to download.
     */
    private fun downloadChapters(chapters: List<Chapter>) {
        val manga = successState?.manga ?: return
        downloadManager.downloadChapters(manga, chapters)
        toggleAllSelection(false)
    }

    fun setMiennaWorkPersonalLists(targetListIds: Set<Long>) {
        val state = successState ?: return
        if (!state.manga.isMienna()) return
        val workId = MiennaSyncMapper.extractMiennaWorkId(state.manga.url) ?: return
        val selected = state.personalLists.filter { it.id in targetListIds }
        updateSuccessState { cur ->
            cur.copy(mangaPersonalListBadges = selected.map { it to "" })
        }
        viewModelScope.launchIO {
            runCatching { miennaLanApiClient?.setWorkPersonalLists(workId, targetListIds.toList()) }
        }
    }

    fun setMiennaChaptersPersonalLists(chapters: List<Chapter>, targetListIds: Set<Long>) {
        val state = successState ?: return
        if (!state.manga.isMienna() || chapters.isEmpty()) return
        val selected = state.personalLists.filter { it.id in targetListIds }
        val chapterIds = chapters.map { it.id }
        updateSuccessState { cur ->
            val nextMap = HashMap(cur.chapterPersonalLists)
            for (cid in chapterIds) {
                if (selected.isEmpty()) nextMap.remove(cid) else nextMap[cid] = selected
            }
            cur.copy(chapterPersonalLists = nextMap)
        }
        toggleAllSelection(false)
        viewModelScope.launchIO {
            for (ch in chapters) {
                val remoteId = MiennaSyncMapper.extractMiennaChapterId(ch.url) ?: continue
                runCatching { miennaLanApiClient?.setChapterPersonalLists(remoteId, targetListIds.toList()) }
            }
        }
    }

    fun setGoodDoujinChapters(chapters: List<Chapter>, marked: Boolean) {
        val manga = successState?.manga ?: return
        if (!manga.isLocalLike()) return
        if (manga.isMienna()) {
            val remoteIds = chapters.mapNotNull { MiennaSyncMapper.extractMiennaChapterId(it.url) }
            if (remoteIds.isEmpty()) return
            val targetIds = chapters.mapTo(HashSet()) { it.id }
            val previousSet = successState?.goodDoujinChapterIds.orEmpty()
            val changedCount = if (marked) {
                targetIds.count { it !in previousSet }
            } else {
                targetIds.count { it in previousSet }
            }
            updateSuccessState { cur ->
                val nextSet = if (marked) {
                    cur.goodDoujinChapterIds + targetIds
                } else {
                    cur.goodDoujinChapterIds - targetIds
                }
                cur.copy(goodDoujinChapterIds = nextSet)
            }
            toggleAllSelection(false)
            viewModelScope.launchIO {
                runCatching { miennaLanApiClient?.setChaptersGoodDoujin(remoteIds, marked) }
                if (changedCount <= 0) return@launchIO
                undoPill.show(
                    context.stringResource(
                        if (marked) MR.strings.undo_good_doujins_added else MR.strings.undo_good_doujins_removed,
                        changedCount,
                    ),
                ) {
                    updateSuccessState { cur -> cur.copy(goodDoujinChapterIds = previousSet) }
                    runCatching { miennaLanApiClient?.setChaptersGoodDoujin(remoteIds, !marked) }
                }
            }
            return
        }
        val marks = chapters.map { chapter ->
            MangaMark(
                mangaId = manga.id,
                mangaTitle = manga.title,
                chapterId = chapter.id,
                chapterName = chapter.name,
                markedAt = System.currentTimeMillis(),
            )
        }
        val chapterIds = chapters.mapTo(HashSet()) { it.id }
        val existing = goodDoujinStore.marks.value.filter { it.chapterId in chapterIds }
        val existingIds = existing.mapTo(HashSet()) { it.chapterId }
        val addedMarks = marks.filter { it.chapterId !in existingIds }
        val changedCount = if (marked) addedMarks.size else existing.size
        viewModelScope.launch {
            goodDoujinStore.setAll(marks, marked)
            toggleAllSelection(false)
            if (changedCount <= 0) return@launch
            undoPill.show(
                context.stringResource(
                    if (marked) {
                        MR.strings.undo_good_doujins_added
                    } else {
                        MR.strings.undo_good_doujins_removed
                    },
                    changedCount,
                ),
            ) {
                if (marked) {
                    goodDoujinStore.setAll(addedMarks, false)
                } else {
                    goodDoujinStore.setAll(existing, true)
                }
            }
        }
    }

    /**
     * Deletes the given list of chapter.
     *
     * @param chapters the list of chapters to delete.
     */
    fun deleteChapters(chapters: List<Chapter>) {
        viewModelScope.launchNonCancellable {
            try {
                successState?.let { state ->
                    downloadManager.deleteChapters(
                        chapters,
                        state.manga,
                        state.source,
                    )
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Erases the local files behind the given chapters and drops their database rows.
     *
     * The run belongs to the deletion service, not to this screen: leaving the page or rotating
     * must not interrupt it, and only the stop button in the progress dialog ends it early.
     */
    fun deleteLocalChapters(
        chapters: List<Chapter>,
        folders: List<LocalEntryDeletionService.EmptyFolderCleanup>,
    ) {
        val targets = localChapterDeletionTargets(chapters)
        dismissDialog()
        toggleAllSelection(false)
        deletionService.startDeleteChapters(targets, folders)
    }

    fun localChapterDeletionTargets(chapters: List<Chapter>): List<LocalEntryDeletionService.ChapterTarget> {
        val manga = successState?.manga ?: return emptyList()
        return chapters.map { chapter ->
            LocalEntryDeletionService.ChapterTarget(chapter.id, manga.id, manga.title, chapter.name)
        }
    }

    /**
     * Erases the whole manga directory. The screen is expected to leave afterwards since the
     * manga no longer exists.
     */
    fun deleteLocalManga() {
        val state = successState ?: return
        dismissDialog()
        deletionService.startDeleteMangas(
            listOf(
                LocalEntryDeletionService.MangaEntry(
                    id = state.manga.id,
                    url = state.manga.url,
                    title = state.manga.title,
                    manga = state.manga,
                ),
            ),
        )
    }

    private fun downloadNewChapters(chapters: List<Chapter>) {
        viewModelScope.launchNonCancellable {
            val manga = successState?.manga ?: return@launchNonCancellable
            val chaptersToDownload = filterChaptersForDownload.await(manga, chapters)

            if (chaptersToDownload.isNotEmpty()) {
                downloadChapters(chaptersToDownload)
            }
        }
    }

    /**
     * Sets the read filter and requests an UI update.
     * @param state whether to display only unread chapters or all chapters.
     */
    fun setUnreadFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_UNREAD
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_READ
        }
        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetUnreadFilter(manga, flag)
        }
    }

    /**
     * Sets the download filter and requests an UI update.
     * @param state whether to display only downloaded chapters or all chapters.
     */
    fun setDownloadedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_DOWNLOADED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_DOWNLOADED
        }

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetDownloadedFilter(manga, flag)
        }
    }

    fun setBookmarkedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_BOOKMARKED
        }

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetBookmarkFilter(manga, flag)
        }
    }

    /**
     * Narrows the list to one of the marks, or shows the whole work again.
     *
     * Only this visit changes: the choice is not written to the work's chapter flags, so the next
     * visit starts from everything. It is not flagged as unsaved either - it belongs to how the
     * reader is looking at the work right now, not to the work.
     */
    fun setChapterScope(scope: ChapterScope) {
        if (chapterScopeInternal.value == scope) return
        chapterScopeInternal.value = scope
        updateSuccessState { it.copy(chapterScope = scope) }
    }

    /**
     * Sets the active display mode.
     * @param mode the mode to set.
     */
    fun setDisplayMode(mode: Long) {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            if (manga.isLocal()) {
                libraryPreferences.localChapterDisplayMode.set(mode)
            }
            setMangaChapterFlags.awaitSetDisplayMode(manga, mode)
        }
    }

    /**
     * Sets the sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSorting(sort: Long) {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, sort)
        }
    }

    fun exportChapterTitles(uri: Uri, format: ChapterTitleTranslationFormat, onlyUntranslated: Boolean) {
        val state = successState ?: return
        val content = ChapterTitleTranslationCodec.encode(
            manga = state.manga,
            chapters = state.chapters.map { it.chapter },
            format = format,
            onlyUntranslated = onlyUntranslated,
            exportInstanceId = basePreferences.installationId.get().takeIf(String::isNotBlank),
        )
        viewModelScope.launchIO {
            runCatching {
                context.contentResolver.openOutputStream(uri, "wt")
                    ?.bufferedWriter(Charsets.UTF_8)
                    ?.use { it.write(content) }
                    ?: error("Unable to open translation export file")
            }.onSuccess {
                withUIContext {
                    snackbarHostState.showSnackbarReplacing(
                        context.stringResource(MR.strings.chapter_title_translation_exported),
                    )
                }
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error)
                withUIContext {
                    snackbarHostState.showSnackbarReplacing(
                        context.stringResource(MR.strings.chapter_title_translation_export_failed),
                    )
                }
            }
        }
    }

    fun importChapterTitles(uri: Uri) {
        val chapters = successState?.chapters?.map { it.chapter } ?: return
        viewModelScope.launchIO {
            runCatching {
                val content = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    ?: error("Unable to open translation import file")
                ChapterTitleTranslationCodec.planImport(
                    document = ChapterTitleTranslationCodec.decode(content),
                    currentChapters = chapters,
                    currentInstanceId = basePreferences.installationId.get().takeIf(String::isNotBlank),
                )
            }.onSuccess { plan ->
                if (plan.updates.isNotEmpty()) {
                    updateChapter.awaitAll(plan.updates)
                }
                val currentManga = successState?.manga
                if (
                    plan.updates.isNotEmpty() &&
                    currentManga?.isLocal() == true &&
                    !isTranslatedChapterDisplayMode(currentManga.displayMode)
                ) {
                    val result = withUIContext {
                        snackbarHostState.showSnackbarReplacing(
                            message = context.stringResource(
                                MR.strings.chapter_title_translation_imported_hidden,
                                plan.updates.size,
                            ),
                            actionLabel = context.stringResource(MR.strings.action_show_translated_titles),
                            duration = SnackbarDuration.Long,
                        )
                    }
                    if (result == SnackbarResult.ActionPerformed) {
                        setDisplayMode(Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY)
                    }
                } else {
                    withUIContext {
                        snackbarHostState.showSnackbarReplacing(
                            context.stringResource(
                                MR.strings.chapter_title_translation_imported,
                                plan.updates.size,
                                plan.ignoredCount,
                            ),
                        )
                    }
                }
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error)
                withUIContext {
                    snackbarHostState.showSnackbarReplacing(
                        context.stringResource(MR.strings.chapter_title_translation_import_failed),
                    )
                }
            }
        }
    }

    fun updateChapterTranslatedTitle(chapter: Chapter, translatedTitle: String) {
        val trimmed = translatedTitle.trim()
        viewModelScope.launchIO {
            updateChapter.await(
                ChapterUpdate(
                    id = chapter.id,
                    translatedName = trimmed,
                ),
            )
            showSavedTranslationHiddenSnackbarIfNeeded(trimmed)
        }
    }

    private suspend fun showSavedTranslationHiddenSnackbarIfNeeded(savedTitle: String) {
        if (savedTitle.isEmpty()) return
        val currentManga = successState?.manga ?: return
        if (!currentManga.isLocal() || isTranslatedChapterDisplayMode(currentManga.displayMode)) return
        val result = withUIContext {
            snackbarHostState.showSnackbarReplacing(
                message = context.stringResource(MR.strings.chapter_translated_title_saved_hidden),
                actionLabel = context.stringResource(MR.strings.action_show_translated_titles),
                duration = SnackbarDuration.Long,
            )
        }
        if (result == SnackbarResult.ActionPerformed) {
            setDisplayMode(Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY)
        }
    }

    /**
     * @param clearSelection whether the selection is over once the change is applied. The
     * bottom bar drops the selection after its own action; a swipe on a single row does not.
     */
    fun bookmarkChapters(chapters: List<Chapter>, bookmarked: Boolean, clearSelection: Boolean = true) {
        val changed = chapters.filterNot { it.bookmark == bookmarked }
        viewModelScope.launchIO {
            if (changed.isEmpty()) return@launchIO
            updateChapter.awaitAll(changed.map { ChapterUpdate(id = it.id, bookmark = bookmarked) })

            undoPill.show(
                context.stringResource(
                    if (bookmarked) MR.strings.undo_chapters_bookmarked else MR.strings.undo_chapters_unbookmarked,
                    changed.size,
                ),
            ) {
                updateChapter.awaitAll(changed.map { ChapterUpdate(id = it.id, bookmark = it.bookmark) })
            }
        }
        if (clearSelection) toggleAllSelection(false)
    }

    fun setCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val manga = successState?.manga ?: return
        viewModelScope.launchNonCancellable {
            libraryPreferences.setChapterSettingsDefault(manga)
            if (applyToExisting) {
                setMangaDefaultChapterFlags.awaitAll()
            }
            snackbarHostState.showSnackbarReplacing(
                message = context.stringResource(MR.strings.chapter_settings_updated),
            )
        }
    }

    fun resetToDefaultSettings() {
        val manga = successState?.manga ?: return
        viewModelScope.launchNonCancellable {
            setMangaDefaultChapterFlags.await(manga)
        }
    }

    fun toggleSelection(
        item: ChapterList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        updateSuccessState { successState ->
            val visibleChapters = successState.processedChapters.toMutableList()
            val selectedIndex = visibleChapters.indexOfFirst { it.id == item.chapter.id }
            if (selectedIndex < 0) return@updateSuccessState successState

            val selectedItem = visibleChapters[selectedIndex]
            if ((selectedItem.selected && selected) || (!selectedItem.selected && !selected)) {
                return@updateSuccessState successState
            }

            val firstSelection = visibleChapters.none { it.selected }
            visibleChapters[selectedIndex] = selectedItem.copy(selected = selected)
            selectedChapterIds.addOrRemove(item.id, selected)

            if (selected && fromLongPress) {
                if (firstSelection) {
                    selectedPositions[0] = selectedIndex
                    selectedPositions[1] = selectedIndex
                } else {
                    val range: IntRange
                    if (selectedIndex < selectedPositions[0]) {
                        range = selectedIndex + 1..<selectedPositions[0]
                        selectedPositions[0] = selectedIndex
                    } else if (selectedIndex > selectedPositions[1]) {
                        range = (selectedPositions[1] + 1)..<selectedIndex
                        selectedPositions[1] = selectedIndex
                    } else {
                        range = IntRange.EMPTY
                    }

                    range.forEach {
                        val inbetweenItem = visibleChapters[it]
                        if (!inbetweenItem.selected) {
                            selectedChapterIds.add(inbetweenItem.id)
                            visibleChapters[it] = inbetweenItem.copy(selected = true)
                        }
                    }
                }
            } else if (!fromLongPress) {
                if (!selected) {
                    if (selectedIndex == selectedPositions[0]) {
                        selectedPositions[0] = visibleChapters.indexOfFirst { it.selected }
                    } else if (selectedIndex == selectedPositions[1]) {
                        selectedPositions[1] = visibleChapters.indexOfLast { it.selected }
                    }
                } else {
                    if (selectedIndex < selectedPositions[0]) {
                        selectedPositions[0] = selectedIndex
                    } else if (selectedIndex > selectedPositions[1]) {
                        selectedPositions[1] = selectedIndex
                    }
                }
            }
            // Keep the full chapters list intact instead of overwriting it with the filtered
            // processedChapters subset (which would drop non-matching chapters when switching
            // ChapterScope back to ALL).
            val newChapters = successState.chapters.map { chapter ->
                val isSelected = chapter.id in selectedChapterIds
                if (chapter.selected == isSelected) chapter else chapter.copy(selected = isSelected)
            }
            successState.copy(chapters = newChapters)
        }
    }

    fun toggleChaptersSelection(chapterIds: Collection<Long>, selected: Boolean) {
        if (chapterIds.isEmpty()) return
        val idSet = chapterIds.toHashSet()
        updateSuccessState { successState ->
            val newChapters = successState.chapters.map { chapter ->
                if (chapter.id !in idSet) {
                    chapter
                } else {
                    selectedChapterIds.addOrRemove(chapter.id, selected)
                    if (chapter.selected == selected) chapter else chapter.copy(selected = selected)
                }
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun invertChaptersSelection(chapterIds: Collection<Long>) {
        if (chapterIds.isEmpty()) return
        val idSet = chapterIds.toHashSet()
        updateSuccessState { successState ->
            val newChapters = successState.chapters.map { chapter ->
                if (chapter.id !in idSet) {
                    chapter
                } else {
                    val toggled = !chapter.selected
                    selectedChapterIds.addOrRemove(chapter.id, toggled)
                    chapter.copy(selected = toggled)
                }
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun toggleAllSelection(selected: Boolean) {
        updateSuccessState { successState ->
            if (!selected && selectedChapterIds.isEmpty() && successState.chapters.none { it.selected }) {
                return@updateSuccessState successState
            }
            val visibleIds = if (selected) {
                successState.processedChapters.mapTo(hashSetOf()) { it.id }
            } else {
                null
            }
            val newChapters = successState.chapters.map {
                val targetSelected = if (visibleIds != null) {
                    if (it.id in visibleIds) true else it.selected
                } else {
                    false
                }
                selectedChapterIds.addOrRemove(it.id, targetSelected)
                if (it.selected == targetSelected) it else it.copy(selected = targetSelected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun invertSelection() {
        updateSuccessState { successState ->
            val visibleIds = successState.processedChapters.mapTo(hashSetOf()) { it.id }
            val newChapters = successState.chapters.map {
                if (it.id !in visibleIds) {
                    it
                } else {
                    val toggled = !it.selected
                    selectedChapterIds.addOrRemove(it.id, toggled)
                    it.copy(selected = toggled)
                }
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    // Chapters list - end

    // Track sheet - start

    private fun observeTrackers() {
        val manga = successState?.manga ?: return

        viewModelScope.launch(Dispatchers.IO + subscriberGate) {
            combine(
                getTracks.subscribe(manga.id).catch { logcat(LogPriority.ERROR, it) },
                trackerManager.loggedInTrackersFlow(),
            ) { mangaTracks, loggedInTrackers ->
                // Show only if the service supports this manga's source
                val supportedTrackers = loggedInTrackers.filter { (it as? EnhancedTracker)?.accept(source!!) ?: true }
                val supportedTrackerIds = supportedTrackers.map { it.id }.toHashSet()
                val supportedTrackerTracks = mangaTracks.filter { it.trackerId in supportedTrackerIds }
                supportedTrackerTracks.size to supportedTrackers.isNotEmpty()
            }
                .pausedWhileUnsubscribed()
                .distinctUntilChanged()
                .collectLatest { (trackingCount, hasLoggedInTrackers) ->
                    updateSuccessState {
                        it.copy(
                            trackingCount = trackingCount,
                            hasLoggedInTrackers = hasLoggedInTrackers,
                        )
                    }
                }
        }
    }

    // Track sheet - end

    sealed interface Dialog {
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class DeleteChapters(val chapters: List<Chapter>) : Dialog
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        data class SetFetchInterval(val manga: Manga) : Dialog
        data object SettingsSheet : Dialog
        data object TrackSheet : Dialog
        data object ClearHistory : Dialog
        data object FullCover : Dialog
        data class DeleteLocalChapters(val chapters: List<Chapter>) : Dialog
        data class DeleteLocalManga(val manga: Manga) : Dialog
    }

    fun dismissDialog() {
        updateSuccessState { it.copy(dialog = null) }
    }

    fun showDeleteChapterDialog(chapters: List<Chapter>) {
        updateSuccessState { it.copy(dialog = Dialog.DeleteChapters(chapters)) }
    }

    fun showDeleteLocalChaptersDialog(chapters: List<Chapter>) {
        updateSuccessState { it.copy(dialog = Dialog.DeleteLocalChapters(chapters)) }
    }

    fun showDeleteLocalMangaDialog() {
        val manga = successState?.manga ?: return
        updateSuccessState { it.copy(dialog = Dialog.DeleteLocalManga(manga)) }
    }

    fun showSettingsDialog() {
        updateSuccessState { it.copy(dialog = Dialog.SettingsSheet) }
    }

    fun showClearHistoryDialog() {
        updateSuccessState { it.copy(dialog = Dialog.ClearHistory) }
    }

    fun clearHistory() {
        viewModelScope.launchNonCancellable {
            withIOContext {
                val chapters = getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = false)
                PreClearBackup.create(context = context)
                removeHistory.await(mangaId)
                setReadStatus.clearProgress(chapters)
            }
            viewModelScope.launch {
                snackbarHostState.showSnackbarReplacing(
                    context.stringResource(MR.strings.clear_reading_history_completed),
                )
            }
        }
    }

    fun showTrackDialog() {
        updateSuccessState { it.copy(dialog = Dialog.TrackSheet) }
    }

    fun showCoverDialog() {
        updateSuccessState { it.copy(dialog = Dialog.FullCover) }
    }

    fun showMigrateDialog(duplicate: Manga) {
        val manga = successState?.manga ?: return
        updateSuccessState { it.copy(dialog = Dialog.Migrate(target = manga, current = duplicate)) }
    }

    fun setExcludedScanlators(excludedScanlators: Set<String>) {
        viewModelScope.launchIO {
            setExcludedScanlators.await(mangaId, excludedScanlators)
        }
    }

    /** 更新三层作品子文件夹的独立中文译名（留空即恢复原目录名）。 */
    fun updateFolderTranslatedTitle(folderRelPath: String, translatedTitle: String) {
        val currentManga = successState?.manga ?: return
        val store = localFolderStore ?: return
        if (!currentManga.isLocal()) return
        viewModelScope.launchIO {
            store.setTranslatedTitle(
                mangaId = currentManga.id,
                folderRelPath = folderRelPath,
                translatedTitle = translatedTitle,
            )
            runCatching {
                Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                    .markLocalDirtyAndScheduleSync()
            }
            showSavedTranslationHiddenSnackbarIfNeeded(translatedTitle.trim())
        }
    }

    /** 从系统相册/文件选择器为三层作品子文件夹设置自定义封面（落盘 cover.jpg）。 */
    fun updateFolderCoverFromUri(folderRelPath: String, uri: Uri) {
        val currentManga = successState?.manga ?: return
        val store = localFolderStore ?: return
        if (!currentManga.isLocal()) return
        viewModelScope.launchIO {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) return@launchIO
                val coverManager = Injekt.get<tachiyomi.source.local.image.LocalCoverManager>()
                val saved = coverManager.updateFolderCover(folderRelPath, bytes) ?: return@launchIO
                val sha256 = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                store.setCustomCover(
                    mangaId = currentManga.id,
                    folderRelPath = folderRelPath,
                    customCoverHash = sha256,
                    coverSourceChapterRel = null,
                    coverSourcePageIndex = null,
                )
                runCatching {
                    Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                        .markLocalDirtyAndScheduleSync()
                }
                logcat(LogPriority.DEBUG) { "Updated folder cover ${saved.uri} for $folderRelPath" }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to update folder cover for $folderRelPath" }
                withUIContext { context.toast(MR.strings.local_folder_cover_update_failed) }
            }
        }
    }

    /** 将本地作品中指定分话的当前封面设为作品主封面，并挂全局撤销条（支持恢复旧自定义封面或还原默认封面）。 */
    fun updateMangaCoverFromChapter(chapter: Chapter) {
        val currentManga = successState?.manga ?: return
        if (!currentManga.isLocal()) return
        viewModelScope.launchIO {
            try {
                val chapterCoverManager = Injekt.get<tachiyomi.source.local.image.LocalChapterCoverManager>()
                val coverFile = chapterCoverManager.getOrCreate(
                    tachiyomi.source.local.image.LocalChapterCover(
                        chapterId = chapter.id,
                        chapterUrl = chapter.url,
                        version = tachiyomi.source.local.image.LocalChapterCover.versionOf(
                            chapterVersion = chapter.version,
                            dateUpload = chapter.dateUpload,
                        ),
                    ),
                )
                val bytes = coverFile?.takeIf { it.isFile }?.readBytes()
                if (bytes == null || bytes.isEmpty()) {
                    withUIContext { context.toast(MR.strings.local_folder_cover_read_chapter_failed) }
                    return@launchIO
                }

                val coverManager = Injekt.get<tachiyomi.source.local.image.LocalCoverManager>()
                val coverCache = Injekt.get<CoverCache>()
                val coverUpdateStore = Injekt.get<MangaCoverUpdateStore>()
                val sourceManager = Injekt.get<SourceManager>()

                // 替换前拍取旧封面快照，区分「显式自定义封面」与「默认首图」以支持无损撤销。
                val latestBefore = mangaRepository.getMangaByIdOrNull(mangaId) ?: currentManga
                val hadExplicitCustomCover = MiennaSyncMapper.isExplicitCustomCover(
                    memo = latestBefore.memo,
                    hasCoverCacheCustomFile = coverCache.getCustomCoverFile(mangaId).exists(),
                )
                val previousBytes = if (hadExplicitCustomCover) {
                    runCatching {
                        coverManager.find(latestBefore.url)?.openInputStream()?.use { it.readBytes() }
                            ?: coverCache.getCustomCoverFile(mangaId).takeIf { it.isFile }?.readBytes()
                    }.getOrNull()
                } else {
                    null
                }
                val previousCoverHash = MiennaSyncMapper.readMemoString(
                    latestBefore.memo,
                    MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_HASH,
                )
                val previousSourceChapterRel = MiennaSyncMapper.readMemoString(
                    latestBefore.memo,
                    MiennaSyncMapper.MEMO_KEY_COVER_CHAPTER_REL,
                )
                val previousSourcePageIndex = MiennaSyncMapper.readMemoLong(
                    latestBefore.memo,
                    MiennaSyncMapper.MEMO_KEY_COVER_PAGE_INDEX,
                )

                latestBefore.editCover(
                    coverManager = coverManager,
                    stream = bytes.inputStream(),
                    updateManga = updateManga,
                    coverCache = coverCache,
                    coverUpdateStore = coverUpdateStore,
                    sourceManager = sourceManager,
                    sourceChapterRel = LocalFolderStore.normalizeRelPath(chapter.url),
                    sourcePageIndex = 0,
                )

                withUIContext {
                    undoPill.show(context.stringResource(MR.strings.manga_cover_updated_from_chapter)) {
                        withIOContext {
                            restoreMangaCoverSnapshot(
                                hadExplicitCustomCover = hadExplicitCustomCover,
                                previousBytes = previousBytes,
                                previousCoverHash = previousCoverHash,
                                previousSourceChapterRel = previousSourceChapterRel,
                                previousSourcePageIndex = previousSourcePageIndex,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to set manga cover from chapter ${chapter.url}" }
                withUIContext { context.toast(MR.strings.manga_cover_set_failed) }
            }
        }
    }

    private suspend fun restoreMangaCoverSnapshot(
        hadExplicitCustomCover: Boolean,
        previousBytes: ByteArray?,
        previousCoverHash: String?,
        previousSourceChapterRel: String?,
        previousSourcePageIndex: Long?,
    ) {
        val latest = mangaRepository.getMangaByIdOrNull(mangaId) ?: return
        if (!latest.isLocal()) return
        val coverManager = Injekt.get<tachiyomi.source.local.image.LocalCoverManager>()
        val coverCache = Injekt.get<CoverCache>()
        val coverUpdateStore = Injekt.get<MangaCoverUpdateStore>()
        val sourceManager = Injekt.get<SourceManager>()
        val localSource = sourceManager.get(LocalSource.ID) as? LocalSource
        // 推进单调 LWW 时间戳，避免撤销结果在跨端同步中被旧时间戳覆盖。
        val restoreNow = maxOf(
            System.currentTimeMillis(),
            MiennaSyncMapper.latestCoverMutationAt(latest.memo) + 1L,
        )
        if (hadExplicitCustomCover && previousBytes != null && previousBytes.isNotEmpty()) {
            val coverUri = coverManager.update(latest.toSManga(), previousBytes.inputStream())?.uri?.toString()
                ?: return
            coverCache.deleteCustomCover(mangaId)
            val restoredMemo = MiennaSyncMapper.withCustomCoverMeta(
                memo = latest.memo,
                updatedAtMs = restoreNow,
                coverHash = previousCoverHash,
                sourceChapterRel = previousSourceChapterRel,
                sourcePageIndex = previousSourcePageIndex,
            )
            updateManga.await(
                MangaUpdate(
                    id = mangaId,
                    thumbnailUrl = coverUri,
                    coverLastModified = restoreNow,
                    memo = restoredMemo,
                ),
            )
            runCatching { localSource?.refreshMangaCover(latest.url, coverUri) }
            coverUpdateStore.publish(mangaId, MangaCoverUpdate(coverUri, restoreNow))
        } else {
            coverCache.deleteCustomCover(mangaId)
            val restoredUri = localSource?.resetMangaCoverToDefault(latest.url)
            val restoredMemo = MiennaSyncMapper.withCustomCoverReset(latest.memo, restoreNow)
            updateManga.await(
                MangaUpdate(
                    id = mangaId,
                    thumbnailUrl = restoredUri,
                    coverLastModified = restoreNow,
                    memo = restoredMemo,
                ),
            )
            if (restoredUri != null) {
                coverUpdateStore.publish(mangaId, MangaCoverUpdate(restoredUri, restoreNow))
            }
        }
        runCatching {
            Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                .markLocalDirtyAndScheduleSync()
        }
    }

    /** 将合集内指定分话的当前封面设为该合集的自定义封面（落盘 cover.jpg 并挂全局撤销条）。 */
    fun updateFolderCoverFromChapter(folderRelPath: String, chapter: Chapter) {
        val currentManga = successState?.manga ?: return
        val store = localFolderStore ?: return
        if (!currentManga.isLocal()) return
        viewModelScope.launchIO {
            try {
                val chapterCoverManager = Injekt.get<tachiyomi.source.local.image.LocalChapterCoverManager>()
                val coverFile = chapterCoverManager.getOrCreate(
                    tachiyomi.source.local.image.LocalChapterCover(
                        chapterId = chapter.id,
                        chapterUrl = chapter.url,
                        version = tachiyomi.source.local.image.LocalChapterCover.versionOf(
                            chapterVersion = chapter.version,
                            dateUpload = chapter.dateUpload,
                        ),
                    ),
                )
                val bytes = coverFile?.takeIf { it.isFile }?.readBytes()
                if (bytes == null || bytes.isEmpty()) {
                    withUIContext { context.toast(MR.strings.local_folder_cover_read_chapter_failed) }
                    return@launchIO
                }
                val coverManager = Injekt.get<tachiyomi.source.local.image.LocalCoverManager>()

                // 替换前拍取旧合集封面快照以支持一键撤销。
                val previousFolder = store.getByRelPath(folderRelPath)
                val previousBytes = runCatching {
                    coverManager.findFolderCover(folderRelPath)?.openInputStream()?.use { it.readBytes() }
                }.getOrNull()?.takeIf { it.isNotEmpty() }

                val saved = coverManager.updateFolderCover(folderRelPath, bytes) ?: return@launchIO
                val sha256 = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                val setNow = maxOf(
                    System.currentTimeMillis(),
                    (previousFolder?.customCoverUpdatedAt ?: 0L) + 1L,
                )
                store.setCustomCover(
                    mangaId = currentManga.id,
                    folderRelPath = folderRelPath,
                    customCoverHash = sha256,
                    coverSourceChapterRel = LocalFolderStore.normalizeRelPath(chapter.url),
                    coverSourcePageIndex = 0L,
                    nowMs = setNow,
                )
                runCatching {
                    Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                        .markLocalDirtyAndScheduleSync()
                }
                withUIContext {
                    undoPill.show(context.stringResource(MR.strings.local_folder_cover_updated)) {
                        withIOContext {
                            val latestFolder = store.getByRelPath(folderRelPath)
                            val restoreNow = maxOf(
                                System.currentTimeMillis(),
                                (latestFolder?.customCoverUpdatedAt ?: setNow) + 1L,
                            )
                            if (previousBytes != null) {
                                coverManager.updateFolderCover(folderRelPath, previousBytes)
                                val restoredHash = previousFolder?.customCoverHash?.takeIf { it.isNotBlank() }
                                    ?: java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(previousBytes)
                                        .joinToString("") { "%02x".format(it) }
                                store.setCustomCover(
                                    mangaId = currentManga.id,
                                    folderRelPath = folderRelPath,
                                    customCoverHash = restoredHash,
                                    coverSourceChapterRel = previousFolder?.coverSourceChapterRel,
                                    coverSourcePageIndex = previousFolder?.coverSourcePageIndex,
                                    nowMs = restoreNow,
                                )
                            } else {
                                runCatching { coverManager.deleteFolderCover(folderRelPath) }
                                store.resetCustomCover(
                                    mangaId = currentManga.id,
                                    folderRelPath = folderRelPath,
                                    nowMs = restoreNow,
                                )
                            }
                            runCatching {
                                Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                                    .markLocalDirtyAndScheduleSync()
                            }
                        }
                    }
                }
                logcat(LogPriority.DEBUG) { "Updated folder cover from chapter ${chapter.url} -> ${saved.uri}" }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to set folder cover from chapter ${chapter.url}" }
                withUIContext { context.toast(MR.strings.local_folder_cover_set_failed) }
            }
        }
    }

    /** 将同作品内指定分话移入已有三层合集子目录（支持跨合集转移与合集合并），保留章节 ID 与全部元数据并挂全局撤销条。 */
    fun absorbChaptersIntoFolder(
        chapters: List<Chapter>,
        targetFolderRelPath: String,
        targetFolderTitle: String,
        sourceFolderRelPath: String? = null,
        onSourceFolderEmptied: (() -> Unit)? = null,
        onSourceFolderRestored: ((String) -> Unit)? = null,
    ) {
        val currentManga = successState?.manga ?: return
        if (!currentManga.isLocal() || chapters.isEmpty()) return
        viewModelScope.launchIO {
            val service = LocalFolderOrganizationService(context)
            when (val outcome = service.moveChaptersToFolder(currentManga, chapters, targetFolderRelPath)) {
                is LocalFolderOrganizationService.Outcome.Success -> {
                    if (outcome.movedCount <= 0) return@launchIO
                    val snapshot = outcome.undoSnapshot
                    val emptiedSource = sourceFolderRelPath != null &&
                        snapshot?.cleanedFolders?.any { it.folderRelPath == sourceFolderRelPath } == true
                    if (emptiedSource) {
                        withUIContext { onSourceFolderEmptied?.invoke() }
                    }
                    val msg = if (outcome.movedCount == 1) {
                        context.stringResource(MR.strings.local_folder_absorbed_one_undo)
                    } else {
                        context.stringResource(
                            MR.strings.local_folder_absorbed_many_undo,
                            outcome.movedCount,
                        )
                    }
                    if (snapshot != null) {
                        withUIContext {
                            undoPill.show(msg) {
                                if (service.undo(snapshot) && emptiedSource && sourceFolderRelPath != null) {
                                    withUIContext { onSourceFolderRestored?.invoke(sourceFolderRelPath) }
                                }
                            }
                        }
                    }
                }
                is LocalFolderOrganizationService.Outcome.AlreadyExists -> {
                    withUIContext {
                        context.toast(
                            context.stringResource(MR.strings.local_folder_already_exists, outcome.folderName),
                        )
                    }
                }
                is LocalFolderOrganizationService.Outcome.Failure -> {
                    withUIContext { context.toast(MR.strings.local_folder_organize_failed) }
                }
            }
        }
    }

    /** 将同作品内多张单篇卡片原地打包新建三层合集子目录并挂全局撤销条。 */
    fun createFolderFromChapters(
        chapters: List<Chapter>,
        folderName: String,
        targetCustomOrder: Long? = null,
    ) {
        val currentManga = successState?.manga ?: return
        if (!currentManga.isLocal() || chapters.isEmpty()) return
        viewModelScope.launchIO {
            val service = LocalFolderOrganizationService(context)
            when (
                val outcome = service.createFolderFromChapters(
                    manga = currentManga,
                    chapters = chapters,
                    folderName = folderName,
                    targetCustomOrder = targetCustomOrder,
                )
            ) {
                is LocalFolderOrganizationService.Outcome.Success -> {
                    if (outcome.movedCount <= 0) return@launchIO
                    val msg = context.stringResource(
                        MR.strings.local_folder_created_undo,
                        outcome.movedCount,
                    )
                    val snapshot = outcome.undoSnapshot
                    if (snapshot != null) {
                        withUIContext {
                            undoPill.show(msg) { service.undo(snapshot) }
                        }
                    }
                }
                is LocalFolderOrganizationService.Outcome.AlreadyExists -> {
                    withUIContext {
                        context.toast(
                            context.stringResource(MR.strings.local_folder_already_exists, outcome.folderName),
                        )
                    }
                }
                is LocalFolderOrganizationService.Outcome.Failure -> {
                    withUIContext { context.toast(MR.strings.local_folder_organize_failed) }
                }
            }
        }
    }

    /** 将合集内指定分话移回作者顶层；合集搬空时自动通知 UI 退出合集，撤销时完整复原合集与封面。 */
    fun ejectChaptersFromFolder(
        folderRelPath: String,
        folderTitle: String,
        chapters: List<Chapter>,
        onFolderEmptied: () -> Unit,
        onFolderRestored: (String) -> Unit,
    ) {
        val currentManga = successState?.manga ?: return
        if (!currentManga.isLocal() || chapters.isEmpty()) return
        viewModelScope.launchIO {
            val service = LocalFolderOrganizationService(context)
            when (val outcome = service.moveChaptersOutOfFolder(currentManga, folderRelPath, chapters)) {
                is LocalFolderOrganizationService.Outcome.Success -> {
                    if (outcome.movedCount <= 0) return@launchIO
                    if (outcome.folderEmptied) {
                        withUIContext { onFolderEmptied() }
                    }
                    val msg = when {
                        outcome.folderEmptied -> context.stringResource(
                            MR.strings.local_folder_ejected_emptied_undo,
                        )
                        outcome.movedCount == 1 -> context.stringResource(MR.strings.local_folder_ejected_one_undo)
                        else -> context.stringResource(MR.strings.local_folder_ejected_many_undo, outcome.movedCount)
                    }
                    val snapshot = outcome.undoSnapshot
                    if (snapshot != null) {
                        val wasEmptied = outcome.folderEmptied
                        withUIContext {
                            undoPill.show(msg) {
                                if (service.undo(snapshot) && wasEmptied) {
                                    withUIContext { onFolderRestored(folderRelPath) }
                                }
                            }
                        }
                    }
                }
                is LocalFolderOrganizationService.Outcome.AlreadyExists -> {
                    withUIContext {
                        context.toast(
                            context.stringResource(MR.strings.local_folder_already_exists, outcome.folderName),
                        )
                    }
                }
                is LocalFolderOrganizationService.Outcome.Failure -> {
                    withUIContext { context.toast(MR.strings.local_folder_organize_failed) }
                }
            }
        }
    }

    /** 一键解散合集：将全部子篇移回作者顶层并清理空目录，撤销时完整恢复合集与封面。 */
    fun dissolveFolder(
        folderRelPath: String,
        folderTitle: String,
        chapters: List<Chapter>,
        onFolderEmptied: () -> Unit,
        onFolderRestored: (String) -> Unit,
    ) {
        val currentManga = successState?.manga ?: return
        if (!currentManga.isLocal() || chapters.isEmpty()) return
        viewModelScope.launchIO {
            val service = LocalFolderOrganizationService(context)
            when (val outcome = service.moveChaptersOutOfFolder(currentManga, folderRelPath, chapters)) {
                is LocalFolderOrganizationService.Outcome.Success -> {
                    if (outcome.movedCount <= 0) return@launchIO
                    if (outcome.folderEmptied) {
                        withUIContext { onFolderEmptied() }
                    }
                    val msg = context.stringResource(MR.strings.local_folder_dissolved_undo, folderTitle)
                    val snapshot = outcome.undoSnapshot
                    if (snapshot != null) {
                        val wasEmptied = outcome.folderEmptied
                        withUIContext {
                            undoPill.show(msg) {
                                if (service.undo(snapshot) && wasEmptied) {
                                    withUIContext { onFolderRestored(folderRelPath) }
                                }
                            }
                        }
                    }
                }
                is LocalFolderOrganizationService.Outcome.AlreadyExists -> {
                    withUIContext {
                        context.toast(
                            context.stringResource(MR.strings.local_folder_already_exists, outcome.folderName),
                        )
                    }
                }
                is LocalFolderOrganizationService.Outcome.Failure -> {
                    withUIContext { context.toast(MR.strings.local_folder_organize_failed) }
                }
            }
        }
    }

    /** 显式还原三层作品子文件夹默认封面（删除磁盘 cover.* 并清空自定义封面元信息）。 */
    fun resetFolderCover(folderRelPath: String) {
        val currentManga = successState?.manga ?: return
        val store = localFolderStore ?: return
        if (!currentManga.isLocal()) return
        viewModelScope.launchIO {
            runCatching {
                Injekt.get<tachiyomi.source.local.image.LocalCoverManager>()
                    .deleteFolderCover(folderRelPath)
            }
            store.resetCustomCover(
                mangaId = currentManga.id,
                folderRelPath = folderRelPath,
            )
            runCatching {
                Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                    .markLocalDirtyAndScheduleSync()
            }
        }
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data class Success(
            val manga: Manga,
            val source: Source,
            val isFromSource: Boolean,
            val chapters: List<ChapterList.Item>,
            val chapterScope: ChapterScope,
            val personalLists: List<PersonalList> = emptyList(),
            val mangaPersonalListBadges: List<Pair<PersonalList, String>> = emptyList(),
            val chapterPersonalLists: Map<Long, List<PersonalList>> = emptyMap(),
            val goodDoujinChapterIds: Set<Long>,
            val localFolders: List<LocalFolder> = emptyList(),
            val availableScanlators: Set<String>,
            val excludedScanlators: Set<String>,
            val trackingCount: Int = 0,
            val hasLoggedInTrackers: Boolean = false,
            val isRefreshingData: Boolean = false,
            val dialog: Dialog? = null,
            val hasPromptedToAddBefore: Boolean = false,
        ) : State {
            val processedChapters by lazy {
                chapters.applyFilters(manga).toList()
            }

            val isAnySelected by lazy {
                chapters.fastAny { it.selected }
            }

            val chapterListItems by lazy {
                processedChapters
            }

            val scanlatorFilterActive: Boolean
                get() = excludedScanlators.intersect(availableScanlators).isNotEmpty()

            val filterActive: Boolean
                get() = chapterScope != ChapterScope.ALL ||
                    scanlatorFilterActive ||
                    manga.chaptersFiltered()

            /**
             * Applies the view filters to the list of chapters obtained from the database.
             * @return an observable of the list of chapters filtered and sorted.
             */
            private fun List<ChapterList.Item>.applyFilters(
                manga: Manga,
            ): Sequence<ChapterList.Item> {
                val isLocalManga = manga.isLocal()
                val unreadFilter = manga.unreadFilter
                val downloadedFilter = manga.downloadedFilter
                val bookmarkedFilter = manga.bookmarkedFilter
                val mangaListIds = mangaPersonalListBadges.mapTo(hashSetOf()) { it.first.id }
                val chapterListIdMap = chapterPersonalLists.mapValues { (_, lists) ->
                    lists.mapTo(hashSetOf()) { it.id }
                }
                return asSequence()
                    // The scope narrows to the chapters that put the work on the list the reader
                    // came from, so it reads the mark stores the same way the browse list does.
                    .filter {
                        chapterScope.includes(
                            chapterId = it.id,
                            mangaPersonalListIds = mangaListIds,
                            chapterPersonalListIds = chapterListIdMap,
                            goodDoujinChapterIds = goodDoujinChapterIds,
                        )
                    }
                    .filter { (chapter) -> applyFilter(unreadFilter) { !chapter.read } }
                    .filter { (chapter) -> applyFilter(bookmarkedFilter) { chapter.bookmark } }
                    .filter { applyFilter(downloadedFilter) { it.isDownloaded || isLocalManga } }
                    .sortedWith { (chapter1), (chapter2) -> getChapterSort(manga).invoke(chapter1, chapter2) }
            }
        }
    }
}

/** Chapter ids of one work's marks, read out of a mark store's whole list. */
private fun List<MangaMark>.chapterIdsOf(mangaId: Long): Set<Long> =
    filterTo(mutableSetOf()) { it.mangaId == mangaId }.mapTo(mutableSetOf()) { it.chapterId }

private data class ResolvedMangaPersonalLists(
    val allLists: List<PersonalList>,
    val mangaBadges: List<Pair<PersonalList, String>>,
    val chapterLists: Map<Long, List<PersonalList>>,
)

private fun resolvePersonalListsForManga(
    mangaId: Long,
    lists: List<PersonalList>,
    items: List<PersonalListItem>,
): ResolvedMangaPersonalLists {
    val listById = lists.associateBy { it.id }
    val orderIndex = lists.withIndex().associate { (index, list) -> list.id to index }
    val relevant = items.filter { it.mangaId == mangaId }
    val mangaBadges = relevant
        .filter { it.chapterId == null }
        .mapNotNull { item -> listById[item.listId]?.let { it to item.note } }
        .sortedBy { orderIndex[it.first.id] ?: Int.MAX_VALUE }
    val chapterLists = relevant
        .filter { it.chapterId != null }
        .groupBy { it.chapterId!! }
        .mapValues { (_, listItems) ->
            listItems
                .mapNotNull { listById[it.listId] }
                .distinctBy { it.id }
                .sortedBy { orderIndex[it.id] ?: Int.MAX_VALUE }
        }
    return ResolvedMangaPersonalLists(
        allLists = lists,
        mangaBadges = mangaBadges,
        chapterLists = chapterLists,
    )
}

internal data class RandomGoodDoujinResult(
    val hasEntries: Boolean,
    val mangaId: Long?,
)

@Immutable
sealed class ChapterList {
    @Immutable
    data class Item(
        val chapter: Chapter,
        val downloadState: Download.State,
        val downloadProgress: Int,
        val selected: Boolean = false,
    ) : ChapterList() {
        val id = chapter.id
        val isDownloaded = downloadState == Download.State.DOWNLOADED
    }
}
