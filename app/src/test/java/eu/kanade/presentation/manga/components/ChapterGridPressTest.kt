package eu.kanade.presentation.manga.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.manga.ChapterList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

/**
 * What the grid's long-press arbiter is allowed to claim a press on.
 *
 * This is the wiring behind a chapter selecting itself while the reader was long-pressing the
 * work's own title: the arbiter resolves the card under the finger through the same hit test a
 * drag uses, and that test falls back to the nearest cell from anywhere in the list. A press is
 * not a drag — it has to land on a card.
 */
class ChapterGridPressTest {

    @Test
    fun `a press away from the cards claims no chapter`() {
        val state = gridState(rows = 2)

        // The work's title and description are laid out above the grid in the same list.
        assertNull(state.cellIdAt(Offset(50f, -60f), SLOP), "a press above the grid is not a press on a chapter")
        assertNull(state.cellIdAt(Offset(160f, -400f), SLOP), "a press far above the grid is not a press on a chapter")
        // And the space under the last row belongs to no card either.
        assertNull(state.cellIdAt(Offset(160f, 500f), SLOP), "a press below the grid is not a press on a chapter")
    }

    @Test
    fun `a press on a card still claims that chapter`() {
        val state = gridState(rows = 2)

        // The strict press test has to stay a press test rather than a "nothing is ever pressed".
        assertEquals(1L, state.cellIdAt(Offset(40f, 70f), SLOP))
        assertEquals(5L, state.cellIdAt(Offset(160f, 235f), SLOP))
    }

    @Test
    fun `a press just past the edge of a card still claims it`() {
        val state = gridState(rows = 1)

        // A finger landing a few pixels outside a card is still aiming at it, so the hit slop has
        // to keep working in the strict mode or the edges of every card go dead.
        assertEquals(1L, state.cellIdAt(Offset(-3f, 70f), SLOP))
    }

    /**
     * 长按落定但一张卡片都没换位：这是"卡片跟着手指动了一下"，不是排序。
     *
     * 以前这条路径会无条件提交，于是手指抖过 touchSlop 就重写整份 custom_order、还把作品的
     * 排序方式切成「手动」——一次什么都没改的手势，却把用户选的排序弄丢了。
     */
    @Test
    fun `a press that never swaps writes no order`() {
        var commits = 0
        val state = gridState(rows = 2) { commits++ }

        state.beginPress(1L, Offset(40f, 70f), SLOP, SLOP)
        state.commit()

        assertEquals(0, commits, "a press that never swapped must not write an order")
    }

    /** 真的换过位才提交，而且只提交一次。 */
    @Test
    fun `a press that swaps a card writes the order`() {
        var commits = 0
        val state = gridState(rows = 2) { commits++ }

        state.beginPress(1L, Offset(40f, 70f), SLOP, SLOP)
        // 拖到第二排中间那张卡片上：越过邻格中线，库会把两张换位。
        state.onDragMove(Offset(160f, 235f))

        assertTrue(state.orderChanged, "crossing the neighbour must rearrange the cards")
        state.commit()
        assertEquals(1, commits)
    }

