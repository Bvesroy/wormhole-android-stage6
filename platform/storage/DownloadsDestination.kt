@file:Suppress("unused")

package io.wormhole.android.platform.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import java.io.IOException

/*
 * Team C5 — SAF receive destination helper (CONTRACTS §4 + §9).
 *
 * Design rules enforced here:
 *  - The UI only ever sees DISPLAY_LABEL ("Downloads"), an opaque label. No
 *    absolute path, MediaStore row id, or content:// URI is exposed as a label.
 *  - API >= 29 uses scoped storage (MediaStore.Downloads): insert + IS_PENDING
 *    handshake. No READ/WRITE_EXTERNAL_STORAGE and no MANAGE_EXTERNAL_STORAGE.
 *  - API <= 28 has no scoped storage, so we never touch raw paths either: we
 *    hand back an ACTION_CREATE_DOCUMENT request to be launched through the
 *    Activity Result API (CONTRACTS §4). Persistable grants are handled by the
 *    caller, never by requesting a broad permission.
 *  - Name sanitising and collision avoidance are pure top-level functions so
 *    they can be unit tested on the JVM with no Android runtime.
 *  - Nothing is logged: no file names, paths, URIs or keys ever reach a log.
 */

/** Fixed, human-readable label safe to render in the UI. Never a path. */
const val DOWNLOADS_DISPLAY_LABEL: String = "Downloads"

/* ------------------------------------------------------------------------- */
/* Pure, JVM-testable name logic                                             */
/* ------------------------------------------------------------------------- */

/**
 * Strip anything that could turn a display name into a path or a control
 * sequence. This is intentionally conservative: path separators, NUL/control
 * characters, leading dots (hidden files) and surrounding whitespace are
 * removed, and internal runs of whitespace are collapsed to a single space.
 * The result is a *display name*, not a filesystem path.
 */
fun sanitizeDisplayName(raw: String): String {
    val noSeparators = raw.replace('/', ' ').replace('\\', ' ')
    val cleaned = buildString(noSeparators.length) {
        noSeparators.forEach { ch ->
            when {
                ch.isISOControl() -> append(' ')
                ch == '\u202E' || ch == '\u202D' -> append(' ') // bidi overrides
                else -> append(ch)
            }
        }
    }
    val collapsed = cleaned.trim().replace(Regex("\\s+"), " ")
    // Drop leading dots so the entry is never hidden.
    val noLeadingDots = collapsed.trimStart('.', ' ')
    val safe = noLeadingDots.trim()
    return if (safe.isEmpty() || safe == "." || safe == "..") "download" else safe
}

/**
 * Split [displayName] into stem + extension. The extension is the last `.`
 * that is not the first character (so ".hidden" has no extension, while
 * "archive.tar.gz" -> "archive.tar" + ".gz").
 */
private data class NameParts(val stem: String, val extension: String)

private fun splitName(displayName: String): NameParts {
    val dot = displayName.lastIndexOf('.')
    return if (dot > 0 && dot < displayName.length - 1) {
        NameParts(displayName.substring(0, dot), displayName.substring(dot))
    } else {
        NameParts(displayName, "")
    }
}

/**
 * Return a display name that does not collide with [existing], using the
 * familiar `name (1).ext`, `name (2).ext`, ... scheme. Comparison is
 * case-insensitive (MediaStore/Downloads are case-insensitive on common
 * filesystems). Pure: no I/O, no Android dependency.
 */
fun uniqueDisplayName(base: String, existing: Collection<String>): String {
    val safeBase = sanitizeDisplayName(base)
    val lower = existing.map { it.lowercase() }.toHashSet()
    val (stem, extension) = splitName(safeBase)
    if (lower.add(safeBase.lowercase())) return safeBase

    var index = 1
    while (true) {
        val candidate = "$stem ($index)$extension"
        if (lower.add(candidate.lowercase())) return candidate
        index++
    }
}

/* ------------------------------------------------------------------------- */
/* Typed results / errors                                                    */
/* ------------------------------------------------------------------------- */

/** Request for the API <= 28 ACTION_CREATE_DOCUMENT fallback. */
data class CreateDocumentRequest(
    val mimeType: String,
    val suggestedDisplayName: String,
)

/**
 * Outcome of [DownloadsDestination.createOutputUri]. UI/consumer code must
 * treat the [uri] as opaque; it must never call `.path` on it or convert it
 * to a file path (CONTRACTS §4).
 */
sealed interface OutputTarget {
    /**
     * Created through MediaStore.Downloads (API >= 29). The row is `IS_PENDING`;
     * call [DownloadsDestination.finalizeOutput] after writing bytes.
     */
    data class MediaStore(val uri: Uri) : OutputTarget

