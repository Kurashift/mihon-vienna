package eu.kanade.tachiyomi.ui.audio

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadPauseReason
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadStatus
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadTask
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadedWork
import tachiyomi.i18n.MR

enum class AudioDownloadTab(val label: StringResource) {
    DOWNLOADED(MR.strings.audio_downloads_tab_downloaded),
    ACTIVE(MR.strings.audio_downloads_tab_active),
}

enum class AudioDownloadSort(val label: StringResource) {
    RECENT(MR.strings.audio_downloads_sort_recent),
    SIZE(MR.strings.audio_downloads_sort_size),
    TITLE(MR.strings.audio_downloads_sort_title),
}

/**
 * Compact visual state rendered by download icons in detail rows and work headers.
 */
enum class AudioDownloadBadgeState {
    NOT_DOWNLOADED,
    QUEUED,
    DOWNLOADING,
    PAUSED,
    FAILED,
    PARTIAL,
    DOWNLOADED,
}

data class AudioDownloadBadgeInfo(
    val state: AudioDownloadBadgeState,
    val progress: Float = 0f,
    val downloadedCount: Int = 0,
    val totalCount: Int = 0,
    val hasUpgradeable: Boolean = false,
)

data class AudioDownloadedWorkRow(
    val work: Work,
    val coverUri: String?,
    val downloadedTrackCount: Int,
    val totalCatalogTrackCount: Int,
    val totalSizeBytes: Long,
    val updatedAt: Long,
    val formatBadges: List<String>,
)

data class AudioActiveWorkGroup(
    val work: Work,
    val tasks: List<AudioDownloadTask>,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val hasDownloading: Boolean,
    val hasFailed: Boolean,
    val allPaused: Boolean,
) {
    val progress: Float
        get() = when {
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            tasks.isNotEmpty() -> tasks.map { it.progressFraction }.average().toFloat().coerceIn(0f, 1f)
            else -> 0f
        }
}

data class AudioDownloadScreenState(
    val tab: AudioDownloadTab = AudioDownloadTab.DOWNLOADED,
    val searchQuery: String = "",
    val sort: AudioDownloadSort = AudioDownloadSort.RECENT,
    val downloadQuality: AudioQualityMode = AudioQualityMode.QUALITY_FIRST,
    val downloadedWorks: List<AudioDownloadedWorkRow> = emptyList(),
    val totalWorkCount: Int = 0,
    val totalSizeBytes: Long = 0L,
    val lastListenedWorkId: Long? = null,
    val activeGroups: List<AudioActiveWorkGroup> = emptyList(),
    val activeTaskCount: Int = 0,
    val failedTaskCount: Int = 0,
    val hasRunningOrQueued: Boolean = false,
    val totalActiveDownloadedBytes: Long = 0L,
    val totalActiveTotalBytes: Long = 0L,
    val totalActiveSpeedBytesPerSec: Long = 0L,
    val pauseReason: AudioDownloadPauseReason? = null,
    val isVerifying: Boolean = false,
)

internal object AudioDownloadUiMapper {

    fun filterAndSortDownloaded(
        works: Collection<AudioDownloadedWork>,
        query: String,
        sort: AudioDownloadSort,
        coverUriResolver: (Long) -> String?,
    ): List<AudioDownloadedWorkRow> {
        val needle = query.trim().lowercase()
        val filtered = if (needle.isEmpty()) {
            works
        } else {
            works.filter { it.matchesQuery(needle) }
        }
        val rows = filtered.map { downloaded ->
            val formats = downloaded.tracks.values
                .mapNotNull { it.formatExtension.uppercase().takeIf(String::isNotBlank) }
                .distinct()
                .take(3)
            val fallbackCover = downloaded.work.mainCoverUrl
                ?: downloaded.work.thumbnailCoverUrl
                ?: downloaded.work.samCoverUrl
            AudioDownloadedWorkRow(
                work = downloaded.work,
                coverUri = coverUriResolver(downloaded.work.id) ?: fallbackCover,
                downloadedTrackCount = downloaded.tracks.size,
                totalCatalogTrackCount = downloaded.totalCatalogTrackCount,
                totalSizeBytes = downloaded.totalSizeBytes,
                updatedAt = downloaded.updatedAt,
                formatBadges = formats,
            )
        }
        return when (sort) {
            AudioDownloadSort.RECENT -> rows.sortedByDescending { it.updatedAt }
            AudioDownloadSort.SIZE -> rows.sortedByDescending { it.totalSizeBytes }
            AudioDownloadSort.TITLE -> rows.sortedBy { it.work.title.lowercase() }
        }
    }

