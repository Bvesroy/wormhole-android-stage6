package io.wormhole.android.platform.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.min

/**
 * Stage 6 SAF stream adapters — implements ANDROID/CONTRACTS.md §4 (SAF contract)
 * and ADR-002 (`ANDROID/ANDROID_ARCHITECTURE.md` §6).
 *
 * Ownership: Team C, agent C2. Exclusive file: `platform/storage/StreamSources.kt`.
 *
 * Invariants enforced here:
 *  1. `content://` URIs are opaque handles. This file NEVER calls `Uri.getPath()`,
 *     never converts a URI to a filesystem path, and never opens a `File`.
 *  2. Every read/write uses a fixed 64 KiB buffer. No adapter accumulates the
 *     file in memory: the largest allocation is [BUFFER_SIZE] bytes, reused for
 *     the lifetime of one stream. `TextSource` is the sole in-memory source and
 *     is documented as such (callers must only pass small text payloads).
 *  3. Streams are closed deterministically via `use { }`, even on error paths.
 *  4. Progress is reported as `(bytesTransferred, bytesTotal)` after each chunk;
 *     `bytesTotal` is `-1` when the provider does not expose a size.
 *  5. Errors are typed ([StorageFailure]) so the coordinator can map them to the
 *     frozen `FailureCategory` values (`URI_REVOKED`, `INSUFFICIENT_SPACE`,
 *     `STORAGE`, `PERMISSION`) without scraping exception messages.
 *  6. No secrets in diagnostics: [describe failure] carries only a stable code
 *     plus an opaque category; URIs, names, and file contents are never logged.
 */

/** Fixed transfer chunk: CONTRACTS §4 line 81 (64 KiB bounded buffers). */
const val BUFFER_SIZE: Int = 64 * 1024

/** Sentinel total for sources whose size the provider does not expose. */
const val UNKNOWN_SIZE: Long = -1L

// ---------------------------------------------------------------------------
// Typed errors (CONTRACTS §1 FailureCategory mapping)
// ---------------------------------------------------------------------------

/**
 * Base type for every storage-side failure. Messages are deliberately generic
 * and never include a URI, path, display name, or any file content.
 */
sealed class StorageFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Stable, secret-free code suitable for a diagnostic log line. */
    abstract val code: String

    /** Provider revoked the URI grant (or the grant was never held). */
    class UriRevoked(cause: Throwable? = null) : StorageFailure(
        "URI permission is no longer valid; re-select the document.",
        cause,
    ) {
        override val code: String = "URI_REVOKED"
    }

    /** Destination provider cannot accept more data (OUT_OF_MEMORY / quota). */
    class InsufficientSpace(cause: Throwable? = null) : StorageFailure(
        "Not enough space on the destination provider.",
        cause,
    ) {
        override val code: String = "INSUFFICIENT_SPACE"
    }

    /** Provider is read-only or rejected the write. */
    class ReadOnlyProvider(cause: Throwable? = null) : StorageFailure(
        "Destination provider is read-only.",
        cause,
    ) {
        override val code: String = "READ_ONLY_PROVIDER"
    }

    /** Generic I/O failure (no secrets in the message). */
    class Io(cause: Throwable? = null) : StorageFailure(
        "Storage I/O operation failed.",
        cause,
    ) {
        override val code: String = "STORAGE_IO"
    }

    /** Input could not be interpreted (bad tree URI / unsafe name / bad range). */
    class InvalidInput(cause: Throwable? = null) : StorageFailure(
        "Storage input was rejected.",
        cause,
    ) {
        override val code: String = "INVALID_INPUT"
    }
}

/**
 * Secret-free diagnostic string. Use this in logs instead of [Throwable.toString]
 * on a [StorageFailure], whose cause may embed a URI supplied by the provider.
 */
fun describe(failure: StorageFailure): String = failure.code

// ---------------------------------------------------------------------------
// SafeName — pure JVM logic, no Android dependency, unit-testable
// ---------------------------------------------------------------------------

