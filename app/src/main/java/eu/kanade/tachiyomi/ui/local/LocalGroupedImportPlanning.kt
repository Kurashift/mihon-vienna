package eu.kanade.tachiyomi.ui.local

import eu.kanade.tachiyomi.data.local.LocalChapterTransferService
import java.io.Serializable
import java.text.Normalizer
import java.util.Locale

internal const val MAX_SAVED_SOURCE_URI_CHARS = 16 * 1024

/**
 * Keeps only the top-level picked URIs inside a conservative character budget for Android's
 * saved-instance Bundle.
 *
 * Persisting expanded folder previews (hundreds of child names and SAF document URIs) overflows
 * the 1 MB Binder transaction limit (`TransactionTooLargeException`) on the next `onSaveInstanceState`
 * — even simply opening the document picker a second time. Live in-memory previews stay in
 * [LocalImportViewModel], while this bounded list lets process-death restoration re-inspect normal
 * picks without ever risking a Binder overflow.
 */
internal fun packSavedSourceUris(
    uris: List<String>,
    maxChars: Int = MAX_SAVED_SOURCE_URI_CHARS,
): List<String> {
    if (uris.isEmpty() || maxChars <= 0) return emptyList()
    var totalChars = 0
    val packed = ArrayList<String>(uris.size)
    for (uri in uris) {
        if (uri.isBlank()) continue
        totalChars += uri.length
        if (totalChars > maxChars) return emptyList()
        packed += uri
    }
    return packed
}

internal data class LocalImportDraft(
    val typedName: String? = null,
    val pickedId: Long? = null,
    val packFolders: Boolean = false,
    val deleteOriginals: Boolean = false,
    val expanded: Boolean = false,
    val renames: Map<String, String> = emptyMap(),
) : Serializable {
    fun afterCollectionPicker(id: Long?) = if (id == null) this else copy(pickedId = id)

    fun afterRemoval(remaining: List<LocalImportSourceShape>): LocalImportDraft {
        if (remaining.isEmpty()) return LocalImportDraft()
        val keys = remaining.flatMap { it.collectionKeys() }.toSet()
        return copy(
            packFolders = packFolders && remaining.any { it.isDirectory },
            renames = renames.filterKeys { it in keys },
        )
    }
}

internal sealed interface LocalImportDestination {
    data object Grouped : LocalImportDestination
    data class Existing(val id: Long) : LocalImportDestination
    data class Named(val name: String) : LocalImportDestination
}

internal fun localImportDestination(
    hasSources: Boolean,
    grouped: Boolean,
    groupsReady: Boolean,
    targetId: Long?,
    name: String,
): LocalImportDestination? = when {
    !hasSources -> null
    grouped -> LocalImportDestination.Grouped.takeIf { groupsReady }
    targetId != null -> LocalImportDestination.Existing(targetId)
    name.isNotBlank() -> LocalImportDestination.Named(localMangaDirectoryName(name))
    else -> null
}

/** One picked source that contributed nothing, with the reason it was turned away. */
internal typealias LocalImportRejection = Pair<String, LocalChapterTransferService.SourceRejection>

/**
 * The rejections to show after a pick, given what was already on screen.
 *
 * Rejections accumulate so that a reader who tries several folders sees every reason, not only
 * the last batch's. A pick that yields at least one usable source clears them instead: those
 * reasons were explaining why nothing had appeared, and leaving them above a source that did
 * appear reads as a fresh failure of the pick that just succeeded.
 */
internal fun localImportRejectionsAfterPick(
    previous: List<LocalImportRejection>,
    picked: List<LocalImportRejection>,
    usableSourceCount: Int,
): List<LocalImportRejection> {
    return if (usableSourceCount > 0) picked else previous + picked
}

internal fun localMangaDirectoryName(value: String): String {
    return value.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
}

internal fun localMangaDirectoryIdentity(value: String): String {
    return Normalizer.normalize(localMangaDirectoryName(value), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
}

internal fun localGroupedImportNameCollisionCount(names: List<String>, renames: Map<String, String> = emptyMap()): Int {
    return names
        .groupBy { localMangaDirectoryIdentity(renames[it] ?: it) }
        .count { (_, groupedNames) ->
            groupedNames
                .map { Normalizer.normalize(it.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT) }
                .distinct()
                .size > 1
        }
}

internal fun hasInvalidLocalGroupedImportName(names: List<String>): Boolean {
    return names.any { localMangaDirectoryName(it).isBlank() }
}

internal data class LocalGroupedImportTarget(
    val url: String,
    val exists: Boolean,
)

internal fun resolveLocalGroupedImportTarget(
    proposedName: String,
    existingUrls: List<String>,
): LocalGroupedImportTarget? {
    val proposedUrl = localMangaDirectoryName(proposedName)
    if (proposedUrl.isBlank()) return null
    existingUrls.firstOrNull { it == proposedUrl }?.let {
        return LocalGroupedImportTarget(it, exists = true)
    }
    val normalizedMatches = existingUrls
        .filter { localMangaDirectoryIdentity(it) == localMangaDirectoryIdentity(proposedUrl) }
        .distinct()
    return when (normalizedMatches.size) {
        0 -> LocalGroupedImportTarget(proposedUrl, exists = false)
        1 -> LocalGroupedImportTarget(normalizedMatches.single(), exists = true)
        else -> null
    }
}

/**
 * One picked source as the collection rules need it: what it is called, whether it is a folder,
 * and the first-level folders inside it that are themselves containers.
 *
 * Kept free of `Uri` and of the source itself so the rules below are plain decisions that can be
 * tested without a document provider.
 */
internal data class LocalImportSourceShape(
    val displayName: String,
    val isDirectory: Boolean,
    val groupNames: List<String>,
) {
    fun collectionKeys(): List<String> = if (isDirectory) groupNames.ifEmpty { listOf(displayName) } else emptyList()
}

/**
 * The collections a picked batch contributes, by the names they are to be created or reused under,
 * in order and de-duplicated.
 *
 * A folder *is* a collection: the reader picked it because it holds works, so its name is the
 * collection's name. Several folders picked together are therefore several collections, each named
 * after its own folder - the same rule that already named the author folders of a 根目录/作者/本子
 * layout.
 *
 * This used to depend on whether the folder's children were themselves containers, which left the
 * most ordinary case out: a folder whose contents are directly the works (archives, or one folder
 * per work) has no groups, so it fell through to a manual name - and several such folders were
 * merged into one collection instead of becoming one each.
 *
 * A file contributes no name: it is one chapter of a collection the reader names, so the picker's
 * file mode keeps its manual target, and a batch holding one keeps it for the whole batch.
 */
internal fun localImportCollectionNames(sources: List<LocalImportSourceShape>): List<String> {
    if (!isLocalCollectionImport(sources)) return emptyList()
    return sources
        .flatMap { it.collectionKeys() }
        .distinct()
}

/**
 * Whether a batch is imported as collections rather than into one manually named target.
 *
 * Decided by the whole batch rather than per source, because a batch is imported through one target
 * choice: a file among the picks means the reader is assembling chapters under a name of their own,
 * and the folders that came along join that one target exactly as they always have.
 */
internal fun isLocalCollectionImport(sources: List<LocalImportSourceShape>): Boolean {
    return sources.isNotEmpty() && sources.all { it.isDirectory }
}
