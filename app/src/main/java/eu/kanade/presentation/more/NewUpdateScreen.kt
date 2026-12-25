package eu.kanade.presentation.more

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.model.markdownDimens
import eu.kanade.presentation.manga.components.MarkdownRender
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.data.updater.AppUpdateProgress
import kotlinx.coroutines.delay
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** 启动自动弹出时短暂屏蔽外部点击，防止弹窗落到用户正在抬起的手指下被误关。 */
private const val OUTSIDE_DISMISS_ARM_DELAY_MILLIS = 400L

private val WebOnlySectionHeadingRegex = Regex(
    pattern = """^\s*#{1,3}\s*(下载哪个包|下载说明|本版未验证|升级与降级)\s*$""",
)

private val HorizontalRuleRegex = Regex("""^\s*([-*_])\1{2,}\s*$""")

/**
 * 裁剪 GitHub Release 正文中仅供网页端阅读的段落（如 ABI 下载表及旧版的「本版未验证」「升级与降级」），
 * 避免在手机应用内更新抽屉里占用大段篇幅。
 */
internal fun trimReleaseNotesForInApp(raw: String): String {
    if (raw.isBlank()) return ""
    val lines = raw.replace("\r\n", "\n").lines()
    val cutIndex = lines.indexOfFirst { WebOnlySectionHeadingRegex.matches(it) }
    val kept = if (cutIndex == -1) lines else lines.subList(0, cutIndex)
    var end = kept.size
    while (end > 0) {
        val line = kept[end - 1]
        if (line.isBlank() || HorizontalRuleRegex.matches(line)) {
            end--
        } else {
            break
        }
    }
    return kept.subList(0, end).joinToString("\n").trim()
}

/**
 * 统一的应用内更新底部抽屉，覆盖启动自动提示、手动检查更新与原位下载进度。
 *
 * 默认以约半屏高度打开，首屏直接展示摘要与核心变化，底部操作区始终固定在拇指位；
 * 用户向上滑动阅读全文时平滑展开至最高 85% 屏高。下载或校验期间原位切换底栏为进度条并屏蔽外部关闭。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateBottomSheet(
    versionName: String,
    changelogInfo: String,
    progress: AppUpdateProgress?,
    showPromptActions: Boolean,
    onPrimary: () -> Unit,
    onCancel: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onDismiss: () -> Unit,
    onSkipVersion: (() -> Unit)? = null,
    onDisablePrompt: (() -> Unit)? = null,
) {
    val busy = progress.isBusy()
    var outsideDismissArmed by remember(showPromptActions) { mutableStateOf(!showPromptActions) }
    LaunchedEffect(showPromptActions) {
        if (showPromptActions) {
            delay(OUTSIDE_DISMISS_ARM_DELAY_MILLIS)
            outsideDismissArmed = true
        }
    }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden) {
                !busy && outsideDismissArmed
            } else {
                true
            }
        },
    )

    ModalBottomSheet(
        onDismissRequest = {
            if (!busy && outsideDismissArmed) {
                onDismiss()
            }
        },
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !busy),
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        UpdateSheetContent(
            versionName = versionName,
            changelogInfo = changelogInfo,
            progress = progress,
            showPromptActions = showPromptActions,
            onPrimary = onPrimary,
            onCancel = onCancel,
            onOpenInBrowser = onOpenInBrowser,
            onSkipVersion = onSkipVersion,
            onDisablePrompt = onDisablePrompt,
        )
    }
}

@Composable
private fun UpdateSheetContent(
    versionName: String,
    changelogInfo: String,
    progress: AppUpdateProgress?,
    showPromptActions: Boolean,
    onPrimary: () -> Unit,
    onCancel: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onSkipVersion: (() -> Unit)?,
    onDisablePrompt: (() -> Unit)?,
) {
    val busy = progress.isBusy()
    val primaryLabel = updatePrimaryLabel(progress)
    val trimmedNotes = remember(changelogInfo) { trimReleaseNotesForInApp(changelogInfo) }
    val scrollState = rememberScrollState()
    var expanded by remember { mutableStateOf(false) }

    // 用户开始向上浏览长日志时，平滑撑开到 85% 屏高；短日志天然按内容包裹不受影响。
    LaunchedEffect(scrollState.value) {
        if (!expanded && scrollState.value > 0) {
            expanded = true
        }
    }

    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val collapsedMaxHeight = (screenHeight * 0.54f).coerceAtLeast(320.dp)
    val expandedMaxHeight = screenHeight * 0.85f
    val targetMaxHeight by animateDpAsState(
        targetValue = if (expanded) expandedMaxHeight else collapsedMaxHeight,
        label = "UpdateSheetMaxHeight",
    )
    val sheetContainerColor = BottomSheetDefaults.ContainerColor

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = targetMaxHeight),
    ) {
        // 紧凑顶栏：标题 + 版本胶囊 + 浏览器外链
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.update_available_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = versionName,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            IconButton(onClick = onOpenInBrowser) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = stringResource(MR.strings.update_check_open),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 无嵌套正文区，底部在可继续下滑时显示柔和渐隐遮罩
        if (trimmedNotes.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .padding(bottom = 16.dp),
                ) {
                    MarkdownRender(
                        content = trimmedNotes,
                        flavour = remember { GFMFlavourDescriptor() },
                        dimens = markdownDimens(tableCellWidth = 120.dp),
                    )
                }

                if (scrollState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(28.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, sheetContainerColor),
                                ),
                            ),
                    )
                }
            }
        } else {
            Spacer(modifier = Modifier.height(4.dp))
        }

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )

        // 底栏固定操作区：空闲态为全宽主按钮 + 轻量次级动作，下载态原位切为进度条 + 停止
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (progress != null && progress != AppUpdateProgress.Ready && progress != AppUpdateProgress.Installing) {
                UpdateProgressBlock(progress = progress)
            }

            if (busy) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(MR.strings.update_download_stop))
                }
            } else {
                if (primaryLabel != null) {
                    Button(
                        onClick = onPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = primaryLabel)
                    }
                }
                if (showPromptActions && onSkipVersion != null && onDisablePrompt != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onSkipVersion) {
                            Text(
                                text = stringResource(MR.strings.update_available_skip_version),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onDisablePrompt) {
                            Text(
                                text = stringResource(MR.strings.update_available_disable),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun UpdateSheetContentPreview() {
    TachiyomiPreviewTheme {
        Surface {
            UpdateSheetContent(
                versionName = "v2.4.6",
                changelogInfo = """
                    > 简化更新弹窗为贴底抽屉，整理「关于」页结构。

                    ## 更新内容

                    - **底部抽屉更新弹窗** —— 启动提示、更新日志与下载进度合三为一。
                    - **关于页整理** —— 分组更清晰，新增 Mienna 电脑版入口。

                    ---

                    ## 下载哪个包

                    | 文件 | 用途 |
                    | --- | --- |
                    | `arm64-v8a` | 手机 / 平板 |
                """.trimIndent(),
                progress = null,
                showPromptActions = true,
                onPrimary = {},
                onCancel = {},
                onOpenInBrowser = {},
                onSkipVersion = {},
                onDisablePrompt = {},
            )
        }
    }
}
