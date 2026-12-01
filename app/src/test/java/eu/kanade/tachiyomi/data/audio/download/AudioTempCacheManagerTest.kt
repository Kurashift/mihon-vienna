package eu.kanade.tachiyomi.data.audio.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AudioTempCacheManagerTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `measures and clears only temporary audio caches without touching downloads`() {
        val cacheDir = File(tempDir, "cache").apply { mkdirs() }
        val mediaCacheDir = File(cacheDir, AudioTempCacheManager.AUDIO_MEDIA_DIR).apply { mkdirs() }
        val netCacheDir = File(cacheDir, AudioTempCacheManager.AUDIO_NETWORK_CACHE_DIR).apply { mkdirs() }
        val downloadsDir = File(tempDir, "downloads/ASMR/RJ100").apply { mkdirs() }

        val mediaChunk = File(mediaCacheDir, "chunk.exo").apply { writeBytes(ByteArray(1024) { 1 }) }
        val netEntry = File(netCacheDir, "entry.0").apply { writeBytes(ByteArray(512) { 2 }) }
        val downloadedTrack = File(downloadsDir, "01.flac").apply { writeBytes(ByteArray(2048) { 3 }) }

        var mediaCleared = false
        var networkCleared = false
        val manager = AudioTempCacheManager(
            cacheDir = cacheDir,
            mediaCacheClearer = {
                mediaCleared = true
                mediaChunk.delete()
            },
            networkCacheEvictor = {
                networkCleared = true
                netEntry.delete()
            },
        )

        assertEquals(1536L, manager.totalCacheBytes())
        val freed = manager.clear()
        assertTrue(mediaCleared)
        assertTrue(networkCleared)
        assertEquals(1536L, freed)
        assertEquals(0L, manager.totalCacheBytes())
        assertTrue(downloadedTrack.exists())
        assertEquals(2048L, downloadedTrack.length())
    }
}
