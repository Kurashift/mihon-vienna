package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.data.audio.AudioDownloadCandidate
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.KikoeruApi
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.buildAudioDownloadCandidates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

enum class AudioDownloadPauseReason {
    USER,
    NO_NETWORK,
    WIFI_REQUIRED,
    STORAGE_LOW,
}

sealed interface AudioDownloadQueueCommand {
    data object StartAll : AudioDownloadQueueCommand
    data class PauseAll(
        val reason: AudioDownloadPauseReason = AudioDownloadPauseReason.USER,
    ) : AudioDownloadQueueCommand
    data class PauseTask(val taskId: String) : AudioDownloadQueueCommand
    data class ResumeTask(val taskId: String) : AudioDownloadQueueCommand
    data class PauseWork(val workId: Long) : AudioDownloadQueueCommand
    data class ResumeWork(val workId: Long) : AudioDownloadQueueCommand
    data object RetryAllFailed : AudioDownloadQueueCommand
    data class MoveTaskToTop(val taskId: String) : AudioDownloadQueueCommand
    data class MoveWorkToTop(val workId: Long) : AudioDownloadQueueCommand
    data class CancelTask(val taskId: String) : AudioDownloadQueueCommand
    data class CancelWork(val workId: Long) : AudioDownloadQueueCommand
    data object ClearAll : AudioDownloadQueueCommand
}

fun interface AudioDownloadServiceLauncher {
    fun ensureRunning()
}

/**
 * Single facade owning the ASMR download queue, concurrency scheduling, quality-upgrade atomic
 * replacement and offline deletion.
 *
 * The queue state is persisted in [queueStore] and the completed offline catalog lives in [index].
 * Active transfer coroutines are kept alive by [AudioDownloadService] via [serviceLauncher].
 */
