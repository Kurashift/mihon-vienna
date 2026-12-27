package eu.kanade.tachiyomi.di

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.core.content.getSystemService
import androidx.media3.common.util.UnstableApi
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.cash.sqldelight.db.SqlDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConcurrencyModel.MultipleReadersSingleWriter
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConnectionFactory
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.FileProvider
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.audio.AudioAccountSync
import eu.kanade.tachiyomi.data.audio.AudioCacheInterceptor
import eu.kanade.tachiyomi.data.audio.AudioCategoryCache
import eu.kanade.tachiyomi.data.audio.AudioFavoriteStore
import eu.kanade.tachiyomi.data.audio.AudioHistoryStore
import eu.kanade.tachiyomi.data.audio.AudioPageCache
import eu.kanade.tachiyomi.data.audio.AudioPlaylistStore
import eu.kanade.tachiyomi.data.audio.AudioTrackCache
import eu.kanade.tachiyomi.data.audio.KikoeruApi
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.buildAudioDownloadCandidates
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadIndex
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadManager
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadProvider
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadQueueStore
import eu.kanade.tachiyomi.data.audio.download.AudioDownloadService
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineMediaResolver
import eu.kanade.tachiyomi.data.audio.download.AudioTempCacheManager
import eu.kanade.tachiyomi.data.audio.download.AudioTrackDownloader
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.DatabaseSnapshot
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.local.LocalChapterTransferService
import eu.kanade.tachiyomi.data.local.LocalEntryDeletionService
import eu.kanade.tachiyomi.data.local.LocalLibraryChapterRefreshService
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.LocalRandomScope
import eu.kanade.tachiyomi.data.mienna.MiennaLanApiClient
import eu.kanade.tachiyomi.data.mienna.MiennaLanNetwork
import eu.kanade.tachiyomi.data.mienna.MiennaLanServer
import eu.kanade.tachiyomi.data.mienna.MiennaRemoteStateReconciler
import eu.kanade.tachiyomi.data.mienna.MiennaSyncClient
import eu.kanade.tachiyomi.data.mienna.MiennaSyncService
import eu.kanade.tachiyomi.data.mienna.MiennaToLocalDownloadService
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.search.SearchHistoryStore
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.undo.UndoPillService
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.ui.audio.AudioPlayerController
import eu.kanade.tachiyomi.ui.reader.ReaderPageDeletionService
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import nl.adaptivity.xmlutil.XmlDeclMode
import nl.adaptivity.xmlutil.core.XmlVersion
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Cache
import okhttp3.OkHttpClient
import tachiyomi.core.common.storage.AndroidStorageFolderProvider
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get
import java.io.File
import java.lang.ref.WeakReference
import kotlin.time.Duration.Companion.seconds

private val lock = Any()

/** Sized for the full tag/VA/circle dictionaries plus a few pages of work results. */
private const val AUDIO_CACHE_BYTES = 20L * 1024 * 1024