/**
 * Pure, deterministic display-name sanitizer. No Android classes, no I/O, no
 * clock: this object is directly unit-testable on the JVM.
 *
 * Guards, in order:
 *  1. Reject (rather than silently truncate) names containing control chars
 *     (including CR/LF/TAB and the C0/C1 ranges), commas, path separators, or
 *     NULL bytes — commas and newlines break CSV/log output and are therefore
 *     forbidden in safe display names (CONTRACTS §1 `displayName`).
 *  2. Reject traversal segments (`.`, `..`, absolute paths, Windows drive
 *     prefixes, backslash-separated parent hops) before any normalization.
 *  3. Collapse runs of whitespace and strip leading/trailing whitespace.
 *  4. Enforce a maximum length in Unicode code points (not UTF-16 chars) so a
 *     surrogate pair counts as one.
 *
 * Returns the sanitized name, or `null` when the input cannot be made safe.
 * `null` must be treated as "reject the item", never as "use the raw name".
 */
object SafeName {
    const val DEFAULT_MAX_LENGTH: Int = 128

    private const val MAX_BYTES_PER_NAME: Int = 512

    /**
     * Sanitize [raw] for display. Returns null on any rejected input.
     *
     * @param raw candidate display name (untrusted; may come from a provider).
     * @param maxLength maximum allowed length in code points.
     */
    fun sanitize(raw: String?, maxLength: Int = DEFAULT_MAX_LENGTH): String? {
        if (raw == null || maxLength <= 0) return null

        // 1. Control chars, commas, and backslashes are always rejected. A
        //    content-provider display name should never contain them; if it
        //    does, the provider output is untrusted and the item is dropped.
        val codePoints = raw.codePoints().toArray()
        if (codePoints.isEmpty()) return null
        var sawUnsafe = false
        var codePointCount = 0
        for (cp in codePoints) {
            codePointCount++
            if (isForbiddenCodePoint(cp)) {
                sawUnsafe = true
                break
            }
        }
        if (sawUnsafe || codePointCount > maxLength) return null

        // 2. Traversal guard. Runs before whitespace collapsing so that a
        //    crafted ".. / .." cannot be normalized into a traversal token.
        if (isTraversal(raw)) return null

        // 3. Normalize horizontal whitespace only (CR/LF/TAB were rejected).
        val collapsed = collapseHorizontalWhitespace(raw)
        if (collapsed.isEmpty()) return null

        // 4. Final length check after normalization, plus a byte cap so a
        //    pathological input cannot inflate log/DB rows.
        val finalLength = collapsed.codePointCount(0, collapsed.length)
        if (finalLength == 0 || finalLength > maxLength) return null
        if (collapsed.toByteArray(Charsets.UTF_8).size > MAX_BYTES_PER_NAME) return null

        return collapsed
    }

    /** True when [raw] looks like a path or a traversal attempt. Pure. */
    fun isTraversal(raw: String): Boolean {
        if (raw.isEmpty()) return false
        if (raw.startsWith('/') || raw.startsWith('\\')) return true
        if (raw.length >= 2 && raw[1] == ':') return true // Windows drive prefix "C:..."
        if (raw.contains("..")) return true // covers "..", "a/../b", "a\\..\\b"
        if (raw.contains('/') || raw.contains('\\')) return true // any path separator
        if (raw == ".") return true
        return false
    }

    /**
     * Validate a *relative* document-id prefix used to scope a tree query.
     * Accepts provider-style segment separators ('/') but rejects absolute
     * paths, drive prefixes, parent hops and control characters. Pure.
     */
    fun isValidRelativeRoot(value: String): Boolean {
        if (value.isEmpty()) return true
        if (value.startsWith('/') || value.startsWith('\\')) return false
        if (value.length >= 2 && value[1] == ':') return false
        if (value.contains("..")) return false
        if (value.any { it.code < 0x20 || it.code in 0x7F..0x9F || it == ',' || it == '\\' }) return false
        return true
    }

