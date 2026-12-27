package tachiyomi.source.local

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalPageOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import logcat.LogPriority
import mihon.core.archive.PdfReader
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import mihon.core.archive.pdfReader
import nl.adaptivity.xmlutil.core.AndroidXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.lang.SearchTextNormalizer.containsSearch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.PageImageName
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.copyFromComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.core.metadata.tachiyomi.MangaDetails
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.storage.service.LocalSourceDirectoryEntryState
import tachiyomi.i18n.MR
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.image.isChapterCoverName
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LOCAL_SINGLE_CHAPTER_NAME
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.firstPageInReadingOrder
import tachiyomi.source.local.io.isSingleChapterEntryName
import tachiyomi.source.local.io.loosePages
import tachiyomi.source.local.metadata.fillMetadata
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import tachiyomi.domain.source.model.Source as DomainSource

class LocalChapterSyncScan internal constructor(
    val changedMangaUrls: Set<String>,
    val removedMangaUrls: Set<String>,
    val previousChapterFileNamesByMangaUrl: Map<String, Set<String>>,
    val chapterFileNamesByMangaUrl: Map<String, Set<String>>,
    val unavailableMangaUrls: Set<String>,
    internal val folderStates: Map<String, LocalChapterFolderState>,
    internal val observations: Map<String, LocalChapterObservation>,
    internal val baseUri: String?,
    internal val baseDirectoryLastModified: Long,
    internal val listingRevision: Long,
    val isRootReadable: Boolean,
    val isReliable: Boolean,
)

data class LocalChapterRefreshCommit(val changed: Boolean, val indexSaved: Boolean)

internal data class LocalChapterObservation(
    val snapshot: LocalSourceFileSystem.DirectorySnapshot,
    val state: LocalChapterFolderState,
    val latestModified: Long,
    val coverPage: UniFile?,
)

internal data class LocalChapterFolderState(
    val directoryLastModified: Long,
    val fingerprint: String,
    val chapterFileNames: Set<String>?,
    val singleChapterPageNames: Set<String> = emptySet(),
)

data class LocalListingSnapshot(
    val allUrls: List<String> = emptyList(),
    val latestUrls: List<String> = emptyList(),
    val chapterCounts: Map<String, Long> = emptyMap(),
    val isConfirmed: Boolean = false,
)

internal fun chapterFileSetChanged(
    existingChapterUrls: Collection<String>,
    currentChapterUrls: Set<String>,
    isAccessible: Boolean,
    isConfirmedEmpty: Boolean,
): Boolean {
    if (!isAccessible) return false
    if (currentChapterUrls.isEmpty() && existingChapterUrls.isNotEmpty() && !isConfirmedEmpty) return false
    return currentChapterUrls != existingChapterUrls.toSet()
}

private const val MAX_CONCURRENT_DIRECTORY_REMOVAL_CHECKS = 16

internal suspend fun confirmMissingLocalMangaDirectoriesGone(
    missingNames: Set<String>,
    directoryState: suspend (String) -> LocalSourceDirectoryEntryState,
): Boolean = coroutineScope {
    val semaphore = Semaphore(MAX_CONCURRENT_DIRECTORY_REMOVAL_CHECKS)
    missingNames.map { name ->
        async {
            semaphore.withPermit {
                runCatching { directoryState(name) == LocalSourceDirectoryEntryState.MISSING }
                    .getOrDefault(false)
            }
        }
    }.awaitAll().all { it }
}

