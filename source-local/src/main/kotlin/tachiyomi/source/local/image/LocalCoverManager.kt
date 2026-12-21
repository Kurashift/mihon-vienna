package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.InputStream

private const val DEFAULT_COVER_NAME = "cover.jpg"

class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
) {

    fun find(mangaUrl: String): UniFile? {
        return fileSystem.getFilesInMangaDirectory(mangaUrl)
            // Get all file whose names start with "cover"
            .filter { it.isFile && it.nameWithoutExtension.equals("cover", ignoreCase = true) }
            // Get the first actual image
            .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
    }

    fun update(
        manga: SManga,
        inputStream: InputStream,
    ): UniFile? {
        val directory = fileSystem.getMangaDirectory(manga.url)
        if (directory == null) {
            inputStream.close()
            return null
        }

        val bytes = inputStream.use { it.readBytes() }
        if (bytes.isEmpty()) return null

        // Android 10+ SAF 的 openOutputStream() 默认不截断，直接覆写较小文件会在尾部残留旧字节；
        // 先确保新图字节已在内存就绪，再删除旧 cover.* 并重建干净的 cover.jpg。
        val existing = find(manga.url)
        val targetFile = if (existing != null) {
            existing.delete()
            directory.createFile(DEFAULT_COVER_NAME) ?: find(manga.url)
        } else {
            directory.createFile(DEFAULT_COVER_NAME)
        } ?: return null

        targetFile.openOutputStream().use { output ->
            output.write(bytes)
        }

        DiskUtil.createNoMediaFile(directory, context)

        manga.thumbnail_url = targetFile.uri.toString()
        return targetFile
    }

    /** 查找三层子文件夹（`<作者>/<作品目录>`）内的外部 `cover.*` 封面图。 */
    fun findFolderCover(folderRelPath: String): UniFile? {
        val directory = fileSystem.getRelativeDirectory(folderRelPath) ?: return null
        return fileSystem.getFilesInDirectory(directory)
            .filter { it.isFile && it.nameWithoutExtension.equals("cover", ignoreCase = true) }
            .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
    }

    /** 将自定义封面写入三层子文件夹 `<作者>/<作品目录>/cover.jpg`（先删旧 cover.* 避免 SAF 尾部残字节）。 */
    fun updateFolderCover(folderRelPath: String, bytes: ByteArray): UniFile? {
        if (bytes.isEmpty()) return null
        val directory = fileSystem.getRelativeDirectory(folderRelPath) ?: return null
        val existing = findFolderCover(folderRelPath)
        val targetFile = if (existing != null) {
            existing.delete()
            directory.createFile(DEFAULT_COVER_NAME) ?: findFolderCover(folderRelPath)
        } else {
            directory.createFile(DEFAULT_COVER_NAME)
        } ?: return null
        targetFile.openOutputStream().use { output ->
            output.write(bytes)
        }
        DiskUtil.createNoMediaFile(directory, context)
        return targetFile
    }

    /** 显式还原默认封面时移除三层子文件夹内 `cover.*`。 */
    fun deleteFolderCover(folderRelPath: String): Boolean {
        val directory = fileSystem.getRelativeDirectory(folderRelPath) ?: return false
        var removed = false
        fileSystem.getFilesInDirectory(directory)
            .filter { it.isFile && it.nameWithoutExtension.equals("cover", ignoreCase = true) }
            .forEach { file ->
                if (file.delete()) removed = true
            }
        return removed
    }
}
