package eu.kanade.presentation.browse.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.RadioMenuItem
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.SelectionToolbar
import eu.kanade.tachiyomi.data.search.SearchHistoryScope
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.mienna.isMienna
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.LocalSource

enum class LocalSyncMenuState {
    OFF,
    ACTIVE,
    SYNCING,
}

@Composable
fun BrowseSourceToolbar(
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    source: Source?,
    title: String? = null,
    titleContentOverride: (@Composable () -> Unit)? = null,
    displayMode: LibraryDisplayMode,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    navigateUp: (() -> Unit)?,
    onWebViewClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onOpenAudio: () -> Unit,
    onOpenSources: (() -> Unit)? = null,
    onRefreshChapters: (() -> Unit)? = null,
    onImportLocalChapters: (() -> Unit)? = null,
    localMaintenanceActionsEnabled: Boolean = true,
    onChapterTitleTranslations: (() -> Unit)? = null,
    localSyncMenuState: LocalSyncMenuState = LocalSyncMenuState.OFF,
    onOpenMultiDeviceSync: (() -> Unit)? = null,
    hideListingActions: Boolean = false,
    onClearHistoryClick: () -> Unit,
    onSearch: (String) -> Unit,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    selectedCount: Int = 0,
    onUnselectAll: () -> Unit = {},
    onSelectAll: () -> Unit = {},
    onInvertSelection: () -> Unit = {},
) {
    if (selectedCount > 0) {
        SelectionToolbar(
            selectedCount = selectedCount,
            onClickUnselectAll = onUnselectAll,
            onClickSelectAll = onSelectAll,
            onClickInvertSelection = onInvertSelection,
        )
        return
    }

    // Avoid capturing unstable source in actions lambda
    val toolbarTitle = title ?: source?.name
    val isLocalSource = source is LocalSource
    val isMiennaSource = source?.isMienna() == true
    val isConfigurableSource = source is ConfigurableSource

    SearchToolbar(
        navigateUp = navigateUp,
        titleContent = {
            if (titleContentOverride != null) {
                titleContentOverride()
            } else {
                AppBarTitle(toolbarTitle)
            }
        },
        searchQuery = if (hideListingActions) null else searchQuery,
        onChangeSearchQuery = onSearchQueryChange,
        searchEnabled = !hideListingActions,
        historyKey = source?.let { SearchHistoryScope.source(it.id) },
        onSearch = onSearch,
        onClickCloseSearch = navigateUp ?: { onSearchQueryChange(null) },
        actions = {
            AppBarActions(
                actions = buildList {
                    if (onOpenSources != null) {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.browse),
                                icon = Icons.Outlined.Explore,
                                onClick = onOpenSources,
                            ),
                        )
                    }
                    if (hideListingActions) {
                        if (onOpenMultiDeviceSync != null) {
                            add(
                                AppBar.Action(
                                    title = stringResource(MR.strings.pref_category_mienna_pc),
                                    icon = Icons.Outlined.Sync,
                                    onClick = onOpenMultiDeviceSync,
                                ),
                            )
                        }
                        return@buildList
                    }
                    if (isLocalSource || isMiennaSource) {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.audio_title),
                                icon = Icons.Outlined.Headphones,
                                onClick = onOpenAudio,
                            ),
                        )
                    }
                    add(
                        AppBar.MenuAction(
                            title = stringResource(MR.strings.action_display_mode),
                            icon = if (displayMode == LibraryDisplayMode.List) {
                                Icons.AutoMirrored.Filled.ViewList
                            } else {
                                Icons.Filled.ViewModule
                            },
                            content = { dismiss ->
                                RadioMenuItem(
                                    text = { Text(text = stringResource(MR.strings.action_display_grid)) },
                                    isChecked = displayMode == LibraryDisplayMode.CompactGrid,
                                ) {
                                    dismiss()
                                    onDisplayModeChange(LibraryDisplayMode.CompactGrid)
                                }
                                RadioMenuItem(
                                    text = {
                                        Text(text = stringResource(MR.strings.action_display_comfortable_grid))
                                    },
                                    isChecked = displayMode == LibraryDisplayMode.ComfortableGrid,
                                ) {
                                    dismiss()
                                    onDisplayModeChange(LibraryDisplayMode.ComfortableGrid)
                                }
                                RadioMenuItem(
                                    text = { Text(text = stringResource(MR.strings.action_display_list)) },
                                    isChecked = displayMode == LibraryDisplayMode.List,
                                ) {
                                    dismiss()
                                    onDisplayModeChange(LibraryDisplayMode.List)
                                }
                            },
                        ),
                    )
                    add(
                        AppBar.MenuAction(
                            title = stringResource(MR.strings.label_more),
                            icon = Icons.Outlined.MoreVert,
                            content = { dismiss ->
                                if (isLocalSource || isMiennaSource) {
                                    if (isLocalSource) {
                                        onRefreshChapters?.let { refreshAction ->
                                            DropdownMenuItem(
                                                text = { Text(stringResource(MR.strings.action_refresh_all_chapters)) },
                                                enabled = localMaintenanceActionsEnabled,
                                                onClick = {
                                                    dismiss()
                                                    refreshAction()
                                                },
                                            )
                                        }
                                    }
                                    if (onOpenMultiDeviceSync != null) {
                                        val syncLabel = if (localSyncMenuState == LocalSyncMenuState.SYNCING) {
                                            stringResource(MR.strings.mienna_syncing_short)
                                        } else {
                                            stringResource(MR.strings.pref_category_mienna_pc)
                                        }
                                        DropdownMenuItem(
                                            text = { Text(syncLabel) },
                                            trailingIcon = {
                                                SyncMenuStatusIndicator(state = localSyncMenuState)
                                            },
                                            onClick = {
                                                dismiss()
                                                onOpenMultiDeviceSync()
                                            },
                                        )
                                    }
                                }
                                val actions = buildList {
                                    if (isLocalSource) {
                                        onImportLocalChapters?.let {
                                            add(
                                                Triple(
                                                    stringResource(MR.strings.action_import_local_chapters_short),
                                                    localMaintenanceActionsEnabled,
                                                    it,
                                                ),
                                            )
                                        }
                                        onChapterTitleTranslations?.let {
                                            add(
                                                Triple(
                                                    stringResource(MR.strings.chapter_title_translations_short),
                                                    true,
                                                    it,
                                                ),
                                            )
                                        }
                                    } else if (!isMiennaSource) {
                                        add(
                                            Triple(
                                                stringResource(MR.strings.action_open_in_web_view),
                                                true,
                                                onWebViewClick,
                                            ),
                                        )
                                    }
                                    add(
                                        Triple(
                                            stringResource(
                                                if (isLocalSource) {
                                                    MR.strings.action_clear_current_list_history
                                                } else {
                                                    MR.strings.action_clear_reading_history
                                                },
                                            ),
                                            true,
                                            onClearHistoryClick,
                                        ),
                                    )
                                    if (isConfigurableSource) {
                                        add(Triple(stringResource(MR.strings.action_settings), true, onSettingsClick))
                                    }
                                }
                                actions.forEach { (label, enabled, action) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        enabled = enabled,
                                        onClick = {
                                            dismiss()
                                            action()
                                        },
                                    )
                                }
                            },
                        ),
                    )
                },
            )
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun SyncMenuStatusIndicator(state: LocalSyncMenuState) {
    when (state) {
        LocalSyncMenuState.OFF -> {
            Box(
                modifier = Modifier.size(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
        LocalSyncMenuState.SYNCING -> {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 1.8.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        LocalSyncMenuState.ACTIVE -> {
            val transition = rememberInfiniteTransition(label = "menu-sync-pulse")
            val scale by transition.animateFloat(
                initialValue = 1f,
                targetValue = 2.1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "menu-pulse-scale",
            )
            val alpha by transition.animateFloat(
                initialValue = 0.55f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "menu-pulse-alpha",
            )
            val dotColor = MaterialTheme.colorScheme.tertiary
            Box(
                modifier = Modifier.size(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .scale(scale)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = alpha)),
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        }
    }
}
