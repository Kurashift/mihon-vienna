package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.AudioDownloadCandidate
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.Work
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class AudioTrackDownloaderTest {

    @TempDir
    lateinit var tempDir: File

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `downloads track with subtitle and cover and removes temp files`() = runBlocking {
        val payload = ByteArray(16 * 1024) { (it % 251).toByte() }
        val coverBytes = byteArrayOf(1, 2, 3, 4)
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val client = mockClient { request ->
            when (request.url.encodedPath) {
                "/media/01.flac" -> okResponse(request, payload)
                "/cover.jpg" -> okResponse(request, coverBytes, "image/jpeg")
                else -> statusResponse(request, 404)
            }
        }
        val downloader = AudioTrackDownloader(
            baseClient = client,
            provider = provider,
            authTokenProvider = { "secret-jwt" },
            subtitleFetcher = { _, _ -> "[00:01.00]Hello" },
            urlRefresher = { _, _, _ -> null },
            retryBaseDelayMs = 1L,
        )

        val result = downloader.downloadTrack(
            task = sampleTask("https://cdn.example/media/01.flac", "flac", subtitleUrl = "https://cdn.example/01.lrc"),
            existingWorkDirName = null,
            hasLocalCover = false,
            onProgress = {},
        )

        val workDir = provider.findWorkDir(result.dirName)!!
        val savedMedia = provider.resolveRelativeFile(workDir, result.track.relativePath)!!
        assertArrayEquals(payload, savedMedia.openInputStream().use { it.readBytes() })
        assertNull(provider.resolveRelativeFile(workDir, "${result.track.relativePath}.tmp"))

        val savedSub = provider.resolveRelativeFile(workDir, result.track.subtitleRelativePath!!)!!
        assertEquals("[00:01.00]Hello", savedSub.openInputStream().use { it.readBytes().toString(Charsets.UTF_8) })
        assertEquals("cover.jpg", result.coverFileName)
        assertNotNull(provider.findCoverFile(workDir, result.coverFileName))
    }

    @Test
    fun `resumes partial temp file with HTTP 206 Range request`() = runBlocking {
        val fullPayload = ByteArray(4096) { (it % 199).toByte() }
        val prefixLen = 1024
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val task = sampleTask("https://cdn.example/media/resume.flac", "flac")
        val (_, workDir) = provider.getWorkDir(task.work, createIfMissing = true)!!
        val folderDir = provider.resolveFolder(workDir, task.folderPath, createIfMissing = true)!!
        val tmpFile = provider.findOrCreateFile(folderDir, "01.flac.tmp")
        tmpFile.openOutputStream().use { it.write(fullPayload, 0, prefixLen) }

        var observedRange: String? = null
        val client = mockClient { request ->
            observedRange = request.header("Range")
            val remainder = fullPayload.copyOfRange(prefixLen, fullPayload.size)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $prefixLen-${fullPayload.lastIndex}/${fullPayload.size}")
                .body(remainder.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }

        val downloader = AudioTrackDownloader(
            baseClient = client,
            provider = provider,
            authTokenProvider = { "" },
            subtitleFetcher = { _, _ -> "" },
            urlRefresher = { _, _, _ -> null },
            retryBaseDelayMs = 1L,
        )
        val result = downloader.downloadTrack(task, null, hasLocalCover = true, onProgress = {})

        assertEquals("bytes=$prefixLen-", observedRange)
        val saved = provider.resolveRelativeFile(workDir, result.track.relativePath)!!
        assertArrayEquals(fullPayload, saved.openInputStream().use { it.readBytes() })
    }

    @Test
    fun `recovers from HTTP 416 range error and HTTP 404 stale url refresh`() = runBlocking {
        val payload = "fresh-audio-bytes".toByteArray()
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val task = sampleTask("https://cdn.example/stale/01.mp3", "mp3")
        val (_, workDir) = provider.getWorkDir(task.work, createIfMissing = true)!!
        val folderDir = provider.resolveFolder(workDir, task.folderPath, createIfMissing = true)!!
        // Pre-seed oversized temp file to trigger HTTP 416 first.
        provider.findOrCreateFile(folderDir, "01.mp3.tmp").openOutputStream().use {
            it.write(ByteArray(9999))
        }

        val staleCalls = AtomicInteger(0)
        val client = mockClient { request ->
            when {
                request.url.encodedPath == "/stale/01.mp3" && request.header("Range") != null -> {
                    staleCalls.incrementAndGet()
                    statusResponse(request, 416)
                }
                request.url.encodedPath == "/stale/01.mp3" -> {
                    staleCalls.incrementAndGet()
                    statusResponse(request, 404)
                }
                request.url.encodedPath == "/fresh/01.mp3" -> okResponse(request, payload)
                else -> statusResponse(request, 500)
            }
        }

        val downloader = AudioTrackDownloader(
            baseClient = client,
            provider = provider,
            authTokenProvider = { "" },
            subtitleFetcher = { _, _ -> "" },
            urlRefresher = { _, downloadKey, quality ->
                AudioDownloadCandidate(
                    playItem = AudioPlayItem(
                        workId = task.work.id,
                        workTitle = task.work.title,
                        trackTitle = "01.mp3",
                        mediaStreamUrl = "https://cdn.example/fresh/01.mp3",
                        folderPath = task.folderPath,
                    ),
                    downloadKey = downloadKey,
                    trackKey = task.trackKey,
                    downloadUrl = "https://cdn.example/fresh/01.mp3",
                    isVideo = false,
                    formatExtension = "mp3",
                    qualityMode = quality,
                    sizeBytes = payload.size.toLong(),
                )
            },
            retryBaseDelayMs = 1L,
        )

        val result = downloader.downloadTrack(task, null, hasLocalCover = true, onProgress = {})

        assertEquals(2, staleCalls.get())
        assertEquals("https://cdn.example/fresh/01.mp3", result.track.sourceStreamUrl)
        val saved = provider.resolveRelativeFile(workDir, result.track.relativePath)!!
        assertArrayEquals(payload, saved.openInputStream().use { it.readBytes() })
    }

    @Test
    fun `throttles speed updates by time instead of spamming on every chunk`() = runBlocking {
        // 1 MiB read in 8 KiB Okio chunks (= 128 reads); at 2ms per read (= 256ms total, < 400ms),
        // the old 256 KiB byte trigger spammed 4+ spikes whereas time-only throttling emits only
        // the initial and completion callbacks.
        val payload = ByteArray(1024 * 1024) { 5 }
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        var fakeClock = 1_000L
        val downloader = AudioTrackDownloader(
            baseClient = mockClient { request -> okResponse(request, payload) },
            provider = provider,
            authTokenProvider = { "" },
            subtitleFetcher = { _, _ -> "" },
            urlRefresher = { _, _, _ -> null },
            clockMs = {
                fakeClock += 2L
                fakeClock
            },
            retryBaseDelayMs = 1L,
        )
        val callbacks = mutableListOf<AudioTrackDownloadProgress>()
        downloader.downloadTrack(
            task = sampleTask("https://cdn.example/media/fast.flac", "flac"),
            existingWorkDirName = null,
            hasLocalCover = true,
            onProgress = { callbacks += it },
        )

        assertEquals(2, callbacks.size)
        assertEquals(0L, callbacks.first().downloadedBytes)
        assertEquals(payload.size.toLong(), callbacks.last().downloadedBytes)
    }

    private fun sampleTask(
        url: String,
        ext: String,
        subtitleUrl: String? = null,
    ): AudioDownloadTask = AudioDownloadTask(
        id = "123\u0000disc 1\u000001\u0000audio",
        work = Work(id = 123L, title = "Sample", mainCoverUrl = "https://cdn.example/cover.jpg"),
        downloadKey = "123\u0000disc 1\u000001\u0000audio",
        trackKey = "123\u0000disc 1\u000001",
        folderPath = "Disc 1",
        trackTitle = "01.$ext",
        downloadUrl = url,
        streamUrl = url,
        subtitleUrl = subtitleUrl,
        formatExtension = ext,
        qualityMode = AudioQualityMode.QUALITY_FIRST,
    )

    private fun mockClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }

    private fun okResponse(
        request: okhttp3.Request,
        bytes: ByteArray,
        mediaType: String = "application/octet-stream",
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Length", bytes.size.toString())
        .body(bytes.toResponseBody(mediaType.toMediaType()))
        .build()

    private fun statusResponse(request: okhttp3.Request, code: Int): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("HTTP $code")
        .body(ByteArray(0).toResponseBody(null))
        .build()
}
