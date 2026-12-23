package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.domain.storage.service.LocalSourceDirectoryEntryState
import tachiyomi.domain.storage.service.StorageManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

class LocalSourceFileSystem(
    private val storageManager: StorageManager,
) {

    @Volatile
    private var directTreeListing: DirectTreeListing? = null

    data class DirectorySnapshot(
        val directory: UniFile?,
        val files: List<UniFile>,
        val isAccessible: Boolean,
        val isConfirmedEmpty: Boolean = false,
    ) {
        val lastModified: Long
            get() = if (isAccessible) directory?.lastModified() ?: -1L else -1L
    }

    fun getBaseDirectory(): UniFile? {
        return storageManager.getDirectLocalSourceDirectory()
            ?: storageManager.getLocalSourceDirectory()
    }

    fun getBaseDirectoryIdentityUri(): String? {
        return storageManager.getLocalSourceDirectory()?.uri?.toString()
            ?: getBaseDirectory()?.uri?.toString()
    }

    fun getCachedBaseDirectoryIdentityUri(): String? = storageManager.getCachedLocalSourceDirectoryIdentity()

    val storageChanges get() = storageManager.changes

    fun refreshBaseDirectoryMetadata() {
        storageManager.refreshLocalSourceDirectoryMetadata()
    }

    fun createMangaDirectoryEntryStateLookup(): (String) -> LocalSourceDirectoryEntryState {
        return storageManager.createLocalSourceDirectoryEntryStateLookup()
    }

    fun createChapterEntryStateLookup(directory: UniFile): (String) -> LocalSourceDirectoryEntryState =
        storageManager.createLocalSourceChildStateLookup(directory)

    fun getFilesInBaseDirectory(): List<UniFile> {
        return getBaseDirectorySnapshot().files
    }

    /** Keeps a failed directory read distinct from a valid, empty local library. */
    fun getBaseDirectorySnapshot(prefetchChildren: Boolean = true): DirectorySnapshot {
        val directory = getBaseDirectory()
            ?: return DirectorySnapshot(null, emptyList(), isAccessible = false)
        return readDirectorySnapshot(directory, prefetchDirectChildren = prefetchChildren)
    }

    fun getMangaDirectory(name: String): UniFile? {
        return getBaseDirectory()
            ?.findFile(name)
            ?.takeIf { it.isDirectory }
    }

    fun invalidateDirectTreeListing() {
        directTreeListing = null
    }

    /**
     * Resolves the existence state of a slash-delimited relative path beneath [baseDir],
     * preserving [LocalSourceDirectoryEntryState.UNKNOWN] on transient provider errors.
     */
    fun resolveRelativeEntryState(baseDir: UniFile, relativePath: String): LocalSourceDirectoryEntryState {
        val segments = relativePath.trim().replace('\\', '/').trim('/').split('/')
            .filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) {
            return LocalSourceDirectoryEntryState.MISSING
        }
        val directBase = runCatching { baseDir.filePath }.getOrNull()?.let(::File)
        if (directBase != null) {
            return runCatching {
                var target = directBase
                for (segment in segments) {
                    target = File(target, segment)
                }
                if (target.exists()) {
                    LocalSourceDirectoryEntryState.EXISTS
                } else {
                    LocalSourceDirectoryEntryState.MISSING
                }
            }.getOrDefault(LocalSourceDirectoryEntryState.UNKNOWN)
        }
        var current: UniFile = baseDir
        for ((index, segment) in segments.withIndex()) {
            val state = runCatching { createChapterEntryStateLookup(current)(segment) }
                .getOrDefault(LocalSourceDirectoryEntryState.UNKNOWN)
            when (state) {
                LocalSourceDirectoryEntryState.MISSING -> return LocalSourceDirectoryEntryState.MISSING
                LocalSourceDirectoryEntryState.UNKNOWN -> return LocalSourceDirectoryEntryState.UNKNOWN
                LocalSourceDirectoryEntryState.EXISTS -> {
                    if (index == segments.lastIndex) return LocalSourceDirectoryEntryState.EXISTS
                    current = runCatching { current.findFile(segment) }.getOrNull()
                        ?: return LocalSourceDirectoryEntryState.UNKNOWN
                }
            }
        }
        return LocalSourceDirectoryEntryState.MISSING
    }

    /**
     * Resolves a slash-delimited relative path (2-tier or 3-tier, e.g. `Series/001.cbz`) beneath [baseDir].
     * Rejects `.` / `..` segments to prevent path traversal.
     */
    fun resolveRelativeFile(baseDir: UniFile, relativePath: String): UniFile? {
        val segments = relativePath.trim().replace('\\', '/').trim('/').split('/')
            .filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        var current: UniFile = baseDir
        for (segment in segments) {
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    fun getRelativeDirectory(relativePath: String): UniFile? {
        val base = getBaseDirectory() ?: return null
        return resolveRelativeFile(base, relativePath)?.takeIf { it.isDirectory }
    }

    fun getMangaDirectorySnapshot(name: String): DirectorySnapshot {
        val directory = getMangaDirectory(name)
            ?: return DirectorySnapshot(null, emptyList(), isAccessible = false)
        return readDirectorySnapshot(directory)
    }

    fun getFilesInMangaDirectory(name: String): List<UniFile> {
        return getMangaDirectorySnapshot(name).files
    }

    fun getFilesInDirectory(directory: UniFile): List<UniFile> {
        return getDirectorySnapshot(directory).files
    }

    fun getDirectorySnapshot(directory: UniFile, fresh: Boolean = false): DirectorySnapshot =
        readDirectorySnapshot(directory, usePrefetchedDirectChildren = !fresh)

    /** Reads one directory directly instead of reusing the full-library prefetch tree. */
    fun getFreshFilesInDirectory(directory: UniFile): List<UniFile> {
        return readDirectorySnapshot(directory).files
    }

    private fun readDirectorySnapshot(
        directory: UniFile,
        prefetchDirectChildren: Boolean = false,
        usePrefetchedDirectChildren: Boolean = false,
    ): DirectorySnapshot {
        return runCatching {
            if (!directory.exists() || !directory.isDirectory) {
                return@runCatching DirectorySnapshot(directory, emptyList(), isAccessible = false)
            }

            val directPath = runCatching { directory.filePath }.getOrNull()?.let(::File)
            val rawFiles = if (directPath != null) {
                when {
                    prefetchDirectChildren -> readDirectTree(directPath)?.also { directTreeListing = it }
                        ?.childrenByParentPath
                        ?.get(directPath.absolutePath)
                    usePrefetchedDirectChildren ->
                        directTreeListing
                            ?.takeIf { directPath.absolutePath.startsWith(it.basePath + File.separator) }
                            ?.childrenByParentPath
                            ?.get(directPath.absolutePath)
                            ?: readDirectDirectory(directPath)
                    else -> readDirectDirectory(directPath)
                }
            } else {
                directory.listFiles()?.toList()
            } ?: return@runCatching DirectorySnapshot(directory, emptyList(), isAccessible = false)

            val files = rawFiles.filter { entry ->
                runCatching { !entry.name.isNullOrBlank() }.getOrDefault(false)
            }

            DirectorySnapshot(directory, files, isAccessible = true)
        }.getOrElse {
            DirectorySnapshot(directory, emptyList(), isAccessible = false)
        }
    }

    /**
     * Java's File.listFiles() aborts the process when a filesystem entry has malformed UTF-8.
     * Read raw null-delimited paths through Android's bundled find tool and drop only malformed
     * entries before constructing File/UniFile objects.
     */
    private fun readDirectTree(baseDirectory: File): DirectTreeListing? {
        val paths = runFind(baseDirectory, maxDepth = 3)
            ?: readDirectPathsFallback(baseDirectory, maxDepth = 3)
            ?: return null
        return DirectTreeListing(
            basePath = baseDirectory.absolutePath,
            childrenByParentPath = directTreeChildrenByParent(baseDirectory, paths),
        )
    }

    private fun readDirectDirectory(directory: File): List<UniFile>? {
        val paths = runFind(directory, maxDepth = 1)
            ?: readDirectPathsFallback(directory, maxDepth = 1)
            ?: return null
        return paths.mapNotNull { path -> runCatching { UniFile.fromFile(File(path)) }.getOrNull() }
    }

    private fun runFind(directory: File, maxDepth: Int): List<String>? {
        return runCatching {
            val process = ProcessBuilder(
                "/system/bin/find",
                directory.absolutePath,
                "-mindepth",
                "1",
                "-maxdepth",
                maxDepth.toString(),
                "-print0",
            ).start()
            // Drain stderr concurrently so warnings about unreadable/emoji entries cannot fill
            // the pipe buffer and deadlock find while stdout is being read.
            val stderrDrain = thread(start = true, isDaemon = true, name = "local-find-stderr") {
                runCatching { process.errorStream.use { it.readBytes() } }
            }
            val output = process.inputStream.use { it.readBytes() }
            stderrDrain.join()
            val exitCode = process.waitFor()
            resolveFindPaths(exitCode, output)
        }.getOrNull()
    }

    private data class DirectTreeListing(
        val basePath: String,
        val childrenByParentPath: Map<String, List<UniFile>>,
    )
}

internal fun directTreeChildrenByParent(
    baseDirectory: File,
    paths: List<String>,
): Map<String, List<UniFile>> {
    val rootPath = baseDirectory.absolutePath
    return paths
        .asSequence()
        .map(::File)
        .filter { file -> file.absolutePath.startsWith(rootPath + File.separator) }
        .mapNotNull { file ->
            val parentPath = file.parentFile?.absolutePath ?: return@mapNotNull null
            UniFile.fromFile(file)?.let { parentPath to it }
        }
        .groupBy(keySelector = { it.first }, valueTransform = { it.second })
        .toMutableMap()
        .apply { putIfAbsent(rootPath, emptyList()) }
}

internal data class DecodedPaths(
    val paths: List<String>,
    val malformedCount: Int,
)

internal fun decodeNullSeparatedUtf8Paths(bytes: ByteArray): DecodedPaths {
    val paths = mutableListOf<String>()
    var malformedCount = 0
    var start = 0
    for (index in bytes.indices) {
        if (bytes[index] != 0.toByte()) continue
        if (index > start) {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            runCatching {
                decoder.decode(ByteBuffer.wrap(bytes, start, index - start)).toString()
            }.onSuccess(paths::add)
                .onFailure { malformedCount++ }
        }
        start = index + 1
    }
    return DecodedPaths(paths, malformedCount)
}

/**
 * Keeps valid stdout paths even when `find` exits non-zero because one individual entry
 * (for example an unreadable or unstatable emoji/0B filename on older Android storage)
 * produced a warning. Only a non-zero exit with zero emitted entries is treated as a failed scan.
 */
internal fun resolveFindPaths(exitCode: Int, stdoutBytes: ByteArray): List<String>? {
    val decoded = decodeNullSeparatedUtf8Paths(stdoutBytes)
    if (exitCode == 0) return decoded.paths
    return if (decoded.paths.isNotEmpty() || decoded.malformedCount > 0) {
        decoded.paths
    } else {
        null
    }
}

/**
 * Fallback direct-directory walker for devices whose `/system/bin/find` fails or lacks flags.
 * Isolates per-entry errors so a single unreadable/corrupt filename cannot fail the whole library.
 */
internal fun readDirectPathsFallback(directory: File, maxDepth: Int): List<String>? {
    if (!directory.isDirectory || !directory.canRead()) return null
    val results = mutableListOf<String>()
    fun walk(dir: Path, depth: Int): Boolean {
        return runCatching {
            Files.newDirectoryStream(dir).use { stream ->
                val iterator = stream.iterator()
                while (true) {
                    val hasNext = runCatching { iterator.hasNext() }.getOrDefault(false)
                    if (!hasNext) break
                    val child = runCatching { iterator.next() }.getOrNull() ?: continue
                    val childPath = runCatching { child.toAbsolutePath().toString() }.getOrNull() ?: continue
                    results += childPath
                    if (depth < maxDepth && runCatching { Files.isDirectory(child) }.getOrDefault(false)) {
                        walk(child, depth + 1)
                    }
                }
            }
            true
        }.getOrDefault(false)
    }
    return if (walk(directory.toPath(), depth = 1)) results else null
}
