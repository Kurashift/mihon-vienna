package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.AudioTrackCatalog
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.buildAudioDownloadCandidates
import eu.kanade.tachiyomi.data.audio.fileExtension

/**
 * Pure builders for offline detail rendering and quality-upgrade detection.
 */
internal object AudioOfflineCatalogBuilder {

    /**
     * Constructs an [AudioTrackCatalog] directly from downloaded tracks so [AudioDetailScreen]
     * opens immediately and remains fully playable with no network connection.
     */
    fun buildOfflineCatalog(
        downloaded: AudioDownloadedWork,
        localCoverUri: String? = null,
    ): AudioTrackCatalog {
        val work = enrichWorkWithLocalCover(downloaded.work, localCoverUri)
        val sortedTracks = downloaded.tracks.values.sortedWith(
            compareBy<AudioDownloadedTrack>(
                { it.folderPath.lowercase() },
                { it.trackTitle.lowercase() },
                { it.isVideo },
            ),
        )
        val coverUrl = work.mainCoverUrl ?: work.thumbnailCoverUrl ?: work.samCoverUrl

        val playItems = sortedTracks.map { track ->
            val streamUrl = offlineStreamUrl(track)
            AudioPlayItem(
                workId = work.id,
                workTitle = work.title,
                circleName = work.name,
                coverUrl = coverUrl,
                trackTitle = track.trackTitle,
                mediaStreamUrl = streamUrl,
                subtitleUrl = track.subtitleFileName?.let { "local-subtitle://${track.downloadKey}/$it" },
                subtitleFallbackUrl = null,
                durationMs = track.durationMs,
                folderPath = track.folderPath,
            )
        }

        val rootNodes = buildFolderTree(sortedTracks)
        return AudioTrackCatalog(rootNodes = rootNodes, tracks = playItems)
    }

    fun enrichWorkWithLocalCover(work: Work, localCoverUri: String?): Work {
        if (localCoverUri.isNullOrBlank()) return work
        return work.copy(mainCoverUrl = localCoverUri)
    }

    fun resolveUpgradeableKeys(
        nodes: List<TrackNode>,
        work: Work,
        downloadQuality: AudioQualityMode,
        downloadedWork: AudioDownloadedWork?,
    ): Set<String> {
        if (downloadedWork == null || downloadedWork.tracks.isEmpty() || nodes.isEmpty()) return emptySet()
        val candidates = nodes.buildAudioDownloadCandidates(work, downloadQuality)
        return candidates
            .filter { candidate ->
                val existing = downloadedWork.tracks[candidate.downloadKey] ?: return@filter false
                AudioDownloadPlanner.canRedownloadWithQuality(existing, candidate)
            }
            .mapTo(hashSetOf()) { it.downloadKey }
    }

    private fun buildFolderTree(tracks: List<AudioDownloadedTrack>): List<TrackNode> {
        val root = MutableFolderNode("")
        for (track in tracks) {
            val segments = track.folderPath.split('/').filter { it.isNotBlank() }
            var current = root
            for (segment in segments) {
                current = current.folders.getOrPut(segment) { MutableFolderNode(segment) }
            }
            current.files += TrackNode(
                type = "audio",
                title = track.trackTitle,
                mediaStreamUrl = offlineStreamUrl(track),
                duration = track.durationMs / 1000.0,
                size = track.sizeBytes,
            )
        }
        return root.toTrackNodes()
    }

    private fun offlineStreamUrl(track: AudioDownloadedTrack): String {
        val source = track.sourceStreamUrl
        if (source.isNotBlank()) {
            // Keep extension matching video detection when original URL already carries it.
            val ext = source.substringBefore('?').fileExtension()
            if (!track.isVideo || ext == track.formatExtension) {
                return source
            }
        }
        val ext = track.formatExtension.ifBlank { if (track.isVideo) "mp4" else "mp3" }
        return "local://${track.workId}/${track.fileName}.$ext"
    }

    private class MutableFolderNode(val title: String) {
        val folders = linkedMapOf<String, MutableFolderNode>()
        val files = mutableListOf<TrackNode>()

        fun toTrackNodes(): List<TrackNode> {
            val folderNodes = folders.values.map { folder ->
                TrackNode(
                    type = "folder",
                    title = folder.title,
                    children = folder.toTrackNodes(),
                )
            }
            return folderNodes + files
        }
    }
}
