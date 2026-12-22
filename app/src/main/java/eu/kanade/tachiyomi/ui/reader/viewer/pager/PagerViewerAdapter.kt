package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.view.View
import android.view.ViewGroup
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.viewer.ChapterSlot
import eu.kanade.tachiyomi.ui.reader.viewer.ChapterStripTracker
import eu.kanade.tachiyomi.ui.reader.viewer.calculateChapterGap
import eu.kanade.tachiyomi.util.system.createReaderThemeContext
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import tachiyomi.core.common.util.system.logcat
import tachiyomi.source.local.isLocal

/**
 * Pager adapter used by this [viewer] to where [ViewerChapters] updates are posted.
 */
class PagerViewerAdapter(private val viewer: PagerViewer) : ViewPagerAdapter() {

    /**
     * List of currently set items.
     */
    var items: MutableList<Any> = mutableListOf()
        private set

    /**
     * Holds preprocessed items so they don't get removed when changing chapter
     */
    private val preprocessed = PagerPageSplits()

    var prevTransition: ChapterTransition.Prev? = null
        private set

    var nextTransition: ChapterTransition.Next? = null
        private set

    var currentChapter: ReaderChapter? = null

    private val stripTracker = ChapterStripTracker()

    val currentStripId: Long
        get() = stripTracker.current?.curr ?: -1L

    internal fun slotOf(stripId: Long): ChapterSlot? = stripTracker.slotOf(stripId)

    /**
     * Context that has been wrapped to use the correct theme values based on the
     * current app theme and reader background color
     */
    private var readerThemedContext = viewer.activity.createReaderThemeContext()

    /**
     * Updates this adapter with the given [chapters]. It handles setting a few pages of the
     * next/previous chapter to allow seamless transitions and inverting the pages if the viewer
     * has R2L direction.
     */
    fun setChapters(chapters: ViewerChapters, forceTransition: Boolean, activeStripId: Long? = null) {
        val stripIds = stripTracker.update(chapters, activeStripId)
        val newItems = mutableListOf<Any>()

        // Forces chapter transition if there is missing chapters
        val isLocalSource = viewer.activity.viewModel.manga?.isLocal() == true
        val prevHasMissingChapters = calculateChapterGap(
            chapters.currChapter,
            chapters.prevChapter,
            isLocalSource,
        ) > 0
        val nextHasMissingChapters = calculateChapterGap(
            chapters.nextChapter,
            chapters.currChapter,
            isLocalSource,
        ) > 0

        // Add previous chapter pages and transition
        val prevStripId = stripIds.prev
        if (prevStripId != null) {
            chapters.prevChapter?.pages?.mapTo(newItems) { PagerPageItem(it, prevStripId) }
        }

        // Skip transition page if the chapter is loaded & current page is not a transition page
        prevTransition = ChapterTransition.Prev(chapters.currChapter, chapters.prevChapter)
            .also {
                if (
                    prevStripId == null ||
                    prevHasMissingChapters ||
                    forceTransition ||
                    chapters.prevChapter?.state !is ReaderChapter.State.Loaded
                ) {
                    newItems.add(it)
                }
            }

        var insertPageLastPage: InsertPage? = null

        // Add current chapter.
        val currPages = chapters.currChapter.pages
        if (currPages != null) {
            val pages = currPages.toMutableList()

            val lastPage = pages.last()

            // Insert preprocessed pages into current page list
            preprocessed.forChapter(chapters.currChapter.chapter.id)
                .forEach { page ->
                    if (lastPage.index == page.index) {
                        insertPageLastPage = page
                    }
                    pages.add(page.index + 1, page)
                }

            pages.mapTo(newItems) { PagerPageItem(it, stripIds.curr) }
        }

        currentChapter = chapters.currChapter

        // Add next chapter transition and pages.
        val nextStripId = stripIds.next
        nextTransition = ChapterTransition.Next(chapters.currChapter, chapters.nextChapter)
            .also {
                if (
                    nextStripId == null ||
                    nextHasMissingChapters ||
                    forceTransition ||
                    chapters.nextChapter?.state !is ReaderChapter.State.Loaded
                ) {
                    newItems.add(it)
                }
            }

        if (nextStripId != null) {
            chapters.nextChapter?.pages?.mapTo(newItems) { PagerPageItem(it, nextStripId) }
        }

        val currentItem = items.getOrNull(viewer.pager.currentItem)

        // Resets double-page splits, else insert pages get misplaced
        items.removeAll { (it as? PagerPageItem)?.page is InsertPage }

        if (viewer is R2LPagerViewer) {
            newItems.reverse()
        }

        val adjacentChapterIds = setOfNotNull(chapters.prevChapter?.chapter?.id, chapters.nextChapter?.chapter?.id)
        preprocessed.retainChapters(adjacentChapterIds)
        items = newItems
        notifyDataSetChanged()

        val currentPosition = items.indexOf(currentItem)
        if (currentPosition != -1 && currentPosition != viewer.pager.currentItem) {
            viewer.pager.setCurrentItem(currentPosition, false)
        }

        // Will skip insert page otherwise
        if (insertPageLastPage != null) {
            viewer.moveToPage(insertPageLastPage)
        }
    }

