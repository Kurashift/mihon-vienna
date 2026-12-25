package eu.kanade.tachiyomi.data.mienna

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Mienna PC 局域网配对、进度回写、Sync Protocol v2 双向同步与 WebDAV 离线错峰中转客户端。
 */
class MiennaSyncClient(
    private val client: OkHttpClient,
    json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
    private val wifiDirectClientProvider: (() -> OkHttpClient?)? = null,
) {
    private val json: Json = Json(json) {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val webpMedia = "image/webp".toMediaType()
    private val gzipMedia = "application/gzip".toMediaType()
    private val activeCloudCall = AtomicReference<Call?>(null)

    /** 主动取消当前正在进行中的云同步网络请求（用于切换服务器地址或用户点取消时立刻脱困）。 */
    fun cancelActiveCloudCall() {
        activeCloudCall.getAndSet(null)?.cancel()
    }

    private inline fun <T> withCloudCall(http: OkHttpClient, req: Request, block: (Response) -> T): T {
        val call = http.newCall(req)
        activeCloudCall.set(call)
        return try {
            call.execute().use(block)
        } finally {
            activeCloudCall.compareAndSet(call, null)
        }
    }

    private fun normalizedBase(baseUrl: String): String =
        MiennaPairUriParser.normalizeBaseUrl(baseUrl)

    /**
     * 执行局域网直连请求：当目标为 RFC 1918 私网 IP 时优先走物理 Wi-Fi/以太网（绕过手机 Clash TUN），
     * 若系统 VPN 禁止绕过或链路失败则自动回退到默认路由客户端，并统一转换可读中文失败归因。
     */
    private fun executeLanCall(req: Request): Response =
        MiennaLanError.executeWithLanFallback(
            req = req,
            defaultClient = client,
            wifiClientProvider = wifiDirectClientProvider,
        )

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
        executeLanCall(req).use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw MiennaLanError.httpError(resp.code, raw, "配对验证")
            }
            return json.decodeFromString(raw)
        }
    }

    /**
     * 轻量探活已配对电脑端（默认 2.5 秒超时，同时校验网络可达性与 Token 有效性），
     * 并返回结构化失败原因，便于页面区分「未开共享 / 防火墙超时 / 配对失效 / 未连 Wi-Fi」。
     */
    fun probeLanStatus(
        baseUrl: String,
        bearerToken: String,
        timeoutMs: Long = 2500L,
    ): MiennaLanProbeResult {
        val base = normalizedBase(baseUrl)
        val token = bearerToken.trim()
        if (base.isEmpty() || token.isEmpty()) {
            return MiennaLanProbeResult(online = false, failureKind = MiennaLanFailureKind.INVALID_HOST)
        }
        val req = try {
            Request.Builder()
                .url("$base/api/v1/roots")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
        } catch (err: IllegalArgumentException) {
            return MiennaLanProbeResult(
                online = false,
                failureKind = MiennaLanFailureKind.INVALID_HOST,
                detailMessage = MiennaLanError.detailedMessage(MiennaLanFailureKind.INVALID_HOST, err.message),
            )
        }
        val withShortTimeout: (OkHttpClient) -> OkHttpClient = { baseClient ->
            baseClient.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
        }
        return try {
            MiennaLanError.executeWithLanFallback(
                req = req,
                defaultClient = withShortTimeout(client),
                wifiClientProvider = wifiDirectClientProvider?.let { provider ->
                    { provider()?.let(withShortTimeout) }
                },
            ).use { resp ->
                if (resp.isSuccessful) {
                    MiennaLanProbeResult.ONLINE
                } else {
                    val body = runCatching { resp.body.string() }.getOrNull()
                    val ex = MiennaLanError.httpError(resp.code, body, "探活")
                    MiennaLanProbeResult(
                        online = false,
                        failureKind = ex.kind,
                        detailMessage = ex.message,
                    )
                }
            }
        } catch (err: MiennaLanException) {
            MiennaLanProbeResult(
                online = false,
                failureKind = err.kind,
                detailMessage = err.message,
            )
        } catch (err: IOException) {
            val kind = MiennaLanError.classifySingle(err)
            MiennaLanProbeResult(
                online = false,
                failureKind = kind,
                detailMessage = MiennaLanError.detailedMessage(kind, err.message),
            )
        }
    }

    /** 轻量探活已配对电脑端（默认 2.5 秒超时，同时校验网络可达性与 Token 有效性）。 */
    fun probeLanReachable(
        baseUrl: String,
        bearerToken: String,
        timeoutMs: Long = 2500L,
    ): Boolean = probeLanStatus(baseUrl, bearerToken, timeoutMs).online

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
        return executeLanCall(req).use { it.isSuccessful }
    }

    /** 单往返执行 Sync Protocol v2 双向增量合并。 */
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
        executeLanCall(req).use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw MiennaLanError.httpError(resp.code, raw, "双向同步")
            }
            return json.decodeFromString(raw)
        }
    }

    /** 按 SHA-256 哈希从电脑端下载自定义封面。 */
    fun downloadSyncCover(baseUrl: String, bearerToken: String, hash: String): ByteArray? {
        val req = Request.Builder()
            .url("${normalizedBase(baseUrl)}/api/v1/sync/covers/$hash")
            .header("Authorization", "Bearer ${bearerToken.trim()}")
            .get()
            .build()
        return executeLanCall(req).use { resp ->
            if (resp.isSuccessful) resp.body.bytes() else null
        }
    }

    /** 按 SHA-256 哈希向电脑端上传自定义封面。 */
    fun uploadSyncCover(baseUrl: String, bearerToken: String, hash: String, bytes: ByteArray): Boolean {
        val req = Request.Builder()
            .url("${normalizedBase(baseUrl)}/api/v1/sync/covers/$hash")
            .header("Authorization", "Bearer ${bearerToken.trim()}")
            .put(bytes.toRequestBody(webpMedia))
            .build()
        return executeLanCall(req).use { it.isSuccessful }
    }

    // ============================================================
    // WebDAV 离线错峰中转传输原语（与 Mienna PC 共用 devices/ 与 covers/ 布局）
    // ============================================================

    private fun Request.Builder.withOptionalBasicAuth(username: String, password: String): Request.Builder {
        if (username.isNotEmpty()) {
            header("Authorization", Credentials.basic(username, password))
        }
        return this
    }

    fun ensureWebdavDirs(baseUrl: String, username: String, password: String) {
        val base = baseUrl.trim().trimEnd('/')
        for (sub in listOf("devices", "covers")) {
            val req = Request.Builder()
                .url("$base/$sub/")
                .withOptionalBasicAuth(username, password)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
            runCatching { client.newCall(req).execute().close() }
        }
    }

    fun listWebdavPeerFiles(baseUrl: String, username: String, password: String): List<String> {
        val base = baseUrl.trim().trimEnd('/')
        val req = Request.Builder()
            .url("$base/devices/")
            .withOptionalBasicAuth(username, password)
            .header("Depth", "1")
            .method("PROPFIND", ByteArray(0).toRequestBody(null))
            .build()
        client.newCall(req).execute().use { resp ->
            val xml = resp.body.string()
            if (!resp.isSuccessful && resp.code != 207) {
                throw IOException("WebDAV 列举目录失败: HTTP ${resp.code}")
            }
            return MiennaSyncMapper.extractWebdavJsonGzFilenames(xml)
        }
    }

    fun downloadWebdavBytes(url: String, username: String, password: String): ByteArray? {
        val req = Request.Builder()
            .url(url)
            .withOptionalBasicAuth(username, password)
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body.bytes() else null
        }
    }

    fun webdavExists(url: String, username: String, password: String): Boolean {
        val req = Request.Builder()
            .url(url)
            .withOptionalBasicAuth(username, password)
            .head()
            .build()
        return runCatching { client.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    fun uploadWebdavBytes(
        url: String,
        username: String,
        password: String,
        bytes: ByteArray,
        isWebp: Boolean = false,
    ) {
        val req = Request.Builder()
            .url(url)
            .withOptionalBasicAuth(username, password)
            .put(bytes.toRequestBody(if (isWebp) webpMedia else gzipMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("WebDAV 上传失败: HTTP ${resp.code}")
            }
        }
    }

    fun encodeEnvelopeGzip(envelope: SyncRelayEnvelope): ByteArray {
        val jsonBytes = json.encodeToString(envelope).encodeToByteArray()
        return MiennaSyncMapper.gzipCompress(jsonBytes)
    }

    fun decodeEnvelopeGzip(raw: ByteArray): SyncRelayEnvelope {
        val plain = MiennaSyncMapper.gzipDecompress(raw)
        return json.decodeFromString(plain.decodeToString())
    }

    // ============================================================
    // 免注册轻量云中继（mienna-relay）传输原语（支持裸 IP 自签 TLS #pin= 指纹固定）
    // ============================================================

    private fun clientForCloud(certPinSha256: ByteArray?): OkHttpClient {
        val builder = client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
        if (certPinSha256 == null) return builder.build()
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw CertificateException("Empty server certificate chain")
                val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                if (!MessageDigest.isEqual(digest, certPinSha256)) {
                    throw CertificateException("云同步服务器证书指纹不匹配，请核对 #pin= 内容")
                }
            }
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), null)
        }
        return builder
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    fun listCloudRoom(
        baseUrl: String,
        roomId: String,
        authToken: String,
        certPinSha256: ByteArray? = null,
    ): CloudDeviceListResponse {
        val base = normalizedBase(baseUrl)
        val http = clientForCloud(certPinSha256)
        val req = Request.Builder()
            .url("$base/v1/rooms/$roomId/devices")
            .header("Authorization", "Bearer $authToken")
            .get()
            .build()
        return withCloudCall(http, req) { resp ->
            if (resp.code == 401) {
                throw IOException("同步口令不一致，请确认两端填写了完全相同的口令")
            }
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("云同步服务器返回异常: HTTP ${resp.code}")
            }
            json.decodeFromString<CloudDeviceListResponse>(raw)
        }
    }

    fun deleteCloudDevice(
        baseUrl: String,
        roomId: String,
        filename: String,
        authToken: String,
        certPinSha256: ByteArray? = null,
    ): Boolean {
        val base = normalizedBase(baseUrl)
        val http = clientForCloud(certPinSha256)
        val req = Request.Builder()
            .url("$base/v1/rooms/$roomId/devices/$filename")
            .header("Authorization", "Bearer $authToken")
            .delete()
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 405) {
                throw IOException("当前云同步服务端版本较旧，尚未支持删除旧设备槽位")
            }
            if (resp.code == 401) {
                throw IOException("同步口令不一致，请确认两端填写了完全相同的口令")
            }
            if (!resp.isSuccessful) {
                throw IOException("删除设备槽位失败: HTTP ${resp.code}")
            }
            return true
        }
    }

    fun downloadCloudBytes(
        url: String,
        authToken: String,
        certPinSha256: ByteArray? = null,
    ): ByteArray? {
        val http = clientForCloud(certPinSha256)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $authToken")
            .get()
            .build()
        return withCloudCall(http, req) { resp ->
            if (resp.isSuccessful) resp.body.bytes() else null
        }
    }

    fun cloudCoverExists(
        url: String,
        authToken: String,
        certPinSha256: ByteArray? = null,
    ): Boolean {
        val http = clientForCloud(certPinSha256)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $authToken")
            .head()
            .build()
        return runCatching { withCloudCall(http, req) { it.isSuccessful } }.getOrDefault(false)
    }

    fun uploadCloudBytes(
        url: String,
        authToken: String,
        bytes: ByteArray,
        isWebp: Boolean = false,
        certPinSha256: ByteArray? = null,
    ): String {
        val http = clientForCloud(certPinSha256)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $authToken")
            .put(bytes.toRequestBody(if (isWebp) webpMedia else gzipMedia))
            .build()
        return withCloudCall(http, req) { resp ->
            val raw = resp.body.string()
            if (resp.code == 401) {
                throw IOException("同步口令不一致，请确认两端填写了完全相同的口令")
            }
            if (resp.code == 507) {
                throw IOException("云同步空间已满，可在高级里清理旧设备或调大服务器配额")
            }
            if (!resp.isSuccessful) {
                throw IOException("云同步上传失败: HTTP ${resp.code}")
            }
            val parsed = runCatching { json.decodeFromString<CloudPutResponse>(raw) }.getOrNull()
            parsed?.sha256?.takeIf { it.length == 64 } ?: MiennaSyncMapper.sha256Hex(bytes)
        }
    }

    companion object {
        /**
         * 解析云同步服务器地址与可选 `#pin=<64位SHA-256十六进制>` 证书指纹，
         * 与 Mienna PC Rust 端 `parse_cloud_url_and_pin` 完全一致。
         */
        fun parseCloudUrlAndPin(rawUrl: String): CloudEndpoint {
            val trimmed = rawUrl.trim()
            val hashIdx = trimmed.indexOf('#')
            val urlPart = (if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed).trim()
            val fragPart = if (hashIdx >= 0) trimmed.substring(hashIdx + 1).trim() else ""

            val base = MiennaPairUriParser.normalizeBaseUrl(urlPart)
            if (base.isEmpty() ||
                (!base.startsWith("http://", ignoreCase = true) && !base.startsWith("https://", ignoreCase = true))
            ) {
                throw IOException("请填写有效的云同步服务器地址（以 https:// 或 http:// 开头）")
            }

            if (fragPart.isEmpty()) {
                return CloudEndpoint(baseUrl = base, certPinSha256 = null)
            }

            val pinValue = fragPart.split('&')
                .mapNotNull { pair ->
                    val eq = pair.indexOf('=')
                    if (eq > 0 && pair.substring(0, eq).equals("pin", ignoreCase = true)) {
                        pair.substring(eq + 1)
                    } else {
                        null
                    }
                }
                .firstOrNull()
                ?: fragPart

            val pinBytes = decodeHex32(pinValue)
                ?: throw IOException("证书指纹格式无效（应为 64 位 SHA-256 十六进制）")

            if (!base.startsWith("https://", ignoreCase = true)) {
                throw IOException("使用 #pin 证书指纹固定时，服务器地址必须为 https://")
            }

            return CloudEndpoint(baseUrl = base, certPinSha256 = pinBytes)
        }

        private fun decodeHex32(raw: String): ByteArray? {
            val cleaned = raw.trim()
                .removePrefix("sha256:")
                .removePrefix("SHA256:")
                .filter { it != ':' && it != '-' && !it.isWhitespace() }
            if (cleaned.length != 64) return null
            val out = ByteArray(32)
            for (i in 0 until 32) {
                val hi = Character.digit(cleaned[i * 2], 16)
                val lo = Character.digit(cleaned[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        /**
         * 本地从同步口令确定性派生房间号（24 位小写 hex）与认证令牌（64 位小写 hex），
         * 与 Mienna PC Rust 端 `derive_cloud_room_and_token` 逐字节一致。
         */
        fun deriveCloudRoomAndToken(passphrase: String): Pair<String, String> {
            val trimmed = passphrase.trim()
            val roomId = sha256Hex("mienna-relay:v1:room:$trimmed").substring(0, 24)
            val authToken = sha256Hex("mienna-relay:v1:auth:$trimmed")
            return roomId to authToken
        }

        fun classifyCloudError(err: Throwable): Pair<String, String> {
            val raw = err.message?.trim().orEmpty().ifEmpty { err.javaClass.simpleName }
            val lower = raw.lowercase()
            return when {
                lower.contains("证书") || lower.contains("certificate") || lower.contains("pin") ||
                    lower.contains("ssl") || lower.contains("tls") ->
                    "tls_pin_mismatch" to "服务器证书指纹已变更，请重新扫码或更新云同步地址"
                lower.contains("401") || lower.contains("口令") ->
                    "auth_failed" to "同步口令不一致，请确认两端填写了完全相同的口令"
                lower.contains("507") || lower.contains("quota") || lower.contains("空间已满") ->
                    "quota_exceeded" to "云同步空间已满，可在高级里清理旧设备或调大服务器配额"
                lower.contains("系统时间") || lower.contains("时钟") ->
                    "clock_skew" to raw
                lower.contains("timeout") || lower.contains("timed out") || lower.contains("connect") ||
                    lower.contains("unable to resolve") || lower.contains("failed to connect") ||
                    lower.contains("network") || lower.contains("reset") ->
                    "network_unreachable" to "暂时无法连接云同步服务器，改动已安全保存在本机"
                else -> "sync_failed" to raw
            }
        }

        private fun sha256Hex(input: String): String =
            MiennaSyncMapper.sha256Hex(input.toByteArray(Charsets.UTF_8))
    }
}

data class CloudEndpoint(
    val baseUrl: String,
    val certPinSha256: ByteArray?,
)

@Serializable
data class CloudDeviceItem(
    val filename: String,
    val size: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
    val sha256: String = "",
) {
    fun fingerprint(): String {
        val clean = sha256.trim().lowercase()
        return if (clean.length == 64 && clean.all { it in '0'..'9' || it in 'a'..'f' }) {
            clean
        } else {
            "legacy:$size:$updatedAt"
        }
    }
}

@Serializable
data class CloudDeviceListResponse(
    val devices: List<CloudDeviceItem> = emptyList(),
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class CloudPutResponse(
    val ok: Boolean = true,
    val size: Long = 0L,
    val sha256: String = "",
    @SerialName("server_time") val serverTime: Long = 0L,
)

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
    val notes: String? = null,
    @SerialName("reading_mode") val readingMode: String? = null,
    @SerialName("spread_offset") val spreadOffset: Long? = null,
    @SerialName("hidden_at") val hiddenAt: Long? = null,
    @SerialName("hidden_updated_at") val hiddenUpdatedAt: Long? = null,
    @SerialName("custom_cover_hash") val customCoverHash: String? = null,
    @SerialName("cover_source_chapter_rel") val coverSourceChapterRel: String? = null,
    @SerialName("cover_source_page_index") val coverSourcePageIndex: Long? = null,
    @SerialName("custom_cover_updated_at") val customCoverUpdatedAt: Long? = null,
    @SerialName("date_added") val dateAdded: Long? = null,
    @SerialName("title_updated_at") val titleUpdatedAt: Long? = null,
    @SerialName("favorite_updated_at") val favoriteUpdatedAt: Long? = null,
    @SerialName("notes_updated_at") val notesUpdatedAt: Long? = null,
    @SerialName("reader_prefs_updated_at") val readerPrefsUpdatedAt: Long? = null,
    @SerialName("chapter_sort_mode") val chapterSortMode: String? = null,
    @SerialName("chapter_sort_dir") val chapterSortDir: String? = null,
    @SerialName("chapter_display_mode") val chapterDisplayMode: String? = null,
    @SerialName("chapter_prefs_updated_at") val chapterPrefsUpdatedAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class FolderSyncDelta(
    @SerialName("sync_uid") val syncUid: String? = null,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("title_updated_at") val titleUpdatedAt: Long? = null,
    @SerialName("custom_cover_hash") val customCoverHash: String? = null,
    @SerialName("cover_source_chapter_rel") val coverSourceChapterRel: String? = null,
    @SerialName("cover_source_page_index") val coverSourcePageIndex: Long? = null,
    @SerialName("custom_cover_updated_at") val customCoverUpdatedAt: Long? = null,
    @SerialName("custom_order") val customOrder: Long? = null,
    @SerialName("custom_order_updated_at") val customOrderUpdatedAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class ChapterSyncDelta(
    @SerialName("sync_uid") val syncUid: String? = null,
    @SerialName("content_hash") val contentHash: String? = null,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("page_count") val pageCount: Long? = null,
    @SerialName("read_page") val readPage: Long? = null,
    @SerialName("is_read") val isRead: Boolean? = null,
    val bookmark: Boolean? = null,
    @SerialName("bookmark_updated_at") val bookmarkUpdatedAt: Long? = null,
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("marked_read_at") val markedReadAt: Long? = null,
    @SerialName("last_opened_at") val lastOpenedAt: Long? = null,
    @SerialName("history_hidden_at") val historyHiddenAt: Long? = null,
    @SerialName("history_visibility_updated_at") val historyVisibilityUpdatedAt: Long? = null,
    @SerialName("custom_cover_hash") val customCoverHash: String? = null,
    @SerialName("cover_source_page_index") val coverSourcePageIndex: Long? = null,
    @SerialName("custom_cover_updated_at") val customCoverUpdatedAt: Long? = null,
    @SerialName("custom_order") val customOrder: Long? = null,
    @SerialName("custom_order_updated_at") val customOrderUpdatedAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class MarkSyncRecord(
    @SerialName("chapter_sync_uid") val chapterSyncUid: String? = null,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("list_type") val listType: String,
    @SerialName("marked_at") val markedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class CollectionSyncRecord(
    @SerialName("sync_uid") val syncUid: String? = null,
    val name: String,
    @SerialName("sort_order") val sortOrder: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class CollectionItemSyncRecord(
    @SerialName("collection_sync_uid") val collectionSyncUid: String? = null,
    @SerialName("collection_name") val collectionName: String? = null,
    @SerialName("work_sync_uid") val workSyncUid: String? = null,
    @SerialName("work_rel_path") val workRelPath: String? = null,
    @SerialName("deleted_at") val deletedAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class DurationBucketSyncRecord(
    @SerialName("chapter_sync_uid") val chapterSyncUid: String? = null,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("client_id") val clientId: String,
    @SerialName("duration_ms") val durationMs: Long,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class PersonalListSyncRecord(
    @SerialName("sync_uid") val syncUid: String? = null,
    val slug: String? = null,
    val name: String,
    @SerialName("color_key") val colorKey: String = "amber",
    @SerialName("icon_key") val iconKey: String = "flag",
    @SerialName("sort_order") val sortOrder: Long = 0L,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class PersonalListItemSyncRecord(
    @SerialName("list_sync_uid") val listSyncUid: String? = null,
    @SerialName("list_slug") val listSlug: String? = null,
    @SerialName("list_name") val listName: String? = null,
    @SerialName("work_sync_uid") val workSyncUid: String? = null,
    @SerialName("work_rel_path") val workRelPath: String? = null,
    @SerialName("chapter_sync_uid") val chapterSyncUid: String? = null,
    @SerialName("chapter_rel_path") val chapterRelPath: String? = null,
    val note: String = "",
    @SerialName("added_at") val addedAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class ReadingLedgerSyncRecord(
    @SerialName("record_key") val recordKey: String,
    @SerialName("work_key") val workKey: String,
    @SerialName("source_id") val sourceId: Long,
    @SerialName("manga_url") val mangaUrl: String,
    @SerialName("manga_title") val mangaTitle: String,
    @SerialName("chapter_url") val chapterUrl: String,
    @SerialName("chapter_name") val chapterName: String,
    @SerialName("read_at") val readAt: Long,
    @SerialName("read_duration") val readDuration: Long,
    @SerialName("has_read_activity") val hasReadActivity: Boolean = true,
    val completed: Boolean = false,
    @SerialName("state_version") val stateVersion: Long = 0L,
    @SerialName("state_actor") val stateActor: String = "",
    val hidden: Boolean = false,
    @SerialName("visibility_updated_at") val visibilityUpdatedAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
)

@Serializable
data class RandomCooldownSyncRecord(
    @SerialName("work_sync_uid") val workSyncUid: String? = null,
    @SerialName("work_rel_path") val workRelPath: String? = null,
    @SerialName("picked_at") val pickedAt: Long,
)

@Serializable
data class UnmatchedSyncItem(
    val kind: String,
    @SerialName("rel_path") val relPath: String? = null,
    @SerialName("sync_uid") val syncUid: String? = null,
    val reason: String,
)

@Serializable
data class SyncMergePayload(
    @SerialName("client_id") val clientId: String,
    @SerialName("device_name") val deviceName: String,
    val since: Long = 0,
    val works: List<WorkSyncDelta> = emptyList(),
    val folders: List<FolderSyncDelta> = emptyList(),
    val chapters: List<ChapterSyncDelta> = emptyList(),
    val marks: List<MarkSyncRecord> = emptyList(),
    val collections: List<CollectionSyncRecord> = emptyList(),
    @SerialName("collection_items") val collectionItems: List<CollectionItemSyncRecord> = emptyList(),
    val durations: List<DurationBucketSyncRecord> = emptyList(),
    @SerialName("personal_lists") val personalLists: List<PersonalListSyncRecord> = emptyList(),
    @SerialName("personal_list_items") val personalListItems: List<PersonalListItemSyncRecord> = emptyList(),
    @SerialName("ledger_records") val ledgerRecords: List<ReadingLedgerSyncRecord> = emptyList(),
    @SerialName("random_cooldowns") val randomCooldowns: List<RandomCooldownSyncRecord> = emptyList(),
)

@Serializable
data class SyncRelayEnvelope(
    @SerialName("schema_version") val schemaVersion: Int = 2,
    @SerialName("client_id") val clientId: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("generated_at") val generatedAt: Long,
    val works: List<WorkSyncDelta> = emptyList(),
    val folders: List<FolderSyncDelta> = emptyList(),
    val chapters: List<ChapterSyncDelta> = emptyList(),
    val marks: List<MarkSyncRecord> = emptyList(),
    val collections: List<CollectionSyncRecord> = emptyList(),
    @SerialName("collection_items") val collectionItems: List<CollectionItemSyncRecord> = emptyList(),
    val durations: List<DurationBucketSyncRecord> = emptyList(),
    @SerialName("personal_lists") val personalLists: List<PersonalListSyncRecord> = emptyList(),
    @SerialName("personal_list_items") val personalListItems: List<PersonalListItemSyncRecord> = emptyList(),
    @SerialName("ledger_records") val ledgerRecords: List<ReadingLedgerSyncRecord> = emptyList(),
    @SerialName("random_cooldowns") val randomCooldowns: List<RandomCooldownSyncRecord> = emptyList(),
)

@Serializable
data class ServerWorkSnapshot(
    @SerialName("sync_uid") val syncUid: String,
    @SerialName("rel_path") val relPath: String,
    @SerialName("original_title") val originalTitle: String,
    @SerialName("translated_title") val translatedTitle: String? = null,
    val favorite: Boolean,
    val rating: Double? = null,
    val notes: String = "",
    @SerialName("reading_mode") val readingMode: String = "smart_spread",
    @SerialName("spread_offset") val spreadOffset: Long = 1,
    @SerialName("hidden_at") val hiddenAt: Long? = null,
    @SerialName("hidden_updated_at") val hiddenUpdatedAt: Long = 0,
    @SerialName("custom_cover_hash") val customCoverHash: String? = null,
    @SerialName("cover_source_chapter_rel") val coverSourceChapterRel: String? = null,
    @SerialName("cover_source_page_index") val coverSourcePageIndex: Long? = null,
    @SerialName("custom_cover_updated_at") val customCoverUpdatedAt: Long = 0,
    @SerialName("date_added") val dateAdded: Long = 0,
    @SerialName("chapter_sort_mode") val chapterSortMode: String? = null,
    @SerialName("chapter_sort_dir") val chapterSortDir: String? = null,
    @SerialName("chapter_display_mode") val chapterDisplayMode: String? = null,
    @SerialName("chapter_prefs_updated_at") val chapterPrefsUpdatedAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class ServerFolderSnapshot(
    @SerialName("sync_uid") val syncUid: String = "",
    @SerialName("work_sync_uid") val workSyncUid: String = "",
    @SerialName("rel_path") val relPath: String,
    @SerialName("original_title") val originalTitle: String = "",
    @SerialName("translated_title") val translatedTitle: String? = null,
    @SerialName("title_updated_at") val titleUpdatedAt: Long = 0,
    @SerialName("custom_cover_hash") val customCoverHash: String? = null,
    @SerialName("cover_source_chapter_rel") val coverSourceChapterRel: String? = null,
    @SerialName("cover_source_page_index") val coverSourcePageIndex: Long? = null,
    @SerialName("custom_cover_updated_at") val customCoverUpdatedAt: Long = 0,
    @SerialName("custom_order") val customOrder: Long = 0,
    @SerialName("custom_order_updated_at") val customOrderUpdatedAt: Long = 0,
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
    val bookmark: Boolean = false,
    @SerialName("bookmark_updated_at") val bookmarkUpdatedAt: Long = 0,
    @SerialName("last_read_at") val lastReadAt: Long? = null,
    @SerialName("marked_read_at") val markedReadAt: Long? = null,
    @SerialName("last_opened_at") val lastOpenedAt: Long? = null,
    @SerialName("history_hidden_at") val historyHiddenAt: Long? = null,
    @SerialName("history_visibility_updated_at") val historyVisibilityUpdatedAt: Long = 0,
    @SerialName("custom_cover_hash") val customCoverHash: String? = null,
    @SerialName("cover_source_page_index") val coverSourcePageIndex: Long? = null,
    @SerialName("custom_cover_updated_at") val customCoverUpdatedAt: Long = 0,
    @SerialName("custom_order") val customOrder: Long = 0,
    @SerialName("custom_order_updated_at") val customOrderUpdatedAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class SyncChangesResult(
    @SerialName("server_time") val serverTime: Long,
    val works: List<ServerWorkSnapshot>,
    val folders: List<ServerFolderSnapshot> = emptyList(),
    val chapters: List<ServerChapterSnapshot>,
    val marks: List<MarkSyncRecord> = emptyList(),
    val collections: List<CollectionSyncRecord> = emptyList(),
    @SerialName("collection_items") val collectionItems: List<CollectionItemSyncRecord> = emptyList(),
    val durations: List<DurationBucketSyncRecord> = emptyList(),
    @SerialName("personal_lists") val personalLists: List<PersonalListSyncRecord> = emptyList(),
    @SerialName("personal_list_items") val personalListItems: List<PersonalListItemSyncRecord> = emptyList(),
    @SerialName("ledger_records") val ledgerRecords: List<ReadingLedgerSyncRecord> = emptyList(),
    @SerialName("random_cooldowns") val randomCooldowns: List<RandomCooldownSyncRecord> = emptyList(),
)

@Serializable
data class SyncMergeResult(
    @SerialName("server_time") val serverTime: Long,
    @SerialName("applied_works") val appliedWorks: Int,
    @SerialName("applied_folders") val appliedFolders: Int = 0,
    @SerialName("applied_chapters") val appliedChapters: Int,
    @SerialName("applied_marks") val appliedMarks: Int = 0,
    @SerialName("applied_collections") val appliedCollections: Int = 0,
    @SerialName("applied_durations") val appliedDurations: Int = 0,
    @SerialName("applied_personal_lists") val appliedPersonalLists: Int = 0,
    @SerialName("applied_ledger_records") val appliedLedgerRecords: Int = 0,
    @SerialName("applied_cooldowns") val appliedCooldowns: Int = 0,
    @SerialName("unmatched_works") val unmatchedWorks: Int,
    @SerialName("unmatched_folders") val unmatchedFolders: Int = 0,
    @SerialName("unmatched_chapters") val unmatchedChapters: Int,
    @SerialName("unmatched_details") val unmatchedDetails: List<UnmatchedSyncItem> = emptyList(),
    @SerialName("server_works") val serverWorks: List<ServerWorkSnapshot>,
    @SerialName("server_folders") val serverFolders: List<ServerFolderSnapshot> = emptyList(),
    @SerialName("server_chapters") val serverChapters: List<ServerChapterSnapshot>,
    @SerialName("server_marks") val serverMarks: List<MarkSyncRecord> = emptyList(),
    @SerialName("server_collections") val serverCollections: List<CollectionSyncRecord> = emptyList(),
    @SerialName("server_collection_items") val serverCollectionItems: List<CollectionItemSyncRecord> = emptyList(),
    @SerialName("server_durations") val serverDurations: List<DurationBucketSyncRecord> = emptyList(),
    @SerialName("server_personal_lists") val serverPersonalLists: List<PersonalListSyncRecord> = emptyList(),
    @SerialName("server_personal_list_items") val serverPersonalListItems: List<PersonalListItemSyncRecord> =
        emptyList(),
    @SerialName("server_ledger_records") val serverLedgerRecords: List<ReadingLedgerSyncRecord> = emptyList(),
    @SerialName("server_random_cooldowns") val serverRandomCooldowns: List<RandomCooldownSyncRecord> = emptyList(),
)
