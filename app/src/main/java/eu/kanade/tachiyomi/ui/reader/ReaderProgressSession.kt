package eu.kanade.tachiyomi.ui.reader

import java.util.concurrent.ConcurrentHashMap

internal class ReaderProgressSession {

    private val settledPages = ConcurrentHashMap<Long, Int>()
    private val userSettledChapters = ConcurrentHashMap.newKeySet<Long>()

    fun recordInitial(chapterId: Long, pageIndex: Int) {
        settledPages.putIfAbsent(chapterId, pageIndex)
    }

    fun recordSettled(chapterId: Long, pageIndex: Int) {
        settledPages[chapterId] = pageIndex
        userSettledChapters.add(chapterId)
    }

    fun beginEntry(chapterId: Long) {
        settledPages.remove(chapterId)
        userSettledChapters.remove(chapterId)
    }

    fun adjustForRemovedPages(chapterId: Long, removedPageIndexes: List<Int>, totalPages: Int) {
        val pageIndex = settledPages[chapterId] ?: return
        val adjusted = pageIndex - removedPageIndexes.count { it < pageIndex }
        settledPages[chapterId] = adjusted.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    }

    fun getSettled(chapterId: Long): Int? = settledPages[chapterId]

    /**
     * 退出兜底落盘仅在用户真实翻页/滑稳过（[recordSettled]）后才返回页码；
     * 仅打开停留一页未翻（仅有 [recordInitial]）时返回 `null`，绝不拿旧内存页码反向覆盖数据库或跨端新进度。
     */
    fun getForExit(chapterId: Long): Int? =
        if (chapterId in userSettledChapters) settledPages[chapterId] else null
}
