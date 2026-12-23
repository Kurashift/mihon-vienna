package eu.kanade.presentation.mylists

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListColor
import eu.kanade.tachiyomi.data.manga.PersonalListIcon
import eu.kanade.tachiyomi.data.manga.PersonalListItem
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

fun PersonalListColor.accentColor(): Color = when (this) {
    PersonalListColor.AMBER -> Color(0xFFE09F3E)
    PersonalListColor.CORAL -> Color(0xFFE05D5D)
    PersonalListColor.TEAL -> Color(0xFF2AA198)
    PersonalListColor.BLUE -> Color(0xFF4A90E2)
    PersonalListColor.PURPLE -> Color(0xFF9B6BCC)
    PersonalListColor.GREEN -> Color(0xFF4CAF50)
    PersonalListColor.ROSE -> Color(0xFFD85B8E)
    PersonalListColor.SLATE -> Color(0xFF78909C)
}

fun PersonalListIcon.imageVector(): ImageVector = when (this) {
    PersonalListIcon.FLAG -> Icons.Outlined.Flag
    PersonalListIcon.BLOCK -> Icons.Outlined.Block
    PersonalListIcon.PERSON -> Icons.Outlined.PersonOutline
    PersonalListIcon.BOOKMARK -> Icons.Outlined.BookmarkBorder
    PersonalListIcon.STAR -> Icons.Outlined.StarOutline
    PersonalListIcon.FOLDER -> Icons.Outlined.Folder
    PersonalListIcon.SCHEDULE -> Icons.Outlined.Schedule
    PersonalListIcon.LABEL -> Icons.AutoMirrored.Outlined.Label
}

enum class PickerGranularity {
    CHAPTER,
    MANGA,
}

/**
 * 拦截弹窗内列表触顶/触底后的垂直余量滚动与惯性，避免冒泡给外层 [ModalBottomSheet]：
 * 键盘弹出后面板贴顶，余量冒泡会带动 sheet offset 并触发 Material 3 的动态
 * SheetWindowInsets 重算，导致带 `weight(1f, fill = false)` 的列表高度每帧来回抖动。
 * 顶部拖拽把手与标题区不在列表内，仍保留正常的下拉关闭手势。
 */
private val ConsumeSheetListVerticalScrollLeak = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = Offset(x = 0f, y = available.y)

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity = Velocity(x = 0f, y = available.y)
}

/**
 * 全 App 统一的底部「加入清单」选择面板。
 *
 * - 当同时提供 [mangaId] 和 [chapterId] 且 [allowScopeSwitch] 为 true 时，顶部展示「本篇 / 整部作品」切换器。
 * - 支持直接修改当前对象的所属清单、附带简短备注，以及现场新建一张清单并自动勾选。
 */
