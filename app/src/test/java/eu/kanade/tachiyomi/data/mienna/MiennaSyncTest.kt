package eu.kanade.tachiyomi.data.mienna

import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.PermanentReadingRecord
import tachiyomi.domain.history.model.mergeImportedRecord
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

class MiennaSyncTest {

    @Test
    fun `pair uri parser extracts host port token and utf8 device name`() {
        val parsed = MiennaPairUriParser.parse(
            "mienna://pair?host=192.168.1.109&port=14280&token=abcdef123456&name=%E6%88%91%E7%9A%84PC",
        )
        assertEquals(
            MiennaPairConfig(
                baseUrl = "http://192.168.1.109:14280",
                token = "abcdef123456",
                deviceName = "我的PC",
            ),
            parsed,
        )
    }

    @Test
    fun `pair uri parser falls back to default port and rejects invalid schemes`() {
        val withDefaultPort = MiennaPairUriParser.parse("mienna://pair?host=10.0.0.5&token=tok")
        assertEquals("http://10.0.0.5:14280", withDefaultPort?.baseUrl)
        assertNull(MiennaPairUriParser.parse("https://example.com/?host=10.0.0.5&token=tok"))
        assertNull(MiennaPairUriParser.parse("mienna://pair?host=10.0.0.5"))
    }

    @Test
    fun `read page converts cleanly between 1-based Mihon and 0-based Mienna`() {
        // 未读
        assertEquals(0L, MiennaSyncMapper.mihonToMiennaReadPage(read = false, lastPageRead = 0L, totalPages = 24L))
        // 在读第 1 页 (Mihon=1) -> Mienna=0
        assertEquals(0L, MiennaSyncMapper.mihonToMiennaReadPage(read = false, lastPageRead = 1L, totalPages = 24L))
        // 在读第 12 页 (Mihon=12) -> Mienna=11
        assertEquals(11L, MiennaSyncMapper.mihonToMiennaReadPage(read = false, lastPageRead = 12L, totalPages = 24L))
        // 已读 24 页 -> Mienna=23
        assertEquals(23L, MiennaSyncMapper.mihonToMiennaReadPage(read = true, lastPageRead = 24L, totalPages = 24L))

        // 反向转换
        assertEquals(
            0L,
            MiennaSyncMapper.miennaToMihonLastPageRead(
                serverReadPage = 0L,
                serverIsRead = false,
                serverPageCount = 24L,
                serverLastReadAt = null,
                localTotalPages = 24L,
            ),
        )
        assertEquals(
            12L,
            MiennaSyncMapper.miennaToMihonLastPageRead(
                serverReadPage = 11L,
                serverIsRead = false,
                serverPageCount = 24L,
                serverLastReadAt = 1_700_000_000_000L,
                localTotalPages = 24L,
            ),
        )
        assertEquals(
            24L,
            MiennaSyncMapper.miennaToMihonLastPageRead(
                serverReadPage = 23L,
                serverIsRead = true,
                serverPageCount = 24L,
                serverLastReadAt = 1_700_000_000_000L,
                localTotalPages = 24L,
            ),
        )
    }

    @Test
    fun `chapter merge promotes read state and preserves existing translation against blank server value`() {
        val local = LocalChapterSnapshot(
            read = false,
            lastPageRead = 5L,
            totalPages = 20L,
            translatedName = "已有中文译名",
            lastReadAtMs = 1_000_000L,
            updatedAtMs = 1_000_000L,
        )
        val server = ServerChapterSnapshot(
            syncUid = "ch-1",
            workSyncUid = "w-1",
            relPath = "Author/Book.cbz",
            originalTitle = "Book.cbz",
            translatedTitle = "",
            pageCount = 20L,
            readPage = 19L,
            isRead = true,
            lastReadAt = 2_000_000L,
            updatedAt = 2_000_000L,
        )

        val decision = MiennaSyncMapper.resolveChapterMerge(local, server)
        assertEquals(true, decision?.read)
        assertEquals(20L, decision?.lastPageRead)
        assertNull(decision?.translatedName)
        assertEquals(2_000_000L, decision?.markedReadAt)
    }

    @Test
    fun `chapter merge fills missing translation and prevents read regression`() {
        val localRead = LocalChapterSnapshot(
            read = true,
            lastPageRead = 20L,
            totalPages = 20L,
            translatedName = null,
            lastReadAtMs = 3_000_000L,
            updatedAtMs = 3_000_000L,
        )
        val serverUnreadWithTranslation = ServerChapterSnapshot(
            syncUid = "ch-2",
            workSyncUid = "w-1",
            relPath = "Author/Book2.cbz",
            originalTitle = "Book2.cbz",
            translatedTitle = "补全译名",
            pageCount = 20L,
            readPage = 4L,
            isRead = false,
            lastReadAt = 4_000_000L,
            updatedAt = 4_000_000L,
        )

        val decision = MiennaSyncMapper.resolveChapterMerge(localRead, serverUnreadWithTranslation)
        assertNull(decision?.read)
        assertNull(decision?.lastPageRead)
        assertEquals("补全译名", decision?.translatedName)
    }

