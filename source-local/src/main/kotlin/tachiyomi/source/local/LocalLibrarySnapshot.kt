package tachiyomi.source.local

/** A projection of existing private indexes. Null means unknown, never an empty library. */
data class LocalLibrarySnapshot(
    val baseUri: String?,
    val chapterCounts: Map<String, Long>?,
    val chapterUrlsByMangaUrl: Map<String, Set<String>>,
) {
    val workCount: Long? get() = chapterCounts?.size?.toLong()
    val chapterCount: Long?
        get() = chapterCounts?.values?.takeIf { counts -> counts.all { it >= 0 } }?.sum()
}

/** Preserve full filenames, including extensions and the folder-level single-chapter sentinel. */
internal fun localLibraryChapterUrls(
    mangaUrl: String,
    chapterCount: Long,
    listingModifiedAt: Long,
    indexedModifiedAt: Long?,
    fileNames: Set<String>?,
): Set<String>? {
    return localLibraryChapterFileNames(chapterCount, listingModifiedAt, indexedModifiedAt, fileNames)
        ?.mapTo(linkedSetOf()) { name -> "$mangaUrl/$name" }
}

internal fun localLibraryChapterFileNames(
    chapterCount: Long,
    listingModifiedAt: Long,
    indexedModifiedAt: Long?,
    fileNames: Set<String>?,
): Set<String>? {
    if (fileNames == null || chapterCount < 0) return null
    if (listingModifiedAt < 0 || listingModifiedAt != indexedModifiedAt) return null
    if (fileNames.any { !isValidLocalChapterRelativePath(it) }) return null
    if (topLevelLocalEntryCount(fileNames).toLong() != chapterCount) return null
    return fileNames
}

private fun isValidLocalChapterRelativePath(path: String): Boolean {
    if (path.isEmpty()) return false
    val slash = path.indexOf('/')
    if (slash < 0) return true
    // 仅允许三层封顶（`<folder>/<episode>`，至多 1 个斜杠且两段非空）
    if (slash == 0 || slash == path.lastIndex) return false
    return path.indexOf('/', startIndex = slash + 1) < 0
}
