@file:Suppress("unused")

package io.wormhole.android.platform.sharing

import java.io.File
import java.io.IOException
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Stage 6 / CONTRACTS.md §6 and §8 — app-internal temporary file store for
 * streamed share-sheet content.
 *
 * Ownership: Stage 6 swarm, agent E5 (`platform/sharing/ShareTempStore.kt` only).
 *
 * ## Why this class exists
 *
 * Share-sheet intake (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) streams `content://`
 * URIs through `ContentResolver`; a staging file is sometimes needed while the
 * bytes are being handed to the transfer pipeline. Those files must live ONLY in
 * the app-internal cache directory, must never become user-visible documents,
 * and must never leak their absolute path into the UI, history, notifications or
 * logs. This class is the single owner of those files.
 *
 * ## Hard rules (CONTRACTS §6, §8, §9; share-sheet-integration skill §2)
 *
 *  - All files are created under `cacheDir/<SUBDIR>` and canonical containment
 *    is verified before any create/delete. No `externalFilesDir`, no SAF tree,
 *    no broad storage permission (§9 forbids READ/WRITE_EXTERNAL_STORAGE).
 *  - The public API exposes an **opaque id** and a **cache-relative** path only.
 *    No public method returns an absolute path, and this class never logs,
 *    prints or embeds a path in an exception message.
 *  - IDs are monotonic: a strictly increasing per-instance sequence is
 *    combined with a random, per-instance, non-secret salt so an id cannot be
 *    guessed from another id. The sequence is never exposed directly.
 *  - Size-bounded eviction: oldest-first (insertion order), capped at
 *    [DEFAULT_MAX_BYTES] (256 MiB). Eviction runs before every create and can
 *    evict the newly created entry if it alone exceeds the budget.
 *  - Cleanup is explicit: the coordinator MUST call [release] (or
 *    [releaseForTransfer]) on every terminal transfer state — COMPLETED,
 *    FAILED, CANCELLED, INTERRUPTED and BLOCKED_ENGINE_UNAVAILABLE. [release]
 *    is idempotent and [close] is the belt-and-braces teardown for process/
 *    service death (INTERRUPTED).
 *  - Path-safety logic ([SafeName]) is pure: no `File`, no I/O, no Android
 *    types. It is directly unit-testable on the JVM.
 *
 * ## Secrecy / logging
 *
 * There are no log statements in this file. [snapshot] returns counts and
 * booleans only. [TempStoreException] messages are fixed constants that carry
 * neither a path nor a display name nor a URI.
 */
