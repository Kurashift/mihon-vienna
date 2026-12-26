package eu.kanade.tachiyomi.data.local

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LocalFolderNamePrefixTest {

    @Test
    fun `extracts common prefix across numbered Chinese and English volumes`() {
        assertEquals(
            "我的妹妹",
            suggestLocalFolderName(listOf("我的妹妹 第1话", "我的妹妹 第2话")),
        )
        assertEquals(
            "Summer Days",
            suggestLocalFolderName(listOf("Summer Days Vol.1.cbz", "Summer Days Vol.2.cbz")),
        )
        assertEquals(
            "暗夜回廊",
            suggestLocalFolderName(listOf("暗夜回廊 上篇", "暗夜回廊 下篇")),
        )
        assertEquals(
            "Series",
            suggestLocalFolderName(listOf("Series (1).zip", "Series (2).zip")),
        )
        assertEquals(
            "笼中的伊莉雅酱",
            suggestLocalFolderName(listOf("笼中的伊莉雅酱 ～前篇～", "笼中的伊莉雅酱 ～后篇～")),
        )
    }

    @Test
    fun `falls back to target card cleaned title when no meaningful common prefix exists`() {
        assertEquals(
            "星空物语",
            suggestLocalFolderName(
                titles = listOf("星空物语 第1话", "完全不同的番外 第2话"),
                fallbackTitle = "星空物语 第1话",
            ),
        )
    }

    @Test
    fun `sanitizes illegal filesystem characters and trailing dots`() {
        assertEquals(
            "A B C",
            sanitizeLocalFolderName("  A:B/C...  "),
        )
    }
}
