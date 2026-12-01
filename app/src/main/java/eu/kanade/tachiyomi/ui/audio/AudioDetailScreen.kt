package eu.kanade.tachiyomi.ui.audio

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.audio.AudioDetailContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.audio.AudioAccountProgress
import eu.kanade.tachiyomi.data.audio.AudioAccountSync
import eu.kanade.tachiyomi.data.audio.AudioCategoryField
import eu.kanade.tachiyomi.data.audio.AudioFavoriteStore
import eu.kanade.tachiyomi.data.audio.AudioHistoryStore
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioPlaylistStore
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.KikoeruApi
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.WorkEdition
import eu.kanade.tachiyomi.data.audio.buildAudioDownloadCandidates
import eu.kanade.tachiyomi.data.audio.buildAudioTrackCatalog
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadIndex
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadManager
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadPlanner
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadQueueCommand
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadTask
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedWork
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineCatalogBuilder
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineMediaResolver
import eu.kanade.tachiyomi.data.audio.downloadKey
import eu.kanade.tachiyomi.data.audio.trackKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class AudioDetailScreen(
    internal val work: Work,
    private val finishActivityOnBack: Boolean = false,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val activity = LocalContext.current as? Activity
        val viewModel = viewModel<AudioDetailViewModel>()
        val controller = remember { Injekt.get<AudioPlayerController>() }
        val state by viewModel.state.collectAsState()
        val playlistUrls by viewModel.playlistUrls.collectAsState()
        val isFavorite by viewModel.isFavorite.collectAsState()
        val scope = rememberCoroutineScope()
        val currentTrackKey = controller.state.item?.takeIf { it.workId == work.id }?.trackKey
        val isCurrentTrackPlaying = currentTrackKey != null && controller.state.isPlaying

        LaunchedEffect(work.id) {
            viewModel.load(work)
        }

        // Playback paths enter with a bare snapshot; this is what the header shows until the
        // metadata fetch fills the tags in, and what gets collected so favourites keep theirs.
        val headerWork = state.work ?: work

        fun navigateBack() {
            navigator.pop()
            if (finishActivityOnBack) activity?.finish()
        }

        val onOpenCategory = rememberCategoryNavigator(navigator)

        if (finishActivityOnBack) {
            BackHandler(onBack = ::navigateBack)
        }

        AudioDetailContent(
            work = headerWork,
            state = state,
            playlistUrls = playlistUrls,
            isFavorite = isFavorite,
            currentTrackKey = currentTrackKey,
            isCurrentTrackPlaying = isCurrentTrackPlaying,
            bottomBar = { AudioMiniPlayerNavigationBar() },
            navigateUp = ::navigateBack,
            onClickHome = {
                // Reuse the home screen already in the stack when there is one, otherwise the
                // reader hand-off would strand the user on a page with no way upstream.
                val home = navigator.items.filterIsInstance<AudioBrowseScreen>()
                    .lastOrNull { it.categoryTitle == null }
                if (home != null) {
                    navigator.popUntil { it === home }
                } else {
                    navigator.push(AudioBrowseScreen())
                }
            },
            onRetry = { viewModel.load(work) },
            onClickTrack = { index ->
                // Tapping one track plays its folder, not the whole work: tracks are grouped by
                // disc/chapter, so the neighbour tracks are the ones that belong to this listen.
                // The folder also lands in the shared playlist, which is what keeps playing once
                // the player is closed. Tracks sitting at the work root have an empty folderPath
                // and simply group with the other root tracks.
                val target = state.flatTracks[index]
                val folderTracks = state.flatTracks.filter { it.folderPath == target.folderPath }
                val startIndex = folderTracks
                    .indexOfFirst { it.mediaStreamUrl == target.mediaStreamUrl }
                    .coerceAtLeast(0)
                viewModel.enqueueFolder(folderTracks)
                navigator.push(AudioPlayerScreen(folderTracks, startIndex))
            },
            onTogglePlaylist = { item ->
                viewModel.toggleInPlaylist(item)
            },
            onToggleWorkPlaylist = {
                viewModel.toggleWorkPlaylist(state.flatTracks)
            },
            onToggleFolderPlaylist = { folderPath ->
                viewModel.toggleFolderPlaylist(folderPath)
            },
            onToggleFavorite = { viewModel.toggleFavorite(headerWork) },
            onTitleSearch = { query ->
                // The query's own result page, the same shape a tag chip lands on: one list
                // narrowed by keyword. Comes in as the whole title on tap, or as the
                // hand-picked text from the title's selection menu.
                if (query.isNotBlank()) {
                    navigator.push(AudioBrowseScreen(categoryTitle = query, initialFilter = query))
                }
            },
            onClickCircle = { name -> onOpenCategory(AudioCategoryField.CIRCLE, name) },
            onClickVa = { name -> onOpenCategory(AudioCategoryField.VA, name) },
            onClickTag = { name -> onOpenCategory(AudioCategoryField.TAG, name) },
            onClickNeighbor = { neighbor -> navigator.push(AudioDetailScreen(neighbor)) },
            onClickEdition = { edition ->
                scope.launch {
                    val target = viewModel.resolveEdition(edition)
                    // replace, not push: switching language is the same work seen differently, and
                    // pushing would leave a stack of details pages behind one back press.
                    if (target != null) navigator.replace(AudioDetailScreen(target))
                }
            },
            onToggleNeighbors = viewModel::toggleNeighbors,
            onEnqueueSelected = viewModel::enqueueFolder,
            onDownloadAction = viewModel::onDownloadAction,
            onOpenDownloads = { navigator.push(AudioDownloadScreen(initialTab = AudioDownloadTab.ACTIVE)) },
        )
    }
}

