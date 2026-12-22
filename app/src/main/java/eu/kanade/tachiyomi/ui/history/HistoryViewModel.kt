package eu.kanade.tachiyomi.ui.history

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.presentation.category.components.writableCategoryIds
import eu.kanade.presentation.history.HistoryUiModel
import eu.kanade.tachiyomi.data.backup.create.PreClearBackup
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.undo.UndoPillService
import eu.kanade.tachiyomi.util.lang.toLocalDate
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.model.HistoryVisibilityUndo
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.model.withLocalChapterDisplayMode
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.shouldDisplayChapterNumber
import tachiyomi.domain.manga.model.toMangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class HistoryViewModel(
    private val context: Context = Injekt.get(),
    private val addTracks: AddTracks = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga = Injekt.get(),
    private val getHistory: GetHistory = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val historyRepository: HistoryRepository = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val undoPill: UndoPillService = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
) : StateViewModel<HistoryViewModel.State>(State()) {

    private val _events: Channel<Event> = Channel(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            state.map { it.searchQuery }
                .distinctUntilChanged()
                .flatMapLatest { query ->
                    combine(
                        getHistory.subscribe(query ?: "").distinctUntilChanged(),
                        libraryPreferences.localChapterDisplayMode.changes(),
                    ) { history, localChapterDisplayMode ->
                        history.toHistoryUiModels(localChapterDisplayMode)
                    }
                        .catch { error ->
                            logcat(LogPriority.ERROR, error)
                            _events.send(Event.InternalError)
                        }
                        .flowOn(Dispatchers.IO)
                }
                .collect { newList -> mutableState.update { it.copy(list = newList) } }
        }
        viewModelScope.launch {
            basePreferences.incognitoMode.changes()
                .collect { incognito -> mutableState.update { it.copy(incognitoMode = incognito) } }
        }
    }

    private fun List<HistoryWithRelations>.toHistoryUiModels(
        localChapterDisplayMode: Long,
    ): List<HistoryUiModel> {
        return map { HistoryUiModel.Item(it.applyLocalChapterDisplay(localChapterDisplayMode)) }
            .insertSeparators { before, after ->
                val beforeDate = before?.item?.readAt?.time?.toLocalDate()
                val afterDate = after?.item?.readAt?.time?.toLocalDate()
                when {
                    beforeDate != afterDate && afterDate != null -> HistoryUiModel.Header(afterDate)
                    // Return null to avoid adding a separator between two items.
                    else -> null
                }
            }
    }

    /**
     * 历史条目的标题与篇目号都按当前库级显示模式取。
     *
     * 标题此前直接读 historyView 里每本 manga 的 `chapter_flags`，那只是「上次打开详情页时」
     * 写下的快照。改过库级偏好之后，只有打开过详情页的作品会跟着变，其余条目仍停在旧值，
     * 历史页就新旧混着显示。这里与详情页、阅读器同源套一遍偏好，只作用于展示副本，不写回数据库。
     */
    private fun HistoryWithRelations.applyLocalChapterDisplay(
        localChapterDisplayMode: Long,
    ): HistoryWithRelations {
        return withLocalChapterDisplayMode(localChapterDisplayMode)
            .hideLocalChapterNumber(localChapterDisplayMode)
    }

    /**
     * Local chapters only get a chapter number because the file name was parsed for one, which
     * turns names like "vol1-17.5" into a meaningless "第 1.17 篇". The chapter list already hides
     * that number unless local chapters were explicitly set to display it, so history must follow
     * the same rule instead of always printing whatever was parsed out of the file name.
     */
    private fun HistoryWithRelations.hideLocalChapterNumber(
        localChapterDisplayMode: Long,
    ): HistoryWithRelations {
        val showChapterNumber = shouldDisplayChapterNumber(
            sourceId = coverData.sourceId,
            localDisplayMode = localChapterDisplayMode,
        )
        return if (showChapterNumber) this else copy(chapterNumber = -1.0)
    }

    /**
     * Opens the chapter referenced by the most recent history entry, at the page it was last left.
     *
     * This intentionally does not advance to the next chapter: the history tab should resume
     * exactly where the user left off.
     */
    suspend fun getNextChapter(): Chapter? {
        return withIOContext { getHistoryLastReadChapter() }
    }

    /**
     * Opens the chapter referenced by [chapterId], at the page it was last left.
     */
    fun getNextChapterForManga(chapterId: Long) {
        viewModelScope.launchIO {
            sendChapterEvent(getChapter.await(chapterId))
        }
    }

    private suspend fun getHistoryLastReadChapter(): Chapter? {
        val history = historyRepository.getLastHistory() ?: return null
        return getChapter.await(history.chapterId)
    }

    private suspend fun sendChapterEvent(chapter: Chapter?) {
        _events.send(Event.OpenChapter(chapter))
    }

    fun toggleSelection(historyId: Long, selected: Boolean) {
        mutableState.update {
            it.copy(selection = if (selected) it.selection + historyId else it.selection - historyId)
        }
    }

    fun toggleAllSelection() {
        mutableState.update {
            it.copy(
                selection = it.list.orEmpty()
                    .filterIsInstance<HistoryUiModel.Item>()
                    .mapTo(mutableSetOf()) { uiModel -> uiModel.item.id },
            )
        }
    }

    fun invertSelection() {
        mutableState.update { state ->
            val all = state.list.orEmpty()
                .filterIsInstance<HistoryUiModel.Item>()
                .mapTo(mutableSetOf()) { uiModel -> uiModel.item.id }
            state.copy(selection = all - state.selection)
        }
    }

    fun clearSelection() {
        mutableState.update { it.copy(selection = emptySet()) }
    }

    // ---- 多选加入书架 ----

    /**
     * 多选底栏的「添加到书架」：把选中历史背后的作品加入书架，已在书架的跳过。
     * 单部作品保留旧长按菜单的重复检查；批量逐部问一遍就太吵，与浏览源的批量加书架一致。
     */
    fun addSelectionToLibrary() {
        viewModelScope.launchIO {
            val mangas = selectedMangas()
            if (mangas.isEmpty()) {
                clearSelection()
                return@launchIO
            }
            if (mangas.size == 1 && !mangas.first().favorite) {
                val manga = mangas.first()
                val duplicates = getDuplicateLibraryManga(manga)
                if (duplicates.isNotEmpty()) {
                    setDialog(Dialog.DuplicateManga(manga, duplicates))
                    return@launchIO
                }
            }
            openCategoryDialog(mangas)
        }
    }

    /** 重复弹窗确认后，直接打开分类选择弹窗供用户挑选书架。 */
    fun addFavorite(manga: Manga) {
        viewModelScope.launchIO {
            openCategoryDialog(listOf(manga))
        }
    }

    fun showMigrateDialog(target: Manga, current: Manga) {
        mutableState.update { it.copy(dialog = Dialog.Migrate(target = target, current = current)) }
    }

    private suspend fun openCategoryDialog(mangas: List<Manga>) {
        val categories = getCategories.await()
        val perManga = mangas.associateWith { manga ->
            if (manga.favorite) {
                true to getCategories.await(manga.id).map { it.id }.toSet()
            } else {
                false to emptySet()
            }
        }
        val hasFavorite = perManga.values.any { (favorite, _) -> favorite }
        val initialSelection = categories.map { category ->
            val holders = if (category.isSystemCategory) {
                perManga.values.count { (favorite, cats) -> favorite && cats.isEmpty() }
            } else {
                perManga.values.count { (favorite, cats) -> favorite && category.id in cats }
            }
            when (holders) {
                0 -> CheckboxState.State.None(category)
                perManga.size -> CheckboxState.State.Checked(category)
                else -> CheckboxState.TriState.Exclude(category)
            }
        }
        setDialog(
            Dialog.ChangeCategoryBatch(
                mangas = mangas,
                initialSelection = initialSelection,
                hasFavorite = hasFavorite,
            ),
        )
    }

    /** 分类弹窗确认：按勾选增删分类，并将未入书架的作品一并加入书架。 */
    fun setMangasCategories(mangas: List<Manga>, include: List<Long>, exclude: List<Long>) {
        if (mangas.isEmpty()) {
            clearSelection()
            return
        }
        val writable = writableCategoryIds(include)
        viewModelScope.launchNonCancellable {
            mangas.forEach { manga ->
                val categoryIds = if (manga.favorite) {
                    getCategories.await(manga.id)
                        .map { it.id }
                        .subtract(exclude.toSet())
                        .plus(writable)
                        .toList()
                } else {
                    writable
                }
                setMangaCategories.await(manga.id, categoryIds)
                if (!manga.favorite) {
                    if (manga.source == LocalSource.ID) {
                        updateManga.await(
                            manga.copy(favorite = true).toMangaUpdate().copy(dateAdded = null),
                        )
                    } else {
                        updateManga.awaitUpdateFavorite(manga.id, true)
                    }
                    addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source))
                }
            }
            clearSelection()
        }
    }

    /** 将选中的已在书架作品移出书架，并提供撤销条恢复原分类与加入时间。 */
    fun removeMangasFromLibrary(mangas: List<Manga>) {
        val favorited = mangas.filter { it.favorite }
        clearSelection()
        if (favorited.isEmpty()) return
        viewModelScope.launchNonCancellable {
            val dateAddedById = favorited.associate { it.id to it.dateAdded }
            val categoryIdsById = favorited.associate { it.id to getCategories.await(it.id).map { c -> c.id } }
            updateManga.awaitAll(
                favorited.map {
                    it.removeCovers(coverCache)
                    MangaUpdate(
                        id = it.id,
                        favorite = false,
                        dateAdded = if (it.source == LocalSource.ID) null else 0,
                    )
                },
            )
            favorited.forEach { setMangaCategories.await(it.id, emptyList()) }

            val restore: suspend () -> Unit = {
                updateManga.awaitAll(
                    favorited.map {
                        MangaUpdate(
                            id = it.id,
                            favorite = true,
                            dateAdded = dateAddedById[it.id].takeIf { _ -> it.source != LocalSource.ID },
                        )
                    },
                )
                favorited.forEach { setMangaCategories.await(it.id, categoryIdsById[it.id].orEmpty()) }
            }
            undoPill.show(context.stringResource(MR.strings.undo_removed_from_library, favorited.size), restore)
        }
    }

    /** 选中历史条目背后的作品，同一条目的多条历史归并为一部。 */
    private suspend fun selectedMangas(): List<Manga> {
        val ids = state.value.selection
        if (ids.isEmpty()) return emptyList()
        val mangaIds = state.value.list.orEmpty()
            .filterIsInstance<HistoryUiModel.Item>()
            .filter { it.item.id in ids }
            .map { it.item.mangaId }
            .distinct()
        return mangaIds.mapNotNull { getManga.await(it) }
    }

    fun deleteSelection() {
        val historyIds = state.value.selection
        if (historyIds.isEmpty()) return
        clearSelection()
        deleteHistoryInternal(historyIds)
    }

    fun deleteHistory(historyId: Long) {
        deleteHistoryInternal(setOf(historyId))
    }

    private fun deleteHistoryInternal(historyIds: Set<Long>) {
        viewModelScope.launchIO {
            val undo = historyRepository.hideHistory(historyIds)
            if (undo.entries.isNotEmpty()) _events.send(Event.HistoryDeleted(undo))
        }
    }

    fun removeAllHistory() {
        viewModelScope.launchNonCancellable {
            withIOContext {
                if (historyRepository.getLastHistory() == null) return@withIOContext
                PreClearBackup.create()
                val undo = historyRepository.hideHistory()
                if (undo.entries.isNotEmpty()) _events.send(Event.HistoryCleared(undo))
            }
        }
    }

    /** The pill outlives this screen. Restore visibility only if no newer visit replaced it. */
    suspend fun restoreAllHistory(entries: HistoryVisibilityUndo) = withIOContext {
        historyRepository.undoHistoryVisibility(entries)
    }

    suspend fun restoreHistory(updates: HistoryVisibilityUndo) = withIOContext {
        historyRepository.undoHistoryVisibility(updates)
    }

    fun updateSearchQuery(query: String?) {
        mutableState.update { it.copy(searchQuery = query) }
    }

    fun setDialog(dialog: Dialog?) {
        mutableState.update { it.copy(dialog = dialog) }
    }

    @Immutable
    data class State(
        val searchQuery: String? = null,
        val list: List<HistoryUiModel>? = null,
        val selection: Set<Long> = emptySet(),
        val dialog: Dialog? = null,
        val incognitoMode: Boolean = false,
    )

    sealed interface Dialog {
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class ChangeCategoryBatch(
            val mangas: List<Manga>,
            val initialSelection: List<CheckboxState<Category>>,
            val hasFavorite: Boolean = false,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    sealed interface Event {
        data class OpenChapter(val chapter: Chapter?) : Event
        data object InternalError : Event
        data class HistoryCleared(val entries: HistoryVisibilityUndo) : Event
        data class HistoryDeleted(val updates: HistoryVisibilityUndo) : Event
    }
}
