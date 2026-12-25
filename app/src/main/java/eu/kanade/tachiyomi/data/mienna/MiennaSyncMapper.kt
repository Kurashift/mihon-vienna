package eu.kanade.tachiyomi.data.mienna

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import tachiyomi.domain.manga.model.Manga
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class RemoteCoverDecision {
    APPLY,
    RESET,
    SKIP,
}

data class MiennaIdentity(
    val syncUid: String,
    val relPath: String,
)

/**
 * 内存级身份缓存：在浏览 `MiennaLanSource` 时记录 PC 端整型 ID 到 `(sync_uid, rel_path)` 的映射，
 * 让尚未入库 `memo` 的作品/篇目也能在双向同步时即时精确认领。
 */
object MiennaIdentityCache {
    private val workIdentities = ConcurrentHashMap<Long, MiennaIdentity>()
    private val chapterIdentities = ConcurrentHashMap<Long, MiennaIdentity>()

    fun recordWork(workId: Long, syncUid: String, relPath: String) {
        if (syncUid.isNotBlank() || relPath.isNotBlank()) {
            workIdentities[workId] = MiennaIdentity(syncUid.trim(), MiennaSyncMapper.normalizeRelPath(relPath))
        }
    }

    fun recordChapter(chapterId: Long, syncUid: String, relPath: String) {
        if (syncUid.isNotBlank() || relPath.isNotBlank()) {
            chapterIdentities[chapterId] = MiennaIdentity(syncUid.trim(), MiennaSyncMapper.normalizeRelPath(relPath))
        }
    }

    fun getWork(workId: Long): MiennaIdentity? = workIdentities[workId]

    fun getChapter(chapterId: Long): MiennaIdentity? = chapterIdentities[chapterId]
}

data class LocalChapterSnapshot(
    val read: Boolean,
    val lastPageRead: Long,
    val totalPages: Long,
    val translatedName: String?,
    val lastReadAtMs: Long,
    val updatedAtMs: Long,
    val bookmark: Boolean = false,
    val historyHidden: Boolean = false,
    val explicitUnread: Boolean = false,
    val historyVisibilityUpdatedAtMs: Long = 0L,
)

data class ChapterMergeDecision(
    val read: Boolean?,
    val lastPageRead: Long?,
    val totalPages: Long?,
    val translatedName: String?,
    val markedReadAt: Long?,
    val historyLastReadAt: Long?,
    val bookmark: Boolean? = null,
    val hideHistory: Boolean = false,
) {
    val hasChanges: Boolean
        get() = read != null ||
            lastPageRead != null ||
            totalPages != null ||
            translatedName != null ||
            markedReadAt != null ||
            historyLastReadAt != null ||
            bookmark != null ||
            hideHistory
}

/**
 * Mihon Vienna ↔ Mienna PC 同步数据换算与确定性冲突消解（纯逻辑，便于单元测试）。
 */
object MiennaSyncMapper {

    const val MEMO_KEY_SYNC_UID = "mienna_sync_uid"
    const val MEMO_KEY_REL_PATH = "mienna_rel_path"
    const val MEMO_KEY_CUSTOM_COVER_AT = "mienna_custom_cover_at"
    const val MEMO_KEY_CUSTOM_COVER_RESET_AT = "mienna_custom_cover_reset_at"
    const val MEMO_KEY_CUSTOM_COVER_HASH = "mienna_custom_cover_hash"
    const val MEMO_KEY_COVER_CHAPTER_REL = "mienna_cover_chapter_rel"
    const val MEMO_KEY_COVER_PAGE_INDEX = "mienna_cover_page_index"
    const val MEMO_KEY_CHAPTER_PREFS_AT = "mienna_chapter_prefs_at"
    const val MEMO_KEY_CUSTOM_ORDER_AT = "mienna_custom_order_at"

    /** 云中继消费指纹协议版本前缀：升级精准历史口径与 pageCount 透传后自动触发一次对端包重消费。 */
    const val CLOUD_DIGEST_PROTOCOL_PREFIX = "v2e:"

    private val WORK_URL_REGEX = Regex("""^/api/v1/works/(\d+)$""")
    private val CHAPTER_URL_REGEX = Regex("""^/api/v1/chapters/(\d+)$""")

