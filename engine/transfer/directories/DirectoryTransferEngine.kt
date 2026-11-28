package wormhole.core.transfer.directories

import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferSource
import wormhole.core.transfer.lifecycle.TransferController
import wormhole.core.transfer.streaming.StreamingEngine
import wormhole.core.transfer.validation.PathSafety
import wormhole.core.transit.api.TransitConnection
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Directory transfer uses the original protocol's streamed ZIP representation
 * (`mode: zipfile/deflated`) over a single transit byte stream.
 *
 * Sender does two passes: (1) count compressed bytes to fill `zipsize`,
 * (2) stream the ZIP through [StreamingEngine]. Receiver spools the ZIP to a
 * temp file, validates every entry path, and extracts incrementally.
 */
object DirectoryTransferEngine {
    data class TreeEntry(val source: TransferSource, val relativePath: String, val isDirectory: Boolean)

    data class OfferMetadata(val zipsize: Long, val numbytes: Long, val numfiles: Int)

    /** Collect and validate a local directory tree into safe relative entries. */
    fun collect(root: File, limits: PathSafety.Limits = PathSafety.Limits()): List<TreeEntry> {
        if (!root.exists() || !root.isDirectory) throw TransferError.SourceUnavailable("not a directory")
        val canonical = root.canonicalFile
        val out = ArrayList<TreeEntry>()
        fun walk(dir: File, prefix: String, depth: Int) {
            if (depth > limits.maxNesting) throw TransferError.ResourceLimitExceeded("nesting")
            if (out.size > limits.maxFiles) throw TransferError.ResourceLimitExceeded("too many entries")
            val children = dir.listFiles() ?: throw TransferError.SourceUnavailable("unreadable directory")
            children.sortBy { it.name }
            for (child in children) {
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                PathSafety.validateRelativePath(rel, limits)
                if (child.isDirectory) {
                    out.add(TreeEntry(object : TransferSource {
                        override val displayName = child.name
                        override val size = 0L
                        override fun open(): java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))
                    }, rel + "/", true))
                    walk(child, rel, depth + 1)
                } else if (child.isFile) {
                    val target = File(canonical, rel)
                    if (!target.canonicalFile.path.startsWith(canonical.path + File.separator)) continue
                    out.add(TreeEntry(object : TransferSource {
                        override val displayName = child.name
                        override val size: Long = child.length()
                        override fun open() = child.inputStream()
                    }, rel, false))
                }
                // symlinks are neither isDirectory nor isFile after canonicalization; skip
            }
        }
        walk(root, "", 0)
        return out
    }

    fun metadata(entries: List<TreeEntry>): OfferMetadata {
        var numbytes = 0L
        var files = 0
        for (e in entries) if (!e.isDirectory) { numbytes = Math.addExact(numbytes, e.source.size); files++ }
        val zipsize = writeZip(entries, CountingOutputStream()) ?: 0L
        return OfferMetadata(zipsize, numbytes, files)
    }

    /** Sender: stream the ZIP into transit records via StreamingEngine. */
    suspend fun sendZip(
        entries: List<TreeEntry>,
        connection: TransitConnection,
        controller: TransferController,
        config: StreamingEngine.Config = StreamingEngine.Config(),
    ): StreamingEngine.StreamResult {
        val zipBytes = object : TransferSource {
            override val displayName = "directory.zip"
            override val size = metadata(entries).zipsize
            override fun open(): java.io.InputStream = ZipInputStreamAdapter(entries)
        }
        return StreamingEngine.send(zipBytes, connection, controller, config)
    }

    /** Receiver: read transit records to a spooled ZIP then extract safely. */
    suspend fun receiveZip(
        destinationRoot: File,
        expectedZipsize: Long,
        connection: TransitConnection,
        controller: TransferController,
        config: StreamingEngine.Config = StreamingEngine.Config(),
        limits: PathSafety.Limits = PathSafety.Limits(),
    ): StreamingEngine.StreamResult {
        val tmp = File.createTempFile("wormhole-dir-", ".zip")
        try {
            val dest = object : wormhole.core.transfer.api.TransferDestination {
                override val displayName = "directory.zip"
                override fun open(): OutputStream = tmp.outputStream()
                override fun publish() {}
                override fun discard() { tmp.delete() }
            }
            val result = StreamingEngine.receive(dest, expectedZipsize, connection, controller, config)
            extract(tmp, destinationRoot, limits)
            return result
        } finally {
            tmp.delete()
        }
    }

    /** ZIP extraction with strict containment and resource limits. */
    fun extract(zipFile: File, root: File, limits: PathSafety.Limits = PathSafety.Limits()) {
        val canonicalRoot = root.canonicalFile
        if (!canonicalRoot.exists() && !canonicalRoot.mkdirs()) throw TransferError.DestinationUnavailable("cannot create root")
        var count = 0
        var total = 0L
        ZipInputStream(zipFile.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory) {
                    val dir = safeTarget(canonicalRoot, name.removeSuffix("/"), limits)
                    if (!dir.exists() && !dir.mkdirs()) throw TransferError.DestinationUnavailable("cannot create dir: $name")
                    zis.closeEntry()
                    continue
                }
                count++
                if (count > limits.maxFiles) throw TransferError.ResourceLimitExceeded("too many zip entries")
                if (entry.size > limits.maxTotalBytes - total) throw TransferError.ResourceLimitExceeded("zip total size")
                val target = safeTarget(canonicalRoot, name, limits)
                PathSafety.ensureNoSymlinkEscape(canonicalRoot, name)
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, ".${target.name}.wormhole-tmp")
                temp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = zis.read(buf)
                        if (n < 0) break
                        if (n > 0) out.write(buf, 0, n)
                        total += n
                    }
                }
                if (target.exists() && !target.delete()) throw TransferError.DestinationConflict(name)
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw TransferError.DestinationUnavailable("cannot publish: $name")
                }
                zis.closeEntry()
            }
        }
    }

    private fun safeTarget(root: File, relative: String, limits: PathSafety.Limits): File {
        val safe = PathSafety.validateRelativePath(relative, limits)
        val target = File(root, safe)
        PathSafety.ensureContained(root, target)
        return target
    }

    /**
     * Write entries into a sink. Upstream uses zipstream-ng(sized=True) which
     * emits STORED entries (despite the `zipfile/deflated` label); to remain
     * wire-compatible we use STORED with size+CRC in the local header, which
     * Python's zipfile reads identically to upstream's data-descriptor form.
     */
    private fun writeZip(entries: List<TreeEntry>, out: OutputStream): Long? {
        ZipOutputStream(out).use { zos ->
            for (e in entries) {
                val name = if (e.isDirectory) e.relativePath.removeSuffix("/") + "/" else e.relativePath
                val entry = ZipEntry(name)
                if (!e.isDirectory) {
                    entry.method = ZipEntry.STORED
                    entry.size = e.source.size
                    entry.compressedSize = e.source.size
                    val crc = java.util.zip.CRC32()
                    e.source.open().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) { val n = input.read(buf); if (n < 0) break; if (n > 0) crc.update(buf, 0, n) }
                    }
                    entry.crc = crc.value
                } else {
                    entry.method = ZipEntry.STORED
                    entry.size = 0L
                    entry.compressedSize = 0L
                    entry.crc = 0
                }
                zos.putNextEntry(entry)
                if (!e.isDirectory) {
                    e.source.open().use { input -> input.copyTo(zos, 64 * 1024) }
                }
                zos.closeEntry()
            }
        }
        return (out as? CountingOutputStream)?.count
    }

    private class CountingOutputStream : FilterOutputStream(OutputStream.nullOutputStream()) {
        var count = 0L
            private set
        override fun write(b: Int) { count++; out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { count += len; out.write(b, off, len) }
    }

    /**
     * Bounded-memory ZIP producer: a ZipOutputStream writes into a fixed-size
     * pipe on a producer thread while the streaming engine drains it. The ZIP
     * is never materialized in memory.
     */
    private class ZipInputStreamAdapter(
        private val entries: List<TreeEntry>,
        pipeSize: Int = 256 * 1024,
    ) : java.io.InputStream() {
        private val sink = java.io.PipedInputStream(pipeSize)
        private val source = java.io.PipedOutputStream(sink)
        private val producer = Thread {
            try { writeZip(entries, source) } catch (_: Throwable) {} finally { source.close() }
        }.apply { isDaemon = true; start() }

        override fun read(): Int = sink.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = sink.read(b, off, len)
        override fun close() {
            sink.close()
            try { source.close() } catch (_: Throwable) {}
            producer.interrupt()
        }
    }
}