class AudioDownloadManager(
    private val api: KikoeruApi,
    internal val basePreferences: BasePreferences,
    private val provider: AudioDownloadProvider,
    val index: AudioDownloadIndex,
    private val queueStore: AudioDownloadQueueStore,
    private val downloader: AudioTrackDownloader,
    private val serviceLauncher: AudioDownloadServiceLauncher,
    private val isTrackPlaying: (dirName: String, relativePath: String) -> Boolean = { _, _ -> false },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val queueMutex = Mutex()
    private val activeJobs = mutableMapOf<String, Job>()

    private val _queueState = MutableStateFlow(queueStore.load())
    val queueState: StateFlow<List<AudioDownloadTask>> = _queueState.asStateFlow()

    val downloadedWorks: StateFlow<Map<Long, AudioDownloadedWork>> = index.works

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _pauseReason = MutableStateFlow<AudioDownloadPauseReason?>(null)
    val pauseReason: StateFlow<AudioDownloadPauseReason?> = _pauseReason.asStateFlow()

    val activeCount: StateFlow<Int> = _queueState
        .map { tasks -> tasks.count { it.isActive } }
        .stateIn(scope, SharingStarted.Eagerly, _queueState.value.count { it.isActive })

    suspend fun enqueueWork(
        work: Work,
        nodes: List<TrackNode>? = null,
        includeVideos: Boolean = false,
        replaceExisting: Boolean = false,
    ): Int {
        val resolvedNodes = nodes ?: api.fetchTracks(work.id)
        val quality = preferredDownloadQuality()
        val allCandidates = resolvedNodes.buildAudioDownloadCandidates(work, quality)
        val selected = AudioDownloadPlanner.selectBulkCandidates(allCandidates, includeVideos = includeVideos)
        val catalogTrackCount = AudioDownloadPlanner.selectBulkCandidates(allCandidates, includeVideos = false).size
        return enqueueCandidates(work, selected, catalogTrackCount, replaceExisting)
    }

    suspend fun enqueueFolder(
        work: Work,
        folderPath: String,
        nodes: List<TrackNode>? = null,
        includeVideos: Boolean = false,
        replaceExisting: Boolean = false,
    ): Int {
        val resolvedNodes = nodes ?: api.fetchTracks(work.id)
        val quality = preferredDownloadQuality()
        val allCandidates = resolvedNodes.buildAudioDownloadCandidates(work, quality)
        val folderCandidates = allCandidates.filter { candidate ->
            candidate.playItem.folderPath == folderPath ||
                (folderPath.isNotEmpty() && candidate.playItem.folderPath.startsWith("$folderPath/"))
        }
        val selected = AudioDownloadPlanner.selectBulkCandidates(folderCandidates, includeVideos = includeVideos)
        val catalogTrackCount = AudioDownloadPlanner.selectBulkCandidates(allCandidates, includeVideos = false).size
        return enqueueCandidates(work, selected, catalogTrackCount, replaceExisting)
    }

    fun enqueueWorksBatch(works: List<Work>) {
        if (works.isEmpty()) return
        scope.launch {
            for (work in works) {
                try {
                    enqueueWork(work = work)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Failed to enqueue ASMR work ${work.id}" }
                }
            }
        }
    }

    suspend fun enqueueCandidates(
        work: Work,
        candidates: List<AudioDownloadCandidate>,
        totalCatalogTrackCount: Int = candidates.size,
        replaceExisting: Boolean = false,
    ): Int {
        if (candidates.isEmpty()) return 0
        val addedCount = queueMutex.withLock {
            mergeCandidatesLocked(work, candidates, totalCatalogTrackCount, replaceExisting)
        }
        if (addedCount > 0) {
            serviceLauncher.ensureRunning()
        }
        return addedCount
    }

    fun dispatch(command: AudioDownloadQueueCommand) {
        scope.launch {
            dispatchSuspend(command)
        }
    }

    suspend fun dispatchSuspend(command: AudioDownloadQueueCommand) {
        when (command) {
            AudioDownloadQueueCommand.StartAll -> resumeMatching {
                it.status == AudioDownloadStatus.PAUSED || it.status == AudioDownloadStatus.FAILED
            }
            is AudioDownloadQueueCommand.PauseAll -> pauseAllLocked(command.reason)
            is AudioDownloadQueueCommand.PauseTask -> pauseMatching { it.id == command.taskId && it.isActive }
            is AudioDownloadQueueCommand.ResumeTask -> resumeMatching {
                it.id == command.taskId &&
                    (it.status == AudioDownloadStatus.PAUSED || it.status == AudioDownloadStatus.FAILED)
            }
            is AudioDownloadQueueCommand.PauseWork -> pauseMatching { it.work.id == command.workId && it.isActive }
            is AudioDownloadQueueCommand.ResumeWork -> resumeMatching {
                it.work.id == command.workId &&
                    (it.status == AudioDownloadStatus.PAUSED || it.status == AudioDownloadStatus.FAILED)
            }
            AudioDownloadQueueCommand.RetryAllFailed -> resumeMatching { it.status == AudioDownloadStatus.FAILED }
            is AudioDownloadQueueCommand.MoveTaskToTop -> reorderToTop { it.id == command.taskId }
            is AudioDownloadQueueCommand.MoveWorkToTop -> reorderToTop { it.work.id == command.workId }
            is AudioDownloadQueueCommand.CancelTask -> cancelMatching { it.id == command.taskId }
            is AudioDownloadQueueCommand.CancelWork -> cancelMatching { it.work.id == command.workId }
            AudioDownloadQueueCommand.ClearAll -> clearAllLocked()
        }
    }

    suspend fun deleteTracks(workId: Long, downloadKeys: Set<String>) {
        if (downloadKeys.isEmpty()) return
        cancelMatching { it.id in downloadKeys }
        val work = index.getWork(workId) ?: return
        val workDir = provider.findWorkDir(work.dirName)
        if (workDir != null) {
            for (key in downloadKeys) {
                val track = work.tracks[key] ?: continue
                provider.deleteRelativeFile(workDir, track.relativePath)
                track.subtitleRelativePath?.let { provider.deleteRelativeFile(workDir, it) }
            }
        }
        val remaining = index.removeTracks(workId, downloadKeys)
        if (remaining == null) {
            provider.deleteWorkDirectory(work.dirName)
        }
    }

    suspend fun deleteWorks(workIds: Set<Long>) {
        for (workId in workIds) {
            cancelMatching { it.work.id == workId }
            val work = index.getWork(workId)
            index.removeWork(workId)
            if (work != null) {
                provider.deleteWorkDirectory(work.dirName)
            }
        }
    }

    private fun mergeCandidatesLocked(
        work: Work,
        candidates: List<AudioDownloadCandidate>,
        totalCatalogTrackCount: Int,
        replaceExisting: Boolean,
    ): Int {
        val current = _queueState.value.toMutableList()
        val byId = current.associateBy { it.id }.toMutableMap()
        var added = 0
        val now = System.currentTimeMillis()
        for (candidate in candidates) {
            val downloaded = index.getTrack(work.id, candidate.downloadKey)
            if (!shouldEnqueueCandidate(downloaded, candidate, replaceExisting)) continue
            val existingTask = byId[candidate.downloadKey]
            if (existingTask != null) {
                if (reactivateExistingTask(current, existingTask, candidate)) added++
                continue
            }
            val task = AudioDownloadPlanner.toTask(
                work = work,
                candidate = candidate,
                totalCatalogTrackCount = totalCatalogTrackCount,
                existingTrack = downloaded.takeIf { replaceExisting },
                createdAt = now + added,
            )
            current += task
            byId[task.id] = task
            added++
        }
        if (added > 0) {
            publishQueueLocked(current)
            _pauseReason.value = null
            _isRunning.value = true
            scheduleNextLocked()
        }
        return added
    }

    private fun shouldEnqueueCandidate(
        downloaded: AudioDownloadedTrack?,
        candidate: AudioDownloadCandidate,
        replaceExisting: Boolean,
    ): Boolean {
        if (downloaded == null) return true
        if (!replaceExisting) return false
        return AudioDownloadPlanner.canRedownloadWithQuality(downloaded, candidate)
    }

    private fun reactivateExistingTask(
        current: MutableList<AudioDownloadTask>,
        existingTask: AudioDownloadTask,
        candidate: AudioDownloadCandidate,
    ): Boolean {
        if (existingTask.status != AudioDownloadStatus.PAUSED &&
            existingTask.status != AudioDownloadStatus.FAILED
        ) {
            return false
        }
        val idx = current.indexOfFirst { it.id == existingTask.id }
        if (idx < 0) return false
        current[idx] = existingTask.copy(
            status = AudioDownloadStatus.QUEUED,
            errorMessage = null,
            downloadUrl = candidate.downloadUrl,
            formatExtension = candidate.formatExtension,
            qualityMode = candidate.qualityMode,
        )
        return true
    }

    private suspend fun pauseAllLocked(reason: AudioDownloadPauseReason) {
        val jobsToJoin = queueMutex.withLock {
            _isRunning.value = false
            _pauseReason.value = reason
            val jobs = activeJobs.values.toList()
            activeJobs.clear()
            jobs.forEach { it.cancel() }
            val updated = _queueState.value.map { task ->
                if (task.isActive) task.copy(status = AudioDownloadStatus.PAUSED, bytesPerSec = 0L) else task
            }
            publishQueueLocked(updated)
            jobs
        }
        jobsToJoin.forEach { runCatching { it.join() } }
    }

    private suspend fun pauseMatching(predicate: (AudioDownloadTask) -> Boolean) {
        queueMutex.withLock {
            val updated = _queueState.value.map { task ->
                if (predicate(task)) {
                    activeJobs.remove(task.id)?.cancel()
                    task.copy(status = AudioDownloadStatus.PAUSED, bytesPerSec = 0L)
                } else {
                    task
                }
            }
            publishQueueLocked(updated)
            if (_isRunning.value) scheduleNextLocked()
        }
    }

    private suspend fun resumeMatching(predicate: (AudioDownloadTask) -> Boolean) {
        val shouldStart = queueMutex.withLock {
            var changed = false
            val updated = _queueState.value.map { task ->
                if (predicate(task)) {
                    changed = true
                    task.copy(status = AudioDownloadStatus.QUEUED, errorMessage = null, bytesPerSec = 0L)
                } else {
                    task
                }
            }
            if (changed) {
                publishQueueLocked(updated)
                _pauseReason.value = null
                _isRunning.value = true
                scheduleNextLocked()
            }
            changed
        }
        if (shouldStart) {
            serviceLauncher.ensureRunning()
        }
    }

    private suspend fun reorderToTop(predicate: (AudioDownloadTask) -> Boolean) {
        queueMutex.withLock {
            val current = _queueState.value
            val (matching, rest) = current.partition(predicate)
            if (matching.isNotEmpty()) {
                publishQueueLocked(matching + rest)
            }
        }
    }

    private suspend fun cancelMatching(predicate: (AudioDownloadTask) -> Boolean) {
        val (removedTasks, removedJobs) = queueMutex.withLock {
            val (matching, rest) = _queueState.value.partition(predicate)
            val jobs = matching.mapNotNull { activeJobs.remove(it.id) }
            jobs.forEach { it.cancel() }
            if (matching.isNotEmpty()) {
                publishQueueLocked(rest)
                if (_isRunning.value) scheduleNextLocked()
            }
            matching to jobs
        }
        removedJobs.forEach { runCatching { it.join() } }
        removedTasks.forEach { cleanupTempFile(it) }
    }

    private suspend fun clearAllLocked() {
        val (allTasks, jobs) = queueMutex.withLock {
            _isRunning.value = false
            _pauseReason.value = null
            val tasks = _queueState.value
            val runningJobs = activeJobs.values.toList()
            activeJobs.clear()
            runningJobs.forEach { it.cancel() }
            publishQueueLocked(emptyList())
            tasks to runningJobs
        }
        jobs.forEach { runCatching { it.join() } }
        allTasks.forEach { cleanupTempFile(it) }
    }

    private fun scheduleNextLocked() {
        if (!_isRunning.value) return
        val limit = basePreferences.audioDownloadConcurrency.get().coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        val current = _queueState.value.toMutableList()
        var changed = false

        while (activeJobs.size < limit) {
            val nextIndex = current.indexOfFirst {
                it.status == AudioDownloadStatus.QUEUED && it.id !in activeJobs
            }
            if (nextIndex < 0) break
            val task = current[nextIndex].copy(status = AudioDownloadStatus.DOWNLOADING, errorMessage = null)
            current[nextIndex] = task
            changed = true
            val job = launchTrackJob(task)
            activeJobs[task.id] = job
            job.start()
        }

        if (changed) {
            publishQueueLocked(current)
        }
        if (activeJobs.isEmpty() && current.none { it.status == AudioDownloadStatus.QUEUED }) {
            _isRunning.value = false
        }
    }

    private fun launchTrackJob(task: AudioDownloadTask): Job {
        return scope.launch(start = CoroutineStart.LAZY) {
            try {
                executeTrackJob(task)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AudioInsufficientStorageException) {
                logcat(LogPriority.ERROR, e) { "ASMR download stopped: insufficient storage" }
                onTrackFailed(task.id, e.message ?: "Insufficient storage")
                dispatch(AudioDownloadQueueCommand.PauseAll(AudioDownloadPauseReason.STORAGE_LOW))
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "ASMR track download failed: ${task.trackTitle}" }
                onTrackFailed(task.id, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun executeTrackJob(task: AudioDownloadTask) {
        val existingWork = index.getWork(task.work.id)
        val hasLocalCover = existingWork?.coverFileName != null &&
            provider.findWorkDir(existingWork.dirName)?.let {
                provider.findCoverFile(it, existingWork.coverFileName) != null
            } == true

        val result = downloader.downloadTrack(
            task = task,
            existingWorkDirName = existingWork?.dirName,
            hasLocalCover = hasLocalCover,
            onProgress = { progress -> updateTaskProgress(task.id, progress) },
        )

        val oldRelativePath = task.replacedRelativePath
        val oldWorkDirName = existingWork?.dirName ?: result.dirName

        index.recordTrackDownloaded(
            work = task.work,
            dirName = result.dirName,
            track = result.track,
            coverFileName = result.coverFileName,
            totalCatalogTrackCount = task.totalCatalogTrackCount,
        )

        if (task.isReplacement && !oldRelativePath.isNullOrBlank() &&
            oldRelativePath != result.track.relativePath
        ) {
            cleanupReplacedFile(oldWorkDirName, oldRelativePath)
        }

        onTrackFinished(task.id)
    }

    private suspend fun cleanupReplacedFile(dirName: String, oldRelativePath: String) {
        if (isTrackPlaying(dirName, oldRelativePath)) {
            index.scheduleDeferredDelete(dirName, oldRelativePath)
            return
        }
        val workDir = provider.findWorkDir(dirName) ?: return
        provider.deleteRelativeFile(workDir, oldRelativePath)
    }

    private fun updateTaskProgress(taskId: String, progress: AudioTrackDownloadProgress) {
        val current = _queueState.value
        val idx = current.indexOfFirst { it.id == taskId && it.status == AudioDownloadStatus.DOWNLOADING }
        if (idx < 0) return
        val existing = current[idx]
        val next = current.toMutableList()
        next[idx] = existing.copy(
            downloadedBytes = progress.downloadedBytes,
            totalBytes = progress.totalBytes.takeIf { it > 0L } ?: existing.totalBytes,
            bytesPerSec = progress.bytesPerSec,
        )
        _queueState.value = next
    }

    private suspend fun onTrackFinished(taskId: String) {
        queueMutex.withLock {
            activeJobs.remove(taskId)
            publishQueueLocked(_queueState.value.filterNot { it.id == taskId })
            scheduleNextLocked()
        }
    }

    private suspend fun onTrackFailed(taskId: String, message: String) {
        queueMutex.withLock {
            activeJobs.remove(taskId)
            val updated = _queueState.value.map { task ->
                if (task.id == taskId) {
                    task.copy(status = AudioDownloadStatus.FAILED, bytesPerSec = 0L, errorMessage = message)
                } else {
                    task
                }
            }
            publishQueueLocked(updated)
            scheduleNextLocked()
        }
    }

    private fun publishQueueLocked(tasks: List<AudioDownloadTask>) {
        _queueState.value = tasks
        queueStore.save(tasks)
    }

    private fun cleanupTempFile(task: AudioDownloadTask) {
        runCatching {
            val dirName = index.getWork(task.work.id)?.dirName ?: provider.workDirName(task.work)
            val workDir = provider.findWorkDir(dirName) ?: return
            val folderDir = provider.resolveFolder(workDir, task.folderPath, createIfMissing = false) ?: return
            val finalFileName = provider.buildTrackFileName(task.trackTitle, task.formatExtension)
            folderDir.findFile(provider.tmpFileName(finalFileName))?.delete()
            if (task.folderPath.isNotEmpty()) {
                provider.deleteEmptyParents(workDir, task.folderPath)
            }
            if (index.getWork(task.work.id) == null) {
                val children = workDir.listFiles()
                if (children != null && children.isEmpty()) {
                    workDir.delete()
                }
            }
        }
    }

    companion object {
        private const val MIN_CONCURRENCY = 1
        private const val MAX_CONCURRENCY = 3
    }
}
