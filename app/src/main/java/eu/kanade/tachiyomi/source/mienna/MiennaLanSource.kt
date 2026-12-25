package eu.kanade.tachiyomi.source.mienna

import android.app.Application
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.data.mienna.MiennaChapterDto
import eu.kanade.tachiyomi.data.mienna.MiennaChapterPagesDto
import eu.kanade.tachiyomi.data.mienna.MiennaIdentityCache
import eu.kanade.tachiyomi.data.mienna.MiennaLanError
import eu.kanade.tachiyomi.data.mienna.MiennaLanNetwork
import eu.kanade.tachiyomi.data.mienna.MiennaPairUriParser
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.data.mienna.MiennaRemoteCatalogCache
import eu.kanade.tachiyomi.data.mienna.MiennaWorkDetailDto
import eu.kanade.tachiyomi.data.mienna.MiennaWorksListDto
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Mihon Vienna 内置的 Mienna PC 局域网直连图源（免装外部 Extension APK）。
 * 复用 Mienna PC 开启局域网访问后的 `/api/v1/` REST API 与 Bearer Token 鉴权。
 */
@Suppress("OVERRIDE_DEPRECATION")
class MiennaLanSource(
    private val preferences: MiennaPreferences = Injekt.get(),
) : HttpSource(), UnmeteredSource, ConfigurableSource {

    override val id: Long = ID
    override val name: String by lazy {
        runCatching { Injekt.get<Application>().stringResource(MR.strings.mienna_source_name) }
            .getOrDefault("PC端藏库")
    }
    override val lang: String = "other"
    override val supportsLatest: Boolean = false

    private val json = Json { ignoreUnknownKeys = true }

    override val baseUrl: String
        get() = preferences.normalizedBaseUrl().ifEmpty { DEFAULT_PLACEHOLDER_URL }

    private val bearerToken: String
        get() = preferences.bearerToken.get().trim()

    private val mobileMaxWidth: Int
        get() = preferences.mobileMaxWidth.get()

    override fun headersBuilder(): Headers.Builder {
        val builder = super.headersBuilder()
        if (bearerToken.isNotEmpty()) {
            builder.add("Authorization", "Bearer $bearerToken")
        }
        return builder
    }

    private val baseLanClient: OkHttpClient by lazy {
        network.client.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .proxySelector(MiennaLanNetwork.createLanBypassProxySelector())
            .build()
    }

    private val wifiDirectHolder: MiennaLanNetwork.LanDirectClientHolder? by lazy {
        runCatching { Injekt.get<Application>() }.getOrNull()?.let { app ->
            MiennaLanNetwork.LanDirectClientHolder(app, baseLanClient)
        }
    }

    override val client: OkHttpClient by lazy {
        baseLanClient.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                val token = bearerToken
                val next = if (token.isNotEmpty() && req.header("Authorization") == null) {
                    req.newBuilder().header("Authorization", "Bearer $token").build()
                } else {
                    req
                }
                val resp = MiennaLanError.executeWithLanFallback(
                    req = next,
                    defaultClient = baseLanClient,
                    wifiClientProvider = wifiDirectHolder?.let { holder -> { holder.getWifiDirectClient() } },
                    isCallCanceled = { chain.call().isCanceled() },
                )
                if (resp.code == 401 || resp.code == 403) {
                    val body = runCatching { resp.body.string() }.getOrNull()
                    resp.close()
                    throw MiennaLanError.httpError(resp.code, body)
                }
                resp
            }
            .build()
    }

    private fun requireBaseUrl(): String {
        val configured = preferences.normalizedBaseUrl()
        if (configured.isEmpty() || bearerToken.isEmpty()) {
            throw IOException("请先在「设置 → Mienna PC 局域网联动」完成扫码或链接配对")
        }
        return configured
    }

    // ============================================================
    // 书架浏览 / 最新 / 搜索与筛选
    // ============================================================

    override fun popularMangaRequest(page: Int): Request {
        val base = requireBaseUrl()
        val offset = (page - 1) * PAGE_SIZE
        val url = "$base/api/v1/works".toHttpUrl().newBuilder()
            .addQueryParameter("sort", "recent_read_desc")
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", offset.toString())
            .build()
        return GET(url.toString(), headers)
    }

    override fun popularMangaParse(response: Response): MangasPage = parseWorksPage(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val base = requireBaseUrl()
        val offset = (page - 1) * PAGE_SIZE
        val url = "$base/api/v1/works".toHttpUrl().newBuilder()
            .addQueryParameter("sort", "updated_desc")
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", offset.toString())
            .build()
        return GET(url.toString(), headers)
    }

    override fun latestUpdatesParse(response: Response): MangasPage = parseWorksPage(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val base = requireBaseUrl()
        val offset = (page - 1) * PAGE_SIZE
        val builder = "$base/api/v1/works".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("offset", offset.toString())

        val trimmedQuery = query.trim()
        if (trimmedQuery.isNotEmpty()) {
            builder.addQueryParameter("q", trimmedQuery)
        }
        builder.addQueryParameter("sort", "updated")
        builder.addQueryParameter("sort_dir", "desc")

        return GET(builder.build().toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage = parseWorksPage(response)

    /** 电脑书库已全面升级为藏库同款顶部单行控制栏，不再弹出外网源式底部筛选框。 */
    override fun getFilterList(): FilterList = FilterList()

    fun buildWorkCoverUrl(workId: Long, coverVersion: Long): String {
        val base = preferences.normalizedBaseUrl().ifEmpty { DEFAULT_PLACEHOLDER_URL }
        return appendToken("$base/api/v1/covers/$workId?v=$coverVersion")
    }

    private fun parseWorksPage(response: Response): MangasPage {
        val base = requireBaseUrl()
        val payload = json.decodeFromString<MiennaWorksListDto>(response.body.string())
        MiennaRemoteCatalogCache.recordWorks(payload.items)
        val mangas = payload.items.map { work ->
            SManga.create().apply {
                url = "/api/v1/works/${work.id}"
                title = work.displayTitle
                author = work.circle ?: work.artist
                artist = work.artist
                thumbnail_url = appendToken("$base/api/v1/covers/${work.id}?v=${work.coverVersion}")
            }
        }
        val hasNext = payload.items.size >= PAGE_SIZE
        return MangasPage(mangas, hasNext)
    }

    // ============================================================
    // 作品详情与篇目列表
    // ============================================================

    override fun mangaDetailsRequest(manga: SManga): Request {
        val base = requireBaseUrl()
        return GET("$base${manga.url}", headers)
    }

    override fun mangaDetailsParse(response: Response): SManga {
        val base = requireBaseUrl()
        val detail = json.decodeFromString<MiennaWorkDetailDto>(response.body.string())
        MiennaRemoteCatalogCache.recordWorkDetail(detail)
        val w = detail.work
        val cleanTags = detail.tags
            .map { it.displayName() }
            .filter { it.isNotEmpty() }
            .distinct()
        return SManga.create().apply {
            url = "/api/v1/works/${w.id}"
            title = w.displayTitle
            author = w.circle ?: w.artist
            artist = w.artist
            genre = cleanTags.joinToString(", ").takeIf { it.isNotEmpty() }
            description = if (!w.translatedTitle.isNullOrBlank() && w.translatedTitle != w.originalTitle) {
                w.originalTitle
            } else {
                null
            }
            status = SManga.UNKNOWN
            thumbnail_url = appendToken("$base/api/v1/covers/${w.id}?v=${w.coverVersion}")
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val base = requireBaseUrl()
        return GET("$base${manga.url}/chapters", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val chapters = json.decodeFromString<List<MiennaChapterDto>>(response.body.string())
        return chapters.mapIndexed { idx, ch ->
            MiennaIdentityCache.recordChapter(ch.id, ch.syncUid, ch.relPath)
            SChapter.create().apply {
                url = "/api/v1/chapters/${ch.id}"
                name = ch.displayTitle
                chapter_number = (idx + 1).toFloat()
                date_upload = ch.fileMtime.takeIf { it > 0L }?.let { if (it < 10_000_000_000L) it * 1000L else it }
                    ?: ch.updatedAt
            }
        }.reversed()
    }

    // ============================================================
    // 页面列表与移动端自适应缩放图流
    // ============================================================

    override fun pageListRequest(chapter: SChapter): Request {
        val base = requireBaseUrl()
        return GET("$base${chapter.url}/pages", headers)
    }

    override fun pageListParse(response: Response): List<Page> {
        val base = requireBaseUrl()
        val data = json.decodeFromString<MiennaChapterPagesDto>(response.body.string())
        val chapterId = data.chapter.id
        MiennaIdentityCache.recordChapter(chapterId, data.chapter.syncUid, data.chapter.relPath)
        val width = mobileMaxWidth
        val version = data.chapter.fileMtime
        return data.pages.map { page ->
            // 仅把稳定的画质与 file_mtime 版本号写入 URL 作为 ChapterCache 缓存键，
            // 鉴权统一由 MiennaLanSource.client 拦截器自动注入 Authorization: Bearer 头，
            // 彻底消除删页后永久命中陈旧缓存以及 Token 轮换导致缓存失效/401 的问题。
            val rawUrl = if (width > 0) {
                "$base/api/v1/chapters/$chapterId/pages/${page.index}?max_width=$width&format=webp&v=$version"
            } else {
                "$base/api/v1/chapters/$chapterId/pages/${page.index}?v=$version"
            }
            Page(page.index, "", rawUrl)
        }
    }

    override fun imageUrlParse(response: Response): String = ""

    // ============================================================
    // 兼容图源配置页（修改直接写入 MiennaPreferences，与设置页同源）
    // ============================================================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        EditTextPreference(screen.context).apply {
            key = "mienna_source_pair_uri"
            title = "粘贴配对链接 (mienna://pair)"
            summary = "粘贴电脑端生成的配对链接，将自动写入服务器地址与 Token"
            setOnPreferenceChangeListener { _, newValue ->
                val parsed = MiennaPairUriParser.parse(newValue as? String ?: "")
                if (parsed != null) {
                    preferences.applyPairConfig(parsed)
                }
                false
            }
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = "mienna_source_base_url"
            title = "Mienna PC 局域网地址"
            summary = preferences.normalizedBaseUrl().ifEmpty { "未配置" }
            text = preferences.baseUrl.get()
            setOnPreferenceChangeListener { _, newValue ->
                val normalized = MiennaPairUriParser.normalizeBaseUrl(newValue as? String ?: "")
                preferences.baseUrl.set(normalized)
                summary = normalized.ifEmpty { "未配置" }
                false
            }
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = "mienna_source_token"
            title = "Bearer Token"
            summary = if (bearerToken.isEmpty()) "未配置" else "已配置 (${bearerToken.take(6)}…)"
            text = bearerToken
            setOnPreferenceChangeListener { _, newValue ->
                val token = (newValue as? String ?: "").trim()
                preferences.bearerToken.set(token)
                summary = if (token.isEmpty()) "未配置" else "已配置 (${token.take(6)}…)"
                false
            }
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = "mienna_source_max_width"
            title = "移动端图流画质"
            entries = arrayOf("原图直出", "1600px (WebP)", "1280px (WebP 推荐)", "960px (省流量 WebP)")
            entryValues = arrayOf("0", "1600", "1280", "960")
            value = mobileMaxWidth.toString()
            summary = "%s"
            setOnPreferenceChangeListener { _, newValue ->
                val parsed = (newValue as? String)?.toIntOrNull() ?: MiennaPreferences.DEFAULT_MOBILE_MAX_WIDTH
                preferences.mobileMaxWidth.set(parsed)
                true
            }
        }.also(screen::addPreference)
    }

    private fun appendToken(url: String): String {
        val token = bearerToken
        if (token.isEmpty()) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}token=$token"
    }

    companion object {
        /** 稳定且与 LocalSource (0L) 及外部扩展 ID 隔离的内置图源 ID。 */
        const val ID: Long = 0x4D49454E4E4101L
        const val PAGE_SIZE = 60
        private const val DEFAULT_PLACEHOLDER_URL = "http://127.0.0.1:14280"
    }
}

fun tachiyomi.domain.source.model.Source.isMienna(): Boolean = id == MiennaLanSource.ID

fun eu.kanade.tachiyomi.source.Source.isMienna(): Boolean = id == MiennaLanSource.ID

fun Manga.isMienna(): Boolean = source == MiennaLanSource.ID

fun Manga.isLocalLike(): Boolean = source == LocalSource.ID || source == MiennaLanSource.ID
