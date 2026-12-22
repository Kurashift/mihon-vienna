package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 在高危清空操作前，向 `autobackup/` 目录写入一份独立命名的标准 `.tachibk` 备份。
 * 文件名使用 `_pre-clear_` 前缀并独立轮转，不占用定时自动备份的保留名额。
 */
object PreClearBackup {
    private val mutex = Mutex()

    suspend fun create(
        context: Context = Injekt.get(),
        storageManager: StorageManager = Injekt.get(),
        options: BackupOptions = BackupOptions(),
    ): String? = mutex.withLock {
        val dir = storageManager.getAutomaticBackupsDirectory() ?: run {
            logcat(LogPriority.WARN) { "Skipped pre-clear backup: automatic backups directory unavailable" }
            return null
        }
        try {
            BackupCreator(context, isAutoBackup = false).backupPreClear(dir, options)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Pre-clear backup failed; continuing clear action" }
            null
        }
    }
}
