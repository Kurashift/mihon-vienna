package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.download.writeDownloadIndex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * Persists unfinished ASMR download tasks across process restarts using atomic temp-file writes.
 */
class AudioDownloadQueueStore(
    private val queueFile: File,
    private val json: Json,
) {

    @Synchronized
    fun load(): List<AudioDownloadTask> {
        if (!queueFile.exists()) return emptyList()
        return runCatching {
            val raw = queueFile.readText(Charsets.UTF_8)
            json.decodeFromString<List<AudioDownloadTask>>(raw)
                .filter { it.status != AudioDownloadStatus.COMPLETED }
                .map { task ->
                    if (task.status == AudioDownloadStatus.DOWNLOADING) {
                        task.copy(status = AudioDownloadStatus.PAUSED, bytesPerSec = 0L)
                    } else {
                        task.copy(bytesPerSec = 0L)
                    }
                }
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Failed to restore audio download queue" }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(tasks: List<AudioDownloadTask>) {
        runCatching {
            queueFile.parentFile?.mkdirs()
            val active = tasks.filter { it.status != AudioDownloadStatus.COMPLETED }
            val bytes = json.encodeToString(active).toByteArray(Charsets.UTF_8)
            writeDownloadIndex(queueFile, bytes)
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Failed to save audio download queue" }
        }
    }
}