    fun normalizeRelPath(raw: String): String {
        return raw.trim()
            .replace('\\', '/')
            .trim('/')
    }

    /**
     * Mihon SQLite 触发器写入的 `last_modified_at` / `favorite_modified_at` 是秒级 Unix 时间戳，
     * 而 `history.lastRead`、`marked_read_at` 与 Mienna PC 全链路都是毫秒级。
     */
    fun normalizeToMillis(rawTimestamp: Long): Long {
        if (rawTimestamp <= 0L) return 0L
        return if (rawTimestamp < 10_000_000_000L) rawTimestamp * 1000L else rawTimestamp
    }

    fun extractMiennaWorkId(mangaUrl: String): Long? {
        return WORK_URL_REGEX.matchEntire(mangaUrl.trim())?.groupValues?.get(1)?.toLongOrNull()
    }

    fun extractMiennaChapterId(chapterUrl: String): Long? {
        return CHAPTER_URL_REGEX.matchEntire(chapterUrl.trim())?.groupValues?.get(1)?.toLongOrNull()
    }

    /**
     * Mihon Vienna `last_page_read` 是 1-based（0=未读，1=看过第1页，totalPages=读完），
     * Mienna PC `read_page` 是 0-based（0..page_count-1）。
     */
    fun mihonToMiennaReadPage(
        read: Boolean,
        lastPageRead: Long,
        totalPages: Long,
    ): Long {
        if (read) {
            val upper = if (totalPages > 0L) totalPages - 1L else (lastPageRead - 1L)
            return upper.coerceAtLeast(0L)
        }
        return if (lastPageRead > 0L) {
            (lastPageRead - 1L).coerceAtLeast(0L)
        } else {
            0L
        }
    }

    /**
     * 将 Mienna PC 的 0-based 进度换算回 Mihon Vienna 1-based `lastPageRead`。
     */
    fun miennaToMihonLastPageRead(
        serverReadPage: Long,
        serverIsRead: Boolean,
        serverPageCount: Long,
        serverLastReadAt: Long?,
        localTotalPages: Long,
        serverLastOpenedAt: Long? = null,
    ): Long {
        val effectiveTotal = when {
            localTotalPages > 0L -> localTotalPages
            serverPageCount > 0L -> serverPageCount
            else -> 0L
        }
        if (serverIsRead) {
            return if (effectiveTotal > 0L) effectiveTotal else (serverReadPage + 1L).coerceAtLeast(1L)
        }
        // 仅在真正翻页或存在有效阅读进度时才映射为 1-based 页码；
        // 仅有打开时间戳（readPage == 0 && lastReadAt == null）绝不强标为「在读第 1 页」。
        val hasProgress = serverReadPage > 0L || (serverLastReadAt != null && serverLastReadAt > 0L)
        if (!hasProgress) return 0L
        val converted = (serverReadPage + 1L).coerceAtLeast(1L)
        return if (effectiveTotal > 0L) converted.coerceAtMost(effectiveTotal) else converted
    }

