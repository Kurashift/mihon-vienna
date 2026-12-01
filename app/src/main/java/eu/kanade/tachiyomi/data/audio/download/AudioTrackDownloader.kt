package eu.kanade.tachiyomi.data.audio.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.audio.AudioDownloadCandidate
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.fileExtension
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

class AudioInsufficientStorageException(message: String) : IOException(message)

data class AudioTrackDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSec: Long,
)

data class AudioTrackDownloadResult(
    val dirName: String,
    val track: AudioDownloadedTrack,
    val coverFileName: String?,
)

/**
 * Downloads a single ASMR track (media + matched subtitle + optional cover) into
 * `<downloadsDir>/ASMR/<workDir>/` with HTTP `Range` resume and temp-file promotion.
 *
 * Uses a derived [OkHttpClient] with no total call timeout so large lossless/video files (hundreds
 * of MiB to 1+ GiB) are never aborted mid-transfer while stalled links still fail on read timeout.
 */
class AudioTrackDownloader(
    baseClient: OkHttpClient,
    private val provider: AudioDownloadProvider,
    private val authTokenProvider: () -> String,
    private val subtitleFetcher: suspend (url: String, fallbackUrl: String?) -> String,
    private val urlRefresher: suspend (
        workId: Long,
        downloadKey: String,
        quality: AudioQualityMode,
    ) -> AudioDownloadCandidate?,
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val downloadClient: OkHttpClient = baseClient.newBuilder()
        .cache(null)
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private class DownloadTarget(
        var url: String,
        var format: String,
        var title: String,
        var subtitleUrl: String?,
        var subtitleFallback: String?,
        var finalFileName: String,
        var tmpFile: UniFile,
        var refreshed: Boolean = false,
    )

    suspend fun downloadTrack(
        task: AudioDownloadTask,
        existingWorkDirName: String?,
        hasLocalCover: Boolean,
        onProgress: (AudioTrackDownloadProgress) -> Unit,
    ): AudioTrackDownloadResult = withIOContext {
        ensureEnoughStorage(task.totalBytes)
        val (dirName, workDir) = provider.getWorkDir(
            work = task.work,
            existingDirName = existingWorkDirName,
            createIfMissing = true,
        ) ?: throw IOException("Failed to create ASMR download directory")
        val targetDir = provider.resolveFolder(workDir, task.folderPath, createIfMissing = true)
            ?: throw IOException("Failed to create folder ${task.folderPath}")

        val initialFileName = provider.buildTrackFileName(task.trackTitle, task.formatExtension)
        val target = DownloadTarget(
            url = task.downloadUrl,
            format = task.formatExtension,
            title = task.trackTitle,
            subtitleUrl = task.subtitleUrl,
            subtitleFallback = task.subtitleFallbackUrl,
            finalFileName = initialFileName,
            tmpFile = provider.findOrCreateFile(targetDir, provider.tmpFileName(initialFileName)),
        )

        val writtenSize = downloadWithRetries(task, targetDir, target, onProgress)
        val subtitleResult = downloadSubtitleIfPresent(
            targetDir = targetDir,
            folderPath = task.folderPath,
            trackFileName = target.finalFileName,
            subtitleUrl = target.subtitleUrl,
            subtitleFallbackUrl = target.subtitleFallback,
        )
        val coverUrl = task.work.mainCoverUrl ?: task.work.thumbnailCoverUrl ?: task.work.samCoverUrl
        val coverFileName = if (!hasLocalCover) downloadCoverIfPresent(workDir, coverUrl) else null
        val promoted = provider.promoteTempFile(targetDir, target.tmpFile, target.finalFileName)
        val finalSize = promoted.length().takeIf { it > 0L } ?: writtenSize

        buildResult(dirName, task, target, finalSize, subtitleResult, coverFileName)
    }

    private fun buildResult(
        dirName: String,
        task: AudioDownloadTask,
        target: DownloadTarget,
        finalSize: Long,
        subtitleResult: Pair<String, String>?,
        coverFileName: String?,
    ): AudioTrackDownloadResult {
        val relativePath = provider.relativePathFor(task.folderPath, target.finalFileName)
        return AudioTrackDownloadResult(
            dirName = dirName,
            track = AudioDownloadedTrack(
                downloadKey = task.downloadKey,
                trackKey = task.trackKey,
                workId = task.work.id,
                folderPath = task.folderPath,
                trackTitle = target.title,
                fileName = target.finalFileName,
                relativePath = relativePath,
                isVideo = task.isVideo,
                formatExtension = target.format,
                qualityMode = task.qualityMode,
                sizeBytes = finalSize,
                durationMs = task.durationMs,
                subtitleFileName = subtitleResult?.first,
                subtitleRelativePath = subtitleResult?.second,
                sourceStreamUrl = target.url,
                downloadedAt = clockMs(),
            ),
            coverFileName = coverFileName,
        )
    }

    private suspend fun downloadWithRetries(
        task: AudioDownloadTask,
        targetDir: UniFile,
        target: DownloadTarget,
        onProgress: (AudioTrackDownloadProgress) -> Unit,
    ): Long {
        var attempt = 0
        var retriedRange = false
        var lastError: Exception? = null
        while (attempt <= MAX_RETRIES) {
            currentCoroutineContext().ensureActive()
            try {
                return executeSingleAttempt(task.totalBytes, targetDir, target, onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RangeNotSatisfiableException) {
                if (retriedRange) throw e
                retriedRange = true
                resetTmpFile(targetDir, target)
            } catch (e: GoneHttpException) {
                if (!tryRefreshTarget(task, targetDir, target)) throw e
            } catch (e: NonRetryableHttpException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt >= MAX_RETRIES) break
                val backoffMs = retryBaseDelayMs shl attempt
                attempt++
                delay(backoffMs)
            }
        }
        throw lastError ?: IOException("Audio download failed")
    }

    private fun resetTmpFile(targetDir: UniFile, target: DownloadTarget): UniFile {
        target.tmpFile.delete()
        val fresh = provider.findOrCreateFile(targetDir, provider.tmpFileName(target.finalFileName))
        target.tmpFile = fresh
        return fresh
    }

    private suspend fun tryRefreshTarget(
        task: AudioDownloadTask,
        targetDir: UniFile,
        target: DownloadTarget,
    ): Boolean {
        if (target.refreshed) return false
        target.refreshed = true
        val refreshed = runCatching {
            urlRefresher(task.work.id, task.downloadKey, task.qualityMode)
        }.getOrNull() ?: return false
        if (refreshed.downloadUrl.isBlank() || refreshed.downloadUrl == target.url) return false

        target.url = refreshed.downloadUrl
        target.format = refreshed.formatExtension
        target.title = refreshed.playItem.trackTitle
        target.subtitleUrl = refreshed.playItem.subtitleUrl
        target.subtitleFallback = refreshed.playItem.subtitleFallbackUrl
        val nextFileName = provider.buildTrackFileName(target.title, target.format)
        if (nextFileName != target.finalFileName) {
            target.tmpFile.delete()
            target.finalFileName = nextFileName
            target.tmpFile = provider.findOrCreateFile(targetDir, provider.tmpFileName(nextFileName))
        }
        return true
    }

    private suspend fun executeSingleAttempt(
        fallbackTotal: Long,
        targetDir: UniFile,
        target: DownloadTarget,
        onProgress: (AudioTrackDownloadProgress) -> Unit,
    ): Long {
        val existingBytes = target.tmpFile.length().coerceAtLeast(0L)
        val request = buildRequest(target.url, existingBytes)
        downloadClient.newCall(request).execute().use { response ->
            validateResponseCode(response)

            val isPartial = response.code == HTTP_PARTIAL_CONTENT && existingBytes > 0L
            val resumeOffset = if (isPartial) existingBytes else 0L
            val activeTmp = if (!isPartial && existingBytes > 0L) resetTmpFile(targetDir, target) else target.tmpFile

            val body = response.body
            val contentLength = body.contentLength()
            val totalBytes = resolveTotalBytes(response, resumeOffset, contentLength, fallbackTotal)
            if (totalBytes > 0L) {
                ensureEnoughStorage((totalBytes - resumeOffset).coerceAtLeast(0L))
            }

            val downloaded = body.byteStream().use { input ->
                streamToTempFile(input, activeTmp, isPartial, resumeOffset, totalBytes, onProgress)
            }
            val expectedTotal = if (contentLength > 0L) resumeOffset + contentLength else totalBytes
            if (expectedTotal > 0L && downloaded < expectedTotal) {
                throw IOException("Incomplete download: $downloaded / $expectedTotal bytes")
            }

            onProgress(AudioTrackDownloadProgress(downloaded, maxOf(totalBytes, downloaded), 0L))
            return downloaded
        }
    }

    private fun validateResponseCode(response: Response) {
        val code = response.code
        when {
            code == HTTP_RANGE_NOT_SATISFIABLE -> throw RangeNotSatisfiableException()
            code in GONE_HTTP_CODES -> throw GoneHttpException(code)
            code in RETRYABLE_HTTP_CODES -> throw IOException("HTTP $code")
            !response.isSuccessful -> throw NonRetryableHttpException(code)
        }
    }

    private suspend fun streamToTempFile(
        input: InputStream,
        tmpFile: UniFile,
        append: Boolean,
        resumeOffset: Long,
        totalBytes: Long,
        onProgress: (AudioTrackDownloadProgress) -> Unit,
    ): Long {
        var downloaded = resumeOffset
        var lastProgressTime = clockMs()
        var lastSpeedTime = lastProgressTime
        var lastSpeedBytes = downloaded
        var displayedSpeed = 0L
        onProgress(AudioTrackDownloadProgress(downloaded, totalBytes, 0L))

        tmpFile.openOutputStream(append).use { output ->
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
                downloaded += read
                val now = clockMs()
                val speedElapsed = now - lastSpeedTime
                val shouldUpdateSpeed = speedElapsed >= SPEED_SAMPLE_INTERVAL_MS ||
                    (displayedSpeed == 0L && speedElapsed >= PROGRESS_INTERVAL_MS)
                if (shouldUpdateSpeed && speedElapsed > 0L) {
                    val sampleBytes = (downloaded - lastSpeedBytes).coerceAtLeast(0L)
                    val instantSpeed = (sampleBytes * 1000L) / speedElapsed
                    displayedSpeed = smoothSpeed(displayedSpeed, instantSpeed)
                    lastSpeedBytes = downloaded
                    lastSpeedTime = now
                }
                if (now - lastProgressTime >= PROGRESS_INTERVAL_MS) {
                    lastProgressTime = now
                    onProgress(AudioTrackDownloadProgress(downloaded, totalBytes, displayedSpeed))
                }
            }
            output.flush()
        }
        return downloaded
    }

    private fun smoothSpeed(previous: Long, instant: Long): Long {
        if (previous <= 0L) return instant
        return (instant * SPEED_EMA_ALPHA + previous * (1.0 - SPEED_EMA_ALPHA)).toLong().coerceAtLeast(0L)
    }

    private fun buildRequest(url: String, existingBytes: Long): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
        val token = authTokenProvider()
        if (token.isNotBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        if (existingBytes > 0L) {
            builder.header("Range", "bytes=$existingBytes-")
        }
        return builder.build()
    }

    private suspend fun downloadSubtitleIfPresent(
        targetDir: UniFile,
        folderPath: String,
        trackFileName: String,
        subtitleUrl: String?,
        subtitleFallbackUrl: String?,
    ): Pair<String, String>? {
        if (subtitleUrl.isNullOrBlank()) return null
        return try {
            val content = subtitleFetcher(subtitleUrl, subtitleFallbackUrl)
            if (content.isBlank()) return null
            val ext = subtitleUrl.substringBefore('?').fileExtension()
                .takeIf { it in SUBTITLE_EXTENSIONS }
                ?: "lrc"
            val subtitleName = provider.buildSubtitleFileName(trackFileName, ext)
            val temp = provider.findOrCreateFile(targetDir, provider.tmpFileName(subtitleName))
            try {
                temp.openOutputStream().use { output ->
                    output.write(content.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
                provider.promoteTempFile(targetDir, temp, subtitleName)
                subtitleName to provider.relativePathFor(folderPath, subtitleName)
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Audio subtitle download failed for $trackFileName" }
            null
        }
    }

    private fun downloadCoverIfPresent(workDir: UniFile, coverUrl: String?): String? {
        if (coverUrl.isNullOrBlank()) return null
        return runCatching {
            val request = Request.Builder().url(coverUrl).header("User-Agent", USER_AGENT).build()
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val bytes = response.body.bytes()
                val ext = coverUrl.substringBefore('?').fileExtension().ifBlank { "jpg" }
                provider.saveCover(workDir, bytes, ext)
            }
        }.onFailure {
            logcat(LogPriority.WARN, it) { "Audio cover download failed for $coverUrl" }
        }.getOrNull()
    }

    private fun ensureEnoughStorage(remainingBytes: Long) {
        val available = provider.availableSpaceBytes()
        if (available < 0L) return
        val required = maxOf(MIN_FREE_STORAGE_BYTES, remainingBytes + STORAGE_SAFETY_BUFFER_BYTES)
        if (available < required) {
            throw AudioInsufficientStorageException(
                "Insufficient storage: available=$available required=$required",
            )
        }
    }

    private fun resolveTotalBytes(
        response: Response,
        resumeOffset: Long,
        contentLength: Long,
        fallbackTotal: Long,
    ): Long {
        val contentRange = response.header("Content-Range")
        val rangeTotal = contentRange?.substringAfterLast('/')?.toLongOrNull()
        if (rangeTotal != null && rangeTotal > 0L) return rangeTotal
        if (contentLength > 0L) return resumeOffset + contentLength
        return fallbackTotal.coerceAtLeast(0L)
    }

    private class RangeNotSatisfiableException : IOException("HTTP 416 Range Not Satisfiable")
    private class GoneHttpException(code: Int) : IOException("HTTP $code")
    private class NonRetryableHttpException(code: Int) : IOException("HTTP $code")

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 30L
        private const val MAX_RETRIES = 3
        private const val DEFAULT_RETRY_BASE_DELAY_MS = 2_000L
        private const val STREAM_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_INTERVAL_MS = 400L
        private const val SPEED_SAMPLE_INTERVAL_MS = 1_000L
        private const val SPEED_EMA_ALPHA = 0.35
        private const val MIN_FREE_STORAGE_BYTES = 200L * 1024 * 1024
        private const val STORAGE_SAFETY_BUFFER_BYTES = 100L * 1024 * 1024
        private const val HTTP_PARTIAL_CONTENT = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private val RETRYABLE_HTTP_CODES = setOf(408, 429) + (500..599)
        private val GONE_HTTP_CODES = setOf(403, 404, 410)
        private val SUBTITLE_EXTENSIONS = setOf("lrc", "vtt", "srt", "ass")
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
    }
}
