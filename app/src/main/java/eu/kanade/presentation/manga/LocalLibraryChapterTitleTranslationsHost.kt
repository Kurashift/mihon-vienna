package eu.kanade.presentation.manga

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.ui.manga.ChapterTitleTranslationFormat
import eu.kanade.tachiyomi.ui.manga.LocalLibraryChapterTitleImportPlan
import eu.kanade.tachiyomi.ui.manga.LocalLibraryChapterTitleTranslations
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.isTranslatedChapterDisplayMode
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Owns the document pickers, result toasts and dialog for local library chapter title translation
 * import/export. The settings screen and the local library toolbar share this instead of each
 * keeping their own copy of the launchers.
 */
@Composable
fun LocalLibraryChapterTitleTranslationsHost(
    visible: Boolean,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val translations = remember { LocalLibraryChapterTitleTranslations(context = context) }
    val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
    val localDisplayMode by libraryPreferences.localChapterDisplayMode.collectAsState()
    // Remembered between the format dialog and the document picker result so the launcher
    // callbacks can forward the "only untranslated" choice to the exporter.
    var pendingExportOnlyUntranslated by remember { mutableStateOf(false) }
    var importedHiddenCount by remember { mutableStateOf<Int?>(null) }

    fun showExportResult(result: Result<Pair<Int, Int>>) {
        result
            .onSuccess { (mangaCount, chapterCount) ->
                context.toast(
                    context.stringResource(
                        MR.strings.local_library_chapter_title_translations_exported,
                        mangaCount,
                        chapterCount,
                    ),
                )
            }
            .onFailure { error ->
                context.logcat(LogPriority.ERROR, error)
                context.toast(MR.strings.chapter_title_translation_export_failed)
            }
    }

    fun showImportResult(result: Result<LocalLibraryChapterTitleImportPlan>) {
        result
            .onSuccess { plan ->
                if (
                    plan.importedCount > 0 &&
                    !isTranslatedChapterDisplayMode(libraryPreferences.localChapterDisplayMode.get())
                ) {
                    importedHiddenCount = plan.importedCount
                } else {
                    showTranslationImportResult(context, plan.importedCount, plan.ignoredCount)
                }
            }
            .onFailure { error ->
                context.logcat(LogPriority.ERROR, error)
                context.toast(MR.strings.chapter_title_translation_import_failed)
            }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ChapterTitleTranslationFormat.JSON.mimeType),
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            showExportResult(
                runCatching {
                    translations.export(uri, ChapterTitleTranslationFormat.JSON, pendingExportOnlyUntranslated)
                },
            )
        }
    }
    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ChapterTitleTranslationFormat.CSV.mimeType),
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            showExportResult(
                runCatching {
                    translations.export(uri, ChapterTitleTranslationFormat.CSV, pendingExportOnlyUntranslated)
                },
            )
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch { showImportResult(runCatching { translations.importFiles(uris) }) }
    }

    importedHiddenCount?.let { count ->
        AlertDialog(
            onDismissRequest = { importedHiddenCount = null },
            title = { Text(stringResource(MR.strings.local_library_translations_imported_title, count)) },
            text = { Text(stringResource(MR.strings.local_library_translations_imported_hidden_body)) },
            dismissButton = {
                TextButton(onClick = { importedHiddenCount = null }) {
                    Text(stringResource(MR.strings.action_not_now))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        libraryPreferences.localChapterDisplayMode.set(Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY)
                        importedHiddenCount = null
                    },
                ) {
                    Text(stringResource(MR.strings.action_show_translated_titles))
                }
            },
        )
    }

    if (!visible) return

    LocalLibraryChapterTitleTranslationDialog(
        displayMode = localDisplayMode,
        onDisplayModeChanged = { libraryPreferences.localChapterDisplayMode.set(it) },
        onDismissRequest = onDismissRequest,
        onExport = { format, onlyUntranslated ->
            onDismissRequest()
            pendingExportOnlyUntranslated = onlyUntranslated
            val scopeSuffix = if (onlyUntranslated) {
                context.stringResource(MR.strings.chapter_title_export_untranslated_suffix)
            } else {
                ""
            }
            when (format) {
                ChapterTitleTranslationFormat.JSON -> {
                    exportJsonLauncher.launch(
                        "mihon_local_library_chapter_translations$scopeSuffix.${format.fileExtension}",
                    )
                }
                ChapterTitleTranslationFormat.CSV -> {
                    exportCsvLauncher.launch(
                        "mihon_local_library_chapter_translations$scopeSuffix.${format.fileExtension}",
                    )
                }
            }
        },
        onImport = {
            onDismissRequest()
            importLauncher.launch("*/*")
        },
    )
}

private fun showTranslationImportResult(context: Context, imported: Int, ignored: Int) {
    context.toast(
        context.stringResource(
            MR.strings.local_library_chapter_title_translations_imported,
            imported,
            ignored,
        ),
    )
}
