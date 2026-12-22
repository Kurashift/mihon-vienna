package eu.kanade.presentation.category.components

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
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import eu.kanade.core.preference.asToggleableState
import eu.kanade.presentation.category.visualName
import eu.kanade.tachiyomi.R
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun CategoryCreateDialog(
    onDismissRequest: () -> Unit,
    onCreate: (String) -> Unit,
    categories: List<String>,
) {
    var name by remember { mutableStateOf("") }

    val focusRequester = remember { FocusRequester() }
    val nameAlreadyExists = remember(name) { categories.contains(name) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(
                enabled = name.isNotEmpty() && !nameAlreadyExists,
                onClick = {
                    onCreate(name)
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_add_category))
        },
        text = {
            OutlinedTextField(
                modifier = Modifier
                    .focusRequester(focusRequester),
                value = name,
                onValueChange = { name = it },
                label = {
                    Text(text = stringResource(MR.strings.name))
                },
                supportingText = {
                    val msgRes = if (name.isNotEmpty() && nameAlreadyExists) {
                        MR.strings.error_category_exists
                    } else {
                        MR.strings.information_required_plain
                    }
                    Text(text = stringResource(msgRes))
                },
                isError = name.isNotEmpty() && nameAlreadyExists,
                singleLine = true,
            )
        },
    )

    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
    }
}

@Composable
fun CategoryRenameDialog(
    onDismissRequest: () -> Unit,
    onRename: (String) -> Unit,
    categories: List<String>,
    category: String,
) {
    var name by remember { mutableStateOf(category) }
    var valueHasChanged by remember { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }
    val nameAlreadyExists = remember(name) { categories.contains(name) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(
                enabled = valueHasChanged && !nameAlreadyExists,
                onClick = {
                    onRename(name)
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_rename_category))
        },
        text = {
            OutlinedTextField(
                modifier = Modifier.focusRequester(focusRequester),
                value = name,
                onValueChange = {
                    valueHasChanged = name != it
                    name = it
                },
                label = { Text(text = stringResource(MR.strings.name)) },
                supportingText = {
                    val msgRes = if (valueHasChanged && nameAlreadyExists) {
                        MR.strings.error_category_exists
                    } else {
                        MR.strings.information_required_plain
                    }
                    Text(text = stringResource(msgRes))
                },
                isError = valueHasChanged && nameAlreadyExists,
                singleLine = true,
            )
        },
    )

    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
    }
}

private val ConsumeCategorySheetScrollLeak = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = Offset(0f, available.y)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y)
}

