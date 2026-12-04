package com.androidworkspace.service

import android.content.Context
import android.util.Log
import com.androidworkspace.model.FileContentResult
import com.androidworkspace.model.WorkspaceFileItem
import com.androidworkspace.model.WorkspaceFolder
import com.androidworkspace.model.WorkspaceSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

data class CodeSymbol(
    val name: String,
    val kind: String,
    val line: Int,
    val depth: Int
)

private const val MAX_STRUCTURE_LINES = 5000
private const val MAX_STRUCTURE_SYMBOLS = 300

private val KT_TYPE_REGEX = Regex("""^\s*(?:(?:public|private|internal|protected|open|abstract|sealed|data|enum|inner|annotation|value)\s+)*(class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)""")
private val KT_FUN_REGEX = Regex("""^\s*(?:(?:public|private|internal|protected|override|suspend|inline|operator|infix|tailrec|external)\s+)*fun\s+(?:<[^>]+>\s+)?(?:[A-Za-z_][A-Za-z0-9_<>,.\s?]*\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
private val JAVA_TYPE_REGEX = Regex("""^\s*(?:(?:public|private|protected|static|final|abstract|sealed|non-sealed)\s+)*(class|interface|enum|record)\s+([A-Za-z_][A-Za-z0-9_]*)""")
private val JAVA_METHOD_REGEX = Regex("""^\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\s+)+(?:<[^>]+>\s+)?[A-Za-z_][A-Za-z0-9_<>\[\],\s?]*\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
private val PY_CLASS_REGEX = Regex("""^(\s*)class\s+([A-Za-z_][A-Za-z0-9_]*)""")
private val PY_DEF_REGEX = Regex("""^(\s*)(?:async\s+)?def\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
private val JS_TYPE_REGEX = Regex("""^\s*(?:export\s+(?:default\s+)?)?(?:abstract\s+)?(class|interface|type|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)""")
private val JS_FUN_REGEX = Regex("""^\s*(?:export\s+(?:default\s+)?)?(?:async\s+)?function\s*\*?\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*\(""")
private val JS_ARROW_REGEX = Regex("""^\s*(?:export\s+)?(?:const|let|var)\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*(?:async\s+)?(?:\([^)]*\)|[A-Za-z_$][A-Za-z0-9_$]*)\s*=>""")
private val GO_TYPE_REGEX = Regex("""^\s*type\s+([A-Za-z_][A-Za-z0-9_]*)\s+(struct|interface)\b""")
private val GO_FUNC_REGEX = Regex("""^\s*func\s+(?:\([^)]*\)\s*)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
private val RS_ITEM_REGEX = Regex("""^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(?:unsafe\s+)?(struct|enum|trait|impl|fn|mod)\s+([A-Za-z_][A-Za-z0-9_:]*)""")
private val MD_HEADING_REGEX = Regex("""^(#{1,6})\s+(.+?)\s*#*$""")
private val JSON_KEY_REGEX = Regex("""^(\s*)"([^"]+)"\s*:""")

/**
 * Manages project workspaces and directories where Agy executes commands.
 * Supports both internal sandboxed workspaces ($HOME/workspaces/...) and
 * device storage project folders picked via Android Storage Access Framework (SAF).
 */
class WorkspaceManager(private val context: Context) {

    companion object {
        private const val TAG = "WorkspaceManager"
        private const val EXTERNAL_WORKSPACES_FILE = "saved_workspaces.json"
        private const val MAX_SEARCH_DEPTH = 12
        private const val MAX_SEARCH_ENTRIES = 4000
        private val EXCLUDED_SEGMENTS = setOf("build", ".gradle", ".idea", "node_modules", ".cache")
        private val DEFAULT_HOME_EXCLUDED_SEGMENTS = setOf(
            ".gemini",
            ".config",
            ".agents",
            ".agy_token",
            ".antigravity_token",
            ".ssh",
            ".env",
            ".netrc",
            ".bash_history"
        )
        private val SENSITIVE_APP_SEGMENTS = setOf(
            ".gemini",
            ".agents",
            ".agy_token",
            ".antigravity_token",
            "shared_prefs",
            "databases",
            "glibc-rt",
            "updates",
            "alpine"
        )
        private val SENSITIVE_HOME_SEGMENTS = setOf(
            ".config",
            ".ssh",
            ".netrc",
            ".git-credentials"
        )
    }

    private val homeDir = File(context.filesDir, "home")
    private val workspacesDir = File(homeDir, "workspaces")
    private val externalWorkspacesFile = File(context.filesDir, EXTERNAL_WORKSPACES_FILE)

    init {
        if (!homeDir.exists()) homeDir.mkdirs()
        if (!workspacesDir.exists()) workspacesDir.mkdirs()
    }

    /**
     * Lists all registered internal and external device workspaces.
     */
    suspend fun listWorkspaces(): List<WorkspaceFolder> = withContext(Dispatchers.IO) {
        val list = mutableListOf<WorkspaceFolder>()

        // 1. Default home directory
        val homeFileCount = homeDir.listFiles { f -> !f.name.startsWith(".") }?.size ?: 0
        list.add(
            WorkspaceFolder(
                id = "default_home",
                name = "Default Home",
                path = homeDir.absolutePath,
                isDefault = true,
                isExternal = false,
                fileCount = homeFileCount,
                exists = homeDir.exists()
            )
        )

        // 2. Sub-workspaces inside $HOME/workspaces/
        val subDirs = workspacesDir.listFiles { f -> f.isDirectory } ?: emptyArray()
        for (dir in subDirs) {
            val count = dir.listFiles { f -> !f.name.startsWith(".") }?.size ?: 0
            list.add(
                WorkspaceFolder(
                    id = "internal_${dir.name}",
                    name = dir.name,
                    path = dir.absolutePath,
                    isDefault = false,
                    isExternal = false,
                    fileCount = count,
                    exists = dir.exists()
                )
            )
        }

        // 3. Saved External Device Workspaces (from SAF)
        val externalWorkspaces = loadExternalWorkspaces()
        for (ext in externalWorkspaces) {
            val dir = File(ext.path)
            val exists = dir.exists() && dir.isDirectory
            val count = if (exists) {
                dir.listFiles { f -> !f.name.startsWith(".") }?.size ?: 0
            } else 0

            list.add(
                ext.copy(
                    fileCount = count,
                    exists = exists
                )
            )
        }

        list
    }

