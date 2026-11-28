package wormhole.core.transfer.validation

import wormhole.core.transfer.api.TransferError
import java.io.File

/**
 * Fail-closed validation of untrusted filenames and relative paths.
 * Used for both individual files and directory ZIP entries.
 */
object PathSafety {
    data class Limits(
        val maxNameLength: Int = 255,
        val maxPathLength: Int = 1024,
        val maxNesting: Int = 32,
        val maxFiles: Int = 10_000,
        val maxTotalBytes: Long = 100L * 1024 * 1024 * 1024,
    )

    /** Validate a relative path from the peer; returns normalized '/' separated path. */
    fun validateRelativePath(raw: String, limits: Limits = Limits()): String {
        if (raw.isEmpty()) throw TransferError.UnsafePath("empty path")
        if (raw.length > limits.maxPathLength) throw TransferError.UnsafePath("path too long")
        if (raw.contains('\u0000')) throw TransferError.UnsafePath("NUL in path")
        if (raw.startsWith('/') || raw.startsWith('\\')) throw TransferError.UnsafePath("absolute path")
        if (Regex("^[A-Za-z]:").containsMatchIn(raw)) throw TransferError.UnsafePath("drive prefix")
        val normalized = raw.replace('\\', '/')
        val parts = normalized.split('/')
        if (parts.size > limits.maxNesting) throw TransferError.UnsafePath("excessive nesting")
        val out = ArrayList<String>(parts.size)
        for (part in parts) {
            when (part) {
                "", "." -> continue
                ".." -> throw TransferError.UnsafePath("parent traversal")
            }
            if (part.length > limits.maxNameLength) throw TransferError.UnsafePath("name too long")
            if (part == "CON" || part == "PRN" || part == "AUX" || part == "NUL" ||
                Regex("^(COM[1-9]|LPT[1-9])(\\..*)?$", RegexOption.IGNORE_CASE).matches(part)) {
                throw TransferError.UnsafePath("reserved name: $part")
            }
            out.add(part)
        }
        if (out.isEmpty()) throw TransferError.UnsafePath("no path components")
        return out.joinToString("/")
    }

    /** Ensure target resolves inside root even when symlinks exist. */
    fun ensureContained(root: File, target: File) {
        val canonicalRoot = root.canonicalFile
        val canonicalTarget = target.canonicalFile
        if (!canonicalTarget.path.startsWith(canonicalRoot.path + File.separator) &&
            canonicalTarget.path != canonicalRoot.path) {
            throw TransferError.UnsafePath("destination escapes root")
        }
    }

    /** Never allow a path whose existing component is a symlink pointing outside root. */
    fun ensureNoSymlinkEscape(root: File, relativePath: String) {
        var cursor: File = root.canonicalFile
        for (part in relativePath.split('/')) {
            cursor = File(cursor, part)
            if (java.nio.file.Files.isSymbolicLink(cursor.toPath())) {
                val resolved = cursor.toPath().toRealPath()
                if (!resolved.startsWith(root.canonicalFile.toPath())) {
                    throw TransferError.UnsafePath("symlink escape: $part")
                }
            }
        }
    }

    fun validateMetadataSize(size: Long) {
        if (size < 0) throw TransferError.InvalidOffer("negative size")
        if (size > Long.MAX_VALUE / 2) throw TransferError.InvalidOffer("size overflow")
    }

    fun validateStructure(files: List<Pair<String, Long>>, limits: Limits = Limits()) {
        if (files.size > limits.maxFiles) throw TransferError.ResourceLimitExceeded("too many files")
        var total = 0L
        val seen = HashSet<String>()
        for ((path, size) in files) {
            validateRelativePath(path, limits)
            validateMetadataSize(size)
            if (!seen.add(path)) throw TransferError.DestinationConflict(path)
            total = Math.addExact(total, size)
            if (total > limits.maxTotalBytes) throw TransferError.ResourceLimitExceeded("total size")
        }
    }
}
