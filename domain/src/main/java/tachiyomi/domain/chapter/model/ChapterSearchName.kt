package tachiyomi.domain.chapter.model

/**
 * A chapter's searchable name (original name or manually assigned Chinese translated name), tied to
 * the manga it belongs to.
 *
 * Only non-blank names are produced; virtual single-chapter placeholder names are excluded so
 * folder-level single works do not falsely match generic placeholders while still keeping any
 * translated name they were given.
 */
data class ChapterSearchName(
    val mangaId: Long,
    val name: String,
)

private const val LOCAL_SINGLE_CHAPTER_NAME = ".__single__"

/**
 * Extracts the searchable names of a chapter row for library search.
 *
 * Folder-level single local works store a virtual chapter at `<mangaUrl>/.__single__` with a
 * localized placeholder title (e.g. "正文"), so its original name is skipped to avoid matching every
 * single-chapter work on that generic label, while any manually assigned translated name is kept.
 */
fun chapterSearchNamesOf(
    mangaId: Long,
    url: String,
    name: String,
    translatedName: String?,
): List<ChapterSearchName> = buildList(2) {
    val trimmedName = if (url.substringAfterLast('/') == LOCAL_SINGLE_CHAPTER_NAME) {
        ""
    } else {
        name.trim()
    }
    if (trimmedName.isNotEmpty()) {
        add(ChapterSearchName(mangaId = mangaId, name = trimmedName))
    }
    val trimmedTranslated = translatedName?.trim().orEmpty()
    if (trimmedTranslated.isNotEmpty() && trimmedTranslated != trimmedName) {
        add(ChapterSearchName(mangaId = mangaId, name = trimmedTranslated))
    }
}
