package io.wormhole.android.platform.engine

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import io.wormhole.android.platform.foreground.SourceResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.files.FileSource

/*
 * ENG-1 — SAF content-URI → engine source adapters.
 *
 * The coordinator seam (`platform/foreground/TransferCoordinatorImpl.kt`
 * `SourceResolver`, and `EngineTypes.kt` `EngineSource`) accepts opaque item
 * reference strings and needs real byte sources for the verified Stage 4/5
 * engine. This file is that adapter and nothing else:
 *
 *  - `content://` references are opened through `ContentResolver` only. The URI
 *    stays an opaque handle: it is never converted to a `File`, never parsed
 *    into a path, never rendered, and never logged.
 *  - Absolute filesystem paths (`/…`) are wrapped with the engine's own
 *    `FileSource` (`engine/transfer/files/FileSystemAdapters.kt`).
 *  - Anything else is skipped. A directory/tree URI is skipped too: this seam
 *    carries single-file sources, and a tree is not a stream.
 *
 * Honesty rules (EngineTypes.kt):
 *  - `EngineSource.size` must be non-negative and real before an offer is made,
 *    because the wire offer carries `filesize` and the sender verifies the byte
 *    count. When a provider does not report `OpenableColumns.SIZE`, the stream
 *    is copied ONCE into `cacheDir/wormhole-stage/<uuid>` and its length is
 *    measured; the source then opens that staged file. No size is invented.
 *  - Staged files are intentionally NOT deleted when the transfer ends: the
 *    engine opens sources lazily after the peer accepts, so an early delete
 *    would corrupt a live send. The app owns cleanup of
 *    `cacheDir/wormhole-stage` (safe whenever no transfer is running). Android
 *    may also evict the cache at any time; a vanished staged file fails as
 *    `EngineSourceException` (STORAGE), never as a silent short transfer.
 *
 * Failure typing is deliberate, not cosmetic: `TransferCoordinatorImpl.classify`
 * maps `java.io.FileNotFoundException` → STORAGE and `SecurityException` →
 * PERMISSION, while `WormholeEngineRunner.drive` rewrites every `TransferError`
 * into `EngineFailureException` → INTERNAL. Therefore:
 *  - `EngineSourceException` IS a `FileNotFoundException` (STORAGE);
 *  - `EngineSourcePermissionException` IS a `SecurityException` (PERMISSION).
 * A single Kotlin class cannot be both, so the permission classification lives
 * in the sibling type. Provider exceptions are not attached as causes: their
 * messages routinely embed the URI, and an uncaught-exception dump would print
 * the cause chain. Messages here are fixed, secret-free labels.
 *
 * No logging at all: no URI, display name, path or provider text is emitted.
 * `resolve()` performs blocking provider I/O and is called by the coordinator
 * from a background coroutine; it must never run on the UI thread.
 */

// ---------------------------------------------------------------------------
// Typed failures (coordinator classification surface)
// ---------------------------------------------------------------------------

/**
 * Secret-free source failure that the coordinator classifies as STORAGE.
 *
 * Extends [FileNotFoundException] so `TransferCoordinatorImpl.classify` picks
 * the STORAGE branch (a plain [IOException] there would be treated as NETWORK).
 * Messages are fixed labels: never a URI, path, file name or provider text.
 */
class EngineSourceException(message: String) : FileNotFoundException(message)

/**
 * Secret-free source failure that the coordinator classifies as PERMISSION.
 *
 * Extends [SecurityException] so `TransferCoordinatorImpl.classify` picks the
 * PERMISSION branch. This is a sibling of [EngineSourceException] because Kotlin
 * has single inheritance and one type cannot be both a `SecurityException` and
 * a `FileNotFoundException`.
 */
class EngineSourcePermissionException(
    message: String = "Access to the selected document was revoked",
) : SecurityException(message)

// ---------------------------------------------------------------------------
// EngineSource adapters
// ---------------------------------------------------------------------------

