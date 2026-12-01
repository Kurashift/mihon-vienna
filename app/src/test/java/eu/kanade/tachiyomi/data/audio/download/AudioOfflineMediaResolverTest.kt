package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.downloadKey
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AudioOfflineMediaResolverTest {

    @TempDir
    lateinit var tempDir: File

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `resolves local media subtitle and cleans missing track entry`() = runTest {
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val indexFile = File(tempDir, "state/downloads_index.json")
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val index = AudioDownloadIndex(indexFile, provider, json)
        val resolver = AudioOfflineMediaResolver(index)

        val work = Work(id = 7788L, title = "Whisper")
        val item = AudioPlayItem(
            workId = work.id,
            workTitle = work.title,
            circleName = "Studio",
            coverUrl = null,
            trackTitle = "01.flac",
            mediaStreamUrl = "https://cdn.example/01.flac",
            folderPath = "Part 1",
        )
        val (dirName, workDir) = provider.getWorkDir(work, createIfMissing = true)!!
        val folder = provider.resolveFolder(workDir, "Part 1", createIfMissing = true)!!
        val audioFile = provider.findOrCreateFile(folder, "01.flac")
        audioFile.openOutputStream().use { it.write(byteArrayOf(1, 2, 3, 4)) }
        val subtitleFile = provider.findOrCreateFile(folder, "01.lrc")
        subtitleFile.openOutputStream().use { it.write("[00:01.00]Hello".toByteArray()) }

        index.recordTrackDownloaded(
            work = work,
            dirName = dirName,
            track = AudioDownloadedTrack(
                downloadKey = item.downloadKey,
                trackKey = item.downloadKey.substringBeforeLast('\u0000'),
                workId = work.id,
                folderPath = "Part 1",
                trackTitle = "01.flac",
                fileName = "01.flac",
                relativePath = "Part 1/01.flac",
                formatExtension = "flac",
                qualityMode = AudioQualityMode.QUALITY_FIRST,
                subtitleFileName = "01.lrc",
                subtitleRelativePath = "Part 1/01.lrc",
                sizeBytes = 4L,
            ),
        )

        val local = resolver.resolvePlayableMedia(item)
        assertNotNull(local)
        assertEquals("flac", local!!.formatExtension)
        assertFalse(local.isVideo)

        val subtitle = resolver.readLocalSubtitle(item)
        assertNotNull(subtitle)
        assertEquals("[00:01.00]Hello", subtitle!!.first)
        assertEquals("01.lrc", subtitle.second)

        // Simulate external file deletion and verify cleanup + deferred delete flushing.
        val diskAudio = File(downloadsDir, "${AudioDownloadProvider.ASMR_DIR_NAME}/$dirName/Part 1/01.flac")
        assertTrue(diskAudio.delete())
        assertNull(resolver.resolvePlayableMedia(item))

        resolver.onLocalPlaybackMissing(item)
        assertNull(index.getTrack(work.id, item.downloadKey))
    }

    @Test
    fun `flushes deferred deletes once track is no longer protected`() = runTest {
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val indexFile = File(tempDir, "state/downloads_index.json")
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val index = AudioDownloadIndex(indexFile, provider, json)
        val resolver = AudioOfflineMediaResolver(index)

        val work = Work(id = 8899L, title = "Upgrade")
        val (dirName, workDir) = provider.getWorkDir(work, createIfMissing = true)!!
        val oldFile = provider.findOrCreateFile(workDir, "01.mp3")
        oldFile.openOutputStream().use { it.write(byteArrayOf(9, 8, 7)) }
        val physicalOld = File(downloadsDir, "${AudioDownloadProvider.ASMR_DIR_NAME}/$dirName/01.mp3")
        assertTrue(physicalOld.exists())

        index.scheduleDeferredDelete(dirName, "01.mp3")
        resolver.flushDeferredDeletes { dir, rel -> dir == dirName && rel == "01.mp3" }
        assertTrue(physicalOld.exists())

        resolver.flushDeferredDeletes { _, _ -> false }
        assertFalse(physicalOld.exists())
    }
}
