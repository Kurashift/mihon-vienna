package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.animation.ObjectAnimator
import android.graphics.PointF
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewTreeObserver
import androidx.core.app.ActivityCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.WebtoonLayoutManager
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.reader.ChapterEntryDirection
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.ChapterSlot
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Implementation of a [Viewer] to display pages with a [RecyclerView].
 */
class WebtoonViewer(val activity: ReaderActivity, val isContinuous: Boolean = true) : Viewer {

    val downloadManager: DownloadManager by injectLazy()

    private val scope = MainScope()

    /**
     * Recycler view used by this viewer.
     */
    val recycler = WebtoonRecyclerView(activity)

    /**
     * Frame containing the recycler view.
     */
    private val frame = WebtoonFrame(activity)

    /**
     * Distance to scroll when the user taps on one side of the recycler view.
     */
    private val scrollDistance = activity.resources.displayMetrics.heightPixels * 3 / 4

    /**
     * Layout manager of the recycler view.
     */
    private val layoutManager = WebtoonLayoutManager(activity, scrollDistance)

    /**
     * Configuration used by this viewer, like allow taps, or crop image borders.
     */
    val config = WebtoonConfig(scope)

    /**
     * Adapter of the recycler view.
     */
    private val adapter = WebtoonAdapter(this)

    /**
     * Currently active item. It can be a chapter page or a chapter transition.
     */
    private var currentPage: Any? = null

    /**
     * State of the reader's first-frame alignment. The frame starts transparent and
     * non-interactive, then is shown only after the target image has decoded and settled.
     */
    private var positioning: InitialPositioning = InitialPositioning.NotStarted

    /**
     * Set true while the explicit initial target remains authoritative. Late image/layout scroll
     * callbacks cannot replace it with a center-derived page; the lock is released by the first
     * real user navigation.
     */
    private var suppressInitialScrollCallbacks = false

    /**
     * True while an adapter refresh is restoring the same visible item to the same screen offset.
     * Scroll callbacks caused by that layout pass must not select a page or switch chapters.
     */
    private var restoringViewportAnchor = false
    private var awaitingAnchorLayout = false
    private var anchorPendingScrollY = 0

    private var viewportAnchorGeneration = 0

    /**
     * Height of the target page observed on the previous alignment pass, used to detect that the
     * decoded height has settled before revealing. -1 means no prior observation yet.
     */
    private var previousInitialPageHeight = -1

    private var stableInitialLayoutFrames = 0

    /**
     * Token of the alignment pass allowed to act. A pass is driven either by the next RecyclerView
     * layout or by the fallback frame callback; bumping this on every pass turns the losing
     * callback into a no-op instead of a second pass measured outside a layout.
     */
    private var initialPassToken = 0

    /** Uptime after which alignment stops insisting and reveals what has been measured so far. */
    private var initialAlignDeadline = 0L

    /** Frames the post-reveal anchor may still cancel before it lets the frame through. */
    private var initialAnchorFrames = 0

    private var initialAnchorPageIdentity: PageIdentity? = null
    private var initialAnchorPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var initialGesturePageIdentity: PageIdentity? = null
    private var lastScrollDirection = 0

    private val threshold: Int =
        Injekt.get<ReaderPreferences>()
            .readerHideThreshold
            .get()
            .threshold

