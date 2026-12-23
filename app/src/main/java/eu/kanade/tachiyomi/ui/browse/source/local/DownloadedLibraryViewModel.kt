package eu.kanade.tachiyomi.ui.browse.source.local

import android.content.res.Configuration
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.core.preference.asState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

enum class LocalVaultMode {
    LOCAL,
    MIENNA,
    DOWNLOADED,
}

enum class DownloadedSortMode {
    CHAPTER_COUNT_DESC,
    TITLE_ASC,
}

@Immutable
data class DownloadedMangaItem(
    val manga: Manga,
    val sourceName: String,
    val downloadedCount: Int,
)

@Immutable
data class DownloadedSourceOption(
    val sourceId: Long,
    val name: String,
    val count: Int,
)

@Immutable
data class DownloadedLibraryState(
    val isLoading: Boolean = true,
    val allItems: List<DownloadedMangaItem> = emptyList(),
    val sources: List<DownloadedSourceOption> = emptyList(),
    val selectedSourceId: Long? = null,
    val searchQuery: String? = null,
    val sortMode: DownloadedSortMode = DownloadedSortMode.CHAPTER_COUNT_DESC,
    val selection: Set<Long> = emptySet(),
    val showConfirmDelete: Boolean = false,
) {
    val visibleItems: List<DownloadedMangaItem>
        get() {
            val q = searchQuery?.trim().orEmpty()
            val filtered = allItems.filter { item ->
                (selectedSourceId == null || item.manga.source == selectedSourceId) &&
                    (
                        q.isEmpty() ||
                            item.manga.title.contains(q, ignoreCase = true) ||
                            item.sourceName.contains(q, ignoreCase = true)
                        )
            }
            return when (sortMode) {
                DownloadedSortMode.CHAPTER_COUNT_DESC -> filtered.sortedWith(
                    compareByDescending<DownloadedMangaItem> { it.downloadedCount }
                        .thenComparator { a, b -> a.manga.title.compareToCaseInsensitiveNaturalOrder(b.manga.title) },
                )
                DownloadedSortMode.TITLE_ASC -> filtered.sortedWith { a, b ->
                    a.manga.title.compareToCaseInsensitiveNaturalOrder(b.manga.title)
                }
            }
        }
}

class DownloadedLibraryViewModel(
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    sourcePreferences: SourcePreferences = Injekt.get(),
) : ViewModel() {

    var displayMode by sourcePreferences.sourceDisplayMode.asState(viewModelScope)

    private val _state = MutableStateFlow(DownloadedLibraryState())
    val state: StateFlow<DownloadedLibraryState> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            downloadCache.changes.collectLatest {
                reloadItems()
            }
        }
    }

    fun columnsPreference(orientation: Int): PreferenceMutableState<Int> {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        return (if (isLandscape) libraryPreferences.landscapeColumns else libraryPreferences.portraitColumns)
            .asState(viewModelScope)
    }

    fun refreshCache() {
        viewModelScope.launchIO {
            _state.update { it.copy(isLoading = true) }
            downloadCache.invalidateCache()
            reloadItems()
        }
    }

    fun setSearchQuery(query: String?) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun selectSource(sourceId: Long?) {
        _state.update { it.copy(selectedSourceId = sourceId) }
    }

    fun setSortMode(mode: DownloadedSortMode) {
        _state.update { it.copy(sortMode = mode) }
    }

    fun toggleSelection(mangaId: Long) {
        _state.update { cur ->
            val next = if (mangaId in cur.selection) cur.selection - mangaId else cur.selection + mangaId
            cur.copy(selection = next)
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selection = emptySet(), showConfirmDelete = false) }
    }

    fun selectAllVisible() {
        _state.update { cur ->
            cur.copy(selection = cur.visibleItems.mapTo(HashSet()) { it.manga.id })
        }
    }

    fun invertSelection() {
        _state.update { cur ->
            val all = cur.visibleItems.mapTo(HashSet()) { it.manga.id }
            cur.copy(selection = all - cur.selection)
        }
    }

    fun requestDeleteSelected() {
        if (_state.value.selection.isEmpty()) return
        _state.update { it.copy(showConfirmDelete = true) }
    }

    fun dismissDeleteDialog() {
        _state.update { it.copy(showConfirmDelete = false) }
    }

    fun confirmDeleteSelectedDownloads() {
        val cur = _state.value
        val targets = cur.allItems.filter { it.manga.id in cur.selection }
        clearSelection()
        if (targets.isEmpty()) return
        viewModelScope.launchIO {
            for (item in targets) {
                val source = sourceManager.getOrStub(item.manga.source)
                downloadManager.deleteManga(item.manga, source, removeQueued = true)
            }
            reloadItems()
        }
    }

    private suspend fun reloadItems() {
        val entries = downloadManager.getDownloadedEntries()
        if (entries.isEmpty()) {
            _state.update {
                it.copy(
                    isLoading = false,
                    allItems = emptyList(),
                    sources = emptyList(),
                    selectedSourceId = null,
                    selection = emptySet(),
                )
            }
            return
        }

        val bySource = entries.groupBy { it.sourceId }
        val resolved = ArrayList<DownloadedMangaItem>(entries.size)
        val sourceOptions = ArrayList<DownloadedSourceOption>(bySource.size)

        for ((sourceId, sourceEntries) in bySource) {
            val source = sourceManager.getOrStub(sourceId)
            val sourceName = source.name
            val mangaIds = mangaRepository.getMangaIdsBySourceId(sourceId).values.distinct()
            val mangasByDir = HashMap<String, Manga>(mangaIds.size)
            for (id in mangaIds) {
                val manga = mangaRepository.getMangaByIdOrNull(id) ?: continue
                mangasByDir.putIfAbsent(downloadProvider.getMangaDirName(manga.title), manga)
            }
            var matchedCount = 0
            for (entry in sourceEntries) {
                val manga = mangasByDir[entry.mangaDirName] ?: continue
                resolved.add(
                    DownloadedMangaItem(
                        manga = manga,
                        sourceName = sourceName,
                        downloadedCount = entry.chapterCount,
                    ),
                )
                matchedCount++
            }
            if (matchedCount > 0) {
                sourceOptions.add(
                    DownloadedSourceOption(
                        sourceId = sourceId,
                        name = sourceName,
                        count = matchedCount,
                    ),
                )
            }
        }

        sourceOptions.sortByDescending { it.count }
        val validIds = resolved.mapTo(HashSet()) { it.manga.id }
        val validSourceIds = sourceOptions.mapTo(HashSet()) { it.sourceId }

        _state.update { cur ->
            cur.copy(
                isLoading = false,
                allItems = resolved,
                sources = sourceOptions,
                selectedSourceId = cur.selectedSourceId?.takeIf { it in validSourceIds },
                selection = cur.selection.intersect(validIds),
            )
        }
    }
}
