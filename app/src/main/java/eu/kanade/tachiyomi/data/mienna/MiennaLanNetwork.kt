package eu.kanade.tachiyomi.data.mienna

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicReference

/**
 * 手机端局域网网卡候选（纯数据模型，便于单元测试覆盖 Clash TUN / 蜂窝网 / 多网卡场景）。
 */
internal data class LanInterfaceCandidate(
    val name: String,
    val ip: String,
    val prefixLength: Int = 24,
)

/**
 * Mienna 局域网网络工具：
 * 1. 探测本机真实局域网 IPv4（优先 Wi-Fi / 有线，排除 Clash TUN / 198.18.0.0/15 / 蜂窝移动网 `rmnet*`）；
 * 2. 针对 RFC 1918 私网目标优先绑定物理 Wi-Fi / 以太网 `Network.socketFactory` 并禁用 HTTP 代理，
 *    使手机在开启 Clash TUN（甚至全局模式）时仍能直连电脑端 Mienna，若系统禁止绕过 VPN 则自动回退默认网络。
 */
object MiennaLanNetwork {

    /** 解析 IPv4 字符串为 4 字节数组，格式非法返回 null。 */
    internal fun parseIpv4Octets(host: String): IntArray? {
        val cleaned = host.trim().removeSurrounding("[", "]")
        val parts = cleaned.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            val v = part.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    /** RFC 2544 基准测试网段 198.18.0.0/15，Clash / Mihomo / sing-box TUN 默认网卡与 Fake-IP 常用该网段。 */
    internal fun isBenchmarkOrFakeTunIp(octets: IntArray): Boolean {
        return octets[0] == 198 && (octets[1] == 18 || octets[1] == 19)
    }

    /** CGNAT 100.64.0.0/10（常见于 Tailscale 等组网虚拟网卡，需走对应 VPN 而非强绑 Wi-Fi）。 */
    internal fun isCgnatIp(octets: IntArray): Boolean {
        return octets[0] == 100 && (octets[1] and 0b1100_0000) == 64
    }

    /** RFC 1918 私网地址：192.168.0.0/16、10.0.0.0/8、172.16.0.0/12。 */
    internal fun isRfc1918PrivateIp(octets: IntArray): Boolean {
        return (octets[0] == 192 && octets[1] == 168) ||
            octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31)
    }

