package tachiyomi.source.local

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.source.local.io.readDirectPathsFallback
import java.nio.file.Files
import java.nio.file.Path

class LocalThreeLevelFolderTest {

    @Test
    fun `topLevelLocalEntryCount counts 3-level work folder as 1 entry`() {
        val entries = listOf(
            "OneShot.cbz",
            "SeriesA/001.cbz",
            "SeriesA/002.cbz",
            "SeriesA/003.cbz",
            "SeriesB/001.cbz",
            "SeriesB/002.cbz",
            "LooseDir",
        )
        // OneShot.cbz (1) + SeriesA (1) + SeriesB (1) + LooseDir (1) = 4
        assertEquals(4, topLevelLocalEntryCount(entries))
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
}
