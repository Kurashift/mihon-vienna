package eu.kanade.tachiyomi.data.local

import android.content.Context
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalChapterRefreshCommit
import tachiyomi.source.local.LocalChapterSyncScan
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager

class LocalLibraryChapterRefreshServiceTest {

    @Test
    fun `local detail update flags unremoved deleted chapters when localScan is null`() = runTest {
        val manga = Manga.create().copy(id = 1L, source = LocalSource.ID, url = "Takunomi", title = "Takunomi")
        val staleEp1 = Chapter.create().copy(
            id = 10L,
            mangaId = 1L,
            url = "Takunomi/援助交配5+if [Chinese]/001_本篇.cbz",
            name = "001_本篇",
        )
        val staleEp2 = Chapter.create().copy(
            id = 11L,
            mangaId = 1L,
            url = "Takunomi/援助交配5+if [Chinese]/002_外传if.cbz",
            name = "002_外传if",
        )
        val flatDiskChapter = SChapter.create().apply {
            url = "Takunomi/援助交配5+if [Chinese].cbz"
            name = "援助交配5+if [Chinese]"
        }
        val chapterRepository = mockk<ChapterRepository>()
        coEvery { chapterRepository.getChapterByMangaId(1L, false) } returns listOf(staleEp1, staleEp2)
        coEvery { chapterRepository.applySourceSync(emptyList(), any(), emptyList()) } answers { secondArg() }

        val mangaRepository = mockk<MangaRepository>(relaxed = true)
        coEvery { mangaRepository.getMangaByIdOrNull(1L) } returns manga

        val localSource = mockk<LocalSource>(relaxed = true)
        every { localSource.id } returns LocalSource.ID
        coEvery { localSource.getMangaUpdate(any(), any(), true, true) } returns SMangaUpdate(
            manga = SManga.create().apply {
                url = "Takunomi"
                title = "Takunomi"
            },
            chapters = listOf(flatDiskChapter),
        )

        val updateMangaFromRemote = createUpdateMangaFromRemote(localSource, chapterRepository, mangaRepository)

        val result = updateMangaFromRemote(
            source = localSource,
            manga = manga,
            fetchDetails = true,
            fetchChapters = true,
            manualFetch = true,
        ).getOrThrow()

        assertTrue(result.hasUnremovedLocalChapters)
        assertEquals(listOf("Takunomi/援助交配5+if [Chinese].cbz"), result.newChapters.map { it.url })
    }

    @Test
    fun `local detail update does not flag unremoved chapters when disk still has all existing chapters`() = runTest {
        val manga = Manga.create().copy(id = 1L, source = LocalSource.ID, url = "Takunomi", title = "Takunomi")
        val existing = Chapter.create().copy(
            id = 10L,
            mangaId = 1L,
            url = "Takunomi/援助交配5+if [Chinese].cbz",
            name = "援助交配5+if [Chinese]",
        )
        val diskChapter = SChapter.create().apply {
            url = "Takunomi/援助交配5+if [Chinese].cbz"
            name = "援助交配5+if [Chinese]"
        }
        val chapterRepository = mockk<ChapterRepository>()
        coEvery { chapterRepository.getChapterByMangaId(1L, false) } returns listOf(existing)
        coEvery { chapterRepository.applySourceSync(any(), any(), any()) } answers { secondArg() }

        val mangaRepository = mockk<MangaRepository>(relaxed = true)
        coEvery { mangaRepository.getMangaByIdOrNull(1L) } returns manga

        val localSource = mockk<LocalSource>(relaxed = true)
        every { localSource.id } returns LocalSource.ID
        coEvery { localSource.getMangaUpdate(any(), any(), true, true) } returns SMangaUpdate(
            manga = SManga.create().apply {
                url = "Takunomi"
                title = "Takunomi"
            },
            chapters = listOf(diskChapter),
        )

        val updateMangaFromRemote = createUpdateMangaFromRemote(localSource, chapterRepository, mangaRepository)

        val result = updateMangaFromRemote(
            source = localSource,
            manga = manga,
            fetchDetails = true,
            fetchChapters = true,
            manualFetch = true,
        ).getOrThrow()

        assertFalse(result.hasUnremovedLocalChapters)
    }

