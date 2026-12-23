package eu.kanade.tachiyomi.ui.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tachiyomi.domain.history.model.HistoryUpdate
import java.util.Date

internal class ReaderHistoryRecorder(
    private val upsert: suspend (HistoryUpdate) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var startedAt: Long? = null
    private var reading = false
    private var pendingSave: Job? = null

    @Synchronized
    fun restartTimer() {
        reading = true
        startedAt = now()
    }

    @Synchronized
    fun restartTimerIfReading() {
        if (reading) startedAt = now()
    }

    @Synchronized
    fun pauseTimer() {
        reading = false
    }

    @Synchronized
    fun save(
        chapterId: Long,
        incognito: Boolean,
        resolveTargetChapterId: (suspend () -> Long)? = null,
        flushProgress: suspend () -> Unit = {},
    ): Job? {
        val endedAt = now()
        val duration = startedAt?.let { (endedAt - it).coerceAtLeast(0) } ?: 0
        startedAt = null
        if (incognito) return null

        val previousSave = pendingSave
        return scope.launch {
            previousSave?.join()
            try {
                flushProgress()
            } catch (error: Exception) {
                onError(error)
            }
            val targetChapterId = try {
                resolveTargetChapterId?.invoke() ?: chapterId
            } catch (error: Exception) {
                onError(error)
                chapterId
            }
            try {
                upsert(HistoryUpdate(targetChapterId, Date(endedAt), duration))
            } catch (error: Exception) {
                onError(error)
            }
        }.also { pendingSave = it }
    }
}
