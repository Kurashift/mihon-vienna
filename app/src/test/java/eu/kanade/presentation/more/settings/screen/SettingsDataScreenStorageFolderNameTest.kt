package eu.kanade.presentation.more.settings.screen

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SettingsDataScreenStorageFolderNameTest {

    @Test
    fun `uses selected folder name when available`() {
        assertEquals(
            "Mihon",
            extractStorageFolderName(
                fileName = "Mihon",
                displayablePath = "/storage/emulated/0/Mihon",
            ),
        )
        assertEquals(
            "彩漫",
            extractStorageFolderName(
                fileName = "彩漫",
                displayablePath = "/storage/emulated/0/Download/彩漫",
            ),
        )
    }

    @Test
    fun `falls back to leaf of displayable path when file name is blank`() {
        assertEquals(
            "Comics",
            extractStorageFolderName(
                fileName = " ",
                displayablePath = "/storage/emulated/0/Comics/",
            ),
        )
    }

    @Test
    fun `returns null for primary storage root or unusable document ids`() {
        assertNull(
            extractStorageFolderName(
                fileName = "0",
                displayablePath = "/storage/emulated/0",
            ),
        )
        assertNull(
            extractStorageFolderName(
                fileName = "primary:",
                displayablePath = "/storage/emulated/0/",
            ),
        )
        assertNull(
            extractStorageFolderName(
                fileName = null,
                displayablePath = null,
            ),
        )
    }
}
