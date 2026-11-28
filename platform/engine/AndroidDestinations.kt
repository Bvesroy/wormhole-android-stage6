@file:Suppress("unused")

package io.wormhole.android.platform.engine

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import io.wormhole.android.platform.foreground.DestinationProvider
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.validation.PathSafety

/*
 * ENG-2 — real receive destinations for the Stage 4/5 engine.
 *
 * Two `DestinationProvider` implementations satisfy the coordinator seam
 * (`platform/foreground/TransferCoordinatorImpl.kt` DestinationProvider) with
 * real `EngineDestination`/`EngineSink` implementations from `EngineTypes.kt`:
 *
 *  - [AppPrivateDestinationProvider]: the default. Every transfer writes into the
 *    single app-private `Wormhole/` folder (no per-transfer subfolders), staging to
 *    a hidden temp file and publishing by a same-directory rename. Names collide →
 *    "name (1).ext". Its `localRoot()` enables directory (ZIP) receives.
 *  - [SafTreeDestinationProvider]: optional SAF tree destination. Documents are
 *    created up front and written directly; SAF has no atomic rename, so publish is
 *    a flush/close only (see the caveat on [safSinkFactory]).
 *
 * Storage rules (notes5/team_e/E2_streaming_uri.md §4, E4_destination_policy.md,
 * E5_provider_edge_cases.md):
 *  - `..`, absolute paths and peer-controlled traversal are rejected by
 *    [PathSafety.validateRelativePath] and by a canonical containment check.
 *  - SAF creation requires `FLAG_DIR_SUPPORTS_CREATE`; writability is verified by
 *    actually opening the created document.
 *  - Failures are typed [TransferError]s. No URI, path or file name is logged, and
 *    this file performs no logging at all.
 */

private const val APP_PRIVATE_DIR_NAME = "Wormhole"
private const val DEFAULT_MIME_TYPE = "application/octet-stream"
private const val TEMP_PREFIX = ".wormhole-"
private const val TEMP_SUFFIX = ".part"
private const val STREAM_BUFFER_BYTES = 64 * 1024
private const val MAX_UNIQUE_ATTEMPTS = 10_000

/** Same limits as `FileSystemDestinationResolver` (`PathSafety.Limits()` defaults). */
private val PATH_LIMITS = PathSafety.Limits()

// ---------------------------------------------------------------------------
// App-private destination (default, real filesystem, atomic publish)
// ---------------------------------------------------------------------------

/**
 * Supplies the app-private receive folder for every transfer.
 *
 * The folder is `getExternalFilesDir(DIRECTORY_DOWNLOADS)/Wormhole`, falling back
 * to `filesDir/Wormhole` when external storage is unavailable. It is one shared
 * folder: transfer ids never become subdirectories, and collisions are resolved
 * with the familiar `name (1).ext` suffix at publish time. [DESTINATION_LABEL] is
 * the opaque label to show in the UI; the incoming `destinationLabel` is not used
 * to choose a path.
 */
class AppPrivateDestinationProvider(
    private val context: Context,
) : DestinationProvider {

    private val root: File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
        APP_PRIVATE_DIR_NAME,
    )

    override fun destinationFor(id: String, destinationLabel: String?): EngineDestination =
        AppPrivateEngineDestination(root)

    companion object {
        /** Opaque UI label for this destination. Never a path. */
        const val DESTINATION_LABEL: String = "Wormhole folder"
    }
}

/**
 * Local `java.io.File` destination rooted at [root].
 *
 * `resolve` validates the peer path with [PathSafety] (same limits as
 * `FileSystemDestinationResolver`), creates parent directories inside the root and
 * returns a sink that stages into a hidden temp file in the target's directory.
 * `publish()` closes the stream and renames within that directory, so the final
 * name appears atomically on the same filesystem. The rename is atomic for
 * visibility, not crash-durable (no `fsync`), matching upstream `os.rename`
 * semantics without a durability claim.
 */
internal class AppPrivateEngineDestination(root: File) : EngineDestination {

    private val canonicalRoot: File

    init {
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
            throw TransferError.DestinationUnavailable("destination folder unavailable")
        }
        canonicalRoot = root.canonicalFile
    }

    override fun resolve(relativePath: String, expectedSize: Long): EngineSink {
        val safe = PathSafety.validateRelativePath(relativePath, PATH_LIMITS)
        if (expectedSize >= 0L) PathSafety.validateMetadataSize(expectedSize)

        val target = File(canonicalRoot, safe)
        PathSafety.ensureContained(canonicalRoot, target)
        PathSafety.ensureNoSymlinkEscape(canonicalRoot, safe)

        val parent = target.parentFile ?: canonicalRoot
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw TransferError.DestinationUnavailable("destination folder unavailable")
        }
        // Re-check after creating directories: an intermediate component could be a
        // symlink that existed before this call.
        PathSafety.ensureContained(canonicalRoot, parent)
        PathSafety.ensureNoSymlinkEscape(canonicalRoot, safe)

        return AppPrivateEngineSink(canonicalRoot, target)
    }

    /** Enables directory (ZIP) receives: the engine extracts below this root. */
    override fun localRoot(): File = canonicalRoot

    /** Real folder name, safe to show: "Wormhole", never a path. */
    override val displayLabel: String = canonicalRoot.name
}