    /**
     * Creates a new internal workspace folder inside the sandboxed workspaces directory.
     */
    suspend fun createWorkspace(name: String): WorkspaceFolder = withContext(Dispatchers.IO) {
        val sanitized = name.trim().replace(Regex("""[^a-zA-Z0-9_\-]"""), "_")
        if (!sanitized.any { it.isLetterOrDigit() }) {
            throw IllegalArgumentException("Workspace name must contain at least one letter or digit")
        }
        val folder = File(workspacesDir, sanitized)
        if (folder.exists()) {
            throw IllegalStateException("Workspace '$sanitized' already exists")
        }
        if (!folder.mkdirs()) {
            throw java.io.IOException("Failed to create workspace directory: $sanitized")
        }
        WorkspaceFolder(
            id = "internal_$sanitized",
            name = sanitized,
            path = folder.absolutePath,
            isDefault = false,
            isExternal = false,
            fileCount = 0,
            exists = true
        )
    }

    /**
     * Registers an external device folder (picked via SAF) into saved workspaces.
     */
    suspend fun addExternalWorkspace(path: String, uriString: String? = null): WorkspaceFolder = withContext(Dispatchers.IO) {
        val file = File(path)
        val name = file.name.ifBlank { "External Project" }
        val id = "ext_" + UUID.randomUUID().toString().take(8)

        val folder = WorkspaceFolder(
            id = id,
            name = name,
            path = file.absolutePath,
            isDefault = false,
            isExternal = true,
            uriString = uriString,
            fileCount = file.listFiles { f -> !f.name.startsWith(".") }?.size ?: 0,
            exists = file.exists(),
            lastAccessed = System.currentTimeMillis()
        )

        val current = loadExternalWorkspaces().toMutableList()
        // Deduplicate by path
        current.removeAll { it.path == folder.path }
        current.add(0, folder)
        saveExternalWorkspaces(current)

        Log.i(TAG, "Added external workspace: ${folder.name} -> ${folder.path}")
        folder
    }

    /**
     * Deletes an internal workspace directory or removes an external workspace reference.
     */
    suspend fun deleteWorkspace(folder: WorkspaceFolder): Boolean = withContext(Dispatchers.IO) {
        if (folder.isDefault) return@withContext false

        if (folder.isExternal) {
            val current = loadExternalWorkspaces().toMutableList()
            val removed = current.removeAll { it.id == folder.id || it.path == folder.path }
            if (removed) {
                saveExternalWorkspaces(current)
            }
            return@withContext removed
        } else {
            val target = File(folder.path)
            if (!target.exists() || Files.isSymbolicLink(target.toPath())) {
                return@withContext false
            }
            val workspacesCanonical = workspacesDir.canonicalFile
            val targetCanonical = target.canonicalFile
            if (targetCanonical.toPath().startsWith(workspacesCanonical.toPath()) &&
                targetCanonical != workspacesCanonical
            ) {
                targetCanonical.deleteRecursively()
            } else {
                false
            }
        }
    }

    private data class AllowedWorkspaceRoots(
        val homeCanonical: Path,
        val homeWorkspacesCanonical: Path,
        val rootWorkspacesCanonical: Path,
        val homeWorkspaceCanonical: Path,
        val filesDirCanonical: Path,
        val appDataRoot: Path?,
        val externalRoots: List<Path>,
        val allowedRoots: List<Path>
    )

    private fun resolveAllowedRoots(): AllowedWorkspaceRoots {
        val homeCanonical = homeDir.canonicalFile.toPath()
        val homeWorkspacesCanonical = File(homeCanonical.toFile(), "workspaces").canonicalFile.toPath()
        val rootWorkspacesCanonical = File(context.filesDir, "workspaces").canonicalFile.toPath()
        val homeWorkspaceCanonical = File(homeCanonical.toFile(), "workspace").canonicalFile.toPath()
        val filesDirCanonical = context.filesDir.canonicalFile.toPath()
        val appDataRoot = context.filesDir.parentFile?.canonicalFile?.toPath()

        val externalRoots = mutableListOf<Path>()
        val allowedRoots = mutableListOf<Path>()
        allowedRoots.add(homeCanonical)
        allowedRoots.add(rootWorkspacesCanonical)
        for (ext in loadExternalWorkspaces()) {
            if (ext.path.isNotBlank()) {
                runCatching { File(ext.path).canonicalFile.toPath() }.getOrNull()?.let {
                    externalRoots.add(it)
                    allowedRoots.add(it)
                }
            }
        }

        return AllowedWorkspaceRoots(
            homeCanonical = homeCanonical,
            homeWorkspacesCanonical = homeWorkspacesCanonical,
            rootWorkspacesCanonical = rootWorkspacesCanonical,
            homeWorkspaceCanonical = homeWorkspaceCanonical,
            filesDirCanonical = filesDirCanonical,
            appDataRoot = appDataRoot,
            externalRoots = externalRoots,
            allowedRoots = allowedRoots
        )
    }

    /**
     * Scopes [SENSITIVE_APP_SEGMENTS] filtering to app-private paths under `context.filesDir`
     * while excluding user project roots (`home/workspaces`, `filesDir/workspaces`, and external SAF roots).
     */
    private fun shouldFilterSensitiveAppSegments(path: Path, roots: AllowedWorkspaceRoots): Boolean {
        if (!path.startsWith(roots.filesDirCanonical)) return false
        if (path.startsWith(roots.homeWorkspacesCanonical)) return false
        if (path.startsWith(roots.rootWorkspacesCanonical)) return false
        if (roots.externalRoots.any { path.startsWith(it) }) return false
        return true
    }

