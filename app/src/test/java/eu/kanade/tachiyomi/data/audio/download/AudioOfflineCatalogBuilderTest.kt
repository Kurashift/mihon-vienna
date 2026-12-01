package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.audioDownloadKey
import eu.kanade.tachiyomi.data.audio.downloadKey
import eu.kanade.tachiyomi.data.audio.trackKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AudioOfflineCatalogBuilderTest {

    private fun testTrackKey(workId: Long, folderPath: String, title: String): String = AudioPlayItem(
        workId = workId,
        workTitle = "",
        circleName = "",
        coverUrl = null,
        trackTitle = title,
        mediaStreamUrl = "https://cdn.example/$title",
        folderPath = folderPath,
    ).trackKey

    @Test
    fun `builds offline folder tree with local cover and subtitle marker`() {
        val work = Work(
            id = 551122L,
            title = "Quiet Rain",
            name = "Circle A",
            mainCoverUrl = "https://cdn.example/cover.jpg",
        )
        val audioTrackKey = testTrackKey(work.id, "Disc 1", "01 Intro.flac")
        val videoTrackKey = testTrackKey(work.id, "Disc 1", "02 Visual.mp4")
        val audioKey = audioDownloadKey(audioTrackKey, isVideo = false)
        val videoKey = audioDownloadKey(videoTrackKey, isVideo = true)
        val downloaded = AudioDownloadedWork(
            work = work,
            dirName = "RJ551122 Quiet Rain",
            tracks = mapOf(
                audioKey to AudioDownloadedTrack(
                    downloadKey = audioKey,
                    trackKey = audioTrackKey,
                    workId = work.id,
                    folderPath = "Disc 1",
                    trackTitle = "01 Intro.flac",
                    fileName = "01 Intro.flac",
                    relativePath = "Disc 1/01 Intro.flac",
                    formatExtension = "flac",
                    isVideo = false,
                    qualityMode = AudioQualityMode.QUALITY_FIRST,
                    sourceStreamUrl = "https://cdn.example/01.flac",
                    subtitleFileName = "01 Intro.lrc",
                    durationMs = 120_000L,
                    sizeBytes = 5_000_000L,
                ),
                videoKey to AudioDownloadedTrack(
                    downloadKey = videoKey,
                    trackKey = videoTrackKey,
                    workId = work.id,
                    folderPath = "Disc 1",
                    trackTitle = "02 Visual.mp4",
                    fileName = "02 Visual.mp4",
                    relativePath = "Disc 1/02 Visual.mp4",
                    formatExtension = "mp4",
                    isVideo = true,
                    qualityMode = AudioQualityMode.QUALITY_FIRST,
                    sourceStreamUrl = "",
                    durationMs = 240_000L,
                    sizeBytes = 40_000_000L,
                ),
            ),
        )

        val catalog = AudioOfflineCatalogBuilder.buildOfflineCatalog(
            downloaded = downloaded,
            localCoverUri = "file:///storage/ASMR/cover.jpg",
        )

        assertEquals(1, catalog.rootNodes.size)
        assertEquals("Disc 1", catalog.rootNodes.first().title)
        assertEquals(2, catalog.tracks.size)
        assertEquals("file:///storage/ASMR/cover.jpg", catalog.tracks.first().coverUrl)
        assertEquals(audioKey, catalog.tracks[0].downloadKey)
        assertTrue(catalog.tracks[0].subtitleUrl!!.startsWith("local-subtitle://"))
        assertEquals(videoKey, catalog.tracks[1].downloadKey)
        assertTrue(catalog.tracks[1].mediaStreamUrl.endsWith(".mp4"))
    }

    @Test
    fun `detects upgradeable download keys when target quality differs from local track`() {
        val work = Work(id = 6600L, title = "Sample")
        val nodes = listOf(
            TrackNode(
                type = "folder",
                title = "FLAC",
                children = listOf(
                    TrackNode(
                        type = "audio",
                        title = "01 Track.flac",
                        mediaStreamUrl = "https://cdn.example/flac/01.flac",
                        duration = 60.0,
                    ),
                ),
            ),
            TrackNode(
                type = "folder",
                title = "MP3",
                children = listOf(
                    TrackNode(
                        type = "audio",
                        title = "01 Track.mp3",
                        mediaStreamUrl = "https://cdn.example/mp3/01.mp3",
                        duration = 60.0,
                    ),
                ),
            ),
        )
        val baseKey = testTrackKey(work.id, "", "01 Track.mp3")
        val key = audioDownloadKey(baseKey, isVideo = false)
        val downloaded = AudioDownloadedWork(
            work = work,
            dirName = "RJ6600 Sample",
            tracks = mapOf(
                key to AudioDownloadedTrack(
                    downloadKey = key,
                    trackKey = baseKey,
                    workId = work.id,
                    folderPath = "",
                    trackTitle = "01 Track.mp3",
                    fileName = "01 Track.mp3",
                    relativePath = "01 Track.mp3",
                    formatExtension = "mp3",
                    qualityMode = AudioQualityMode.FLUENT_FIRST,
                    sourceStreamUrl = "https://cdn.example/mp3/01.mp3",
                ),
            ),
        )

        val upgradeable = AudioOfflineCatalogBuilder.resolveUpgradeableKeys(
            nodes = nodes,
            work = work,
            downloadQuality = AudioQualityMode.QUALITY_FIRST,
            downloadedWork = downloaded,
        )
        val sameQuality = AudioOfflineCatalogBuilder.resolveUpgradeableKeys(
            nodes = nodes,
            work = work,
            downloadQuality = AudioQualityMode.FLUENT_FIRST,
            downloadedWork = downloaded,
        )

        assertEquals(setOf(key), upgradeable)
        assertTrue(sameQuality.isEmpty())
    }
}
