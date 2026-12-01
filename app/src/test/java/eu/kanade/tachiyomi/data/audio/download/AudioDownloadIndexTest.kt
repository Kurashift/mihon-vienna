package eu.kanade.tachiyomi.data.audio.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

class AudioDownloadIndexTest {

    @TempDir
    lateinit var tempDir: File

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `persists index and rebuilds from work metadata when app index cache is missing`() = runTest {
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val indexFile = File(tempDir, "state/downloads_index.json")
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val index = AudioDownloadIndex(indexFile, provider, json)

        val work = Work(id = 998877L, title = "Night Whisper", name = "Studio")
        val (dirName, workDir) = provider.getWorkDir(work, createIfMissing = true)!!
        val chapterDir = provider.resolveFolder(workDir, "Chapter 1", createIfMissing = true)!!
        val mediaFile = provider.findOrCreateFile(chapterDir, "01.flac")
        mediaFile.openOutputStream().use { it.write(ByteArray(1024) { 7 }) }

        val track = AudioDownloadedTrack(
            downloadKey = "998877\u0000chapter 1\u000001\u0000audio",
            trackKey = "998877\u0000chapter 1\u000001",
            workId = work.id,
            folderPath = "Chapter 1",
            trackTitle = "01.flac",
            fileName = "01.flac",
            relativePath = "Chapter 1/01.flac",
            formatExtension = "flac",
            qualityMode = AudioQualityMode.QUALITY_FIRST,
            sizeBytes = 1024L,
        )
        index.recordTrackDownloaded(work, dirName, track, totalCatalogTrackCount = 3)

        // Fresh index reads persisted snapshot immediately.
        val reloaded = AudioDownloadIndex(indexFile, provider, json)
        assertEquals(1, reloaded.totalWorkCount())
        assertEquals(1024L, reloaded.totalSizeBytes())
        assertNotNull(reloaded.resolveTrackFile(work.id, track.downloadKey))

        // Delete app index file and rebuild purely from `.work.json` under downloads/ASMR/.
        assertTrue(indexFile.delete())
        val rebuilt = AudioDownloadIndex(indexFile, provider, json)
        assertEquals(0, rebuilt.totalWorkCount())
        rebuilt.verifyAndRebuildFromDisk()
        assertEquals(1, rebuilt.totalWorkCount())
        assertEquals("Night Whisper", rebuilt.getWork(work.id)?.work?.title)
        assertEquals(1024L, rebuilt.getTrack(work.id, track.downloadKey)?.sizeBytes)
    }

    @Test
    fun `preserves index when SAF directory listing transiently returns empty`() = runTest {
        val indexFile = File(tempDir, "state/downloads_index.json")
        val fakeWorkDir = mockk<UniFile> {
            every { exists() } returns true
            every { isDirectory } returns true
            every { name } returns "RJ100 Test"
        }
        val fakeAsmrRoot = mockk<UniFile> {
            every { isDirectory } returns true
            every { listFiles() } returns emptyArray()
            every { findFile("RJ100 Test") } returns fakeWorkDir
        }
        val fakeDownloads = mockk<UniFile> {
            every { findFile(AudioDownloadProvider.ASMR_DIR_NAME) } returns fakeAsmrRoot
            every { listFiles() } returns arrayOf(fakeAsmrRoot)
        }
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { fakeDownloads },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val index = AudioDownloadIndex(indexFile, provider, json)
        val work = Work(id = 100L, title = "Test")
        val track = AudioDownloadedTrack(
            downloadKey = "100\u000001\u0000audio",
            trackKey = "100\u000001",
            workId = 100L,
            trackTitle = "01.mp3",
            fileName = "01.mp3",
            relativePath = "01.mp3",
        )
        // Persist initial entry without touching mock workDir metadata write.
        every { fakeWorkDir.findFile(any()) } returns null
        every { fakeWorkDir.createFile(any()) } returns null
        index.recordTrackDownloaded(work, "RJ100 Test", track)

        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking { index.verifyAndRebuildFromDisk() }
        }
        assertEquals(1, index.totalWorkCount())
    }

    @Test
    fun `removes externally deleted track on verify and honors deferred deletion protection`() = runTest {
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val indexFile = File(tempDir, "state/downloads_index.json")
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val index = AudioDownloadIndex(indexFile, provider, json)
        val work = Work(id = 200L, title = "Cleanup Work")
        val (dirName, workDir) = provider.getWorkDir(work, createIfMissing = true)!!
        val oldFile = provider.findOrCreateFile(workDir, "01.mp3")
        oldFile.openOutputStream().use { it.write("old".toByteArray()) }
        val newFile = provider.findOrCreateFile(workDir, "01.flac")
        newFile.openOutputStream().use { it.write("new".toByteArray()) }

        index.scheduleDeferredDelete(dirName, "01.mp3")
        index.flushDeferredDeletes { d, p -> d == dirName && p == "01.mp3" }
        assertNotNull(provider.resolveRelativeFile(workDir, "01.mp3"))

        index.flushDeferredDeletes { _, _ -> false }
        assertNull(provider.resolveRelativeFile(workDir, "01.mp3"))

        val track = AudioDownloadedTrack(
            downloadKey = "200\u000001\u0000audio",
            trackKey = "200\u000001",
            workId = 200L,
            trackTitle = "01.flac",
            fileName = "01.flac",
            relativePath = "01.flac",
            sizeBytes = 3L,
        )
        index.recordTrackDownloaded(work, dirName, track)
        assertTrue(newFile.delete())

        index.verifyAndRebuildFromDisk()
        assertEquals(0, index.totalWorkCount())
        assertFalse(index.works.value.containsKey(200L))
    }
}
