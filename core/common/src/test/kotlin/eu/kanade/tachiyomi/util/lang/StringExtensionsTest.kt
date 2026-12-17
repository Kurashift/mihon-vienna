package eu.kanade.tachiyomi.util.lang

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

class StringExtensionsTest {

    @Test
    fun `page order keeps numeric pages before textual extras`() {
        val pages = listOf("zzz.webp", "010.webp", "002.webp", "001.webp")

        val sorted = pages.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalPageOrder(second)
        }

        assertEquals(listOf("001.webp", "002.webp", "010.webp", "zzz.webp"), sorted)
    }

    @Test
    fun `page order recognizes digits after leading punctuation`() {
        val pages = listOf("cover.webp", "_002.webp", ".001.webp")

        val sorted = pages.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalPageOrder(second)
        }

        assertEquals(listOf(".001.webp", "_002.webp", "cover.webp"), sorted)
    }

    @Test
    fun `title order sorts english titles alphabetically case-insensitively`() {
        val titles = listOf("Zulu", "alpha", "Beta")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second)
        }

        assertEquals(listOf("alpha", "Beta", "Zulu"), sorted)
    }

    @Test
    fun `title order keeps digit-leading titles after letters and compares numbers by value`() {
        val titles = listOf("A10", "123", "A2", "A", "B")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second)
        }

        assertEquals(listOf("A", "A2", "A10", "B", "123"), sorted)
        assertEquals(-1, "A2".compareToCaseInsensitiveNaturalOrder("A10"))
        assertEquals(0, "A01".compareToCaseInsensitiveNaturalOrder("A1"))
    }

    @Test
    fun `title order compares decimal numbers numerically`() {
        val titles = listOf("1.5", "1", "2", "1.10")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second)
        }

        assertEquals(listOf("1", "1.10", "1.5", "2"), sorted)
    }

    @Test
    fun `title order groups latin then chinese then digits`() {
        val titles = listOf("86", "秘密花园", "Another", "12", "春物", "One Piece")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second, Locale.CHINA)
        }

        assertEquals(listOf("Another", "One Piece", "春物", "秘密花园", "12", "86"), sorted)
    }

    @Test
    fun `title order ignores punctuation and whitespace`() {
        assertEquals(0, "A-B".compareToCaseInsensitiveNaturalOrder("A B"))
        assertEquals(0, "A.B".compareToCaseInsensitiveNaturalOrder("AB"))
    }

    @Test
    fun `title order splits numeric ranges instead of concatenating digits`() {
        val titles = listOf("故事 4", "故事 1-3", "故事 10", "故事 1~7")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second)
        }

        assertEquals(listOf("故事 1-3", "故事 1~7", "故事 4", "故事 10"), sorted)
    }

    @Test
    fun `title order handles multi-dot dates without merging multiple decimals`() {
        val titles = listOf("图包 2024.10.20", "图包 2023.10.20", "图包 2023.10.2", "图包 2023.02.05")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second)
        }

        assertEquals(
            listOf("图包 2023.02.05", "图包 2023.10.2", "图包 2023.10.20", "图包 2024.10.20"),
            sorted,
        )
    }

    @Test
    fun `title order sorts simplified chinese by pinyin in chinese locale`() {
        val titles = listOf("八", "啊", "才")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second, Locale.CHINA)
        }

        assertEquals(listOf("啊", "八", "才"), sorted)
    }

    @Test
    fun `title order sorts japanese hiragana by gojuon in japanese locale`() {
        val titles = listOf("う", "あ", "い")

        val sorted = titles.sortedWith { first, second ->
            first.compareToCaseInsensitiveNaturalOrder(second, Locale.JAPANESE)
        }

        assertEquals(listOf("あ", "い", "う"), sorted)
    }
}