    /**
     * 计算电脑端 `ServerChapterSnapshot` 回写到手机端 `Chapter` 的变更计划。
     * 规则与 Mienna PC `crates/mienna-core/src/sync/mod.rs` 对称：
     * 1. 译名：非空优先 + LWW，空值绝不抹除手机已有译名；
     * 2. 阅读状态：`is_read = true` 优先防进度倒退；
     * 3. 历史时间：统一取 `max(last_read_at, last_opened_at)`，覆盖仅打开第 1 页与已读复读场景，
     *    同时尊重远端更新的历史隐藏墓碑。
     */
    fun resolveChapterMerge(
        local: LocalChapterSnapshot,
        server: ServerChapterSnapshot,
        nowMs: Long = System.currentTimeMillis(),
    ): ChapterMergeDecision? {
        if (server.deletedAt != null) return null

        val serverUpdatedAt = clampRemoteTs(server.updatedAt, nowMs)
        val localTrans = local.translatedName?.trim()?.takeIf { it.isNotEmpty() }
        val serverTrans = server.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        val nextTranslatedName = when {
            serverTrans == null -> null
            localTrans == null -> serverTrans
            serverTrans != localTrans && serverUpdatedAt > local.updatedAtMs -> serverTrans
            else -> null
        }

        val serverLastReadAt = server.lastReadAt?.let { clampRemoteTs(it, nowMs) } ?: 0L
        val serverLastOpenedAt = server.lastOpenedAt?.let { clampRemoteTs(it, nowMs) } ?: 0L
        val serverActivityAt = maxOf(serverLastReadAt, serverLastOpenedAt)
        val serverLastPage1Based = miennaToMihonLastPageRead(
            serverReadPage = server.readPage,
            serverIsRead = server.isRead,
            serverPageCount = server.pageCount,
            serverLastReadAt = serverLastReadAt.takeIf { it > 0L },
            localTotalPages = local.totalPages,
            serverLastOpenedAt = serverLastOpenedAt.takeIf { it > 0L },
        )
        // 对称 PC 端 `crates/mienna-core/src/sync/mod.rs`：
        // - `serverActivityAt` 继续用于更新历史排序时间，覆盖仅打开看一眼与已读复读场景；
        // - 决定未读 `lastPageRead` 胜负时区分「真实翻页时间」与「仅打开未翻页时间」：
        //   本机无页码（lastPageRead == 0）或对端无翻页（lastReadAt == 0 && page == 0）时，不以打开时间压倒对端真实页码。
        val serverProgressTs = when {
            serverLastReadAt > 0L -> serverLastReadAt
            serverLastPage1Based > 0L -> serverLastOpenedAt
            else -> 0L
        }
        val localProgressTs = if (local.lastPageRead > 0L) local.lastReadAtMs else 0L

        val clampedHistoryVisUpdatedAt = clampRemoteTs(server.historyVisibilityUpdatedAt, nowMs)
        val remoteHistoryHidden = server.historyHiddenAt != null &&
            clampedHistoryVisUpdatedAt > maxOf(local.lastReadAtMs, serverActivityAt)
        // H4 修复：本地已隐藏历史时，普通同步的 lastOpenedAt / lastReadAt 不得将其复活；
        // 仅当远端具备明确晚于本地隐藏边界（maxOf(lastReadAtMs, historyVisibilityUpdatedAtMs)）的可见时间戳且自身未隐藏时，才允许恢复显示。
        val localHideBoundary = maxOf(local.lastReadAtMs, local.historyVisibilityUpdatedAtMs)
        val allowHistoryUpdate = !remoteHistoryHidden &&
            serverActivityAt > local.lastReadAtMs &&
            (!local.historyHidden || (server.historyHiddenAt == null && clampedHistoryVisUpdatedAt > localHideBoundary))

        var nextRead: Boolean? = null
        var nextLastPageRead: Long? = null
        var nextMarkedReadAt: Long? = null
        var nextHistoryLastReadAt: Long? = null

        if (local.explicitUnread) {
            // 永久阅读账本中存在更高版本的显式未读指令（state_version > 0 && !completed），
            // 绝不允许对端旧的 is_read = true 覆写回已读。
            if (local.read) {
                nextRead = false
                if (local.lastPageRead != 0L) nextLastPageRead = 0L
                nextMarkedReadAt = 0L
            } else if (!server.isRead) {
                val takeServerProgress = when {
                    serverLastPage1Based == 0L && local.lastPageRead > 0L -> false
                    serverProgressTs > localProgressTs -> serverLastPage1Based > 0L
                    serverProgressTs == localProgressTs -> serverLastPage1Based > local.lastPageRead
                    else -> false
                }
                if (takeServerProgress && serverLastPage1Based != local.lastPageRead) {
                    nextLastPageRead = serverLastPage1Based
                }
                if (allowHistoryUpdate) {
                    nextHistoryLastReadAt = serverActivityAt
                }
            }
        } else if (server.isRead && !local.read) {
            nextRead = true
            if (serverLastPage1Based != local.lastPageRead) {
                nextLastPageRead = serverLastPage1Based
            }
            val markedTs = (server.markedReadAt ?: serverActivityAt.takeIf { it > 0L } ?: serverUpdatedAt)
                .coerceAtLeast(0L)
            if (markedTs > 0L) {
                nextMarkedReadAt = markedTs
            }
            // 仅当对端确实有真实阅读/打开时间（serverActivityAt > 0）时才写入手机阅读历史；
            // 纯手动标已读（lastReadAt == null && lastOpenedAt == null）绝不拿 updatedAt 伪造阅读历史！
            if (serverActivityAt > 0L && allowHistoryUpdate) {
                nextHistoryLastReadAt = serverActivityAt
            }
        } else if (server.isRead && local.read) {
            // 已读重看：远端有更新的阅读/打开时间且未被隐藏，同步刷新手机端历史排序时间
            if (allowHistoryUpdate) {
                nextHistoryLastReadAt = serverActivityAt
            }
        } else if (!local.read && !server.isRead) {
            val takeServerProgress = when {
                serverLastPage1Based == 0L && local.lastPageRead > 0L -> false
                serverProgressTs > localProgressTs -> serverLastPage1Based > 0L
                serverProgressTs == localProgressTs -> serverLastPage1Based > local.lastPageRead
                else -> false
            }
            if (takeServerProgress && serverLastPage1Based != local.lastPageRead) {
                nextLastPageRead = serverLastPage1Based
            }
            if (allowHistoryUpdate) {
                nextHistoryLastReadAt = serverActivityAt
            }
        }

        val hideHistory = remoteHistoryHidden && !local.historyHidden && local.lastReadAtMs > 0L

        val nextTotalPages = if (local.totalPages <= 0L && server.pageCount > 0L) {
            server.pageCount
        } else {
            null
        }

        val nextBookmark = if (
            server.bookmark != local.bookmark &&
            (server.bookmarkUpdatedAt > local.updatedAtMs || (server.bookmark && !local.bookmark))
        ) {
            server.bookmark
        } else {
            null
        }

        val decision = ChapterMergeDecision(
            read = nextRead,
            lastPageRead = nextLastPageRead,
            totalPages = nextTotalPages,
            translatedName = nextTranslatedName,
            markedReadAt = nextMarkedReadAt,
            historyLastReadAt = nextHistoryLastReadAt,
            bookmark = nextBookmark,
            hideHistory = hideHistory,
        )
        return decision.takeIf { it.hasChanges }
    }

