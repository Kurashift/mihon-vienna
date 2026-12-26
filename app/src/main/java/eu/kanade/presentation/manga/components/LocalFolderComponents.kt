package eu.kanade.presentation.manga.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.updatePadding
import coil3.asDrawable
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Size
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.tachiyomi.data.coil.MiennaRemoteCover
import eu.kanade.tachiyomi.data.manga.LocalFolder
import eu.kanade.tachiyomi.data.manga.LocalFolderStore
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.mienna.MiennaChapterMemoKeys
import eu.kanade.tachiyomi.data.mienna.MiennaSyncMapper
import eu.kanade.tachiyomi.source.mienna.isLocalLike
import eu.kanade.tachiyomi.source.mienna.isMienna
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterTitleSortRules
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.clickableNoIndication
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
    val coverCacheKey: String?
        get() = if (hasCustomCover) "local_folder_cover:$folderRelPath:$coverUpdatedAt" else null

    /**
     * 构造带自定义封面版本 key 的 Coil 请求，覆盖同名 cover.jpg 后立刻失效旧缓存、避免显示陈旧缩略图。
     */
    fun buildCoverRequest(context: Context): Any {
        val cacheKey = coverCacheKey ?: return coverModel
        return ImageRequest.Builder(context)
            .data(coverModel)
            .memoryCacheKey(cacheKey)
            .diskCacheKey(cacheKey)
            .build()
    }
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
    if (!manga.isLocalLike() || chapters.isEmpty()) {
        return PartitionedLocalChapters(
            folders = emptyList(),
            directChapters = chapters,
            topLevelItems = chapters,
            folderByRepId = emptyMap(),
        )
    }
    val isMienna = manga.isMienna()
    fun extractFolderRel(item: ChapterList.Item): String? = if (isMienna) {
        MiennaSyncMapper.readMemoString(item.chapter.memo, MiennaChapterMemoKeys.FOLDER_REL)
    } else {
        LocalFolderStore.extractFolderRelPath(manga.url, item.chapter.url)
    }

    val folderMetaByRel = localFolders.associateBy { it.folderRelPath }
    val grouped = LinkedHashMap<String, MutableList<ChapterList.Item>>()
    val direct = ArrayList<ChapterList.Item>(chapters.size)

    for (item in chapters) {
        val folderRel = extractFolderRel(item)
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
    val coverManager = if (isMienna) null else runCatching { Injekt.get<LocalCoverManager>() }.getOrNull()

    val groupByRel = LinkedHashMap<String, LocalFolderUiGroup>(grouped.size)
    for ((folderRel, items) in grouped) {
        val meta = folderMetaByRel[folderRel]
        val orig = meta?.originalTitle?.takeIf { it.isNotBlank() } ?: folderRel.substringAfterLast('/')
        val trans = meta?.translatedTitle?.trim()?.takeIf { it.isNotEmpty() }
        val display = if (useTranslated) trans ?: orig else orig
        val coverSourceChapter = items.minBy { it.chapter.sourceOrder }.chapter
        val folderCoverUri = if (isMienna) {
            null
        } else {
            runCatching { coverManager?.findFolderCover(folderRel)?.uri }.getOrNull()
        }
        val coverModel: Any = if (isMienna) {
            val remoteFolderId = meta?.id?.takeIf { it > 0L }
                ?: MiennaSyncMapper.readMemoLong(coverSourceChapter.memo, MiennaChapterMemoKeys.FOLDER_ID)
            if (remoteFolderId != null && remoteFolderId > 0L) {
                MiennaRemoteCover.forFolder(remoteFolderId, meta?.customCoverUpdatedAt ?: 0L)
            } else {
                val remoteChId = MiennaSyncMapper.extractMiennaChapterId(coverSourceChapter.url) ?: 0L
                val chCoverV = MiennaSyncMapper.readMemoLong(
                    coverSourceChapter.memo,
                    MiennaChapterMemoKeys.COVER_VERSION,
                ) ?: 0L
                MiennaRemoteCover.forChapter(remoteChId, chCoverV)
            }
        } else {
            folderCoverUri ?: LocalChapterCover(
                chapterId = coverSourceChapter.id,
                chapterUrl = coverSourceChapter.url,
                version = LocalChapterCover.versionOf(
                    chapterVersion = coverSourceChapter.version,
                    dateUpload = coverSourceChapter.dateUpload,
                ),
            )
        }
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

    // 按名称排序时，合集按自身名称（displayTitle）与直属单篇混排，与 PC 端保持完全一致；
    // 其余排序（手动序 / 导入日期 / 来源序等）保持当前 chapters 的真实展示顺序混排输出。
    val seenFolders = HashSet<String>(groupByRel.size)
    val rawTopLevel = ArrayList<Pair<ChapterList.Item, LocalFolderUiGroup?>>(direct.size + groupByRel.size)
    val folderByRepId = HashMap<Long, LocalFolderUiGroup>(groupByRel.size)

    for (item in chapters) {
        val folderRel = extractFolderRel(item)
        if (folderRel == null) {
            rawTopLevel.add(item to null)
        } else if (seenFolders.add(folderRel)) {
            val group = groupByRel[folderRel] ?: continue
            folderByRepId[group.representativeId] = group
            val repItem = group.chapters.first()
            val syncedRep = if (repItem.selected == group.selected) repItem else repItem.copy(selected = group.selected)
            rawTopLevel.add(syncedRep to group)
        }
    }

    val sortedTopLevel = if (manga.sorting == Manga.CHAPTER_SORTING_ALPHABET) {
        val desc = manga.sortDescending()
        val titleOf: (Pair<ChapterList.Item, LocalFolderUiGroup?>) -> String = { (item, group) ->
            if (group != null) {
                group.displayTitle
            } else {
                item.chapter.translatedNameOrNull.takeIf { useTranslated } ?: item.chapter.name
            }
        }
        val origTitleOf: (Pair<ChapterList.Item, LocalFolderUiGroup?>) -> String = { (item, group) ->
            group?.originalTitle ?: item.chapter.name
        }
        rawTopLevel.sortedWith { a, b ->
            val ta = titleOf(a)
            val tb = titleOf(b)
            val cmp = ChapterTitleSortRules.sortKey(ta)
                .compareToCaseInsensitiveNaturalOrder(ChapterTitleSortRules.sortKey(tb))
                .takeIf { it != 0 }
                ?: ta.compareToCaseInsensitiveNaturalOrder(tb).takeIf { it != 0 }
                ?: origTitleOf(a).compareToCaseInsensitiveNaturalOrder(origTitleOf(b)).takeIf { it != 0 }
                ?: a.first.id.compareTo(b.first.id)
            if (desc) -cmp else cmp
        }
    } else {
        rawTopLevel
    }

    val topLevelItems = ArrayList<ChapterList.Item>(sortedTopLevel.size)
    val orderedFolders = ArrayList<LocalFolderUiGroup>(groupByRel.size)
    for ((item, group) in sortedTopLevel) {
        topLevelItems.add(item)
        if (group != null) orderedFolders.add(group)
    }

    return PartitionedLocalChapters(
        folders = orderedFolders,
        directChapters = direct,
        topLevelItems = topLevelItems,
        folderByRepId = folderByRepId,
    )
}

/**
 * 钻入合集后的极简单行返回条：顶部 MangaInfoBox 已完整展示合集大封面与全名，这里只保留 `← 作者名` 与 `N 话`。
 */
@Composable
fun LocalFolderInlineHeader(
    mangaTitle: String,
    folder: LocalFolderUiGroup,
    enabled: Boolean,
    onBackToAuthor: () -> Unit,
    modifier: Modifier = Modifier,
    onBoundsChanged: ((LayoutCoordinates) -> Unit)? = null,
    onDisposed: (() -> Unit)? = null,
    isExitDropAvailable: Boolean = false,
    isExitDropHighlighted: Boolean = false,
    exitHintLabel: String? = null,
    exitReleaseLabel: String? = null,
) {
    if (onDisposed != null) {
        DisposableEffect(onDisposed) {
            onDispose { onDisposed() }
        }
    }
    val shape = RoundedCornerShape(12.dp)
    val labelText = when {
        isExitDropHighlighted && !exitReleaseLabel.isNullOrBlank() -> exitReleaseLabel
        isExitDropAvailable && !exitHintLabel.isNullOrBlank() -> exitHintLabel
        else -> mangaTitle
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (isExitDropAvailable || isExitDropHighlighted) {
                    Modifier.padding(horizontal = 8.dp)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .then(
                when {
                    isExitDropHighlighted ->
                        Modifier.background(MaterialTheme.colorScheme.primaryContainer)
                    isExitDropAvailable ->
                        Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                    else -> Modifier
                },
            )
            .then(
                if (onBoundsChanged != null) {
                    Modifier.onGloballyPositioned(onBoundsChanged)
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onBackToAuthor)
            .padding(
                horizontal = if (isExitDropAvailable || isExitDropHighlighted) 8.dp else 16.dp,
                vertical = 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = stringResource(MR.strings.local_folder_back_to_list),
            modifier = Modifier.size(20.dp),
            tint = when {
                isExitDropHighlighted -> MaterialTheme.colorScheme.onPrimaryContainer
                isExitDropAvailable -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
        Text(
            text = labelText,
            style = MaterialTheme.typography.titleMedium,
            color = when {
                isExitDropHighlighted -> MaterialTheme.colorScheme.onPrimaryContainer
                isExitDropAvailable -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(MR.strings.local_folder_chapter_count, folder.totalCount),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = if (isExitDropHighlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
        )
    }
}

/**
 * 原生全屏合集封面预览与换图弹窗（与 MangaCoverDialog 完全同款样式，可双指缩放、单击关闭）。
 * 底部右胶囊支持：选某话作封面、从相册换图、还原默认封面（仅自定义封面时出现）。
 */
@Composable
fun LocalFolderCoverDialog(
    folder: LocalFolderUiGroup,
    onPickFromGallery: () -> Unit,
    onPickFromChapter: () -> Unit,
    onResetCover: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp)
                        .navigationBarsPadding(),
                ) {
                    FolderCoverActionsPill {
                        IconButton(onClick = onDismissRequest) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(MR.strings.action_close),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    FolderCoverActionsPill {
                        IconButton(onClick = onPickFromChapter) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoLibrary,
                                contentDescription = stringResource(MR.strings.local_folder_pick_chapter_cover),
                            )
                        }
                        Box {
                            var expanded by remember { mutableStateOf(false) }
                            IconButton(
                                onClick = {
                                    if (folder.hasCustomCover) {
                                        expanded = true
                                    } else {
                                        onPickFromGallery()
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = stringResource(MR.strings.local_folder_edit_cover),
                                )
                            }
                            DropdownMenu(
                                expanded = expanded,
                                onDismissRequest = { expanded = false },
                                offset = DpOffset(8.dp, 0.dp),
                            ) {
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(MR.strings.local_folder_pick_from_gallery)) },
                                    onClick = {
                                        expanded = false
                                        onPickFromGallery()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(MR.strings.local_folder_reset_cover)) },
                                    onClick = {
                                        expanded = false
                                        onResetCover()
                                    },
                                )
                            }
                        }
                    }
                }
            },
        ) { contentPadding ->
            val statusBarPaddingPx = with(LocalDensity.current) { contentPadding.calculateTopPadding().roundToPx() }
            val bottomPaddingPx = with(LocalDensity.current) { contentPadding.calculateBottomPadding().roundToPx() }
            val coverModel = folder.coverModel
            val coverUpdatedAt = folder.coverUpdatedAt

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickableNoIndication(onClick = onDismissRequest),
            ) {
                AndroidView(
                    factory = {
                        ReaderPageImageView(it).apply {
                            onViewClicked = onDismissRequest
                            clipToPadding = false
                            clipChildren = false
                        }
                    },
                    update = { view ->
                        // 读取 coverUpdatedAt 确保覆盖写同名 cover.jpg 后触发重新加载原图
                        val versionTag = coverUpdatedAt
                        val request = ImageRequest.Builder(view.context)
                            .data(coverModel)
                            .size(Size.ORIGINAL)
                            .memoryCachePolicy(CachePolicy.DISABLED)
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .target { image ->
                                val drawable = image.asDrawable(view.context.resources)
                                val copy = (drawable as? BitmapDrawable)
                                    ?.bitmap
                                    ?.copy(Bitmap.Config.HARDWARE, false)
                                    ?.toDrawable(view.context.resources)
                                    ?: drawable
                                view.setImage(copy, ReaderPageImageView.Config(zoomDuration = 500))
                            }
                            .build()
                        view.tag = versionTag
                        view.context.imageLoader.enqueue(request)

                        view.updatePadding(top = statusBarPaddingPx, bottom = bottomPaddingPx)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun FolderCoverActionsPill(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.95f)),
    ) {
        content()
    }
}

