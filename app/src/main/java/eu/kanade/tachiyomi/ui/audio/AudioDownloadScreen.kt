package eu.kanade.tachiyomi.ui.audio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.audio.AudioDownloadContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.audio.AudioHistoryStore
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioPlaylistStore
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadManager
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadPauseReason
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadQueueCommand
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadTask
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedWork
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineCatalogBuilder
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineMediaResolver
import eu.kanade.tachiyomi.data.audio.isVideoSource
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class AudioDownloadScreen(
    private val initialTab: AudioDownloadTab = AudioDownloadTab.DOWNLOADED,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val viewModel = viewModel<AudioDownloadViewModel>()
        val controller = remember { Injekt.get<AudioPlayerController>() }
        val playlistStore = remember { Injekt.get<AudioPlaylistStore>() }
        val state by viewModel.state.collectAsState()

        LaunchedEffect(initialTab) {
            viewModel.initialize(initialTab)
        }
        LaunchedEffect(Unit) {
            viewModel.refreshLastListened()
        }

        AudioDownloadContent(
            state = state,
            bottomBar = { AudioMiniPlayerNavigationBar() },
            navigateUp = navigator::pop,
            onOpenLocalWork = { workId -> navigator.push(AudioLocalWorkScreen(workId)) },
            onOpenOnlineDetail = { work -> navigator.push(AudioDetailScreen(work)) },
            onRandomPlay = {
                val tracks = viewModel.pickRandomDownloadedTracks(excludeWorkId = controller.state.item?.workId)
                if (tracks.isNotEmpty()) {
                    playlistStore.addAll(tracks)
                    controller.start(tracks, 0, 0L)
                    AudioPlaybackService.start(context)
                }
            },
            onOpenSettings = { navigator.push(SettingsScreen(SettingsScreen.Destination.Download)) },
            onVerifyLocalFiles = {
                viewModel.verifyLocalFiles(
                    onSuccess = { count ->
                        context.toast(context.stringResource(MR.strings.audio_downloads_verify_done, count))
                    },
                    onError = { message ->
                        context.toast(context.stringResource(MR.strings.audio_downloads_verify_failed, message))
                    },
                )
            },
            onAction = viewModel::onAction,
        )
    }
}

sealed interface AudioDownloadUiAction {
    data class SelectTab(val tab: AudioDownloadTab) : AudioDownloadUiAction
    data class ChangeSearchQuery(val query: String) : AudioDownloadUiAction
    data class SelectSort(val sort: AudioDownloadSort) : AudioDownloadUiAction
    data object ToggleDownloadQuality : AudioDownloadUiAction
    data class DeleteWorks(val workIds: Set<Long>) : AudioDownloadUiAction
    data class DispatchQueue(val command: AudioDownloadQueueCommand) : AudioDownloadUiAction
}

