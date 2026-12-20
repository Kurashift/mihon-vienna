package eu.kanade.tachiyomi.ui.reader.model

data class ViewerChapters(
    val currChapter: ReaderChapter,
    val prevChapter: ReaderChapter?,
    val nextChapter: ReaderChapter?,
) {

    /**
     * 两篇合集开启向后循环并在末篇时，prevChapter 与 nextChapter 会指向同一篇。
     * Adapter 不能把同一批 ReaderPage 实例同时放进首尾，否则 DiffUtil 与位置查找会冲突，
     * 因此此时优先保留尾部的向后循环页面，头部只保留上一篇过渡页。
     */
    val hasSharedAdjacentChapter: Boolean
        get() = prevChapter != null && prevChapter === nextChapter

    fun ref() {
        currChapter.ref()
        prevChapter?.ref()
        nextChapter?.ref()
    }

    fun unref() {
        currChapter.unref()
        prevChapter?.unref()
        nextChapter?.unref()
    }
}
