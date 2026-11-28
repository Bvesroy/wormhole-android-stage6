package io.wormhole.android.platform.storage

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.UriPermission
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * Stage 6 / CONTRACTS.md §4 — Storage Access Framework adapter.
 *
 * Ownership: `platform/storage directory` (Team C). This file is the C1 deliverable:
 * one SAF facade that owns document/tree/create launchers, persistable URI
 * grants, opaque-URI handling, and bounded streaming.
 *
 * Hard rules (CONTRACTS §4, android-storage-framework skill):
 *  - `content://` URIs are OPAQUE handles. This file never resolves a URI to
 *    a filesystem location, never parses a document id into a path, and never
 *    logs a full URI (a URI may carry a provider-issued token).
 *  - `takePersistableUriPermission` is called only for grants the user gave
 *    through one of the three Activity Result contracts; `SecurityException`
 *    is always caught and mapped to a typed [StorageFailure].
 *  - Reuse of a stored URI is gated by [hasPersistedPermission]; a revoked
 *    grant yields [StorageFailure.Revoked], never a raw exception.
 *  - All byte movement uses 64 KiB buffered streams via `ContentResolver`;
 *    no whole-file loads, no `File` API, no broad storage permission.
 *  - Diagnostics/logs contain counts, booleans and provider authorities only
 *    — never file names, URIs, paths, tokens or file content.
 *
 * Launcher plumbing: `registerForActivityResult` must be invoked before the
 * Activity/Fragment is STARTED, so an Activity/Fragment prepares the three
 * launchers and passes them to the constructor, OR calls the `register*()`
 * helpers from its own `registerForActivityResult` block and passes the
 * returned launchers here. This class never holds an Activity/Context beyond
 * the application [Context] it needs for [ContentResolver] access.
 */
