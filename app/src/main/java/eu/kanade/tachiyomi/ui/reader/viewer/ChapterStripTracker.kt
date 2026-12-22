package eu.kanade.tachiyomi.ui.reader.viewer

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters

internal enum class ChapterSlot {
    PREV,
    CURR,
    NEXT,
}

internal data class ChapterStripIds(
    val prev: Long?,
    val curr: Long,
    val next: Long?,
) {
    fun slotOf(stripId: Long): ChapterSlot? = when (stripId) {
        curr -> ChapterSlot.CURR
        prev -> ChapterSlot.PREV
        next -> ChapterSlot.NEXT
        else -> null
    }
}

/**
 * 为阅读器当前挂载的三段篇目（上一篇 / 当前篇 / 下一篇）维护稳定的物理条带标识。
 *
 * 两篇合集开启双向循环时，prevChapter 与 nextChapter 指向同一篇；赋予独立 stripId 后，
 * 同一篇目的页面可安全同时出现在首尾而不会引发 DiffUtil 或位置查找冲突。
 * 连续跨篇时，仍留在视口内的相邻条带沿用原 stripId，避免 ViewHolder 被回收重绑或视口跳动。
 */
internal class ChapterStripTracker {

    private var nextStripId = 1L
    private var prevChapter: ReaderChapter? = null
    private var currChapter: ReaderChapter? = null
    private var nextChapter: ReaderChapter? = null
    var current: ChapterStripIds? = null
        private set

    fun update(chapters: ViewerChapters, activeStripId: Long? = null): ChapterStripIds {
        val oldIds = current
        val newIds = when {
            oldIds == null -> freshIds(chapters)
            chapters.currChapter === currChapter -> ChapterStripIds(
                prev = when {
                    chapters.prevChapter == null -> null
                    chapters.prevChapter === prevChapter && oldIds.prev != null -> oldIds.prev
                    else -> alloc()
                },
                curr = oldIds.curr,
                next = when {
                    chapters.nextChapter == null -> null
                    chapters.nextChapter === nextChapter && oldIds.next != null -> oldIds.next
                    else -> alloc()
                },
            )
            isForwardStep(chapters, oldIds, activeStripId) -> ChapterStripIds(
                prev = if (chapters.prevChapter != null && chapters.prevChapter === currChapter) {
                    oldIds.curr
                } else {
                    chapters.prevChapter?.let { alloc() }
                },
                curr = oldIds.next!!,
                next = chapters.nextChapter?.let { alloc() },
            )
            isBackwardStep(chapters, oldIds, activeStripId) -> ChapterStripIds(
                prev = chapters.prevChapter?.let { alloc() },
                curr = oldIds.prev!!,
                next = if (chapters.nextChapter != null && chapters.nextChapter === currChapter) {
                    oldIds.curr
                } else {
                    chapters.nextChapter?.let { alloc() }
                },
            )
            else -> freshIds(chapters)
        }

        prevChapter = chapters.prevChapter
        currChapter = chapters.currChapter
        nextChapter = chapters.nextChapter
        current = newIds
        return newIds
    }

    fun slotOf(stripId: Long): ChapterSlot? = current?.slotOf(stripId)

    private fun isForwardStep(
        chapters: ViewerChapters,
        oldIds: ChapterStripIds,
        activeStripId: Long?,
    ): Boolean {
        if (oldIds.next == null || chapters.currChapter !== nextChapter) return false
        if (activeStripId != null) {
            return activeStripId == oldIds.next
        }
        return chapters.currChapter !== prevChapter
    }

    private fun isBackwardStep(
        chapters: ViewerChapters,
        oldIds: ChapterStripIds,
        activeStripId: Long?,
    ): Boolean {
        if (oldIds.prev == null || chapters.currChapter !== prevChapter) return false
        if (activeStripId != null) {
            return activeStripId == oldIds.prev
        }
        return chapters.currChapter !== nextChapter
    }

    private fun freshIds(chapters: ViewerChapters): ChapterStripIds {
        return ChapterStripIds(
            prev = chapters.prevChapter?.let { alloc() },
            curr = alloc(),
            next = chapters.nextChapter?.let { alloc() },
        )
    }

    private fun alloc(): Long = nextStripId++
}
