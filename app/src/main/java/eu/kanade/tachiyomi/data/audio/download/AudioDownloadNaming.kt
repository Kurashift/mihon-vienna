package eu.kanade.tachiyomi.data.audio.download

import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.data.audio.removeAudioExtension
import eu.kanade.tachiyomi.util.storage.DiskUtil

/**
 * Pure path and filename sanitization rules for ASMR downloads under `downloads/ASMR/`.
 */
internal object AudioDownloadNaming {
    const val ASMR_DIR_NAME = "ASMR"
    const val WORK_METADATA_FILE = ".work.json"
    const val TMP_SUFFIX = ".tmp"
    const val COVER_BASE_NAME = "cover"
    val COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    private const val MAX_WORK_DIR_NAME_BYTES = 180
    private const val MAX_FOLDER_SEGMENT_BYTES = 160
    private const val MAX_FILE_NAME_BYTES = 220

    fun workDirName(work: Work, disallowNonAscii: Boolean): String {
        val prefix = "RJ${work.id}"
        val raw = if (work.title.isBlank()) prefix else "$prefix ${work.title}"
        return DiskUtil.buildValidFilename(
            origName = raw,
            maxBytes = MAX_WORK_DIR_NAME_BYTES,
            disallowNonAscii = disallowNonAscii,
        )
    }

    fun buildTrackFileName(
        trackTitle: String,
        formatExtension: String,
        disallowNonAscii: Boolean,
    ): String {
        val cleanExt = formatExtension.trim().lowercase().trimStart('.').ifBlank { "mp3" }
        val rawBase = trackTitle.removeAudioExtension().ifBlank { trackTitle.ifBlank { "track" } }
        val maxBaseBytes = (MAX_FILE_NAME_BYTES - cleanExt.length - 1 - TMP_SUFFIX.length).coerceAtLeast(16)
        val safeBase = DiskUtil.buildValidFilename(
            origName = rawBase,
            maxBytes = maxBaseBytes,
            disallowNonAscii = disallowNonAscii,
        )
        return "$safeBase.$cleanExt"
    }

    fun buildSubtitleFileName(trackFileName: String, subtitleExtension: String): String {
        val cleanExt = subtitleExtension.trim().lowercase().trimStart('.').ifBlank { "lrc" }
        val base = trackFileName.substringBeforeLast('.', trackFileName)
        return "$base.$cleanExt"
    }

    fun relativePathFor(folderPath: String, fileName: String, disallowNonAscii: Boolean): String {
        val segments = sanitizeFolderSegments(folderPath, disallowNonAscii)
        return if (segments.isEmpty()) fileName else (segments + fileName).joinToString("/")
    }

    fun tmpFileName(finalFileName: String): String = "$finalFileName$TMP_SUFFIX"

    fun sanitizeFolderSegments(folderPath: String, disallowNonAscii: Boolean): List<String> {
        if (folderPath.isBlank()) return emptyList()
        return folderPath.split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { segment ->
                DiskUtil.buildValidFilename(
                    origName = segment,
                    maxBytes = MAX_FOLDER_SEGMENT_BYTES,
                    disallowNonAscii = disallowNonAscii,
                )
            }
    }
}
