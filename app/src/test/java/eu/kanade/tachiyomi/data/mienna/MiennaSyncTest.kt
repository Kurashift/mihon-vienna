package eu.kanade.tachiyomi.data.mienna

import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress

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
}
