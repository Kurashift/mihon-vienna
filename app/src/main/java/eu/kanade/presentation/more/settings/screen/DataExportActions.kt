package eu.kanade.presentation.more.settings.screen

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.LocalLibraryChapterTitleTranslationsHost
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.mylists.accentColor
import eu.kanade.presentation.mylists.imageVector
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.export.ExportListTarget
import eu.kanade.tachiyomi.data.export.ExportOverview
import eu.kanade.tachiyomi.data.export.ListExportFormat
import eu.kanade.tachiyomi.data.export.ListExporter
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.PersonalListColor
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal object DataExportActions {

    @Composable
    fun chapterTitles(): Preference.PreferenceItem.TextPreference {
        var showDialog by remember { mutableStateOf(false) }
        LocalLibraryChapterTitleTranslationsHost(
            visible = showDialog,
            onDismissRequest = { showDialog = false },
        )

        return Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.chapter_title_translations_short),
            onClick = { showDialog = true },
        )
    }

    @Composable
    fun exportLists(): Preference.PreferenceItem.TextPreference {
        var showSheet by remember { mutableStateOf(false) }
        var pendingRequest by remember { mutableStateOf<PendingExportRequest?>(null) }

        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val database = remember { Injekt.get<Database>() }
        val chapterRepository = remember { Injekt.get<ChapterRepository>() }
        val personalListStore = remember { Injekt.get<PersonalListStore>() }
        val goodDoujinStore = remember { Injekt.get<GoodDoujinStore>() }

        fun runExport(uri: android.net.Uri?, expectedFormat: ListExportFormat) {
            val request = pendingRequest
            pendingRequest = null
            if (uri == null || request == null || request.format != expectedFormat) return
            scope.launch {
                runCatching {
                    ListExporter.exportToUri(
                        context = context,
                        uri = uri,
                        targets = request.targets,
                        format = request.format,
                        database = database,
                        chapterRepository = chapterRepository,
                        personalListStore = personalListStore,
                        goodDoujinStore = goodDoujinStore,
                    )
                }
                    .onSuccess {
                        launch(Dispatchers.Main) {
                            context.toast(MR.strings.library_exported)
                        }
                    }
                    .onFailure { error ->
                        logcat(LogPriority.ERROR, error)
                        launch(Dispatchers.Main) {
                            context.toast(MR.strings.my_lists_export_failed)
                        }
                    }
            }
        }

        val txtSaveLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument(ListExportFormat.TXT.mimeType),
        ) { uri -> runExport(uri, ListExportFormat.TXT) }

        val csvSaveLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument(ListExportFormat.CSV.mimeType),
        ) { uri -> runExport(uri, ListExportFormat.CSV) }

        if (showSheet) {
            ExportListsBottomSheet(
                database = database,
                chapterRepository = chapterRepository,
                personalListStore = personalListStore,
                goodDoujinStore = goodDoujinStore,
                onConfirm = { targets, format ->
                    showSheet = false
                    pendingRequest = PendingExportRequest(targets, format)
                    val filename = ListExporter.suggestedFilename(targets, format)
                    when (format) {
                        ListExportFormat.TXT -> txtSaveLauncher.launch(filename)
                        ListExportFormat.CSV -> csvSaveLauncher.launch(filename)
                    }
                },
                onDismissRequest = { showSheet = false },
            )
        }

        return Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.action_export_list),
            onClick = { showSheet = true },
        )
    }
}

private data class PendingExportRequest(
    val targets: List<ExportListTarget>,
    val format: ListExportFormat,
)

private data class ExportOptionRowUi(
    val target: ExportListTarget,
    val title: String,
    val countText: String,
    val icon: ImageVector,
    val accent: Color,
)