data class AudioDetailState(
    val loading: Boolean = false,
    val error: Boolean = false,
    val errorMessage: String? = null,
    val rootNodes: List<TrackNode> = emptyList(),
    val flatTracks: List<AudioPlayItem> = emptyList(),
    /**
     * The work the header renders. Entries from the playback paths only carry a bare snapshot,
     * so [AudioDetailViewModel.load] fills this in from the backend when its tags are missing.
     */
    val work: Work? = null,
    /**
     * What the backend considers similar to [work], shown as one horizontal line under the track
     * list. Fetched separately from the tracks so a slow recommender cannot hold the page back,
     * and left empty when it fails — the page is complete without it.
     */
    val neighbors: List<Work> = emptyList(),
    /**
     * The other language editions of [work], shown as chips under the circle name. Empty for the
     * common case of a work that only exists in one language, and empty when the fetch fails.
     */
    val editions: List<WorkEdition> = emptyList(),
    /**
     * Whether the similar row is showing its cards. Collapsed by default so the track list stays
     * the page's subject, and kept across works: opening it once means it stays open.
     */
    val neighborsExpanded: Boolean = false,
    /** True when online track fetch failed and the page is rendering locally downloaded tracks. */
    val isOfflineFallback: Boolean = false,
    /** Raw online track tree used for download planning and quality-upgrade checks. */
    val rawNodes: List<TrackNode> = emptyList(),
    /** Download keys whose locally saved format/quality differs from the current download quality. */
    val upgradeableDownloadKeys: Set<String> = emptySet(),
    /** Download keys currently saved on local storage for this work. */
    val downloadedKeys: Set<String> = emptySet(),
    /** Saved byte sizes keyed by downloadKey, used to report freed space on delete confirmation. */
    val downloadedTrackSizes: Map<String, Long> = emptyMap(),
    /** Active or failed queue tasks for this work keyed by downloadKey. */
    val activeTasksByKey: Map<String, AudioDownloadTask> = emptyMap(),
    /** Track key of the most recently listened track in this work, used for quiet progress highlight. */
    val lastListenedTrackKey: String? = null,
)

sealed interface AudioDetailDownloadAction {
    data class DownloadWork(val replaceExisting: Boolean = false) : AudioDetailDownloadAction
    data object DeleteWork : AudioDetailDownloadAction
    data class DownloadFolder(val folderPath: String, val replaceExisting: Boolean = false) : AudioDetailDownloadAction
    data class DeleteFolder(val folderPath: String) : AudioDetailDownloadAction
    data class DownloadTrack(val item: AudioPlayItem, val replaceExisting: Boolean = false) : AudioDetailDownloadAction
    data class DeleteTrack(val downloadKey: String) : AudioDetailDownloadAction
    data class RetryKeys(val keys: Set<String>) : AudioDetailDownloadAction
    data class PauseKeys(val keys: Set<String>) : AudioDetailDownloadAction
    data class ResumeKeys(val keys: Set<String>) : AudioDetailDownloadAction
    data class CancelKeys(val keys: Set<String>) : AudioDetailDownloadAction
    data class DownloadSelected(val items: List<AudioPlayItem>) : AudioDetailDownloadAction
    data class DeleteSelected(val keys: Set<String>) : AudioDetailDownloadAction
}

