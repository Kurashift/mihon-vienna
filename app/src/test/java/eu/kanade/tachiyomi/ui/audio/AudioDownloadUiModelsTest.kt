package eu.kanade.tachiyomi.ui.audio

import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.TagRef
import eu.kanade.tachiyomi.data.audio.VaRef
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadTask
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedTrack
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedWork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AudioDownloadUiModelsTest {

    @Test
    fun `filters by title rj circle va tag and sorts downloaded works`() {
        val workA = AudioDownloadedWork(
            work = Work(
                id = 1001L,
                title = "Beta Rain",
                name = "Studio Alpha",
                vas = listOf(VaRef(name = "Yuki")),
                tags = listOf(TagRef(name = "Ear Cleaning")),
            ),
            dirName = "RJ1001 Beta Rain",
            tracks = mapOf(
                "k1" to AudioDownloadedTrack(
                    downloadKey = "k1",
                    trackKey = "t1",
                    workId = 1001L,
                    trackTitle = "01.flac",
                    fileName = "01.flac",
                    relativePath = "01.flac",
                    formatExtension = "flac",
                    sizeBytes = 500L,
                ),
            ),
            updatedAt = 100L,
        )
        val workB = AudioDownloadedWork(
            work = Work(id = 2002L, title = "Alpha Whisper", name = "Studio Beta"),
            dirName = "RJ2002 Alpha Whisper",
            tracks = mapOf(
                "k2" to AudioDownloadedTrack(
                    downloadKey = "k2",
                    trackKey = "t2",
                    workId = 2002L,
                    trackTitle = "01.mp3",
                    fileName = "01.mp3",
                    relativePath = "01.mp3",
                    formatExtension = "mp3",
                    sizeBytes = 1500L,
                ),
            ),
            updatedAt = 200L,
        )

        val byRecent = AudioDownloadUiMapper.filterAndSortDownloaded(
            listOf(workA, workB),
            "",
            AudioDownloadSort.RECENT,
        ) { null }
        assertEquals(listOf(2002L, 1001L), byRecent.map { it.work.id })

        val byTitle = AudioDownloadUiMapper.filterAndSortDownloaded(
            listOf(workA, workB),
            "",
            AudioDownloadSort.TITLE,
        ) { null }
        assertEquals(listOf(2002L, 1001L), byTitle.map { it.work.id })

        val bySize = AudioDownloadUiMapper.filterAndSortDownloaded(
            listOf(workA, workB),
            "",
            AudioDownloadSort.SIZE,
        ) { null }
        assertEquals(listOf(2002L, 1001L), bySize.map { it.work.id })

        val byVa = AudioDownloadUiMapper.filterAndSortDownloaded(
            listOf(workA, workB),
            "yuki",
            AudioDownloadSort.RECENT,
        ) { null }
        assertEquals(listOf(1001L), byVa.map { it.work.id })

        val byRj = AudioDownloadUiMapper.filterAndSortDownloaded(
            listOf(workA, workB),
            "rj2002",
            AudioDownloadSort.RECENT,
        ) { null }
        assertEquals(listOf(2002L), byRj.map { it.work.id })
    }

    @Test
    fun `groups active tasks by work and computes aggregate progress`() {
        val w1 = Work(id = 10L, title = "Work 1")
        val w2 = Work(id = 20L, title = "Work 2")
        val tasks = listOf(
            AudioDownloadTask(
                id = "a",
                downloadKey = "a",
                trackKey = "ta",
                work = w1,
                trackTitle = "01.flac",
                downloadUrl = "https://cdn/1.flac",
                streamUrl = "https://cdn/1.flac",
                formatExtension = "flac",
                qualityMode = AudioQualityMode.QUALITY_FIRST,
                status = AudioDownloadStatus.DOWNLOADING,
                downloadedBytes = 50L,
                totalBytes = 100L,
                bytesPerSec = 10L,
            ),
            AudioDownloadTask(
                id = "b",
                downloadKey = "b",
                trackKey = "tb",
                work = w1,
                trackTitle = "02.flac",
                downloadUrl = "https://cdn/2.flac",
                streamUrl = "https://cdn/2.flac",
                formatExtension = "flac",
                qualityMode = AudioQualityMode.QUALITY_FIRST,
                status = AudioDownloadStatus.QUEUED,
                downloadedBytes = 0L,
                totalBytes = 100L,
            ),
            AudioDownloadTask(
                id = "c",
                downloadKey = "c",
                trackKey = "tc",
                work = w2,
                trackTitle = "01.mp3",
                downloadUrl = "https://cdn/3.mp3",
                streamUrl = "https://cdn/3.mp3",
                formatExtension = "mp3",
                qualityMode = AudioQualityMode.FLUENT_FIRST,
                status = AudioDownloadStatus.PAUSED,
            ),
        )

        val groups = AudioDownloadUiMapper.groupActiveTasks(tasks)
        assertEquals(2, groups.size)
        assertEquals(10L, groups[0].work.id)
        assertEquals(0.25f, groups[0].progress, 0.001f)
        assertTrue(groups[0].hasDownloading)
        assertFalse(groups[0].allPaused)
        assertTrue(groups[1].allPaused)

        val filtered = AudioDownloadUiMapper.groupActiveTasks(tasks, query = "02.flac")
        assertEquals(1, filtered.size)
        assertEquals(listOf("b"), filtered.first().tasks.map { it.id })
    }

    @Test
    fun `resolves track and folder badges including partial and upgradeable states`() {
        val activeTask = AudioDownloadTask(
            id = "k2",
            downloadKey = "k2",
            trackKey = "t2",
            work = Work(id = 1L),
            trackTitle = "02.flac",
            downloadUrl = "https://cdn/2.flac",
            streamUrl = "https://cdn/2.flac",
            formatExtension = "flac",
            qualityMode = AudioQualityMode.QUALITY_FIRST,
            status = AudioDownloadStatus.DOWNLOADING,
            downloadedBytes = 50L,
            totalBytes = 100L,
        )

        val partial = AudioDownloadUiMapper.badgeForKeys(
            downloadKeys = listOf("k1", "k2"),
            downloadedKeys = setOf("k1"),
            tasksByKey = emptyMap(),
            upgradeableKeys = setOf("k1"),
        )
        assertEquals(AudioDownloadBadgeState.PARTIAL, partial.state)
        assertTrue(partial.hasUpgradeable)

        val downloading = AudioDownloadUiMapper.badgeForKeys(
            downloadKeys = listOf("k1", "k2"),
            downloadedKeys = setOf("k1"),
            tasksByKey = mapOf("k2" to activeTask),
            upgradeableKeys = emptySet(),
        )
        assertEquals(AudioDownloadBadgeState.DOWNLOADING, downloading.state)
        assertEquals(0.75f, downloading.progress, 0.001f)
    }
}