    @Test
    fun `refresh forwards forceObserveMangaUrls and relocates moved chapters before updating`() = runTest {
        val oldManga = Manga.create().copy(id = 1L, source = LocalSource.ID, url = "AuthorA", title = "AuthorA")
        val newManga = Manga.create().copy(id = 2L, source = LocalSource.ID, url = "AuthorB", title = "AuthorB")
        val movedChapter = Chapter.create().copy(
            id = 100L,
            mangaId = 1L,
            url = "AuthorA/Moved.cbz",
            name = "Moved",
        )
        val scan = mockk<LocalChapterSyncScan>()
        every { scan.isRootReadable } returns true
        every { scan.isReliable } returns true
        every { scan.unavailableMangaUrls } returns emptySet()
        every { scan.changedMangaUrls } returns setOf("AuthorA", "AuthorB")
        every { scan.removedMangaUrls } returns emptySet()
        every { scan.previousChapterFileNamesByMangaUrl } returns mapOf(
            "AuthorA" to setOf("Moved.cbz", "Deleted.cbz"),
            "AuthorB" to emptySet(),
        )
        every { scan.chapterFileNamesByMangaUrl } returns mapOf(
            "AuthorA" to emptySet(),
            "AuthorB" to setOf("Moved.cbz"),
        )

        val localSource = mockk<LocalSource>()
        coEvery {
            localSource.scanChapterChanges(
                lastSuccessfulBaseDirectoryLastModified = 0L,
                reuseUnchangedFolders = false,
                forceObserveMangaUrls = setOf("AuthorA"),
            )
        } returns scan
        every { localSource.isCurrentChapterScan(scan) } returns true
        coEvery {
            localSource.commitChapterRefresh(scan, setOf("AuthorA", "AuthorB"), emptySet())
        } returns LocalChapterRefreshCommit(changed = true, indexSaved = true)

        val mangaRepository = mockk<MangaRepository>()
        coEvery { mangaRepository.getMangaIdsBySourceId(LocalSource.ID) } returns mapOf(
            "AuthorA" to 1L,
            "AuthorB" to 2L,
        )
        coEvery { mangaRepository.getMangaByUrlAndSourceId("AuthorA", LocalSource.ID) } returns oldManga
        coEvery { mangaRepository.getMangaByUrlAndSourceId("AuthorB", LocalSource.ID) } returns newManga

        val chapterRepository = mockk<ChapterRepository>(relaxed = true)
        coEvery { chapterRepository.getChaptersByMangaIds(listOf(1L, 2L)) } returns listOf(movedChapter)
        coEvery { chapterRepository.getChapterById(100L) } returns movedChapter

        val historyRepository = mockk<HistoryRepository>(relaxed = true)
        val networkToLocalManga = mockk<NetworkToLocalManga>(relaxed = true)
        val updateMangaFromRemote = mockk<UpdateMangaFromRemote>()
        coEvery {
            updateMangaFromRemote(
                source = localSource,
                manga = any(),
                fetchChapters = true,
                localScan = scan,
            )
        } returns Result.success(mockk(relaxed = true))

        val deletionService = mockk<LocalEntryDeletionService>()
        every { deletionService.progress } returns MutableStateFlow(null)

        val coverManager = mockk<LocalChapterCoverManager>(relaxed = true)
        val service = LocalLibraryChapterRefreshService(
            context = mockk<Context>(relaxed = true),
            mangaRepository = mangaRepository,
            chapterRepository = chapterRepository,
            historyRepository = historyRepository,
            networkToLocalManga = networkToLocalManga,
            updateMangaFromRemote = updateMangaFromRemote,
            deletionService = deletionService,
            coverManager = coverManager,
            isTransferRunning = { false },
        )

        val result = service.refresh(
            local = localSource,
            quiet = false,
            forceObserveMangaUrls = setOf("AuthorA"),
        )

        assertEquals(LocalChapterRefreshResult.UPDATED, result)
        coVerify(exactly = 1) {
            chapterRepository.relocateAll(
                listOf(
                    ChapterUpdate(
                        id = 100L,
                        mangaId = 2L,
                        url = "AuthorB/Moved.cbz",
                    ),
                ),
            )
        }
        coVerify(exactly = 1) {
            updateMangaFromRemote(
                source = localSource,
                manga = oldManga,
                fetchChapters = true,
                localScan = scan,
            )
        }
    }

    @Test
    fun `refresh returns BUSY without scanning while a transfer is active`() = runTest {
        val localSource = mockk<LocalSource>(relaxed = true)
        val deletionService = mockk<LocalEntryDeletionService>()
        every { deletionService.progress } returns MutableStateFlow(null)
        val service = LocalLibraryChapterRefreshService(
            context = mockk<Context>(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            chapterRepository = mockk(relaxed = true),
            historyRepository = mockk(relaxed = true),
            networkToLocalManga = mockk(relaxed = true),
            updateMangaFromRemote = mockk(relaxed = true),
            deletionService = deletionService,
            coverManager = mockk(relaxed = true),
            isTransferRunning = { true },
        )

        val result = service.refresh(local = localSource, quiet = false, forceObserveMangaUrls = setOf("AuthorA"))

        assertEquals(LocalChapterRefreshResult.BUSY, result)
        coVerify(exactly = 0) { localSource.scanChapterChanges(any(), any(), any()) }
    }

    private fun createUpdateMangaFromRemote(
        localSource: LocalSource,
        chapterRepository: ChapterRepository,
        mangaRepository: MangaRepository,
    ): UpdateMangaFromRemote {
        val sourceManager = mockk<SourceManager>()
        every { sourceManager.getOrStub(LocalSource.ID) } returns localSource
        val downloadManager = mockk<DownloadManager>(relaxed = true)
        val downloadProvider = mockk<DownloadProvider>(relaxed = true)
        val shouldUpdateDbChapter = mockk<ShouldUpdateDbChapter>()
        coEvery { shouldUpdateDbChapter.await(any(), any()) } returns false
        val updateManga = mockk<UpdateManga>(relaxed = true)
        val getExcludedScanlators = mockk<GetExcludedScanlators>()
        coEvery { getExcludedScanlators.await(any()) } returns emptySet()
        val syncChaptersWithSource = SyncChaptersWithSource(
            downloadManager = downloadManager,
            downloadProvider = downloadProvider,
            chapterRepository = chapterRepository,
            shouldUpdateDbChapter = shouldUpdateDbChapter,
            updateManga = updateManga,
            getChaptersByMangaId = GetChaptersByMangaId(chapterRepository),
            getExcludedScanlators = getExcludedScanlators,
        )
        return UpdateMangaFromRemote(
            sourceManager = sourceManager,
            chapterRepository = chapterRepository,
            mangaRepository = mangaRepository,
            syncChaptersWithSource = syncChaptersWithSource,
            coverCache = mockk<CoverCache>(relaxed = true),
            libraryPreferences = mockk<LibraryPreferences>(relaxed = true),
            downloadManager = downloadManager,
        )
    }
}
