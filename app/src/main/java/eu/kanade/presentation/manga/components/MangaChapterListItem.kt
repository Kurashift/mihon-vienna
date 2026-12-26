package eu.kanade.presentation.manga.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FileDownloadOff
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import eu.kanade.presentation.mylists.PersonalListDotIndicators
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.manga.PersonalList
import me.saket.swipe.SwipeableActionsBox
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground

@Composable
fun MangaChapterListItem(
    title: String,
    subtitle: String? = null,
    readProgress: String?,
    scanlator: String?,
    read: Boolean,
    bookmark: Boolean,
    selected: Boolean,
    downloadIndicatorEnabled: Boolean,
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    goodDoujinMarked: Boolean = false,
    personalLists: List<PersonalList> = emptyList(),
    isFolder: Boolean = false,
    cover: Any? = null,
    dragStackCount: Int = 1,
    onLongClick: (() -> Unit)?,
    onClick: () -> Unit,
    onDownloadClick: ((ChapterDownloadAction) -> Unit)?,
    onChapterSwipe: (LibraryPreferences.ChapterSwipeAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val start = getSwipeAction(
        action = chapterSwipeStartAction,
        read = read,
        bookmark = bookmark,
        downloadState = downloadStateProvider(),
        goodDoujinMarked = goodDoujinMarked,
        background = MaterialTheme.colorScheme.primaryContainer,
        onSwipe = { onChapterSwipe(chapterSwipeStartAction) },
    )
    val end = getSwipeAction(
        action = chapterSwipeEndAction,
        read = read,
        bookmark = bookmark,
        downloadState = downloadStateProvider(),
        goodDoujinMarked = goodDoujinMarked,
        background = MaterialTheme.colorScheme.primaryContainer,
        onSwipe = { onChapterSwipe(chapterSwipeEndAction) },
    )

    SwipeableActionsBox(
        modifier = Modifier.clipToBounds(),
        startActions = listOfNotNull(start),
        endActions = listOfNotNull(end),
        swipeThreshold = swipeActionThreshold,
        backgroundUntilSwipeThreshold = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Row(
            modifier = modifier
                .selectedBackground(selected)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                )
                .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
            // 整行顶部对齐：在线行的标题因此钉在固定高度上，下面再出现标记或汉化组名，
            // 也只会往下多排一行，不会把标题和进度顶起来。
            verticalAlignment = Alignment.Top,
        ) {
            if (cover != null) {
                Box(
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .width(96.dp)
                        .aspectRatio(2f / 3f)
                        .clip(MaterialTheme.shapes.extraSmall),
                ) {
                    AsyncImage(
                        model = cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                        error = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                        modifier = Modifier
                            .matchParentSize()
                            .alpha(if (read) 0.55f else 1f),
                    )
                    if (dragStackCount > 1) {
                        val badgeShape = RoundedCornerShape(10.dp)
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .clip(badgeShape)
                                .border(1.5.dp, MaterialTheme.colorScheme.surface, badgeShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = dragStackCount.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .let {
                        if (cover != null) {
                            it.heightIn(min = 144.dp)
                        } else {
                            // 让标题行与 40dp 的下载按钮居中对齐，位置固定；标题行本身只占 20dp，
                            // 多出来的这段就是标记和汉化组名要占的地方。
                            it.padding(top = NoCoverTitleTopInset)
                        }
                    },
                // 本地封面把整列拉高到封面同高，上下撑开；在线无封面时恢复紧凑排列。
                verticalArrangement = if (cover != null) Arrangement.SpaceBetween else Arrangement.spacedBy(6.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val metadataStyle = MaterialTheme.typography.bodySmall
                        .merge(
                            color = LocalContentColor.current
                                .copy(alpha = if (read) DISABLED_ALPHA else SECONDARY_ALPHA),
                        )
                    // 标题区不再挂自己的长按：这一列在列表布局里就是整行的宽度，
                    // 让它复制标题等于把「长按进入多选」从整行上抹掉。长按统一交给外层整行。
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isFolder) {
                                Icon(
                                    imageVector = Icons.Outlined.Folder,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (read) {
                                        LocalContentColor.current.copy(alpha = DISABLED_ALPHA)
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                            }
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = LocalContentColor.current.copy(alpha = if (read) DISABLED_ALPHA else 1f),
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .alignByBaseline(),
                            )
                            // 进度与标题按基线对齐，同处一行；在线行的标记不在这行，不跟标题抢宽度。
                            if (cover == null && readProgress != null) {
                                Text(
                                    text = readProgress,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (read) {
                                        metadataStyle.color
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    maxLines = 1,
                                    modifier = Modifier.alignByBaseline(),
                                )
                            }
                        }
                        ProvideTextStyle(value = metadataStyle) {
                            if (subtitle != null) {
                                Text(
                                    text = subtitle,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (cover != null) {
                        ProvideTextStyle(value = metadataStyle) {
                            if (scanlator != null) {
                                Text(
                                    text = scanlator,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else if (scanlator != null || goodDoujinMarked || bookmark || personalLists.isNotEmpty()) {
                        // 在线行的第二行：汉化组名在左，标记靠右，正好落在进度值下方。两样都没有时
                        // 整行不排，普通在线篇目就是干净的一行标题加进度。
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = scanlator.orEmpty(),
                                style = metadataStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            ChapterMarks(
                                goodDoujinMarked = goodDoujinMarked,
                                bookmark = bookmark,
                                personalLists = personalLists,
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .let { if (cover != null) it.heightIn(min = 144.dp) else it }
                    .padding(start = 10.dp, end = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                if (cover != null) {
                    // With a cover the rail has room to spare, so each marker gets a reserved
                    // slot and the group is centred as a whole. Slots stay put whether or not
                    // their marker is set, so the read marker keeps the exact same spot on every
                    // row and can be scanned down the list, and adding a flag or a heart never
                    // pushes anything around.
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                // The download indicator is 40dp tall, so both side groups are
                                // reserved at that height to keep the read marker centred.
                                modifier = Modifier.heightIn(min = 40.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // 已读的槽位固定不动，这里只把好本子的红心与旗子对调：红心比旗子
                                // 更醒目，按上层顺序占靠上的位置，旗子挪到已读下方那一排。
                                if (goodDoujinMarked) {
                                    StatusIcon(
                                        imageVector = Icons.Filled.Favorite,
                                        contentDescription = stringResource(
                                            MR.strings.action_add_to_good_doujin,
                                        ),
                                        tint = GOOD_DOUJIN_HEART_COLOR,
                                    )
                                }
                                if (bookmark) {
                                    StatusIcon(
                                        imageVector = Icons.Filled.Bookmark,
                                        contentDescription = stringResource(
                                            MR.strings.action_filter_bookmarked,
                                        ),
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier.size(18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (read) {
                                    StatusIcon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = stringResource(
                                            MR.strings.action_mark_as_read,
                                        ),
                                        size = 18.dp,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.heightIn(min = 40.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (personalLists.isNotEmpty()) {
                                    PersonalListDotIndicators(
                                        lists = personalLists,
                                        iconSizeDp = 15,
                                    )
                                }
                                if (downloadIndicatorEnabled) {
                                    ChapterDownloadIndicator(
                                        enabled = true,
                                        downloadStateProvider = downloadStateProvider,
                                        downloadProgressProvider = downloadProgressProvider,
                                        onClick = { onDownloadClick?.invoke(it) },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Multi-select only disables the tap; the 40dp slot stays so rows never shrink.
                    ChapterDownloadIndicator(
                        enabled = downloadIndicatorEnabled,
                        downloadStateProvider = downloadStateProvider,
                        downloadProgressProvider = downloadProgressProvider,
                        onClick = { onDownloadClick?.invoke(it) },
                    )
                }

                if (cover != null && readProgress != null) {
                    Text(
                        text = readProgress,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        color = LocalContentColor.current.copy(alpha = SECONDARY_ALPHA),
                    )
                }
            }
        }
    }
}

/**
 * 在线篇目的标记，排在标题下面那一行的右端，也就是进度值的正下方。标题钉在固定高度上，
 * 所以打标、取消都只影响这一行自身。带封面的行不走这里，它的标记仍在右侧轨道上。
 */
@Composable
private fun ChapterMarks(
    goodDoujinMarked: Boolean,
    bookmark: Boolean,
    personalLists: List<PersonalList>,
) {
    if (!goodDoujinMarked && !bookmark && personalLists.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (goodDoujinMarked) {
            StatusIcon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = stringResource(MR.strings.action_add_to_good_doujin),
                size = 14.dp,
                tint = GOOD_DOUJIN_HEART_COLOR,
            )
        }
        if (bookmark) {
            StatusIcon(
                imageVector = Icons.Filled.Bookmark,
                contentDescription = stringResource(MR.strings.action_filter_bookmarked),
                size = 14.dp,
            )
        }
        if (personalLists.isNotEmpty()) {
            PersonalListDotIndicators(
                lists = personalLists,
                iconSizeDp = 14,
            )
        }
    }
}

@Composable
private fun StatusIcon(
    imageVector: ImageVector,
    contentDescription: String,
    size: Dp = 16.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = Modifier.size(size),
        tint = tint,
    )
}

// 列表与网格共用的快滑动作装配：网格卡片按同样的偏好生成 √/❤️ 背景，见 MangaChapterGridItem。
internal fun getSwipeAction(
    action: LibraryPreferences.ChapterSwipeAction,
    read: Boolean,
    bookmark: Boolean,
    downloadState: Download.State,
    goodDoujinMarked: Boolean,
    background: Color,
    onSwipe: () -> Unit,
): me.saket.swipe.SwipeAction? {
    return when (action) {
        LibraryPreferences.ChapterSwipeAction.ToggleRead -> swipeAction(
            icon = if (!read) Icons.Outlined.Done else Icons.Outlined.RemoveDone,
            background = background,
            isUndo = read,
            onSwipe = onSwipe,
        )
        LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> swipeAction(
            icon = if (bookmark) Icons.Outlined.BookmarkRemove else Icons.Outlined.BookmarkAdd,
            background = background,
            isUndo = bookmark,
            onSwipe = onSwipe,
        )
        LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin -> swipeAction(
            icon = if (goodDoujinMarked) Icons.Outlined.FavoriteBorder else Icons.Filled.Favorite,
            background = background,
            isUndo = goodDoujinMarked,
            // 默认取底色的前景色，在 primaryContainer 上算出来是近黑的实心心形；神作要红心。
            tint = GOOD_DOUJIN_HEART_COLOR,
            onSwipe = onSwipe,
        )
        LibraryPreferences.ChapterSwipeAction.Download -> swipeAction(
            icon = when (downloadState) {
                Download.State.NOT_DOWNLOADED, Download.State.ERROR -> Icons.Outlined.Download
                Download.State.QUEUE, Download.State.DOWNLOADING -> Icons.Outlined.FileDownloadOff
                Download.State.DOWNLOADED -> Icons.Outlined.Delete
            },
            background = background,
            onSwipe = onSwipe,
        )
        LibraryPreferences.ChapterSwipeAction.Disabled -> null
    }
}

internal fun swipeAction(
    onSwipe: () -> Unit,
    icon: ImageVector,
    background: Color,
    isUndo: Boolean = false,
    // 可空而不是给默认值：[contentColorFor] 只能在 Composable 上下文里调用，这个值要到
    // 下面的 icon lambda 里才算得出来。不传就沿用底色配套的前景色。
    tint: Color? = null,
): me.saket.swipe.SwipeAction {
    return me.saket.swipe.SwipeAction(
        icon = {
            Icon(
                modifier = Modifier.padding(16.dp),
                imageVector = icon,
                tint = tint ?: contentColorFor(background),
                contentDescription = null,
            )
        },
        background = background,
        onSwipe = onSwipe,
        isUndo = isUndo,
    )
}

internal val swipeActionThreshold = 56.dp

/**
 * 在线行标题的顶部留白：下载按钮 40dp、标题行 20dp，两者居中对齐时上方正好差 10dp。
 * 标题因此固定在行顶往下 10dp 处，下面的标记与汉化组名只让这一行往下长。
 */
private val NoCoverTitleTopInset = 10.dp
