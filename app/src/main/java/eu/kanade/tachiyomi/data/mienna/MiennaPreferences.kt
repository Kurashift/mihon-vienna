package eu.kanade.tachiyomi.data.mienna

import tachiyomi.core.common.preference.PreferenceStore
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID

data class MiennaPairConfig(
    val baseUrl: String,
    val token: String,
    val deviceName: String?,
)

data class MiennaCloudConfig(
    val baseUrl: String,
    val passphrase: String,
)

object MiennaPairUriParser {

    /**
     * 解析 Mienna PC 生成的云同步配置链接：
     * `mienna-cloud://sync?url=https%3A%2F%2Frelay.example.com&pass=<passphrase>`
     */
    fun parseCloudShareUri(rawInput: String): MiennaCloudConfig? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("mienna-cloud", ignoreCase = true)) return null
        val authority = uri.host ?: uri.authority
        if (!authority.equals("sync", ignoreCase = true)) return null

        val params = parseQueryParams(uri.rawQuery.orEmpty())
        val rawUrl = params["url"]?.trim().orEmpty()
        val pass = params["pass"]?.trim().orEmpty()
        if (rawUrl.isEmpty() || pass.length < 4) return null

        val normalized = normalizeBaseUrl(rawUrl)
        if (!normalized.startsWith("http://", ignoreCase = true) &&
            !normalized.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return MiennaCloudConfig(baseUrl = normalized, passphrase = pass)
    }

    /**
     * 解析 Mienna PC 生成的配对链接：
     * `mienna://pair?host=192.168.1.100&port=14280&token=<hex>&name=<url-encoded>`
     */
    fun parse(rawInput: String): MiennaPairConfig? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("mienna", ignoreCase = true)) return null
        val authority = uri.host ?: uri.authority
        if (!authority.equals("pair", ignoreCase = true)) return null

        val params = parseQueryParams(uri.rawQuery.orEmpty())
        val host = params["host"]?.trim().orEmpty()
        val token = params["token"]?.trim().orEmpty()
        if (host.isEmpty() || token.isEmpty()) return null

        val port = params["port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
        val name = params["name"]?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

        return MiennaPairConfig(
            baseUrl = "http://$normalizedHost:$port",
            token = token,
            deviceName = name,
        )
    }

    fun normalizeBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val rawKey = if (idx >= 0) pair.substring(0, idx) else pair
            val rawValue = if (idx >= 0) pair.substring(idx + 1) else ""
            val key = decodeComponent(rawKey)
            val value = decodeComponent(rawValue)
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun decodeComponent(raw: String): String {
        return runCatching {
            URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }

    const val DEFAULT_PORT = 14280
}

