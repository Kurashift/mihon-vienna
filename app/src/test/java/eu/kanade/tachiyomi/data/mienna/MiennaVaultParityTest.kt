package eu.kanade.tachiyomi.data.mienna

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.MarkFilter
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.ReadingFilter
import eu.kanade.tachiyomi.ui.browse.source.browse.LocalDateAxis
import eu.kanade.tachiyomi.ui.browse.source.browse.MiennaBrowseMapper
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.source.local.LocalSource

class MiennaVaultParityTest {

    @Test
    fun `dual library guardrails protect mirrored local works and chapters from mienna shell clobber`() {
        val localWorks = setOf("Nyuu Koubou", "Author B")
        MiennaDualLibraryGuardrails.shouldSkipMiennaWorkOutgoing("Nyuu Koubou/", localWorks) shouldBe true
        MiennaDualLibraryGuardrails.shouldSkipMiennaWorkOutgoing("PC Only Author", localWorks) shouldBe false

        val localChapterReadAt = mapOf(
            "Nyuu Koubou/ch1.cbz" to 5_000L,
            "Nyuu Koubou/Series/ch2.cbz" to 10_000L,
        )
        // Mienna 旧时间戳或相等时间戳跳过，防止覆盖本地镜像
        MiennaDualLibraryGuardrails.shouldSkipMiennaChapterOutgoing(
            "Nyuu Koubou\\ch1.cbz",
            5_000L,
            localChapterReadAt,
        ) shouldBe true
        MiennaDualLibraryGuardrails.shouldSkipMiennaChapterOutgoing(
            "Nyuu Koubou/ch1.cbz",
            4_999L,
            localChapterReadAt,
        ) shouldBe true
        // Mienna 有严格更新的阅读时间才允许参与合并
        MiennaDualLibraryGuardrails.shouldSkipMiennaChapterOutgoing(
            "Nyuu Koubou/ch1.cbz",
            5_001L,
            localChapterReadAt,
        ) shouldBe false
        // 本地不存在的篇目正常参与同步
        MiennaDualLibraryGuardrails.shouldSkipMiennaChapterOutgoing(
            "PC Only/ep1.cbz",
            1_000L,
            localChapterReadAt,
        ) shouldBe false

        // 历史去重：本地已有同 rel_path 时抑制 Mienna 重复历史，仅电脑有的放行
        MiennaDualLibraryGuardrails.shouldSuppressMiennaHistoryWrite(
            "Nyuu Koubou/ch1.cbz",
            localChapterReadAt.keys,
        ) shouldBe true
        MiennaDualLibraryGuardrails.shouldSuppressMiennaHistoryWrite(
            "PC Only/ep1.cbz",
            localChapterReadAt.keys,
        ) shouldBe false
    }

    @Test
    fun `mienna browse mapper translates local control bar filters and sorts to pc api params`() {
        val q1 = MiennaBrowseMapper.toWorksQuery(
            searchQuery = "  Nyuu  ",
            readingFilter = ReadingFilter.IN_PROGRESS,
            markFilter = MarkFilter.GOOD_DOUJIN,
            sort = Filter.Sort.Selection(LocalSource.ORDER_BY_DATE, ascending = true),
            dateAxis = LocalDateAxis.GoodDoujin,
            dateDirections = mapOf(LocalDateAxis.GoodDoujin to false),
        )
        q1.query shouldBe "Nyuu"
        q1.status shouldBe "in_progress"
        q1.markMode shouldBe "good_doujin"
        q1.personalListId shouldBe null
        q1.favoriteOnly shouldBe false
        q1.sort shouldBe "good_doujin_at"
        q1.sortDir shouldBe "desc"

        val q2 = MiennaBrowseMapper.toWorksQuery(
            searchQuery = null,
            readingFilter = ReadingFilter.FINISHED,
            markFilter = MarkFilter.PERSONAL_LIST(42L),
            sort = Filter.Sort.Selection(LocalSource.ORDER_BY_TITLE, ascending = true),
            dateAxis = LocalDateAxis.Imported,
            dateDirections = emptyMap(),
        )
        q2.status shouldBe "finished"
        q2.markMode shouldBe "none"
        q2.personalListId shouldBe 42L
        q2.sort shouldBe "title"
        q2.sortDir shouldBe "asc"

        val q3 = MiennaBrowseMapper.toWorksQuery(
            searchQuery = "",
            readingFilter = ReadingFilter.UNREAD,
            markFilter = MarkFilter.NOT_IN_LIBRARY,
            sort = Filter.Sort.Selection(LocalSource.ORDER_BY_CHAPTER_COUNT, ascending = false),
            dateAxis = LocalDateAxis.Imported,
            dateDirections = emptyMap(),
        )
        q3.status shouldBe "remaining"
        q3.favoriteOnly shouldBe true
        q3.sort shouldBe "chapters"
        q3.sortDir shouldBe "desc"
    }

