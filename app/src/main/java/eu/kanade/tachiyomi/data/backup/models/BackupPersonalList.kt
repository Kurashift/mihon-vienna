package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class BackupPersonalList(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val slug: String? = null,
    @ProtoNumber(3) val colorKey: String = "amber",
    @ProtoNumber(4) val iconKey: String = "flag",
    @ProtoNumber(5) val sortOrder: Int = 0,
    @ProtoNumber(6) val createdAt: Long = 0L,
    @ProtoNumber(7) val items: List<BackupPersonalListItem> = emptyList(),
)

@Serializable
data class BackupPersonalListItem(
    @ProtoNumber(1) val sourceId: Long,
    @ProtoNumber(2) val mangaUrl: String,
    @ProtoNumber(3) val chapterUrl: String? = null,
    @ProtoNumber(4) val note: String = "",
    @ProtoNumber(5) val addedAt: Long = 0L,
)
