package eu.kanade.tachiyomi.data.export

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ListExporterTest {

    private val headers = ExportCsvHeaders(
        list = "清单",
        work = "作品",
        chapterOriginal = "篇目原名",
        chapterTranslated = "篇目译名",
        author = "作者",
        artist = "画师",
        note = "备注",
        time = "时间",
        workBadge = "作品",
    )

    @Test
    fun `formatBilingualChapterTitle keeps both translated and original when distinct`() {
        assertEquals(
            "夏日奇遇 / Summer_01.cbz",
            ListExporter.formatBilingualChapterTitle("Summer_01.cbz", "夏日奇遇"),
        )
        assertEquals(
            "Summer_01.cbz",
            ListExporter.formatBilingualChapterTitle("Summer_01.cbz", null),
        )
        assertEquals(
            "Summer_01.cbz",
            ListExporter.formatBilingualChapterTitle("Summer_01.cbz", "   "),
        )
        assertEquals(
            "Summer_01.cbz",
            ListExporter.formatBilingualChapterTitle("Summer_01.cbz", " Summer_01.cbz "),
        )
    }

    @Test
    fun `suggestedFilename matches single and multiple targets`() {
        assertEquals(
            "mihon_vault.txt",
            ListExporter.suggestedFilename(listOf(ExportListTarget.LocalVault), ListExportFormat.TXT),
        )
        assertEquals(
            "mihon_library.csv",
            ListExporter.suggestedFilename(listOf(ExportListTarget.LibraryShelf), ListExportFormat.CSV),
        )
        assertEquals(
            "mihon_good_doujins.txt",
            ListExporter.suggestedFilename(listOf(ExportListTarget.GoodDoujins), ListExportFormat.TXT),
        )
        assertEquals(
            "mihon_list_待补.csv",
            ListExporter.suggestedFilename(
                listOf(ExportListTarget.CustomPersonalList(3L, "待补")),
                ListExportFormat.CSV,
            ),
        )
        assertEquals(
            "mihon_list_7.txt",
            ListExporter.suggestedFilename(
                listOf(ExportListTarget.CustomPersonalList(7L, "///")),
                ListExportFormat.TXT,
            ),
        )
        assertEquals(
            "mihon_lists.txt",
            ListExporter.suggestedFilename(
                listOf(ExportListTarget.LocalVault, ExportListTarget.GoodDoujins),
                ListExportFormat.TXT,
            ),
        )
    }

    @Test
    fun `buildTxtContent formats vault chapters and personal lists with clear section separator`() {
        val vaultSection = ExportListSection(
            target = ExportListTarget.LocalVault,
            kind = ExportSectionKind.COLLECTION,
            title = "本库",
            txtHeader = "本库：共 1 部 · 2 篇",
            items = listOf(
                ExportSectionItem(
                    mangaTitle = "画师A",
                    chapterName = "ep01.cbz",
                    chapterTranslatedName = "第一篇",
                ),
                ExportSectionItem(
                    mangaTitle = "画师A",
                    chapterName = "ep02.cbz",
                ),
            ),
        )
        val personalSection = ExportListSection(
            target = ExportListTarget.CustomPersonalList(1L, "标记清单"),
            kind = ExportSectionKind.PERSONAL_LIST,
            title = "标记清单",
            txtHeader = "标记清单：共 2 条",
            items = listOf(
                ExportSectionItem(
                    mangaTitle = "画师A",
                    chapterName = "ep01.cbz",
                    chapterTranslatedName = "第一篇",
                    note = "画风很棒",
                    timestampText = "2026-12-20 18:30",
                    isWorkLevel = false,
                ),
                ExportSectionItem(
                    mangaTitle = "画师B",
                    note = "持续关注",
                    timestampText = "2026-12-21 09:00",
                    isWorkLevel = true,
                ),
            ),
        )

        val actual = ListExporter.buildTxtContent(
            sections = listOf(vaultSection, personalSection),
            workBadge = "作品",
            authorLabel = "作者",
            artistLabel = "画师",
        )

        val expected = """
            本库：共 1 部 · 2 篇

            【画师A】
              - 第一篇 / ep01.cbz
              - ep02.cbz

            ────────

            标记清单：共 2 条

            【画师A】
              - 第一篇 / ep01.cbz — 画风很棒  (2026-12-20 18:30)

            【画师B】
              - [作品] 画师B — 持续关注  (2026-12-21 09:00)
        """.trimIndent()

        assertEquals(expected, actual)
    }

    @Test
    fun `buildCsvContent adapts columns cleanly for vault only and mixed exports`() {
        val vaultSection = ExportListSection(
            target = ExportListTarget.LocalVault,
            kind = ExportSectionKind.COLLECTION,
            title = "本库",
            txtHeader = "本库：共 1 部 · 2 篇",
            items = listOf(
                ExportSectionItem(
                    mangaTitle = "画师A",
                    chapterName = "ep01, part 1.cbz",
                    chapterTranslatedName = "第一篇 \"特别版\"",
                ),
                ExportSectionItem(
                    mangaTitle = "画师A",
                    chapterName = "ep02.cbz",
                    chapterTranslatedName = "ep02.cbz",
                ),
            ),
        )

        val singleVaultCsv = ListExporter.buildCsvContent(listOf(vaultSection), headers)
        assertEquals(
            listOf(
                "作品,篇目原名,篇目译名",
                "画师A,\"ep01, part 1.cbz\",\"第一篇 \"\"特别版\"\"\"",
                "画师A,ep02.cbz,",
            ).joinToString("\r\n"),
            singleVaultCsv,
        )

        val personalSection = ExportListSection(
            target = ExportListTarget.CustomPersonalList(2L, "珍藏"),
            kind = ExportSectionKind.PERSONAL_LIST,
            title = "珍藏",
            txtHeader = "珍藏：共 1 条",
            items = listOf(
                ExportSectionItem(
                    mangaTitle = "画师B",
                    note = "神作",
                    timestampText = "2026-12-22 10:00",
                    isWorkLevel = true,
                ),
            ),
        )

        val mixedCsv = ListExporter.buildCsvContent(listOf(vaultSection, personalSection), headers)
        assertEquals(
            listOf(
                "清单,作品,篇目原名,篇目译名,备注,时间",
                "本库,画师A,\"ep01, part 1.cbz\",\"第一篇 \"\"特别版\"\"\",,",
                "本库,画师A,ep02.cbz,,,",
                "珍藏,画师B,[作品],,神作,2026-12-22 10:00",
            ).joinToString("\r\n"),
            mixedCsv,
        )
    }

    @Test
    fun `buildCsvContent keeps author and artist for online shelf without chapters`() {
        val shelfSection = ExportListSection(
            target = ExportListTarget.LibraryShelf,
            kind = ExportSectionKind.COLLECTION,
            title = "书架",
            txtHeader = "书架：共 1 部",
            items = listOf(
                ExportSectionItem(
                    mangaTitle = "海贼王",
                    author = "尾田荣一郎",
                    artist = "尾田荣一郎",
                ),
            ),
        )

        val csv = ListExporter.buildCsvContent(listOf(shelfSection), headers)
        assertEquals(
            listOf(
                "作品,作者,画师",
                "海贼王,尾田荣一郎,尾田荣一郎",
            ).joinToString("\r\n"),
            csv,
        )
    }
}
