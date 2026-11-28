@file:Suppress("unused")

package io.wormhole.android.platform.sharing

import android.content.Intent
import android.net.Uri

/*
 * Stage 6 / CONTRACTS.md §6 — outbound share-sheet helper (Team E4).
 *
 * Ownership: ONLY this file. It exposes the app as a share target and builds
 * ACTION_SEND intents carrying user-granted content:// URIs, and builds an
 * ACTION_CREATE_DOCUMENT request through the existing DocumentManager seam.
 *
 * Hard rules enforced here:
 *  - §6/§9: NO broad storage permission is requested or implied. Access comes
 *    solely from the URI grant carried on the intent, narrowed with
 *    FLAG_GRANT_READ_URI_PERMISSION (never FLAG_GRANT_WRITE_URI_PERMISSION).
 *  - §4: content:// URIs are OPAQUE. This file never reads `Uri.path`, never
 *    converts a URI to a file, and never logs a full URI or its token.
 *  - §6: untrusted display names are sanitized before use; MIME types are
 *    validated against a strict grammar; item count (<=100) and per-item size
 *    (<=4 GiB) limits are applied before an intent is built.
 *  - Diagnostics contain only fixed error labels and non-sensitive numbers.
 *
 * Pure layer (buildShareIntentSpec, validateOutgoingMime, sanitizeShareName,
 * checkOutgoingItem, buildCreateDocumentSpec, SHARE_POLICY) has no Android
 * runtime dependency except the `Uri` value type, is deterministic, performs
 * no I/O, and is JVM-unit-testable. The thin Android layer converts a Spec
 * into an Intent and parses incoming share intents using those pure helpers.
 */

/* ------------------------------------------------------------------------- */
/* Pure policy + specification types (JVM-testable)                          */
/* ------------------------------------------------------------------------- */

/** Secret-free, immutable share policy constants (CONTRACTS §6). */
object SharePolicy {
    /** Maximum number of items accepted in one ACTION_SEND_MULTIPLE batch. */
    const val MAX_ITEM_COUNT: Int = 100

    /** Maximum bytes per item: 4 GiB. */
    const val MAX_ITEM_BYTES: Long = 4L * 1024L * 1024L * 1024L

    /** Maximum characters of a safe display name. */
    const val MAX_NAME_LENGTH: Int = 128

    /** Only content scheme URIs may be shared; file:// is rejected outright. */
    const val REQUIRED_SCHEME: String = "content"

    /**
     * Broad-access flags are forbidden. The only flag we ever set for an
     * outgoing share is FLAG_GRANT_READ_URI_PERMISSION; no write or persistable
     * grant is propagated to the target app.
     */
    const val ALLOWED_GRANT_FLAGS: Int = 1 // Intent.FLAG_GRANT_READ_URI_PERMISSION bit
}

/**
 * Valid, already-policy-checked inputs for an outgoing ACTION_SEND intent.
 * Holds only an opaque URI string — never a filesystem path.
 */
data class ShareIntentSpec(
    val action: String,
    val type: String,
    val displayName: String,
    val uriString: String,
    val grantReadPermission: Boolean,
    val sizeBytes: Long,
) {
    init {
        require(action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE) {
            "unsupported share action"
        }
        require(grantReadPermission) { "share requires a read URI grant" }
    }
}

/** A validated ACTION_CREATE_DOCUMENT request; URI is produced by SAF later. */
data class CreateDocumentSpec(
    val mimeType: String,
    val suggestedDisplayName: String,
)

/** Typed, secret-free outcome of MIME validation. */
sealed interface MimeValidation {
    data object Valid : MimeValidation
    /** Fixed label only; never echoes the rejected value (may be sensitive). */
    data object Invalid : MimeValidation
}

/** Typed, secret-free outcome of validating one outgoing item. */
sealed interface OutgoingItemValidation {
    data object Valid : OutgoingItemValidation
    data object InvalidScheme : OutgoingItemValidation
    data object InvalidName : OutgoingItemValidation
    data object InvalidMime : OutgoingItemValidation
    data object TooLarge : OutgoingItemValidation
}

/** Typed, secret-free outcome of parsing an incoming share intent. */
sealed interface IncomingShare {
    /** A batch of opaque content:// URIs plus a safe label and validated MIME. */
    data class Items(
        val uris: List<Uri>,
        val displayName: String,
        val mimeType: String,
    ) : IncomingShare

    /** EXTRA_TEXT-only shares are supported without any URI access. */
    data class Text(val text: String) : IncomingShare

    /** Fixed label only; no rejected content is retained or logged. */
    data object Rejected : IncomingShare
}

/* ------------------------------------------------------------------------- */
/* Pure functions                                                            */
/* ------------------------------------------------------------------------- */

/**
 * Validate an outgoing MIME type with a strict grammar: `type/subtype` plus
 * optional `; parameter=value` tokens. Wildcards in the *type* segment and
 * control/whitespace characters are rejected. The Android contract allows
 * `* / *` for the intent-filter only, never for an actual shared payload.
 *
 * Does not echo the input on failure, so it is safe to call from logged paths.
 */
