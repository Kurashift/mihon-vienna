package eu.kanade.presentation.manga.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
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
import kotlin.math.min

/** 详情页拖拽期间的非排序落点类型（M1 仅封面，后续里程碑可平滑扩展合集返回槽）。 */
enum class MangaDetailDropTarget {
    NONE,
    WORK_COVER,
    FOLDER_COVER,
}

/**
 * 判定详情页原位大封面是否仍在可视区域内（顶栏下方露出至少 35% 高度或 36px）。
 * 滚出该阈值后自动切到顶栏下方悬浮迷你封面磁吸槽，避免长列表拖回页头。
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
 * 统一解析拖拽手指根坐标是否命中封面落点（原位大封面或离屏悬浮迷你槽）。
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
    if (!isDraggingSingleItem || targetKind == MangaDetailDropTarget.NONE) {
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
 * 详情页拖拽落点协调器：让三列网格与列表模式共享同一套原位封面坐标、
 * 离屏顶部悬浮迷你磁吸槽与高亮反馈。
 */
@Stable
class MangaDetailDropCoordinator {
    var inlineCoverBounds by mutableStateOf<Rect?>(null)
        private set

    var floatingCoverBounds by mutableStateOf<Rect?>(null)
        private set

    var viewportTopY by mutableFloatStateOf(0f)
        private set

    var isDraggingSingleItem by mutableStateOf(false)
        private set

    var targetKind by mutableStateOf(MangaDetailDropTarget.WORK_COVER)
        private set

    var activeTarget by mutableStateOf(MangaDetailDropTarget.NONE)
        private set

    val isInlineCoverVisible: Boolean
        get() = isInlineCoverVisibleInViewport(inlineCoverBounds, viewportTopY)

    val showFloatingCoverDock: Boolean
        get() = isDraggingSingleItem && targetKind != MangaDetailDropTarget.NONE && !isInlineCoverVisible

    val isInlineCoverHighlighted: Boolean
        get() = activeTarget != MangaDetailDropTarget.NONE && !showFloatingCoverDock

    val isFloatingCoverHighlighted: Boolean
        get() = activeTarget != MangaDetailDropTarget.NONE && showFloatingCoverDock

    val isInlineCoverDropAvailable: Boolean
        get() = isDraggingSingleItem && targetKind != MangaDetailDropTarget.NONE && isInlineCoverVisible

    fun updateTargetKind(kind: MangaDetailDropTarget) {
        targetKind = kind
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

    fun updateDraggingSingleItem(dragging: Boolean) {
        isDraggingSingleItem = dragging
        if (!dragging) {
            activeTarget = MangaDetailDropTarget.NONE
        }
    }

    fun hitTest(pointerRoot: Offset, slopPx: Float): MangaDetailDropTarget {
        return resolveCoverDropTarget(
            pointerRoot = pointerRoot,
            inlineCoverBounds = inlineCoverBounds,
            floatingCoverBounds = floatingCoverBounds,
            viewportTopY = viewportTopY,
            isDraggingSingleItem = isDraggingSingleItem,
            targetKind = targetKind,
            slopPx = slopPx,
        )
    }

    fun updateHover(pointerRoot: Offset, slopPx: Float): MangaDetailDropTarget {
        val next = hitTest(pointerRoot, slopPx)
        activeTarget = next
        return next
    }

    fun updateActiveTarget(target: MangaDetailDropTarget) {
        activeTarget = target
    }

    fun resetDrag() {
        isDraggingSingleItem = false
        activeTarget = MangaDetailDropTarget.NONE
    }
}

/**
 * 顶部主封面滚出屏幕后，在顶栏下方按需浮出的迷你封面磁吸胶囊。
 * 平时完全不渲染、不占位；仅在单卡拖拽且原位封面离屏时平滑出现。
 */
@Composable
fun MangaDetailFloatingCoverDropDock(
    visible: Boolean,
    highlighted: Boolean,
    coverModel: Any?,
    idleLabel: String,
    activeLabel: String,
    onPlaced: (LayoutCoordinates) -> Unit,
    onDisposed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale = animateFloatAsState(
        targetValue = if (highlighted) 1.06f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "floatingCoverDockScale",
    )

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(140)) + slideInVertically(tween(160)) { -it / 2 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { -it / 2 },
        modifier = modifier,
    ) {
        DisposableEffect(Unit) {
            onDispose { onDisposed() }
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = if (highlighted) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.96f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)
            },
            contentColor = if (highlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            border = BorderStroke(
                width = if (highlighted) 2.dp else 1.dp,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            shadowElevation = if (highlighted) 10.dp else 6.dp,
            tonalElevation = 6.dp,
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
                .onGloballyPositioned(onPlaced),
        ) {
            Row(
                modifier = Modifier.padding(start = 8.dp, top = 6.dp, end = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(28.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    AsyncImage(
                        model = coverModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                        error = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (highlighted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = if (highlighted) activeLabel else idleLabel,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
