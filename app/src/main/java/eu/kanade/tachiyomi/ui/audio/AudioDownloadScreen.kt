package eu.kanade.tachiyomi.ui.audio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.audio.AudioDownloadContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadManager
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadPauseReason
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadQueueCommand
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedWork
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineMediaResolver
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
        val state by viewModel.state.collectAsState()

        LaunchedEffect(initialTab) {
            viewModel.initialize(initialTab)
        }

        AudioDownloadContent(
            state = state,
            bottomBar = { AudioMiniPlayerNavigationBar() },
            navigateUp = navigator::pop,
            onOpenWork = { work -> navigator.push(AudioDetailScreen(work)) },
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
    private val basePreferences: BasePreferences = Injekt.get(),
) : ViewModel() {

    private val _state = MutableStateFlow(
        AudioDownloadScreenState(
            downloadQuality = AudioQualityMode.fromPreference(basePreferences.audioDownloadQuality.get()),
        ),
    )
    val state: StateFlow<AudioDownloadScreenState> = _state.asStateFlow()

    private val tabFlow = MutableStateFlow(AudioDownloadTab.DOWNLOADED)
    private val queryFlow = MutableStateFlow("")
    private val sortFlow = MutableStateFlow(AudioDownloadSort.RECENT)
    private val coverUrisFlow = MutableStateFlow<Map<Long, String>>(emptyMap())
    private val verifyingFlow = MutableStateFlow(false)
    private var initialized = false

    init {
        observeCoverUris()
        observeScreenState()
    }

    fun initialize(initialTab: AudioDownloadTab) {
        if (initialized) return
        initialized = true
        tabFlow.value = initialTab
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
        val next = current.next()
        basePreferences.audioDownloadQuality.set(next.preferenceValue)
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
        ) { works, covers, tasks, pauseReason ->
            DataSnapshot(works, covers, tasks, pauseReason)
        }

        viewModelScope.launch {
            combine(controlsFlow, dataFlow) { controls, data ->
                val rows = AudioDownloadUiMapper.filterAndSortDownloaded(
                    works = data.works.values,
                    query = controls.query,
                    sort = controls.sort,
                    coverUriResolver = { id -> data.covers[id] },
                )
                val activeGroups = AudioDownloadUiMapper.groupActiveTasks(data.tasks)
                AudioDownloadScreenState(
                    tab = controls.tab,
                    searchQuery = controls.query,
                    sort = controls.sort,
                    downloadQuality = controls.quality,
                    downloadedWorks = rows,
                    totalWorkCount = data.works.size,
                    totalSizeBytes = data.works.values.sumOf { it.totalSizeBytes },
                    activeGroups = activeGroups,
                    activeTaskCount = data.tasks.size,
                    failedTaskCount = data.tasks.count { it.status == AudioDownloadStatus.FAILED },
                    hasRunningOrQueued = data.tasks.any { it.isActive },
                    pauseReason = data.pauseReason,
                    isVerifying = controls.verifying,
                )
            }.collect { nextState ->
                _state.update { nextState }
            }
        }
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
        val tasks: List<eu.kanade.tachiyomi.data.audio.download.AudioDownloadTask>,
        val pauseReason: AudioDownloadPauseReason?,
    )
}
