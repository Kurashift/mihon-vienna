package eu.kanade.tachiyomi.data.backup.create

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Date

class PreClearBackupFilenameTest {

    @Test
    fun `pre-clear backup filename matches its own regex and never matches scheduled auto-backup regex`() {
        val preClearName = BackupCreator.getPreClearFilename(Date(1_700_000_000_000L))
        val collisionName = preClearName.removeSuffix(".tachibk") + "-1.tachibk"
        val scheduledName = BackupCreator.getFilename()

        assertTrue(BackupCreator.PRE_CLEAR_FILENAME_REGEX.matches(preClearName))
        assertTrue(BackupCreator.PRE_CLEAR_FILENAME_REGEX.matches(collisionName))
        assertFalse(BackupCreator.FILENAME_REGEX.matches(preClearName))
        assertFalse(BackupCreator.FILENAME_REGEX.matches(collisionName))

        assertTrue(BackupCreator.FILENAME_REGEX.matches(scheduledName))
        assertFalse(BackupCreator.PRE_CLEAR_FILENAME_REGEX.matches(scheduledName))
    }
}
