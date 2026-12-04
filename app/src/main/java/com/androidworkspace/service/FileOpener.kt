package com.androidworkspace.service

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Path
import java.util.Locale
import java.util.UUID

object FileOpener {
    private const val TAG = "FileOpener"
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val ALWAYS_BLOCKED_SEGMENTS = setOf(
        ".gemini",
        ".config",
        ".agents",
        ".agy_token",
        ".antigravity_token",
        "shared_prefs",
        "databases",
        "glibc-rt",
        "updates",
        "alpine"
    )

    private val APP_PRIVATE_OR_SYSTEM_BLOCKED_SEGMENTS = setOf(
        "bin",
        "etc"
    )

    private val SYSTEM_ROOT_PREFIXES = listOf(
        "/system",
        "/vendor",
        "/product",
        "/apex",
        "/odm",
        "/proc",
        "/sys",
        "/dev"
    )

    /**
     * Validates whether a file resides strictly within approved application boundaries:
     * - Approved workspace directories (home, home/workspaces, workspaces, home/workspace)
     * - Active workspace directory (if validated)
     * - Public user storage (external files, external cache, pictures, downloads)
     * - Internal cache directory
     *
     * AUD-006 & AUD-007: Uses canonical path checking and strictly blocks private app
     * directories (.gemini, .config, .agents, .agy_token, .antigravity_token,
     * shared_prefs, databases, glibc-rt, updates, alpine) everywhere, and blocks bin/etc/
     * credentials* under app-private or system paths while allowing them inside
     * registered user project workspaces.
     */
    fun isPathAllowed(context: Context, file: File, workspacePath: String? = null): Boolean {
        return try {
            val allowedDirs = mutableListOf<File>()
            val homeDir = File(context.filesDir, "home")
            allowedDirs.add(homeDir)
            allowedDirs.add(File(homeDir, "workspaces"))
            allowedDirs.add(File(homeDir, "workspace"))
            allowedDirs.add(File(context.filesDir, "workspaces"))
            allowedDirs.add(context.cacheDir)
            context.getExternalFilesDir(null)?.let { allowedDirs.add(it) }
            context.externalCacheDir?.let { allowedDirs.add(it) }
            val validatedWorkspace = validateWorkspaceRoot(context, workspacePath)
            if (validatedWorkspace != null) {
                allowedDirs.add(validatedWorkspace)
            }
            // Allow common public storage for document/media viewers
            val storageDirs = listOf(
                File("/sdcard"),
                File("/storage/emulated/0")
            )
            for (s in storageDirs) {
                if (s.exists() && s.canRead()) {
                    allowedDirs.add(s)
                }
            }
            val canonicalPath = file.canonicalFile.toPath()
            val brainDir = runCatching {
                File(homeDir, ".gemini/antigravity-cli/brain").canonicalFile.toPath()
            }.getOrNull()
            val isUnderBrainDir = brainDir != null && canonicalPath.startsWith(brainDir)
            val allowWorkspaceBinEtcCredentials = isUserProjectWorkspacePath(
                context = context,
                canonicalPath = canonicalPath,
                validatedWorkspace = validatedWorkspace
            )
            isPathAllowedInternal(
                canonicalFile = canonicalPath,
                allowedBases = allowedDirs,
                allowWorkspaceBinEtcCredentials = allowWorkspaceBinEtcCredentials,
                allowGeminiBrain = isUnderBrainDir
            )
        } catch (e: Exception) {
            Log.w(TAG, "Path canonicalization failed for ${file.path}: ${e.message}")
            false
        }
    }

    /**
     * Pure path validation checking whether targetFile resides within allowedBases
     * and strictly blocking sensitive configuration/credential directories (BUG-006).
     */
    fun isPathAllowed(targetFile: File, allowedBases: List<File>): Boolean {
        return try {
            val canonicalFile = targetFile.canonicalFile.toPath()
            val canonicalStr = canonicalFile.toString()
            val isSystemPath = SYSTEM_ROOT_PREFIXES.any {
                canonicalStr == it || canonicalStr.startsWith("$it/")
            }
            val inNamedWorkspacesSubdir = (0 until canonicalFile.nameCount - 1).any { idx ->
                val seg = canonicalFile.getName(idx).toString()
                seg == "workspaces" || seg == "workspace"
            }
            val isAppPrivateBase = allowedBases.any { base ->
                runCatching {
                    val baseCanonical = base.canonicalFile
                    (baseCanonical.name == "filesDir" || baseCanonical.name == "files" || baseCanonical.name == "home") &&
                        canonicalFile.startsWith(baseCanonical.toPath())
                }.getOrDefault(false)
            } || canonicalStr.startsWith("/data/data/") || canonicalStr.startsWith("/data/user/")

            val allowWorkspaceBinEtcCredentials = !isSystemPath && (!isAppPrivateBase || inNamedWorkspacesSubdir)
            isPathAllowedInternal(
                canonicalFile = canonicalFile,
                allowedBases = allowedBases,
                allowWorkspaceBinEtcCredentials = allowWorkspaceBinEtcCredentials
            )
        } catch (_: Exception) {
            false
        }
    }