@Composable
fun PersonalListPickerSheet(
    store: PersonalListStore,
    title: String,
    subtitle: String? = null,
    mangaId: Long,
    chapterId: Long? = null,
    initialScope: PickerGranularity = if (chapterId != null) PickerGranularity.CHAPTER else PickerGranularity.MANGA,
    allowScopeSwitch: Boolean = chapterId != null,
    onDismissRequest: () -> Unit,
    onSaved: (() -> Unit)? = null,
) {
    val lists by store.lists.collectAsState()
    val items by store.items.collectAsState()
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var granularity by remember(mangaId, chapterId, initialScope) {
        mutableStateOf(if (chapterId == null) PickerGranularity.MANGA else initialScope)
    }

    val currentItems = remember(items, mangaId, chapterId, granularity) {
        when (granularity) {
            PickerGranularity.MANGA -> items.filter { it.mangaId == mangaId && it.chapterId == null }
            PickerGranularity.CHAPTER -> items.filter { it.mangaId == mangaId && it.chapterId == chapterId }
        }
    }

    var selectedListIds by remember(mangaId, chapterId, granularity) {
        mutableStateOf<Set<Long>>(currentItems.mapTo(mutableSetOf()) { it.listId })
    }
    var noteText by remember(mangaId, chapterId, granularity) {
        mutableStateOf(currentItems.firstOrNull { it.note.isNotBlank() }?.note.orEmpty())
    }
    var noteTouched by remember(mangaId, chapterId, granularity) { mutableStateOf(false) }

    // 首次异步加载完数据后若用户未手动改动，同步一次数据库初始态。
    var initializedForKey by remember(mangaId, chapterId, granularity) { mutableStateOf(currentItems.isNotEmpty()) }
    LaunchedEffect(currentItems) {
        if (!initializedForKey && currentItems.isNotEmpty()) {
            selectedListIds = currentItems.mapTo(mutableSetOf()) { it.listId }
            noteText = currentItems.firstOrNull { it.note.isNotBlank() }?.note.orEmpty()
            initializedForKey = true
        }
    }

    var showCreateDialog by remember { mutableStateOf(false) }
    val countByListId = remember(items) { items.groupingBy { it.listId }.eachCount() }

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
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(MR.strings.personal_list_add_to),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (allowScopeSwitch && chapterId != null) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = granularity == PickerGranularity.CHAPTER,
                        onClick = { granularity = PickerGranularity.CHAPTER },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) {
                        Text(text = stringResource(MR.strings.personal_list_scope_chapter))
                    }
                    SegmentedButton(
                        selected = granularity == PickerGranularity.MANGA,
                        onClick = { granularity = PickerGranularity.MANGA },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) {
                        Text(text = stringResource(MR.strings.personal_list_scope_manga))
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 260.dp)
                    .nestedScroll(ConsumeSheetListVerticalScrollLeak),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(lists, key = { _, list -> list.id }) { _, list ->
                    val checked = list.id in selectedListIds
                    val accent = list.color.accentColor()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                selectedListIds = selectedListIds.toMutableSet().apply {
                                    if (!add(list.id)) remove(list.id)
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = list.icon.imageVector(),
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = list.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(MR.strings.personal_list_item_count, countByListId[list.id] ?: 0),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedListIds = selectedListIds.toMutableSet().apply {
                                    if (isChecked) add(list.id) else remove(list.id)
                                }
                            },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = noteText,
                onValueChange = {
                    noteText = it
                    noteTouched = true
                },
                label = { Text(stringResource(MR.strings.personal_list_note_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showCreateDialog = true }) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(MR.strings.personal_list_create))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismissRequest) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                    Button(
                        onClick = {
                            val targetIds = selectedListIds.toSet()
                            val noteParam = if (noteTouched || noteText.isNotBlank()) noteText else null
                            val activeGranularity = granularity
                            scope.launch {
                                when (activeGranularity) {
                                    PickerGranularity.MANGA -> store.setMangaLists(
                                        mangaId = mangaId,
                                        targetListIds = targetIds,
                                        note = noteParam,
                                    )
                                    PickerGranularity.CHAPTER -> {
                                        if (chapterId != null) {
                                            store.setChaptersLists(
                                                mangaId = mangaId,
                                                chapterIds = listOf(chapterId),
                                                targetListIds = targetIds,
                                                note = noteParam,
                                            )
                                        }
                                    }
                                }
                                onSaved?.invoke()
                                onDismissRequest()
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PersonalListEditorDialog(
            existingNames = lists.map { it.name },
            initialList = null,
            onDismissRequest = { showCreateDialog = false },
            onConfirm = { name, colorKey, iconKey ->
                showCreateDialog = false
                scope.launch {
                    val created = store.createList(name = name, colorKey = colorKey, iconKey = iconKey)
                    selectedListIds = selectedListIds + created.id
                }
            },
        )
    }
}

/**
 * 批量选择目标清单面板（用于本地库多选多部作品，或作品详情页多选多个篇目）。
 */
@Composable
fun PersonalListBatchPickerSheet(
    store: PersonalListStore,
    title: String,
    initialSelectedListIds: Set<Long> = emptySet(),
    listsOverride: List<PersonalList>? = null,
    countsOverride: Map<Long, Int>? = null,
    onDismissRequest: () -> Unit,
    onConfirm: (selectedListIds: Set<Long>, note: String) -> Unit,
) {
    val storeLists by store.lists.collectAsState()
    val lists = listsOverride ?: storeLists
    val items by store.items.collectAsState()
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedListIds by remember { mutableStateOf(initialSelectedListIds) }
    var noteText by remember { mutableStateOf("") }
    var showCreateDialog by remember { mutableStateOf(false) }
    val countByListId = remember(items, countsOverride) {
        countsOverride ?: items.groupingBy { it.listId }.eachCount()
    }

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
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(MR.strings.personal_list_add_to),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 260.dp)
                    .nestedScroll(ConsumeSheetListVerticalScrollLeak),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(lists, key = { _, list -> list.id }) { _, list ->
                    val checked = list.id in selectedListIds
                    val accent = list.color.accentColor()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                selectedListIds = selectedListIds.toMutableSet().apply {
                                    if (!add(list.id)) remove(list.id)
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = list.icon.imageVector(),
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = list.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(MR.strings.personal_list_item_count, countByListId[list.id] ?: 0),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                selectedListIds = selectedListIds.toMutableSet().apply {
                                    if (isChecked) add(list.id) else remove(list.id)
                                }
                            },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                label = { Text(stringResource(MR.strings.personal_list_note_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showCreateDialog = true }) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(MR.strings.personal_list_create))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismissRequest) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                    Button(
                        onClick = {
                            onConfirm(selectedListIds.toSet(), noteText.trim())
                            onDismissRequest()
                        },
                    ) {
                        Text(stringResource(MR.strings.action_save))
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PersonalListEditorDialog(
            existingNames = lists.map { it.name },
            initialList = null,
            onDismissRequest = { showCreateDialog = false },
            onConfirm = { name, colorKey, iconKey ->
                showCreateDialog = false
                scope.launch {
                    val created = store.createList(name = name, colorKey = colorKey, iconKey = iconKey)
                    selectedListIds = selectedListIds + created.id
                }
            },
        )
    }
}

