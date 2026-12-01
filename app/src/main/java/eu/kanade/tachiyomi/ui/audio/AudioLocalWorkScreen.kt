package eu.kanade.tachiyomi.ui.audio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.audio.AudioLocalWorkContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.audio.AudioHistoryStore
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioPlaylistStore
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadManager
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedWork
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineCatalogBuilder
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineMediaResolver
import eu.kanade.tachiyomi.data.audio.trackKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.launchIO
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Purely local track browser for a downloaded work.
 *
 * Makes zero network requests and initializes its first frame synchronously from the in-memory
 * download index so tapping a downloaded work opens instantaneously — even completely offline.
 */
class AudioLocalWorkScreen(
    internal val workId: Long,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<AudioLocalWorkViewModel>()
        remember(workId) {
            viewModel.bind(workId)
            true
        }
        val controller = remember { Injekt.get<AudioPlayerController>() }
        val state by viewModel.state.collectAsState()
        val playlistUrls by viewModel.playlistUrls.collectAsState()
        val currentTrackKey = controller.state.item?.takeIf { it.workId == workId }?.trackKey
        val isCurrentTrackPlaying = currentTrackKey != null && controller.state.isPlaying

        LaunchedEffect(Unit) {
            viewModel.refreshPlaybackContext()
        }
        LaunchedEffect(state.isMissing) {
            if (state.isMissing) {
                navigator.pop()
            }
        }

        AudioLocalWorkContent(
            state = state,
            playlistUrls = playlistUrls,
            currentTrackKey = currentTrackKey,
            isCurrentTrackPlaying = isCurrentTrackPlaying,
            bottomBar = { AudioMiniPlayerNavigationBar() },
            navigateUp = navigator::pop,
            onOpenOnlineDetail = {
                state.work?.let { navigator.push(AudioDetailScreen(it)) }
            },
            onClickTrack = { index ->
                val target = state.flatTracks.getOrNull(index) ?: return@AudioLocalWorkContent
                val folderTracks = state.flatTracks.filter { it.folderPath == target.folderPath }
                val startIndex = folderTracks
                    .indexOfFirst { it.mediaStreamUrl == target.mediaStreamUrl }
                    .coerceAtLeast(0)
                viewModel.enqueueTracks(folderTracks)
                navigator.push(AudioPlayerScreen(folderTracks, startIndex))
            },
            onAction = viewModel::onAction,
        )
    }
}

data class AudioLocalWorkState(
    val workId: Long = 0L,
    val work: Work? = null,
    val coverUri: String? = null,
    val rootNodes: List<TrackNode> = emptyList(),
    val flatTracks: List<AudioPlayItem> = emptyList(),
    val downloadedTrackSizes: Map<String, Long> = emptyMap(),
    val downloadedTrackCount: Int = 0,
    val totalCatalogTrackCount: Int = 0,
    val totalSizeBytes: Long = 0L,
    val formatBadges: List<String> = emptyList(),
    val lastListenedTrackKey: String? = null,
    val isMissing: Boolean = false,
)

sealed interface AudioLocalWorkAction {
    data class ToggleTrackPlaylist(val item: AudioPlayItem) : AudioLocalWorkAction
    data class ToggleFolderPlaylist(val folderPath: String) : AudioLocalWorkAction
    data object ToggleWorkPlaylist : AudioLocalWorkAction
    data class EnqueueSelected(val items: List<AudioPlayItem>) : AudioLocalWorkAction
    data class DeleteTracks(val downloadKeys: Set<String>) : AudioLocalWorkAction
    data object DeleteWork : AudioLocalWorkAction
}