class LocalSource(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val coverManager: LocalCoverManager,
) : Source, UnmeteredSource {

    private val json: Json by injectLazy()
    private val xml: XML by injectLazy()

    /**
     * Only consulted to enrich search with manually assigned chapter translated names. Lazy so the
     * source stays constructible before the database module is registered.
     */
    private val chapterRepository: ChapterRepository by injectLazy()

    /**
     * Only consulted to read import dates for the date sort, with the same degrade-to-empty
     * contract as [chapterRepository]: the listing itself always comes from the file system, so
     * a failed lookup falls back to a name-ordered listing rather than failing it.
     */
    private val mangaRepository: MangaRepository by injectLazy()

    @Volatile
    private var cachedListing: List<LocalMangaEntry>? = null

    private val listingSnapshotInternal = MutableStateFlow(LocalListingSnapshot())
    val listingSnapshot: StateFlow<LocalListingSnapshot> = listingSnapshotInternal

    /**
     * Counts the moments the listing is known to be out of date and has to be derived again.
     *
     * [invalidateListing] can only raise a flag: it is called from the import worker, which runs
     * outside any screen and cannot rebuild anything itself. A flag has no observer, so the browse
     * screen never learned that an import had finished - the new work stayed invisible until the
     * reader happened to tap a filter, which rebuilt the list for an unrelated reason. This flow is
     * what makes the same event visible: one tick per real change, collected by the screen that
     * derives the listing.
     *
     * Deliberately not derived from [listingSnapshot]: that snapshot is published on several paths
     * that are not changes (a cold-start read of the persisted index, a rebuild that produced the
     * same entries), and it only carries the two url lists - a chapter count or cover that changed
     * under an unchanged url set would not move it. Watching the snapshot would therefore both
     * rebuild on nothing and stay silent on some real changes.
     */
    private val listingRevisionInternal = MutableStateFlow(0L)
    val listingRevision: StateFlow<Long> = listingRevisionInternal

    private val libraryIndexRevision = MutableStateFlow(0L)

    /** Observe only committed private indexes; this path never calls getListing or scans storage. */
    fun observeCachedLibrarySnapshot(): Flow<LocalLibrarySnapshot> = combine(
        libraryIndexRevision,
        fileSystem.storageChanges.onStart { emit(Unit) },
    ) { _, _ -> getCachedLibrarySnapshot() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    /** Directory membership only; selecting a transfer target doesn't need chapter metadata. */
    suspend fun getCachedCollectionUrls(): Set<String>? = withIOContext {
        val baseUri = fileSystem.getCachedBaseDirectoryIdentityUri() ?: return@withIOContext null
        val urls = cachedListing?.takeIf { cachedListingBaseUri == baseUri }
            ?.mapTo(hashSetOf(), LocalMangaEntry::url)
            ?: loadListingIndex(baseUri)?.entries?.keys
        urls.takeIf { fileSystem.getCachedBaseDirectoryIdentityUri() == baseUri }
    }

    suspend fun getCachedLibrarySnapshot(): LocalLibrarySnapshot = withIOContext {
        val baseUri = fileSystem.getCachedBaseDirectoryIdentityUri()
            ?: return@withIOContext LocalLibrarySnapshot(null, null, emptyMap())
        run {
            val listing = cachedListing?.takeIf { cachedListingBaseUri == baseUri }
                ?: loadListingIndex(baseUri)?.toListingEntries()
                ?: return@run LocalLibrarySnapshot(baseUri, null, emptyMap())
            val sync = loadSyncIndex(requireCurrentVersion = true)?.takeIf { !it.legacy && it.baseUri == baseUri }
            val urls = buildMap {
                listing.forEach { entry ->
                    val folder = sync?.folders?.get(entry.url)
                    localLibraryChapterUrls(
                        mangaUrl = entry.url,
                        chapterCount = entry.chapterCount.toLong(),
                        listingModifiedAt = entry.lastModified,
                        indexedModifiedAt = folder?.directoryLastModified,
                        fileNames = folder?.chapterFileNames,
                    )?.let { put(entry.url, it) }
                }
            }
            if (fileSystem.getCachedBaseDirectoryIdentityUri() != baseUri) {
                return@run LocalLibrarySnapshot(null, null, emptyMap())
            }
            LocalLibrarySnapshot(
                baseUri = baseUri,
                chapterCounts = listing.associate { it.url to it.chapterCount.toLong() },
                chapterUrlsByMangaUrl = urls,
            )
        }
    }

    @Volatile
    private var cachedListingTime: Long = 0

    @Volatile
    private var activeBaseUri: String? = fileSystem.getBaseDirectoryIdentityUri()

    @Volatile
    private var cachedListingBaseUri: String? = activeBaseUri

    private val baseIdentityLock = Any()

    @Volatile
    private var cachedBaseDirLastModified: Long = -1

    @Volatile
    private var listingInvalidated = false

    @Volatile
    private var lastListingRefreshAttempt = 0L

    private val listingMutex = Mutex()

    @Volatile
    private var cachedBaseDirectorySnapshot: LocalSourceFileSystem.DirectorySnapshot? = null

    @Volatile
    private var cachedBaseDirectorySnapshotTime: Long = 0

    private val baseDirectorySnapshotMutex = Mutex()

    /**
     * Memoizes the fully derived page (filtered + sorted listing converted to [SManga]) for the
     * current listing snapshot and sort/query parameters. Building this for the whole library is
     * expensive and was repeated on every pager refresh and on every toolbar-count recomputation
     * even though the underlying listing hadn't changed. The memo is keyed by the listing
     * instance, so it follows the exact same lifetime as the listing cache itself and is
     * discarded automatically whenever the listing gets rebuilt or the sort/query changes.
     */
    @Volatile
    private var cachedDerivedListing: CachedDerivedListing? = null

    /**
     * URLs the browsing listings are narrowed to, or null when nothing narrows them.
     *
     * The local library screen sets this from its mark filter so the pager slices the already
     * filtered sequence instead of the whole library. Filtering after paging instead means a
     * selective filter can only be rediscovered by walking every page again: switching the
     * sort drops the loaded window back to the first page, so two marked entries out of five
     * hundred leave the grid empty and spinning until the walk happens to reach them.
     */
    @Volatile
    private var listingUrlFilter: Set<String>? = null

    @Volatile
    private var cachedChapterNames: Map<String, List<String>>? = null

    @Volatile
    private var cachedChapterNamesTime: Long = 0

    @Volatile
    private var cachedChapterNamesBaseDirLastModified: Long = -1

    @Volatile
    private var cachedChapterNamesBaseUri: String? = null

    private val chapterNamesMutex = Mutex()

    private val listingIndexFile: File by lazy {
        File(context.filesDir, "local_source_listing_index.json")
    }

    private val chapterIndexFile: File by lazy {
        File(context.filesDir, "local_source_chapter_index.json")
    }

    private val chapterNamesIndexFile: File by lazy {
        File(context.filesDir, "local_source_chapter_names_index.json")
    }

    private val chapterNamesIndexStore: LocalChapterNamesIndexStore by lazy {
        LocalChapterNamesIndexStore(
            fileProvider = { chapterNamesIndexFile },
            version = CHAPTER_NAMES_INDEX_VERSION,
        )
    }

    /**
     * Persisted record of each manga folder's mtime at the last chapter sync, so a change in one
     * folder can be detected and synced incrementally without rescanning the whole library.
     */
    private val syncIndexFile: File by lazy {
        File(context.filesDir, "local_source_sync_index.json")
    }

    @Volatile
    private var cachedChapterIndex: Map<String, ChapterIndex>? = null

    @Volatile
    private var cachedChapterIndexBaseUri: String? = null

    private val chapterIndexMutex = Mutex()
    private val chapterIndexBuildMutexes = Array(MAX_CONCURRENT_CHAPTER_INDEX_BUILDS) { Mutex() }
    private val chapterIndexScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var chapterIndexSaveJob: Job? = null
    private var chapterIndexDirty = false

    private val preferenceStore: PreferenceStore by injectLazy()

    private val orderByIndexPreference: Preference<Int> = preferenceStore.getInt(
        "local_source_order_by_index",
        0,
    )

    /**
     * Direction of the title and chapter-count orderings, which share this one slot.
     *
     * Ascending, so the title list reads A-to-Z. The date orderings no longer use it: each keeps its
     * own direction (see the browse screen's date slots), because sharing a slot meant the import
     * date could never be newest-first while the title list was A-to-Z, and a choice on one silently
     * became the other's.
     */
    private val orderByAscendingPreference: Preference<Boolean> = preferenceStore.getBoolean(
        "local_source_order_by_ascending",
        true,
    )

    /**
     * The only ordering of the local library. It is persisted directly by [setOrderBy] and read
     * back on every listing derivation, so there is no second copy to keep in sync.
     */
    val orderBySelection: Filter.Sort.Selection
        get() = Filter.Sort.Selection(orderByIndexPreference.get(), orderByAscendingPreference.get())

    /** Persists [index] and [ascending], skipping the writes when nothing actually changed. */
    fun setOrderBy(index: Int, ascending: Boolean) {
        setOrderByIndex(index)
        if (orderByAscendingPreference.get() != ascending) {
            orderByAscendingPreference.set(ascending)
        }
    }

    /**
     * Persists [index] alone, leaving the stored direction as it is.
     *
     * Used when the reader switches keys: the date orderings keep their own direction, so the
     * source's slot must not be rewritten on their behalf - doing so would carry the title list's
     * direction into the date keys and back again.
     */
    fun setOrderByIndex(index: Int) {
        if (orderByIndexPreference.get() != index) {
            orderByIndexPreference.set(index)
        }
    }

    /**
     * Narrows the browsing listings to [urls], or lifts the restriction when it is null.
     *
     * Applied while the listing is derived, so it only affects what the pager walks; it is not
     * a second filter and never changes which entries survive, which the caller still decides.
     */
    fun setListingUrlFilter(urls: Set<String>?) {
        if (listingUrlFilter == urls) return
        listingUrlFilter = urls
        cachedDerivedListing = null
    }

    private fun ensureBaseDirectoryIdentity(preferCached: Boolean = false) {
        val currentBaseUri = (if (preferCached) fileSystem.getCachedBaseDirectoryIdentityUri() else null)
            ?: fileSystem.getBaseDirectoryIdentityUri()
        if (activeBaseUri == currentBaseUri) return
        synchronized(baseIdentityLock) {
            if (activeBaseUri == currentBaseUri) return
            activeBaseUri = currentBaseUri
            cachedListing = null
            cachedListingBaseUri = currentBaseUri
            cachedListingTime = 0L
            cachedBaseDirLastModified = -1L
            cachedDerivedListing = null
            listingInvalidated = false
            lastListingRefreshAttempt = 0L
            cachedBaseDirectorySnapshot = null
            cachedBaseDirectorySnapshotTime = 0L
            listingSnapshotInternal.value = LocalListingSnapshot()
            libraryIndexRevision.update { it + 1 }
            cachedChapterNames = null
            cachedChapterNamesTime = 0L
            cachedChapterNamesBaseDirLastModified = -1L
            cachedChapterNamesBaseUri = currentBaseUri
            chapterIndexSaveJob?.cancel()
            chapterIndexSaveJob = null
            cachedChapterIndex = null
            cachedChapterIndexBaseUri = currentBaseUri
            chapterIndexDirty = false
        }
    }

    private suspend fun getListing(): List<LocalMangaEntry> = withIOContext {
        ensureBaseDirectoryIdentity(preferCached = true)
        val now = System.currentTimeMillis()

        // Age alone does not make a confirmed listing unusable. Only a known mutation or an
        // explicit refresh needs storage access.
        cachedListing?.takeIf { cachedListingBaseUri == activeBaseUri && !listingInvalidated }
            ?.let { return@withIOContext it }
        if (cachedListing == null && !listingInvalidated) {
            val baseUri = activeBaseUri
            val persisted = baseUri?.let(::loadListingIndex)
                ?.takeIf { it.entries.isNotEmpty() || it.confirmedEmpty }
                ?: recoverListingIndexFromChapterNames(baseUri, now)
            persisted?.let {
                val entries = it.toListingEntries()
                cachedListing = entries
                cachedListingBaseUri = baseUri
                publishListingSnapshot(entries)
                cachedListingTime = now
                cachedBaseDirLastModified = it.baseDirLastModified
                return@withIOContext entries
            }
        }

        cachedListing?.takeIf {
            listingInvalidated && now - lastListingRefreshAttempt < LISTING_RETRY_COOLDOWN.inWholeMilliseconds
        }?.let { return@withIOContext it }
        if (listingInvalidated) lastListingRefreshAttempt = now

        val snapshot = getBaseDirectorySnapshot()
        val baseUri = fileSystem.getBaseDirectoryIdentityUri()
        val baseDirLastModified = snapshot.lastModified

        val cached = cachedListing
        if (cached != null && isListingFresh(now, cachedListingTime, baseDirLastModified)) {
            // The cache has just been re-confirmed against the base directory, so whatever raised
            // the invalidation did not change the listing and there is nothing left to rebuild.
            // Clearing it here is what returns later reads to the age-only fast path above:
            // leaving it set sent every subsequent read past that path into this one, where it
            // paid a full directory walk to arrive at the same answer - an ordinary sort change
            // taking seconds to redraw once an import had raised the flag.
            listingInvalidated = false
            return@withIOContext cached
        }

        listingMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            val lockedCached = cachedListing
            if (lockedCached != null && isListingFresh(lockedNow, cachedListingTime, baseDirLastModified)) {
                // Same rule as the check above, kept for the same reason: a cache re-confirmed
                // against the base directory leaves nothing to rebuild, so the flag must not
                // outlive that answer. This branch is only reached when the cache changed under
                // the lock, so it is the rarer of the two, but a flag left raised here would cost
                // every later read a directory walk exactly as the other one did.
                listingInvalidated = false
                return@withLock lockedCached
            }

            // Cold start: reuse the persisted listing when the base directory hasn't changed,
            // so re-entering the local source is instant instead of rescanning every directory.
            val persisted = if (lockedCached == null) {
                loadListingIndex(baseUri)?.takeIf {
                    shouldReusePersistedListing(
                        isAccessible = snapshot.isAccessible,
                        hasEntries = it.entries.isNotEmpty(),
                        isFresh = it.isFresh(baseDirLastModified, lockedNow),
                    )
                }
            } else {
                null
            }
            if (persisted != null) {
                val entries = persisted.toListingEntries()
                cachedListing = entries
                cachedListingBaseUri = baseUri
                publishListingSnapshot(entries)
                cachedListingTime = lockedNow
                cachedBaseDirLastModified = baseDirLastModified
                // Same rule as the two checks above, but only when the index was accepted for its
                // freshness: that is a confirmed answer against the base directory, so the
                // invalidation in force when this read started is spent. The other way in is an
                // unreadable directory, which confirms nothing - the flag stays raised there so
                // the next read retries instead of trusting an unverified index for a full day.
                // This branch is the first read of a fresh process, which is exactly when an
                // import's raised flag would otherwise send every later read on a directory walk.
                if (snapshot.isAccessible && persisted.isFresh(baseDirLastModified, lockedNow)) {
                    listingInvalidated = false
                }
                return@withLock entries
            }

            if (!snapshot.isAccessible) {
                return@withLock lockedCached
                    ?: loadListingIndex(baseUri)?.toListingEntries()
                    ?: emptyList()
            }

            buildListing(snapshot.files, baseUri, lockedNow, baseDirLastModified)
        }
    }

    /**
     * Forces the next pager load to rebuild the listing after a confirmed directory change, and
     * ticks [listingRevision] so a screen already showing that listing derives it again without
     * waiting for the reader to touch a control.
     */
    fun invalidateListing() {
        listingInvalidated = true
        cachedDerivedListing = null
        lastListingRefreshAttempt = 0L
        cachedBaseDirectorySnapshot = null
        cachedBaseDirectorySnapshotTime = 0L
        fileSystem.invalidateDirectTreeListing()
        listingRevisionInternal.update { it + 1 }
    }

    suspend fun invalidateChapterMetadata(mangaUrl: String, chapterFileName: String) = withIOContext {
        chapterIndexMutex.withLock {
            ensureChapterIndexLoaded()
            val index = cachedChapterIndex.orEmpty()
            val work = index[mangaUrl] ?: return@withLock
            cachedChapterIndex = index + (
                mangaUrl to work.copy(
                    chapters = work.chapters.filterNot {
                        it.name == chapterFileName
                    },
                )
                )
            chapterIndexDirty = true
            scheduleChapterIndexSave()
        }
    }

    private suspend fun getBaseDirectorySnapshot(
        forceRefresh: Boolean = false,
    ): LocalSourceFileSystem.DirectorySnapshot {
        ensureBaseDirectoryIdentity()
        val now = System.currentTimeMillis()
        val cached = cachedBaseDirectorySnapshot
        if (!forceRefresh && cached != null && now - cachedBaseDirectorySnapshotTime < BASE_SNAPSHOT_CACHE_MILLIS) {
            return cached
        }

        return baseDirectorySnapshotMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            val lockedCached = cachedBaseDirectorySnapshot
            if (
                !forceRefresh &&
                lockedCached != null &&
                lockedNow - cachedBaseDirectorySnapshotTime < BASE_SNAPSHOT_CACHE_MILLIS
            ) {
                return@withLock lockedCached
            }

            readBaseDirectorySnapshot().also {
                cachedBaseDirectorySnapshot = it
                cachedBaseDirectorySnapshotTime = lockedNow
            }
        }
    }

    private suspend fun readBaseDirectorySnapshot(): LocalSourceFileSystem.DirectorySnapshot {
        var snapshot = fileSystem.getBaseDirectorySnapshot()
        for (retryDelay in EMPTY_DIRECTORY_RETRY_DELAYS) {
            if (!snapshot.isAccessible || snapshot.files.isNotEmpty()) return snapshot
            delay(retryDelay)
            snapshot = fileSystem.getBaseDirectorySnapshot()
        }

        return snapshot
    }

    /**
     * Updates the cover URI for a single manga in the in-memory and persisted listing caches.
     * This is intentionally narrow: cover edits rewrite a file inside the manga folder without
     * changing the base directory mtime, so the normal listing cache would otherwise keep the
     * old cover URI until the next full rescan.
     */
    suspend fun refreshMangaCover(mangaUrl: String, coverUri: String?) = withIOContext {
        listingMutex.withLock {
            cachedListing = cachedListing?.map { entry ->
                if (entry.url == mangaUrl) entry.copy(coverUri = coverUri) else entry
            }
            updatePersistedListingCover(mangaUrl, coverUri)
        }
    }

    /** Generates one collection cover during an explicit import, never during an ordinary listing read. */
    suspend fun ensureMangaCover(mangaUrl: String, chapterFileName: String): String? {
        val coverUri = withIOContext {
            coverManager.find(mangaUrl)?.uri?.toString()?.let { return@withIOContext it }
            val chapterFile = fileSystem.getMangaDirectory(mangaUrl)
                ?.findFile(chapterFileName)
                ?.takeIf(Archive::isChapterEntry)
                ?: return@withIOContext null
            generateMangaCover(mangaUrl, chapterFile)
        }
        if (coverUri != null) refreshMangaCover(mangaUrl, coverUri)
        return coverUri
    }

    private fun generateMangaCover(mangaUrl: String, chapterFile: UniFile): String? {
        val manga = SManga.create().apply {
            title = mangaUrl
            url = mangaUrl
        }
        return updateCover(manga) { Format.valueOf(chapterFile) }?.uri?.toString()
    }

    internal fun resolveScannedMangaCover(mangaUrl: String, observed: LocalChapterObservation): String? =
        coverManager.find(mangaUrl)?.uri?.toString()
            ?: observed.coverPage?.uri?.toString()
            ?: observed.snapshot.files
                .filter(Archive::isChapterEntry)
                .minWithOrNull { a, b ->
                    a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty())
                }?.let { generateMangaCover(mangaUrl, it) }

    /**
     * Rebuilds the shelf from the same reliable chapter scan used by manual refresh. This keeps
     * additions, deletions, empty folders, counts, and paging totals on one authoritative result
     * without doing a second full-library cover pass.
     */
    suspend fun commitChapterRefresh(
        scan: LocalChapterSyncScan,
        successfulMangaUrls: Set<String>,
        removedMangaUrls: Set<String>,
    ): LocalChapterRefreshCommit? = withIOContext {
        listingMutex.withLock {
            if (!isCurrentChapterScan(scan)) return@withLock null
            val baseUri = scan.baseUri ?: return@withLock null
            val index = loadListingIndex(baseUri)
                ?: recoverListingIndexFromChapterNames(baseUri, System.currentTimeMillis())
            val entries = index?.entries.orEmpty().toMutableMap()
            removedMangaUrls.forEach(entries::remove)
            for (name in successfulMangaUrls) {
                val observed = scan.observations.getValue(name)
                entries[name] = observedListingEntry(name, observed, entries[name])
            }
            if (!isCurrentChapterScan(scan)) return@withLock null
            val now = System.currentTimeMillis()
            val updated = ListingIndex(
                baseUri = baseUri,
                entries = entries,
                baseDirLastModified = scan.baseDirectoryLastModified,
                builtAt = now,
                confirmedEmpty = entries.isEmpty() && scan.unavailableMangaUrls.isEmpty() &&
                    successfulMangaUrls == scan.changedMangaUrls && removedMangaUrls == scan.removedMangaUrls,
            )
            val wasConfirmedEmpty = index?.confirmedEmpty ?: (
                listingSnapshot.value.isConfirmed &&
                    listingSnapshot.value.allUrls.isEmpty()
                )
            val listingChanged = entries != index?.entries.orEmpty() || updated.confirmedEmpty != wasConfirmedEmpty
            if (listingChanged && (index != null || entries.isNotEmpty())) {
                if (!saveListingIndex(updated, notify = false)) return@withLock null
            }
            val indexSaved = markChaptersSynced(scan, successfulMangaUrls, removedMangaUrls)
            if (listingChanged || cachedListing == null) {
                val listing = updated.toListingEntries()
                cachedListing = listing
                cachedListingBaseUri = baseUri
                cachedListingTime = now
                cachedBaseDirLastModified = scan.baseDirectoryLastModified
                cachedDerivedListing = null
                listingInvalidated = false
                publishListingSnapshot(listing, confirmed = listing.isNotEmpty() || updated.confirmedEmpty)
            } else {
                libraryIndexRevision.update { it + 1 }
            }
            LocalChapterRefreshCommit(listingChanged || successfulMangaUrls.isNotEmpty(), indexSaved)
        }
    }

    private fun observedListingEntry(
        name: String,
        observed: LocalChapterObservation,
        previous: ListingIndexEntry?,
    ): ListingIndexEntry = ListingIndexEntry(
        dirLastModified = observed.state.directoryLastModified,
        coverUri = if (previous?.coverUri != null &&
            previous.dirLastModified == observed.state.directoryLastModified &&
            observed.coverPage == null
        ) {
            previous.coverUri
        } else {
            resolveScannedMangaCover(name, observed)
        },
        chapterCount = observed.state.chapterFileNames.orEmpty().size,
        latestChapterModified = observed.latestModified,
        coverLookedUp = true,
    )

    /** Reconcile only the directories an in-app operation changed. */
    suspend fun refreshMutatedWorks(mangaUrls: Set<String>) = withIOContext {
        if (mangaUrls.isEmpty()) return@withIOContext
        fileSystem.invalidateDirectTreeListing()
        ensureBaseDirectoryIdentity(preferCached = true)
        val baseUri = activeBaseUri ?: return@withIOContext
        val revision = listingRevision.value
        val index =
            loadListingIndex(baseUri) ?: recoverListingIndexFromChapterNames(baseUri, System.currentTimeMillis())
        if (index == null) {
            invalidateListing()
            return@withIOContext
        }
        val syncIndex = loadSyncIndex()?.takeIf { it.baseUri == baseUri }
        val names = loadPersistedChapterNamesIndex()
        val observed = mangaUrls.mapNotNull { url ->
            val dir = fileSystem.getMangaDirectory(url) ?: return@mapNotNull null
            val prior = syncIndex?.folders?.get(url)
            val current = observeChapterFolder(
                directory = dir,
                modified = dir.lastModified(),
                knownNames = prior?.chapterFileNames ?: names[url].orEmpty(),
                previouslyPopulated = (index.entries[url]?.chapterCount ?: 0) > 0,
                fresh = true,
                lastKnownSinglePages = prior?.singleChapterPageNames.orEmpty(),
            ) ?: return@mapNotNull null
            url to current
        }.toMap()
        if (observed.isEmpty()) return@withIOContext
        val updated = listingMutex.withLock {
            if (revision != listingRevision.value || baseUri != fileSystem.getCachedBaseDirectoryIdentityUri()) {
                return@withLock false
            }
            val latest = loadListingIndex(baseUri) ?: index
            val entries = latest.entries.toMutableMap()
            observed.forEach { (url, work) -> entries[url] = observedListingEntry(url, work, entries[url]) }
            val updated = latest.copy(entries = entries, confirmedEmpty = false)
            saveListingIndex(updated, notify = false)
            val listing = updated.toListingEntries()
            cachedListing = listing
            cachedListingBaseUri = baseUri
            cachedDerivedListing = null
            publishListingSnapshot(listing)
            listingRevisionInternal.update { it + 1 }
            true
        }
        if (updated) {
            updateMutatedChapterNames(
                baseUri,
                observed.mapValues { (_, observation) ->
                    expandSearchableChapterNames(observation.state.chapterFileNames.orEmpty())
                },
            )
            val currentSync = loadSyncIndex()?.takeIf { it.baseUri == baseUri }
            if (currentSync != null) {
                val mergedFolders = currentSync.folders.toMutableMap()
                observed.forEach { (url, observation) -> mergedFolders[url] = observation.state }
                saveSyncIndex(currentSync.copy(folders = mergedFolders))
            }
        }
    }

    fun isCurrentChapterScan(scan: LocalChapterSyncScan): Boolean =
        scan.isReliable && scan.baseUri == fileSystem.getCachedBaseDirectoryIdentityUri() &&
            scan.listingRevision == listingRevision.value

    suspend fun getScannedMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        scan: LocalChapterSyncScan,
    ): SMangaUpdate {
        check(isCurrentChapterScan(scan)) { "Local library changed during refresh" }
        val observation = scan.observations.getValue(manga.url)
        val missing =
            chapters.map { it.url.removePrefix("${manga.url}/") } - observation.state.chapterFileNames.orEmpty()
        if (missing.isNotEmpty()) {
            val directory = checkNotNull(observation.snapshot.directory)
            val lookup = fileSystem.createChapterEntryStateLookup(directory)
            check(
                scan.unavailableMangaUrls.isEmpty() && missing.all {
                    if (isSingleChapterEntryName(it)) {
                        observation.state.chapterFileNames.orEmpty().isNotEmpty() ||
                            observation.snapshot.isConfirmedEmpty
                    } else if (it.contains('/')) {
                        fileSystem.resolveRelativeEntryState(directory, it) ==
                            LocalSourceDirectoryEntryState.MISSING
                    } else {
                        lookup(it) == LocalSourceDirectoryEntryState.MISSING
                    }
                },
            ) { "Cannot confirm missing local chapters" }
        }
        return SMangaUpdate(manga, getChapterList(manga, chapters, observation.snapshot))
    }

    private fun ListingIndex.toListingEntries(): List<LocalMangaEntry> {
        return entries.map { (name, entry) ->
            LocalMangaEntry(
                title = name,
                url = name,
                lastModified = entry.dirLastModified,
                latestChapterModified = entry.latestChapterModified,
                coverUri = entry.coverUri,
                chapterCount = entry.chapterCount,
            )
        }
    }

    private fun isListingFresh(now: Long, cachedTime: Long, baseDirLastModified: Long): Boolean {
        // If the base directory mtime can't be determined, fall back to a short TTL so we
        // never rescan on every read.
        if (baseDirLastModified < 0) {
            return now - cachedTime < LISTING_CACHE_TTL.inWholeMilliseconds
        }
        // Otherwise trust the cache while the base directory itself is unchanged. Stating the
        // directory on every read is cheap, so manga added/removed/renamed while the app is
        // running show up without a manual refresh. Use the long max age (not the short TTL):
        // a full rescan over a large library (thousands of folders) is expensive, and chapter
        // files added/removed inside an existing manga folder are picked up via the per-manga
        // chapter cache / the "refresh all chapters" action instead of a full listing rescan.
        return cachedBaseDirLastModified >= 0 &&
            cachedBaseDirLastModified == baseDirLastModified &&
            now - cachedTime < LISTING_MAX_AGE.inWholeMilliseconds
    }

    private fun ListingIndex.isFresh(baseDirLastModified: Long, now: Long): Boolean {
        if (baseDirLastModified < 0 || baseDirLastModified != this.baseDirLastModified) return false
        return now - builtAt in 0 until LISTING_MAX_AGE.inWholeMilliseconds
    }

    private suspend fun buildListing(
        baseFiles: List<UniFile>,
        baseUri: String?,
        now: Long,
        baseDirLastModified: Long,
    ): List<LocalMangaEntry> {
        val index = if (baseUri != null) loadListingIndex(baseUri) else null
        val persistedChapterNames = loadPersistedChapterNamesIndex()

        val dirs = baseFiles
            .filter { entry ->
                runCatching {
                    entry.isDirectory && !entry.name.isNullOrBlank() && !entry.name.orEmpty().startsWith('.')
                }.getOrDefault(false)
            }
            .distinctBy { runCatching { it.name }.getOrNull() }

        if (
            shouldReuseListingAfterUnexpectedEmptyScan(
                scannedDirectoryCount = dirs.size,
                persistedEntryCount = index?.entries?.size ?: 0,
            )
        ) {
            val entries = index!!.toListingEntries()
            cachedListing = entries
            cachedListingBaseUri = baseUri
            publishListingSnapshot(entries)
            cachedListingTime = now
            cachedBaseDirLastModified = baseDirLastModified
            listingInvalidated = false
            return entries
        }

        val coverLookups = Semaphore(MAX_CONCURRENT_COVER_LOOKUPS)
        val results = coroutineScope {
            dirs.map { dir ->
                async {
                    coverLookups.withPermit {
                        val name = runCatching { dir.name.orEmpty() }.getOrDefault("")
                        if (name.isBlank()) return@withPermit null
                        val indexed = index?.entries?.get(name)
                        try {
                            val dirLastModified = dir.lastModified()
                            val directoryMetadataUnchanged =
                                indexed != null && indexed.dirLastModified == dirLastModified
                            // A folder-level single work takes its cover from its own pages, so an
                            // entry saved before that rule existed carries no cover decision at all.
                            // Those are measured once and the answer is stored: reusing the blank one
                            // would leave the card empty until something else touched the folder.
                            val coverLookedUp = directoryMetadataUnchanged && indexed.coverLookedUp
                            val coverUri = if (coverLookedUp) {
                                indexed.coverUri
                            } else {
                                coverManager.find(name)?.uri?.toString()
                            }
                            val reusesIndexedStats = directoryMetadataUnchanged &&
                                coverLookedUp &&
                                indexed.chapterCount >= 0 &&
                                (indexed.chapterCount == 0 || indexed.latestChapterModified > 0)
                            val indexedEntry = indexed
                            val measuredChapterStats = if (reusesIndexedStats && indexedEntry != null) {
                                ChapterListingStats(indexedEntry.chapterCount, indexedEntry.latestChapterModified)
                            } else {
                                val snapshot = fileSystem.getDirectorySnapshot(dir)
                                if (!snapshot.isAccessible) return@withPermit indexed?.let { name to it }
                                getChapterListingStats(dir, persistedChapterNames[name].orEmpty(), snapshot.files)
                            }
                            val chapterStats = measuredChapterStats.copy(
                                count = resolvedLocalChapterCount(
                                    scannedChapterFiles = null,
                                    measuredChapterCount = measuredChapterStats.count,
                                    previousConfirmedChapterCount = indexed?.chapterCount,
                                ),
                                latestModified = if (
                                    measuredChapterStats.count == 0 &&
                                    indexed?.chapterCount?.let { it > 0 } == true
                                ) {
                                    indexed.latestChapterModified
                                } else {
                                    measuredChapterStats.latestModified
                                },
                            )
                            name to ListingIndexEntry(
                                dirLastModified = dirLastModified,
                                coverUri = coverUri ?: measuredChapterStats.coverPage?.uri?.toString(),
                                // Every entry this build writes has had its cover decided, one way or
                                // the other; only entries from before the page-cover rule say false.
                                coverLookedUp = true,
                                chapterCount = chapterStats.count,
                                latestChapterModified = chapterStats.latestModified,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            logcat(LogPriority.WARN, e) {
                                "Skipping unreadable local manga directory during listing scan: $name"
                            }
                            indexed?.let { name to it }
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        // Only an explicit reconciliation can confirm a previously indexed directory is gone.
        val knownResults = index?.entries.orEmpty() + results
        val entries = knownResults.map { (name, indexed) ->
            LocalMangaEntry(
                title = name,
                url = name,
                lastModified = indexed.dirLastModified,
                latestChapterModified = indexed.latestChapterModified,
                coverUri = indexed.coverUri,
                chapterCount = indexed.chapterCount,
            )
        }

        if (dirs.isEmpty()) {
            logcat(LogPriority.WARN) {
                "Local listing scan found no manga directories " +
                    "(baseEntries=${baseFiles.size}, persistedEntries=${index?.entries?.size ?: 0})"
            }
        }

        if (
            baseUri != null &&
            shouldPersistListingAfterScan(
                scannedEntryCount = knownResults.size,
                persistedEntryCount = index?.entries?.size ?: 0,
            )
        ) {
            saveListingIndex(
                ListingIndex(
                    baseUri = baseUri,
                    entries = knownResults,
                    baseDirLastModified = baseDirLastModified,
                    builtAt = now,
                ),
            )
        }

        cachedListing = entries
        cachedListingBaseUri = baseUri
        cachedDerivedListing = null
        publishListingSnapshot(entries, confirmed = entries.isNotEmpty())
        cachedListingTime = now
        cachedBaseDirLastModified = baseDirLastModified
        listingInvalidated = false
        return entries
    }

    private fun publishListingSnapshot(entries: List<LocalMangaEntry>, confirmed: Boolean = true) {
        libraryIndexRevision.update { it + 1 }
        val latestLimit = System.currentTimeMillis() - LATEST_THRESHOLD
        listingSnapshotInternal.value = LocalListingSnapshot(
            allUrls = entries.map(LocalMangaEntry::url),
            latestUrls = entries.filter { it.latestChapterModified >= latestLimit }.map(LocalMangaEntry::url),
            chapterCounts = entries.associate { it.url to it.chapterCount.toLong() },
            isConfirmed = confirmed,
        )
    }

    private fun updatePersistedListingCover(mangaUrl: String, coverUri: String?) {
        val index = loadListingIndex() ?: return
        val entry = index.entries[mangaUrl] ?: return
        val updated = index.copy(
            entries = index.entries + (mangaUrl to entry.copy(coverUri = coverUri)),
        )
        saveListingIndex(updated)
    }

    /**
     * Drops a manga from the listing right after its directory was deleted from disk.
     *
     * Only touches the persisted index and the in-memory listing, so no rescan happens. The
     * directory signature preference is deliberately left untouched so the existing change
     * detection on the library screen still sees this as a directory change.
     *
     * The tick is unconditional: it is what tells a screen already showing the listing that the
     * card it still holds is gone, which a new snapshot alone does not do - the pages on screen
     * were sliced from the previous listing and no snapshot change re-slices them.
     */
    suspend fun removeListingEntry(mangaUrl: String) = withIOContext {
        listingMutex.withLock {
            loadListingIndex()?.let { index ->
                if (index.entries.containsKey(mangaUrl)) {
                    saveListingIndex(index.copy(entries = index.entries - mangaUrl))
                }
            }
            val updated = cachedListing?.filterNot { it.url == mangaUrl }
            if (updated != null && updated.size != cachedListing?.size) {
                cachedListing = updated
                cachedDerivedListing = null
                publishListingSnapshot(updated)
            }
        }
        forgetChapterNamesEntry(mangaUrl)
        fileSystem.invalidateDirectTreeListing()
        listingRevisionInternal.update { it + 1 }
    }

    /**
     * Drops [mangaUrl] from the chapter-name index as well as the listing index.
     *
     * The listing index is not the only record of a work: when it is missing or older than
     * [LISTING_MAX_AGE], the listing is recovered from the chapter-name index, and an entry left
     * there brings a deleted card back on a later cold start - the removal looks like it worked
     * until the app is reopened. Both copies go, so "deleted" stays deleted.
     *
     * The chapter-name lookup receives its listing before taking the chapter-name lock.
     */
    private suspend fun forgetChapterNamesEntry(mangaUrl: String) {
        val baseUri = fileSystem.getBaseDirectoryIdentityUri() ?: return
        updateMutatedChapterNames(baseUri, emptyMap(), setOf(mangaUrl))
    }

    private suspend fun updateMutatedChapterNames(
        baseUri: String,
        changed: Map<String, List<String>>,
        removed: Set<String> = emptySet(),
    ) {
        chapterNamesMutex.withLock {
            if (baseUri != fileSystem.getBaseDirectoryIdentityUri()) return@withLock
            val now = System.currentTimeMillis()
            val index = loadPersistedChapterNamesIndex().mapValues { (_, names) -> names.toList() } - removed + changed
            val baseDirLastModified = fileSystem.getBaseDirectory()?.lastModified() ?: -1L
            saveChapterNamesIndex(index, baseUri, baseDirLastModified, now)
            cachedChapterNames = index
            cachedChapterNamesTime = now
            cachedChapterNamesBaseDirLastModified = baseDirLastModified
            cachedChapterNamesBaseUri = baseUri
        }
    }

    private data class ListingIndex(
        val baseUri: String,
        val entries: Map<String, ListingIndexEntry>,
        val baseDirLastModified: Long,
        val builtAt: Long,
        val confirmedEmpty: Boolean = false,
    )

    private data class ListingIndexEntry(
        val dirLastModified: Long,
        val coverUri: String?,
        val chapterCount: Int,
        val latestChapterModified: Long,
        /**
         * Whether this entry's cover has been decided by a build that knows a folder-level single
         * work takes its cover from its own pages. Entries saved before that rule say false, and
         * are measured once more so their card does not stay blank until the folder changes.
         */
        val coverLookedUp: Boolean = false,
    )

    private fun loadListingIndex(expectedBaseUri: String? = null): ListingIndex? {
        return try {
            if (!listingIndexFile.exists()) return null
            val root = JSONObject(listingIndexFile.readText())
            val version = root.optInt("version", -1)
            if (version != LISTING_INDEX_VERSION && version != LEGACY_TOP_LEVEL_COUNT_INDEX_VERSION) return null
            val baseUri = root.optString("baseUri")
            if (expectedBaseUri != null && baseUri != expectedBaseUri) return null
            val persistedNames = if (version == LEGACY_TOP_LEVEL_COUNT_INDEX_VERSION && baseUri.isNotEmpty()) {
                chapterNamesIndexStore.readSnapshot(baseUri)?.manga.orEmpty()
            } else {
                emptyMap()
            }
            val entries = mutableMapOf<String, ListingIndexEntry>()
            val array = root.optJSONArray("entries") ?: return null
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val name = item.optString("name")
                if (name.isEmpty()) continue
                val storedCount = item.optInt("chapterCount", -1)
                val migratedCount = persistedNames[name]?.size?.takeIf { it > 0 } ?: storedCount
                entries[name] = ListingIndexEntry(
                    dirLastModified = item.optLong("dirLastModified", 0L),
                    coverUri = item.optString("coverUri").takeIf { it.isNotEmpty() },
                    chapterCount = migratedCount,
                    latestChapterModified = item.optLong("latestChapterModified", 0L),
                    coverLookedUp = item.optBoolean("coverLookedUp", false),
                )
            }
            ListingIndex(
                baseUri = baseUri,
                entries = entries,
                baseDirLastModified = root.optLong("baseDirLastModified", -1L),
                builtAt = root.optLong("builtAt", 0L),
                confirmedEmpty = root.optBoolean("confirmedEmpty", false),
            ).also { loaded ->
                if (version == LEGACY_TOP_LEVEL_COUNT_INDEX_VERSION) {
                    saveListingIndex(loaded, notify = false)
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to load local source listing index" }
            null
        }
    }

    /**
     * Repairs an empty listing index from the older chapter-name index. This path is intentionally
     * metadata-only: it avoids touching thousands of SAF directories and keeps existing database
     * covers intact until a later healthy directory scan refreshes the full listing.
     */
    private fun recoverListingIndexFromChapterNames(baseUri: String?, now: Long): ListingIndex? {
        if (baseUri.isNullOrEmpty()) return null
        val snapshot = chapterNamesIndexStore.readSnapshot(baseUri) ?: return null
        val entries = buildMap {
            snapshot.manga.forEach { (url, names) ->
                if (url.isNotEmpty()) {
                    put(
                        url,
                        ListingIndexEntry(
                            dirLastModified = 0L,
                            coverUri = null,
                            chapterCount = names.size,
                            latestChapterModified = 0L,
                        ),
                    )
                }
            }
        }
        if (entries.isEmpty()) return null
        return ListingIndex(
            baseUri = baseUri,
            entries = entries,
            baseDirLastModified = snapshot.baseDirLastModified,
            builtAt = now,
        ).also { saveListingIndex(it) }
    }

    private fun saveListingIndex(index: ListingIndex, notify: Boolean = true): Boolean {
        return try {
            val array = JSONArray()
            index.entries.forEach { (name, entry) ->
                array.put(
                    JSONObject()
                        .put("name", name)
                        .put("dirLastModified", entry.dirLastModified)
                        .put("coverUri", entry.coverUri.orEmpty())
                        .put("coverLookedUp", entry.coverLookedUp)
                        .put("chapterCount", entry.chapterCount)
                        .put("latestChapterModified", entry.latestChapterModified),
                )
            }
            val root = JSONObject()
                .put("version", LISTING_INDEX_VERSION)
                .put("baseUri", index.baseUri)
                .put("baseDirLastModified", index.baseDirLastModified)
                .put("confirmedEmpty", index.confirmedEmpty)
                .put("builtAt", index.builtAt)
                .put("entries", array)

            writeLocalIndexAtomically(listingIndexFile, root.toString())
            if (notify) libraryIndexRevision.update { it + 1 }
            true
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to save local source listing index" }
            false
        }
    }

    private data class LocalMangaEntry(
        val title: String,
        val url: String,
        val lastModified: Long,
        val latestChapterModified: Long,
        val coverUri: String?,
        val chapterCount: Int,
    )

    private data class CachedDerivedListing(
        val listing: List<LocalMangaEntry>,
        val query: String,
        val orderByIndex: Int,
        val ascending: Boolean,
        val latestWindow: Boolean,
        val urlFilter: Set<String>?,
        val chapterNames: Map<String, List<String>>,
        val translatedNames: Map<String, List<String>>,
        val mangas: List<SManga>,
    )

    override val name: String = context.stringResource(MR.strings.local_source)

    override val id: Long = ID

    override val lang: String = "other"

    override fun toString() = name

    override val supportsLatest: Boolean = true

    // Browse related
    override suspend fun getPopularManga(page: Int): MangasPage {
        return getSearchMangaInternal(page, "", latestWindow = false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        return getSearchMangaInternal(page, "", latestWindow = true)
    }

    // The local source has no filters of its own: ordering is [orderBySelection], kept apart from
    // the filter list so there is only one place that decides the sequence.
    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        return getSearchMangaInternal(page, query, latestWindow = false)
    }

    suspend fun getPopularMangaUrls(): List<String> {
        return getSearchMangaList("", latestWindow = false).map(SManga::url)
    }

    suspend fun getLatestMangaUrls(): List<String> {
        return getSearchMangaList("", latestWindow = true).map(SManga::url)
    }

    suspend fun getSearchMangaUrls(query: String): List<String> {
        return getSearchMangaList(query, latestWindow = false).map(SManga::url)
    }

    /**
     * The whole listing at once, in the same order the paged calls serve it.
     *
     * The listing is derived in full before any page is sliced out of it, so serving it page by
     * page only ever re-slices a list that already exists - and the slicing is what makes the list
     * reach the screen in installments: a page arrives, the list grows, and a reader who is part
     * way down is moved by the change. Handing the complete list over instead lets the screen show
     * a list that is finished from the start.
     *
     * Deliberately NOT narrowed by [setListingUrlFilter]. That narrowing exists so a pager walks
     * only the matches instead of every page of the library, and it is applied from a different
     * coroutine than the one that renders the list - so a whole-listing caller could read it
     * before it was set and derive the previous filter's list, showing that and then correcting
     * itself. A whole listing applies the same reading and mark filters to every entry as it maps
     * them anyway, so narrowing here buys nothing and costs that race. The order does still apply:
     * it is what decides the sequence.
     */
    suspend fun getWholeListing(latestWindow: Boolean): List<SManga> {
        return getSearchMangaList("", latestWindow, narrowToFilter = false)
    }

    /**
     * Returns a map of manga url to its chapter file names (without extensions).
     * Used to find a manga by searching for a chapter name. Cached like the
     * listing so repeated paging loads don't rescan directories.
     */
    private suspend fun getChapterNamesIndex(
        listing: List<LocalMangaEntry>,
    ): Map<String, List<String>> = withIOContext {
        val now = System.currentTimeMillis()
        val cached = cachedChapterNames
        if (cached != null && chapterNamesIndexFresh(now)) {
            return@withIOContext cached
        }
        chapterNamesMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            val lockedCached = cachedChapterNames
            if (lockedCached != null && chapterNamesIndexFresh(lockedNow)) {
                return@withLock lockedCached
            }

            // Cold start: reuse the persisted index when the base directory hasn't changed, so
            // the first search after launching the app doesn't rescan every manga directory.
            val baseDirectory = fileSystem.getBaseDirectory()
            val baseUri = fileSystem.getBaseDirectoryIdentityUri()
            val baseDirLastModified = baseDirectory?.lastModified() ?: -1L
            // Even when the in-memory copy went stale, the persisted index is cheap to read
            // back, so only rescan directories when the base directory actually changed.
            val persisted = loadChapterNamesIndex(baseUri, baseDirLastModified, lockedNow)
            if (persisted != null) {
                cachedChapterNames = persisted
                cachedChapterNamesTime = lockedNow
                cachedChapterNamesBaseDirLastModified = baseDirLastModified
                cachedChapterNamesBaseUri = baseUri
                return@withLock persisted
            }

            val previous = lockedCached?.takeIf { cachedChapterNamesBaseUri == baseUri }
                ?: loadPersistedChapterNamesIndex().mapValues { (_, names) -> names.toList() }
            val sync = loadSyncIndex(requireCurrentVersion = true)?.takeIf {
                baseUri != null && it.baseUri == baseUri &&
                    baseDirLastModified >= 0 && it.baseDirectoryLastModified == baseDirLastModified
            }
            val semaphore = Semaphore(MAX_CONCURRENT_CHAPTER_NAME_LOOKUPS)
            val scanned = coroutineScope {
                listing.map { entry ->
                    async {
                        val url = entry.url
                        val folder = sync?.folders?.get(url)?.takeUnless { url in sync.pending }
                        val indexedNames = localLibraryChapterFileNames(
                            chapterCount = entry.chapterCount.toLong(),
                            listingModifiedAt = entry.lastModified,
                            indexedModifiedAt = folder?.directoryLastModified,
                            fileNames = folder?.chapterFileNames,
                        )
                        val names = if (indexedNames != null) {
                            expandSearchableChapterNames(indexedNames.filterNot(::isSingleChapterEntryName))
                        } else if (baseDirLastModified < 0) {
                            previous[url]
                        } else {
                            semaphore.withPermit {
                                val snapshot = try {
                                    fileSystem.getMangaDirectorySnapshot(url)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    logcat(LogPriority.WARN, e) { "Failed to read local chapter names for $url" }
                                    return@withPermit previous[url]
                                }
                                val entries = chapterEntriesOf(snapshot.files, fresh = true)
                                if (snapshot.isAccessible && entries.count > 0 && entries.count >= entry.chapterCount) {
                                    expandSearchableChapterNames(
                                        entries.chapterFileNames.filterNot(::isSingleChapterEntryName),
                                    )
                                } else {
                                    // A transient empty or partial provider response cannot erase known names.
                                    previous[url]?.takeUnless { snapshot.isConfirmedEmpty && entry.chapterCount == 0 }
                                }
                            }
                        }
                        names?.let { url to it }
                    }
                }.awaitAll().filterNotNull()
            }
            val index = scanned.toMap()
            if (baseUri != activeBaseUri || listing !== cachedListing) return@withLock index
            cachedChapterNames = index
            cachedChapterNamesTime = lockedNow
            cachedChapterNamesBaseDirLastModified = baseDirLastModified
            cachedChapterNamesBaseUri = baseUri
            saveChapterNamesIndex(index, baseUri, baseDirLastModified, lockedNow)
            index
        }
    }

    /**
     * Returns the manually assigned Chinese translated names (中文译名) of local chapters, keyed by
     * manga url - the same url used by the listing and by [getChapterNamesIndex], so all three
     * sources of a match line up.
     *
     * The database is an enhancement here, not the source of truth: the listing itself always comes
     * from the file system, so a failed lookup degrades to matching on file names alone rather than
     * failing the search.
     */
    private suspend fun getTranslatedNamesIndex(): Map<String, List<String>>? {
        return try {
            chapterRepository.getTranslatedNamesBySourceId(ID)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to load local source translated names" }
            null
        }
    }

    /**
     * Whether the in-memory chapter names index is still usable. Falls back to the short TTL
     * when the base directory mtime can't be determined; otherwise trusts the index only while
     * the base directory is unchanged, so manga added/removed/renamed on disk are picked up by
     * chapter-name search without a manual refresh.
     */
    private fun chapterNamesIndexFresh(now: Long): Boolean {
        if (cachedChapterNamesBaseUri != fileSystem.getBaseDirectoryIdentityUri()) return false
        val baseDirLastModified = fileSystem.getBaseDirectory()?.lastModified() ?: -1L
        if (baseDirLastModified < 0) {
            return now - cachedChapterNamesTime < LISTING_CACHE_TTL.inWholeMilliseconds
        }
        return cachedChapterNamesBaseDirLastModified >= 0 &&
            cachedChapterNamesBaseDirLastModified == baseDirLastModified &&
            now - cachedChapterNamesTime < LISTING_MAX_AGE.inWholeMilliseconds
    }

    private fun loadChapterNamesIndex(
        baseUri: String?,
        baseDirLastModified: Long,
        now: Long,
    ): Map<String, List<String>>? {
        return chapterNamesIndexStore.readFresh(
            expectedBaseUri = baseUri,
            expectedBaseDirLastModified = baseDirLastModified,
            now = now,
            maxAgeMillis = LISTING_MAX_AGE.inWholeMilliseconds,
        )
    }

    private fun saveChapterNamesIndex(
        index: Map<String, List<String>>,
        baseUri: String?,
        baseDirLastModified: Long,
        now: Long,
    ) {
        chapterNamesIndexStore.save(
            index = index,
            baseUri = baseUri,
            baseDirLastModified = baseDirLastModified,
            now = now,
        )
    }

    private suspend fun getSearchMangaInternal(
        page: Int,
        query: String,
        latestWindow: Boolean,
    ): MangasPage {
        val derived = getSearchMangaList(query, latestWindow)
        val result = derived.localPage(page, PAGE_SIZE)
        return MangasPage(result.items, result.hasNextPage).apply {
            itemsBefore = result.itemsBefore
            itemsAfter = result.itemsAfter
        }
    }

    /**
     * Derives the listing in full.
     *
     * [narrowToFilter] applies the caller's pushed-down mark/reading narrowing, which is how a
     * pager avoids walking pages that cannot match. A caller that renders the whole listing at once
     * passes false: it filters every entry itself, and reading the narrowing could race the
     * coroutine that sets it. It is part of the memo key either way, since the two produce
     * different lists.
     */
    private suspend fun getSearchMangaList(
        query: String,
        latestWindow: Boolean,
        narrowToFilter: Boolean = true,
    ): List<SManga> = withIOContext {
        val orderByIndex = orderByIndexPreference.get()
        val ascending = orderByAscendingPreference.get()

        val lastModifiedLimit = if (latestWindow) {
            System.currentTimeMillis() - LATEST_THRESHOLD
        } else {
            0L
        }

        // Only the browsing listings are narrowed: they are the ones served with a blank query.
        // A search already defines its own result set, and the same source also answers global
        // search and smart search, which must never see a filter one screen happens to use.
        // Only the paged callers narrow: they walk the listing and benefit from skipping entries
        // that cannot match. A whole-listing caller filters every entry itself, so it asks for the
        // unnarrowed listing - see [getWholeListing].
        val urlFilter = listingUrlFilter
            ?.takeIf { narrowToFilter && query.isBlank() }
        val allEntries = getListing()
        val chapterNames = if (query.isBlank()) emptyMap() else getChapterNamesIndex(allEntries)
        val translatedNames = if (query.isBlank()) emptyMap() else getTranslatedNamesIndex()

        // Reuse the previously derived page when nothing that feeds it changed. The listing
        // instance is compared by identity on purpose: `getListing()` keeps returning the same
        // cached instance until a rebuild, so this memo lives exactly as long as the listing
        // cache and is invalidated together with it.
        val cachedPage = cachedDerivedListing
        if (
            cachedPage != null &&
            cachedPage.listing === allEntries &&
            cachedPage.query == query &&
            cachedPage.orderByIndex == orderByIndex &&
            cachedPage.ascending == ascending &&
            cachedPage.latestWindow == latestWindow &&
            cachedPage.urlFilter == urlFilter &&
            cachedPage.chapterNames == chapterNames &&
            cachedPage.translatedNames == translatedNames
        ) {
            return@withIOContext cachedPage.mangas
        }

        val matchedChapters = mutableMapOf<String, String>()
        var mangaEntries = urlFilter?.let { allowed -> allEntries.filter { it.url in allowed } }
            ?: allEntries

        // Latest window applies the time filter first (and now also keeps the query).
        if (lastModifiedLimit != 0L) {
            mangaEntries = mangaEntries.filter { it.latestChapterModified >= lastModifiedLimit }
        }

        if (query.isNotBlank()) {
            val matched = linkedMapOf<String, LocalMangaEntry>()
            mangaEntries.forEach { entry ->
                val match = localSearchMatch(
                    query = query,
                    title = entry.title,
                    chapterNames = chapterNames[entry.url].orEmpty(),
                    translatedNames = translatedNames?.get(entry.url).orEmpty(),
                )
                if (match != null) {
                    matched[entry.url] = entry
                    match.matchedChapter?.let { matchedChapters[entry.url] = it }
                }
            }
            mangaEntries = matched.values.toList()
        }

        mangaEntries = when (orderByIndex) {
            ORDER_BY_TITLE -> {
                // Same natural comparator used everywhere else by name: digit-leading titles
                // (e.g. "86", "3月") sort after English/CJK titles.
                if (ascending) {
                    mangaEntries.sortedWith { a, b -> a.title.compareToCaseInsensitiveNaturalOrder(b.title) }
                } else {
                    mangaEntries.sortedWith { a, b -> b.title.compareToCaseInsensitiveNaturalOrder(a.title) }
                }
            }
            ORDER_BY_CHAPTER_COUNT -> {
                // Ties fall back to the name order so equal counts stay in a readable position;
                // the tiebreaker follows the direction, or a run of equal counts would look
                // identical whichever way the list is ordered.
                val byTitle = Comparator<LocalMangaEntry> { a, b ->
                    a.title.compareToCaseInsensitiveNaturalOrder(b.title)
                }
                val byCount: Comparator<LocalMangaEntry> = if (ascending) {
                    compareBy { it.chapterCount }
                } else {
                    compareByDescending { it.chapterCount }
                }
                mangaEntries.sortedWith(byCount.then(if (ascending) byTitle else byTitle.reversed()))
            }
            else -> {
                // The date is the import date (date_added: when the work's row was created, i.e.
                // when it first showed up in the local library, or the most recent import that
                // added chapters to it) - neither the folder's nor the chapters' file times,
                // which move on every content change. An entry whose row does not exist yet is by
                // definition being imported right now, so it sorts as the newest; the page load
                // that follows creates the row with that very same timestamp, which keeps its
                // position stable across reloads. Rows created before the import date was
                // recorded carry 0 and read as the oldest.
                //
                // The "recently updated" listing is the one view whose native order is the
                // chapters' own recency, so it keeps sorting by that whatever the sort key.
                if (latestWindow) {
                    if (ascending) {
                        mangaEntries.sortedBy(LocalMangaEntry::latestChapterModified)
                    } else {
                        mangaEntries.sortedByDescending(LocalMangaEntry::latestChapterModified)
                    }
                } else {
                    val datesAdded = try {
                        mangaRepository.getDateAddedBySourceId(ID)
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to load local source import dates" }
                        emptyMap()
                    }
                    val byImportDate = Comparator<LocalMangaEntry> { a, b ->
                        val aDate = datesAdded[a.url] ?: Long.MAX_VALUE
                        val bDate = datesAdded[b.url] ?: Long.MAX_VALUE
                        aDate.compareTo(bDate)
                    }
                    val byTitle = Comparator<LocalMangaEntry> { a, b ->
                        a.title.compareToCaseInsensitiveNaturalOrder(b.title)
                    }
                    // The name tiebreaker follows the direction too: rows created before the
                    // import date was recorded all carry 0, and without a flipped tiebreaker a
                    // list of equal dates would come out identical whichever way it is ordered.
                    if (ascending) {
                        mangaEntries.sortedWith(byImportDate.then(byTitle))
                    } else {
                        mangaEntries.sortedWith(byImportDate.reversed().then(byTitle.reversed()))
                    }
                }
            }
        }

        val mangas = mangaEntries.map { entry ->
            SManga.create().apply {
                title = entry.title
                url = entry.url
                entry.coverUri?.let { thumbnail_url = it }
                matchedChapters[entry.url]?.let { chapter ->
                    memo = JsonObject(memo.toMap() + (MATCHED_CHAPTER_KEY to JsonPrimitive(chapter)))
                }
            }
        }

        if (translatedNames != null) {
            cachedDerivedListing = CachedDerivedListing(
                listing = allEntries,
                query = query,
                orderByIndex = orderByIndex,
                ascending = ascending,
                latestWindow = latestWindow,
                urlFilter = urlFilter,
                chapterNames = chapterNames,
                translatedNames = translatedNames,
                mangas = mangas,
            )
        }
        mangas
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = supervisorScope {
        val directorySnapshot = if (fetchDetails || fetchChapters) {
            getMangaDirectorySnapshot(
                mangaUrl = manga.url,
                confirmEmptyChapters = fetchChapters,
                existingChapterUrls = chapters.map(SChapter::url),
            )
        } else {
            null
        }
        val asyncManga = if (fetchDetails) async { getMangaDetails(manga, directorySnapshot) } else null
        val asyncChapters = if (fetchChapters) {
            async { getChapterList(manga, chapters, directorySnapshot) }
        } else {
            null
        }
        SMangaUpdate(asyncManga?.await() ?: manga, asyncChapters?.await() ?: chapters)
    }

    // Manga details related
    private suspend fun getMangaDetails(
        manga: SManga,
        directorySnapshot: LocalSourceFileSystem.DirectorySnapshot? = null,
    ): SManga = withIOContext {
        coverManager.find(manga.url)?.let {
            manga.thumbnail_url = it.uri.toString()
        }

        // Augment manga details based on metadata files
        try {
            val snapshot = directorySnapshot ?: getMangaDirectorySnapshot(manga.url)
            if (!snapshot.isAccessible || snapshot.files.isEmpty()) return@withIOContext manga
            val mangaDir = snapshot.directory ?: return@withIOContext manga
            val mangaDirFiles = snapshot.files

            val comicInfoFile = mangaDirFiles
                .firstOrNull { it.name == COMIC_INFO_FILE }
            val noXmlFile = mangaDirFiles
                .firstOrNull { it.name == ".noxml" }
            val legacyJsonDetailsFile = mangaDirFiles
                .firstOrNull { it.extension == "json" }

            when {
                // Top level ComicInfo.xml
                comicInfoFile != null -> {
                    noXmlFile?.delete()
                    setMangaDetailsFromComicInfoFile(comicInfoFile.openInputStream(), manga)
                }

                // Old custom JSON format
                // TODO: remove support for this entirely after a while
                legacyJsonDetailsFile != null -> {
                    json.decodeFromStream<MangaDetails>(legacyJsonDetailsFile.openInputStream()).run {
                        title?.let { manga.title = it }
                        author?.let { manga.author = it }
                        artist?.let { manga.artist = it }
                        description?.let { manga.description = it }
                        genre?.let { manga.genre = it.joinToString() }
                        status?.let { manga.status = it }
                    }
                    // Replace with ComicInfo.xml file
                    val comicInfo = manga.getComicInfo()
                    mangaDir
                        .createFile(COMIC_INFO_FILE)
                        ?.openOutputStream()
                        ?.use {
                            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
                            it.write(comicInfoString.toByteArray())
                            legacyJsonDetailsFile.delete()
                        }
                }

                // Copy ComicInfo.xml from a chapter archive to top level if found.
                // Uses the chapter metadata cache, so only the archive that actually
                // contains a ComicInfo.xml is opened (or none, when there isn't one).
                noXmlFile == null -> {
                    val chapterEntries = chapterEntriesOf(mangaDirFiles).entries
                    if (chapterEntries.isEmpty()) return@withIOContext manga
                    val entries = getChapterIndex(manga, chapterEntries)
                    val archiveWithComicInfo = entries.firstOrNull { entry ->
                        entry.hasComicInfo && chapterEntries.any {
                            it.relName == entry.name && Archive.isSupported(it.file)
                        }
                    }
                    val copiedFile = archiveWithComicInfo?.let { entry ->
                        val chapterFile = chapterEntries.first { it.relName == entry.name }.file
                        getComicInfoForChapter(chapterFile) f@{ stream ->
                            return@f copyComicInfoFile(stream, mangaDir)
                        }
                    }
                    if (copiedFile != null) {
                        setMangaDetailsFromComicInfoFile(copiedFile.openInputStream(), manga)
                    } else {
                        // Avoid re-scanning
                        mangaDir.createFile(".noxml")
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error setting manga details from local metadata for ${manga.title}" }
        }

        return@withIOContext manga
    }

    private fun <T> getComicInfoForChapter(chapter: UniFile, block: (InputStream) -> T): T? {
        return if (chapter.isDirectory) {
            chapter.findFile(COMIC_INFO_FILE)?.openInputStream()?.use(block)
        } else {
            chapter.archiveReader(context).use { reader ->
                reader.getInputStream(COMIC_INFO_FILE)?.use(block)
            }
        }
    }

    private fun copyComicInfoFile(comicInfoFileStream: InputStream, folder: UniFile): UniFile? {
        return folder.createFile(COMIC_INFO_FILE)?.apply {
            openOutputStream().use { outputStream ->
                comicInfoFileStream.use { it.copyTo(outputStream) }
            }
        }
    }

    private fun parseComicInfo(stream: InputStream): ComicInfo {
        return AndroidXmlReader(stream, StandardCharsets.UTF_8.name()).use {
            xml.decodeFromReader<ComicInfo>(it)
        }
    }

    /**
     * ComicInfo.xml files written by other tools are not always well formed for our schema. The
     * metadata is optional, so an unreadable file is skipped instead of failing the whole scan
     * of the manga (or of every chapter under it).
     */
    private fun parseComicInfoOrNull(stream: InputStream): ComicInfo? {
        return runCatching { parseComicInfo(stream) }
            .onFailure { logcat(LogPriority.ERROR, it) { "Failed to parse $COMIC_INFO_FILE" } }
            .getOrNull()
    }

    private fun setMangaDetailsFromComicInfoFile(stream: InputStream, manga: SManga) {
        val comicInfo = parseComicInfoOrNull(stream) ?: return
        manga.copyFromComicInfo(comicInfo)
    }

    /** Returns false when the file could not be read, so callers can keep their fallback names. */
    private fun setChapterDetailsFromComicInfoFile(stream: InputStream, chapter: SChapter): Boolean {
        val comicInfo = parseComicInfoOrNull(stream) ?: return false

        comicInfo.title?.let { chapter.name = it.value }
        comicInfo.number?.value?.toFloatOrNull()?.let { chapter.chapter_number = it }
        comicInfo.translator?.let { chapter.scanlator = it.value }
        return true
    }

    /**
     * Returns the current manga folders after applying the same transient-partial-read protection
     * as a chapter refresh, without scanning every manga's children.
     */
    suspend fun getConfirmedMangaUrls(): Set<String>? = withIOContext {
        val initialSnapshot = fileSystem.getBaseDirectorySnapshot(prefetchChildren = false)
        val baseUri = fileSystem.getBaseDirectoryIdentityUri()
        val knownDirectoryNames = buildSet {
            addAll(
                loadSyncIndex()?.takeIf { it.baseUri == null || baseUri == null || it.baseUri == baseUri }
                    ?.folders.orEmpty().keys,
            )
            addAll(loadListingIndex(baseUri)?.entries.orEmpty().keys)
            addAll(loadPersistedChapterNamesIndex().keys)
            cachedListing?.mapTo(this, LocalMangaEntry::url)
        }
        confirmBaseDirectorySnapshot(initialSnapshot, knownDirectoryNames, prefetchChildren = false)?.directoryNames()
    }

    /**
     * Scans chapter file metadata once and returns the manga folders that differ from the last
     * successful sync. If the sync index is missing, the chapter metadata cache is used as a
     * migration baseline so an app update does not unnecessarily reopen every existing archive.
     */
    suspend fun scanChapterChanges(
        lastSuccessfulBaseDirectoryLastModified: Long = -1L,
        reuseUnchangedFolders: Boolean = false,
        forceObserveMangaUrls: Set<String> = emptySet(),
    ): LocalChapterSyncScan = withIOContext {
        ensureBaseDirectoryIdentity(preferCached = true)
        val revision = listingRevision.value
        val initialSnapshot = fileSystem.getBaseDirectorySnapshot(prefetchChildren = !reuseUnchangedFolders)
        val baseUri = activeBaseUri
        val savedIndex = loadSyncIndex()
            ?.takeIf { it.baseUri == null || baseUri == null || it.baseUri == baseUri }
        val listingIndex = baseUri?.let(::loadListingIndex)
        val persistedChapterNames = loadPersistedChapterNamesIndex()
        val previousNames = buildMap {
            (savedIndex?.folders.orEmpty().keys + persistedChapterNames.keys).forEach { name ->
                val fileNames = savedIndex?.folders?.get(name)?.chapterFileNames
                    ?: persistedChapterNames[name]
                if (fileNames != null) put(name, fileNames)
            }
        }
        val knownDirectoryNames = buildSet {
            addAll(savedIndex?.folders.orEmpty().keys)
            addAll(listingIndex?.entries.orEmpty().keys)
            addAll(persistedChapterNames.keys)
            cachedListing?.mapTo(this, LocalMangaEntry::url)
        }
        val snapshot = confirmBaseDirectorySnapshot(initialSnapshot, knownDirectoryNames, !reuseUnchangedFolders)
        if (snapshot == null) {
            return@withIOContext LocalChapterSyncScan(
                changedMangaUrls = emptySet(),
                removedMangaUrls = emptySet(),
                previousChapterFileNamesByMangaUrl = previousNames,
                chapterFileNamesByMangaUrl = emptyMap(),
                unavailableMangaUrls = emptySet(),
                folderStates = savedIndex?.folders.orEmpty(),
                observations = emptyMap(),
                baseUri = baseUri,
                baseDirectoryLastModified = -1L,
                listingRevision = revision,
                isRootReadable = initialSnapshot.isAccessible,
                isReliable = false,
            )
        }
        val baseDirectoryLastModified = snapshot.lastModified

        val directories = snapshot.files
            .mapNotNull { directory ->
                val name = directory.name?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                if (!directory.isDirectory || name.startsWith('.')) return@mapNotNull null
                name to directory
            }
            .distinctBy { it.first }
        val cachedStates = chapterIndexMutex.withLock {
            ensureChapterIndexLoaded()
            val cached = cachedChapterIndex.orEmpty()
            cached.mapValues { (_, index) ->
                LocalChapterFolderState(
                    directoryLastModified = -1L,
                    fingerprint = fingerprint(index.chapters.map(ChapterIndexEntry::fingerprintPart)),
                    chapterFileNames = index.chapters.mapTo(linkedSetOf(), ChapterIndexEntry::name),
                )
            }
        }
        val previousStates = savedIndex?.folders.orEmpty()
        val previousChapterFileNames = buildMap {
            (previousStates.keys + cachedStates.keys + persistedChapterNames.keys).forEach { name ->
                val fileNames = previousStates[name]?.chapterFileNames
                    ?: cachedStates[name]?.chapterFileNames
                    ?: persistedChapterNames[name]
                if (fileNames != null) put(name, fileNames)
            }
        }
        val canPromoteLegacyIndex = savedIndex?.legacy == true &&
            baseDirectoryLastModified > 0 &&
            baseDirectoryLastModified == lastSuccessfulBaseDirectoryLastModified

        val scans = coroutineScope {
            val semaphore = Semaphore(MAX_CONCURRENT_CHAPTER_CHANGE_SCANS)
            directories.map { (name, directory) ->
                async {
                    semaphore.withPermit {
                        val modified = runCatching { directory.lastModified() }.getOrDefault(-1L)
                        val previous = previousStates[name]
                        val cached = cachedStates[name]
                        val pending = name in savedIndex?.pending.orEmpty()
                        val forced = name in forceObserveMangaUrls
                        val canReuse = !forced && reuseUnchangedFolders && !pending &&
                            previous?.chapterFileNames != null && previous.directoryLastModified == modified &&
                            (previous.chapterFileNames.isEmpty() || name in listingIndex?.entries.orEmpty())
                        if (!forced && reuseUnchangedFolders &&
                            (modified <= 0L || (previous == null && name in knownDirectoryNames))
                        ) {
                            return@withPermit name to null
                        }
                        if (canReuse) return@withPermit name to FolderScan(requireNotNull(previous))
                        val legacy = cached?.takeIf { canPromoteLegacyIndex && it.fingerprint == previous?.fingerprint }
                        val observation = observeChapterFolder(
                            directory = directory,
                            modified = modified,
                            knownNames = previousChapterFileNames[name].orEmpty(),
                            previouslyPopulated = (listingIndex?.entries?.get(name)?.chapterCount ?: 0) > 0,
                            fresh = forced || reuseUnchangedFolders,
                            lastKnownSinglePages = previous?.singleChapterPageNames.orEmpty(),
                        ) ?: return@withPermit name to null
                        val state = observation.state
                        val baseline = previous?.fingerprint ?: legacy?.fingerprint ?: cached?.fingerprint
                        val listingEntry = listingIndex?.entries?.get(name)
                        val changed = forced || pending || baseline != state.fingerprint ||
                            listingEntry?.chapterCount != state.chapterFileNames.orEmpty().size ||
                            (listingEntry != null && !listingEntry.coverLookedUp) ||
                            (!reuseUnchangedFolders && listingEntry != null && listingEntry.coverUri == null)
                        name to FolderScan(state, observation.takeIf { changed })
                    }
                }
            }.awaitAll()
        }
        val unavailable = scans.filter { it.second == null }.mapTo(mutableSetOf()) { it.first }
        val currentStates = scans.mapNotNull { (name, scan) -> scan?.let { name to it.state } }.toMap()
        val observations = scans.mapNotNull { (name, scan) -> scan?.observation?.let { name to it } }.toMap()
        val removed = knownDirectoryNames - directories.map { it.first }.toSet()
        LocalChapterSyncScan(
            changedMangaUrls = observations.keys,
            removedMangaUrls = removed,
            previousChapterFileNamesByMangaUrl = previousChapterFileNames,
            chapterFileNamesByMangaUrl = currentStates.mapValues { (_, state) ->
                state.chapterFileNames.orEmpty()
            },
            unavailableMangaUrls = unavailable,
            folderStates = currentStates,
            observations = observations,
            baseUri = baseUri,
            baseDirectoryLastModified = baseDirectoryLastModified,
            listingRevision = revision,
            isRootReadable = true,
            isReliable = true,
        )
    }

    private data class FolderScan(val state: LocalChapterFolderState, val observation: LocalChapterObservation? = null)

    private suspend fun markChaptersSynced(
        scan: LocalChapterSyncScan,
        successfulMangaUrls: Set<String>,
        removedMangaUrls: Set<String>,
    ): Boolean {
        val pending = (scan.changedMangaUrls - successfulMangaUrls) + scan.unavailableMangaUrls +
            (scan.removedMangaUrls - removedMangaUrls)
        val previous = loadSyncIndex()?.takeIf { it.baseUri == scan.baseUri }
        val states = previous?.folders.orEmpty().filterKeys { it in pending } +
            scan.folderStates.filterKeys { it !in pending }
        chapterIndexMutex.withLock {
            if (removedMangaUrls.isNotEmpty()) {
                cachedChapterIndex = cachedChapterIndex?.minus(removedMangaUrls)
                chapterIndexDirty = true
            }
            chapterIndexSaveJob?.cancel()
            chapterIndexSaveJob = null
            if (chapterIndexDirty) {
                cachedChapterIndex?.let { saveChapterIndex(it, cachedChapterIndexBaseUri) }
                chapterIndexDirty = false
            }
        }
        val updated = LocalChapterSyncIndex(
            baseUri = scan.baseUri,
            baseDirectoryLastModified = scan.baseDirectoryLastModified,
            folders = states,
            pending = pending,
        )
        if (updated != previous && !saveSyncIndex(updated)) return false
        val oldNames = loadPersistedChapterNamesIndex()
        val chapterNames = (
            oldNames.filterKeys { it in pending } + scan.chapterFileNamesByMangaUrl
                .filterKeys { it !in pending }
                .mapValues { (_, names) -> names.mapTo(linkedSetOf(), ::chapterBaseName) }
            )
        if (chapterNames == oldNames && updated == previous) return true
        chapterNamesMutex.withLock {
            cachedChapterNames = chapterNames.mapValues { (_, names) -> names.toList() }
            cachedChapterNamesTime = System.currentTimeMillis()
            cachedChapterNamesBaseDirLastModified = scan.baseDirectoryLastModified
            saveChapterNamesIndex(
                index = cachedChapterNames.orEmpty(),
                baseUri = scan.baseUri,
                baseDirLastModified = scan.baseDirectoryLastModified,
                now = cachedChapterNamesTime,
            )
            cachedChapterNamesBaseUri = scan.baseUri
        }
        return true
    }

    private suspend fun confirmBaseDirectorySnapshot(
        initial: LocalSourceFileSystem.DirectorySnapshot,
        knownDirectoryNames: Set<String>,
        prefetchChildren: Boolean = true,
    ): LocalSourceFileSystem.DirectorySnapshot? {
        if (!initial.isAccessible) return null
        if (knownDirectoryNames.isEmpty()) return initial

        val snapshots = mutableListOf(initial)
        for (retryDelay in EMPTY_DIRECTORY_RETRY_DELAYS) {
            val observedNames = snapshots.maxBy(::directoryCount).directoryNames()
            if (observedNames.containsAll(knownDirectoryNames)) {
                return snapshots.maxBy(::directoryCount)
            }
            delay(retryDelay)
            val retry = fileSystem.getBaseDirectorySnapshot(prefetchChildren)
            if (!retry.isAccessible) return null
            snapshots += retry
        }

        fileSystem.refreshBaseDirectoryMetadata()
        val refreshed = fileSystem.getBaseDirectorySnapshot(prefetchChildren)
        if (!refreshed.isAccessible) return null
        snapshots += refreshed

        val best = snapshots.maxBy(::directoryCount)
        val observedNames = best.directoryNames()
        val missingNames = knownDirectoryNames - observedNames
        if (missingNames.isEmpty()) return best
        val directoryState = fileSystem.createMangaDirectoryEntryStateLookup()
        val everyMissingDirectoryIsGone = confirmMissingLocalMangaDirectoriesGone(missingNames) { name ->
            directoryState(name)
        }
        return best.takeIf { everyMissingDirectoryIsGone }
    }

    private fun LocalSourceFileSystem.DirectorySnapshot.directoryNames(): Set<String> {
        return files
            .asSequence()
            .filter { it.isDirectory && !it.name.orEmpty().startsWith('.') }
            .mapNotNull { it.name }
            .toSet()
    }

    private fun directoryCount(snapshot: LocalSourceFileSystem.DirectorySnapshot): Int {
        return snapshot.files.count { it.isDirectory && !it.name.orEmpty().startsWith('.') }
    }

    /**
     * Returns a stable content fingerprint per manga folder derived from its chapter files'
     * name + mtime + size, sorted. Adding, removing or replacing a cbz changes the fingerprint.
     */
    internal suspend fun observeChapterFolder(
        directory: UniFile,
        modified: Long,
        knownNames: Set<String>,
        previouslyPopulated: Boolean,
        fresh: Boolean,
        lastKnownSinglePages: Set<String> = emptySet(),
    ): LocalChapterObservation? {
        val lookup by lazy { fileSystem.createChapterEntryStateLookup(directory) }
        fun confirmed(
            snapshot: LocalSourceFileSystem.DirectorySnapshot,
            freshChildren: Boolean,
        ): LocalChapterObservation? {
            if (!snapshot.isAccessible) return null
            val entries = chapterEntriesOf(snapshot.files, fresh = freshChildren)
            val names = entries.chapterFileNames
            if (entries.count == 0 && previouslyPopulated && knownNames.isEmpty() && directory.filePath == null) {
                return null
            }
            if (knownNames.any { name ->
                    when {
                        name in names -> false
                        isSingleChapterEntryName(name) ->
                            entries.count == 0 && directory.filePath == null &&
                                !lastKnownSinglePages.isConfirmedMissing(lookup)
                        else -> {
                            val candidates = chapterFileNameCandidates(name)
                            if (name.contains('/')) {
                                candidates.none { it in names } &&
                                    candidates.any { cand ->
                                        fileSystem.resolveRelativeEntryState(directory, cand) !=
                                            LocalSourceDirectoryEntryState.MISSING
                                    }
                            } else {
                                candidates.none { it in names } && !candidates.isConfirmedMissing(lookup)
                            }
                        }
                    }
                }
            ) {
                return null
            }
            return LocalChapterObservation(
                snapshot = snapshot.copy(isConfirmedEmpty = entries.count == 0),
                state = LocalChapterFolderState(
                    directoryLastModified = modified,
                    fingerprint = fingerprint(entries.fingerprintParts),
                    chapterFileNames = names,
                    singleChapterPageNames = entries.singleChapterPages.mapNotNullTo(linkedSetOf()) { it.name },
                ),
                latestModified = entries.latestModified,
                coverPage = entries.coverPage,
            )
        }

        confirmed(fileSystem.getDirectorySnapshot(directory, fresh), freshChildren = fresh)?.let { return it }
        for (retryDelay in EMPTY_DIRECTORY_RETRY_DELAYS) {
            delay(retryDelay)
            confirmed(fileSystem.getDirectorySnapshot(directory, fresh = true), freshChildren = true)?.let { return it }
        }
        return null
    }

    private fun readChapterEntries(dir: UniFile, fresh: Boolean = false): List<LocalChapterFileEntry> {
        return expandChapterFileEntries(fileSystem.getDirectorySnapshot(dir, fresh = fresh).files, fresh = fresh)
    }

    private suspend fun readChapterEntriesWithRecovery(
        dir: UniFile,
        knownChapterFileNames: Set<String>,
        initialFiles: List<UniFile>? = null,
    ): List<LocalChapterFileEntry> {
        var chapterEntries = expandChapterFileEntries(initialFiles ?: fileSystem.getFilesInDirectory(dir))
        if (chapterEntries.isEmpty()) {
            chapterEntries = recoverChapterEntries(dir, knownChapterFileNames)
        }
        for (retryDelay in EMPTY_DIRECTORY_RETRY_DELAYS) {
            if (chapterEntries.isNotEmpty()) break
            delay(retryDelay)
            chapterEntries = readChapterEntries(dir, fresh = true)
            if (chapterEntries.isEmpty()) {
                chapterEntries = recoverChapterEntries(dir, knownChapterFileNames)
            }
        }
        return chapterEntries
    }

    private fun fingerprint(parts: List<String>): String {
        val digest = MessageDigest.getInstance("MD5")
        parts.sorted().forEach { digest.update(it.toByteArray(StandardCharsets.UTF_8)) }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private data class LocalChapterSyncIndex(
        val baseUri: String?,
        val baseDirectoryLastModified: Long,
        val folders: Map<String, LocalChapterFolderState>,
        val legacy: Boolean = false,
        val pending: Set<String> = emptySet(),
    )

    private fun loadSyncIndex(requireCurrentVersion: Boolean = false): LocalChapterSyncIndex? {
        return try {
            if (!syncIndexFile.exists()) return null
            val root = JSONObject(syncIndexFile.readText())
            val version = root.optInt("version", 1)
            if (requireCurrentVersion && version != 3) return null
            if (version >= 2) {
                val foldersObject = root.optJSONObject("folders") ?: JSONObject()
                val folders = buildMap {
                    foldersObject.keys().forEach { name ->
                        val item = foldersObject.optJSONObject(name) ?: return@forEach
                        val fingerprint = item.optString("fingerprint")
                        if (fingerprint.isNotEmpty()) {
                            put(
                                name,
                                LocalChapterFolderState(
                                    directoryLastModified = item.optLong("directoryLastModified", -1L),
                                    fingerprint = fingerprint,
                                    chapterFileNames = if (version >= 3) {
                                        item.optJSONArray("chapterFileNames")?.let { array ->
                                            buildSet {
                                                for (i in 0 until array.length()) {
                                                    array.optString(i).takeIf(String::isNotEmpty)?.let(::add)
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    singleChapterPageNames = item.optJSONArray("singleChapterPageNames")?.let { array ->
                                        buildSet {
                                            for (i in 0 until array.length()) {
                                                array.optString(i).takeIf(String::isNotEmpty)?.let(::add)
                                            }
                                        }
                                    }.orEmpty(),
                                ),
                            )
                        }
                    }
                }
                LocalChapterSyncIndex(
                    baseUri = root.optString("baseUri").takeIf(String::isNotEmpty),
                    baseDirectoryLastModified = root.optLong("baseDirectoryLastModified", -1L),
                    folders = folders,
                    pending = root.optJSONArray("pending")?.let { array ->
                        buildSet {
                            for (i in 0 until array.length()) {
                                array.optString(i).takeIf(String::isNotEmpty)?.let(::add)
                            }
                        }
                    }.orEmpty(),
                )
            } else {
                val folders = buildMap {
                    root.keys().forEach { name ->
                        val fingerprint = root.optString(name)
                        if (fingerprint.isNotEmpty()) {
                            put(name, LocalChapterFolderState(-1L, fingerprint, null))
                        }
                    }
                }
                LocalChapterSyncIndex(
                    baseUri = null,
                    baseDirectoryLastModified = -1L,
                    folders = folders,
                    legacy = true,
                )
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to load local source sync index" }
            null
        }
    }

    private fun saveSyncIndex(index: LocalChapterSyncIndex): Boolean {
        return try {
            val folders = JSONObject()
            index.folders.forEach { (name, state) ->
                folders.put(
                    name,
                    JSONObject()
                        .put("directoryLastModified", state.directoryLastModified)
                        .put("fingerprint", state.fingerprint)
                        .put("chapterFileNames", JSONArray(state.chapterFileNames.orEmpty().toList()))
                        .apply {
                            if (state.singleChapterPageNames.isNotEmpty()) {
                                put("singleChapterPageNames", JSONArray(state.singleChapterPageNames.toList()))
                            }
                        },
                )
            }
            val root = JSONObject()
                .put("version", 3)
                .put("baseUri", index.baseUri.orEmpty())
                .put("baseDirectoryLastModified", index.baseDirectoryLastModified)
                .put("folders", folders)
                .put("pending", JSONArray(index.pending.toList()))
            writeLocalIndexAtomically(syncIndexFile, root.toString())
            true
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to save local source sync index" }
            false
        }
    }

    private suspend fun getChapterListingStats(
        dir: UniFile,
        knownChapterFileNames: Set<String>,
        files: List<UniFile>,
    ): ChapterListingStats {
        val entries = resolveChapterEntries(dir, knownChapterFileNames, files)
        return ChapterListingStats(
            count = entries.count,
            latestModified = entries.latestModified,
            coverPage = entries.coverPage,
        )
    }

    private data class ChapterListingStats(
        val count: Int,
        val latestModified: Long,
        /** Page a folder-level single work can show as its cover, when it has no cover file. */
        val coverPage: UniFile? = null,
    )

    /**
     * A concrete local chapter entry under a manga directory, supporting both 2-tier entries
     * (`relName = "Book.cbz"`, `folderName = null`) and 3-tier episode entries inside a work
     * container subfolder (`relName = "SeriesDir/001.cbz"`, `folderName = "SeriesDir"`).
     */
    private data class LocalChapterFileEntry(
        val relName: String,
        val file: UniFile,
        val folderName: String? = null,
    )

    /**
     * The chapters a manga folder holds, including the folder-level single chapter that a folder
     * of loose pages stands for.
     *
     * [singleChapterPages] is only filled when the folder has no chapter entry of its own; in the
     * established two-level / three-level layout it stays empty and [entries] carries all concrete
     * chapters (2-tier loose archives/image-dirs + 3-tier episodes inside work subfolders).
     */
    private data class ChapterEntries(
        val entries: List<LocalChapterFileEntry>,
        val singleChapterPages: List<UniFile>,
    ) {
        val isSingleChapter: Boolean
            get() = singleChapterPages.isNotEmpty()

        /** Actual total chapter count across 2-tier loose entries and 3-tier subfolder episodes. */
        val count: Int
            get() = if (isSingleChapter) 1 else entries.size

        val latestModified: Long
            get() = if (isSingleChapter) {
                singleChapterPages.maxOfOrNull { file -> runCatching { file.lastModified() }.getOrDefault(0L) } ?: 0L
            } else {
                entries.maxOfOrNull { entry -> runCatching { entry.file.lastModified() }.getOrDefault(0L) } ?: 0L
            }

        val chapterFileNames: Set<String>
            get() = if (isSingleChapter) {
                setOf(LOCAL_SINGLE_CHAPTER_NAME)
            } else {
                entries.mapTo(linkedSetOf()) { it.relName }
            }

        /**
         * Whatever backs the chapters, described well enough to notice a page being added to a
         * flat folder or an episode being added/updated inside a 3-tier work subfolder.
         */
        val fingerprintParts: List<String>
            get() = if (isSingleChapter) {
                singleChapterPages.map { file ->
                    val isDir = runCatching { file.isDirectory }.getOrDefault(false)
                    val size = if (isDir) 0L else runCatching { file.length() }.getOrDefault(0L)
                    val name = runCatching { file.name.orEmpty() }.getOrDefault("")
                    val mtime = runCatching { file.lastModified() }.getOrDefault(0L)
                    "$name|$mtime|$size"
                }
            } else {
                entries.map { entry ->
                    val file = entry.file
                    val isDir = runCatching { file.isDirectory }.getOrDefault(false)
                    val size = if (isDir) 0L else runCatching { file.length() }.getOrDefault(0L)
                    val mtime = runCatching { file.lastModified() }.getOrDefault(0L)
                    "${entry.relName}|$mtime|$size"
                }
            }

        /**
         * The page a folder-level single work shows as its cover.
         *
         * Taken in reading order, so the card shows the work's page 1 rather than whichever page
         * the directory happens to list first. A two-level folder has no page of its own, and the
         * cover it may have is a file the app looks up separately.
         */
        val coverPage: UniFile?
            get() = firstPageInReadingOrder(singleChapterPages)
    }

    private fun expandChapterFileEntries(
        files: List<UniFile>,
        fresh: Boolean = false,
    ): List<LocalChapterFileEntry> {
        val out = ArrayList<LocalChapterFileEntry>(files.size)
        for (entry in files) {
            val isChapter = runCatching { Archive.isChapterEntry(entry) }.getOrDefault(false)
            if (!isChapter) continue
            val entryName = runCatching { entry.name.orEmpty() }.getOrDefault("")
            if (entryName.isEmpty()) continue
            val isDir = runCatching { entry.isDirectory }.getOrDefault(false)
            if (!isDir) {
                out.add(LocalChapterFileEntry(relName = entryName, file = entry, folderName = null))
                continue
            }
            // Distinguish a 2-tier pure-image chapter dir from a 3-tier work container subfolder.
            // A subfolder that contains at least one supported archive/PDF/EPUB or non-dot subdirectory
            // is treated as a 3-tier work folder; its direct cover.* / loose files are ignored and its
            // child chapters are emitted with relative path `<subfolder>/<child>` (capped at 3 tiers).
            val subChildren = runCatching {
                fileSystem.getDirectorySnapshot(entry, fresh = fresh).files
            }.getOrDefault(emptyList())
            val nestedChapters = subChildren.filter { child ->
                val cname = runCatching { child.name.orEmpty() }.getOrDefault("")
                if (cname.isEmpty() || cname.startsWith('.')) return@filter false
                runCatching { Archive.isChapterEntry(child) }.getOrDefault(false)
            }
            if (nestedChapters.isNotEmpty()) {
                for (child in nestedChapters) {
                    val childName = runCatching { child.name.orEmpty() }.getOrDefault("")
                    if (childName.isEmpty()) continue
                    out.add(
                        LocalChapterFileEntry(
                            relName = "$entryName/$childName",
                            file = child,
                            folderName = entryName,
                        ),
                    )
                }
            } else {
                out.add(LocalChapterFileEntry(relName = entryName, file = entry, folderName = null))
            }
        }
        return out
    }

    private suspend fun resolveChapterEntries(
        dir: UniFile,
        knownChapterFileNames: Set<String>,
        files: List<UniFile>,
    ): ChapterEntries {
        val entries = chapterEntriesOf(files)
        if (entries.isSingleChapter || entries.entries.isNotEmpty()) return entries
        return ChapterEntries(
            entries = readChapterEntriesWithRecovery(dir, knownChapterFileNames, files),
            singleChapterPages = emptyList(),
        )
    }

    private fun chapterEntriesOf(files: List<UniFile>, fresh: Boolean = false): ChapterEntries {
        val expanded = expandChapterFileEntries(files, fresh = fresh)
        // Chapter entries win: a folder that has chapters of its own keeps the layout it has
        // always had, and any loose file next to them belongs to no chapter.
        return if (expanded.isNotEmpty()) {
            ChapterEntries(entries = expanded, singleChapterPages = emptyList())
        } else {
            ChapterEntries(
                entries = emptyList(),
                singleChapterPages = runCatching { loosePages(files) }.getOrDefault(emptyList()),
            )
        }
    }

    // Chapters

    private suspend fun getChapterIndex(
        manga: SManga,
        chapterEntries: List<LocalChapterFileEntry>,
    ): List<ChapterIndexEntry> {
        ensureBaseDirectoryIdentity()
        val cached = chapterIndexMutex.withLock {
            ensureChapterIndexLoaded()
            cachedChapterIndex?.get(manga.url)
        }
        cached?.let { index ->
            if (index.isValid(chapterEntries)) return index.chapters
        }
        val buildMutex = chapterIndexBuildMutexes[
            (manga.url.hashCode() and Int.MAX_VALUE) %
                chapterIndexBuildMutexes.size,
        ]
        return buildMutex.withLock build@{
            val previous = chapterIndexMutex.withLock {
                ensureChapterIndexLoaded()
                cachedChapterIndex?.get(manga.url)
            }
            previous?.let { index ->
                if (index.isValid(chapterEntries)) return@build index.chapters
            }
            val built = ChapterIndex(buildChapterIndex(manga, chapterEntries, previous))
            chapterIndexMutex.withLock {
                val map = cachedChapterIndex.orEmpty().toMutableMap()
                map[manga.url] = built
                cachedChapterIndex = map
                chapterIndexDirty = true
                scheduleChapterIndexSave()
            }
            built.chapters
        }
    }

    private fun scheduleChapterIndexSave() {
        if (!chapterIndexDirty) return
        chapterIndexSaveJob?.cancel()
        chapterIndexSaveJob = chapterIndexScope.launch {
            delay(CHAPTER_INDEX_SAVE_DEBOUNCE_MILLIS)
            chapterIndexMutex.withLock {
                if (chapterIndexDirty) {
                    cachedChapterIndex?.let { saveChapterIndex(it, cachedChapterIndexBaseUri) }
                    chapterIndexDirty = false
                }
                chapterIndexSaveJob = null
            }
        }
    }

    private suspend fun buildChapterIndex(
        manga: SManga,
        chapterEntries: List<LocalChapterFileEntry>,
        previous: ChapterIndex?,
    ): List<ChapterIndexEntry> {
        val coverLookups = Semaphore(MAX_CONCURRENT_COVER_LOOKUPS)
        val previousByName = previous?.chapters.orEmpty().associateBy(ChapterIndexEntry::name)
        return coroutineScope {
            chapterEntries.map { entry ->
                async {
                    val cached = previousByName[entry.relName]
                    cached?.takeIf { it.matches(entry.relName, entry.file) }
                        ?: coverLookups.withPermit { buildChapterEntry(manga, entry.file, entry.relName) }
                }
            }.awaitAll()
        }
            .sortedWith { c1, c2 ->
                c2.displayName.compareToCaseInsensitiveNaturalOrder(c1.displayName)
            }
    }

    /**
     * The chapter entry a folder of loose pages stands for.
     *
     * It has no file of its own - the folder is the chapter - so its identity is the virtual name
     * and its metadata is what the pages say: the newest page dates the chapter, and their count
     * is what the detail screen shows before the reader opens. The name is the localized one
     * rather than a file name, because there is no file to name.
     */
    internal fun buildSingleChapterEntry(pages: List<UniFile>): ChapterIndexEntry {
        val latestModified = pages.maxOfOrNull(UniFile::lastModified) ?: 0L
        return ChapterIndexEntry(
            name = LOCAL_SINGLE_CHAPTER_NAME,
            lastModified = latestModified,
            size = pages.sumOf(UniFile::length),
            displayName = context.stringResource(MR.strings.local_single_chapter),
            chapterNumber = -1f,
            scanlator = null,
            dateUpload = latestModified,
            hasComicInfo = false,
            pageCount = pages.size,
        )
    }

    private data class SafeChapterFileMeta(
        val fileName: String,
        val isDirectory: Boolean,
        val lastModified: Long,
        val size: Long,
        val baseName: String,
        val isEmptyDirectFile: Boolean,
    )

    private fun readSafeChapterFileMeta(chapterFile: UniFile): SafeChapterFileMeta {
        val fileName = runCatching { chapterFile.name.orEmpty() }.getOrDefault("")
        val isDirectory = runCatching { chapterFile.isDirectory }.getOrDefault(false)
        val lastModified = runCatching { chapterFile.lastModified() }.getOrDefault(0L)
        val size = if (isDirectory) 0L else runCatching { chapterFile.length() }.getOrDefault(0L)
        val baseName = if (isDirectory) {
            fileName
        } else {
            runCatching { chapterFile.nameWithoutExtension.orEmpty() }.getOrDefault(fileName)
        }
        val isEmptyDirect = !isDirectory && size <= 0L && runCatching {
            val direct = chapterFile.filePath?.takeIf(String::isNotBlank)?.let { java.io.File(it) }
            direct != null && direct.isFile && direct.length() == 0L
        }.getOrDefault(false)
        return SafeChapterFileMeta(fileName, isDirectory, lastModified, size, baseName, isEmptyDirect)
    }

    internal fun buildChapterEntry(
        manga: SManga,
        chapterFile: UniFile,
        relNameOverride: String? = null,
    ): ChapterIndexEntry {
        val meta = readSafeChapterFileMeta(chapterFile)
        val fileName = relNameOverride?.takeIf(String::isNotEmpty) ?: meta.fileName
        val lastModified = meta.lastModified
        val size = meta.size
        var displayName = meta.baseName
        var chapterNumber = ChapterRecognition.parseChapterNumber(manga.title, meta.baseName, -1.0).toFloat()
        var scanlator: String? = null
        var dateUpload = lastModified
        var hasComicInfo = false
        var pageCount = 0

        // A 0-byte direct file (common when older devices fail to read special emoji filenames
        // over FUSE/exFAT) has no archive payload to parse; keep its filename entry safely without
        // invoking native archive readers. SAF files may report 0 for unknown length, so only
        // short-circuit when backed by a direct filePath.
        if (meta.isEmptyDirectFile) {
            return ChapterIndexEntry(
                name = fileName,
                lastModified = lastModified,
                size = size,
                displayName = displayName,
                chapterNumber = chapterNumber,
                scanlator = scanlator,
                dateUpload = dateUpload,
                hasComicInfo = false,
                pageCount = 0,
            )
        }

        // Opening a chapter is the only thing that can fail here, and it must not take down the
        // whole chapter list of the manga: a password-protected, truncated or otherwise corrupt
        // file (or a format we cannot parse after all) keeps its file-name entry with no page
        // count, so it stays visible and deletable while every other chapter scans normally.
        try {
            val format = Format.valueOf(chapterFile)
            if (format is Format.Epub) {
                format.file.epubReader(context).use { epub ->
                    val chapter = SChapter.create().apply {
                        name = displayName
                        chapter_number = chapterNumber
                        scanlator = scanlator
                        date_upload = dateUpload
                    }
                    epub.fillMetadata(manga, chapter)
                    displayName = chapter.name
                    chapterNumber = chapter.chapter_number
                    scanlator = chapter.scanlator
                    dateUpload = chapter.date_upload
                    pageCount = runCatching { epub.getImagesFromPages().size }.getOrDefault(0)
                }
            } else if (format is Format.Pdf) {
                // A PDF has no ComicInfo.xml, so the only thing worth the open is the page count.
                pageCount = format.file.pdfReader(context).use { it.pageCount }
            } else {
                val readComicInfo: (InputStream) -> Unit = { stream ->
                    val chapter = SChapter.create().apply {
                        name = displayName
                        chapter_number = chapterNumber
                        scanlator = scanlator
                        date_upload = dateUpload
                    }
                    if (setChapterDetailsFromComicInfoFile(stream, chapter)) {
                        hasComicInfo = true
                        displayName = chapter.name
                        chapterNumber = chapter.chapter_number
                        scanlator = chapter.scanlator
                    }
                }
                pageCount = when (format) {
                    is Format.Directory -> {
                        getComicInfoForChapter(chapterFile, readComicInfo)
                        fileSystem.getFilesInDirectory(chapterFile)
                            .count { !it.isDirectory && ImageUtil.isImagePage(it.name) }
                    }
                    is Format.Archive -> chapterFile.archiveReader(context).use { reader ->
                        var pages = 0
                        var sawComicInfo = false
                        reader.visitEntryHeaders { entry, stream ->
                            if (!sawComicInfo && entry.name == COMIC_INFO_FILE) {
                                sawComicInfo = true
                                readComicInfo(stream)
                            }
                            if (Archive.isPageEntry(entry.name, entry.isFile) && PageImageName.isPage(entry.name)) {
                                pages++
                            }
                        }
                        pages
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) {
                "Failed to read ${chapterFile.name.orEmpty()}; keeping its file-name entry"
            }
        }

        return ChapterIndexEntry(
            name = fileName,
            lastModified = lastModified,
            size = size,
            displayName = displayName,
            chapterNumber = chapterNumber,
            scanlator = scanlator,
            dateUpload = dateUpload,
            hasComicInfo = hasComicInfo,
            pageCount = pageCount,
        )
    }

    private data class ChapterIndex(
        val chapters: List<ChapterIndexEntry>,
    ) {
        fun isValid(chapterEntries: List<LocalChapterFileEntry>): Boolean {
            if (chapterEntries.size != chapters.size) return false
            val byName = chapters.associateBy { it.name }
            return chapterEntries.all { entry ->
                byName[entry.relName]?.matches(entry.relName, entry.file) == true
            }
        }
    }

    internal data class ChapterIndexEntry(
        val name: String,
        val lastModified: Long,
        val size: Long,
        val displayName: String,
        val chapterNumber: Float,
        val scanlator: String?,
        val dateUpload: Long,
        val hasComicInfo: Boolean,
        val pageCount: Int,
    ) {
        val fingerprintPart: String
            get() = "$name|$lastModified|$size"

        fun matches(relName: String, file: UniFile): Boolean {
            if (name != relName || lastModified != file.lastModified()) return false
            return file.isDirectory || size == file.length()
        }
    }

    private fun ensureChapterIndexLoaded() {
        val baseUri = fileSystem.getBaseDirectoryIdentityUri()
        if (cachedChapterIndex != null && cachedChapterIndexBaseUri == baseUri) return
        cachedChapterIndex = try {
            if (!chapterIndexFile.exists()) {
                emptyMap()
            } else {
                val root = JSONObject(chapterIndexFile.readText())
                if (
                    root.optInt("version", -1) != CHAPTER_INDEX_VERSION ||
                    root.optString("baseUri").takeIf(String::isNotEmpty) != baseUri
                ) {
                    emptyMap()
                } else {
                    val mangaObject = root.optJSONObject("manga")
                    if (mangaObject == null) {
                        emptyMap()
                    } else {
                        val map = mutableMapOf<String, ChapterIndex>()
                        mangaObject.keys().forEach { url ->
                            val indexObject = mangaObject.optJSONObject(url)
                            val array = indexObject?.optJSONArray("chapters")
                            if (array != null) {
                                val entries = mutableListOf<ChapterIndexEntry>()
                                for (i in 0 until array.length()) {
                                    val item = array.optJSONObject(i) ?: continue
                                    entries.add(
                                        ChapterIndexEntry(
                                            name = item.optString("name"),
                                            lastModified = item.optLong("lastModified", 0L),
                                            size = item.optLong("size", 0L),
                                            displayName = item.optString("displayName"),
                                            chapterNumber = item.optDouble("chapterNumber", -1.0).toFloat(),
                                            scanlator = item.optString("scanlator").takeIf { it.isNotEmpty() },
                                            dateUpload = item.optLong("dateUpload", 0L),
                                            hasComicInfo = item.optBoolean("hasComicInfo", false),
                                            pageCount = item.optInt("pageCount", 0),
                                        ),
                                    )
                                }
                                map[url] = ChapterIndex(entries)
                            }
                        }
                        map
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to load local source chapter index" }
            emptyMap()
        }
        cachedChapterIndexBaseUri = baseUri
    }

    private fun saveChapterIndex(index: Map<String, ChapterIndex>, baseUri: String?) {
        try {
            val mangaObject = JSONObject()
            index.forEach { (url, mangaIndex) ->
                val array = JSONArray()
                mangaIndex.chapters.forEach { entry ->
                    array.put(
                        JSONObject()
                            .put("name", entry.name)
                            .put("lastModified", entry.lastModified)
                            .put("size", entry.size)
                            .put("displayName", entry.displayName)
                            .put("chapterNumber", entry.chapterNumber.toDouble())
                            .put("scanlator", entry.scanlator.orEmpty())
                            .put("dateUpload", entry.dateUpload)
                            .put("hasComicInfo", entry.hasComicInfo)
                            .put("pageCount", entry.pageCount),
                    )
                }
                mangaObject.put(url, JSONObject().put("chapters", array))
            }
            val root = JSONObject()
                .put("version", CHAPTER_INDEX_VERSION)
                .put("baseUri", baseUri.orEmpty())
                .put("manga", mangaObject)

            writeLocalIndexAtomically(chapterIndexFile, root.toString())
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to save local source chapter index" }
        }
    }

    /**
     * Cheap detail-screen change check. This only lists direct children and never opens archives.
     * Unavailable or unexpectedly empty reads are treated as unchanged so entering a manga cannot
     * trigger a slow scan, or remove chapters, because of a transient document-provider failure.
     */
    suspend fun hasChapterFileChanges(
        mangaUrl: String,
        existingChapterUrls: Collection<String>,
    ): Boolean = withIOContext {
        val snapshot = getMangaDirectorySnapshot(
            mangaUrl = mangaUrl,
            confirmEmptyChapters = true,
            existingChapterUrls = existingChapterUrls,
        )

        val currentChapterUrls = chapterEntriesOf(snapshot.files, fresh = true).chapterFileNames
            .mapTo(linkedSetOf()) { "$mangaUrl/$it" }

        chapterFileSetChanged(
            existingChapterUrls = existingChapterUrls,
            currentChapterUrls = currentChapterUrls,
            isAccessible = snapshot.isAccessible,
            isConfirmedEmpty = snapshot.isConfirmedEmpty,
        )
    }

    private suspend fun getChapterList(
        manga: SManga,
        existingChapters: List<SChapter>,
        directorySnapshot: LocalSourceFileSystem.DirectorySnapshot? = null,
    ): List<SChapter> = withIOContext {
        val snapshot = directorySnapshot ?: getMangaDirectorySnapshot(manga.url)
        if (!snapshot.isAccessible) {
            error("Unable to read local manga directory: ${manga.url}")
        }
        val chapterEntries = chapterEntriesOf(snapshot.files, fresh = directorySnapshot == null)

        if (chapterEntries.count == 0 && existingChapters.isNotEmpty() && !snapshot.isConfirmedEmpty) {
            logcat(LogPriority.WARN) {
                "Ignoring an unexpected empty local chapter scan for ${manga.url}; keeping existing chapters"
            }
            return@withIOContext existingChapters
        }

        val entries = if (chapterEntries.isSingleChapter) {
            listOf(buildSingleChapterEntry(chapterEntries.singleChapterPages))
        } else {
            getChapterIndex(manga, chapterEntries.entries)
        }
        val chapters = entries.map { entry ->
            SChapter.create().apply {
                url = "${manga.url}/${entry.name}"
                name = entry.displayName
                date_upload = entry.dateUpload
                chapter_number = entry.chapterNumber
                scanlator = entry.scanlator
                if (entry.pageCount > 0) {
                    memo = JsonObject(mapOf(PAGE_COUNT_KEY to JsonPrimitive(entry.pageCount)))
                }
            }
        }

        // Copy the cover from the first chapter found if not available
        if (manga.thumbnail_url.isNullOrBlank()) {
            chapters.lastOrNull()?.let { chapter ->
                updateCover(chapter, manga)
            }
        }

        chapters
    }

    private suspend fun getMangaDirectorySnapshot(
        mangaUrl: String,
        confirmEmptyChapters: Boolean = false,
        existingChapterUrls: Collection<String> = emptyList(),
    ): LocalSourceFileSystem.DirectorySnapshot {
        ensureBaseDirectoryIdentity()
        var snapshot = fileSystem.getMangaDirectorySnapshot(mangaUrl)
        if (!snapshot.isAccessible || snapshot.hasExpectedFiles(confirmEmptyChapters)) return snapshot

        val knownNames = knownChapterNames(mangaUrl, existingChapterUrls)
        recoverChapterFiles(snapshot.directory, knownNames).takeIf(List<UniFile>::isNotEmpty)?.let { recovered ->
            return snapshot.copy(files = recovered, isConfirmedEmpty = false)
        }

        var allReadsAccessibleAndEmpty = true
        for (retryDelay in EMPTY_DIRECTORY_RETRY_DELAYS) {
            delay(retryDelay)
            snapshot = fileSystem.getMangaDirectorySnapshot(mangaUrl)
            if (!snapshot.isAccessible) return snapshot
            if (snapshot.hasExpectedFiles(confirmEmptyChapters)) return snapshot

            recoverChapterFiles(snapshot.directory, knownNames).takeIf(List<UniFile>::isNotEmpty)?.let { recovered ->
                return snapshot.copy(files = recovered, isConfirmedEmpty = false)
            }
            allReadsAccessibleAndEmpty = allReadsAccessibleAndEmpty && snapshot.isAccessible &&
                (if (confirmEmptyChapters) snapshot.files.none(Archive::isChapterEntry) else snapshot.files.isEmpty())
        }
        val hadSingleChapter = existingChapterUrls.any { url ->
            isSingleChapterEntryName(url.removePrefix("$mangaUrl/"))
        }
        val singleChapterUnconfirmedOnSaf =
            confirmEmptyChapters && hadSingleChapter && snapshot.directory?.filePath == null
        return snapshot.copy(
            // Exact child lookups are repeated along with the empty directory query. Only then is
            // an all-chapters deletion considered real; ordinary false-empty reads recover above.
            // A SAF single-chapter work has no child chapter file to verify by name, so never treat
            // a bare empty directory listing as confirmed deletion here.
            isConfirmedEmpty = allReadsAccessibleAndEmpty && !singleChapterUnconfirmedOnSaf,
        )
    }

    private fun LocalSourceFileSystem.DirectorySnapshot.hasExpectedFiles(confirmEmptyChapters: Boolean): Boolean {
        return if (confirmEmptyChapters) {
            // A folder of loose pages has no chapter entry, yet it is not empty: counting it as
            // one makes the detail screen skip the empty-directory retries that would otherwise
            // mark a perfectly readable single-chapter work as "confirmed empty".
            chapterEntriesOf(files, fresh = true).count > 0
        } else {
            files.isNotEmpty()
        }
    }

    /**
     * Some external-storage document providers intermittently return an empty children query for
     * a directory URI while exact child document URIs remain readable. The persisted name index
     * gives us enough information to resolve those children without scanning or opening archives.
     */
    private fun recoverChapterEntries(
        directory: UniFile?,
        knownNames: Collection<String>,
    ): List<LocalChapterFileEntry> {
        directory ?: return emptyList()
        return knownNames.mapNotNull { knownName ->
            chapterFileNameCandidates(knownName)
                .asSequence()
                .mapNotNull { candidate ->
                    val file = runCatching { fileSystem.resolveRelativeFile(directory, candidate) }.getOrNull()
                        ?: return@mapNotNull null
                    if (runCatching { file.exists() && Archive.isChapterEntry(file) }.getOrDefault(false)) {
                        val folderName = candidate.substringBefore(
                            '/',
                            missingDelimiterValue = "",
                        ).takeIf(String::isNotEmpty)
                        LocalChapterFileEntry(relName = candidate, file = file, folderName = folderName)
                    } else {
                        null
                    }
                }
                .firstOrNull()
        }.distinctBy { it.relName }
    }

    private fun recoverChapterFiles(
        directory: UniFile?,
        knownNames: Collection<String>,
    ): List<UniFile> {
        directory ?: return emptyList()
        val topNames = knownNames.map { it.substringBefore('/') }.distinct()
        return topNames.mapNotNull { topName ->
            chapterFileNameCandidates(topName)
                .asSequence()
                .mapNotNull { candidate -> runCatching { directory.findFile(candidate) }.getOrNull() }
                .firstOrNull { candidate ->
                    runCatching { candidate.exists() && Archive.isChapterEntry(candidate) }.getOrDefault(false)
                }
        }.distinctBy { it.name }
    }

    private fun knownChapterNames(
        mangaUrl: String,
        existingChapterUrls: Collection<String>,
    ): Set<String> {
        val exactFileNames = existingChapterUrls
            .mapNotNull { url -> url.removePrefix("$mangaUrl/").takeIf(String::isNotEmpty) }
            // A folder-level single chapter has no file to recover by name: the folder itself is
            // the chapter, so looking for a file called after it would only waste lookups.
            .filterNot(::isSingleChapterEntryName)
            .toSet()
        val exactBaseNames = exactFileNames.mapTo(HashSet(), ::chapterBaseName)
        val indexedBaseNames = loadPersistedChapterNames(mangaUrl)
            .filterNot { it in exactBaseNames }
        return exactFileNames + indexedBaseNames
    }

    private fun loadPersistedChapterNames(mangaUrl: String): List<String> {
        return try {
            val baseUri = fileSystem.getBaseDirectoryIdentityUri()
            chapterNamesIndexStore.readSnapshot(baseUri)?.manga?.get(mangaUrl).orEmpty()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to recover local chapter names for $mangaUrl" }
            emptyList()
        }
    }

    private fun loadPersistedChapterNamesIndex(): Map<String, Set<String>> {
        return try {
            val baseUri = fileSystem.getBaseDirectoryIdentityUri()
            chapterNamesIndexStore.readSnapshot(baseUri)
                ?.manga
                ?.mapValues { (_, names) -> names.toSet() }
                .orEmpty()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to load persisted local chapter names" }
            emptyMap()
        }
    }

    // Unused stuff
    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException("Unused")

    fun getFormat(chapter: SChapter): Format {
        try {
            val parts = chapter.url.split('/', limit = 2)
            val mangaDirectory = fileSystem.getBaseDirectory()
                ?.findFile(parts[0])
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
            // A folder whose pages sit directly in it has no chapter entry of its own: the folder
            // is the chapter, so the reader gets the folder and opens its loose pages.
            if (isSingleChapterChapter(chapter.url)) {
                return Format.Directory(mangaDirectory)
            }
            val chapterRelPath = parts.getOrNull(1)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
            return fileSystem.resolveRelativeFile(mangaDirectory, chapterRelPath)
                ?.let(Format.Companion::valueOf)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
        } catch (e: Format.UnknownFormatException) {
            throw Exception(context.stringResource(MR.strings.local_invalid_format), e)
        }
    }

    /** Whether [chapterUrl] addresses a folder whose pages sit directly in it. */
    fun isSingleChapterChapter(chapterUrl: String): Boolean {
        val parts = chapterUrl.split('/', limit = 2)
        return parts.size == 2 && isSingleChapterEntryName(parts[1])
    }

    /**
     * Extracts raw image bytes for a specific 0-based page from a local chapter (directory / archive / epub / pdf).
     * Used as a zero-bandwidth fallback when syncing cover page pointers across devices.
     */
    fun extractChapterPageBytes(chapterUrl: String, pageIndex: Int): ByteArray? {
        val targetIndex = pageIndex.coerceAtLeast(0)
        return try {
            val chapter = SChapter.create().apply { url = chapterUrl }
            when (val format = getFormat(chapter)) {
                is Format.Directory -> {
                    val pages = fileSystem.getFilesInDirectory(format.file)
                        .filter {
                            !it.isDirectory && !isChapterCoverName(it.name.orEmpty()) &&
                                PageImageName.isPage(it.name) {
                                    ImageUtil.findImageType { it.openInputStream() } != null
                                }
                        }
                        .sortedWith { f1, f2 ->
                            f1.name.orEmpty().compareToCaseInsensitiveNaturalPageOrder(
                                f2.name.orEmpty(),
                            )
                        }
                    val chosen = pages.getOrNull(targetIndex) ?: pages.firstOrNull()
                    chosen?.openInputStream()?.use { it.readBytes() }
                }
                is Format.Archive -> {
                    format.file.archiveReader(context).use { reader ->
                        val pages = reader.useEntries { entries ->
                            entries
                                .filter { Archive.isPageEntry(it.name, it.isFile) }
                                .sortedWith { f1, f2 ->
                                    f1.name.compareToCaseInsensitiveNaturalPageOrder(f2.name)
                                }
                                .filter { entry ->
                                    PageImageName.isPage(entry.name) {
                                        ImageUtil.findImageType { reader.getInputStream(entry.name)!! } != null
                                    }
                                }
                                .toList()
                        }
                        val chosen = pages.getOrNull(targetIndex) ?: pages.firstOrNull()
                        chosen?.let { reader.getInputStream(it.name)?.use { s -> s.readBytes() } }
                    }
                }
                is Format.Epub -> {
                    format.file.epubReader(context).use { epub ->
                        val pages = epub.getImagesFromPages()
                        val chosen = pages.getOrNull(targetIndex) ?: pages.firstOrNull()
                        chosen?.let { epub.getInputStream(it)?.use { s -> s.readBytes() } }
                    }
                }
                is Format.Pdf -> {
                    format.file.pdfReader(context).use { pdf ->
                        if (pdf.pageCount <= 0) return@use null
                        val clamped = targetIndex.coerceIn(0, pdf.pageCount - 1)
                        pdf.renderPageAsStream(
                            index = clamped,
                            maxWidth = PdfReader.COVER_MAX_SIZE,
                            maxHeight = PdfReader.COVER_MAX_SIZE,
                        ).use { it.readBytes() }
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Error extracting page $targetIndex from local chapter $chapterUrl" }
            null
        }
    }

    /**
     * Deletes the custom `cover.*` file inside a local manga folder and regenerates the default cover
     * from its first chapter (or loose page), updating listing caches accordingly.
     */
    suspend fun resetMangaCoverToDefault(mangaUrl: String): String? = withIOContext {
        coverManager.find(mangaUrl)?.delete()
        val files = fileSystem.getFilesInMangaDirectory(mangaUrl)
        val firstChapter = files
            .filter(Archive::isChapterEntry)
            .minWithOrNull { a, b ->
                a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty())
            }
        val regeneratedUri = if (firstChapter != null) {
            generateMangaCover(mangaUrl, firstChapter)
        } else {
            val looseCover = loosePages(files).minWithOrNull { a, b ->
                a.name.orEmpty().compareToCaseInsensitiveNaturalPageOrder(b.name.orEmpty())
            }
            looseCover?.uri?.toString()
        }
        refreshMangaCover(mangaUrl, regeneratedUri)
        regeneratedUri
    }

    private fun updateCover(chapter: SChapter, manga: SManga): UniFile? =
        updateCover(manga) { getFormat(chapter) }

    private inline fun updateCover(manga: SManga, getFormat: () -> Format): UniFile? {
        return try {
            when (val format = getFormat()) {
                is Format.Directory -> {
                    val entry = fileSystem.getFilesInDirectory(format.file)
                        .sortedWith { f1, f2 ->
                            f1.name.orEmpty().compareToCaseInsensitiveNaturalPageOrder(
                                f2.name.orEmpty(),
                            )
                        }
                        .find {
                            !it.isDirectory && !isChapterCoverName(it.name.orEmpty()) &&
                                PageImageName.isPage(it.name) {
                                    ImageUtil.findImageType { it.openInputStream() } != null
                                }
                        }

                    entry?.let { coverManager.update(manga, it.openInputStream()) }
                }
                is Format.Archive -> {
                    format.file.archiveReader(context).use { reader ->
                        val entry = reader.useEntries { entries ->
                            entries
                                .filter { Archive.isPageEntry(it.name, it.isFile) }
                                .sortedWith { f1, f2 ->
                                    f1.name.compareToCaseInsensitiveNaturalPageOrder(f2.name)
                                }
                                .find { entry ->
                                    PageImageName.isPage(entry.name) {
                                        ImageUtil.findImageType { reader.getInputStream(entry.name)!! } != null
                                    }
                                }
                        }

                        entry?.let { coverManager.update(manga, reader.getInputStream(it.name)!!) }
                    }
                }
                is Format.Epub -> {
                    format.file.epubReader(context).use { epub ->
                        val entry = epub.getImagesFromPages().firstOrNull()

                        entry?.let { coverManager.update(manga, epub.getInputStream(it)!!) }
                    }
                }
                is Format.Pdf -> {
                    // The first page is rendered rather than copied, so the cover file ends up
                    // holding image bytes like every other format's does.
                    format.file.pdfReader(context).use { pdf ->
                        if (pdf.pageCount == 0) return@use null
                        coverManager.update(
                            manga,
                            pdf.renderPageAsStream(
                                index = 0,
                                maxWidth = PdfReader.COVER_MAX_SIZE,
                                maxHeight = PdfReader.COVER_MAX_SIZE,
                            ),
                        )
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error updating cover for ${manga.title}" }
            null
        }
    }

    companion object {
        const val ID = 0L
        const val HELP_URL = "https://mihon.app/docs/guides/local-source/"
        const val PAGE_SIZE = 50

        private const val PAGE_COUNT_KEY = "mihon.pageCount"

        private val LATEST_THRESHOLD = 7.days.inWholeMilliseconds

        private val LISTING_CACHE_TTL = 10.minutes
        private val LISTING_MAX_AGE = 24.hours
        private val LISTING_RETRY_COOLDOWN = 2.seconds
        private val BASE_SNAPSHOT_CACHE_MILLIS = 2.seconds.inWholeMilliseconds
        private val EMPTY_DIRECTORY_RETRY_DELAYS = listOf(150L, 350L, 750L)
        private const val MAX_CONCURRENT_COVER_LOOKUPS = 16
        private const val MAX_CONCURRENT_CHAPTER_NAME_LOOKUPS = 16
        private const val MAX_CONCURRENT_CHAPTER_INDEX_BUILDS = 16
        private const val MAX_CONCURRENT_CHAPTER_CHANGE_SCANS = 16
        private const val CHAPTER_INDEX_SAVE_DEBOUNCE_MILLIS = 750L

        // Order-by selections of the local library. Indices are persisted, so only
        // append new values.
        const val ORDER_BY_TITLE = 0
        const val ORDER_BY_DATE = 1
        const val ORDER_BY_CHAPTER_COUNT = 2

        // 5: 3-tier work container folders count as 1 top-level entry per folder on artist cards.
        private const val LEGACY_TOP_LEVEL_COUNT_INDEX_VERSION = 5
        private const val LISTING_INDEX_VERSION = 6

        // 6: chapter entries support 3-tier `<subfolder>/<episode>` relative paths.
        private const val CHAPTER_INDEX_VERSION = 6

        // 3: expands 3-tier folder names cleanly for search and invalidates stale v2 caches.
        private const val CHAPTER_NAMES_INDEX_VERSION = 3

        /**
         * Memo key used to carry the chapter name that matched a search query
         * from the source to the browse UI (not user-visible).
         */
        const val MATCHED_CHAPTER_KEY = "mihon.matchedChapter"
    }
}

internal fun shouldReuseListingAfterUnexpectedEmptyScan(
    scannedDirectoryCount: Int,
    persistedEntryCount: Int,
): Boolean {
    return scannedDirectoryCount == 0 &&
        persistedEntryCount > 0
}

/**
 * Whether a listing scan may write its result to the persisted index.
 *
 * A scan that found nothing must not create or refresh an empty snapshot: with no prior index
 * (a fresh install), one transient empty read from the directory would otherwise be persisted,
 * and every later cold start would then trust that empty record for a full day while the
 * library sits untouched on disk. Writing an empty result is still allowed when it empties a
 * previously populated index - that transition only happens behind the confirmed-deletion
 * checks, so it reflects a real deletion rather than an unread glitch.
 */
internal fun shouldPersistListingAfterScan(
    scannedEntryCount: Int,
    persistedEntryCount: Int,
): Boolean {
    return scannedEntryCount > 0 || persistedEntryCount > 0
}

/**
 * Whether a cold start may serve the persisted listing as-is.
 *
 * A readable directory is re-scanned rather than trusting an empty persisted index: such an
 * index can only come from an older version's glitched scan (new ones are no longer written),
 * and trusting it would keep the library hidden for up to a full day even though the folders
 * are right there. An unreadable directory confirms nothing, so whatever is persisted - empty
 * included - remains the last known answer until access returns.
 */
internal fun shouldReusePersistedListing(
    isAccessible: Boolean,
    hasEntries: Boolean,
    isFresh: Boolean,
): Boolean {
    return !isAccessible || (hasEntries && isFresh)
}

internal fun resolvedLocalChapterCount(
    scannedChapterFiles: Set<String>?,
    measuredChapterCount: Int,
    previousConfirmedChapterCount: Int? = null,
): Int {
    return scannedChapterFiles?.size
        ?: measuredChapterCount.takeIf { it > 0 }
        ?: previousConfirmedChapterCount?.takeIf { it > 0 }
        ?: measuredChapterCount
}

/**
 * Outcome of matching a local manga against a search query.
 *
 * [matchedChapter] is the name the browse UI should credit for the hit, or null when only the manga
 * title matched and no chapter deserves the credit.
 */
internal data class LocalSearchMatch(val matchedChapter: String?)

/**
 * Decides whether a local manga matches [query], and which chapter name the browse UI should credit
 * for the hit.
 *
 * A chapter is enough to find its manga, so the manga title, its chapter file names and the manually
 * assigned Chinese translated names are all searched - the text only has to appear in one of them.
 * Normalization matches library search, otherwise a translated name would be reachable from the
 * library that stores it but not from the local source it belongs to.
 *
 * File names stay authoritative, so a translated name is only credited when no file name matched.
 *
 * Returns null when the manga must be filtered out.
 */
internal fun localSearchMatch(
    query: String,
    title: String,
    chapterNames: List<String>,
    translatedNames: List<String>,
): LocalSearchMatch? {
    chapterNames.firstOrNull { it.containsSearch(query) }?.let { return LocalSearchMatch(it) }
    translatedNames.firstOrNull { it.containsSearch(query) }?.let { return LocalSearchMatch(it) }
    return if (title.containsSearch(query)) LocalSearchMatch(null) else null
}

internal fun chapterFileNameCandidates(knownName: String): List<String> {
    if (chapterBaseName(knownName) != knownName) return listOf(knownName)
    return buildList {
        add(knownName)
        LOCAL_CHAPTER_FILE_EXTENSIONS.forEach { extension -> add("$knownName.$extension") }
    }
}

private fun Collection<String>.isConfirmedMissing(lookup: (String) -> LocalSourceDirectoryEntryState): Boolean =
    isNotEmpty() && all { lookup(it) == LocalSourceDirectoryEntryState.MISSING }

/**
 * Strips a supported chapter-file extension so a file name and the chapter name the scanner
 * derives from it can be compared. Also used by the translation export, which builds the same
 * names for files the database has not learned about yet.
 */
fun chapterBaseName(fileName: String): String {
    val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
    return if (extension.lowercase() in LOCAL_CHAPTER_FILE_EXTENSIONS) {
        fileName.removeSuffix(".$extension")
    } else {
        fileName
    }
}

internal fun expandSearchableChapterNames(fileNames: Collection<String>): List<String> {
    if (fileNames.isEmpty()) return emptyList()
    val out = LinkedHashSet<String>(fileNames.size)
    for (raw in fileNames) {
        val base = chapterBaseName(raw)
        if (base.isEmpty()) continue
        val slash = base.indexOf('/')
        if (slash > 0) {
            out.add(base.substring(0, slash))
        }
        out.add(base)
    }
    return out.toList()
}

private val LOCAL_CHAPTER_FILE_EXTENSIONS = listOf(
    "cbz",
    "zip",
    "cbr",
    "rar",
    "cb7",
    "7z",
    "cbt",
    "tar",
    "epub",
    "pdf",
)

internal data class LocalPage<T>(
    val items: List<T>,
    val hasNextPage: Boolean,
    val itemsBefore: Int,
    val itemsAfter: Int,
)

internal fun <T> List<T>.localPage(page: Int, pageSize: Int): LocalPage<T> {
    require(pageSize > 0)
    val start = (page.coerceAtLeast(1) - 1) * pageSize
    if (start >= size) return LocalPage(emptyList(), false, size, 0)
    val end = (start + pageSize).coerceAtMost(size)
    return LocalPage(
        items = subList(start, end),
        hasNextPage = end < size,
        itemsBefore = start,
        itemsAfter = size - end,
    )
}

fun Manga.isLocal(): Boolean = source == LocalSource.ID

fun Source.isLocal(): Boolean = id == LocalSource.ID

fun DomainSource.isLocal(): Boolean = id == LocalSource.ID
