package eu.kanade.presentation.manga.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

/** 详情页拖拽期间的外部非排序落点类型（主封面、合集封面、移出合集、多选新建合集、取消拖拽）。 */
enum class MangaDetailDropTarget {
    NONE,
    WORK_COVER,
    FOLDER_COVER,
    EXIT_FOLDER,
    CREATE_FOLDER,
    CANCEL_DRAG,
}

/**
 * 判定原位元素（主封面或合集返回条）是否仍在顶栏下方的可视区域内。
 * 滚出该阈值后自动切到顶栏下方悬浮磁吸胶囊，避免长列表拖回页头。
 */
internal fun isInlineCoverVisibleInViewport(
    coverBounds: Rect?,
    viewportTopY: Float,
): Boolean {
    val rect = coverBounds ?: return false
    if (rect.width <= 0f || rect.height <= 0f) return false
    val minVisibleHeight = min(36f, rect.height * 0.35f)
    return rect.bottom > viewportTopY + minVisibleHeight
}

/**
 * 统一解析拖拽手指根坐标是否命中顶栏动作槽或原位大封面：
 * - 顶栏槽位严格限制在顶栏区域内（`pointerRoot.y <= viewportTopY + topBarSlopPx`），绝不抢占顶栏下方列表的向上自动滚动；
 * - 原位大封面可见时仍支持直接把卡片拖到原位大封面上替换。
 */
internal fun resolveTopBarDropTarget(
    pointerRoot: Offset,
    viewportTopY: Float,
    topBarCoverBounds: Rect?,
    topBarExitBounds: Rect?,
    topBarCancelBounds: Rect?,
    isDragging: Boolean,
    coverTargetKind: MangaDetailDropTarget,
    exitEnabled: Boolean,
    topBarSlopPx: Float,
    topBarCreateBounds: Rect? = null,
    createEnabled: Boolean = false,
): MangaDetailDropTarget {
    if (!isDragging) return MangaDetailDropTarget.NONE
    // 严格隔离顶栏与下方滚动区：只有手指确实推入顶栏范围才判定命中顶栏按钮，防止向上滚列表被吸住。
    if (viewportTopY > 0f && pointerRoot.y > viewportTopY + topBarSlopPx) {
        return MangaDetailDropTarget.NONE
    }
    fun hitsTopBarSlot(bounds: Rect?): Boolean {
        val rect = bounds ?: return false
        val maxY = if (viewportTopY > 0f) viewportTopY + topBarSlopPx else rect.bottom + topBarSlopPx
        return pointerRoot.x in (rect.left - topBarSlopPx)..(rect.right + topBarSlopPx) &&
            pointerRoot.y in 0f..maxY
    }
    if (hitsTopBarSlot(topBarCancelBounds)) {
        return MangaDetailDropTarget.CANCEL_DRAG
    }
    if (exitEnabled && hitsTopBarSlot(topBarExitBounds)) {
        return MangaDetailDropTarget.EXIT_FOLDER
    }
    if (createEnabled && hitsTopBarSlot(topBarCreateBounds)) {
        return MangaDetailDropTarget.CREATE_FOLDER
    }
    val isCoverTarget = coverTargetKind == MangaDetailDropTarget.WORK_COVER ||
        coverTargetKind == MangaDetailDropTarget.FOLDER_COVER
    if (isCoverTarget && hitsTopBarSlot(topBarCoverBounds)) {
        return coverTargetKind
    }
    return MangaDetailDropTarget.NONE
}

/**
 * 统一解析拖拽手指根坐标是否命中封面落点（优先顶栏区域内槽位，其次原位可见大封面）。
 */