    private fun validateWorkspaceRoot(context: Context, workspacePath: String?): File? {
        if (workspacePath.isNullOrBlank()) return null
        return try {
            val wsFile = File(workspacePath)
            if (!wsFile.exists() || !wsFile.isDirectory) return null
            val wsCanonical = wsFile.canonicalFile
            val wsPath = wsCanonical.toPath()
            val filesDirCanonical = context.filesDir.canonicalFile.toPath()
            val appDataRoot = context.filesDir.parentFile?.canonicalFile?.toPath()
            val homeCanonical = File(context.filesDir, "home").canonicalFile.toPath()
            val homeWorkspacesCanonical = File(homeCanonical.toFile(), "workspaces").canonicalFile.toPath()
            val rootWorkspacesCanonical = File(context.filesDir, "workspaces").canonicalFile.toPath()
            val homeWorkspaceCanonical = File(homeCanonical.toFile(), "workspace").canonicalFile.toPath()

            if (wsPath == filesDirCanonical || (appDataRoot != null && wsPath == appDataRoot)) {
                return null
            }

            for (i in 0 until wsPath.nameCount) {
                if (wsPath.getName(i).toString() in ALWAYS_BLOCKED_SEGMENTS) {
                    return null
                }
            }

            val wsStr = wsCanonical.absolutePath
            if (SYSTEM_ROOT_PREFIXES.any { wsStr == it || wsStr.startsWith("$it/") }) {
                return null
            }

            if (appDataRoot != null && wsPath.startsWith(appDataRoot)) {
                val allowedInternal = wsPath == homeCanonical ||
                    wsPath.startsWith(homeWorkspacesCanonical) ||
                    wsPath.startsWith(rootWorkspacesCanonical) ||
                    wsPath.startsWith(homeWorkspaceCanonical)
                if (!allowedInternal) return null
            }

            wsCanonical
        } catch (_: Exception) {
            null
        }
    }

    private fun isUserProjectWorkspacePath(
        context: Context,
        canonicalPath: Path,
        validatedWorkspace: File?
    ): Boolean {
        val appDataRoot = runCatching { context.filesDir.parentFile?.canonicalFile?.toPath() }.getOrNull()
        val homeCanonical = runCatching { File(context.filesDir, "home").canonicalFile.toPath() }.getOrNull()
        val homeWorkspaces = homeCanonical?.let { runCatching { File(it.toFile(), "workspaces").canonicalFile.toPath() }.getOrNull() }
        val rootWorkspaces = runCatching { File(context.filesDir, "workspaces").canonicalFile.toPath() }.getOrNull()
        val homeWorkspace = homeCanonical?.let { runCatching { File(it.toFile(), "workspace").canonicalFile.toPath() }.getOrNull() }

        if (appDataRoot != null && canonicalPath.startsWith(appDataRoot)) {
            return (homeWorkspaces != null && canonicalPath.startsWith(homeWorkspaces) && canonicalPath != homeWorkspaces) ||
                (rootWorkspaces != null && canonicalPath.startsWith(rootWorkspaces) && canonicalPath != rootWorkspaces) ||
                (homeWorkspace != null && canonicalPath.startsWith(homeWorkspace))
        }

        val canonicalStr = canonicalPath.toString()
        if (SYSTEM_ROOT_PREFIXES.any { canonicalStr == it || canonicalStr.startsWith("$it/") } ||
            canonicalStr.startsWith("/data/data/") ||
            canonicalStr.startsWith("/data/user/")
        ) {
            return false
        }

        if (validatedWorkspace != null && canonicalPath.startsWith(validatedWorkspace.toPath())) {
            return true
        }

        val extFilesRoot = runCatching { context.getExternalFilesDir(null)?.canonicalFile?.toPath() }.getOrNull()
        val extCacheRoot = runCatching { context.externalCacheDir?.canonicalFile?.toPath() }.getOrNull()
        if ((extFilesRoot != null && canonicalPath.startsWith(extFilesRoot)) ||
            (extCacheRoot != null && canonicalPath.startsWith(extCacheRoot))
        ) {
            return false
        }

        val sdcardRoot = runCatching { File("/sdcard").canonicalFile.toPath() }.getOrNull()
        val emulatedRoot = runCatching { File("/storage/emulated/0").canonicalFile.toPath() }.getOrNull()
        val inPublicStorage = (sdcardRoot != null && canonicalPath.startsWith(sdcardRoot)) ||
            (emulatedRoot != null && canonicalPath.startsWith(emulatedRoot))
        if (inPublicStorage) {
            val androidData = runCatching { File("/storage/emulated/0/Android/data").canonicalFile.toPath() }.getOrNull()
            val androidObb = runCatching { File("/storage/emulated/0/Android/obb").canonicalFile.toPath() }.getOrNull()
            if ((androidData != null && canonicalPath.startsWith(androidData)) ||
                (androidObb != null && canonicalPath.startsWith(androidObb))
            ) {
                return false
            }
            return true
        }

        return false
    }