    const val MAX_FUTURE_SKEW_MS = 5L * 60L * 1000L

    /** 钳位异常超前时间戳，防止单台系统时钟错误的设备锁死 LWW。 */
    fun clampRemoteTs(ts: Long, nowMs: Long = System.currentTimeMillis()): Long {
        return if (ts > nowMs + MAX_FUTURE_SKEW_MS) nowMs else ts
    }

    /**
     * 计算补齐远端阅读时长差值时应写入的 `last_read` 时间戳：
     * - 无正向差值、条目已隐藏、或本机无可见历史时间时返回 `null`（绝不复活隐藏历史或用当前时间伪造新历史）；
     * - 仅当本机已有可见历史时保留其原始 `localLastReadAt`，避免把旧作品顶到历史列表最前。
     */
    fun resolveDurationSyncReadAt(
        localLastReadAt: Long,
        localHidden: Boolean,
        remoteDurationDeltaMs: Long,
    ): Long? {
        if (remoteDurationDeltaMs <= 0L || localHidden || localLastReadAt <= 0L) {
            return null
        }
        return localLastReadAt
    }

    /**
     * 汇总单章的远端阅读时长桶，防止 `mihon-tachibk` / `mihon-ledger` / `mihon-vienna-*`
     * 等全量累积桶被重复叠加引发 2x/4x/6x 正反馈膨胀：
     * - 所有 `mihon-*` 桶均为手机侧累计总时长快照，取 MAX 而非 SUM；
     * - 非 `mihon-*`（电脑端）桶按设备累加；
     * - 最终取两者 MAX（跨设备递增时长由永久阅读账本 `reading_ledger.read_duration` 幂等承载）。
     */
    fun computeRemoteDurationTotal(buckets: List<Pair<String, Long>>): Long {
        var maxMihon = 0L
        var sumNonMihon = 0L
        for ((rawClientId, rawMs) in buckets) {
            val ms = rawMs.coerceAtLeast(0L)
            if (ms <= 0L) continue
            val cid = rawClientId.trim().lowercase()
            if (cid.startsWith("mihon-")) {
                if (ms > maxMihon) maxMihon = ms
            } else {
                sumNonMihon += ms
            }
        }
        return maxOf(maxMihon, sumNonMihon)
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(64)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    fun gzipCompress(plain: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(plain) }
        return out.toByteArray()
    }

