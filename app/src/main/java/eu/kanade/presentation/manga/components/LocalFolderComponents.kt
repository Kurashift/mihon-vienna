package eu.kanade.presentation.manga.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.ui.manga.ChapterList
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.image.LocalChapterCover
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data class LocalFolderUiGroup(
    val folderRelPath: String,
    val originalTitle: String,
    val translatedTitle: String?,
    val displayTitle: String,
    val chapters: List<ChapterList.Item>,
    val readCount: Int,
    val goodDoujinCount: Int,
    val hasCustomCover: Boolean,
    val coverUpdatedAt: Long,
    val coverModel: Any?,
) {
    val totalCount: Int get() = chapters.size
    val allRead: Boolean get() = totalCount > 0 && readCount == totalCount
    val allGoodDoujin: Boolean get() = totalCount > 0 && goodDoujinCount == totalCount
}

data class PartitionedLocalChapters(
    val folders: List<LocalFolderUiGroup>,
    val directChapters: List<ChapterList.Item>,
) {
    val hasFolders: Boolean get() = folders.isNotEmpty()
    val topLevelCount: Int get() = folders.size + directChapters.size
}

/**
 * 将本地作者下的章节按三层子目录聚合为「作品文件夹 + 直属单篇」；
 * 若作者下不存在任何 3 层子文件夹，直接返回空 folders，保持 100% 原路径与零额外开销。
 */
fun partitionLocalChaptersByFolder(
    manga: Manga,
    chapters: List<ChapterList.Item>,
    localFolders: List<LocalFolder>,
    goodDoujinChapterIds: Set<Long>,
): PartitionedLocalChapters {
    if (!manga.isLocal() || chapters.isEmpty()) {
        return PartitionedLocalChapters(emptyList(), chapters)
    }
    val folderMetaByRel = localFolders.associateBy { it.folderRelPath }
    val grouped = LinkedHashMap<String, MutableList<ChapterList.Item>>()
    val direct = ArrayList<ChapterList.Item>(chapters.size)

    for (item in chapters) {
        val folderRel = LocalFolderStore.extractFolderRelPath(manga.url, item.chapter.url)
        if (folderRel != null) {
            grouped.getOrPut(folderRel) { ArrayList() }.add(item)
        } else {
            direct.add(item)
        }
    }
    if (grouped.isEmpty()) {
        return PartitionedLocalChapters(emptyList(), chapters)
    }

    val useTranslated = manga.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY ||
        manga.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL
    val coverManager = runCatching { Injekt.get<LocalCoverManager>() }.getOrNull()

    val folders = grouped.entries.map { (folderRel, items) ->
        val meta = folderMetaByRel[folderRel]
        val orig = meta?.originalTitle?.takeIf { it.isNotBlank() } ?: folderRel.substringAfterLast('/')
        val trans = meta?.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        val display = if (useTranslated) trans ?: orig else orig
        val ordered = items.sortedBy { it.chapter.sourceOrder }
        val firstChapter = ordered.first().chapter
        val folderCoverUri = runCatching { coverManager?.findFolderCover(folderRel)?.uri }.getOrNull()
        val coverModel: Any = folderCoverUri ?: LocalChapterCover(
            chapterId = firstChapter.id,
            chapterUrl = firstChapter.url,
            version = LocalChapterCover.versionOf(
                chapterVersion = firstChapter.version,
                dateUpload = firstChapter.dateUpload,
            ),
        )
        LocalFolderUiGroup(
            folderRelPath = folderRel,
            originalTitle = orig,
            translatedTitle = trans,
            displayTitle = display,
            chapters = items,
            readCount = items.count { it.chapter.read },
            goodDoujinCount = items.count { it.chapter.id in goodDoujinChapterIds },
            hasCustomCover = folderCoverUri != null || !meta?.customCoverHash.isNullOrBlank(),
            coverUpdatedAt = meta?.customCoverUpdatedAt ?: 0L,
            coverModel = coverModel,
        )
    }.sortedWith(
        compareBy<LocalFolderUiGroup> { group ->
            val order = folderMetaByRel[group.folderRelPath]?.customOrder ?: 0L
            if (order > 0L) 0 else 1
        }.thenBy { group ->
            folderMetaByRel[group.folderRelPath]?.customOrder ?: Long.MAX_VALUE
        }.thenBy { it.displayTitle.lowercase() },
    )

    return PartitionedLocalChapters(folders = folders, directChapters = direct)
}