@Composable
fun ChangeCategoryDialog(
    initialSelection: List<CheckboxState<Category>>,
    onDismissRequest: () -> Unit,
    onEditCategories: () -> Unit,
    onConfirm: (List<Long>, List<Long>) -> Unit,
    includeDefaultCategory: Boolean = false,
    subtitle: String? = null,
    onRemoveFromLibrary: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetTitle = stringResource(
        if (onRemoveFromLibrary != null) MR.strings.action_select_shelf else MR.strings.action_add_to_shelf,
    )

    if (initialSelection.isEmpty()) {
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
                        text = sheetTitle,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = stringResource(MR.strings.information_empty_category_dialog),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismissRequest) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onDismissRequest()
                            onEditCategories()
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_edit_categories))
                    }
                }
            }
        }
        return
    }

    var selection by remember { mutableStateOf(initialSelection) }
    val checkedIds = selection
        .filter { it is CheckboxState.State.Checked || it is CheckboxState.TriState.Include }
        .map { it.value.id }
    val uncheckedIds = selection
        .filter { it is CheckboxState.State.None || it is CheckboxState.TriState.None }
        .map { it.value.id }
    val hasPick = !selectionPicksNothing(selection)
    val removeByUncheck = !hasPick && onRemoveFromLibrary != null

    val visibleRows = remember(selection, includeDefaultCategory) {
        buildList {
            if (includeDefaultCategory) {
                selection.firstOrNull { it.value.isSystemCategory }?.let { add(it) }
            }
            addAll(selection.filterNot { it.value.isSystemCategory })
        }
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = sheetTitle,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onRemoveFromLibrary != null) {
                    Spacer(modifier = Modifier.width(12.dp))
                    Surface(
                        onClick = {
                            onDismissRequest()
                            onRemoveFromLibrary()
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                        contentColor = MaterialTheme.colorScheme.error,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_collections_bookmark_off_24dp),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(MR.strings.action_remove_from_library),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 280.dp)
                    .nestedScroll(ConsumeCategorySheetScrollLeak),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(
                    items = visibleRows,
                    key = { it.value.id },
                ) { checkbox ->
                    val onChange: (CheckboxState<Category>) -> Unit = if (checkbox.value.isSystemCategory) {
                        {
                            // The default shelf excludes every named one, and picking any named one
                            // leaves the default shelf, so the two cannot be on at the same time.
                            val turningOn = it is CheckboxState.State.None
                            selection = selection.map { current ->
                                when {
                                    current.value.isSystemCategory -> current.next()
                                    turningOn -> CheckboxState.State.None(current.value)
                                    else -> current
                                }
                            }
                        }
                    } else {
                        {
                            val index = selection.indexOf(it)
                            if (index != -1) {
                                val mutableList = selection.toMutableList()
                                mutableList[index] = it.next()
                                // A named category and the default shelf are mutually exclusive:
                                // turning one on takes the work out of the other.
                                selection = if (it is CheckboxState.State.None) {
                                    mutableList.map { current ->
                                        if (current.value.isSystemCategory) {
                                            CheckboxState.State.None(current.value)
                                        } else {
                                            current
                                        }
                                    }.toList()
                                } else {
                                    mutableList.toList()
                                }
                            }
                        }
                    }
                    CategoryRow(checkbox = checkbox, onChange = onChange)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        onDismissRequest()
                        onEditCategories()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(MR.strings.action_manage_categories))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismissRequest) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                    Button(
                        enabled = hasPick || removeByUncheck,
                        colors = if (removeByUncheck) {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        onClick = {
                            onDismissRequest()
                            if (removeByUncheck) {
                                onRemoveFromLibrary()
                            } else {
                                onConfirm(checkedIds, uncheckedIds)
                            }
                        },
                    ) {
                        Text(
                            text = stringResource(
                                when {
                                    removeByUncheck -> MR.strings.action_remove_from_library
                                    onRemoveFromLibrary != null -> MR.strings.action_save
                                    else -> MR.strings.action_ok
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Whether [selection] picks no shelf at all.
 *
 * A work belongs to a shelf or to none, and none is a state the picker cannot produce: taking
 * works off the shelf is the library row's own button. Confirming such a pick would file the works
 * nowhere, so the caller disables its confirm instead. Only an outright empty pick counts: a batch
 * of works filed differently opens with half-checked rows, and reading those as "nothing picked"
 * would disable the confirm on a selection the user never touched.
 */
internal fun selectionPicksNothing(selection: List<CheckboxState<Category>>): Boolean {
    if (selection.isEmpty()) return false
    return selection.all {
        it is CheckboxState.State.None || it is CheckboxState.TriState.None
    }
}

/**
 * The ids of [checked] that may actually be written as category rows.
 *
 * The default shelf is the absence of a row, not a row pointing at [Category.UNCATEGORIZED_ID], so
 * its id is a signal the picker reads rather than something to persist. Writing it would name a
 * shelf that does not exist and make the stored categories of a work filed nowhere come back
 * non-empty, which is the state the default shelf is defined as.
 */
internal fun writableCategoryIds(checked: List<Long>): List<Long> =
    checked.filterNot { it == Category.UNCATEGORIZED_ID }

@Composable
private fun CategoryRow(
    checkbox: CheckboxState<Category>,
    onChange: (CheckboxState<Category>) -> Unit,
) {
    val isSelected = checkbox is CheckboxState.State.Checked || checkbox is CheckboxState.TriState.Include
    val isDefault = checkbox.value.isSystemCategory
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) accent.copy(alpha = 0.08f) else Color.Transparent)
            .clickable { onChange(checkbox) }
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
                imageVector = if (isDefault) {
                    ImageVector.vectorResource(R.drawable.ic_collections_bookmark_24dp)
                } else {
                    Icons.Outlined.Folder
                },
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = if (isDefault) {
                stringResource(MR.strings.label_default_shelf)
            } else {
                checkbox.value.visualName
            },
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        when (checkbox) {
            is CheckboxState.TriState -> {
                TriStateCheckbox(
                    state = checkbox.asToggleableState(),
                    onClick = { onChange(checkbox) },
                )
            }
            is CheckboxState.State -> {
                Checkbox(
                    checked = checkbox.isChecked,
                    onCheckedChange = { onChange(checkbox) },
                )
            }
        }
    }
}