/**
 * [EngineSource] over a single `content://` document.
 *
 * [uri] is exposed only as the opaque handle this adapter owns: callers must
 * not render it, log it, or resolve it to a filesystem path.
 *
 * [size] is the provider-reported size when it is known, otherwise the exact
 * byte count measured while staging (never -1). `open()` creates a fresh stream
 * on every call, so the engine may retry opening without sharing stream state.
 */
class ContentUriEngineSource(
    private val resolver: ContentResolver,
    val uri: Uri,
    displayName: String,
    override val size: Long,
) : EngineSource {

    override val displayName: String = sanitizeDisplayName(displayName)

    init {
        require(size >= 0L) { "EngineSource.size must be measured before offering" }
    }

    override fun open(): InputStream = openContentStream(resolver, uri)
}

/**
 * [EngineSource] over a local file, delegated to the engine's verified
 * [FileSource] (`engine/transfer/files/FileSystemAdapters.kt:15`).
 *
 * [displayName] defaults to `file.name`; it is sanitized for display and is
 * independent of the on-disk name (staged files are named by UUID). Size is the
 * live file length, matching [FileSource.size].
 */
class FileEngineSource(
    file: File,
    displayName: String = file.name,
) : EngineSource {

    private val delegate: FileSource = FileSource(file, sanitizeDisplayName(displayName))

    override val displayName: String get() = delegate.displayName
    override val size: Long get() = delegate.size

    override fun open(): InputStream = try {
        delegate.open()
    } catch (_: TransferError.SourceUnavailable) {
        // FileSource embeds the local path in its own message; keep our typed,
        // secret-free failure instead (still an IOException, so STORAGE).
        throw EngineSourceException("The source file is no longer available")
    }
}

// ---------------------------------------------------------------------------
// SourceResolver implementation
// ---------------------------------------------------------------------------

/**
 * Resolves the coordinator's opaque item references into engine sources.
 *
 * Accepted forms, in order:
 *  1. `content://…` — a single openable document. `OpenableColumns.DISPLAY_NAME`
 *     and `OpenableColumns.SIZE` are queried defensively. Unknown size (null,
 *     missing column, negative) is staged once and measured.
 *  2. `/…` — an absolute local file path, wrapped by [FileEngineSource].
 *  3. Everything else — skipped (no guessing, no URI decoding).
 *
 * Document-tree URIs (`ACTION_OPEN_DOCUMENT_TREE`) are skipped: the seam takes
 * one stream per source, and a tree is not a stream. `resolve()` returns only
 * the references it could honestly turn into a source, preserving input order.
 *
 * Cache: unknown-size content is copied to
 * `context.cacheDir/wormhole-stage/<uuid>` (see [STAGE_DIR_NAME]). The app, not
 * this adapter, deletes that folder when idle; see the file header.
 */
class AndroidSourceResolver(context: Context) : SourceResolver {

    private val appContext: Context = context.applicationContext ?: context
    private val resolver: ContentResolver = appContext.contentResolver

    override fun resolve(itemRefs: List<String>): List<EngineSource> {
        if (itemRefs.isEmpty()) return emptyList()

        val sources = ArrayList<EngineSource>(itemRefs.size)
        for (itemRef in itemRefs) {
            val ref = itemRef.trim()
            if (ref.isEmpty()) continue

            val source = when {
                ref.startsWith(CONTENT_PREFIX, ignoreCase = true) -> resolveContentRef(ref)
                ref.startsWith('/') -> resolveFilePath(ref)
                else -> null
            }
            if (source != null) sources.add(source)
        }
        return sources
    }

    // -----------------------------------------------------------------------
    // Reference forms
    // -----------------------------------------------------------------------