@Composable
fun LocalFolderBreadcrumbBar(
    mangaTitle: String,
    folder: LocalFolderUiGroup,
    onBackToAuthor: () -> Unit,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBackToAuthor) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回作品列表",
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp),
            ) {
                Text(
                    text = folder.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$mangaTitle · ${folder.readCount}/${folder.totalCount} 话已读",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onOpenMenu) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = "文件夹操作",
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.localFolderItems(
    folders: List<LocalFolderUiGroup>,
    gridMode: Boolean,
    columns: Int,
    onOpenFolder: (LocalFolderUiGroup) -> Unit,
    onOpenFolderMenu: (LocalFolderUiGroup) -> Unit,
) {
    if (folders.isEmpty()) return
    if (gridMode) {
        val rows = folders.chunked(columns.coerceAtLeast(2))
        items(
            items = rows,
            key = { row -> "folder-row-${row.first().folderRelPath}" },
            contentType = { "local-folder-grid-row" },
        ) { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                row.forEach { folder ->
                    LocalFolderGridCard(
                        folder = folder,
                        onClick = { onOpenFolder(folder) },
                        onLongClick = { onOpenFolderMenu(folder) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat((columns.coerceAtLeast(2) - row.size).coerceAtLeast(0)) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    } else {
        items(
            items = folders,
            key = { "folder-${it.folderRelPath}" },
            contentType = { "local-folder-list-item" },
        ) { folder ->
            LocalFolderListRow(
                folder = folder,
                onClick = { onOpenFolder(folder) },
                onLongClick = { onOpenFolderMenu(folder) },
                onMoreClick = { onOpenFolderMenu(folder) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalFolderGridCard(
    folder: LocalFolderUiGroup,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.71f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            AsyncImage(
                model = folder.coverModel,
                contentDescription = folder.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // 左上角话数进度胶囊
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
                shape = RoundedCornerShape(6.dp),
                color = if (folder.allRead) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f)
                } else {
                    Color.Black.copy(alpha = 0.72f)
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (folder.allRead) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                    )
                    Text(
                        text = "${folder.readCount}/${folder.totalCount} 话",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (folder.allRead) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                    )
                }
            }
            if (folder.goodDoujinCount > 0) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFFE05D5D).copy(alpha = 0.9f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Favorite,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier
                            .padding(4.dp)
                            .size(12.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = folder.displayTitle,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (folder.allRead) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalFolderListRow(
    folder: LocalFolderUiGroup,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(48.dp)
                .height(68.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            AsyncImage(
                model = folder.coverModel,
                contentDescription = folder.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.displayTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = if (folder.allRead) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Spacer(modifier = Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "合集 · ${folder.readCount}/${folder.totalCount} 话",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (folder.goodDoujinCount > 0) {
                    Text(
                        text = "珍藏 ${folder.goodDoujinCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE05D5D),
                    )
                }
            }
        }
        IconButton(onClick = onMoreClick) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = "文件夹操作",
            )
        }
    }
}

@Composable
fun LocalFolderActionSheet(
    folder: LocalFolderUiGroup,
    onDismissRequest: () -> Unit,
    onEditTranslatedTitle: () -> Unit,
    onMarkAllRead: () -> Unit,
    onMarkAllUnread: () -> Unit,
    onToggleGoodDoujin: (Boolean) -> Unit,
    onAddToPersonalLists: () -> Unit,
    onPickCover: () -> Unit,
    onResetCover: () -> Unit,
) {
    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Text(
                text = folder.displayTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            ListItem(
                headlineContent = { Text("编辑文件夹译名") },
                supportingContent = {
                    if (folder.translatedTitle != null) {
                        Text(folder.originalTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                leadingContent = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                modifier = Modifier.clickable {
                    onDismissRequest()
                    onEditTranslatedTitle()
                },
            )
            if (!folder.allRead) {
                ListItem(
                    headlineContent = { Text("整组标为已读 (${folder.totalCount} 话)") },
                    leadingContent = { Icon(Icons.Outlined.DoneAll, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismissRequest()
                        onMarkAllRead()
                    },
                )
            }
            if (folder.readCount > 0) {
                ListItem(
                    headlineContent = { Text("整组标为未读") },
                    leadingContent = { Icon(Icons.Outlined.RemoveDone, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismissRequest()
                        onMarkAllUnread()
                    },
                )
            }
            ListItem(
                headlineContent = {
                    Text(if (folder.allGoodDoujin) "整组移出珍藏" else "整组加入珍藏")
                },
                leadingContent = {
                    Icon(
                        imageVector = if (folder.allGoodDoujin) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                    )
                },
                modifier = Modifier.clickable {
                    onDismissRequest()
                    onToggleGoodDoujin(!folder.allGoodDoujin)
                },
            )
            ListItem(
                headlineContent = { Text("整组加入个人清单") },
                leadingContent = { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, contentDescription = null) },
                modifier = Modifier.clickable {
                    onDismissRequest()
                    onAddToPersonalLists()
                },
            )
            ListItem(
                headlineContent = { Text("更换文件夹封面") },
                leadingContent = { Icon(Icons.Outlined.Image, contentDescription = null) },
                modifier = Modifier.clickable {
                    onDismissRequest()
                    onPickCover()
                },
            )
            if (folder.hasCustomCover) {
                ListItem(
                    headlineContent = { Text("还原默认封面") },
                    leadingContent = { Icon(Icons.Outlined.RestartAlt, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismissRequest()
                        onResetCover()
                    },
                )
            }
        }
    }
}

@Composable
fun EditFolderTranslatedTitleDialog(
    folder: LocalFolderUiGroup,
    onDismissRequest: () -> Unit,
    onSave: (String) -> Unit,
) {
    var value by remember(folder.folderRelPath) {
        mutableStateOf(folder.translatedTitle.orEmpty())
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("编辑作品文件夹译名") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "原目录名：${folder.originalTitle}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    placeholder = { Text("留空则恢复原目录名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value.trim()) }) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text("取消")
            }
        },
    )
}