fun validateOutgoingMime(mime: String): MimeValidation {
    if (mime.length !in 3..255) return MimeValidation.Invalid
    if (mime.any { it.isISOControl() || it.isWhitespace() }) return MimeValidation.Invalid

    val typeSubtype = mime.substringBefore(';')
    val parts = typeSubtype.split('/')
    if (parts.size != 2) return MimeValidation.Invalid
    val (type, subtype) = parts
    if (type.isEmpty() || subtype.isEmpty()) return MimeValidation.Invalid
    if (type == "*" || subtype == "*") return MimeValidation.Invalid
    if (!isMimeToken(type) || !isMimeToken(subtype)) return MimeValidation.Invalid

    // Optional parameters must be well-formed and carry no control chars.
    val remainder = mime.substringAfter(';', "")
    if (remainder.isNotEmpty()) {
        for (parameter in remainder.split(';')) {
            if (parameter.isEmpty()) return MimeValidation.Invalid
            val assignment = parameter.split('=', limit = 2)
            if (assignment.size != 2 || !isMimeToken(assignment[0])) return MimeValidation.Invalid
            if (assignment[1].isEmpty()) return MimeValidation.Invalid
        }
    }
    return MimeValidation.Valid
}

private fun isMimeToken(token: String): Boolean = token.all { ch ->
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
        ch == '!' || ch == '#' || ch == '$' || ch == '&' || ch == '-' ||
        ch == '^' || ch == '_' || ch == '.' || ch == '+' || ch == '*'
}

/**
 * Produce a safe display label from an untrusted name. Path separators,
 * control characters, bidi overrides and leading dots are removed; whitespace
 * is collapsed. The result is a label, never a path or locator.
 */
fun sanitizeShareName(raw: String): String {
    val cleaned = buildString(raw.length.coerceAtMost(SharePolicy.MAX_NAME_LENGTH * 4)) {
        var pendingSpace = false
        for (ch in raw) {
            when {
                ch == '/' || ch == '\\' || ch == '\u0000' ||
                    ch == '\u202E' || ch == '\u202D' ||
                    ch.isISOControl() || ch.isSurrogate() -> pendingSpace = true

                ch.isWhitespace() -> pendingSpace = true

                else -> {
                    if (pendingSpace && isNotEmpty()) append(' ')
                    pendingSpace = false
                    append(ch)
                    if (length >= SharePolicy.MAX_NAME_LENGTH) return@buildString
                }
            }
        }
    }.trim().trimStart('.', ' ').trim()
    return cleaned.ifEmpty { "shared-file" }
}

/**
 * Pure core of [buildShareIntent]: policy-check one item and return its spec.
 *
 * No Android API calls, no I/O. [uriString] is treated as an opaque handle;
 * only its scheme is checked (via prefix, case-insensitive) — it is never
 * parsed into a path and never logged.
 */
fun buildShareIntentSpec(
    safeName: String,
    mime: String,
    uriString: String,
    sizeBytes: Long = -1L,
): ShareIntentSpec {
    val name = sanitizeShareName(safeName)
    require(name.isNotBlank()) { "invalid name" }
    require(validateOutgoingMime(mime) === MimeValidation.Valid) { "invalid mime" }
    require(isContentUri(uriString)) { "invalid uri scheme" }
    require(sizeBytes <= SharePolicy.MAX_ITEM_BYTES) { "item exceeds size limit" }
    return ShareIntentSpec(
        action = Intent.ACTION_SEND,
        type = mime,
        displayName = name,
        uriString = uriString,
        grantReadPermission = true,
        sizeBytes = sizeBytes,
    )
}

/** True when [uriString] is an opaque `content://` URI (no path inspection). */
fun isContentUri(uriString: String): Boolean =
    uriString.length > "content://".length &&
        uriString.startsWith("content://", ignoreCase = true)

/** Pure validation of a single outgoing item. Fixed labels only. */
fun checkOutgoingItem(uriString: String, mime: String, sizeBytes: Long): OutgoingItemValidation = when {
    !isContentUri(uriString) -> OutgoingItemValidation.InvalidScheme
    validateOutgoingMime(mime) !== MimeValidation.Valid -> OutgoingItemValidation.InvalidMime
    sizeBytes > SharePolicy.MAX_ITEM_BYTES -> OutgoingItemValidation.TooLarge
    else -> OutgoingItemValidation.Valid
}

/** Pure check of a whole batch's item count. Fixed labels only. */
fun checkOutgoingBatch(itemCount: Int): OutgoingItemValidation =
    if (itemCount in 1..SharePolicy.MAX_ITEM_COUNT) OutgoingItemValidation.Valid
    else OutgoingItemValidation.TooLarge // count violation reported under the size/count limit label

