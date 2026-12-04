package com.androidworkspace.ui.workspaces

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WrapText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.androidworkspace.model.FileContentResult
import com.androidworkspace.model.WorkspaceFileItem
import com.androidworkspace.model.WorkspaceFolder
import com.androidworkspace.model.WorkspaceSearchResult
import com.androidworkspace.model.WorkspaceTreeNode
import com.androidworkspace.service.CodeSymbol
import com.androidworkspace.service.FileOpener
import com.androidworkspace.service.SafUriUtils
import com.androidworkspace.ui.chat.MarkdownContent
import com.androidworkspace.ui.components.highlightCodeLine
import com.androidworkspace.ui.components.rememberCodeHighlightColors
import com.androidworkspace.ui.theme.LocalReducedMotion
import com.androidworkspace.ui.theme.MonospaceFontFamily
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspacesScreen(
    workspacesViewModel: WorkspacesViewModel,
    onResumeConversation: (conversationId: String) -> Unit,
    onStartNewChat: () -> Unit,
    modifier: Modifier = Modifier,
    isDrawerOpen: Boolean = false,
    onOpenDrawer: (() -> Unit)? = null,
    onMentionInChat: (String) -> Unit = {},
    onOpenInTerminal: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val conversations by workspacesViewModel.conversations.collectAsState()
    val workspaces by workspacesViewModel.workspaces.collectAsState()
    val activeWorkspacePath by workspacesViewModel.activeWorkspacePath.collectAsState()
    val isLoading by workspacesViewModel.isLoading.collectAsState()
    val isExporting by workspacesViewModel.isExporting.collectAsState()
    val isStoragePermissionGranted by workspacesViewModel.isStoragePermissionGranted.collectAsState()
    val browsingWorkspace by workspacesViewModel.browsingWorkspace.collectAsState()
    val currentSubpath by workspacesViewModel.currentSubpath.collectAsState()
    val workspaceFiles by workspacesViewModel.workspaceFiles.collectAsState()
    val isLoadingFiles by workspacesViewModel.isLoadingFiles.collectAsState()
    val showHiddenFiles by workspacesViewModel.showHiddenFiles.collectAsState()
    val treeViewEnabled by workspacesViewModel.treeViewEnabled.collectAsState()
    val treeNodes by workspacesViewModel.treeNodes.collectAsState()
    val fileSearchQuery by workspacesViewModel.fileSearchQuery.collectAsState()
    val searchAllWorkspace by workspacesViewModel.searchAllWorkspace.collectAsState()
    val searchResults by workspacesViewModel.searchResults.collectAsState()
    val isSearching by workspacesViewModel.isSearching.collectAsState()
    val codePreviewWordWrap by workspacesViewModel.codePreviewWordWrap.collectAsState()
    val filePreview by workspacesViewModel.filePreview.collectAsState()
    val filePreviewResult by workspacesViewModel.filePreviewResult.collectAsState()
    val isLoadingPreview by workspacesViewModel.isLoadingPreview.collectAsState()
    val fileSymbols by workspacesViewModel.fileSymbols.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val sheetSnackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var showNewFolderDialog by rememberSaveable { mutableStateOf(false) }
    var newFolderName by rememberSaveable { mutableStateOf("") }
    var newFolderError by remember { mutableStateOf<String?>(null) }
    var isCreatingFolder by remember { mutableStateOf(false) }
    var entryToRenamePath by rememberSaveable { mutableStateOf<String?>(null) }
    var renameInput by rememberSaveable { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    var isRenamingEntry by remember { mutableStateOf(false) }
    var entryToDeletePath by rememberSaveable { mutableStateOf<String?>(null) }
    var showNewFileDialog by rememberSaveable { mutableStateOf(false) }
    var newFileName by rememberSaveable { mutableStateOf("") }
    var newFileError by remember { mutableStateOf<String?>(null) }
    var isCreatingFile by remember { mutableStateOf(false) }
    var showCreateDirDialog by rememberSaveable { mutableStateOf(false) }
    var newDirName by rememberSaveable { mutableStateOf("") }
    var newDirError by remember { mutableStateOf<String?>(null) }
    var isCreatingDir by remember { mutableStateOf(false) }
    var targetCreateDirPath by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedEntryPath by rememberSaveable { mutableStateOf<String?>(null) }
    var workspaceToDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var conversationToDeleteId by rememberSaveable { mutableStateOf<String?>(null) }

    val entryToRename = findEntryByPath(
        path = entryToRenamePath,
        workspaceFiles = workspaceFiles,
        treeNodes = treeNodes,
        searchResults = searchResults,
        previewItem = filePreview?.first
    )
    val entryToDelete = findEntryByPath(
        path = entryToDeletePath,
        workspaceFiles = workspaceFiles,
        treeNodes = treeNodes,
        searchResults = searchResults,
        previewItem = filePreview?.first
    )
    val workspaceToDelete = workspaces.firstOrNull { it.id == workspaceToDeleteId }
    val conversationToDelete = conversations.firstOrNull { it.id == conversationToDeleteId }

    // SAF Directory Picker contract
    val safFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, takeFlags)
            } catch (e: Exception) {
                Log.w("WorkspacesScreen", "Failed to take persistable URI permission: ${e.message}")
            }
            workspacesViewModel.addExternalWorkspace(uri) { result ->
                scope.launch {
                    when (result) {
                        is ExternalWorkspaceResult.Success -> {
                            snackbarHostState.showSnackbar("Workspace '${result.folder.name}' added & activated!")
                        }
                        is ExternalWorkspaceResult.PermissionRequired -> {
                            val res = snackbarHostState.showSnackbar(
                                message = "All Files Access is required to open external storage folders.",
                                actionLabel = "Grant",
                                duration = SnackbarDuration.Long
                            )
                            if (res == SnackbarResult.ActionPerformed) {
                                SafUriUtils.openAllFilesAccessSettings(context)
                            }
                        }
                        is ExternalWorkspaceResult.InvalidPath -> {
                            snackbarHostState.showSnackbar("Could not resolve storage folder path.")
                        }
                        is ExternalWorkspaceResult.UnsupportedProvider -> {
                            snackbarHostState.showSnackbar(
                                message = result.message,
                                duration = SnackbarDuration.Long
                            )
                        }
                    }
                }
            }
        }
    }

    // Refresh permissions and workspace existence on resume
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                workspacesViewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(WindowInsets.displayCutout),
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.union(
                    WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
                ),
                navigationIcon = {
                    if (onOpenDrawer != null) {
                        IconButton(onClick = onOpenDrawer) {
                            Icon(
                                imageVector = Icons.Default.Menu,
                                contentDescription = "Open navigation menu"
                            )
                        }
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "Workspaces & History",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${workspaces.size} workspaces • ${conversations.size} saved sessions",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { safFolderPicker.launch(null) }) {
                        Icon(
                            imageVector = Icons.Default.FolderShared,
                            contentDescription = "Add Device Folder"
                        )
                    }
                    IconButton(onClick = {
                        newFolderError = null
                        showNewFolderDialog = true
                    }) {
                        Icon(
                            imageVector = Icons.Default.CreateNewFolder,
                            contentDescription = "New Internal Workspace"
                        )
                    }
                    IconButton(onClick = { workspacesViewModel.refresh() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onStartNewChat,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("New Chat") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (isExporting) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Storage Permission Warning Banner
                if (!isStoragePermissionGranted) {
                    item {
                        StoragePermissionBanner(
                            onGrantClick = { SafUriUtils.openAllFilesAccessSettings(context) }
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }

                // Active Workspace Card
                item {
                    val activeFolder = workspaces.firstOrNull { it.path == activeWorkspacePath }
                    val isDefaultHome = activeWorkspacePath == java.io.File(context.filesDir, "home").absolutePath
                    val fallbackFolder = WorkspaceFolder(
                        id = "active",
                        name = if (isDefaultHome) {
                            "Default Home"
                        } else {
                            java.io.File(activeWorkspacePath).name.ifBlank { "Current Workspace" }
                        },
                        path = activeWorkspacePath,
                        isDefault = isDefaultHome
                    )
                    ActiveWorkspaceCard(
                        activeFolder = activeFolder,
                        activePath = activeWorkspacePath,
                        onBrowseFiles = {
                            val folder = activeFolder ?: fallbackFolder
                            workspacesViewModel.openFileBrowser(folder)
                        },
                        onExport = {
                            val folder = activeFolder ?: fallbackFolder
                            workspacesViewModel.exportWorkspace(
                                folder = folder,
                                onReady = { zipFile ->
                                    FileOpener.shareFile(context, zipFile, mimeTypeOverride = "application/zip")
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Exported ${zipFile.name}")
                                    }
                                },
                                onError = { err ->
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Export failed: $err")
                                    }
                                }
                            )
                        },
                        onOpenInTerminal = {
                            val targetPath = activeFolder?.path ?: activeWorkspacePath
                            if (targetPath.isNotBlank()) {
                                onOpenInTerminal(targetPath)
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }

            // Workspaces Management Section
            item {
                Text(
                    text = "Project Workspaces",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .semantics { heading() }
                )
            }

            // Workspace Folders List
            items(workspaces, key = { it.id }) { ws ->
                WorkspaceItemCard(
                    workspace = ws,
                    isActive = ws.path == activeWorkspacePath,
                    onSelect = {
                        if (ws.path != activeWorkspacePath) {
                            workspacesViewModel.switchWorkspace(ws)
                            scope.launch {
                                snackbarHostState.showSnackbar("Switched active workspace to: ${ws.name}")
                            }
                        }
                    },
                    onBrowse = { workspacesViewModel.openFileBrowser(ws) },
                    onExport = {
                        workspacesViewModel.exportWorkspace(
                            folder = ws,
                            onReady = { zipFile ->
                                FileOpener.shareFile(context, zipFile, mimeTypeOverride = "application/zip")
                                scope.launch {
                                    snackbarHostState.showSnackbar("Exported ${zipFile.name}")
                                }
                            },
                            onError = { err ->
                                scope.launch {
                                    snackbarHostState.showSnackbar("Export failed: $err")
                                }
                            }
                        )
                    },
                    onOpenInTerminal = { onOpenInTerminal(ws.path) },
                    onDelete = { workspaceToDeleteId = ws.id }
                )
            }

            // Divider before recent conversations
            item {
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Recent Sessions Header
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent Sessions",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            }

            if (conversations.isEmpty() && !isLoading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Default.Forum,
                                contentDescription = "No conversations",
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "No recent sessions",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Start chatting to build your workspace history.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(conversations, key = { it.id }) { conv ->
                    ConversationCard(
                        conversation = conv,
                        onResume = { onResumeConversation(conv.id) },
                        onShare = {
                            workspacesViewModel.exportConversation(conv.id) { markdown ->
                                val sendIntent = Intent().apply {
                                    action = Intent.ACTION_SEND
                                    putExtra(Intent.EXTRA_TEXT, markdown)
                                    putExtra(Intent.EXTRA_TITLE, conv.title)
                                    type = "text/plain"
                                }
                                val shareIntent = Intent.createChooser(sendIntent, "Export Conversation")
                                try {
                                    context.startActivity(shareIntent)
                                } catch (e: Exception) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Unable to share: ${e.message}")
                                    }
                                }
                            }
                        },
                        onDelete = {
                            conversationToDeleteId = conv.id
                        }
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(84.dp)) // Clearance for Extended FAB
            }
        }
    }
}

    // Modal BottomSheet for Workspace File Browser
    val activeBrowsing = browsingWorkspace
    if (activeBrowsing != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val currentBrowsingPath = remember(activeBrowsing.path, currentSubpath, treeViewEnabled) {
            if (treeViewEnabled) activeBrowsing.path else workspacesViewModel.getCurrentBrowsingPath()
        }
        val openFileOrPreview: (WorkspaceFileItem) -> Unit = { fileItem ->
            selectedEntryPath = fileItem.path
            val f = java.io.File(fileItem.path)
            val ext = f.extension.lowercase()
            if (ext in BINARY_PREVIEW_EXTENSIONS) {
                FileOpener.openFile(context, f, workspacePath = activeBrowsing.path)
            } else {
                workspacesViewModel.previewFile(fileItem) {
                    FileOpener.openFile(context, f, workspacePath = activeBrowsing.path)
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = { workspacesViewModel.closeFileBrowser() },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            BackHandler(enabled = !isDrawerOpen && !treeViewEnabled && currentSubpath.isNotEmpty()) {
                workspacesViewModel.navigateUp()
            }
            Box(modifier = Modifier.fillMaxWidth()) {
                WorkspaceFileBrowserSheet(
                    workspace = activeBrowsing,
                    currentSubpath = currentSubpath,
                    files = workspaceFiles,
                    treeNodes = treeNodes,
                    treeViewEnabled = treeViewEnabled,
                    isLoading = isLoadingFiles || isLoadingPreview,
                    showHiddenFiles = showHiddenFiles,
                    isStoragePermissionGranted = isStoragePermissionGranted,
                    fileSearchQuery = fileSearchQuery,
                    searchAllWorkspace = searchAllWorkspace,
                    searchResults = searchResults,
                    isSearching = isSearching,
                    selectedEntryPath = selectedEntryPath,
                    onToggleTreeView = { workspacesViewModel.setTreeViewEnabled(!treeViewEnabled) },
                    onToggleTreeDirectory = { rel -> workspacesViewModel.toggleTreeDirectory(rel) },
                    onCollapseAllTree = { workspacesViewModel.collapseAllTreeDirectories() },
                    onToggleHiddenFiles = { workspacesViewModel.toggleShowHiddenFiles() },
                    onSearchQueryChange = { query, searchAll ->
                        workspacesViewModel.updateFileSearchQuery(query, searchAll)
                    },
                    onFileClick = { fileItem ->
                        selectedEntryPath = fileItem.path
                        if (fileItem.isDirectory) {
                            workspacesViewModel.enterDirectory(fileItem.name)
                        } else {
                            openFileOrPreview(fileItem)
                        }
                    },
                    onSearchResultClick = { result ->
                        selectedEntryPath = result.item.path
                        if (result.item.isDirectory) {
                            if (treeViewEnabled) {
                                workspacesViewModel.setTreeViewEnabled(false)
                            }
                            workspacesViewModel.navigateToSubpath(result.relativePath)
                            workspacesViewModel.updateFileSearchQuery("", false)
                        } else {
                            openFileOrPreview(result.item)
                        }
                    },
                    onPreviewFile = { item ->
                        if (!item.isDirectory) {
                            openFileOrPreview(item)
                        }
                    },
                    onOpenFolder = { relPath ->
                        if (treeViewEnabled) {
                            workspacesViewModel.setTreeViewEnabled(false)
                        }
                        workspacesViewModel.navigateToSubpath(relPath)
                    },
                    onOpenExternally = { item ->
                        if (!item.isDirectory) {
                            FileOpener.openFile(
                                context,
                                java.io.File(item.path),
                                workspacePath = activeBrowsing.path
                            )
                        }
                    },
                    onShareFile = { item ->
                        if (!item.isDirectory) {
                            FileOpener.shareFile(
                                context,
                                java.io.File(item.path),
                                workspacePath = activeBrowsing.path
                            )
                        }
                    },
                    onNavigateUp = { workspacesViewModel.navigateUp() },
                    onNavigateToSubpath = { sub -> workspacesViewModel.navigateToSubpath(sub) },
                    onNewFileClick = { targetDirPath ->
                        targetCreateDirPath = targetDirPath ?: if (treeViewEnabled) activeBrowsing.path else null
                        newFileError = null
                        showNewFileDialog = true
                    },
                    onCreateDirClick = { targetDirPath ->
                        targetCreateDirPath = targetDirPath ?: if (treeViewEnabled) activeBrowsing.path else null
                        newDirError = null
                        showCreateDirDialog = true
                    },
                    onRenameEntry = { item ->
                        selectedEntryPath = item.path
                        entryToRenamePath = item.path
                        renameInput = item.name
                        renameError = null
                    },
                    onDeleteEntry = { item ->
                        selectedEntryPath = item.path
                        entryToDeletePath = item.path
                    },
                    onCopyPath = { item ->
                        selectedEntryPath = item.path
                        try {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("path", item.path))
                            scope.launch { sheetSnackbarHostState.showSnackbar("Path copied") }
                        } catch (e: Exception) {
                            scope.launch { sheetSnackbarHostState.showSnackbar("Failed to copy path") }
                        }
                    },
                    onMentionInChat = { item ->
                        val mentionToken = buildMentionToken(
                            workspace = activeBrowsing,
                            item = item,
                            activeWorkspacePath = activeWorkspacePath,
                            resolveRelativePath = workspacesViewModel::resolveRelativePath
                        )
                        workspacesViewModel.closeFileBrowser()
                        onMentionInChat(mentionToken)
                    },
                    onOpenInTerminal = { targetDirPath ->
                        val resolvedDir = targetDirPath?.takeIf { it.isNotBlank() } ?: currentBrowsingPath
                        workspacesViewModel.closeFileBrowser()
                        onOpenInTerminal(resolvedDir)
                    },
                    onGrantStoragePermission = { SafUriUtils.openAllFilesAccessSettings(context) },
                    onClose = { workspacesViewModel.closeFileBrowser() }
                )
                SnackbarHost(
                    hostState = sheetSnackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .imePadding()
                )
            }
        }
    }

    // File Content Syntax Preview & Edit Modal
    filePreview?.let { (fileItem, content) ->
        FilePreviewDialog(
            fileItem = fileItem,
            content = content,
            fileContentResult = filePreviewResult,
            isLoading = isLoadingPreview,
            symbols = fileSymbols,
            workspacePath = browsingWorkspace?.path,
            wordWrap = codePreviewWordWrap,
            onToggleWordWrap = { enabled -> workspacesViewModel.setCodePreviewWordWrap(enabled) },
            onSaveContent = { newContent, onResult ->
                workspacesViewModel.savePreviewFile(newContent, onResult)
            },
            onCodeCopied = {
                Toast.makeText(context, "Code copied to clipboard!", Toast.LENGTH_SHORT).show()
            },
            onMentionInChat = {
                val activeWs = browsingWorkspace
                val mentionToken = if (activeWs != null) {
                    buildMentionToken(
                        workspace = activeWs,
                        item = fileItem,
                        activeWorkspacePath = activeWorkspacePath,
                        resolveRelativePath = workspacesViewModel::resolveRelativePath
                    )
                } else {
                    "@${fileItem.path}"
                }
                workspacesViewModel.closeFilePreview()
                workspacesViewModel.closeFileBrowser()
                onMentionInChat(mentionToken)
            },
            onDismiss = { workspacesViewModel.closeFilePreview() }
        )
    }

    // Dialog: Rename Workspace Entry
    entryToRename?.let { targetItem ->
        AlertDialog(
            onDismissRequest = {
                if (!isRenamingEntry) {
                    entryToRenamePath = null
                    renameInput = ""
                    renameError = null
                }
            },
            modifier = Modifier.imePadding(),
            title = { Text("Rename ${if (targetItem.isDirectory) "Folder" else "File"}") },
            text = {
                Column {
                    Text(
                        text = "Enter a new name for '${targetItem.name}':",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = {
                            renameInput = it
                            renameError = null
                        },
                        label = { Text("New Name") },
                        isError = renameError != null,
                        singleLine = true,
                        enabled = !isRenamingEntry,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (renameError != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = renameError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val nameToSave = renameInput.trim()
                        isRenamingEntry = true
                        renameError = null
                        workspacesViewModel.renameEntry(targetItem, nameToSave) { result ->
                            isRenamingEntry = false
                            result.onSuccess {
                                entryToRenamePath = null
                                renameInput = ""
                                renameError = null
                            }.onFailure { err ->
                                val msg = err.message ?: "Failed to rename"
                                renameError = msg
                                scope.launch {
                                    sheetSnackbarHostState.showSnackbar(msg)
                                }
                            }
                        }
                    },
                    enabled = !isRenamingEntry && renameInput.isNotBlank() && renameInput.trim() != targetItem.name
                ) {
                    Text("Rename")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isRenamingEntry,
                    onClick = {
                        entryToRenamePath = null
                        renameInput = ""
                        renameError = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Delete Workspace Entry
    entryToDelete?.let { targetItem ->
        AlertDialog(
            onDismissRequest = { entryToDeletePath = null },
            title = { Text("Delete ${if (targetItem.isDirectory) "Folder" else "File"}?") },
            text = {
                Text(
                    text = if (targetItem.isDirectory) {
                        "Are you sure you want to permanently delete '${targetItem.name}' and all its contents?"
                    } else {
                        "Are you sure you want to permanently delete '${targetItem.name}'?"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        workspacesViewModel.deleteEntry(targetItem) { result ->
                            result.onFailure { err ->
                                scope.launch {
                                    sheetSnackbarHostState.showSnackbar(err.message ?: "Failed to delete")
                                }
                            }
                        }
                        entryToDeletePath = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { entryToDeletePath = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Create Internal Workspace
    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isCreatingFolder) {
                    newFolderName = ""
                    newFolderError = null
                    showNewFolderDialog = false
                }
            },
            modifier = Modifier.imePadding(),
            title = { Text("Create Sandbox Workspace") },
            text = {
                Column {
                    Text(
                        text = "Enter a name for the new sandboxed project workspace:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = {
                            newFolderName = it
                            newFolderError = null
                        },
                        label = { Text("Workspace Name") },
                        placeholder = { Text("my_project") },
                        isError = newFolderError != null,
                        singleLine = true,
                        enabled = !isCreatingFolder,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (newFolderError != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = newFolderError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val requestedName = newFolderName.trim()
                        isCreatingFolder = true
                        newFolderError = null
                        workspacesViewModel.createInternalWorkspace(requestedName) { result ->
                            isCreatingFolder = false
                            scope.launch {
                                result.onSuccess { ws ->
                                    newFolderName = ""
                                    newFolderError = null
                                    showNewFolderDialog = false
                                    val msg = if (ws.name != requestedName) {
                                        "Workspace '${ws.name}' created & activated!"
                                    } else {
                                        "Workspace created & activated!"
                                    }
                                    snackbarHostState.showSnackbar(msg)
                                }.onFailure { err ->
                                    val msg = err.message ?: "Failed to create workspace"
                                    newFolderError = msg
                                    snackbarHostState.showSnackbar("Failed to create workspace: $msg")
                                }
                            }
                        }
                    },
                    enabled = !isCreatingFolder && newFolderName.isNotBlank()
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isCreatingFolder,
                    onClick = {
                        newFolderName = ""
                        newFolderError = null
                        showNewFolderDialog = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Create File in Workspace
    if (showNewFileDialog && browsingWorkspace != null) {
        AlertDialog(
            onDismissRequest = {
                if (!isCreatingFile) {
                    newFileName = ""
                    newFileError = null
                    targetCreateDirPath = null
                    showNewFileDialog = false
                }
            },
            modifier = Modifier.imePadding(),
            title = { Text("Create New File") },
            text = {
                Column {
                    Text(
                        text = "Enter file name (e.g. main.py, script.sh, index.html):",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newFileName,
                        onValueChange = {
                            newFileName = it
                            newFileError = null
                        },
                        label = { Text("File Name") },
                        isError = newFileError != null,
                        singleLine = true,
                        enabled = !isCreatingFile,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (newFileError != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = newFileError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        isCreatingFile = true
                        newFileError = null
                        workspacesViewModel.createFile(
                            fileName = newFileName,
                            targetDirPath = targetCreateDirPath
                        ) { result ->
                            isCreatingFile = false
                            result.onSuccess {
                                newFileName = ""
                                newFileError = null
                                targetCreateDirPath = null
                                showNewFileDialog = false
                            }.onFailure { err ->
                                val msg = err.message ?: "Failed to create file"
                                newFileError = msg
                                scope.launch {
                                    sheetSnackbarHostState.showSnackbar(msg)
                                }
                            }
                        }
                    },
                    enabled = !isCreatingFile && newFileName.isNotBlank()
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isCreatingFile,
                    onClick = {
                        newFileName = ""
                        newFileError = null
                        targetCreateDirPath = null
                        showNewFileDialog = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Create Directory in Workspace
    if (showCreateDirDialog && browsingWorkspace != null) {
        AlertDialog(
            onDismissRequest = {
                if (!isCreatingDir) {
                    newDirName = ""
                    newDirError = null
                    targetCreateDirPath = null
                    showCreateDirDialog = false
                }
            },
            modifier = Modifier.imePadding(),
            title = { Text("Create New Directory") },
            text = {
                Column {
                    Text(
                        text = "Enter directory name:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newDirName,
                        onValueChange = {
                            newDirName = it
                            newDirError = null
                        },
                        label = { Text("Directory Name") },
                        placeholder = { Text("subfolder") },
                        isError = newDirError != null,
                        singleLine = true,
                        enabled = !isCreatingDir,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (newDirError != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = newDirError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        isCreatingDir = true
                        newDirError = null
                        workspacesViewModel.createDirectory(
                            dirName = newDirName,
                            targetDirPath = targetCreateDirPath
                        ) { result ->
                            isCreatingDir = false
                            result.onSuccess {
                                newDirName = ""
                                newDirError = null
                                targetCreateDirPath = null
                                showCreateDirDialog = false
                            }.onFailure { err ->
                                val msg = err.message ?: "Failed to create directory"
                                newDirError = msg
                                scope.launch {
                                    sheetSnackbarHostState.showSnackbar(msg)
                                }
                            }
                        }
                    },
                    enabled = !isCreatingDir && newDirName.isNotBlank()
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isCreatingDir,
                    onClick = {
                        newDirName = ""
                        newDirError = null
                        targetCreateDirPath = null
                        showCreateDirDialog = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Confirm Delete/Unlink Workspace
    workspaceToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { workspaceToDeleteId = null },
            title = { Text(if (target.isExternal) "Remove Workspace?" else "Delete Sandbox Workspace?") },
            text = {
                Text(
                    text = if (target.isExternal) {
                        "This will remove '${target.name}' from your saved workspaces in Agya. Your actual files on device storage will NOT be deleted."
                    } else {
                        "Are you sure you want to delete '${target.name}' and all its files? This action cannot be undone."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        workspacesViewModel.deleteWorkspace(target) { deleted ->
                            scope.launch {
                                if (deleted) {
                                    snackbarHostState.showSnackbar("Workspace removed")
                                } else {
                                    snackbarHostState.showSnackbar("Could not remove workspace '${target.name}'")
                                }
                            }
                        }
                        workspaceToDeleteId = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(if (target.isExternal) "Remove" else "Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { workspaceToDeleteId = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    val convTarget = conversationToDelete
    if (convTarget != null) {
        AlertDialog(
            onDismissRequest = { conversationToDeleteId = null },
            title = { Text("Delete Session?") },
            text = {
                Text(
                    text = "Are you sure you want to delete '${convTarget.title}'? This action cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        workspacesViewModel.deleteConversation(convTarget.id)
                        conversationToDeleteId = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { conversationToDeleteId = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

private fun findEntryByPath(
    path: String?,
    workspaceFiles: List<WorkspaceFileItem>,
    treeNodes: List<WorkspaceTreeNode>,
    searchResults: List<WorkspaceSearchResult>,
    previewItem: WorkspaceFileItem?
): WorkspaceFileItem? {
    if (path == null) return null
    return workspaceFiles.firstOrNull { it.path == path }
        ?: treeNodes.firstOrNull { it.item.path == path }?.item
        ?: searchResults.firstOrNull { it.item.path == path }?.item
        ?: previewItem?.takeIf { it.path == path }
}

private fun buildMentionToken(
    workspace: WorkspaceFolder,
    item: WorkspaceFileItem,
    activeWorkspacePath: String,
    resolveRelativePath: (WorkspaceFolder, String) -> String
): String {
    if (workspace.path == activeWorkspacePath) {
        val rel = resolveRelativePath(workspace, item.path).trimStart('/')
        return when {
            rel.isEmpty() -> "@${workspace.name}/"
            item.isDirectory && !rel.endsWith("/") -> "@$rel/"
            else -> "@$rel"
        }
    }
    return "@${item.path}"
}

@Composable
fun StoragePermissionBanner(onGrantClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = "Permission Alert",
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Storage Access Required",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    text = "Grant All Files Access so AGY can edit and create files in external device folders.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = onGrantClick,
                modifier = Modifier.minimumInteractiveComponentSize(),
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            ) {
                Text(
                    text = "Grant",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveWorkspaceCard(
    activeFolder: WorkspaceFolder?,
    activePath: String,
    onBrowseFiles: () -> Unit,
    onExport: () -> Unit = {},
    onOpenInTerminal: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "ACTIVE WORKSPACE",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (activeFolder?.isExternal == true) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    ) {
                        Text(
                            text = if (activeFolder?.isExternal == true) "Device Storage" else "Sandbox",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (activeFolder?.isExternal == true) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Active workspace actions"
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Browse files") },
                                leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onBrowseFiles()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Open in Terminal") },
                                leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                                enabled = activePath.isNotBlank(),
                                onClick = {
                                    menuExpanded = false
                                    onOpenInTerminal()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Export ZIP") },
                                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onExport()
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            val fallbackName = remember(activePath) {
                val trimmed = activePath.trimEnd('/', '\\')
                when {
                    trimmed.isBlank() -> "Current Workspace"
                    trimmed.endsWith("/files/home") || trimmed.endsWith("\\files\\home") -> "Default Home"
                    else -> java.io.File(trimmed).name.ifBlank { "Current Workspace" }
                }
            }
            Text(
                text = activeFolder?.name ?: fallbackName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = activePath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = MonospaceFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "${activeFolder?.fileCount ?: 0} files in root",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onExport,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Export ZIP",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    FilledTonalButton(
                        onClick = onBrowseFiles,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Browse Files",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun WorkspaceItemCard(
    workspace: WorkspaceFolder,
    isActive: Boolean,
    onSelect: () -> Unit,
    onBrowse: () -> Unit,
    onExport: () -> Unit = {},
    onOpenInTerminal: () -> Unit = {},
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val icon = when {
        workspace.isDefault -> Icons.Default.Home
        workspace.isExternal -> Icons.Default.SdCard
        else -> Icons.Default.Folder
    }

    Column(modifier = modifier.fillMaxWidth()) {
        ListItem(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = workspace.exists) { onSelect() },
            colors = ListItemDefaults.colors(
                containerColor = if (isActive) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                } else {
                    Color.Transparent
                }
            ),
            leadingContent = {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(
                            if (isActive) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isActive) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            },
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = workspace.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (workspace.exists) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Active",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            },
            supportingContent = {
                Column {
                    Text(
                        text = workspace.path,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonospaceFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (workspace.exists) {
                            "${if (workspace.isExternal) "Device" else "Sandbox"} • ${workspace.fileCount} files"
                        } else {
                            "${if (workspace.isExternal) "Device" else "Sandbox"} • Folder missing"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (workspace.exists) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            },
            trailingContent = {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Workspace actions"
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Browse files") },
                            leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                            enabled = workspace.exists,
                            onClick = {
                                menuExpanded = false
                                onBrowse()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open in Terminal") },
                            leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                            enabled = workspace.exists,
                            onClick = {
                                menuExpanded = false
                                onOpenInTerminal()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Export ZIP") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            enabled = workspace.exists,
                            onClick = {
                                menuExpanded = false
                                onExport()
                            }
                        )
                        if (!workspace.isDefault) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (workspace.isExternal) "Remove" else "Delete",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }
            }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun WorkspaceFileBrowserSheet(
    workspace: WorkspaceFolder,
    currentSubpath: String = "",
    files: List<WorkspaceFileItem>,
    treeNodes: List<WorkspaceTreeNode> = emptyList(),
    treeViewEnabled: Boolean = false,
    isLoading: Boolean = false,
    showHiddenFiles: Boolean = false,
    isStoragePermissionGranted: Boolean = true,
    fileSearchQuery: String = "",
    searchAllWorkspace: Boolean = false,
    searchResults: List<WorkspaceSearchResult> = emptyList(),
    isSearching: Boolean = false,
    selectedEntryPath: String? = null,
    onToggleTreeView: () -> Unit = {},
    onToggleTreeDirectory: (String) -> Unit = {},
    onCollapseAllTree: () -> Unit = {},
    onToggleHiddenFiles: () -> Unit = {},
    onSearchQueryChange: (String, Boolean) -> Unit = { _, _ -> },
    onFileClick: (WorkspaceFileItem) -> Unit,
    onSearchResultClick: (WorkspaceSearchResult) -> Unit = {},
    onPreviewFile: (WorkspaceFileItem) -> Unit = onFileClick,
    onNavigateUp: () -> Unit = {},
    onNavigateToSubpath: (String) -> Unit = {},
    onOpenFolder: (String) -> Unit = onNavigateToSubpath,
    onOpenExternally: (WorkspaceFileItem) -> Unit = {},
    onShareFile: (WorkspaceFileItem) -> Unit = {},
    onNewFileClick: (targetDirPath: String?) -> Unit,
    onCreateDirClick: (targetDirPath: String?) -> Unit = {},
    onRenameEntry: (WorkspaceFileItem) -> Unit = {},
    onDeleteEntry: (WorkspaceFileItem) -> Unit = {},
    onCopyPath: (WorkspaceFileItem) -> Unit = {},
    onMentionInChat: (WorkspaceFileItem) -> Unit = {},
    onOpenInTerminal: (targetDirPath: String?) -> Unit = {},
    onGrantStoragePermission: () -> Unit = {},
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isSearchOpen by rememberSaveable(workspace.id) { mutableStateOf(false) }
    var headerMenuExpanded by remember { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val breadcrumbScrollState = rememberScrollState()

    val trimmedQuery = fileSearchQuery.trim()
    val isAllFilesSearch = isSearchOpen && searchAllWorkspace && trimmedQuery.isNotEmpty()
    val filteredTreeNodes = remember(treeNodes, trimmedQuery, isSearchOpen, isAllFilesSearch) {
        if (!isSearchOpen || isAllFilesSearch || trimmedQuery.isEmpty()) {
            treeNodes
        } else {
            treeNodes.filter { it.item.name.contains(trimmedQuery, ignoreCase = true) }
        }
    }
    val filteredFiles = remember(files, trimmedQuery, isSearchOpen, isAllFilesSearch) {
        if (!isSearchOpen || isAllFilesSearch || trimmedQuery.isEmpty()) {
            files
        } else {
            files.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
        }
    }

    LaunchedEffect(currentSubpath, treeViewEnabled, breadcrumbScrollState.maxValue) {
        val target = breadcrumbScrollState.maxValue
        if (reducedMotion) {
            breadcrumbScrollState.scrollTo(target)
        } else {
            breadcrumbScrollState.animateScrollTo(target)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(0.85f)
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        // Compact header with >=48dp interactive targets
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!treeViewEnabled && currentSubpath.isNotEmpty()) {
                    IconButton(
                        onClick = onNavigateUp,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Navigate Up",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Default.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (!treeViewEnabled && currentSubpath.isNotEmpty()) {
                            currentSubpath.substringAfterLast('/')
                        } else {
                            workspace.name
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val fullDisplayPath = if (treeViewEnabled || currentSubpath.isEmpty()) {
                        workspace.path
                    } else {
                        "${workspace.path}/$currentSubpath"
                    }
                    Text(
                        text = fullDisplayPath,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonospaceFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleTreeView,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (treeViewEnabled) Icons.Default.AccountTree else Icons.Default.FolderOpen,
                        contentDescription = if (treeViewEnabled) "Switch to folder view" else "Switch to tree view",
                        tint = if (treeViewEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = {
                        val next = !isSearchOpen
                        isSearchOpen = next
                        if (!next) {
                            onSearchQueryChange("", false)
                        }
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = if (isSearchOpen) "Close search" else "Search files",
                        tint = if (isSearchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box {
                    IconButton(
                        onClick = { headerMenuExpanded = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Browser options"
                        )
                    }
                    DropdownMenu(
                        expanded = headerMenuExpanded,
                        onDismissRequest = { headerMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Show Hidden") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (showHiddenFiles) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = null
                                )
                            },
                            trailingIcon = if (showHiddenFiles) {
                                { Icon(Icons.Default.Check, contentDescription = null) }
                            } else null,
                            onClick = {
                                headerMenuExpanded = false
                                onToggleHiddenFiles()
                            }
                        )
                        if (treeViewEnabled) {
                            DropdownMenuItem(
                                text = { Text("Collapse All") },
                                leadingIcon = { Icon(Icons.Default.UnfoldLess, contentDescription = null) },
                                onClick = {
                                    headerMenuExpanded = false
                                    onCollapseAllTree()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("New File") },
                            leadingIcon = { Icon(Icons.Default.NoteAdd, contentDescription = null) },
                            onClick = {
                                headerMenuExpanded = false
                                onNewFileClick(null)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("New Folder") },
                            leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                headerMenuExpanded = false
                                onCreateDirClick(null)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open in Terminal") },
                            leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                            onClick = {
                                headerMenuExpanded = false
                                onOpenInTerminal(null)
                            }
                        )
                    }
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Close")
                }
            }
        }

        // Always-visible auto-scrolling Breadcrumb bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(breadcrumbScrollState),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val isAtRoot = treeViewEnabled || currentSubpath.isEmpty()
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable { onNavigateToSubpath("") }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = workspace.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isAtRoot) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    fontWeight = if (isAtRoot) FontWeight.Bold else FontWeight.SemiBold
                )
            }
            if (!treeViewEnabled && currentSubpath.isNotEmpty()) {
                val parts = currentSubpath.split("/")
                var accum = ""
                for (part in parts) {
                    accum = if (accum.isEmpty()) part else "$accum/$part"
                    val thisAccum = accum
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .clickable { onNavigateToSubpath(thisAccum) }
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = part,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (thisAccum == currentSubpath) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                            fontWeight = if (thisAccum == currentSubpath) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        // External storage permission action card inside browser sheet
        if (workspace.isExternal && !isStoragePermissionGranted) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "All Files Access is needed to browse external storage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onGrantStoragePermission,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    ) {
                        Text(
                            text = "Grant All Files Access",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Collapsible search bar + scope FilterChips
        if (isSearchOpen) {
            OutlinedTextField(
                value = fileSearchQuery,
                onValueChange = { onSearchQueryChange(it, searchAllWorkspace) },
                placeholder = {
                    Text(if (searchAllWorkspace) "Search all workspace files..." else "Filter this folder...")
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    if (fileSearchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { onSearchQueryChange("", searchAllWorkspace) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear search",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !searchAllWorkspace,
                    onClick = { onSearchQueryChange(fileSearchQuery, false) },
                    label = { Text("This folder") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
                FilterChip(
                    selected = searchAllWorkspace,
                    onClick = { onSearchQueryChange(fileSearchQuery, true) },
                    label = { Text("All files") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (isLoading || isSearching) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(modifier = Modifier.height(4.dp))

        val isEmptyState = when {
            isAllFilesSearch -> !isSearching && searchResults.isEmpty()
            treeViewEnabled -> !isLoading && filteredTreeNodes.isEmpty()
            else -> !isLoading && filteredFiles.isEmpty()
        }

        if (isEmptyState) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (trimmedQuery.isNotEmpty()) {
                            "No files matching '$trimmedQuery'."
                        } else {
                            "No files in this workspace folder."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (trimmedQuery.isEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { onNewFileClick(null) }) {
                                Icon(
                                    imageVector = Icons.Default.NoteAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("New File")
                            }
                            OutlinedButton(onClick = { onCreateDirClick(null) }) {
                                Icon(
                                    imageVector = Icons.Default.CreateNewFolder,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("New Folder")
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                if (isAllFilesSearch) {
                    items(searchResults, key = { "search:${it.item.path}" }) { result ->
                        val item = result.item
                        WorkspaceBrowserEntryRow(
                            item = item,
                            subtitle = result.parentRelativePath.ifEmpty { "/" },
                            depth = 0,
                            isTreeNode = false,
                            isExpanded = false,
                            isTreeLoading = false,
                            isSelected = selectedEntryPath == item.path,
                            onClick = {
                                if (item.isDirectory) {
                                    isSearchOpen = false
                                }
                                onSearchResultClick(result)
                            },
                            onPreview = { onPreviewFile(item) },
                            onOpenFolder = {
                                isSearchOpen = false
                                onSearchQueryChange("", false)
                                onOpenFolder(result.relativePath)
                            },
                            onNewFileHere = { onNewFileClick(item.path) },
                            onNewFolderHere = { onCreateDirClick(item.path) },
                            onOpenInTerminal = { onOpenInTerminal(item.path) },
                            onOpenExternally = { onOpenExternally(item) },
                            onShare = { onShareFile(item) },
                            onRename = { onRenameEntry(item) },
                            onDelete = { onDeleteEntry(item) },
                            onCopyPath = { onCopyPath(item) },
                            onMentionInChat = { onMentionInChat(item) }
                        )
                    }
                } else if (treeViewEnabled) {
                    items(filteredTreeNodes, key = { "tree:${it.relativePath}" }) { node ->
                        val item = node.item
                        WorkspaceBrowserEntryRow(
                            item = item,
                            subtitle = null,
                            depth = node.depth,
                            isTreeNode = true,
                            isExpanded = node.isExpanded,
                            isTreeLoading = node.isLoading,
                            isSelected = selectedEntryPath == item.path,
                            onClick = {
                                if (item.isDirectory) {
                                    onToggleTreeDirectory(node.relativePath)
                                } else {
                                    onFileClick(item)
                                }
                            },
                            onPreview = { onPreviewFile(item) },
                            onOpenFolder = { onOpenFolder(node.relativePath) },
                            onNewFileHere = { onNewFileClick(item.path) },
                            onNewFolderHere = { onCreateDirClick(item.path) },
                            onOpenInTerminal = { onOpenInTerminal(item.path) },
                            onOpenExternally = { onOpenExternally(item) },
                            onShare = { onShareFile(item) },
                            onRename = { onRenameEntry(item) },
                            onDelete = { onDeleteEntry(item) },
                            onCopyPath = { onCopyPath(item) },
                            onMentionInChat = { onMentionInChat(item) }
                        )
                    }
                } else {
                    items(filteredFiles, key = { "file:${it.path}" }) { item ->
                        val folderRel = if (currentSubpath.isEmpty()) item.name else "$currentSubpath/${item.name}"
                        WorkspaceBrowserEntryRow(
                            item = item,
                            subtitle = null,
                            depth = 0,
                            isTreeNode = false,
                            isExpanded = false,
                            isTreeLoading = false,
                            isSelected = selectedEntryPath == item.path,
                            onClick = { onFileClick(item) },
                            onPreview = { onPreviewFile(item) },
                            onOpenFolder = { onOpenFolder(folderRel) },
                            onNewFileHere = { onNewFileClick(item.path) },
                            onNewFolderHere = { onCreateDirClick(item.path) },
                            onOpenInTerminal = { onOpenInTerminal(item.path) },
                            onOpenExternally = { onOpenExternally(item) },
                            onShare = { onShareFile(item) },
                            onRename = { onRenameEntry(item) },
                            onDelete = { onDeleteEntry(item) },
                            onCopyPath = { onCopyPath(item) },
                            onMentionInChat = { onMentionInChat(item) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun semanticFileIconAndTint(extension: String): Pair<ImageVector, Color> {
    return when (extension.lowercase()) {
        "kt", "kts", "java", "py", "c", "cpp", "cc", "cxx", "h", "hpp",
        "cs", "rs", "go", "swift", "dart", "rb", "php", "scala", "lua",
        "r", "sql", "gradle", "groovy", "proto" ->
            Icons.Default.Code to MaterialTheme.colorScheme.primary
        "js", "jsx", "ts", "tsx", "html", "htm", "css", "scss", "sass", "less" ->
            Icons.Default.Code to MaterialTheme.colorScheme.tertiary
        "json", "json5", "xml", "yaml", "yml", "toml", "ini", "conf", "cfg", "properties" ->
            Icons.Default.DataObject to MaterialTheme.colorScheme.secondary
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "svg" ->
            Icons.Default.Image to MaterialTheme.colorScheme.tertiary
        "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd" ->
            Icons.Default.Terminal to MaterialTheme.colorScheme.secondary
        else ->
            Icons.Default.Description to MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceBrowserEntryRow(
    item: WorkspaceFileItem,
    subtitle: String?,
    depth: Int,
    isTreeNode: Boolean,
    isExpanded: Boolean,
    isTreeLoading: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onPreview: () -> Unit,
    onOpenFolder: () -> Unit,
    onNewFileHere: () -> Unit,
    onNewFolderHere: () -> Unit,
    onOpenInTerminal: () -> Unit,
    onOpenExternally: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onCopyPath: () -> Unit,
    onMentionInChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val clampedDepth = if (isTreeNode) minOf(depth, 6) else 0
    val guideColor = MaterialTheme.colorScheme.outlineVariant

    val clickLabel = when {
        item.isDirectory && isTreeNode && isExpanded -> "Collapse folder ${item.name}"
        item.isDirectory && isTreeNode -> "Expand folder ${item.name}"
        item.isDirectory -> "Open folder ${item.name}"
        else -> "Preview ${item.name}"
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .combinedClickable(
                onClick = onClick,
                onClickLabel = clickLabel,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuExpanded = true
                },
                onLongClickLabel = "Open actions for ${item.name}"
            ),
        color = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        } else {
            Color.Transparent
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (clampedDepth > 0) {
                        Modifier.drawBehind {
                            val strokePx = 1.dp.toPx()
                            val baseOffsetPx = 12.dp.toPx()
                            val stepPx = 16.dp.toPx()
                            val chevronHalfPx = 9.dp.toPx()
                            for (level in 0 until clampedDepth) {
                                val x = baseOffsetPx + level * stepPx + chevronHalfPx
                                drawLine(
                                    color = guideColor,
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    strokeWidth = strokePx
                                )
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .padding(
                    start = 12.dp + (clampedDepth * 16).dp,
                    end = 4.dp,
                    top = 4.dp,
                    bottom = 4.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isTreeNode) {
                if (item.isDirectory) {
                    Box(
                        modifier = Modifier.size(18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isTreeLoading) {
                            if (reducedMotion) {
                                CircularProgressIndicator(
                                    progress = { 0.75f },
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        } else {
                            Icon(
                                imageVector = if (isExpanded) {
                                    Icons.Default.KeyboardArrowDown
                                } else {
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.width(18.dp))
                }
                Spacer(modifier = Modifier.width(4.dp))
            }

            val (entryIcon, entryTint) = if (item.isDirectory) {
                (if (isExpanded) Icons.Default.FolderOpen else Icons.Default.Folder) to MaterialTheme.colorScheme.primary
            } else {
                semanticFileIconAndTint(item.extension)
            }

            Icon(
                imageVector = entryIcon,
                contentDescription = null,
                tint = entryTint,
                modifier = Modifier.size(20.dp)
            )

            Spacer(modifier = Modifier.width(10.dp))

            val isDotfile = !item.isDirectory && item.name.startsWith(".")
            if (subtitle != null) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (item.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isDotfile) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonospaceFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (item.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isDotfile) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            if (item.isDirectory) {
                if (item.childCount != null) {
                    Text(
                        text = "${item.childCount}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonospaceFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                }
                if (!isTreeNode) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else {
                val extLabel = item.extension.ifBlank { "file" }.lowercase()
                Text(
                    text = "${formatBytes(item.sizeBytes)} · $extLabel",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonospaceFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Entry actions"
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    if (item.isDirectory) {
                        DropdownMenuItem(
                            text = { Text("New File Here") },
                            leadingIcon = { Icon(Icons.Default.NoteAdd, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onNewFileHere()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("New Folder Here") },
                            leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onNewFolderHere()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open Folder") },
                            leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onOpenFolder()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open in Terminal") },
                            leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onOpenInTerminal()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("@Mention in Chat") },
                            leadingIcon = { Icon(Icons.Default.AlternateEmail, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onMentionInChat()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text("Preview") },
                            leadingIcon = { Icon(Icons.Default.Visibility, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onPreview()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("@Mention in Chat") },
                            leadingIcon = { Icon(Icons.Default.AlternateEmail, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onMentionInChat()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Copy Path") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onCopyPath()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open Externally") },
                            leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onOpenExternally()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Share") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onShare()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Delete",
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

private const val MAX_CLIPBOARD_CHARS = 100_000

private val BINARY_PREVIEW_EXTENSIONS = setOf(
    "pdf", "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico",
    "mp4", "mkv", "avi", "mov", "mp3", "wav", "ogg", "flac",
    "zip", "apk", "tar", "gz", "7z", "rar", "jar", "so", "dex", "bin", "exe"
)

private enum class PreviewDiscardTarget {
    DISMISS,
    EXIT_EDIT,
    SWITCH_TO_RENDERED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilePreviewDialog(
    fileItem: WorkspaceFileItem,
    content: String,
    fileContentResult: FileContentResult? = null,
    isLoading: Boolean = false,
    symbols: List<CodeSymbol> = emptyList(),
    workspacePath: String? = null,
    wordWrap: Boolean = true,
    onToggleWordWrap: (Boolean) -> Unit = {},
    onSaveContent: (String, (Result<Unit>) -> Unit) -> Unit = { _, onRes ->
        onRes(Result.failure(UnsupportedOperationException("Saving is unavailable")))
    },
    onCodeCopied: () -> Unit = {},
    onMentionInChat: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val horizontalScrollState = rememberScrollState()
    val reducedMotion = LocalReducedMotion.current
    val highlightColors = rememberCodeHighlightColors()

    var isEditing by rememberSaveable(fileItem.path) { mutableStateOf(false) }
    var isRenderedMarkdown by rememberSaveable(fileItem.path) { mutableStateOf(false) }
    var isFindOpen by rememberSaveable(fileItem.path) { mutableStateOf(false) }
    var findQuery by rememberSaveable(fileItem.path) { mutableStateOf("") }
    var currentMatchOrdinal by rememberSaveable(fileItem.path) { mutableIntStateOf(0) }
    var showOutlineSheet by rememberSaveable(fileItem.path) { mutableStateOf(false) }
    var overflowExpanded by remember { mutableStateOf(false) }
    var editedContent by remember(fileItem.path, content) { mutableStateOf(content) }
    var isSaving by remember { mutableStateOf(false) }
    var pendingDiscardTarget by rememberSaveable(fileItem.path) { mutableStateOf<PreviewDiscardTarget?>(null) }

    val ext = fileItem.extension.lowercase()
    val isMarkdownFile = ext == "md" || ext == "markdown"
    val previewError = fileContentResult?.error
    val isTruncated = fileContentResult?.isTruncated == true
    val isBinary = remember(fileItem.extension, content, fileContentResult) {
        fileContentResult?.isBinary == true ||
            ext in BINARY_PREVIEW_EXTENSIONS ||
            content.contains('\u0000') ||
            content.startsWith("[Binary file")
    }
    val canEdit = !isBinary && !isTruncated && previewError == null
    val hasUnsavedChanges = isEditing && editedContent != content

    val lines = remember(content, isBinary, previewError) {
        if (isBinary || previewError != null) emptyList() else content.lines()
    }
    val gutterDigits = remember(lines.size) {
        lines.size.coerceAtLeast(1).toString().length.coerceAtLeast(2)
    }

    val matchingLineIndices = remember(lines, findQuery, isFindOpen, isEditing, isRenderedMarkdown) {
        val q = findQuery.trim()
        if (!isFindOpen || isEditing || isRenderedMarkdown || q.isEmpty()) {
            emptyList()
        } else {
            lines.mapIndexedNotNull { idx, line ->
                if (line.contains(q, ignoreCase = true)) idx else null
            }
        }
    }
    val activeMatchOrdinal = if (matchingLineIndices.isEmpty()) {
        0
    } else {
        currentMatchOrdinal.coerceIn(0, matchingLineIndices.lastIndex)
    }
    val activeMatchLineIndex = matchingLineIndices.getOrNull(activeMatchOrdinal)

    LaunchedEffect(findQuery, matchingLineIndices) {
        currentMatchOrdinal = 0
        val firstIdx = matchingLineIndices.firstOrNull()
        if (firstIdx != null) {
            if (reducedMotion) {
                listState.scrollToItem(firstIdx)
            } else {
                listState.animateScrollToItem(firstIdx)
            }
        }
    }

    fun jumpToMatch(targetOrdinal: Int) {
        if (matchingLineIndices.isEmpty()) return
        val wrapped = ((targetOrdinal % matchingLineIndices.size) + matchingLineIndices.size) % matchingLineIndices.size
        currentMatchOrdinal = wrapped
        val targetLine = matchingLineIndices[wrapped]
        scope.launch {
            if (reducedMotion) {
                listState.scrollToItem(targetLine)
            } else {
                listState.animateScrollToItem(targetLine)
            }
        }
    }

    fun performDiscardTarget(target: PreviewDiscardTarget) {
        when (target) {
            PreviewDiscardTarget.DISMISS -> onDismiss()
            PreviewDiscardTarget.EXIT_EDIT -> {
                editedContent = content
                isEditing = false
            }
            PreviewDiscardTarget.SWITCH_TO_RENDERED -> {
                editedContent = content
                isEditing = false
                isRenderedMarkdown = true
            }
        }
    }

    fun requestLeaveOrRun(target: PreviewDiscardTarget) {
        if (hasUnsavedChanges) {
            pendingDiscardTarget = target
        } else {
            performDiscardTarget(target)
        }
    }

    fun saveEdits() {
        if (isSaving || !hasUnsavedChanges) return
        isSaving = true
        onSaveContent(editedContent) { result ->
            isSaving = false
            result.onSuccess {
                isEditing = false
                Toast.makeText(context, "Saved ${fileItem.name}", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    err.message ?: "Failed to save ${fileItem.name}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    Dialog(
        onDismissRequest = { requestLeaveOrRun(PreviewDiscardTarget.DISMISS) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler(enabled = isEditing) {
            if (hasUnsavedChanges) {
                pendingDiscardTarget = PreviewDiscardTarget.DISMISS
            } else {
                isEditing = false
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(WindowInsets.displayCutout),
                topBar = {
                    TopAppBar(
                        windowInsets = TopAppBarDefaults.windowInsets.union(
                            WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
                        ),
                        navigationIcon = {
                            IconButton(onClick = { requestLeaveOrRun(PreviewDiscardTarget.DISMISS) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Close Code Viewer"
                                )
                            }
                        },
                        title = {
                            Column {
                                Text(
                                    text = if (hasUnsavedChanges) "${fileItem.name} •" else fileItem.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        isLoading -> "Loading…"
                                        isSaving -> "Saving…"
                                        isEditing -> if (hasUnsavedChanges) "Editing • Unsaved changes" else "Editing"
                                        isBinary -> "Binary • ${formatBytes(fileItem.sizeBytes)}"
                                        previewError != null -> "Error loading file"
                                        isMarkdownFile && isRenderedMarkdown -> "Markdown • Rendered"
                                        else -> "${formatBytes(fileItem.sizeBytes)} • ${lines.size} lines"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        actions = {
                            // Action 1: Save (when editing), Rendered/Raw toggle (Markdown), or Edit
                            if (isEditing) {
                                IconButton(
                                    onClick = { saveEdits() },
                                    enabled = !isSaving && hasUnsavedChanges
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Save,
                                        contentDescription = "Save file",
                                        tint = if (hasUnsavedChanges) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            } else if (isMarkdownFile && !isBinary && previewError == null) {
                                IconButton(
                                    onClick = {
                                        val nextRendered = !isRenderedMarkdown
                                        if (nextRendered) {
                                            isFindOpen = false
                                            findQuery = ""
                                        }
                                        isRenderedMarkdown = nextRendered
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (isRenderedMarkdown) Icons.Default.Code else Icons.Default.Article,
                                        contentDescription = if (isRenderedMarkdown) "Show raw markdown" else "Show rendered markdown",
                                        tint = if (isRenderedMarkdown) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            } else {
                                IconButton(
                                    onClick = {
                                        isFindOpen = false
                                        findQuery = ""
                                        isRenderedMarkdown = false
                                        editedContent = content
                                        isEditing = true
                                    },
                                    enabled = canEdit
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Edit file",
                                        tint = if (canEdit) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        }
                                    )
                                }
                            }

                            // Action 2: Find-in-file toggle
                            IconButton(
                                onClick = {
                                    val next = !isFindOpen
                                    isFindOpen = next
                                    if (!next) {
                                        findQuery = ""
                                    }
                                },
                                enabled = !isBinary && !isEditing && !isRenderedMarkdown && previewError == null
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = if (isFindOpen) "Close find" else "Find in file",
                                    tint = if (isFindOpen && !isEditing && !isRenderedMarkdown) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }

                            // Action 3: Overflow MoreVert menu
                            Box {
                                IconButton(onClick = { overflowExpanded = true }) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "More options"
                                    )
                                }
                                DropdownMenu(
                                    expanded = overflowExpanded,
                                    onDismissRequest = { overflowExpanded = false }
                                ) {
                                    if (isEditing) {
                                        DropdownMenuItem(
                                            text = { Text("Exit Edit Mode") },
                                            leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                                            onClick = {
                                                overflowExpanded = false
                                                requestLeaveOrRun(PreviewDiscardTarget.EXIT_EDIT)
                                            }
                                        )
                                    } else {
                                        DropdownMenuItem(
                                            text = { Text("Edit File") },
                                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                            enabled = canEdit,
                                            onClick = {
                                                overflowExpanded = false
                                                isFindOpen = false
                                                findQuery = ""
                                                isRenderedMarkdown = false
                                                editedContent = content
                                                isEditing = true
                                            }
                                        )
                                    }
                                    if (isMarkdownFile && !isBinary && previewError == null) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(if (isRenderedMarkdown) "Raw Markdown" else "Rendered Markdown")
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = if (isRenderedMarkdown) Icons.Default.Code else Icons.Default.Article,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                overflowExpanded = false
                                                if (isEditing) {
                                                    requestLeaveOrRun(PreviewDiscardTarget.SWITCH_TO_RENDERED)
                                                } else {
                                                    val nextRendered = !isRenderedMarkdown
                                                    if (nextRendered) {
                                                        isFindOpen = false
                                                        findQuery = ""
                                                    }
                                                    isRenderedMarkdown = nextRendered
                                                }
                                            }
                                        )
                                    }
                                    if (!isBinary && !isEditing && !isRenderedMarkdown && previewError == null) {
                                        DropdownMenuItem(
                                            text = { Text("Code Structure (${symbols.size})") },
                                            leadingIcon = { Icon(Icons.Default.AccountTree, contentDescription = null) },
                                            onClick = {
                                                overflowExpanded = false
                                                showOutlineSheet = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Word Wrap") },
                                            leadingIcon = { Icon(Icons.Default.WrapText, contentDescription = null) },
                                            trailingIcon = if (wordWrap) {
                                                { Icon(Icons.Default.Check, contentDescription = null) }
                                            } else null,
                                            onClick = {
                                                overflowExpanded = false
                                                onToggleWordWrap(!wordWrap)
                                            }
                                        )
                                    }
                                    if (!isBinary && previewError == null) {
                                        DropdownMenuItem(
                                            text = { Text("Copy Code") },
                                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                            onClick = {
                                                overflowExpanded = false
                                                val sourceText = if (isEditing) editedContent else content
                                                try {
                                                    val textToCopy = if (sourceText.length > MAX_CLIPBOARD_CHARS) {
                                                        sourceText.substring(0, MAX_CLIPBOARD_CHARS)
                                                    } else {
                                                        sourceText
                                                    }
                                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    clipboard.setPrimaryClip(ClipData.newPlainText("code", textToCopy))
                                                    if (sourceText.length > MAX_CLIPBOARD_CHARS) {
                                                        Toast.makeText(
                                                            context,
                                                            "Copied first $MAX_CLIPBOARD_CHARS characters",
                                                            Toast.LENGTH_SHORT
                                                        ).show()
                                                    } else {
                                                        onCodeCopied()
                                                    }
                                                } catch (e: Exception) {
                                                    Toast.makeText(
                                                        context,
                                                        "Failed to copy: ${e.message ?: "Clipboard error"}",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Share File") },
                                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            FileOpener.shareFile(
                                                context,
                                                java.io.File(fileItem.path),
                                                workspacePath = workspacePath
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Open Externally") },
                                        leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            FileOpener.openFile(
                                                context,
                                                java.io.File(fileItem.path),
                                                workspacePath = workspacePath
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("@Mention in Chat") },
                                        leadingIcon = { Icon(Icons.Default.AlternateEmail, contentDescription = null) },
                                        onClick = {
                                            overflowExpanded = false
                                            onMentionInChat()
                                        }
                                    )
                                }
                            }
                        }
                    )
                }
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (isLoading || isSaving) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (isTruncated && previewError == null && !isBinary) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "Preview truncated (${formatBytes(fileContentResult?.totalBytes ?: fileItem.sizeBytes)} total) — editing disabled.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }

                    when {
                        isLoading && content.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    if (reducedMotion) {
                                        CircularProgressIndicator(
                                            progress = { 0.75f },
                                            modifier = Modifier.size(32.dp)
                                        )
                                    } else {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(32.dp)
                                        )
                                    }
                                    Text(
                                        text = "Loading ${fileItem.name}…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        previewError != null -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    Column(
                                        modifier = Modifier.padding(20.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Unable to Preview File",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Text(
                                            text = previewError,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }
                        }

                        isBinary -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Description,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(40.dp)
                                        )
                                        Text(
                                            text = "Binary File Preview Unavailable",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${fileItem.name} (${formatBytes(fileItem.sizeBytes)}) cannot be displayed as plain text.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Button(onClick = {
                                                FileOpener.openFile(
                                                    context,
                                                    java.io.File(fileItem.path),
                                                    workspacePath = workspacePath
                                                )
                                            }) {
                                                Text("Open Externally")
                                            }
                                            OutlinedButton(onClick = {
                                                FileOpener.shareFile(
                                                    context,
                                                    java.io.File(fileItem.path),
                                                    workspacePath = workspacePath
                                                )
                                            }) {
                                                Text("Share")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        isEditing -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .imePadding()
                                    .padding(16.dp)
                            ) {
                                OutlinedTextField(
                                    value = editedContent,
                                    onValueChange = { editedContent = it },
                                    enabled = !isSaving,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = MonospaceFontFamily,
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        isMarkdownFile && isRenderedMarkdown -> {
                            MarkdownContent(
                                content = content,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp)
                            )
                        }

                        content.isBlank() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = "(Empty file)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (canEdit) {
                                        FilledTonalButton(
                                            onClick = {
                                                editedContent = content
                                                isEditing = true
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Edit File")
                                        }
                                    }
                                }
                            }
                        }

                        else -> {
                            // Compact Find-in-file bar (hidden in Edit or Rendered Markdown mode)
                            if (isFindOpen) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    tonalElevation = 1.dp
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = findQuery,
                                            onValueChange = { findQuery = it },
                                            placeholder = { Text("Find in file") },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (findQuery.isNotBlank()) {
                                            Text(
                                                text = if (matchingLineIndices.isEmpty()) {
                                                    "0/0"
                                                } else {
                                                    "${activeMatchOrdinal + 1}/${matchingLineIndices.size}"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = MonospaceFontFamily,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 4.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { jumpToMatch(activeMatchOrdinal - 1) },
                                            enabled = matchingLineIndices.isNotEmpty(),
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.KeyboardArrowUp,
                                                contentDescription = "Previous match"
                                            )
                                        }
                                        IconButton(
                                            onClick = { jumpToMatch(activeMatchOrdinal + 1) },
                                            enabled = matchingLineIndices.isNotEmpty(),
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.KeyboardArrowDown,
                                                contentDescription = "Next match"
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                isFindOpen = false
                                                findQuery = ""
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Close find"
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }

                            val codeModifier = if (wordWrap) {
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            } else {
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                    .horizontalScroll(horizontalScrollState)
                            }

                            SelectionContainer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                            ) {
                                LazyColumn(
                                    state = listState,
                                    modifier = codeModifier,
                                    contentPadding = PaddingValues(vertical = 8.dp)
                                ) {
                                    itemsIndexed(lines) { index, line ->
                                        val highlighted = remember(line, ext, highlightColors) {
                                            highlightCodeLine(
                                                line = line,
                                                language = ext,
                                                colors = highlightColors
                                            )
                                        }
                                        val isActiveMatch = index == activeMatchLineIndex
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(
                                                    if (isActiveMatch) {
                                                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                                                    } else {
                                                        Color.Transparent
                                                    }
                                                )
                                                .padding(horizontal = 10.dp, vertical = 1.dp),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            DisableSelection {
                                                Text(
                                                    text = (index + 1).toString().padStart(gutterDigits, ' '),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = MonospaceFontFamily,
                                                    color = highlightColors.lineNumber,
                                                    modifier = Modifier.padding(end = 12.dp)
                                                )
                                            }
                                            Text(
                                                text = highlighted,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = MonospaceFontFamily,
                                                softWrap = wordWrap
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showOutlineSheet) {
                ModalBottomSheet(
                    onDismissRequest = { showOutlineSheet = false },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "Code Structure (${symbols.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        if (symbols.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No structural symbols found for .${fileItem.extension.ifBlank { "txt" }}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 380.dp),
                                contentPadding = PaddingValues(vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(symbols) { sym ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable {
                                                showOutlineSheet = false
                                                val targetIdx = (sym.line - 1).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
                                                scope.launch {
                                                    if (reducedMotion) {
                                                        listState.scrollToItem(targetIdx)
                                                    } else {
                                                        listState.animateScrollToItem(targetIdx)
                                                    }
                                                }
                                            },
                                        shape = MaterialTheme.shapes.small,
                                        color = MaterialTheme.colorScheme.surfaceContainer
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(
                                                    start = (12 + sym.depth * 14).dp,
                                                    end = 12.dp,
                                                    top = 10.dp,
                                                    bottom = 10.dp
                                                ),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                shape = MaterialTheme.shapes.extraSmall,
                                                color = MaterialTheme.colorScheme.primaryContainer
                                            ) {
                                                Text(
                                                    text = sym.kind,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = MonospaceFontFamily,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = sym.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "L${sym.line}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = MonospaceFontFamily,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            pendingDiscardTarget?.let { target ->
                AlertDialog(
                    onDismissRequest = { pendingDiscardTarget = null },
                    title = { Text("Discard unsaved changes?") },
                    text = {
                        Text(
                            text = "You have unsaved edits in '${fileItem.name}'. Discard your changes?",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                pendingDiscardTarget = null
                                performDiscardTarget(target)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            )
                        ) {
                            Text("Discard")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingDiscardTarget = null }) {
                            Text("Keep Editing")
                        }
                    }
                )
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, 3)
    return String.format(Locale.US, "%.1f %s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
}

private fun formatDate(timestamp: Long): String {
    if (timestamp <= 0) return ""
    val sdf = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
    return sdf.format(Date(timestamp))
}

@Composable
fun ConversationCard(
    conversation: com.androidworkspace.model.ConversationItem,
    onResume: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        ListItem(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onResume() },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            supportingContent = {
                Column {
                    Text(
                        text = "${conversation.turnCount} turns • ID: ${conversation.id.take(8)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonospaceFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (conversation.relativeTime.isNotBlank()) {
                        Text(
                            text = conversation.relativeTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            trailingContent = {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Session actions"
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Resume chat") },
                            leadingIcon = { Icon(Icons.Default.Chat, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onResume()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Export Markdown") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onShare()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Delete",
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