class AudioDetailViewModel(
    private val api: KikoeruApi = Injekt.get(),
    private val playlistStore: AudioPlaylistStore = Injekt.get(),
    private val favoriteStore: AudioFavoriteStore = Injekt.get(),
    private val historyStore: AudioHistoryStore = Injekt.get(),
    private val accountSync: AudioAccountSync = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
    private val downloadIndex: AudioDownloadIndex = Injekt.get(),
    private val downloadManager: AudioDownloadManager = Injekt.get(),
    private val offlineResolver: AudioOfflineMediaResolver = Injekt.get(),
) : ViewModel() {

    private val _state = MutableStateFlow(AudioDetailState(neighborsExpanded = neighborsExpanded.value))
    val state: StateFlow<AudioDetailState> = _state.asStateFlow()

    private val _playlistUrls = MutableStateFlow<Set<String>>(emptySet())
    val playlistUrls: StateFlow<Set<String>> = _playlistUrls.asStateFlow()

    private val _isFavorite = MutableStateFlow(false)
    val isFavorite: StateFlow<Boolean> = _isFavorite.asStateFlow()

    private var loadGeneration = 0
    private var downloadObserverJob: Job? = null
    private var auxiliaryJob: Job? = null

    fun load(work: Work) {
        _isFavorite.value = isFavorite(work)
        loadGeneration++
        val generation = loadGeneration
        auxiliaryJob?.cancel()
        auxiliaryJob = null
        val cachedDownloaded = downloadIndex.getWork(work.id)
        val cachedCover = offlineResolver.peekCachedCoverUri(work.id)
        val initialWork = AudioOfflineCatalogBuilder.enrichWorkWithLocalCover(
            if (work.tags.isEmpty()) cachedDownloaded?.work ?: work else work,
            cachedCover,
        )
        val lastListened = historyStore.load().firstOrNull { it.item.workId == work.id }?.item?.trackKey
        val switchingWork = _state.value.work?.id != work.id
        // Synchronous, ahead of every coroutine: clear previous work's tree so re-entering with a
        // different work never flashes stale rows while the new work is resolving.
        _state.update { current ->
            if (switchingWork) {
                AudioDetailState(
                    loading = true,
                    work = initialWork,
                    neighborsExpanded = current.neighborsExpanded,
                    lastListenedTrackKey = lastListened,
                )
            } else {
                current.copy(
                    work = initialWork,
                    lastListenedTrackKey = lastListened,
                )
            }
        }
        observeDownloads(work.id)
        // The work feeds attach tags and VAs to every row, but entries from the player, the mini
        // bar, history, playlists or the reader hand-off only carry a bare snapshot — those pages
        // used to show up without their tags. One call fills them in; failing is silent because
        // the page is fully usable without the chips.
        if (initialWork.tags.isEmpty()) {
            loadMissingWorkMetadata(work.id)
        }
        viewModelScope.launchIO {
            loadTracksAndExtras(work, generation)
        }
    }

    fun onDownloadAction(action: AudioDetailDownloadAction) {
        val currentWork = _state.value.work ?: return
        when (action) {
            is AudioDetailDownloadAction.PauseKeys -> {
                action.keys.forEach { downloadManager.dispatch(AudioDownloadQueueCommand.PauseTask(it)) }
            }
            is AudioDetailDownloadAction.ResumeKeys -> {
                action.keys.forEach { downloadManager.dispatch(AudioDownloadQueueCommand.ResumeTask(it)) }
            }
            is AudioDetailDownloadAction.RetryKeys -> {
                action.keys.forEach { downloadManager.dispatch(AudioDownloadQueueCommand.ResumeTask(it)) }
            }
            is AudioDetailDownloadAction.CancelKeys -> {
                action.keys.forEach { downloadManager.dispatch(AudioDownloadQueueCommand.CancelTask(it)) }
            }
            else -> viewModelScope.launchIO { executeDownloadAction(currentWork, action) }
        }
    }

    private suspend fun executeDownloadAction(work: Work, action: AudioDetailDownloadAction) {
        val nodes = _state.value.rawNodes.takeIf { it.isNotEmpty() }
        when (action) {
            is AudioDetailDownloadAction.DownloadWork -> {
                runCatching {
                    downloadManager.enqueueWork(work, nodes, replaceExisting = action.replaceExisting)
                }.onFailure { logcat(LogPriority.WARN, it) { "Failed to enqueue work ${work.id}" } }
            }
            AudioDetailDownloadAction.DeleteWork -> downloadManager.deleteWorks(setOf(work.id))
            is AudioDetailDownloadAction.DownloadFolder -> {
                runCatching {
                    downloadManager.enqueueFolder(
                        work = work,
                        folderPath = action.folderPath,
                        nodes = nodes,
                        replaceExisting = action.replaceExisting,
                    )
                }.onFailure { logcat(LogPriority.WARN, it) { "Failed to enqueue folder ${action.folderPath}" } }
            }
            is AudioDetailDownloadAction.DeleteFolder -> {
                val keys = folderDownloadKeys(action.folderPath)
                downloadManager.deleteTracks(work.id, keys)
            }
            is AudioDetailDownloadAction.DownloadTrack -> {
                enqueueSelectedItems(work, listOf(action.item), replaceExisting = action.replaceExisting)
            }
            is AudioDetailDownloadAction.DeleteTrack -> {
                downloadManager.deleteTracks(work.id, setOf(action.downloadKey))
            }
            is AudioDetailDownloadAction.DownloadSelected -> {
                enqueueSelectedItems(work, action.items, replaceExisting = false)
            }
            is AudioDetailDownloadAction.DeleteSelected -> {
                downloadManager.deleteTracks(work.id, action.keys)
            }
            else -> Unit
        }
    }

    private suspend fun enqueueSelectedItems(
        work: Work,
        items: List<AudioPlayItem>,
        replaceExisting: Boolean,
    ) {
        if (items.isEmpty()) return
        val targetKeys = items.mapTo(hashSetOf()) { it.downloadKey }
        val nodes = _state.value.rawNodes.takeIf { it.isNotEmpty() }
            ?: runCatching { api.fetchTracks(work.id) }.getOrNull()
            ?: return
        val quality = AudioQualityMode.fromPreference(basePreferences.audioDownloadQuality.get())
        val allCandidates = nodes.buildAudioDownloadCandidates(work, quality)
        val matched = allCandidates.filter { it.downloadKey in targetKeys }
        val catalogTrackCount = AudioDownloadPlanner.selectBulkCandidates(allCandidates, includeVideos = false).size
        downloadManager.enqueueCandidates(
            work = work,
            candidates = matched,
            totalCatalogTrackCount = catalogTrackCount,
            replaceExisting = replaceExisting,
        )
    }

    private fun folderDownloadKeys(folderPath: String): Set<String> {
        return _state.value.flatTracks
            .filter {
                it.folderPath == folderPath ||
                    (folderPath.isNotEmpty() && it.folderPath.startsWith("$folderPath/"))
            }
            .mapTo(hashSetOf()) { it.downloadKey }
    }

    private fun observeDownloads(workId: Long) {
        downloadObserverJob?.cancel()
        downloadObserverJob = viewModelScope.launch {
            combine(
                downloadManager.downloadedWorks,
                downloadManager.queueState,
                basePreferences.audioDownloadQuality.changes(),
            ) { works, queue, qualityPref ->
                Triple(works[workId], queue.filter { it.work.id == workId }, qualityPref)
            }.collect { (downloadedWork, workTasks, qualityPref) ->
                val quality = AudioQualityMode.fromPreference(qualityPref)
                val downloadedKeys = downloadedWork?.tracks?.keys.orEmpty()
                val trackSizes = downloadedWork?.tracks?.mapValues { it.value.sizeBytes }.orEmpty()
                val activeByKey = workTasks.associateBy { it.id }
                _state.update { current ->
                    if (current.work?.id != workId) return@update current
                    val upgradeable = if (current.rawNodes.isNotEmpty()) {
                        AudioOfflineCatalogBuilder.resolveUpgradeableKeys(
                            nodes = current.rawNodes,
                            work = current.work,
                            downloadQuality = quality,
                            downloadedWork = downloadedWork,
                        )
                    } else {
                        emptySet()
                    }
                    if (current.isOfflineFallback) {
                        val rebuilt = downloadedWork?.takeIf { it.tracks.isNotEmpty() }?.let {
                            AudioOfflineCatalogBuilder.buildOfflineCatalog(it, current.work.mainCoverUrl)
                        }
                        current.copy(
                            downloadedKeys = downloadedKeys,
                            downloadedTrackSizes = trackSizes,
                            activeTasksByKey = activeByKey,
                            upgradeableDownloadKeys = upgradeable,
                            rootNodes = rebuilt?.rootNodes.orEmpty(),
                            flatTracks = rebuilt?.tracks.orEmpty(),
                        )
                    } else {
                        current.copy(
                            downloadedKeys = downloadedKeys,
                            downloadedTrackSizes = trackSizes,
                            activeTasksByKey = activeByKey,
                            upgradeableDownloadKeys = upgradeable,
                        )
                    }
                }
            }
        }
    }

    private fun loadMissingWorkMetadata(workId: Long) {
        viewModelScope.launchIO {
            try {
                val full = api.fetchWork(workId)
                val localCoverUri = offlineResolver.resolveLocalCoverUri(workId)
                val enriched = AudioOfflineCatalogBuilder.enrichWorkWithLocalCover(full, localCoverUri)
                _state.update { current ->
                    if (current.work?.id != workId) return@update current
                    current.copy(work = enriched)
                }
                // The fetched work carries the account state the feed row could not, so the
                // heart settles on it rather than on the bare snapshot it opened with.
                if (_state.value.work?.id == workId) _isFavorite.value = isFavorite(full)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Audio work metadata fetch failed" }
            }
        }
    }

    private suspend fun loadTracksAndExtras(work: Work, generation: Int) {
        val downloaded = downloadIndex.getWork(work.id)
        val localCoverUri = offlineResolver.resolveLocalCoverUri(work.id)
        val hasLocalTracks = downloaded != null && downloaded.tracks.isNotEmpty()

        val tracksDeferred = viewModelScope.async { api.fetchTracks(work.id) }

        if (hasLocalTracks) {
            // Give fast/cached online responses a brief grace window so opening a downloaded work
            // online lands straight on the final tree without flashing offline -> online.
            val fastAttempt = withTimeoutOrNull(ONLINE_GRACE_MS) {
                runCatching { tracksDeferred.await() }
            }
            if (fastAttempt != null) {
                val nodes = fastAttempt.getOrNull()
                if (nodes != null) {
                    applyOnlineCatalog(work, nodes, localCoverUri, generation)
                    launchAuxiliaryFetches(work.id, generation)
                } else {
                    applyOfflineSnapshot(work, downloaded, localCoverUri, generation, isOfflineFallback = true)
                }
                return
            }
            applyOfflineSnapshot(work, downloaded, localCoverUri, generation, isOfflineFallback = false)
        }

        try {
            val nodes = tracksDeferred.await()
            applyOnlineCatalog(work, nodes, localCoverUri, generation)
            launchAuxiliaryFetches(work.id, generation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Audio detail load failed" }
            applyTrackLoadFailure(generation, hasLocalTracks, e)
        }
    }

    private fun applyOnlineCatalog(
        work: Work,
        nodes: List<TrackNode>,
        localCoverUri: String?,
        generation: Int,
    ) {
        val resolvedWork = AudioOfflineCatalogBuilder.enrichWorkWithLocalCover(
            _state.value.work ?: work,
            localCoverUri,
        )
        val quality = AudioQualityMode.fromPreference(basePreferences.audioQuality.get())
        val catalog = nodes.buildAudioTrackCatalog(resolvedWork, quality)
        val upgradeable = computeUpgradeableKeys(nodes, resolvedWork)
        updatePlaylistUrls(catalog.tracks)
        _state.update { current ->
            if (generation != loadGeneration) return@update current
            current.copy(
                loading = false,
                error = false,
                errorMessage = null,
                isOfflineFallback = false,
                work = resolvedWork,
                rootNodes = catalog.rootNodes,
                flatTracks = catalog.tracks,
                rawNodes = nodes,
                upgradeableDownloadKeys = upgradeable,
            )
        }
    }

    /**
     * Loads similar works and language editions after the track tree is already painted so a slow
     * or offline auxiliary request can never stall the main screen.
     */
    private fun launchAuxiliaryFetches(workId: Long, generation: Int) {
        auxiliaryJob?.cancel()
        auxiliaryJob = viewModelScope.launchIO {
            launch {
                val similar = fetchNeighborsWithBudget(workId).orEmpty()
                if (similar.isNotEmpty()) {
                    _state.update { current ->
                        if (generation != loadGeneration) current else current.copy(neighbors = similar)
                    }
                }
            }
            launch {
                val languageEditions = fetchEditionsWithBudget(workId).orEmpty()
                if (languageEditions.isNotEmpty()) {
                    _state.update { current ->
                        if (generation != loadGeneration) current else current.copy(editions = languageEditions)
                    }
                }
            }
        }
    }

    private fun applyOfflineSnapshot(
        work: Work,
        downloaded: AudioDownloadedWork,
        localCoverUri: String?,
        generation: Int,
        isOfflineFallback: Boolean,
    ) {
        val offlineCatalog = AudioOfflineCatalogBuilder.buildOfflineCatalog(downloaded, localCoverUri)
        val offlineWork = AudioOfflineCatalogBuilder.enrichWorkWithLocalCover(
            if (work.tags.isEmpty()) downloaded.work else work,
            localCoverUri,
        )
        updatePlaylistUrls(offlineCatalog.tracks)
        _state.update { current ->
            if (generation != loadGeneration) return@update current
            current.copy(
                loading = false,
                error = false,
                errorMessage = null,
                isOfflineFallback = isOfflineFallback,
                work = offlineWork,
                rootNodes = offlineCatalog.rootNodes,
                flatTracks = offlineCatalog.tracks,
                rawNodes = emptyList(),
                upgradeableDownloadKeys = emptySet(),
                neighbors = emptyList(),
                editions = emptyList(),
            )
        }
    }

    private fun applyTrackLoadFailure(generation: Int, hasLocalTracks: Boolean, error: Exception) {
        _state.update { current ->
            if (generation != loadGeneration) return@update current
            if (hasLocalTracks) {
                current.copy(
                    loading = false,
                    error = false,
                    errorMessage = null,
                    isOfflineFallback = true,
                )
            } else {
                current.copy(
                    loading = false,
                    error = true,
                    errorMessage = error.message ?: error.javaClass.simpleName,
                    isOfflineFallback = false,
                )
            }
        }
    }

    private suspend fun fetchNeighborsWithBudget(workId: Long): List<Work>? =
        withTimeoutOrNull(NEIGHBOR_BUDGET_MS) {
            try {
                api.fetchNeighbors(workId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Audio neighbour fetch failed" }
                emptyList()
            }
        }

    private suspend fun fetchEditionsWithBudget(workId: Long): List<WorkEdition>? =
        withTimeoutOrNull(NEIGHBOR_BUDGET_MS) {
            try {
                api.fetchEditions(workId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Audio edition fetch failed" }
                emptyList()
            }
        }

    private fun computeUpgradeableKeys(nodes: List<TrackNode>, work: Work): Set<String> {
        val downloadQuality = AudioQualityMode.fromPreference(basePreferences.audioDownloadQuality.get())
        return AudioOfflineCatalogBuilder.resolveUpgradeableKeys(
            nodes = nodes,
            work = work,
            downloadQuality = downloadQuality,
            downloadedWork = downloadIndex.getWork(work.id),
        )
    }

    private fun updatePlaylistUrls(tracks: List<AudioPlayItem>) {
        val storedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        _playlistUrls.value = tracks
            .filter { it.mediaStreamUrl in storedUrls }
            .map { it.mediaStreamUrl }
            .toSet()
    }

    /**
     * Show or hide the similar row. The choice is remembered for the whole session, so opening it
     * on one work leaves it open on the next — collapsing stays available but is not forced back.
     */
    fun toggleNeighbors() {
        val expanded = !_state.value.neighborsExpanded
        neighborsExpanded.value = expanded
        _state.update { it.copy(neighborsExpanded = expanded) }
    }

    /**
     * The [Work] behind a language edition. The edition already carries the backend id, so this is
     * a detail fetch the page would have made anyway, and it arrives with tags and cover filled in.
     */
    suspend fun resolveEdition(edition: WorkEdition): Work? = try {
        api.fetchWork(edition.id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Audio edition lookup failed" }
        null
    }

    fun toggleInPlaylist(item: AudioPlayItem): Boolean {
        val added = playlistStore.toggle(item)
        refreshPlaylistState()
        return added
    }

    fun toggleWorkPlaylist(items: List<AudioPlayItem>): Boolean {
        if (items.isEmpty()) return false
        val queuedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        return if (items.all { it.mediaStreamUrl in queuedUrls }) {
            playlistStore.removeWork(items.first().workId, items.first().workTitle)
            refreshPlaylistState()
            false
        } else {
            val added = playlistStore.addAll(items) > 0
            refreshPlaylistState()
            added
        }
    }

    fun toggleFolderPlaylist(folderPath: String): Boolean {
        val items = _state.value.flatTracks.filter { it.folderPath == folderPath }
        if (items.isEmpty()) return false
        val queuedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        return if (items.all { it.mediaStreamUrl in queuedUrls }) {
            playlistStore.removeAll(items.map { it.mediaStreamUrl })
            refreshPlaylistState()
            false
        } else {
            val added = playlistStore.addAll(items) > 0
            refreshPlaylistState()
            added
        }
    }

    /**
     * Ensures [items] are all present in the shared playlist, keeping any track already queued.
     * Silent on purpose: the folder rows turning into their checked state is the feedback.
     */
    fun enqueueFolder(items: List<AudioPlayItem>) {
        if (items.isEmpty()) return
        playlistStore.addAll(items)
        refreshPlaylistState()
    }

    /**
     * Collects or drops [work] on the account, keeping the local copy as the offline answer.
     *
     * The button moves first and is put back when the write does not land: a mark that silently
     * never reached the account is what made the site and the app disagree in the first place.
     */
    fun toggleFavorite(work: Work) {
        val mark = !_isFavorite.value
        _isFavorite.value = mark
        if (mark) favoriteStore.add(work) else favoriteStore.remove(work.id)
        if (!accountSync.isSignedIn()) return
        viewModelScope.launchIO {
            if (accountSync.setMarked(work, mark)) return@launchIO
            _isFavorite.value = !mark
            if (mark) favoriteStore.remove(work.id) else favoriteStore.add(work)
        }
    }

    /**
     * Whether the account holds [work] as marked.
     *
     * Once the account has answered, its answer is the only one that counts. The state carried by
     * the work itself is a snapshot from whenever the list was fetched, so falling back to it after
     * an uncollect would read the state that was just deleted and put the heart straight back —
     * and the next tap would then re-create the row on the account.
     */
    private fun isFavorite(work: Work): Boolean {
        if (!accountSync.isSignedIn()) return favoriteStore.contains(work.id)
        if (accountSync.hasLoaded() || accountSync.progressOf(work.id) != null) {
            return accountSync.isMarked(work.id)
        }
        return AudioAccountProgress.fromWire(work.progress) == AudioAccountProgress.MARKED
    }

    private fun refreshPlaylistState() {
        val tracks = _state.value.flatTracks
        val storedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        _playlistUrls.value = tracks
            .filter { it.mediaStreamUrl in storedUrls }
            .map { it.mediaStreamUrl }
            .toSet()
    }

    companion object {
        /**
         * Outside the ViewModel because every details page builds its own instance: expanding the
         * similar row on one work should not collapse it again on the next.
         */
        private val neighborsExpanded = MutableStateFlow(false)
    }
}

/**
 * How long the details page waits for the similar row before painting without it.
 *
 * Measured against the live backend: a direct answer takes about 1.1 s, and the translated-edition
 * path — direct miss, edition lookup, sibling request — lands at about 0.6 s once the detail
 * response is cached. Both sit in the same second the track list takes, so this is never reached
 * in normal use; it only bounds a recommender that stalls.
 */
private const val NEIGHBOR_BUDGET_MS = 6_000L

/** Short grace period for fast/cached online responses before rendering the offline tree. */
private const val ONLINE_GRACE_MS = 300L
