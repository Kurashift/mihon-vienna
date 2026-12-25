package eu.kanade.tachiyomi.data.mienna

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.common.util.system.logcat
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 手机端连接 Mienna PC 局域网时的结构化失败归因（与 PC 端诊断口径对称）。
 * 每种类型均对应明确的底层网络/协议信号，避免把不同故障一刀切猜测为单一原因。
 */
enum class MiennaLanFailureKind {
    /** 目标为私网 IP，但本机未连接 Wi-Fi / 以太网。 */
    NO_WIFI,

    /** 收到 TCP RST（ECONNREFUSED）：目标主机可达，但 Mienna 未运行或未开启局域网共享。 */
    CONNECTION_REFUSED,

    /** HTTP 401：服务在线，但配对密钥已变更或失效。 */
    UNAUTHORIZED,

    /** HTTP 403：电脑端拒绝非内网来源（常见于流量绕走了公网代理）。 */
    FORBIDDEN_NETWORK,

    /** 连接超时 / 静默无响应：电脑未开机、换了局域网 IP、不在同一 Wi-Fi 或被电脑防火墙拦截。 */
    TIMEOUT,

    /** 已建立连接但在传输过程中断流/重置。 */
    STREAM_INTERRUPTED,

    /** 无可达路由（EHOSTUNREACH / ENETUNREACH）。 */
    NO_ROUTE,

    /** 地址格式错误或域名无法解析。 */
    INVALID_HOST,

    /** 电脑端返回了明确的 HTTP 4xx/5xx 业务或服务异常。 */
    SERVER_ERROR,

    /** 其他无法归入以上类别的异常。 */
    UNKNOWN,
}

/** 局域网探活结构化结果。 */
data class MiennaLanProbeResult(
    val online: Boolean,
    val failureKind: MiennaLanFailureKind? = null,
    val detailMessage: String? = null,
) {
    companion object {
        val ONLINE = MiennaLanProbeResult(online = true)
    }
}

/**
 * 已中文化且携带结构化归因的 Mienna 局域网异常。
 * 供 `BrowseSourceScreen`、`SettingsMiennaScreen`、阅读器、下载到本地等入口统一展示，
 * 避免向用户裸露 OkHttp 底层英文日志（如 `unexpected end of stream on http://...`）。
 */