    @Test
    fun `mienna work summary maps accurately to manga progress badge counts`() {
        val summary = MiennaWorkSummaryDto(
            id = 10L,
            displayTitle = "Nyuu Koubou",
            chapterCount = 102L,
            readChapterCount = 43L,
            lastReadAt = 123_456L,
            lastOpenedAt = 234_567L,
            finishedAt = 99_000L,
        )
        val prog = MiennaBrowseMapper.workSummaryToMangaProgress(summary)
        prog.totalChapters shouldBe 102L
        prog.readCount shouldBe 43L
        prog.finishedCount shouldBe 43L
        prog.lastRead shouldBe 123_456L
        prog.lastOpenedAt shouldBe 234_567L
        prog.finishedAt shouldBe 99_000L
    }

    @Test
    fun `local target path resolver preserves nested folders normalizes dirs and blocks traversal`() {
        // 2 层归档保留原后缀
        val p2 = MiennaLocalTargetPathResolver.resolve(
            relPath = "Nyuu Koubou/外挂.cbz",
            sourceType = "zip",
            fallbackWorkTitle = "Fallback",
            fallbackChapterName = "FallbackCh",
        )
        p2.workDir shouldBe "Nyuu Koubou"
        p2.subDirs shouldBe emptyList()
        p2.fileName shouldBe "外挂.cbz"
        p2.chapterRelPath shouldBe "Nyuu Koubou/外挂.cbz"

        // 3 层子文件夹 + 松散目录源自动补 .cbz，且与已有目录/zip 产生同一判重 baseRelKey
        val p3 = MiennaLocalTargetPathResolver.resolve(
            relPath = "Nyuu Koubou/合集A/第1话",
            sourceType = "dir",
            fallbackWorkTitle = "Fallback",
            fallbackChapterName = "FallbackCh",
        )
        p3.workDir shouldBe "Nyuu Koubou"
        p3.subDirs shouldBe listOf("合集A")
        p3.fileName shouldBe "第1话.cbz"
        p3.baseRelKey shouldBe MiennaLocalTargetPath.normalizeBaseKeyFromRelPath("Nyuu Koubou/合集A/第1话.zip")
        p3.baseRelKey shouldBe MiennaLocalTargetPath.normalizeBaseKeyFromRelPath("Nyuu Koubou/合集A/第1话")

        // 防路径穿越与非法字符清洗
        val bad = MiennaLocalTargetPathResolver.resolve(
            relPath = "../evil/dir:bad*/ch?.pdf",
            sourceType = "pdf",
            fallbackWorkTitle = "SafeWork",
            fallbackChapterName = "SafeCh",
        )
        bad.workDir shouldBe "evil"
        bad.subDirs shouldBe listOf("dir_bad_")
        bad.fileName shouldBe "ch_.pdf"
    }

    @Test
    fun `mienna tag display name strips raw namespace prefix`() {
        MiennaTagDto(namespace = "genre", name = "456").displayName() shouldBe "456"
        MiennaTagDto(namespace = "custom", name = "  纯爱  ").displayName() shouldBe "纯爱"
        MiennaTagDto(namespace = "artist", name = "").displayName() shouldBe "artist"
    }
}
