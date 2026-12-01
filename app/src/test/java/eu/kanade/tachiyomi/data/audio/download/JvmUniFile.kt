package eu.kanade.tachiyomi.data.audio.download

import android.net.Uri
import com.hippo.unifile.UniFile
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Creates a pure-JVM [UniFile] backed by a real [java.io.File] without subclassing [UniFile] in
 * `com.hippo.unifile` or touching static mocks.
 */
internal fun jvmUniFile(initialFile: File): UniFile {
    var backing = initialFile
    val cachedUri = mockk<Uri>(relaxed = true)
    every { cachedUri.path } answers { backing.absolutePath }
    every { cachedUri.scheme } returns "file"
    val uniFile = mockk<UniFile>(relaxed = true)
    every { uniFile.name } answers { backing.name }
    every { uniFile.filePath } answers { backing.absolutePath }
    every { uniFile.isDirectory } answers { backing.isDirectory }
    every { uniFile.isFile } answers { backing.isFile }
    every { uniFile.exists() } answers { backing.exists() }
    every { uniFile.length() } answers { if (backing.isFile) backing.length() else -1L }
    every { uniFile.lastModified() } answers { backing.lastModified() }
    every { uniFile.canRead() } answers { backing.canRead() }
    every { uniFile.canWrite() } answers { backing.canWrite() }
    every { uniFile.uri } returns cachedUri
    every { uniFile.createDirectory(any()) } answers {
        val displayName = firstArg<String>()
        if (displayName.isBlank()) {
            null
        } else {
            val target = File(backing, displayName)
            if ((target.exists() || target.mkdirs()) && target.isDirectory) jvmUniFile(target) else null
        }
    }
    every { uniFile.createFile(any()) } answers {
        val displayName = firstArg<String>()
        if (displayName.isBlank()) {
            null
        } else {
            val target = File(backing, displayName)
            target.parentFile?.mkdirs()
            if (target.exists() || target.createNewFile()) jvmUniFile(target) else null
        }
    }
    every { uniFile.findFile(any()) } answers {
        val displayName = firstArg<String>()
        if (displayName.isBlank()) {
            null
        } else {
            val child = File(backing, displayName)
            if (child.exists()) jvmUniFile(child) else null
        }
    }
    every { uniFile.listFiles() } answers {
        backing.listFiles()?.map(::jvmUniFile)?.toTypedArray()
    }
    every { uniFile.delete() } answers { backing.deleteRecursively() }
    every { uniFile.renameTo(any()) } answers {
        val displayName = firstArg<String>()
        val target = File(backing.parentFile, displayName)
        val ok = backing.renameTo(target)
        if (ok) backing = target
        ok
    }
    every { uniFile.openOutputStream() } answers { FileOutputStream(backing, false) }
    every { uniFile.openOutputStream(any()) } answers { FileOutputStream(backing, firstArg()) }
    every { uniFile.openInputStream() } answers { FileInputStream(backing) }
    return uniFile
}
