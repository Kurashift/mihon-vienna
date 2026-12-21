package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * 本地三层作品子文件夹（`<作者>/<作品目录>`）备份条目（`Backup` 顶层 tag 110），
 * 字段编号与 Mienna PC `TachibkLocalFolder` 字节级 1:1 对齐。
 */
@Serializable
data class BackupLocalFolder(
    @ProtoNumber(1) val mangaUrl: String,
    @ProtoNumber(2) val folderRelPath: String,
    @ProtoNumber(3) val translatedTitle: String? = null,
    @ProtoNumber(4) val customOrder: Long? = null,
    @ProtoNumber(5) val customCover: ByteArray? = null,
    @ProtoNumber(6) val coverSourceChapterRel: String? = null,
    @ProtoNumber(7) val coverSourcePageIndex: Long? = null,
    @ProtoNumber(8) val updatedAt: Long = 0L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BackupLocalFolder) return false
        return mangaUrl == other.mangaUrl &&
            folderRelPath == other.folderRelPath &&
            translatedTitle == other.translatedTitle &&
            customOrder == other.customOrder &&
            customCover.contentEquals(other.customCover) &&
            coverSourceChapterRel == other.coverSourceChapterRel &&
            coverSourcePageIndex == other.coverSourcePageIndex &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = mangaUrl.hashCode()
        result = 31 * result + folderRelPath.hashCode()
        result = 31 * result + (translatedTitle?.hashCode() ?: 0)
        result = 31 * result + (customOrder?.hashCode() ?: 0)
        result = 31 * result + (customCover?.contentHashCode() ?: 0)
        result = 31 * result + (coverSourceChapterRel?.hashCode() ?: 0)
        result = 31 * result + (coverSourcePageIndex?.hashCode() ?: 0)
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}
