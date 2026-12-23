package eu.kanade.presentation.more.settings.screen

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.DeleteLocalChaptersDialog
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.SelectionToolbar
import eu.kanade.presentation.mylists.MyListShareGroup
import eu.kanade.presentation.mylists.PersonalListBatchPickerSheet
import eu.kanade.presentation.mylists.PersonalListEditorDialog
import eu.kanade.presentation.mylists.PersonalListManagerSheet
import eu.kanade.presentation.mylists.PersonalListMoveDialog
import eu.kanade.presentation.mylists.PersonalListNoteDialog
import eu.kanade.presentation.mylists.WorkbenchControlBar
import eu.kanade.presentation.mylists.WorkbenchEntriesContent
import eu.kanade.presentation.mylists.WorkbenchEntryUi
import eu.kanade.presentation.mylists.WorkbenchGranularityFilter
import eu.kanade.presentation.mylists.WorkbenchSelectionBottomBar
import eu.kanade.presentation.mylists.WorkbenchSortMode
import eu.kanade.presentation.mylists.WorkbenchViewMode
import eu.kanade.presentation.mylists.accentColor
import eu.kanade.presentation.mylists.buildMyListShareText
import eu.kanade.presentation.mylists.imageVector
import eu.kanade.presentation.mylists.myListChapterTitle
import eu.kanade.presentation.mylists.myListEntryMatchesQuery
import eu.kanade.presentation.mylists.myListSearchQuery
import eu.kanade.presentation.mylists.rememberLocalChapterDisplayMode
import eu.kanade.presentation.mylists.rememberMyListExportLauncher
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.export.ListExporter
import eu.kanade.tachiyomi.data.local.LocalEntryDeletionService
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListItem
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.data.undo.UndoPillService
import eu.kanade.tachiyomi.ui.manga.ChapterScope
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.withLocalChapterDisplayMode
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCover
import tachiyomi.source.local.image.LocalCoverManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

private sealed interface MyListTab {
    val tabKey: String

    data class Custom(val list: PersonalList) : MyListTab {
        override val tabKey: String = "custom-${list.id}"
    }

    data object GoodDoujins : MyListTab {
        override val tabKey: String = "system-good-doujins"
    }

    data object ReadReview : MyListTab {
        override val tabKey: String = "system-read-review"
    }
}

private data class LocalReadEntry(
    val chapterId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterUrl: String,
    val chapterName: String,
    val chapterTranslatedName: String?,
    val dateUpload: Long,
    val version: Long,
    val finishedAt: Long,
)

private data class GoodDoujinChapterMeta(
    val cover: LocalChapterCover,
    val translatedName: String?,
    val chapterUrl: String,
)

/**
 * 个人清单一体化 Tab 工作台。
 *
 * 顶部横向胶囊 Tab 直接切换自定义清单、好本子与已读完，支持左右滑动、
 * 清晰图文列表/舒适网格切换、粒度筛选、排序、多选移动/导出/撤销以及清单管理。
 */