internal fun resolveCoverDropTarget(
    pointerRoot: Offset,
    inlineCoverBounds: Rect?,
    floatingCoverBounds: Rect?,
    viewportTopY: Float,
    isDraggingSingleItem: Boolean,
    targetKind: MangaDetailDropTarget,
    slopPx: Float,
): MangaDetailDropTarget {
    if (!isDraggingSingleItem ||
        (targetKind != MangaDetailDropTarget.WORK_COVER && targetKind != MangaDetailDropTarget.FOLDER_COVER)
    ) {
        return MangaDetailDropTarget.NONE
    }
    val inlineVisible = isInlineCoverVisibleInViewport(inlineCoverBounds, viewportTopY)
    val activeBounds = if (inlineVisible) inlineCoverBounds else floatingCoverBounds
    val rect = activeBounds ?: return MangaDetailDropTarget.NONE
    return if (rect.inflate(slopPx).contains(pointerRoot)) {
        targetKind
    } else {
        MangaDetailDropTarget.NONE
    }
}

/**
 * 统一解析拖拽手指根坐标是否命中「移出合集回作者顶层」落点（原位返回条或离屏悬浮槽）。
 */
internal fun resolveExitFolderDropTarget(
    pointerRoot: Offset,
    inlineExitBounds: Rect?,
    floatingExitBounds: Rect?,
    viewportTopY: Float,
    isDraggingForExit: Boolean,
    exitEnabled: Boolean,
    slopPx: Float,
): MangaDetailDropTarget {
    if (!isDraggingForExit || !exitEnabled) return MangaDetailDropTarget.NONE
    val inlineVisible = isInlineCoverVisibleInViewport(inlineExitBounds, viewportTopY)
    val activeBounds = if (inlineVisible) inlineExitBounds else floatingExitBounds
    val rect = activeBounds ?: return MangaDetailDropTarget.NONE
    return if (rect.inflate(slopPx).contains(pointerRoot)) {
        MangaDetailDropTarget.EXIT_FOLDER
    } else {
        MangaDetailDropTarget.NONE
    }
}

/**
 * 详情页拖拽落点协调器：
 * - 拖拽期间将顶栏原位变形为固定动作栏（设为封面 / 移出合集 / 取消），从拖起第 1 帧到松手槽位完全固定、
 *   绝不晚到也不因滚回顶部而消失，且彻底让出顶栏下方区域给向上自动滚动；
 * - 列表顶部原位大封面与合集返回条在可见时依然同步接受直接拖放。
 */
@Stable
class MangaDetailDropCoordinator {
    var inlineCoverBounds by mutableStateOf<Rect?>(null)
        private set

    var floatingCoverBounds by mutableStateOf<Rect?>(null)
        private set

    var inlineExitBounds by mutableStateOf<Rect?>(null)
        private set

    var floatingExitBounds by mutableStateOf<Rect?>(null)
        private set

    var floatingCreateBounds by mutableStateOf<Rect?>(null)
        private set

    var floatingCancelBounds by mutableStateOf<Rect?>(null)
        private set

    var viewportTopY by mutableFloatStateOf(0f)
        private set

    var isDraggingSingleItem by mutableStateOf(false)
        private set

    var isDraggingForExit by mutableStateOf(false)
        private set

    var isDraggingForCreate by mutableStateOf(false)
        private set

    var isDraggingForCancel by mutableStateOf(false)
        private set

    var targetKind by mutableStateOf(MangaDetailDropTarget.WORK_COVER)
        private set

    var exitFolderEnabled by mutableStateOf(false)
        private set

    var createFolderEnabled by mutableStateOf(false)
        private set

    var activeTarget by mutableStateOf(MangaDetailDropTarget.NONE)
        private set

    var activeInTopBar by mutableStateOf(false)
        private set

    val isInlineCoverVisible: Boolean
        get() = isInlineCoverVisibleInViewport(inlineCoverBounds, viewportTopY)

    val isInlineExitVisible: Boolean
        get() = isInlineCoverVisibleInViewport(inlineExitBounds, viewportTopY)

    /** 拖拽启动即显示固定顶栏动作栏，不再等位移/滚出屏幕才跳出或消失。 */
    val showTopDragBar: Boolean
        get() = isDraggingSingleItem || isDraggingForCancel

