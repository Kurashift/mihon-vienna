package eu.kanade.tachiyomi.data.export

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListItem
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.data.Database
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ListExportFormat(
    val mimeType: String,
    val fileExtension: String,
) {
    TXT("text/plain", "txt"),
    CSV("text/csv", "csv"),
}

sealed interface ExportListTarget {
    val key: String

    data object LocalVault : ExportListTarget {
        override val key: String = "local_vault"
    }

    data object LibraryShelf : ExportListTarget {
        override val key: String = "library_shelf"
    }

    data class CustomPersonalList(
        val listId: Long,
        val listName: String,
    ) : ExportListTarget {
        override val key: String = "personal_list_$listId"
    }

    data object GoodDoujins : ExportListTarget {
        override val key: String = "good_doujins"
    }

    data object ReadReview : ExportListTarget {
        override val key: String = "read_review"
    }
}

enum class ExportSectionKind {
    COLLECTION,
    PERSONAL_LIST,
}

data class ExportSectionItem(
    val mangaTitle: String,
    val chapterName: String? = null,
    val chapterTranslatedName: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val note: String = "",
    val timestampText: String = "",
    val isWorkLevel: Boolean = false,
)

data class ExportListSection(
    val target: ExportListTarget,
    val kind: ExportSectionKind,
    val title: String,
    val txtHeader: String,
    val items: List<ExportSectionItem>,
)

data class ExportCsvHeaders(
    val list: String,
    val work: String,
    val chapterOriginal: String,
    val chapterTranslated: String,
    val author: String,
    val artist: String,
    val note: String,
    val time: String,
    val workBadge: String,
)

data class ExportOverview(
    val localVaultWorkCount: Int,
    val localVaultChapterCount: Int,
    val libraryShelfWorkCount: Int,
    val libraryShelfChapterCount: Int,
    val customLists: List<CustomListSummary>,
    val goodDoujinCount: Int,
    val readReviewCount: Int,
) {
    data class CustomListSummary(
        val list: PersonalList,
        val count: Int,
    )

    val hasAnyNonEmpty: Boolean
        get() = localVaultWorkCount > 0 ||
            libraryShelfWorkCount > 0 ||
            customLists.any { it.count > 0 } ||
            goodDoujinCount > 0 ||
            readReviewCount > 0
}

object ListExporter {

