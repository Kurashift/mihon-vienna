package eu.kanade.tachiyomi.ui.reader

import android.app.Application
import android.net.Uri
import androidx.annotation.IntRange
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.LocalRandomScope
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.data.manga.RandomSelectionCooldown
import eu.kanade.tachiyomi.data.mienna.MiennaIdentityCache
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import eu.kanade.tachiyomi.ui.browse.source.browse.LocalReadingFilter
import eu.kanade.tachiyomi.ui.reader.loader.ArchivePageLoader
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage.DeletionTarget
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.util.chapter.filterDownloaded
import eu.kanade.tachiyomi.util.chapter.removeDuplicates
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaProgress
import tachiyomi.domain.manga.model.withLocalChapterDisplayMode
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.presentation.core.components.material.SNACKBAR_ACTION_TIMEOUT_MILLIS
import tachiyomi.presentation.core.components.material.SnackbarTimeout
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.getValue
import kotlin.time.Clock

/**
 * Presenter used by the activity to perform background operations.
 */
class ReaderViewModel @JvmOverloads constructor(
    private val savedState: SavedStateHandle,
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val imageSaver: ImageSaver = Injekt.get(),
    val readerPreferences: ReaderPreferences = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val trackPreferences: TrackPreferences = Injekt.get(),
    private val trackChapter: TrackChapter = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val chapterRepository: ChapterRepository = Injekt.get(),
    private val getNextChapters: GetNextChapters = Injekt.get(),
    private val upsertHistory: UpsertHistory = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val getIncognitoState: GetIncognitoState = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val goodDoujinStore: GoodDoujinStore = Injekt.get(),
    private val localFolderStore: LocalFolderStore = Injekt.get(),
    val personalListStore: PersonalListStore = Injekt.get(),
    private val randomSelectionCooldown: RandomSelectionCooldown = Injekt.get(),
    private val localRandomScope: LocalRandomScope = Injekt.get(),
    private val pageDeletionService: ReaderPageDeletionService = Injekt.get(),
    private val miennaSyncService: MiennaSyncService = Injekt.get(),
) : ViewModel() {

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    /**
     * Ids of the manga and chapter the reader was launched with, taken from the activity intent.
     */
    val mangaId = savedState.get<Long>("manga") ?: -1L
    private val initialChapterId = savedState.get<Long>("chapter") ?: -1L

    val hasValidArgs = mangaId != -1L && initialChapterId != -1L

    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val eventFlow = eventChannel.receiveAsFlow()

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    /**
     * The chapter id of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterId = savedState.get<Long>("chapter_id") ?: -1L
        set(value) {
            savedState["chapter_id"] = value
            field = value
        }

    /**
     * The visible page index of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterPageIndex = savedState.get<Int>("page_index") ?: -1
        set(value) {
            savedState["page_index"] = value
            field = value
        }

    /**
     * The chapter the saved [chapterPageIndex] belongs to, restored from process kill. It stays
     * fixed for the lifetime of this ViewModel so a page index saved for one chapter is never
     * applied to a different chapter.
     */
    private val restoredChapterId = savedState.get<Long>("chapter_id") ?: -1L

    /**
     * Whether the restored page index has been consumed for the currently loaded chapter, so the
     * process-death recovery is applied at most once and never races a chapter change.
     */
    private var restoredPageConsumed = false

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ChapterLoader? = null

    private val historyRecorder = ReaderHistoryRecorder(
        upsert = upsertHistory::await,
        onError = { logcat(LogPriority.ERROR, it) },
    )

    private var chapterToDownload: Download? = null
    private var pendingPageDeletion: PendingPageDeletion? = null
    private val committingPageDeletions = mutableListOf<PendingPageDeletion>()
    private val pageDeletionTimer = SnackbarTimeout(viewModelScope, SNACKBAR_ACTION_TIMEOUT_MILLIS) {
        commitPageDeletion()
    }
    private var pageDeletionRevision = 0
    private var suppressPageChangedUntilNanos = 0L

    private val preloadMutex = Mutex()
    private val preloadingChapters = mutableSetOf<ReaderChapter>()
    private val chapterLoadGeneration = AtomicLong(0)
    private var activeNewChapterJob: Job? = null
    private val randomTargetWarmupMutex = Mutex()
    private var preloadedJump = RandomJumpPreloadCache.take(mangaId, initialChapterId)
    private val chapterReadingSessions = ConcurrentHashMap<Long, ChapterReadingSession>()
    private val chapterProgressBaselines = ConcurrentHashMap<Long, ChapterProgressBaseline>()
    private val chapterProgressMutex = Mutex()
    private val chapterProgressSequence = AtomicLong()
    private val latestChapterProgressSequences = ConcurrentHashMap<Long, Long>()
    private val progressSession = ReaderProgressSession()
    private var lastSelectedChapterId: Long? = null

    private val unfilteredChapterList by lazy {
        val manga = manga!!
        runBlocking { getChaptersByMangaId.await(manga.id, applyScanlatorFilter = false) }
    }

    /**
     * Chapter list for the active manga. It's retrieved lazily and should be accessed for the first
     * time in a background thread to avoid blocking the UI.
     */
    private val chapterList by lazy {
        val manga = manga!!
        val chapters = preloadedJump?.chapters
            ?: runBlocking { getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true) }

        val selectedChapter = chapters.find { it.id == chapterId }
            ?: chapters.firstOrNull()
            ?: error("Chapter list is empty")

        val chaptersForReader = when {
            (readerPreferences.skipRead.get() || readerPreferences.skipFiltered.get()) -> {
                val filteredChapters = chapters.filterNot {
                    when {
                        readerPreferences.skipRead.get() && it.read -> true
                        readerPreferences.skipFiltered.get() -> {
                            (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_READ && !it.read) ||
                                (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_UNREAD && it.read) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_DOWNLOADED &&
                                        !downloadManager.isChapterDownloaded(
                                            it.name,
                                            it.scanlator,
                                            it.url,
                                            manga.title,
                                            manga.source,
                                        )
                                    ) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_NOT_DOWNLOADED &&
                                        downloadManager.isChapterDownloaded(
                                            it.name,
                                            it.scanlator,
                                            it.url,
                                            manga.title,
                                            manga.source,
                                        )
                                    ) ||
                                (
                                    manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_BOOKMARKED && !it.bookmark
                                    ) ||
                                (
                                    manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_NOT_BOOKMARKED && it.bookmark
                                    )
                        }
                        else -> false
                    }
                }

                if (filteredChapters.any { it.id == chapterId }) {
                    filteredChapters
                } else {
                    filteredChapters + listOf(selectedChapter)
                }
            }
            else -> chapters
        }

        chaptersForReader
            .sortedWith(getChapterSort(manga, sortDescending = false))
            .run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(selectedChapter)
                } else {
                    this
                }
            }
            .run {
                if (basePreferences.downloadedOnly.get()) {
                    filterDownloaded(manga)
                } else {
                    this
                }
            }
            .run {
                if (any { it.id == selectedChapter.id }) {
                    this
                } else {
                    (this + selectedChapter).sortedWith(getChapterSort(manga, sortDescending = false))
                }
            }
            .map(::ReaderChapter)
    }

    private val incognitoMode: Boolean by lazy { getIncognitoState.await(manga?.source) }
    private val downloadAheadAmount = downloadPreferences.autoDownloadWhileReading.get()

    init {
        goodDoujinStore.marks
            .onEach { marks ->
                val currentChapterId = state.value.currentChapter?.chapter?.id
                mutableState.update {
                    it.copy(
                        goodDoujinMarked = currentChapterId != null &&
                            marks.any { mark -> mark.chapterId == currentChapterId },
                    )
                }
            }
            .launchIn(viewModelScope)

        personalListStore.items
            .onEach { items ->
                val currentMangaId = state.value.manga?.id
                val currentChapterId = state.value.currentChapter?.chapter?.id
                mutableState.update {
                    it.copy(
                        inPersonalLists = currentMangaId != null && items.any { item ->
                            item.mangaId == currentMangaId &&
                                (item.chapterId == null || item.chapterId == currentChapterId)
                        },
                    )
                }
            }
            .launchIn(viewModelScope)

        // To save state
        state.map { it.viewerChapters?.currChapter }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { currentChapter ->
                // The page index to open at is decided in loadChapter; here we only track which
                // chapter is active for state restoration.
                chapterId = currentChapter.chapter.id!!
            }
            .launchIn(viewModelScope)

        readerPreferences.loopLocalChapters.changes()
            .drop(1)
            .onEach { refreshAdjacentChapters() }
            .launchIn(viewModelScope)

        miennaSyncService.remoteChapterRevision
            .drop(1)
            .onEach {
                val currId = state.value.currentChapter?.chapter?.id ?: return@onEach
                val latest = withIOContext { chapterRepository.getChapterById(currId) } ?: return@onEach
                inspectRemoteChapterProgress(latest)
            }
            .launchIn(viewModelScope)

        if (hasValidArgs) {
            viewModelScope.launch { init() }
            viewModelScope.launchIO { observeChapterReadProgress() }
        }
    }

    private suspend fun observeChapterReadProgress() {
        var previousAllRead: Boolean? = null
        chapterRepository.getChapterByMangaIdAsFlow(mangaId, applyScanlatorFilter = false)
            .map { chapters -> chapters.count { it.read } to chapters.size }
            .distinctUntilChanged()
            .collect { (readCount, totalCount) ->
                mutableState.update {
                    it.copy(
                        readChaptersCount = readCount,
                        totalChaptersCount = totalCount,
                    )
                }
                if (totalCount > 0) {
                    val nowAllRead = readCount == totalCount
                    if (shouldNotifyAllChaptersRead(previousAllRead, nowAllRead, totalCount)) {
                        eventChannel.trySend(Event.AllChaptersRead)
                    }
                    previousAllRead = nowAllRead
                }
            }
    }

    override fun onCleared() {
        handOffPendingPageDeletion()
        pageDeletionTimer.cancel()
        val currentChapters = state.value.viewerChapters
        if (currentChapters != null) {
            currentChapters.unref()
            chapterToDownload?.let {
                downloadManager.addDownloadsToStartOfQueue(listOf(it))
            }
        }
        miennaSyncService.markLocalDirtyAndScheduleSync(debounceMs = 2_000L)
    }

    /**
     * Hands a still-undoable page deletion over to the app-level service.
     *
     * Called as soon as the reader starts finishing, not from [onCleared]: the main window has to
     * already hold the pending deletion when it becomes visible, otherwise the pill blinks out
     * with the reader's window and pops back in once this activity is gone.
     *
     * The reader's own count is left alone on purpose. Its pill has to stay on screen while its
     * window fades out, so the two windows draw the same pill in the same place for that frame
     * instead of one disappearing before the other arrives.
     */
    fun handOffPendingPageDeletion() {
        val pending = pendingPageDeletion ?: return
        pendingPageDeletion = null
        committingPageDeletions += pending
        pageDeletionService.deferAfterReaderExit(
            targets = pending.targets.map { it.target },
            count = pending.targets.size,
            revision = pageDeletionRevision,
            deadlineMillis = pageDeletionTimer.deadlineMillis,
            onComplete = { completePageDeletion(pending, it) },
        )
        // The service owns the deadline from here; two timers would commit twice.
        pageDeletionTimer.cancel()
    }

    /**
     * Called when the user pressed the back button and is going to leave the reader. Used to
     * trigger deletion of the downloaded chapters.
     */
    fun onActivityFinish() {
        deletePendingChapters()
    }

    /**
     * Initializes this presenter with the [mangaId] and [initialChapterId] the reader was launched
     * with. This method will fetch the manga from the database and initialize the initial chapter.
     * Failures are reported through [State.initError].
     */
    private suspend fun init() {
        withIOContext {
            try {
                val manga = (
                    preloadedJump?.manga
                        ?: getManga.await(mangaId)
                        ?: error("Requested manga of id $mangaId not found")
                    )
                    .withLocalChapterDisplayMode(libraryPreferences.localChapterDisplayMode.get())
                sourceManager.isInitialized.first { it }
                mutableState.update { it.copy(manga = manga) }
                if (chapterId == -1L) chapterId = initialChapterId

                val context = Injekt.get<Application>()
                val source = sourceManager.getOrStub(manga.source)
                loader = ChapterLoader(context, downloadManager, downloadProvider, manga, source)

                val targetChapter = chapterList.firstOrNull { chapterId == it.chapter.id }
                    ?: chapterList.firstOrNull()
                    ?: error("Chapter list is empty")
                loadChapter(loader!!, targetChapter)
                preloadedJump = null
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                mutableState.update { it.copy(initError = e) }
            }
        }
    }

    /**
     * 在加载或预加载某章前，从数据库同步该章最新已读状态与页码，
     * 打破 [chapterList] `by lazy` 在整次阅读期间冻结导致的跨端同步/外部改动不可见问题。
     */
    private suspend fun refreshChapterStateFromDb(chapter: ReaderChapter) {
        val cid = chapter.chapter.id ?: return
        val fresh = chapterRepository.getChapterById(cid) ?: return
        chapter.chapter.read = fresh.read
        chapter.chapter.last_page_read = fresh.lastPageRead.toInt()
        if (fresh.totalPages > 0L) {
            chapter.chapter.total_pages = fresh.totalPages.toInt()
        }
    }

    /**
     * Loads the given [chapter] with this [loader] and updates the currently active chapters.
     * Callers must handle errors.
     */
    private suspend fun loadChapter(
        loader: ChapterLoader,
        chapter: ReaderChapter,
        expectedGeneration: Long? = null,
    ): ViewerChapters {
        refreshChapterStateFromDb(chapter)
        loader.loadChapter(chapter)

        // Decide the page this chapter opens at once it is loaded. The restored page index is a
        // one-shot: it is applied only to the chapter it was saved for, and only once, so a later
        // chapter change can never reuse a stale index.
        if (!restoredPageConsumed && chapterPageIndex >= 0 && chapter.chapter.id == restoredChapterId) {
            restoredPageConsumed = true
            chapter.requestedPage = chapterPageIndex
        } else {
            chapter.requestedPage = chapter.resumePageIndex()
        }

        // Persist the total page count so the chapter list can show read progress. A completed
        // chapter is a terminal state: once its real page count is known, its stored progress is
        // normalized to the final page as well.
        chapter.pages?.size?.let { totalPages ->
            val previousTotalPages = chapter.chapter.total_pages
            val previousLastPageRead = chapter.chapter.last_page_read
            chapter.chapter.total_pages = totalPages

            // Normalize legacy progress whose total page count was unknown until now. An unread
            // chapter with last_page_read >= totalPages would otherwise resume on the last page
            // and instantly complete when the page settles.
            var normalizedLastPageRead: Long? = null
            if (chapter.chapter.read) {
                chapter.chapter.last_page_read = totalPages
                normalizedLastPageRead = totalPages.toLong()
            } else if (previousTotalPages == 0 && previousLastPageRead >= totalPages) {
                chapter.chapter.last_page_read = 0
                normalizedLastPageRead = 0L
            }

            val progressChanged = previousTotalPages != totalPages ||
                (normalizedLastPageRead != null && previousLastPageRead.toLong() != normalizedLastPageRead)
            chapter.chapter.id?.takeIf { progressChanged }?.let { chapterId ->
                updateChapter.await(
                    ChapterUpdate(
                        id = chapterId,
                        totalPages = totalPages.toLong(),
                        lastPageRead = normalizedLastPageRead,
                    ),
                )
            }
        }
        chapter.chapter.id?.let { cid ->
            chapterProgressBaselines[cid] = ChapterProgressBaseline(
                read = chapter.chapter.read,
                lastPageRead = chapter.chapter.last_page_read.toLong(),
            )
        }

        val chapterPos = chapterList.indexOf(chapter)
        val (prevChapter, nextChapter) = resolveAdjacentChapters(
            chapters = chapterList,
            currentIndex = chapterPos,
            loopChapters = shouldLoopLocalChapters(),
        )
        val newChapters = ViewerChapters(
            chapter,
            prevChapter,
            nextChapter,
        )

        withUIContext {
            // 若期间已有更新的切篇请求产生，丢弃过期加载结果，防止并发覆写 viewerChapters 与错位落盘
            if (expectedGeneration != null && expectedGeneration != chapterLoadGeneration.get()) {
                return@withUIContext
            }
            if (getCurrentChapter()?.chapter?.id != chapter.chapter.id && getCurrentChapter() != null) {
                updateHistory()
                historyRecorder.restartTimerIfReading()
            }
            mutableState.update {
                // Add new references first to avoid unnecessary recycling
                newChapters.ref()
                it.viewerChapters?.unref()

                chapterToDownload = cancelQueuedDownloads(newChapters.currChapter)
                val currChapterId = newChapters.currChapter.chapter.id
                val currMangaId = it.manga?.id
                it.copy(
                    viewerChapters = newChapters,
                    goodDoujinMarked = goodDoujinStore.marks.value.any { mark ->
                        mark.chapterId == currChapterId
                    },
                    inPersonalLists = currMangaId != null && personalListStore.items.value.any { item ->
                        item.mangaId == currMangaId &&
                            (item.chapterId == null || item.chapterId == currChapterId)
                    },
                    remoteProgressPrompt = it.remoteProgressPrompt?.takeIf { prompt ->
                        prompt.chapterId == currChapterId
                    },
                )
            }
        }

        return newChapters
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    private fun loadNewChapter(chapter: ReaderChapter) {
        val loader = loader ?: return
        val generation = chapterLoadGeneration.incrementAndGet()
        activeNewChapterJob?.cancel()
        activeNewChapterJob = viewModelScope.launchIO {
            logcat { "Loading ${chapter.chapter.url}" }

            try {
                loadChapter(loader, chapter, expectedGeneration = generation)
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Called when the user is going to load the prev/next chapter through the toolbar buttons.
     */
    private suspend fun loadAdjacent(chapter: ReaderChapter) {
        val loader = loader ?: return
        val generation = chapterLoadGeneration.incrementAndGet()
        activeNewChapterJob?.cancel()

        logcat { "Loading adjacent ${chapter.chapter.url}" }

        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        try {
            withIOContext {
                loadChapter(loader, chapter, expectedGeneration = generation)
            }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            logcat(LogPriority.ERROR, e)
        } finally {
            mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        }
    }

    /**
     * Called when the viewers decide it's a good time to preload a [chapter] and improve the UX so
     * that the user doesn't have to wait too long to continue reading.
     */
    suspend fun preload(chapter: ReaderChapter) {
        val claimed = preloadMutex.withLock {
            chapter.state !is ReaderChapter.State.Loaded &&
                chapter.state != ReaderChapter.State.Loading &&
                preloadingChapters.add(chapter)
        }
        if (!claimed) return

        try {
            preloadChapter(chapter)
        } finally {
            preloadMutex.withLock {
                preloadingChapters.remove(chapter)
            }
        }
    }

    private suspend fun preloadChapter(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded || chapter.state == ReaderChapter.State.Loading) {
            return
        }

        if (chapter.pageLoader?.isLocal == false) {
            val manga = manga ?: return
            val dbChapter = chapter.chapter
            val isDownloaded = downloadManager.isChapterDownloaded(
                dbChapter.name,
                dbChapter.scanlator,
                dbChapter.url,
                manga.title,
                manga.source,
                skipCache = true,
            )
            if (isDownloaded) {
                chapter.state = ReaderChapter.State.Wait
            }
        }

        if (chapter.state != ReaderChapter.State.Wait && chapter.state !is ReaderChapter.State.Error) {
            return
        }

        val loader = loader ?: return
        try {
            logcat { "Preloading ${chapter.chapter.url}" }
            refreshChapterStateFromDb(chapter)
            loader.loadChapter(chapter)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            return
        }
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    fun onViewerLoaded(viewer: Viewer?) {
        mutableState.update {
            it.copy(viewer = viewer)
        }
    }

    /**
     * Called once the reader's first frame is aligned on [page] to record the in-memory session
     * position. Deliberately lighter than [onPageSelected]: it
     * must not trigger a chapter load, preload/download work, or the [Event.PageChanged] display
     * refresh, otherwise the reveal would flash on the first frame.
     */
    fun onInitialPageSelected(page: ReaderPage) {
        if (page is InsertPage) return
        val chapterId = page.chapter.chapter.id ?: return
        lastSelectedChapterId = chapterId
        chapterReadingSessions.putIfAbsent(
            chapterId,
            ChapterReadingSession(
                totalPages = page.chapter.pages?.size ?: return,
                entryDirection = ChapterEntryDirection.Direct,
                alreadyRead = page.chapter.chapter.read,
                lastPageRead = page.chapter.chapter.last_page_read,
            ),
        )
        progressSession.recordInitial(chapterId, page.index)
        updateSessionPage(page.chapter, page)
    }

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, enqueue downloaded chapter deletion, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     */
    internal fun onPageSelected(
        page: ReaderPage,
        userInitiated: Boolean = false,
        entryDirectionHint: ChapterEntryDirection? = null,
    ) {
        // InsertPage doesn't change page progress
        if (page is InsertPage) {
            return
        }

        val selectedChapter = page.chapter
        val pages = selectedChapter.pages ?: return
        val selectedChapterId = selectedChapter.chapter.id ?: return
        val previousChapterId = lastSelectedChapterId

        if (previousChapterId != selectedChapterId) {
            val entryDirection = entryDirectionHint ?: getChapterEntryDirection(selectedChapterId, previousChapterId)
            if (userInitiated &&
                previousChapterId != null &&
                entryDirection == ChapterEntryDirection.Forward
            ) {
                val prevSession = chapterReadingSessions[previousChapterId]
                prevSession?.markForwardBoundaryCrossed()
                if (prevSession?.canCompleteOnForwardExit() == true) {
                    val prevLastIndex = getCurrentChapter()
                        ?.takeIf { it.chapter.id == previousChapterId }
                        ?.pages
                        ?.lastIndex
                    if (prevLastIndex != null && prevLastIndex >= 0) {
                        progressSession.recordSettled(previousChapterId, prevLastIndex)
                    }
                }
            }
            progressSession.beginEntry(selectedChapterId)
            chapterReadingSessions[selectedChapterId] = ChapterReadingSession(
                totalPages = pages.size,
                entryDirection = entryDirection,
                alreadyRead = selectedChapter.chapter.read,
                lastPageRead = selectedChapter.chapter.last_page_read,
            )
        }
        lastSelectedChapterId = selectedChapterId

        if (userInitiated) {
            chapterReadingSessions[selectedChapterId]?.onUserPageSelected(page.index)
        }

        // Track the current page in memory only. The actual DB write happens when the
        // scroll settles (see onScrollSettled) so transient page positions reported
        // while scrolling or loading images never corrupt the stored progress.
        updateSessionPage(selectedChapter, page)

        if (selectedChapter != getCurrentChapter()) {
            logcat { "Setting ${selectedChapter.chapter.url} as active" }
            loadNewChapter(selectedChapter)
        }

        val inDownloadRange = page.number.toDouble() / pages.size > 0.25
        if (inDownloadRange) {
            downloadNextChapters()
        }

        if (System.nanoTime() >= suppressPageChangedUntilNanos) {
            eventChannel.trySend(Event.PageChanged)
        }
    }

    /**
     * Called by viewers once the scroll has settled on [page] (webtoon) or a page has been
     * fully displayed (pager). This is the only point where reading progress is persisted,
     * so intermediate positions during scrolling or layout churn are never written.
     */
    fun onScrollSettled(page: ReaderPage, userInitiated: Boolean = false) {
        if (page is InsertPage) {
            return
        }
        if (pendingPageDeletion?.snapshots?.containsKey(page.chapter) == true ||
            committingPageDeletions.any { page.chapter in it.snapshots }
        ) {
            return
        }
        val chapterId = page.chapter.chapter.id ?: return
        if (userInitiated) {
            chapterReadingSessions[chapterId]?.onUserPageSelected(page.index)
        }
        progressSession.recordSettled(chapterId, page.index)
        val sequence = chapterProgressSequence.incrementAndGet()
        latestChapterProgressSequences[chapterId] = sequence
        viewModelScope.launchNonCancellable {
            persistLatestChapterProgress(page.chapter, page.index, sequence)
        }
    }

    private fun downloadNextChapters() {
        if (downloadAheadAmount == 0) return
        val manga = manga ?: return

        // Only download ahead if current + next chapter is already downloaded too to avoid jank
        if (getCurrentChapter()?.pageLoader !is DownloadPageLoader) return
        val nextChapter = state.value.viewerChapters?.nextChapter?.chapter ?: return

        viewModelScope.launchIO {
            val isNextChapterDownloaded = downloadManager.isChapterDownloaded(
                nextChapter.name,
                nextChapter.scanlator,
                nextChapter.url,
                manga.title,
                manga.source,
            )
            if (!isNextChapterDownloaded) return@launchIO

            val chaptersToDownload = getNextChapters.await(manga.id, nextChapter.id!!).run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(nextChapter.toDomainChapter()!!)
                } else {
                    this
                }
            }.take(downloadAheadAmount)

            downloadManager.downloadChapters(
                manga,
                chaptersToDownload,
            )
        }
    }

    /**
     * Removes [currentChapter] from download queue
     * if setting is enabled and [currentChapter] is queued for download
     */
    private fun cancelQueuedDownloads(currentChapter: ReaderChapter): Download? {
        return downloadManager.getQueuedDownloadOrNull(currentChapter.chapter.id!!)?.also {
            downloadManager.cancelQueuedDownloads(listOf(it))
        }
    }

    /**
     * Determines if deleting option is enabled and nth to last chapter actually exists.
     * If both conditions are satisfied enqueues chapter for delete
     * @param currentChapter current chapter, which is going to be marked as read.
     */
    private fun deleteChapterIfNeeded(currentChapter: ReaderChapter) {
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots.get()
        if (removeAfterReadSlots == -1) return

        // Determine which chapter should be deleted and enqueue
        val currentChapterPosition = chapterList.indexOf(currentChapter)
        val chapterToDelete = chapterList.getOrNull(currentChapterPosition - removeAfterReadSlots)

        // If chapter is completely read, no need to download it
        chapterToDownload = null

        if (chapterToDelete != null) {
            enqueueDeleteReadChapters(chapterToDelete)
        }
    }

    /**
     * Updates the in-memory reading position (page indicator, session resume position).
     * Does not touch the database.
     */
    private fun updateSessionPage(readerChapter: ReaderChapter, page: Page) {
        val pageIndex = page.index

        mutableState.update {
            it.copy(currentPage = pageIndex + 1)
        }
        readerChapter.requestedPage = pageIndex
        chapterPageIndex = pageIndex
    }

    private fun shouldLoopLocalChapters(): Boolean {
        return manga?.isLocal() == true && readerPreferences.loopLocalChapters.get()
    }

    private fun refreshAdjacentChapters() {
        if (manga?.isLocal() != true) return
        val current = state.value.viewerChapters ?: return
        val chapterPos = chapterList.indexOf(current.currChapter)
        if (chapterPos == -1) return
        val (prevChapter, nextChapter) = resolveAdjacentChapters(
            chapters = chapterList,
            currentIndex = chapterPos,
            loopChapters = shouldLoopLocalChapters(),
        )
        if (prevChapter == current.prevChapter && nextChapter == current.nextChapter) return
        val updated = ViewerChapters(current.currChapter, prevChapter, nextChapter)
        mutableState.update {
            updated.ref()
            it.viewerChapters?.unref()
            it.copy(viewerChapters = updated)
        }
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    private fun getChapterEntryDirection(
        selectedChapterId: Long,
        previousChapterId: Long?,
    ): ChapterEntryDirection {
        return resolveChapterEntryDirection(
            selectedChapterId = selectedChapterId,
            previousChapterId = previousChapterId,
            chapterIds = chapterList.mapNotNull { it.chapter.id },
            loopChapters = shouldLoopLocalChapters(),
        )
    }

    private suspend fun persistLatestChapterProgress(
        readerChapter: ReaderChapter,
        pageIndex: Int,
        sequence: Long,
        completingOnExit: Boolean = false,
    ) {
        val chapterId = readerChapter.chapter.id ?: return
        chapterProgressMutex.withLock {
            if (latestChapterProgressSequences[chapterId] != sequence) return@withLock
            updateChapterProgress(readerChapter, pageIndex, completingOnExit)
            latestChapterProgressSequences.remove(chapterId, sequence)
        }
    }

    /**
     * Persists the chapter progress (last read page and whether it's read)
     * if incognito mode isn't on. Only called once the reading position is stable.
     */
    private suspend fun updateChapterProgress(
        readerChapter: ReaderChapter,
        pageIndex: Int,
        completingOnExit: Boolean,
    ) {
        if (incognitoMode) return
        val page = readerChapter.pages?.getOrNull(pageIndex) ?: return
        if (page.status is Page.State.Error) return

        val lastIndex = readerChapter.pages?.lastIndex ?: return
        val chapterId = readerChapter.chapter.id ?: return
        val totalPages = lastIndex + 1

        // 乐观 CAS 保护（对称 PC 端 ReaderView / queries.rs）：
        // 若数据库中的已读态或页码在加载/上次落盘后已被跨端同步推进，拒绝旧窗口内存反向覆盖，
        // 转为在阅读器底部弹出跨端进度轻提示，交由用户一键跳转或留在当前页。
        val baseline = chapterProgressBaselines[chapterId]
        if (baseline != null) {
            val dbChapter = chapterRepository.getChapterById(chapterId)
            if (dbChapter != null &&
                (dbChapter.read != baseline.read || dbChapter.lastPageRead != baseline.lastPageRead)
            ) {
                inspectRemoteChapterProgress(dbChapter)
                return
            }
        }

        if (readerChapter.chapter.read) {
            readerChapter.chapter.last_page_read = totalPages
            updateChapter.awaitReaderProgress(
                chapterId = chapterId,
                pageNumber = totalPages.toLong(),
                totalPages = totalPages.toLong(),
                completed = false,
                // 已经是已读态，读完时间保持原值，这里传什么都写不进去。
                completedAt = completedTimestamp(),
            )
            chapterProgressBaselines[chapterId] = ChapterProgressBaseline(
                read = true,
                lastPageRead = totalPages.toLong(),
            )
            return
        }

        val readingSession = chapterReadingSessions.getOrPut(chapterId) {
            ChapterReadingSession(
                totalPages = totalPages,
                entryDirection = ChapterEntryDirection.Direct,
                alreadyRead = false,
                lastPageRead = readerChapter.chapter.last_page_read,
            )
        }
        val decision = if (completingOnExit) {
            readingSession.onExit(pageIndex)
        } else {
            readingSession.onSettled(pageIndex)
        } ?: return

        readerChapter.chapter.last_page_read = decision.pageIndex + 1
        if (decision.completed) {
            readerChapter.chapter.last_page_read = totalPages
            updateChapterProgressOnComplete(readerChapter)
        }

        updateChapter.awaitReaderProgress(
            chapterId = chapterId,
            pageNumber = readerChapter.chapter.last_page_read.toLong(),
            totalPages = totalPages.toLong(),
            completed = decision.completed,
            // 正常滑到最后一页读完的那一刻，和详情页手动标记已读记录同一个时间口径。
            completedAt = completedTimestamp(),
        )
        chapterProgressBaselines[chapterId] = ChapterProgressBaseline(
            read = readerChapter.chapter.read,
            lastPageRead = readerChapter.chapter.last_page_read.toLong(),
        )
        mutableState.update { st ->
            if (st.remoteProgressPrompt?.chapterId == chapterId) {
                st.copy(remoteProgressPrompt = null)
            } else {
                st
            }
        }

        if (manga?.source == MiennaLanSource.ID) {
            miennaSyncService.pushReaderProgressAsync(
                chapterUrl = readerChapter.chapter.url,
                pageIndexZeroBased = decision.pageIndex,
                isRead = decision.completed,
            )
        }
    }

    private fun completedTimestamp(): Long = Clock.System.now().toEpochMilliseconds()

    /**
     * Persists the current in-memory reading position of [readerChapter], used when leaving the
     * reader or when crossing into another chapter so the last position is never lost.
     */
    private fun prepareChapterProgressFlush(readerChapter: ReaderChapter): (suspend () -> Unit)? {
        val chapterId = readerChapter.chapter.id ?: return null
        val pageIndex = if (chapterReadingSessions[chapterId]?.canCompleteOnForwardExit() == true) {
            readerChapter.pages?.lastIndex
        } else {
            progressSession.getForExit(chapterId)
        } ?: return null
        val sequence = chapterProgressSequence.incrementAndGet()
        latestChapterProgressSequences[chapterId] = sequence
        return {
            persistLatestChapterProgress(
                readerChapter = readerChapter,
                pageIndex = pageIndex,
                sequence = sequence,
                completingOnExit = true,
            )
        }
    }

    private suspend fun updateChapterProgressOnComplete(readerChapter: ReaderChapter) {
        readerChapter.chapter.read = true
        updateTrackChapterRead(readerChapter)
        deleteChapterIfNeeded(readerChapter)

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        if (!markDuplicateAsRead) return

        val duplicateUnreadChapters = unfilteredChapterList
            .mapNotNull { chapter ->
                if (
                    !chapter.read &&
                    chapter.isRecognizedNumber &&
                    chapter.chapterNumber.toFloat() == readerChapter.chapter.chapter_number
                ) {
                    ChapterUpdate(
                        id = chapter.id,
                        read = true,
                        lastPageRead = chapter.totalPages.takeIf { it > 0 },
                        markedReadAt = completedTimestamp(),
                    )
                } else {
                    null
                }
            }
        updateChapter.awaitAll(duplicateUnreadChapters)
    }

    fun restartReadTimer() {
        historyRecorder.restartTimer()
    }

    fun pauseReading() {
        historyRecorder.pauseTimer()
        updateHistory()
    }

    /**
     * Saves the chapter to the reading history if incognito mode isn't on. Merely opening a
     * chapter is enough to enter history — there is no minimum pages/stay-duration gate.
     */
    fun updateHistory() {
        val readerChapter = getCurrentChapter() ?: return
        val chapterId = readerChapter.chapter.id ?: return
        if (incognitoMode) {
            historyRecorder.save(chapterId, incognito = true)
            return
        }
        val flushProgress = prepareChapterProgressFlush(readerChapter)
        val resolveTarget: (suspend () -> Long)? = if (manga?.source == MiennaLanSource.ID) {
            { resolveMiennaMirrorHistoryTarget(readerChapter) }
        } else {
            null
        }
        readerChapter.ref()
        historyRecorder.save(
            chapterId = chapterId,
            incognito = false,
            resolveTargetChapterId = resolveTarget,
        ) {
            try {
                flushProgress?.invoke()
            } finally {
                withUIContext { readerChapter.unref() }
            }
        }
    }

    /**
     * 双库并存防重复历史：直读 Mienna 局域网篇目时，若手机本地藏库已有同 `rel_path` 镜像，
     * 将历史记录重路由至本地镜像篇目并单向推进其阅读进度，避免主「历史」Tab 出现双份
     * 以及离线时进度卡在 Mienna 壳子上无法随本地记录同步。
     */
    private suspend fun resolveMiennaMirrorHistoryTarget(readerChapter: ReaderChapter): Long {
        val chapterId = readerChapter.chapter.id ?: return -1L
        val domainChapter = unfilteredChapterList.firstOrNull { it.id == chapterId }
            ?: chapterRepository.getChapterById(chapterId)
        val rawRel = domainChapter?.memo?.let {
            MiennaSyncMapper.readMemoString(it, MiennaSyncMapper.MEMO_KEY_REL_PATH)
        } ?: MiennaSyncMapper.extractMiennaChapterId(readerChapter.chapter.url)?.let {
            MiennaIdentityCache.getChapter(it)?.relPath
        }
        val normChapterRel = MiennaSyncMapper.normalizeRelPath(rawRel.orEmpty())
        val workRel = normChapterRel.substringBefore('/', "")
        if (workRel.isEmpty() || normChapterRel.isEmpty()) return chapterId

        val localManga = mangaRepository.getMangaByUrlAndSourceId(workRel, LocalSource.ID)
            ?: return chapterId
        val localChapter = chapterRepository.getChapterByUrlAndMangaId(normChapterRel, localManga.id)
            ?: return chapterId

        val miennaRead = readerChapter.chapter.read
        val miennaLastPage = readerChapter.chapter.last_page_read.toLong()
        val miennaTotalPages = readerChapter.pages?.size?.toLong() ?: domainChapter?.totalPages ?: 0L
        val baseline = chapterProgressBaselines[chapterId]
        // H5 CAS 护栏：若本机镜像章节在阅读期间已被后台跨端同步推进超过本次基线，绝不用旧壳子覆盖较新的远端进度
        val localAdvancedExternally = baseline != null &&
            !miennaRead &&
            (
                (localChapter.read && !baseline.read) ||
                    (!localChapter.read && localChapter.lastPageRead > maxOf(baseline.lastPageRead, miennaLastPage))
                )
        if (localAdvancedExternally) {
            return localChapter.id
        }
        // H5 显式未读与未读重读修复：
        // - 若本次打开时基线为已读且用户在壳子内显式撤回为未读，允许同步压回 localChapter.read = false；
        // - 未读重读回退时按当前真实阅读页落盘，不再被 maxOf 永久锁死在旧页码。
        val explicitUnreadFromMirror = baseline?.read == true && !miennaRead
        val mergedRead = when {
            explicitUnreadFromMirror -> false
            else -> localChapter.read || miennaRead
        }
        val mergedLastPage = when {
            explicitUnreadFromMirror -> miennaLastPage
            mergedRead -> maxOf(localChapter.lastPageRead, miennaLastPage)
            miennaLastPage > 1L -> miennaLastPage
            else -> maxOf(localChapter.lastPageRead, miennaLastPage)
        }
        val mergedTotalPages = miennaTotalPages.takeIf { it > 0L && localChapter.totalPages <= 0L }
        if (mergedRead != localChapter.read ||
            mergedLastPage != localChapter.lastPageRead ||
            mergedTotalPages != null
        ) {
            chapterRepository.update(
                tachiyomi.domain.chapter.model.ChapterUpdate(
                    id = localChapter.id,
                    read = mergedRead,
                    lastPageRead = mergedLastPage,
                    totalPages = mergedTotalPages,
                ),
            )
        }
        return localChapter.id
    }

    /**
     * Called from the activity to load and set the next chapter as active.
     */
    suspend fun loadNextChapter() {
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return
        loadAdjacent(nextChapter)
    }

    /**
     * Called from the activity to load and set the previous chapter as active.
     */
    suspend fun loadPreviousChapter() {
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return
        loadAdjacent(prevChapter)
    }

    /**
     * Returns the currently active chapter.
     */
    private fun getCurrentChapter(): ReaderChapter? {
        return state.value.currentChapter
    }

    fun getSource() = manga?.source?.let { sourceManager.getOrStub(it) } as? HttpSource

    /**
     * Returns the id of the currently active chapter, or null when no chapter is loaded yet.
     */
    fun getCurrentChapterId(): Long? = state.value.currentChapter?.chapter?.id

    fun getCurrentPageIndex(): Int = (state.value.currentPage - 1).coerceAtLeast(0)

    /**
     * The page the reader is currently showing, used to commit a finished seek.
     *
     * Resolved through the page index the reader already tracks, so it is the page the drag ended
     * on rather than whichever page a viewer last reported.
     */
    fun currentReaderPageForSeek(): ReaderPage? {
        val chapter = getCurrentChapter() ?: return null
        return chapter.pages?.getOrNull(getCurrentPageIndex())
    }

    /**
     * Applies the current local-source reading filter, then selects manga uniformly and a chapter
     * within that manga uniformly.
     */
    suspend fun getRandomInProgressTarget(): Pair<Long, Long>? {
        return withIOContext {
            val target = findAndWarmRandomTarget(RandomJumpPool.IN_PROGRESS, allowCooldownReset = true)
                ?: return@withIOContext null
            RandomJumpPreloadCache.put(target.manga, target.chapters, target.chapter.id)
            target.manga.id to target.chapter.id
        }
    }

    private suspend fun findRandomInProgressTarget(allowCooldownReset: Boolean): RandomJumpTarget? {
        val currentManga = manga ?: return null
        if (!currentManga.isLocal()) return null
        val source = sourceManager.getOrStub(currentManga.source)
        if (source !is LocalSource) return null

        val readingFilter = LocalReadingFilter.read(currentManga.source)
        val base = withIOContext {
            runCatching {
                mangaRepository.getMangaProgressBySourceAsFlow(currentManga.source).first()
            }.getOrDefault(emptyList())
        }.filter {
            LocalReadingFilter.matches(readingFilter, it.progress)
        }
        if (base.isEmpty()) return null

        // Keep the jump inside the shelf this work sits on, including the implicit default shelf
        // for works that were never filed into a category. A null scope means nothing could be
        // derived, and the whole local source stays the pool.
        val scopedMangaIds = localRandomScope.resolveLocalMangaIds(currentManga.id)
        val scoped = if (scopedMangaIds != null) {
            val allowed = scopedMangaIds.toHashSet()
            base.filter { it.mangaId in allowed }
        } else {
            base
        }
        if (scoped.isEmpty()) return null

        val chaptersByMangaId = loadRandomPoolChapters(scoped.map { it.mangaId })
        if (chaptersByMangaId.isEmpty()) return null
        val currentChapterId = getCurrentChapterId()
        val candidates = readingRandomPoolCandidates(
            chapters = chaptersByMangaId.values.asSequence().flatten(),
            filter = readingFilter,
            currentChapterId = currentChapterId,
        )
        val available = randomSelectionCooldown.eligibleChapters(
            candidates = candidates,
            currentMangaId = currentManga.id,
            releaseOnExhaustion = allowCooldownReset,
            mangaId = Chapter::mangaId,
            chapterId = Chapter::id,
        )
        return resolveRandomJumpTarget(available, chaptersByMangaId)
    }

    /**
     * Picks from every eligible unread chapter across the good-doujin manga. A chapter mark makes
     * its manga part of this pool, but an unfinished marked chapter remains eligible itself.
     * Manga are selected uniformly first, followed by a uniformly selected chapter within it.
     */
    suspend fun getRandomGoodDoujinTarget(): Pair<Long, Long>? {
        return withIOContext {
            val target = findAndWarmRandomTarget(RandomJumpPool.GOOD_DOUJIN, allowCooldownReset = true)
                ?: return@withIOContext null
            RandomJumpPreloadCache.put(target.manga, target.chapters, target.chapter.id)
            target.manga.id to target.chapter.id
        }
    }

    private suspend fun findRandomGoodDoujinTarget(allowCooldownReset: Boolean): RandomJumpTarget? {
        val currentManga = manga ?: return null
        val marks = goodDoujinStore.marks.value
        val mangaIds = marks.mapTo(linkedSetOf()) { it.mangaId }.toList()
        if (mangaIds.isEmpty()) return null

        val chaptersByMangaId = loadRandomPoolChapters(mangaIds)
        if (chaptersByMangaId.isEmpty()) return null
        val currentChapterId = getCurrentChapterId()
        val candidates = goodDoujinRandomPoolCandidates(
            chapters = chaptersByMangaId.values.asSequence().flatten(),
            marks = marks,
            currentChapterId = currentChapterId,
        )
        val available = randomSelectionCooldown.eligibleChapters(
            candidates = candidates,
            currentMangaId = currentManga.id,
            releaseOnExhaustion = allowCooldownReset,
            mangaId = Chapter::mangaId,
            chapterId = Chapter::id,
        )
        return resolveRandomJumpTarget(available, chaptersByMangaId)
    }

    private suspend fun findAndWarmRandomTarget(
        pool: RandomJumpPool,
        allowCooldownReset: Boolean,
    ): RandomJumpTarget? {
        val target = when (pool) {
            RandomJumpPool.IN_PROGRESS -> findRandomInProgressTarget(allowCooldownReset)
            RandomJumpPool.GOOD_DOUJIN -> findRandomGoodDoujinTarget(allowCooldownReset)
        }
        if (target?.localArchive != null) {
            randomTargetWarmupMutex.withLock {
                try {
                    warmRandomTarget(target)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to warm random manga target" }
                }
            }
        }
        return target
    }

    private suspend fun warmRandomTarget(target: RandomJumpTarget) {
        val archive = target.localArchive ?: return
        val context = Injekt.get<Application>()
        withIOContext {
            val pageLoader = ArchivePageLoader(archive.file, archive.file.archiveReader(context))
            try {
                pageLoader.getPages()
            } finally {
                pageLoader.recycle()
            }
        }
    }

    private suspend fun loadRandomPoolChapters(mangaIds: List<Long>): Map<Long, List<Chapter>> {
        return withIOContext {
            getChaptersByMangaId.await(mangaIds, applyScanlatorFilter = true)
        }.groupBy { it.mangaId }
    }

    /** Selects manga uniformly, then chapters uniformly within each manga. */
    private suspend fun resolveRandomJumpTarget(
        candidates: List<Chapter>,
        chaptersByMangaId: Map<Long, List<Chapter>>,
    ): RandomJumpTarget? {
        if (candidates.isEmpty()) return null

        for (mangaChapters in randomPoolCandidateGroups(candidates)) {
            val mangaId = mangaChapters.first().mangaId
            val targetManga = withIOContext {
                runCatching { mangaRepository.getMangaById(mangaId) }.getOrNull()
            } ?: continue
            val source = sourceManager.getOrStub(targetManga.source)

            for (chapter in mangaChapters) {
                val localArchive = if (source is LocalSource) {
                    when (val format = runCatching { source.getFormat(chapter.toSChapter()) }.getOrNull()) {
                        is Format.Archive -> format
                        is Format.Directory, is Format.Epub, is Format.Pdf -> null
                        null -> continue
                    }
                } else {
                    null
                }
                return RandomJumpTarget(
                    manga = targetManga,
                    chapters = chaptersByMangaId[mangaId].orEmpty(),
                    chapter = chapter,
                    localArchive = localArchive,
                )
            }
        }
        return null
    }

    private enum class RandomJumpPool {
        IN_PROGRESS,
        GOOD_DOUJIN,
    }

    private data class RandomJumpTarget(
        val manga: Manga,
        val chapters: List<Chapter>,
        val chapter: Chapter,
        val localArchive: Format.Archive?,
    )

    fun rememberSkippedManga(mangaId: Long) {
        randomSelectionCooldown.rememberManga(mangaId)
    }

    fun getChapterUrl(): String? {
        val sChapter = getCurrentChapter()?.chapter ?: return null
        val source = getSource() ?: return null

        return try {
            source.getChapterUrl(sChapter)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    fun toggleCurrentChapterGoodDoujin() {
        val chapter = getCurrentChapter()?.chapter ?: return
        val manga = manga ?: return
        if (!manga.isLocal()) return
        viewModelScope.launch {
            goodDoujinStore.toggle(
                MangaMark(
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    chapterId = chapter.id ?: return@launch,
                    chapterName = chapter.name.orEmpty(),
                    markedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    /**
     * Returns the viewer position used by this manga or the default one.
     */
    fun getMangaReadingMode(resolveDefault: Boolean = true): Int {
        return readerPreferences.defaultReadingMode.get()
    }

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingMode: ReadingMode) {
        val resolved = if (readingMode == ReadingMode.DEFAULT) ReadingMode.RIGHT_TO_LEFT else readingMode
        readerPreferences.defaultReadingMode.set(resolved.flagValue)
        val currChapters = state.value.viewerChapters
        if (currChapters != null) {
            // Preserve live page on already-read chapters or in incognito; fall back to resume index
            // only if no live page was recorded yet.
            val currChapter = currChapters.currChapter
            if (currChapter.requestedPage < 0) {
                currChapter.requestedPage = currChapter.resumePageIndex()
            }

            mutableState.update {
                it.copy(viewerChapters = currChapters)
            }
            eventChannel.trySend(Event.ReloadViewer)
            eventChannel.trySend(Event.ReloadViewerChapters)
        }
    }

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientation(resolveDefault: Boolean = true): Int {
        return readerPreferences.defaultOrientationType.get()
    }

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(orientation: ReaderOrientation) {
        val resolved = if (orientation == ReaderOrientation.DEFAULT) ReaderOrientation.FREE else orientation
        readerPreferences.defaultOrientationType.set(resolved.flagValue)
        val currChapters = state.value.viewerChapters
        if (currChapters != null) {
            val currChapter = currChapters.currChapter
            if (currChapter.requestedPage < 0) {
                currChapter.requestedPage = currChapter.resumePageIndex()
            }

            mutableState.update {
                it.copy(viewerChapters = currChapters)
            }
            eventChannel.trySend(Event.SetOrientation(getMangaOrientation()))
            eventChannel.trySend(Event.ReloadViewerChapters)
        }
    }

    /**
     * Generate a filename for the given [manga] and [page]
     */
    private fun generateFilename(
        manga: Manga,
        page: ReaderPage,
    ): String {
        val chapter = page.chapter.chapter
        val filenameSuffix = " - ${page.number}"
        return DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            DiskUtil.MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix
    }

    fun showMenus(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    fun showLoadingDialog() {
        mutableState.update { it.copy(dialog = Dialog.Loading) }
    }

    fun openPageDialog(page: ReaderPage) {
        mutableState.update { it.copy(dialog = Dialog.PageActions(page)) }
    }

    fun openSettingsDialog() {
        mutableState.update { it.copy(dialog = Dialog.Settings) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun deletePage() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page ?: return
        val target = page.deletionTarget ?: return
        val chapter = page.chapter
        val pages = chapter.pages ?: return
        if (pages.size <= 1) return
        val pending = pendingPageDeletion ?: PendingPageDeletion().also { pendingPageDeletion = it }
        if (pending.targets.any { it.target.key() == target.key() }) return

        pending.snapshots.putIfAbsent(chapter, pages)
        pending.targets += PendingPageTarget(target, chapter, page)
        val pendingKeys = pending.targets.mapTo(hashSetOf()) { it.target.key() }
        chapter.state = ReaderChapter.State.Loaded(
            reindexReaderPages(pages.filterNot { it.deletionTarget?.key() in pendingKeys }),
        )
        pageDeletionRevision++
        pageDeletionTimer.start()
        mutableState.update {
            it.copy(
                dialog = null,
                pendingPageDeletionCount = pending.targets.size,
            )
        }
        suppressPageChangedUntilNanos = System.nanoTime() + 500_000_000L
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    fun setPageDeletionPressed(pressed: Boolean) {
        pageDeletionTimer.setPressed(pressed)
    }

    fun undoPageDeletion() {
        val pending = pendingPageDeletion ?: return
        pageDeletionTimer.cancel()
        pending.snapshots.forEach { (chapter, pages) ->
            chapter.state = ReaderChapter.State.Loaded(reindexReaderPages(pages))
        }
        pendingPageDeletion = null
        pageDeletionRevision++
        mutableState.update { it.copy(pendingPageDeletionCount = 0) }
        suppressPageChangedUntilNanos = System.nanoTime() + 500_000_000L
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    fun commitPageDeletion() {
        val pending = pendingPageDeletion ?: return
        pageDeletionTimer.cancel()
        pendingPageDeletion = null
        pageDeletionRevision++
        mutableState.update { it.copy(pendingPageDeletionCount = 0) }
        committingPageDeletions += pending
        pageDeletionService.submit(pending.targets.map { it.target }) { completePageDeletion(pending, it) }
    }

    private fun completePageDeletion(pending: PendingPageDeletion, result: ReaderPageDeletionService.Result) {
        committingPageDeletions.remove(pending)
        val failedKeys = result.failedTargets.mapTo(hashSetOf()) { it.key() }
        val succeededKeys = pending.targets.mapNotNullTo(hashSetOf()) {
            it.target.key().takeUnless(failedKeys::contains)
        }
        pending.snapshots.forEach { (chapter, pages) ->
            val succeededForChapter = pending.targets.filter {
                it.chapter === chapter &&
                    it.target.key() in succeededKeys
            }
            val failedPages = pending.targets.filter {
                it.chapter === chapter && it.target.key() in failedKeys
            }.map { it.page }
            if (failedPages.isNotEmpty()) {
                chapter.pages?.let {
                    chapter.state = ReaderChapter.State.Loaded(
                        reindexReaderPages(restoreFailedPageDeletions(it, failedPages)),
                    )
                }
                // Later batches were created while these pages were hidden. Rebase their undo
                // snapshots too, so undoing one cannot hide pages whose deletion failed.
                (committingPageDeletions + listOfNotNull(pendingPageDeletion)).forEach { later ->
                    later.snapshots[chapter]?.let {
                        later.snapshots[chapter] = restoreFailedPageDeletions(it, failedPages)
                    }
                }
            }
            if (succeededForChapter.isNotEmpty()) {
                val removedPageIndexes = succeededForChapter.map { pages.indexOf(it.page) }
                val (totalPages, adjustedLastPageRead) = adjustedPageProgressAfterDeletion(
                    totalPages = pages.size,
                    lastPageRead = chapter.chapter.last_page_read,
                    wasRead = chapter.chapter.read,
                    removedPageIndexes = removedPageIndexes,
                )
                chapter.chapter.total_pages = totalPages
                chapter.chapter.last_page_read = adjustedLastPageRead
                chapter.chapter.id?.let { chapterId ->
                    progressSession.adjustForRemovedPages(chapterId, removedPageIndexes, totalPages)
                    chapterReadingSessions[chapterId] = ChapterReadingSession(
                        totalPages = totalPages,
                        entryDirection = ChapterEntryDirection.Direct,
                        alreadyRead = chapter.chapter.read,
                        lastPageRead = adjustedLastPageRead,
                    )
                }
                chapter.chapter.id?.let { chapterId ->
                    pageDeletionService.launchNonCancellableIo {
                        updateChapter.await(
                            ChapterUpdate(
                                id = chapterId,
                                totalPages = totalPages.toLong(),
                                lastPageRead = adjustedLastPageRead.toLong(),
                            ),
                        )
                    }
                }
            }
        }
        if (failedKeys.isNotEmpty()) {
            eventChannel.trySend(Event.PageDeletionFailed(result.failedTargets.size))
            suppressPageChangedUntilNanos = System.nanoTime() + 500_000_000L
            eventChannel.trySend(Event.ReloadViewerChapters)
        }
    }

    private class PendingPageDeletion {
        val targets = mutableListOf<PendingPageTarget>()
        val snapshots = linkedMapOf<ReaderChapter, List<ReaderPage>>()
    }

    private data class PendingPageTarget(
        val target: DeletionTarget,
        val chapter: ReaderChapter,
        val page: ReaderPage,
    )

    fun setBrightnessOverlayValue(value: Int) {
        mutableState.update { it.copy(brightnessOverlayValue = value) }
    }

    /**
     * Saves the image of the selected page on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = generateFilename(manga, page)

        // Pictures directory.
        val relativePath = if (readerPreferences.folderPerManga.get()) {
            DiskUtil.buildValidFilename(
                manga.title,
            )
        } else {
            ""
        }

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Pictures.create(relativePath),
                    ),
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    /**
     * Shares the image of the selected page and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompressed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(copyToClipboard: Boolean) {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val destDir = context.cacheImageDir

        val filename = generateFilename(manga, page)

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, page))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    /**
     * Sets the image of the selected page as cover and notifies the UI of the result.
     */
    fun setAsCover() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        val stream = page.stream ?: return
        val chapterUrl = page.chapter.chapter.url
        val pageIndex = page.index

        viewModelScope.launchNonCancellable {
            val result = try {
                manga.editCover(
                    coverManager = Injekt.get(),
                    stream = stream(),
                    sourceChapterRel = chapterUrl,
                    sourcePageIndex = pageIndex,
                )
                if (manga.isLocal() || manga.favorite) {
                    SetAsCoverResult.Success
                } else {
                    SetAsCoverResult.AddToLibraryFirst
                }
            } catch (e: Exception) {
                SetAsCoverResult.Error
            }
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    /**
     * Saves the selected reader page as the custom cover for the current local chapter. The
     * chapter row is touched after the file is written so the detail screen observes a new cover
     * version instead of serving the stale generated thumbnail.
     */
    fun setAsChapterCover() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val chapter = page.chapter.chapter
        val chapterId = chapter.id ?: return
        val chapterUrl = chapter.url
        val pageIndex = page.index
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val result = try {
                val coverManager = Injekt.get<LocalChapterCoverManager>()
                if (!coverManager.setCustom(chapterId, chapterUrl, stream)) {
                    SetChapterCoverStatus.Error
                } else {
                    val now = System.currentTimeMillis()
                    runCatching {
                        val repo = Injekt.get<tachiyomi.domain.chapter.repository.ChapterRepository>()
                        val existing = repo.getChapterById(chapterId)
                        if (existing != null) {
                            val nextMemo = eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper.withCustomCoverMeta(
                                memo = existing.memo,
                                updatedAtMs = now,
                                coverHash = null,
                                sourceChapterRel = null,
                                sourcePageIndex = pageIndex.toLong(),
                            )
                            updateChapter.await(
                                tachiyomi.domain.chapter.model.ChapterUpdate(
                                    id = chapterId,
                                    memo = nextMemo,
                                ),
                            )
                        }
                    }
                    updateChapter.awaitBumpVersion(chapterId)
                    runCatching {
                        Injekt.get<eu.kanade.tachiyomi.data.mienna.MiennaSyncService>()
                            .markLocalDirtyAndScheduleSync()
                    }
                    SetChapterCoverStatus.Success
                }
            } catch (e: Exception) {
                SetChapterCoverStatus.Error
            }
            eventChannel.send(Event.SetChapterCoverResult(result))
        }
    }

    /**
     * 将当前阅读页设为三层作品子文件夹的自定义封面（落盘 `<作者>/<作品目录>/cover.jpg` 并记录页指针）。
     */
    fun setAsFolderCover() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        if (!manga.isLocal()) return
        val chapter = page.chapter.chapter
        val folderRel = LocalFolderStore.extractFolderRelPath(manga.url, chapter.url) ?: return
        val pageIndex = page.index
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val result = try {
                val bytes = stream().use { it.readBytes() }
                if (bytes.isEmpty()) {
                    SetChapterCoverStatus.Error
                } else {
                    val localCoverManager = Injekt.get<tachiyomi.source.local.image.LocalCoverManager>()
                    val saved = localCoverManager.updateFolderCover(folderRel, bytes)
                    if (saved == null) {
                        SetChapterCoverStatus.Error
                    } else {
                        val sha256 = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(bytes)
                            .joinToString("") { "%02x".format(it) }
                        localFolderStore.setCustomCover(
                            mangaId = manga.id,
                            folderRelPath = folderRel,
                            customCoverHash = sha256,
                            coverSourceChapterRel = LocalFolderStore.normalizeRelPath(chapter.url),
                            coverSourcePageIndex = pageIndex.toLong(),
                        )
                        runCatching {
                            miennaSyncService.markLocalDirtyAndScheduleSync()
                        }
                        SetChapterCoverStatus.Success
                    }
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to set folder cover for $folderRel" }
                SetChapterCoverStatus.Error
            }
            eventChannel.send(Event.SetChapterCoverResult(result))
        }
    }

    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    enum class SetChapterCoverStatus {
        Success,
        Error,
    }

    sealed interface SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult
        class Error(val error: Throwable) : SaveImageResult
    }

    /**
     * Starts the service that updates the last chapter read in sync services. This operation
     * will run in a background thread and errors are ignored.
     */
    private fun updateTrackChapterRead(readerChapter: ReaderChapter) {
        if (incognitoMode) return
        if (!trackPreferences.autoUpdateTrack.get()) return

        val manga = manga ?: return
        val context = Injekt.get<Application>()

        viewModelScope.launchNonCancellable {
            trackChapter.await(context, manga.id, readerChapter.chapter.chapter_number.toDouble())
        }
    }

    /**
     * Enqueues this [chapter] to be deleted when [deletePendingChapters] is called. The download
     * manager handles persisting it across process deaths.
     */
    private fun enqueueDeleteReadChapters(chapter: ReaderChapter) {
        if (!chapter.chapter.read) return
        val manga = manga ?: return

        viewModelScope.launchNonCancellable {
            downloadManager.enqueueChaptersToDelete(listOf(chapter.chapter.toDomainChapter()!!), manga)
        }
    }

    /**
     * Deletes all the pending chapters. This operation will run in a background thread and errors
     * are ignored.
     */
    private fun deletePendingChapters() {
        viewModelScope.launchNonCancellable {
            downloadManager.deletePendingChapters()
        }
    }

    private fun inspectRemoteChapterProgress(remote: Chapter) {
        val current = state.value.currentChapter ?: return
        val currId = current.chapter.id ?: return
        if (remote.id != currId) return

        val baseline = chapterProgressBaselines[currId]
        if (baseline != null &&
            baseline.read == remote.read &&
            baseline.lastPageRead == remote.lastPageRead
        ) {
            return
        }
        val totalPages = (current.pages?.size ?: remote.totalPages.toInt()).coerceAtLeast(1)
        // 对端页码与当前已翻到的页码一致（currentPage 与 lastPageRead 均为 1-based）且均未读时，静默对齐不打扰；
        // 若对端刚把已读撤回为未读，必须同步复位本地内存中的 read 标记与阅读会话状态机。
        if (!remote.read && remote.lastPageRead.toInt() == state.value.currentPage) {
            if (current.chapter.read) {
                current.chapter.read = false
                current.chapter.last_page_read = remote.lastPageRead.toInt()
                chapterReadingSessions[currId] = ChapterReadingSession(
                    totalPages = totalPages,
                    entryDirection = ChapterEntryDirection.Direct,
                    alreadyRead = false,
                    lastPageRead = remote.lastPageRead.toInt(),
                )
            }
            chapterProgressBaselines[currId] = ChapterProgressBaseline(
                read = remote.read,
                lastPageRead = remote.lastPageRead,
            )
            mutableState.update { it.copy(remoteProgressPrompt = null) }
            return
        }
        // H6 修复：弹出跨端进度轻提示时绝不提前覆写 chapterProgressBaselines！
        // 只有用户显式点击「前往/已读」或「滑走/关闭」确认后才对齐基线与本地阅读态；
        // 在用户未确认前继续翻页，CAS 会继续拦截旧窗口写入，避免静默覆盖对端最新进度。
        mutableState.update {
            it.copy(
                remoteProgressPrompt = RemoteProgressPrompt(
                    chapterId = remote.id,
                    read = remote.read,
                    lastPageRead = remote.lastPageRead,
                    totalPages = totalPages,
                ),
            )
        }
    }

    fun acceptRemoteProgressPrompt() {
        val prompt = state.value.remoteProgressPrompt ?: return
        val current = state.value.currentChapter ?: return
        val currId = current.chapter.id ?: return
        if (currId != prompt.chapterId) {
            mutableState.update { it.copy(remoteProgressPrompt = null) }
            return
        }
        val totalPages = current.pages?.size ?: return
        if (totalPages <= 0) return

        if (prompt.read) {
            // 已读态确认：同步本地阅读态与基线，不跳页，仅收起胶囊留在当前页继续看
            current.chapter.read = true
            current.chapter.last_page_read = prompt.lastPageRead.toInt().coerceAtLeast(totalPages)
            chapterProgressBaselines[currId] = ChapterProgressBaseline(
                read = true,
                lastPageRead = prompt.lastPageRead,
            )
            chapterReadingSessions[currId] = ChapterReadingSession(
                totalPages = totalPages,
                entryDirection = ChapterEntryDirection.Direct,
                alreadyRead = true,
                lastPageRead = current.chapter.last_page_read,
            )
            mutableState.update { it.copy(remoteProgressPrompt = null) }
            return
        }

        val targetIndex = (prompt.lastPageRead.toInt() - 1).coerceIn(0, totalPages - 1)
        current.chapter.read = false
        current.chapter.last_page_read = targetIndex + 1
        chapterProgressBaselines[currId] = ChapterProgressBaseline(
            read = prompt.read,
            lastPageRead = prompt.lastPageRead,
        )
        chapterReadingSessions[currId] = ChapterReadingSession(
            totalPages = totalPages,
            entryDirection = ChapterEntryDirection.Direct,
            alreadyRead = false,
            lastPageRead = current.chapter.last_page_read,
        )
        progressSession.beginEntry(currId)
        progressSession.recordInitial(currId, targetIndex)
        mutableState.update { it.copy(remoteProgressPrompt = null) }

        eventChannel.trySend(Event.MoveToPage(targetIndex))
    }

    fun dismissRemoteProgressPrompt() {
        val prompt = state.value.remoteProgressPrompt ?: return
        val current = state.value.currentChapter
        val currId = current?.chapter?.id
        if (current != null && currId == prompt.chapterId) {
            chapterProgressBaselines[prompt.chapterId] = ChapterProgressBaseline(
                read = prompt.read,
                lastPageRead = prompt.lastPageRead,
            )
            // 若对端变更了已读态（特别是从已读撤回为未读），用户选择留在当前页时同步复位内存会话，
            // 确保后续翻页与完结判定能够正常推进而不被旧 alreadyRead=true 锁死。
            if (current.chapter.read != prompt.read) {
                val totalPages = (current.pages?.size ?: prompt.totalPages).coerceAtLeast(1)
                current.chapter.read = prompt.read
                val livePage = state.value.currentPage.coerceIn(1, totalPages)
                current.chapter.last_page_read = if (prompt.read) totalPages else livePage
                chapterReadingSessions[currId] = ChapterReadingSession(
                    totalPages = totalPages,
                    entryDirection = ChapterEntryDirection.Direct,
                    alreadyRead = prompt.read,
                    lastPageRead = current.chapter.last_page_read,
                )
            }
        }
        mutableState.update { it.copy(remoteProgressPrompt = null) }
    }

    private data class ChapterProgressBaseline(
        val read: Boolean,
        val lastPageRead: Long,
    )

    @Immutable
    data class RemoteProgressPrompt(
        val chapterId: Long,
        val read: Boolean,
        val lastPageRead: Long,
        val totalPages: Int,
    )

    @Immutable
    data class State(
        val manga: Manga? = null,
        val initError: Throwable? = null,
        val viewerChapters: ViewerChapters? = null,
        val goodDoujinMarked: Boolean = false,
        val inPersonalLists: Boolean = false,
        val isLoadingAdjacentChapter: Boolean = false,
        val currentPage: Int = -1,
        val readChaptersCount: Int = 0,
        val totalChaptersCount: Int = 0,

        /**
         * Viewer used to display the pages (pager, webtoon, ...).
         */
        val viewer: Viewer? = null,
        val dialog: Dialog? = null,
        val menuVisible: Boolean = false,
        @IntRange(from = -100, to = 100) val brightnessOverlayValue: Int = 0,
        val pendingPageDeletionCount: Int = 0,
        val remoteProgressPrompt: RemoteProgressPrompt? = null,
    ) {
        val currentChapter: ReaderChapter?
            get() = viewerChapters?.currChapter

        val totalPages: Int
            get() = currentChapter?.pages?.size ?: -1
    }

    sealed interface Dialog {
        data object Loading : Dialog
        data object Settings : Dialog
        data class PageActions(val page: ReaderPage) : Dialog
    }

    sealed interface Event {
        data object ReloadViewerChapters : Event
        data object ReloadViewer : Event
        data object PageChanged : Event
        data class SetOrientation(val orientation: Int) : Event
        data class SetCoverResult(val result: SetAsCoverResult) : Event
        data class SetChapterCoverResult(val result: SetChapterCoverStatus) : Event

        data class SavedImage(val result: SaveImageResult) : Event
        data class ShareImage(val uri: Uri, val page: ReaderPage) : Event
        data class CopyImage(val uri: Uri) : Event
        data class PageDeletionFailed(val count: Int) : Event
        data object AllChaptersRead : Event
        data class MoveToPage(val pageIndex: Int) : Event
    }
}

private fun DeletionTarget.key(): String = when (this) {
    is DeletionTarget.File -> "file:${file.uri}"
    is DeletionTarget.ArchiveEntry -> "archive:$archiveUri:$entryName"
}

private data class RandomJumpPreload(
    val manga: Manga,
    val chapters: List<Chapter>,
    val chapterId: Long,
    val cachedAt: Long,
)

private object RandomJumpPreloadCache {
    private var preload: RandomJumpPreload? = null

    @Synchronized
    fun put(manga: Manga, chapters: List<Chapter>, chapterId: Long) {
        preload = RandomJumpPreload(
            manga = manga,
            chapters = chapters,
            chapterId = chapterId,
            cachedAt = System.currentTimeMillis(),
        )
    }

    @Synchronized
    fun take(mangaId: Long, chapterId: Long): RandomJumpPreload? {
        val cached = preload ?: return null
        preload = null
        return cached.takeIf {
            it.manga.id == mangaId &&
                it.chapterId == chapterId &&
                System.currentTimeMillis() - it.cachedAt <= RANDOM_JUMP_PRELOAD_TTL_MILLIS
        }
    }
}

private const val RANDOM_JUMP_PRELOAD_TTL_MILLIS = 30_000L

internal fun readingRandomPoolCandidates(
    chapters: Sequence<Chapter>,
    filter: BrowseSourceViewModel.ReadingFilter,
    currentChapterId: Long?,
): List<Chapter> {
    return chapters
        .filter { chapter ->
            chapter.id != currentChapterId &&
                when (filter) {
                    BrowseSourceViewModel.ReadingFilter.ALL -> true
                    BrowseSourceViewModel.ReadingFilter.UNREAD,
                    BrowseSourceViewModel.ReadingFilter.IN_PROGRESS,
                    -> !chapter.read
                    BrowseSourceViewModel.ReadingFilter.FINISHED -> chapter.read
                }
        }
        .toList()
}

/**
 * 三段公平随机：
 * 1) 作者（mangaId）之间等权随机；
 * 2) 同一作者内按顶层条目（直属单篇 + 3 层作品文件夹）等权随机，不让 10 话作品占 10 倍权重；
 * 3) 抽中多话文件夹时优先落到最早未读话（按 sourceOrder 升序），全已读则落到第 1 话，其余话仅作坏档兜底。
 */
internal fun randomPoolCandidateGroups(candidates: List<Chapter>): List<List<Chapter>> {
    return candidates
        .groupBy(Chapter::mangaId)
        .values
        .shuffled()
        .map { mangaChapters ->
            val topGroups = mangaChapters
                .groupBy { chapter -> LocalFolderStore.topLevelEntryKeyFromChapterUrl(chapter.url) }
                .values
                .shuffled()
            topGroups.flatMap { entryChapters ->
                if (entryChapters.size <= 1) {
                    entryChapters
                } else {
                    val ordered = entryChapters.sortedWith(
                        compareBy<Chapter> { it.sourceOrder }.thenBy { it.name.lowercase() },
                    )
                    val preferred = ordered.firstOrNull { !it.read } ?: ordered.first()
                    listOf(preferred) + ordered.filterNot { it.id == preferred.id }
                }
            }
        }
}

internal fun resolveAdjacentChapters(
    chapters: List<ReaderChapter>,
    currentIndex: Int,
    loopChapters: Boolean,
): Pair<ReaderChapter?, ReaderChapter?> {
    if (currentIndex !in chapters.indices) return null to null
    val prev = chapters.getOrNull(currentIndex - 1)
        ?: chapters.lastOrNull()?.takeIf { loopChapters && chapters.size > 1 }
    val next = chapters.getOrNull(currentIndex + 1)
        ?: chapters.firstOrNull()?.takeIf { loopChapters && chapters.size > 1 }
    return prev to next
}

internal fun resolveChapterEntryDirection(
    selectedChapterId: Long,
    previousChapterId: Long?,
    chapterIds: List<Long>,
    loopChapters: Boolean,
): ChapterEntryDirection {
    if (previousChapterId == null || selectedChapterId == previousChapterId) {
        return ChapterEntryDirection.Direct
    }
    val previousChapterIndex = chapterIds.indexOf(previousChapterId)
    val selectedChapterIndex = chapterIds.indexOf(selectedChapterId)
    if (previousChapterIndex == -1 || selectedChapterIndex == -1) {
        return ChapterEntryDirection.Direct
    }
    if (loopChapters && chapterIds.size > 1) {
        if (previousChapterIndex == chapterIds.lastIndex && selectedChapterIndex == 0) {
            return ChapterEntryDirection.Forward
        }
        if (chapterIds.size > 2 && previousChapterIndex == 0 && selectedChapterIndex == chapterIds.lastIndex) {
            return ChapterEntryDirection.Backward
        }
    }
    return if (selectedChapterIndex < previousChapterIndex) {
        ChapterEntryDirection.Backward
    } else {
        ChapterEntryDirection.Forward
    }
}

internal fun shouldNotifyAllChaptersRead(
    previousAllRead: Boolean?,
    nowAllRead: Boolean,
    totalChapters: Int,
): Boolean {
    return previousAllRead == false && nowAllRead && totalChapters > 1
}

internal fun goodDoujinRandomPoolCandidates(
    chapters: Sequence<Chapter>,
    marks: Collection<MangaMark>,
    currentChapterId: Long?,
): List<Chapter> {
    val markedMangaIds = marks.mapTo(hashSetOf()) { it.mangaId }
    return chapters
        .filter {
            it.mangaId in markedMangaIds &&
                !it.read &&
                it.id != currentChapterId
        }
        .toList()
}
