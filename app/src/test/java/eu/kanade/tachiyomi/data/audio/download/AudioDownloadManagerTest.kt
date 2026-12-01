package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.KikoeruApi
import eu.kanade.tachiyomi.data.audio.TrackNode
import eu.kanade.tachiyomi.data.audio.Work
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class AudioDownloadManagerTest {

    @TempDir
    lateinit var tempDir: File

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `quality upgrade replaces old file atomically and keeps old file intact on failure`() = runBlocking {
        val downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        val indexFile = File(tempDir, "state/index.json")
        val queueFile = File(tempDir, "state/queue.json")
        val provider = AudioDownloadProvider(
            downloadsDirProvider = { jvmUniFile(downloadsDir) },
            disallowNonAsciiProvider = { false },
            json = json,
        )
        val index = AudioDownloadIndex(indexFile, provider, json)
        val queueStore = AudioDownloadQueueStore(queueFile, json)

        val failFlac = AtomicBoolean(true)
        val playingOldFile = AtomicBoolean(false)

        val basePrefs = BasePreferences(mockk(relaxed = true), InMemoryPreferenceStore())
        basePrefs.audioDownloadQuality.set(AudioQualityMode.FLUENT_FIRST.preferenceValue)
        basePrefs.audioDownloadConcurrency.set(2)

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    when (req.url.encodedPath) {
                        "/01.mp3" -> okResponse(req, "mp3-bytes".toByteArray())
                        "/01.flac" -> if (failFlac.get()) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(503)
                                .message("Unavailable")
                                .body(ByteArray(0).toResponseBody(null))
                                .build()
                        } else {
                            okResponse(req, "flac-lossless-bytes".toByteArray())
                        }
                        else -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body(ByteArray(0).toResponseBody(null))
                            .build()
                    }
                },
            )
            .build()

        val downloader = AudioTrackDownloader(
            baseClient = client,
            provider = provider,
            authTokenProvider = { "" },
            subtitleFetcher = { _, _ -> "" },
            urlRefresher = { _, _, _ -> null },
            retryBaseDelayMs = 1L,
        )

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = AudioDownloadManager(
                api = mockk<KikoeruApi>(relaxed = true),
                basePreferences = basePrefs,
                provider = provider,
                index = index,
                queueStore = queueStore,
                downloader = downloader,
                serviceLauncher = {},
                isTrackPlaying = { _, rel -> playingOldFile.get() && rel.endsWith(".mp3") },
                scope = managerScope,
            )

            val work = Work(id = 777L, title = "Upgrade Work")
            val nodes = listOf(
                TrackNode(
                    type = "folder",
                    title = "mp3",
                    children = listOf(
                        TrackNode(
                            type = "audio",
                            title = "01.mp3",
                            mediaStreamUrl = "https://cdn.example/01.mp3",
                            mediaDownloadUrl = "https://cdn.example/01.mp3",
                        ),
                    ),
                ),
                TrackNode(
                    type = "folder",
                    title = "flac",
                    children = listOf(
                        TrackNode(
                            type = "audio",
                            title = "01.flac",
                            mediaStreamUrl = "https://cdn.example/01.flac",
                            mediaDownloadUrl = "https://cdn.example/01.flac",
                        ),
                    ),
                ),
            )

            // 1. Download initial MP3.
            assertEquals(1, manager.enqueueWork(work, nodes))
            awaitIdle(manager, "step1-mp3")
            val mp3Entry = index.getWork(work.id)!!.tracks.values.single()
            assertEquals("mp3", mp3Entry.formatExtension)
            val workDir = provider.findWorkDir(index.getWork(work.id)!!.dirName)!!
            assertNotNull(provider.resolveRelativeFile(workDir, "01.mp3"))

            // 2. Switch to high quality and fail the upgrade — old MP3 must stay untouched.
            manager.setPreferredDownloadQuality(AudioQualityMode.QUALITY_FIRST)
            assertEquals(1, manager.enqueueWork(work, nodes, replaceExisting = true))
            awaitIdle(manager, "step2-fail-flac")
            assertEquals(AudioDownloadStatus.FAILED, manager.queueState.value.single().status)
            assertEquals("mp3", index.getWork(work.id)!!.tracks.values.single().formatExtension)
            assertNotNull(provider.resolveRelativeFile(workDir, "01.mp3"))

            // 3. Retry upgrade while old MP3 is playing — FLAC replaces index, old MP3 waits for deferred delete.
            failFlac.set(false)
            playingOldFile.set(true)
            manager.dispatchSuspend(AudioDownloadQueueCommand.RetryAllFailed)
            awaitIdle(manager, "step3-retry-flac")
            assertTrue(manager.queueState.value.isEmpty())
            val flacEntry = index.getWork(work.id)!!.tracks.values.single()
            assertEquals("flac", flacEntry.formatExtension)
            assertNotNull(provider.resolveRelativeFile(workDir, "01.flac"))
            assertNotNull(provider.resolveRelativeFile(workDir, "01.mp3"))

            // 4. Once playback moves on, flushing deferred deletes removes the old MP3.
            playingOldFile.set(false)
            index.flushDeferredDeletes()
            assertNull(provider.resolveRelativeFile(workDir, "01.mp3"))
            assertNotNull(provider.resolveRelativeFile(workDir, "01.flac"))
        } finally {
            managerScope.cancel()
        }
    }

    private suspend fun awaitIdle(manager: AudioDownloadManager, label: String) {
        repeat(200) {
            if (!manager.isRunning.value && manager.queueState.value.none { it.isActive }) return
            delay(15)
        }
        error(
            "Timed out [$label] isRunning=${manager.isRunning.value} " +
                "pauseReason=${manager.pauseReason.value} queue=${manager.queueState.value}",
        )
    }

    private fun okResponse(request: okhttp3.Request, bytes: ByteArray): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("Content-Length", bytes.size.toString())
        .body(bytes.toResponseBody("application/octet-stream".toMediaType()))
        .build()
}
