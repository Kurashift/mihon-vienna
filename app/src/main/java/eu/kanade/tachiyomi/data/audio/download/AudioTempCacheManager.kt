package eu.kanade.tachiyomi.data.audio.download

import java.io.File

/**
 * Measures and safely evicts temporary ASMR streaming and API caches (`audio_media` and
 * `audio_network_cache`) without ever touching persistent downloaded files under `downloads/ASMR/`.
 */
class AudioTempCacheManager(
    private val cacheDir: File,
    private val mediaCacheClearer: () -> Unit,
    private val networkCacheEvictor: () -> Unit,
) {
    fun totalCacheBytes(): Long {
        return directoryBytes(File(cacheDir, AUDIO_MEDIA_DIR)) +
            directoryBytes(File(cacheDir, AUDIO_NETWORK_CACHE_DIR))
    }

    /**
     * Evicts all entries from the active Media3 `SimpleCache` and OkHttp cache and returns the
     * number of bytes reclaimed on disk.
     */
    fun clear(): Long {
        val before = totalCacheBytes()
        mediaCacheClearer()
        networkCacheEvictor()
        val after = totalCacheBytes()
        return (before - after).coerceAtLeast(0L)
    }

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) {
                total += file.length().coerceAtLeast(0L)
            }
        }
        return total
    }

    companion object {
        const val AUDIO_MEDIA_DIR = "audio_media"
        const val AUDIO_NETWORK_CACHE_DIR = "audio_network_cache"
    }
}
