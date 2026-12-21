package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.ui.manga.ChapterList
import tachiyomi.domain.library.service.LibraryPreferences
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
    val representativeId: Long,
    val readCount: Int,
    val goodDoujinCount: Int,
    val personalLists: List<PersonalList>,
    val selected: Boolean,
    val hasCustomCover: Boolean,
    val coverUpdatedAt: Long,
    val coverModel: Any,
) {
    val totalCount: Int get() = chapters.size
    val allRead: Boolean get() = totalCount > 0 && readCount == totalCount
    val allGoodDoujin: Boolean get() = totalCount > 0 && goodDoujinCount == totalCount
}

data class PartitionedLocalChapters(
    val folders: List<LocalFolderUiGroup>,
    val directChapters: List<ChapterList.Item>,
    val topLevelItems: List<ChapterList.Item>,
    val folderByRepId: Map<Long, LocalFolderUiGroup>,
) {
    val hasFolders: Boolean get() = folders.isNotEmpty()
    val topLevelCount: Int get() = topLevelItems.size
}

/**
 * 将本地作者下的章节按三层子目录聚合为与直属单篇完全同构的顶层混排序列：
 * - 严格保持 `chapters` 当前排序顺序（手动拖拽序 / 名称 / 导入日期 / 升降序），不再把合集单独拆到顶部留白；
 * - 每个合集由其首个代表条目占位进入同一份 `ChapterList.Item` 列表，天然共享 3 列网格、拖拽排序、快滑手势与多选底栏；
 * - 若作者下不存在任何 3 层子文件夹，直接原样返回 `chapters`，零额外开销。
 */
fun partitionLocalChaptersByFolder(
    manga: Manga,
    chapters: List<ChapterList.Item>,
    localFolders: List<LocalFolder>,
    goodDoujinChapterIds: Set<Long>,
    chapterPersonalLists: Map<Long, List<PersonalList>> = emptyMap(),
): PartitionedLocalChapters {
    if (!manga.isLocal() || chapters.isEmpty()) {
        return PartitionedLocalChapters(
            folders = emptyList(),
            directChapters = chapters,
            topLevelItems = chapters,
            folderByRepId = emptyMap(),
        )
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
        return PartitionedLocalChapters(
            folders = emptyList(),
            directChapters = chapters,
            topLevelItems = chapters,
            folderByRepId = emptyMap(),
        )
    }

    val useTranslated = manga.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY ||
        manga.displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL
    val coverManager = runCatching { Injekt.get<LocalCoverManager>() }.getOrNull()

    val groupByRel = LinkedHashMap<String, LocalFolderUiGroup>(grouped.size)
    for ((folderRel, items) in grouped) {
        val meta = folderMetaByRel[folderRel]
        val orig = meta?.originalTitle?.takeIf { it.isNotBlank() } ?: folderRel.substringAfterLast('/')
        val trans = meta?.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        val display = if (useTranslated) trans ?: orig else orig
        val coverSourceChapter = items.minBy { it.chapter.sourceOrder }.chapter
        val folderCoverUri = runCatching { coverManager?.findFolderCover(folderRel)?.uri }.getOrNull()
        val coverModel: Any = folderCoverUri ?: LocalChapterCover(
            chapterId = coverSourceChapter.id,
            chapterUrl = coverSourceChapter.url,
            version = LocalChapterCover.versionOf(
                chapterVersion = coverSourceChapter.version,
                dateUpload = coverSourceChapter.dateUpload,
            ),
        )
        val mergedPersonalLists = LinkedHashMap<Long, PersonalList>()
        for (ep in items) {
            chapterPersonalLists[ep.chapter.id].orEmpty().forEach { pl ->
                mergedPersonalLists.putIfAbsent(pl.id, pl)
            }
        }
        val repItem = items.first()
        groupByRel[folderRel] = LocalFolderUiGroup(
            folderRelPath = folderRel,
            originalTitle = orig,
            translatedTitle = trans,
            displayTitle = display,
            chapters = items,
            representativeId = repItem.id,
            readCount = items.count { it.chapter.read },
            goodDoujinCount = items.count { it.chapter.id in goodDoujinChapterIds },
            personalLists = mergedPersonalLists.values.toList(),
            selected = items.any { it.selected },
            hasCustomCover = folderCoverUri != null || !meta?.customCoverHash.isNullOrBlank(),
            coverUpdatedAt = meta?.customCoverUpdatedAt ?: 0L,
            coverModel = coverModel,
        )
    }

    // 按当前 chapters 的真实展示顺序混排输出，确保合集可与直属单篇无缝共行、自由拖拽换位
    val seenFolders = HashSet<String>(groupByRel.size)
    val topLevelItems = ArrayList<ChapterList.Item>(direct.size + groupByRel.size)
    val orderedFolders = ArrayList<LocalFolderUiGroup>(groupByRel.size)
    val folderByRepId = HashMap<Long, LocalFolderUiGroup>(groupByRel.size)

    for (item in chapters) {
        val folderRel = LocalFolderStore.extractFolderRelPath(manga.url, item.chapter.url)
        if (folderRel == null) {
            topLevelItems.add(item)
        } else if (seenFolders.add(folderRel)) {
            val group = groupByRel[folderRel] ?: continue
            orderedFolders.add(group)
            folderByRepId[group.representativeId] = group
            val repItem = group.chapters.first()
            topLevelItems.add(
                if (repItem.selected == group.selected) repItem else repItem.copy(selected = group.selected),
            )
        }
    }

    return PartitionedLocalChapters(
        folders = orderedFolders,
        directChapters = direct,
        topLevelItems = topLevelItems,
        folderByRepId = folderByRepId,
    )
}

/**
 * 钻入合集后的单行融合标题栏：取代原本重复的「共 N 篇 + 粉底大卡片 + 重复作者名 + ⋮」。
 */
@Composable
fun LocalFolderInlineHeader(
    folder: LocalFolderUiGroup,
    enabled: Boolean,
    onBackToAuthor: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onBackToAuthor)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = "返回作品列表",
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = folder.displayTitle,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${folder.totalCount} 话",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * 合集卡片左右快滑防误触确认弹窗（确认后由 MangaViewModel 走原生 UndoPill 精准撤销）。
 */
@Composable
fun FolderSwipeConfirmDialog(
    folder: LocalFolderUiGroup,
    action: LibraryPreferences.ChapterSwipeAction,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val title = when (action) {
        LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
            if (folder.allRead) "整组标为未读？" else "整组标为已读？"
        }
        LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin,
        LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
        -> {
            if (folder.allGoodDoujin) "整组移出珍藏？" else "整组加入珍藏？"
        }
        else -> "确认整组操作？"
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = title) },
        text = {
            Text(
                text = "《${folder.displayTitle}》（共 ${folder.totalCount} 话）",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = "确认")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = "取消")
            }
        },
    )
}

@Composable
fun EditFolderTranslatedTitleDialog(
    folder: LocalFolderUiGroup,
    onDismissRequest: () -> Unit,
    onSave: (String) -> Unit,
) {
    var value by remember(folder.folderRelPath, folder.translatedTitle) {
        mutableStateOf(folder.translatedTitle.orEmpty())
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = "编辑合集译名") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "原目录：${folder.originalTitle}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    placeholder = { Text("留空恢复原目录名") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value.trim()) }) {
                Text(text = "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = "取消")
            }
        },
    )
}
