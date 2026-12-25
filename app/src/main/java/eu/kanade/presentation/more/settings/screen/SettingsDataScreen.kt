package eu.kanade.presentation.more.settings.screen

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.core.net.toUri
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.hippo.unifile.UniFile
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.ui.local.LocalImportScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsDataScreen : SearchableSettings {

    const val HELP_URL = "https://mihon.app/docs/faq/storage"

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.label_data_storage

    @Composable
    override fun RowScope.AppBarAction() {
        val uriHandler = LocalUriHandler.current
        IconButton(onClick = { uriHandler.openUri(HELP_URL) }) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = stringResource(MR.strings.label_help),
            )
        }
    }

    @Composable
    override fun getPreferences(): List<Preference> {
        val navigator = LocalNavigator.currentOrThrow

        return listOf(
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_category_mienna_pc),
                onClick = { navigator.push(SettingsMiennaScreen) },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.settings_backup_restore),
                onClick = { navigator.push(SettingsBackupScreen) },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.settings_storage),
                onClick = { navigator.push(SettingsStorageScreen) },
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.label_import_export),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.import_local_works),
                        onClick = { navigator.push(LocalImportScreen()) },
                    ),
                    DataExportActions.chapterTitles(),
                    DataExportActions.exportLists(),
                ),
            ),
        )
    }

    @Composable
    fun storageLocationPicker(
        storageDirPref: tachiyomi.core.common.preference.Preference<String>,
    ): androidx.activity.compose.ManagedActivityResultLauncher<Uri?, Uri?> {
        val context = LocalContext.current

        return rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            if (uri != null) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION

                // For some reason InkBook devices do not implement the SAF properly. Persistable URI grants do not
                // work. However, simply retrieving the URI and using it works fine for these devices. Access is not
                // revoked after the app is closed or the device is restarted.
                // This also holds for some Samsung devices. Thus, we simply execute inside of a try-catch block and
                // ignore the exception if it is thrown.
                try {
                    context.contentResolver.takePersistableUriPermission(uri, flags)
                } catch (e: SecurityException) {
                    logcat(LogPriority.ERROR, e)
                    context.toast(MR.strings.file_picker_uri_permission_unsupported)
                }

                UniFile.fromUri(context, uri)?.let {
                    storageDirPref.set(it.uri.toString())
                }
            }
        }
    }

    @Composable
    fun storageLocationText(
        storageDirPref: tachiyomi.core.common.preference.Preference<String>,
    ): String {
        val context = LocalContext.current
        val storageDir by storageDirPref.collectAsState()

        if (storageDir == storageDirPref.defaultValue()) {
            return stringResource(MR.strings.no_location_set)
        }

        return remember(storageDir) {
            val file = UniFile.fromUri(context, storageDir.toUri())
            file?.displayablePath
        } ?: stringResource(MR.strings.invalid_location, storageDir)
    }

    @Composable
    fun storageLocationFolderName(
        storageDirPref: tachiyomi.core.common.preference.Preference<String>,
    ): String? {
        val context = LocalContext.current
        val storageDir by storageDirPref.collectAsState()

        if (storageDir == storageDirPref.defaultValue()) {
            return null
        }

        return remember(storageDir) {
            val file = UniFile.fromUri(context, storageDir.toUri()) ?: return@remember null
            extractStorageFolderName(
                fileName = file.name,
                displayablePath = file.displayablePath,
            )
        }
    }
}

internal fun extractStorageFolderName(
    fileName: String?,
    displayablePath: String?,
): String? {
    val normalizedPath = displayablePath
        ?.trim()
        ?.replace('\\', '/')
        ?.trimEnd('/')
    val isPrimaryStorageRoot = normalizedPath != null &&
        (
            normalizedPath.equals("/storage/emulated/0", ignoreCase = true) ||
                normalizedPath.endsWith(":")
            )
    if (isPrimaryStorageRoot) return null

    val directName = fileName?.trim()?.takeIf { candidate ->
        candidate.isNotEmpty() && !candidate.contains(':') && !candidate.contains('/') && !candidate.contains('\\')
    }
    if (directName != null && directName != "0") return directName

    val pathLeaf = normalizedPath
        ?.substringAfterLast('/')
        ?.trim()
        ?.takeIf { candidate ->
            candidate.isNotEmpty() && !candidate.contains(':') && candidate != "0"
        }
    return pathLeaf
}
