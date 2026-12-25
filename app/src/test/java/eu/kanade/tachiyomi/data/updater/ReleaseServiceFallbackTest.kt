package eu.kanade.tachiyomi.data.updater

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.data.release.ReleaseServiceImpl

class ReleaseServiceFallbackTest {

    @Test
    fun `extractTagFromReleaseLocation parses version tag and ignores bare releases url`() {
        assertEquals(
            "v2.4.6",
            ReleaseServiceImpl.extractTagFromReleaseLocation(
                "https://github.com/Kurashift/mihon-vienna/releases/tag/v2.4.6",
            ),
        )
        assertEquals(
            "v2.4.6",
            ReleaseServiceImpl.extractTagFromReleaseLocation(
                "https://github.com/Kurashift/mihon-vienna/releases/tag/v2.4.6?ref=check",
            ),
        )
        assertNull(
            ReleaseServiceImpl.extractTagFromReleaseLocation(
                "https://github.com/Kurashift/mihon-vienna/releases",
            ),
        )
    }

    @Test
    fun `parseSha256Sums and pickFallbackAsset match arm64 or universal apk`() {
        val armSha = "a1fdca73f7c33043e95f411ed4b892781ebc0aec99b4a29d9b127e70e2c9c3a5"
        val uniSha = "68ebec31faca79994697725aa45192003996eb86830974c5b3899d6435d161cd"
        val sums = """
            $armSha  MihonVienna-2.4.6-arm64-v8a.apk
            $uniSha  MihonVienna-2.4.6-universal.apk
            not-a-valid-line
        """.trimIndent()

        val entries = ReleaseServiceImpl.parseSha256Sums(sums)
        assertEquals(2, entries.size)

        val pickedArm = ReleaseServiceImpl.pickFallbackAsset(
            entries = entries,
            supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"),
            isFoss = false,
        )
        assertEquals("MihonVienna-2.4.6-arm64-v8a.apk", pickedArm?.name)
        assertEquals(armSha, pickedArm?.sha256)

        val pickedUniversal = ReleaseServiceImpl.pickFallbackAsset(
            entries = entries,
            supportedAbis = arrayOf("riscv64"),
            isFoss = false,
        )
        assertEquals("MihonVienna-2.4.6-universal.apk", pickedUniversal?.name)
        assertEquals(uniSha, pickedUniversal?.sha256)
    }

    @Test
    fun `stripMarkdownH1Heading removes BOM H1 title and leading blank lines`() {
        val raw = "\uFEFF# Mihon Vienna 2.4.6\n\n> 摘要\n\n## 更新内容\n- 修复 403"
        assertEquals("> 摘要\n\n## 更新内容\n- 修复 403", ReleaseServiceImpl.stripMarkdownH1Heading(raw))
    }
}