    private const val CHAPTER_QUERY_CHUNK_SIZE = 500
    private const val TXT_SECTION_SEPARATOR = "\n\n────────\n\n"
    private val CSV_ESCAPE_CHARS = listOf("\r", "\n", "\"", ",")
    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val INVALID_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|\\s]+")

    /**
     * 统一的双语篇目名格式：存在与原名不同的有效译名时写为「译名 / 原名」，否则返回原名。
     */
    fun formatBilingualChapterTitle(
        originalName: String,
        translatedName: String?,
    ): String {
        val original = originalName.trim()
        val translated = translatedName?.trim().orEmpty()
        return if (translated.isNotEmpty() && translated != original) {
            "$translated / $original"
        } else {
            original
        }
    }

    /**
     * 持久化导出文件使用的绝对时间戳，避免相对时间（「昨天」）在日后查阅时失真。
     */
    fun formatExportTimestamp(epochMillis: Long): String {
        if (epochMillis <= 0L) return ""
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return formatter.format(Date(epochMillis))
    }

    fun suggestedFilename(
        targets: List<ExportListTarget>,
        format: ListExportFormat,
    ): String {
        val ext = format.fileExtension
        if (targets.size != 1) return "mihon_lists.$ext"
        return when (val target = targets.first()) {
            ExportListTarget.LocalVault -> "mihon_vault.$ext"
            ExportListTarget.LibraryShelf -> "mihon_library.$ext"
            ExportListTarget.GoodDoujins -> "mihon_good_doujins.$ext"
            ExportListTarget.ReadReview -> "mihon_read_review.$ext"
            is ExportListTarget.CustomPersonalList -> {
                val safeName = target.listName
                    .trim()
                    .replace(INVALID_FILENAME_CHARS, "_")
                    .trim('_')
                    .take(32)
                val suffix = safeName.ifEmpty { target.listId.toString() }
                "mihon_list_$suffix.$ext"
            }
        }
    }

    fun buildTxtContent(
        sections: List<ExportListSection>,
        workBadge: String,
        authorLabel: String,
        artistLabel: String,
    ): String {
        val rendered = sections.mapNotNull { section ->
            if (section.items.isEmpty()) return@mapNotNull null
            renderTxtSection(
                section = section,
                workBadge = workBadge,
                authorLabel = authorLabel,
                artistLabel = artistLabel,
            )
        }
        return rendered.joinToString(TXT_SECTION_SEPARATOR)
    }

    private fun renderTxtSection(
        section: ExportListSection,
        workBadge: String,
        authorLabel: String,
        artistLabel: String,
    ): String = buildString {
        append(section.txtHeader).append('\n')
        val grouped = section.items.groupBy { it.mangaTitle }
        grouped.forEach { (mangaTitle, items) ->
            append('\n').append('【').append(mangaTitle).append('】').append('\n')
            items.forEach { item ->
                val line = formatTxtItemLine(
                    item = item,
                    sectionKind = section.kind,
                    workBadge = workBadge,
                    authorLabel = authorLabel,
                    artistLabel = artistLabel,
                )
                if (line != null) {
                    append("  - ").append(line).append('\n')
                }
            }
        }
    }.trimEnd()

    private fun formatTxtItemLine(
        item: ExportSectionItem,
        sectionKind: ExportSectionKind,
        workBadge: String,
        authorLabel: String,
        artistLabel: String,
    ): String? {
        if (sectionKind == ExportSectionKind.COLLECTION) {
            val chapter = item.chapterName?.trim().orEmpty()
            if (chapter.isNotEmpty()) {
                return formatBilingualChapterTitle(chapter, item.chapterTranslatedName)
            }
            val metaParts = buildList {
                item.author?.trim()?.takeIf { it.isNotEmpty() }?.let { add("$authorLabel：$it") }
                item.artist?.trim()?.takeIf { it.isNotEmpty() }?.let { add("$artistLabel：$it") }
            }
            return metaParts.takeIf { it.isNotEmpty() }?.joinToString(" / ")
        }

        val base = if (item.isWorkLevel) {
            "[$workBadge] ${item.mangaTitle}"
        } else {
            val original = item.chapterName?.trim().orEmpty().ifEmpty { item.mangaTitle }
            formatBilingualChapterTitle(original, item.chapterTranslatedName)
        }
        val withNote = if (item.note.isNotBlank()) "$base — ${item.note.trim()}" else base
        return if (item.timestampText.isNotBlank()) {
            "$withNote  (${item.timestampText})"
        } else {
            withNote
        }
    }

    fun buildCsvContent(
        sections: List<ExportListSection>,
        headers: ExportCsvHeaders,
    ): String {
        val nonEmpty = sections.filter { it.items.isNotEmpty() }
        if (nonEmpty.isEmpty()) return ""

        val includeListColumn = nonEmpty.size > 1
        val allItems = nonEmpty.flatMap { it.items }
        val hasPersonal = nonEmpty.any { it.kind == ExportSectionKind.PERSONAL_LIST }
        val hasAuthorOrArtist = nonEmpty.any { it.kind == ExportSectionKind.COLLECTION } &&
            allItems.any { !it.author.isNullOrBlank() || !it.artist.isNullOrBlank() }
        val hasChapter = hasPersonal || allItems.any { !it.chapterName.isNullOrBlank() }
        val hasNote = hasPersonal && allItems.any { it.note.isNotBlank() }
        val hasTime = hasPersonal && allItems.any { it.timestampText.isNotBlank() }

        val headerRow = buildList {
            if (includeListColumn) add(headers.list)
            add(headers.work)
            if (hasChapter) {
                add(headers.chapterOriginal)
                add(headers.chapterTranslated)
            }
            if (hasAuthorOrArtist) {
                add(headers.author)
                add(headers.artist)
            }
            if (hasNote) add(headers.note)
            if (hasTime) add(headers.time)
        }

        val rows = buildList {
            add(headerRow)
            nonEmpty.forEach { section ->
                section.items.forEach { item ->
                    val originalChapter = when {
                        item.isWorkLevel -> "[${headers.workBadge}]"
                        else -> item.chapterName?.trim().orEmpty()
                    }
                    val translatedChapter = if (item.isWorkLevel) {
                        ""
                    } else {
                        val trans = item.chapterTranslatedName?.trim().orEmpty()
                        if (trans.isNotEmpty() && trans != originalChapter) trans else ""
                    }
                    add(
                        buildList {
                            if (includeListColumn) add(section.title)
                            add(item.mangaTitle)
                            if (hasChapter) {
                                add(originalChapter)
                                add(translatedChapter)
                            }
                            if (hasAuthorOrArtist) {
                                add(item.author?.trim().orEmpty())
                                add(item.artist?.trim().orEmpty())
                            }
                            if (hasNote) add(item.note.trim())
                            if (hasTime) add(item.timestampText)
                        },
                    )
                }
            }
        }

        return rows.joinToString("\r\n") { columns ->
            columns.joinToString(",") { escapeCsvCell(it) }
        }
    }

    private fun escapeCsvCell(value: String): String {
        if (value.isBlank()) return ""
        return if (CSV_ESCAPE_CHARS.any { value.contains(it) }) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }

    suspend fun loadOverview(
        database: Database,
        chapterRepository: ChapterRepository,
        personalListStore: PersonalListStore,
        goodDoujinStore: GoodDoujinStore,
    ): ExportOverview = withContext(Dispatchers.IO) {
        val allMangas = database.mangasQueries.getAllManga().executeAsList()
        val localMangaIds = allMangas.filter { it.source == LocalSource.ID }.map { it._id }
        val libraryMangaIds = allMangas.filter { it.favorite }.map { it._id }

        val unionMangaIds = (localMangaIds + libraryMangaIds).distinct()
        val chapterCountByMangaId = fetchChaptersByMangaIdsChunked(chapterRepository, unionMangaIds)
            .groupingBy { it.mangaId }
            .eachCount()

        val localChapterCount = localMangaIds.sumOf { chapterCountByMangaId[it] ?: 0 }
        val libraryChapterCount = libraryMangaIds.sumOf { chapterCountByMangaId[it] ?: 0 }

        val lists = personalListStore.lists.value
        val items = personalListStore.items.value
        val countByListId = items.groupingBy { it.listId }.eachCount()
        val customSummaries = lists.map { list ->
            ExportOverview.CustomListSummary(list = list, count = countByListId[list.id] ?: 0)
        }

        val goodDoujinCount = goodDoujinStore.marks.value.size
        val readReviewCount = database.chaptersQueries
            .countReadChaptersBySource(LocalSource.ID)
            .executeAsOne()
            .chapter_count
            .toInt()

        ExportOverview(
            localVaultWorkCount = localMangaIds.size,
            localVaultChapterCount = localChapterCount,
            libraryShelfWorkCount = libraryMangaIds.size,
            libraryShelfChapterCount = libraryChapterCount,
            customLists = customSummaries,
            goodDoujinCount = goodDoujinCount,
            readReviewCount = readReviewCount,
        )
    }

    suspend fun exportToUri(
        context: Context,
        uri: Uri,
        targets: List<ExportListTarget>,
        format: ListExportFormat,
        database: Database,
        chapterRepository: ChapterRepository,
        personalListStore: PersonalListStore,
        goodDoujinStore: GoodDoujinStore,
    ) = withContext(Dispatchers.IO) {
        val sections = buildSections(
            context = context,
            targets = targets,
            database = database,
            chapterRepository = chapterRepository,
            personalListStore = personalListStore,
            goodDoujinStore = goodDoujinStore,
        )
        val payload = when (format) {
            ListExportFormat.TXT -> buildTxtContent(
                sections = sections,
                workBadge = context.stringResource(MR.strings.personal_list_work_badge),
                authorLabel = context.stringResource(MR.strings.author),
                artistLabel = context.stringResource(MR.strings.artist),
            )
            ListExportFormat.CSV -> buildCsvContent(
                sections = sections,
                headers = ExportCsvHeaders(
                    list = context.stringResource(MR.strings.export_csv_col_list),
                    work = context.stringResource(MR.strings.export_csv_col_work),
                    chapterOriginal = context.stringResource(MR.strings.export_csv_col_chapter_original),
                    chapterTranslated = context.stringResource(MR.strings.export_csv_col_chapter_translated),
                    author = context.stringResource(MR.strings.author),
                    artist = context.stringResource(MR.strings.artist),
                    note = context.stringResource(MR.strings.export_csv_col_note),
                    time = context.stringResource(MR.strings.export_csv_col_time),
                    workBadge = context.stringResource(MR.strings.personal_list_work_badge),
                ),
            )
        }
        context.contentResolver.openOutputStream(uri)?.use { stream ->
            if (format == ListExportFormat.CSV && payload.isNotEmpty()) {
                stream.write(UTF8_BOM)
            }
            stream.write(payload.toByteArray(Charsets.UTF_8))
        } ?: throw IOException("Cannot open output stream for $uri")
    }

    private suspend fun buildSections(
        context: Context,
        targets: List<ExportListTarget>,
        database: Database,
        chapterRepository: ChapterRepository,
        personalListStore: PersonalListStore,
        goodDoujinStore: GoodDoujinStore,
    ): List<ExportListSection> {
        val needCollections = targets.any {
            it is ExportListTarget.LocalVault || it is ExportListTarget.LibraryShelf
        }
        val allMangas = if (needCollections) {
            database.mangasQueries.getAllManga().executeAsList()
        } else {
            emptyList()
        }
        val localMangas = if (targets.any { it is ExportListTarget.LocalVault }) {
            allMangas
                .filter { it.source == LocalSource.ID }
                .sortedBy { it.title.lowercase() }
        } else {
            emptyList()
        }
        val libraryMangas = if (targets.any { it is ExportListTarget.LibraryShelf }) {
            allMangas
                .filter { it.favorite }
                .sortedBy { it.title.lowercase() }
        } else {
            emptyList()
        }

        val goodDoujinMarks = if (targets.any { it is ExportListTarget.GoodDoujins }) {
            goodDoujinStore.marks.value.sortedByDescending { it.markedAt }
        } else {
            emptyList()
        }

        val chapterMangaIds = buildSet {
            localMangas.forEach { add(it._id) }
            libraryMangas.forEach { add(it._id) }
            goodDoujinMarks.forEach { add(it.mangaId) }
        }.toList()

        val chaptersByMangaId = if (chapterMangaIds.isNotEmpty()) {
            fetchChaptersByMangaIdsChunked(chapterRepository, chapterMangaIds)
                .groupBy { it.mangaId }
                .mapValues { (_, chapters) ->
                    chapters.sortedWith(
                        compareBy<Chapter> { it.sourceOrder }.thenBy { it.name.lowercase() },
                    )
                }
        } else {
            emptyMap()
        }
        val chapterById = chaptersByMangaId.values.flatten().associateBy { it.id }

        val customListsById = personalListStore.lists.value.associateBy { it.id }
        val customItemsByListId = personalListStore.items.value.groupBy { it.listId }

        return targets.mapNotNull { target ->
            when (target) {
                ExportListTarget.LocalVault -> buildCollectionSection(
                    target = target,
                    title = context.stringResource(MR.strings.label_local_library),
                    mangas = localMangas.map {
                        CollectionWork(it._id, it.title, it.author, it.artist)
                    },
                    chaptersByMangaId = chaptersByMangaId,
                    context = context,
                )

                ExportListTarget.LibraryShelf -> buildCollectionSection(
                    target = target,
                    title = context.stringResource(MR.strings.label_library),
                    mangas = libraryMangas.map {
                        CollectionWork(it._id, it.title, it.author, it.artist)
                    },
                    chaptersByMangaId = chaptersByMangaId,
                    context = context,
                )

                is ExportListTarget.CustomPersonalList -> {
                    val list = customListsById[target.listId]
                    val title = list?.name ?: target.listName
                    val rawItems = customItemsByListId[target.listId]
                        .orEmpty()
                        .sortedByDescending { it.addedAt }
                    buildCustomPersonalSection(
                        target = target,
                        title = title,
                        items = rawItems,
                        context = context,
                    )
                }

                ExportListTarget.GoodDoujins -> {
                    val title = context.stringResource(MR.strings.good_doujin_list_title)
                    val items = goodDoujinMarks.map { mark ->
                        val chapter = chapterById[mark.chapterId]
                        ExportSectionItem(
                            mangaTitle = mark.mangaTitle,
                            chapterName = mark.chapterName,
                            chapterTranslatedName = chapter?.translatedName,
                            timestampText = formatExportTimestamp(mark.markedAt),
                            isWorkLevel = false,
                        )
                    }
                    if (items.isEmpty()) {
                        null
                    } else {
                        ExportListSection(
                            target = target,
                            kind = ExportSectionKind.PERSONAL_LIST,
                            title = title,
                            txtHeader = context.stringResource(MR.strings.my_lists_share_header, title, items.size),
                            items = items,
                        )
                    }
                }

                ExportListTarget.ReadReview -> {
                    val title = context.stringResource(MR.strings.local_read_review_title)
                    val readRows = database.chaptersQueries
                        .getReadChaptersBySource(LocalSource.ID)
                        .executeAsList()
                        .sortedByDescending { it.marked_read_at }
                    val items = readRows.map { row ->
                        ExportSectionItem(
                            mangaTitle = row.manga_title,
                            chapterName = row.chapter_name,
                            chapterTranslatedName = row.chapter_translated_name,
                            timestampText = formatExportTimestamp(row.marked_read_at),
                            isWorkLevel = false,
                        )
                    }
                    if (items.isEmpty()) {
                        null
                    } else {
                        ExportListSection(
                            target = target,
                            kind = ExportSectionKind.PERSONAL_LIST,
                            title = title,
                            txtHeader = context.stringResource(MR.strings.my_lists_share_header, title, items.size),
                            items = items,
                        )
                    }
                }
            }
        }
    }

    private data class CollectionWork(
        val id: Long,
        val title: String,
        val author: String?,
        val artist: String?,
    )

    private fun buildCollectionSection(
        target: ExportListTarget,
        title: String,
        mangas: List<CollectionWork>,
        chaptersByMangaId: Map<Long, List<Chapter>>,
        context: Context,
    ): ExportListSection? {
        if (mangas.isEmpty()) return null
        var chapterCount = 0
        val items = buildList {
            mangas.forEach { manga ->
                val chapters = chaptersByMangaId[manga.id].orEmpty()
                if (chapters.isEmpty()) {
                    add(
                        ExportSectionItem(
                            mangaTitle = manga.title,
                            author = manga.author,
                            artist = manga.artist,
                            isWorkLevel = false,
                        ),
                    )
                } else {
                    chapterCount += chapters.size
                    chapters.forEach { chapter ->
                        add(
                            ExportSectionItem(
                                mangaTitle = manga.title,
                                chapterName = chapter.name,
                                chapterTranslatedName = chapter.translatedName,
                                author = manga.author,
                                artist = manga.artist,
                                isWorkLevel = false,
                            ),
                        )
                    }
                }
            }
        }
        val txtHeader = if (chapterCount > 0) {
            context.stringResource(
                MR.strings.export_collection_header_with_chapters,
                title,
                mangas.size,
                chapterCount,
            )
        } else {
            context.stringResource(
                MR.strings.export_collection_header_works_only,
                title,
                mangas.size,
            )
        }
        return ExportListSection(
            target = target,
            kind = ExportSectionKind.COLLECTION,
            title = title,
            txtHeader = txtHeader,
            items = items,
        )
    }

    private fun buildCustomPersonalSection(
        target: ExportListTarget.CustomPersonalList,
        title: String,
        items: List<PersonalListItem>,
        context: Context,
    ): ExportListSection? {
        if (items.isEmpty()) return null
        val sectionItems = items.map { item ->
            ExportSectionItem(
                mangaTitle = item.mangaTitle,
                chapterName = item.chapterName,
                chapterTranslatedName = item.chapterTranslatedName,
                note = item.note,
                timestampText = formatExportTimestamp(item.addedAt),
                isWorkLevel = item.isMangaLevel,
            )
        }
        return ExportListSection(
            target = target,
            kind = ExportSectionKind.PERSONAL_LIST,
            title = title,
            txtHeader = context.stringResource(MR.strings.my_lists_share_header, title, sectionItems.size),
            items = sectionItems,
        )
    }

    private suspend fun fetchChaptersByMangaIdsChunked(
        chapterRepository: ChapterRepository,
        mangaIds: List<Long>,
    ): List<Chapter> {
        if (mangaIds.isEmpty()) return emptyList()
        return mangaIds.chunked(CHAPTER_QUERY_CHUNK_SIZE).flatMap { chunk ->
            chapterRepository.getChaptersByMangaIds(chunk, applyScanlatorFilter = false)
        }
    }
}