/**
 * Staged file sink: writes `root/.../name` via a hidden temp file next to the
 * target, then renames to the final name when the engine calls [publish].
 */
private class AppPrivateEngineSink(
    private val root: File,
    private val requestedTarget: File,
) : EngineSink {

    override val displayName: String = requestedTarget.name

    private val lock = Any()
    private var temp: File? = null
    private var stream: OutputStream? = null
    private var published = false

    override fun open(): OutputStream = synchronized(lock) {
        if (published) throw TransferError.DestinationUnavailable("destination already published")
        if (stream != null) throw TransferError.Internal("destination is already open")

        val parent = requestedTarget.parentFile ?: root
        val tmp = try {
            File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, parent)
        } catch (e: IOException) {
            throw TransferError.Internal("cannot stage destination file", e)
        }
        val out = try {
            BufferedOutputStream(tmp.outputStream(), STREAM_BUFFER_BYTES)
        } catch (e: IOException) {
            tmp.delete()
            throw TransferError.Internal("cannot open destination file", e)
        }
        temp = tmp
        stream = out
        out
    }

    override fun publish() {
        synchronized(lock) {
            if (published) return
            val tmp = temp ?: throw TransferError.DestinationUnavailable("destination was not opened")
            val out = stream
            stream = null
            try {
                out?.flush()
                out?.close()
            } catch (e: IOException) {
                temp = null
                tmp.delete()
                throw TransferError.Internal("cannot flush destination file", e)
            }

            val target = try {
                uniqueTarget(requestedTarget)
            } catch (e: TransferError) {
                temp = null
                tmp.delete()
                throw e
            }
            if (!tmp.renameTo(target)) {
                temp = null
                tmp.delete()
                throw TransferError.DestinationUnavailable("cannot publish destination file")
            }
            temp = null
            published = true
        }
    }

    override fun discard() {
        synchronized(lock) {
            if (published) return
            runCatching { stream?.close() }
            stream = null
            temp?.delete()
            temp = null
        }
    }

    /** UNIQUE policy: keep both, `name (1).ext`, `name (2).ext`, ... */
    private fun uniqueTarget(requested: File): File {
        if (!requested.exists()) return requested
        val dir = requested.parentFile ?: root
        val name = requested.name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        for (index in 1..MAX_UNIQUE_ATTEMPTS) {
            val candidate = File(dir, "$stem ($index)$extension")
            if (!candidate.exists()) return candidate
        }
        throw TransferError.DestinationConflict(name)
    }
}

// ---------------------------------------------------------------------------
// SAF tree destination (optional, non-atomic by platform design)
// ---------------------------------------------------------------------------

/**
 * Optional receive destination for a user-picked SAF tree
 * (`ACTION_OPEN_DOCUMENT_TREE`).
 *
 * The caller must already hold a persisted read/write grant for [treeUri]; this
 * provider neither requests nor persists grants. It never exposes the URI.
 *
 * Directories are not supported: `localRoot()` stays null, so the engine fails a
 * directory offer honestly with `TransferError.UnsupportedContent` instead of
 * pretending to extract a tree into SAF.
 */
class SafTreeDestinationProvider(
    private val context: Context,
    private val treeUri: Uri,
) : DestinationProvider {

    private val treeDocumentUri: Uri

    init {
        require(DocumentsContract.isTreeUri(treeUri)) {
            "SafTreeDestinationProvider requires an ACTION_OPEN_DOCUMENT_TREE uri"
        }
        treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
    }

    override fun destinationFor(id: String, destinationLabel: String?): EngineDestination =
        SafTreeEngineDestination(context.contentResolver, treeDocumentUri)
}

