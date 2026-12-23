package eu.kanade.tachiyomi.data.mienna

import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException
import java.io.OutputStream
import java.net.URLDecoder

class MiennaDownloadEndpointNotSupportedException(message: String) : IOException(message)

data class MiennaDownloadedArchiveMeta(
    val relPath: String?,
    val sourceType: String?,
    val totalBytes: Long,
)

/**
 * 电脑端 Mienna PC 局域网全功能 API 客户端。
 * 复用 [MiennaLanSource.client]（自动走物理 Wi-Fi 直连绕过 Clash TUN，并注入 Bearer Token）。
 */
class MiennaLanApiClient(
    private val preferences: MiennaPreferences,
    private val sourceManager: SourceManager,
    json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    },
) {
    private val json: Json = Json(json) {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun lanClient(): OkHttpClient {
        val miennaSource = sourceManager.get(MiennaLanSource.ID) as? MiennaLanSource
        return miennaSource?.client ?: throw IOException("Mienna PC 图源未就绪")
    }

    private fun requireBaseUrlAndToken(): Pair<String, String> {
        val base = preferences.normalizedBaseUrl()
        val token = preferences.bearerToken.get().trim()
        if (base.isEmpty() || token.isEmpty()) {
            throw IOException("请先在「设置 → 多端同步」完成电脑端配对")
        }
        return base to token
    }

    private fun newRequestBuilder(url: String, token: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")

    fun fetchWorks(
        query: MiennaWorksQueryParams,
        limit: Int = 60,
        offset: Int = 0,
    ): MiennaWorksListDto {
        val (base, token) = requireBaseUrlAndToken()
        val builder = "$base/api/v1/works".toHttpUrl().newBuilder()
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("sort", query.sort)
            .addQueryParameter("sort_dir", query.sortDir)
        if (query.query.isNotBlank()) {
            builder.addQueryParameter("q", query.query.trim())
        }
        if (query.status != "all") {
            builder.addQueryParameter("status", query.status)
        }
        if (query.markMode != "none") {
            builder.addQueryParameter("mark_mode", query.markMode)
        }
        if (query.personalListId != null) {
            builder.addQueryParameter("personal_list_id", query.personalListId.toString())
        }
        if (query.favoriteOnly) {
            builder.addQueryParameter("favorite_only", "true")
        }
        val req = newRequestBuilder(builder.build().toString(), token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("获取电脑书库列表失败: HTTP ${resp.code} ${raw.take(160)}")
            }
            val parsed = json.decodeFromString<MiennaWorksListDto>(raw)
            MiennaRemoteCatalogCache.recordWorks(parsed.items)
            return parsed
        }
    }

    fun fetchWorkDetail(workId: Long): MiennaWorkDetailDto {
        val (base, token) = requireBaseUrlAndToken()
        val req = newRequestBuilder("$base/api/v1/works/$workId", token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("获取电脑作品详情失败: HTTP ${resp.code} ${raw.take(160)}")
            }
            val parsed = json.decodeFromString<MiennaWorkDetailDto>(raw)
            MiennaRemoteCatalogCache.recordWorkDetail(parsed)
            return parsed
        }
    }

    fun fetchHistory(limit: Int = 150): List<MiennaChapterDto> {
        val (base, token) = requireBaseUrlAndToken()
        val req = newRequestBuilder("$base/api/v1/history?limit=$limit", token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("获取电脑阅读历史失败: HTTP ${resp.code} ${raw.take(160)}")
            }
            return json.decodeFromString<List<MiennaChapterDto>>(raw)
        }
    }

    fun fetchPersonalLists(): List<MiennaPersonalListSummaryDto> {
        val (base, token) = requireBaseUrlAndToken()
        val req = newRequestBuilder("$base/api/v1/personal-lists", token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("获取电脑个人清单失败: HTTP ${resp.code} ${raw.take(160)}")
            }
            return json.decodeFromString<List<MiennaPersonalListSummaryDto>>(raw)
        }
    }

    fun pickRandom(request: MiennaRandomPickRequestDto): MiennaRandomPickResponseDto {
        val (base, token) = requireBaseUrlAndToken()
        val body = json.encodeToString(request).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/random/pick", token).post(body).build()
        lanClient().newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("随机抽选失败: HTTP ${resp.code} ${raw.take(160)}")
            }
            return json.decodeFromString<MiennaRandomPickResponseDto>(raw)
        }
    }

    fun setChaptersReadState(chapterIds: List<Long>, isRead: Boolean): Boolean {
        if (chapterIds.isEmpty()) return true
        val (base, token) = requireBaseUrlAndToken()
        val payload = MiennaBatchChaptersRequestDto(
            chapterIds = chapterIds,
            action = "set_read_state",
            isRead = isRead,
        )
        val body = json.encodeToString(payload).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/chapters/batch", token).post(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun setWorkReadState(workId: Long, isRead: Boolean): Boolean {
        val (base, token) = requireBaseUrlAndToken()
        val body = json.encodeToString(MiennaSetReadStateRequestDto(isRead)).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/works/$workId/read-state", token).post(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun setChapterGoodDoujin(chapterId: Long, active: Boolean): Boolean {
        val (base, token) = requireBaseUrlAndToken()
        val body = json.encodeToString(MiennaToggleActiveRequestDto(active)).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/chapters/$chapterId/good-doujin", token).post(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun setChaptersGoodDoujin(chapterIds: List<Long>, active: Boolean): Boolean {
        if (chapterIds.isEmpty()) return true
        val (base, token) = requireBaseUrlAndToken()
        val payload = MiennaBatchChaptersRequestDto(
            chapterIds = chapterIds,
            action = "set_good_doujin",
            active = active,
        )
        val body = json.encodeToString(payload).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/chapters/batch", token).post(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun setWorkPersonalLists(workId: Long, listIds: List<Long>): Boolean {
        val (base, token) = requireBaseUrlAndToken()
        val body = json.encodeToString(MiennaSetPersonalListsRequestDto(listIds)).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/works/$workId/personal-lists", token).post(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun setChapterPersonalLists(chapterId: Long, listIds: List<Long>): Boolean {
        val (base, token) = requireBaseUrlAndToken()
        val body = json.encodeToString(MiennaSetPersonalListsRequestDto(listIds)).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/chapters/$chapterId/personal-lists", token).post(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun patchWork(workId: Long, patch: MiennaWorkPatchRequestDto): Boolean {
        val (base, token) = requireBaseUrlAndToken()
        val body = json.encodeToString(patch).toRequestBody(jsonMedia)
        val req = newRequestBuilder("$base/api/v1/works/$workId", token).patch(body).build()
        return lanClient().newCall(req).execute().use { it.isSuccessful }
    }

    fun fetchChapterPages(chapterId: Long): MiennaChapterPagesDto {
        val (base, token) = requireBaseUrlAndToken()
        val req = newRequestBuilder("$base/api/v1/chapters/$chapterId/pages", token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("获取篇目页面列表失败: HTTP ${resp.code} ${raw.take(160)}")
            }
            return json.decodeFromString<MiennaChapterPagesDto>(raw)
        }
    }

    fun downloadOriginalPageBytes(chapterId: Long, pageIndex: Int): ByteArray {
        val (base, token) = requireBaseUrlAndToken()
        val req = newRequestBuilder("$base/api/v1/chapters/$chapterId/pages/$pageIndex", token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("下载第 ${pageIndex + 1} 页原图失败: HTTP ${resp.code}")
            }
            return resp.body.bytes()
        }
    }

    /**
     * 调用电脑端 `GET /api/v1/chapters/{id}/download` 流式下载原始篇目文件。
     * 若电脑端为旧版尚未提供此端点（HTTP 404/405），抛出 [MiennaDownloadEndpointNotSupportedException] 供调用方自动回退。
     */
    fun downloadChapterArchive(
        chapterId: Long,
        output: OutputStream,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): MiennaDownloadedArchiveMeta {
        val (base, token) = requireBaseUrlAndToken()
        val req = newRequestBuilder("$base/api/v1/chapters/$chapterId/download", token).get().build()
        lanClient().newCall(req).execute().use { resp ->
            if (resp.code == 404 || resp.code == 405) {
                throw MiennaDownloadEndpointNotSupportedException("HTTP ${resp.code}")
            }
            if (!resp.isSuccessful) {
                throw IOException("直下篇目失败: HTTP ${resp.code}")
            }
            val relPath = resp.header("X-Mienna-Rel-Path")?.let { encoded ->
                runCatching { URLDecoder.decode(encoded, Charsets.UTF_8.name()) }.getOrNull()
            }
            val sourceType = resp.header("X-Mienna-Source-Type")
            val body = resp.body
            val total = body.contentLength()
            var copied = 0L
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    copied += read
                    onProgress(copied, total)
                }
            }
            output.flush()
            return MiennaDownloadedArchiveMeta(
                relPath = relPath,
                sourceType = sourceType,
                totalBytes = copied,
            )
        }
    }
}