    /**
     * 拖出去再拖回来，松手时顺序必须还原。
     *
     * 拖动中的防回摆要求卡片越过接缝 15% 才允许换回去，手指停回原格最右侧边缘时那一次换位会被
     * 吃掉：卡片看着已经回到原格，顺序却还差一格。按这个顺序提交，"拖出去又拖回来"就被当成
     * 真的改了顺序，作品的排序方式跟着切成「手动」，而屏幕上什么都没变。
     */
    @Test
    fun `dragging a card back to its cell restores the order`() {
        var commits = 0
        val items = gridItems(rows = 2)
        val state = gridState(rows = 2, onCommit = { commits++ }, items = items)
        val before = items.map { it.id }

        state.beginPress(1L, Offset(50f, 75f), SLOP, SLOP)
        state.onDragMove(Offset(160f, 75f))
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L, 6L), items.map { it.id }, "拖到右邻格应当换位")

        // 停回原格最右侧边缘（x=99 在 0..100 内，但距 15% 防回摆阈值 96.75 还差一点）：
        // 换位判定认这一格，防回摆却还差一点才放行。
        Thread.sleep(20)
        state.onDragMove(Offset(99f, 75f))
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L, 6L), items.map { it.id }, "防回摆会吃掉这一次换位")

        state.commit()
        assertEquals(before, items.map { it.id }, "松手落点在原格，顺序必须还原")
        assertEquals(0, commits, "顺序没变就不该提交")
    }

    @Test
    fun `hovering cancel freezes displaced order and only restores on release`() {
        var dropTarget = MangaDetailDropTarget.NONE
        val items = gridItems(rows = 2)
        val state = ChapterGridDragState(
            listState = LazyListState(0, 0),
            items = items,
            columns = COLUMNS,
            onCommit = {},
            resolveExternalDrop = { dropTarget },
        )
        state.onListPlaced(FakeCoordinates(Offset.Zero, IntSize(600, 800)))
        for (index in 0 until 2 * COLUMNS) {
            val left = (index % COLUMNS) * (CELL_WIDTH + GUTTER)
            val top = (index / COLUMNS) * (CELL_HEIGHT + GUTTER)
            state.onSlotPlaced(
                index,
                FakeCoordinates(Offset(left.toFloat(), top.toFloat()), IntSize(CELL_WIDTH, CELL_HEIGHT)),
            )
        }

        state.beginPress(1L, Offset(50f, 75f), SLOP, SLOP)
        state.onDragMove(Offset(160f, 75f))
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L, 6L), items.map { it.id })

        // 悬停到顶部「取消」：网格保持冻结，不提前弹回原位挖空
        dropTarget = MangaDetailDropTarget.CANCEL_DRAG
        state.onDragMove(Offset(160f, 10f))
        assertEquals(listOf(2L, 1L, 3L, 4L, 5L, 6L), items.map { it.id }, "悬停取消期间不应提前打乱还原")

        // 真正松手才还原原序
        state.commit()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), items.map { it.id })
    }

    @Test
    fun `dropping on exit folder consumes dragged card smoothly without bouncing back`() {
        var dropTarget = MangaDetailDropTarget.NONE
        var committedExitIds: List<Long> = emptyList()
        val items = gridItems(rows = 2)
        val state = ChapterGridDragState(
            listState = LazyListState(0, 0),
            items = items,
            columns = COLUMNS,
            onCommit = {},
            resolveExternalDrop = { dropTarget },
            onExternalDropCommit = { ids, target ->
                if (target == MangaDetailDropTarget.EXIT_FOLDER) committedExitIds = ids
            },
        )
        state.onListPlaced(FakeCoordinates(Offset.Zero, IntSize(600, 800)))
        for (index in 0 until 2 * COLUMNS) {
            val left = (index % COLUMNS) * (CELL_WIDTH + GUTTER)
            val top = (index / COLUMNS) * (CELL_HEIGHT + GUTTER)
            state.onSlotPlaced(
                index,
                FakeCoordinates(Offset(left.toFloat(), top.toFloat()), IntSize(CELL_WIDTH, CELL_HEIGHT)),
            )
        }

        state.beginPress(1L, Offset(50f, 75f), SLOP, SLOP)
        state.onDragMove(Offset(160f, 75f))
        dropTarget = MangaDetailDropTarget.EXIT_FOLDER
        state.onDragMove(Offset(160f, 10f))
        state.commit()
        state.endDrag()

        assertEquals(listOf(1L), committedExitIds)
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), items.map { it.id }, "松手移出应平滑移除卡片并补位")
        assertNull(state.settlingDraggedId, "已移出的卡片绝不应倒飞回原槽")
    }

    @Test
    fun `stack create folder keeps grid frozen in standby until confirmed or cancelled`() {
        var createdStack: List<Long> = emptyList()
        var createdTarget: Long? = null
        val items = gridItems(rows = 2)
        val state = ChapterGridDragState(
            listState = LazyListState(0, 0),
            items = items,
            columns = COLUMNS,
            onCommit = {},
            isFolderCenterInteractEnabled = { true },
            onStackCreateFolderCommit = { ids, target ->
                createdStack = ids
                createdTarget = target
            },
        )
        state.onListPlaced(FakeCoordinates(Offset.Zero, IntSize(600, 800)))
        for (index in 0 until 2 * COLUMNS) {
            val left = (index % COLUMNS) * (CELL_WIDTH + GUTTER)
            val top = (index / COLUMNS) * (CELL_HEIGHT + GUTTER)
            state.onSlotPlaced(
                index,
                FakeCoordinates(Offset(left.toFloat(), top.toFloat()), IntSize(CELL_WIDTH, CELL_HEIGHT)),
            )
        }

        // 从槽 0 中心拖到槽 1 中心（x=160, y=75），停稳蓄力满 400ms 锁定叠放新建合集
        state.beginPress(1L, Offset(50f, 75f), SLOP, SLOP)
        state.onDragMove(Offset(160f, 75f))
        state.stepFolderDwellForTest(400f)
        assertEquals(2L, state.creatingFolderTargetId, "停稳在单篇中心应锁定新建合集目标")

        // 方向 A：松手进入命名弹窗时绝不提前移除卡片，也不把卡片弹回原槽
        state.commit()
        state.endDrag()
        assertEquals(listOf(1L), createdStack)
        assertEquals(2L, createdTarget)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), items.map { it.id }, "命名弹窗待命期间网格必须保持原位冻结")
        assertNull(state.settlingDraggedId, "待命期间拖拽卡应留在目标卡上叠牌，绝不倒飞回原槽")

        // 点取消：网格仍不跳动，被叠牌卡从目标卡中心（槽 1）平滑弹回原槽（槽 0）
        state.cancelCreateStandby(setOf(1L), 2L)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), items.map { it.id })
        assertEquals(1L, state.settlingDraggedId)
        assertEquals(Offset(110f, 0f), state.settleFor(0), "取消后应从目标卡中心平滑滑回原槽")

        // 点确定：才平滑合拢被消费卡片的原槽位
        state.confirmCreateStandby(setOf(1L))
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), items.map { it.id }, "确认新建后才合拢原槽位")
    }

    private fun gridItems(rows: Int): SnapshotStateList<ChapterList.Item> {
        val items = SnapshotStateList<ChapterList.Item>()
        repeat(rows * COLUMNS) { index ->
            items.add(
                ChapterList.Item(
                    chapter = Chapter.create().copy(id = index + 1L, name = "Chapter ${index + 1}"),
                    downloadState = Download.State.NOT_DOWNLOADED,
                    downloadProgress = 0,
                ),
            )
        }
        return items
    }

    /**
     * A grid of [rows] full rows of three cards, each 100x150 with a 10px gutter, laid out from
     * the list's own top-left corner. The list is 600x800, so two rows of cards cover y in 0..310.
     */
    private fun gridState(
        rows: Int,
        items: SnapshotStateList<ChapterList.Item> = gridItems(rows),
        onCommit: () -> Unit = {},
    ): ChapterGridDragState {
        val state = ChapterGridDragState(
            listState = LazyListState(0, 0),
            items = items,
            columns = COLUMNS,
            onCommit = onCommit,
        )
        state.onListPlaced(FakeCoordinates(Offset.Zero, IntSize(600, 800)))
        for (index in 0 until rows * COLUMNS) {
            val left = (index % COLUMNS) * (CELL_WIDTH + GUTTER)
            val top = (index / COLUMNS) * (CELL_HEIGHT + GUTTER)
            state.onSlotPlaced(
                index,
                FakeCoordinates(Offset(left.toFloat(), top.toFloat()), IntSize(CELL_WIDTH, CELL_HEIGHT)),
            )
        }
        return state
    }

    private companion object {
        const val COLUMNS = 3
        const val CELL_WIDTH = 100
        const val CELL_HEIGHT = 150
        const val GUTTER = 10
        const val SLOP = 6f
    }
}

/**
 * Just enough of [LayoutCoordinates] for the grid to measure itself: where a node sits in the
 * root and how big it is. Nothing on this path reads any other part of the interface.
 */
private class FakeCoordinates(
    private val position: Offset,
    private val nodeSize: IntSize,
) : LayoutCoordinates {
    override val size: IntSize get() = nodeSize
    override val providedAlignmentLines: Set<AlignmentLine> get() = emptySet()
    override val parentLayoutCoordinates: LayoutCoordinates? get() = null
    override val parentCoordinates: LayoutCoordinates? get() = null
    override val isAttached: Boolean get() = true
    override fun localToRoot(relativeToLocal: Offset): Offset = position + relativeToLocal
    override fun windowToLocal(relativeToWindow: Offset): Offset = relativeToWindow - position
    override fun localToWindow(relativeToLocal: Offset): Offset = position + relativeToLocal
    override fun localPositionOf(sourceCoordinates: LayoutCoordinates, relativeToSource: Offset): Offset =
        relativeToSource

    override fun localBoundingBoxOf(sourceCoordinates: LayoutCoordinates, clipBounds: Boolean): Rect =
        Rect(position, Size(nodeSize.width.toFloat(), nodeSize.height.toFloat()))

    override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified
}
