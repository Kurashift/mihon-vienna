package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioDownloadCandidate
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import kotlinx.serialization.Serializable

/**
 * One track that has been completely downloaded and verified on disk.
 *
 * Keyed by [downloadKey] (`trackKey + audio/video`), so upgrading an audio track from MP3 to FLAC
 * replaces the same logical entry instead of creating a duplicate, while audio and video rows of
 * the same track stay distinct.
 */
@Serializable
data class AudioDownloadedTrack(
    val downloadKey: String,
    val trackKey: String,
    val workId: Long,
    val folderPath: String = "",
    val trackTitle: String,
    val fileName: String,
    val relativePath: String,
    val isVideo: Boolean = false,
    val formatExtension: String = "",
    val qualityMode: AudioQualityMode = AudioQualityMode.QUALITY_FIRST,
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val subtitleFileName: String? = null,
    val subtitleRelativePath: String? = null,
    val sourceStreamUrl: String = "",
    val downloadedAt: Long = 0L,
)

/**
 * Offline snapshot of one downloaded ASMR work, persisted both inside the work's own `.work.json`
 * and in the aggregated app index for zero-I/O startup rendering.
 */
@Serializable
data class AudioDownloadedWork(
    val work: Work,
    val dirName: String,
    val coverFileName: String? = null,
    val totalCatalogTrackCount: Int = 0,
    val tracks: Map<String, AudioDownloadedTrack> = emptyMap(),
    val updatedAt: Long = 0L,
) {
    val downloadedTrackCount: Int
        get() = tracks.size

    val totalSizeBytes: Long
        get() = tracks.values.sumOf { it.sizeBytes.coerceAtLeast(0L) }
}

@Serializable
data class AudioDownloadIndexSnapshot(
    val version: Int = CURRENT_VERSION,
    val works: Map<Long, AudioDownloadedWork> = emptyMap(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

@Serializable
enum class AudioDownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
}

@Serializable
data class AudioDownloadTask(
    val id: String,
    val work: Work,
    val downloadKey: String,
    val trackKey: String,
    val folderPath: String = "",
    val trackTitle: String,
    val downloadUrl: String,
    val streamUrl: String,
    val subtitleUrl: String? = null,
    val subtitleFallbackUrl: String? = null,
    val isVideo: Boolean = false,
    val formatExtension: String = "mp3",
    val qualityMode: AudioQualityMode = AudioQualityMode.QUALITY_FIRST,
    val durationMs: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val bytesPerSec: Long = 0L,
    val status: AudioDownloadStatus = AudioDownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val isReplacement: Boolean = false,
    val replacedRelativePath: String? = null,
    val totalCatalogTrackCount: Int = 0,
    val createdAt: Long = 0L,
) {
    val isActive: Boolean
        get() = status == AudioDownloadStatus.QUEUED || status == AudioDownloadStatus.DOWNLOADING

    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

/**
 * Pure selection helpers shared by work/folder enqueue actions and quality-upgrade checks.
 */
internal object AudioDownloadPlanner {

    /**
     * Filters candidates for bulk (whole-work or folder) downloads.
     *
     * When [includeVideos] is false, audio tracks are preferred and video variants are skipped
     * unless the scope only contains video tracks (so video-only works still download cleanly).
     */
    fun selectBulkCandidates(
        candidates: List<AudioDownloadCandidate>,
        includeVideos: Boolean = false,
    ): List<AudioDownloadCandidate> {
        if (includeVideos || candidates.isEmpty()) return candidates
        val audioOnly = candidates.filterNot { it.isVideo }
        return audioOnly.ifEmpty { candidates }
    }

    /**
     * Returns true when [candidate] offers a meaningfully different encoding/quality than
     * [downloaded], avoiding pointless redownloads when a work only ships a single MP3 stream.
     */
    fun canRedownloadWithQuality(
        downloaded: AudioDownloadedTrack,
        candidate: AudioDownloadCandidate,
    ): Boolean {
        if (downloaded.downloadKey != candidate.downloadKey) return false
        if (downloaded.isVideo || candidate.isVideo) return false
        if (downloaded.qualityMode == candidate.qualityMode) return false
        val formatDiffers = !downloaded.formatExtension.equals(candidate.formatExtension, ignoreCase = true)
        val urlDiffers = downloaded.sourceStreamUrl.isNotBlank() &&
            candidate.downloadUrl.isNotBlank() &&
            downloaded.sourceStreamUrl != candidate.downloadUrl
        return formatDiffers || urlDiffers
    }

    fun toTask(
        work: Work,
        candidate: AudioDownloadCandidate,
        totalCatalogTrackCount: Int,
        existingTrack: AudioDownloadedTrack? = null,
        createdAt: Long = System.currentTimeMillis(),
    ): AudioDownloadTask {
        val playItem: AudioPlayItem = candidate.playItem
        return AudioDownloadTask(
            id = candidate.downloadKey,
            work = work,
            downloadKey = candidate.downloadKey,
            trackKey = candidate.trackKey,
            folderPath = playItem.folderPath,
            trackTitle = playItem.trackTitle,
            downloadUrl = candidate.downloadUrl,
            streamUrl = playItem.mediaStreamUrl,
            subtitleUrl = playItem.subtitleUrl,
            subtitleFallbackUrl = playItem.subtitleFallbackUrl,
            isVideo = candidate.isVideo,
            formatExtension = candidate.formatExtension,
            qualityMode = candidate.qualityMode,
            durationMs = playItem.durationMs,
            totalBytes = candidate.sizeBytes,
            downloadedBytes = 0L,
            bytesPerSec = 0L,
            status = AudioDownloadStatus.QUEUED,
            errorMessage = null,
            isReplacement = existingTrack != null,
            replacedRelativePath = existingTrack?.relativePath,
            totalCatalogTrackCount = totalCatalogTrackCount,
            createdAt = createdAt,
        )
    }
}