    fun gzipDecompress(raw: ByteArray): ByteArray {
        return if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
        } else {
            raw
        }
    }

    fun sanitizeFilename(raw: String): String {
        return raw.map { ch ->
            if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_'
        }.joinToString("")
    }

    fun extractWebdavJsonGzFilenames(xml: String): List<String> {
        val result = LinkedHashSet<String>()
        val lower = xml.lowercase()
        var cursor = 0
        while (true) {
            val relStart = lower.indexOf("href>", cursor)
            if (relStart < 0) break
            val contentStart = relStart + 5
            val contentEnd = lower.indexOf("</", contentStart)
            if (contentEnd < 0) break
            val href = xml.substring(contentStart, contentEnd).trim().trimEnd('/')
            val fname = href.substringAfterLast('/')
            if (fname.endsWith(".json.gz") && !fname.contains("..")) {
                result.add(fname)
            }
            cursor = contentEnd + 2
        }
        return result.toList()
    }

    fun readMemoString(memo: JsonObject, key: String): String? {
        return memo[key]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun readMemoLong(memo: JsonObject, key: String): Long? {
        return readMemoString(memo, key)?.toLongOrNull()
    }

    /**
     * 严格判定作品是否拥有「用户显式设定的自定义主封面」：
     * 仅在 `memo` 中带 `mienna_custom_cover_at > 0`（由 `editCover` 或同步写入）或
     * `CoverCache` 中存在独立自定义封面文件时返回 `true`，
     * 彻底屏蔽 `LocalSource.kt` 扫描全库自动生成的 `cover.jpg`，也绝不将显式重置墓碑误判为自定义封面。
     */
    fun isExplicitCustomCover(memo: JsonObject, hasCoverCacheCustomFile: Boolean): Boolean {
        val customAt = readMemoLong(memo, MEMO_KEY_CUSTOM_COVER_AT) ?: 0L
        return customAt > 0L || hasCoverCacheCustomFile
    }

    /** 读取作品/篇目在本地发生过「设置封面」或「还原默认封面」的最新时间戳。 */
    fun latestCoverMutationAt(memo: JsonObject): Long {
        val setAt = readMemoLong(memo, MEMO_KEY_CUSTOM_COVER_AT) ?: 0L
        val resetAt = readMemoLong(memo, MEMO_KEY_CUSTOM_COVER_RESET_AT) ?: 0L
        return maxOf(setAt, resetAt)
    }

    /**
     * 判定对端封面状态相对于本机应执行的动作（使用钳位后的 LWW 时间戳 + 哈希去重）：
     * - [RemoteCoverDecision.APPLY]：对端有更新的自定义封面（哈希或页指针）需回写；
     * - [RemoteCoverDecision.RESET]：对端显式还原了默认封面且晚于本机自定义封面时间；
     * - [RemoteCoverDecision.SKIP]：无变化、哈希已一致或本机更新。
     */
    fun resolveRemoteCoverDecision(
        localCoverAtMs: Long,
        localCoverHash: String?,
        remoteCoverAtMs: Long,
        remoteCoverHash: String?,
        remoteHasPagePointer: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): RemoteCoverDecision {
        val clampedRemoteTs = clampRemoteTs(remoteCoverAtMs, nowMs)
        if (clampedRemoteTs <= 0L) return RemoteCoverDecision.SKIP
        val cleanRemoteHash = remoteCoverHash?.trim().orEmpty()
        val hasRemote = cleanRemoteHash.length >= 16 || remoteHasPagePointer
        if (!hasRemote) {
            return if (localCoverAtMs > 0L && clampedRemoteTs > localCoverAtMs) {
                RemoteCoverDecision.RESET
            } else {
                RemoteCoverDecision.SKIP
            }
        }
        if (cleanRemoteHash.length >= 16 && cleanRemoteHash == localCoverHash?.trim()) {
            return RemoteCoverDecision.SKIP
        }
        return if (localCoverAtMs <= 0L || clampedRemoteTs > localCoverAtMs) {
            RemoteCoverDecision.APPLY
        } else {
            RemoteCoverDecision.SKIP
        }
    }

    /**
     * 判定是否应将远端自定义封面回写到本机（使用钳位后的 LWW 时间戳 + 哈希去重）。
     */
    fun shouldApplyRemoteCover(
        localCoverAtMs: Long,
        localCoverHash: String?,
        remoteCoverAtMs: Long,
        remoteCoverHash: String?,
        remoteHasPagePointer: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        return resolveRemoteCoverDecision(
            localCoverAtMs = localCoverAtMs,
            localCoverHash = localCoverHash,
            remoteCoverAtMs = remoteCoverAtMs,
            remoteCoverHash = remoteCoverHash,
            remoteHasPagePointer = remoteHasPagePointer,
            nowMs = nowMs,
        ) == RemoteCoverDecision.APPLY
    }

    /**
     * 写入自定义封面元数据（更新时间戳、内容哈希与可选的零字节页指针）到 `memo`。
     */
    fun withCustomCoverMeta(
        memo: JsonObject,
        updatedAtMs: Long,
        coverHash: String? = null,
        sourceChapterRel: String? = null,
        sourcePageIndex: Long? = null,
    ): JsonObject {
        val updated = LinkedHashMap(memo)
        updated.remove(MEMO_KEY_CUSTOM_COVER_RESET_AT)
        if (updatedAtMs > 0L) {
            updated[MEMO_KEY_CUSTOM_COVER_AT] = JsonPrimitive(updatedAtMs)
        }
        val cleanHash = coverHash?.trim().orEmpty()
        if (cleanHash.length >= 16) {
            updated[MEMO_KEY_CUSTOM_COVER_HASH] = JsonPrimitive(cleanHash)
        } else {
            updated.remove(MEMO_KEY_CUSTOM_COVER_HASH)
        }
        val cleanRel = sourceChapterRel?.let(::normalizeRelPath)?.takeIf { it.isNotEmpty() }
        if (cleanRel != null && sourcePageIndex != null && sourcePageIndex >= 0L) {
            updated[MEMO_KEY_COVER_CHAPTER_REL] = JsonPrimitive(cleanRel)
            updated[MEMO_KEY_COVER_PAGE_INDEX] = JsonPrimitive(sourcePageIndex)
        } else if (sourceChapterRel == null && sourcePageIndex != null && sourcePageIndex >= 0L) {
            updated.remove(MEMO_KEY_COVER_CHAPTER_REL)
            updated[MEMO_KEY_COVER_PAGE_INDEX] = JsonPrimitive(sourcePageIndex)
        } else {
            updated.remove(MEMO_KEY_COVER_CHAPTER_REL)
            updated.remove(MEMO_KEY_COVER_PAGE_INDEX)
        }
        return JsonObject(updated)
    }

    /**
     * 记录「显式还原默认封面」墓碑到 `memo`，清空自定义封面哈希与页指针，供跨端同步还原对端封面。
     */
    fun withCustomCoverReset(memo: JsonObject, resetAtMs: Long): JsonObject {
        val updated = LinkedHashMap(memo)
        updated.remove(MEMO_KEY_CUSTOM_COVER_AT)
        updated.remove(MEMO_KEY_CUSTOM_COVER_HASH)
        updated.remove(MEMO_KEY_COVER_CHAPTER_REL)
        updated.remove(MEMO_KEY_COVER_PAGE_INDEX)
        if (resetAtMs > 0L) {
            updated[MEMO_KEY_CUSTOM_COVER_RESET_AT] = JsonPrimitive(resetAtMs)
        }
        return JsonObject(updated)
    }

    fun withMiennaIdentity(memo: JsonObject, syncUid: String, relPath: String): JsonObject? {
        val cleanUid = syncUid.trim()
        val cleanRel = normalizeRelPath(relPath)
        val existingUid = readMemoString(memo, MEMO_KEY_SYNC_UID)
        val existingRel = readMemoString(memo, MEMO_KEY_REL_PATH)
        if (existingUid == cleanUid && existingRel == cleanRel) return null

        val updated = LinkedHashMap(memo)
        if (cleanUid.isNotEmpty()) {
            updated[MEMO_KEY_SYNC_UID] = JsonPrimitive(cleanUid)
        }
        if (cleanRel.isNotEmpty()) {
            updated[MEMO_KEY_REL_PATH] = JsonPrimitive(cleanRel)
        }
        return JsonObject(updated)
    }

    /**
     * 将 Mihon `Manga.chapterFlags` 映射为 Mienna PC 的 `(sort_mode, sort_dir, display_mode)` 三元组。
     */
    fun chapterFlagsToMiennaPrefs(chapterFlags: Long): Triple<String, String, String> {
        val sorting = Manga.normalizeChapterSorting(chapterFlags and Manga.CHAPTER_SORTING_MASK)
        val sortMode = when (sorting) {
            Manga.CHAPTER_SORTING_CUSTOM -> "custom"
            Manga.CHAPTER_SORTING_UPLOAD_DATE -> "import_date"
            else -> "alphabet"
        }
        val sortDir = if (sortMode == "custom" ||
            (chapterFlags and Manga.CHAPTER_SORT_DIR_MASK) == Manga.CHAPTER_SORT_ASC
        ) {
            "asc"
        } else {
            "desc"
        }
        val displayMode = when (chapterFlags and Manga.CHAPTER_DISPLAY_MASK) {
            Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY -> "translated_only"
            Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL -> "translated_and_original"
            Manga.CHAPTER_DISPLAY_NUMBER -> "chapter_number"
            else -> "original_only"
        }
        return Triple(sortMode, sortDir, displayMode)
    }

    /**
     * 将 Mienna PC 传回的篇目排序/显示偏好合入 `existingFlags`（严格保留未读/书签/下载等无关筛选位）。
     */
    fun applyMiennaChapterPrefsToFlags(
        existingFlags: Long,
        sortMode: String?,
        sortDir: String?,
        displayMode: String?,
    ): Long {
        var flags = existingFlags
        when (sortMode?.trim()) {
            "custom" -> {
                flags = (flags and Manga.CHAPTER_SORTING_MASK.inv()) or Manga.CHAPTER_SORTING_CUSTOM
                flags = (flags and Manga.CHAPTER_SORT_DIR_MASK.inv()) or Manga.CHAPTER_SORT_ASC
            }
            "import_date" -> {
                flags = (flags and Manga.CHAPTER_SORTING_MASK.inv()) or Manga.CHAPTER_SORTING_UPLOAD_DATE
            }
            "alphabet" -> {
                flags = (flags and Manga.CHAPTER_SORTING_MASK.inv()) or Manga.CHAPTER_SORTING_ALPHABET
            }
        }
        if (sortMode?.trim() != "custom") {
            when (sortDir?.trim()) {
                "asc" -> flags = (flags and Manga.CHAPTER_SORT_DIR_MASK.inv()) or Manga.CHAPTER_SORT_ASC
                "desc" -> flags = (flags and Manga.CHAPTER_SORT_DIR_MASK.inv()) or Manga.CHAPTER_SORT_DESC
            }
        }
        when (displayMode?.trim()) {
            "original_only" -> flags = (flags and Manga.CHAPTER_DISPLAY_MASK.inv()) or Manga.CHAPTER_DISPLAY_NAME
            "chapter_number" -> flags = (flags and Manga.CHAPTER_DISPLAY_MASK.inv()) or Manga.CHAPTER_DISPLAY_NUMBER
            "translated_and_original" ->
                flags = (flags and Manga.CHAPTER_DISPLAY_MASK.inv()) or Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL
            "translated_only" ->
                flags = (flags and Manga.CHAPTER_DISPLAY_MASK.inv()) or Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY
        }
        return flags
    }

    fun withMemoLong(memo: JsonObject, key: String, value: Long): JsonObject {
        val updated = LinkedHashMap(memo)
        updated[key] = JsonPrimitive(value)
        return JsonObject(updated)
    }
}