class AudioDownloadViewModel(
    private val downloadManager: AudioDownloadManager = Injekt.get(),
    private val offlineResolver: AudioOfflineMediaResolver = Injekt.get(),
    private val historyStore: AudioHistoryStore = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
) : ViewModel() {

    private val tabFlow = MutableStateFlow(AudioDownloadTab.DOWNLOADED)
    private val queryFlow = MutableStateFlow("")
    private val sortFlow = MutableStateFlow(AudioDownloadSort.RECENT)
    private val coverUrisFlow = MutableStateFlow(peekInitialCoverUris())
    private val lastListenedWorkIdFlow = MutableStateFlow(resolveLastListenedWorkId())
    private val verifyingFlow = MutableStateFlow(false)
    private var initialized = false

    // Seed synchronously from in-memory index & cached cover URIs so opening or returning to the
    // downloads screen never flashes an empty screen or remote-to-local cover swap on frame 1.
    private val _state = MutableStateFlow(
        buildScreenState(
            controls = ControlsSnapshot(
                tab = tabFlow.value,
                query = queryFlow.value,
                sort = sortFlow.value,
                quality = AudioQualityMode.fromPreference(basePreferences.audioDownloadQuality.get()),
                verifying = false,
            ),
            data = DataSnapshot(
                works = downloadManager.downloadedWorks.value,
                covers = coverUrisFlow.value,
                tasks = downloadManager.queueState.value,
                pauseReason = downloadManager.pauseReason.value,
                lastListenedWorkId = lastListenedWorkIdFlow.value,
            ),
        ),
    )
    val state: StateFlow<AudioDownloadScreenState> = _state.asStateFlow()

    init {
        observeCoverUris()
        observeScreenState()
    }

    fun initialize(initialTab: AudioDownloadTab) {
        if (initialized) return
        initialized = true
        tabFlow.value = initialTab
    }

    fun refreshLastListened() {
        lastListenedWorkIdFlow.value = resolveLastListenedWorkId()
    }

    fun pickRandomDownloadedTracks(excludeWorkId: Long?): List<AudioPlayItem> {
        val candidates = downloadManager.downloadedWorks.value.values.filter { it.tracks.isNotEmpty() }
        if (candidates.isEmpty()) return emptyList()
        val pool = candidates.filter { it.work.id != excludeWorkId }.ifEmpty { candidates }
        val chosen = pool.random()
        val cover = coverUrisFlow.value[chosen.work.id] ?: offlineResolver.peekCachedCoverUri(chosen.work.id)
        val allTracks = AudioOfflineCatalogBuilder.buildOfflineCatalog(chosen, cover).tracks
        val audioTracks = allTracks.filter { !it.isVideoSource }
        return audioTracks.ifEmpty { allTracks }
    }

    fun onAction(action: AudioDownloadUiAction) {
        when (action) {
            is AudioDownloadUiAction.SelectTab -> tabFlow.value = action.tab
            is AudioDownloadUiAction.ChangeSearchQuery -> queryFlow.value = action.query
            is AudioDownloadUiAction.SelectSort -> sortFlow.value = action.sort
            AudioDownloadUiAction.ToggleDownloadQuality -> toggleDownloadQuality()
            is AudioDownloadUiAction.DeleteWorks -> {
                viewModelScope.launchIO {
                    downloadManager.deleteWorks(action.workIds)
                }
            }
            is AudioDownloadUiAction.DispatchQueue -> downloadManager.dispatch(action.command)
        }
    }

    fun verifyLocalFiles(
        onSuccess: (Int) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (verifyingFlow.value) return
        verifyingFlow.value = true
        viewModelScope.launch {
            try {
                val rebuilt = withIOContext { downloadManager.index.verifyAndRebuildFromDisk() }
                onSuccess(rebuilt.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.message ?: e.javaClass.simpleName)
            } finally {
                verifyingFlow.value = false
            }
        }
    }

    private fun toggleDownloadQuality() {
        val current = AudioQualityMode.fromPreference(basePreferences.audioDownloadQuality.get())
        basePreferences.audioDownloadQuality.set(current.next().preferenceValue)
    }

    private fun peekInitialCoverUris(): Map<Long, String> {
        return buildMap {
            for (workId in downloadManager.downloadedWorks.value.keys) {
                offlineResolver.peekCachedCoverUri(workId)?.let { put(workId, it) }
            }
        }
    }

    private fun resolveLastListenedWorkId(): Long? {
        val downloadedIds = downloadManager.downloadedWorks.value.keys
        if (downloadedIds.isEmpty()) return null
        return historyStore.load().firstOrNull { it.item.workId in downloadedIds }?.item?.workId
    }

    private fun observeCoverUris() {
        viewModelScope.launchIO {
            downloadManager.downloadedWorks.collect { works ->
                val resolved = buildMap {
                    for (workId in works.keys) {
                        offlineResolver.resolveLocalCoverUri(workId)?.let { put(workId, it) }
                    }
                }
                coverUrisFlow.value = resolved
                lastListenedWorkIdFlow.value = resolveLastListenedWorkId()
            }
        }
    }

    private fun observeScreenState() {
        val controlsFlow = combine(
            tabFlow,
            queryFlow,
            sortFlow,
            basePreferences.audioDownloadQuality.changes(),
            verifyingFlow,
        ) { tab, query, sort, qualityPref, verifying ->
            ControlsSnapshot(
                tab = tab,
                query = query,
                sort = sort,
                quality = AudioQualityMode.fromPreference(qualityPref),
                verifying = verifying,
            )
        }

        val dataFlow = combine(
            downloadManager.downloadedWorks,
            coverUrisFlow,
            downloadManager.queueState,
            downloadManager.pauseReason,
            lastListenedWorkIdFlow,
        ) { works, covers, tasks, pauseReason, lastListenedId ->
            DataSnapshot(works, covers, tasks, pauseReason, lastListenedId)
        }

        viewModelScope.launch {
            combine(controlsFlow, dataFlow, ::buildScreenState).collect { nextState ->
                _state.update { nextState }
            }
        }
    }

    private fun buildScreenState(
        controls: ControlsSnapshot,
        data: DataSnapshot,
    ): AudioDownloadScreenState {
        val rows = AudioDownloadUiMapper.filterAndSortDownloaded(
            works = data.works.values,
            query = controls.query,
            sort = controls.sort,
            coverUriResolver = { id -> data.covers[id] },
        )
        val activeGroups = AudioDownloadUiMapper.groupActiveTasks(data.tasks, controls.query)
        val totalSpeed = data.tasks
            .filter { it.status == AudioDownloadStatus.DOWNLOADING }
            .sumOf { it.bytesPerSec.coerceAtLeast(0L) }
        return AudioDownloadScreenState(
            tab = controls.tab,
            searchQuery = controls.query,
            sort = controls.sort,
            downloadQuality = controls.quality,
            downloadedWorks = rows,
            totalWorkCount = data.works.size,
            totalSizeBytes = data.works.values.sumOf { it.totalSizeBytes },
            lastListenedWorkId = data.lastListenedWorkId,
            activeGroups = activeGroups,
            activeTaskCount = data.tasks.size,
            failedTaskCount = data.tasks.count { it.status == AudioDownloadStatus.FAILED },
            hasRunningOrQueued = data.tasks.any { it.isActive },
            totalActiveDownloadedBytes = data.tasks.sumOf { it.downloadedBytes.coerceAtLeast(0L) },
            totalActiveTotalBytes = data.tasks.sumOf { it.totalBytes.coerceAtLeast(0L) },
            totalActiveSpeedBytesPerSec = totalSpeed,
            pauseReason = data.pauseReason,
            isVerifying = controls.verifying,
        )
    }

    private data class ControlsSnapshot(
        val tab: AudioDownloadTab,
        val query: String,
        val sort: AudioDownloadSort,
        val quality: AudioQualityMode,
        val verifying: Boolean,
    )

    private data class DataSnapshot(
        val works: Map<Long, AudioDownloadedWork>,
        val covers: Map<Long, String>,
        val tasks: List<AudioDownloadTask>,
        val pauseReason: AudioDownloadPauseReason?,
        val lastListenedWorkId: Long?,
    )
}