    private fun isForbiddenCodePoint(cp: Int): Boolean = when {
        cp == ','.code -> true
        cp == '\\'.code -> true
        cp == '/'.code -> true
        cp < 0x20 -> true // C0 controls, includes NUL/CR/LF/TAB
        cp in 0x7F..0x9F -> true // DEL + C1 controls
        else -> false
    }

    /** Collapse runs of spaces to one; strip ends. CR/LF/TAB never reach here. */
    private fun collapseHorizontalWhitespace(raw: String): String {
        val sb = StringBuilder(raw.length)
        var pendingSpace = false
        for (cp in raw.codePoints().toArray()) {
            if (cp == ' '.code) {
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }
}

// ---------------------------------------------------------------------------
// Stream contracts (shapes referenced by CONTRACTS §2 sendFiles/receiveFiles)
// ---------------------------------------------------------------------------

/**
 * A readable, size-known (or size-unknown) source of file bytes.
 *
 * Implementations MUST:
 *  - open a fresh stream on every [open] call (single-use is allowed if the
 *    underlying URI grant is single-use, but repeat calls must not alias state);
 *  - close the stream when the caller closes the returned [InputStream];
 *  - report progress via [onProgress] after each chunk that is handed out.
 */
interface StreamSource {
    /** Stable, safe display name (already passed through [SafeName]). */
    val displayName: String

    /** MIME type reported by the provider, or a generic fallback. */
    val mimeType: String

    /** Byte count as reported by the provider, or [UNKNOWN_SIZE]. */
    val size: Long

    /** Open a fresh bounded stream. Caller must close it. */
    fun open(onProgress: (bytes: Long, total: Long) -> Unit): InputStream
}

/**
 * A writable destination for file bytes.
 *
 * Implementations MUST open a fresh stream on [open], close it deterministically
 * on the caller's `close()`, and report progress per written chunk.
 */
interface StreamSink {
    /** Open a fresh bounded output stream. Caller must close it. */
    fun open(
        onProgress: (bytes: Long, total: Long) -> Unit,
        totalBytes: Long = UNKNOWN_SIZE,
    ): OutputStream
}

// ---------------------------------------------------------------------------
// Shared bounded wrappers
// ---------------------------------------------------------------------------

/**
 * Wraps an [InputStream] with a fixed-size read buffer and per-chunk progress.
 *
 * Memory bound: exactly one [BUFFER_SIZE] `ByteArray` per wrapper; the array is
 * allocated once and reused. `read(ByteArray, Int, Int)` is delegated to the
 * underlying stream, so no whole-file accumulation is possible.
 */
private class BoundedInputStream(
    private val delegate: InputStream,
    private val total: Long,
    private val onProgress: (bytes: Long, total: Long) -> Unit,
) : InputStream() {
    private val buffer = ByteArray(BUFFER_SIZE)
    private var transferred = 0L
    private var closed = false

    override fun read(): Int {
        val n = read(buffer, 0, 1)
        return if (n <= 0) -1 else buffer[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("stream closed")
        // Cap the caller's requested length to our single reusable buffer. A
        // caller asking for more than 64 KiB still never causes a larger alloc.
        val boundedLen = min(len, buffer.size)
        val n = delegate.read(b, off, boundedLen)
        if (n > 0) {
            transferred += n.toLong()
            onProgress(transferred, total)
        }
        return n
    }

    override fun available(): Int = if (closed) 0 else delegate.available()

    override fun close() {
        if (closed) return
        closed = true
        delegate.close()
    }
}

/**
 * Wraps an [OutputStream] with a fixed-size write buffer and per-chunk progress.
 * The buffer is allocated once per wrapper; writes larger than [BUFFER_SIZE]
 * are split into chunks so the underlying provider sees bounded writes.
 */
private class BoundedOutputStream(
    private val delegate: OutputStream,
    private val total: Long,
    private val onProgress: (bytes: Long, total: Long) -> Unit,
) : OutputStream() {
    private val buffer = ByteArray(BUFFER_SIZE)
    private var transferred = 0L
    private var closed = false

    override fun write(b: Int) {
        buffer[0] = b.toByte()
        write(buffer, 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (closed) throw IOException("stream closed")
        var written = 0
        while (written < len) {
            val chunk = min(len - written, buffer.size)
            System.arraycopy(b, off + written, buffer, 0, chunk)
            delegate.write(buffer, 0, chunk)
            written += chunk
            transferred += chunk.toLong()
            onProgress(transferred, total)
        }
    }

    override fun flush() {
        if (!closed) delegate.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            delegate.flush()
        } finally {
            delegate.close()
        }
    }
}

// ---------------------------------------------------------------------------
// Error translation — secret-free, no message scraping where possible
// ---------------------------------------------------------------------------

/**
 * Translate an exception from ContentResolver into a typed [StorageFailure].
 *
 * The original cause is retained for diagnostics but must never be logged with
 * its message (provider messages can embed URIs). Log [describe] instead.
 */
private fun translate(cause: Throwable): StorageFailure = when (cause) {
    is StorageFailure -> cause
    is java.io.FileNotFoundException -> StorageFailure.UriRevoked(cause)
    is SecurityException -> StorageFailure.UriRevoked(cause)
    is android.os.OperationCanceledException -> StorageFailure.UriRevoked(cause)
    is IOException -> {
        val message = cause.message.orEmpty()
        when {
            message.contains("ENOSPC", ignoreCase = true) ||
                message.contains("no space", ignoreCase = true) ||
                message.contains("OUT_OF_MEMORY", ignoreCase = true) ||
                message.contains("quota", ignoreCase = true) ->
                StorageFailure.InsufficientSpace(cause)
            message.contains("read-only", ignoreCase = true) ||
                message.contains("EROFS", ignoreCase = true) ||
                message.contains("read only", ignoreCase = true) ->
                StorageFailure.ReadOnlyProvider(cause)
            else -> StorageFailure.Io(cause)
        }
    }
    else -> StorageFailure.Io(cause)
}

// ---------------------------------------------------------------------------
// Public adapters
// ---------------------------------------------------------------------------

/**
 * Source backed by a single `content://` document URI (ACTION_OPEN_DOCUMENT,
 * ACTION_SEND, or ACTION_CREATE_DOCUMENT result).
 *
 * The URI is treated as an opaque handle: no path conversion, no `File`, no
 * string parsing. Size and display name are supplied by the caller because the
 * provider may not expose them; callers must obtain them via `ContentResolver`
 * query columns and pass them in (never by resolving a path).
 */
class UriStreamSource(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val size: Long,
    displayName: String,
    override val mimeType: String = DEFAULT_MIME,
) : StreamSource {
    override val displayName: String = SafeName.sanitize(displayName)
        ?: throw StorageFailure.InvalidInput()

    override fun open(onProgress: (bytes: Long, total: Long) -> Unit): InputStream {
        val delegate = try {
            resolver.openInputStream(uri)
                ?: throw StorageFailure.UriRevoked()
        } catch (t: Exception) {
            throw translate(t)
        }
        return BoundedInputStream(delegate, if (size >= 0) size else UNKNOWN_SIZE, onProgress)
    }

    companion object {
        const val DEFAULT_MIME: String = "application/octet-stream"
    }
}

/**
 * Sink backed by a single `content://` document URI (ACTION_CREATE_DOCUMENT or
 * an already-granted write URI).
 *
 * On a read-only provider, [open] throws [StorageFailure.ReadOnlyProvider] via
 * [translate]. The caller must map that to `FailureCategory.STORAGE`; revocation
 * maps to `FailureCategory.URI_REVOKED`.
 */
class UriStreamSink(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val mode: String = "wt",
) : StreamSink {
    override fun open(
        onProgress: (bytes: Long, total: Long) -> Unit,
        totalBytes: Long,
    ): OutputStream {
        val delegate = try {
            resolver.openOutputStream(uri, mode)
                ?: throw StorageFailure.ReadOnlyProvider()
        } catch (t: Exception) {
            throw translate(t)
        }
        return BoundedOutputStream(delegate, if (totalBytes >= 0) totalBytes else UNKNOWN_SIZE, onProgress)
    }
}

/**
 * Source over a document tree (ACTION_OPEN_DOCUMENT_TREE).
 *
 * [relativeRoot] is a *relative* document id path under [treeUri], never an
 * absolute filesystem path. Each child is opened with
 * [DocumentsContract.buildDocumentUriUsingTree] + `DocumentsContract.Document`,
 * keeping the URI opaque. The tree URI itself is never converted to a path.
 *
 * Tree entries are enumerated lazily by [children]; callers construct one
 * [UriStreamSource] per child, so each file is streamed independently and only
 * one 64 KiB buffer is live at a time.
 */
class DirectoryTreeSource(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    private val relativeRoot: String = "",
) {
    init {
        // relativeRoot is a logical document-id prefix, never a filesystem path.
        if (!SafeName.isValidRelativeRoot(relativeRoot)) {
            throw StorageFailure.InvalidInput()
        }
    }

    /**
     * Lazily list child document URIs under this tree. The `DocumentsContract`
     * query is performed once and only the returned metadata is retained; no
     * file bytes are read here.
     */
    fun children(): List<Uri> {
        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
        } catch (t: Exception) {
            throw StorageFailure.InvalidInput(t)
        }
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val result = mutableListOf<Uri>()
        val cursor = try {
            resolver.query(childrenUri, projection, null, null, null)
        } catch (t: Exception) {
            throw translate(t)
        }
        if (cursor == null) throw StorageFailure.UriRevoked()
        cursor.use { c ->
            val idIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            if (idIndex < 0) throw StorageFailure.InvalidInput()
            while (c.moveToNext()) {
                val docId = c.getString(idIndex)
                if (docId.isNullOrEmpty()) continue
                // Skip the root entry; it is the tree itself, not a child.
                if (docId == DocumentsContract.getTreeDocumentId(treeUri)) continue
                // Scope to the requested relative document-id prefix. This is
                // provider metadata, never a filesystem path.
                if (relativeRoot.isNotEmpty() && !docId.startsWith(relativeRoot)) continue
                result.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))
            }
        }
        return result
    }

