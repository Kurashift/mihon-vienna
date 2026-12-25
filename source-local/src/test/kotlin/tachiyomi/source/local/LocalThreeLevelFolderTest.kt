package tachiyomi.source.local

import com.hippo.unifile.UniFile
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.storage.service.LocalSourceDirectoryEntryState
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.readDirectPathsFallback
import java.nio.file.Files
import java.nio.file.Path

class LocalThreeLevelFolderTest {

    @Test
    fun `resolvedLocalChapterCount counts actual episodes across 3-level work folders`() {
        val entries = setOf(
            "OneShot.cbz",
            "SeriesA/001.cbz",
            "SeriesA/002.cbz",
            "SeriesA/003.cbz",
            "SeriesB/001.cbz",
            "SeriesB/002.cbz",
            "LooseDir",
        )
        // Actual total chapters = 7 (aligned with card badges and Mienna PC chapter_count)
        assertEquals(7, resolvedLocalChapterCount(entries, measuredChapterCount = 0))
    }

    @Test
    fun `readDirectPathsFallback walks up to 3 levels cleanly`(@TempDir tempRoot: Path) {
        val artist = tempRoot.resolve("ArtistA")
        val workFolder = artist.resolve("MultiEpSeries")
        Files.createDirectories(workFolder)
        val oneShot = artist.resolve("OneShot.cbz").apply { Files.write(this, byteArrayOf(1, 2, 3)) }
        val ep1 = workFolder.resolve("001.cbz").apply { Files.write(this, byteArrayOf(1, 2, 3)) }
        val ep2 = workFolder.resolve("002.cbz").apply { Files.write(this, byteArrayOf(1, 2, 3)) }
        val cover = workFolder.resolve("cover.jpg").apply { Files.write(this, byteArrayOf(1, 2, 3)) }

        val paths = readDirectPathsFallback(tempRoot.toFile(), maxDepth = 3)?.toSet().orEmpty()
        assertTrue(artist.toFile().absolutePath in paths)
        assertTrue(workFolder.toFile().absolutePath in paths)
        assertTrue(oneShot.toFile().absolutePath in paths)
        assertTrue(ep1.toFile().absolutePath in paths)
        assertTrue(ep2.toFile().absolutePath in paths)
        assertTrue(cover.toFile().absolutePath in paths)
    }

    @Test
    fun `resolveRelativeEntryState preserves UNKNOWN on transient SAF lookup`() {
        val storageManager = mockk<StorageManager>(relaxed = true)
        val fileSystem = LocalSourceFileSystem(storageManager)
        val artistDir = mockk<UniFile>(relaxed = true) {
            every { filePath } returns null
        }
        val seriesDir = mockk<UniFile>(relaxed = true) {
            every { filePath } returns null
        }
        every { artistDir.findFile("SeriesA") } returns seriesDir
        every { storageManager.createLocalSourceChildStateLookup(artistDir) } returns { name ->
            if (name == "SeriesA") LocalSourceDirectoryEntryState.EXISTS else LocalSourceDirectoryEntryState.MISSING
        }
        every { storageManager.createLocalSourceChildStateLookup(seriesDir) } returns { name ->
            when (name) {
                "001.cbz" -> LocalSourceDirectoryEntryState.UNKNOWN
                "gone.cbz" -> LocalSourceDirectoryEntryState.MISSING
                else -> LocalSourceDirectoryEntryState.EXISTS
            }
        }

        assertEquals(
            LocalSourceDirectoryEntryState.UNKNOWN,
            fileSystem.resolveRelativeEntryState(artistDir, "SeriesA/001.cbz"),
        )
        assertEquals(
            LocalSourceDirectoryEntryState.MISSING,
            fileSystem.resolveRelativeEntryState(artistDir, "SeriesA/gone.cbz"),
        )
        assertEquals(
            LocalSourceDirectoryEntryState.EXISTS,
            fileSystem.resolveRelativeEntryState(artistDir, "SeriesA/002.cbz"),
        )
        assertEquals(
            LocalSourceDirectoryEntryState.MISSING,
            fileSystem.resolveRelativeEntryState(artistDir, "../escape.cbz"),
        )
    }
}