@Composable
private fun ExportListsBottomSheet(
    database: Database,
    chapterRepository: ChapterRepository,
    personalListStore: PersonalListStore,
    goodDoujinStore: GoodDoujinStore,
    onConfirm: (List<ExportListTarget>, ListExportFormat) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var overview by remember { mutableStateOf<ExportOverview?>(null) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var initializedSelection by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(ListExportFormat.TXT) }

    LaunchedEffect(Unit) {
        val loaded = runCatching {
            ListExporter.loadOverview(
                database = database,
                chapterRepository = chapterRepository,
                personalListStore = personalListStore,
                goodDoujinStore = goodDoujinStore,
            )
        }.getOrNull()
        overview = loaded
        if (loaded != null && !initializedSelection) {
            val defaultTarget: ExportListTarget? = when {
                loaded.localVaultWorkCount > 0 -> ExportListTarget.LocalVault
                loaded.libraryShelfWorkCount > 0 -> ExportListTarget.LibraryShelf
                loaded.customLists.any { it.count > 0 } -> {
                    val first = loaded.customLists.first { it.count > 0 }.list
                    ExportListTarget.CustomPersonalList(first.id, first.name)
                }
                loaded.goodDoujinCount > 0 -> ExportListTarget.GoodDoujins
                loaded.readReviewCount > 0 -> ExportListTarget.ReadReview
                else -> null
            }
            selectedKeys = defaultTarget?.let { setOf(it.key) }.orEmpty()
            initializedSelection = true
        }
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary

    val collectionRows = buildCollectionRows(
        overview = overview,
        primaryColor = primaryColor,
        secondaryColor = secondaryColor,
    )
    val personalRows = buildPersonalRows(overview = overview)
    val allRows = collectionRows + personalRows
    val allSelected = allRows.isNotEmpty() && selectedKeys.size == allRows.size

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(MR.strings.action_export_list),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (allRows.size >= 2) {
                    TextButton(
                        onClick = {
                            selectedKeys = if (allSelected) {
                                emptySet()
                            } else {
                                allRows.mapTo(linkedSetOf()) { it.target.key }
                            }
                        },
                    ) {
                        Text(
                            text = stringResource(
                                if (allSelected) {
                                    MR.strings.export_lists_deselect_all
                                } else {
                                    MR.strings.action_select_all
                                },
                            ),
                        )
                    }
                }
            }

            when {
                overview == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                }

                allRows.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(MR.strings.export_lists_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (collectionRows.isNotEmpty()) {
                            item(key = "header-collections") {
                                ExportGroupLabel(
                                    text = stringResource(MR.strings.export_lists_section_collections),
                                    topPadding = false,
                                )
                            }
                            items(collectionRows, key = { it.target.key }) { row ->
                                ExportOptionRow(
                                    row = row,
                                    checked = row.target.key in selectedKeys,
                                    onToggle = {
                                        selectedKeys = selectedKeys.toMutableSet().apply {
                                            if (!add(row.target.key)) remove(row.target.key)
                                        }
                                    },
                                )
                            }
                        }

                        if (personalRows.isNotEmpty()) {
                            item(key = "header-personal") {
                                ExportGroupLabel(
                                    text = stringResource(MR.strings.my_lists_title),
                                    topPadding = collectionRows.isNotEmpty(),
                                )
                            }
                            items(personalRows, key = { it.target.key }) { row ->
                                ExportOptionRow(
                                    row = row,
                                    checked = row.target.key in selectedKeys,
                                    onToggle = {
                                        selectedKeys = selectedKeys.toMutableSet().apply {
                                            if (!add(row.target.key)) remove(row.target.key)
                                        }
                                    },
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SingleChoiceSegmentedButtonRow {
                            SegmentedButton(
                                selected = format == ListExportFormat.TXT,
                                onClick = { format = ListExportFormat.TXT },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                                icon = {},
                            ) {
                                Text(text = "TXT")
                            }
                            SegmentedButton(
                                selected = format == ListExportFormat.CSV,
                                onClick = { format = ListExportFormat.CSV },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                                icon = {},
                            ) {
                                Text(text = "CSV")
                            }
                        }

                        val orderedTargets = allRows
                            .filter { it.target.key in selectedKeys }
                            .map { it.target }

                        Button(
                            enabled = orderedTargets.isNotEmpty(),
                            onClick = { onConfirm(orderedTargets, format) },
                        ) {
                            Text(
                                text = if (orderedTargets.size > 1) {
                                    stringResource(MR.strings.export_lists_button_count, orderedTargets.size)
                                } else {
                                    stringResource(MR.strings.export)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun buildCollectionRows(
    overview: ExportOverview?,
    primaryColor: Color,
    secondaryColor: Color,
): List<ExportOptionRowUi> {
    if (overview == null) return emptyList()
    return buildList {
        if (overview.localVaultWorkCount > 0) {
            add(
                ExportOptionRowUi(
                    target = ExportListTarget.LocalVault,
                    title = stringResource(MR.strings.label_local_library),
                    countText = if (overview.localVaultChapterCount > 0) {
                        stringResource(
                            MR.strings.export_collection_work_chapter_count,
                            overview.localVaultWorkCount,
                            overview.localVaultChapterCount,
                        )
                    } else {
                        stringResource(MR.strings.export_collection_work_count, overview.localVaultWorkCount)
                    },
                    icon = Icons.Outlined.Folder,
                    accent = primaryColor,
                ),
            )
        }
        if (overview.libraryShelfWorkCount > 0) {
            add(
                ExportOptionRowUi(
                    target = ExportListTarget.LibraryShelf,
                    title = stringResource(MR.strings.label_library),
                    countText = if (overview.libraryShelfChapterCount > 0) {
                        stringResource(
                            MR.strings.export_collection_work_chapter_count,
                            overview.libraryShelfWorkCount,
                            overview.libraryShelfChapterCount,
                        )
                    } else {
                        stringResource(MR.strings.export_collection_work_count, overview.libraryShelfWorkCount)
                    },
                    icon = ImageVector.vectorResource(R.drawable.ic_collections_bookmark_24dp),
                    accent = secondaryColor,
                ),
            )
        }
    }
}

@Composable
private fun buildPersonalRows(overview: ExportOverview?): List<ExportOptionRowUi> {
    if (overview == null) return emptyList()
    return buildList {
        overview.customLists.forEach { summary ->
            if (summary.count > 0) {
                add(
                    ExportOptionRowUi(
                        target = ExportListTarget.CustomPersonalList(summary.list.id, summary.list.name),
                        title = summary.list.name,
                        countText = stringResource(MR.strings.personal_list_item_count, summary.count),
                        icon = summary.list.icon.imageVector(),
                        accent = summary.list.color.accentColor(),
                    ),
                )
            }
        }
        if (overview.goodDoujinCount > 0) {
            add(
                ExportOptionRowUi(
                    target = ExportListTarget.GoodDoujins,
                    title = stringResource(MR.strings.personal_list_good_doujin_tab),
                    countText = stringResource(MR.strings.personal_list_item_count, overview.goodDoujinCount),
                    icon = Icons.Outlined.FavoriteBorder,
                    accent = PersonalListColor.ROSE.accentColor(),
                ),
            )
        }
        if (overview.readReviewCount > 0) {
            add(
                ExportOptionRowUi(
                    target = ExportListTarget.ReadReview,
                    title = stringResource(MR.strings.personal_list_read_tab),
                    countText = stringResource(MR.strings.personal_list_item_count, overview.readReviewCount),
                    icon = Icons.Outlined.DoneAll,
                    accent = PersonalListColor.GREEN.accentColor(),
                ),
            )
        }
    }
}

@Composable
private fun ExportGroupLabel(
    text: String,
    topPadding: Boolean,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(
            start = 6.dp,
            top = if (topPadding) 10.dp else 0.dp,
            bottom = 4.dp,
        ),
    )
}

@Composable
private fun ExportOptionRow(
    row: ExportOptionRowUi,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(row.accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = row.icon,
                contentDescription = null,
                tint = row.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = row.countText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
        )
    }
}
