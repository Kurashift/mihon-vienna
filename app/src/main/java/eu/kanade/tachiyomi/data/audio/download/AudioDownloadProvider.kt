package eu.kanade.tachiyomi.data.audio.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.audio.Work
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.IOException

/**
 * Manages the on-disk directory layout under `<baseStorageDirectory>/downloads/ASMR/`.
 *
 * `DownloadCache` for manga only indexes subdirectories matching installed manga source names
 * (`<name> (<lang>)`), so storing ASMR works under `downloads/ASMR/` reuses the existing download
 * tree and `.nomedia` marker without colliding with manga downloads.
 */
class AudioDownloadProvider(
    private val downloadsDirProvider: () -> UniFile?,
    internal val disallowNonAsciiProvider: () -> Boolean,
    private val json: Json,
) {

    fun getAsmrRootDir(createIfMissing: Boolean = false): UniFile? {
        val downloadsDir = downloadsDirProvider() ?: return null
        val existing = downloadsDir.findFile(ASMR_DIR_NAME)?.takeIf { it.isDirectory }
        return existing ?: if (createIfMissing) downloadsDir.createDirectory(ASMR_DIR_NAME) else null
    }

    fun canListDownloadsRoot(): Boolean = downloadsDirProvider()?.listFiles() != null

    fun findWorkDir(dirName: String): UniFile? {
        if (dirName.isBlank()) return null
        return getAsmrRootDir(createIfMissing = false)?.findFile(dirName)?.takeIf { it.isDirectory }
    }

    fun getWorkDir(
        work: Work,
        existingDirName: String? = null,
        createIfMissing: Boolean = false,
    ): Pair<String, UniFile>? {
        val root = getAsmrRootDir(createIfMissing = createIfMissing) ?: return null
        val targetName = existingDirName?.takeIf { it.isNotBlank() } ?: workDirName(work)
        val existing = root.findFile(targetName)?.takeIf { it.isDirectory }
        if (existing != null) return targetName to existing
        if (!createIfMissing) return null
        val created = root.createDirectory(targetName) ?: return null
        return targetName to created
    }

    fun resolveFolder(
        workDir: UniFile,
        folderPath: String,
        createIfMissing: Boolean = false,
    ): UniFile? {
        val segments = AudioDownloadNaming.sanitizeFolderSegments(folderPath, disallowNonAsciiProvider())
        var current = workDir
        for (segment in segments) {
            val existing = current.findFile(segment)?.takeIf { it.isDirectory }
            val child = existing
                ?: (if (createIfMissing) current.createDirectory(segment) else null)
                ?: return null
            current = child
        }
        return current
    }

    fun resolveRelativeFile(workDir: UniFile, relativePath: String): UniFile? {
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return null
        var current = workDir
        for (index in 0 until segments.lastIndex) {
            current = current.findFile(segments[index])?.takeIf { it.isDirectory } ?: return null
        }
        return current.findFile(segments.last())?.takeIf { it.isFile }
    }

    fun findOrCreateFile(directory: UniFile, fileName: String): UniFile {
        directory.findFile(fileName)?.let { return it }
        return directory.createFile(fileName)
            ?: throw IOException("Failed to create file $fileName in ${directory.name}")
    }

    /**
     * Promotes a completed staging file to its final name in the same directory.
     *
     * Deletes an existing target with the same name first so SAF providers do not auto-suffix it
     * as `name (1)`.
     */
    fun promoteTempFile(directory: UniFile, tempFile: UniFile, finalFileName: String): UniFile {
        val existing = directory.findFile(finalFileName)
        if (existing != null && existing.uri != tempFile.uri) {
            existing.delete()
        }
        if (tempFile.renameTo(finalFileName)) {
            return directory.findFile(finalFileName) ?: tempFile
        }
        val destination = findOrCreateFile(directory, finalFileName)
        tempFile.openInputStream().use { input ->
            destination.openOutputStream().use { output ->
                input.copyTo(output)
            }
        }
        tempFile.delete()
        return destination
    }

    fun writeWorkMetadata(workDir: UniFile, metadata: AudioDownloadedWork) {
        val payload = json.encodeToString(metadata).toByteArray(Charsets.UTF_8)
        var temp: UniFile? = null
        try {
            temp =
                findOrCreateFile(workDir, "${AudioDownloadNaming.WORK_METADATA_FILE}${AudioDownloadNaming.TMP_SUFFIX}")
            temp.openOutputStream().use { output ->
                output.write(payload)
                output.flush()
            }
            promoteTempFile(workDir, temp, AudioDownloadNaming.WORK_METADATA_FILE)
        } catch (e: Exception) {
            temp?.delete()
            logcat(LogPriority.WARN, e) {
                "Failed to persist ${AudioDownloadNaming.WORK_METADATA_FILE} in ${workDir.name}"
            }
        }
    }

    fun readWorkMetadata(workDir: UniFile): AudioDownloadedWork? {
        val file = workDir.findFile(AudioDownloadNaming.WORK_METADATA_FILE)?.takeIf { it.isFile } ?: return null
        return runCatching {
            file.openInputStream().use { input ->
                val text = input.readBytes().toString(Charsets.UTF_8)
                json.decodeFromString<AudioDownloadedWork>(text)
            }
        }.getOrNull()
    }

    fun deleteRelativeFile(workDir: UniFile, relativePath: String): Boolean {
        val file = resolveRelativeFile(workDir, relativePath) ?: return false
        val deleted = file.delete()
        val parentPath = relativePath.substringBeforeLast('/', "")
        if (parentPath.isNotEmpty()) {
            deleteEmptyParents(workDir, parentPath)
        }
        return deleted
    }

    companion object {
        const val ASMR_DIR_NAME = AudioDownloadNaming.ASMR_DIR_NAME
    }
}