    /**
     * Build a bounded source for one document id in this tree. No path joining
     * or filesystem access: the provider resolves the document id.
     */
    fun sourceFor(documentId: String, size: Long, displayName: String, mime: String): StreamSource {
        if (documentId.isEmpty() || documentId.contains("..") ||
            documentId.startsWith('/') || documentId.startsWith('\\')
        ) {
            throw StorageFailure.InvalidInput()
        }
        val uri = try {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        } catch (t: Exception) {
            throw StorageFailure.InvalidInput(t)
        }
        return UriStreamSource(resolver, uri, size, displayName, mime)
    }
}

/**
 * In-memory source for small text payloads (e.g. share-sheet `EXTRA_TEXT`).
 *
 * Memory note: this is the only adapter that holds bytes in memory. It is
 * intentionally restricted to short text; callers MUST reject large payloads
 * before constructing it (share-sheet contract limits apply). The bytes are a
 * single small `ByteArray`, not an entire file. Reading still goes through
 * [BoundedInputStream], so the progress contract is identical to URI sources.
 */
class TextSource(
    private val text: String,
    override val mimeType: String = "text/plain",
) : StreamSource {
    override val size: Long = text.toByteArray(Charsets.UTF_8).size.toLong()
    override val displayName: String = "shared-text.txt"

    override fun open(onProgress: (bytes: Long, total: Long) -> Unit): InputStream =
        BoundedInputStream(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), size, onProgress)
}