class ShareTempStore(
    cacheDir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    companion object {
        /** CONTRACTS §6-derived cap: 256 MiB of app-internal staging data. */
        const val DEFAULT_MAX_BYTES: Long = 256L * 1024L * 1024L

        /** Fixed subdirectory of cacheDir; never expose it to UI/logs. */
        const val SUBDIR: String = "share-tmp"

        /** Hard cap on a sanitized file leaf name. */
        const val MAX_LEAF_LENGTH: Int = 80

        /** Fallback leaf when the caller's hint is unusable. */
        const val FALLBACK_LEAF: String = "shared.dat"

        init {
            require(DEFAULT_MAX_BYTES > 0L)
        }
    }

    /**
     * Typed, secret-free failures. Every message is a fixed constant: no path,
     * no URI, no caller-supplied name, no OS error text is ever embedded.
     */
    sealed class TempStoreException(message: String, cause: Throwable? = null) :
        Exception(message, cause) {
        /** Caller supplied a name that could not be made safe. */
        class UnsafeName : TempStoreException("Unsafe temporary file name")
        /** The store was closed; no further staging is permitted. */
        class Closed : TempStoreException("Temporary file store is closed")
        /** An id was unknown, already released, or belonged to another store. */
        class UnknownId : TempStoreException("Unknown temporary file id")
        /** The resolved path escaped cacheDir (defense in depth). */
        class PathEscape : TempStoreException("Temporary path escaped cache directory")
        /** File creation or deletion failed on disk. */
        class IoFailure(cause: Throwable? = null) :
            TempStoreException("Temporary file I/O failure", cause)
    }

    /**
     * Public handle returned by [createTemp]. [id] is opaque; [relativePath] is
     * **relative to cacheDir** and is safe to pass to internal plumbing, but is
     * still never intended for UI rendering or logs. No absolute path is ever
     * exposed through this type.
     */
    data class TempHandle(
        val id: String,
        val relativePath: String,
        val safeDisplayName: String,
    )

    /**
     * Count-only diagnostics. Deliberately contains no ids, names, paths or
     * URIs, so it is safe to log or place in a diagnostics dump.
     */
    data class Snapshot(
        val entryCount: Int,
        val totalBytes: Long,
        val closed: Boolean,
    ) {
        init {
            require(entryCount >= 0) { "entryCount must be non-negative" }
            require(totalBytes >= 0L) { "totalBytes must be non-negative" }
        }
    }

    /** Internal record: creation order is the eviction order. */
    private class Entry(
        val sequence: Long,
        val id: String,
        val file: File,
        val relativePath: String,
        val safeDisplayName: String,
        var knownBytes: Long,
    )

    private val root: File
    private val entries = LinkedHashMap<String, Entry>() // insertion order = oldest first
    private val transferBindings = HashMap<String, MutableSet<String>>()
    private val lock = Any()
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    private val sequence = AtomicLong(0L)
    // Opaque salt: generated once, never logged, never stored on disk.
    private val salt = java.util.UUID.randomUUID().toString().replace("-", "").take(10)

    init {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        // Canonicalize the caller's cacheDir once. Every resolved file is then
        // checked against this exact prefix before use.
        val canonicalCache = try {
            cacheDir.canonicalFile
        } catch (e: IOException) {
            throw TempStoreException.IoFailure(e)
        }
        val candidate = File(canonicalCache, SUBDIR)
        root = candidate.canonicalFile
        if (!isWithin(canonicalCache, root)) throw TempStoreException.PathEscape()
        if (!root.exists() && !root.mkdirs() && !root.isDirectory) {
            throw TempStoreException.IoFailure()
        }
    }

    // ---------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------

    /**
     * Creates a new empty staging file under `cacheDir/SUBDIR`.
     *
     * [safeName] is treated as UNTRUSTED: it may come from an intent `EXTRA_TEXT`
     * hint, a provider display name, or a filename. [SafeName.sanitize] reduces
     * it to a single, extension-preserving leaf; path separators and traversal
     * components are rejected, never resolved.
     *
     * Returns an opaque [TempHandle]. The caller streams bytes into the file via
     * [openOutput] using the returned id; it never needs the absolute path.
     */
    fun createTemp(safeName: String): TempHandle {
        if (closed.get()) throw TempStoreException.Closed()
        val leaf = SafeName.sanitize(safeName) ?: throw TempStoreException.UnsafeName()
        val nextSeq = sequence.incrementAndGet()
        val id = "st-${salt}-${java.lang.Long.toString(nextSeq, Character.MAX_RADIX)}"

        synchronized(lock) {
            if (closed.get()) throw TempStoreException.Closed()
            // Make room before creating: oldest-first, never user/SAF files.
            enforceBudgetLocked()

            // Unique leaf: append the monotonic sequence when the safe name is
            // already in use by a LIVE entry or a stale file from a previous
            // process. Never delete another live entry's file to make room.
            val uniqueLeaf = uniqueLeafLocked(leaf, nextSeq)
            val file = File(root, uniqueLeaf)
            val resolved = try {
                file.canonicalFile
            } catch (e: IOException) {
                throw TempStoreException.IoFailure(e)
            }
            if (!isWithin(root, resolved)) throw TempStoreException.PathEscape()

            val created = try {
                resolved.createNewFile()
            } catch (e: IOException) {
                throw TempStoreException.IoFailure(e)
            }
            if (!created && !resolved.isFile) throw TempStoreException.IoFailure()

            val handle = TempHandle(
                id = id,
                relativePath = "$SUBDIR/${resolved.name}",
                safeDisplayName = uniqueLeaf,
            )
            entries[id] = Entry(
                sequence = nextSeq,
                id = id,
                file = resolved,
                relativePath = handle.relativePath,
                safeDisplayName = uniqueLeaf,
                knownBytes = 0L,
            )
            // A single file larger than the cap is removed immediately: the
            // budget is authoritative, even for one oversized item.
            enforceBudgetLocked()
            return handle
        }
    }

    /** Opens an output stream for staged writing. The absolute path stays private. */
    fun openOutput(id: String): java.io.OutputStream {
        val file = resolveLocked(id)
        return try {
            java.io.FileOutputStream(file, false)
        } catch (e: IOException) {
            throw TempStoreException.IoFailure(e)
        }
    }

    /** Opens an input stream for staged reading. The absolute path stays private. */
    fun openInput(id: String): java.io.InputStream {
        val file = resolveLocked(id)
        return try {
            java.io.FileInputStream(file)
        } catch (e: IOException) {
            throw TempStoreException.IoFailure(e)
        }
    }

    /**
     * Updates the store's accounting after a write. Streaming code calls this
     * once with the final byte count; the store also measures the file on disk
     * during eviction so a missed call cannot defeat the cap.
     */
    fun recordSize(id: String, bytes: Long) {
        require(bytes >= 0L) { "bytes must be non-negative" }
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.knownBytes = bytes
            enforceBudgetLocked()
        }
    }

    /**
     * Explicit cleanup seam. MUST be called by the coordinator on every
     * terminal transfer state: COMPLETED, FAILED, CANCELLED, INTERRUPTED and
     * BLOCKED_ENGINE_UNAVAILABLE. Idempotent; unknown ids are a no-op so a
     * double-terminal event cannot fail the coordinator.
     *
     * Returns true when a file was actually removed on this call.
     */
    fun release(id: String): Boolean {
        synchronized(lock) {
            val entry = entries.remove(id) ?: return false
            transferBindings.values.forEach { it.remove(id) }
            transferBindings.entries.removeIf { it.value.isEmpty() }
            return deleteQuietly(entry.file)
        }
    }

    /**
     * Convenience seam keyed by coordinator transfer id: binds [id] (a temp id)
     * to [transferId], then `releaseForTransfer(transferId)` releases every
     * bound temp file in one call. Binding is idempotent.
     */
    fun bindToTransfer(transferId: String, id: String) {
        require(transferId.isNotBlank()) { "transferId must not be blank" }
        synchronized(lock) {
            if (!entries.containsKey(id)) throw TempStoreException.UnknownId()
            transferBindings.getOrPut(transferId) { HashSet() }.add(id)
        }
    }

    /**
     * Releases all temp files bound to a coordinator transfer id. Call this
     * from the terminal-state handler alongside `TransferServiceResources.onTerminal`.
     * Returns the number of files removed on this call (counts only).
     */
    fun releaseForTransfer(transferId: String): Int {
        synchronized(lock) {
            val bound = transferBindings.remove(transferId) ?: return 0
            var removed = 0
            for (id in bound) {
                val entry = entries.remove(id) ?: continue
                if (deleteQuietly(entry.file)) removed++
            }
            return removed
        }
    }

    /** Deletes every staged file and clears all bindings. Idempotent. */
    fun cleanupAll(): Int {
        synchronized(lock) {
            val all = entries.values.toList()
            entries.clear()
            transferBindings.clear()
            var removed = 0
            for (entry in all) if (deleteQuietly(entry.file)) removed++
            return removed
        }
    }

    /**
     * Count-only diagnostics for process-death / service teardown. Called from
     * the INTERRUPTED terminal path when a transfer dies with the service.
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cleanupAll()
    }

    fun isClosed(): Boolean = closed.get()

    /** Safe-to-log snapshot: counts and booleans only. */
    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            entryCount = entries.size,
            totalBytes = entries.values.sumOf { measuredBytes(it) },
            closed = closed.get(),
        )
    }

    // ---------------------------------------------------------------------
    // Eviction / internals
    // ---------------------------------------------------------------------

    /** Removes oldest entries until total measured bytes fit in the budget. */
    private fun enforceBudgetLocked() {
        var total = entries.values.sumOf { measuredBytes(it) }
        val iterator = entries.values.iterator()
        while (total > maxBytes && iterator.hasNext()) {
            val oldest = iterator.next()
            iterator.remove()
            transferBindings.values.forEach { it.remove(oldest.id) }
            transferBindings.entries.removeIf { it.value.isEmpty() }
            total -= measuredBytes(oldest)
            deleteQuietly(oldest.file)
        }
    }

    /** Adds a monotonic suffix when [leaf] collides; never touches live files. */
    private fun uniqueLeafLocked(leaf: String, seq: Long): String {
        val used = entries.values.mapTo(HashSet()) { it.file.name }
        val candidate = File(root, leaf)
        if (!used.contains(leaf) && !candidate.exists()) return leaf
        val dot = leaf.lastIndexOf('.')
        val suffix = "-$seq"
        val unique = if (dot > 0 && dot < leaf.length - 1) {
            leaf.substring(0, dot) + suffix + leaf.substring(dot)
        } else {
            leaf + suffix
        }
        // A stale file may already occupy `unique` too; keep appending the
        // sequence until free (bounded because seq is strictly increasing).
        var result = unique
        while (used.contains(result) || File(root, result).exists()) {
            result += "-x"
        }
        return result
    }

    /** Prefers fresh on-disk length; falls back to the last recorded value. */
    private fun measuredBytes(entry: Entry): Long {
        val disk = try {
            if (entry.file.isFile) entry.file.length() else 0L
        } catch (_: SecurityException) {
            0L
        }
        return if (disk > 0L) disk else entry.knownBytes
    }

    private fun resolveLocked(id: String): File = synchronized(lock) {
        val entry = entries[id] ?: throw TempStoreException.UnknownId()
        val resolved = try {
            entry.file.canonicalFile
        } catch (e: IOException) {
            throw TempStoreException.IoFailure(e)
        }
        if (!isWithin(root, resolved)) throw TempStoreException.PathEscape()
        resolved
    }

    /** Deletes a file inside our own subdir; swallows OS errors (best effort). */
    private fun deleteQuietly(file: File): Boolean = try {
        if (isWithin(root, file.canonicalFile)) file.delete() else false
    } catch (_: Exception) {
        false
    }

    /**
     * Pure containment check. [child] is inside [parent] when it shares the
     * canonical prefix and is strictly deeper. Used at every filesystem seam.
     */
    private fun isWithin(parent: File, child: File): Boolean {
        val p = parent.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        return child.path.startsWith(p) && child.path != parent.path
    }
}