class DocumentManager(
    private val context: Context,
    private val openDocumentLauncher: ActivityResultLauncher<Array<String>>? = null,
    /** Input is the optional starting tree URI; null opens the root picker. */
    private val openTreeLauncher: ActivityResultLauncher<Uri?>? = null,
    private val createDocumentLauncher: ActivityResultLauncher<CreateDocumentRequest>? = null,
) {
    companion object {
        /** CONTRACTS §4: bounded streaming buffer, 64 KiB. */
        const val BUFFER_SIZE_BYTES: Int = 64 * 1024

        /** safeDisplayName hard cap. */
        const val MAX_DISPLAY_NAME_LENGTH: Int = 128

        /** MIME fallback used when a provider returns no type. */
        const val DEFAULT_MIME_TYPE: String = "application/octet-stream"

        private const val READ_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        private const val PERSIST_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /**
         * Sanitizes an untrusted provider/hint name for display only.
         *
         * - Strips all path separators (`/` and `\`) and any control chars
         *   (including C0, DEL and C1), so a provider cannot inject a path or
         *   terminal escape sequence into UI text or logs.
         * - Collapses whitespace runs, trims, and caps at
         *   [MAX_DISPLAY_NAME_LENGTH] characters.
         * - Never returns a path: the result is a label, not a locator.
         * - Blank/unsafe-only input becomes `"document"`.
         */
        @JvmStatic
        fun safeDisplayName(uri: Uri, hint: String? = null): String {
            val raw = hint?.takeUnless { it.isBlank() } ?: fallbackLabel(uri)
            val cleaned = buildString(raw.length.coerceAtMost(MAX_DISPLAY_NAME_LENGTH * 4)) {
                var pendingSpace = false
                for (ch in raw) {
                    when {
                        ch == '/' || ch == '\\' -> {
                            // Path separator: replace with a single space so
                            // "a/b" reads as a label but never as a path.
                            pendingSpace = true
                        }
                        ch.isControlChar() || ch.isSurrogate() -> {
                            // Control chars and lone surrogates are dropped.
                            pendingSpace = true
                        }
                        ch.isWhitespace() -> pendingSpace = true
                        else -> {
                            if (pendingSpace && isNotEmpty()) append(' ')
                            pendingSpace = false
                            append(ch)
                            if (length >= MAX_DISPLAY_NAME_LENGTH) return@buildString
                        }
                    }
                }
            }.trim()
            return cleaned.ifEmpty { "document" }
        }

        /**
         * No hint was supplied: return a generic label and inspect NO URI
         * component at all. Deriving a name from any URI internal would
         * violate the opaque-URI rule.
         */
        private fun fallbackLabel(uri: Uri): String = "document"

        private fun Char.isControlChar(): Boolean =
            this == '\u007F' || code < 0x20 || code in 0x80..0x9F
    }

    /** Typed, secret-free storage failures. No message contains a URI or name. */
    sealed class StorageFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
        /** Provider cannot be reached / resolver is null / query threw. */
        class ProviderUnavailable(cause: Throwable? = null) :
            StorageFailure("Document provider unavailable", cause)

        /** Provider reports insufficient space for the requested write. */
        class InsufficientSpace(cause: Throwable? = null) :
            StorageFailure("Insufficient storage space", cause)

        /** Provider is read-only or refused a write. */
        class ReadOnly(cause: Throwable? = null) :
            StorageFailure("Destination is read-only", cause)

        /** Previously granted URI permission was revoked (URI_REVOKED). */
        class Revoked(cause: Throwable? = null) :
            StorageFailure("Document permission was revoked", cause)

        /** Non-content URI, malformed URI, or null result from a launcher. */
        class InvalidUri(cause: Throwable? = null) :
            StorageFailure("Invalid or missing document URI", cause)

        /** Generic I/O failure from a stream or a provider query. */
        class IoFailure(cause: Throwable? = null) :
            StorageFailure("Document I/O failure", cause)
    }

    /** Inputs for ACTION_CREATE_DOCUMENT (MIME type + suggested safe name). */
    data class CreateDocumentRequest(
        val mimeType: String,
        val suggestedDisplayName: String,
    )

    /** Result of a persisted grant operation; counts/booleans only, no URIs. */
    data class GrantState(
        val persistable: Boolean,
        val readable: Boolean,
        val writable: Boolean,
    )

    // ---------------------------------------------------------------------
    // Launcher factories (call from Activity/Fragment before STARTED)
    // ---------------------------------------------------------------------

    /** ACTION_OPEN_DOCUMENT — pick one or more existing documents. */
    fun registerOpenDocument(): ActivityResultLauncher<Array<String>> =
        openDocumentLauncher ?: error(
            "DocumentManager was constructed without an open-document launcher; " +
                "pass registerOpenDocument() into the constructor"
        )

    /** ACTION_OPEN_DOCUMENT_TREE — pick a directory tree. */
    fun registerOpenTree(): ActivityResultLauncher<Uri?> =
        openTreeLauncher ?: error(
            "DocumentManager was constructed without an open-tree launcher; " +
                "pass registerOpenTree() into the constructor"
        )

    /** ACTION_CREATE_DOCUMENT — create a new document with a safe suggested name. */
    fun registerCreateDocument(): ActivityResultLauncher<CreateDocumentRequest> =
        createDocumentLauncher ?: error(
            "DocumentManager was constructed without a create-document launcher; " +
                "pass registerCreateDocument() into the constructor"
        )

    /** True when all three launchers are available. */
    fun hasLaunchers(): Boolean =
        openDocumentLauncher != null && openTreeLauncher != null && createDocumentLauncher != null

    // ---------------------------------------------------------------------
    // Picker helpers — handed the launchers prepared by the Activity/Fragment
    // ---------------------------------------------------------------------

    fun pickDocuments(
        mimeTypes: Array<String> = arrayOf("*/*"),
        multiple: Boolean = true,
    ) {
        requireValidMimeTypes(mimeTypes)
        openDocumentLauncher?.launch(mimeTypes)
            ?: throw StorageFailure.ProviderUnavailable(IllegalStateException("missing launcher"))
    }

    fun pickTree(startingTree: Uri? = null) {
        startingTree?.let { validateUri(it) }
        openTreeLauncher?.launch(startingTree)
            ?: throw StorageFailure.ProviderUnavailable(IllegalStateException("missing launcher"))
    }

    fun createDocument(mimeType: String, suggestedDisplayName: String) {
        require(mimeType.isNotBlank()) { "mimeType must not be blank" }
        val safe = safeDisplayName(Uri.EMPTY, suggestedDisplayName)
        createDocumentLauncher?.launch(CreateDocumentRequest(mimeType, safe))
            ?: throw StorageFailure.ProviderUnavailable(IllegalStateException("missing launcher"))
    }

    // ---------------------------------------------------------------------
    // Persistable URI grants (CONTRACTS §4)
    // ---------------------------------------------------------------------

    /**
     * Persists a grant obtained from a picker/create intent.
     *
     * For read operations we request only [Intent.FLAG_GRANT_READ_URI_PERMISSION];
     * for writes we request both read and write. `SecurityException` (provider
     * refused a persistable grant, or grant was revoked) is caught and mapped
     * to [StorageFailure.Revoked].
     */
    fun persistGrant(uri: Uri, writable: Boolean = false): GrantState {
        validateUri(uri)
        val flags = if (writable) PERSIST_FLAGS else READ_FLAGS
        val resolver = context.contentResolver
        return try {
            resolver.takePersistableUriPermission(uri, flags)
            GrantState(
                persistable = true,
                readable = true,
                writable = writable,
            )
        } catch (e: SecurityException) {
            // No URI, name or token in the message — only the boolean outcome.
            throw StorageFailure.Revoked(e)
        }
    }

    /** Releases a persisted grant. Idempotent; SecurityException is tolerated. */
    fun releaseGrant(uri: Uri, writable: Boolean = false) {
        validateUri(uri)
        val flags = if (writable) PERSIST_FLAGS else READ_FLAGS
        try {
            context.contentResolver.releasePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Already released or never held: safe to ignore. No logging of URI.
        }
    }

    /**
     * Checks BEFORE reuse that a persisted grant is still present. Compares by
     * URI string only (opaque equality) and by flag bitset — never by path.
     */
    fun hasPersistedPermission(
        uri: Uri,
        needWrite: Boolean = false,
    ): Boolean {
        validateUri(uri)
        val target = uri.toString()
        return try {
            // UriPermission exposes only isReadPermission / isWritePermission on
            // this SDK (no modeFlags). Those booleans are the authoritative
            // grant state; comparing them is sufficient and never inspects a
            // path or token.
            context.contentResolver.persistedUriPermissions.any { permission: UriPermission ->
                permission.uri.toString() == target &&
                    permission.isReadPermission &&
                    (!needWrite || permission.isWritePermission)
            }
        } catch (_: SecurityException) {
            false
        }
    }

    /** Grants a one-shot (non-persisted) read permission to another component. */
    fun grantReadTo(uri: Uri, packageName: String): GrantState {
        validateUri(uri)
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        return try {
            context.grantUriPermission(packageName, uri, READ_FLAGS)
            GrantState(persistable = false, readable = true, writable = false)
        } catch (e: SecurityException) {
            throw StorageFailure.Revoked(e)
        }
    }

    // ---------------------------------------------------------------------
    // Metadata — label only, never a path
    // ---------------------------------------------------------------------

    /**
     * Returns a safe display label for [uri]; the provider's hint is treated as
     * untrusted. When the provider reports no name, [hint] is used instead.
     */
    fun displayNameFor(uri: Uri, hint: String? = null): String {
        validateUri(uri)
        var providerHint: String? = null
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null, null, null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    providerHint = cursor.getString(idx)
                }
            }
        } catch (_: Exception) {
            // Metadata is optional; fall through to the caller's hint.
        }
        return safeDisplayName(uri, providerHint ?: hint)
    }

    /** MIME type from the provider, or [DEFAULT_MIME_TYPE]. */
    fun mimeTypeFor(uri: Uri): String {
        validateUri(uri)
        return try {
            context.contentResolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: DEFAULT_MIME_TYPE
        } catch (_: Exception) {
            DEFAULT_MIME_TYPE
        }
    }

    /**
     * Provider-reported size, or -1 when unavailable. Never resolves a path.
     * Uses OpenableColumns.SIZE; a missing/null column is not an error.
     */
    fun sizeFor(uri: Uri): Long {
        validateUri(uri)
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null, null, null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                    cursor.getLong(idx)
                } else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    // ---------------------------------------------------------------------
    // Bounded streaming (64 KiB) on Dispatchers.IO
    // ---------------------------------------------------------------------

    /** Opens a buffered read stream for a URI whose read grant is still held. */
    suspend fun openInputStream(uri: Uri): InputStream = withContext(Dispatchers.IO) {
        requireReadable(uri)
        try {
            BufferedInputStream(
                context.contentResolver.openInputStream(uri)
                    ?: throw StorageFailure.InvalidUri(),
                BUFFER_SIZE_BYTES,
            )
        } catch (e: StorageFailure) {
            throw e
        } catch (e: SecurityException) {
            throw StorageFailure.Revoked(e)
        } catch (e: IOException) {
            throw mapIo(e)
        }
    }

    /** Opens a buffered write stream for a URI whose write grant is still held. */
    suspend fun openOutputStream(uri: Uri, append: Boolean = false): OutputStream =
        withContext(Dispatchers.IO) {
            requireWritable(uri)
            val mode = if (append) "wa" else "w"
            try {
                BufferedOutputStream(
                    context.contentResolver.openOutputStream(uri, mode)
                        ?: throw StorageFailure.InvalidUri(),
                    BUFFER_SIZE_BYTES,
                )
            } catch (e: StorageFailure) {
                throw e
            } catch (e: SecurityException) {
                throw StorageFailure.Revoked(e)
            } catch (e: IOException) {
                throw mapIo(e)
            }
        }

    /**
     * Streams [source] into [sink] with a 64 KiB buffer, reporting progress as
     * `(bytesTransferred, bytesTotal)`. [bytesTotal] <= 0 means "unknown" and
     * progress reports 0 for the total. Callers own closing both streams (use
     * `use { }`); this function never closes them so callers can compose it with
     * crypto/transport wrappers. Cancellation is checked every buffer.
     */
    suspend fun copyTo(
        source: InputStream,
        sink: OutputStream,
        bytesTotal: Long,
        onProgress: ((Long, Long) -> Unit)? = null,
    ): Long = withContext(Dispatchers.IO) {
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var transferred = 0L
        val total = if (bytesTotal > 0) bytesTotal else 0L
        onProgress?.invoke(0L, total)
        try {
            while (true) {
                // Cancellation is cooperative and never wrapped as a failure.
                coroutineContext.ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                sink.write(buffer, 0, read)
                transferred += read
                onProgress?.invoke(transferred, total)
            }
            sink.flush()
            transferred
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            throw StorageFailure.Revoked(e)
        } catch (e: IOException) {
            throw mapIo(e)
        }
    }

    /**
     * Convenience: opens both streams, copies [uri] into [destination], and
     * closes both streams even on failure. Returns bytes copied.
     */
    suspend fun copyUri(
        uri: Uri,
        destination: Uri,
        bytesTotal: Long = sizeFor(uri),
        onProgress: ((Long, Long) -> Unit)? = null,
    ): Long = withContext(Dispatchers.IO) {
        val input = openInputStream(uri)
        val output = openOutputStream(destination)
        input.use { src -> output.use { dst -> copyTo(src, dst, bytesTotal, onProgress) } }
    }

    // ---------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------

    private fun validateUri(uri: Uri) {
        if (uri == Uri.EMPTY || !"content".equals(uri.scheme, ignoreCase = true)) {
            throw StorageFailure.InvalidUri()
        }
    }

    private fun requireValidMimeTypes(mimeTypes: Array<String>) {
        require(mimeTypes.isNotEmpty()) { "at least one MIME type is required" }
        require(mimeTypes.none { it.isBlank() }) { "MIME types must not be blank" }
    }

    private fun requireReadable(uri: Uri) {
        validateUri(uri)
        if (!hasPersistedPermission(uri, needWrite = false)) {
            throw StorageFailure.Revoked()
        }
    }

    private fun requireWritable(uri: Uri) {
        validateUri(uri)
        if (!hasPersistedPermission(uri, needWrite = true)) {
            if (hasPersistedPermission(uri, needWrite = false)) {
                throw StorageFailure.ReadOnly()
            }
            throw StorageFailure.Revoked()
        }
    }

    /** Maps provider I/O errors to the typed failure required by CONTRACTS §4. */
    private fun mapIo(e: IOException): StorageFailure {
        val message = e.message?.lowercase(Locale.ROOT) ?: ""
        return when {
            "no space" in message || "insufficient" in message || "storage full" in message ->
                StorageFailure.InsufficientSpace(e)
            "read-only" in message || "readonly" in message || "permission denied" in message ->
                StorageFailure.ReadOnly(e)
            else -> StorageFailure.IoFailure(e)
        }
    }
}
