package com.androidworkspace.ui.workspaces

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidworkspace.chat.StreamJsonManager
import com.androidworkspace.model.ConversationItem
import com.androidworkspace.model.FileContentResult
import com.androidworkspace.model.WorkspaceFileItem
import com.androidworkspace.model.WorkspaceFolder
import com.androidworkspace.model.WorkspaceSearchResult
import com.androidworkspace.model.WorkspaceTreeNode
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.CodeSymbol
import com.androidworkspace.service.ConversationManager
import com.androidworkspace.service.SafUriUtils
import com.androidworkspace.service.WorkspaceManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ExternalWorkspaceResult {
    data class Success(val folder: WorkspaceFolder) : ExternalWorkspaceResult
    data object PermissionRequired : ExternalWorkspaceResult
    data object InvalidPath : ExternalWorkspaceResult
    data class UnsupportedProvider(val message: String) : ExternalWorkspaceResult
}

class WorkspacesViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "WorkspacesViewModel"
    }

    private val conversationManager = ConversationManager(application)
    private val workspaceManager = WorkspaceManager(application)
    private val appSettings = AppSettings.getInstance(application)

    private val _conversations = MutableStateFlow<List<ConversationItem>>(emptyList())
    val conversations: StateFlow<List<ConversationItem>> = _conversations.asStateFlow()

    private val _workspaces = MutableStateFlow<List<WorkspaceFolder>>(emptyList())
    val workspaces: StateFlow<List<WorkspaceFolder>> = _workspaces.asStateFlow()

    val activeWorkspacePath: StateFlow<String> = appSettings.activeWorkspace

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isStoragePermissionGranted = MutableStateFlow(SafUriUtils.hasAllFilesAccess(application))
    val isStoragePermissionGranted: StateFlow<Boolean> = _isStoragePermissionGranted.asStateFlow()

    // File browser state
    private val _browsingWorkspace = MutableStateFlow<WorkspaceFolder?>(null)
    val browsingWorkspace: StateFlow<WorkspaceFolder?> = _browsingWorkspace.asStateFlow()

    private val _currentSubpath = MutableStateFlow("")
    val currentSubpath: StateFlow<String> = _currentSubpath.asStateFlow()

    private val _workspaceFiles = MutableStateFlow<List<WorkspaceFileItem>>(emptyList())
    val workspaceFiles: StateFlow<List<WorkspaceFileItem>> = _workspaceFiles.asStateFlow()

    private val _isLoadingFiles = MutableStateFlow(false)
    val isLoadingFiles: StateFlow<Boolean> = _isLoadingFiles.asStateFlow()

    val treeViewEnabled: StateFlow<Boolean> = appSettings.workspaceTreeViewEnabled
    val showHiddenFiles: StateFlow<Boolean> = appSettings.workspaceShowHiddenFiles
    val codePreviewWordWrap: StateFlow<Boolean> = appSettings.codePreviewWordWrap

    // IDE tree state
    private val _expandedRelativePaths = MutableStateFlow<Set<String>>(emptySet())
    val expandedRelativePaths: StateFlow<Set<String>> = _expandedRelativePaths.asStateFlow()

    private val _treeNodes = MutableStateFlow<List<WorkspaceTreeNode>>(emptyList())
    val treeNodes: StateFlow<List<WorkspaceTreeNode>> = _treeNodes.asStateFlow()

    private val _loadingTreePaths = MutableStateFlow<Set<String>>(emptySet())
    val loadingTreePaths: StateFlow<Set<String>> = _loadingTreePaths.asStateFlow()

    // Workspace search state
    private val _fileSearchQuery = MutableStateFlow("")
    val fileSearchQuery: StateFlow<String> = _fileSearchQuery.asStateFlow()

    private val _searchAllWorkspace = MutableStateFlow(false)
    val searchAllWorkspace: StateFlow<Boolean> = _searchAllWorkspace.asStateFlow()

    private val _searchResults = MutableStateFlow<List<WorkspaceSearchResult>>(emptyList())
    val searchResults: StateFlow<List<WorkspaceSearchResult>> = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    fun getCurrentBrowsingPath(): String {
        val root = _browsingWorkspace.value?.path ?: return ""
        val sub = sanitizeSubpath(_currentSubpath.value) ?: return root
        return if (sub.isEmpty()) root else File(root, sub).absolutePath
    }

    // File preview state (fileItem to content string)
    private val _filePreview = MutableStateFlow<Pair<WorkspaceFileItem, String>?>(null)
    val filePreview: StateFlow<Pair<WorkspaceFileItem, String>?> = _filePreview.asStateFlow()

    private val _filePreviewResult = MutableStateFlow<FileContentResult?>(null)
    val filePreviewResult: StateFlow<FileContentResult?> = _filePreviewResult.asStateFlow()

    private val _isLoadingPreview = MutableStateFlow(false)
    val isLoadingPreview: StateFlow<Boolean> = _isLoadingPreview.asStateFlow()

    private val _fileSymbols = MutableStateFlow<List<CodeSymbol>>(emptyList())
    val fileSymbols: StateFlow<List<CodeSymbol>> = _fileSymbols.asStateFlow()

    // Workspace ZIP export loading state
    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private var refreshJob: Job? = null
    private var listingJob: Job? = null
    private var previewJob: Job? = null
    private var searchJob: Job? = null
    private var treeRefreshJob: Job? = null
    private val treeLoadJobs = mutableMapOf<String, Job>()
    private val treeChildrenCache = mutableMapOf<String, List<WorkspaceFileItem>>()
    private var browserGeneration: Long = 0L

    init {
        refresh()
    }

    fun checkStoragePermission() {
        _isStoragePermissionGranted.value = SafUriUtils.hasAllFilesAccess(getApplication())
    }

    fun refresh() {
        checkStoragePermission()
        refreshJob?.cancel()
        val newJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            _isLoading.value = true
            try {
                _conversations.value = conversationManager.getConversations()
                _workspaces.value = workspaceManager.listWorkspaces()

                // If currently browsing a folder, delegate to loadDirectoryFiles() to avoid racing listingJob
                if (_browsingWorkspace.value != null) {
                    loadDirectoryFiles()
                    if (treeViewEnabled.value || treeChildrenCache.isNotEmpty()) {
                        reloadTreeWithExpanded()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error refreshing workspaces: ${e.message}")
            } finally {
                if (refreshJob === coroutineContext[Job]) {
                    _isLoading.value = false
                }
            }
        }
        refreshJob = newJob
        newJob.start()
    }

    fun switchWorkspace(folder: WorkspaceFolder) {
        if (appSettings.activeWorkspace.value == folder.path) {
            return
        }
        // Clear targeted conversation before switching workspace so StreamJsonManager never reads a stale ID
        appSettings.setTargetConversation(null)
        appSettings.setActiveWorkspace(folder.path)
        refresh()
    }

    fun createInternalWorkspace(
        name: String,
        onResult: (Result<WorkspaceFolder>) -> Unit = {}
    ) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            onResult(Result.failure(IllegalArgumentException("Workspace name cannot be empty")))
            return
        }
        viewModelScope.launch {
            val result = runCatching {
                val created = workspaceManager.createWorkspace(trimmed)
                appSettings.setTargetConversation(null)
                appSettings.setActiveWorkspace(created.path)
                refresh()
                created
            }
            onResult(result)
        }
    }

    fun addExternalWorkspace(treeUri: Uri, onResult: ((ExternalWorkspaceResult) -> Unit)? = null) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                when (val resolution = SafUriUtils.resolveTreeUri(getApplication(), treeUri)) {
                    is SafUriUtils.TreeUriResolution.Unsupported -> {
                        null to ExternalWorkspaceResult.UnsupportedProvider(resolution.message)
                    }
                    is SafUriUtils.TreeUriResolution.Resolved -> {
                        val resolvedPath = resolution.path
                        when {
                            resolvedPath.isBlank() -> null to ExternalWorkspaceResult.InvalidPath
                            !SafUriUtils.hasAllFilesAccess(getApplication()) -> null to ExternalWorkspaceResult.PermissionRequired
                            File(resolvedPath).let { it.exists() && it.isDirectory } -> resolvedPath to null
                            else -> null to ExternalWorkspaceResult.InvalidPath
                        }
                    }
                }
            }
            val validPath = outcome.first
            if (validPath != null) {
                val created = workspaceManager.addExternalWorkspace(validPath, treeUri.toString())
                appSettings.setTargetConversation(null)
                appSettings.setActiveWorkspace(created.path)
                refresh()
                onResult?.invoke(ExternalWorkspaceResult.Success(created))
            } else {
                val failureResult = outcome.second ?: ExternalWorkspaceResult.InvalidPath
                Log.e(TAG, "Could not add external workspace for tree URI $treeUri: $failureResult")
                onResult?.invoke(failureResult)
            }
        }
    }

    fun deleteWorkspace(folder: WorkspaceFolder, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val deleted = workspaceManager.deleteWorkspace(folder)
            if (deleted) {
                // If the deleted workspace was active, fall back to default home
                if (appSettings.activeWorkspace.value == folder.path) {
                    val defaultHome = getApplication<Application>().filesDir.resolve("home").absolutePath
                    appSettings.setTargetConversation(null)
                    appSettings.setActiveWorkspace(defaultHome)
                }
                if (_browsingWorkspace.value?.id == folder.id) {
                    closeFileBrowser()
                }
                refresh()
            }
            onResult(deleted)
        }
    }

    private fun sanitizeSubpath(raw: String): String? {
        val trimmed = raw.trim().trimStart('/').trimEnd('/')
        if (trimmed.contains('\\') || trimmed.contains('\u0000')) return null
        if (trimmed.isEmpty()) return ""
        val segments = trimmed.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }

    /**
     * Pure path normalization returning [itemPath] relative to [workspace.path]
     * without performing Main-thread canonical disk I/O.
     */
    fun resolveRelativePath(workspace: WorkspaceFolder, itemPath: String): String {
        val baseNorm = File(workspace.path).toPath().toAbsolutePath().normalize()
        val targetNorm = File(itemPath).toPath().toAbsolutePath().normalize()
        if (targetNorm == baseNorm) return ""
        if (targetNorm.startsWith(baseNorm)) {
            return baseNorm.relativize(targetNorm).toString().replace('\\', '/')
        }
        val baseStr = workspace.path.replace('\\', '/').trimEnd('/')
        val itemStr = itemPath.replace('\\', '/').trimEnd('/')
        return when {
            itemStr == baseStr -> ""
            itemStr.startsWith("$baseStr/") -> itemStr.removePrefix("$baseStr/")
            else -> itemStr.substringAfterLast('/')
        }
    }

    private fun loadDirectoryFiles() {
        listingJob?.cancel()
        val workspace = _browsingWorkspace.value
        val targetPath = getCurrentBrowsingPath()
        if (workspace == null || targetPath.isEmpty()) {
            _workspaceFiles.value = emptyList()
            _isLoadingFiles.value = false
            return
        }
        val gen = browserGeneration
        val showHidden = showHiddenFiles.value
        val isRoot = _currentSubpath.value.isEmpty()
        val newJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            _isLoadingFiles.value = true
            try {
                val files = workspaceManager.listFiles(
                    folderPath = targetPath,
                    showHidden = showHidden,
                    workspacePath = workspace.path
                )
                ensureActive()
                if (listingJob === coroutineContext[Job] &&
                    gen == browserGeneration &&
                    getCurrentBrowsingPath() == targetPath
                ) {
                    _workspaceFiles.value = files
                    if (isRoot) {
                        treeChildrenCache[""] = files
                        rebuildTreeNodes()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error loading directory files for $targetPath: ${e.message}")
            } finally {
                if (listingJob === coroutineContext[Job]) {
                    _isLoadingFiles.value = false
                }
            }
        }
        listingJob = newJob
        newJob.start()
    }

    private fun loadTreeRoot() {
        val workspace = _browsingWorkspace.value ?: return
        val gen = browserGeneration
        val showHidden = showHiddenFiles.value
        treeLoadJobs.remove("")?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val files = workspaceManager.listFiles(
                    folderPath = workspace.path,
                    showHidden = showHidden,
                    workspacePath = workspace.path
                )
                ensureActive()
                if (gen == browserGeneration && _browsingWorkspace.value?.path == workspace.path) {
                    treeChildrenCache[""] = files
                    rebuildTreeNodes()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error loading tree root for ${workspace.path}: ${e.message}")
            } finally {
                if (treeLoadJobs[""] === coroutineContext[Job]) {
                    treeLoadJobs.remove("")
                }
            }
        }
        treeLoadJobs[""] = job
        job.start()
    }

    private fun reloadTreeWithExpanded() {
        val workspace = _browsingWorkspace.value ?: return
        val gen = browserGeneration
        val showHidden = showHiddenFiles.value
        val pathsToLoad = (listOf("") + _expandedRelativePaths.value.toList())
            .distinct()
            .sortedBy { it.count { c -> c == '/' } }

        treeRefreshJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val loaded = mutableMapOf<String, List<WorkspaceFileItem>>()
                for (rel in pathsToLoad) {
                    ensureActive()
                    val dirPath = if (rel.isEmpty()) workspace.path else File(workspace.path, rel).absolutePath
                    loaded[rel] = workspaceManager.listFiles(
                        folderPath = dirPath,
                        showHidden = showHidden,
                        workspacePath = workspace.path
                    )
                }
                ensureActive()
                if (treeRefreshJob === coroutineContext[Job] &&
                    gen == browserGeneration &&
                    _browsingWorkspace.value?.path == workspace.path
                ) {
                    treeChildrenCache.clear()
                    treeChildrenCache.putAll(loaded)
                    rebuildTreeNodes()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error reloading workspace tree: ${e.message}")
            } finally {
                if (treeRefreshJob === coroutineContext[Job]) {
                    treeRefreshJob = null
                }
            }
        }
        treeRefreshJob = job
        job.start()
    }

    private fun rebuildTreeNodes() {
        val rootItems = treeChildrenCache[""]
        if (rootItems == null) {
            _treeNodes.value = emptyList()
            return
        }
        val expanded = _expandedRelativePaths.value
        val loading = _loadingTreePaths.value
        val nodes = mutableListOf<WorkspaceTreeNode>()

        fun appendLevel(items: List<WorkspaceFileItem>, parentRel: String, depth: Int) {
            for (item in items) {
                val relPath = if (parentRel.isEmpty()) item.name else "$parentRel/${item.name}"
                val isDir = item.isDirectory
                val isExpanded = isDir && relPath in expanded
                val isLoading = isDir && relPath in loading
                nodes.add(
                    WorkspaceTreeNode(
                        item = item,
                        relativePath = relPath,
                        depth = depth,
                        isExpanded = isExpanded,
                        isLoading = isLoading
                    )
                )
                if (isExpanded) {
                    val children = treeChildrenCache[relPath]
                    if (children != null) {
                        appendLevel(children, relPath, depth + 1)
                    }
                }
            }
        }

        appendLevel(rootItems, "", 0)
        _treeNodes.value = nodes
    }

    fun setTreeViewEnabled(enabled: Boolean) {
        appSettings.setWorkspaceTreeViewEnabled(enabled)
        if (enabled && _browsingWorkspace.value != null) {
            if (!treeChildrenCache.containsKey("")) {
                loadTreeRoot()
            } else {
                rebuildTreeNodes()
            }
        }
    }

    fun setCodePreviewWordWrap(enabled: Boolean) {
        appSettings.setCodePreviewWordWrap(enabled)
    }

    fun toggleShowHiddenFiles() {
        appSettings.setWorkspaceShowHiddenFiles(!showHiddenFiles.value)
        if (_browsingWorkspace.value != null) {
            loadDirectoryFiles()
            reloadTreeWithExpanded()
            if (_searchAllWorkspace.value && _fileSearchQuery.value.isNotBlank()) {
                updateFileSearchQuery(_fileSearchQuery.value, true)
            }
        }
    }

    fun toggleTreeDirectory(relativePath: String) {
        val cleanRel = sanitizeSubpath(relativePath)
        if (cleanRel.isNullOrEmpty()) return
        val workspace = _browsingWorkspace.value ?: return

        if (cleanRel in _expandedRelativePaths.value) {
            treeLoadJobs.remove(cleanRel)?.cancel()
            _loadingTreePaths.value = _loadingTreePaths.value - cleanRel
            _expandedRelativePaths.value = _expandedRelativePaths.value - cleanRel
            rebuildTreeNodes()
            return
        }

        _expandedRelativePaths.value = _expandedRelativePaths.value + cleanRel
        if (!treeChildrenCache.containsKey(cleanRel)) {
            _loadingTreePaths.value = _loadingTreePaths.value + cleanRel
        }
        rebuildTreeNodes()

        val gen = browserGeneration
        val showHidden = showHiddenFiles.value
        val targetDirPath = File(workspace.path, cleanRel).absolutePath
        treeLoadJobs.remove(cleanRel)?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val children = workspaceManager.listFiles(
                    folderPath = targetDirPath,
                    showHidden = showHidden,
                    workspacePath = workspace.path
                )
                ensureActive()
                if (gen == browserGeneration &&
                    _browsingWorkspace.value?.path == workspace.path &&
                    cleanRel in _expandedRelativePaths.value
                ) {
                    treeChildrenCache[cleanRel] = children
                    rebuildTreeNodes()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error loading tree directory '$cleanRel': ${e.message}")
            } finally {
                if (treeLoadJobs[cleanRel] === coroutineContext[Job]) {
                    treeLoadJobs.remove(cleanRel)
                    _loadingTreePaths.value = _loadingTreePaths.value - cleanRel
                    if (gen == browserGeneration) {
                        rebuildTreeNodes()
                    }
                }
            }
        }
        treeLoadJobs[cleanRel] = job
        job.start()
    }

    fun collapseAllTreeDirectories() {
        treeLoadJobs.values.forEach { it.cancel() }
        treeLoadJobs.clear()
        _loadingTreePaths.value = emptySet()
        _expandedRelativePaths.value = emptySet()
        rebuildTreeNodes()
    }

    fun updateFileSearchQuery(query: String, searchAll: Boolean) {
        _fileSearchQuery.value = query
        _searchAllWorkspace.value = searchAll
        searchJob?.cancel()
        searchJob = null

        val workspace = _browsingWorkspace.value
        if (!searchAll || query.isBlank() || workspace == null) {
            _searchResults.value = emptyList()
            _isSearching.value = false
            return
        }

        val gen = browserGeneration
        val trimmed = query.trim()
        val showHidden = showHiddenFiles.value
        val newJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            _isSearching.value = true
            try {
                delay(200L)
                ensureActive()
                val results = workspaceManager.searchFilesRecursive(
                    rootPath = workspace.path,
                    workspacePath = workspace.path,
                    query = trimmed,
                    showHidden = showHidden
                )
                ensureActive()
                if (searchJob === coroutineContext[Job] &&
                    gen == browserGeneration &&
                    _browsingWorkspace.value?.path == workspace.path
                ) {
                    _searchResults.value = results
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error searching workspace files: ${e.message}")
                if (searchJob === coroutineContext[Job] && gen == browserGeneration) {
                    _searchResults.value = emptyList()
                }
            } finally {
                if (searchJob === coroutineContext[Job]) {
                    _isSearching.value = false
                }
            }
        }
        searchJob = newJob
        newJob.start()
    }

    fun openFileBrowser(folder: WorkspaceFolder) {
        browserGeneration++
        listingJob?.cancel()
        searchJob?.cancel()
        treeRefreshJob?.cancel()
        treeLoadJobs.values.forEach { it.cancel() }
        treeLoadJobs.clear()
        treeChildrenCache.clear()
        _expandedRelativePaths.value = emptySet()
        _loadingTreePaths.value = emptySet()
        _treeNodes.value = emptyList()
        _fileSearchQuery.value = ""
        _searchAllWorkspace.value = false
        _searchResults.value = emptyList()
        _isSearching.value = false
        _browsingWorkspace.value = folder
        _currentSubpath.value = ""
        closeFilePreview()
        loadDirectoryFiles()
    }

    fun closeFileBrowser() {
        browserGeneration++
        listingJob?.cancel()
        listingJob = null
        searchJob?.cancel()
        searchJob = null
        treeRefreshJob?.cancel()
        treeRefreshJob = null
        treeLoadJobs.values.forEach { it.cancel() }
        treeLoadJobs.clear()
        treeChildrenCache.clear()
        _expandedRelativePaths.value = emptySet()
        _loadingTreePaths.value = emptySet()
        _treeNodes.value = emptyList()
        _fileSearchQuery.value = ""
        _searchAllWorkspace.value = false
        _searchResults.value = emptyList()
        _isSearching.value = false
        _browsingWorkspace.value = null
        _currentSubpath.value = ""
        _workspaceFiles.value = emptyList()
        _isLoadingFiles.value = false
        closeFilePreview()
    }

    fun enterDirectory(name: String) {
        val cleanName = sanitizeSubpath(name)
        if (cleanName.isNullOrEmpty()) return
        val current = _currentSubpath.value
        _currentSubpath.value = if (current.isEmpty()) cleanName else "$current/$cleanName"
        loadDirectoryFiles()
    }

    fun navigateUp(): Boolean {
        val current = _currentSubpath.value
        if (current.isEmpty()) return false
        val parent = if (current.contains("/")) current.substringBeforeLast("/") else ""
        _currentSubpath.value = parent
        loadDirectoryFiles()
        return true
    }

    fun navigateToSubpath(subpath: String) {
        val cleanSubpath = sanitizeSubpath(subpath) ?: return
        _currentSubpath.value = cleanSubpath
        loadDirectoryFiles()
    }

    fun previewFile(fileItem: WorkspaceFileItem, onBinaryFile: (() -> Unit)? = null) {
        if (fileItem.isDirectory) return
        val workspacePath = _browsingWorkspace.value?.path
        val gen = browserGeneration
        previewJob?.cancel()
        val newJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            _isLoadingPreview.value = true
            try {
                if (workspaceManager.isBinaryFile(fileItem.path, workspacePath = workspacePath)) {
                    ensureActive()
                    if (previewJob === coroutineContext[Job] && gen == browserGeneration) {
                        onBinaryFile?.invoke()
                    }
                    return@launch
                }
                val result = workspaceManager.readFileContentStructured(
                    filePath = fileItem.path,
                    workspacePath = workspacePath
                )
                ensureActive()
                if (result.isBinary) {
                    if (previewJob === coroutineContext[Job] && gen == browserGeneration) {
                        onBinaryFile?.invoke()
                    }
                    return@launch
                }
                if (result.error != null) {
                    if (previewJob === coroutineContext[Job] &&
                        gen == browserGeneration &&
                        _browsingWorkspace.value != null
                    ) {
                        _fileSymbols.value = emptyList()
                        _filePreviewResult.value = result
                        _filePreview.value = Pair(fileItem, "Error reading file: ${result.error}")
                    }
                    return@launch
                }
                val symbols = workspaceManager.extractCodeStructure(result.content, fileItem.extension)
                ensureActive()
                if (previewJob === coroutineContext[Job] &&
                    gen == browserGeneration &&
                    _browsingWorkspace.value != null
                ) {
                    _fileSymbols.value = symbols
                    _filePreviewResult.value = result
                    _filePreview.value = Pair(fileItem, result.content)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error previewing file ${fileItem.path}: ${e.message}")
            } finally {
                if (previewJob === coroutineContext[Job]) {
                    _isLoadingPreview.value = false
                }
            }
        }
        previewJob = newJob
        newJob.start()
    }

    fun savePreviewFile(newContent: String, onResult: (Result<Unit>) -> Unit = {}) {
        val workspace = _browsingWorkspace.value
        val currentPreview = _filePreview.value
        if (workspace == null || currentPreview == null) {
            onResult(Result.failure(IllegalStateException("No active file preview")))
            return
        }
        val currentItem = currentPreview.first
        val gen = browserGeneration
        val relPath = resolveRelativePath(workspace, currentItem.path)
        viewModelScope.launch {
            val saveRes = workspaceManager.saveFileContent(
                workspacePath = workspace.path,
                relativePath = relPath,
                content = newContent
            )
            saveRes.fold(
                onSuccess = { updatedItem ->
                    val symbols = workspaceManager.extractCodeStructure(newContent, updatedItem.extension)
                    if (gen == browserGeneration && _browsingWorkspace.value?.path == workspace.path) {
                        _fileSymbols.value = symbols
                        _filePreviewResult.value = FileContentResult(
                            content = newContent,
                            isTruncated = false,
                            totalBytes = updatedItem.sizeBytes,
                            isBinary = false,
                            error = null
                        )
                        _filePreview.value = Pair(updatedItem, newContent)
                        _workspaceFiles.value = _workspaceFiles.value.map {
                            if (it.path == updatedItem.path) updatedItem else it
                        }
                        val parentRel = relPath.substringBeforeLast('/', missingDelimiterValue = "")
                        treeChildrenCache[parentRel]?.let { cached ->
                            treeChildrenCache[parentRel] = cached.map {
                                if (it.path == updatedItem.path) updatedItem else it
                            }
                            rebuildTreeNodes()
                        }
                        loadDirectoryFiles()
                    }
                    onResult(Result.success(Unit))
                },
                onFailure = { err ->
                    onResult(Result.failure(err))
                }
            )
        }
    }

    fun closeFilePreview() {
        previewJob?.cancel()
        previewJob = null
        _isLoadingPreview.value = false
        _filePreview.value = null
        _filePreviewResult.value = null
        _fileSymbols.value = emptyList()
    }

    private fun relativePathFor(workspace: WorkspaceFolder, fileItem: WorkspaceFileItem): String {
        return try {
            val rootPath = File(workspace.path).canonicalFile.toPath()
            val itemPath = File(fileItem.path).canonicalFile.toPath()
            if (itemPath.startsWith(rootPath)) {
                rootPath.relativize(itemPath).toString().replace('\\', '/')
            } else {
                val sub = _currentSubpath.value
                if (sub.isEmpty()) fileItem.name else "$sub/${fileItem.name}"
            }
        } catch (_: Exception) {
            val sub = _currentSubpath.value
            if (sub.isEmpty()) fileItem.name else "$sub/${fileItem.name}"
        }
    }

    private fun prunePathFromTreeAndSubpath(relPath: String) {
        _expandedRelativePaths.value = _expandedRelativePaths.value.filterNot { path ->
            path == relPath || path.startsWith("$relPath/")
        }.toSet()
        _loadingTreePaths.value = _loadingTreePaths.value.filterNot { path ->
            path == relPath || path.startsWith("$relPath/")
        }.toSet()
        val cacheKeys = treeChildrenCache.keys.filter { key ->
            key == relPath || key.startsWith("$relPath/")
        }
        cacheKeys.forEach { treeChildrenCache.remove(it) }
        val jobKeys = treeLoadJobs.keys.filter { key ->
            key == relPath || key.startsWith("$relPath/")
        }
        jobKeys.forEach { key -> treeLoadJobs.remove(key)?.cancel() }

        val currentSub = _currentSubpath.value
        if (currentSub == relPath || currentSub.startsWith("$relPath/")) {
            _currentSubpath.value = if (relPath.contains('/')) {
                relPath.substringBeforeLast('/')
            } else {
                ""
            }
        }
    }

    private fun expandAncestorsForEntryCreation(
        workspace: WorkspaceFolder,
        dirPath: String,
        entryName: String
    ) {
        val baseRel = resolveRelativePath(workspace, dirPath)
        val cleanEntryParent = entryName.trim().trimStart('/').trimEnd('/').substringBeforeLast('/', "")
        val fullRel = when {
            baseRel.isEmpty() -> cleanEntryParent
            cleanEntryParent.isEmpty() -> baseRel
            else -> "$baseRel/$cleanEntryParent"
        }
        if (fullRel.isEmpty()) return
        val segments = fullRel.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        val toExpand = mutableSetOf<String>()
        val sb = StringBuilder()
        for (seg in segments) {
            if (sb.isNotEmpty()) sb.append('/')
            sb.append(seg)
            toExpand.add(sb.toString())
        }
        _expandedRelativePaths.value = _expandedRelativePaths.value + toExpand
    }

    private suspend fun refreshAfterBrowserMutation(workspace: WorkspaceFolder?, gen: Long) {
        if (workspace != null && gen == browserGeneration && _browsingWorkspace.value?.path == workspace.path) {
            loadDirectoryFiles()
            reloadTreeWithExpanded()
            if (_searchAllWorkspace.value && _fileSearchQuery.value.isNotBlank()) {
                updateFileSearchQuery(_fileSearchQuery.value, true)
            }
        }
        _workspaces.value = workspaceManager.listWorkspaces()
    }

    private suspend fun handleEntryRemovedOrRenamed(
        workspace: WorkspaceFolder,
        gen: Long,
        fileItem: WorkspaceFileItem,
        relPath: String
    ) {
        if (gen == browserGeneration && _browsingWorkspace.value?.path == workspace.path) {
            val previewPath = _filePreview.value?.first?.path?.trimEnd('/')
            val itemPath = fileItem.path.trimEnd('/')
            if (previewPath != null && (previewPath == itemPath || previewPath.startsWith("$itemPath/"))) {
                closeFilePreview()
            }
            prunePathFromTreeAndSubpath(relPath)
        }
        refreshAfterBrowserMutation(workspace, gen)
    }

    fun renameEntry(
        fileItem: WorkspaceFileItem,
        newName: String,
        onResult: (Result<Unit>) -> Unit = {}
    ) {
        val workspace = _browsingWorkspace.value
        if (workspace == null) {
            onResult(Result.failure(IllegalStateException("No active workspace")))
            return
        }
        val gen = browserGeneration
        viewModelScope.launch {
            val relPath = withContext(Dispatchers.IO) {
                relativePathFor(workspace, fileItem)
            }
            val res = workspaceManager.renameEntry(workspace, relPath, newName)
            if (res.isSuccess) {
                handleEntryRemovedOrRenamed(workspace, gen, fileItem, relPath)
            }
            onResult(res)
        }
    }

    fun deleteEntry(
        fileItem: WorkspaceFileItem,
        onResult: (Result<Unit>) -> Unit = {}
    ) {
        val workspace = _browsingWorkspace.value
        if (workspace == null) {
            onResult(Result.failure(IllegalStateException("No active workspace")))
            return
        }
        val gen = browserGeneration
        viewModelScope.launch {
            val relPath = withContext(Dispatchers.IO) {
                relativePathFor(workspace, fileItem)
            }
            val res = workspaceManager.deleteEntry(workspace, relPath)
            if (res.isSuccess) {
                handleEntryRemovedOrRenamed(workspace, gen, fileItem, relPath)
            }
            onResult(res)
        }
    }

    fun createFile(
        fileName: String,
        content: String = "",
        targetDirPath: String? = null,
        onResult: (Result<File>) -> Unit = {}
    ) {
        val workspace = _browsingWorkspace.value
        val dirPath = targetDirPath?.takeIf { it.isNotBlank() } ?: getCurrentBrowsingPath()
        if (dirPath.isEmpty()) {
            onResult(Result.failure(IllegalStateException("No active workspace directory")))
            return
        }
        val gen = browserGeneration
        viewModelScope.launch {
            val res = workspaceManager.createFile(dirPath, fileName, content, workspacePath = workspace?.path)
            if (res.isSuccess) {
                if (workspace != null && gen == browserGeneration && _browsingWorkspace.value?.path == workspace.path) {
                    expandAncestorsForEntryCreation(workspace, dirPath, fileName)
                }
                refreshAfterBrowserMutation(workspace, gen)
            }
            onResult(res)
        }
    }

    fun createDirectory(
        dirName: String,
        targetDirPath: String? = null,
        onResult: (Result<File>) -> Unit = {}
    ) {
        val workspace = _browsingWorkspace.value
        val dirPath = targetDirPath?.takeIf { it.isNotBlank() } ?: getCurrentBrowsingPath()
        if (dirPath.isEmpty()) {
            onResult(Result.failure(IllegalStateException("No active workspace directory")))
            return
        }
        val gen = browserGeneration
        viewModelScope.launch {
            val res = workspaceManager.createDirectory(dirPath, dirName, workspacePath = workspace?.path)
            if (res.isSuccess) {
                if (workspace != null && gen == browserGeneration && _browsingWorkspace.value?.path == workspace.path) {
                    expandAncestorsForEntryCreation(workspace, dirPath, dirName)
                }
                refreshAfterBrowserMutation(workspace, gen)
            }
            onResult(res)
        }
    }

    fun exportWorkspace(folder: WorkspaceFolder, onReady: (File) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            _isExporting.value = true
            try {
                val exportsDir = withContext(Dispatchers.IO) {
                    File(getApplication<Application>().cacheDir, "exports").apply {
                        mkdirs()
                        val cutoff = System.currentTimeMillis() - 3_600_000L
                        listFiles()?.forEach { file ->
                            if (file.lastModified() < cutoff) {
                                file.delete()
                            }
                        }
                    }
                }
                val zipFile = workspaceManager.exportWorkspaceToZip(folder, exportsDir)
                onReady(zipFile)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to export workspace: ${e.message}", e)
                onError(e.message ?: "Failed to export workspace")
            } finally {
                _isExporting.value = false
            }
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            val streamManager = StreamJsonManager.getInstance(getApplication())
            val isActive = streamManager.conversationId.value == id ||
                appSettings.targetConversationId.value == id
            val deleted = conversationManager.deleteConversation(id)
            if (deleted && isActive) {
                streamManager.resetConversationSession()
            }
            refresh()
        }
    }

    fun exportConversation(id: String, onExportReady: (markdown: String) -> Unit) {
        viewModelScope.launch {
            val md = conversationManager.exportTranscriptMarkdown(id)
            onExportReady(md)
        }
    }
}
