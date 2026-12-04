package com.androidworkspace.runtime

import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.zip.GZIPInputStream

/**
 * Pure-Kotlin streaming tar and tar.gz archive extractor for Android.
 *
 * Implements POSIX ustar, GNU tar, and PAX extended header formats.
 * Special Android considerations handled:
 * - Emulates hardlinks as file copies (Android filesystems deny hardlink creation across UID boundaries).
 * - Symlinks created via android.system.Os.symlink.
 * - Restores Unix permissions via android.system.Os.chmod.
 * - Protects against directory traversal (zip slip attacks).
 */
object TarExtractor {

    private const val TAG = "TarExtractor"
    private const val BLOCK_SIZE = 512

    data class ExtractResult(
        val totalFiles: Int,
        val totalBytes: Long,
        val hardLinksEmulated: Int,
        val errors: List<String>
    ) {
        val isSuccess: Boolean get() = errors.isEmpty()
    }

    private data class DeferredDir(val file: File, val mode: Int, val mtime: Long)

    fun extract(
        archive: File,
        destinationDir: File,
        stripComponents: Int = 0,
        onProgress: ((count: Int, bytes: Long, name: String) -> Unit)? = null
    ): ExtractResult {
        if (!destinationDir.exists()) {
            destinationDir.mkdirs()
        }

        val destPath = destinationDir.toPath().toAbsolutePath().normalize()
        val destRealPath = destPath.toRealPath()
        var extractedCount = 0
        var totalBytes = 0L
        var hardLinksEmulated = 0
        val errors = mutableListOf<String>()
        val deferredDirs = mutableListOf<DeferredDir>()
        val hardLinkMap = mutableMapOf<String, File>()

        val rawInput = FileInputStream(archive)
        // BUG-022: Guard against resource leak if GZIPInputStream throws on corrupt headers
        val stream: InputStream = try {
            val isGzip = archive.name.endsWith(".gz") || archive.name.endsWith(".tgz")
            if (isGzip) {
                GZIPInputStream(BufferedInputStream(rawInput, 65536))
            } else {
                BufferedInputStream(rawInput, 65536)
            }
        } catch (e: Exception) {
            rawInput.close()
            throw e
        }

        var gnuLongName: String? = null
        var gnuLongLink: String? = null
        var paxPath: String? = null
        var paxLink: String? = null

        try {
            stream.use { input ->
                val header = ByteArray(BLOCK_SIZE)
                var zeroBlocks = 0

                while (true) {
                    if (!readFully(input, header)) break

                    if (isAllZeros(header)) {
                        zeroBlocks++
                        if (zeroBlocks >= 2) break
                        continue
                    }
                    zeroBlocks = 0

                    val rawName = readString(header, 0, 100)
                    val prefix = readString(header, 345, 155)
                    var fullName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                    gnuLongName?.let {
                        fullName = it
                        gnuLongName = null
                    }
                    paxPath?.let {
                        fullName = it
                        paxPath = null
                    }

                    var linkName = readString(header, 157, 100)
                    gnuLongLink?.let {
                        linkName = it
                        gnuLongLink = null
                    }
                    paxLink?.let {
                        linkName = it
                        paxLink = null
                    }

                    val typeFlag = header[156].toInt().toChar()
                    val mode = readOctal(header, 100, 8).toInt()
                    val size = readOctal(header, 124, 12)
                    if (size < 0L) {
                        throw java.io.IOException("Invalid negative or overflowing tar entry size: $size")
                    }
                    val mtime = readOctal(header, 136, 12)

                    when (typeFlag) {
                        'L' -> { // GNU Long Name
                            gnuLongName = readPayloadString(input, size)
                            continue
                        }
                        'K' -> { // GNU Long Link
                            gnuLongLink = readPayloadString(input, size)
                            continue
                        }
                        'x', 'g' -> { // PAX extended header
                            val paxData = readPayloadString(input, size)
                            paxPath = parsePax(paxData, "path") ?: paxPath
                            paxLink = parsePax(paxData, "linkpath") ?: paxLink
                            continue
                        }
                    }

                    val strippedPath = stripLeadingComponents(fullName, stripComponents)
                    if (strippedPath.isBlank() || strippedPath == ".") {
                        skipPadding(input, size)
                        continue
                    }

                    val targetPath = destPath.resolve(strippedPath.trimStart('/')).normalize()
                    if (!targetPath.startsWith(destPath)) {
                        Log.w(TAG, "Zip-slip attempt detected: $fullName")
                        errors.add("Zip-slip attempt detected: $fullName")
                        skipPadding(input, size)
                        continue
                    }
                    if (targetPath == destPath) {
                        if (typeFlag == '5') {
                            deferredDirs.add(DeferredDir(destinationDir, mode, mtime))
                        }
                        skipPadding(input, size)
                        continue
                    }
                    val targetFile = targetPath.toFile()

                    when (typeFlag) {
                        '5' -> { // Directory
                            if (Files.isSymbolicLink(targetPath) || !prepareSafeParent(destPath, destRealPath, targetPath)) {
                                Log.w(TAG, "Symlink traversal attempt detected for directory: $fullName")
                                errors.add("Symlink traversal attempt detected: $fullName")
                                skipPadding(input, size)
                                continue
                            }
                            targetFile.mkdirs()
                            if (Files.isSymbolicLink(targetPath) || !targetPath.toRealPath().startsWith(destRealPath)) {
                                Log.w(TAG, "Symlink traversal attempt detected after mkdirs: $fullName")
                                errors.add("Symlink traversal attempt detected: $fullName")
                                skipPadding(input, size)
                                continue
                            }
                            applyDirectoryPermissions(targetFile, mode)
                            deferredDirs.add(DeferredDir(targetFile, mode, mtime))
                            skipPadding(input, size)
                        }
                        '2' -> { // Symbolic link
                            val resolvedTarget = if (linkName.startsWith("/")) {
                                destPath.resolve(linkName.trimStart('/')).normalize()
                            } else {
                                val parentPath = targetPath.parent ?: destPath
                                parentPath.resolve(linkName).normalize()
                            }

                            if (!resolvedTarget.startsWith(destPath)) {
                                Log.w(TAG, "Symlink traversal attempt detected: $strippedPath -> $linkName")
                                errors.add("Symlink traversal detected for $strippedPath -> $linkName")
                                skipPadding(input, size)
                                continue
                            }

                            if (!prepareSafeParent(destPath, destRealPath, targetPath)) {
                                Log.w(TAG, "Symlink ancestor traversal attempt detected: $strippedPath")
                                errors.add("Symlink traversal detected for $strippedPath")
                                skipPadding(input, size)
                                continue
                            }
                            deleteIfExists(targetFile)
                            try {
                                Os.symlink(linkName, targetFile.absolutePath)
                            } catch (e: Exception) {
                                errors.add("Symlink error for $strippedPath -> $linkName: ${e.message}")
                            }
                            skipPadding(input, size)
                        }
                        '1' -> { // Hard link (materialise as copy)
                            val sourceStripped = stripLeadingComponents(linkName, stripComponents)
                            val sourcePath = destPath.resolve(sourceStripped.trimStart('/')).normalize()

                            if (!sourcePath.startsWith(destPath) || hasSymlinkAncestor(destPath, sourcePath)) {
                                Log.w(TAG, "Hardlink traversal attempt detected: $strippedPath -> $linkName")
                                errors.add("Hardlink traversal detected for $strippedPath -> $linkName")
                                skipPadding(input, size)
                                continue
                            }

                            if (!prepareSafeParent(destPath, destRealPath, targetPath)) {
                                Log.w(TAG, "Hardlink target traversal attempt detected: $strippedPath")
                                errors.add("Hardlink traversal detected for $strippedPath")
                                skipPadding(input, size)
                                continue
                            }
                            deleteIfExists(targetFile)
                            val sourceFile = (hardLinkMap[sourceStripped] ?: sourcePath.toFile())
                            val sourceFilePath = sourceFile.toPath()
                            if (sourceFile.exists() || Files.isSymbolicLink(sourceFilePath)) {
                                if (Files.isSymbolicLink(sourceFilePath) || !sourceFilePath.toRealPath().startsWith(destRealPath)) {
                                    Log.w(TAG, "Hardlink source symlink traversal detected: $strippedPath -> $linkName")
                                    errors.add("Hardlink traversal detected for $strippedPath -> $linkName")
                                } else {
                                    try {
                                        sourceFile.copyTo(targetFile, overwrite = true)
                                        // BUG-022: Restore file permissions on emulated hardlinks
                                        applyFilePermissions(targetFile, mode)
                                        hardLinkMap[strippedPath] = targetFile
                                        hardLinksEmulated++
                                    } catch (e: Exception) {
                                        errors.add("Hardlink copy error for $strippedPath: ${e.message}")
                                    }
                                }
                            } else {
                                errors.add("Hardlink source missing: $linkName")
                            }
                            skipPadding(input, size)
                        }
                        '0', '\u0000' -> { // Regular file
                            if (!prepareSafeParent(destPath, destRealPath, targetPath)) {
                                Log.w(TAG, "Symlink traversal attempt detected for file: $fullName")
                                errors.add("Symlink traversal attempt detected: $fullName")
                                skipPadding(input, size)
                                continue
                            }
                            deleteIfExists(targetFile)
                            FileOutputStream(targetFile).use { out ->
                                copyPayload(input, out, size)
                            }
                            applyFilePermissions(targetFile, mode)
                            hardLinkMap[strippedPath] = targetFile
                            extractedCount++
                            totalBytes += size
                            onProgress?.invoke(extractedCount, totalBytes, strippedPath)
                        }
                        else -> { // Other special entries (fifo, dev, etc.)
                            skipPadding(input, size)
                        }
                    }
                }
            }

            // Restore deferred directory permissions in reverse order
            for (dir in deferredDirs.asReversed()) {
                applyDirectoryPermissions(dir.file, dir.mode)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Extraction encountered an exception", e)
            errors.add("Extraction aborted: ${e.message}")
        }

        return ExtractResult(
            totalFiles = extractedCount,
            totalBytes = totalBytes,
            hardLinksEmulated = hardLinksEmulated,
            errors = errors
        )
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var read = 0
        while (read < buffer.size) {
            val count = input.read(buffer, read, buffer.size - read)
            if (count < 0) return false
            read += count
        }
        return true
    }

    private fun isAllZeros(header: ByteArray): Boolean {
        for (b in header) {
            if (b != 0.toByte()) return false
        }
        return true
    }

    private fun readString(buffer: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && buffer[end] != 0.toByte()) {
            end++
        }
        return String(buffer, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun readOctal(buffer: ByteArray, offset: Int, length: Int): Long {
        if (buffer[offset].toInt() and 0x80 != 0) {
            // Binary format (Base-256)
            if ((buffer[offset].toInt() and 0x40) != 0) {
                return -1L
            }
            var result = (buffer[offset].toInt() and 0x3F).toLong()
            for (i in offset + 1 until offset + length) {
                if (result > (Long.MAX_VALUE ushr 8)) {
                    return -1L
                }
                result = (result shl 8) or (buffer[i].toInt() and 0xFF).toLong()
            }
            return result
        }

        var result = 0L
        for (i in offset until offset + length) {
            val c = buffer[i].toInt().toChar()
            if (c in '0'..'7') {
                if (result > (Long.MAX_VALUE ushr 3)) {
                    return -1L
                }
                result = (result shl 3) or (c - '0').toLong()
            }
        }
        return result
    }

    private fun readPayloadString(input: InputStream, size: Long): String {
        // BUG-022: Prevent OOM and NegativeArraySizeException on corrupt PAX/GNU headers
        if (size < 0 || size > 1024 * 1024L) {
            throw java.io.IOException("Invalid header payload size: $size")
        }
        val buffer = ByteArray(size.toInt())
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        if (read < buffer.size) {
            throw java.io.IOException("Truncated header payload: expected ${buffer.size} bytes, got $read")
        }
        skipBlockPadding(input, size)
        return String(buffer, 0, read, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun copyPayload(input: InputStream, output: FileOutputStream, size: Long) {
        if (size < 0L) {
            throw java.io.IOException("Invalid negative tar entry size: $size")
        }
        val buffer = ByteArray(65536)
        var remaining = size
        while (remaining > 0) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val n = input.read(buffer, 0, toRead)
            if (n < 0) break
            output.write(buffer, 0, n)
            remaining -= n
        }
        // BUG-022: Detect truncated entries immediately rather than silently writing incomplete files
        if (remaining > 0) {
            throw java.io.IOException("Truncated tar archive entry: expected $size bytes, missing $remaining bytes")
        }
        skipBlockPadding(input, size)
    }

    private fun skipBlockPadding(input: InputStream, size: Long) {
        if (size < 0L) {
            throw java.io.IOException("Invalid negative tar entry size: $size")
        }
        val pad = (BLOCK_SIZE - (size % BLOCK_SIZE)) % BLOCK_SIZE
        if (pad > 0) {
            var left = pad
            val scratch = ByteArray(BLOCK_SIZE)
            while (left > 0) {
                val n = input.read(scratch, 0, left.toInt())
                if (n < 0) break
                left -= n
            }
        }
    }

    private fun skipPadding(input: InputStream, size: Long) {
        if (size < 0L) {
            throw java.io.IOException("Invalid negative tar entry size: $size")
        }
        var left = size
        val scratch = ByteArray(65536)
        while (left > 0) {
            val toRead = minOf(scratch.size.toLong(), left).toInt()
            val n = input.read(scratch, 0, toRead)
            if (n < 0) break
            left -= n
        }
        skipBlockPadding(input, size)
    }

    private fun stripLeadingComponents(path: String, count: Int): String {
        if (count <= 0) return path
        var current = path.trimStart('/')
        for (i in 0 until count) {
            val slash = current.indexOf('/')
            if (slash < 0) return ""
            current = current.substring(slash + 1)
        }
        return current
    }

    private fun parsePax(payload: String, key: String): String? {
        var idx = 0
        while (idx < payload.length) {
            val space = payload.indexOf(' ', idx)
            if (space < 0) break
            val len = payload.substring(idx, space).toIntOrNull() ?: break
            if (len <= space - idx || len > payload.length - idx) break
            val line = payload.substring(space + 1, idx + len).trimEnd('\n')
            val eq = line.indexOf('=')
            if (eq > 0 && line.substring(0, eq) == key) {
                return line.substring(eq + 1)
            }
            idx += len
        }
        return null
    }

    private fun applyFilePermissions(file: File, mode: Int) {
        try {
            val safeMode = mode and 0x1FF
            if (safeMode > 0) {
                Os.chmod(file.absolutePath, safeMode)
            }
        } catch (_: ErrnoException) {
            // Ignore chmod failures on restricted attributes
        }
    }

    private fun applyDirectoryPermissions(file: File, mode: Int) {
        try {
            // Enforce at least 0700 (u+rwx): 0x1C0, and strip setuid/setgid/sticky bits
            val safeMode = if (mode > 0) ((mode and 0x1FF) or 0x1C0) else 0x1C0
            Os.chmod(file.absolutePath, safeMode)
        } catch (_: ErrnoException) {
            file.setReadable(true, false)
            file.setWritable(true, false)
            file.setExecutable(true, false)
        }
    }

    private fun hasSymlinkAncestor(destPath: Path, path: Path): Boolean {
        if (!path.startsWith(destPath)) return true
        if (path == destPath) return false
        val rel = destPath.relativize(path)
        var current = destPath
        for (part in rel) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) {
                return true
            }
        }
        return false
    }

    private fun prepareSafeParent(destPath: Path, destRealPath: Path, targetPath: Path): Boolean {
        val parentPath = targetPath.parent ?: return false
        if (!parentPath.startsWith(destPath)) return false
        if (hasSymlinkAncestor(destPath, parentPath)) return false

        var existing: Path? = parentPath
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            if (existing == destPath) break
            existing = existing.parent
        }
        if (existing == null || !existing.startsWith(destPath)) return false
        if (Files.isSymbolicLink(existing)) return false
        if (!existing.toRealPath().startsWith(destRealPath)) return false

        ensureDirWritable(parentPath.toFile())

        if (hasSymlinkAncestor(destPath, parentPath)) return false
        return parentPath.toRealPath().startsWith(destRealPath)
    }

    private fun ensureDirWritable(dir: File) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
        try {
            Os.chmod(dir.absolutePath, 0x1C0)
        } catch (_: Exception) {
            dir.setWritable(true, false)
            dir.setReadable(true, false)
            dir.setExecutable(true, false)
        }
    }

    private fun deleteIfExists(file: File) {
        try {
            if (file.exists() || Files.isSymbolicLink(file.toPath())) {
                Files.deleteIfExists(file.toPath())
            }
        } catch (_: Exception) {
            try {
                file.delete()
            } catch (_: Exception) {}
        }
    }
}
