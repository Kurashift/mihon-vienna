package eu.kanade.presentation.reader.appbars

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.TitleOpenHint
import eu.kanade.presentation.util.marqueeTitle
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReaderTopBar(
    mangaTitle: String?,
    chapterTitle: String?,
    chapterProgressText: String? = null,
    navigateUp: () -> Unit,
    goodDoujinMarked: Boolean,
    inPersonalLists: Boolean = false,
    onToggleGoodDoujin: (() -> Unit)?,
    onOpenPersonalLists: (() -> Unit)? = null,
    onOpenManga: (() -> Unit)?,
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 2.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        IconButton(
            onClick = navigateUp,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(MR.strings.action_bar_up_description),
                modifier = Modifier.size(20.dp),
            )
        }

        // The whole title block is one tap target: whatever is being read belongs to this manga,
        // so both lines lead back to the details screen. Tapping the button-sized second line
        // alone left the target far smaller than the text it represents.
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(4.dp))
                .clickable(
                    enabled = onOpenManga != null,
                    onClickLabel = stringResource(MR.strings.action_open_manga_details),
                    onClick = { onOpenManga?.invoke() },
                )
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                // Chapter name takes the lead; the manga name stays as a small second line.
                chapterTitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.marqueeTitle(),
                    )
                }
                if (mangaTitle != null || chapterProgressText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        mangaTitle?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        chapterProgressText?.let { progress ->
                            if (mangaTitle != null) {
                                Text(
                                    text = "·",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LocalContentColor.current.copy(alpha = 0.65f),
                                )
                            }
                            Text(
                                text = progress,
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalContentColor.current.copy(alpha = 0.75f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
            // 提示这块标题可点：贴在可跳转区域的右端，不再往右侵占收藏等按钮的位置。
            if (onOpenManga != null) {
                TitleOpenHint()
            }
        }

        // 本地阅读右上角单颗爱心按钮：短按保持 0 延迟一键切换好本子（实心高亮爱心不变），
        // 长按打开底部个人清单面板；若当前篇目或整部作品在任意自定义清单中，右下角点亮小圆点。
        onToggleGoodDoujin?.let { toggleGoodDoujin ->
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .combinedClickable(
                        interactionSource = null,
                        indication = ripple(bounded = false, radius = 20.dp),
                        role = Role.Button,
                        onClickLabel = stringResource(
                            if (goodDoujinMarked) {
                                MR.strings.action_remove_from_good_doujin
                            } else {
                                MR.strings.action_add_to_good_doujin
                            },
                        ),
                        onLongClickLabel = onOpenPersonalLists?.let {
                            stringResource(MR.strings.personal_list_add_to)
                        },
                        onClick = toggleGoodDoujin,
                        onLongClick = onOpenPersonalLists?.let { openLists ->
                            {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                openLists()
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (goodDoujinMarked) {
                            Icons.Filled.Favorite
                        } else {
                            Icons.Outlined.FavoriteBorder
                        },
                        contentDescription = stringResource(
                            if (goodDoujinMarked) {
                                MR.strings.action_remove_from_good_doujin
                            } else {
                                MR.strings.action_add_to_good_doujin
                            },
                        ),
                        tint = LocalContentColor.current,
                        modifier = Modifier.size(22.dp),
                    )
                    if (inPersonalLists) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .border(1.2.dp, MaterialTheme.colorScheme.surface, CircleShape),
                        )
                    }
                }
            }
        }

        AppBarActions(
            actions = buildList {
                // 非本地来源没有好本子爱心按钮，将「加入清单」收进溢出菜单保持顶栏简洁。
                if (onToggleGoodDoujin == null && onOpenPersonalLists != null) {
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.personal_list_add_to),
                            onClick = onOpenPersonalLists,
                        ),
                    )
                }
                onOpenInWebView?.let {
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_open_in_web_view),
                            onClick = it,
                        ),
                    )
                }
                onOpenInBrowser?.let {
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_open_in_browser),
                            onClick = it,
                        ),
                    )
                }
                onShare?.let {
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_share),
                            onClick = it,
                        ),
                    )
                }
            },
        )
    }
}
