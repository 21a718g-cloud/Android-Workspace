package com.androidworkspace.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

data class UpdateInfo(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String,
    val downloadUrl: String?,
    val releaseNotes: String?,
    val assetSizeBytes: Long,
    val assetDigest: String? = null
)

class EngineUpdateManager(private val context: Context) {

    companion object {
        private const val TAG = "EngineUpdateManager"
        const val CURRENT_ENGINE_VERSION = "1.5.22"
        const val OFFICIAL_MANIFEST_URL = "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json"
        private const val RELEASES_API_URL = "https://api.github.com/repos/wallentx/antigravity-cli-termux/releases/latest"
        private const val RELEASES_PAGE_URL = "https://github.com/wallentx/antigravity-cli-termux/releases"
        private const val DIRECT_LATEST_DOWNLOAD_URL = "https://github.com/wallentx/antigravity-cli-termux/releases/latest/download/antigravity-termux-standalone.tar.gz"
        const val MIN_ENGINE_BINARY_SIZE = 1024 * 1024L // 1 MB minimum valid engine binary size

        @Volatile
        private var INSTANCE: EngineUpdateManager? = null

        fun getInstance(context: Context): EngineUpdateManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: EngineUpdateManager(context.applicationContext).also { INSTANCE = it }
            }
        }

        internal fun isAllowedUpdateUrl(urlString: String): Boolean {
            return try {
                val url = URL(urlString)
                if (!url.protocol.equals("https", ignoreCase = true)) return false
                if (!url.userInfo.isNullOrEmpty()) return false
                if (url.port != -1 && url.port != 443) return false
                val host = url.host.lowercase(Locale.US)
                host == "antigravity-cli-auto-updater-974169037036.us-central1.run.app" ||
                    host == "storage.googleapis.com" ||
                    host == "github.com" ||
                    host == "api.github.com" ||
                    (host.endsWith(".githubusercontent.com") && host.length > ".githubusercontent.com".length)
            } catch (_: Exception) {
                false
            }
        }

        internal fun parseSha256Digest(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim().lowercase(Locale.US).removePrefix("sha256:").trim()
            return if (Regex("^[0-9a-f]{64}$").matches(cleaned)) cleaned else null
        }

        internal fun parseSha512Digest(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim().lowercase(Locale.US).removePrefix("sha512:").trim()
            return if (Regex("^[0-9a-f]{128}$").matches(cleaned)) cleaned else null
        }

        internal fun resolveDigestAlgorithmAndHex(raw: String?): Pair<String, String>? {
            parseSha512Digest(raw)?.let { return "SHA-512" to it }
            parseSha256Digest(raw)?.let { return "SHA-256" to it }
            return null
        }

        private fun applyReadExecuteOnlyPermissions(file: File) {
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setExecutable(true, true)
            try {
                android.system.Os.chmod(file.absolutePath, 0x140)
            } catch (_: Throwable) {
                // Fallback already applied via File.setReadable/setWritable/setExecutable
            }
        }

        internal fun isEngineAsset(name: String): Boolean {
            val lower = name.lowercase()
            return (lower.contains("antigravity") && (lower.endsWith(".tar.gz") || lower.endsWith(".tgz"))) ||
                   lower.endsWith("standalone.tar.gz") ||
                   lower.endsWith(".tar.gz")
        }

        internal fun isVersionNewer(remote: String, local: String): Boolean {
            val cleanRemote = remote.trim().removePrefix("v").removePrefix("V")
            val cleanLocal = local.trim().removePrefix("v").removePrefix("V")
            if (cleanRemote.isBlank() || cleanRemote == cleanLocal) return false
            val remoteParts = cleanRemote.split(".").mapNotNull { it.takeWhile { ch -> ch.isDigit() }.toIntOrNull() }
            val localParts = cleanLocal.split(".").mapNotNull { it.takeWhile { ch -> ch.isDigit() }.toIntOrNull() }
            for (i in 0 until maxOf(remoteParts.size, localParts.size)) {
                val r = remoteParts.getOrElse(i) { 0 }
                val l = localParts.getOrElse(i) { 0 }
                if (r > l) return true
                if (r < l) return false
            }
            return false
        }

        /**
         * Validates 64-bit ELF binary header for AArch64 / Linux binaries:
         * Byte 0-3: 0x7F, 'E', 'L', 'F'
         * Byte 4: ELFCLASS64 (0x02)
         * Byte 5: ELFDATA2LSB (0x01, little-endian)
         */
        /**
         * Validates ELF binary header: checks 64-bit Little-Endian ELF magic header
         * and strictly checks e_machine for AArch64 (0x00B7) (BUG-032).
         */
        internal fun validateElfBinary(file: File): Boolean {
            if (!file.exists() || file.length() < 20L) return false
            return try {
                file.inputStream().use { input ->
                    val header = ByteArray(20)
                    val read = input.read(header)
                    read >= 20 &&
                        header[0] == 0x7F.toByte() &&
                        header[1] == 'E'.code.toByte() &&
                        header[2] == 'L'.code.toByte() &&
                        header[3] == 'F'.code.toByte() &&
                        header[4] == 0x02.toByte() && // 64-bit
                        header[5] == 0x01.toByte() && // Little-endian
                        header[18] == 0xB7.toByte() && // e_machine low byte: EM_AARCH64 (183 / 0x00B7)
                        header[19] == 0x00.toByte()    // e_machine high byte
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed reading ELF header: ${e.message}")
                false
            }
        }

        /**
         * Streaming ustar tar.gz extractor with Tar-Slip defense, entry size validation,
         * 512-byte block alignment preservation, truncation detection, and atomic writing.
         */
        internal fun extractBinaryFromTarGz(archive: File, destination: File): Boolean {
            val targetDir = destination.parentFile ?: return false
            val canonicalTargetDirPath = targetDir.canonicalPath + File.separator

            try {
                BufferedInputStream(archive.inputStream()).use { bis ->
                    GZIPInputStream(bis).use { gzis ->
                        val header = ByteArray(512)
                        val skipBuf = ByteArray(32 * 1024)

                        while (true) {
                            var headerRead = 0
                            while (headerRead < 512) {
                                val r = gzis.read(header, headerRead, 512 - headerRead)
                                if (r == -1) break
                                headerRead += r
                            }
                            if (headerRead < 512) break

                            // EOF block (all zeros)
                            if (header.all { it == 0.toByte() }) break

                            // Extract entry name (first 100 bytes)
                            val name = String(header, 0, 100, Charsets.US_ASCII).trim('\u0000', ' ')

                            // Extract size in octal (bytes 124-135)
                            val sizeStr = String(header, 124, 12, Charsets.US_ASCII).trim('\u0000', ' ')
                            val size = try { sizeStr.toLong(8) } catch (_: Exception) { 0L }

                            // 512-byte block padding
                            val padding = if (size % 512 != 0L) 512 - (size % 512) else 0L

                            // Tar-Slip & malformed entry guard: skip payload + padding to preserve stream alignment
                            if (name.isBlank() || name.contains("..")) {
                                var toSkip = size + padding
                                while (toSkip > 0) {
                                    val toRead = minOf(toSkip, skipBuf.size.toLong()).toInt()
                                    val read = gzis.read(skipBuf, 0, toRead)
                                    if (read == -1) break
                                    toSkip -= read
                                }
                                continue
                            }

                            val baseName = name.substringAfterLast('/')
                            val isTargetBinary = (baseName == "antigravity" || baseName == "agy.va39" || baseName == "agy") && size >= MIN_ENGINE_BINARY_SIZE

                            if (isTargetBinary) {
                                // Tar-Slip defense on target destination
                                val canonicalDest = destination.canonicalPath
                                if (!canonicalDest.startsWith(canonicalTargetDirPath)) {
                                    Log.e(TAG, "Tar-Slip detected: $name attempts to escape boundary")
                                    return false
                                }

                                Log.i(TAG, "Found target binary entry: $name ($size bytes). Extracting...")
                                if (destination.exists() || java.nio.file.Files.isSymbolicLink(destination.toPath())) {
                                    java.nio.file.Files.deleteIfExists(destination.toPath())
                                }
                                var remaining = size
                                FileOutputStream(destination).use { fos ->
                                    val buf = ByteArray(64 * 1024)
                                    while (remaining > 0) {
                                        val toRead = minOf(remaining, buf.size.toLong()).toInt()
                                        val read = gzis.read(buf, 0, toRead)
                                        if (read == -1) break
                                        fos.write(buf, 0, read)
                                        remaining -= read
                                    }
                                }

                                // BUG 1 fix: verify stream wasn't truncated mid-entry
                                if (remaining > 0) {
                                    Log.e(TAG, "Truncated tar entry for $name: expected $size bytes, remaining $remaining")
                                    destination.delete()
                                    return false
                                }

                                // Consume padding bytes after target binary
                                var padRemaining = padding
                                while (padRemaining > 0) {
                                    val toRead = minOf(padRemaining, skipBuf.size.toLong()).toInt()
                                    val read = gzis.read(skipBuf, 0, toRead)
                                    if (read == -1) break
                                    padRemaining -= read
                                }
                                return true
                            } else {
                                // Skip entry content plus 512-byte block padding using byte buffer
                                var toSkip = size + padding
                                while (toSkip > 0) {
                                    val toRead = minOf(toSkip, skipBuf.size.toLong()).toInt()
                                    val read = gzis.read(skipBuf, 0, toRead)
                                    if (read == -1) break
                                    toSkip -= read
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error extracting binary from tar.gz: ${e.message}", e)
            }
            return false
        }

        internal fun deleteUpdatedEngine(updatesDir: File): Boolean {
            val targetEngine = File(updatesDir, "libagy_engine.so")
            var deleted = true
            if (targetEngine.exists()) {
                deleted = targetEngine.delete()
            }
            if (updatesDir.exists()) {
                updatesDir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach {
                    try { it.delete() } catch (_: Exception) {}
                }
            }
            return deleted
        }
    }

    private val updatesDir: File = File(context.filesDir, "updates")

    fun isBundledEnginePresent(): Boolean {
        val bundled = File(context.applicationInfo.nativeLibraryDir, "libagy_engine.so")
        return bundled.exists() && bundled.length() >= MIN_ENGINE_BINARY_SIZE && bundled.canRead()
    }

    /**
     * Reverts to the bundled engine binary by deleting updates/libagy_engine.so
     * only if a bundled engine is actually present in nativeLibraryDir.
     */
    fun revertToBundledEngine(): Boolean {
        if (!isBundledEnginePresent()) {
            Log.w(TAG, "Cannot revert to bundled engine: no bundled engine in nativeLibraryDir (Thin-APK)")
            return false
        }
        val result = deleteUpdatedEngine(updatesDir)
        AppSettings.getInstance(context).setCachedEngineVersion(CURRENT_ENGINE_VERSION)
        return result
    }

    /**
     * Ensures the engine binary is installed (for Thin-APK first-run or repair),
     * checking the official auto-updater manifest and installing if needed.
     */
    suspend fun ensureEngineInstalled(
        forceReinstall: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!forceReinstall) {
            getInstalledUpdatedEngine()?.let { return@withContext Result.success(it) }
            if (isBundledEnginePresent()) {
                return@withContext Result.success(File(context.applicationInfo.nativeLibraryDir, "libagy_engine.so"))
            }
        }

        val info = checkForUpdates().getOrElse { return@withContext Result.failure(it) }
        val url = info.downloadUrl
        if (url.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("No engine download URL available in manifest"))
        }
        downloadAndInstall(
            downloadUrl = url,
            onProgress = onProgress,
            expectedSha256 = info.assetDigest,
            targetVersion = info.latestVersion
        )
    }

    private val _isChecking = MutableStateFlow(false)
    val isChecking: StateFlow<Boolean> = _isChecking.asStateFlow()

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    private val _downloadProgress = MutableStateFlow(0f)
    val downloadProgress: StateFlow<Float> = _downloadProgress.asStateFlow()

    private val _latestUpdateInfo = MutableStateFlow<UpdateInfo?>(null)
    val latestUpdateInfo: StateFlow<UpdateInfo?> = _latestUpdateInfo.asStateFlow()

    fun clearUpdateState() {
        _latestUpdateInfo.value = null
        _isChecking.value = false
        _isDownloading.value = false
        _downloadProgress.value = 0f
    }

    init {
        cleanupStaleTempFiles()
        reconcileEngineVersion()
    }

    private fun reconcileEngineVersion() {
        if (!isBundledEnginePresent()) return
        val settings = AppSettings.getInstance(context)
        if (getInstalledUpdatedEngine() == null) {
            if (settings.cachedEngineVersion.value != CURRENT_ENGINE_VERSION) {
                settings.setCachedEngineVersion(CURRENT_ENGINE_VERSION)
            }
        } else if (!isVersionNewer(settings.cachedEngineVersion.value, CURRENT_ENGINE_VERSION)) {
            revertToBundledEngine()
        }
    }

    private fun cleanupStaleTempFiles() {
        if (updatesDir.exists()) {
            updatesDir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach {
                try { it.delete() } catch (_: Exception) {}
            }
        }
    }

    /**
     * Resolves the verified in-app updated engine binary if present and valid.
     */
    fun getInstalledUpdatedEngine(): File? {
        val updatedBinary = File(updatesDir, "libagy_engine.so")
        return if (updatedBinary.exists() &&
            updatedBinary.length() >= MIN_ENGINE_BINARY_SIZE &&
            (updatedBinary.canExecute() || updatedBinary.setExecutable(true, true)) &&
            validateElfBinary(updatedBinary)
        ) {
            if (updatedBinary.canWrite()) {
                applyReadExecuteOnlyPermissions(updatedBinary)
            }
            updatedBinary
        } else {
            null
        }
    }

    private fun openValidatedConnection(
        initialUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        headers: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            if (!isAllowedUpdateUrl(currentUrl)) {
                throw SecurityException("Untrusted or non-HTTPS update URL rejected: $currentUrl")
            }
            val url = URL(currentUrl)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Agya-Android-Client")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("HTTP $code redirect missing Location header")
                }
                if (redirects >= 5) {
                    throw IllegalStateException("Too many HTTP redirects while accessing update URL")
                }
                val redirectUrl = URL(url, location).toString()
                if (!isAllowedUpdateUrl(redirectUrl)) {
                    throw SecurityException("Untrusted or non-HTTPS redirect rejected: $redirectUrl")
                }
                currentUrl = redirectUrl
                redirects++
                continue
            }
            return connection
        }
    }

    /**
     * Checks the official auto-updater manifest for newer versions of the Antigravity CLI engine.
     * Evaluates against currently active installed engine version (or "0.0.0" when Thin-APK has no engine).
     */
    suspend fun checkForUpdates(): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        if (!_isChecking.compareAndSet(false, true)) {
            return@withContext Result.failure(IllegalStateException("Update check already in progress"))
        }
        try {
            runCatching {
                var activeConnection: HttpURLConnection? = null
                val body = try {
                    val connection = openValidatedConnection(
                        initialUrl = OFFICIAL_MANIFEST_URL,
                        connectTimeoutMs = 15000,
                        readTimeoutMs = 15000,
                        headers = mapOf("Accept" to "application/json")
                    )
                    activeConnection = connection
                    val code = connection.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        throw IllegalStateException("Failed to fetch engine manifest: HTTP $code")
                    }
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    activeConnection?.disconnect()
                }

                val json = JSONObject(body)
                val latestVersion = json.optString("version", "").trim()
                val downloadUrl = json.optString("url", "").trim()
                val rawSha512 = json.optString("sha512", "").trim()
                val releaseNotes = json.optString("releaseNotes", "").trim()
                    .ifBlank { json.optString("notes", "").trim() }
                    .ifBlank { null }
                val assetSizeBytes = json.optLong("size", 0L).coerceAtLeast(0L)

                if (latestVersion.isBlank()) {
                    throw SecurityException("Engine manifest missing version")
                }
                if (!isAllowedUpdateUrl(downloadUrl)) {
                    throw SecurityException("Engine manifest contains untrusted download URL: $downloadUrl")
                }
                val parsedSha512 = parseSha512Digest(rawSha512)
                    ?: throw SecurityException("Engine manifest missing or invalid sha512 digest")

                val currentVersion = if (getInstalledUpdatedEngine() != null) {
                    AppSettings.getInstance(context).cachedEngineVersion.value
                } else if (isBundledEnginePresent()) {
                    CURRENT_ENGINE_VERSION
                } else {
                    "0.0.0"
                }

                val hasUpdate = isVersionNewer(latestVersion, currentVersion)
                val info = UpdateInfo(
                    hasUpdate = hasUpdate,
                    currentVersion = currentVersion,
                    latestVersion = latestVersion,
                    downloadUrl = downloadUrl,
                    releaseNotes = releaseNotes,
                    assetSizeBytes = assetSizeBytes,
                    assetDigest = parsedSha512
                )
                _latestUpdateInfo.value = info
                info
            }.onFailure { ex ->
                if (ex is kotlinx.coroutines.CancellationException) throw ex
                Log.e(TAG, "Check for updates failed: ${ex.message}", ex)
            }
        } finally {
            _isChecking.value = false
        }
    }

    /**
     * Downloads engine archive, verifies its cryptographic digest (fail-closed), extracts the engine binary,
     * validates the 64-bit AArch64 ELF header and minimum size, and atomically saves as
     * updates/libagy_engine.so with owner-only read/execute (W^X) permissions.
     */
    suspend fun downloadAndInstall(
        downloadUrl: String,
        onProgress: (Float) -> Unit = {},
        expectedSha256: String? = null,
        targetVersion: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!_isDownloading.compareAndSet(false, true)) {
            return@withContext Result.failure(IllegalStateException("Engine update download already in progress"))
        }
        _downloadProgress.value = 0f
        onProgress(0f)

        if (!updatesDir.exists()) {
            updatesDir.mkdirs()
        }
        updatesDir.setReadable(true, true)
        updatesDir.setWritable(true, true)
        updatesDir.setExecutable(true, true)
        try {
            android.system.Os.chmod(updatesDir.absolutePath, 0x1C0)
        } catch (_: Throwable) {}

        cleanupStaleTempFiles()

        val tempArchive = File(updatesDir, "engine_download_${System.currentTimeMillis()}.tmp")
        val tempEngine = File(updatesDir, "libagy_engine_${System.currentTimeMillis()}.tmp")
        val targetEngine = File(updatesDir, "libagy_engine.so")

        val resolvedDigest = resolveDigestAlgorithmAndHex(expectedSha256)
            ?: _latestUpdateInfo.value
                ?.takeIf { it.downloadUrl == downloadUrl }
                ?.assetDigest
                ?.let { resolveDigestAlgorithmAndHex(it) }

        try {
            runCatching {
                val (digestAlgorithm, expectedHex) = resolvedDigest
                    ?: throw SecurityException("Missing or invalid expected digest for engine archive; refusing unverified install")

                var activeConnection: HttpURLConnection? = null
                try {
                    val connection = openValidatedConnection(
                        initialUrl = downloadUrl,
                        connectTimeoutMs = 15000,
                        readTimeoutMs = 60000
                    )
                    activeConnection = connection
                    val code = connection.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        throw IllegalStateException("Failed to download engine update: HTTP $code")
                    }

                    val totalBytes = connection.contentLengthLong
                    var downloadedBytes = 0L
                    val digest = MessageDigest.getInstance(digestAlgorithm)

                    connection.inputStream.use { input ->
                        FileOutputStream(tempArchive).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloadedBytes += read
                                val progress = if (totalBytes > 0L) {
                                    (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
                                } else {
                                    -1f
                                }
                                _downloadProgress.value = progress
                                onProgress(progress)
                            }
                        }
                    }

                    // BUG 4 fix: detect premature download termination
                    if (connection.contentLengthLong > 0 && downloadedBytes < connection.contentLengthLong) {
                        throw IOException("Download truncated: received $downloadedBytes of ${connection.contentLengthLong} bytes")
                    }

                    val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualHex.equals(expectedHex, ignoreCase = true)) {
                        throw SecurityException("$digestAlgorithm checksum mismatch for downloaded archive")
                    }
                    Log.i(TAG, "Verified archive $digestAlgorithm checksum: $actualHex")
                } finally {
                    activeConnection?.disconnect()
                }
                if (tempArchive.length() < MIN_ENGINE_BINARY_SIZE) {
                    throw IllegalStateException("Downloaded archive is corrupt or too small (${tempArchive.length()} bytes)")
                }

                // Extract engine binary directly from downloaded tar.gz to temp file
                val extracted = extractBinaryFromTarGz(tempArchive, tempEngine)
                if (tempArchive.exists()) tempArchive.delete()
                if (!extracted || !tempEngine.exists() || tempEngine.length() < MIN_ENGINE_BINARY_SIZE) {
                    throw IllegalStateException("Failed to extract valid agy binary from downloaded archive")
                }

                // Validate 64-bit ELF binary header
                if (!validateElfBinary(tempEngine)) {
                    throw SecurityException("Downloaded engine failed ELF binary header validation")
                }

                // Restrict POSIX permissions to owner-only read+execute (0x140 / W^X)
                applyReadExecuteOnlyPermissions(tempEngine)

                // POSIX atomic promotion with fallback
                try {
                    java.nio.file.Files.move(
                        tempEngine.toPath(),
                        targetEngine.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Atomic move failed, falling back to copy: ${e.message}")
                    if (targetEngine.exists()) targetEngine.delete()
                    if (!tempEngine.renameTo(targetEngine)) {
                        tempEngine.inputStream().use { src ->
                            FileOutputStream(targetEngine).use { dst ->
                                src.copyTo(dst)
                            }
                        }
                        tempEngine.delete()
                    }
                }

                applyReadExecuteOnlyPermissions(targetEngine)

                val resolvedVersion = targetVersion?.takeIf { it.isNotBlank() }
                    ?: _latestUpdateInfo.value
                        ?.takeIf { it.downloadUrl == downloadUrl }
                        ?.latestVersion
                        ?.takeIf { it.isNotBlank() }
                    ?: CURRENT_ENGINE_VERSION
                AppSettings.getInstance(context).setCachedEngineVersion(resolvedVersion)
                _latestUpdateInfo.value = _latestUpdateInfo.value?.copy(
                    hasUpdate = false,
                    currentVersion = resolvedVersion
                )

                _downloadProgress.value = 1f
                onProgress(1f)
                Log.i(TAG, "Successfully installed engine update: ${targetEngine.absolutePath} (${targetEngine.length()} bytes)")
                targetEngine
            }.onFailure { ex ->
                if (ex is kotlinx.coroutines.CancellationException) throw ex
                Log.e(TAG, "Download and install failed: ${ex.message}", ex)
            }
        } finally {
            if (tempArchive.exists()) tempArchive.delete()
            if (tempEngine.exists()) tempEngine.delete()
            _isDownloading.value = false
        }
    }

    /**
     * Fallback browser launcher for GitHub release page if needed.
     */
    fun openUpdateInBrowser(url: String? = null) {
        val targetUrl = if (!url.isNullOrBlank()) url.trim() else (_latestUpdateInfo.value?.downloadUrl ?: RELEASES_PAGE_URL)
        try {
            val uri = Uri.parse(targetUrl)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                Log.w(TAG, "Rejected non-HTTPS URL for update browser launch: $targetUrl")
                return
            }
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Log.i(TAG, "Launched browser for release: $targetUrl")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch browser: ${e.message}", e)
        }
    }
}