class MiennaLanException(
    val kind: MiennaLanFailureKind,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

object MiennaLanError {

    private val lenientJson = Json { ignoreUnknownKeys = true }

    private val TIMEOUT_AFTER_MS_REGEX = Regex("""after\s+\d+\s*ms""", RegexOption.IGNORE_CASE)

    /** 展开异常的 cause 链（上限 10 层防止循环引用）。 */
    private fun causeChain(err: Throwable): List<Throwable> {
        val out = ArrayList<Throwable>(4)
        val seen = HashSet<Throwable>()
        var cur: Throwable? = err
        while (cur != null && out.size < 10 && seen.add(cur)) {
            out.add(cur)
            cur = cur.cause
        }
        return out
    }

    /** 判断是否为协程取消或 OkHttp 主动取消（绝不应包装为网络错误提示）。 */
    fun isCanceled(err: Throwable, callCanceled: Boolean = false): Boolean {
        if (callCanceled) return true
        return causeChain(err).any { t ->
            t is CancellationException ||
                (t is IOException && t.message.equals("Canceled", ignoreCase = true))
        }
    }

    /** 仅在明确收到 ECONNREFUSED（TCP RST）时返回 true，严格排除 Android 上带超时信息的 ConnectException。 */
    fun isConnectionRefused(err: Throwable): Boolean {
        val chain = causeChain(err)
        for (t in chain) {
            val msg = t.message?.lowercase().orEmpty()
            if (msg.contains("econnrefused") || msg.contains("connection refused")) {
                return true
            }
        }
        return false
    }

    private fun isTimeout(err: Throwable): Boolean {
        val chain = causeChain(err)
        for (t in chain) {
            if (t is SocketTimeoutException) return true
            val msg = t.message?.lowercase().orEmpty()
            if (t is InterruptedIOException && (msg.contains("timeout") || msg.contains("timed out"))) {
                return true
            }
            if (
                msg.contains("etimedout") ||
                msg.contains("timed out") ||
                msg.contains("timeout") ||
                TIMEOUT_AFTER_MS_REGEX.containsMatchIn(msg)
            ) {
                return true
            }
        }
        return false
    }

    private fun isNoRoute(err: Throwable): Boolean {
        val chain = causeChain(err)
        for (t in chain) {
            if (t is NoRouteToHostException) return true
            val msg = t.message?.lowercase().orEmpty()
            if (
                msg.contains("ehostunreach") ||
                msg.contains("enetunreach") ||
                msg.contains("host is unreachable") ||
                msg.contains("network is unreachable")
            ) {
                return true
            }
        }
        return false
    }

    private fun isInvalidHost(err: Throwable): Boolean {
        val chain = causeChain(err)
        return chain.any { it is UnknownHostException || it is IllegalArgumentException }
    }

    private fun isStreamInterrupted(err: Throwable): Boolean {
        val chain = causeChain(err)
        for (t in chain) {
            if (t is EOFException || t is ProtocolException) return true
            val msg = t.message?.lowercase().orEmpty()
            if (
                msg.contains("unexpected end of stream") ||
                msg.contains("connection reset") ||
                msg.contains("econnreset") ||
                msg.contains("broken pipe") ||
                msg.contains("epipe") ||
                msg.contains("software caused connection abort") ||
                msg.contains("econnaborted") ||
                msg.contains("socket closed")
            ) {
                return true
            }
            if (t is SocketException && msg.contains("reset")) return true
        }
        return false
    }

    /** 对单次抛出的异常进行底层信号分类。 */
    fun classifySingle(err: Throwable): MiennaLanFailureKind {
        if (err is MiennaLanException) return err.kind
        return when {
            isConnectionRefused(err) -> MiennaLanFailureKind.CONNECTION_REFUSED
            isTimeout(err) -> MiennaLanFailureKind.TIMEOUT
            isNoRoute(err) -> MiennaLanFailureKind.NO_ROUTE
            isInvalidHost(err) -> MiennaLanFailureKind.INVALID_HOST
            isStreamInterrupted(err) -> MiennaLanFailureKind.STREAM_INTERRUPTED
            else -> MiennaLanFailureKind.UNKNOWN
        }
    }

    /**
     * 结合物理 Wi-Fi 直连结果、默认路由回退结果及网络上下文，精准判定失败原因。
     * 关键边界：
     * - 物理 Wi-Fi 超时后回退手机 VPN（如 ClashMi TUN），VPN 代理端常返回 `unexpected end of stream`；
     *   此时保留物理 Wi-Fi 侧的 `TIMEOUT` 真因，不再被覆盖成让人费解的断流错误。
     * - 目标为 RFC 1918 私网 IP（不含 Tailscale 100.64/10）且手机无物理 Wi-Fi/以太网时，
     *   连接失败精准归类为 `NO_WIFI`，避免误导用户去检查电脑防火墙。
     */
    fun classify(
        primaryWifiErr: Throwable?,
        fallbackErr: Throwable?,
        host: String?,
        hasPhysicalLan: Boolean?,
    ): MiennaLanFailureKind {
        if (primaryWifiErr is MiennaLanException) return primaryWifiErr.kind
        if (fallbackErr is MiennaLanException) return fallbackErr.kind

        val isPrivateLanTarget = MiennaLanNetwork.isDirectLanHost(host)

        if (hasPhysicalLan == false && isPrivateLanTarget) {
            val fbKind = fallbackErr?.let(::classifySingle)
            if (fbKind != MiennaLanFailureKind.INVALID_HOST) {
                return MiennaLanFailureKind.NO_WIFI
            }
        }

        val wifiKind = primaryWifiErr?.let(::classifySingle)
        val fbKind = fallbackErr?.let(::classifySingle)

        if (wifiKind == MiennaLanFailureKind.CONNECTION_REFUSED || fbKind == MiennaLanFailureKind.CONNECTION_REFUSED) {
            return MiennaLanFailureKind.CONNECTION_REFUSED
        }

        if (wifiKind == MiennaLanFailureKind.TIMEOUT &&
            (
                fbKind == null || fbKind == MiennaLanFailureKind.STREAM_INTERRUPTED ||
                    fbKind == MiennaLanFailureKind.UNKNOWN
                )
        ) {
            return MiennaLanFailureKind.TIMEOUT
        }

        if (wifiKind == MiennaLanFailureKind.NO_ROUTE &&
            (
                fbKind == null || fbKind == MiennaLanFailureKind.STREAM_INTERRUPTED ||
                    fbKind == MiennaLanFailureKind.UNKNOWN
                )
        ) {
            return MiennaLanFailureKind.NO_ROUTE
        }

        return fbKind ?: wifiKind ?: MiennaLanFailureKind.UNKNOWN
    }

    /** 生成面向页内/弹窗/Toast 的完整可读中文错误文案。 */
    fun detailedMessage(kind: MiennaLanFailureKind, fallbackRaw: String? = null): String = when (kind) {
        MiennaLanFailureKind.NO_WIFI ->
            "当前未连接 Wi-Fi，无法直连电脑局域网"
        MiennaLanFailureKind.CONNECTION_REFUSED ->
            "电脑端未开启共享（或 Mienna 未运行）"
        MiennaLanFailureKind.UNAUTHORIZED ->
            "配对已失效，请在「多端同步」重新扫码配对"
        MiennaLanFailureKind.FORBIDDEN_NETWORK ->
            "电脑拒绝了该网络来源，请确认手机与电脑在同一局域网且未走代理"
        MiennaLanFailureKind.TIMEOUT ->
            "连接电脑超时，请确认电脑已开机、在同一 Wi-Fi，并检查电脑防火墙是否放行（若换了 IP 请重新扫码）"
        MiennaLanFailureKind.STREAM_INTERRUPTED ->
            "与电脑连接中断，请检查网络稳定后重试"
        MiennaLanFailureKind.NO_ROUTE ->
            "无法访问电脑局域网地址，请确认手机与电脑在同一 Wi-Fi"
        MiennaLanFailureKind.INVALID_HOST ->
            "电脑地址无效，请在「多端同步」重新扫码配对"
        MiennaLanFailureKind.SERVER_ERROR ->
            fallbackRaw?.takeIf { it.isNotBlank() } ?: "电脑端返回异常"
        MiennaLanFailureKind.UNKNOWN ->
            sanitizeUnknownMessage(fallbackRaw) ?: "连接电脑失败，请确认电脑已开启共享且在同一 Wi-Fi"
    }

    /** 构造包装后的 MiennaLanException。 */
    fun toException(
        primaryWifiErr: Throwable?,
        fallbackErr: Throwable?,
        host: String?,
        hasPhysicalLan: Boolean?,
    ): MiennaLanException {
        val kind = classify(primaryWifiErr, fallbackErr, host, hasPhysicalLan)
        val cause = fallbackErr ?: primaryWifiErr
        val raw = cause?.message
        return MiennaLanException(
            kind = kind,
            message = detailedMessage(kind, raw),
            cause = cause,
        )
    }

    /** 从电脑端返回的 JSON 错误体中尽量提取可读 `message` 字段。 */
    internal fun extractServerMessage(rawBody: String?): String? {
        val trimmed = rawBody?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            val parsed = runCatching {
                lenientJson.parseToJsonElement(trimmed) as? JsonObject
            }.getOrNull()
            val msg = parsed?.get("message")?.jsonPrimitive?.contentOrNull?.trim()
            if (!msg.isNullOrEmpty()) return msg
        }
        // 非 JSON 且本身就是短文本（排除 HTML 页面）
        if (!trimmed.startsWith("<") && trimmed.length <= 120 && !trimmed.contains('\n')) {
            return trimmed
        }
        return null
    }

    /** 统一构造 HTTP 非 2xx 错误（处理 401/403/JSON 业务消息）。 */
    fun httpError(
        code: Int,
        rawBody: String? = null,
        actionLabel: String? = null,
    ): MiennaLanException = when (code) {
        401 -> MiennaLanException(
            kind = MiennaLanFailureKind.UNAUTHORIZED,
            message = detailedMessage(MiennaLanFailureKind.UNAUTHORIZED),
        )
        403 -> MiennaLanException(
            kind = MiennaLanFailureKind.FORBIDDEN_NETWORK,
            message = detailedMessage(MiennaLanFailureKind.FORBIDDEN_NETWORK),
        )
        else -> {
            val serverMsg = extractServerMessage(rawBody)
            val msg = when {
                !serverMsg.isNullOrBlank() -> serverMsg
                !actionLabel.isNullOrBlank() -> "${actionLabel}失败（HTTP $code）"
                else -> "电脑端返回异常（HTTP $code）"
            }
            MiennaLanException(
                kind = MiennaLanFailureKind.SERVER_ERROR,
                message = msg,
            )
        }
    }

    /** 将任意局域网操作异常转换为面向用户的中文提示（已有中文业务异常则保留原文）。 */
    fun toUserMessage(err: Throwable, host: String? = null, hasPhysicalLan: Boolean? = null): String {
        if (err is MiennaLanException) return err.message
        val raw = err.message?.trim().orEmpty()
        // 保留应用层已经写好的中文提示（如「请先配置 Mienna 地址与配对密钥」）
        if (raw.isNotEmpty() && containsCjk(raw) && !raw.contains("HTTP 401")) {
            return raw
        }
        val kind = classify(
            primaryWifiErr = null,
            fallbackErr = err,
            host = host,
            hasPhysicalLan = hasPhysicalLan,
        )
        return detailedMessage(kind, raw)
    }

    /** 统一将 WebDAV 网络/鉴权异常转为简明中文提示。 */
    fun classifyWebdavError(err: Throwable): String {
        val raw = err.message?.trim().orEmpty()
        val lower = raw.lowercase()
        return when {
            lower.contains("http 401") || lower.contains("http 403") ->
                "WebDAV 账号或密码验证失败，请核对凭据"
            lower.contains("http 404") ->
                "WebDAV 目标目录不存在，请检查目录路径"
            lower.contains("http 507") ->
                "WebDAV 存储空间已满"
            raw.isNotEmpty() && containsCjk(raw) -> raw
            isTimeout(err) -> "连接 WebDAV 服务器超时，请检查网络或地址"
            isInvalidHost(err) -> "无法解析 WebDAV 服务器地址，请检查链接"
            isConnectionRefused(err) || isNoRoute(err) -> "无法连接 WebDAV 服务器，请检查地址与网络"
            isStreamInterrupted(err) -> "与 WebDAV 服务器连接中断，请重试"
            else -> "WebDAV 同步失败，请检查地址、凭据与网络"
        }
    }

    private fun containsCjk(text: String): Boolean =
        text.any { ch -> ch in '\u4E00'..'\u9FFF' }

    private fun sanitizeUnknownMessage(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        // 如果本身已是中文提示则直接返回；否则不把裸英文异常/截断 URL 直接暴露给用户
        return if (containsCjk(trimmed)) trimmed else null
    }

    /**
     * 统一执行局域网请求（物理 Wi-Fi 直连优先 + 默认路由回退），并保证失败时不掩盖真实根因：
     * - 物理 Wi-Fi 收到任何 HTTP 响应（包括 401/403/500）立即返回，不再多走一轮默认路由；
     * - 物理 Wi-Fi 明确收到 `ECONNREFUSED`（TCP RST）立即抛出 `CONNECTION_REFUSED`，不再白等 VPN 回退；
     * - 物理 Wi-Fi 超时后回退默认路由仍失败时，综合两次异常，避免 VPN 的 `unexpected end of stream` 覆盖真实超时；
     * - 请求被取消时原样抛出，绝不伪造网络错误。
     */
    fun executeWithLanFallback(
        req: Request,
        defaultClient: OkHttpClient,
        wifiClientProvider: (() -> OkHttpClient?)?,
        isCallCanceled: () -> Boolean = { false },
    ): Response {
        val host = req.url.host
        val isPrivateLanTarget = MiennaLanNetwork.isDirectLanHost(host)
        val wifiClient = if (isPrivateLanTarget) wifiClientProvider?.invoke() else null
        val hasPhysicalLan: Boolean? = when {
            !isPrivateLanTarget -> null
            wifiClientProvider == null -> null
            else -> wifiClient != null
        }

        var wifiErr: IOException? = null
        if (wifiClient != null) {
            if (isCallCanceled()) throw IOException("Canceled")
            try {
                return wifiClient.newCall(req).execute()
            } catch (err: IOException) {
                if (isCanceled(err, isCallCanceled())) throw err
                // 收到明确 ECONNREFUSED（TCP RST）说明物理链路已直达目标主机，只是端口未监听，无需回退 VPN
                if (isConnectionRefused(err)) {
                    throw toException(
                        primaryWifiErr = err,
                        fallbackErr = null,
                        host = host,
                        hasPhysicalLan = true,
                    )
                }
                wifiErr = err
                logcat(LogPriority.DEBUG, err) {
                    "Wi-Fi 物理网卡直连 $host 失败，回退默认路由重试"
                }
            }
        }

        if (isCallCanceled()) throw IOException("Canceled")
        return try {
            defaultClient.newCall(req).execute()
        } catch (fallbackErr: IOException) {
            if (isCanceled(fallbackErr, isCallCanceled())) throw fallbackErr
            throw toException(
                primaryWifiErr = wifiErr,
                fallbackErr = fallbackErr,
                host = host,
                hasPhysicalLan = hasPhysicalLan,
            )
        }
    }
}