    val showTopBarCoverSlot: Boolean
        get() = isDraggingSingleItem &&
            (targetKind == MangaDetailDropTarget.WORK_COVER || targetKind == MangaDetailDropTarget.FOLDER_COVER)

    val showTopBarExitSlot: Boolean
        get() = isDraggingForExit && exitFolderEnabled

    val showTopBarCreateSlot: Boolean
        get() = isDraggingForCreate && createFolderEnabled

    val isTopBarCoverHighlighted: Boolean
        get() = activeInTopBar && (
            activeTarget == MangaDetailDropTarget.WORK_COVER ||
                activeTarget == MangaDetailDropTarget.FOLDER_COVER
            )

    val isTopBarExitHighlighted: Boolean
        get() = activeInTopBar && activeTarget == MangaDetailDropTarget.EXIT_FOLDER

    val isTopBarCreateHighlighted: Boolean
        get() = activeInTopBar && activeTarget == MangaDetailDropTarget.CREATE_FOLDER

    val isTopBarCancelHighlighted: Boolean
        get() = activeInTopBar && activeTarget == MangaDetailDropTarget.CANCEL_DRAG

    val isInlineCoverHighlighted: Boolean
        get() = !activeInTopBar && (
            activeTarget == MangaDetailDropTarget.WORK_COVER ||
                activeTarget == MangaDetailDropTarget.FOLDER_COVER
            )

    val isInlineCoverDropAvailable: Boolean
        get() = isDraggingSingleItem &&
            (targetKind == MangaDetailDropTarget.WORK_COVER || targetKind == MangaDetailDropTarget.FOLDER_COVER) &&
            isInlineCoverVisible

    val isInlineExitDropAvailable: Boolean
        get() = isDraggingForExit && exitFolderEnabled && isInlineExitVisible

    val isInlineExitHighlighted: Boolean
        get() = !activeInTopBar && activeTarget == MangaDetailDropTarget.EXIT_FOLDER

    fun updateTargetKind(kind: MangaDetailDropTarget) {
        targetKind = kind
    }

    fun updateExitFolderEnabled(enabled: Boolean) {
        exitFolderEnabled = enabled
    }

    fun updateCreateFolderEnabled(enabled: Boolean) {
        createFolderEnabled = enabled
    }

    fun onViewportTopChanged(rootTopY: Float) {
        viewportTopY = rootTopY
    }