/** Pure builder for an ACTION_CREATE_DOCUMENT request via DocumentManager. */
fun buildCreateDocumentSpec(rawName: String, mime: String): CreateDocumentSpec {
    require(validateOutgoingMime(mime) === MimeValidation.Valid) { "invalid mime" }
    return CreateDocumentSpec(
        mimeType = mime,
        suggestedDisplayName = sanitizeShareName(rawName),
    )
}

/* ------------------------------------------------------------------------- */
/* Thin Android layer                                                        */
/* ------------------------------------------------------------------------- */

/**
 * Pure, JVM-testable share-intent description built from an opaque URI string.
 *
 * This is the string form of [buildShareIntent]; it performs no Android calls
 * and no I/O. The returned spec records that exactly one narrow read grant is
 * required and that no broad storage access may be requested.
 */
fun buildShareIntent(
    safeName: String,
    mime: String,
    uriString: String,
    sizeBytes: Long = -1L,
): ShareIntentSpec = buildShareIntentSpec(safeName, mime, uriString, sizeBytes)

/**
 * Build an ACTION_SEND intent for a single opaque content:// URI.
 *
 * Only FLAG_GRANT_READ_URI_PERMISSION is set (§6): the receiving app gets
 * narrowly scoped read access to exactly this URI, with no write, no persist,
 * no ClipData broadcast of additional URIs, and no broad storage permission.
 * The caller must hold a valid grant on [uri] (e.g. from SAF).
 */
fun buildAndroidShareIntent(safeName: String, mime: String, uri: Uri): Intent {
    val spec = buildShareIntentSpec(safeName, mime, uri.toString())
    return Intent(Intent.ACTION_SEND).apply {
        type = spec.type
        putExtra(Intent.EXTRA_SUBJECT, spec.displayName)
        putExtra(Intent.EXTRA_STREAM, uri)
        setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/**
 * Build a chooser for [intent]. The chooser itself carries no URI grant;
 * the wrapped intent does, narrowed to read-only. No broad flags are added.
 */
fun buildChooser(intent: Intent): Intent =
    Intent.createChooser(intent, null).apply {
        // The wrapped intent already holds FLAG_GRANT_READ_URI_PERMISSION.
        // Do not add FLAG_GRANT_WRITE or persistable flags here.
    }

/**
 * Build the ACTION_CREATE_DOCUMENT intent through the existing
 * [io.wormhole.android.platform.storage.DocumentManager] seam: the pure spec
 * is handed to `createDocument(mime, name)`, which launches SAF. Returns the
 * validated spec so callers can persist/observe without ever seeing a path.
 */
fun requestOutputDocument(
    documentManager: io.wormhole.android.platform.storage.DocumentManager,
    rawName: String,
    mime: String,
): CreateDocumentSpec {
    val spec = buildCreateDocumentSpec(rawName, mime)
    documentManager.createDocument(spec.mimeType, spec.suggestedDisplayName)
    return spec
}

/**
 * Validate and parse an incoming ACTION_SEND / ACTION_SEND_MULTIPLE intent.
 *
 * - Rejects unexpected actions and non-content URIs (file paths never cross).
 * - Validates MIME, item count (<=100), and per-item size (<=4 GiB) via the
 *   pure helpers. Size is read from EXTRA_SIZE only when supplied; providers
 *   are not queried here (no I/O in the parsing step).
 * - Derives a safe display name from untrusted EXTRA_SUBJECT/ClipData labels.
 * - Maps revoked-grant exceptions at the caller boundary; this function never
 *   logs URIs, names, or rejected content.
 */
fun parseIncomingShare(intent: Intent): IncomingShare {
    val action = intent.action
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
        return IncomingShare.Rejected
    }

    val mime = intent.type ?: return IncomingShare.Rejected
    if (validateOutgoingMime(mime) !== MimeValidation.Valid) return IncomingShare.Rejected

    val rawName = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "shared-file"
    val safeName = sanitizeShareName(rawName)

    if (action == Intent.ACTION_SEND && !intent.hasExtra(Intent.EXTRA_STREAM)) {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        return if (text != null) IncomingShare.Text(text) else IncomingShare.Rejected
    }

    val uriList = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        ?: intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { listOf(it) }
        ?: emptyList()

    val clipUris = intent.clipData?.let { clip ->
        (0 until clip.itemCount).mapNotNull { index ->
            clip.getItemAt(index)?.uri
        }
    } ?: emptyList()

    val uris = (uriList + clipUris).distinctBy { it.toString() }
    if (uris.isEmpty() || uris.size > SharePolicy.MAX_ITEM_COUNT) return IncomingShare.Rejected
    if (uris.any { !isContentUri(it.toString()) }) return IncomingShare.Rejected

    val size = intent.getLongExtra(EXTRA_ITEM_SIZE_BYTES, -1L)
    if (size > SharePolicy.MAX_ITEM_BYTES) return IncomingShare.Rejected

    return IncomingShare.Items(uris, safeName, mime)
}

/** Optional size hint extra; consumers may set it from SAF metadata. */
const val EXTRA_ITEM_SIZE_BYTES: String = "io.wormhole.android.share.EXTRA_ITEM_SIZE_BYTES"