    @Test
    fun `identity helpers parse ids and store memo cleanly`() {
        assertEquals(42L, MiennaSyncMapper.extractMiennaWorkId("/api/v1/works/42"))
        assertEquals(99L, MiennaSyncMapper.extractMiennaChapterId("/api/v1/chapters/99"))
        assertEquals(1_700_000_000_000L, MiennaSyncMapper.normalizeToMillis(1_700_000_000L))
        assertEquals(1_700_000_000_123L, MiennaSyncMapper.normalizeToMillis(1_700_000_000_123L))

        val memo = MiennaSyncMapper.withMiennaIdentity(JsonObject(emptyMap()), "uid-1", "Author\\Book.cbz")
        assertTrue(memo != null)
        assertEquals("uid-1", MiennaSyncMapper.readMemoString(memo!!, MiennaSyncMapper.MEMO_KEY_SYNC_UID))
        assertEquals("Author/Book.cbz", MiennaSyncMapper.readMemoString(memo, MiennaSyncMapper.MEMO_KEY_REL_PATH))
        assertNull(MiennaSyncMapper.withMiennaIdentity(memo, "uid-1", "Author/Book.cbz"))
    }

    @Test
    fun `webdav xml parser gzip roundtrip and sha256 work deterministically`() {
        val sampleXml = """
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/dav/MiennaSync/devices/</d:href></d:response>
              <d:response><d:href>/dav/MiennaSync/devices/mienna-pc-1.json.gz</d:href></d:response>
              <d:response><d:href>/dav/MiennaSync/devices/mihon-phone-2.json.gz</d:href></d:response>
              <d:response><d:href>/dav/MiennaSync/devices/readme.txt</d:href></d:response>
            </d:multistatus>
        """.trimIndent()
        val files = MiennaSyncMapper.extractWebdavJsonGzFilenames(sampleXml)
        assertEquals(listOf("mienna-pc-1.json.gz", "mihon-phone-2.json.gz"), files)

        val plain = "hello-mienna-sync-v2".encodeToByteArray()
        val gz = MiennaSyncMapper.gzipCompress(plain)
        assertEquals("hello-mienna-sync-v2", MiennaSyncMapper.gzipDecompress(gz).decodeToString())
        assertEquals(64, MiennaSyncMapper.sha256Hex(plain).length)
    }

    @Test
    fun `lan server private ip allowlist and constant time token guard work`() {
        assertTrue(MiennaLanServer.isPrivateOrLoopback(InetAddress.getByName("127.0.0.1")))
        assertTrue(MiennaLanServer.isPrivateOrLoopback(InetAddress.getByName("192.168.1.109")))
        assertTrue(MiennaLanServer.isPrivateOrLoopback(InetAddress.getByName("10.0.0.5")))
        assertTrue(MiennaLanServer.isPrivateOrLoopback(InetAddress.getByName("100.64.10.2")))
        assertFalse(MiennaLanServer.isPrivateOrLoopback(InetAddress.getByName("8.8.8.8")))

        assertTrue(MiennaLanServer.constantTimeEquals("abc123", "abc123"))
        assertFalse(MiennaLanServer.constantTimeEquals("abc123", "abc124"))
        assertFalse(MiennaLanServer.constantTimeEquals("", ""))
    }

