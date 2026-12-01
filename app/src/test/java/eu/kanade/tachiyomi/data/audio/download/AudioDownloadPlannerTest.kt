package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.buildAudioDownloadCandidates
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AudioDownloadPlannerTest {

    @Test
    fun `quality first picks lossless download url while fluent first uses low quality stream`() {
        val nodes = listOf(
            TrackNode(
                type = "folder",
                title = "01_wav",
                children = listOf(
                    TrackNode(
                        type = "audio",
                        title = "Track01.wav",
                        mediaStreamUrl = "https://cdn.example/stream/01.wav",
                        mediaDownloadUrl = "https://cdn.example/download/01.wav",
                        streamLowQualityUrl = "https://cdn.example/fast/01.mp3",
                        size = 50_000_000L,
                        duration = 120.0,
                    ),
                ),
            ),
            TrackNode(
                type = "text",
                title = "Track01.lrc",
                mediaStreamUrl = "https://cdn.example/sub/01.lrc",
            ),
        )

        val high = nodes.buildAudioDownloadCandidates(WORK, AudioQualityMode.QUALITY_FIRST).single()
        val fluent = nodes.buildAudioDownloadCandidates(WORK, AudioQualityMode.FLUENT_FIRST).single()

        assertEquals("https://cdn.example/download/01.wav", high.downloadUrl)
        assertEquals("wav", high.formatExtension)
        assertEquals(50_000_000L, high.sizeBytes)
        assertEquals("https://cdn.example/sub/01.lrc", high.playItem.subtitleUrl)

        assertEquals("https://cdn.example/fast/01.mp3", fluent.downloadUrl)
        assertEquals("mp3", fluent.formatExtension)
        assertEquals(high.downloadKey, fluent.downloadKey)
    }

    @Test
    fun `bulk selection excludes video when audio exists and keeps video for video-only works`() {
        val mixedNodes = listOf(
            TrackNode(
                type = "audio",
                title = "01.flac",
                mediaStreamUrl = "https://cdn.example/01.flac",
                mediaDownloadUrl = "https://cdn.example/dl/01.flac",
            ),
            TrackNode(
                type = "audio",
                title = "01.mp4",
                mediaStreamUrl = "https://cdn.example/01.mp4",
                mediaDownloadUrl = "https://cdn.example/dl/01.mp4",
            ),
        )
        val mixed = mixedNodes.buildAudioDownloadCandidates(WORK, AudioQualityMode.QUALITY_FIRST)
        assertEquals(2, mixed.size)
        assertNotEquals(mixed[0].downloadKey, mixed[1].downloadKey)

        val defaultBulk = AudioDownloadPlanner.selectBulkCandidates(mixed, includeVideos = false)
        assertEquals(1, defaultBulk.size)
        assertFalse(defaultBulk.single().isVideo)

        val withVideoBulk = AudioDownloadPlanner.selectBulkCandidates(mixed, includeVideos = true)
        assertEquals(2, withVideoBulk.size)

        val videoOnlyNodes = listOf(
            TrackNode(
                type = "audio",
                title = "Movie.mp4",
                mediaStreamUrl = "https://cdn.example/movie.mp4",
            ),
        )
        val videoOnly = videoOnlyNodes.buildAudioDownloadCandidates(WORK, AudioQualityMode.QUALITY_FIRST)
        val videoOnlyBulk = AudioDownloadPlanner.selectBulkCandidates(videoOnly, includeVideos = false)
        assertEquals(1, videoOnlyBulk.size)
        assertTrue(videoOnlyBulk.single().isVideo)
    }

    @Test
    fun `quality upgrade check only flags tracks whose encoding or url actually changes`() {
        val multiEncodingNodes = listOf(
            TrackNode(
                type = "folder",
                title = "mp3",
                children = listOf(
                    TrackNode(
                        type = "audio",
                        title = "01.mp3",
                        mediaStreamUrl = "https://cdn.example/01.mp3",
                        mediaDownloadUrl = "https://cdn.example/dl/01.mp3",
                    ),
                ),
            ),
            TrackNode(
                type = "folder",
                title = "flac",
                children = listOf(
                    TrackNode(
                        type = "audio",
                        title = "01.flac",
                        mediaStreamUrl = "https://cdn.example/01.flac",
                        mediaDownloadUrl = "https://cdn.example/dl/01.flac",
                    ),
                ),
            ),
        )
        val fluentCandidate = multiEncodingNodes.buildAudioDownloadCandidates(
            WORK,
            AudioQualityMode.FLUENT_FIRST,
        ).single()
        val highCandidate = multiEncodingNodes.buildAudioDownloadCandidates(
            WORK,
            AudioQualityMode.QUALITY_FIRST,
        ).single()

        val downloadedMp3 = AudioDownloadedTrack(
            downloadKey = fluentCandidate.downloadKey,
            trackKey = fluentCandidate.trackKey,
            workId = WORK.id,
            trackTitle = "01.mp3",
            fileName = "01.mp3",
            relativePath = "01.mp3",
            isVideo = false,
            formatExtension = "mp3",
            qualityMode = AudioQualityMode.FLUENT_FIRST,
            sourceStreamUrl = fluentCandidate.downloadUrl,
        )

        assertTrue(AudioDownloadPlanner.canRedownloadWithQuality(downloadedMp3, highCandidate))
        assertFalse(AudioDownloadPlanner.canRedownloadWithQuality(downloadedMp3, fluentCandidate))

        val mp3OnlyNodes = listOf(
            TrackNode(
                type = "audio",
                title = "01.mp3",
                mediaStreamUrl = "https://cdn.example/01.mp3",
                mediaDownloadUrl = "https://cdn.example/dl/01.mp3",
            ),
        )
        val sameStreamHigh = mp3OnlyNodes.buildAudioDownloadCandidates(WORK, AudioQualityMode.QUALITY_FIRST).single()
        assertFalse(AudioDownloadPlanner.canRedownloadWithQuality(downloadedMp3, sameStreamHigh))
    }

    private companion object {
        val WORK = Work(id = 123456L, title = "Sample Work", name = "Circle")
    }
}