class AppModule(
    val app: Application,
    private val onDatabaseMigrationRequired: () -> Unit = {},
) : InjektModule {

    private var sqlDriverRef: WeakReference<SqlDriver>? = null

    override fun InjektRegistrar.registerInjectables() {
        addSingleton(app)
        addSingleton<Context>(app)

        addSingletonFactory<SqlDriver> {
            synchronized(lock) {
                sqlDriverRef?.get()?.let { return@synchronized it }

                // 迁移写坏了没有第二条路可以回来：动手之前先把数据库整份留一份。
                DatabaseSnapshot.beforeMigration(
                    app,
                    BuildConfig.VERSION_CODE,
                    onDatabaseMigrationRequired,
                )

                // 全机型启用 WAL，避免后台扫描或同步写库阻塞前台列表读取；低内存设备降为 1 读连接以控内存。
                val isLowRam = app.getSystemService<ActivityManager>()?.isLowRamDevice == true
                AndroidxSqliteDriver(
                    connectionFactory = object : AndroidxSqliteConnectionFactory {
                        override val driver: SQLiteDriver = BundledSQLiteDriver()

                        override fun createConnection(name: String): SQLiteConnection {
                            return driver.open(name).apply {
                                execSQL("PRAGMA busy_timeout = 3000")
                            }
                        }
                    },
                    databaseType = AndroidxSqliteDatabaseType.FileProvider(app, "tachiyomi.db"),
                    schema = Database.Schema,
                    configuration = AndroidxSqliteConfiguration(
                        isForeignKeyConstraintsEnabled = true,
                        concurrencyModel = MultipleReadersSingleWriter(isWal = true, walCount = if (isLowRam) 1 else 4),
                    ),
                )
                    .also { sqlDriverRef = WeakReference(it) }
            }
        }
        addSingletonFactory {
            Database(
                driver = get(),
                historyAdapter = History.Adapter(
                    last_readAdapter = DateColumnAdapter,
                ),
                mangasAdapter = Mangas.Adapter(
                    genreAdapter = StringListColumnAdapter,
                    update_strategyAdapter = UpdateStrategyColumnAdapter,
                    memoAdapter = MemoColumnAdapter,
                ),
                chaptersAdapter = Chapters.Adapter(
                    memoAdapter = MemoColumnAdapter,
                ),
            )
        }

        addSingletonFactory {
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        }
        addSingletonFactory<XML> {
            XML.v1 {
                policy {
                    ignoreUnknownChildren()
                    autoPolymorphic = true
                }
                xmlDeclMode = XmlDeclMode.Charset
                xmlVersion = XmlVersion.XML10
                setIndent(2)
            }
        }
        addSingletonFactory<ProtoBuf> {
            ProtoBuf
        }

        addSingletonFactory { ChapterCache(app, get()) }
        addSingletonFactory { CoverCache(app) }

        addSingletonFactory { NetworkHelper(app, get()) }
        addSingletonFactory { JavaScriptEngine(app) }

        // Dedicated lightweight client for the audio backend: it skips the Cloudflare WebView
        // challenge (meaningless for a JSON API — a 403/503 would otherwise block up to 30s then
        // fail) and uses tighter timeouts so the UI fails fast instead of spinning.
        addSingletonFactory {
            val networkHelper = get<NetworkHelper>()
            OkHttpClient.Builder()
                .cookieJar(networkHelper.cookieJar)
                .connectTimeout(15.seconds)
                .readTimeout(30.seconds)
                .callTimeout(60.seconds)
                // Separate from the main network cache so it can be sized for multi-megabyte
                // dictionary payloads without competing with image requests for the same 5 MiB.
                .cache(Cache(File(app.cacheDir, "audio_network_cache"), AUDIO_CACHE_BYTES))
                .addNetworkInterceptor(AudioCacheInterceptor)
                .addInterceptor(UncaughtExceptionInterceptor())
                .addInterceptor(UserAgentInterceptor(networkHelper::defaultUserAgentProvider))
                .build()
        }
        addSingletonFactory { AudioTrackCache() }
        addSingletonFactory { KikoeruApi(get(), get(), get(), get()) }
        addSingletonFactory { AudioCategoryCache(get(), get()) }
        addSingletonFactory { AudioPageCache() }
        addSingletonFactory { AudioFavoriteStore(get(), get()) }
        addSingletonFactory { AudioAccountSync(get(), get(), get()) }
        addSingletonFactory { AudioHistoryStore(get(), get()) }
        addSingletonFactory { AudioPlaylistStore(get(), get()) }
        addSingletonFactory { AudioPlayerController(get(), get(), get(), get(), get(), get()) }
        addSingletonFactory { AudioOfflineMediaResolver(get()) }
        registerAudioTempCache()
        addSingletonFactory {
            val storageManager = get<StorageManager>()
            val libraryPreferences = get<LibraryPreferences>()
            AudioDownloadProvider(
                downloadsDirProvider = { storageManager.getDownloadsDirectory() },
                disallowNonAsciiProvider = { libraryPreferences.disallowNonAsciiFilenames.get() },
                json = get(),
            )
        }
        addSingletonFactory {
            AudioDownloadIndex(
                indexFile = File(app.filesDir, "audio/downloads_index.json"),
                provider = get(),
                json = get(),
            )
        }
        addSingletonFactory {
            AudioDownloadQueueStore(
                queueFile = File(app.filesDir, "audio/download_queue.json"),
                json = get(),
            )
        }
        addSingletonFactory {
            val api = get<KikoeruApi>()
            val basePreferences = get<BasePreferences>()
            val index = get<AudioDownloadIndex>()
            AudioTrackDownloader(
                baseClient = get(),
                provider = get(),
                authTokenProvider = { basePreferences.audioAuthToken.get() },
                subtitleFetcher = { url, fallback -> api.fetchSubtitle(url, fallback) },
                urlRefresher = { workId, downloadKey, quality ->
                    val work = index.getWork(workId)?.work ?: Work(id = workId)
                    api.fetchTracks(workId, refresh = true)
                        .buildAudioDownloadCandidates(work, quality)
                        .firstOrNull { it.downloadKey == downloadKey }
                },
            )
        }
        addSingletonFactory {
            AudioDownloadManager(
                api = get(),
                basePreferences = get(),
                provider = get(),
                index = get(),
                queueStore = get(),
                downloader = get(),
                serviceLauncher = { AudioDownloadService.start(app) },
                isTrackPlaying = { dirName, relativePath ->
                    get<AudioPlayerController>().isPlayingLocalFile(dirName, relativePath)
                },
            )
        }
        addSingletonFactory { SearchHistoryStore(get(), get()) }

        addSingletonFactory<SourceManager> { AndroidSourceManager(app, get(), get()) }
        addSingletonFactory { ExtensionManager(app) }

        addSingletonFactory { DownloadProvider(app) }
        addSingletonFactory { DownloadManager(app) }
        addSingletonFactory { DownloadCache(app) }

        addSingletonFactory { TrackerManager() }
        addSingletonFactory { DelayedTrackingStore(app) }

        addSingletonFactory { ImageSaver(app) }
        addSingletonFactory { ReaderPageDeletionService(app, get()) }
        addSingletonFactory { UndoPillService() }

        addSingletonFactory { AndroidStorageFolderProvider(app) }
        addSingletonFactory { LocalSourceFileSystem(get()) }
        addSingletonFactory { LocalChapterTransferService(app, get(), get(), get()) }
        addSingletonFactory { LocalEntryDeletionService() }
        addSingletonFactory {
            LocalLibraryChapterRefreshService(
                context = app,
                mangaRepository = get(),
                chapterRepository = get(),
                historyRepository = get(),
                networkToLocalManga = get(),
                updateMangaFromRemote = get(),
                deletionService = get(),
                coverManager = get(),
            )
        }
        addSingletonFactory { LocalCoverManager(app, get()) }
        addSingletonFactory { LocalFolderStore(get()) }
        addSingletonFactory {
            val mangaRepository = get<MangaRepository>()
            val chapterRepository = get<ChapterRepository>()
            LocalChapterCoverManager(app, get()) {
                val mangaIds = mangaRepository.getLocalMangaIds()
                mangaIds
                    .chunked(500)
                    .flatMap { chapterRepository.getChaptersByMangaIds(it) }
                    .associate { chapter -> chapter.url to chapter.id }
            }
        }
        addSingletonFactory { StorageManager(app, get()) }
        addSingletonFactory { LocalRandomScope(get(), get()) }
        addSingletonFactory {
            val lanClient = OkHttpClient.Builder()
                .connectTimeout(8.seconds)
                .readTimeout(20.seconds)
                .writeTimeout(20.seconds)
                .callTimeout(30.seconds)
                .proxySelector(MiennaLanNetwork.createLanBypassProxySelector())
                .build()
            val wifiDirectHolder = MiennaLanNetwork.LanDirectClientHolder(app, lanClient)
            MiennaSyncClient(
                client = lanClient,
                json = get(),
                wifiDirectClientProvider = { wifiDirectHolder.getWifiDirectClient() },
            )
        }
        addSingletonFactory {
            MiennaLanApiClient(
                preferences = get(),
                sourceManager = get(),
                json = get(),
            )
        }
        addSingletonFactory {
            MiennaRemoteStateReconciler(
                apiClient = get(),
                mangaRepository = get(),
                chapterRepository = get(),
                historyRepository = get(),
                sourceManager = get(),
            )
        }
        addSingletonFactory {
            MiennaToLocalDownloadService(
                context = app,
                apiClient = get(),
                fileSystem = get(),
                mangaRepository = get(),
                chapterRepository = get(),
                sourceManager = get(),
            )
        }
        addSingletonFactory {
            MiennaSyncService(
                preferences = get(),
                client = get(),
                mangaRepository = get(),
                chapterRepository = get(),
                historyRepository = get(),
                goodDoujinStore = get(),
                personalListStore = get(),
                localFolderStore = get(),
                categoryRepository = get(),
                localChapterCoverManager = get(),
                randomSelectionCooldown = get(),
                localCoverManager = get(),
                coverCache = get(),
                coverUpdateStore = get(),
                sourceManager = get(),
                remoteStateReconciler = get(),
            )
        }
        addSingletonFactory {
            MiennaLanServer(
                context = app,
                preferences = get(),
                sourceManager = get(),
                mangaRepository = get(),
                chapterRepository = get(),
                historyRepository = get(),
                categoryRepository = get(),
                goodDoujinStore = get(),
                personalListStore = get(),
                localCoverManager = get(),
                localChapterCoverManager = get(),
                localFileSystem = get(),
            )
        }
    }

    @OptIn(UnstableApi::class)
    private fun InjektRegistrar.registerAudioTempCache() {
        addSingletonFactory {
            AudioTempCacheManager(
                cacheDir = app.cacheDir,
                mediaCacheClearer = {
                    val mediaCache = get<AudioPlayerController>().mediaCache
                    mediaCache.keys.toList().forEach { key ->
                        mediaCache.removeResource(key)
                    }
                },
                networkCacheEvictor = {
                    get<OkHttpClient>().cache?.evictAll()
                },
            )
        }
    }
}