/**
 * 紧凑选话弹窗：从当前合集各话中任选一话的封面作为合集封面。
 */
@Composable
fun PickFolderCoverChapterDialog(
    folder: LocalFolderUiGroup,
    displayMode: Long,
    onSelectChapter: (Chapter) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val orderedChapters = remember(folder.chapters) {
        folder.chapters.sortedBy { it.chapter.sourceOrder }.map { it.chapter }
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.local_folder_pick_chapter_cover)) },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = orderedChapters,
                    key = { it.id },
                ) { chapter ->
                    val title = if (
                        (
                            displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_ONLY ||
                                displayMode == Manga.CHAPTER_DISPLAY_TRANSLATED_AND_ORIGINAL
                            ) &&
                        !chapter.translatedName.isNullOrBlank()
                    ) {
                        chapter.translatedName!!
                    } else {
                        chapter.name
                    }
                    val coverModel = remember(chapter.id, chapter.url, chapter.version, chapter.dateUpload) {
                        LocalChapterCover(
                            chapterId = chapter.id,
                            chapterUrl = chapter.url,
                            version = LocalChapterCover.versionOf(
                                chapterVersion = chapter.version,
                                dateUpload = chapter.dateUpload,
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectChapter(chapter) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AsyncImage(
                            model = coverModel,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                            error = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                            modifier = Modifier
                                .width(40.dp)
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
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
            stringResource(
                if (folder.allRead) {
                    MR.strings.local_folder_swipe_mark_unread_title
                } else {
                    MR.strings.local_folder_swipe_mark_read_title
                },
            )
        }
        LibraryPreferences.ChapterSwipeAction.AddToGoodDoujin,
        LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
        -> {
            stringResource(
                if (folder.allGoodDoujin) {
                    MR.strings.local_folder_swipe_remove_good_doujin_title
                } else {
                    MR.strings.local_folder_swipe_add_good_doujin_title
                },
            )
        }
        else -> stringResource(MR.strings.local_folder_swipe_confirm_title)
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = title) },
        text = {
            Text(
                text = stringResource(MR.strings.local_folder_swipe_summary, folder.displayTitle, folder.totalCount),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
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
        title = { Text(text = stringResource(MR.strings.local_folder_edit_translated_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(MR.strings.local_folder_original_dir, folder.originalTitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(MR.strings.local_folder_translated_title_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value.trim()) }) {
                Text(text = stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 两张或多张单篇叠放新建合集的极简命名弹窗（自动预填公共前缀并全选，取消即放弃）。
 */
@Composable
fun CreateLocalFolderDialog(
    initialName: String,
    chapterCount: Int,
    onDismissRequest: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var fieldValue by remember(initialName) {
        mutableStateOf(
            TextFieldValue(
                text = initialName,
                selection = TextRange(0, initialName.length),
            ),
        )
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.local_folder_create_dialog_title)) },
        text = {
            OutlinedTextField(
                value = fieldValue,
                onValueChange = { fieldValue = it },
                singleLine = true,
                placeholder = { Text(stringResource(MR.strings.local_folder_create_dialog_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(fieldValue.text.trim()) },
                enabled = fieldValue.text.trim().isNotEmpty(),
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 极简目标合集选择弹窗（用于底栏「移入合集 / 移到其他合集 / 合并到其他合集」），点选即执行并挂撤销条。
 */
@Composable
fun PickTargetLocalFolderDialog(
    title: String,
    folders: List<LocalFolderUiGroup>,
    onSelectFolder: (LocalFolderUiGroup) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = title) },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = folders,
                    key = { it.folderRelPath },
                ) { folder ->
                    val coverRequest = remember(folder.folderRelPath, folder.coverUpdatedAt, folder.coverModel) {
                        folder.buildCoverRequest(context)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectFolder(folder) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AsyncImage(
                            model = coverRequest,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                            error = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHighest),
                            modifier = Modifier
                                .width(40.dp)
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Text(
                            text = folder.displayTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(MR.strings.local_folder_chapter_count, folder.totalCount),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
