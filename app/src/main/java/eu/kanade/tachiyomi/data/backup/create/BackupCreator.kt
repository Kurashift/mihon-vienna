package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.ReadingLedgerBackup
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.LocalFoldersBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MarksBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PersonalListsBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okio.buffer
import okio.gzip
import okio.sink
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Clock

class BackupCreator(
    private val context: Context,
    private val isAutoBackup: Boolean,

    private val parser: ProtoBuf = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
    private val backupPreferences: BackupPreferences = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),

    private val categoriesBackupCreator: CategoriesBackupCreator = CategoriesBackupCreator(),
    private val mangaBackupCreator: MangaBackupCreator = MangaBackupCreator(),
    private val preferenceBackupCreator: PreferenceBackupCreator = PreferenceBackupCreator(),
    private val extensionStoresBackupCreator: ExtensionStoresBackupCreator = ExtensionStoresBackupCreator(),
    private val sourcesBackupCreator: SourcesBackupCreator = SourcesBackupCreator(),
    private val marksBackupCreator: MarksBackupCreator = MarksBackupCreator(),
    private val personalListsBackupCreator: PersonalListsBackupCreator = PersonalListsBackupCreator(),
    private val localFoldersBackupCreator: LocalFoldersBackupCreator = LocalFoldersBackupCreator(),
    private val historyRepository: HistoryRepository = Injekt.get(),
) {

    suspend fun backup(uri: Uri, options: BackupOptions): String {
        val file = if (isAutoBackup) {
            val dir = UniFile.fromUri(context, uri)
            pruneOldBackups(dir, FILENAME_REGEX, MAX_AUTO_BACKUPS)
            dir?.createFile(getFilename())
        } else {
            UniFile.fromUri(context, uri)
        }
        val fileUri = writeBackupFile(file, options)
        if (isAutoBackup) {
            backupPreferences.lastAutoBackupTimestamp.set(Clock.System.now().toEpochMilliseconds())
        }
        return fileUri
    }

    suspend fun backupPreClear(dir: UniFile, options: BackupOptions = BackupOptions()): String {
        pruneOldBackups(dir, PRE_CLEAR_FILENAME_REGEX, MAX_PRE_CLEAR_BACKUPS)
        val file = createUniqueFile(dir, getPreClearFilename())
        return writeBackupFile(file, options)
    }

    private suspend fun writeBackupFile(file: UniFile?, options: BackupOptions): String {
        try {
            if (file == null || !file.isFile) {
                throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
            }

            val coroutineContext = currentCoroutineContext()
            val manga = if (options.libraryEntries) {
                val nonFavorites = if (options.readEntries) mangaRepository.getReadMangaNotInLibrary() else emptyList()
                (getFavorites.await() + nonFavorites + getCurrentLocalManga()).distinctBy(Manga::id)
            } else {
                emptyList()
            }
            val metadata = Backup(
                backupManga = emptyList(),
                backupCategories = backupCategories(options),
                backupSources = sourcesBackupCreator(manga.mapTo(mutableSetOf(), Manga::source)),
                backupPreferences = backupAppPreferences(options),
                backupExtensionStores = backupExtensionStores(options),
                backupSourcePreferences = backupSourcePreferences(options),
                backupMarks = marksBackupCreator(),
                readingLedger = if (options.history) ReadingLedgerBackup(historyRepository).export() else null,
                backupPersonalLists = personalListsBackupCreator(),
                backupLocalFolders = localFoldersBackupCreator(),
            )

            file.openOutputStream()
                .also {
                    // Force overwrite old file
                    (it as? FileOutputStream)?.channel?.truncate(0)
                }
                .sink().gzip().buffer().use { sink ->
                    val writer = BackupWriter(sink, parser) { coroutineContext.ensureActive() }
                    manga.forEach {
                        coroutineContext.ensureActive()
                        writer.writeEntry(mangaBackupCreator(it, options))
                    }
                    writer.writeMetadata(metadata)
                    if (writer.isEmpty) {
                        throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
                    }
                }
            val fileUri = file.uri

            // Make sure it's a valid backup file
            BackupFileValidator(context).validate(fileUri) { coroutineContext.ensureActive() }

            return fileUri.toString()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            file?.delete()
            throw e
        }
    }

    private fun pruneOldBackups(dir: UniFile?, regex: Regex, maxFiles: Int) {
        dir?.listFiles { _, filename -> regex.matches(filename) }
            .orEmpty()
            .sortedByDescending { it.name }
            .drop((maxFiles - 1).coerceAtLeast(0))
            .forEach { it.delete() }
    }

    private fun createUniqueFile(dir: UniFile, baseFilename: String): UniFile? {
        if (dir.findFile(baseFilename) == null) {
            return dir.createFile(baseFilename)
        }
        val stem = baseFilename.removeSuffix(".tachibk")
        for (index in 1..99) {
            val candidate = "$stem-$index.tachibk"
            if (dir.findFile(candidate) == null) {
                return dir.createFile(candidate)
            }
        }
        return dir.createFile(baseFilename)
    }

    private suspend fun backupCategories(options: BackupOptions): List<BackupCategory> {
        if (!options.categories) return emptyList()

        return categoriesBackupCreator()
    }

    private suspend fun getCurrentLocalManga(): List<Manga> {
        val source = sourceManager.get(LocalSource.ID) as? LocalSource ?: return emptyList()
        val currentMangaUrls = checkNotNull(source.getConfirmedMangaUrls()) {
            "Local library storage is unavailable"
        }
        return currentMangaUrls.mapNotNull { url ->
            mangaRepository.getMangaByUrlAndSourceId(url, LocalSource.ID)
        }
    }

    private fun backupAppPreferences(options: BackupOptions): List<BackupPreference> {
        if (!options.appSettings) return emptyList()

        return preferenceBackupCreator.createApp(includePrivatePreferences = options.privateSettings)
    }

    private suspend fun backupExtensionStores(options: BackupOptions): List<BackupExtensionStore> {
        if (!options.extensionStores) return emptyList()

        return extensionStoresBackupCreator()
    }

    private fun backupSourcePreferences(options: BackupOptions): List<BackupSourcePreferences> {
        if (!options.sourceSettings) return emptyList()

        return preferenceBackupCreator.createSource(includePrivatePreferences = options.privateSettings)
    }

    companion object {
        internal const val MAX_AUTO_BACKUPS: Int = 4
        internal const val MAX_PRE_CLEAR_BACKUPS: Int = 5
        internal val FILENAME_REGEX =
            """${BuildConfig.APPLICATION_ID}_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}.tachibk""".toRegex()
        internal val PRE_CLEAR_FILENAME_REGEX = Regex(
            """${BuildConfig.APPLICATION_ID}_pre-clear_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}(?:-\d+)?\.tachibk""",
        )
        private val PRE_CLEAR_BACKUP_MARKER_REGEX = Regex(
            """.+_pre-clear_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}.*\.tachibk""",
        )

        fun getFilename(): String {
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ENGLISH).format(Date())
            return "${BuildConfig.APPLICATION_ID}_$date.tachibk"
        }

        fun getPreClearFilename(date: Date = Date()): String {
            val formatted = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ENGLISH).format(date)
            return "${BuildConfig.APPLICATION_ID}_pre-clear_$formatted.tachibk"
        }

        fun isPreClearBackupFilename(filename: String?): Boolean {
            if (filename.isNullOrBlank()) return false
            return PRE_CLEAR_FILENAME_REGEX.matches(filename) ||
                PRE_CLEAR_BACKUP_MARKER_REGEX.matches(filename)
        }
    }
}
