package eu.kanade.tachiyomi.data.mienna

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Mienna PC 局域网配对、进度回写与增量双向同步 HTTP 客户端。
 */
class MiennaSyncClient(
    private val client: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun normalizedBase(baseUrl: String): String =
        MiennaPairUriParser.normalizeBaseUrl(baseUrl)

    /** 校验配对 Token 并在电脑端登记当前手机设备。 */
    fun verifyPair(
        baseUrl: String,
        bearerToken: String,
        clientId: String,
        deviceName: String,
    ): PairVerifyResult {
        val body = json.encodeToString(PairVerifyPayload(clientId, deviceName))
        val req = Request.Builder()
            .url("${normalizedBase(baseUrl)}/api/v1/lan/pair/verify")
            .header("Authorization", "Bearer ${bearerToken.trim()}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${raw.take(180)}")
            }
            return json.decodeFromString(raw)
        }
    }

    /** 实时回写单篇阅读进度到电脑端（readPage 为 0-based）。 */
    fun pushChapterProgress(
        baseUrl: String,
        bearerToken: String,
        chapterId: Long,
        readPage: Int,
        isRead: Boolean? = null,
        completed: Boolean? = null,
    ): Boolean {
        val payload = ProgressPushPayload(
            readPage = readPage.coerceAtLeast(0),
            isRead = isRead,
            completed = completed,
        )
        val body = json.encodeToString(payload)
        val req = Request.Builder()
            .url("${normalizedBase(baseUrl)}/api/v1/chapters/$chapterId/progress")
            .header("Authorization", "Bearer ${bearerToken.trim()}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        return client.newCall(req).execute().use { it.isSuccessful }
    }

    /** 拉取自 `since`（Unix ms）之后电脑端的增量变更。 */
    fun fetchServerChanges(
        baseUrl: String,
        bearerToken: String,
        since: Long,
    ): SyncChangesResult {
        val req = Request.Builder()
            .url("${normalizedBase(baseUrl)}/api/v1/sync/changes?since=$since")
            .header("Authorization", "Bearer ${bearerToken.trim()}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${raw.take(180)}")
            }
            return json.decodeFromString(raw)
        }
    }

    /** 单往返执行双向增量合并：上推手机端变更并取回电脑端最新状态。 */
    fun mergeBidirectional(
        baseUrl: String,
        bearerToken: String,
        request: SyncMergePayload,
    ): SyncMergeResult {
        val body = json.encodeToString(request)
        val req = Request.Builder()
            .url("${normalizedBase(baseUrl)}/api/v1/sync/merge")
            .header("Authorization", "Bearer ${bearerToken.trim()}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${raw.take(180)}")
            }
            return json.decodeFromString(raw)
        }
    }
}

@Serializable
data class ProgressPushPayload(
    @SerialName("read_page") val readPage: Int,
    @SerialName("is_read") val isRead: Boolean? = null,
    val completed: Boolean? = null,
)

@Serializable
data class PairVerifyPayload(
    @SerialName("client_id") val clientId: String,
    @SerialName("device_name") val deviceName: String,
)

@Serializable
data class PairVerifyResult(
    val paired: Boolean,
    val service: String,
    val version: String,
    @SerialName("device_name") val deviceName: String,
)

@Serializable
data class WorkSyncDelta(
    @SerialName("sync_uid") val syncUid: String? = null,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("translated_title") val translatedTitle: String? = null,
    val favorite: Boolean? = null,
    val rating: Double? = null,
    @SerialName("reading_mode") val readingMode: String? = null,
    @SerialName("spread_offset") val spreadOffset: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class ChapterSyncDelta(
    @SerialName("sync_uid") val syncUid: String? = null,
    @SerialName("content_hash") val contentHash: String? = null,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("read_page") val readPage: Long? = null,
    @SerialName("is_read") val isRead: Boolean? = null,
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class SyncMergePayload(
    @SerialName("client_id") val clientId: String,
    @SerialName("device_name") val deviceName: String,
    val since: Long = 0L,
    val works: List<WorkSyncDelta> = emptyList(),
    val chapters: List<ChapterSyncDelta> = emptyList(),
)

@Serializable
data class ServerWorkSnapshot(
    @SerialName("sync_uid") val syncUid: String,
    @SerialName("rel_path") val relPath: String,
    @SerialName("original_title") val originalTitle: String,
    @SerialName("translated_title") val translatedTitle: String? = null,
    val favorite: Boolean,
    val rating: Double? = null,
    @SerialName("reading_mode") val readingMode: String,
    @SerialName("spread_offset") val spreadOffset: Long,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class ServerChapterSnapshot(
    @SerialName("sync_uid") val syncUid: String,
    @SerialName("work_sync_uid") val workSyncUid: String,
    @SerialName("rel_path") val relPath: String,
    @SerialName("content_hash") val contentHash: String? = null,
    @SerialName("original_title") val originalTitle: String,
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("page_count") val pageCount: Long,
    @SerialName("read_page") val readPage: Long,
    @SerialName("is_read") val isRead: Boolean,
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class SyncChangesResult(
    @SerialName("server_time") val serverTime: Long,
    val works: List<ServerWorkSnapshot>,
    val chapters: List<ServerChapterSnapshot>,
)

@Serializable
data class SyncMergeResult(
    @SerialName("server_time") val serverTime: Long,
    @SerialName("applied_works") val appliedWorks: Int,
    @SerialName("applied_chapters") val appliedChapters: Int,
    @SerialName("unmatched_works") val unmatchedWorks: Int,
    @SerialName("unmatched_chapters") val unmatchedChapters: Int,
    @SerialName("server_works") val serverWorks: List<ServerWorkSnapshot>,
    @SerialName("server_chapters") val serverChapters: List<ServerChapterSnapshot>,
)