    init {
        recycler.setItemViewCacheSize(RECYCLER_VIEW_CACHE_SIZE)
        recycler.doubleTapAnimDuration = config.doubleTapAnimDuration
        // Laid out but transparent and non-interactive until the resumed page is aligned to its
        // final height, so the page image can decode before anything shows and there is no jump.
        recycler.isVisible = true
        frame.isEnabled = false
        recycler.isEnabled = false
        recycler.alpha = 0f
        recycler.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        recycler.isFocusable = false
        recycler.itemAnimator = null
        recycler.layoutManager = layoutManager
        recycler.adapter = adapter
        recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    // Nothing may update progress until the initial frame is revealed.
                    if (positioning != InitialPositioning.Ready) return
                    if (recycler.isZoomAnimating) return

                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        viewportAnchorGeneration++
                        restoringViewportAnchor = false
                        awaitingAnchorLayout = false
                        anchorPendingScrollY = 0
                        releaseInitialPageAnchor()
                    }
                    if (restoringViewportAnchor) return
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        // Ignore programmatic and late layout settling until the user deliberately
                        // navigates away from the explicit initial target.
                        if (suppressInitialScrollCallbacks) return
                        val candidate = currentVisibleItem(lastScrollDirection)
                        val item = constrainToScrollDirection(candidate, lastScrollDirection)
                        val userInitiated = lastScrollDirection != 0
                        selectCurrentItem(item, userInitiated = userInitiated)
                        if (item is WebtoonPageItem) {
                            activity.onScrollSettled(item.page, userInitiated = userInitiated)
                        } else if (item is ChapterTransition.Next && userInitiated) {
                            // 甩滑直接停稳在篇末过渡条上时，把上一章末页交由状态机结算，防止未停在末页图片上导致漏标已读
                            val lastPage = item.from.pages?.lastOrNull()
                            if (lastPage != null) {
                                activity.onScrollSettled(lastPage, userInitiated = true)
                            }
                        }
                        lastScrollDirection = 0
                    }
                }

                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (positioning != InitialPositioning.Ready) return
                    if (recycler.isZoomAnimating) return
                    if (suppressInitialScrollCallbacks) return
                    if (restoringViewportAnchor) {
                        if (awaitingAnchorLayout && dy != 0) {
                            anchorPendingScrollY += dy
                        }
                        return
                    }
                    if (dy != 0) {
                        val direction = when {
                            recycler.scrollGestureDirection != 0 -> recycler.scrollGestureDirection
                            lastScrollDirection != 0 -> lastScrollDirection
                            recyclerView.scrollState != RecyclerView.SCROLL_STATE_IDLE -> dy
                            else -> 0
                        }
                        if (direction != 0) {
                            lastScrollDirection = direction
                            onScrolled(scrollDelta = direction)
                        }
                    }

                    if ((dy > threshold || dy < -threshold) && activity.viewModel.state.value.menuVisible) {
                        activity.hideMenu()
                    }
                    if (dy < 0) {
                        val firstIndex = layoutManager.findFirstVisibleItemPosition()
                        val firstItem = adapter.items.getOrNull(firstIndex)
                        if (firstItem is ChapterTransition.Prev && firstItem.to != null) {
                            activity.requestPreloadChapter(firstItem.to)
                        }
                    }
                    if (dy > 0) {
                        val lastVisibleIndex = layoutManager.findLastVisibleItemPosition()
                        val lastVisibleItem = adapter.items.getOrNull(lastVisibleIndex)
                        if (lastVisibleItem is ChapterTransition.Next && lastVisibleItem.to != null) {
                            activity.requestPreloadChapter(lastVisibleItem.to)
                        }
                    }
                    val lastIndex = layoutManager.findLastEndVisibleItemPosition()
                    val lastItem = adapter.items.getOrNull(lastIndex)
                    if (lastItem is ChapterTransition.Next && lastItem.to == null) {
                        activity.showMenu()
                    }
                }
            },
        )
        recycler.tapListener = tap@{ event ->
            // Right after a swipe jump the activity is re-created; ignore taps that
            // are just residue of the jump so the menu can't pop open by accident.
            if (activity.isSwipeJumpTapSuppressed()) return@tap
            // While the reader menu is open, a tap anywhere just closes it instead of scrolling.
            if (activity.viewModel.state.value.menuVisible) {
                activity.hideMenu()
                return@tap
            }
            // Normalize by the view's layout size. In landscape webtoon the recycler is
            // scaled and translated, so raw screen coordinates would fall outside the
            // navigation zones. The event already carries local, unscaled content
            // coordinates, which map to [0, 1] for both axes and every scale.
            val pos = PointF(
                event.x / recycler.width,
                event.y / recycler.height,
            )
            when (config.navigator.getAction(pos)) {
                NavigationRegion.MENU -> activity.toggleMenu()
                NavigationRegion.NEXT, NavigationRegion.RIGHT -> scrollDown()
                NavigationRegion.PREV, NavigationRegion.LEFT -> scrollUp()
            }
        }
        recycler.longTapListener = f@{ event ->
            if (activity.viewModel.state.value.menuVisible || config.longTapEnabled) {
                val child = recycler.findChildViewUnder(event.x, event.y)
                if (child != null) {
                    val position = recycler.getChildAdapterPosition(child)
                    val item = adapter.items.getOrNull(position)
                    if (item is WebtoonPageItem) {
                        activity.onPageLongTap(item.page)
                        return@f true
                    }
                }
            }
            false
        }
        recycler.horizontalSwipeListener = { leftSwipe ->
            activity.onHorizontalSwipe(leftSwipe)
        }

        config.imagePropertyChangedListener = {
            refreshAdapter()
        }

        config.themeChangedListener = {
            ActivityCompat.recreate(activity)
        }

        config.doubleTapZoomChangedListener = {
            frame.doubleTapZoom = it
        }

        config.zoomPropertyChangedListener = {
            frame.zoomOutDisabled = it
        }

        config.navigationModeChangedListener = {
            val showOnStart = config.navigationOverlayOnStart || config.forceNavigationOverlay
            activity.binding.navigationOverlay.setNavigation(
                config.navigator,
                showOnStart,
                activity.swipeHintText(isWebtoon = true),
            )
        }

        frame.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        frame.addView(recycler)
    }

    private fun checkAllowPreload(item: WebtoonPageItem?): Boolean {
        // Page is transition page - preload allowed
        item ?: return true

        // Initial opening - preload allowed
        currentPage ?: return true

        val prevItem = adapter.items.firstOrNull()
        val prevChapter = (prevItem as? ChapterTransition.Prev)?.to ?: (prevItem as? WebtoonPageItem)?.page?.chapter
        val nextItem = adapter.items.lastOrNull()
        val nextChapter = (nextItem as? ChapterTransition.Next)?.to ?: (nextItem as? WebtoonPageItem)?.page?.chapter

        // Allow preload for
        // 1. Going between pages of same chapter
        // 2. Adjacent chapter pages (prev or next)
        return when (item.page.chapter) {
            (currentPage as? WebtoonPageItem)?.page?.chapter -> true
            prevChapter -> true
            nextChapter -> true
            else -> false
        }
    }

    /**
     * Returns the view this viewer uses.
     */
    override fun getView(): View {
        return frame
    }

    /**
     * Destroys this viewer. Called when leaving the reader or swapping viewers.
     */
    override fun destroy() {
        super.destroy()
        recycler.cancelZoomAnimation()
        releaseInitialPageAnchor(clearSelectionGuard = true)
        scope.cancel()
    }

    /**
     * Called from the RecyclerView listener when a [page] is marked as active. It notifies the
     * activity of the change and requests the preload of the next chapter if this is the last page.
     */
    private fun onPageSelected(
        item: WebtoonPageItem,
        allowPreload: Boolean,
        userInitiated: Boolean,
    ) {
        val page = item.page
        val pages = page.chapter.pages ?: return
        logcat { "onPageSelected: ${page.number}/${pages.size}" }
        val entryDirectionHint = when (adapter.slotOf(item.stripId)) {
            ChapterSlot.PREV -> ChapterEntryDirection.Backward
            ChapterSlot.NEXT -> ChapterEntryDirection.Forward
            else -> null
        }
        activity.onPageSelected(page, userInitiated, entryDirectionHint)

        if (allowPreload) {
            requestAdjacentPreload(item)
        }
    }

    /**
     * Starts loading an adjacent chapter while the reader is still several pages away from its
     * separator. Initial opening calls this only after the first frame is visible and stable.
     */
    private fun requestAdjacentPreload(item: WebtoonPageItem) {
        val page = item.page
        val pages = page.chapter.pages ?: return
        if (item.stripId != adapter.currentStripId) return

        if (page.index < ADJACENT_PRELOAD_PAGE_DISTANCE) {
            val firstItem = adapter.items.firstOrNull()
            val previousChapter = (firstItem as? ChapterTransition.Prev)?.to
                ?: (firstItem as? WebtoonPageItem)?.page?.chapter
            if (previousChapter != null && previousChapter != page.chapter) {
                activity.requestPreloadChapter(previousChapter)
            }
        }

        if (pages.lastIndex - page.index < ADJACENT_PRELOAD_PAGE_DISTANCE) {
            val lastItem = adapter.items.lastOrNull()
            val nextChapter = (lastItem as? ChapterTransition.Next)?.to
                ?: (lastItem as? WebtoonPageItem)?.page?.chapter
            if (nextChapter != null && nextChapter != page.chapter) {
                activity.requestPreloadChapter(nextChapter)
            }
        }
    }

    /**
     * Called from the RecyclerView listener when a [transition] is marked as active. It request the
     * preload of the destination chapter of the transition.
     */
    private fun onTransitionSelected(transition: ChapterTransition) {
        logcat { "onTransitionSelected: $transition" }
        val toChapter = transition.to
        if (toChapter != null) {
            logcat { "Request preload destination chapter because we're on the transition" }
            activity.requestPreloadChapter(toChapter)
        }
    }

    /**
     * Tells this viewer to set the given [chapters] as active. On the very first call it also
     * selects the target page and starts the initial positioning (waiting for that page's image).
     */
    override fun setChapters(chapters: ViewerChapters) {
        val anchorCandidates = if (positioning == InitialPositioning.Ready) captureViewportAnchors() else emptyList()
        if (anchorCandidates.isNotEmpty()) {
            restoringViewportAnchor = true
        }
        // Continuous reading drops a separator as soon as its adjacent chapter is ready. Keep it
        // while a transition is in the viewport, not merely while it is the selected item: a swipe
        // reaches the separator before the selection follows, and swapping it for a thin divider
        // under the user's finger is exactly the jump this refresh is supposed to prevent. Pager
        // modes still honor the global preference.
        val forceTransition = currentPage is ChapterTransition || viewportTouchesTransition()
        val activeItem = currentPage
        val activeStripId = (activeItem as? WebtoonPageItem)?.stripId
        adapter.setChapters(chapters, forceTransition, activeStripId)
        currentPage = findMatchingAdapterItem(activeItem) ?: activeItem
        val survivingAnchor = anchorCandidates.firstOrNull { adapterPositionOf(it.item) != -1 }
        if (survivingAnchor != null) {
            restoreViewportAnchor(survivingAnchor)
        } else {
            restoringViewportAnchor = false
            awaitingAnchorLayout = false
            anchorPendingScrollY = 0
        }
        if (positioning == InitialPositioning.Ready) {
            // Re-check adjacent preloading once the new chapter becomes current, so crossing into a
            // short chapter or flinging to the end before setChapters lands never deadlocks preload.
            (currentPage as? WebtoonPageItem)?.let(::requestAdjacentPreload)
        }
        if (positioning == InitialPositioning.NotStarted) {
            val pages = chapters.currChapter.pages ?: return
            val targetPage = pages[min(chapters.currChapter.requestedPage, pages.lastIndex)]
            val position = adapterPositionOf(targetPage, preferredStripId = adapter.currentStripId)
            if (position == -1) {
                positioning = InitialPositioning.Ready
                recycler.alpha = 1f
                frame.isEnabled = true
                recycler.isEnabled = true
                activity.onViewerContentReady()
                return
            }
            positioning = InitialPositioning.Waiting(targetPage.pageIdentity())
            layoutManager.scrollToPositionWithOffset(position, 0)

            scope.launch {
                // Keep fast opens silent, but reveal the loading indicator before a genuinely slow
                // decode or missing layout callback can make the previous reader look frozen.
                delay(INITIAL_LOADING_REVEAL_DELAY_MILLIS)
                if (positioning != InitialPositioning.Ready) {
                    activity.onViewerLoadingDelayed()
                }
            }
            scope.launch {
                // A very slow or missing decode callback must not leave the reader transparent
                // forever. The fallback still runs the normal measured alignment; it never reveals
                // the page directly at an unchecked offset.
                delay(INITIAL_REVEAL_WATCHDOG_MILLIS)
                forceInitialAlignment(targetPage)
            }
        }
    }

    /**
     * Captures candidate anchors before pages are inserted or removed. Preferring the top-most
     * visible item when it survives the rebuild keeps the visible top edge rock-steady during
     * continuous cross-chapter scrolling, falling back to the active item when the top item was
     * trimmed away.
     */
    private fun captureViewportAnchors(): List<ViewportAnchor> {
        val viewportTop = recycler.paddingTop
        val viewportBottom = recycler.height - recycler.paddingBottom
        val topAnchor = viewportTopAnchor(viewportTop)
        val activePosition = adapterPositionOf(currentPage)
        val activeView = activePosition
            .takeIf { it != -1 }
            ?.let(layoutManager::findViewByPosition)
        val activeItem = currentPage
        val activeOnScreen = activeView != null &&
            activeView.bottom > viewportTop &&
            activeView.top < viewportBottom
        val activeAnchor = if (activeOnScreen && activeItem != null) {
            ViewportAnchor(activeItem, activeView.top)
        } else {
            null
        }
        return buildList {
            if (topAnchor != null) add(topAnchor)
            if (activeAnchor != null && activeAnchor.item != topAnchor?.item) add(activeAnchor)
        }
    }

    /** The top-most attached item still covering the viewport top edge. */
    private fun viewportTopAnchor(viewportTop: Int): ViewportAnchor? {
        for (index in 0 until recycler.childCount) {
            val child = recycler.getChildAt(index)
            if (child.bottom <= viewportTop) continue
            val position = recycler.getChildAdapterPosition(child)
            val item = adapter.items.getOrNull(position) ?: continue
            return ViewportAnchor(item, child.top)
        }
        return null
    }

    /** Whether a chapter transition is currently intersecting the viewport. */
    private fun viewportTouchesTransition(): Boolean {
        val viewportTop = recycler.paddingTop
        val viewportBottom = recycler.height - recycler.paddingBottom
        for (index in 0 until recycler.childCount) {
            val child = recycler.getChildAt(index)
            if (child.bottom <= viewportTop || child.top >= viewportBottom) continue
            val position = recycler.getChildAdapterPosition(child)
            if (adapter.items.getOrNull(position) is ChapterTransition) return true
        }
        return false
    }

    /**
     * Restores a captured item to its exact measured offset in the first layout containing the
     * updated chapter list. A final pixel correction handles decorations and late layout offsets.
     */
    private fun restoreViewportAnchor(anchor: ViewportAnchor) {
        val position = adapterPositionOf(anchor.item)
        if (position == -1) {
            restoringViewportAnchor = false
            awaitingAnchorLayout = false
            anchorPendingScrollY = 0
            return
        }

        val generation = ++viewportAnchorGeneration
        awaitingAnchorLayout = true
        anchorPendingScrollY = 0
        recycler.doOnNextLayout {
            if (generation != viewportAnchorGeneration) return@doOnNextLayout
            awaitingAnchorLayout = false
            val expectedTop = anchor.top - anchorPendingScrollY
            anchorPendingScrollY = 0

            val restoredPosition = adapterPositionOf(anchor.item)
            val restoredView = restoredPosition
                .takeIf { it != -1 }
                ?.let(layoutManager::findViewByPosition)
            if (restoredView != null && recycler.scrollState != RecyclerView.SCROLL_STATE_DRAGGING) {
                val correction = restoredView.top - expectedTop
                if (correction != 0) {
                    recycler.scrollBy(0, correction)
                }
            }

            recycler.postOnAnimation {
                if (generation == viewportAnchorGeneration) {
                    restoringViewportAnchor = false
                }
            }
        }
        layoutManager.scrollToPositionWithOffset(position, anchor.top)
    }

    /** Restarts the measured alignment flow if a decode or layout callback was lost. */
    private fun forceInitialAlignment(page: ReaderPage) {
        val target = page.pageIdentity()
        val position = adapterPositionOf(page, preferredStripId = adapter.currentStripId)
        val holder = position
            .takeIf { it != -1 }
            ?.let { recycler.findViewHolderForAdapterPosition(it) as? WebtoonPageHolder }
        if (holder?.isImageLayoutReady != true) {
            activity.onViewerLoadingDelayed()
            return
        }
        when {
            isWaitingFor(target) -> alignInitialPage(page)
            isAligning(target) -> alignInitialPagePass(
                page,
                initialPageRemainingPasses = MAX_INITIAL_ALIGN_PASSES,
            )
            else -> Unit
        }
    }

    /**
     * Invoked once a page's image has actually decoded, or failed and laid out its error view.
     *
     * Both endings leave a laid-out holder with a real height, so both start the measured
     * alignment: a page that cannot load still reveals its retry UI instead of leaving the reader
     * transparent, and neither path reveals before the position has been verified.
     */
    fun onPageImageLoaded(page: ReaderPage) {
        if (!isWaitingFor(page.pageIdentity())) return
        alignInitialPage(page)
    }

    private fun isWaitingFor(target: PageIdentity): Boolean =
        (positioning as? InitialPositioning.Waiting)?.target == target

    private fun isAligning(target: PageIdentity): Boolean =
        (positioning as? InitialPositioning.Aligning)?.target == target

    /**
     * Aligns the resumed page to its resting offset (top for the first page, bottom for the last,
     * centered otherwise) and reveals the reader once the alignment layout has settled, so the
     * frame shown is already correct. Idempotent: only the first call for a given Waiting page
     * takes effect, so the decode callback and the timeout cannot double-fire.
     *
     * Runs a bounded number of layout passes: each pass re-reads the target page's current height
     * and layout top, recomputes the desired offset, and only reveals once the height has
     * stabilized and the page sits within one pixel of its target. This converges on the page's
     * final decoded height even when the first pass still observes a stale placeholder height.
     */
    private fun alignInitialPage(page: ReaderPage) {
        val target = page.pageIdentity()
        if (!isWaitingFor(target)) return
        positioning = InitialPositioning.Aligning(target)
        // The budget covers convergence only. It starts here, after the image decoded, so a slow
        // load never eats into it and forces an early reveal of an unmeasured page.
        initialAlignDeadline = SystemClock.uptimeMillis() + INITIAL_ALIGN_BUDGET_MILLIS
        previousInitialPageHeight = -1
        stableInitialLayoutFrames = 0
        alignInitialPagePass(page, initialPageRemainingPasses = MAX_INITIAL_ALIGN_PASSES)
    }

    /**
     * One alignment pass. Waits for the next layout, then either reveals (when height settled and
     * the page is within tolerance of its target top) or corrects the measured top delta and
     * recurses. The pixel correction runs after layout so LinearLayoutManager cannot replace the
     * requested anchor while filling the chapter transition at the end of its layout pass.
     */
    private fun alignInitialPagePass(page: ReaderPage, initialPageRemainingPasses: Int) {
        val target = page.pageIdentity()
        if (!isAligning(target)) return
        if (initialPageRemainingPasses <= 0) {
            finishInitialAlignment(page)
            return
        }

        // One pass may act only once. The layout callback is the normal driver; the posted
        // fallback below exists because a requestLayout() issued from inside a layout pass is
        // dropped, which used to end the chain and leave the reader transparent.
        val token = ++initialPassToken
        var acted = false

        fun onLayoutReady() {
            if (acted || token != initialPassToken) return
            acted = true
            if (!isAligning(target)) return

            val alignedPosition = adapterPositionOf(page, preferredStripId = adapter.currentStripId)
            val alignedPage = (adapter.items.getOrNull(alignedPosition) as? WebtoonPageItem)?.page ?: page
            val holder = alignedPosition
                .takeIf { it != -1 }
                ?.let { recycler.findViewHolderForAdapterPosition(it) }
            val pageHeight = holder?.itemView?.height ?: 0
            val holderTop: Int? = holder?.itemView?.top

            if (holder != null && recycler.ensureInitialLandscapeScale(holder.itemView)) {
                previousInitialPageHeight = -1
                stableInitialLayoutFrames = 0
                recycler.postOnAnimation {
                    alignInitialPagePass(page, initialPageRemainingPasses - 1)
                }
                return
            }

            val desiredTop = targetTop(alignedPage, pageHeight)
            val previousExtent = previousInitialPageHeight
            val positionReady = WebtoonPageSelection.isInitialPositionReady(
                pageExtent = pageHeight,
                currentStart = holderTop,
                targetStart = desiredTop,
            )
            val nextStableFrames = if (pageHeight > 0 && previousExtent == pageHeight && positionReady) {
                stableInitialLayoutFrames + 1
            } else {
                0
            }
            stableInitialLayoutFrames = nextStableFrames
            previousInitialPageHeight = pageHeight

            if (
                WebtoonPageSelection.isInitialAlignSettled(
                    previousExtent = previousExtent,
                    currentExtent = pageHeight,
                    currentStart = holderTop,
                    targetStart = desiredTop,
                    stableFrames = nextStableFrames,
                    requiredStableFrames = REQUIRED_INITIAL_STABLE_FRAMES,
                )
            ) {
                revealNow(page)
                return
            }

            recycler.postOnAnimation {
                if (!isAligning(target)) return@postOnAnimation

                val currentPosition = adapterPositionOf(page, preferredStripId = adapter.currentStripId)
                val currentPage = (adapter.items.getOrNull(currentPosition) as? WebtoonPageItem)?.page ?: page
                val currentHolder = currentPosition
                    .takeIf { it != -1 }
                    ?.let { recycler.findViewHolderForAdapterPosition(it) }
                if (currentHolder == null) {
                    if (currentPosition != -1) {
                        layoutManager.scrollToPositionWithOffset(currentPosition, 0)
                    }
                } else {
                    val correction = currentHolder.itemView.top -
                        targetTop(currentPage, currentHolder.itemView.height)
                    if (correction != 0) {
                        recycler.scrollBy(0, correction)
                    }
                }
                alignInitialPagePass(page, initialPageRemainingPasses - 1)
            }
        }

        recycler.doOnNextLayout { onLayoutReady() }
        // Runs after this frame's traversal and never measures: it only forces the layout the chain
        // is waiting for, so the next pass still reads geometry from a real layout pass.
        recycler.post {
            if (acted || token != initialPassToken) return@post
            recycler.requestLayout()
            if (initialPageRemainingPasses > 1) {
                recycler.postOnAnimation {
                    if (token == initialPassToken) {
                        alignInitialPagePass(page, initialPageRemainingPasses - 1)
                    }
                }
            } else {
                finishInitialAlignment(page)
            }
        }
    }

    /**
     * Applies one last correction from the currently measured holder, then lets [revealNow] decide
     * whether the result may be shown. Only reached when the bounded pass loop ran out.
     */
    private fun finishInitialAlignment(page: ReaderPage) {
        val target = page.pageIdentity()
        if (!isAligning(target)) return
        val position = adapterPositionOf(page, preferredStripId = adapter.currentStripId)
        val currentPage = (adapter.items.getOrNull(position) as? WebtoonPageItem)?.page ?: page
        val holder = position
            .takeIf { it != -1 }
            ?.let { recycler.findViewHolderForAdapterPosition(it) }
        if (holder != null) {
            val correction = holder.itemView.top - targetTop(currentPage, holder.itemView.height)
            if (correction != 0) {
                recycler.scrollBy(0, correction)
            }
        } else if (position != -1) {
            layoutManager.scrollToPositionWithOffset(position, 0)
        }
        recycler.postOnAnimation { revealNow(page) }
    }

    /**
     * The viewport-top distance the page should rest at: top-aligned for the first page,
     * bottom-aligned for the last, centered otherwise. A short last page shifts down by a positive
     * offset so its bottom sits on the viewport bottom.
     */
    private fun targetTop(page: ReaderPage, pageHeight: Int): Int {
        val pages = page.chapter.pages ?: return recycler.paddingTop
        val viewportTop = recycler.paddingTop
        val viewportBottom = recycler.height - recycler.paddingBottom
        return WebtoonPageSelection.resolveInitialPageTop(
            pageIndex = page.index,
            lastPageIndex = pages.lastIndex,
            pageExtent = pageHeight,
            viewportStart = viewportTop,
            viewportEnd = viewportBottom,
        )
    }

    /**
     * Keeps the explicit resume page at its resting offset while late image measurements settle.
     * A displaced frame is cancelled and corrected before it can reach the display.
     *
     * Cancelling a frame is a real cost: the window does not draw at all while this returns false,
     * and holding a window back for long is what made an earlier version of the reader show a black
     * screen. The correction is therefore bounded — after [MAX_INITIAL_ANCHOR_FRAMES] the anchor
     * lets the frame through and hands the viewport to normal scrolling.
     */
    private fun keepInitialPageAnchored(page: ReaderPage) {
        initialAnchorPageIdentity = page.pageIdentity()
        if (initialAnchorPreDrawListener != null) return
        initialAnchorFrames = 0

        val listener = ViewTreeObserver.OnPreDrawListener {
            val anchorIdentity = initialAnchorPageIdentity
            if (!suppressInitialScrollCallbacks || anchorIdentity == null) {
                return@OnPreDrawListener true
            }
            if (++initialAnchorFrames > MAX_INITIAL_ANCHOR_FRAMES) {
                releaseInitialPageAnchor()
                return@OnPreDrawListener true
            }

            val position = findPageItemPosition(anchorIdentity, preferredStripId = adapter.currentStripId)
            val anchorPage = (adapter.items.getOrNull(position) as? WebtoonPageItem)?.page
                ?: return@OnPreDrawListener true
            val holder = recycler.findViewHolderForAdapterPosition(position)
            if (holder == null) {
                layoutManager.scrollToPositionWithOffset(position, 0)
                return@OnPreDrawListener false
            }

            val pageHeight = holder.itemView.height
            if (pageHeight <= 0) return@OnPreDrawListener false
            val correction = holder.itemView.top - targetTop(anchorPage, pageHeight)
            if (abs(correction) <= 1) {
                true
            } else {
                recycler.scrollBy(0, correction)
                false
            }
        }
        initialAnchorPreDrawListener = listener
        recycler.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun releaseInitialPageAnchor(clearSelectionGuard: Boolean = false) {
        suppressInitialScrollCallbacks = false
        initialAnchorPageIdentity = null
        if (clearSelectionGuard) {
            initialGesturePageIdentity = null
        }
        initialAnchorPreDrawListener?.let { listener ->
            recycler.viewTreeObserver
                .takeIf { it.isAlive }
                ?.removeOnPreDrawListener(listener)
        }
        initialAnchorPreDrawListener = null
    }

    /**
     * Reveals the aligned frame, or corrects the measured offset and runs another pass while the
     * reader is still transparent.
     *
     * The reader only becomes visible on a position that will not move afterwards: either the page
     * rests within a pixel of its target, or the viewport is already clamped against the content
     * edge and cannot get any closer. A measured-but-displaced page keeps the reader transparent
     * and corrects itself, because showing it first is exactly what made the viewport appear to
     * jump right after a chapter opened.
     */
    private fun revealNow(page: ReaderPage) {
        val target = page.pageIdentity()
        if (!isAligning(target)) return
        if (activity.isFinishing || activity.isDestroyed) return

        val position = adapterPositionOf(page, preferredStripId = adapter.currentStripId)
        val adapterItem = adapter.items.getOrNull(position) as? WebtoonPageItem
        val currentPage = adapterItem?.page ?: page
        val holder = position
            .takeIf { it != -1 }
            ?.let { recycler.findViewHolderForAdapterPosition(it) }
        val pageHeight = holder?.itemView?.height ?: 0
        val currentStart = holder?.itemView?.top
        val desiredTop = targetTop(currentPage, pageHeight)
        val ready = WebtoonPageSelection.isInitialPositionReady(
            pageExtent = pageHeight,
            currentStart = currentStart,
            targetStart = desiredTop,
        ) || WebtoonPageSelection.isInitialPositionClamped(
            currentStart = currentStart,
            targetStart = desiredTop,
            canScrollForward = recycler.canScrollVertically(1),
            canScrollBackward = recycler.canScrollVertically(-1),
        )
        if (!ready && SystemClock.uptimeMillis() < initialAlignDeadline) {
            if (currentStart != null && pageHeight > 0) {
                val correction = currentStart - desiredTop
                if (correction != 0) {
                    recycler.scrollBy(0, correction)
                }
            } else if (position != -1) {
                layoutManager.scrollToPositionWithOffset(position, 0)
            }
            stableInitialLayoutFrames = 0
            previousInitialPageHeight = pageHeight
            recycler.postOnAnimation {
                alignInitialPagePass(page, initialPageRemainingPasses = MAX_INITIAL_ALIGN_PASSES)
            }
            return
        }

        reveal(page, adapterItem ?: WebtoonPageItem(currentPage, adapter.currentStripId))
    }

    /**
     * Makes the measured frame visible and interactive, reports the resumed page, and installs the
     * post-reveal anchor. No animation: the view was laid out transparent and is simply shown.
     */
    private fun reveal(page: ReaderPage, adapterItem: WebtoonPageItem) {
        positioning = InitialPositioning.Ready
        currentPage = adapterItem
        initialGesturePageIdentity = adapterItem.pageIdentity
        suppressInitialScrollCallbacks = true
        keepInitialPageAnchored(adapterItem.page)
        activity.hideLoadingIndicator()
        recycler.alpha = 1f
        frame.isEnabled = true
        recycler.isEnabled = true
        activity.onInitialPageSelected(adapterItem.page)
        activity.onViewerContentReady()
        recycler.postOnAnimation {
            val activeItem = findMatchingAdapterItem(adapterItem) as? WebtoonPageItem
                ?: (
                    adapterPositionOf(page, preferredStripId = adapter.currentStripId)
                        .takeIf { it != -1 }
                        ?.let { adapter.items.getOrNull(it) as? WebtoonPageItem }
                    )
            if (positioning == InitialPositioning.Ready && activeItem != null &&
                sameAdapterItem(currentPage, activeItem)
            ) {
                requestAdjacentPreload(activeItem)
            }
        }
    }

    /**
     * Tells this viewer to move to the given [page].
     */
    override fun moveToPage(page: ReaderPage) {
        val position = adapterPositionOf(page, preferredStripId = adapter.currentStripId)
        if (position != -1) {
            viewportAnchorGeneration++
            restoringViewportAnchor = false
            awaitingAnchorLayout = false
            anchorPendingScrollY = 0
            releaseInitialPageAnchor(clearSelectionGuard = true)
            layoutManager.scrollToPositionWithOffset(position, 0)
            // Explicit page navigation is a settled position, so persist progress right away.
            val item = adapter.items.getOrNull(position) as? WebtoonPageItem
            currentPage = item ?: WebtoonPageItem(page, adapter.currentStripId)
            activity.onPageSelected(page)
            activity.onScrollSettled(page)
            // An explicit jump bypasses the selection path that preloads adjacent chapters as the
            // reader closes in on a chapter end. Landing on the last page with the next chapter
            // still unloaded pins the viewport at the content end: the transition below it can
            // never scroll into place to be selected, so nothing would ever start its load and
            // the reader would sit stuck on the final page with no way to move on.
            (currentPage as? WebtoonPageItem)?.let(::requestAdjacentPreload)
        } else {
            logcat { "Page $page not found in adapter" }
        }
    }

    fun onScrolled(pos: Int? = null, scrollDelta: Int = 0) {
        val candidate = when {
            pos != null -> adapter.items.getOrNull(pos)
            else -> currentVisibleItem(scrollDelta)
        }
        val item = if (pos == null) {
            constrainToScrollDirection(candidate, scrollDelta)
        } else {
            candidate
        }
        selectCurrentItem(item, userInitiated = true)
    }

    private fun constrainToScrollDirection(candidate: Any?, scrollDelta: Int): Any? {
        if (candidate == null || scrollDelta == 0) return candidate
        val currentPosition = adapterPositionOf(currentPage)
        val candidatePosition = adapterPositionOf(candidate)
        val selectedPosition = WebtoonPageSelection.resolveDirectionalPosition(
            currentPosition = currentPosition,
            candidatePosition = candidatePosition,
            scrollDelta = scrollDelta,
        )
        return if (selectedPosition == currentPosition) currentPage else candidate
    }

    private fun selectCurrentItem(item: Any?, userInitiated: Boolean = false) {
        if (item == null) return
        if (sameAdapterItem(currentPage, item)) {
            currentPage = item
            return
        }
        if (item !is WebtoonPageItem || item.pageIdentity != initialGesturePageIdentity) {
            initialGesturePageIdentity = null
        }
        val allowPreload = checkAllowPreload(item as? WebtoonPageItem)
        currentPage = item
        when (item) {
            is WebtoonPageItem -> onPageSelected(item, allowPreload, userInitiated)
            is ChapterTransition -> onTransitionSelected(item)
        }
    }

    /**
     * Returns a boundary page when it is resting at its chapter edge, otherwise the item covering
     * the viewport center. The visibility threshold keeps short landscape pages authoritative at
     * the chapter boundary without letting a barely visible adjacent chapter steal selection.
     */
    private fun currentVisibleItem(scrollDelta: Int = 0): Any? {
        guardedInitialGesturePage()?.let { return it }

        val pages = adapter.currentChapter?.pages
        if (!pages.isNullOrEmpty()) {
            val viewportTop = recycler.paddingTop
            val viewportBottom = recycler.height - recycler.paddingBottom
            val firstPage = pages.first()
            val firstPosition = adapterPositionOf(firstPage, preferredStripId = adapter.currentStripId)
            val firstItem = adapter.items.getOrNull(firstPosition) as? WebtoonPageItem
            val firstView = firstPosition
                .takeIf { it != -1 }
                ?.let(layoutManager::findViewByPosition)
            val leadingTransitionReached = adapter.items.getOrNull(firstPosition - 1) is ChapterTransition.Prev &&
                layoutManager.findViewByPosition(firstPosition - 1)?.let { transitionView ->
                    layoutManager.getDecoratedTop(transitionView) <= viewportTop
                } == true
            if (
                firstItem != null &&
                firstView != null &&
                WebtoonPageSelection.isStartBoundaryActive(
                    pageStart = layoutManager.getDecoratedTop(firstView),
                    pageEnd = layoutManager.getDecoratedBottom(firstView),
                    viewportStart = viewportTop,
                    viewportEnd = viewportBottom,
                    contentStartReached = !recycler.canScrollVertically(-1) || leadingTransitionReached,
                )
            ) {
                return firstItem
            }

            val lastPage = pages.last()
            val lastPosition = adapterPositionOf(lastPage, preferredStripId = adapter.currentStripId)
            val lastItem = adapter.items.getOrNull(lastPosition) as? WebtoonPageItem
            val lastView = lastPosition
                .takeIf { it != -1 }
                ?.let(layoutManager::findViewByPosition)
            val trailingTransitionReached = adapter.items.getOrNull(lastPosition + 1) is ChapterTransition.Next &&
                layoutManager.findViewByPosition(lastPosition + 1)?.let { transitionView ->
                    layoutManager.getDecoratedBottom(transitionView) >= viewportBottom
                } == true
            if (
                lastItem != null &&
                lastView != null &&
                WebtoonPageSelection.isEndBoundaryActive(
                    pageStart = layoutManager.getDecoratedTop(lastView),
                    pageEnd = layoutManager.getDecoratedBottom(lastView),
                    viewportStart = viewportTop,
                    viewportEnd = viewportBottom,
                    contentEndReached = trailingTransitionReached,
                )
            ) {
                return lastItem
            }
        }

        val centerPosition = layoutManager.findCenteredVisibleItemPosition()
        val centerItem = adapter.items.getOrNull(centerPosition)
        if (centerItem is WebtoonChapterDivider) {
            return readerPageBesideDivider(centerPosition, scrollDelta)
                ?: (currentPage as? WebtoonPageItem)
        }
        if (scrollDelta <= 0 || centerItem !is WebtoonPageItem) {
            return centerItem ?: currentPage
        }

        val currentPosition = adapterPositionOf(currentPage)
        if (centerPosition <= currentPosition) return centerItem

        val visiblePages = buildList {
            for (index in 0 until recycler.childCount) {
                val child = recycler.getChildAt(index)
                val position = recycler.getChildAdapterPosition(child)
                if (adapter.items.getOrNull(position) !is WebtoonPageItem) continue
                add(
                    WebtoonPageSelection.VisiblePage(
                        position = position,
                        start = layoutManager.getDecoratedTop(child),
                        end = layoutManager.getDecoratedBottom(child),
                    ),
                )
            }
        }
        val selectedPosition = WebtoonPageSelection.resolveForwardPage(
            currentPosition = currentPosition,
            centerPosition = centerPosition,
            pages = visiblePages,
            viewportStart = recycler.paddingTop,
            viewportEnd = recycler.height - recycler.paddingBottom,
        )
        return adapter.items.getOrNull(selectedPosition) ?: currentPage
    }

    /**
     * Keeps the explicitly opened page authoritative through the beginning of the first gesture.
     * This is identity-based so an adjacent-chapter refresh cannot make the page disappear from
     * selection merely because its ReaderPage object was replaced.
     */
    private fun guardedInitialGesturePage(): WebtoonPageItem? {
        val identity = initialGesturePageIdentity ?: return null
        val position = findPageItemPosition(identity, preferredStripId = adapter.currentStripId)
        val item = adapter.items.getOrNull(position) as? WebtoonPageItem
        val view = position.takeIf { it >= 0 }?.let(layoutManager::findViewByPosition)
        if (
            item == null ||
            view == null ||
            !WebtoonPageSelection.isPageActive(
                pageStart = layoutManager.getDecoratedTop(view),
                pageEnd = layoutManager.getDecoratedBottom(view),
                viewportStart = recycler.paddingTop,
                viewportEnd = recycler.height - recycler.paddingBottom,
            )
        ) {
            initialGesturePageIdentity = null
            return null
        }
        return item
    }

    private fun findPageItemPosition(identity: PageIdentity, preferredStripId: Long? = null): Int {
        if (preferredStripId != null && preferredStripId >= 0L) {
            val preferred = adapter.items.indexOfFirst { candidate ->
                candidate is WebtoonPageItem &&
                    candidate.stripId == preferredStripId &&
                    candidate.pageIdentity == identity
            }
            if (preferred != -1) return preferred
        }
        return adapter.items.indexOfFirst { candidate ->
            candidate is WebtoonPageItem && candidate.pageIdentity == identity
        }
    }

    private fun adapterPositionOf(item: Any?, preferredStripId: Long? = null): Int {
        if (item == null) return -1
        return when (item) {
            is WebtoonPageItem -> findPageItemPosition(item.pageIdentity, preferredStripId = item.stripId)
            is ReaderPage -> findPageItemPosition(item.pageIdentity(), preferredStripId = preferredStripId)
            // A separator is the same one as long as it separates the same two strips; its labels
            // may have been refreshed since the reader last looked at it.
            is WebtoonChapterDivider -> {
                adapter.items.indexOfFirst { candidate ->
                    candidate is WebtoonChapterDivider && candidate.hasSameBoundary(item)
                }
            }
            // Transitions are recreated on every chapter-list rebuild: match them structurally
            // like dividers, or the viewport anchor would be lost and the reader could jump
            // whenever a refresh lands while the user is resting on a transition.
            is ChapterTransition -> adapter.items.indexOfFirst { candidate ->
                candidate is ChapterTransition && candidate == item
            }
            else -> adapter.items.indexOf(item)
        }
    }

    private fun findMatchingAdapterItem(item: Any?): Any? {
        val position = adapterPositionOf(item)
        return adapter.items.getOrNull(position)
    }

    private fun sameAdapterItem(first: Any?, second: Any): Boolean {
        return if (first is WebtoonPageItem && second is WebtoonPageItem) {
            first.stripId == second.stripId && first.pageIdentity == second.pageIdentity
        } else {
            first == second
        }
    }

    private fun ReaderPage.pageIdentity(): PageIdentity {
        return PageIdentity(
            mangaId = chapter.chapter.manga_id,
            chapterId = chapter.chapter.id,
            chapterUrl = chapter.chapter.url,
            pageIndex = index,
        )
    }

    private fun readerPageBesideDivider(position: Int, scrollDelta: Int): WebtoonPageItem? {
        val preferredRange = if (scrollDelta < 0) {
            (position - 1) downTo 0
        } else {
            (position + 1) until adapter.items.size
        }
        preferredRange.forEach { index ->
            (adapter.items[index] as? WebtoonPageItem)?.let { return it }
        }

        val fallbackRange = if (scrollDelta < 0) {
            (position + 1) until adapter.items.size
        } else {
            (position - 1) downTo 0
        }
        fallbackRange.forEach { index ->
            (adapter.items[index] as? WebtoonPageItem)?.let { return it }
        }
        return null
    }

    /**
     * Scrolls up by [scrollDistance].
     */
    private fun scrollUp() {
        releaseInitialPageAnchor()
        lastScrollDirection = -1
        if (config.usePageTransitions) {
            recycler.smoothScrollBy(0, -scrollDistance)
        } else {
            recycler.scrollBy(0, -scrollDistance)
            settleDiscreteScroll(-1)
        }
    }

    /**
     * Scrolls down by [scrollDistance].
     */
    private fun scrollDown() {
        releaseInitialPageAnchor()
        lastScrollDirection = 1
        if (config.usePageTransitions) {
            recycler.smoothScrollBy(0, scrollDistance)
        } else {
            recycler.scrollBy(0, scrollDistance)
            settleDiscreteScroll(1)
        }
    }

    private fun settleDiscreteScroll(direction: Int) {
        if (positioning == InitialPositioning.Ready && !recycler.isZoomAnimating && !restoringViewportAnchor) {
            val candidate = currentVisibleItem(direction)
            val item = constrainToScrollDirection(candidate, direction)
            selectCurrentItem(item, userInitiated = true)
            if (item is WebtoonPageItem) {
                activity.onScrollSettled(item.page, userInitiated = true)
            }
        }
        lastScrollDirection = 0
    }

    /**
     * Called from the containing activity when a key [event] is received. It should return true
     * if the event was handled, false otherwise.
     */
    override fun handleKeyEvent(event: KeyEvent): Boolean {
        val isUp = event.action == KeyEvent.ACTION_UP
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!config.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!config.volumeKeysInverted) scrollDown() else scrollUp()
                }
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (!config.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!config.volumeKeysInverted) scrollUp() else scrollDown()
                }
            }
            KeyEvent.KEYCODE_MENU -> if (isUp) activity.toggleMenu()
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_PAGE_UP,
            -> if (isUp) scrollUp()
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_PAGE_DOWN,
            -> if (isUp) scrollDown()
            else -> return false
        }
        return true
    }

    /**
     * Called from the containing activity when a generic motion [event] is received. It should
     * return true if the event was handled, false otherwise.
     */
    override fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        return false
    }

    /**
     * Notifies adapter of changes around the current page to trigger a relayout in the recycler.
     * Used when an image configuration is changed.
     */
    private fun refreshAdapter() {
        val position = layoutManager.findLastEndVisibleItemPosition()
        adapter.refresh()
        adapter.notifyItemRangeChanged(
            max(0, position - 3),
            min(position + 3, adapter.itemCount - 1),
        )
    }

    /**
     * Lifecycle of the reader's first-frame alignment.
     *
     * Both states hold a [PageIdentity] rather than a page object: the adapter hands out new page
     * instances whenever the chapter list is rebuilt, and matching on the instance used to abort
     * the flow silently, which is what left the reader transparent behind a loading indicator.
     */
    private sealed interface InitialPositioning {
        data object NotStarted : InitialPositioning
        data class Waiting(val target: PageIdentity) : InitialPositioning
        data class Aligning(val target: PageIdentity) : InitialPositioning
        data object Ready : InitialPositioning
    }

    private data class ViewportAnchor(
        val item: Any,
        val top: Int,
    )
}

// Double the cache size to reduce rebinds/recycles incurred by the extra layout space on scroll direction changes
private const val RECYCLER_VIEW_CACHE_SIZE = 4

// Shows the existing loading UI without exposing an unaligned page when initial decoding is slow
private const val INITIAL_LOADING_REVEAL_DELAY_MILLIS = 300L

// Restarts initial alignment if an image or layout callback is lost
private const val INITIAL_REVEAL_WATCHDOG_MILLIS = 5_000L

// How long alignment may insist on a settled position before revealing what has been measured
private const val INITIAL_ALIGN_BUDGET_MILLIS = 500L

// Frames the post-reveal anchor may cancel; a window held back longer stops drawing entirely
private const val MAX_INITIAL_ANCHOR_FRAMES = 30

// Maximum passes before a final correction; reveal still requires a geometry check
private const val MAX_INITIAL_ALIGN_PASSES = 8
private const val REQUIRED_INITIAL_STABLE_FRAMES = 2
private const val ADJACENT_PRELOAD_PAGE_DISTANCE = 5