    /**
     * No scoped storage available (API <= 28): the caller MUST launch
     * ACTION_CREATE_DOCUMENT via Activity Result APIs using [request].
     */
    data class NeedsSaf(val request: CreateDocumentRequest) : OutputTarget
}

/** Typed out-of-space error; carries only numbers, never user data. */
class InsufficientSpaceException(
    val requiredBytes: Long,
    val availableBytes: Long,
) : IOException("INSUFFICIENT_SPACE: required=$requiredBytes available=$availableBytes")

/** Result of [DownloadsDestination.checkFreeSpace]. */
sealed interface SpaceCheck {
    data class Ok(val availableBytes: Long) : SpaceCheck
    data class Insufficient(val requiredBytes: Long, val availableBytes: Long) : SpaceCheck
}

/* ------------------------------------------------------------------------- */
/* Destination helper                                                        */
/* ------------------------------------------------------------------------- */

object DownloadsDestination {

    /**
     * Produce the destination target for a receive operation.
     *
     * - API >= 29: inserts a pending row into MediaStore.Downloads and returns
     *   its opaque content:// [Uri]. No storage permission is requested.
     * - API <= 28: returns a [OutputTarget.NeedsSaf] request; the caller launches
     *   `ActivityResultContracts.CreateDocument(mime)` with the suggested name.
     *   No raw external-storage path is ever constructed or requested.
     *
     * [safeDisplayName] is expected to already be safe (UI supplies safe names
     * only), but it is sanitised again here defensively.
     */
    fun createOutputUri(
        context: Context,
        safeDisplayName: String,
        mime: String,
    ): OutputTarget {
        val name = uniqueDisplayName(safeDisplayName, knownDownloadNames(context, safeDisplayName))
        val mimeType = mime.ifBlank { "application/octet-stream" }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values)
                ?: throw IOException("STORAGE: unable to create Downloads entry")
            return OutputTarget.MediaStore(uri)
        }

        // API <= 28: SAF only. Nothing is logged (no file names, paths or URIs).
        return OutputTarget.NeedsSaf(
            CreateDocumentRequest(mimeType = mimeType, suggestedDisplayName = name)
        )
    }

    /**
     * Best-effort lookup of already-used names for collision avoidance.
     * Queries are wrapped: on any SecurityException (e.g. an OEM restricting
     * MediaStore visibility) we degrade to an empty set and still never request
     * a broad permission. Only DISPLAY_NAME is read; no paths are exposed.
     */
    private fun knownDownloadNames(context: Context, base: String): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptySet()
        return try {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
            val stem = splitName(sanitizeDisplayName(base)).stem
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("$stem%")
            resolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (idx < 0) emptySet()
                else buildSet {
                    while (cursor.moveToNext()) {
                        cursor.getString(idx)?.let { add(it) }
                    }
                }
            } ?: emptySet()
        } catch (_: SecurityException) {
            emptySet()
        }
    }

    /**
     * Clear IS_PENDING after bytes have been written to a MediaStore target.
     * Returns false only if the update failed. No file names or URIs logged.
     */
    fun finalizeOutput(context: Context, uri: Uri, sizeBytes: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                if (sizeBytes >= 0) put(MediaStore.MediaColumns.SIZE, sizeBytes)
            }
            context.contentResolver.update(uri, values, null, null) >= 0
        } catch (_: SecurityException) {
            false
        }
    }

    /**
     * Check free space on the volume that backs app-owned external storage
     * (the same shared storage that hosts Downloads). Uses StatFs only — no
     * file is opened, no path is surfaced to the UI, no permission requested.
     */
    fun checkFreeSpace(context: Context, requiredBytes: Long): SpaceCheck {
        val dir = context.getExternalFilesDir(null) ?: context.cacheDir
        val stats = StatFs(dir.path)
        val available = stats.availableBytes
        return if (available < requiredBytes) {
            SpaceCheck.Insufficient(requiredBytes, available)
        } else {
            SpaceCheck.Ok(available)
        }
    }

    /**
     * Convenience: throws [InsufficientSpaceException] when space is short.
     * Maps directly to FailureCategory.INSUFFICIENT_SPACE in the coordinator.
     */
    @Throws(InsufficientSpaceException::class)
    fun requireFreeSpace(context: Context, requiredBytes: Long): Long {
        return when (val result = checkFreeSpace(context, requiredBytes)) {
            is SpaceCheck.Ok -> result.availableBytes
            is SpaceCheck.Insufficient ->
                throw InsufficientSpaceException(result.requiredBytes, result.availableBytes)
        }
    }

    /** Build the ACTION_CREATE_DOCUMENT intent for the fallback (CONTRACTS §4). */
    fun createDocumentIntent(request: CreateDocumentRequest): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = request.mimeType
            putExtra(Intent.EXTRA_TITLE, sanitizeDisplayName(request.suggestedDisplayName))
        }
}
