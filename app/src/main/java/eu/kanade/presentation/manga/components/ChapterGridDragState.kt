package eu.kanade.presentation.manga.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import eu.kanade.tachiyomi.ui.manga.ChapterList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val AutoScrollEdgeBand: Dp = 112.dp
private val HitSlop: Dp = 6.dp
private const val AUTO_SCROLL_MIN_DP_PER_SEC = 140f
private const val AUTO_SCROLL_MAX_BASE_DP_PER_SEC = 1400f
private const val AUTO_SCROLL_CRUISE_EDGE_RATIO = 0.72f
private const val AUTO_SCROLL_CRUISE_DELAY_SEC = 0.55f
private const val AUTO_SCROLL_CRUISE_RAMP_SEC = 0.85f
private const val AUTO_SCROLL_CRUISE_MAX_MULT = 1.95f
private const val AUTO_SCROLL_DWELL_PAUSE_DP_PER_SEC = 320f
private const val AUTO_SCROLL_SWAP_PAUSE_DP_PER_SEC = 950f
private val CANCEL_TRAVEL_THRESHOLD: Dp = 140.dp

/**
 * Natural frequency of the glide that carries a displaced card into its new cell, in rad/s.
 * The spring is critically damped, so a card leaves at zero speed, never overshoots and reaches
 * its cell in roughly 5 / [SETTLE_OMEGA] seconds. Lower is slower and softer.
 */
private const val SETTLE_OMEGA = 14f

/** Longest integration step, so a dropped frame cannot make the spring blow up. */
private const val SETTLE_MAX_STEP_MILLIS = 32f

/** Below this distance a card counts as arrived and its glide is dropped. */
private const val SETTLE_EPSILON_PX = 0.5f

/** Slowest speed still worth animating, in px/s; below it the last half pixel is not visible. */
private const val SETTLE_VELOCITY_EPSILON_PX = 12f

/**
 * How far past the halfway mark the dragged card has to travel before an immediately reversed
 * swap is honoured. Kept light (0.15) so pushing a card back into an edge column (e.g. col 3)
 * still has a wide, natural swap band outside the center folder bullseye.
 */
internal const val SWAP_REVERSAL_HYSTERESIS_FRACTION = 0.15f

/**
 * Shortest gap between two swaps, in milliseconds. One frame at most: enough to stop a pointer
 * event and a frame callback from stepping twice for the same gesture, short enough that a fast
 * drag still tracks the finger.
 */
private const val SWAP_THROTTLE_MILLIS = 16L

/** 松手时把顺序对齐到落点，最多走几格。正常只差一格，留点余量免得几何缺失时空转。 */
private const val SNAP_STEP_LIMIT = 8

/** 单篇卡片中心靶心内缩比例（四边各缩 22%，中间 56% 靶心舒适好停稳，外圈 22% 留作接缝换位带）。 */
internal const val FOLDER_CENTER_INSET_FRACTION = 0.22f

/** 已经锁定「移入/新建合集」后的出圈滞回内缩比例（四边仅缩 10%，即 80% 区域内轻微手抖不脱锁）。 */
internal const val FOLDER_LOCKED_HOLD_INSET_FRACTION = 0.10f

/** 停在已有合集卡片正中靶心触发吸附移入的时长（毫秒）。 */
internal const val FOLDER_ABSORB_DWELL_MILLIS = 280f

/** 停在另一张单篇卡片正中靶心触发叠放新建合集的时长（毫秒）。 */
internal const val FOLDER_CREATE_DWELL_MILLIS = 380f

/** 手指正以 >= 该向心速度（dp/s）朝目标卡片中心移动时，穿越缝隙与近侧边缘绝不让目标卡片提前逃跑。 */
internal const val FOLDER_INWARD_APPROACH_DP_PER_SEC = 35f

/** 手指正沿背离目标、退回原槽方向移动时的保护阈值（dp/s）：退回途中绝不反手把目标卡挤向原槽。 */
internal const val FOLDER_RETREAT_GUARD_DP_PER_SEC = -15f

/** 在近侧边缘接缝停稳后触发换位的驻留时长（毫秒）。 */
internal const val FOLDER_NEAR_RIM_PARK_MILLIS = 150f

/** 快速掠过卡片中心时的速度阈值（dp/s）：高于此速度视为路过不蓄力，低于此速度连续蓄力绝不因微调清零。 */
private const val FOLDER_CENTER_FAST_PASS_DP_PER_SEC = 380f

/**
 * Cap on how many cell rectangles are tracked at once.
 *
 * A drag that triggers auto-scroll lays out far more rows than fit on screen, and none of them
 * ever report leaving, so the map has to be swept from time to time rather than left to grow.
 */
private const val MAX_TRACKED_SLOTS = 96

/**
 * Drag state for the chapter grid.
 *
 * The grid is a [androidx.compose.foundation.lazy.LazyColumn] of rows, three cards each, so the
 * framework has no notion of a card changing cell: rows hold their position and only their
 * content changes. This state therefore tracks where every visible cell sits on screen and hands
 * each card an offset to draw itself at, which is what makes a cell change look like a glide.
 *
 * The marker is what lets a grid card be skipped during recomposition: its mutable parts are all
 * snapshot state, so a card that has not moved can be left alone instead of being rebuilt.
 */
