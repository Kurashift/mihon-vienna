package eu.kanade.presentation.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.history.components.HistoryBottomActionMenu
import eu.kanade.presentation.history.components.HistoryItem
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.presentation.util.ReturnAnchorTracker
import eu.kanade.presentation.util.ensureReturnItemVisible
import eu.kanade.presentation.util.returnAnchorPulse
import eu.kanade.tachiyomi.data.search.SearchHistoryScope
import eu.kanade.tachiyomi.ui.history.HistoryViewModel
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.AutoDismissSnackbarHost
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
fun HistoryScreen(
    state: HistoryViewModel.State,
    snackbarHostState: SnackbarHostState,
    onSearchQueryChange: (String?) -> Unit,
    onClickCover: (mangaId: Long) -> Unit,
    onClickResume: (chapterId: Long) -> Unit,
    onClickDeleteSwipe: (historyId: Long) -> Unit,
    onToggleSelection: (historyId: Long, selected: Boolean) -> Unit,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onDeleteSelection: () -> Unit,
    onAddToLibrary: () -> Unit,
    onClearHistory: () -> Unit,
    onDialogChange: (HistoryViewModel.Dialog?) -> Unit,
) {
    BackHandler(enabled = state.selection.isNotEmpty(), onBack = onClearSelection)
    Scaffold(
        topBar = { scrollBehavior ->
            SearchToolbar(
                titleContent = { AppBarTitle(stringResource(MR.strings.history)) },
                searchQuery = state.searchQuery,
                onChangeSearchQuery = onSearchQueryChange,
                historyKey = SearchHistoryScope.READING_HISTORY,
                actions = {
                    AppBarActions(
                        listOf(
                            AppBar.Action(
                                title = stringResource(MR.strings.pref_clear_history),
                                icon = Icons.Outlined.DeleteSweep,
                                onClick = onClearHistory,
                            ),
                        ),
                    )
                },
                actionModeCounter = state.selection.size,
                onCancelActionMode = onClearSelection,
                actionModeActions = {
                    AppBarActions(
                        listOf(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_select_all),
                                icon = Icons.Outlined.SelectAll,
                                onClick = onSelectAll,
                            ),
                            AppBar.Action(
                                title = stringResource(MR.strings.action_select_inverse),
                                icon = Icons.Outlined.FlipToBack,
                                onClick = onInvertSelection,
                            ),
                        ),
                    )
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            HistoryBottomActionMenu(
                visible = state.selection.isNotEmpty(),
                onAddToLibraryClicked = onAddToLibrary,
                onDeleteClicked = onDeleteSelection,
            )
        },
        snackbarHost = { AutoDismissSnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        state.list.let {
            if (it == null) {
                LoadingScreen(Modifier.padding(contentPadding))
            } else if (it.isEmpty()) {
                val msg = when {
                    !state.searchQuery.isNullOrEmpty() -> MR.strings.no_results_found
                    state.incognitoMode -> MR.strings.history_incognito_note
                    else -> MR.strings.information_no_recent_manga
                }
                EmptyScreen(
                    stringRes = msg,
                    modifier = Modifier.padding(contentPadding),
                )
            } else {
                HistoryScreenContent(
                    history = it,
                    selection = state.selection,
                    incognitoMode = state.incognitoMode,
                    contentPadding = contentPadding,
                    onClickCover = { history -> onClickCover(history.mangaId) },
                    onClickResume = { history -> onClickResume(history.chapterId) },
                    onClickDeleteSwipe = onClickDeleteSwipe,
                    onToggleSelection = onToggleSelection,
                )
            }
        }
    }
}

@Composable
private fun HistoryScreenContent(
    history: List<HistoryUiModel>,
    selection: Set<Long>,
    incognitoMode: Boolean,
    contentPadding: PaddingValues,
    onClickCover: (HistoryWithRelations) -> Unit,
    onClickResume: (HistoryWithRelations) -> Unit,
    onClickDeleteSwipe: (historyId: Long) -> Unit,
    onToggleSelection: (historyId: Long, selected: Boolean) -> Unit,
) {
    val listState = rememberLazyListState()
    val returnAnchorEvent by ReturnAnchorTracker.latestEvent.collectAsState()
    var returnPulseHistoryId by remember { mutableStateOf<Long?>(null) }
    var returnPulseToken by remember { mutableLongStateOf(0L) }

    LaunchedEffect(returnAnchorEvent?.token, history.size) {
        val event = returnAnchorEvent ?: return@LaunchedEffect
        if (!ReturnAnchorTracker.isFreshUnconsumed(event)) return@LaunchedEffect
        val chapterHitIndex = if (event.chapterId != null) {
            history.indexOfFirst { it is HistoryUiModel.Item && it.item.chapterId == event.chapterId }
        } else {
            -1
        }
        val matchedIndex = if (chapterHitIndex >= 0) {
            chapterHitIndex
        } else {
            history.indexOfFirst { it is HistoryUiModel.Item && it.item.mangaId == event.mangaId }
        }
        if (matchedIndex < 0) return@LaunchedEffect
        val matchedItem = (history[matchedIndex] as? HistoryUiModel.Item)?.item ?: return@LaunchedEffect
        ReturnAnchorTracker.consume(event.token)
        val leadingOffset = if (incognitoMode) 1 else 0
        listState.ensureReturnItemVisible(matchedIndex + leadingOffset)
        returnPulseHistoryId = matchedItem.id
        returnPulseToken = event.token
        delay(1120L)
        if (returnPulseToken == event.token) {
            returnPulseHistoryId = null
        }
    }

    FastScrollLazyColumn(
        state = listState,
        contentPadding = contentPadding,
    ) {
        if (incognitoMode) {
            item(key = "history-incognito-note", contentType = "incognito-note") {
                HistoryIncognitoNote()
            }
        }
        items(
            items = history,
            key = {
                when (it) {
                    is HistoryUiModel.Header -> "history-header-${it.date}"
                    is HistoryUiModel.Item -> "history-item-${it.item.chapterId}"
                }
            },
            contentType = {
                when (it) {
                    is HistoryUiModel.Header -> "header"
                    is HistoryUiModel.Item -> "item"
                }
            },
        ) { item ->
            when (item) {
                is HistoryUiModel.Header -> {
                    ListGroupHeader(
                        text = relativeDateText(item.date),
                    )
                }
                is HistoryUiModel.Item -> {
                    val value = item.item
                    Box(
                        modifier = Modifier.returnAnchorPulse(
                            active = value.id == returnPulseHistoryId,
                            token = returnPulseToken,
                            cornerRadius = 6.dp,
                        ),
                    ) {
                        HistoryItem(
                            history = value,
                            selected = value.id in selection,
                            selectionMode = selection.isNotEmpty(),
                            onClickCover = { onClickCover(value) },
                            onClickResume = { onClickResume(value) },
                            onClickDeleteSwipe = { onClickDeleteSwipe(value.id) },
                            onClickToggleSelection = { onToggleSelection(value.id, value.id !in selection) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryIncognitoNote() {
    Text(
        text = stringResource(MR.strings.history_incognito_note),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

sealed interface HistoryUiModel {
    data class Header(val date: LocalDate) : HistoryUiModel
    data class Item(val item: HistoryWithRelations) : HistoryUiModel
}

@PreviewLightDark
@Composable
internal fun HistoryScreenPreviews(
    @PreviewParameter(HistoryviewModelStateProvider::class)
    historyState: HistoryViewModel.State,
) {
    TachiyomiPreviewTheme {
        HistoryScreen(
            state = historyState,
            snackbarHostState = SnackbarHostState(),
            onSearchQueryChange = {},
            onClickCover = {},
            onClickResume = { run {} },
            onClickDeleteSwipe = {},
            onToggleSelection = { _, _ -> },
            onClearSelection = {},
            onSelectAll = {},
            onInvertSelection = {},
            onDeleteSelection = {},
            onAddToLibrary = {},
            onClearHistory = {},
            onDialogChange = {},
        )
    }
}