class MyListsScreen(
    private val initialListId: Long? = null,
) : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()

        val personalListStore = remember { Injekt.get<PersonalListStore>() }
        val goodDoujinStore = remember { Injekt.get<GoodDoujinStore>() }
        val localFolderStore = remember { Injekt.get<LocalFolderStore>() }
        val database = remember { Injekt.get<Database>() }
        val basePreferences = remember { Injekt.get<BasePreferences>() }
        val undoPill = remember { Injekt.get<UndoPillService>() }
        val deletionService = remember { Injekt.get<LocalEntryDeletionService>() }
        val setReadStatus = remember { Injekt.get<SetReadStatus>() }
        val chapterRepository = remember { Injekt.get<ChapterRepository>() }

        val customLists by personalListStore.lists.collectAsState()
        val allPersonalItems by personalListStore.items.collectAsState()
        val goodDoujins by goodDoujinStore.marks.collectAsState()
        val localFolders by localFolderStore.folders.collectAsState()
        val readEntries by remember(database) {
            database.chaptersQueries
                .getReadChaptersBySource(LocalSource.ID, ::mapReadLocalEntry)
                .subscribeToList(Dispatchers.IO)
        }.collectAsState(initial = emptyList())

        val tabs = remember(customLists) {
            customLists.map { MyListTab.Custom(it) } + listOf(
                MyListTab.GoodDoujins,
                MyListTab.ReadReview,
            )
        }

        val initialPage = remember(initialListId, tabs) {
            if (initialListId != null) {
                tabs.indexOfFirst { it is MyListTab.Custom && it.list.id == initialListId }
                    .takeIf { it >= 0 } ?: 0
            } else {
                0
            }
        }
        val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { tabs.size })
        val activeTab = tabs.getOrElse(pagerState.currentPage) { MyListTab.GoodDoujins }

        // 界面持久化偏好：默认列表视图，按最近时间排序
        val viewModePref by basePreferences.personalListViewMode.changes()
            .collectAsState(initial = basePreferences.personalListViewMode.get())
        val sortModePref by basePreferences.personalListSortMode.changes()
            .collectAsState(initial = basePreferences.personalListSortMode.get())
        val viewMode = remember(viewModePref) { WorkbenchViewMode.fromPref(viewModePref) }
        val sortMode = remember(sortModePref) { WorkbenchSortMode.fromPref(sortModePref) }
        val localDisplayMode = rememberLocalChapterDisplayMode()

        var query by remember { mutableStateOf<String?>(null) }
        // 按当前 Tab 键重置粒度筛选与多选，切页当帧即对齐默认态，不再经由 LaunchedEffect 滞后一帧闪烁。
        var granularityFilter by remember(activeTab.tabKey) { mutableStateOf(WorkbenchGranularityFilter.ALL) }
        var selectedIds by remember(activeTab.tabKey) { mutableStateOf<Set<Long>>(emptySet()) }

        var showManagerSheet by remember { mutableStateOf(false) }
        var showQuickCreateDialog by remember { mutableStateOf(false) }
        var showMoveDialog by remember { mutableStateOf(false) }
        var editingNoteItem by remember { mutableStateOf<PersonalListItem?>(null) }
        var pendingDeletionItems by remember { mutableStateOf<List<PersonalListItem>?>(null) }
        var pendingAddChaptersToLists by remember { mutableStateOf<List<Pair<Long, Long>>?>(null) }
        var expandedFolderPicker by remember { mutableStateOf<Pair<WorkbenchEntryUi, ChapterScope>?>(null) }
        var pendingClearTab by remember { mutableStateOf<MyListTab?>(null) }

        val personalItemsByListId = remember(allPersonalItems) {
            allPersonalItems.groupBy { it.listId }
        }
        val folderMetaByRel = remember(localFolders) {
            localFolders.associateBy { it.folderRelPath }
        }
        var folderCoverUriByRel by remember { mutableStateOf<Map<String, Uri?>>(emptyMap()) }

        val countByTabKey = remember(personalItemsByListId, goodDoujins, readEntries) {
            buildMap<String, Int> {
                personalItemsByListId.forEach { (listId, list) ->
                    put("custom-$listId", list.size)
                }
                put(MyListTab.GoodDoujins.tabKey, goodDoujins.size)
                put(MyListTab.ReadReview.tabKey, readEntries.size)
            }
        }

        val goodDoujinMetaByChapterId = rememberGoodDoujinMeta(goodDoujins)

        val currentEntries = remember(
            activeTab,
            personalItemsByListId,
            goodDoujins,
            goodDoujinMetaByChapterId,
            readEntries,
            folderMetaByRel,
            folderCoverUriByRel,
            query,
            granularityFilter,
            sortMode,
            localDisplayMode,
        ) {
            buildEntriesForTab(
                tab = activeTab,
                personalItemsByListId = personalItemsByListId,
                goodDoujins = goodDoujins,
                goodDoujinMetaByChapterId = goodDoujinMetaByChapterId,
                readEntries = readEntries,
                folderMetaByRel = folderMetaByRel,
                folderCoverUriByRel = folderCoverUriByRel,
                query = myListSearchQuery(query),
                granularityFilter = granularityFilter,
                sortMode = sortMode,
                localDisplayMode = localDisplayMode,
                formatChapterCount = { count ->
                    context.stringResource(MR.strings.local_folder_chapter_count, count)
                },
            )
        }

        val pendingFolderCoverRels = remember(currentEntries, folderCoverUriByRel) {
            currentEntries.mapNotNullTo(linkedSetOf()) { entry ->
                val rel = entry.folderRelPath
                if (entry.collapsedChildren.isNotEmpty() && !rel.isNullOrBlank() && rel !in folderCoverUriByRel) {
                    rel
                } else {
                    null
                }
            }
        }
        LaunchedEffect(pendingFolderCoverRels) {
            if (pendingFolderCoverRels.isEmpty()) return@LaunchedEffect
            val resolved = withIOContext {
                val coverManager = runCatching { Injekt.get<LocalCoverManager>() }.getOrNull()
                pendingFolderCoverRels.associateWith { rel ->
                    runCatching { coverManager?.findFolderCover(rel)?.uri }.getOrNull()
                }
            }
            folderCoverUriByRel = folderCoverUriByRel + resolved
        }

        val currentCustomItemsRaw = remember(activeTab, personalItemsByListId) {
            if (activeTab is MyListTab.Custom) {
                personalItemsByListId[activeTab.list.id].orEmpty()
            } else {
                emptyList()
            }
        }

        LaunchedEffect(currentEntries) {
            val validIds = currentEntries.flatMapTo(hashSetOf()) { it.effectiveSelectionIds }
            if (selectedIds.any { it !in validIds }) {
                selectedIds = selectedIds.intersect(validIds)
            }
        }

        BackHandler(enabled = selectedIds.isNotEmpty()) {
            selectedIds = emptySet()
        }

        val activeTabTitle = when (activeTab) {
            is MyListTab.Custom -> activeTab.list.name
            MyListTab.GoodDoujins -> stringResource(MR.strings.good_doujin_list_title)
            MyListTab.ReadReview -> stringResource(MR.strings.local_read_review_title)
        }

        val exportEntries = remember(currentEntries, selectedIds) {
            if (selectedIds.isEmpty()) {
                currentEntries
            } else {
                currentEntries.filter { entry -> entry.effectiveSelectionIds.any { it in selectedIds } }
            }
        }
        val exportLauncher = rememberMyListExportLauncher(
            filename = when (activeTab) {
                is MyListTab.Custom -> "mihon_list_${activeTab.list.id}.txt"
                MyListTab.GoodDoujins -> "mihon_good_doujins.txt"
                MyListTab.ReadReview -> "mihon_read_review.txt"
            },
            enabled = exportEntries.isNotEmpty(),
            textProvider = { buildExportText(context, activeTabTitle, exportEntries) },
        )

        Scaffold(
            topBar = { scrollBehavior ->
                if (selectedIds.isNotEmpty()) {
                    SelectionToolbar(
                        selectedCount = selectedIds.size,
                        onClickUnselectAll = { selectedIds = emptySet() },
                        onClickSelectAll = {
                            selectedIds = currentEntries.flatMapTo(mutableSetOf()) { it.effectiveSelectionIds }
                        },
                        onClickInvertSelection = {
                            val all = currentEntries.flatMapTo(mutableSetOf()) { it.effectiveSelectionIds }
                            selectedIds = all - selectedIds
                        },
                    )
                } else {
                    SearchToolbar(
                        searchQuery = query,
                        onChangeSearchQuery = { query = it },
                        placeholderText = stringResource(MR.strings.personal_list_search_hint),
                        titleContent = {
                            AppBarTitle(title = stringResource(MR.strings.my_lists_title))
                        },
                        navigateUp = navigator::pop,
                        actions = {
                            val clearEnabled = when (activeTab) {
                                is MyListTab.Custom -> currentCustomItemsRaw.isNotEmpty()
                                MyListTab.GoodDoujins -> goodDoujins.isNotEmpty()
                                MyListTab.ReadReview -> readEntries.isNotEmpty()
                            }
                            AppBarActions(
                                buildList {
                                    add(
                                        AppBar.Action(
                                            title = stringResource(MR.strings.personal_list_manage),
                                            icon = Icons.Outlined.Tune,
                                            onClick = { showManagerSheet = true },
                                        ),
                                    )
                                    add(
                                        AppBar.Action(
                                            title = stringResource(MR.strings.export),
                                            icon = Icons.Outlined.FileUpload,
                                            onClick = exportLauncher,
                                            enabled = exportEntries.isNotEmpty(),
                                        ),
                                    )
                                    if (clearEnabled) {
                                        add(
                                            AppBar.OverflowAction(
                                                title = stringResource(
                                                    if (activeTab is MyListTab.ReadReview) {
                                                        MR.strings.local_read_review_clear
                                                    } else {
                                                        MR.strings.marks_list_clear
                                                    },
                                                ),
                                                onClick = { pendingClearTab = activeTab },
                                            ),
                                        )
                                    }
                                },
                            )
                        },
                        scrollBehavior = scrollBehavior,
                    )
                }
            },
            bottomBar = {
                val selectedCustomItems = remember(activeTab, currentCustomItemsRaw, selectedIds) {
                    if (activeTab is MyListTab.Custom) {
                        currentCustomItemsRaw.filter { it.id in selectedIds }
                    } else {
                        emptyList()
                    }
                }
                val deletableCustomChapters = remember(selectedCustomItems) {
                    selectedCustomItems.filter { it.isLocal && it.chapterId != null }
                }
                val otherCustomLists = remember(activeTab, customLists) {
                    if (activeTab is MyListTab.Custom) {
                        customLists.filter { it.id != activeTab.list.id }
                    } else {
                        emptyList()
                    }
                }

                WorkbenchSelectionBottomBar(
                    visible = selectedIds.isNotEmpty(),
                    exportEnabled = exportEntries.isNotEmpty(),
                    onExportClicked = exportLauncher,
                    onMoveClicked = if (activeTab is MyListTab.Custom && otherCustomLists.isNotEmpty()) {
                        { showMoveDialog = true }
                    } else {
                        null
                    },
                    onAddToPersonalListClicked = if (activeTab !is MyListTab.Custom) {
                        {
                            val pairs = currentEntries
                                .flatMap { entry ->
                                    if (entry.collapsedChildren.isNotEmpty()) {
                                        entry.collapsedChildren
                                    } else {
                                        listOf(entry)
                                    }
                                }
                                .filter { it.selectionId in selectedIds && it.chapterId != null }
                                .map { it.mangaId to it.chapterId!! }
                                .distinct()
                            if (pairs.isNotEmpty()) pendingAddChaptersToLists = pairs
                        }
                    } else {
                        null
                    },
                    onRemoveClicked = when (activeTab) {
                        is MyListTab.Custom -> {
                            {
                                val removedItems = selectedCustomItems
                                val drafts = removedItems.map { it.toDraft() }
                                selectedIds = emptySet()
                                scope.launch {
                                    personalListStore.removeItems(removedItems.map { it.id })
                                    undoPill.show(
                                        context.stringResource(
                                            MR.strings.personal_list_undo_removed,
                                            removedItems.size,
                                        ),
                                    ) {
                                        personalListStore.addDrafts(drafts)
                                    }
                                }
                            }
                        }
                        MyListTab.GoodDoujins -> {
                            {
                                val removed = goodDoujins.filter { it.chapterId in selectedIds }
                                selectedIds = emptySet()
                                scope.launch {
                                    goodDoujinStore.setAll(removed, false)
                                    undoPill.show(
                                        context.stringResource(
                                            MR.strings.undo_good_doujins_removed,
                                            removed.size,
                                        ),
                                    ) {
                                        goodDoujinStore.setAll(removed, true)
                                    }
                                }
                            }
                        }
                        MyListTab.ReadReview -> null
                    },
                    onMarkUnreadClicked = if (activeTab is MyListTab.ReadReview) {
                        {
                            val targets = readEntries.filter { it.chapterId in selectedIds }
                            selectedIds = emptySet()
                            scope.launch {
                                markReadEntriesUnread(
                                    context = context,
                                    entries = targets,
                                    chapterRepository = chapterRepository,
                                    setReadStatus = setReadStatus,
                                    undoPill = undoPill,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    onEditNoteClicked = if (activeTab is MyListTab.Custom && selectedCustomItems.size == 1) {
                        {
                            editingNoteItem = selectedCustomItems.first()
                            selectedIds = emptySet()
                        }
                    } else {
                        null
                    },
                    onDeleteLocalFilesClicked = if (
                        activeTab is MyListTab.Custom && deletableCustomChapters.isNotEmpty()
                    ) {
                        { pendingDeletionItems = deletableCustomChapters }
                    } else {
                        null
                    },
                )
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = contentPadding.calculateTopPadding()),
            ) {
                WorkbenchTabStrip(
                    tabs = tabs,
                    selectedIndex = pagerState.currentPage,
                    countByTabKey = countByTabKey,
                    onSelectTab = { index ->
                        if (index != pagerState.currentPage) {
                            scope.launch {
                                if (abs(index - pagerState.currentPage) > 1) {
                                    pagerState.scrollToPage(index)
                                } else {
                                    pagerState.animateScrollToPage(index)
                                }
                            }
                        }
                    },
                    onQuickCreate = { showQuickCreateDialog = true },
                )

                val allCount = currentCustomItemsRaw.size
                val worksCount = remember(currentCustomItemsRaw) {
                    currentCustomItemsRaw.count { it.isMangaLevel }
                }
                val chaptersCount = allCount - worksCount

                WorkbenchControlBar(
                    showGranularityFilter = activeTab is MyListTab.Custom,
                    granularityFilter = granularityFilter,
                    allCount = allCount,
                    worksCount = worksCount,
                    chaptersCount = chaptersCount,
                    onGranularityChange = { granularityFilter = it },
                    sortMode = sortMode,
                    onSortModeChange = { next ->
                        basePreferences.personalListSortMode.set(next.prefValue)
                    },
                    viewMode = viewMode,
                    onToggleViewMode = {
                        val next = if (viewMode == WorkbenchViewMode.LIST) {
                            WorkbenchViewMode.GRID
                        } else {
                            WorkbenchViewMode.LIST
                        }
                        basePreferences.personalListViewMode.set(next.prefValue)
                    },
                    onRandomGoodDoujin = if (activeTab is MyListTab.GoodDoujins && goodDoujins.isNotEmpty()) {
                        {
                            val pick = goodDoujins.random()
                            openChapterReader(context, scope, pick.mangaId, pick.chapterId)
                        }
                    } else {
                        null
                    },
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.weight(1f),
                    key = { index -> tabs.getOrNull(index)?.tabKey ?: index },
                ) { pageIndex ->
                    val pageTab = tabs.getOrNull(pageIndex) ?: return@HorizontalPager
                    val pageEntries = if (pageIndex == pagerState.currentPage) {
                        currentEntries
                    } else {
                        remember(
                            pageTab,
                            personalItemsByListId,
                            goodDoujins,
                            goodDoujinMetaByChapterId,
                            readEntries,
                            folderMetaByRel,
                            folderCoverUriByRel,
                            query,
                            sortMode,
                            localDisplayMode,
                        ) {
                            buildEntriesForTab(
                                tab = pageTab,
                                personalItemsByListId = personalItemsByListId,
                                goodDoujins = goodDoujins,
                                goodDoujinMetaByChapterId = goodDoujinMetaByChapterId,
                                readEntries = readEntries,
                                folderMetaByRel = folderMetaByRel,
                                folderCoverUriByRel = folderCoverUriByRel,
                                query = myListSearchQuery(query),
                                granularityFilter = WorkbenchGranularityFilter.ALL,
                                sortMode = sortMode,
                                localDisplayMode = localDisplayMode,
                                formatChapterCount = { count ->
                                    context.stringResource(MR.strings.local_folder_chapter_count, count)
                                },
                            )
                        }
                    }

                    val emptyRes = when {
                        myListSearchQuery(query).isNotEmpty() -> MR.strings.no_results_found
                        pageTab is MyListTab.GoodDoujins -> MR.strings.good_doujin_list_empty
                        pageTab is MyListTab.ReadReview -> MR.strings.local_read_review_empty
                        else -> MR.strings.personal_list_empty
                    }

                    val scopeForTab = when (pageTab) {
                        is MyListTab.Custom -> ChapterScope.PERSONAL_LIST(pageTab.list.id)
                        MyListTab.GoodDoujins -> ChapterScope.GOOD_DOUJIN
                        MyListTab.ReadReview -> ChapterScope.ALL
                    }

                    WorkbenchEntriesContent(
                        entries = pageEntries,
                        viewMode = viewMode,
                        groupedByManga = sortMode == WorkbenchSortMode.BY_MANGA,
                        selectedIds = if (pageIndex == pagerState.currentPage) selectedIds else emptySet(),
                        emptyRes = emptyRes,
                        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                        onEntryClick = { entry ->
                            if (entry.collapsedChildren.isNotEmpty()) {
                                expandedFolderPicker = entry to scopeForTab
                            } else if (entry.isWorkLevel || entry.chapterId == null) {
                                openManga(navigator, scope, context, entry.mangaId, scopeForTab)
                            } else {
                                openChapterReader(
                                    context = context,
                                    scope = scope,
                                    mangaId = entry.mangaId,
                                    chapterId = entry.chapterId,
                                    startFromBeginning = pageTab is MyListTab.ReadReview,
                                )
                            }
                        },
                        onOpenManga = { mangaId ->
                            openManga(navigator, scope, context, mangaId, scopeForTab)
                        },
                        onToggleSelection = { entry ->
                            val ids = entry.effectiveSelectionIds
                            if (selectedIds.isEmpty()) query = null
                            selectedIds = if (ids.all { it in selectedIds }) {
                                selectedIds - ids
                            } else {
                                selectedIds + ids
                            }
                        },
                        onEditNote = if (pageTab is MyListTab.Custom) {
                            { entry ->
                                editingNoteItem = allPersonalItems.firstOrNull { it.id == entry.selectionId }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        if (showManagerSheet) {
            PersonalListManagerSheet(
                store = personalListStore,
                onDismissRequest = { showManagerSheet = false },
                onListCreated = { created ->
                    scope.launch {
                        val targetIndex = tabs.indexOfFirst { it is MyListTab.Custom && it.list.id == created.id }
                        if (targetIndex >= 0) {
                            if (abs(targetIndex - pagerState.currentPage) > 1) {
                                pagerState.scrollToPage(targetIndex)
                            } else {
                                pagerState.animateScrollToPage(targetIndex)
                            }
                        }
                    }
                },
            )
        }

        if (showQuickCreateDialog) {
            PersonalListEditorDialog(
                existingNames = customLists.map { it.name },
                initialList = null,
                onDismissRequest = { showQuickCreateDialog = false },
                onConfirm = { name, colorKey, iconKey ->
                    showQuickCreateDialog = false
                    scope.launch {
                        val created = personalListStore.createList(
                            name = name,
                            colorKey = colorKey,
                            iconKey = iconKey,
                        )
                        val newIndex = customLists.size // 紧挨着现有自定义清单末尾插入
                        if (newIndex in 0 until tabs.size + 1) {
                            pagerState.animateScrollToPage(newIndex)
                        }
                    }
                },
            )
        }

        if (showMoveDialog && activeTab is MyListTab.Custom) {
            val targets = customLists.filter { it.id != activeTab.list.id }
            PersonalListMoveDialog(
                targetLists = targets,
                onDismissRequest = { showMoveDialog = false },
                onSelectList = { target ->
                    showMoveDialog = false
                    val moving = currentCustomItemsRaw.filter { it.id in selectedIds }
                    selectedIds = emptySet()
                    scope.launch {
                        personalListStore.moveItems(moving, target.id)
                    }
                },
            )
        }

        editingNoteItem?.let { item ->
            PersonalListNoteDialog(
                item = item,
                onDismissRequest = { editingNoteItem = null },
                onConfirm = { note ->
                    editingNoteItem = null
                    scope.launch { personalListStore.updateItemNote(item.id, note) }
                },
            )
        }

        pendingAddChaptersToLists?.let { pairs ->
            PersonalListBatchPickerSheet(
                store = personalListStore,
                title = stringResource(MR.strings.personal_list_item_count, pairs.size),
                onDismissRequest = { pendingAddChaptersToLists = null },
                onConfirm = { listIds, note ->
                    selectedIds = emptySet()
                    if (listIds.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        val drafts = listIds.flatMap { listId ->
                            pairs.map { (mangaId, chapterId) ->
                                PersonalListItemDraft(
                                    listId = listId,
                                    mangaId = mangaId,
                                    chapterId = chapterId,
                                    note = note,
                                    addedAt = now,
                                )
                            }
                        }
                        scope.launch {
                            personalListStore.addDrafts(drafts)
                        }
                    }
                },
            )
        }

        pendingClearTab?.let { tabToClear ->
            val (confirmTitle, confirmMessage) = when (tabToClear) {
                is MyListTab.Custom -> {
                    val count = personalItemsByListId[tabToClear.list.id].orEmpty().size
                    stringResource(MR.strings.personal_list_clear_confirm_title, tabToClear.list.name) to
                        stringResource(MR.strings.personal_list_clear_confirm_message, count, tabToClear.list.name)
                }
                MyListTab.GoodDoujins -> {
                    stringResource(MR.strings.good_doujin_clear_confirm_title) to
                        stringResource(MR.strings.good_doujin_clear_confirm_message, goodDoujins.size)
                }
                MyListTab.ReadReview -> {
                    stringResource(MR.strings.local_read_review_clear_confirm_title) to
                        stringResource(MR.strings.local_read_review_clear_confirm_message, readEntries.size)
                }
            }
            AlertDialog(
                onDismissRequest = { pendingClearTab = null },
                title = { Text(text = confirmTitle) },
                text = { Text(text = confirmMessage) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingClearTab = null
                            when (tabToClear) {
                                is MyListTab.Custom -> {
                                    val list = tabToClear.list
                                    val snapshot = personalItemsByListId[list.id].orEmpty().map { it.toDraft() }
                                    scope.launch {
                                        personalListStore.clearList(list.id)
                                        undoPill.show(
                                            context.stringResource(
                                                MR.strings.personal_list_undo_cleared,
                                                list.name,
                                            ),
                                        ) {
                                            personalListStore.addDrafts(snapshot)
                                        }
                                    }
                                }
                                MyListTab.GoodDoujins -> {
                                    val cleared = goodDoujins
                                    scope.launch {
                                        goodDoujinStore.clear()
                                        undoPill.show(
                                            context.stringResource(
                                                MR.strings.undo_good_doujins_cleared,
                                            ),
                                        ) {
                                            goodDoujinStore.setAll(cleared, true)
                                        }
                                    }
                                }
                                MyListTab.ReadReview -> {
                                    val targets = readEntries
                                    scope.launch {
                                        markReadEntriesUnread(
                                            context = context,
                                            entries = targets,
                                            chapterRepository = chapterRepository,
                                            setReadStatus = setReadStatus,
                                            undoPill = undoPill,
                                        )
                                    }
                                }
                            }
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingClearTab = null }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        pendingDeletionItems?.let { itemsToDelete ->
            val targets = itemsToDelete.mapNotNull { item ->
                val cid = item.chapterId ?: return@mapNotNull null
                LocalEntryDeletionService.ChapterTarget(
                    id = cid,
                    mangaId = item.mangaId,
                    mangaTitle = item.mangaTitle,
                    name = item.chapterName.orEmpty(),
                )
            }
            val affectedMangas = itemsToDelete.map { it.mangaTitle }.distinct()
            DeleteLocalChaptersDialog(
                title = stringResource(MR.strings.local_delete_list_chapters_title, targets.size),
                targets = targets,
                subtitle = stringResource(
                    MR.strings.local_delete_scope_list,
                    affectedMangas.size,
                    affectedMangas.joinToString("、").ifBlank { activeTabTitle },
                ),
                notices = listOf(stringResource(MR.strings.local_delete_unselected_safe)),
                onDismissRequest = { pendingDeletionItems = null },
                onConfirm = { folders ->
                    pendingDeletionItems = null
                    selectedIds = emptySet()
                    deletionService.startDeleteChapters(targets, folders)
                },
            )
        }

        expandedFolderPicker?.let { (folderEntry, scopeForFolder) ->
            AlertDialog(
                onDismissRequest = { expandedFolderPicker = null },
                title = {
                    Column {
                        Text(
                            text = folderEntry.primaryTitle,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${folderEntry.mangaTitle} · ${folderEntry.folderBadgeText.orEmpty()}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                text = {
                    LazyColumn {
                        items(folderEntry.collapsedChildren, key = { it.key }) { child ->
                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = child.primaryTitle,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = child.note.takeIf { it.isNotBlank() }?.let { note ->
                                    { Text(text = note, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier = Modifier.clickable {
                                    expandedFolderPicker = null
                                    val cid = child.chapterId
                                    if (cid != null) {
                                        openChapterReader(
                                            context = context,
                                            scope = scope,
                                            mangaId = child.mangaId,
                                            chapterId = cid,
                                            startFromBeginning = activeTab is MyListTab.ReadReview,
                                        )
                                    }
                                },
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            expandedFolderPicker = null
                            openManga(navigator, scope, context, folderEntry.mangaId, scopeForFolder)
                        },
                    ) {
                        Text(stringResource(MR.strings.local_folder_open_author_page))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { expandedFolderPicker = null }) {
                        Text(stringResource(MR.strings.action_close))
                    }
                },
            )
        }
    }
}

@Composable
private fun WorkbenchTabStrip(
    tabs: List<MyListTab>,
    selectedIndex: Int,
    countByTabKey: Map<String, Int>,
    onSelectTab: (Int) -> Unit,
    onQuickCreate: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, tab ->
                val selected = index == selectedIndex
                val count = countByTabKey[tab.tabKey] ?: 0
                val (label, icon, accent) = when (tab) {
                    is MyListTab.Custom -> Triple(
                        tab.list.name,
                        tab.list.icon.imageVector(),
                        tab.list.color.accentColor(),
                    )
                    MyListTab.GoodDoujins -> Triple(
                        stringResource(MR.strings.personal_list_good_doujin_tab),
                        Icons.Outlined.FavoriteBorder,
                        Color(0xFFE05D5D),
                    )
                    MyListTab.ReadReview -> Triple(
                        stringResource(MR.strings.personal_list_read_tab),
                        Icons.Outlined.Done,
                        MaterialTheme.colorScheme.primary,
                    )
                }
                WorkbenchTabChip(
                    label = label,
                    count = count,
                    icon = icon,
                    accent = accent,
                    selected = selected,
                    onClick = { onSelectTab(index) },
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            ),
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(MR.strings.personal_list_create),
                    onClick = onQuickCreate,
                ),
        ) {
            Box(
                modifier = Modifier.size(34.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = stringResource(MR.strings.personal_list_create),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun WorkbenchTabChip(
    label: String,
    count: Int,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (selected) 1.dp else 0.5.dp,
            color = if (selected) {
                accent.copy(
                    alpha = 0.65f,
                )
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            },
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (count > 0) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun buildEntriesForTab(
    tab: MyListTab,
    personalItemsByListId: Map<Long, List<PersonalListItem>>,
    goodDoujins: List<MangaMark>,
    goodDoujinMetaByChapterId: Map<Long, GoodDoujinChapterMeta>,
    readEntries: List<LocalReadEntry>,
    folderMetaByRel: Map<String, LocalFolder>,
    folderCoverUriByRel: Map<String, Uri?>,
    query: String,
    granularityFilter: WorkbenchGranularityFilter,
    sortMode: WorkbenchSortMode,
    localDisplayMode: Long,
    formatChapterCount: (Int) -> String,
): List<WorkbenchEntryUi> {
    fun folderMatchesQuery(folderRel: String?): Boolean {
        if (folderRel.isNullOrBlank()) return false
        val meta = folderMetaByRel[folderRel]
        val orig = meta?.originalTitle ?: folderRel.substringAfterLast('/')
        val trans = meta?.translatedTitle
        return orig.contains(query, ignoreCase = true) ||
            (trans != null && trans.contains(query, ignoreCase = true))
    }

    val raw = when (tab) {
        is MyListTab.Custom -> {
            val accent = tab.list.color.accentColor()
            personalItemsByListId[tab.list.id].orEmpty()
                .asSequence()
                .filter { item ->
                    when (granularityFilter) {
                        WorkbenchGranularityFilter.ALL -> true
                        WorkbenchGranularityFilter.WORKS -> item.isMangaLevel
                        WorkbenchGranularityFilter.CHAPTERS -> !item.isMangaLevel
                    }
                }
                .filter { item ->
                    val folderRel = if (item.isLocal && item.chapterUrl != null) {
                        LocalFolderStore.extractFolderRelPathFromChapterUrl(item.chapterUrl)
                    } else {
                        null
                    }
                    query.isEmpty() || myListEntryMatchesQuery(
                        query = query,
                        mangaTitle = item.mangaTitle,
                        chapterName = item.chapterName.orEmpty(),
                        translatedName = item.chapterTranslatedName,
                        note = item.note,
                    ) || folderMatchesQuery(folderRel)
                }
                .map { item ->
                    if (item.isMangaLevel) {
                        WorkbenchEntryUi(
                            key = "pl-m-${item.id}",
                            selectionId = item.id,
                            mangaId = item.mangaId,
                            mangaTitle = item.mangaTitle,
                            chapterId = null,
                            primaryTitle = item.mangaTitle,
                            secondaryTitle = null,
                            note = item.note,
                            timestamp = item.addedAt,
                            coverModel = MangaCover(
                                mangaId = item.mangaId,
                                sourceId = item.mangaSource,
                                isMangaFavorite = item.mangaFavorite,
                                url = item.mangaThumbnailUrl,
                                lastModified = item.mangaCoverLastModified,
                            ),
                            isWorkLevel = true,
                            isLocal = item.isLocal,
                            accentColor = accent,
                        )
                    } else {
                        val effectiveMode = if (item.isLocal) {
                            localDisplayMode
                        } else {
                            item.mangaChapterFlags and tachiyomi.domain.manga.model.Manga.CHAPTER_DISPLAY_MASK
                        }
                        val title = myListChapterTitle(
                            chapterName = item.chapterName.orEmpty(),
                            translatedName = item.chapterTranslatedName,
                            displayMode = effectiveMode,
                        )
                        val coverModel = if (item.isLocal && item.chapterId != null && item.chapterUrl != null) {
                            LocalChapterCover(
                                chapterId = item.chapterId,
                                chapterUrl = item.chapterUrl,
                                version = LocalChapterCover.versionOf(
                                    chapterVersion = item.chapterVersion ?: 0L,
                                    dateUpload = item.chapterDateUpload ?: 0L,
                                ),
                            )
                        } else {
                            MangaCover(
                                mangaId = item.mangaId,
                                sourceId = item.mangaSource,
                                isMangaFavorite = item.mangaFavorite,
                                url = item.mangaThumbnailUrl,
                                lastModified = item.mangaCoverLastModified,
                            )
                        }
                        WorkbenchEntryUi(
                            key = "pl-c-${item.id}",
                            selectionId = item.id,
                            mangaId = item.mangaId,
                            mangaTitle = item.mangaTitle,
                            chapterId = item.chapterId,
                            primaryTitle = title.primary,
                            secondaryTitle = title.secondary,
                            rawChapterName = item.chapterName,
                            chapterTranslatedName = item.chapterTranslatedName,
                            note = item.note,
                            timestamp = item.addedAt,
                            coverModel = coverModel,
                            isWorkLevel = false,
                            isLocal = item.isLocal,
                            accentColor = accent,
                            folderRelPath = if (item.isLocal && item.chapterUrl != null) {
                                LocalFolderStore.extractFolderRelPathFromChapterUrl(item.chapterUrl)
                            } else {
                                null
                            },
                        )
                    }
                }
                .toList()
        }

        MyListTab.GoodDoujins -> {
            goodDoujins
                .asSequence()
                .filter { mark ->
                    val meta = goodDoujinMetaByChapterId[mark.chapterId]
                    val folderRel = meta?.chapterUrl?.let(LocalFolderStore::extractFolderRelPathFromChapterUrl)
                    query.isEmpty() || myListEntryMatchesQuery(
                        query = query,
                        mangaTitle = mark.mangaTitle,
                        chapterName = mark.chapterName,
                        translatedName = meta?.translatedName,
                    ) || folderMatchesQuery(folderRel)
                }
                .map { mark ->
                    val meta = goodDoujinMetaByChapterId[mark.chapterId]
                    val title = myListChapterTitle(
                        chapterName = mark.chapterName,
                        translatedName = meta?.translatedName,
                        displayMode = localDisplayMode,
                    )
                    WorkbenchEntryUi(
                        key = "gd-${mark.chapterId}",
                        selectionId = mark.chapterId,
                        mangaId = mark.mangaId,
                        mangaTitle = mark.mangaTitle,
                        chapterId = mark.chapterId,
                        primaryTitle = title.primary,
                        secondaryTitle = title.secondary,
                        rawChapterName = mark.chapterName,
                        chapterTranslatedName = meta?.translatedName,
                        note = "",
                        timestamp = mark.markedAt,
                        coverModel = meta?.cover,
                        isWorkLevel = false,
                        isLocal = true,
                        folderRelPath = meta?.chapterUrl?.let(LocalFolderStore::extractFolderRelPathFromChapterUrl),
                    )
                }
                .toList()
        }

        MyListTab.ReadReview -> {
            readEntries
                .asSequence()
                .filter { item ->
                    val folderRel = LocalFolderStore.extractFolderRelPathFromChapterUrl(item.chapterUrl)
                    query.isEmpty() || myListEntryMatchesQuery(
                        query = query,
                        mangaTitle = item.mangaTitle,
                        chapterName = item.chapterName,
                        translatedName = item.chapterTranslatedName,
                    ) || folderMatchesQuery(folderRel)
                }
                .map { item ->
                    val title = myListChapterTitle(
                        chapterName = item.chapterName,
                        translatedName = item.chapterTranslatedName,
                        displayMode = localDisplayMode,
                    )
                    WorkbenchEntryUi(
                        key = "read-${item.chapterId}",
                        selectionId = item.chapterId,
                        mangaId = item.mangaId,
                        mangaTitle = item.mangaTitle,
                        chapterId = item.chapterId,
                        primaryTitle = title.primary,
                        secondaryTitle = title.secondary,
                        rawChapterName = item.chapterName,
                        chapterTranslatedName = item.chapterTranslatedName,
                        note = "",
                        timestamp = item.finishedAt,
                        coverModel = LocalChapterCover(
                            chapterId = item.chapterId,
                            chapterUrl = item.chapterUrl,
                            version = LocalChapterCover.versionOf(
                                chapterVersion = item.version,
                                dateUpload = item.dateUpload,
                            ),
                        ),
                        isWorkLevel = false,
                        isLocal = true,
                        folderRelPath = LocalFolderStore.extractFolderRelPathFromChapterUrl(item.chapterUrl),
                    )
                }
                .toList()
        }
    }

    val collapsed = collapseFolderHits(
        entries = raw,
        folderMetaByRel = folderMetaByRel,
        folderCoverUriByRel = folderCoverUriByRel,
        localDisplayMode = localDisplayMode,
        formatChapterCount = formatChapterCount,
    )

    return when (sortMode) {
        WorkbenchSortMode.RECENT -> collapsed.sortedByDescending { it.timestamp }
        WorkbenchSortMode.TITLE -> collapsed.sortedBy { it.primaryTitle.lowercase() }
        WorkbenchSortMode.BY_MANGA -> {
            val latestByManga = collapsed.groupBy { it.mangaId }.mapValues { (_, list) ->
                list.maxOf { it.timestamp }
            }
            collapsed.sortedWith(
                compareByDescending<WorkbenchEntryUi> { latestByManga[it.mangaId] ?: 0L }
                    .thenBy { !it.isWorkLevel }
                    .thenByDescending { it.timestamp },
            )
        }
    }
}

/**
 * 清单/珍藏/已读完列表同一三层作品文件夹命中 ≥2 话时折叠为 1 张带「命中 N 话」角标的卡片，
 * 点开弹出选话列表；单话命中则保持直出单话卡片。
 */
private fun collapseFolderHits(
    entries: List<WorkbenchEntryUi>,
    folderMetaByRel: Map<String, LocalFolder>,
    folderCoverUriByRel: Map<String, Uri?>,
    localDisplayMode: Long,
    formatChapterCount: (Int) -> String,
): List<WorkbenchEntryUi> {
    if (entries.size < 2) return entries
    val useTranslated = localDisplayMode == tachiyomi.domain.manga.model.Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY ||
        localDisplayMode == tachiyomi.domain.manga.model.Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL

    val hitsByFolder = LinkedHashMap<String, MutableList<WorkbenchEntryUi>>()
    for (entry in entries) {
        val rel = entry.folderRelPath
        if (!entry.isWorkLevel && !rel.isNullOrBlank()) {
            hitsByFolder.getOrPut(rel) { ArrayList() }.add(entry)
        }
    }
    val emittedFolders = HashSet<String>()
    val result = ArrayList<WorkbenchEntryUi>(entries.size)
    for (entry in entries) {
        val rel = entry.folderRelPath
        val group = if (!entry.isWorkLevel && !rel.isNullOrBlank()) hitsByFolder[rel] else null
        if (group == null || group.size < 2) {
            result.add(entry)
            continue
        }
        if (!emittedFolders.add(rel!!)) continue
        val meta = folderMetaByRel[rel]
        val origTitle = meta?.originalTitle?.takeIf { it.isNotBlank() } ?: rel.substringAfterLast('/')
        val transTitle = meta?.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        val displayTitle = if (useTranslated) transTitle ?: origTitle else origTitle
        val folderCoverUri = folderCoverUriByRel[rel]
        val orderedChildren = group.sortedBy { it.primaryTitle.lowercase() }
        result.add(
            WorkbenchEntryUi(
                key = "folder-group-${entry.mangaId}-$rel",
                selectionId = orderedChildren.first().selectionId,
                mangaId = entry.mangaId,
                mangaTitle = entry.mangaTitle,
                chapterId = orderedChildren.first().chapterId,
                primaryTitle = displayTitle,
                secondaryTitle = if (useTranslated && transTitle != null &&
                    transTitle != origTitle
                ) {
                    origTitle
                } else {
                    null
                },
                note = group.mapNotNull { it.note.takeIf(String::isNotBlank) }.firstOrNull().orEmpty(),
                timestamp = group.maxOf { it.timestamp },
                coverModel = folderCoverUri ?: orderedChildren.first().coverModel,
                isWorkLevel = false,
                isLocal = true,
                accentColor = entry.accentColor,
                folderRelPath = rel,
                folderBadgeText = formatChapterCount(group.size),
                collapsedChildren = orderedChildren,
            ),
        )
    }
    return result
}

@Composable
private fun rememberGoodDoujinMeta(marks: List<MangaMark>): Map<Long, GoodDoujinChapterMeta> {
    val repository = remember { Injekt.get<ChapterRepository>() }
    var metaByChapterId by remember { mutableStateOf(emptyMap<Long, GoodDoujinChapterMeta>()) }
    val mangaIds = remember(marks) { marks.map { it.mangaId }.distinct() }
    LaunchedEffect(mangaIds) {
        metaByChapterId = withIOContext {
            mangaIds
                .map { id -> async { runCatching { repository.getChapterByMangaId(id) }.getOrDefault(emptyList()) } }
                .awaitAll()
                .flatten()
                .associate { chapter ->
                    chapter.id to GoodDoujinChapterMeta(
                        cover = LocalChapterCover(
                            chapterId = chapter.id,
                            chapterUrl = chapter.url,
                            version = LocalChapterCover.versionOf(
                                chapterVersion = chapter.version,
                                dateUpload = chapter.dateUpload,
                            ),
                        ),
                        translatedName = chapter.translatedName,
                        chapterUrl = chapter.url,
                    )
                }
        }
    }
    return metaByChapterId
}

private fun buildExportText(
    context: Context,
    listTitle: String,
    entries: List<WorkbenchEntryUi>,
): String {
    val flatEntries = entries.flatMap { entry ->
        entry.collapsedChildren.ifEmpty { listOf(entry) }
    }
    if (flatEntries.isEmpty()) return ""
    val workBadge = context.stringResource(MR.strings.personal_list_work_badge)
    val groups = flatEntries.groupBy { it.mangaId }.values.map { list ->
        MyListShareGroup(
            mangaTitle = list.first().mangaTitle,
            entries = list.map { entry ->
                val base = if (entry.isWorkLevel) {
                    "[$workBadge] ${entry.primaryTitle}"
                } else {
                    val original = entry.rawChapterName?.takeIf { it.isNotBlank() } ?: entry.primaryTitle
                    ListExporter.formatBilingualChapterTitle(original, entry.chapterTranslatedName)
                }
                val withNote = if (entry.note.isNotBlank()) "$base — ${entry.note}" else base
                val timeText = ListExporter.formatExportTimestamp(entry.timestamp)
                if (timeText.isNotEmpty()) "$withNote  ($timeText)" else withNote
            },
        )
    }
    return buildMyListShareText(
        header = context.stringResource(MR.strings.my_lists_share_header, listTitle, flatEntries.size),
        groups = groups,
    )
}

private suspend fun markReadEntriesUnread(
    context: Context,
    entries: List<LocalReadEntry>,
    chapterRepository: ChapterRepository,
    setReadStatus: SetReadStatus,
    undoPill: UndoPillService,
) {
    if (entries.isEmpty()) return
    val idsByManga = entries.groupBy({ it.mangaId }, { it.chapterId })
    val selected = withIOContext {
        idsByManga.flatMap { (mangaId, ids) ->
            val idSet = ids.toHashSet()
            chapterRepository.getChapterByMangaId(mangaId).filter { it.id in idSet }
        }
    }
    val snapshot = setReadStatus.captureReadStates(selected, read = false)
    val result = setReadStatus.await(read = false, chapters = selected.toTypedArray())
    if (result is SetReadStatus.Result.Success && snapshot.isNotEmpty()) {
        undoPill.show(context.stringResource(MR.strings.undo_local_read_marked_unread, snapshot.size)) {
            setReadStatus.restoreReadStates(snapshot)
        }
    }
}

private fun openManga(
    navigator: Navigator,
    scope: CoroutineScope,
    context: Context,
    mangaId: Long,
    chapterScope: ChapterScope,
) {
    scope.launch {
        val repository = Injekt.get<MangaRepository>()
        val exists = runCatching { withIOContext { repository.getMangaById(mangaId) } }.isSuccess
        if (exists) {
            navigator.push(MangaScreen(mangaId, chapterScope = chapterScope))
        } else {
            context.toast(MR.strings.marks_list_manga_missing)
        }
    }
}

private fun openChapterReader(
    context: Context,
    scope: CoroutineScope,
    mangaId: Long,
    chapterId: Long,
    startFromBeginning: Boolean = false,
) {
    scope.launch {
        val mangaRepository = Injekt.get<MangaRepository>()
        val chapterRepository = Injekt.get<ChapterRepository>()
        val mangaExists = runCatching { withIOContext { mangaRepository.getMangaById(mangaId) } }.isSuccess
        val chapter = runCatching { withIOContext { chapterRepository.getChapterById(chapterId) } }.getOrNull()
        when {
            !mangaExists -> context.toast(MR.strings.marks_list_manga_missing)
            chapter == null || chapter.mangaId != mangaId -> context.toast(MR.strings.chapter_not_found)
            startFromBeginning -> context.startActivity(
                ReaderActivity.newIntent(
                    context = context,
                    mangaId = mangaId,
                    chapterId = chapterId,
                    pageIndex = 0,
                ),
            )
            else -> context.startActivity(ReaderActivity.newIntent(context, mangaId, chapterId))
        }
    }
}

@Suppress("UNUSED_PARAMETER")
private fun mapReadLocalEntry(
    chapterId: Long,
    mangaId: Long,
    mangaTitle: String,
    chapterUrl: String,
    chapterName: String,
    chapterTranslatedName: String?,
    totalPages: Long,
    lastPageRead: Long,
    dateUpload: Long,
    lastModifiedAt: Long,
    version: Long,
    markedReadAt: Long,
) = LocalReadEntry(
    chapterId = chapterId,
    mangaId = mangaId,
    mangaTitle = mangaTitle,
    chapterUrl = chapterUrl,
    chapterName = chapterName,
    chapterTranslatedName = chapterTranslatedName,
    dateUpload = dateUpload,
    version = version,
    finishedAt = markedReadAt,
)