@Stable
class ChapterGridDragState(
    private val listState: LazyListState,
    private val items: SnapshotStateList<ChapterList.Item>,
    private val columns: Int,
    private val onCommit: () -> Unit,
    private val resolveExternalDrop: (Offset) -> MangaDetailDropTarget = { MangaDetailDropTarget.NONE },
    private val selectedIdsProvider: () -> Set<Long> = { emptySet() },
    private val onDraggingActiveChanged: (Boolean) -> Unit = {},
    private val onStackDragStateChanged: (Boolean, List<Long>) -> Unit = { _, _ -> },
    private val onExternalDropChanged: (MangaDetailDropTarget) -> Unit = {},
    private val onExternalDropCommit: (List<Long>, MangaDetailDropTarget) -> Unit = { _, _ -> },
    private val isFolderCenterInteractEnabled: () -> Boolean = { false },
    private val isFolderItem: (Long) -> Boolean = { false },
    private val onFolderDwellLocked: () -> Unit = {},
    private val onAbsorbIntoFolderCommit: (List<Long>, Long) -> Unit = { _, _ -> },
    private val onStackCreateFolderCommit: (List<Long>, Long) -> Unit = { _, _ -> },
    private val onBatchReorderCommitted: (Boolean) -> Unit = {},
    private val onTravelledForCancelChanged: (Boolean) -> Unit = {},
    private val onDragCancelled: (Int, Int) -> Unit = { _, _ -> },
) {
    var draggingId by mutableStateOf<Long?>(null)
        private set

    /** 拖拽中的完整卡片 ID 栈（保持按下瞬间在当前列表中的相对顺序）；单卡拖拽时为单元素列表。 */
    var draggingStackIds by mutableStateOf<List<Long>>(emptyList())
        private set

    /** 松手后正在弹性回弹归位的卡片 ID：回弹动画结束前持续保持 zIndex=1f，绝不钻到邻居卡片下面。 */
    var settlingDraggedId by mutableStateOf<Long?>(null)
        private set

    /** 多选或取消叠牌后同时回弹的卡片集合，用于归位途中保持全叠置顶不钻邻居下面。 */
    var settlingCardIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    val isDragging: Boolean get() = draggingId != null

    val draggingStackCount: Int
        get() = if (draggingId != null) max(1, draggingStackIds.size) else 0

    val isMultiStackDrag: Boolean
        get() = draggingId != null && draggingStackIds.size > 1

    /** 按下瞬间捕获的被拖卡片真实像素宽高，供顶层浮空预览层精确等尺寸绘制（滚出视口也不归零）。 */
    var draggedCardSizePx by mutableStateOf(Size.Zero)
        private set

    fun draggingCenterInRoot(): Offset? {
        if (draggingId == null || !movedAfterLongPress) return null
        return pointerRoot - grabOffset
    }

    fun isOverlayActiveFor(id: Long): Boolean =
        draggingId == id &&
            movedAfterLongPress &&
            draggedCardSizePx.width > 0f &&
            draggedCardSizePx.height > 0f

    /** 当前拖拽是否悬浮在外部非排序落点（如顶栏设为封面/移出合集/取消，或原位封面/返回条）。 */
    var activeExternalDrop by mutableStateOf(MangaDetailDropTarget.NONE)
        private set

    /** 单篇停在已有合集中心锁定后的目标合集代表 ID。 */
    var absorbingTargetId by mutableStateOf<Long?>(null)
        private set

    /** 单篇停在另一单篇中心锁定后的目标单篇 ID。 */
    var creatingFolderTargetId by mutableStateOf<Long?>(null)
        private set

    /** 正在中心靶心蓄力的目标卡片 ID（用于预备描边与进度条）。 */
    var dwellCandidateId by mutableStateOf<Long?>(null)
        private set

    /** 当前中心靶心蓄力进度（0f..1f），供目标卡片展示克制的底部细进度条。 */
    var dwellProgress by mutableFloatStateOf(0f)
        private set

    private var dwellElapsedMillis = 0f
    private var nearRimTargetSlot = -1
    private var nearRimElapsedMillis = 0f
    private var recentlyUnlockedTargetId: Long? = null
    private var settlingDraggedSlot = -1
    private var pointerVelocityPxPerSec = Offset.Zero
    private var lastMoveNanos = 0L
    private var edgeHoldSeconds = 0f
    private var autoScrollEdgeBandPx = 0f
    private var densityScale = 1f
    private var cancelTravelThresholdPx = 0f
    private var topScrollInsetPx = 0f
    private var bottomScrollInsetPx = 0f
    private var pressStartListIndex = 0
    private var pressStartListOffset = 0
    private var notifiedTravelledForCancel = false
    private var cancelledDuringCommit = false
    private var consumedDuringCommit = false

    /** 双指滑动或原生惯性滑行期间为 true：主指卡片静默悬浮，不误触发换位和合集吸附。 */
    var isExternalScrolling: Boolean = false
        private set

    /** Cell rectangles in root coordinates, keyed by slot. Only visible cells are registered. */
    private val slotBounds = SnapshotStateMap<Int, Rect>()

    /**
     * Distance between the left edges of two neighbouring cells, in px.
     *
     * Every row is laid out the same way, so one measurement is enough to name the column a
     * finger is over even where no cell was ever laid out — the empty half of a ragged last row.
     */
    private var columnPitch = 0f

    /** Title rectangles in root coordinates, keyed by chapter id. */
    private val titleBounds = SnapshotStateMap<Long, Rect>()

    private var listTopLeft = Offset.Zero
    private var listHeight = 0f

    private var pointerRoot by mutableStateOf(Offset.Zero)
    private var dragStartRoot = Offset.Zero
    private var dragSlopPx = 0f
    private var hitSlopPx = 0f

    /** Pointer offset inside the card at the moment it was picked up. */
    private var grabOffset = Offset.Zero

    private var pressedId: Long? = null

    /** 按下那一刻的顺序。手势结束时和它比，才知道这次到底有没有改过顺序。 */
    private var pressOrder: List<Long> = emptyList()

    /** 按下那一刻的完整条目快照，悬浮到封面等非排序落点或取消时用于无损复原网格顺序。 */
    private var pressSnapshot: List<ChapterList.Item> = emptyList()

    /** 本次按下预判出的叠卡 ID 列表（真正移动跨过阈值时才收拢其余已选卡片）。 */
    private var pendingStackIds: List<Long> = emptyList()

    /** 多选叠卡已收拢时的初始折叠顺序（仅含领头卡与未选卡）。 */
    private var collapsedInitialOrder: List<Long> = emptyList()

    /** 当前是否已将非领头选中卡片从 [items] 中折叠收拢进领头卡。 */
    private var stackCollapsed: Boolean = false

    /** How far each card is currently drawn away from the cell it occupies. */
    private val settleShift = SnapshotStateMap<Int, Offset>()

    /** Speed of each glide. Kept across swaps so a re-targeted card never restarts from rest. */
    private val settleVelocity = SnapshotStateMap<Int, Offset>()

    internal val settleSignal = Channel<Unit>(Channel.CONFLATED)

    private var lastSwapFrom = -1
    private var lastSwapTo = -1
    private var lastSwapNanos = 0L

    var movedAfterLongPress: Boolean = false
        private set

    var orderChanged: Boolean = false
        private set

    fun onListPlaced(coordinates: LayoutCoordinates) {
        listTopLeft = coordinates.positionInRoot()
        listHeight = coordinates.size.height.toFloat()
        // Dragging down a long list lays out far more rows than stay on screen, and a slot that
        // is gone never reports again. Without pruning the map grows for the whole drag while
        // every hit test walks all of it.
        if (slotBounds.size > MAX_TRACKED_SLOTS) {
            slotBounds.entries.removeAll { !isVisible(it.value) }
        }
    }

    fun updateScrollInsets(topInsetPx: Float, bottomInsetPx: Float) {
        topScrollInsetPx = topInsetPx.coerceAtLeast(0f)
        bottomScrollInsetPx = bottomInsetPx.coerceAtLeast(0f)
    }

    internal fun updateScrollMetrics(edgeBandPx: Float, density: Float, cancelThresholdPx: Float) {
        autoScrollEdgeBandPx = edgeBandPx
        densityScale = density.coerceAtLeast(0.5f)
        cancelTravelThresholdPx = cancelThresholdPx
    }

    fun updateExternalScrolling(scrolling: Boolean) {
        if (isExternalScrolling == scrolling) return
        isExternalScrolling = scrolling
        if (scrolling) {
            clearFolderDwell()
            clearNearRimGrace()
            edgeHoldSeconds = 0f
        }
    }

    fun onSlotPlaced(slot: Int, coordinates: LayoutCoordinates) {
        val rect = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
        slotBounds[slot] = rect
        learnColumnPitch(slot, rect)
    }

    /**
     * Re-measures the column pitch from a cell and a neighbour on its row.
     *
     * Cells of one row are laid out together and rows scroll in and out as a unit, so a pitch
     * learned from any row holds for every other row — including the ragged last one, which has
     * no neighbour of its own to be measured against.
     */
    private fun learnColumnPitch(slot: Int, rect: Rect) {
        if (columns < 2) return
        val row = slot / columns
        val column = slot % columns
        for (other in (row * columns) until (row * columns + columns)) {
            val otherColumn = other % columns
            if (otherColumn == column) continue
            val otherLeft = slotBounds[other]?.left ?: continue
            val pitch = (rect.left - otherLeft) / (column - otherColumn)
            // A column is a cell and the gutter after it; anything narrower is not a column.
            if (pitch > rect.width) {
                columnPitch = pitch
                return
            }
        }
    }

    fun onTitlePlaced(id: Long, coordinates: LayoutCoordinates) {
        titleBounds[id] = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearBounds() {
        slotBounds.clear()
        titleBounds.clear()
        columnPitch = 0f
    }

    fun beginPress(id: Long, downRoot: Offset, moveSlopPx: Float, slopPx: Float) {
        pressedId = id
        pointerRoot = downRoot
        dragStartRoot = downRoot
        dragSlopPx = moveSlopPx
        hitSlopPx = slopPx
        movedAfterLongPress = false
        orderChanged = false
        cancelledDuringCommit = false
        consumedDuringCommit = false
        settlingDraggedId = null
        settlingCardIds = emptySet()
        settlingDraggedSlot = -1
        pointerVelocityPxPerSec = Offset.Zero
        lastMoveNanos = System.nanoTime()
        pressStartListIndex = listState.firstVisibleItemIndex
        pressStartListOffset = listState.firstVisibleItemScrollOffset
        notifiedTravelledForCancel = false
        onTravelledForCancelChanged(false)
        edgeHoldSeconds = 0f
        pressSnapshot = items.toList()
        pressOrder = pressSnapshot.map { it.id }
        val (collapsedPreview, resolvedStack) = collapseSelectedStackOrder(
            order = pressOrder,
            leadId = id,
            selectedIds = selectedIdsProvider(),
        )
        pendingStackIds = resolvedStack
        collapsedInitialOrder = collapsedPreview
        stackCollapsed = false
        draggingStackIds = emptyList()
        activeExternalDrop = MangaDetailDropTarget.NONE
        onExternalDropChanged(MangaDetailDropTarget.NONE)
        clearFolderDwell()
        clearNearRimGrace()
        recentlyUnlockedTargetId = null
        settleShift.clear()
        settleVelocity.clear()
        lastSwapFrom = -1
        lastSwapTo = -1
        lastSwapNanos = 0L
        val slot = items.indexOfFirst { it.id == id }
        val initialBounds = slotBounds[slot]
        draggedCardSizePx = initialBounds?.size ?: Size.Zero
        grabOffset = downRoot - (initialBounds?.center ?: downRoot)
    }

    fun endDrag() {
        // 兜底不变量：若外部打断导致 commit 未执行且叠卡仍处于折叠态，必须无损展开原列表避免丢失卡片。
        if (stackCollapsed && !consumedDuringCommit) {
            restorePressOrder()
        }
        var nextSettlingId: Long? = null
        var nextSettlingSlot = -1
        draggingId?.let { id ->
            val slot = items.indexOfFirst { it.id == id }
            if (!cancelledDuringCommit && !consumedDuringCommit && slotBounds[slot]?.let(::isVisible) == true) {
                // 卡片此刻画在手指下，离它落定的格子还差一段。把这段距离交给挤开用的那条弹簧，
                // 松手就有了柔和落位，也免得跟手位移和挤开位移两套时钟叠在一起打架。
                val remaining = offsetFor(id)
                if (remaining == Offset.Zero) {
                    settleShift.remove(slot)
                } else {
                    settleShift[slot] = remaining
                    nextSettlingId = id
                    nextSettlingSlot = slot
                }
            } else {
                settleShift.remove(slot)
            }
            settleVelocity.remove(slot)
        }
        settlingDraggedId = nextSettlingId
        settlingCardIds = if (nextSettlingId != null) setOf(nextSettlingId) else emptySet()
        settlingDraggedSlot = nextSettlingSlot
        draggingId = null
        draggingStackIds = emptyList()
        pendingStackIds = emptyList()
        collapsedInitialOrder = emptyList()
        stackCollapsed = false
        pressedId = null
        grabOffset = Offset.Zero
        pointerVelocityPxPerSec = Offset.Zero
        val wasMoved = movedAfterLongPress
        movedAfterLongPress = false
        orderChanged = false
        cancelledDuringCommit = false
        consumedDuringCommit = false
        edgeHoldSeconds = 0f
        isExternalScrolling = false
        if (notifiedTravelledForCancel) {
            notifiedTravelledForCancel = false
            onTravelledForCancelChanged(false)
        }
        if (activeExternalDrop != MangaDetailDropTarget.NONE) {
            activeExternalDrop = MangaDetailDropTarget.NONE
            onExternalDropChanged(MangaDetailDropTarget.NONE)
        }
        clearFolderDwell()
        clearNearRimGrace()
        recentlyUnlockedTargetId = null
        if (wasMoved) {
            onDraggingActiveChanged(false)
            onStackDragStateChanged(false, emptyList())
        }
        lastSwapFrom = -1
        lastSwapTo = -1
        lastSwapNanos = 0L
        // 落位还要走一段，唤醒帧循环把它跑完。
        settleSignal.trySend(Unit)
    }

    /**
     * 多选叠卡拖拽启动时将非领头选中卡片从可见网格收拢进领头卡，并给其余未选卡片注入
     * 平滑滑入空位的补位动画；同步裁剪末尾已失效的格子几何，避免幻影命中。
     */
    private fun collapseStackInGrid(leadId: Long, stackIds: List<Long>) {
        if (stackCollapsed || stackIds.size <= 1) return
        val stackSet = stackIds.toHashSet()
        val oldSlotById = HashMap<Long, Int>(items.size)
        for (index in items.indices) {
            oldSlotById[items[index].id] = index
        }
        val collapsedItems = items.filter { it.id == leadId || it.id !in stackSet }
        collapsedInitialOrder = collapsedItems.map { it.id }
        items.clear()
        items.addAll(collapsedItems)
        stackCollapsed = true

        settleShift.clear()
        settleVelocity.clear()
        for (newSlot in items.indices) {
            val itemId = items[newSlot].id
            if (itemId == leadId) continue
            val oldSlot = oldSlotById[itemId] ?: newSlot
            if (oldSlot != newSlot) {
                val move = settleMove(oldSlot, newSlot)
                if (move != Offset.Zero) {
                    settleShift[newSlot] = move
                }
            }
        }
        slotBounds.entries.removeAll { it.key >= items.size }
        settleSignal.trySend(Unit)
    }

    /**
     * 松手触发「移出合集 / 移入合集 / 叠放新建合集」时调用：
     * 直接将已被消费的卡片组从当前可见网格平滑移除，并给顺势前移补位的其余卡片注入临界阻尼弹簧偏移。
     * 绝不先还原原序或把卡片倒飞回原槽，彻底消除“先弹回露脸再瞬间消失”的闪烁。
     */
    private fun consumeItemsSmoothly(idsToRemove: Set<Long>) {
        if (idsToRemove.isEmpty()) return
        val oldSlotById = HashMap<Long, Int>(items.size)
        val carried = HashMap<Long, Offset>(items.size)
        val carriedSpeed = HashMap<Long, Offset>(items.size)
        for (index in items.indices) {
            val id = items[index].id
            oldSlotById[id] = index
            carried[id] = settleShift[index] ?: Offset.Zero
            carriedSpeed[id] = settleVelocity[index] ?: Offset.Zero
        }
        val remaining = items.filter { it.id !in idsToRemove }
        items.clear()
        items.addAll(remaining)
        stackCollapsed = false
        consumedDuringCommit = true

        settleShift.clear()
        settleVelocity.clear()
        for (newSlot in items.indices) {
            val id = items[newSlot].id
            val oldSlot = oldSlotById[id] ?: newSlot
            val move = if (oldSlot == newSlot) Offset.Zero else settleMove(oldSlot, newSlot)
            val shift = (carried[id] ?: Offset.Zero) + move
            if (shift != Offset.Zero) {
                settleShift[newSlot] = shift
                val speed = projectShiftOnAxis(carriedSpeed[id] ?: Offset.Zero, shift)
                if (speed != Offset.Zero) {
                    settleVelocity[newSlot] = speed
                }
            }
        }
        slotBounds.entries.removeAll { it.key >= items.size }
        orderChanged = false
        lastSwapFrom = -1
        lastSwapTo = -1
        settleSignal.trySend(Unit)
    }

    /**
     * 松手完成多选整组重排时，把领头卡所在槽位按原相对顺序展开为完整的选中卡片组。
     */
    private fun expandStackInGrid(leadId: Long, stackIds: List<Long>) {
        if (!stackCollapsed || stackIds.size <= 1) return
        val currentById = items.associateBy { it.id }
        val snapshotById = pressSnapshot.associateBy { it.id }
        val expandedIds = expandSelectedStackOrder(
            collapsedOrder = items.map { it.id },
            leadId = leadId,
            stackIds = stackIds,
        )
        val expandedItems = expandedIds.mapNotNull { id -> currentById[id] ?: snapshotById[id] }
        items.clear()
        items.addAll(expandedItems)
        stackCollapsed = false
        settleShift.clear()
        settleVelocity.clear()
    }

    /**
     * 将网格完整恢复到按下前的原始顺序（包括展开所有被收拢的多选卡片），并为可见归位卡片注入平滑滑回偏移。
     */
    internal fun restorePressOrder() {
        if (pressOrder.isEmpty()) return
        val wasCollapsed = stackCollapsed
        stackCollapsed = false
        val alreadyRestored = !wasCollapsed &&
            items.size == pressOrder.size &&
            items.indices.all { items[it].id == pressOrder[it] }
        if (alreadyRestored) {
            orderChanged = false
            lastSwapFrom = -1
            lastSwapTo = -1
            return
        }
        val currentById = items.associateBy { it.id }
        val oldSlotById = HashMap<Long, Int>(items.size)
        for (index in items.indices) {
            oldSlotById[items[index].id] = index
        }
        val carried = HashMap<Long, Offset>(items.size)
        val carriedSpeed = HashMap<Long, Offset>(items.size)
        for (index in items.indices) {
            val id = items[index].id
            carried[id] = settleShift[index] ?: Offset.Zero
            carriedSpeed[id] = settleVelocity[index] ?: Offset.Zero
        }

        val restored = pressOrder.mapIndexed { idx, id ->
            currentById[id] ?: pressSnapshot[idx]
        }
        items.clear()
        items.addAll(restored)

        settleShift.clear()
        settleVelocity.clear()
        for (newSlot in items.indices) {
            val id = items[newSlot].id
            if (id == draggingId) continue
            val oldSlot = oldSlotById[id] ?: continue
            val move = if (oldSlot == newSlot) Offset.Zero else settleMove(oldSlot, newSlot)
            val shift = (carried[id] ?: Offset.Zero) + move
            if (shift != Offset.Zero) {
                settleShift[newSlot] = shift
                val speed = projectShiftOnAxis(carriedSpeed[id] ?: Offset.Zero, shift)
                if (speed != Offset.Zero) {
                    settleVelocity[newSlot] = speed
                }
            }
        }
        orderChanged = false
        lastSwapFrom = -1
        lastSwapTo = -1
        settleSignal.trySend(Unit)
    }

    private fun clearFolderDwell() {
        absorbingTargetId = null
        creatingFolderTargetId = null
        dwellCandidateId = null
        dwellElapsedMillis = 0f
        dwellProgress = 0f
    }

    private fun clearNearRimGrace() {
        nearRimTargetSlot = -1
        nearRimElapsedMillis = 0f
    }

    /**
     * 中心靶心蓄力 + 向心速度防逃跑判定：返回 true 表示当前应暂缓挤开换位。
     * - 指针正朝目标卡片中心移动穿越近侧 22% 边缘带（向心速度 >= 35 dp/s）：目标卡片绝不逃跑；
     * - 在近侧边缘接缝停稳 >= 150ms 或越过目标中心进入远侧/缝隙：立即平滑换位；
     * - 进入中心 56% 靶心且非高速飞掠（<= 380 dp/s）：连续蓄力并输出 0..1 进度条（不再因高分屏微小抖动清零），
     *   满 280ms（已有合集）/ 380ms（单篇叠放）锁定并触发震动。
     */
    private fun evaluateFolderDwell(elapsedMillis: Float): Boolean {
        val dragId = draggingId ?: return false
        val activeStackIds = draggingStackIds.ifEmpty { listOf(dragId) }
        val stackHasFolder = activeStackIds.any { isFolderItem(it) }
        if (!isFolderCenterInteractEnabled() || stackHasFolder) {
            clearFolderDwell()
            clearNearRimGrace()
            recentlyUnlockedTargetId = null
            return false
        }
        val dragCenter = pointerRoot - grabOffset
        val speedDpPerSec = pointerVelocityPxPerSec.getDistance() / densityScale

        // 1) 已锁定目标享更宽的 80% 出圈滞回区，防止松手前轻微偏斜就脱锁或反挤目标卡片
        val lockedId = absorbingTargetId ?: creatingFolderTargetId
        if (lockedId != null) {
            val holdSlot = gridCenterZoneSlot(
                point = dragCenter,
                bounds = slotBounds,
                insetFraction = FOLDER_LOCKED_HOLD_INSET_FRACTION,
                isVisible = ::isVisible,
            )
            if (holdSlot != null && items.getOrNull(holdSlot)?.id == lockedId) {
                clearNearRimGrace()
                dwellProgress = 1f
                return true
            }
            // 刚从已锁定卡片退出：记住该目标，若只是往原槽方向偏出，绝不把该目标卡反推回原槽
            recentlyUnlockedTargetId = lockedId
        }

        val slot = gridCenterZoneSlot(
            point = dragCenter,
            bounds = slotBounds,
            insetFraction = FOLDER_CENTER_INSET_FRACTION,
            isVisible = ::isVisible,
        )
        if (slot != null) {
            clearNearRimGrace()
            val targetId = items.getOrNull(slot)?.id
            if (targetId == null || targetId == dragId) {
                clearFolderDwell()
                return false
            }
            if (recentlyUnlockedTargetId != targetId) {
                recentlyUnlockedTargetId = null
            }
            if (absorbingTargetId == targetId || creatingFolderTargetId == targetId) {
                dwellProgress = 1f
                return true
            }
            if (dwellCandidateId != targetId) {
                dwellCandidateId = targetId
                dwellElapsedMillis = 0f
                dwellProgress = 0f
                absorbingTargetId = null
                creatingFolderTargetId = null
            }
            val threshold = if (isFolderItem(targetId)) {
                FOLDER_ABSORB_DWELL_MILLIS
            } else {
                FOLDER_CREATE_DWELL_MILLIS
            }
            if (speedDpPerSec <= FOLDER_CENTER_FAST_PASS_DP_PER_SEC) {
                dwellElapsedMillis += elapsedMillis
                dwellProgress = (dwellElapsedMillis / threshold).coerceIn(0f, 1f)
                if (dwellElapsedMillis >= threshold) {
                    if (isFolderItem(targetId)) {
                        absorbingTargetId = targetId
                        creatingFolderTargetId = null
                    } else {
                        creatingFolderTargetId = targetId
                        absorbingTargetId = null
                    }
                    recentlyUnlockedTargetId = null
                    dwellProgress = 1f
                    onFolderDwellLocked()
                }
            } else {
                // 高速划过卡片正中时不锁合集，轻微回退进度让快拖顺滑穿过
                dwellElapsedMillis = (dwellElapsedMillis - elapsedMillis * 2f).coerceAtLeast(0f)
                dwellProgress = (dwellElapsedMillis / threshold).coerceIn(0f, 1f)
            }
            return true
        }

        clearFolderDwell()
        val fromSlot = items.indexOfFirst { it.id == dragId }
        val fromCenter = slotBounds[fromSlot]?.center
        val targetSlot = slotAt(dragCenter, hitSlopPx)
        val targetRect = targetSlot?.let { slotBounds[it] }
        val targetId = targetSlot?.let { items.getOrNull(it)?.id }
        if (targetId == null || targetId == dragId) {
            recentlyUnlockedTargetId = null
            clearNearRimGrace()
            return false
        }
        if (recentlyUnlockedTargetId != null && recentlyUnlockedTargetId != targetId) {
            recentlyUnlockedTargetId = null
        }
        if (
            fromCenter != null &&
            targetSlot != fromSlot &&
            targetRect != null &&
            isApproachingTargetNearRim(dragCenter, fromCenter, targetRect, hitSlopPx)
        ) {
            if (nearRimTargetSlot != targetSlot) {
                nearRimTargetSlot = targetSlot
                nearRimElapsedMillis = 0f
            }
            // 刚从该卡片的锁定态向原槽侧偏出：禁止在近侧边缘把该卡片反挤到原槽
            if (recentlyUnlockedTargetId == targetId) {
                nearRimElapsedMillis = 0f
                return true
            }
            val inwardSpeedDpPerSec = computeInwardSpeedDpPerSec(
                velocityPxPerSec = pointerVelocityPxPerSec,
                fromCenter = fromCenter,
                targetCenter = targetRect.center,
                density = densityScale,
            )
            if (
                inwardSpeedDpPerSec >= FOLDER_INWARD_APPROACH_DP_PER_SEC ||
                inwardSpeedDpPerSec <= FOLDER_RETREAT_GUARD_DP_PER_SEC
            ) {
                // 正朝目标卡正中推进（防逃跑），或正往原槽方向退回（防反挤）——均保持目标卡原地不动
                nearRimElapsedMillis = 0f
                return true
            }
            nearRimElapsedMillis += elapsedMillis
            if (nearRimElapsedMillis < FOLDER_NEAR_RIM_PARK_MILLIS) {
                return true
            }
        } else {
            // 越过目标中心进入远侧：解除刚解锁保护，立即平滑换位
            if (recentlyUnlockedTargetId == targetId) {
                recentlyUnlockedTargetId = null
            }
            clearNearRimGrace()
        }
        return false
    }

    private fun evaluateExternalDrop(): MangaDetailDropTarget {
        val drop = resolveExternalDrop(pointerRoot)
        if (drop != activeExternalDrop) {
            activeExternalDrop = drop
            onExternalDropChanged(drop)
        }
        return drop
    }

    /**
     * Hands the finished drag to the screen, but only when it rearranged something.
     *
     * A press that never swapped two cards is not a reorder: the finger moved past the slop and
     * the card followed it, but nothing was rearranged. Committing that would rewrite the whole
     * chapter order and switch the work to manual sorting for a gesture that changed nothing, so
     * it is dropped here. The press still counts as a drag on the caller's side — the card visibly
     * followed the finger — it just leaves no trace behind.
     *
     * 落点先对齐再提交。拖动中的防回摆要求卡片越过接缝 35% 才允许换回去，手指停在原格右半边
     * 时那次换位会被吃掉：卡片看着已经回到原格，顺序却还差一格。按这个顺序提交，就会把"拖出去
     * 又拖回来"当成真的改了顺序，排序方式跟着切成「手动」。松手时落点已经确定，没有来回抖动要
     * 防，所以这里强制补上这一格。
     */
    fun commit() {
        val dragId = draggingId
        val activeStackIds = when {
            draggingStackIds.isNotEmpty() -> draggingStackIds
            dragId != null -> listOf(dragId)
            else -> emptyList()
        }
        val wasMultiStack = activeStackIds.size > 1
        val drop = evaluateExternalDrop()
        if (drop == MangaDetailDropTarget.CANCEL_DRAG) {
            val scrolledAway = abs(listState.firstVisibleItemIndex - pressStartListIndex) >= 1 ||
                abs(listState.firstVisibleItemScrollOffset - pressStartListOffset) > 80
            cancelledDuringCommit = scrolledAway
            restorePressOrder()
            clearFolderDwell()
            clearNearRimGrace()
            if (scrolledAway) {
                onDragCancelled(pressStartListIndex, pressStartListOffset)
            }
            return
        }
        if (drop == MangaDetailDropTarget.EXIT_FOLDER) {
            clearFolderDwell()
            clearNearRimGrace()
            if (activeStackIds.isNotEmpty()) {
                consumeItemsSmoothly(activeStackIds.toHashSet())
                onExternalDropCommit(activeStackIds, drop)
            }
            return
        }
        if (drop != MangaDetailDropTarget.NONE) {
            restorePressOrder()
            clearFolderDwell()
            clearNearRimGrace()
            if (activeStackIds.isNotEmpty()) {
                onExternalDropCommit(activeStackIds, drop)
            }
            return
        }
        val absorbTarget = absorbingTargetId
        if (activeStackIds.isNotEmpty() && absorbTarget != null) {
            clearFolderDwell()
            clearNearRimGrace()
            consumeItemsSmoothly(activeStackIds.toHashSet())
            onAbsorbIntoFolderCommit(activeStackIds, absorbTarget)
            return
        }
        val createTarget = creatingFolderTargetId
        if (activeStackIds.isNotEmpty() && createTarget != null) {
            clearFolderDwell()
            clearNearRimGrace()
            if (stackCollapsed && dragId != null) {
                expandStackInGrid(leadId = dragId, stackIds = activeStackIds)
            }
            // 方向 A（原地叠牌待命）：弹窗命名期间绝不提前移除卡片或重排网格，
            // 原槽以安静虚线占位保持稳定，只有点「确定」才合拢，点「取消」原位弹回。
            consumedDuringCommit = true
            onStackCreateFolderCommit(activeStackIds, createTarget)
            return
        }
        // 严格所见即所得（WYSIWYG）：若手指正压在一张尚未挤开、也未锁定合并态的卡片上松手，
        // 绝不背着用户强行补一次换位——视觉上没挤开就安静弹回当前可见空位（或原位）。
        val hoveringUnmovedCard = dwellCandidateId != null || nearRimTargetSlot >= 0
        clearFolderDwell()
        clearNearRimGrace()
        if (!hoveringUnmovedCard && !isExternalScrolling) {
            var guard = 0
            while (guard++ < SNAP_STEP_LIMIT && moveToTargetAtPointer(force = true)) {
                // 一次只走一格，追上落点为止。
            }
        }
        if (stackCollapsed && dragId != null) {
            val collapsedChanged = orderChanged && items.map { it.id } != collapsedInitialOrder
            if (!collapsedChanged) {
                restorePressOrder()
                return
            }
            expandStackInGrid(leadId = dragId, stackIds = activeStackIds)
            if (items.map { it.id } != pressOrder) {
                onCommit()
                onBatchReorderCommitted(wasMultiStack)
            }
            return
        }
        // 对齐之后和按下时的顺序比：拖出去又拖回来等于没改，不必提交，排序方式也就不会跟着
        // 变成「手动」。
        if (orderChanged && items.map { it.id } != pressOrder) {
            onCommit()
            onBatchReorderCommitted(wasMultiStack)
        }
    }

    fun toRoot(local: Offset): Offset = listTopLeft + local

    /**
     * The card a press at [point] may claim, or null when the press is not on a card at all.
     *
     * Strict on purpose: the grid only takes a press that lands on a card. The fallback in
     * [slotAt] is there to resolve a drag target mid-gesture, where the finger legitimately
     * leaves the cards; letting it answer for a press let the arbiter claim a card from anywhere
     * in the list, so a long press on the work's own title resolved to whichever chapter happened
     * to be nearest and selected it.
     */
    fun cellIdAt(point: Offset, slopPx: Float): Long? =
        gridSlotAt(
            point = point,
            slopPx = slopPx,
            bounds = slotBounds,
            allowFallback = false,
            columns = columns,
            columnPitchPx = columnPitch,
            isVisible = ::isVisible,
        )?.let { items.getOrNull(it)?.id }

    /** The cell a dragged finger is over, which may lie beside or past the laid-out cards. */
    private fun slotAt(point: Offset, slopPx: Float): Int? =
        gridSlotAt(
            point = point,
            slopPx = slopPx,
            bounds = slotBounds,
            allowFallback = true,
            columns = columns,
            columnPitchPx = columnPitch,
            isVisible = ::isVisible,
        )

    fun isOnTitle(id: Long): Boolean {
        val rect = titleBounds[id] ?: return false
        if (!isVisible(rect)) return false
        return rect.inflate(hitSlopPx).contains(pointerRoot)
    }

    fun onDragMove(local: Offset) {
        val nextRoot = toRoot(local)
        val nowNanos = System.nanoTime()
        if (lastMoveNanos > 0L) {
            val dtSec = (nowNanos - lastMoveNanos) / 1_000_000_000f
            if (dtSec in 0.002f..0.15f) {
                val instantV = (nextRoot - pointerRoot) / dtSec
                pointerVelocityPxPerSec = pointerVelocityPxPerSec * 0.45f + instantV * 0.55f
            } else if (dtSec > 0.15f) {
                pointerVelocityPxPerSec = Offset.Zero
            }
        }
        lastMoveNanos = nowNanos
        pointerRoot = nextRoot
        val wasMoved = movedAfterLongPress
        movedAfterLongPress = movedAfterLongPress ||
            (pointerRoot - dragStartRoot).getDistance() > dragSlopPx
        if (draggingId == null && pressedId != null) settleSignal.trySend(Unit)
        draggingId = pressedId
        if (!wasMoved && movedAfterLongPress) {
            val leadId = pressedId
            val resolvedStack = pendingStackIds.ifEmpty { listOfNotNull(leadId) }
            draggingStackIds = resolvedStack
            if (leadId != null && resolvedStack.size > 1) {
                collapseStackInGrid(leadId = leadId, stackIds = resolvedStack)
            }
            onDraggingActiveChanged(true)
            onStackDragStateChanged(true, resolvedStack)
        }
        if (movedAfterLongPress) {
            updateTravelledForCancel()
            if (isExternalScrolling) return
            val drop = evaluateExternalDrop()
            if (drop != MangaDetailDropTarget.NONE) {
                // 悬停顶栏只冻结网格不动，不提前把沿途卡片全部退回原位造成界面剧烈跳动
                clearFolderDwell()
                clearNearRimGrace()
            } else if (!evaluateFolderDwell(0f)) {
                moveToTargetAtPointer()
            }
        }
    }

    private fun updateTravelledForCancel() {
        if (notifiedTravelledForCancel || !movedAfterLongPress) return
        val scrolled = abs(listState.firstVisibleItemIndex - pressStartListIndex) >= 1
        val movedFar = cancelTravelThresholdPx > 0f &&
            (pointerRoot - dragStartRoot).getDistance() >= cancelTravelThresholdPx
        if (orderChanged || scrolled || movedFar) {
            notifiedTravelledForCancel = true
            onTravelledForCancelChanged(true)
        }
    }

    /**
     * 锁屏幕刷新率（120Hz/144Hz）的渐进巡航单指边缘自动滚动，返回本帧速度（dp/s，正向下负向上）。
     * 顶部触发带自动避开顶栏，底部触发带自动避开导航栏；贴边持续保持 > 0.55s 后柔顺提速至高速巡航。
     */
    private fun stepAutoScroll(elapsedMillis: Float): Float {
        if (
            elapsedMillis <= 0f ||
            !movedAfterLongPress ||
            isExternalScrolling ||
            activeExternalDrop != MangaDetailDropTarget.NONE ||
            absorbingTargetId != null ||
            creatingFolderTargetId != null ||
            autoScrollEdgeBandPx <= 0f
        ) {
            edgeHoldSeconds = 0f
            return 0f
        }
        val usableTop = listTopLeft.y + topScrollInsetPx
        val usableBottom = listTopLeft.y + listHeight - bottomScrollInsetPx
        val usableHeight = usableBottom - usableTop
        if (usableHeight <= 0f) {
            edgeHoldSeconds = 0f
            return 0f
        }
        val band = min(autoScrollEdgeBandPx, usableHeight / 3.2f)
        if (band <= 0f) {
            edgeHoldSeconds = 0f
            return 0f
        }
        val y = pointerRoot.y
        val signedRatio = when {
            y < usableTop + band -> -((usableTop + band - y) / band).coerceIn(0f, 1f)
            y > usableBottom - band -> ((y - (usableBottom - band)) / band).coerceIn(0f, 1f)
            else -> {
                edgeHoldSeconds = 0f
                return 0f
            }
        }
        val absRatio = abs(signedRatio)
        val dtSec = elapsedMillis / 1_000f
        if (absRatio >= AUTO_SCROLL_CRUISE_EDGE_RATIO) {
            edgeHoldSeconds =
                (edgeHoldSeconds + dtSec).coerceAtMost(AUTO_SCROLL_CRUISE_DELAY_SEC + AUTO_SCROLL_CRUISE_RAMP_SEC)
        } else {
            edgeHoldSeconds = (edgeHoldSeconds - dtSec * 3f).coerceAtLeast(0f)
        }
        val speedDpPerSec = computeAutoScrollSpeedDpPerSec(absRatio, edgeHoldSeconds)
        val signedDpPerSec = if (signedRatio < 0f) -speedDpPerSec else speedDpPerSec
        val deltaPx = signedDpPerSec * densityScale * dtSec
        if (deltaPx != 0f) {
            listState.dispatchRawDelta(deltaPx)
        }
        return signedDpPerSec
    }

    fun moveToTargetAtPointer(force: Boolean = false): Boolean {
        val id = draggingId ?: return false
        // Hit test with the card's own centre, not the bare pointer: grabbing a card near its
        // edge would otherwise let the finger reach the next cell while the card is still behind.
        val dragCenter = pointerRoot - grabOffset
        val target = slotAt(dragCenter, hitSlopPx) ?: return false
        val from = items.indexOfFirst { it.id == id }
        if (from < 0 || from == target) return false
        val to = target.coerceIn(0, items.lastIndex)
        if (to == from) return false
        // One cell at a time. A single jump across the whole range would displace every card in
        // between at once, which reads as the grid exploding rather than making room.
        //
        // The step also has to stay inside the list: a cell past its end was never laid out, so
        // it can neither be drawn nor swapped into, and the step down from the row above a ragged
        // last row overshoots into exactly such a cell.
        val step = gridStepTowards(from, to, columns, items.lastIndex) { slotBounds[it]?.center }
        // A swap only reads as a glide when both cells have reported a rectangle. A row that has
        // just scrolled in has not run onGloballyPositioned yet; swapping without the pair leaves
        // settleMove nothing to measure, so the card jumps straight to its new cell instead of
        // being pushed aside. Skip and let the frame loop retry once the geometry lands.
        if (!hasGeometry(from, step)) return false
        if (!force) {
            if (step == lastSwapFrom && from == lastSwapTo && !crossedBackOverSeam(from, step)) return false
            if (System.nanoTime() - lastSwapNanos < SWAP_THROTTLE_MILLIS * 1_000_000L) return false
        }
        lastSwapFrom = from
        lastSwapTo = step
        lastSwapNanos = System.nanoTime()
        swapOnce(from, step)
        return true
    }

    private fun crossedBackOverSeam(from: Int, to: Int): Boolean {
        val fromCenter = slotBounds[from]?.center ?: return true
        val toCenter = slotBounds[to]?.center ?: return true
        return crossedBackOverSeam(
            cardCenter = pointerRoot - grabOffset,
            fromCenter = fromCenter,
            toCenter = toCenter,
            hysteresis = SWAP_REVERSAL_HYSTERESIS_FRACTION,
        )
    }

    /** Offset that pins the dragged card to the pointer. */
    fun offsetFor(id: Long): Offset {
        if (draggingId != id) return Offset.Zero
        val slot = items.indexOfFirst { it.id == id }
        val center = slotBounds[slot]?.center ?: Offset.Zero
        return (pointerRoot - grabOffset) - center
    }

    /** Offset the card sitting in [slot] still has to glide through. */
    fun settleFor(slot: Int): Offset = settleShift[slot] ?: Offset.Zero

    /**
     * Distance a card has to travel because it moved from [source] to [slot].
     *
     * Two cells on one row share a baseline; any vertical difference between them is the list
     * scrolling between two position callbacks rather than a real change of row. Pinning it to
     * zero keeps a card that stays on its row sliding sideways, which is what "being pushed
     * along" looks like. Only a card that actually crosses a row boundary travels diagonally.
     */
    private fun settleMove(source: Int, slot: Int): Offset {
        val sourceCenter = slotBounds[source]?.center ?: return Offset.Zero
        val slotCenter = slotBounds[slot]?.center ?: return Offset.Zero
        val move = sourceCenter - slotCenter
        return if (source / columns == slot / columns) Offset(move.x, 0f) else move
    }

    private fun swapOnce(from: Int, to: Int) {
        val range = min(from, to)..max(from, to)
        // Snapshot the glides before the list moves: each card keeps whatever distance and speed
        // it had left, but measured against the cell it is about to occupy.
        val carried = HashMap<Int, Offset>(range.last - range.first + 1)
        val carriedSpeed = HashMap<Int, Offset>(range.last - range.first + 1)
        for (slot in range) {
            val source = gridSlotSource(slot, from, to)
            carried[slot] = settleShift[source] ?: Offset.Zero
            carriedSpeed[slot] = settleVelocity[source] ?: Offset.Zero
        }

        val item = items.removeAt(from)
        items.add(to, item)

        for (slot in range) {
            val move = settleMove(gridSlotSource(slot, from, to), slot)
            // The card does not jump: the list moved it by -move, so the shift grows by +move and
            // it stays exactly where it was drawn a moment ago.
            val shift = (carried[slot] ?: Offset.Zero) + move
            if (shift == Offset.Zero) {
                settleShift.remove(slot)
                settleVelocity.remove(slot)
                continue
            }
            // Aim the speed down the line that is left to travel. Speed across that line is what
            // turns a straight glide into an arc, and dropping the position onto the line instead
            // would teleport the card sideways.
            val speed = projectShiftOnAxis(carriedSpeed[slot] ?: Offset.Zero, shift)
            settleShift[slot] = shift
            if (speed == Offset.Zero) {
                settleVelocity.remove(slot)
            } else {
                settleVelocity[slot] = speed
            }
        }
        orderChanged = true
        settleSignal.trySend(Unit)
    }

    /**
     * Advances every outstanding glide, one frame at a time. Must run in a scope that owns a
     * [androidx.compose.runtime.MonotonicFrameClock]; a pointer input scope does not have one.
     *
     * It also keeps re-evaluating the drop target: auto-scroll and a finger held still both change
     * which cell the pointer is over without producing a pointer event, and without this the order
     * would stall part-way through a catch-up.
     */
    internal suspend fun runSettleLoop() {
        var lastNanos = 0L
        while (isDragging || settleShift.isNotEmpty()) {
            withFrameNanos { nanos ->
                var frameElapsed = 0f
                if (lastNanos != 0L) {
                    val elapsedMillis = (nanos - lastNanos) / 1_000_000f
                    if (elapsedMillis > 0f) {
                        frameElapsed = elapsedMillis.coerceAtMost(SETTLE_MAX_STEP_MILLIS)
                        advanceSettle(elapsedMillis)
                    }
                }
                lastNanos = nanos
                if (isDragging && movedAfterLongPress) {
                    val idleSinceMoveMs = (System.nanoTime() - lastMoveNanos) / 1_000_000f
                    if (idleSinceMoveMs > 40f && pointerVelocityPxPerSec != Offset.Zero) {
                        pointerVelocityPxPerSec = pointerVelocityPxPerSec * 0.6f
                        if (pointerVelocityPxPerSec.getDistance() < 12f) {
                            pointerVelocityPxPerSec = Offset.Zero
                        }
                    }
                    updateTravelledForCancel()
                    val autoScrollSpeed = stepAutoScroll(frameElapsed)
                    if (!isExternalScrolling) {
                        val drop = evaluateExternalDrop()
                        if (drop != MangaDetailDropTarget.NONE) {
                            clearFolderDwell()
                            clearNearRimGrace()
                        } else if (abs(autoScrollSpeed) > AUTO_SCROLL_SWAP_PAUSE_DP_PER_SEC) {
                            clearFolderDwell()
                            clearNearRimGrace()
                        } else if (abs(autoScrollSpeed) > AUTO_SCROLL_DWELL_PAUSE_DP_PER_SEC) {
                            clearFolderDwell()
                            clearNearRimGrace()
                            moveToTargetAtPointer()
                        } else if (!evaluateFolderDwell(frameElapsed)) {
                            moveToTargetAtPointer()
                        }
                    }
                }
            }
        }
    }

    /** 命名弹窗点击「确定」后，平滑合拢原本保留为虚线待命的卡片槽位。 */
    fun confirmCreateStandby(draggedIds: Set<Long>) {
        if (draggedIds.isEmpty()) return
        consumeItemsSmoothly(draggedIds)
    }

    /**
     * 命名弹窗点击「取消」后：
     * - 若拖向目标途中曾挤开过邻居，先平滑复原原序；
     * - 将叠牌在目标卡上的卡片从目标卡中心柔和弹回一直为它留着的原槽，保持置顶不钻邻居下方。
     */
    fun cancelCreateStandby(draggedIds: Set<Long>, targetId: Long) {
        restorePressOrder()
        val targetSlot = items.indexOfFirst { it.id == targetId }
        val targetCenter = slotBounds[targetSlot]?.center ?: return
        if (draggedIds.isEmpty()) return
        var firstSettlingId: Long? = null
        var firstSettlingSlot = -1
        val nextElevated = HashSet<Long>(draggedIds.size)
        for (id in draggedIds) {
            val slot = items.indexOfFirst { it.id == id }
            val slotCenter = slotBounds[slot]?.center ?: continue
            val delta = targetCenter - slotCenter
            if (delta != Offset.Zero) {
                settleShift[slot] = delta
                settleVelocity.remove(slot)
                nextElevated.add(id)
                if (firstSettlingId == null) {
                    firstSettlingId = id
                    firstSettlingSlot = slot
                }
            }
        }
        if (firstSettlingId != null) {
            settlingDraggedId = firstSettlingId
            settlingCardIds = nextElevated
            settlingDraggedSlot = firstSettlingSlot
            settleSignal.trySend(Unit)
        }
    }

    /** 仅供单元测试推进中心靶心蓄力状态，复现真实帧循环停稳锁定路径。 */
    internal fun stepFolderDwellForTest(elapsedMillis: Float): Boolean {
        pointerVelocityPxPerSec = Offset.Zero
        return evaluateFolderDwell(elapsedMillis)
    }

    private fun advanceSettle(elapsedMillis: Float) {
        val step = (elapsedMillis / 1_000f).coerceAtMost(SETTLE_MAX_STEP_MILLIS / 1_000f)
        val arrived = ArrayList<Int>()
        for ((slot, shift) in settleShift) {
            val next = settleStep(shift, settleVelocity[slot] ?: Offset.Zero, step)
            if (next.settled) {
                arrived += slot
            } else {
                settleShift[slot] = next.shift
                settleVelocity[slot] = next.speed
            }
        }
        arrived.forEach {
            settleShift.remove(it)
            settleVelocity.remove(it)
            if (it == settlingDraggedSlot) {
                settlingDraggedId = null
                settlingDraggedSlot = -1
            }
        }
        if (settleShift.isEmpty()) {
            settlingDraggedId = null
            settlingCardIds = emptySet()
            settlingDraggedSlot = -1
        }
    }

    private fun isVisible(rect: Rect): Boolean {
        val top = rect.top - listTopLeft.y
        return top < listHeight && rect.bottom - listTopLeft.y > 0f
    }

    private fun hasGeometry(from: Int, to: Int): Boolean =
        slotBounds.containsKey(from) && slotBounds.containsKey(to)
}

/**
 * The neighbouring cell a card passes through on its way from [from] to [to].
 *
 * Walking the flat index one step at a time only behaves while the two cells share a row. From
 * the right-hand column of a three-wide grid, `from - 1` is the cell to the *left*, so a finger
 * dragged upwards shoves its own row sideways for two swaps before it ever reaches the row the
 * finger is actually over — and with the swap throttle in the way the finger outruns the walk,
 * which is why the cell above sometimes never moves at all.
 *
 * The step therefore follows the grid: along the row while rows match, along the column while
 * columns match, and down the longer leg when the move is diagonal. Either leg leaves the other
 * axis untouched and shrinks its own by exactly one cell, so the walk always arrives.
 */
fun gridStepTowards(
    from: Int,
    to: Int,
    columns: Int,
    lastIndex: Int = Int.MAX_VALUE,
    centerOf: (Int) -> Offset? = { null },
): Int {
    val fromRow = from / columns
    val toRow = to / columns
    val fromCol = from % columns
    val toCol = to % columns
    val step = when {
        fromRow == toRow -> from + if (toCol > fromCol) 1 else -1
        fromCol == toCol -> from + if (toRow > fromRow) columns else -columns
        // Diagonal. Compare the legs in pixels rather than in cells: a card is taller than it
        // is wide, so one row is a longer trip than one column and the row is crossed first.
        else -> {
            val fromCenter = centerOf(from)
            val toCenter = centerOf(to)
            val dx: Float
            val dy: Float
            if (fromCenter != null && toCenter != null) {
                dx = abs(toCenter.x - fromCenter.x)
                dy = abs(toCenter.y - fromCenter.y)
            } else {
                dx = abs(toCol - fromCol).toFloat()
                dy = abs(toRow - fromRow).toFloat()
            }
            if (dx >= dy) {
                from + if (toCol > fromCol) 1 else -1
            } else {
                from + if (toRow > fromRow) columns else -columns
            }
        }
    }
    // A row that is not full ends before its last column does, so the step down onto it lands on
    // a cell that was never laid out. Land on the last real cell instead — that is the cell the
    // card was aimed at anyway — and where it is already there, take the plain one-slot step,
    // which on a ragged row is always the cell beside it.
    val clamped = step.coerceIn(0, lastIndex)
    return if (clamped != from) clamped else (from + if (to > from) 1 else -1).coerceIn(0, lastIndex)
}

/**
 * Which slot the card now sitting at [index] came from, after `removeAt(from) + add(to, item)`.
 *
 * For `L = [A, B, C, D, E]` with `from = 1 (B)` and `to = 3 (D)`:
 * `removeAt(1) -> [A, C, D, E]`; `add(3, B) -> [A, C, D, B, E]`, so index 1 holds what used to
 * be at 2, index 2 what used to be at 3, and index 3 what used to be at 1. In other words the
 * range `[from, to - 1]` shifts down by one and `to` receives [from].
 */
fun gridSlotSource(index: Int, from: Int, to: Int): Int {
    val range = min(from, to)..max(from, to)
    return when (index) {
        to -> from
        in range -> if (from < to) index + 1 else index - 1
        else -> index
    }
}

/**
 * Keeps only the part of [shift] that runs along [axis].
 *
 * A card can still be mid-glide from an earlier swap when the next one moves it along a
 * different axis. Carrying the whole vector over would bend the path; carrying the along-axis
 * component keeps every leg straight.
 */
fun projectShiftOnAxis(shift: Offset, axis: Offset): Offset {
    val lengthSquared = axis.x * axis.x + axis.y * axis.y
    if (lengthSquared <= 0f) return shift
    val scale = (shift.x * axis.x + shift.y * axis.y) / lengthSquared
    if (scale.isInfinite()) return shift
    return Offset(axis.x * scale, axis.y * scale)
}

/** One frame of a glide: where the card is, how fast it is moving, and whether it has arrived. */
internal data class SettleSample(
    val shift: Offset,
    val speed: Offset,
    val settled: Boolean,
)

/**
 * Advances a glide by [stepSeconds]. Critically damped, so a card pulls away from rest instead of
 * being thrown, covers the remaining distance without overshooting, and arrives at rest — which
 * is what lets a re-targeted card carry its speed into the new direction instead of restarting.
 */
internal fun settleStep(shift: Offset, speed: Offset, stepSeconds: Float): SettleSample {
    val acceleration = shift * (-SETTLE_OMEGA * SETTLE_OMEGA) + speed * (-2f * SETTLE_OMEGA)
    val nextSpeed = speed + acceleration * stepSeconds
    val nextShift = shift + nextSpeed * stepSeconds
    val settled = abs(nextShift.x) < SETTLE_EPSILON_PX &&
        abs(nextShift.y) < SETTLE_EPSILON_PX &&
        abs(nextSpeed.x) < SETTLE_VELOCITY_EPSILON_PX &&
        abs(nextSpeed.y) < SETTLE_VELOCITY_EPSILON_PX
    return SettleSample(nextShift, nextSpeed, settled)
}

/**
 * Whether the dragged card has travelled far enough towards [toCenter] to justify undoing the
 * swap that just put it at [fromCenter]. Hovering on the seam leaves [progress] near zero and
 * the reversal is refused.
 */
fun crossedBackOverSeam(
    cardCenter: Offset,
    fromCenter: Offset,
    toCenter: Offset,
    hysteresis: Float,
): Boolean {
    val axisX = toCenter.x - fromCenter.x
    val axisY = toCenter.y - fromCenter.y
    val lengthSquared = axisX * axisX + axisY * axisY
    // With no geometry to judge by, let the swap through rather than stranding the card.
    if (lengthSquared <= 0f) return true
    val relativeX = cardCenter.x - fromCenter.x
    val relativeY = cardCenter.y - fromCenter.y
    val progress = (relativeX * axisX + relativeY * axisY) / lengthSquared
    return progress >= 0.5f * (1f + hysteresis)
}

/**
 * The cell under [point], or null when there is nothing to go on.
 *
 * Cells that scrolled out of the list are ignored even if their rectangle is still cached:
 * during a fast scroll the geometry lags behind the composited position and would answer for a
 * cell the user cannot see.
 */
fun gridSlotAt(
    point: Offset,
    slopPx: Float,
    bounds: Map<Int, Rect>,
    allowFallback: Boolean,
    columns: Int = 1,
    columnPitchPx: Float = 0f,
    isVisible: (Rect) -> Boolean,
): Int? {
    var slot: Int? = null
    var bestDistance = Float.MAX_VALUE
    var fallback: Int? = null
    var fallbackDistance = Float.MAX_VALUE
    for ((index, rect) in bounds) {
        if (!isVisible(rect)) continue
        val distance = (rect.center - point).getDistance()
        if (distance < fallbackDistance) {
            fallbackDistance = distance
            fallback = index
        }
        if (rect.inflate(slopPx).contains(point) && distance < bestDistance) {
            bestDistance = distance
            slot = index
        }
    }
    if (slot != null) return slot
    if (!allowFallback) return null
    // The gaps between cards belong to no cell, and so does the trailing space of a row that is
    // not full. The nearest centre is not the answer: beside the last card of such a row the
    // nearest centre sits on the row above, so the drag would land in that row instead of the one
    // it is over. Rebuilding the column from the lattice names the row the drag is over.
    val lattice = gridLatticeSlot(point, bounds, columns, columnPitchPx, isVisible)
    if (lattice != null) {
        // The lattice also names cells that were never laid out: the trailing space of a row that
        // is not full. No card sits in one, so it is not a target, and that includes the cell
        // right beside the last card — reaching the card is what should move it, and a blank that
        // answers for it shifts it while the finger is still beside it, not on it.
        //
        // It matters because a caller that clamps a target into the list turns a blank cell into
        // the last real one, which slips past every "was it ever laid out" check.
        return lattice.takeIf { bounds.containsKey(it) }
    }
    return fallback
}

/**
 * The cell [point] would land in if the row it is over were full.
 *
 * Rows share one lattice, so the band the point is in plus the column pitch is enough to name a
 * cell that was never laid out: a gutter between two cards, or the trailing space of a row that
 * is not full. Only some of those hold a card, so what such a cell means is left to the caller.
 * Null when the lattice cannot be rebuilt, leaving the caller its own fallback.
 */
internal fun gridLatticeSlot(
    point: Offset,
    bounds: Map<Int, Rect>,
    columns: Int,
    columnPitchPx: Float,
    isVisible: (Rect) -> Boolean,
): Int? {
    if (columns < 2 || columnPitchPx <= 0f) return null
    var anchor: Int? = null
    var anchorRect: Rect? = null
    var anchorDistance = Float.MAX_VALUE
    for ((index, rect) in bounds) {
        if (!isVisible(rect)) continue
        // The row is the band the point is closest to vertically. Inside a band the distance is
        // zero, so the row the card is actually over wins however near the other rows' centres
        // are — which is exactly the case the nearest centre gets wrong.
        val distance = verticalDistance(point.y, rect)
        if (distance < anchorDistance) {
            anchorDistance = distance
            anchor = index
            anchorRect = rect
        }
    }
    val slot = anchor ?: return null
    val rect = anchorRect ?: return null
    val row = slot / columns
    val rowLeft = rect.left - (slot % columns) * columnPitchPx
    // Columns are named by their centres, so a point in a gutter goes to the nearer side.
    val column = ((point.x - rowLeft - rect.width / 2f) / columnPitchPx)
        .roundToInt()
        .coerceIn(0, columns - 1)
    return row * columns + column
}

/**
 * 判断 [point] 是否落在某个可见卡片的内缩中心热区（四边各缩 [insetFraction]）内。
 * 中心热区用于识别「移入合集 / 两卡叠放新建合集」，与外围边缘快速换位解耦。
 */
internal fun gridCenterZoneSlot(
    point: Offset,
    bounds: Map<Int, Rect>,
    insetFraction: Float,
    isVisible: (Rect) -> Boolean,
): Int? {
    var bestSlot: Int? = null
    var bestDistance = Float.MAX_VALUE
    for ((index, rect) in bounds) {
        if (!isVisible(rect)) continue
        val dx = rect.width * insetFraction
        val dy = rect.height * insetFraction
        if (point.x in (rect.left + dx)..(rect.right - dx) &&
            point.y in (rect.top + dy)..(rect.bottom - dy)
        ) {
            val d = (rect.center - point).getDistance()
            if (d < bestDistance) {
                bestDistance = d
                bestSlot = index
            }
        }
    }
    return bestSlot
}

/**
 * 判断 [point] 是否正处于 [targetRect]（含 [slopPx] 列间缝隙缓冲）面向 [fromCenter] 的「近侧边缘」内。
 * 与 `slotAt` 使用完全一致的 [slopPx] 外扩，消除列间 `4dp` 缝隙里“还没碰到目标卡边沿就被提前挤走”的漏网区间。
 */
internal fun isApproachingTargetNearRim(
    point: Offset,
    fromCenter: Offset,
    targetRect: Rect,
    slopPx: Float = 0f,
): Boolean {
    if (!targetRect.inflate(slopPx).contains(point)) return false
    val axisX = targetRect.center.x - fromCenter.x
    val axisY = targetRect.center.y - fromCenter.y
    if (axisX == 0f && axisY == 0f) return false
    val relX = point.x - targetRect.center.x
    val relY = point.y - targetRect.center.y
    return (relX * axisX + relY * axisY) < 0f
}

/**
 * 计算当前拖拽速度沿 [fromCenter] → [targetCenter] 方向的向心分量（dp/s）。
 * 正值表示手指正朝着目标卡片中心推进，用于防止目标卡片在手指尚未落入中心靶心前逃走。
 */
internal fun computeInwardSpeedDpPerSec(
    velocityPxPerSec: Offset,
    fromCenter: Offset,
    targetCenter: Offset,
    density: Float,
): Float {
    val axisX = targetCenter.x - fromCenter.x
    val axisY = targetCenter.y - fromCenter.y
    val len = hypot(axisX, axisY)
    if (len <= 0.001f || density <= 0f) return 0f
    return ((velocityPxPerSec.x * axisX + velocityPxPerSec.y * axisY) / len) / density
}

/**
 * 单指边缘自动滚动的二次缓起 + 贴边渐进巡航速度曲线（单位：dp/s）。
 * - [rawRatio] ∈ [0, 1]：进入边缘带的深度（0 为刚接触边缘带，1 为贴紧屏幕边缘）；
 * - [edgeHoldSeconds]：贴紧边缘带深处（>= 0.72）的累计保持秒数，超过 0.55s 后柔顺提速至高速巡航。
 */
internal fun computeAutoScrollSpeedDpPerSec(
    rawRatio: Float,
    edgeHoldSeconds: Float,
): Float {
    val clamped = rawRatio.coerceIn(0f, 1f)
    if (clamped <= 0f) return 0f
    val eased = clamped * clamped
    val base = AUTO_SCROLL_MIN_DP_PER_SEC +
        eased * (AUTO_SCROLL_MAX_BASE_DP_PER_SEC - AUTO_SCROLL_MIN_DP_PER_SEC)
    val cruiseT = ((edgeHoldSeconds - AUTO_SCROLL_CRUISE_DELAY_SEC) / AUTO_SCROLL_CRUISE_RAMP_SEC)
        .coerceIn(0f, 1f)
    val smoothCruise = cruiseT * cruiseT * (3f - 2f * cruiseT)
    val multiplier = 1f + smoothCruise * (AUTO_SCROLL_CRUISE_MAX_MULT - 1f)
    return base * multiplier
}

/**
 * 多选成堆拖拽收拢算法：若拖起的领头卡 [leadId] 属于多选集合 [selectedIds] 且选中数 >= 2，
 * 按原列表相对顺序抽出 `stackIds`，并把其余已选卡片临时折叠进领头卡；否则保持单卡拖拽。
 */
internal fun collapseSelectedStackOrder(
    order: List<Long>,
    leadId: Long,
    selectedIds: Set<Long>,
): Pair<List<Long>, List<Long>> {
    if (leadId !in selectedIds || selectedIds.size <= 1) {
        return order to listOf(leadId)
    }
    val stackIds = order.filter { it in selectedIds }
    if (stackIds.size <= 1) {
        return order to listOf(leadId)
    }
    val stackSet = stackIds.toHashSet()
    val collapsed = order.filter { it == leadId || it !in stackSet }
    return collapsed to stackIds
}

/**
 * 多选成堆拖拽展开算法：把折叠后列表 [collapsedOrder] 中的领头卡 [leadId] 原地替换为
 * 保持相对顺序的完整卡片组 [stackIds]。
 */
internal fun expandSelectedStackOrder(
    collapsedOrder: List<Long>,
    leadId: Long,
    stackIds: List<Long>,
): List<Long> {
    if (stackIds.size <= 1) return collapsedOrder
    val out = ArrayList<Long>(collapsedOrder.size + stackIds.size - 1)
    var inserted = false
    for (id in collapsedOrder) {
        if (id == leadId && !inserted) {
            out.addAll(stackIds)
            inserted = true
        } else {
            out.add(id)
        }
    }
    if (!inserted) {
        out.addAll(stackIds)
    }
    return out
}

/** How far [y] lies outside [rect] vertically; zero while it is inside the band. */
private fun verticalDistance(y: Float, rect: Rect): Float = when {
    y < rect.top -> rect.top - y
    y > rect.bottom -> y - rect.bottom
    else -> 0f
}

fun Modifier.chapterGridSlotBounds(
    state: ChapterGridDragState,
    slot: Int,
): Modifier = this.onGloballyPositioned { state.onSlotPlaced(slot, it) }

/**
 * Long-press arbiter for the chapter grid.
 *
 * It owns the long press while it is enabled so that the press is classified once, by a single
 * owner that also sees the movement: long press in place copies a title or toggles selection,
 * long press and move reorders. Both hold whether or not a selection is open, so a card can be
 * dragged out of an existing selection exactly as in the list.
 */
@Composable
fun Modifier.chapterGridDragSource(
    state: ChapterGridDragState,
    enabled: Boolean,
    onLongPressInPlace: (Long, Boolean) -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    // This has to outlive the composition that created it and must never become a key of the
    // gesture below: a long press in place opens or closes the selection bar, and making that a
    // key restarts the gesture mid-press, the up event goes through unconsumed and the card's
    // own clickable opens the reader.
    val onLongPress by rememberUpdatedState(onLongPressInPlace)
    val edgePx = with(density) { AutoScrollEdgeBand.toPx() }
    val hitSlopPx = with(density) { HitSlop.toPx() }
    val cancelThresholdPx = with(density) { CANCEL_TRAVEL_THRESHOLD.toPx() }
    state.updateScrollMetrics(
        edgeBandPx = edgePx,
        density = density.density,
        cancelThresholdPx = cancelThresholdPx,
    )

    DisposableEffect(state) {
        onDispose { state.clearBounds() }
    }
    LaunchedEffect(state) {
        for (signal in state.settleSignal) {
            state.runSettleLoop()
        }
    }

    if (!enabled) return this

    return this.pointerInput(
        state,
        hitSlopPx,
        haptic,
    ) {
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val id = state.cellIdAt(state.toRoot(down.position), hitSlopPx)
                ?: return@awaitEachGesture
            val slopPx = viewConfiguration.touchSlop
            val timeoutMillis = viewConfiguration.longPressTimeoutMillis

            // Wait out the long press, bailing out the moment the finger travels far enough to
            // be a scroll or a swipe, or lifts early. Without the timeout a finger held perfectly
            // still would never resolve, since no further pointer event arrives.
            var aborted = false
            withTimeoutOrNull(timeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val delta = change.position - down.position
                    if (max(abs(delta.x), abs(delta.y)) > slopPx) break
                }
                aborted = true
            }
            if (aborted) return@awaitEachGesture

            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            state.beginPress(id, state.toRoot(down.position), slopPx, hitSlopPx)

            down.consume()
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                // 抬起也要吃掉。卡片自己身上的 clickable 早就看到了按下，只要抬起没被
                // 消费它就会当成一次点击，长按原地选中或复制完标题就顺势打开阅读器。
                if (!change.pressed) {
                    change.consume()
                    break
                }
                // 从长按成立那一刻起，每一次移动都要吃掉。是否算"移动过"是在下面这次
                // onDragMove 里才算出来的，所以第一个移动事件上 movedAfterLongPress 必然
                // 还是 false —— 等到它变 true 再吃，那第一个事件就漏给了 LazyColumn 的
                // 滚动手势。它一路累积着长按期间手指的微小位移，正好在这一帧跨过
                // touchSlop，于是把这一次位移当成滚动吃掉：卡片刚被拎起，列表就向上抖
                // 一下。抖完我们才吃，所以它只发生一次。拖拽中想滚列表走的是边缘自动
                // 滚动那条路，不受影响。
                change.consume()
                state.onDragMove(change.position)
            }

            // 动过就是拖：换过位才算排序，没换位就什么都不发生（卡片已经跟手走过，弹回去就是
            // 答案）。两种情况都不再回落到长按——视觉上已经进入拖拽了，松手不能退回选中。
            if (state.movedAfterLongPress) {
                state.commit()
            } else {
                onLongPress(id, state.isOnTitle(id))
            }
            state.endDrag()
        }
    }
}
