package eu.kanade.presentation.util

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * 退回列表页时的归位锚点事件（与电脑端 Mienna-pc 的 ReturnAnchorSignal 保持双端语义一致）。
 */
data class ReturnAnchorEvent(
    val mangaId: Long,
    val chapterId: Long? = null,
    val token: Long = System.nanoTime(),
    val emittedAtMs: Long = SystemClock.elapsedRealtime(),
)

/**
 * 全局轻量的退回锚点事件通道：
 * - 由 MainActivity（从 MangaScreen 出栈回列表，或从 ReaderActivity 直出 RETURN_FROM_READER）统一发射；
 * - 由当前可见的列表页（本地库、书架、个人清单、历史）消费一次后即失效，避免后台 Tab 误触发。
 */
object ReturnAnchorTracker {
    private const val EVENT_TTL_MILLIS = 2200L

    private val _latestEvent = MutableStateFlow<ReturnAnchorEvent?>(null)
    val latestEvent: StateFlow<ReturnAnchorEvent?> = _latestEvent.asStateFlow()

    @Volatile
    private var lastConsumedToken: Long = 0L

    fun emit(mangaId: Long, chapterId: Long? = null) {
        if (mangaId <= 0L && (chapterId == null || chapterId <= 0L)) return
        _latestEvent.value = ReturnAnchorEvent(
            mangaId = mangaId,
            chapterId = chapterId?.takeIf { it > 0L },
        )
    }

    fun isFreshUnconsumed(event: ReturnAnchorEvent): Boolean {
        if (event.token == lastConsumedToken) return false
        return SystemClock.elapsedRealtime() - event.emittedAtMs <= EVENT_TTL_MILLIS
    }

    fun consume(token: Long) {
        lastConsumedToken = token
    }
}

private const val RETURN_PULSE_DURATION_MILLIS = 1050
private val ReturnPulseEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * 柔和归位脉冲（与电脑端 `.animate-return-pulse` 同源）：
 * - 未命中卡片直接返回原 Modifier，零 Animatable / 协程开销；
 * - 命中卡片在 ~1 秒内播放一次主题强调色柔光描边 + 轻涟漪扩散，随后干净淡出不留痕。
 */
@Composable
fun Modifier.returnAnchorPulse(
    active: Boolean,
    token: Long,
    cornerRadius: Dp = 8.dp,
): Modifier {
    if (!active) return this
    val primaryColor = MaterialTheme.colorScheme.primary
    val progress = remember(token) { Animatable(0f) }
    LaunchedEffect(token) {
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = RETURN_PULSE_DURATION_MILLIS,
                easing = ReturnPulseEasing,
            ),
        )
    }

    return this.drawWithContent {
        drawContent()
        val p = progress.value
        if (p >= 1f) return@drawWithContent

        val radiusPx = cornerRadius.toPx()
        // 柔和浅晕：0.16 -> 0
        val fillAlpha = (1f - p).coerceIn(0f, 1f) * (1f - p) * 0.16f
        if (fillAlpha > 0.004f) {
            drawRoundRect(
                color = primaryColor.copy(alpha = fillAlpha),
                cornerRadius = CornerRadius(radiusPx, radiusPx),
            )
        }

        // 主描边：2.5dp 柔和淡出
        val borderAlpha = ((1f - p) * 0.92f).coerceIn(0f, 1f)
        val strokePx = 2.5.dp.toPx()
        if (borderAlpha > 0.004f) {
            val halfStroke = strokePx / 2f
            drawRoundRect(
                color = primaryColor.copy(alpha = borderAlpha),
                topLeft = Offset(halfStroke, halfStroke),
                size = Size(
                    (size.width - strokePx).coerceAtLeast(0f),
                    (size.height - strokePx).coerceAtLeast(0f),
                ),
                cornerRadius = CornerRadius(radiusPx, radiusPx),
                style = Stroke(width = strokePx),
            )
        }

        // 轻涟漪外扩光圈（向外扩展最多 8dp，快速淡散）
        val rippleProgress = (p / 0.72f).coerceIn(0f, 1f)
        val rippleAlpha = (1f - rippleProgress) * (1f - rippleProgress) * 0.55f
        if (rippleAlpha > 0.004f) {
            val expandPx = 8.dp.toPx() * rippleProgress
            val rippleStroke = 1.75.dp.toPx()
            drawRoundRect(
                color = primaryColor.copy(alpha = rippleAlpha),
                topLeft = Offset(-expandPx, -expandPx),
                size = Size(size.width + expandPx * 2f, size.height + expandPx * 2f),
                cornerRadius = CornerRadius(radiusPx + expandPx * 0.5f, radiusPx + expandPx * 0.5f),
                style = Stroke(width = rippleStroke),
            )
        }
    }
}