/**
 * 新建 / 编辑自定义清单弹窗（名称 + 颜色 + 图标）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalListEditorDialog(
    existingNames: Collection<String>,
    initialList: PersonalList?,
    onDismissRequest: () -> Unit,
    onConfirm: (name: String, colorKey: String, iconKey: String) -> Unit,
) {
    var name by remember(initialList) { mutableStateOf(initialList?.name.orEmpty()) }
    var colorKey by remember(initialList) { mutableStateOf(initialList?.colorKey ?: PersonalListColor.BLUE.key) }
    var iconKey by remember(initialList) { mutableStateOf(initialList?.iconKey ?: PersonalListIcon.BOOKMARK.key) }

    val trimmed = name.trim()
    val duplicate = remember(trimmed, existingNames, initialList) {
        trimmed.isNotEmpty() && existingNames.any { existing ->
            existing.equals(trimmed, ignoreCase = true) &&
                !existing.equals(initialList?.name, ignoreCase = true)
        }
    }
    val canSave = trimmed.isNotEmpty() && !duplicate

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = stringResource(
                    if (initialList == null) MR.strings.personal_list_create else MR.strings.personal_list_edit,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(MR.strings.personal_list_name_hint)) },
                    singleLine = true,
                    isError = duplicate,
                    supportingText = when {
                        duplicate -> {
                            { Text(stringResource(MR.strings.personal_list_name_exists)) }
                        }
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(MR.strings.personal_list_color),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PersonalListColor.entries.forEach { option ->
                            val selected = option.key == colorKey
                            val color = option.accentColor()
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .then(
                                        if (selected) {
                                            Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .clickable { colorKey = option.key },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(MR.strings.personal_list_icon),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val activeAccent = PersonalListColor.fromKey(colorKey).accentColor()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PersonalListIcon.entries.forEach { option ->
                            val selected = option.key == iconKey
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) {
                                    activeAccent.copy(alpha = 0.18f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                border = if (selected) BorderStroke(1.5.dp, activeAccent) else null,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { iconKey = option.key },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = option.imageVector(),
                                        contentDescription = null,
                                        tint = if (selected) {
                                            activeAccent
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = { onConfirm(trimmed, colorKey, iconKey) },
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 自定义清单管理底部面板：新建、改名/改色/改图标、调序、删除。
 */
