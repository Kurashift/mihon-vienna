package eu.kanade.tachiyomi.data.database

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer

class DatabaseSnapshotTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `copies main db together with wal and shm sidecars`() {
        val db = createFakeSqliteFile(File(tempDir, "tachiyomi.db"), userVersion = 10)
        val wal = File("${db.path}-wal").apply { writeBytes("wal-payload".toByteArray()) }
        val shm = File("${db.path}-shm").apply { writeBytes("shm-payload".toByteArray()) }
        val backupDir = File(tempDir, "backup")
        var callbackCount = 0

        DatabaseSnapshot.snapshotDatabase(
            database = db,
            backupDirectory = backupDir,
            versionCode = 246,
            targetSchemaVersion = 29,
            onMigrationRequired = { callbackCount++ },
        )

        assertEquals(1, callbackCount)
        val snapDb = File(backupDir, "pre-migration-246.db")
        val snapWal = File(backupDir, "pre-migration-246.db-wal")
        val snapShm = File(backupDir, "pre-migration-246.db-shm")
        assertTrue(snapDb.exists())
        assertTrue(snapWal.exists())
        assertTrue(snapShm.exists())
        assertArrayEquals(db.readBytes(), snapDb.readBytes())
        assertArrayEquals(wal.readBytes(), snapWal.readBytes())
        assertArrayEquals(shm.readBytes(), snapShm.readBytes())
    }

    @Test
    fun `skips snapshot when schema version is already current`() {
        val db = createFakeSqliteFile(File(tempDir, "tachiyomi.db"), userVersion = 29)
        val backupDir = File(tempDir, "backup")
        var callbackCount = 0

        DatabaseSnapshot.snapshotDatabase(
            database = db,
            backupDirectory = backupDir,
            versionCode = 246,
            targetSchemaVersion = 29,
            onMigrationRequired = { callbackCount++ },
        )

        assertEquals(0, callbackCount)
        assertFalse(backupDir.exists())
    }

    @Test
    fun `prunes oldest snapshots including wal and shm sidecars`() {
        val db = createFakeSqliteFile(File(tempDir, "tachiyomi.db"), userVersion = 10)
        File("${db.path}-wal").writeText("wal")
        File("${db.path}-shm").writeText("shm")
        val backupDir = File(tempDir, "backup")

        for (version in 241..244) {
            DatabaseSnapshot.snapshotDatabase(
                database = db,
                backupDirectory = backupDir,
                versionCode = version,
                targetSchemaVersion = 29,
            )
        }

        assertFalse(File(backupDir, "pre-migration-241.db").exists())
        assertFalse(File(backupDir, "pre-migration-241.db-wal").exists())
        assertFalse(File(backupDir, "pre-migration-241.db-shm").exists())
        for (version in 242..244) {
            assertTrue(File(backupDir, "pre-migration-$version.db").exists())
            assertTrue(File(backupDir, "pre-migration-$version.db-wal").exists())
            assertTrue(File(backupDir, "pre-migration-$version.db-shm").exists())
        }
    }

    private fun createFakeSqliteFile(file: File, userVersion: Int): File {
        val header = ByteArray(100)
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 0)
        ByteBuffer.wrap(header, 60, 4).putInt(userVersion)
        file.writeBytes(header)
        return file
    }
}
