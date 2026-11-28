package wormhole.core.transfer.platform

import wormhole.core.transfer.api.TransferDestination
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferSource
import java.io.InputStream
import java.io.OutputStream

/**
 * Platform-neutral storage port. The Android implementation maps these to
 * ContentResolver / DocumentsContract without ever converting a content://
 * URI into a filesystem path (see TRANSFER/ANDROID_STORAGE_INTEGRATION.md and
 * notes5/team_e/E2_streaming_uri.md).
 */
interface StoragePort {
    /** Open a read stream for a user-selected document. */
    fun openInput(document: DocumentRef): InputStream
    /** Create a document, returning a writable stream; must not overwrite silently. */
    fun openOutput(parent: DocumentRef, displayName: String, policy: ConflictPolicy): DocumentRef
    /** Open a writable stream for an existing (possibly staged) document. */
    fun openWritable(document: DocumentRef): OutputStream
    /** Rename/publish a staged document; returns a possibly NEW URI. */
    fun publish(staged: DocumentRef, finalName: String): DocumentRef
    /** Delete a staged document on failure/cancel. */
    fun discard(document: DocumentRef)
    /** Query display name and size (-1 when unknown). */
    fun metadata(document: DocumentRef): DocumentMetadata
    /** Whether the provider can rename (FLAG_SUPPORTS_RENAME). */
    fun supportsRename(document: DocumentRef): Boolean
    /** Free bytes available on the staging volume, or null when unknown. */
    fun allocatableBytes(): Long?
}

data class DocumentRef(val uri: String)
data class DocumentMetadata(val displayName: String, val size: Long)
enum class ConflictPolicy { REFUSE, UNIQUE_SUFFIX, REPLACE_IF_DELETABLE }

/** JVM in-memory implementation used for tests and as a reference Android binding shape. */
class InMemoryStoragePort : StoragePort {
    private val docs = LinkedHashMap<String, ByteArray>()
    private var counter = 0

    override fun openInput(document: DocumentRef): InputStream =
        docs[document.uri]?.let { java.io.ByteArrayInputStream(it) }
            ?: throw TransferError.SourceUnavailable(document.uri)

    override fun openOutput(parent: DocumentRef, displayName: String, policy: ConflictPolicy): DocumentRef {
        var name = displayName
        if (docs.containsKey("$parent/$name")) {
            when (policy) {
                ConflictPolicy.REFUSE -> throw TransferError.DestinationConflict(name)
                ConflictPolicy.REPLACE_IF_DELETABLE -> docs.remove("$parent/$name")
                ConflictPolicy.UNIQUE_SUFFIX -> {
                    var i = 1
                    while (docs.containsKey("$parent/$name ($i)")) i++
                    name = "$name ($i)"
                }
            }
        }
        val uri = "$parent/$name"
        docs[uri] = ByteArray(0)
        return DocumentRef(uri)
    }

    override fun openWritable(document: DocumentRef): OutputStream = outputStream(document)

    /** In-memory streams are replaced atomically by the writer; publish is a no-op. */
    override fun publish(staged: DocumentRef, finalName: String): DocumentRef = staged
    override fun discard(document: DocumentRef) { docs.remove(document.uri) }
    override fun metadata(document: DocumentRef): DocumentMetadata {
        val data = docs[document.uri] ?: throw TransferError.DestinationUnavailable(document.uri)
        return DocumentMetadata(document.uri.substringAfterLast('/'), data.size.toLong())
    }
    override fun supportsRename(document: DocumentRef) = true
    override fun allocatableBytes(): Long? = null

    fun outputStream(document: DocumentRef): OutputStream = object : OutputStream() {
        private val buf = java.io.ByteArrayOutputStream()
        override fun write(b: Int) { buf.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { buf.write(b, off, len) }
        override fun close() { docs[document.uri] = buf.toByteArray() }
    }

    fun bytes(document: DocumentRef): ByteArray = docs[document.uri] ?: ByteArray(0)
}

/** TransferSource backed by a platform document reference. */
class DocumentSource(
    private val port: StoragePort,
    private val ref: DocumentRef,
    override val displayName: String = port.metadata(ref).displayName,
) : TransferSource {
    override val size: Long get() = port.metadata(ref).size
    override fun open(): InputStream = port.openInput(ref)
}

/** TransferDestination that stages then publishes through the StoragePort. */
class DocumentDestination(
    private val port: StoragePort,
    private val parent: DocumentRef,
    override val displayName: String,
    private val policy: ConflictPolicy = ConflictPolicy.REFUSE,
) : TransferDestination {
    private var staged: DocumentRef? = null
    override fun open(): OutputStream {
        staged = port.openOutput(parent, ".$displayName.wormhole-tmp", policy)
        return port.openWritable(staged!!)
    }
    override fun publish() {
        val s = staged ?: return
        staged = port.publish(s, displayName)
    }
    override fun discard() { staged?.let { port.discard(it) }; staged = null }
}