    /**
     * Verifies that [canonicalTarget] resides within a registered/managed workspace root
     * (and within [workspacePath] when supplied) and does not enter sensitive app internals.
     */
    private fun isWithinAllowedWorkspace(
        canonicalTarget: File,
        workspacePath: String? = null,
        preResolvedRoots: AllowedWorkspaceRoots? = null
    ): Boolean {
        return try {
            val targetPath = canonicalTarget.toPath()
            val roots = preResolvedRoots ?: resolveAllowedRoots()
            if (shouldFilterSensitiveAppSegments(targetPath, roots) && targetPath != roots.filesDirCanonical) {
                val rel = roots.filesDirCanonical.relativize(targetPath)
                for (i in 0 until rel.nameCount) {
                    if (rel.getName(i).toString() in SENSITIVE_APP_SEGMENTS) {
                        return false
                    }
                }
            }

            // Block sensitive credential directories directly under Default Home (outside project subdirs)
            val isInsideProjectSubdir =
                (targetPath.startsWith(roots.homeWorkspacesCanonical) && targetPath != roots.homeWorkspacesCanonical) ||
                    (targetPath.startsWith(roots.rootWorkspacesCanonical) && targetPath != roots.rootWorkspacesCanonical) ||
                    targetPath.startsWith(roots.homeWorkspaceCanonical)
            if (targetPath.startsWith(roots.homeCanonical) && !isInsideProjectSubdir) {
                val rel = roots.homeCanonical.relativize(targetPath)
                if (rel.nameCount > 0 && rel.getName(0).toString() in SENSITIVE_HOME_SEGMENTS) {
                    return false
                }
            }

            if (workspacePath != null) {
                val wsRoot = File(workspacePath).canonicalFile.toPath()
                if (wsRoot == roots.filesDirCanonical || (roots.appDataRoot != null && wsRoot == roots.appDataRoot)) {
                    return false
                }
                val isRegisteredOrManagedRoot = roots.allowedRoots.any { wsRoot.startsWith(it) }
                if (!isRegisteredOrManagedRoot) {
                    return false
                }
                return targetPath.startsWith(wsRoot)
            }

            roots.allowedRoots.any { targetPath.startsWith(it) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Lists files and folders within a workspace for browsing.
     * Sorted directories first, then files alphabetically.
     * Always excludes `.git` unless [showHidden] is true.
     */
    suspend fun listFiles(
        folderPath: String,
        showHidden: Boolean = false,
        workspacePath: String? = null
    ): List<WorkspaceFileItem> = withContext(Dispatchers.IO) {
        val dir = File(folderPath)
        if (Files.isSymbolicLink(dir.toPath()) || !dir.exists() || !dir.isDirectory) {
            return@withContext emptyList()
        }
        val dirCanonical = runCatching { dir.canonicalFile }.getOrNull() ?: return@withContext emptyList()
        val roots = resolveAllowedRoots()
        if (!isWithinAllowedWorkspace(dirCanonical, workspacePath, roots)) {
            Log.w(TAG, "Rejected listFiles outside allowed workspace boundaries: $folderPath")
            return@withContext emptyList()
        }

        val isDefaultHomeRoot = dirCanonical.toPath() == roots.homeCanonical
        val filterSensitiveAppSegments = shouldFilterSensitiveAppSegments(dirCanonical.toPath(), roots)
        val files = dirCanonical.listFiles() ?: emptyArray()
        val result = mutableListOf<WorkspaceFileItem>()

        for (f in files) {
            if (Files.isSymbolicLink(f.toPath())) continue
            if (filterSensitiveAppSegments && f.name in SENSITIVE_APP_SEGMENTS) continue
            if (isDefaultHomeRoot && f.name in SENSITIVE_HOME_SEGMENTS) continue
            if (!showHidden && (f.name == ".git" || f.name.startsWith("."))) continue

            val childCount = if (f.isDirectory) {
                val filterChildSensitive = filterSensitiveAppSegments &&
                    shouldFilterSensitiveAppSegments(f.toPath(), roots)
                f.listFiles()?.count { child ->
                    !Files.isSymbolicLink(child.toPath()) &&
                        (!filterChildSensitive || child.name !in SENSITIVE_APP_SEGMENTS) &&
                        (showHidden || (child.name != ".git" && !child.name.startsWith(".")))
                }
            } else {
                null
            }

            result.add(
                WorkspaceFileItem(
                    name = f.name,
                    path = f.absolutePath,
                    isDirectory = f.isDirectory,
                    sizeBytes = if (f.isFile) f.length() else 0L,
                    lastModified = f.lastModified(),
                    extension = if (f.isFile) f.extension.lowercase() else "",
                    childCount = childCount
                )
            )
        }

        // Sort: directories first, then alphabetical by name
        result.sortWith(compareBy<WorkspaceFileItem> { !it.isDirectory }.thenBy { it.name.lowercase() })
        result
    }

    /**
     * Checks whether a file appears to be binary by scanning the first [sampleBytes] for NUL bytes.
     */
    suspend fun isBinaryFile(
        filePath: String,
        sampleBytes: Int = 4096,
        workspacePath: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val f = File(filePath)
        if (Files.isSymbolicLink(f.toPath()) || !f.exists() || !f.isFile || f.length() <= 0L) return@withContext false
        try {
            val targetCanonical = f.canonicalFile
            if (!isWithinAllowedWorkspace(targetCanonical, workspacePath)) {
                return@withContext false
            }
            val buffer = ByteArray(sampleBytes)
            val read = targetCanonical.inputStream().use { it.read(buffer) }
            for (i in 0 until read) {
                if (buffer[i] == 0.toByte()) return@withContext true
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Reads text content of a file in a workspace (up to maxBytes) as a structured result.
     * Rejects symbolic links and enforces canonical containment unconditionally.
     */
    suspend fun readFileContentStructured(
        filePath: String,
        maxBytes: Int = 256 * 1024,
        workspacePath: String? = null
    ): FileContentResult = withContext(Dispatchers.IO) {
        val f = File(filePath)
        if (Files.isSymbolicLink(f.toPath())) {
            return@withContext FileContentResult(content = "", error = "Symbolic links are not allowed")
        }
        if (!f.exists() || !f.isFile) {
            return@withContext FileContentResult(content = "", error = "File does not exist")
        }
        try {
            val targetCanonical = f.canonicalFile
            if (!isWithinAllowedWorkspace(targetCanonical, workspacePath)) {
                return@withContext FileContentResult(content = "", error = "Path outside workspace")
            }
            val fileLen = targetCanonical.length()
            if (fileLen <= 0L) {
                return@withContext FileContentResult(
                    content = "",
                    isTruncated = false,
                    totalBytes = 0L,
                    isBinary = false,
                    error = null
                )
            }
            val targetSize = fileLen.coerceAtMost(maxBytes.toLong()).toInt()
            val buffer = ByteArray(targetSize)
            var totalRead = 0
            targetCanonical.inputStream().use { stream ->
                while (totalRead < targetSize) {
                    val read = stream.read(buffer, totalRead, targetSize - totalRead)
                    if (read == -1) break
                    totalRead += read
                }
            }
            if (totalRead <= 0) {
                return@withContext FileContentResult(
                    content = "",
                    isTruncated = false,
                    totalBytes = fileLen,
                    isBinary = false,
                    error = null
                )
            }
            val sampleLen = totalRead.coerceAtMost(4096)
            for (i in 0 until sampleLen) {
                if (buffer[i] == 0.toByte()) {
                    return@withContext FileContentResult(
                        content = "",
                        isTruncated = false,
                        totalBytes = fileLen,
                        isBinary = true,
                        error = null
                    )
                }
            }
            val content = String(buffer, 0, totalRead, Charsets.UTF_8)
            FileContentResult(
                content = content,
                isTruncated = fileLen > maxBytes.toLong(),
                totalBytes = fileLen,
                isBinary = false,
                error = null
            )
        } catch (e: Exception) {
            FileContentResult(content = "", error = e.message ?: "Unknown read error")
        }
    }

    /**
     * Reads text content of a file in a workspace (up to maxBytes).
     * Rejects symbolic links and enforces canonical containment unconditionally.
     */
    suspend fun readFileContent(
        filePath: String,
        maxBytes: Int = 256 * 1024,
        workspacePath: String? = null
    ): String = withContext(Dispatchers.IO) {
        val result = readFileContentStructured(filePath, maxBytes, workspacePath)
        if (result.error != null) {
            return@withContext if (result.error == "File does not exist") "" else "Error reading file: ${result.error}"
        }
        if (result.isBinary) {
            return@withContext "[Binary file — open externally to view]"
        }
        if (result.isTruncated) {
            "${result.content}\n\n... [Truncated: showing first $maxBytes of ${result.totalBytes} bytes]"
        } else {
            result.content
        }
    }

    /**
     * Saves UTF-8 text content back to an existing regular file inside [workspacePath].
     * Enforces workspace containment, rejects symlinks and `.git` segments, verifies size <= [maxBytes],
     * and writes atomically via temp file + rename with direct UTF-8 fallback for FUSE external storage.
     */
    suspend fun saveFileContent(
        workspacePath: String?,
        relativePath: String,
        content: String,
        maxBytes: Int = 256 * 1024
    ): Result<WorkspaceFileItem> = withContext(Dispatchers.IO) {
        runCatching {
            val wsPath = workspacePath?.trim().orEmpty()
            if (wsPath.isEmpty()) {
                throw IllegalArgumentException("Workspace path is required")
            }
            val cleanRel = relativePath.trim().trimStart('/').trimEnd('/')
            if (cleanRel.isEmpty() || cleanRel.contains('\\') || cleanRel.contains('\u0000')) {
                throw IllegalArgumentException("Invalid relative path: $relativePath")
            }
            val segments = cleanRel.split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." || it == ".git" }) {
                throw SecurityException("Invalid or protected relative path: $relativePath")
            }

            val rawRoot = File(wsPath)
            if (Files.isSymbolicLink(rawRoot.toPath()) || !rawRoot.exists() || !rawRoot.isDirectory) {
                throw IllegalArgumentException("Workspace directory does not exist")
            }
            val workspaceRoot = rawRoot.canonicalFile
            if (!isWithinAllowedWorkspace(workspaceRoot, wsPath)) {
                throw SecurityException("Workspace is outside allowed boundaries")
            }

            var cursor = workspaceRoot
            for (seg in segments) {
                cursor = File(cursor, seg)
                if (Files.isSymbolicLink(cursor.toPath())) {
                    throw SecurityException("Symbolic links are not allowed: $cleanRel")
                }
            }

            val canonicalTarget = cursor.canonicalFile
            if (!canonicalTarget.toPath().startsWith(workspaceRoot.toPath()) || canonicalTarget == workspaceRoot) {
                throw SecurityException("Path traversal attempt detected: $relativePath")
            }
            if (!isWithinAllowedWorkspace(canonicalTarget, wsPath)) {
                throw SecurityException("Target path is outside allowed workspaces: $relativePath")
            }
            if (!canonicalTarget.exists() || !canonicalTarget.isFile) {
                throw IllegalArgumentException("Target is not an existing regular file: $cleanRel")
            }
            if (canonicalTarget.length() > maxBytes.toLong()) {
                throw IllegalArgumentException("File exceeds maximum editable size ($maxBytes bytes)")
            }

            val parentDir = canonicalTarget.parentFile
                ?: throw IllegalStateException("Missing parent directory")
            val bytes = content.toByteArray(Charsets.UTF_8)
            var tempFile = File(parentDir, ".save_tmp_${UUID.randomUUID()}")
            while (tempFile.exists() || Files.isSymbolicLink(tempFile.toPath())) {
                tempFile = File(parentDir, ".save_tmp_${UUID.randomUUID()}")
            }
            var writtenViaRename = false
            try {
                FileOutputStream(tempFile).use { fos ->
                    fos.write(bytes)
                    fos.fd.sync()
                }
                if (tempFile.renameTo(canonicalTarget)) {
                    writtenViaRename = true
                }
            } catch (_: Exception) {
                // Fall back to direct UTF-8 write below for FUSE external storage
            } finally {
                if (!writtenViaRename && tempFile.exists()) {
                    tempFile.delete()
                }
            }
            if (!writtenViaRename) {
                FileOutputStream(canonicalTarget, false).use { fos ->
                    fos.write(bytes)
                    fos.fd.sync()
                }
            }

            WorkspaceFileItem(
                name = canonicalTarget.name,
                path = canonicalTarget.absolutePath,
                isDirectory = false,
                sizeBytes = canonicalTarget.length(),
                lastModified = canonicalTarget.lastModified(),
                extension = canonicalTarget.extension.lowercase(),
                childCount = null
            )
        }
    }

    /**
     * Recursively searches files and directories under [rootPath] matching [query].
     * Skips symlinks, build/cache directories, `.git`, and sensitive app/home directories.
     */
    suspend fun searchFilesRecursive(
        rootPath: String,
        workspacePath: String?,
        query: String,
        showHidden: Boolean,
        maxResults: Int = 200
    ): List<WorkspaceSearchResult> = withContext(Dispatchers.IO) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() || maxResults <= 0) {
            return@withContext emptyList()
        }
        val dir = File(rootPath)
        if (Files.isSymbolicLink(dir.toPath()) || !dir.exists() || !dir.isDirectory) {
            return@withContext emptyList()
        }
        val dirCanonical = runCatching { dir.canonicalFile }.getOrNull() ?: return@withContext emptyList()
        val roots = resolveAllowedRoots()
        if (!isWithinAllowedWorkspace(dirCanonical, workspacePath, roots)) {
            Log.w(TAG, "Rejected searchFilesRecursive outside allowed workspace boundaries: $rootPath")
            return@withContext emptyList()
        }

        val baseCanonical = workspacePath?.let { ws ->
            runCatching { File(ws).canonicalFile }.getOrNull()
        }?.takeIf { dirCanonical.toPath().startsWith(it.toPath()) } ?: dirCanonical
        val basePath = baseCanonical.toPath()

        val results = mutableListOf<WorkspaceSearchResult>()
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.addLast(dirCanonical to 0)
        var visitedEntries = 0
        val matchFullRel = trimmedQuery.contains('/')

        while (queue.isNotEmpty() && results.size < maxResults && visitedEntries < MAX_SEARCH_ENTRIES) {
            coroutineContext.ensureActive()
            val (currentDir, depth) = queue.removeFirst()
            val currentDirPath = currentDir.toPath()
            val isDefaultHomeRoot = currentDirPath == roots.homeCanonical
            val filterSensitiveAppSegments = shouldFilterSensitiveAppSegments(currentDirPath, roots)
            val children = currentDir.listFiles() ?: continue
            children.sortWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))

            for (f in children) {
                coroutineContext.ensureActive()
                if (visitedEntries >= MAX_SEARCH_ENTRIES || results.size >= maxResults) break
                if (Files.isSymbolicLink(f.toPath())) continue

                val name = f.name
                if (name == ".git" || name in EXCLUDED_SEGMENTS) continue
                if (filterSensitiveAppSegments && name in SENSITIVE_APP_SEGMENTS) continue
                if (isDefaultHomeRoot && name in SENSITIVE_HOME_SEGMENTS) continue
                if (!showHidden && name.startsWith(".")) continue

                visitedEntries++

                val relPath = basePath.relativize(f.toPath()).toString().replace('\\', '/')
                val matches = if (matchFullRel) {
                    relPath.contains(trimmedQuery, ignoreCase = true)
                } else {
                    name.contains(trimmedQuery, ignoreCase = true)
                }

                if (matches) {
                    val parentRel = relPath.substringBeforeLast('/', missingDelimiterValue = "")
                    val item = WorkspaceFileItem(
                        name = name,
                        path = f.absolutePath,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        lastModified = f.lastModified(),
                        extension = if (f.isFile) f.extension.lowercase() else "",
                        childCount = null
                    )
                    results.add(
                        WorkspaceSearchResult(
                            item = item,
                            relativePath = relPath,
                            parentRelativePath = parentRel
                        )
                    )
                }

                if (f.isDirectory && depth + 1 < MAX_SEARCH_DEPTH) {
                    queue.addLast(f to (depth + 1))
                }
            }
        }

        results.sortWith(
            compareBy<WorkspaceSearchResult>(
                { !it.item.isDirectory },
                { it.item.name.lowercase() },
                { it.relativePath.lowercase() }
            )
        )
        results
    }

    /**
     * Validates a new relative entry name/path under [folderPath] and resolves `(parent, target)`
     * after enforcing workspace containment and rejecting symlinks, traversal, and `.git` segments.
     */
    private fun validateAndResolveNewEntry(
        folderPath: String,
        entryName: String,
        workspacePath: String?,
        kindLabel: String
    ): Triple<String, File, File> {
        val cleanName = entryName.trim()
        if (cleanName.isEmpty() || cleanName.startsWith("/") || cleanName.endsWith("/") ||
            cleanName.contains('\\') || cleanName.contains('\u0000')
        ) {
            throw IllegalArgumentException("Invalid $kindLabel name: $entryName")
        }
        val segments = cleanName.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it == ".git" }) {
            throw IllegalArgumentException("Invalid $kindLabel name: $entryName")
        }
        val rawFolder = File(folderPath)
        if (Files.isSymbolicLink(rawFolder.toPath())) {
            throw SecurityException("Target directory cannot be a symbolic link: $folderPath")
        }
        val parent = rawFolder.canonicalFile
        if (!isWithinAllowedWorkspace(parent, workspacePath)) {
            throw SecurityException("Target directory is outside allowed workspaces: $folderPath")
        }
        var cursor = parent
        for (seg in segments) {
            cursor = File(cursor, seg)
            if (Files.isSymbolicLink(cursor.toPath())) {
                throw SecurityException("Target is or traverses a symbolic link: $cleanName")
            }
        }
        val target = cursor.canonicalFile
        if (!target.toPath().startsWith(parent.toPath()) || target == parent) {
            throw SecurityException("Path traversal attempt detected: $entryName")
        }
        if (!isWithinAllowedWorkspace(target, workspacePath)) {
            throw SecurityException("Target path is outside allowed workspaces: $entryName")
        }
        if (!parent.exists() && !parent.mkdirs()) {
            throw java.io.IOException("Failed to create parent directory: ${parent.name}")
        }
        return Triple(cleanName, parent, target)
    }

    /**
     * Creates a new empty file in the given workspace directory.
     * BUG-012: Enforces canonical path verification BEFORE mkdirs() to prevent path traversal outside workspace.
     */
    suspend fun createFile(
        folderPath: String,
        fileName: String,
        content: String = "",
        workspacePath: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val (cleanName, _, target) = validateAndResolveNewEntry(
                folderPath = folderPath,
                entryName = fileName,
                workspacePath = workspacePath,
                kindLabel = "file"
            )
            val targetParent = target.parentFile
            if (targetParent != null && !targetParent.exists() && !targetParent.mkdirs()) {
                throw java.io.IOException("Failed to create parent directory: ${targetParent.name}")
            }
            if (target.exists()) {
                throw IllegalStateException("File already exists: $cleanName")
            }
            if (!target.createNewFile()) {
                throw java.io.IOException("Failed to create file: $cleanName")
            }
            if (content.isNotEmpty()) {
                target.writeText(content)
            }
            target
        }
    }

    /**
     * Creates a new directory in the given workspace.
     * BUG-012: Enforces canonical path verification BEFORE mkdirs() to prevent path traversal outside workspace.
     */
    suspend fun createDirectory(
        folderPath: String,
        dirName: String,
        workspacePath: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val (cleanName, _, target) = validateAndResolveNewEntry(
                folderPath = folderPath,
                entryName = dirName,
                workspacePath = workspacePath,
                kindLabel = "directory"
            )
            if (target.exists()) {
                throw IllegalStateException("Directory already exists: $cleanName")
            }
            if (!target.mkdirs()) {
                throw java.io.IOException("Failed to create directory: $cleanName")
            }
            target
        }
    }

    /**
     * Renames a file or directory within [workspace] safely.
     * Rejects empty names, path separators, `.`, `..`, `.git`, workspace root, and symlinks.
     * Supports case-only renames on case-insensitive storage via a two-step temporary rename.
     */
    suspend fun renameEntry(
        workspace: WorkspaceFolder,
        relativePath: String,
        newName: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanRel = relativePath.trim().trimStart('/').trimEnd('/')
            val cleanNew = newName.trim()
            if (cleanRel.isEmpty() || cleanRel.contains('\\') || cleanRel.contains('\u0000')) {
                throw IllegalArgumentException("Cannot rename root or invalid path")
            }
            val segments = cleanRel.split('/')
            if (segments.any { it == ".." || it == "." || it == ".git" || it.isEmpty() }) {
                throw SecurityException("Invalid or protected relative path: $relativePath")
            }
            if (cleanNew.isEmpty() || cleanNew == "." || cleanNew == ".." || cleanNew == ".git" ||
                cleanNew.contains('/') || cleanNew.contains('\\') || cleanNew.contains('\u0000')
            ) {
                throw IllegalArgumentException("Invalid new name: $newName")
            }

            val rawRoot = File(workspace.path)
            if (Files.isSymbolicLink(rawRoot.toPath())) {
                throw SecurityException("Workspace root cannot be a symbolic link")
            }
            val workspaceRoot = rawRoot.canonicalFile
            if (!isWithinAllowedWorkspace(workspaceRoot, workspace.path)) {
                throw SecurityException("Workspace is outside allowed boundaries")
            }
            var cursor = workspaceRoot
            for (seg in segments) {
                cursor = File(cursor, seg)
                if (Files.isSymbolicLink(cursor.toPath())) {
                    throw SecurityException("Cannot rename symbolic link")
                }
            }
            if (!cursor.exists()) {
                throw IllegalArgumentException("Entry does not exist: $cleanRel")
            }
            val targetCanonical = cursor.canonicalFile
            if (!targetCanonical.toPath().startsWith(workspaceRoot.toPath()) || targetCanonical == workspaceRoot) {
                throw SecurityException("Path traversal attempt detected: $relativePath")
            }
            if (!isWithinAllowedWorkspace(targetCanonical, workspace.path)) {
                throw SecurityException("Target is outside allowed workspace boundaries: $relativePath")
            }
            if (targetCanonical.name == cleanNew) {
                return@runCatching
            }

            val parentDir = targetCanonical.parentFile
                ?: throw IllegalStateException("Missing parent directory")
            val dest = File(parentDir, cleanNew)
            if (Files.isSymbolicLink(dest.toPath())) {
                throw SecurityException("Destination is a symbolic link")
            }
            val destCanonical = dest.canonicalFile
            if (!destCanonical.toPath().startsWith(workspaceRoot.toPath()) ||
                !isWithinAllowedWorkspace(destCanonical, workspace.path)
            ) {
                throw SecurityException("Destination escapes workspace: $newName")
            }

            val isSameFileCaseRename = destCanonical == targetCanonical ||
                (dest.exists() && runCatching { Files.isSameFile(targetCanonical.toPath(), dest.toPath()) }.getOrDefault(false))
            if (isSameFileCaseRename) {
                var tempFile = File(parentDir, ".rename_tmp_${UUID.randomUUID()}")
                while (tempFile.exists() || Files.isSymbolicLink(tempFile.toPath())) {
                    tempFile = File(parentDir, ".rename_tmp_${UUID.randomUUID()}")
                }
                if (!targetCanonical.renameTo(tempFile)) {
                    throw java.io.IOException("Failed to stage rename for '${targetCanonical.name}'")
                }
                if (!tempFile.renameTo(dest)) {
                    tempFile.renameTo(targetCanonical)
                    throw java.io.IOException("Failed to rename '${targetCanonical.name}' to '$cleanNew'")
                }
            } else {
                if (destCanonical.exists()) {
                    throw IllegalStateException("An entry named '$cleanNew' already exists")
                }
                if (!targetCanonical.renameTo(destCanonical)) {
                    throw java.io.IOException("Failed to rename '${targetCanonical.name}' to '$cleanNew'")
                }
            }
        }
    }

    /**
     * Deletes a file or directory within [workspace] safely.
     * Rejects workspace root, `.git`, path traversal, and symbolic links.
     */
    suspend fun deleteEntry(
        workspace: WorkspaceFolder,
        relativePath: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanRel = relativePath.trim().trimStart('/').trimEnd('/')
            if (cleanRel.isEmpty() || cleanRel.contains('\\') || cleanRel.contains('\u0000')) {
                throw IllegalArgumentException("Cannot delete root or invalid path")
            }
            val segments = cleanRel.split('/')
            if (segments.any { it == ".." || it == "." || it == ".git" || it.isEmpty() }) {
                throw SecurityException("Invalid or protected relative path: $relativePath")
            }

            val rawRoot = File(workspace.path)
            if (Files.isSymbolicLink(rawRoot.toPath())) {
                throw SecurityException("Workspace root cannot be a symbolic link")
            }
            val workspaceRoot = rawRoot.canonicalFile
            if (!isWithinAllowedWorkspace(workspaceRoot, workspace.path)) {
                throw SecurityException("Workspace is outside allowed boundaries")
            }
            var cursor = workspaceRoot
            for (seg in segments) {
                cursor = File(cursor, seg)
                if (Files.isSymbolicLink(cursor.toPath())) {
                    throw SecurityException("Cannot delete symbolic link")
                }
            }
            if (!cursor.exists()) {
                throw IllegalArgumentException("Entry does not exist: $cleanRel")
            }
            val targetCanonical = cursor.canonicalFile
            if (!targetCanonical.toPath().startsWith(workspaceRoot.toPath()) || targetCanonical == workspaceRoot) {
                throw SecurityException("Path traversal attempt detected: $relativePath")
            }
            if (!isWithinAllowedWorkspace(targetCanonical, workspace.path)) {
                throw SecurityException("Target is outside allowed workspace boundaries: $relativePath")
            }

            val deleted = if (targetCanonical.isDirectory) {
                targetCanonical.deleteRecursively()
            } else {
                targetCanonical.delete()
            }
            if (!deleted) {
                throw java.io.IOException("Failed to delete '${targetCanonical.name}'")
            }
        }
    }

    /**
     * Extracts structural symbols (classes, functions, headings, JSON keys) from source text.
     * Runs on [Dispatchers.Default] and caps scanning at 5000 lines and 300 symbols.
     */
    suspend fun extractCodeStructure(
        content: String,
        extension: String
    ): List<CodeSymbol> = withContext(Dispatchers.Default) {
        if (content.isBlank()) return@withContext emptyList()
        val ext = extension.lowercase().trimStart('.')
        val symbols = mutableListOf<CodeSymbol>()
        var lineIndex = 0
        var braceDepth = 0

        for (rawLine in content.lineSequence()) {
            lineIndex++
            if (lineIndex > MAX_STRUCTURE_LINES || symbols.size >= MAX_STRUCTURE_SYMBOLS) break

            val trimmed = rawLine.trimStart()
            val indentDepth = ((rawLine.length - trimmed.length) / 4).coerceIn(0, 4)

            when (ext) {
                "kt", "kts" -> {
                    val typeMatch = KT_TYPE_REGEX.find(rawLine)
                    if (typeMatch != null) {
                        symbols.add(CodeSymbol(typeMatch.groupValues[2], typeMatch.groupValues[1], lineIndex, braceDepth.coerceAtMost(4)))
                    } else {
                        val funMatch = KT_FUN_REGEX.find(rawLine)
                        if (funMatch != null) {
                            symbols.add(CodeSymbol(funMatch.groupValues[1], "fun", lineIndex, braceDepth.coerceAtMost(4)))
                        }
                    }
                    braceDepth = (braceDepth + rawLine.count { it == '{' } - rawLine.count { it == '}' }).coerceAtLeast(0)
                }
                "java" -> {
                    val typeMatch = JAVA_TYPE_REGEX.find(rawLine)
                    if (typeMatch != null) {
                        symbols.add(CodeSymbol(typeMatch.groupValues[2], typeMatch.groupValues[1], lineIndex, braceDepth.coerceAtMost(4)))
                    } else if (braceDepth > 0 && !trimmed.startsWith("if") && !trimmed.startsWith("for") &&
                        !trimmed.startsWith("while") && !trimmed.startsWith("switch") && !trimmed.startsWith("catch")
                    ) {
                        val methodMatch = JAVA_METHOD_REGEX.find(rawLine)
                        if (methodMatch != null) {
                            symbols.add(CodeSymbol(methodMatch.groupValues[1], "method", lineIndex, braceDepth.coerceAtMost(4)))
                        }
                    }
                    braceDepth = (braceDepth + rawLine.count { it == '{' } - rawLine.count { it == '}' }).coerceAtLeast(0)
                }
                "py" -> {
                    val classMatch = PY_CLASS_REGEX.find(rawLine)
                    if (classMatch != null) {
                        val d = (classMatch.groupValues[1].length / 4).coerceIn(0, 4)
                        symbols.add(CodeSymbol(classMatch.groupValues[2], "class", lineIndex, d))
                    } else {
                        val defMatch = PY_DEF_REGEX.find(rawLine)
                        if (defMatch != null) {
                            val d = (defMatch.groupValues[1].length / 4).coerceIn(0, 4)
                            symbols.add(CodeSymbol(defMatch.groupValues[2], "def", lineIndex, d))
                        }
                    }
                }
                "js", "jsx", "ts", "tsx", "mjs", "cjs" -> {
                    val typeMatch = JS_TYPE_REGEX.find(rawLine)
                    if (typeMatch != null) {
                        symbols.add(CodeSymbol(typeMatch.groupValues[2], typeMatch.groupValues[1], lineIndex, braceDepth.coerceAtMost(4)))
                    } else {
                        val funMatch = JS_FUN_REGEX.find(rawLine)
                        if (funMatch != null) {
                            symbols.add(CodeSymbol(funMatch.groupValues[1], "function", lineIndex, braceDepth.coerceAtMost(4)))
                        } else {
                            val arrowMatch = JS_ARROW_REGEX.find(rawLine)
                            if (arrowMatch != null) {
                                symbols.add(CodeSymbol(arrowMatch.groupValues[1], "fn", lineIndex, braceDepth.coerceAtMost(4)))
                            }
                        }
                    }
                    braceDepth = (braceDepth + rawLine.count { it == '{' } - rawLine.count { it == '}' }).coerceAtLeast(0)
                }
                "go" -> {
                    val typeMatch = GO_TYPE_REGEX.find(rawLine)
                    if (typeMatch != null) {
                        symbols.add(CodeSymbol(typeMatch.groupValues[1], typeMatch.groupValues[2], lineIndex, 0))
                    } else {
                        val funcMatch = GO_FUNC_REGEX.find(rawLine)
                        if (funcMatch != null) {
                            symbols.add(CodeSymbol(funcMatch.groupValues[1], "func", lineIndex, 0))
                        }
                    }
                }
                "rs" -> {
                    val itemMatch = RS_ITEM_REGEX.find(rawLine)
                    if (itemMatch != null) {
                        symbols.add(CodeSymbol(itemMatch.groupValues[2], itemMatch.groupValues[1], lineIndex, indentDepth))
                    }
                }
                "md", "markdown" -> {
                    val headingMatch = MD_HEADING_REGEX.find(rawLine)
                    if (headingMatch != null) {
                        val level = headingMatch.groupValues[1].length
                        symbols.add(CodeSymbol(headingMatch.groupValues[2].trim(), "H$level", lineIndex, (level - 1).coerceAtLeast(0)))
                    }
                }
                "json" -> {
                    val keyMatch = JSON_KEY_REGEX.find(rawLine)
                    if (keyMatch != null) {
                        val d = (keyMatch.groupValues[1].length / 2).coerceIn(0, 3)
                        if (d <= 2) {
                            symbols.add(CodeSymbol(keyMatch.groupValues[2], "key", lineIndex, d))
                        }
                    }
                }
                else -> break
            }
        }
        symbols
    }

    /**
     * Exports a workspace folder into a standard ZIP archive for sharing or backup.
     * Excludes transient build and heavy cache directories to preserve space.
     */
    suspend fun exportWorkspaceToZip(folder: WorkspaceFolder, outputDir: File): File = withContext(Dispatchers.IO) {
        val sourceDir = File(folder.path)
        if (!sourceDir.exists() || !sourceDir.isDirectory) {
            throw IllegalArgumentException("Workspace directory does not exist: ${folder.path}")
        }

        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }

        val cleanName = folder.name.replace(Regex("""[^a-zA-Z0-9_\-]"""), "_")
        val timestamp = System.currentTimeMillis()
        val zipFile = File(outputDir, "${cleanName}_${timestamp}.zip")

        val isDefaultHome = folder.isDefault || runCatching {
            sourceDir.canonicalFile == homeDir.canonicalFile
        }.getOrDefault(false)

        try {
            FileOutputStream(zipFile).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    val sourcePath = sourceDir.toPath()
                    var entryCount = 0

                    sourceDir.walkTopDown()
                        .onEnter { dir ->
                            if (dir == sourceDir) {
                                return@onEnter !Files.isSymbolicLink(dir.toPath())
                            }
                            if (Files.isSymbolicLink(dir.toPath())) {
                                return@onEnter false
                            }
                            val name = dir.name
                            if (name in EXCLUDED_SEGMENTS) {
                                return@onEnter false
                            }
                            if (name == "objects" && dir.parentFile?.name == ".git") {
                                return@onEnter false
                            }
                            if (isDefaultHome) {
                                if (name in DEFAULT_HOME_EXCLUDED_SEGMENTS) {
                                    return@onEnter false
                                }
                                val rel = sourcePath.relativize(dir.toPath()).toString().replace('\\', '/')
                                if (rel == "workspaces") {
                                    return@onEnter false
                                }
                            }
                            true
                        }
                        .forEach { file ->
                            if (file == sourceDir || Files.isSymbolicLink(file.toPath())) {
                                return@forEach
                            }
                            val relativePath = sourcePath.relativize(file.toPath()).toString().replace('\\', '/')
                            if (relativePath.isEmpty()) {
                                return@forEach
                            }
                            if (file.isFile) {
                                val name = file.name
                                if (name in EXCLUDED_SEGMENTS || (isDefaultHome && name in DEFAULT_HOME_EXCLUDED_SEGMENTS)) {
                                    return@forEach
                                }
                                val entry = ZipEntry(relativePath)
                                entry.time = file.lastModified()
                                zos.putNextEntry(entry)
                                FileInputStream(file).use { fis ->
                                    fis.copyTo(zos)
                                }
                                zos.closeEntry()
                                entryCount++
                            } else if (file.isDirectory) {
                                val entry = ZipEntry("$relativePath/")
                                entry.time = file.lastModified()
                                zos.putNextEntry(entry)
                                zos.closeEntry()
                                entryCount++
                            }
                        }

                    if (entryCount == 0) {
                        val rootEntry = ZipEntry("$cleanName/")
                        rootEntry.time = sourceDir.lastModified()
                        zos.putNextEntry(rootEntry)
                        zos.closeEntry()
                    }
                }
            }
        } catch (e: Exception) {
            zipFile.delete()
            throw e
        }
        zipFile
    }

    private fun loadExternalWorkspaces(): List<WorkspaceFolder> {
        if (!externalWorkspacesFile.exists()) return emptyList()
        val list = mutableListOf<WorkspaceFolder>()
        try {
            val text = externalWorkspacesFile.readText()
            val array = JSONArray(text)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    WorkspaceFolder(
                        id = obj.optString("id", "ext_$i"),
                        name = obj.optString("name", "Project"),
                        path = obj.optString("path", ""),
                        isDefault = false,
                        isExternal = true,
                        uriString = obj.optString("uriString").ifBlank { null },
                        fileCount = 0,
                        lastAccessed = obj.optLong("lastAccessed", System.currentTimeMillis())
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading saved external workspaces: ${e.message}")
        }
        return list
    }

    private fun saveExternalWorkspaces(workspaces: List<WorkspaceFolder>) {
        try {
            val array = JSONArray()
            for (w in workspaces) {
                if (!w.isExternal) continue
                val obj = JSONObject().apply {
                    put("id", w.id)
                    put("name", w.name)
                    put("path", w.path)
                    put("uriString", w.uriString ?: "")
                    put("lastAccessed", w.lastAccessed)
                }
                array.put(obj)
            }
            externalWorkspacesFile.writeText(array.toString(2))
        } catch (e: Exception) {
            Log.e(TAG, "Error saving external workspaces: ${e.message}")
        }
    }
}