    /**
     * 判断目标主机是否属于局域网直连私网地址（适合尝试绕过手机 Clash TUN 与 HTTP 代理）。
     * 注意：刻意不包含 Tailscale `100.64.0.0/10` 与公网域名/IP，避免影响 VPN 组网和云同步。
     */
    fun isDirectLanHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val octets = parseIpv4Octets(host) ?: return false
        return isRfc1918PrivateIp(octets)
    }

    internal fun isUsableLanIpv4(ip: String): Boolean {
        val o = parseIpv4Octets(ip) ?: return false
        if (o[0] == 0 || o[0] == 127) return false
        if (o[0] == 169 && o[1] == 254) return false // APIPA link-local
        if (o[0] in 224..255) return false // multicast / reserved / broadcast
        if (isBenchmarkOrFakeTunIp(o)) return false
        return true
    }

    internal fun isVirtualOrTunnelInterfaceName(name: String): Boolean {
        val lower = name.trim().lowercase()
        if (lower.isEmpty()) return false
        val prefixes = listOf(
            "tun",
            "utun",
            "tap",
            "wg",
            "ppp",
            "tailscale",
            "zt",
            "veth",
            "docker",
            "mihomo",
            "clash",
            "sing",
            "vpn",
            "dummy",
            "lo",
            "ipsec",
            "sit",
            "gre",
        )
        return prefixes.any { lower.startsWith(it) } ||
            lower.contains("tun") ||
            lower.contains("vpn") ||
            lower.contains("mihomo") ||
            lower.contains("clash")
    }

    internal fun isCellularInterfaceName(name: String): Boolean {
        val lower = name.trim().lowercase()
        val prefixes = listOf(
            "rmnet",
            "ccmni",
            "pdp",
            "wwan",
            "ril",
            "epdg",
            "iwlan",
            "clat",
            "v4-",
            "seth_lte",
            "rmnet_data",
        )
        return prefixes.any { lower.startsWith(it) }
    }

    internal fun isPhysicalLanInterfaceName(name: String): Boolean {
        val lower = name.trim().lowercase()
        if (isVirtualOrTunnelInterfaceName(lower) || isCellularInterfaceName(lower)) return false
        val prefixes = listOf("wlan", "eth", "swlan", "ap", "rndis", "en")
        return prefixes.any { lower.startsWith(it) }
    }

    internal fun scoreCandidate(c: LanInterfaceCandidate): Int {
        val octets = parseIpv4Octets(c.ip) ?: return Int.MIN_VALUE
        val isVirtual = isVirtualOrTunnelInterfaceName(c.name)
        val isCellular = isCellularInterfaceName(c.name)
        val isPointToPoint = c.prefixLength in 30..32
        val isPhysical = !isVirtual && !isCellular && !isPointToPoint

        var score = 0
        if (isPhysical) {
            score += 1000
            val lower = c.name.trim().lowercase()
            score += when {
                lower.startsWith("wlan") -> 300
                lower.startsWith("eth") -> 260
                lower.startsWith("swlan") || lower.startsWith("ap") || lower.startsWith("rndis") -> 220
                else -> 100
            }
        } else {
            score -= 500
            if (isCellular) score -= 400
            if (isVirtual) score -= 300
            if (isPointToPoint) score -= 200
        }

        score += when {
            octets[0] == 192 && octets[1] == 168 -> 150
            octets[0] == 10 -> 120
            octets[0] == 172 && octets[1] in 16..31 -> 100
            isCgnatIp(octets) -> 40
            else -> 20
        }

        return score
    }

    /** 从一组网卡候选中按局域网可达性选出最佳 IPv4；无物理局域网时允许回退至 Tailscale 等非蜂窝组网地址。 */
    internal fun selectPreferredLanIp(candidates: List<LanInterfaceCandidate>): String? {
        val usable = candidates.filter { isUsableLanIpv4(it.ip) }
        if (usable.isEmpty()) return null

        val ranked = usable
            .map { candidate ->
                val isNonPhysical = isVirtualOrTunnelInterfaceName(candidate.name) ||
                    isCellularInterfaceName(candidate.name) ||
                    candidate.prefixLength in 30..32
                Triple(candidate, scoreCandidate(candidate), isNonPhysical)
            }
            .sortedWith(
                compareByDescending<Triple<LanInterfaceCandidate, Int, Boolean>> { it.second }
                    .thenBy { it.first.name }
                    .thenBy { it.first.ip },
            )

        val physical = ranked.firstOrNull { !it.third }
        if (physical != null) return physical.first.ip

        // 无 Wi-Fi/有线时，排除蜂窝网内网（如 rmnet_data5 10.x），优先允许 Tailscale(100.64/10) 等可互通地址
        val nonCellular = ranked.firstOrNull { !isCellularInterfaceName(it.first.name) }
        return (nonCellular ?: ranked.first()).first.ip
    }

    /** 探测手机当前首选局域网 IPv4（过滤 Clash TUN / 198.18.0.0/15 / 蜂窝移动网 `rmnet*`）。 */
    fun detectLocalLanIp(): String {
        val candidates = mutableListOf<LanInterfaceCandidate>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in interfaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                val ifName = iface.name.orEmpty()
                val ifaceAddrs = runCatching { iface.interfaceAddresses }.getOrNull()
                if (!ifaceAddrs.isNullOrEmpty()) {
                    for (ifAddr in ifaceAddrs) {
                        val addr = ifAddr.address
                        if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                        val ip = addr.hostAddress ?: continue
                        val prefix = ifAddr.networkPrefixLength.toInt().coerceIn(0, 32)
                        candidates += LanInterfaceCandidate(name = ifName, ip = ip, prefixLength = prefix)
                    }
                } else {
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                        val ip = addr.hostAddress ?: continue
                        candidates += LanInterfaceCandidate(name = ifName, ip = ip, prefixLength = 24)
                    }
                }
            }
        }
        return selectPreferredLanIp(candidates) ?: "127.0.0.1"
    }

    /**
     * 局域网直连 ProxySelector：对 RFC 1918 私网目标强制直连（绕过 Wi-Fi HTTP 代理），
     * 其余公网目标保留系统默认代理策略（不影响云同步与 WebDAV）。
     */
    fun createLanBypassProxySelector(
        delegate: ProxySelector? = ProxySelector.getDefault(),
    ): ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): MutableList<Proxy> {
            val host = uri?.host
            if (isDirectLanHost(host)) {
                return mutableListOf(Proxy.NO_PROXY)
            }
            return delegate?.select(uri)?.toMutableList() ?: mutableListOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            if (!isDirectLanHost(uri?.host)) {
                delegate?.connectFailed(uri, sa, ioe)
            }
        }
    }

    /**
     * 查找当前在线的物理局域网 `Network`（Wi-Fi 优先，其次以太网），严格排除 `TRANSPORT_VPN`。
     */
    @Suppress("DEPRECATION")
    fun findPhysicalLanNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return null
        var ethernetFallback: Network? = null
        for (network in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return network
            }
            if (ethernetFallback == null && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                ethernetFallback = network
            }
        }
        return ethernetFallback
    }

    /**
     * 为局域网请求按需提供绑定到物理 Wi-Fi/以太网 `Network.socketFactory` 的 OkHttpClient，
     * 复用指定 `baseClient` 的连接池与拦截器，并在 Wi-Fi 网络句柄变化时自动刷新缓存。
     */
    class LanDirectClientHolder(
        private val context: Context,
        private val baseClient: OkHttpClient,
    ) {
        private val cachedWifiClient = AtomicReference<Pair<Network, OkHttpClient>?>(null)

        fun getWifiDirectClient(): OkHttpClient? {
            val wifiNetwork = findPhysicalLanNetwork(context) ?: run {
                cachedWifiClient.set(null)
                return null
            }
            val current = cachedWifiClient.get()
            if (current != null && current.first == wifiNetwork) {
                return current.second
            }
            val bound = runCatching {
                baseClient.newBuilder()
                    .socketFactory(wifiNetwork.socketFactory)
                    .proxy(Proxy.NO_PROXY)
                    .build()
            }.onFailure { err ->
                logcat(LogPriority.DEBUG, err) { "构建 Wi-Fi 直连 OkHttpClient 失败，将回退默认路由" }
            }.getOrNull() ?: return null
            cachedWifiClient.set(wifiNetwork to bound)
            return bound
        }
    }
}