    /**
     * Returns the amount of items of the adapter.
     */
    override fun getCount(): Int {
        return items.size
    }

    /**
     * Creates a new view for the item at the given [position].
     */
    override fun createView(container: ViewGroup, position: Int): View {
        return when (val item = items[position]) {
            is PagerPageItem -> PagerPageHolder(readerThemedContext, viewer, item)
            is ChapterTransition -> PagerTransitionHolder(readerThemedContext, viewer, item)
            else -> throw NotImplementedError("Holder for ${item.javaClass} not implemented")
        }
    }

    /**
     * Returns the current position of the given [view] on the adapter.
     */
    override fun getItemPosition(view: Any): Int {
        if (view is PositionableView) {
            val position = items.indexOf(view.item)
            if (position != -1) {
                return position
            } else {
                logcat { "Position for ${view.item} not found" }
            }
        }
        return POSITION_NONE
    }

    fun findPagePosition(page: ReaderPage, preferredStripId: Long = currentStripId): Int {
        if (preferredStripId >= 0L) {
            val preferred = items.indexOfFirst {
                it is PagerPageItem && it.stripId == preferredStripId && it.page === page
            }
            if (preferred != -1) return preferred
        }
        return items.indexOfFirst { it is PagerPageItem && it.page === page }
    }

    fun onPageSplit(currentPage: Any?, newPage: InsertPage) {
        if (currentPage !is ReaderPage) return

        val currentIndex = findPagePosition(currentPage)
        if (currentIndex == -1) return
        val currentPageItem = items[currentIndex] as? PagerPageItem ?: return

        // Put aside preprocessed pages for next chapter so they don't get removed when changing chapter
        if (currentPageItem.stripId != currentStripId) {
            preprocessed.add(newPage)
            return
        }

        val placeAtIndex = when (viewer) {
            is L2RPagerViewer,
            is VerticalPagerViewer,
            -> currentIndex + 1
            else -> currentIndex
        }

        // It will enter a endless cycle of insert pages
        if (
            viewer is R2LPagerViewer &&
            placeAtIndex - 1 >= 0 &&
            (items[placeAtIndex - 1] as? PagerPageItem)?.page is InsertPage
        ) {
            return
        }

        // Same here it will enter a endless cycle of insert pages
        if ((items.getOrNull(placeAtIndex) as? PagerPageItem)?.page is InsertPage) {
            return
        }

        items.add(placeAtIndex, PagerPageItem(newPage, currentPageItem.stripId))

        notifyDataSetChanged()
    }

    fun cleanupPageSplit() {
        items.removeAll { (it as? PagerPageItem)?.page is InsertPage }
        notifyDataSetChanged()
    }

    fun refresh() {
        readerThemedContext = viewer.activity.createReaderThemeContext()
    }
}

class PagerPageItem(
    val page: ReaderPage,
    val stripId: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PagerPageItem) return false
        return stripId == other.stripId && page === other.page
    }

    override fun hashCode(): Int {
        var result = stripId.hashCode()
        result = 31 * result + System.identityHashCode(page)
        return result
    }
}

internal class PagerPageSplits {
    private val pages = mutableMapOf<Pair<Long?, Int>, InsertPage>()

    fun add(page: InsertPage) {
        pages.putIfAbsent(page.chapter.chapter.id to page.index, page)
    }

    fun forChapter(chapterId: Long?): List<InsertPage> = pages.values
        .filter { it.chapter.chapter.id == chapterId }
        .sortedByDescending { it.index }

    fun retainChapters(chapterIds: Set<Long>) {
        pages.keys.retainAll { it.first in chapterIds }
    }
}
