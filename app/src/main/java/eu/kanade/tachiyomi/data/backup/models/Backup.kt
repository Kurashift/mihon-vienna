package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class Backup(
    @ProtoNumber(1) val backupManga: List<BackupManga>,
    @ProtoNumber(2) var backupCategories: List<BackupCategory> = emptyList(),
    // @ProtoNumber(100) var backupBrokenSources, legacy source model with non-compliant proto number,
    @ProtoNumber(101) var backupSources: List<BackupSource> = emptyList(),
    @ProtoNumber(104) var backupPreferences: List<BackupPreference> = emptyList(),
    @ProtoNumber(105) var backupSourcePreferences: List<BackupSourcePreferences> = emptyList(),
    @ProtoNumber(106) var backupExtensionStores: List<BackupExtensionStore> = emptyList(),
    @ProtoNumber(107) var backupMarks: List<BackupMarks> = emptyList(),
    @ProtoNumber(108) var readingLedger: BackupReadingLedger? = null,
    @ProtoNumber(109) var backupPersonalLists: List<BackupPersonalList> = emptyList(),
    @ProtoNumber(110) var backupLocalFolders: List<BackupLocalFolder> = emptyList(),
)
