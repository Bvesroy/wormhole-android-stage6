package wormhole.core.transfer.files

import wormhole.core.transfer.api.DestinationResolver
import wormhole.core.transfer.api.TransferDestination
import wormhole.core.transfer.api.TransferEntry
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferSource
import wormhole.core.transfer.validation.PathSafety
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** JVM filesystem implementations of the transfer platform interfaces. */

class FileSource(private val file: File, override val displayName: String = file.name) : TransferSource {
    override val size: Long get() = file.length()
    override fun open(): InputStream {
        if (!file.isFile) throw TransferError.SourceUnavailable(file.path)
        return file.inputStream()
    }
}

/**
 * Writes to a sibling temp file and publishes by atomic rename only after
 * [publish] is called by the streaming engine (i.e. after verification).
 */
class FileDestination(
    private val finalFile: File,
    override val displayName: String = finalFile.name,
    private val policy: ConflictPolicy = ConflictPolicy.REFUSE,
) : TransferDestination {
    enum class ConflictPolicy { REFUSE, REPLACE, UNIQUE }

    private var temp: File? = null
    private var target: File = finalFile

    init {
        target = when (policy) {
            ConflictPolicy.REFUSE -> if (finalFile.exists()) throw TransferError.DestinationConflict(finalFile.name) else finalFile
            ConflictPolicy.REPLACE -> finalFile
            ConflictPolicy.UNIQUE -> uniqueFile(finalFile)
        }
        val parent = target.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs()) throw TransferError.DestinationUnavailable(parent.path)
        temp = File.createTempFile(".${target.name}.", ".wormhole-tmp", parent)
    }

    override fun open(): OutputStream = temp!!.outputStream()

    override fun publish() {
        val t = temp ?: return
        if (target.exists() && policy == ConflictPolicy.REPLACE && !target.delete()) {
            throw TransferError.DestinationConflict(target.name)
        }
        if (!t.renameTo(target)) {
            throw TransferError.DestinationUnavailable("cannot publish ${target.name}")
        }
        temp = null
    }

    override fun discard() {
        temp?.delete()
        temp = null
    }

    private fun uniqueFile(original: File): File {
        if (!original.exists()) return original
        val name = original.nameWithoutExtension
        val ext = original.extension.takeIf { it.isNotEmpty() }?.let { ".$it" } ?: ""
        var i = 1
        while (true) {
            val candidate = File(original.parentFile, "$name ($i)$ext")
            if (!candidate.exists()) return candidate
            i++
        }
    }
}

/** Resolves peer-supplied relative paths under a local root with containment checks. */
class FileSystemDestinationResolver(
    private val root: File,
    private val limits: PathSafety.Limits = PathSafety.Limits(),
    private val conflictPolicy: FileDestination.ConflictPolicy = FileDestination.ConflictPolicy.REFUSE,
) : DestinationResolver {
    init {
        if (!root.exists() && !root.mkdirs()) throw TransferError.DestinationUnavailable(root.path)
    }

    override fun resolve(relativePath: String, expectedSize: Long): TransferDestination {
        val safe = PathSafety.validateRelativePath(relativePath, limits)
        val target = File(root, safe)
        PathSafety.ensureContained(root, target)
        PathSafety.ensureNoSymlinkEscape(root, safe)
        return FileDestination(target, safe, conflictPolicy)
    }

    override fun validateStructure(entries: List<TransferEntry>) {
        PathSafety.validateStructure(entries.map { it.path to it.size }, limits)
    }

    override fun localRoot(): File = root.canonicalFile
}
