package eu.kanade.tachiyomi.data.audio.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.downloadKey
import eu.kanade.tachiyomi.data.download.readDownloadDirectory
import eu.kanade.tachiyomi.data.download.writeDownloadIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException

/**
 * In-memory and persisted index of downloaded ASMR works and tracks.
 *
 * UI and playback query [works] immediately from memory without touching SAF storage.
 * Disk reconciliation is explicit and guarded against transient empty SAF listings so an
 * unreliable document provider never wipes a valid offline index.
 */
class AudioDownloadIndex(
    private val indexFile: File,
    internal val provider: AudioDownloadProvider,
    private val json: Json,
) {
    private val mutex = Mutex()
    private val _works = MutableStateFlow(readSnapshotFromDisk())
    val works: StateFlow<Map<Long, AudioDownloadedWork>> = _works.asStateFlow()

    /**
     * Old track files replaced while currently playing, queued for safe cleanup once playback
     * advances or stops. Pairs are `(workDirName, relativePath)`.
     */
    private val deferredDeletions = mutableSetOf<Pair<String, String>>()

    fun getWork(workId: Long): AudioDownloadedWork? = _works.value[workId]

    fun getTrack(workId: Long, downloadKey: String): AudioDownloadedTrack? =
        _works.value[workId]?.tracks?.get(downloadKey)

    fun resolveTrackFile(workId: Long, downloadKey: String): UniFile? {
        val work = _works.value[workId] ?: return null
        val track = work.tracks[downloadKey] ?: return null
        val workDir = provider.findWorkDir(work.dirName) ?: return null
        return provider.resolveRelativeFile(workDir, track.relativePath)
    }

    fun resolveSubtitleFile(workId: Long, downloadKey: String): UniFile? {
        val work = _works.value[workId] ?: return null
        val track = work.tracks[downloadKey] ?: return null
        val subtitlePath = track.subtitleRelativePath ?: return null
        val workDir = provider.findWorkDir(work.dirName) ?: return null
        return provider.resolveRelativeFile(workDir, subtitlePath)
    }

    fun resolveCoverFile(workId: Long): UniFile? {
        val work = _works.value[workId] ?: return null
        val workDir = provider.findWorkDir(work.dirName) ?: return null
        return provider.findCoverFile(workDir, work.coverFileName)
    }

    suspend fun recordTrackDownloaded(
        work: Work,
        dirName: String,
        track: AudioDownloadedTrack,
        coverFileName: String? = null,
        totalCatalogTrackCount: Int = 0,
        nowMs: Long = System.currentTimeMillis(),
    ): AudioDownloadedWork = mutex.withLock {
        val current = _works.value
        val existing = current[work.id]
        val mergedWork = if (work.tags.isNotEmpty() || existing == null) work else existing.work
        val updatedTracks = (existing?.tracks ?: emptyMap()) + (track.downloadKey to track)
        val updatedWork = AudioDownloadedWork(
            work = mergedWork,
            dirName = existing?.dirName?.ifBlank { dirName } ?: dirName,
            coverFileName = coverFileName ?: existing?.coverFileName,
            totalCatalogTrackCount = maxOf(
                totalCatalogTrackCount,
                existing?.totalCatalogTrackCount ?: 0,
                updatedTracks.size,
            ),
            tracks = updatedTracks,
            updatedAt = nowMs,
        )
        val next = current + (work.id to updatedWork)
        _works.value = next
        persistSnapshotLocked(next)
        provider.findWorkDir(updatedWork.dirName)?.let { provider.writeWorkMetadata(it, updatedWork) }
        updatedWork
    }

    suspend fun removeTracks(
        workId: Long,
        downloadKeys: Set<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): AudioDownloadedWork? = mutex.withLock {
        if (downloadKeys.isEmpty()) return@withLock _works.value[workId]
        val current = _works.value
        val existing = current[workId] ?: return@withLock null
        val remaining = existing.tracks - downloadKeys
        if (remaining.isEmpty()) {
            val next = current - workId
            _works.value = next
            persistSnapshotLocked(next)
            return@withLock null
        }
        val updated = existing.copy(tracks = remaining, updatedAt = nowMs)
        val next = current + (workId to updated)
        _works.value = next
        persistSnapshotLocked(next)
        provider.findWorkDir(updated.dirName)?.let { provider.writeWorkMetadata(it, updated) }
        updated
    }

    suspend fun removeWork(workId: Long): Boolean = mutex.withLock {
        val current = _works.value
        if (workId !in current) return@withLock false
        val next = current - workId
        _works.value = next
        persistSnapshotLocked(next)
        true
    }

    suspend fun scheduleDeferredDelete(dirName: String, relativePath: String) {
        if (dirName.isBlank() || relativePath.isBlank()) return
        mutex.withLock {
            deferredDeletions += dirName to relativePath
        }
    }

    /**
     * Deletes any replaced files that were kept alive while actively playing, skipping entries
     * whose `(dirName, relativePath)` still matches [isProtected].
     */
    suspend fun flushDeferredDeletes(
        isProtected: (dirName: String, relativePath: String) -> Boolean = { _, _ -> false },
    ) {
        mutex.withLock {
            if (deferredDeletions.isEmpty()) return
            val iterator = deferredDeletions.iterator()
            while (iterator.hasNext()) {
                val (dirName, relativePath) = iterator.next()
                if (isProtected(dirName, relativePath)) continue
                val workDir = provider.findWorkDir(dirName)
                if (workDir == null || provider.resolveRelativeFile(workDir, relativePath) == null) {
                    iterator.remove()
                } else if (provider.deleteRelativeFile(workDir, relativePath)) {
                    iterator.remove()
                }
            }
        }
    }

    /**
     * Reconciles the in-memory index against `<downloadsDir>/ASMR/` on disk.
     *
     * Throws [IOException] (leaving the previous index untouched) when the SAF root cannot be
     * listed or transiently returns empty while previously indexed work directories still exist.
     */
    suspend fun verifyAndRebuildFromDisk(nowMs: Long = System.currentTimeMillis()): Map<Long, AudioDownloadedWork> =
        mutex.withLock {
            val previous = _works.value
            val root = provider.getAsmrRootDir(createIfMissing = false)
            if (root == null) {
                return@withLock handleMissingAsmrRootLocked(previous)
            }

            val entries = readDownloadDirectory(root) {
                previous.values.any { work -> root.findFile(work.dirName)?.exists() == true }
            }

            val rebuilt = linkedMapOf<Long, AudioDownloadedWork>()
            val seenDirs = hashSetOf<String>()
            reconcileIndexedWorks(root, previous, rebuilt, seenDirs, nowMs)
            discoverUnindexedWorks(entries, rebuilt, seenDirs, nowMs)

            _works.value = rebuilt
            persistSnapshotLocked(rebuilt)
            rebuilt
        }

    private fun handleMissingAsmrRootLocked(
        previous: Map<Long, AudioDownloadedWork>,
    ): Map<Long, AudioDownloadedWork> {
        if (previous.isEmpty()) return previous
        if (!provider.canListDownloadsRoot()) {
            throw IOException("ASMR download directory is temporarily unavailable")
        }
        _works.value = emptyMap()
        persistSnapshotLocked(emptyMap())
        return emptyMap()
    }

    private fun reconcileIndexedWorks(
        root: UniFile,
        previous: Map<Long, AudioDownloadedWork>,
        rebuilt: MutableMap<Long, AudioDownloadedWork>,
        seenDirs: MutableSet<String>,
        nowMs: Long,
    ) {
        for ((workId, indexed) in previous) {
            val workDir = root.findFile(indexed.dirName)?.takeIf { it.isDirectory } ?: continue
            seenDirs += indexed.dirName
            val diskMeta = provider.readWorkMetadata(workDir)
            val mergedBase = if (diskMeta != null && diskMeta.updatedAt > indexed.updatedAt) {
                diskMeta.copy(dirName = indexed.dirName)
            } else {
                indexed
            }
            validateWorkEntry(workDir, mergedBase, indexed.dirName, nowMs)?.let {
                rebuilt[workId] = it
            }
        }
    }

    private fun discoverUnindexedWorks(
        entries: List<UniFile>,
        rebuilt: MutableMap<Long, AudioDownloadedWork>,
        seenDirs: Set<String>,
        nowMs: Long,
    ) {
        for (dir in entries) {
            val dirName = dir.name ?: continue
            if (!dir.isDirectory || dirName in seenDirs) continue
            val meta = provider.readWorkMetadata(dir) ?: continue
            validateWorkEntry(dir, meta, dirName, nowMs)?.let {
                rebuilt[meta.work.id] = it
            }
        }
    }

    private fun validateWorkEntry(
        workDir: UniFile,
        source: AudioDownloadedWork,
        dirName: String,
        nowMs: Long,
    ): AudioDownloadedWork? {
        val validTracks = validateWorkTracks(workDir, source.tracks)
        if (validTracks.isEmpty()) return null
        val coverName = provider.findCoverFile(workDir, source.coverFileName)?.name
        return source.copy(
            dirName = dirName,
            coverFileName = coverName,
            tracks = validTracks,
            updatedAt = source.updatedAt.takeIf { it > 0L } ?: nowMs,
        )
    }

    private fun validateWorkTracks(
        workDir: UniFile,
        tracks: Map<String, AudioDownloadedTrack>,
    ): Map<String, AudioDownloadedTrack> {
        val valid = linkedMapOf<String, AudioDownloadedTrack>()
        for ((key, track) in tracks) {
            val mediaFile = provider.resolveRelativeFile(workDir, track.relativePath) ?: continue
            val actualSize = mediaFile.length().takeIf { it > 0L } ?: track.sizeBytes
            val subtitleExists = track.subtitleRelativePath?.let {
                provider.resolveRelativeFile(workDir, it) != null
            } == true
            valid[key] = track.copy(
                sizeBytes = actualSize,
                subtitleFileName = if (subtitleExists) track.subtitleFileName else null,
                subtitleRelativePath = if (subtitleExists) track.subtitleRelativePath else null,
            )
        }
        return valid
    }

    private fun readSnapshotFromDisk(): Map<Long, AudioDownloadedWork> {
        if (!indexFile.exists()) return emptyMap()
        return runCatching {
            val raw = indexFile.readText(Charsets.UTF_8)
            json.decodeFromString<AudioDownloadIndexSnapshot>(raw).works
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Failed to read audio download index; starting from empty snapshot" }
        }.getOrDefault(emptyMap())
    }

    private fun persistSnapshotLocked(works: Map<Long, AudioDownloadedWork>) {
        runCatching {
            indexFile.parentFile?.mkdirs()
            val bytes = json.encodeToString(AudioDownloadIndexSnapshot(works = works)).toByteArray(Charsets.UTF_8)
            writeDownloadIndex(indexFile, bytes)
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Failed to persist audio download index" }
        }
    }
}

fun AudioDownloadIndex.getTrack(item: AudioPlayItem): AudioDownloadedTrack? =
    getTrack(item.workId, item.downloadKey)

fun AudioDownloadIndex.totalSizeBytes(): Long = works.value.values.sumOf { it.totalSizeBytes }

fun AudioDownloadIndex.totalWorkCount(): Int = works.value.size

fun AudioDownloadIndex.totalTrackCount(): Int = works.value.values.sumOf { it.downloadedTrackCount }