private class SafTreeEngineDestination(
    private val resolver: ContentResolver,
    private val treeDocumentUri: Uri,
) : EngineDestination {

    private var createChecked = false

    override fun resolve(relativePath: String, expectedSize: Long): EngineSink {
        val safe = PathSafety.validateRelativePath(relativePath, PATH_LIMITS)
        if (expectedSize >= 0L) PathSafety.validateMetadataSize(expectedSize)

        // A SAF document has a display name, not a path. Flattening would silently
        // rename peer content, so nested paths are refused instead.
        if (safe.contains('/')) {
            throw TransferError.UnsupportedContent("SAF destinations do not support nested paths")
        }

        ensureCanCreateDocuments()

        val documentUri = try {
            DocumentsContract.createDocument(
                resolver,
                treeDocumentUri,
                guessMimeType(safe),
                safe,
            )
        } catch (e: FileNotFoundException) {
            throw TransferError.DestinationUnavailable("destination folder unavailable")
        } catch (e: SecurityException) {
            throw TransferError.DestinationUnavailable("destination permission denied")
        } catch (e: IllegalArgumentException) {
            throw TransferError.Internal("cannot create destination document", e)
        } catch (e: UnsupportedOperationException) {
            throw TransferError.Internal("cannot create destination document", e)
        } catch (e: RuntimeException) {
            // A provider may die or reject the request with an unchecked exception.
            throw TransferError.Internal("cannot create destination document", e)
        } ?: throw TransferError.DestinationUnavailable("provider could not create a document")

        return safSinkFactory(resolver, documentUri, safe)
    }

    /**
     * SAF cannot back the engine's ZIP directory extraction: the engine sees a null
     * root and fails a directory offer with `TransferError.UnsupportedContent`.
     */
    override fun localRoot(): File? = null

    /**
     * E5 §4: a destination tree is usable only when its root advertises
     * `FLAG_DIR_SUPPORTS_CREATE`. A missing row/flag fails closed rather than
     * discovering non-writability after `file_ack`.
     */
    private fun ensureCanCreateDocuments() {
        if (createChecked) return

        val flags = try {
            resolver.query(
                treeDocumentUri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else null
            }
        } catch (e: SecurityException) {
            throw TransferError.DestinationUnavailable("destination permission denied")
        } catch (e: Exception) {
            throw TransferError.Internal("cannot inspect destination folder", e)
        }

        if (flags == null) {
            throw TransferError.DestinationUnavailable("destination folder unavailable")
        }
        if (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0) {
            throw TransferError.DestinationUnavailable("destination folder does not allow creating files")
        }
        createChecked = true
    }
}

/**
 * Wraps an already-created SAF document as an [EngineSink].
 *
 * Caveat (E2 §4, E4 §5): SAF has no atomic rename across providers. The document
 * is created by `resolve()` and written in place, so a zero-length or partial file
 * is provider-visible during the transfer. [EngineSink.publish] therefore only
 * flushes and closes (the document is already visible); [EngineSink.discard]
 * deletes it via `DocumentsContract.deleteDocument` when the provider allows it.
 * The engine's own length/hash verification still happens before publish, but it
 * verifies the bytes it wrote, not a second read-back from the provider.
 */
internal fun safSinkFactory(
    resolver: ContentResolver,
    documentUri: Uri,
    displayName: String,
): EngineSink = SafDocumentSink(resolver, documentUri, displayName)

private class SafDocumentSink(
    private val resolver: ContentResolver,
    private val documentUri: Uri,
    override val displayName: String,
) : EngineSink {

    private val lock = Any()
    private var stream: OutputStream? = null
    private var published = false

    override fun open(): OutputStream = synchronized(lock) {
        if (published) throw TransferError.DestinationUnavailable("destination already published")
        if (stream != null) throw TransferError.Internal("destination is already open")

        val out = try {
            // "w" is provider-dependent for existing documents; this document was
            // just created by createDocument(), so there is nothing to truncate.
            resolver.openOutputStream(documentUri, "w")
        } catch (e: FileNotFoundException) {
            throw TransferError.DestinationUnavailable("destination document unavailable")
        } catch (e: SecurityException) {
            throw TransferError.DestinationUnavailable("destination permission denied")
        } catch (e: IllegalArgumentException) {
            throw TransferError.Internal("destination document is not writable", e)
        } catch (e: RuntimeException) {
            // A provider may die between createDocument() and openOutputStream().
            throw TransferError.Internal("destination document is not writable", e)
        }
        if (out == null) {
            // Documented: a recently crashed provider returns null instead of throwing.
            throw TransferError.DestinationUnavailable("destination provider is unavailable")
        }
        stream = out
        out
    }

    override fun publish() {
        synchronized(lock) {
            if (published) return
            val out = stream ?: throw TransferError.DestinationUnavailable("destination was not opened")
            stream = null
            try {
                out.flush()
                out.close()
            } catch (e: IOException) {
                throw TransferError.Internal("cannot finalize destination document", e)
            }
            published = true
        }
    }

    override fun discard() {
        synchronized(lock) {
            if (published) return
            runCatching { stream?.close() }
            stream = null
            // Best effort: without FLAG_SUPPORTS_DELETE the partial document remains;
            // the transfer has already failed and the user sees an explicit error.
            runCatching { DocumentsContract.deleteDocument(resolver, documentUri) }
        }
    }
}

private fun guessMimeType(displayName: String): String {
    val extension = displayName.substringAfterLast('.', "").lowercase()
    if (extension.isEmpty()) return DEFAULT_MIME_TYPE
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: DEFAULT_MIME_TYPE
}
