package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

@Execution(ExecutionMode.CONCURRENT)
class ChapterOrderTest {

    @Test
    fun `visible reorder preserves hidden chapter slots`() {
        mergeVisibleChapterOrder(
            currentIds = listOf(1L, 2L, 3L, 4L, 5L),
            orderedVisibleIds = listOf(5L, 3L, 1L),
        ) shouldBe listOf(5L, 2L, 3L, 4L, 1L)
    }

    @Test
    fun `full reorder replaces every chapter slot`() {
        mergeVisibleChapterOrder(
            currentIds = listOf(1L, 2L, 3L),
            orderedVisibleIds = listOf(3L, 1L, 2L),
        ) shouldBe listOf(3L, 1L, 2L)
    }

    @Test
    fun `unknown and duplicate visible ids are ignored`() {
        mergeVisibleChapterOrder(
            currentIds = listOf(1L, 2L, 3L),
            orderedVisibleIds = listOf(3L, 99L, 3L, 1L),
        ) shouldBe listOf(3L, 2L, 1L)
    }

    @Test
    fun `title sort follows translated display then original title`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_ALPHABET or
                Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY or
                Manga.CHAPTER_SORT_ASC,
        )
        val chapters = listOf(
            chapter(1, "Zulu", "同名"),
            chapter(2, "Alpha", "同名"),
            chapter(3, "Beta", null),
        )

        chapters.sortedWith(getChapterSort(manga)).map { it.id } shouldBe listOf(3L, 2L, 1L)
    }

    @Test
    fun `title sort uses original names in original display mode`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_ALPHABET or Manga.CHAPTER_DISPLAY_NAME or Manga.CHAPTER_SORT_ASC,
        )
        val chapters = listOf(
            chapter(1, "Zulu", "Alpha"),
            chapter(2, "Alpha", "Zulu"),
        )

        chapters.sortedWith(getChapterSort(manga)).map { it.id } shouldBe listOf(2L, 1L)
    }

    @Test
    fun `title sort recognizes chinese and arabic chapter numbers`() {
        displayedTitlesSorted(
            "少女特异点 第十章",
            "少女特异点 第2章",
            "少女特异点 第三章",
            "少女特异点 第一章",
        ) shouldBe listOf(
            "少女特异点 第一章",
            "少女特异点 第2章",
            "少女特异点 第三章",
            "少女特异点 第十章",
        )
    }

    @Test
    fun `title sort applies sequence rules to original names`() {
        originalTitlesSorted("第十话", "第二话", "第一话") shouldBe listOf("第一话", "第二话", "第十话")
    }

    @Test
    fun `title sort recognizes front middle back and upper middle lower`() {
        displayedTitlesSorted(
            "魔法少女的报恩 后篇 [汉化]",
            "魔法少女的报恩 前篇 [汉化]",
            "魔法少女的报恩 中篇 [汉化]",
        ) shouldBe listOf(
            "魔法少女的报恩 前篇 [汉化]",
            "魔法少女的报恩 中篇 [汉化]",
            "魔法少女的报恩 后篇 [汉化]",
        )
        displayedTitlesSorted("星穹铁道妈妈 下", "星穹铁道妈妈 上", "星穹铁道妈妈 中") shouldBe
            listOf("星穹铁道妈妈 上", "星穹铁道妈妈 中", "星穹铁道妈妈 下")
        displayedTitlesSorted("故事 下篇", "故事 中篇", "故事 上篇") shouldBe
            listOf("故事 上篇", "故事 中篇", "故事 下篇")
    }

    @Test
    fun `title sort recognizes square and corner bracketed phase markers without breaking composites`() {
        displayedTitlesSorted(
            "对风野灯织做坏事的故事【后篇】 (偶像大师 闪耀色彩)",
            "对风野灯织做坏事的故事【前篇】 (偶像大师 闪耀色彩)",
        ) shouldBe listOf(
            "对风野灯织做坏事的故事【前篇】 (偶像大师 闪耀色彩)",
            "对风野灯织做坏事的故事【后篇】 (偶像大师 闪耀色彩)",
        )
        displayedTitlesSorted(
            "研讨会的忘年会【后篇】 [无修]",
            "研讨会的忘年会【前篇】 [无修]",
        ) shouldBe listOf(
            "研讨会的忘年会【前篇】 [无修]",
            "研讨会的忘年会【后篇】 [无修]",
        )
        displayedTitlesSorted(
            "作品[下]",
            "作品[上]",
            "作品[中]",
        ) shouldBe listOf(
            "作品[上]",
            "作品[中]",
            "作品[下]",
        )
        displayedTitlesSorted(
            "物語【後編】 [中国翻訳]",
            "物語【前編】 [中国翻訳]",
        ) shouldBe listOf(
            "物語【前編】 [中国翻訳]",
            "物語【後編】 [中国翻訳]",
        )
        // Composite phase collections remain untouched
        ChapterTitleSortRules.sortKey("对胡桃做坏事的故事【前篇+后篇】 [1-2话] (原神)") shouldBe
            "对胡桃做坏事的故事0【前篇+后篇】 [1-2话] (原神)"
        ChapterTitleSortRules.sortKey("对后藤一里做坏事的故事【前篇】+【后篇】 (孤独摇滚！)") shouldBe
            "对后藤一里做坏事的故事【前篇】+0【后篇】 (孤独摇滚！)"
        ChapterTitleSortRules.sortKey("对住在隔壁的女孩做坏事的故事 【前+后篇】") shouldBe
            "对住在隔壁的女孩做坏事的故事0 【前+后篇】"
    }

    @Test
    fun `title sort recognizes phase subtitles, prologues, jo-ha-kyu and formal chinese numerals`() {
        displayedTitlesSorted(
            "千鹤开发日记 后篇 ～堕落的前纯情优等生～ [无修]",
            "千鹤开发日记 前篇 ～为了单恋的老师～ [无修]",
            "千鹤开发日记 ~兔女郎调教篇~",
        ) shouldBe listOf(
            "千鹤开发日记 ~兔女郎调教篇~",
            "千鹤开发日记 前篇 ～为了单恋的老师～ [无修]",
            "千鹤开发日记 后篇 ～堕落的前纯情优等生～ [无修]",
        )
        displayedTitlesSorted(
            "玻璃的残缺 -前篇- (COMIC 快乐天 2024年12月号) [无修]",
            "玻璃的残缺 -后篇- (COMIC 快乐天 2024年12月号) [无修]",
            "玻璃的残缺 -序章- (COMIC 快乐天 2024年11月号) [无修]",
        ) shouldBe listOf(
            "玻璃的残缺 -序章- (COMIC 快乐天 2024年11月号) [无修]",
            "玻璃的残缺 -前篇- (COMIC 快乐天 2024年12月号) [无修]",
            "玻璃的残缺 -后篇- (COMIC 快乐天 2024年12月号) [无修]",
        )
        displayedTitlesSorted(
            "CITY no.109 爱丽丝篇·破",
            "CITY no.109 爱丽丝篇·急",
            "CITY no.109 爱丽丝篇·序",
        ) shouldBe listOf(
            "CITY no.109 爱丽丝篇·序",
            "CITY no.109 爱丽丝篇·破",
            "CITY no.109 爱丽丝篇·急",
        )
        displayedTitlesSorted(
            "CITY no.109 双子篇·贰",
            "CITY no.109 双子篇·壹",
            "CITY no.109 双子篇·叁",
        ) shouldBe listOf(
            "CITY no.109 双子篇·壹",
            "CITY no.109 双子篇·贰",
            "CITY no.109 双子篇·叁",
        )
        displayedTitlesSorted(
            "消失长门的幸福 贰 (凉宫春日的忧郁)",
            "消失长门的幸福 壹 (凉宫春日的忧郁)",
        ) shouldBe listOf(
            "消失长门的幸福 壹 (凉宫春日的忧郁)",
            "消失长门的幸福 贰 (凉宫春日的忧郁)",
        )
    }

    @Test
    fun `title sort recognizes strict roman numeral suffixes`() {
        displayedTitlesSorted(
            "秘密花园Plus III (花骑士)",
            "秘密花园VIII (花骑士)",
            "秘密花园III (花骑士)",
            "秘密花园12 (花骑士)",
            "秘密花园XII (花骑士) [禁漫汉化组]",
            "秘密花园XI (花骑士)",
            "秘密花园IX (花骑士)",
            "秘密花园V (花骑士)",
            "秘密花园IV (花骑士)",
            "秘密花园Plus (花骑士)",
            "秘密花园Plus II (花骑士)",
            "秘密花园VII (花骑士)",
            "秘密花园II (花骑士)",
            "秘密花园X (花骑士)",
            "秘密花园VI (花骑士)",
            "秘密花园 (花骑士)",
        ) shouldBe listOf(
            "秘密花园 (花骑士)",
            "秘密花园II (花骑士)",
            "秘密花园III (花骑士)",
            "秘密花园IV (花骑士)",
            "秘密花园V (花骑士)",
            "秘密花园VI (花骑士)",
            "秘密花园VII (花骑士)",
            "秘密花园VIII (花骑士)",
            "秘密花园IX (花骑士)",
            "秘密花园X (花骑士)",
            "秘密花园XI (花骑士)",
            "秘密花园XII (花骑士) [禁漫汉化组]",
            "秘密花园12 (花骑士)",
            "秘密花园Plus (花骑士)",
            "秘密花园Plus II (花骑士)",
            "秘密花园Plus III (花骑士)",
        )
    }

    @Test
    fun `title sort keeps unnumbered base before numbered sequels with metadata`() {
        displayedTitlesSorted(
            "魅魔系大姐姐想炫耀3 [汉化组三] [数字版]",
            "魅魔系大姐姐想炫耀 [联合汉化组]",
            "魅魔系大姐姐想炫耀2 [汉化组二] [数字版]",
        ) shouldBe listOf(
            "魅魔系大姐姐想炫耀 [联合汉化组]",
            "魅魔系大姐姐想炫耀2 [汉化组二] [数字版]",
            "魅魔系大姐姐想炫耀3 [汉化组三] [数字版]",
        )
        displayedTitlesSorted(
            "Mukidashi Onaka 2 (Love Live! Sunshine!!) [Chinese] [绅士仓库汉化]",
            "Mukidashi Onaka 3 (Love Live! Sunshine!!) [Chinese] [绅士仓库汉化]",
            "Mukidashi Onaka (Love Live! Sunshine!!) [Chinese] [绅士仓库汉化]",
        ) shouldBe listOf(
            "Mukidashi Onaka (Love Live! Sunshine!!) [Chinese] [绅士仓库汉化]",
            "Mukidashi Onaka 2 (Love Live! Sunshine!!) [Chinese] [绅士仓库汉化]",
            "Mukidashi Onaka 3 (Love Live! Sunshine!!) [Chinese] [绅士仓库汉化]",
        )
        displayedTitlesSorted(
            "NUGIONAKA 2 玉体横陈2 [Chinese] [紫藤汉化组] [Decensored]",
            "NUGIONAKA [Loody个人去码] [神原祖母汉化组]",
        ) shouldBe listOf(
            "NUGIONAKA [Loody个人去码] [神原祖母汉化组]",
            "NUGIONAKA 2 玉体横陈2 [Chinese] [紫藤汉化组] [Decensored]",
        )
    }

    @Test
    fun `title sort does not treat english letters or metadata as sequence markers`() {
        ChapterTitleSortRules.sortKey("Honey x Honey") shouldBe "Honey x Honey"
        ChapterTitleSortRules.sortKey("Honey V Honey") shouldBe "Honey V Honey"
        ChapterTitleSortRules.sortKey("秘密花园MIX (花骑士)") shouldBe "秘密花园MIX (花骑士)"
        ChapterTitleSortRules.sortKey("邻家的女友 (COMIC X-EROS #32)") shouldBe
            "邻家的女友0 (COMIC X-EROS #32)"
        ChapterTitleSortRules.sortKey("故事前篇+中篇+后篇") shouldBe "故事前篇+中篇+后篇"
    }

    @Test
    fun `title sequence sort remains transitive with unrelated titles`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_ALPHABET or
                Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY or
                Manga.CHAPTER_SORT_ASC,
        )
        val chapters = listOf(
            chapter(1, "one", "第一话"),
            chapter(2, "two", "第二话"),
            chapter(3, "other", "北京"),
            chapter(4, "roman", "Honey V Honey"),
        )
        val comparator = getChapterSort(manga)

        chapters.forEach { first ->
            chapters.forEach { second ->
                chapters.forEach { third ->
                    if (comparator(first, second) <= 0 && comparator(second, third) <= 0) {
                        (comparator(first, third) <= 0) shouldBe true
                    }
                }
            }
        }
    }

    @Test
    fun `title sort supports descending sequence order`() {
        displayedTitlesSorted(
            "N's A COLORS #2 [汉化]",
            "N's A COLORS #10 [汉化]",
            "N's A COLORS #3 [汉化]",
            descending = true,
        ) shouldBe listOf(
            "N's A COLORS #10 [汉化]",
            "N's A COLORS #3 [汉化]",
            "N's A COLORS #2 [汉化]",
        )
    }

    @Test
    fun `title sort does not multiply trailing digits when metadata brackets are mixed`() {
        displayedTitlesSorted(
            "小女孩 14",
            "小女孩 7 [无修]",
            "小女孩 10",
            "小女孩 2",
            "小女孩 (总集篇 1-3)",
            "小女孩",
        ) shouldBe listOf(
            "小女孩",
            "小女孩 (总集篇 1-3)",
            "小女孩 2",
            "小女孩 7 [无修]",
            "小女孩 10",
            "小女孩 14",
        )
    }

    @Test
    fun `title sort orders CL-orz style prefixes and decimal episodes without roman collision`() {
        displayedTitlesSorted(
            "CL-orz 14 (魔法少女小圆) [无修]",
            "CL-orz 13 - YOU CAN (NOT) ADVANCE. (新世纪福音战士) [无修]",
            "CL-orz 04 (圣诞之吻) [无修]",
            "CL-orz 6.0 you can (not) advance. (新世纪福音战士) [无修]",
            "CL-orz 8.0 - you can (not) advance. (新世纪福音战士) [无修]",
            "CL-orz'1 (君吻)",
        ) shouldBe listOf(
            "CL-orz'1 (君吻)",
            "CL-orz 04 (圣诞之吻) [无修]",
            "CL-orz 6.0 you can (not) advance. (新世纪福音战士) [无修]",
            "CL-orz 8.0 - you can (not) advance. (新世纪福音战士) [无修]",
            "CL-orz 13 - YOU CAN (NOT) ADVANCE. (新世纪福音战士) [无修]",
            "CL-orz 14 (魔法少女小圆) [无修]",
        )
        displayedTitlesSorted(
            "CL-orz #10 (新世纪福音战士)",
            "CL-orz #04 (圣诞之吻)",
            "CL-orz #05 (圣诞之吻)",
        ) shouldBe listOf(
            "CL-orz #04 (圣诞之吻)",
            "CL-orz #05 (圣诞之吻)",
            "CL-orz #10 (新世纪福音战士)",
        )
    }

    @Test
    fun `title sort keeps unnumbered english titles ending with roman letter before sequels`() {
        displayedTitlesSorted(
            "TAKAO OF BLUE STEEL 02 (苍蓝钢铁的琶音)",
            "TAKAO OF BLUE STEEL (苍蓝钢铁的琶音)",
        ) shouldBe listOf(
            "TAKAO OF BLUE STEEL (苍蓝钢铁的琶音)",
            "TAKAO OF BLUE STEEL 02 (苍蓝钢铁的琶音)",
        )
        displayedTitlesSorted(
            "NPC奸 MOD 2 (上古卷轴5：天际) [无修]",
            "NPC奸 MOD (上古卷轴5：天际)",
        ) shouldBe listOf(
            "NPC奸 MOD (上古卷轴5：天际)",
            "NPC奸 MOD 2 (上古卷轴5：天际) [无修]",
        )
    }

    @Test
    fun `title sort keeps numeric range collections before later single chapters`() {
        displayedTitlesSorted(
            "今泉家 8",
            "今泉家 7 [无修]",
            "今泉家 1~7 [无修]",
        ) shouldBe listOf(
            "今泉家 1~7 [无修]",
            "今泉家 7 [无修]",
            "今泉家 8",
        )
    }

    @Test
    fun `title sort normalizes fullwidth digits numerically and in sequence markers`() {
        displayedTitlesSorted(
            "第１０话",
            "第２话",
            "第1话",
            "第３话",
        ) shouldBe listOf(
            "第1话",
            "第２话",
            "第３话",
            "第１０话",
        )
        displayedTitlesSorted(
            "１０话",
            "２话",
            "1话",
        ) shouldBe listOf(
            "1话",
            "２话",
            "１０话",
        )
    }

    @Test
    fun `title sort places unnumbered subtitle entries before numbered sequels without inverting bare base`() {
        displayedTitlesSorted(
            "魔王城的魅魔 2 ～VS.圣骑士～ [无修]",
            "魔王城的魅魔 3 ～VS.恩恩爱爱催眠术师～",
            "魔王城的魅魔 ～VS.淫纹术师～ [无修]",
        ) shouldBe listOf(
            "魔王城的魅魔 ～VS.淫纹术师～ [无修]",
            "魔王城的魅魔 2 ～VS.圣骑士～ [无修]",
            "魔王城的魅魔 3 ～VS.恩恩爱爱催眠术师～",
        )
        displayedTitlesSorted(
            "Tiny Evil 2 [无修]",
            "Tiny Evil - 天然抖S雌小鬼",
            "Tiny Evil [无修]",
            "Tiny Evil 3 [无修]",
        ) shouldBe listOf(
            "Tiny Evil [无修]",
            "Tiny Evil - 天然抖S雌小鬼",
            "Tiny Evil 2 [无修]",
            "Tiny Evil 3 [无修]",
        )
        displayedTitlesSorted(
            "笼中的伊莉雅酱 ～体操服～ (魔法少女☆伊莉雅)",
            "笼中的伊莉雅酱 (魔法少女☆伊莉雅)",
            "笼中的伊莉雅酱 ～婚纱～ (魔法少女☆伊莉雅)",
        ).first() shouldBe "笼中的伊莉雅酱 (魔法少女☆伊莉雅)"
        displayedTitlesSorted(
            "笼中的伊莉雅酱 ～Beta～ (魔法少女☆伊莉雅)",
            "笼中的伊莉雅酱 (魔法少女☆伊莉雅)",
            "笼中的伊莉雅酱 ～Alpha～ (魔法少女☆伊莉雅)",
        ) shouldBe listOf(
            "笼中的伊莉雅酱 (魔法少女☆伊莉雅)",
            "笼中的伊莉雅酱 ～Alpha～ (魔法少女☆伊莉雅)",
            "笼中的伊莉雅酱 ～Beta～ (魔法少女☆伊莉雅)",
        )
        displayedTitlesSorted(
            "浊音 2 (五等分的新娘)",
            "浊音 -咒术催眠- (咒术回战)",
            "浊音 4 (偶像大师)",
        ) shouldBe listOf(
            "浊音 -咒术催眠- (咒术回战)",
            "浊音 2 (五等分的新娘)",
            "浊音 4 (偶像大师)",
        )
        ChapterTitleSortRules.sortKey("括号21！～From Remilia～") shouldBe "括号21！～From Remilia～"
    }

    @Test
    fun `legacy translated sorting mode is treated as title sorting`() {
        val manga = Manga.create().copy(chapterFlags = Manga.CHAPTER_SORTING_TRANSLATED_LEGACY)

        manga.sorting shouldBe Manga.CHAPTER_SORTING_ALPHABET
    }

    private fun displayedTitlesSorted(vararg titles: String, descending: Boolean = false): List<String> {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_ALPHABET or
                Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY or
                if (descending) Manga.CHAPTER_SORT_DESC else Manga.CHAPTER_SORT_ASC,
        )
        return titles.mapIndexed { index, title -> chapter(index.toLong() + 1, "original-$index", title) }
            .sortedWith(getChapterSort(manga))
            .map { it.translatedNameOrNull.orEmpty() }
    }

    private fun originalTitlesSorted(vararg titles: String): List<String> {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_ALPHABET or Manga.CHAPTER_DISPLAY_NAME or Manga.CHAPTER_SORT_ASC,
        )
        return titles.mapIndexed { index, title -> chapter(index.toLong() + 1, title, "unused-$index") }
            .sortedWith(getChapterSort(manga))
            .map { it.name }
    }

    private fun chapter(id: Long, name: String, translatedName: String?): Chapter {
        return Chapter.create().copy(id = id, name = name, translatedName = translatedName)
    }
}