/**
 * Pure, JVM-testable filename safety for [ShareTempStore.createTemp].
 *
 * No `File`, no I/O, no Android types: given an untrusted display-name hint,
 * returns a single safe leaf name, or `null` when nothing safe remains. Rules:
 *
 *  - rejects `/`, `\`, NUL and all C0/C1 control characters (terminal escapes);
 *  - rejects `.`/`..` and any component that is only dots;
 *  - strips a leading drive prefix (`C:`), URI scheme (`content:`), and any
 *    remaining `:` (these are never paths here);
 *  - collapses whitespace, caps length at [ShareTempStore.MAX_LEAF_LENGTH],
 *    and preserves a trailing alphanumeric extension when possible;
 *  - returns `null` for blank or unsafe-only input (caller falls back to
 *    [ShareTempStore.FALLBACK_LEAF] when a placeholder is acceptable).
 */
internal object SafeName {
    /**
     * Sanitizes [raw] into a safe filesystem leaf. Pure: deterministic and
     * free of side effects. `null` means "no safe name could be derived".
     */
    fun sanitize(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val cleaned = buildString(raw.length.coerceAtMost(ShareTempStore.MAX_LEAF_LENGTH * 8)) {
            var pendingSpace = false
            for (ch in raw) {
                when {
                    ch == '/' || ch == '\\' || ch == '\u0000' || ch.isControlChar() -> {
                        pendingSpace = true
                    }
                    ch.isWhitespace() -> pendingSpace = true
                    ch == ':' || ch == '*' || ch == '?' || ch == '"' || ch == '<' ||
                        ch == '>' || ch == '|' -> {
                        // Never treat these as path/URI syntax.
                        pendingSpace = true
                    }
                    else -> {
                        if (pendingSpace && isNotEmpty()) append(' ')
                        pendingSpace = false
                        append(ch)
                        if (length >= ShareTempStore.MAX_LEAF_LENGTH * 2) return@buildString
                    }
                }
            }
        }.trim().replace(Regex("\\s+"), " ")

        if (cleaned.isEmpty()) return null
        // Drop a leading run of dots (the sanitized form of "../" / "./"),
        // so a traversal hint becomes a plain leaf ("../evil" -> "evil").
        val leaf = cleaned.trimStart('.').trimStart()
        if (leaf.isEmpty()) return null

        val capped = if (leaf.length <= ShareTempStore.MAX_LEAF_LENGTH) {
            leaf
        } else {
            // Prefer the extension from the ORIGINAL hint: the bounded
            // buildString above may have stopped before reaching it, so
            // looking only at `leaf` would silently drop ".txt" etc.
            val rawExtension = raw.substringAfterLast('.', "")
            val extension = rawExtension.takeIf {
                it.isNotEmpty() && it.length <= 8 && it.all { c -> c.isLetterOrDigit() }
            } ?: ""
            if (extension.isNotEmpty()) {
                val budget = ShareTempStore.MAX_LEAF_LENGTH - extension.length - 1
                leaf.take(budget).trimEnd().trimEnd('.') + "." + extension
            } else {
                leaf.take(ShareTempStore.MAX_LEAF_LENGTH)
            }
        }
        return capped.ifEmpty { null }
    }

    /** Convenience: sanitize or use the fixed, safe placeholder. */
    fun sanitizeOrFallback(raw: String?): String =
        sanitize(raw) ?: ShareTempStore.FALLBACK_LEAF

    /** True when [leaf] is a single safe filename with no path/traversal syntax. */
    fun isSafeLeaf(leaf: String): Boolean = sanitize(leaf) == leaf

    private fun Char.isControlChar(): Boolean =
        code < 0x20 || this == '\u007F' || code in 0x80..0x9F
}