fun LazyGridState.isItemComfortablyVisible(targetIndex: Int): Boolean {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return false
    val top = item.offset.y
    val bottom = top + item.size.height
    val tolerance = (item.size.height * 0.12f).toInt().coerceIn(8, 32)
    return top >= layoutInfo.viewportStartOffset - tolerance &&
        bottom <= layoutInfo.viewportEndOffset + tolerance
}

fun LazyListState.isItemComfortablyVisible(targetIndex: Int): Boolean {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return false
    val top = item.offset
    val bottom = top + item.size
    val tolerance = (item.size * 0.12f).toInt().coerceIn(8, 32)
    return top >= layoutInfo.viewportStartOffset - tolerance &&
        bottom <= layoutInfo.viewportEndOffset + tolerance
}

/**
 * 视口内稳住不动，视口外平滑带入视口（返回 true 表示执行了滚动，false 表示原本就在视口内）。
 */
suspend fun LazyGridState.ensureReturnItemVisible(targetIndex: Int): Boolean {
    val total = layoutInfo.totalItemsCount
    if (total == 0) return false
    val clamped = targetIndex.coerceIn(0, total - 1)
    if (isItemComfortablyVisible(clamped)) return false

    val current = firstVisibleItemIndex.coerceAtLeast(0)
    val distance = clamped - current
    val jumpThreshold = layoutInfo.visibleItemsInfo.size.coerceIn(18, 36)
    if (abs(distance) > jumpThreshold) {
        val preJump = (clamped - (if (distance > 0) 12 else -12)).coerceIn(0, total - 1)
        scrollToItem(preJump)
        withFrameNanos { }
    }
    animateScrollToItem(clamped)
    withFrameNanos { }
    centerGridItemSlightlyAboveMiddle(clamped)
    return true
}

/**
 * 视口内稳住不动，视口外平滑带入视口（返回 true 表示执行了滚动，false 表示原本就在视口内）。
 */
suspend fun LazyListState.ensureReturnItemVisible(targetIndex: Int): Boolean {
    val total = layoutInfo.totalItemsCount
    if (total == 0) return false
    val clamped = targetIndex.coerceIn(0, total - 1)
    if (isItemComfortablyVisible(clamped)) return false

    val current = firstVisibleItemIndex.coerceAtLeast(0)
    val distance = clamped - current
    val jumpThreshold = layoutInfo.visibleItemsInfo.size.coerceIn(14, 28)
    if (abs(distance) > jumpThreshold) {
        val preJump = (clamped - (if (distance > 0) 8 else -8)).coerceIn(0, total - 1)
        scrollToItem(preJump)
        withFrameNanos { }
    }
    animateScrollToItem(clamped)
    withFrameNanos { }
    centerListItemSlightlyAboveMiddle(clamped)
    return true
}

private suspend fun LazyGridState.centerGridItemSlightlyAboveMiddle(targetIndex: Int) {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return
    val viewportHeight = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)
    val desiredTop = layoutInfo.viewportStartOffset + ((viewportHeight - item.size.height) * 0.38f).toInt()
    val delta = item.offset.y - desiredTop
    if (abs(delta) > 12) {
        animateScrollBy(delta.toFloat())
    }
}

private suspend fun LazyListState.centerListItemSlightlyAboveMiddle(targetIndex: Int) {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return
    val viewportHeight = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)
    val desiredTop = layoutInfo.viewportStartOffset + ((viewportHeight - item.size) * 0.38f).toInt()
    val delta = item.offset - desiredTop
    if (abs(delta) > 12) {
        animateScrollBy(delta.toFloat())
    }
}
