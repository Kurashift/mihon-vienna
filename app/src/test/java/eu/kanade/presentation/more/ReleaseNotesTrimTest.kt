package eu.kanade.presentation.more

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReleaseNotesTrimTest {

    @Test
    fun `strips web-only download table and trailing divider`() {
        val raw = """
            > 本版摘要

            ## 新功能

            - 做了 A
            - 做了 B

            ---

            ## 下载哪个包

            | 文件 | 用途 |
            | --- | --- |
            | `arm64-v8a` | 手机 |
        """.trimIndent()

        val expected = """
            > 本版摘要

            ## 新功能

            - 做了 A
            - 做了 B
        """.trimIndent()

        assertEquals(expected, trimReleaseNotesForInApp(raw))
    }

    @Test
    fun `strips legacy unverified and upgrade sections`() {
        val raw = """
            ## 修复

            - 修了一处崩溃

            ## 本版未验证

            - 仅单机测试

            ## 升级与降级

            - 降级不保证
        """.trimIndent()

        val expected = """
            ## 修复

            - 修了一处崩溃
        """.trimIndent()

        assertEquals(expected, trimReleaseNotesForInApp(raw))
    }

    @Test
    fun `keeps notes untouched when no web-only section exists`() {
        val raw = """
            ## 修复

            - 修了排序问题
        """.trimIndent()

        assertEquals(raw, trimReleaseNotesForInApp(raw))
    }

    @Test
    fun `returns empty string for blank input`() {
        assertEquals("", trimReleaseNotesForInApp("   \n  "))
    }
}
