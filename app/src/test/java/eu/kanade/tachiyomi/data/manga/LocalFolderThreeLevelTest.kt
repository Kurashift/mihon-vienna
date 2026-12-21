package eu.kanade.tachiyomi.data.manga

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupLocalFolder
import eu.kanade.tachiyomi.ui.manga.ChapterTitleTranslationCodec
import eu.kanade.tachiyomi.ui.manga.ChapterTitleTranslationDocument
import eu.kanade.tachiyomi.ui.manga.ChapterTitleTranslationEntry
import eu.kanade.tachiyomi.ui.manga.LocalLibraryChapterTitleTranslationDocument
import eu.kanade.tachiyomi.ui.reader.randomPoolCandidateGroups
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class LocalFolderThreeLevelTest {

    @Test
    fun `extractFolderRelPath distinguishes 2-level direct chapter and 3-level work folder`() {
        assertNull(LocalFolderStore.extractFolderRelPath("ArtistA", "ArtistA/OneShot.cbz"))
        assertNull(LocalFolderStore.extractFolderRelPath("ArtistA", "ArtistA"))
        assertEquals(
            "ArtistA/SeriesX",
            LocalFolderStore.extractFolderRelPath("ArtistA", "ArtistA/SeriesX/001.cbz"),
        )
        assertEquals(
            "ArtistA/SeriesX",
            LocalFolderStore.extractFolderRelPathFromChapterUrl("ArtistA/SeriesX/001.cbz"),
        )
        assertNull(LocalFolderStore.extractFolderRelPathFromChapterUrl("ArtistA/OneShot.cbz"))
        assertEquals(
            "folder:ArtistA/SeriesX",
            LocalFolderStore.topLevelEntryKey("ArtistA", "ArtistA/SeriesX/001.cbz"),
        )
        assertEquals(
            "folder:ArtistA/SeriesX",
            LocalFolderStore.topLevelEntryKey("ArtistA", "ArtistA/SeriesX/002.cbz"),
        )
    }

    @Test
    fun `randomPoolCandidateGroups picks earliest unread episode inside 3-level folder`() {
        val ep1 = Chapter.create().copy(
            id = 1L,
            mangaId = 10L,
            url = "ArtistA/SeriesX/001.cbz",
            name = "001",
            read = true,
            sourceOrder = 0L,
        )
        val ep2 = Chapter.create().copy(
            id = 2L,
            mangaId = 10L,
            url = "ArtistA/SeriesX/002.cbz",
            name = "002",
            read = false,
            sourceOrder = 1L,
        )
        val ep3 = Chapter.create().copy(
            id = 3L,
            mangaId = 10L,
            url = "ArtistA/SeriesX/003.cbz",
            name = "003",
            read = false,
            sourceOrder = 2L,
        )
        val groups = randomPoolCandidateGroups(listOf(ep3, ep1, ep2))
        assertEquals(1, groups.size)
        // 抽中该文件夹时首位必为最早未读话 ep2
        assertEquals(2L, groups.single().first().id)
    }

    @Test
    fun `BackupLocalFolder round-trips through Backup protobuf tag 110`() {
        val original = Backup(
            backupManga = emptyList(),
            backupLocalFolders = listOf(
                BackupLocalFolder(
                    mangaUrl = "ArtistA",
                    folderRelPath = "ArtistA/SeriesX",
                    translatedTitle = "系列X中文名",
                    customOrder = 3L,
                    customCover = byteArrayOf(1, 2, 3, 4),
                    coverSourceChapterRel = "ArtistA/SeriesX/001.cbz",
                    coverSourcePageIndex = 2L,
                    updatedAt = 1734567890000L,
                ),
            ),
        )
        val bytes = ProtoBuf.encodeToByteArray(original)
        val decoded = ProtoBuf.decodeFromByteArray<Backup>(bytes)
        assertEquals(1, decoded.backupLocalFolders.size)
        val f = decoded.backupLocalFolders.single()
        assertEquals("ArtistA", f.mangaUrl)
        assertEquals("ArtistA/SeriesX", f.folderRelPath)
        assertEquals("系列X中文名", f.translatedTitle)
        assertEquals(3L, f.customOrder)
        assertEquals("ArtistA/SeriesX/001.cbz", f.coverSourceChapterRel)
        assertEquals(2L, f.coverSourcePageIndex)
        assertEquals(1734567890000L, f.updatedAt)
        assertTrue(f.customCover!!.contentEquals(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun `translation codec preserves 3-level relative chapter path`() {
        val manga = Manga.create().copy(id = 1L, url = "ArtistA", title = "ArtistA")
        val diskFiles = setOf("SeriesX/001.cbz", "OneShot.cbz")
        val chapters = ChapterTitleTranslationCodec.diskBackedChapters(
            mangaId = 1L,
            mangaUrl = "ArtistA",
            dbChapters = emptyList(),
            diskFileNames = diskFiles,
        )
        assertEquals(setOf("ArtistA/SeriesX/001.cbz", "ArtistA/OneShot.cbz"), chapters.map { it.url }.toSet())

        val doc = LocalLibraryChapterTitleTranslationDocument(
            mangas = listOf(
                ChapterTitleTranslationDocument(
                    mangaId = 0L,
                    mangaTitle = "ArtistA",
                    mangaUrl = "ArtistA",
                    chapters = listOf(
                        ChapterTitleTranslationEntry(
                            chapterId = 0L,
                            originalTitle = "001",
                            originalUrl = "ArtistA/SeriesX/001.cbz",
                            translatedTitle = "第一话",
                        ),
                    ),
                ),
            ),
        )
        val plan = ChapterTitleTranslationCodec.planLocalLibraryImport(
            document = doc,
            currentMangas = emptyList(),
            diskChapterFileNamesByMangaUrl = mapOf("ArtistA" to diskFiles),
        )
        val pending = plan.pendingByMangaUrl["ArtistA"].orEmpty()
        assertEquals(1, pending.size)
        assertEquals("SeriesX/001.cbz", pending.single().fileName)
        assertEquals("第一话", pending.single().translatedName)
    }
}