class MiennaPreferences(
    private val preferenceStore: PreferenceStore,
) {
    val baseUrl = preferenceStore.getString("mienna_pc_base_url", "")

    val bearerToken = preferenceStore.getString("mienna_pc_bearer_token", "")

    val deviceName = preferenceStore.getString("mienna_pc_device_name", "")

    val clientId = preferenceStore.getString("mienna_pc_client_id", "")

    /** 0 表示原图直出，否则为服务端自适应缩放宽度（如 1600 / 1280 / 960）。 */
    val mobileMaxWidth = preferenceStore.getInt("mienna_pc_mobile_max_width", DEFAULT_MOBILE_MAX_WIDTH)

    /** 在阅读器阅读 Mienna PC 局域网作品时，翻页/读完自动回写进度到电脑端。 */
    val autoPushProgress = preferenceStore.getBoolean("mienna_pc_auto_push_progress", true)

    /** 上次双向同步成功的水位时间戳（电脑端 server_time，Unix ms）。 */
    val lastSyncAt = preferenceStore.getLong("mienna_pc_last_sync_at", 0L)

    /** 上次同步结果摘要，供设置页展示。 */
    val lastSyncSummary = preferenceStore.getString("mienna_pc_last_sync_summary", "")

    /** 最近一次同步的未匹配路径明细（多行文本，空表示全部精准匹配）。 */
    val lastUnmatchedReport = preferenceStore.getString("mienna_pc_last_unmatched_report", "")

    /** 免注册轻量云同步中继配置（默认留空，由用户按需填写服务器地址与自定口令）。 */
    val cloudRelayEnabled = preferenceStore.getBoolean("mienna_cloud_relay_enabled", false)

    val cloudRelayUrl = preferenceStore.getString("mienna_cloud_relay_url", "")

    val cloudRelayPassphrase = preferenceStore.getString("mienna_cloud_relay_passphrase", "")

    val lastCloudSyncAt = preferenceStore.getLong("mienna_cloud_last_sync_at", 0L)

    val lastCloudSyncSummary = preferenceStore.getString("mienna_cloud_last_sync_summary", "")

    /** 本地是否存在尚未推送到云端的变更（持久化防杀进程丢脏标）。 */
    val cloudPendingLocalChanges = preferenceStore.getBoolean("mienna_cloud_pending_local_changes", false)

    /** 上次成功上传至云中继的本机状态包 SHA-256 指纹。 */
    val cloudLastUploadedSha256 = preferenceStore.getString("mienna_cloud_last_uploaded_sha256", "")

    /** 已成功消费的对端设备包指纹表（JSON Map: filename -> sha256）。 */
    val cloudConsumedPeerDigestsJson = preferenceStore.getString("mienna_cloud_consumed_peer_digests", "")

    /** 最近一次云同步异常原因（空表示健康）。 */
    val cloudLastError = preferenceStore.getString("mienna_cloud_last_error", "")

    /** 离线错峰中转 WebDAV 配置（与 Mienna PC 共用 `devices/` 与 `covers/` 目录布局）。 */
    val webdavUrl = preferenceStore.getString("mienna_relay_webdav_url", "")

    val webdavUsername = preferenceStore.getString("mienna_relay_webdav_username", "")

    val webdavPassword = preferenceStore.getString("mienna_relay_webdav_password", "")

    val lastRelaySyncAt = preferenceStore.getLong("mienna_relay_last_sync_at", 0L)

    val lastRelaySyncSummary = preferenceStore.getString("mienna_relay_last_sync_summary", "")

    /** 手机主库局域网共享服务端端口（默认 14281，避开 PC 默认 14280）。 */
    val sharePort = preferenceStore.getInt("mienna_share_port", DEFAULT_SHARE_PORT)

    /** 手机主库局域网共享服务端 Bearer Token。 */
    val shareToken = preferenceStore.getString("mienna_share_token", "")

    /** 自定义个人清单与条目的轻量删除墓碑（用于跨设备同步删除，避免修改本地表结构）。 */
    val personalListDeletionsJson = preferenceStore.getString("mienna_personal_list_deletions_json", "")

    fun getOrCreateShareToken(): String {
        val existing = shareToken.get().trim()
        if (existing.length >= 16) return existing
        return rotateShareToken()
    }

    fun rotateShareToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { String.format("%02x", it) }
        shareToken.set(hex)
        return hex
    }

    fun buildPhonePairUri(host: String, deviceName: String): String {
        val port = sharePort.get().coerceIn(1024, 65535)
        val token = getOrCreateShareToken()
        val encodedName = URLEncoder.encode(deviceName, StandardCharsets.UTF_8.name())
        return "mienna-phone://pair?host=$host&port=$port&token=$token&name=$encodedName"
    }

    fun isConfigured(): Boolean {
        return baseUrl.get().isNotBlank() && bearerToken.get().isNotBlank()
    }

    fun isCloudRelayConfigured(): Boolean {
        return cloudRelayEnabled.get() &&
            cloudRelayUrl.get().isNotBlank() &&
            cloudRelayPassphrase.get().trim().length >= 4
    }

    fun applyCloudConfig(config: MiennaCloudConfig) {
        val nextUrl = MiennaPairUriParser.normalizeBaseUrl(config.baseUrl)
        val nextPass = config.passphrase.trim()
        val changed = nextUrl != cloudRelayUrl.get().trim() || nextPass != cloudRelayPassphrase.get().trim()
        cloudRelayUrl.set(nextUrl)
        cloudRelayPassphrase.set(nextPass)
        cloudRelayEnabled.set(true)
        if (changed) {
            cloudLastUploadedSha256.set("")
            cloudConsumedPeerDigestsJson.set("")
            cloudLastError.set("")
            cloudPendingLocalChanges.set(true)
        }
    }

    fun isWebdavConfigured(): Boolean {
        return webdavUrl.get().isNotBlank()
    }

    fun normalizedBaseUrl(): String {
        return MiennaPairUriParser.normalizeBaseUrl(baseUrl.get())
    }

    fun getOrCreateClientId(): String {
        val existing = clientId.get().trim()
        if (existing.isNotEmpty()) return existing
        val generated = "mihon-vienna-${UUID.randomUUID()}"
        clientId.set(generated)
        return generated
    }

    fun applyPairConfig(config: MiennaPairConfig) {
        val prevUrl = normalizedBaseUrl()
        val nextUrl = MiennaPairUriParser.normalizeBaseUrl(config.baseUrl)
        baseUrl.set(nextUrl)
        bearerToken.set(config.token.trim())
        if (!config.deviceName.isNullOrBlank()) {
            deviceName.set(config.deviceName.trim())
        }
        // 换了新主机地址时清空旧同步水位，避免漏拉增量。
        if (prevUrl.isNotEmpty() && prevUrl != nextUrl) {
            lastSyncAt.set(0L)
            lastSyncSummary.set("")
        }
    }

    fun clearPairing() {
        baseUrl.set("")
        bearerToken.set("")
        deviceName.set("")
        lastSyncAt.set(0L)
        lastSyncSummary.set("")
    }

    companion object {
        const val DEFAULT_MOBILE_MAX_WIDTH = 1280
        const val DEFAULT_SHARE_PORT = 14281
        const val MIENNA_PC_RELEASES_URL = "https://github.com/Kurashift/Mienna-pc/releases"
        const val RELAY_DEPLOY_GUIDE_URL = "https://github.com/Kurashift/Mienna-pc/tree/main/deploy/relay"

        /** 探测手机当前优先局域网 IPv4（优先 192.168 / 10 / 172.16-31 / 100.64-127）。 */
        fun detectLocalLanIp(): String {
            var fallback: String? = null
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                for (iface in interfaces.toList()) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.")) {
                            return ip
                        }
                        if (fallback == null) fallback = ip
                    }
                }
            }
            return fallback ?: "127.0.0.1"
        }
    }
}