    private fun isPathAllowedInternal(
        canonicalFile: Path,
        allowedBases: List<File>,
        allowWorkspaceBinEtcCredentials: Boolean,
        allowGeminiBrain: Boolean = false
    ): Boolean {
        val canonicalStr = canonicalFile.toString()

        // Strict denylist against leaking OAuth tokens, system settings, or private app internals
        for (i in 0 until canonicalFile.nameCount) {
            val segment = canonicalFile.getName(i).toString()
            if (segment in ALWAYS_BLOCKED_SEGMENTS) {
                if (segment == ".gemini" && allowGeminiBrain) continue
                return false
            }
            if (!allowWorkspaceBinEtcCredentials) {
                if (segment in APP_PRIVATE_OR_SYSTEM_BLOCKED_SEGMENTS ||
                    segment.lowercase(Locale.ROOT).startsWith("credentials")
                ) {
                    return false
                }
            }
        }
        if (canonicalStr.contains("/.cache/antigravity") ||
            canonicalStr.contains("oauth-token") ||
            canonicalStr.contains("antigravity-oauth-token") ||
            canonicalStr.contains(".git-credentials")
        ) {
            return false
        }
        return allowedBases.any { base ->
            try {
                canonicalFile.startsWith(base.canonicalFile.toPath())
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Resolves a raw file string, URL, or relative name to an existing [File],
     * strictly verifying that the target resides within approved boundaries.
     */
    fun resolveFile(context: Context, rawPath: String, workspacePath: String? = null): File? {
        val homeDir = File(context.filesDir, "home")
        val rawClean = rawPath
            .removePrefix("file://")
            .trim()
            .trim('[', ']', '(', ')')

        if (rawClean.isBlank()) return null

        val clean = when {
            rawClean == "/root/workspace" -> homeDir.absolutePath
            rawClean.startsWith("/root/workspace/") -> File(homeDir, rawClean.removePrefix("/root/workspace/")).absolutePath
            else -> rawClean
        }

        // 1. Direct absolute path: validate canonical boundary before returning
        if (clean.startsWith("/")) {
            val f = File(clean)
            if (f.exists() && f.isFile && isPathAllowed(context, f, workspacePath)) {
                return f
            }
            if (f.exists()) {
                Log.w(TAG, "Rejected file outside approved boundaries: $clean")
                return null
            }
        }

        // 2. Relative to workspace directory if provided
        if (!workspacePath.isNullOrBlank()) {
            val inWorkspace = File(workspacePath, clean)
            if (inWorkspace.exists() && inWorkspace.isFile && isPathAllowed(context, inWorkspace, workspacePath)) {
                return inWorkspace
            }
            val inWorkspaceByName = File(workspacePath, File(clean).name)
            if (inWorkspaceByName.exists() && inWorkspaceByName.isFile && isPathAllowed(context, inWorkspaceByName, workspacePath)) {
                return inWorkspaceByName
            }
        }

        // 3. In app's default workspaces directory (BUG-012: check both home/workspaces and workspaces)
        val homeWorkspacesDir = File(homeDir, "workspaces")
        val inHomeWorkspaces = File(homeWorkspacesDir, clean)
        if (inHomeWorkspaces.exists() && inHomeWorkspaces.isFile && isPathAllowed(context, inHomeWorkspaces, workspacePath)) {
            return inHomeWorkspaces
        }

        val workspacesDir = File(context.filesDir, "workspaces")
        val inWorkspaces = File(workspacesDir, clean)
        if (inWorkspaces.exists() && inWorkspaces.isFile && isPathAllowed(context, inWorkspaces, workspacePath)) {
            return inWorkspaces
        }

        // 4. In app's home directory (e.g. ~/workspace/...)
        val inHome = File(homeDir, File(clean).name)
        if (inHome.exists() && inHome.isFile && isPathAllowed(context, inHome, workspacePath)) {
            return inHome
        }

        // 5. Shallow search in home workspace/projects (avoiding hidden .config)
        return try {
            homeDir.walkTopDown()
                .maxDepth(3)
                .onEnter { dir -> !dir.name.startsWith(".") }
                .firstOrNull { it.name == File(clean).name && it.isFile && isPathAllowed(context, it, workspacePath) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Determines the appropriate MIME type for an asset with JVM unit-test null safety.
     */
    fun getMimeType(file: File): String {
        val ext = file.extension.lowercase()
        val fromMap = runCatching {
            android.webkit.MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext)
        }.getOrNull()
        if (!fromMap.isNullOrBlank()) return fromMap
        return when (ext) {
            "txt", "log" -> "text/plain"
            "kt", "java", "c", "cpp", "h", "py", "sh", "json", "xml", "html", "css", "js", "md",
            "ts", "tsx", "jsx", "rs", "go", "yaml", "yml", "toml" -> "text/plain"
            "csv" -> "text/csv"
            "svg" -> "image/svg+xml"
            "pdf" -> "application/pdf"
            "zip", "tar", "gz" -> "application/octet-stream"
            "7z" -> "application/x-7z-compressed"
            "apk" -> "application/vnd.android.package-archive"
            "jpg", "jpeg", "png", "gif", "webp" -> "image/*"
            "mp3", "wav", "m4a" -> "audio/*"
            "mp4", "mkv" -> "video/*"
            else -> "*/*"
        }
    }

    /**
     * Launches an external viewer app (e.g. PDF Reader, Gallery, Video Player)
     * using FileProvider for safe cross-process URI access after validating security boundaries.
     */
    fun openFile(context: Context, file: File, workspacePath: String? = null) {
        ioScope.launch {
            val contentUri = prepareContentUri(context, file, workspacePath, "open") ?: return@launch

            withContext(Dispatchers.Main) {
                try {
                    val mimeType = getMimeType(file)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, mimeType)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    // Launch directly so ActivityNotFoundException triggers on targetSdk 35 without <queries>.
                    context.startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    val typeLabel = file.extension.uppercase(Locale.ROOT).ifBlank { "these" }
                    Toast.makeText(context, "No app available to open $typeLabel files", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Error opening file: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * Shares a file with other installed apps (WhatsApp, Drive, Gmail, etc.)
     * after validating security boundaries.
     */
    fun shareFile(
        context: Context,
        file: File,
        workspacePath: String? = null,
        mimeTypeOverride: String? = null
    ) {
        ioScope.launch {
            val contentUri = prepareContentUri(context, file, workspacePath, "share") ?: return@launch

            withContext(Dispatchers.Main) {
                try {
                    val mimeType = mimeTypeOverride?.takeIf { it.isNotBlank() } ?: getMimeType(file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = mimeType
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                        putExtra(Intent.EXTRA_SUBJECT, file.name)
                        clipData = ClipData.newRawUri(file.name, contentUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }

                    val chooser = Intent.createChooser(intent, "Share ${file.name}").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(context, "No app available to share ${file.name}", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Error sharing file: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private suspend fun showToast(context: Context, message: String, duration: Int) {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, message, duration).show()
        }
    }

    /**
     * Validates existence, regular-file type, and path boundaries, then mints a FileProvider URI.
     * For validated non-sensitive files outside FileProvider's static roots (e.g. Default Home),
     * stages a temporary copy in a cleaned cacheDir/shared/ directory on [Dispatchers.IO].
     */
    private suspend fun prepareContentUri(
        context: Context,
        file: File,
        workspacePath: String?,
        actionVerb: String
    ): Uri? = withContext(Dispatchers.IO) {
        if (!file.exists()) {
            showToast(context, "File does not exist: ${file.name}", Toast.LENGTH_SHORT)
            return@withContext null
        }
        if (!file.isFile) {
            showToast(context, "Cannot $actionVerb non-file: ${file.name}", Toast.LENGTH_SHORT)
            return@withContext null
        }
        if (!isPathAllowed(context, file, workspacePath)) {
            Log.w(TAG, "Rejected $actionVerb file outside allowed boundaries: ${file.absolutePath}")
            showToast(context, "Access denied: file outside allowed boundaries", Toast.LENGTH_SHORT)
            return@withContext null
        }

        val authority = "${context.packageName}.fileprovider"
        try {
            FileProvider.getUriForFile(context, authority, file)
        } catch (_: IllegalArgumentException) {
            try {
                val stagedFile = stageFileForSharing(context, file, workspacePath)
                FileProvider.getUriForFile(context, authority, stagedFile)
            } catch (e: Exception) {
                Log.w(TAG, "Failed staging file for sharing ${file.absolutePath}: ${e.message}")
                showToast(context, "Error preparing file: ${e.message}", Toast.LENGTH_LONG)
                null
            }
        } catch (e: Exception) {
            showToast(context, "Error preparing file: ${e.message}", Toast.LENGTH_LONG)
            null
        }
    }

    private suspend fun stageFileForSharing(
        context: Context,
        sourceFile: File,
        workspacePath: String?
    ): File = withContext(Dispatchers.IO) {
        val canonicalSource = sourceFile.canonicalFile
        if (!canonicalSource.isFile || !isPathAllowed(context, canonicalSource, workspacePath)) {
            throw SecurityException("Access denied: file outside allowed boundaries")
        }

        val sharedDir = File(context.cacheDir, "shared")
        if (canonicalSource.toPath().startsWith(sharedDir.canonicalFile.toPath())) {
            return@withContext canonicalSource
        }

        if (sharedDir.exists()) {
            val cutoff = System.currentTimeMillis() - 3_600_000L
            sharedDir.listFiles()?.forEach { entry ->
                if (entry.lastModified() < cutoff) {
                    entry.deleteRecursively()
                }
            }
        } else {
            sharedDir.mkdirs()
        }

        val requestDir = File(sharedDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val safeName = canonicalSource.name.ifBlank { "shared_file" }
        val stagedFile = File(requestDir, safeName)
        if (!stagedFile.canonicalFile.toPath().startsWith(requestDir.canonicalFile.toPath())) {
            throw SecurityException("Invalid staged filename: $safeName")
        }

        canonicalSource.inputStream().use { input ->
            stagedFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        stagedFile
    }

    /**
     * Formats bytes into human-readable string (e.g. "33 KB", "1.8 MB").
     */
    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        val index = digitGroups.coerceIn(0, units.size - 1)
        val value = bytes / Math.pow(1024.0, index.toDouble())
        return "%.1f %s".format(value, units[index]).replace(".0 ", " ")
    }

    /**
     * Opens a web or mailto URL in the system browser or default handler.
     */
    fun openUrl(context: Context, url: String) {
        val trimmed = url.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val hasAllowedPrefix = lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("mailto:")
        if (!hasAllowedPrefix) {
            Log.w(TAG, "Rejected unsupported URL scheme: $url")
            Toast.makeText(context, "Unsupported link scheme", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val uri = Uri.parse(trimmed)
            val parsedScheme = uri.scheme?.lowercase(Locale.ROOT)
            if (parsedScheme !in setOf("http", "https", "mailto")) {
                Log.w(TAG, "Rejected parsed URL scheme: $parsedScheme")
                Toast.makeText(context, "Unsupported link scheme", Toast.LENGTH_SHORT).show()
                return
            }
            if ((parsedScheme == "http" || parsedScheme == "https") && uri.host.isNullOrBlank()) {
                Log.w(TAG, "Rejected web URL missing host: $trimmed")
                Toast.makeText(context, "Invalid web link", Toast.LENGTH_SHORT).show()
                return
            }
            if (parsedScheme == "mailto" && uri.schemeSpecificPart.isNullOrBlank()) {
                Log.w(TAG, "Rejected empty mailto URL: $trimmed")
                Toast.makeText(context, "Invalid email link", Toast.LENGTH_SHORT).show()
                return
            }
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No app available to open link", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Could not open link: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
