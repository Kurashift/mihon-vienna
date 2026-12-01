package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioQualityMode

fun AudioDownloadManager.preferredDownloadQuality(): AudioQualityMode =
    AudioQualityMode.fromPreference(basePreferences.audioDownloadQuality.get())

fun AudioDownloadManager.setPreferredDownloadQuality(quality: AudioQualityMode) {
    basePreferences.audioDownloadQuality.set(quality.preferenceValue)
}

fun AudioDownloadManager.cyclePreferredDownloadQuality(): AudioQualityMode {
    val next = preferredDownloadQuality().next()
    setPreferredDownloadQuality(next)
    return next
}

fun AudioDownloadManager.startDownloads() = dispatch(AudioDownloadQueueCommand.StartAll)

fun AudioDownloadManager.pauseAll(reason: AudioDownloadPauseReason = AudioDownloadPauseReason.USER) =
    dispatch(AudioDownloadQueueCommand.PauseAll(reason))

fun AudioDownloadManager.clearQueue() = dispatch(AudioDownloadQueueCommand.ClearAll)

suspend fun AudioDownloadManager.deleteWork(workId: Long) = deleteWorks(setOf(workId))