    fun groupActiveTasks(
        tasks: List<AudioDownloadTask>,
        query: String = "",
    ): List<AudioActiveWorkGroup> {
        if (tasks.isEmpty()) return emptyList()
        val needle = query.trim().lowercase()
        val filtered = if (needle.isEmpty()) {
            tasks
        } else {
            tasks.filter { task ->
                "rj${task.work.id}".contains(needle) ||
                    task.work.title.lowercase().contains(needle) ||
                    task.work.name.lowercase().contains(needle) ||
                    task.trackTitle.lowercase().contains(needle)
            }
        }
        val byWork = linkedMapOf<Long, MutableList<AudioDownloadTask>>()
        for (task in filtered) {
            byWork.getOrPut(task.work.id) { mutableListOf() }.add(task)
        }
        return byWork.values.map { workTasks ->
            val work = workTasks.first().work
            val downloadedBytes = workTasks.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
            val totalBytes = workTasks.sumOf { it.totalBytes.coerceAtLeast(0L) }
            val speed = workTasks
                .filter { it.status == AudioDownloadStatus.DOWNLOADING }
                .sumOf { it.bytesPerSec.coerceAtLeast(0L) }
            AudioActiveWorkGroup(
                work = work,
                tasks = workTasks,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                speedBytesPerSec = speed,
                hasDownloading = workTasks.any {
                    it.status == AudioDownloadStatus.DOWNLOADING || it.status == AudioDownloadStatus.QUEUED
                },
                hasFailed = workTasks.any { it.status == AudioDownloadStatus.FAILED },
                allPaused = workTasks.all { it.status == AudioDownloadStatus.PAUSED },
            )
        }
    }

    fun badgeForTrack(
        downloadKey: String,
        downloadedKeys: Set<String>,
        tasksByKey: Map<String, AudioDownloadTask>,
        upgradeableKeys: Set<String>,
    ): AudioDownloadBadgeInfo {
        val task = tasksByKey[downloadKey]
        if (task != null) {
            return AudioDownloadBadgeInfo(
                state = task.status.toBadgeState(),
                progress = task.progressFraction,
                downloadedCount = if (downloadKey in downloadedKeys) 1 else 0,
                totalCount = 1,
                hasUpgradeable = downloadKey in upgradeableKeys,
            )
        }
        return if (downloadKey in downloadedKeys) {
            AudioDownloadBadgeInfo(
                state = AudioDownloadBadgeState.DOWNLOADED,
                progress = 1f,
                downloadedCount = 1,
                totalCount = 1,
                hasUpgradeable = downloadKey in upgradeableKeys,
            )
        } else {
            AudioDownloadBadgeInfo(
                state = AudioDownloadBadgeState.NOT_DOWNLOADED,
                totalCount = 1,
            )
        }
    }

    fun badgeForKeys(
        downloadKeys: Collection<String>,
        downloadedKeys: Set<String>,
        tasksByKey: Map<String, AudioDownloadTask>,
        upgradeableKeys: Set<String>,
    ): AudioDownloadBadgeInfo {
        if (downloadKeys.isEmpty()) {
            return AudioDownloadBadgeInfo(state = AudioDownloadBadgeState.NOT_DOWNLOADED)
        }
        val keyList = downloadKeys.distinct()
        val tasks = keyList.mapNotNull { tasksByKey[it] }
        val doneCount = keyList.count { it in downloadedKeys }
        val hasUpgradeable = keyList.any { it in upgradeableKeys }

        val state = when {
            tasks.any { it.status == AudioDownloadStatus.DOWNLOADING } -> AudioDownloadBadgeState.DOWNLOADING
            tasks.any { it.status == AudioDownloadStatus.QUEUED } -> AudioDownloadBadgeState.QUEUED
            tasks.any { it.status == AudioDownloadStatus.FAILED } -> AudioDownloadBadgeState.FAILED
            tasks.any { it.status == AudioDownloadStatus.PAUSED } -> AudioDownloadBadgeState.PAUSED
            doneCount == keyList.size -> AudioDownloadBadgeState.DOWNLOADED
            doneCount > 0 -> AudioDownloadBadgeState.PARTIAL
            else -> AudioDownloadBadgeState.NOT_DOWNLOADED
        }
        val progress = when {
            tasks.isNotEmpty() -> {
                val activeProgress = tasks.sumOf { it.progressFraction.toDouble() }
                ((doneCount + activeProgress) / keyList.size.toDouble()).toFloat().coerceIn(0f, 1f)
            }
            doneCount > 0 -> (doneCount.toFloat() / keyList.size.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        return AudioDownloadBadgeInfo(
            state = state,
            progress = progress,
            downloadedCount = doneCount,
            totalCount = keyList.size,
            hasUpgradeable = hasUpgradeable,
        )
    }

    private fun AudioDownloadStatus.toBadgeState(): AudioDownloadBadgeState = when (this) {
        AudioDownloadStatus.QUEUED -> AudioDownloadBadgeState.QUEUED
        AudioDownloadStatus.DOWNLOADING -> AudioDownloadBadgeState.DOWNLOADING
        AudioDownloadStatus.PAUSED -> AudioDownloadBadgeState.PAUSED
        AudioDownloadStatus.COMPLETED -> AudioDownloadBadgeState.DOWNLOADED
        AudioDownloadStatus.FAILED -> AudioDownloadBadgeState.FAILED
    }

    private fun AudioDownloadedWork.matchesQuery(needle: String): Boolean {
        val rjCode = "rj${work.id}"
        return rjCode.contains(needle) ||
            work.title.lowercase().contains(needle) ||
            work.name.lowercase().contains(needle) ||
            work.vas.any { it.name.lowercase().contains(needle) } ||
            work.tags.any { it.name.lowercase().contains(needle) }
    }
}
