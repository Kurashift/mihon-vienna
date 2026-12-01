package eu.kanade.tachiyomi.data.audio.download

import android.net.Uri
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.downloadKey
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolved on-disk media target for a downloaded track.
 */
data class AudioLocalMedia(
    val dirName: String,
    val relativePath: String,
    val mediaUri: Uri,
    val formatExtension: String,
    val isVideo: Boolean,
)

/**
 * Bridges [AudioDownloadIndex] to playback and offline detail screens without coupling player
 * internals directly to storage layout details.
 */
class AudioOfflineMediaResolver(
    private val index: AudioDownloadIndex,
) {
    private val coverUriCache = ConcurrentHashMap<Long, String>()

    fun peekCachedCoverUri(workId: Long): String? = coverUriCache[workId]

    fun resolvePlayableMedia(item: AudioPlayItem): AudioLocalMedia? {
        val work = index.getWork(item.workId) ?: return null
        val track = work.tracks[item.downloadKey] ?: return null
        val file = index.resolveTrackFile(item.workId, item.downloadKey)?.takeIf { it.exists() } ?: return null
        return AudioLocalMedia(
            dirName = work.dirName,
            relativePath = track.relativePath,
            mediaUri = file.uri,
            formatExtension = track.formatExtension,
            isVideo = track.isVideo,
        )
    }

    /**
     * Reads a downloaded subtitle from disk, returning `(content, fileNameHint)` or null when no
     * local subtitle exists.
     */
    fun readLocalSubtitle(item: AudioPlayItem): Pair<String, String>? {
        val track = index.getTrack(item.workId, item.downloadKey) ?: return null
        val subtitleFile = index.resolveSubtitleFile(item.workId, item.downloadKey)
            ?.takeIf { it.exists() }
            ?: return null
        return runCatching {
            val content = subtitleFile.openInputStream().use { it.readBytes().toString(Charsets.UTF_8) }
            if (content.isBlank()) null else content to (track.subtitleFileName ?: subtitleFile.name.orEmpty())
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Failed to read local subtitle for ${item.trackTitle}" }
        }.getOrNull()
    }

    fun resolveLocalCoverUri(workId: Long): String? {
        val cover = index.resolveCoverFile(workId)?.takeIf { it.exists() }
        if (cover == null) {
            coverUriCache.remove(workId)
            return null
        }
        val uri = cover.uri.toString()
        coverUriCache[workId] = uri
        return uri
    }

    suspend fun onLocalPlaybackMissing(item: AudioPlayItem) {
        index.removeTracks(item.workId, setOf(item.downloadKey))
    }

    suspend fun flushDeferredDeletes(isProtected: (dirName: String, relativePath: String) -> Boolean) {
        index.flushDeferredDeletes(isProtected)
    }
}