    fun onInlineCoverPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            inlineCoverBounds = null
            return
        }
        inlineCoverBounds = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearInlineCoverBounds() {
        inlineCoverBounds = null
    }

    fun onFloatingCoverPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            floatingCoverBounds = null
            return
        }
        floatingCoverBounds = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearFloatingCoverBounds() {
        floatingCoverBounds = null
    }

    fun onInlineExitPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            inlineExitBounds = null
            return
        }
        inlineExitBounds = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearInlineExitBounds() {
        inlineExitBounds = null
    }

    fun onFloatingExitPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            floatingExitBounds = null
            return
        }
        floatingExitBounds = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearFloatingExitBounds() {
        floatingExitBounds = null
    }

    fun onFloatingCreatePlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            floatingCreateBounds = null
            return
        }
        floatingCreateBounds = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearFloatingCreateBounds() {
        floatingCreateBounds = null
    }

    fun onFloatingCancelPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            floatingCancelBounds = null
            return
        }
        floatingCancelBounds = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
    }

    fun clearFloatingCancelBounds() {
        floatingCancelBounds = null
    }

    fun updateDraggingSingleItem(dragging: Boolean) {
        updateDragging(dragging = dragging, allowCoverDrop = dragging, allowExitDrop = dragging)
    }

    fun updateDragging(
        dragging: Boolean,
        allowCoverDrop: Boolean = dragging,
        allowExitDrop: Boolean = dragging,
        allowCreateDrop: Boolean = false,
    ) {
        isDraggingSingleItem = dragging && allowCoverDrop
        isDraggingForExit = dragging && allowExitDrop
        isDraggingForCreate = dragging && allowCreateDrop
        isDraggingForCancel = dragging
        if (!dragging) {
            activeTarget = MangaDetailDropTarget.NONE
            activeInTopBar = false
        }
    }

    fun hitTest(pointerRoot: Offset, slopPx: Float): MangaDetailDropTarget {
        val topBarSlop = min(slopPx, 6f)
        val topHit = resolveTopBarDropTarget(
            pointerRoot = pointerRoot,
            viewportTopY = viewportTopY,
            topBarCoverBounds = floatingCoverBounds,
            topBarExitBounds = floatingExitBounds,
            topBarCancelBounds = floatingCancelBounds,
            isDragging = showTopDragBar,
            coverTargetKind = if (isDraggingSingleItem) targetKind else MangaDetailDropTarget.NONE,
            exitEnabled = exitFolderEnabled && isDraggingForExit,
            topBarSlopPx = topBarSlop,
            topBarCreateBounds = floatingCreateBounds,
            createEnabled = createFolderEnabled && isDraggingForCreate,
        )
        if (topHit != MangaDetailDropTarget.NONE) {
            activeInTopBar = true
            return topHit
        }
        // 原位可见返回条与原位大封面仅在顶栏下方生效
        if (isInlineExitVisible && exitFolderEnabled && isDraggingForExit) {
            val rect = inlineExitBounds
            if (rect != null && rect.inflate(slopPx).contains(pointerRoot)) {
                activeInTopBar = false
                return MangaDetailDropTarget.EXIT_FOLDER
            }
        }
        if (isInlineCoverVisible && isDraggingSingleItem &&
            (targetKind == MangaDetailDropTarget.WORK_COVER || targetKind == MangaDetailDropTarget.FOLDER_COVER)
        ) {
            val rect = inlineCoverBounds
            if (rect != null && rect.inflate(slopPx).contains(pointerRoot)) {
                activeInTopBar = false
                return targetKind
            }
        }
        activeInTopBar = false
        return MangaDetailDropTarget.NONE
    }

    fun updateHover(pointerRoot: Offset, slopPx: Float): MangaDetailDropTarget {
        val next = hitTest(pointerRoot, slopPx)
        activeTarget = next
        return next
    }

    fun updateActiveTarget(target: MangaDetailDropTarget) {
        activeTarget = target
        if (target == MangaDetailDropTarget.NONE) {
            activeInTopBar = false
        }
    }

    fun resetDrag() {
        isDraggingSingleItem = false
        isDraggingForExit = false
        isDraggingForCreate = false
        isDraggingForCancel = false
        activeTarget = MangaDetailDropTarget.NONE
        activeInTopBar = false
    }
}

/**
 * 拖拽期间在顶栏自身区域原位变形出的固定动作栏：
 * - 位置与高度严格贴合原 `MangaToolbar`，绝不覆盖下方列表、绝不干扰向上自动滚动；
 * - 从拖起第 1 帧到松手按钮数量与顺序完全固定，绝不迟到、消失或左右跳位。
 */