    @Test
    fun `cloud relay share uri parser and passphrase derivation work deterministically`() {
        val parsed = MiennaPairUriParser.parseCloudShareUri(
            "mienna-cloud://sync?url=https%3A%2F%2Frelay.example.com%2F&pass=my-secret-pass",
        )
        assertEquals(
            MiennaCloudConfig(baseUrl = "https://relay.example.com", passphrase = "my-secret-pass"),
            parsed,
        )
        assertNull(MiennaPairUriParser.parseCloudShareUri("mienna-cloud://sync?url=https://a.com&pass=123"))
        assertNull(MiennaPairUriParser.parseCloudShareUri("mienna://pair?host=1.2.3.4&token=abc"))

        val (room1, tok1) = MiennaSyncClient.deriveCloudRoomAndToken("  my-secret-pass  ")
        val (room2, tok2) = MiennaSyncClient.deriveCloudRoomAndToken("my-secret-pass")
        assertEquals(room1, room2)
        assertEquals(tok1, tok2)
        assertEquals(24, room1.length)
        assertEquals(64, tok1.length)
        assertTrue(room1.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(tok1.all { it in '0'..'9' || it in 'a'..'f' })

        val hex64 = "a1b2c3d4".repeat(8)
        val pinned = MiennaSyncClient.parseCloudUrlAndPin("https://69.12.91.97:5015/#pin=$hex64")
        assertEquals("https://69.12.91.97:5015", pinned.baseUrl)
        assertEquals(32, pinned.certPinSha256?.size)

        val plain = MiennaSyncClient.parseCloudUrlAndPin("https://relay.example.com/")
        assertEquals("https://relay.example.com", plain.baseUrl)
        assertNull(plain.certPinSha256)

        val shareWithPin = MiennaPairUriParser.parseCloudShareUri(
            "mienna-cloud://sync?url=https%3A%2F%2F69.12.91.97%3A5015%23pin%3D$hex64&pass=my-pass",
        )
        assertEquals("https://69.12.91.97:5015#pin=$hex64", shareWithPin?.baseUrl)
    }

    @Test
    fun `chapter merge syncs reread timestamp, first-page open, and history hide tombstone`() {
        // 1) 已读重看：远端 lastOpenedAt 更新应推进手机历史时间
        val localRead = LocalChapterSnapshot(
            read = true,
            lastPageRead = 24L,
            totalPages = 24L,
            translatedName = null,
            lastReadAtMs = 1_000_000L,
            updatedAtMs = 1_000_000L,
        )
        val serverReread = ServerChapterSnapshot(
            syncUid = "ch-reread",
            workSyncUid = "w-1",
            relPath = "A/B.cbz",
            originalTitle = "B.cbz",
            pageCount = 24L,
            readPage = 23L,
            isRead = true,
            lastReadAt = 1_000_000L,
            lastOpenedAt = 2_500_000L,
            updatedAt = 2_500_000L,
        )
        val rereadDecision = MiennaSyncMapper.resolveChapterMerge(localRead, serverReread)
        assertEquals(2_500_000L, rereadDecision?.historyLastReadAt)
        assertFalse(rereadDecision?.hideHistory ?: true)

        // 2) 仅打开第 1 页（readPage=0，lastReadAt=null，但 lastOpenedAt 较新）：
        // 同步打开历史时间，但绝不强标为「在读第 1 页」（lastPageRead 保持 0 / null）
        val localUnread = LocalChapterSnapshot(
            read = false,
            lastPageRead = 0L,
            totalPages = 20L,
            translatedName = null,
            lastReadAtMs = 0L,
            updatedAtMs = 0L,
        )
        val serverFirstOpen = ServerChapterSnapshot(
            syncUid = "ch-open",
            workSyncUid = "w-1",
            relPath = "A/C.cbz",
            originalTitle = "C.cbz",
            pageCount = 20L,
            readPage = 0L,
            isRead = false,
            lastReadAt = null,
            lastOpenedAt = 3_000_000L,
            updatedAt = 3_000_000L,
        )
        val openDecision = MiennaSyncMapper.resolveChapterMerge(localUnread, serverFirstOpen)
        assertNull(openDecision?.lastPageRead)
        assertEquals(3_000_000L, openDecision?.historyLastReadAt)

        // 2b) 纯手动标已读（lastReadAt=null, lastOpenedAt=null, updatedAt 较新）：
        // 同步 read=true 与 markedReadAt，但绝不拿 updatedAt 伪造阅读历史（historyLastReadAt 必须为 null）
        val serverManualRead = ServerChapterSnapshot(
            syncUid = "ch-manual-read",
            workSyncUid = "w-1",
            relPath = "A/D.cbz",
            originalTitle = "D.cbz",
            pageCount = 20L,
            readPage = 19L,
            isRead = true,
            lastReadAt = null,
            markedReadAt = 4_000_000L,
            lastOpenedAt = null,
            updatedAt = 4_000_000L,
        )
        val manualDecision = MiennaSyncMapper.resolveChapterMerge(localUnread, serverManualRead)
        assertEquals(true, manualDecision?.read)
        assertEquals(20L, manualDecision?.lastPageRead)
        assertEquals(4_000_000L, manualDecision?.markedReadAt)
        assertNull(manualDecision?.historyLastReadAt)

        // 3) 远端历史隐藏墓碑晚于本地最后阅读时间，应触发 hideHistory=true 且不复活
        val serverHidden = ServerChapterSnapshot(
            syncUid = "ch-hide",
            workSyncUid = "w-1",
            relPath = "A/B.cbz",
            originalTitle = "B.cbz",
            pageCount = 24L,
            readPage = 23L,
            isRead = true,
            lastReadAt = 1_000_000L,
            lastOpenedAt = 1_000_000L,
            historyHiddenAt = 5_000_000L,
            historyVisibilityUpdatedAt = 5_000_000L,
            updatedAt = 5_000_000L,
        )
        val hideDecision = MiennaSyncMapper.resolveChapterMerge(localRead, serverHidden)
        assertTrue(hideDecision?.hideHistory == true)
        assertNull(hideDecision?.historyLastReadAt)
    }

    @Test
    fun `clock skew clamping error classification and cloud device digest work reliably`() {
        val now = 1_800_000_000_000L
        val normalTs = now + 60_000L
        val farFutureTs = now + 365L * 24L * 3600L * 1000L
        assertEquals(normalTs, MiennaSyncMapper.clampRemoteTs(normalTs, now))
        assertEquals(now, MiennaSyncMapper.clampRemoteTs(farFutureTs, now))

        assertEquals(
            "tls_pin_mismatch",
            MiennaSyncClient.classifyCloudError(RuntimeException("云同步服务器证书指纹不匹配")).first,
        )
        assertEquals(
            "auth_failed",
            MiennaSyncClient.classifyCloudError(RuntimeException("HTTP 401 Unauthorized")).first,
        )
        assertEquals(
            "quota_exceeded",
            MiennaSyncClient.classifyCloudError(RuntimeException("HTTP 507 quota exceeded")).first,
        )
        assertEquals(
            "network_unreachable",
            MiennaSyncClient.classifyCloudError(RuntimeException("Failed to connect: timeout")).first,
        )

        val hex64 = "0123456789abcdef".repeat(4)
        val modern = CloudDeviceItem(filename = "pc.json.gz", size = 1024, updatedAt = 99L, sha256 = hex64)
        assertEquals(hex64, modern.fingerprint())
        val legacy = CloudDeviceItem(filename = "old.json.gz", size = 512, updatedAt = 88L, sha256 = "")
        assertEquals("legacy:512:88", legacy.fingerprint())
    }

    @Test
    fun `duration sync preserves original readAt and never resurrects hidden or empty history`() {
        val originalReadAt = 1_700_000_123_000L
        // 可见历史补时长：必须严格保留原 lastReadAt，绝不用当前时间覆写
        assertEquals(
            originalReadAt,
            MiennaSyncMapper.resolveDurationSyncReadAt(
                localLastReadAt = originalReadAt,
                localHidden = false,
                remoteDurationDeltaMs = 15_000L,
            ),
        )
        // 已隐藏历史：禁止通过 upsertHistory 取消隐藏复活
        assertNull(
            MiennaSyncMapper.resolveDurationSyncReadAt(
                localLastReadAt = originalReadAt,
                localHidden = true,
                remoteDurationDeltaMs = 15_000L,
            ),
        )
        // 无本地历史或无正向差值：禁止伪造新历史条目
        assertNull(
            MiennaSyncMapper.resolveDurationSyncReadAt(
                localLastReadAt = 0L,
                localHidden = false,
                remoteDurationDeltaMs = 15_000L,
            ),
        )
        assertNull(
            MiennaSyncMapper.resolveDurationSyncReadAt(
                localLastReadAt = originalReadAt,
                localHidden = false,
                remoteDurationDeltaMs = 0L,
            ),
        )
    }

    @Test
    fun `explicit unread ledger blocks stale remote isRead from reverting chapter to read`() {
        val server = ServerChapterSnapshot(
            syncUid = "ch-1",
            workSyncUid = "w-1",
            relPath = "Mankai Kaika/Book820.cbz",
            originalTitle = "Book820",
            translatedTitle = null,
            pageCount = 820,
            readPage = 819,
            isRead = true,
            lastReadAt = 1_797_792_569_000L,
            markedReadAt = 1_791_205_859_000L,
            updatedAt = 1_797_792_666_000L,
            deletedAt = null,
        )
        val decisionUnread = MiennaSyncMapper.resolveChapterMerge(
            local = LocalChapterSnapshot(
                read = false,
                lastPageRead = 0,
                totalPages = 820,
                translatedName = null,
                lastReadAtMs = 0,
                updatedAtMs = 1_797_770_000_000L,
                explicitUnread = true,
            ),
            server = server,
        )
        assertNull(decisionUnread)

        val decisionForceClear = MiennaSyncMapper.resolveChapterMerge(
            local = LocalChapterSnapshot(
                read = true,
                lastPageRead = 820,
                totalPages = 820,
                translatedName = null,
                lastReadAtMs = 0,
                updatedAtMs = 1_797_770_000_000L,
                explicitUnread = true,
            ),
            server = server,
        )
        assertEquals(false, decisionForceClear?.read)
        assertEquals(0L, decisionForceClear?.lastPageRead)
        assertEquals(0L, decisionForceClear?.markedReadAt)
    }

    @Test
    fun `computeRemoteDurationTotal deduplicates mihon cumulative buckets without inflation`() {
        val total = MiennaSyncMapper.computeRemoteDurationTotal(
            listOf(
                "mihon-tachibk" to 154_587L,
                "mihon-ledger" to 154_587L,
                "mihon-vienna-abc" to 154_587L,
            ),
        )
        assertEquals(154_587L, total)

        val pcOnly = MiennaSyncMapper.computeRemoteDurationTotal(
            listOf(
                "mienna-pc-1" to 30_000L,
                "mienna-pc-2" to 20_000L,
            ),
        )
        assertEquals(50_000L, pcOnly)
    }

    @Test
    fun `explicit custom cover guard blocks auto-generated covers and preserves page pointers`() {
        val emptyMemo = JsonObject(emptyMap())
        // 无 mienna_custom_cover_at 且无 CoverCache 自定义文件 -> 绝不当作用户自定义封面导出
        assertFalse(MiennaSyncMapper.isExplicitCustomCover(emptyMemo, hasCoverCacheCustomFile = false))
        assertTrue(MiennaSyncMapper.isExplicitCustomCover(emptyMemo, hasCoverCacheCustomFile = true))

        val withPointer = MiennaSyncMapper.withCustomCoverMeta(
            memo = emptyMemo,
            updatedAtMs = 1_750_000_000_000L,
            coverHash = "a1b2c3d4e5f60708a1b2c3d4e5f60708",
            sourceChapterRel = "Oouso\\Vol1.cbz",
            sourcePageIndex = 5L,
        )
        assertTrue(MiennaSyncMapper.isExplicitCustomCover(withPointer, hasCoverCacheCustomFile = false))
        assertEquals(
            1_750_000_000_000L,
            MiennaSyncMapper.readMemoLong(withPointer, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_AT),
        )
        assertEquals(
            "Oouso/Vol1.cbz",
            MiennaSyncMapper.readMemoString(withPointer, MiennaSyncMapper.MEMO_KEY_COVER_CHAPTER_REL),
        )
        assertEquals(
            5L,
            MiennaSyncMapper.readMemoLong(withPointer, MiennaSyncMapper.MEMO_KEY_COVER_PAGE_INDEX),
        )

        // 同哈希不重复下载；更新时间戳才回写
        val remoteHash = "11223344556677889900aabbccddeeff"
        assertFalse(
            MiennaSyncMapper.shouldApplyRemoteCover(
                localCoverAtMs = 1_750_000_000_000L,
                localCoverHash = remoteHash,
                remoteCoverAtMs = 1_750_000_100_000L,
                remoteCoverHash = remoteHash,
                remoteHasPagePointer = false,
                nowMs = 1_750_000_200_000L,
            ),
        )
        assertFalse(
            MiennaSyncMapper.shouldApplyRemoteCover(
                localCoverAtMs = 1_750_000_100_000L,
                localCoverHash = "aaaa1111bbbb2222cccc3333dddd4444",
                remoteCoverAtMs = 1_750_000_000_000L,
                remoteCoverHash = remoteHash,
                remoteHasPagePointer = true,
                nowMs = 1_750_000_200_000L,
            ),
        )
        assertTrue(
            MiennaSyncMapper.shouldApplyRemoteCover(
                localCoverAtMs = 1_750_000_000_000L,
                localCoverHash = "aaaa1111bbbb2222cccc3333dddd4444",
                remoteCoverAtMs = 1_750_000_100_000L,
                remoteCoverHash = remoteHash,
                remoteHasPagePointer = true,
                nowMs = 1_750_000_200_000L,
            ),
        )

        // 显式还原默认封面：远端空 hash + 更新时间戳应判定 RESET；本地本来无自定义封面则 SKIP
        assertEquals(
            RemoteCoverDecision.RESET,
            MiennaSyncMapper.resolveRemoteCoverDecision(
                localCoverAtMs = 1_750_000_000_000L,
                localCoverHash = remoteHash,
                remoteCoverAtMs = 1_750_000_100_000L,
                remoteCoverHash = null,
                remoteHasPagePointer = false,
                nowMs = 1_750_000_200_000L,
            ),
        )
        assertEquals(
            RemoteCoverDecision.SKIP,
            MiennaSyncMapper.resolveRemoteCoverDecision(
                localCoverAtMs = 0L,
                localCoverHash = null,
                remoteCoverAtMs = 1_750_000_100_000L,
                remoteCoverHash = null,
                remoteHasPagePointer = false,
                nowMs = 1_750_000_200_000L,
            ),
        )
        // 写入重置墓碑后不再被视为「自定义封面」，但保留最新变更时间戳
        val resetMemo = MiennaSyncMapper.withCustomCoverReset(withPointer, 1_750_000_150_000L)
        assertFalse(MiennaSyncMapper.isExplicitCustomCover(resetMemo, hasCoverCacheCustomFile = false))
        assertEquals(1_750_000_150_000L, MiennaSyncMapper.latestCoverMutationAt(resetMemo))
        assertNull(MiennaSyncMapper.readMemoString(resetMemo, MiennaSyncMapper.MEMO_KEY_CUSTOM_COVER_HASH))
    }

    @Test
    fun `chapterFlags bitmask converts cleanly to and from Mienna prefs while preserving filter bits`() {
        val filterBits = tachiyomi.domain.manga.model.Manga.CHAPTER_SHOW_UNREAD or
            tachiyomi.domain.manga.model.Manga.CHAPTER_SHOW_BOOKMARKED
        val customFlags = filterBits or
            tachiyomi.domain.manga.model.Manga.CHAPTER_SORTING_CUSTOM or
            tachiyomi.domain.manga.model.Manga.CHAPTER_SORT_ASC or
            tachiyomi.domain.manga.model.Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL

        val (sortMode, sortDir, displayMode) = MiennaSyncMapper.chapterFlagsToMiennaPrefs(customFlags)
        assertEquals("custom", sortMode)
        assertEquals("asc", sortDir)
        assertEquals("translated_and_original", displayMode)

        // 写回 import_date + desc + translated_only，必须保留 filterBits 不丢
        val updated = MiennaSyncMapper.applyMiennaChapterPrefsToFlags(
            existingFlags = customFlags,
            sortMode = "import_date",
            sortDir = "desc",
            displayMode = "translated_only",
        )
        assertEquals(
            filterBits,
            updated and
                (
                    tachiyomi.domain.manga.model.Manga.CHAPTER_UNREAD_MASK or
                        tachiyomi.domain.manga.model.Manga.CHAPTER_BOOKMARKED_MASK
                    ),
        )
        val (m2, d2, dm2) = MiennaSyncMapper.chapterFlagsToMiennaPrefs(updated)
        assertEquals("import_date", m2)
        assertEquals("desc", d2)
        assertEquals("translated_only", dm2)
    }

    @Test
    fun `lan ip detector prefers wlan over clash tun fake-ip and cellular rmnet`() {
        val candidates = listOf(
            LanInterfaceCandidate(name = "tun0", ip = "172.19.0.1", prefixLength = 30),
            LanInterfaceCandidate(name = "mihomo0", ip = "198.18.0.1", prefixLength = 30),
            LanInterfaceCandidate(name = "rmnet_data5", ip = "10.167.135.188", prefixLength = 29),
            LanInterfaceCandidate(name = "wlan0", ip = "192.168.1.110", prefixLength = 24),
        )
        assertEquals("192.168.1.110", MiennaLanNetwork.selectPreferredLanIp(candidates))

        // 即使路由器使用 172.16 网段、蜂窝网使用 10.x，依然应优先选择 wlan0
        val corpWifiCandidates = listOf(
            LanInterfaceCandidate(name = "rmnet_data0", ip = "10.20.30.40", prefixLength = 24),
            LanInterfaceCandidate(name = "tun1", ip = "172.19.0.1", prefixLength = 30),
            LanInterfaceCandidate(name = "wlan0", ip = "172.16.8.42", prefixLength = 24),
        )
        assertEquals("172.16.8.42", MiennaLanNetwork.selectPreferredLanIp(corpWifiCandidates))

        // 无 Wi-Fi 时拒绝 198.18.0.0/15 与蜂窝网，允许回退 Tailscale 组网地址
        val overlayOnly = listOf(
            LanInterfaceCandidate(name = "tun0", ip = "198.18.0.1", prefixLength = 30),
            LanInterfaceCandidate(name = "rmnet_data5", ip = "10.167.135.188", prefixLength = 29),
            LanInterfaceCandidate(name = "tailscale0", ip = "100.92.15.8", prefixLength = 32),
        )
        assertEquals("100.92.15.8", MiennaLanNetwork.selectPreferredLanIp(overlayOnly))
    }

    @Test
    fun `direct lan host and proxy selector bypass proxy only for rfc1918 private ips`() {
        assertTrue(MiennaLanNetwork.isDirectLanHost("192.168.1.109"))
        assertTrue(MiennaLanNetwork.isDirectLanHost("10.0.0.8"))
        assertTrue(MiennaLanNetwork.isDirectLanHost("172.20.10.2"))

        // Tailscale、Clash TUN 虚拟段、公网 IP 与域名不得强制绕过 VPN/代理
        assertFalse(MiennaLanNetwork.isDirectLanHost("100.92.15.8"))
        assertFalse(MiennaLanNetwork.isDirectLanHost("198.18.0.1"))
        assertFalse(MiennaLanNetwork.isDirectLanHost("8.8.8.8"))
        assertFalse(MiennaLanNetwork.isDirectLanHost("relay.example.com"))

        val fakeProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", 7890))
        val delegate = object : ProxySelector() {
            override fun select(uri: URI?): MutableList<Proxy> = mutableListOf(fakeProxy)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) = Unit
        }
        val selector = MiennaLanNetwork.createLanBypassProxySelector(delegate)

        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI.create("http://192.168.1.109:14280/api/v1/works")))
        assertEquals(listOf(fakeProxy), selector.select(URI.create("https://relay.example.com/v1/rooms/abc")))
        assertEquals(listOf(fakeProxy), selector.select(URI.create("http://100.92.15.8:14280/api/v1/works")))
    }

    @Test
    fun `chapter merge opened-only does not block or wipe real read progress`() {
        val t0 = 1_760_000_000_000L

        // 场景 A：本机在 t0+60s 仅点开看过一眼（lastPageRead=0），对端在更早 t0+30s 真实翻到第 119 页（readPage=118）
        val localOpenedOnly = LocalChapterSnapshot(
            read = false,
            lastPageRead = 0L,
            totalPages = 244L,
            translatedName = null,
            lastReadAtMs = t0 + 60_000L,
            updatedAtMs = t0 + 60_000L,
        )
        val serverRealProgress = ServerChapterSnapshot(
            syncUid = "ch-a",
            workSyncUid = "w-a",
            relPath = "Artist/BookA.cbz",
            originalTitle = "BookA.cbz",
            pageCount = 244L,
            readPage = 118L,
            isRead = false,
            lastReadAt = t0 + 30_000L,
            lastOpenedAt = t0 + 30_000L,
            updatedAt = t0 + 30_000L,
        )
        val decisionA = MiennaSyncMapper.resolveChapterMerge(localOpenedOnly, serverRealProgress, nowMs = t0 + 120_000L)
        assertEquals(119L, decisionA?.lastPageRead, "仅打开未翻页绝不能挡住对端真实中途进度")

        // 场景 B：本机在 t0+30s 真实读到第 119 页，对端在 t0+60s 仅打开未翻页（readPage=0, lastReadAt=null）
        val localRealProgress = LocalChapterSnapshot(
            read = false,
            lastPageRead = 119L,
            totalPages = 244L,
            translatedName = null,
            lastReadAtMs = t0 + 30_000L,
            updatedAtMs = t0 + 30_000L,
        )
        val serverOpenedOnly = ServerChapterSnapshot(
            syncUid = "ch-b",
            workSyncUid = "w-b",
            relPath = "Artist/BookB.cbz",
            originalTitle = "BookB.cbz",
            pageCount = 244L,
            readPage = 0L,
            isRead = false,
            lastReadAt = null,
            lastOpenedAt = t0 + 60_000L,
            updatedAt = t0 + 60_000L,
        )
        val decisionB = MiennaSyncMapper.resolveChapterMerge(localRealProgress, serverOpenedOnly, nowMs = t0 + 120_000L)
        assertNull(decisionB?.lastPageRead, "对端仅打开未翻页绝不能把本机第 119 页冲回 0")
        assertEquals(t0 + 60_000L, decisionB?.historyLastReadAt, "历史打开时间仍应正常推进")
    }

    @Test
    fun `audit T1 T6 permanent record tiebreak and visibility_updated_at converge symmetrically`() {
        val t0 = 1_760_000_000_000L
        val recA = PermanentReadingRecord(
            recordKey = "rec:1",
            workKey = "work:1",
            sourceId = 0L,
            mangaUrl = "ArtistA",
            mangaTitle = "ArtistA",
            chapterUrl = "ArtistA/ch1.cbz",
            chapterName = "ch1",
            readAt = t0,
            readDuration = 600_000L,
            hasReadActivity = true,
            completed = false,
            stateVersion = 2L,
            stateActor = "z-phone",
            hidden = true,
            visibilityUpdatedAt = t0 + 10_000L,
        )
        val recB = recA.copy(
            completed = true,
            stateVersion = 2L,
            stateActor = "a-pc",
            readAt = t0 + 5_000L,
            hidden = false,
            visibilityUpdatedAt = t0 + 5_000L,
        )

        // T1：同版本平局双向交换结果必须一致（z-phone > a-pc，收敛为 completed=false）
        val ab = recA.mergeImportedRecord(recB)
        val ba = recB.mergeImportedRecord(recA)
        assertFalse(ab.completed)
        assertFalse(ba.completed)
        assertEquals("z-phone", ab.stateActor)
        assertEquals("z-phone", ba.stateActor)

        // T6：手机在 t0+10s 隐藏，PC 在 t0+5s 仅打开（readAt=t0+5s < visibilityUpdatedAt=t0+10s）→ 双向合并均保持 hidden=true
        assertTrue(ab.hidden)
        assertTrue(ba.hidden)
        assertEquals(t0 + 10_000L, ab.visibilityUpdatedAt)

        // 若之后 PC 在 t0+20s 真正再次阅读，超过隐藏时间 t0+10s，则正常恢复可见
        val laterRead = recB.copy(readAt = t0 + 20_000L, visibilityUpdatedAt = t0 + 20_000L, hidden = false)
        assertFalse(ab.mergeImportedRecord(laterRead).hidden)
    }

    @Test
    fun `audit T6 T7 hidden history boundary blocks older PC open and manual read never forges history`() {
        val t0 = 1_760_000_000_000L

        // T6：手机读完在 t0，于 t0+10s 隐藏历史；PC 在 t0+5s 仅打开过（historyVisibilityUpdatedAt=t0+5s < 手机隐藏时间 t0+10s）
        val localHidden = LocalChapterSnapshot(
            read = false,
            lastPageRead = 20L,
            totalPages = 100L,
            translatedName = null,
            lastReadAtMs = t0,
            updatedAtMs = t0,
            historyHidden = true,
            historyVisibilityUpdatedAtMs = t0 + 10_000L,
        )
        val serverOlderOpen = ServerChapterSnapshot(
            syncUid = "ch-h4",
            workSyncUid = "w-h4",
            relPath = "Artist/H4.cbz",
            originalTitle = "H4.cbz",
            pageCount = 100L,
            readPage = 19L,
            isRead = false,
            lastReadAt = null,
            lastOpenedAt = t0 + 5_000L,
            historyHiddenAt = null,
            historyVisibilityUpdatedAt = t0 + 5_000L,
            updatedAt = t0 + 5_000L,
        )
        val decisionHidden = MiennaSyncMapper.resolveChapterMerge(localHidden, serverOlderOpen, nowMs = t0 + 30_000L)
        assertNull(decisionHidden?.historyLastReadAt, "T6：早于本地隐藏时间的 PC 打开记录绝不能复活已隐藏历史")

        // T7：纯手动标已读（lastReadAt=null, lastOpenedAt=null, markedReadAt=t0+5s）绝不伪造历史
        val localUnread = LocalChapterSnapshot(
            read = false,
            lastPageRead = 0L,
            totalPages = 40L,
            translatedName = null,
            lastReadAtMs = 0L,
            updatedAtMs = t0,
        )
        val serverManualRead = ServerChapterSnapshot(
            syncUid = "ch-t7",
            workSyncUid = "w-t7",
            relPath = "Artist/T7.cbz",
            originalTitle = "T7.cbz",
            pageCount = 40L,
            readPage = 0L,
            isRead = true,
            lastReadAt = null,
            lastOpenedAt = null,
            markedReadAt = t0 + 5_000L,
            updatedAt = t0 + 5_000L,
        )
        val decisionManual = MiennaSyncMapper.resolveChapterMerge(localUnread, serverManualRead, nowMs = t0 + 30_000L)
        assertEquals(true, decisionManual?.read)
        assertEquals(t0 + 5_000L, decisionManual?.markedReadAt)
        assertNull(decisionManual?.historyLastReadAt, "T7：纯手动标已读绝不能生成阅读历史时间戳")
    }

    @Test
    fun `audit T4 T5 duration sync guards hidden history and deduplicates mihon snapshots`() {
        // T4：隐藏历史时 resolveDurationSyncReadAt 必须返回 null，防止旧路径复活隐藏历史
        assertNull(
            MiennaSyncMapper.resolveDurationSyncReadAt(
                localLastReadAt = 1_760_000_000_000L,
                localHidden = true,
                remoteDurationDeltaMs = 30_000L,
            ),
        )

        // T5：多份 mihon-* 累计快照取 MAX 而非叠加，避免 2x/6x 膨胀
        val total = MiennaSyncMapper.computeRemoteDurationTotal(
            listOf(
                "mihon-vienna-A" to 600_000L,
                "mihon-tachibk" to 600_000L,
                "mihon-ledger" to 600_000L,
                "mienna-pc-1" to 300_000L,
            ),
        )
        assertEquals(600_000L, total)
    }
}