@Composable
fun PersonalListManagerSheet(
    store: PersonalListStore,
    onDismissRequest: () -> Unit,
    onListCreated: ((PersonalList) -> Unit)? = null,
) {
    val lists by store.lists.collectAsState()
    val items by store.items.collectAsState()
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val countByListId = remember(items) { items.groupingBy { it.listId }.eachCount() }

    var editingList by remember { mutableStateOf<PersonalList?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var deletingList by remember { mutableStateOf<PersonalList?>(null) }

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
                    text = stringResource(MR.strings.personal_list_manage),
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = { showCreateDialog = true }) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(MR.strings.personal_list_create))
                }
            }

            if (lists.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.personal_list_local_filter_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 360.dp)
                        .nestedScroll(ConsumeSheetListVerticalScrollLeak),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(lists, key = { _, list -> list.id }) { index, list ->
                        val accent = list.color.accentColor()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(accent.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = list.icon.imageVector(),
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = list.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(
                                        MR.strings.personal_list_item_count,
                                        countByListId[list.id] ?: 0,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                enabled = index > 0,
                                onClick = {
                                    val ids = lists.map { it.id }.toMutableList()
                                    val moved = ids.removeAt(index)
                                    ids.add(index - 1, moved)
                                    scope.launch { store.reorderLists(ids) }
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowUpward,
                                    contentDescription = stringResource(MR.strings.personal_list_move_up),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                enabled = index < lists.lastIndex,
                                onClick = {
                                    val ids = lists.map { it.id }.toMutableList()
                                    val moved = ids.removeAt(index)
                                    ids.add(index + 1, moved)
                                    scope.launch { store.reorderLists(ids) }
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowDownward,
                                    contentDescription = stringResource(MR.strings.personal_list_move_down),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { editingList = list },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = stringResource(MR.strings.personal_list_edit),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { deletingList = list },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = stringResource(MR.strings.personal_list_delete),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PersonalListEditorDialog(
            existingNames = lists.map { it.name },
            initialList = null,
            onDismissRequest = { showCreateDialog = false },
            onConfirm = { name, colorKey, iconKey ->
                showCreateDialog = false
                scope.launch {
                    val created = store.createList(name = name, colorKey = colorKey, iconKey = iconKey)
                    onListCreated?.invoke(created)
                }
            },
        )
    }

    editingList?.let { list ->
        PersonalListEditorDialog(
            existingNames = lists.map { it.name },
            initialList = list,
            onDismissRequest = { editingList = null },
            onConfirm = { name, colorKey, iconKey ->
                editingList = null
                scope.launch { store.updateList(list.id, name, colorKey, iconKey) }
            },
        )
    }

    deletingList?.let { list ->
        AlertDialog(
            onDismissRequest = { deletingList = null },
            title = { Text(stringResource(MR.strings.personal_list_delete)) },
            text = {
                Text(
                    stringResource(
                        MR.strings.personal_list_delete_confirm,
                        list.name,
                        countByListId[list.id] ?: 0,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deletingList = null
                        scope.launch { store.deleteList(list.id) }
                    },
                ) {
                    Text(
                        text = stringResource(MR.strings.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingList = null }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}

/**
 * 移动选中条目到另一张自定义清单的弹窗。
 */
@Composable
fun PersonalListMoveDialog(
    targetLists: List<PersonalList>,
    onDismissRequest: () -> Unit,
    onSelectList: (PersonalList) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.personal_list_move_to)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                targetLists.forEachIndexed { idx, list ->
                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    val accent = list.color.accentColor()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectList(list) }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = list.icon.imageVector(),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = list.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 编辑单条清单记录的备注弹窗。
 */
@Composable
fun PersonalListNoteDialog(
    item: PersonalListItem,
    onDismissRequest: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(item.id) { mutableStateOf(item.note) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.personal_list_edit_note)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(MR.strings.personal_list_note_hint)) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()) }) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 作品详情页头部展示的自定义清单彩色胶囊条。点击任意胶囊打开清单选择面板。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalListBadgeRow(
    badges: List<Pair<PersonalList, String>>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (badges.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        badges.forEach { (list, note) ->
            val accent = list.color.accentColor()
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = accent.copy(alpha = 0.14f),
                border = BorderStroke(0.5.dp, accent.copy(alpha = 0.35f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClick),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = list.icon.imageVector(),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (note.isNotBlank()) "${list.name} · $note" else list.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 篇目行 / 卡片上紧凑展示所属自定义清单的微色标（最多显示 2 个图标，超出显示 `+N`）。
 */
@Composable
fun PersonalListDotIndicators(
    lists: List<PersonalList>,
    modifier: Modifier = Modifier,
    iconSizeDp: Int = 14,
) {
    if (lists.isEmpty()) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        lists.take(2).forEach { list ->
            Icon(
                imageVector = list.icon.imageVector(),
                contentDescription = list.name,
                tint = list.color.accentColor(),
                modifier = Modifier.size(iconSizeDp.dp),
            )
        }
        if (lists.size > 2) {
            Text(
                text = "+${lists.size - 2}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