@Composable
fun MangaDetailTopDragBar(
    visible: Boolean,
    showCoverSlot: Boolean,
    coverHighlighted: Boolean,
    coverModel: Any?,
    coverLabel: String,
    onCoverPlaced: (LayoutCoordinates) -> Unit,
    onCoverDisposed: () -> Unit,
    showExitSlot: Boolean = false,
    exitHighlighted: Boolean = false,
    exitLabel: String = "",
    onExitPlaced: ((LayoutCoordinates) -> Unit)? = null,
    onExitDisposed: (() -> Unit)? = null,
    showCreateSlot: Boolean = false,
    createHighlighted: Boolean = false,
    createLabel: String = "",
    onCreatePlaced: ((LayoutCoordinates) -> Unit)? = null,
    onCreateDisposed: (() -> Unit)? = null,
    cancelHighlighted: Boolean = false,
    cancelLabel: String = "",
    onCancelPlaced: ((LayoutCoordinates) -> Unit)? = null,
    onCancelDisposed: (() -> Unit)? = null,
    exitCatchCount: Int = 0,
    exitCatchKey: Long = 0L,
    exitCatchLabel: String = "",
    modifier: Modifier = Modifier,
) {
    val isCatchHolding = !visible && exitCatchCount > 0
    val effectiveVisible = visible || isCatchHolding
    val anyHighlighted = coverHighlighted ||
        exitHighlighted ||
        createHighlighted ||
        cancelHighlighted ||
        isCatchHolding
    val catchScale = remember { Animatable(1f) }
    val catchTranslateX = remember { Animatable(0f) }
    LaunchedEffect(exitCatchKey) {
        if (exitCatchKey == 0L || exitCatchCount <= 0) return@LaunchedEffect
        catchScale.snapTo(1.08f)
        catchTranslateX.snapTo(0f)
        // 第 1 拍（0..105ms）：接住刚松手的卡片；第 2 拍（105..450ms）：向左轻推把卡片送回顶层并 Q 弹回正
        delay(105L)
        val scaleJob = launch {
            catchScale.animateTo(0.91f, tween(95, easing = FastOutSlowInEasing))
            catchScale.animateTo(1.07f, tween(125, easing = FastOutSlowInEasing))
            catchScale.animateTo(1f, tween(115, easing = FastOutSlowInEasing))
        }
        val nudgeJob = launch {
            catchTranslateX.animateTo(-12f, tween(110, easing = FastOutSlowInEasing))
            catchTranslateX.animateTo(2f, tween(125, easing = FastOutSlowInEasing))
            catchTranslateX.animateTo(0f, tween(105, easing = FastOutSlowInEasing))
        }
        scaleJob.join()
        nudgeJob.join()
    }
    AnimatedVisibility(
        visible = effectiveVisible,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(140)),
        modifier = modifier,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.98f),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(64.dp)
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (visible && showCoverSlot) {
                        val scale = animateFloatAsState(
                            targetValue = when {
                                coverHighlighted -> 1.08f
                                anyHighlighted -> 0.95f
                                else -> 1f
                            },
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarCoverDropScale",
                        )
                        val alpha = animateFloatAsState(
                            targetValue = if (anyHighlighted && !coverHighlighted) 0.45f else 1f,
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarCoverDropAlpha",
                        )
                        DisposableEffect(Unit) {
                            onDispose { onCoverDisposed() }
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (coverHighlighted) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (coverHighlighted) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            shadowElevation = if (coverHighlighted) 6.dp else 0.dp,
                            border = BorderStroke(
                                width = if (coverHighlighted) 2.dp else 1.dp,
                                color = if (coverHighlighted) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                                },
                            ),
                            modifier = Modifier
                                .graphicsLayer {
                                    scaleX = scale.value
                                    scaleY = scale.value
                                    this.alpha = alpha.value
                                }
                                .onGloballyPositioned(onCoverPlaced),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 6.dp, top = 5.dp, end = 14.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(20.dp)
                                        .aspectRatio(2f / 3f)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                ) {
                                    AsyncImage(
                                        model = coverModel,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHigh),
                                        error = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHigh),
                                        modifier = Modifier.matchParentSize(),
                                    )
                                }
                                Text(
                                    text = coverLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (coverHighlighted) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (visible && showCreateSlot && createLabel.isNotBlank()) {
                        val createScale = animateFloatAsState(
                            targetValue = when {
                                createHighlighted -> 1.08f
                                anyHighlighted -> 0.95f
                                else -> 1f
                            },
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarCreateDropScale",
                        )
                        val createAlpha = animateFloatAsState(
                            targetValue = if (anyHighlighted && !createHighlighted) 0.45f else 1f,
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarCreateDropAlpha",
                        )
                        if (onCreateDisposed != null) {
                            DisposableEffect(Unit) {
                                onDispose { onCreateDisposed() }
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (createHighlighted) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (createHighlighted) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            shadowElevation = if (createHighlighted) 6.dp else 0.dp,
                            border = BorderStroke(
                                width = if (createHighlighted) 2.dp else 1.dp,
                                color = if (createHighlighted) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                                },
                            ),
                            modifier = Modifier
                                .graphicsLayer {
                                    scaleX = createScale.value
                                    scaleY = createScale.value
                                    alpha = createAlpha.value
                                }
                                .then(
                                    if (onCreatePlaced != null) {
                                        Modifier.onGloballyPositioned(onCreatePlaced)
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CreateNewFolder,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = createLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (createHighlighted) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if ((visible && showExitSlot) || isCatchHolding) {
                        val exitActive = exitHighlighted || isCatchHolding
                        val exitScale = animateFloatAsState(
                            targetValue = when {
                                exitActive -> 1.08f
                                anyHighlighted -> 0.95f
                                else -> 1f
                            },
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarExitDropScale",
                        )
                        val exitAlpha = animateFloatAsState(
                            targetValue = if (anyHighlighted && !exitActive) 0.45f else 1f,
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarExitDropAlpha",
                        )
                        if (onExitDisposed != null) {
                            DisposableEffect(Unit) {
                                onDispose { onExitDisposed() }
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (exitActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (exitActive) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            shadowElevation = if (exitActive) 6.dp else 0.dp,
                            border = BorderStroke(
                                width = if (exitActive) 2.dp else 1.dp,
                                color = if (exitActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                                },
                            ),
                            modifier = Modifier
                                .graphicsLayer {
                                    val s = if (isCatchHolding) catchScale.value else exitScale.value
                                    scaleX = s
                                    scaleY = s
                                    translationX = if (isCatchHolding) catchTranslateX.value.dp.toPx() else 0f
                                    alpha = exitAlpha.value
                                }
                                .then(
                                    if (onExitPlaced != null) {
                                        Modifier.onGloballyPositioned(onExitPlaced)
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (exitActive) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                Text(
                                    text = if (isCatchHolding && exitCatchLabel.isNotBlank()) {
                                        exitCatchLabel
                                    } else {
                                        exitLabel
                                    },
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (exitActive) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (visible && cancelLabel.isNotBlank()) {
                        val cancelScale = animateFloatAsState(
                            targetValue = when {
                                cancelHighlighted -> 1.08f
                                anyHighlighted -> 0.95f
                                else -> 1f
                            },
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarCancelDropScale",
                        )
                        val cancelAlpha = animateFloatAsState(
                            targetValue = if (anyHighlighted && !cancelHighlighted) 0.45f else 1f,
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            label = "topBarCancelDropAlpha",
                        )
                        if (onCancelDisposed != null) {
                            DisposableEffect(Unit) {
                                onDispose { onCancelDisposed() }
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (cancelHighlighted) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = if (cancelHighlighted) {
                                MaterialTheme.colorScheme.onError
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            shadowElevation = if (cancelHighlighted) 6.dp else 0.dp,
                            border = BorderStroke(
                                width = if (cancelHighlighted) 2.dp else 1.dp,
                                color = if (cancelHighlighted) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                                },
                            ),
                            modifier = Modifier
                                .graphicsLayer {
                                    scaleX = cancelScale.value
                                    scaleY = cancelScale.value
                                    alpha = cancelAlpha.value
                                }
                                .then(
                                    if (onCancelPlaced != null) {
                                        Modifier.onGloballyPositioned(onCancelPlaced)
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (cancelHighlighted) {
                                        MaterialTheme.colorScheme.onError
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                Text(
                                    text = cancelLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (cancelHighlighted) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(
                    color = if (cancelHighlighted) {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}