fun AudioDownloadProvider.workDirName(work: Work): String =
    AudioDownloadNaming.workDirName(work, disallowNonAsciiProvider())

fun AudioDownloadProvider.buildTrackFileName(trackTitle: String, formatExtension: String): String =
    AudioDownloadNaming.buildTrackFileName(trackTitle, formatExtension, disallowNonAsciiProvider())

fun AudioDownloadProvider.buildSubtitleFileName(trackFileName: String, subtitleExtension: String): String =
    AudioDownloadNaming.buildSubtitleFileName(trackFileName, subtitleExtension)

fun AudioDownloadProvider.relativePathFor(folderPath: String, fileName: String): String =
    AudioDownloadNaming.relativePathFor(folderPath, fileName, disallowNonAsciiProvider())

fun AudioDownloadProvider.tmpFileName(finalFileName: String): String =
    AudioDownloadNaming.tmpFileName(finalFileName)

fun AudioDownloadProvider.saveCover(workDir: UniFile, bytes: ByteArray, extension: String = "jpg"): String? {
    if (bytes.isEmpty()) return null
    val cleanExt = extension.trim().lowercase().trimStart('.')
        .takeIf { it in AudioDownloadNaming.COVER_EXTENSIONS }
        ?: "jpg"
    val fileName = "${AudioDownloadNaming.COVER_BASE_NAME}.$cleanExt"
    val temp = runCatching { findOrCreateFile(workDir, tmpFileName(fileName)) }.getOrNull() ?: return null
    return try {
        temp.openOutputStream().use { output ->
            output.write(bytes)
            output.flush()
        }
        promoteTempFile(workDir, temp, fileName)
        fileName
    } catch (e: Exception) {
        temp.delete()
        logcat(LogPriority.WARN, e) { "Failed to save cover in ${workDir.name}" }
        null
    }
}

fun AudioDownloadProvider.findCoverFile(workDir: UniFile, coverFileName: String?): UniFile? {
    if (!coverFileName.isNullOrBlank()) {
        workDir.findFile(coverFileName)?.takeIf { it.isFile }?.let { return it }
    }
    for (ext in AudioDownloadNaming.COVER_EXTENSIONS) {
        workDir.findFile("${AudioDownloadNaming.COVER_BASE_NAME}.$ext")?.takeIf { it.isFile }?.let { return it }
    }
    return null
}

fun AudioDownloadProvider.deleteEmptyParents(workDir: UniFile, folderPath: String) {
    val segments = AudioDownloadNaming.sanitizeFolderSegments(folderPath, disallowNonAsciiProvider())
    for (depth in segments.size downTo 1) {
        val subPath = segments.take(depth).joinToString("/")
        val dir = resolveFolder(workDir, subPath, createIfMissing = false) ?: continue
        val children = dir.listFiles()
        if (children != null && children.isEmpty()) {
            dir.delete()
        } else {
            break
        }
    }
}

fun AudioDownloadProvider.deleteWorkDirectory(dirName: String): Boolean {
    val dir = findWorkDir(dirName) ?: return false
    return dir.delete()
}

fun AudioDownloadProvider.availableSpaceBytes(): Long {
    val dir = getAsmrRootDir(createIfMissing = false) ?: return -1L
    return DiskUtil.getAvailableStorageSpace(dir)
}
