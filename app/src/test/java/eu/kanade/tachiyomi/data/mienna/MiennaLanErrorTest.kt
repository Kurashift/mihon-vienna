package eu.kanade.tachiyomi.data.mienna

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class MiennaLanErrorTest {

    @Test
    fun `wifi timeout followed by vpn unexpected end of stream preserves timeout`() {
        val wifiErr = SocketTimeoutException("failed to connect to /192.168.1.109 (port 14280) after 4000ms")
        val vpnErr = IOException("unexpected end of stream on http://192.168.1.109:14280/...")

        val kind = MiennaLanError.classify(
            primaryWifiErr = wifiErr,
            fallbackErr = vpnErr,
            host = "192.168.1.109",
            hasPhysicalLan = true,
        )

        assertEquals(MiennaLanFailureKind.TIMEOUT, kind)
        val msg = MiennaLanError.detailedMessage(kind)
        assertTrue(msg.contains("超时"))
        assertFalse(msg.contains("unexpected end of stream"))
    }

    @Test
    fun `connect exception with timeout is not misclassified as connection refused`() {
        val err = ConnectException(
            "failed to connect to /192.168.1.109 (port 14280) from /192.168.1.110 (port 45123) after 4000ms: isConnected failed: ETIMEDOUT (Connection timed out)",
        )

        assertFalse(MiennaLanError.isConnectionRefused(err))
        assertEquals(MiennaLanFailureKind.TIMEOUT, MiennaLanError.classifySingle(err))
    }

    @Test
    fun `explicit econnrefused classifies as connection refused`() {
        val err =
            ConnectException("failed to connect to /192.168.1.109 (port 14280): ECONNREFUSED (Connection refused)")

        assertTrue(MiennaLanError.isConnectionRefused(err))
        assertEquals(MiennaLanFailureKind.CONNECTION_REFUSED, MiennaLanError.classifySingle(err))
    }

    @Test
    fun `private lan target without physical wifi classifies as no wifi`() {
        val kind = MiennaLanError.classify(
            primaryWifiErr = null,
            fallbackErr = SocketTimeoutException("connect timed out"),
            host = "192.168.1.109",
            hasPhysicalLan = false,
        )

        assertEquals(MiennaLanFailureKind.NO_WIFI, kind)
    }

    @Test
    fun `tailscale cgnat target without physical wifi does not misclassify as no wifi`() {
        val kind = MiennaLanError.classify(
            primaryWifiErr = null,
            fallbackErr = SocketTimeoutException("connect timed out"),
            host = "100.88.12.34",
            hasPhysicalLan = false,
        )

        assertEquals(MiennaLanFailureKind.TIMEOUT, kind)
    }

    @Test
    fun `unknown physical wifi state does not fabricate no wifi`() {
        val kind = MiennaLanError.classify(
            primaryWifiErr = null,
            fallbackErr = SocketTimeoutException("connect timed out"),
            host = "192.168.1.109",
            hasPhysicalLan = null,
        )

        assertEquals(MiennaLanFailureKind.TIMEOUT, kind)
    }

    @Test
    fun `mid-stream eof without prior wifi timeout classifies as stream interrupted`() {
        val kind = MiennaLanError.classify(
            primaryWifiErr = null,
            fallbackErr = EOFException("unexpected end of stream"),
            host = "192.168.1.109",
            hasPhysicalLan = true,
        )

        assertEquals(MiennaLanFailureKind.STREAM_INTERRUPTED, kind)
    }

    @Test
    fun `no route and invalid host classify accurately`() {
        assertEquals(
            MiennaLanFailureKind.NO_ROUTE,
            MiennaLanError.classifySingle(NoRouteToHostException("No route to host")),
        )
        assertEquals(
            MiennaLanFailureKind.INVALID_HOST,
            MiennaLanError.classifySingle(UnknownHostException("Unable to resolve host")),
        )
        assertEquals(
            MiennaLanFailureKind.STREAM_INTERRUPTED,
            MiennaLanError.classifySingle(SocketException("Connection reset by peer")),
        )
    }

    @Test
    fun `http errors extract json message and map 401 and 403`() {
        val e401 = MiennaLanError.httpError(401, """{"error":"unauthorized","message":"invalid token"}""")
        assertEquals(MiennaLanFailureKind.UNAUTHORIZED, e401.kind)
        assertTrue(e401.message.contains("重新扫码"))

        val e403 = MiennaLanError.httpError(403, """{"error":"forbidden_network"}""")
        assertEquals(MiennaLanFailureKind.FORBIDDEN_NETWORK, e403.kind)

        val e404 = MiennaLanError.httpError(404, """{"error":"not_found","message":"作品不存在或已被移走"}""")
        assertEquals(MiennaLanFailureKind.SERVER_ERROR, e404.kind)
        assertEquals("作品不存在或已被移走", e404.message)

        val e500 = MiennaLanError.httpError(500, "<html><body>Internal Error</body></html>", "获取电脑书库列表")
        assertEquals(MiennaLanFailureKind.SERVER_ERROR, e500.kind)
        assertEquals("获取电脑书库列表失败（HTTP 500）", e500.message)
    }

    @Test
    fun `cancellation detection respects coroutine cancellation and okhttp canceled`() {
        assertTrue(MiennaLanError.isCanceled(CancellationException("job canceled")))
        assertTrue(MiennaLanError.isCanceled(IOException("Canceled")))
        assertTrue(MiennaLanError.isCanceled(IOException("socket error"), callCanceled = true))
        assertFalse(MiennaLanError.isCanceled(SocketTimeoutException("timeout")))
    }

    @Test
    fun `webdav error classifier translates common network and http failures`() {
        assertTrue(MiennaLanError.classifyWebdavError(IOException("WebDAV 列举目录失败: HTTP 401")).contains("账号或密码"))
        assertTrue(MiennaLanError.classifyWebdavError(SocketTimeoutException("timeout")).contains("超时"))
        assertTrue(MiennaLanError.classifyWebdavError(UnknownHostException("dav.example.com")).contains("解析"))
    }
}