    private fun resolveContentRef(ref: String): EngineSource? {
        val uri = Uri.parse(ref)
        if (!CONTENT_SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (uri.authority.isNullOrBlank()) return null
        if (isDocumentTree(uri)) return null

        val metadata = readOpenableMetadata(uri)
        val displayName = sanitizeDisplayName(metadata.displayName)
        val declaredSize = metadata.size

        if (declaredSize != null && declaredSize >= 0L) {
            return ContentUriEngineSource(resolver, uri, displayName, declaredSize)
        }
        return stageUnknownSize(uri, displayName)
    }

    private fun resolveFilePath(ref: String): EngineSource? {
        val file = File(ref)
        // Directories and unreadable paths are not single-file sources; a file
        // that disappears between this check and open() fails later as STORAGE.
        return if (file.isFile) FileEngineSource(file) else null
    }

    private fun isDocumentTree(uri: Uri): Boolean = try {
        DocumentsContract.isTreeUri(uri)
    } catch (_: Exception) {
        false
    }

    // -----------------------------------------------------------------------
    // Provider metadata (defensive; metadata is optional, never authoritative
    // for correctness — unknown size falls back to staging)
    // -----------------------------------------------------------------------

    private fun readOpenableMetadata(uri: Uri): OpenableMetadata {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = try {
            resolver.query(uri, projection, null, null, null)
        } catch (_: Exception) {
            return OpenableMetadata(null, null)
        } ?: return OpenableMetadata(null, null)

        return try {
            cursor.use { c ->
                val extras = runCatching { c.extras }.getOrNull()
                if (extras != null) {
                    // E5_provider_edge_cases §2: a loading/erroring provider must
                    // not be mistaken for an authoritative empty answer.
                    val loading = runCatching {
                        extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)
                    }.getOrDefault(false)
                    val error = runCatching {
                        extras.getString(DocumentsContract.EXTRA_ERROR)
                    }.getOrNull()
                    if (loading || !error.isNullOrEmpty()) {
                        return@use OpenableMetadata(null, null)
                    }
                }

                if (!c.moveToFirst()) return@use OpenableMetadata(null, null)

                val nameIndex = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = c.getColumnIndex(OpenableColumns.SIZE)

                val name = if (nameIndex >= 0 && !c.isNull(nameIndex)) {
                    runCatching { c.getString(nameIndex) }.getOrNull()
                } else {
                    null
                }
                val size = if (sizeIndex >= 0 && !c.isNull(sizeIndex)) {
                    runCatching { c.getLong(sizeIndex) }.getOrNull()
                } else {
                    null
                }
                OpenableMetadata(name, size)
            }
        } catch (_: Exception) {
            OpenableMetadata(null, null)
        }
    }

    // -----------------------------------------------------------------------
    // Unknown-size staging
    // -----------------------------------------------------------------------

    /**
     * Copies [uri] once into `cacheDir/wormhole-stage/<uuid>`, measures the
     * actual bytes, and returns a [FileEngineSource] over that file. The staged
     * file is deliberately kept after the call: the engine opens it lazily.
     */
    private fun stageUnknownSize(uri: Uri, displayName: String): EngineSource {
        val cacheDir = appContext.cacheDir
            ?: throw EngineSourceException("The application cache is unavailable")
        val stageDir = File(cacheDir, STAGE_DIR_NAME)
        if (!stageDir.isDirectory && !stageDir.mkdirs() && !stageDir.isDirectory) {
            throw EngineSourceException("The staging folder could not be created")
        }

        val staged = File(stageDir, UUID.randomUUID().toString())
        try {
            val copied = openContentStream(resolver, uri).use { input ->
                staged.outputStream().buffered(CACHE_COPY_BUFFER_BYTES).use { output ->
                    input.copyTo(output, CACHE_COPY_BUFFER_BYTES)
                }
            }
            // Measure what the engine will actually read, not the copy counter.
            if (staged.length() != copied) {
                throw EngineSourceException("The staged document could not be measured")
            }
        } catch (failure: Exception) {
            staged.delete()
            throw when (failure) {
                is EngineSourceException -> failure
                is EngineSourcePermissionException -> failure
                is SecurityException -> EngineSourcePermissionException()
                is FileNotFoundException -> EngineSourceException("The selected document is no longer available")
                is IOException -> EngineSourceException("The selected document could not be staged")
                else -> EngineSourceException("The document provider failed")
            }
        }
        return FileEngineSource(staged, displayName)
    }

