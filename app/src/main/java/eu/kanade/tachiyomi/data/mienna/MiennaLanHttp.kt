package eu.kanade.tachiyomi.data.mienna

import android.content.Context
import android.os.Build
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.manga.GoodDoujinStore
import eu.kanade.tachiyomi.data.manga.MangaMark
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.ui.reader.loader.PageExtentProbe
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalPageOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalChapterCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.image.isChapterCoverName
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remoteAddress: InetAddress,
)

internal data class HttpResponse(
    val status: Int,
    val statusText: String,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
)

internal data class CachedPageEntry(
    val index: Int,
    val entryName: String,
    val width: Int,
    val height: Int,
)

// ============================================================
// 底层 HTTP/1.1 解析与安全校验工具
// ============================================================

internal fun readHttpRequest(input: InputStream, remote: InetAddress): HttpRequest? {
    val headerBytes = ByteArrayOutputStream()
    var state = 0
    while (headerBytes.size() < 64 * 1024) {
        val b = input.read()
        if (b == -1) return null
        headerBytes.write(b)
        state = when {
            state == 0 && b == '\r'.code -> 1
            state == 1 && b == '\n'.code -> 2
            state == 2 && b == '\r'.code -> 3
            state == 3 && b == '\n'.code -> 4
            else -> 0
        }
        if (state == 4) break
    }
    val rawHeader = headerBytes.toString(StandardCharsets.UTF_8.name())
    val lines = rawHeader.split("\r\n").filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    val parts = lines[0].split(' ')
    if (parts.size < 2) return null

    val method = parts[0].uppercase()
    val rawTarget = parts[1]
    val qIdx = rawTarget.indexOf('?')
    val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
    val query = if (qIdx >= 0) parseQuery(rawTarget.substring(qIdx + 1)) else emptyMap()

    val headers = HashMap<String, String>()
    for (line in lines.drop(1)) {
        val colon = line.indexOf(':')
        if (colon > 0) {
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
    }

    val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 256 * 1024 * 1024) ?: 0
    val body = if (contentLength > 0) {
        val buf = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val n = input.read(buf, offset, contentLength - offset)
            if (n <= 0) break
            offset += n
        }
        if (offset == contentLength) buf else buf.copyOf(offset)
    } else {
        ByteArray(0)
    }

    return HttpRequest(method, path, query, headers, body, remote)
}

internal fun writeHttpResponse(output: BufferedOutputStream, resp: HttpResponse) {
    val sb = StringBuilder()
    sb.append("HTTP/1.1 ").append(resp.status).append(' ').append(resp.statusText).append("\r\n")
    sb.append("Content-Type: ").append(resp.contentType).append("\r\n")
    sb.append("Content-Length: ").append(resp.body.size).append("\r\n")
    sb.append("Access-Control-Allow-Origin: *\r\n")
    sb.append("Access-Control-Allow-Headers: Authorization, Content-Type, Accept\r\n")
    sb.append("Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS\r\n")
    sb.append("Access-Control-Expose-Headers: X-Mienna-Rel-Path, X-Mienna-Filename\r\n")
    sb.append("Connection: close\r\n")
    for ((k, v) in resp.extraHeaders) {
        sb.append(k).append(": ").append(v).append("\r\n")
    }
    sb.append("\r\n")
    output.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
    if (resp.body.isNotEmpty()) {
        output.write(resp.body)
    }
    output.flush()
}

internal fun parseQuery(raw: String): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    for (pair in raw.split('&')) {
        if (pair.isEmpty()) continue
        val idx = pair.indexOf('=')
        val k = URLDecoder.decode(if (idx >= 0) pair.substring(0, idx) else pair, "UTF-8")
        val v = URLDecoder.decode(if (idx >= 0) pair.substring(idx + 1) else "", "UTF-8")
        if (k.isNotEmpty()) map[k] = v
    }
    return map
}

internal fun MiennaLanServer.parseJsonBody(body: ByteArray): JsonObject {
    if (body.isEmpty()) return JsonObject(emptyMap())
    return runCatching { json.parseToJsonElement(body.decodeToString()).jsonObject }
        .getOrDefault(JsonObject(emptyMap()))
}

internal fun jsonOk(element: kotlinx.serialization.json.JsonElement): HttpResponse {
    val bytes = element.toString().toByteArray(StandardCharsets.UTF_8)
    return HttpResponse(200, "OK", "application/json; charset=utf-8", bytes)
}

internal fun jsonError(status: Int, statusText: String, message: String): HttpResponse {
    val obj = buildJsonObject {
        put("error", statusText.lowercase().replace(' ', '_'))
        put("message", message)
    }
    return HttpResponse(status, statusText, "application/json; charset=utf-8", obj.toString().toByteArray())
}

internal fun phoneDeviceName(): String {
    val model = Build.MODEL?.trim().orEmpty()
    val mfg = Build.MANUFACTURER?.trim().orEmpty()
    return when {
        model.isEmpty() -> "Mihon Vienna"
        mfg.isNotEmpty() && !model.startsWith(mfg, ignoreCase = true) -> "$mfg $model"
        else -> model
    }
}

internal fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "avif" -> "image/avif"
    else -> "image/jpeg"
}
