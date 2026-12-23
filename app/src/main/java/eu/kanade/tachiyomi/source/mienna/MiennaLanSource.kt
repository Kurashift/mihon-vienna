package eu.kanade.tachiyomi.source.mienna

import android.app.Application
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.data.mienna.MiennaIdentityCache
import eu.kanade.tachiyomi.data.mienna.MiennaLanNetwork
import eu.kanade.tachiyomi.data.mienna.MiennaPairUriParser
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.common.util.system.logcat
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
    override val name: String = "Mienna PC"
    override val lang: String = "all"
    override val supportsLatest: Boolean = true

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
            .connectTimeout(10, TimeUnit.SECONDS)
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
                if (MiennaLanNetwork.isDirectLanHost(next.url.host)) {
                    val wifiClient = wifiDirectHolder?.getWifiDirectClient()
                    if (wifiClient != null && !chain.call().isCanceled()) {
                        try {
                            return@addInterceptor wifiClient.newCall(next).execute()
                        } catch (err: IOException) {
                            if (chain.call().isCanceled()) throw err
                            logcat(LogPriority.DEBUG, err) {
                                "MiennaLanSource Wi-Fi 直连 ${next.url.host} 失败，回退默认路由"
                            }
                        }
                    }
                }
                chain.proceed(next)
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

        var sortValue = "updated_desc"
        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> sortValue = filter.toApiValue()
                is StatusFilter -> {
                    val status = filter.toApiValue()
                    if (status != "all") builder.addQueryParameter("status", status)
                }
                is FavoriteFilter -> {
                    if (filter.state) builder.addQueryParameter("favorite_only", "true")
                }
                else -> Unit
            }
        }
        builder.addQueryParameter("sort", sortValue)

        return GET(builder.build().toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage = parseWorksPage(response)

    override fun getFilterList(): FilterList = FilterList(
        SortFilter(),
        StatusFilter(),
        FavoriteFilter(),
    )

    private fun parseWorksPage(response: Response): MangasPage {
        val base = requireBaseUrl()
        val payload = json.decodeFromString<WorksListDto>(response.body.string())
        val mangas = payload.items.map { work ->
            MiennaIdentityCache.recordWork(work.id, work.syncUid, work.relPath)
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
        val detail = json.decodeFromString<WorkDetailDto>(response.body.string())
        val w = detail.work
        MiennaIdentityCache.recordWork(w.id, w.syncUid, w.relPath)
        return SManga.create().apply {
            url = "/api/v1/works/${w.id}"
            title = w.displayTitle
            author = w.circle ?: w.artist
            artist = w.artist
            genre = detail.tags.joinToString(", ") { "${it.namespace}:${it.name}" }
            description = buildString {
                if (!w.translatedTitle.isNullOrBlank() && w.translatedTitle != w.originalTitle) {
                    appendLine("原名：${w.originalTitle}")
                }
                appendLine("路径：${w.relPath}")
                append("篇数：${w.chapterCount} · 已读 ${w.readChapterCount}")
            }
            status = SManga.COMPLETED
            thumbnail_url = appendToken("$base/api/v1/covers/${w.id}?v=${w.coverVersion}")
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val base = requireBaseUrl()
        return GET("$base${manga.url}/chapters", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val chapters = json.decodeFromString<List<ChapterDto>>(response.body.string())
        return chapters.mapIndexed { idx, ch ->
            MiennaIdentityCache.recordChapter(ch.id, ch.syncUid, ch.relPath)
            SChapter.create().apply {
                url = "/api/v1/chapters/${ch.id}"
                name = ch.displayTitle
                chapter_number = (idx + 1).toFloat()
                date_upload = ch.updatedAt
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
        val data = json.decodeFromString<ChapterPagesDto>(response.body.string())
        val chapterId = data.chapter.id
        MiennaIdentityCache.recordChapter(chapterId, data.chapter.syncUid, data.chapter.relPath)
        val width = mobileMaxWidth
        return data.pages.map { page ->
            val rawUrl = if (width > 0) {
                "$base/api/v1/chapters/$chapterId/pages/${page.index}?max_width=$width&format=webp"
            } else {
                "$base/api/v1/chapters/$chapterId/pages/${page.index}"
            }
            Page(page.index, "", appendToken(rawUrl))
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

    private class SortFilter : Filter.Select<String>(
        "排序",
        arrayOf("最近更新", "最近阅读", "标题", "篇目数", "评分"),
    ) {
        fun toApiValue(): String = when (state) {
            1 -> "recent_read_desc"
            2 -> "title_asc"
            3 -> "chapters_desc"
            4 -> "rating_desc"
            else -> "updated_desc"
        }
    }

    private class StatusFilter : Filter.Select<String>(
        "阅读状态",
        arrayOf("全部", "未读", "在读", "已读"),
    ) {
        fun toApiValue(): String = when (state) {
            1 -> "remaining"
            2 -> "in_progress"
            3 -> "finished"
            else -> "all"
        }
    }

    private class FavoriteFilter : Filter.CheckBox("仅显示电脑收藏", false)

    companion object {
        /** 稳定且与 LocalSource (0L) 及外部扩展 ID 隔离的内置图源 ID。 */
        const val ID: Long = 0x4D49454E4E4101L
        private const val PAGE_SIZE = 60
        private const val DEFAULT_PLACEHOLDER_URL = "http://127.0.0.1:14280"
    }
}

fun tachiyomi.domain.source.model.Source.isMienna(): Boolean = id == MiennaLanSource.ID

fun eu.kanade.tachiyomi.source.Source.isMienna(): Boolean = id == MiennaLanSource.ID

@Serializable
private data class WorksListDto(
    val items: List<WorkDto>,
    val total: Long,
)

@Serializable
private data class WorkDto(
    val id: Long,
    @SerialName("sync_uid") val syncUid: String = "",
    @SerialName("rel_path") val relPath: String = "",
    @SerialName("original_title") val originalTitle: String = "",
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("display_title") val displayTitle: String,
    val artist: String? = null,
    val circle: String? = null,
    @SerialName("chapter_count") val chapterCount: Long = 0,
    @SerialName("read_chapter_count") val readChapterCount: Long = 0,
    @SerialName("cover_version") val coverVersion: Long = 0,
)

@Serializable
private data class TagDto(
    val namespace: String,
    val name: String,
)

@Serializable
private data class WorkDetailDto(
    val work: WorkDto,
    val tags: List<TagDto> = emptyList(),
)

@Serializable
private data class ChapterDto(
    val id: Long,
    @SerialName("sync_uid") val syncUid: String = "",
    @SerialName("rel_path") val relPath: String = "",
    @SerialName("display_title") val displayTitle: String,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

@Serializable
private data class PageDto(
    val index: Int,
)

@Serializable
private data class ChapterPagesDto(
    val chapter: ChapterDto,
    val pages: List<PageDto>,
)