class AudioLocalWorkViewModel(
    private val downloadManager: AudioDownloadManager = Injekt.get(),
    private val offlineResolver: AudioOfflineMediaResolver = Injekt.get(),
    private val playlistStore: AudioPlaylistStore = Injekt.get(),
    private val historyStore: AudioHistoryStore = Injekt.get(),
) : ViewModel() {

    private val _state = MutableStateFlow(AudioLocalWorkState())
    val state: StateFlow<AudioLocalWorkState> = _state.asStateFlow()

    private val _playlistUrls = MutableStateFlow<Set<String>>(emptySet())
    val playlistUrls: StateFlow<Set<String>> = _playlistUrls.asStateFlow()

    private var boundWorkId: Long? = null
    private var resolvedCoverUri: String? = null
    private var observerJob: Job? = null

    fun bind(workId: Long) {
        if (boundWorkId == workId) return
        boundWorkId = workId
        resolvedCoverUri = offlineResolver.peekCachedCoverUri(workId)

        // Seed synchronously from in-memory index so frame 1 renders with zero blank/loading flash.
        applyDownloadedSnapshot(workId, downloadManager.downloadedWorks.value[workId])
        resolveCoverInBackground(workId)
        observeLocalWork(workId)
    }

    fun refreshPlaybackContext() {
        val workId = boundWorkId ?: return
        val lastKey = resolveLastListenedTrackKey(workId)
        _state.update { current ->
            if (current.workId != workId) current else current.copy(lastListenedTrackKey = lastKey)
        }
        refreshPlaylistState(_state.value.flatTracks)
    }

    fun enqueueTracks(items: List<AudioPlayItem>) {
        if (items.isEmpty()) return
        playlistStore.addAll(items)
        refreshPlaylistState(_state.value.flatTracks)
    }

    fun onAction(action: AudioLocalWorkAction) {
        val workId = boundWorkId ?: return
        when (action) {
            is AudioLocalWorkAction.ToggleTrackPlaylist -> {
                playlistStore.toggle(action.item)
                refreshPlaylistState(_state.value.flatTracks)
            }
            is AudioLocalWorkAction.ToggleFolderPlaylist -> toggleFolderPlaylist(action.folderPath)
            AudioLocalWorkAction.ToggleWorkPlaylist -> toggleWorkPlaylist()
            is AudioLocalWorkAction.EnqueueSelected -> enqueueTracks(action.items)
            is AudioLocalWorkAction.DeleteTracks -> {
                if (action.downloadKeys.isEmpty()) return
                viewModelScope.launchIO {
                    downloadManager.deleteTracks(workId, action.downloadKeys)
                }
            }
            AudioLocalWorkAction.DeleteWork -> {
                viewModelScope.launchIO {
                    downloadManager.deleteWorks(setOf(workId))
                }
            }
        }
    }

    private fun resolveCoverInBackground(workId: Long) {
        if (!resolvedCoverUri.isNullOrBlank()) return
        viewModelScope.launchIO {
            val cover = offlineResolver.resolveLocalCoverUri(workId) ?: return@launchIO
            if (boundWorkId != workId) return@launchIO
            resolvedCoverUri = cover
            applyDownloadedSnapshot(workId, downloadManager.downloadedWorks.value[workId])
        }
    }

    private fun observeLocalWork(workId: Long) {
        observerJob?.cancel()
        observerJob = viewModelScope.launch {
            downloadManager.downloadedWorks.collect { works ->
                if (boundWorkId != workId) return@collect
                applyDownloadedSnapshot(workId, works[workId])
            }
        }
    }

    private fun applyDownloadedSnapshot(workId: Long, downloaded: AudioDownloadedWork?) {
        if (downloaded == null || downloaded.tracks.isEmpty()) {
            _state.update {
                AudioLocalWorkState(
                    workId = workId,
                    isMissing = true,
                )
            }
            _playlistUrls.value = emptySet()
            return
        }

        val localCover = resolvedCoverUri
        val fallbackCover = downloaded.work.mainCoverUrl
            ?: downloaded.work.thumbnailCoverUrl
            ?: downloaded.work.samCoverUrl
        val displayCover = localCover ?: fallbackCover
        val enrichedWork = AudioOfflineCatalogBuilder.enrichWorkWithLocalCover(downloaded.work, localCover)
        val catalog = AudioOfflineCatalogBuilder.buildOfflineCatalog(downloaded, localCover)
        val formats = downloaded.tracks.values
            .mapNotNull { it.formatExtension.uppercase().takeIf(String::isNotBlank) }
            .distinct()
            .take(3)
        val trackSizes = downloaded.tracks.mapValues { it.value.sizeBytes }

        _state.value = AudioLocalWorkState(
            workId = workId,
            work = enrichedWork,
            coverUri = displayCover,
            rootNodes = catalog.rootNodes,
            flatTracks = catalog.tracks,
            downloadedTrackSizes = trackSizes,
            downloadedTrackCount = downloaded.tracks.size,
            totalCatalogTrackCount = downloaded.totalCatalogTrackCount,
            totalSizeBytes = downloaded.totalSizeBytes,
            formatBadges = formats,
            lastListenedTrackKey = resolveLastListenedTrackKey(workId),
            isMissing = false,
        )
        refreshPlaylistState(catalog.tracks)
    }

    private fun toggleWorkPlaylist() {
        val items = _state.value.flatTracks
        if (items.isEmpty()) return
        val queuedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        if (items.all { it.mediaStreamUrl in queuedUrls }) {
            playlistStore.removeWork(items.first().workId, items.first().workTitle)
        } else {
            playlistStore.addAll(items)
        }
        refreshPlaylistState(items)
    }

    private fun toggleFolderPlaylist(folderPath: String) {
        val items = _state.value.flatTracks.filter { track ->
            track.folderPath == folderPath ||
                (folderPath.isNotEmpty() && track.folderPath.startsWith("$folderPath/"))
        }
        if (items.isEmpty()) return
        val queuedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        if (items.all { it.mediaStreamUrl in queuedUrls }) {
            playlistStore.removeAll(items.map { it.mediaStreamUrl })
        } else {
            playlistStore.addAll(items)
        }
        refreshPlaylistState(_state.value.flatTracks)
    }

    private fun resolveLastListenedTrackKey(workId: Long): String? {
        return historyStore.load().firstOrNull { it.item.workId == workId }?.item?.trackKey
    }

    private fun refreshPlaylistState(tracks: List<AudioPlayItem>) {
        val storedUrls = playlistStore.load().mapTo(hashSetOf()) { it.mediaStreamUrl }
        _playlistUrls.value = tracks
            .filter { it.mediaStreamUrl in storedUrls }
            .map { it.mediaStreamUrl }
            .toSet()
    }
}