    companion object {
        /**
         * Cache subdirectory for measured unknown-size sources.
         *
         * The app owns cleanup: delete `cacheDir/wormhole-stage` at startup or
         * whenever no transfer is active. This adapter never deletes a staged
         * file after a successful stage because the engine opens it lazily.
         */
        const val STAGE_DIR_NAME: String = "wormhole-stage"
    }
}

// ---------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------

private const val CONTENT_SCHEME = "content"
private const val CONTENT_PREFIX = "content://"
private const val CACHE_COPY_BUFFER_BYTES = 64 * 1024
private const val MAX_DISPLAY_NAME_LENGTH = 200
private const val FALLBACK_DISPLAY_NAME = "Shared file"

/** Provider metadata; both fields are optional and untrusted. */
private data class OpenableMetadata(val displayName: String?, val size: Long?)

/**
 * Opens [uri] through [resolver], translating provider failures into the typed
 * source failures. The provider exception is intentionally dropped: its message
 * can contain the URI, and this app must never surface it (see file header).
 */
private fun openContentStream(resolver: ContentResolver, uri: Uri): InputStream {
    val stream = try {
        resolver.openInputStream(uri)
    } catch (_: SecurityException) {
        throw EngineSourcePermissionException()
    } catch (_: FileNotFoundException) {
        throw EngineSourceException("The selected document is no longer available")
    } catch (_: IOException) {
        throw EngineSourceException("The selected document could not be read")
    } catch (_: Exception) {
        throw EngineSourceException("The document provider failed")
    }
    // Documented ContentResolver behaviour: a provider that recently crashed
    // returns null instead of throwing.
    return stream ?: throw EngineSourceException("The document provider returned no stream")
}

/**
 * Safe display label for an untrusted provider name.
 *
 * Rules:
 *  - control characters (C0, DEL, C1) and unpaired surrogates are dropped;
 *  - a name containing `/` or `\` is refused outright and becomes
 *    [FALLBACK_DISPLAY_NAME]: a label must never look like a path;
 *  - `.` / `..` become [FALLBACK_DISPLAY_NAME] (the receiver's path validation
 *    would reject them);
 *  - clipped to [MAX_DISPLAY_NAME_LENGTH] UTF-16 units without splitting a
 *    surrogate pair;
 *  - blank / empty / unsafe-only input becomes [FALLBACK_DISPLAY_NAME].
 *
 * Never derives a name from the URI (opaque-handle rule).
 */
private fun sanitizeDisplayName(raw: String?): String {
    if (raw.isNullOrBlank()) return FALLBACK_DISPLAY_NAME
    if (raw.indexOf('/') >= 0 || raw.indexOf('\\') >= 0) return FALLBACK_DISPLAY_NAME

    val builder = StringBuilder(minOf(raw.length, MAX_DISPLAY_NAME_LENGTH))
    var index = 0
    while (index < raw.length) {
        val codePoint = raw.codePointAt(index)
        val width = Character.charCount(codePoint)
        index += width
        if (isForbiddenCodePoint(codePoint)) continue
        if (builder.length + width > MAX_DISPLAY_NAME_LENGTH) break
        builder.appendCodePoint(codePoint)
    }

    val cleaned = builder.toString().trim()
    if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return FALLBACK_DISPLAY_NAME
    return cleaned
}

private fun isForbiddenCodePoint(codePoint: Int): Boolean =
    codePoint < 0x20 ||
        codePoint == 0x7F ||
        codePoint in 0x80..0x9F ||
        codePoint in 0xD800..0xDFFF
