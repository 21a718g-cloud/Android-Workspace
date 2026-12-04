package com.androidworkspace.ui.chat

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.androidworkspace.model.ToolCall
import com.androidworkspace.runtime.AlpineManager
import com.androidworkspace.runtime.ProotRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

enum class DiffLineType {
    CONTEXT,
    ADDED,
    REMOVED,
    HUNK_HEADER,
    META
}

data class DiffLineItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val type: DiffLineType,
    val oldLineNumber: Int? = null,
    val newLineNumber: Int? = null
)

data class DiffFileItem(
    val filePath: String,
    val statusLabel: String,
    val lines: List<DiffLineItem>
)

data class DiffReviewComment(
    val id: String = UUID.randomUUID().toString(),
    val filePath: String,
    val lineLabel: String,
    val snippet: String,
    val comment: String
)

private enum class DiffViewerTab(val title: String) {
    UNCOMMITTED("Uncommitted"),
    AGENT_EDITS("Agent Edits")
}

private data class SelectedDiffTarget(
    val filePath: String,
    val lineLabel: String,
    val snippet: String
)

/**
 * Loads uncommitted git status & diff for [workspacePath] via Alpine PRoot `git`.
 * Never uses `sh -c` or `AgyProcessManager`.
 */
suspend fun loadWorkspaceGitDiff(
    context: Context,
    workspacePath: String,
    isGenerating: Boolean
): Result<List<DiffFileItem>> = withContext(Dispatchers.IO) {
    if (workspacePath.isBlank()) {
        return@withContext Result.failure(IllegalArgumentException("No active workspace selected."))
    }

    val workspaceDir = runCatching { File(workspacePath).canonicalFile }.getOrNull()
        ?: return@withContext Result.failure(IllegalArgumentException("Invalid workspace path."))

    if (!workspaceDir.exists() || !workspaceDir.isDirectory) {
        return@withContext Result.failure(IllegalArgumentException("Workspace directory does not exist."))
    }

    val alpineManager = AlpineManager.getInstance(context)
    if (!alpineManager.isInstalled() || !alpineManager.isGitInstalled()) {
        return@withContext Result.failure(
            IllegalStateException("Git diff is unavailable because Alpine Linux or git is not installed.")
        )
    }

    val guestWorkspace = "/mnt/git_review_ws"
    val extraBinds = listOf("${workspaceDir.absolutePath}:$guestWorkspace")

    val statusResult = ProotRunner.execute(
        context = context,
        alpineDir = alpineManager.alpineDir,
        command = listOf(
            "/usr/bin/git",
            "-C", guestWorkspace,
            "-c", "safe.directory=*",
            "status", "--porcelain"
        ),
        workingDir = guestWorkspace,
        extraBinds = extraBinds
    )

    if (statusResult.exitCode != 0) {
        val stderrLower = statusResult.stderr.lowercase(Locale.US)
        val message = when {
            stderrLower.contains("not a git repository") ->
                "This workspace is not a Git repository."
            statusResult.stderr.isNotBlank() ->
                statusResult.stderr.trim()
            else ->
                "Unable to read git status (exit code ${statusResult.exitCode})."
        }
        return@withContext Result.failure(IllegalStateException(message))
    }

    val statusLines = statusResult.stdout
        .lineSequence()
        .filter { it.isNotBlank() }
        .toList()

    if (statusLines.isEmpty()) {
        return@withContext Result.success(emptyList())
    }

    var diffResult = ProotRunner.execute(
        context = context,
        alpineDir = alpineManager.alpineDir,
        command = listOf(
            "/usr/bin/git",
            "-C", guestWorkspace,
            "-c", "safe.directory=*",
            "diff", "HEAD"
        ),
        workingDir = guestWorkspace,
        extraBinds = extraBinds
    )

    // Fallback when repository has no HEAD commit yet: combine staged (--cached) and unstaged diffs
    val combinedDiffStdout = if (diffResult.exitCode != 0) {
        val cachedDiffResult = ProotRunner.execute(
            context = context,
            alpineDir = alpineManager.alpineDir,
            command = listOf(
                "/usr/bin/git",
                "-C", guestWorkspace,
                "-c", "safe.directory=*",
                "diff", "--cached"
            ),
            workingDir = guestWorkspace,
            extraBinds = extraBinds
        )
        val unstagedDiffResult = ProotRunner.execute(
            context = context,
            alpineDir = alpineManager.alpineDir,
            command = listOf(
                "/usr/bin/git",
                "-C", guestWorkspace,
                "-c", "safe.directory=*",
                "diff"
            ),
            workingDir = guestWorkspace,
            extraBinds = extraBinds
        )
        listOfNotNull(
            cachedDiffResult.stdout.takeIf { cachedDiffResult.exitCode == 0 && it.isNotBlank() },
            unstagedDiffResult.stdout.takeIf { unstagedDiffResult.exitCode == 0 && it.isNotBlank() }
        ).joinToString("\n")
    } else {
        diffResult.stdout
    }

    val parsedFiles = parseUnifiedGitDiff(combinedDiffStdout).toMutableList()
    val coveredPaths = parsedFiles.map { it.filePath }.toMutableSet()

    // Include untracked or staged-only entries reported by status --porcelain
    for (raw in statusLines) {
        if (raw.length < 4) continue
        val code = raw.substring(0, 2)
        val rawPath = raw.substring(3).trim().removeSurrounding("\"")
        val path = rawPath.substringAfter(" -> ", rawPath)
        if (path.isBlank() || path in coveredPaths) continue

        val label = when {
            code == "??" -> "Untracked"
            code.contains('A') -> "Added"
            code.contains('D') -> "Deleted"
            code.contains('R') -> "Renamed"
            else -> "Modified"
        }
        val previewLines = if (code == "??") {
            buildUntrackedPreviewLines(workspaceDir, path)
        } else {
            listOf(
                DiffLineItem(
                    text = "Status: $label ($code) — $path",
                    type = DiffLineType.META
                )
            )
        }
        parsedFiles.add(
            DiffFileItem(
                filePath = path,
                statusLabel = label,
                lines = previewLines
            )
        )
        coveredPaths.add(path)
    }

    Result.success(parsedFiles)
}

private fun buildUntrackedPreviewLines(workspaceDir: File, relativePath: String): List<DiffLineItem> {
    val target = runCatching { File(workspaceDir, relativePath).canonicalFile }.getOrNull()
        ?: return listOf(DiffLineItem(text = "Untracked file: $relativePath", type = DiffLineType.META))
    val canonicalRoot = workspaceDir.canonicalFile
    if (!target.path.startsWith(canonicalRoot.path + File.separator) || !target.isFile) {
        return listOf(DiffLineItem(text = "Untracked file: $relativePath", type = DiffLineType.META))
    }
    if (target.length() > 128 * 1024L) {
        return listOf(DiffLineItem(text = "Untracked file (>128KB): $relativePath", type = DiffLineType.META))
    }
    val lines = runCatching { target.readLines().take(120) }.getOrNull().orEmpty()
    if (lines.isEmpty()) {
        return listOf(DiffLineItem(text = "(Empty untracked file)", type = DiffLineType.META))
    }
    return lines.mapIndexed { idx, content ->
        DiffLineItem(
            text = content,
            type = DiffLineType.ADDED,
            oldLineNumber = null,
            newLineNumber = idx + 1
        )
    }
}

private val QUOTED_DIFF_GIT_REGEX = Regex("""^"a/(.+?)"\s+"b/(.+)"$""")

private fun extractGitDiffHeaderPath(diffHeaderLine: String): String {
    val body = diffHeaderLine.removePrefix("diff --git ").trim()
    if (body.isEmpty()) return ""
    QUOTED_DIFF_GIT_REGEX.matchEntire(body)?.let { match ->
        return match.groupValues[2].trim()
    }
    if (body.startsWith("a/")) {
        var searchFrom = 2
        while (searchFrom < body.length) {
            val idx = body.indexOf(" b/", searchFrom)
            if (idx < 0) break
            val left = body.substring(2, idx)
            val right = body.substring(idx + 3)
            if (left == right) {
                return right.trim().removeSurrounding("\"")
            }
            searchFrom = idx + 3
        }
    }
    val fallbackIdx = body.lastIndexOf(" b/")
    return if (fallbackIdx >= 0) {
        body.substring(fallbackIdx + 3).trim().removeSurrounding("\"")
    } else {
        body.substringAfterLast(' ').trim().removeSurrounding("\"")
    }
}

private fun parseUnifiedGitDiff(rawDiff: String): List<DiffFileItem> {
    if (rawDiff.isBlank()) return emptyList()
    val files = mutableListOf<DiffFileItem>()
    var currentPath = ""
    var currentStatus = "Modified"
    val currentLines = mutableListOf<DiffLineItem>()
    var oldLine = 0
    var newLine = 0
    var inHunk = false
    val hunkRegex = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@.*""")

    fun flushCurrent() {
        if (currentPath.isNotBlank() || currentLines.isNotEmpty()) {
            files.add(
                DiffFileItem(
                    filePath = currentPath.ifBlank { "unknown" },
                    statusLabel = currentStatus,
                    lines = currentLines.toList()
                )
            )
            currentLines.clear()
        }
        oldLine = 0
        newLine = 0
        inHunk = false
    }

    for (line in rawDiff.lineSequence()) {
        when {
            line.startsWith("diff --git ") -> {
                flushCurrent()
                currentStatus = "Modified"
                currentPath = extractGitDiffHeaderPath(line)
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.META))
            }
            line.startsWith("new file mode") -> {
                currentStatus = "Added"
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.META))
            }
            line.startsWith("deleted file mode") -> {
                currentStatus = "Deleted"
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.META))
            }
            line.startsWith("rename from ") || line.startsWith("rename to ") -> {
                currentStatus = "Renamed"
                if (line.startsWith("rename to ")) {
                    val renamedTo = line.removePrefix("rename to ").trim().removeSurrounding("\"")
                    if (renamedTo.isNotBlank()) currentPath = renamedTo
                }
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.META))
            }
            line.startsWith("\\ No newline") ||
                line.startsWith("copy from ") ||
                line.startsWith("copy to ") ||
                line.startsWith("similarity index ") ||
                line.startsWith("dissimilarity index ") ||
                line.startsWith("old mode ") ||
                line.startsWith("new mode ") ||
                line.startsWith("Binary files ") ||
                line == "GIT binary patch" -> {
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.META))
            }
            line.startsWith("--- ") || line.startsWith("+++ ") ||
                line.startsWith("index ") -> {
                if (line.startsWith("+++ b/")) {
                    val plusPath = line.removePrefix("+++ b/").trim().removeSurrounding("\"")
                    if (plusPath.isNotBlank()) currentPath = plusPath
                } else if (line.startsWith("+++ \"b/")) {
                    val plusPath = line.removePrefix("+++ \"b/").removeSuffix("\"").trim()
                    if (plusPath.isNotBlank()) currentPath = plusPath
                }
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.META))
            }
            line.startsWith("@@") -> {
                val match = hunkRegex.matchEntire(line)
                if (match != null) {
                    oldLine = match.groupValues[1].toIntOrNull() ?: 1
                    newLine = match.groupValues[2].toIntOrNull() ?: 1
                }
                inHunk = true
                currentLines.add(DiffLineItem(text = line, type = DiffLineType.HUNK_HEADER))
            }
            line.startsWith("+") -> {
                currentLines.add(
                    DiffLineItem(
                        text = line.drop(1),
                        type = DiffLineType.ADDED,
                        oldLineNumber = null,
                        newLineNumber = if (inHunk) newLine++ else null
                    )
                )
            }
            line.startsWith("-") -> {
                currentLines.add(
                    DiffLineItem(
                        text = line.drop(1),
                        type = DiffLineType.REMOVED,
                        oldLineNumber = if (inHunk) oldLine++ else null,
                        newLineNumber = null
                    )
                )
            }
            line.isEmpty() && !inHunk -> {
                // Skip trailing/separator blank lines outside active hunks
            }
            else -> {
                val display = if (line.startsWith(" ")) line.drop(1) else line
                currentLines.add(
                    DiffLineItem(
                        text = display,
                        type = DiffLineType.CONTEXT,
                        oldLineNumber = if (inHunk && oldLine > 0) oldLine++ else null,
                        newLineNumber = if (inHunk && newLine > 0) newLine++ else null
                    )
                )
            }
        }
    }
    flushCurrent()
    return files
}

private fun extractAgentEditDiffFiles(toolCalls: List<ToolCall>): List<DiffFileItem> {
    val result = mutableListOf<DiffFileItem>()
    for (call in toolCalls) {
        val editDiff = extractEditDiff(call.toolName, call.parametersJson)
        if (editDiff != null) {
            val lines = mutableListOf<DiffLineItem>()
            editDiff.targetLines.forEachIndexed { idx, line ->
                lines.add(
                    DiffLineItem(
                        text = line,
                        type = DiffLineType.REMOVED,
                        oldLineNumber = idx + 1,
                        newLineNumber = null
                    )
                )
            }
            editDiff.replacementLines.forEachIndexed { idx, line ->
                lines.add(
                    DiffLineItem(
                        text = line,
                        type = DiffLineType.ADDED,
                        oldLineNumber = null,
                        newLineNumber = idx + 1
                    )
                )
            }
            result.add(
                DiffFileItem(
                    filePath = editDiff.path.ifBlank { call.toolName },
                    statusLabel = "EditFile",
                    lines = lines
                )
            )
            continue
        }

        val lowerName = call.toolName.trim().lowercase(Locale.US)
        if (lowerName.contains("write") && call.parametersJson.isNotBlank()) {
            val writeItem = extractWriteToolDiff(call.parametersJson, call.toolName)
            if (writeItem != null) {
                result.add(writeItem)
            }
        }
    }
    return result
}

private fun extractWriteToolDiff(parametersJson: String, fallbackName: String): DiffFileItem? {
    var path = ""
    var content = ""
    runCatching {
        val obj = JSONObject(parametersJson)
        val pathKeys = listOf("TargetFile", "FilePath", "AbsolutePath", "path", "file_path", "file")
        for (k in pathKeys) {
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") {
                path = v
                break
            }
        }
        val contentKeys = listOf("CodeContent", "Content", "content", "text", "body")
        for (k in contentKeys) {
            val v = obj.optString(k, "")
            if (v.isNotEmpty() && v != "null") {
                content = v
                break
            }
        }
    }
    if (content.isBlank()) return null
    val allLines = content.lines()
    val maxLines = 200
    val lines = allLines.take(maxLines).mapIndexed { idx, line ->
        DiffLineItem(
            text = line,
            type = DiffLineType.ADDED,
            oldLineNumber = null,
            newLineNumber = idx + 1
        )
    }.toMutableList()
    if (allLines.size > maxLines) {
        lines.add(
            DiffLineItem(
                text = "… truncated ${allLines.size - maxLines} more line(s) (showing first $maxLines of ${allLines.size})",
                type = DiffLineType.META
            )
        )
    }
    return DiffFileItem(
        filePath = path.ifBlank { fallbackName },
        statusLabel = "WriteFile",
        lines = lines
    )
}

private val SelectedDiffTargetSaver = Saver<SelectedDiffTarget?, ArrayList<String>>(
    save = { target ->
        if (target == null) arrayListOf()
        else arrayListOf(target.filePath, target.lineLabel, target.snippet)
    },
    restore = { saved ->
        if (saved.size == 3) {
            SelectedDiffTarget(
                filePath = saved[0],
                lineLabel = saved[1],
                snippet = saved[2]
            )
        } else {
            null
        }
    }
)

/**
 * Full-screen Material 3 Diff Viewer dialog supporting Uncommitted Git diffs,
 * Agent Edits from conversation tool calls, responsive Unified/Split view,
 * and tap-to-comment review workflow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffViewerDialog(
    workspacePath: String,
    toolCalls: List<ToolCall> = emptyList(),
    isGenerating: Boolean = false,
    onSendReviewComments: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var splitModeRequested by rememberSaveable { mutableStateOf(false) }

    var isLoadingGit by remember { mutableStateOf(true) }
    var gitError by remember { mutableStateOf<String?>(null) }
    var gitDiffFiles by remember { mutableStateOf<List<DiffFileItem>>(emptyList()) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }

    val agentEditFiles = remember(toolCalls) { extractAgentEditDiffFiles(toolCalls) }

    var selectedTarget by rememberSaveable(stateSaver = SelectedDiffTargetSaver) {
        mutableStateOf<SelectedDiffTarget?>(null)
    }
    var commentDraft by rememberSaveable { mutableStateOf("") }
    val reviewComments = remember { mutableStateListOf<DiffReviewComment>() }

    fun refreshGitDiff() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            isLoadingGit = true
            gitError = null
            val res = loadWorkspaceGitDiff(context, workspacePath, isGenerating)
            res.onSuccess { files ->
                gitDiffFiles = files
            }.onFailure { err ->
                gitDiffFiles = emptyList()
                gitError = err.message ?: "Unable to load git diff."
            }
            isLoadingGit = false
        }
    }

    LaunchedEffect(workspacePath) {
        refreshGitDiff()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BoxWithConstraints(modifier = modifier.fillMaxSize()) {
            val allowSplitToggle = maxWidth >= 600.dp
            val useSplitView = allowSplitToggle && splitModeRequested

            Scaffold(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding(),
                containerColor = MaterialTheme.colorScheme.surface,
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    text = "Diff Viewer",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = workspacePath.substringAfterLast('/').ifBlank { "Workspace" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Close diff viewer"
                                )
                            }
                        },
                        actions = {
                            if (allowSplitToggle) {
                                FilterChip(
                                    selected = splitModeRequested,
                                    onClick = { splitModeRequested = !splitModeRequested },
                                    label = {
                                        Text(
                                            text = if (splitModeRequested) "Split" else "Unified",
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Code,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(end = 4.dp)
                                )
                            }
                            if (selectedTab == DiffViewerTab.UNCOMMITTED.ordinal) {
                                IconButton(
                                    onClick = { refreshGitDiff() },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "Refresh git diff"
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                },
                bottomBar = {
                    DiffReviewBottomBar(
                        selectedTarget = selectedTarget,
                        commentDraft = commentDraft,
                        onCommentDraftChange = { commentDraft = it },
                        onDismissComposer = {
                            selectedTarget = null
                            commentDraft = ""
                        },
                        onAddComment = {
                            val target = selectedTarget
                            val trimmed = commentDraft.trim()
                            if (target != null && trimmed.isNotEmpty()) {
                                reviewComments.add(
                                    DiffReviewComment(
                                        filePath = target.filePath,
                                        lineLabel = target.lineLabel,
                                        snippet = target.snippet,
                                        comment = trimmed
                                    )
                                )
                                selectedTarget = null
                                commentDraft = ""
                            }
                        },
                        reviewComments = reviewComments,
                        onRemoveComment = { id ->
                            reviewComments.removeAll { it.id == id }
                        },
                        onSendComments = {
                            val formatted = formatReviewCommentsForChat(reviewComments)
                            onSendReviewComments(formatted)
                            onDismiss()
                        }
                    )
                }
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (isGenerating) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Agent is generating — refresh after completion for latest edits.",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }

                    PrimaryTabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        DiffViewerTab.entries.forEachIndexed { index, tab ->
                            val count = if (tab == DiffViewerTab.UNCOMMITTED) gitDiffFiles.size else agentEditFiles.size
                            Tab(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                text = {
                                    Text(
                                        text = if (count > 0) "${tab.title} ($count)" else tab.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }

                    when (DiffViewerTab.entries[selectedTab]) {
                        DiffViewerTab.UNCOMMITTED -> {
                            when {
                                isLoadingGit -> {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            CircularProgressIndicator()
                                            Text(
                                                text = "Loading uncommitted changes…",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                gitError != null -> {
                                    DiffEmptyOrErrorState(
                                        isError = true,
                                        title = "Git Diff Unavailable",
                                        subtitle = gitError ?: "Unable to read git status."
                                    )
                                }
                                gitDiffFiles.isEmpty() -> {
                                    DiffEmptyOrErrorState(
                                        isError = false,
                                        title = "Working Tree Clean",
                                        subtitle = "No uncommitted changes found in this workspace."
                                    )
                                }
                                else -> {
                                    DiffFileListContent(
                                        files = gitDiffFiles,
                                        useSplitView = useSplitView,
                                        onSelectLine = { filePath, line ->
                                            val lineLabel = when {
                                                line.type == DiffLineType.HUNK_HEADER -> "hunk"
                                                line.newLineNumber != null -> "L${line.newLineNumber}"
                                                line.oldLineNumber != null -> "L${line.oldLineNumber} (old)"
                                                else -> "line"
                                            }
                                            selectedTarget = SelectedDiffTarget(
                                                filePath = filePath,
                                                lineLabel = lineLabel,
                                                snippet = line.text.take(120)
                                            )
                                        }
                                    )
                                }
                            }
                        }
                        DiffViewerTab.AGENT_EDITS -> {
                            if (agentEditFiles.isEmpty()) {
                                DiffEmptyOrErrorState(
                                    isError = false,
                                    title = "No Agent Edits Yet",
                                    subtitle = "EditFile and WriteFile tool calls from this conversation will appear here."
                                )
                            } else {
                                DiffFileListContent(
                                    files = agentEditFiles,
                                    useSplitView = useSplitView,
                                    onSelectLine = { filePath, line ->
                                        val lineLabel = when {
                                            line.newLineNumber != null -> "L${line.newLineNumber}"
                                            line.oldLineNumber != null -> "L${line.oldLineNumber} (old)"
                                            else -> "line"
                                        }
                                        selectedTarget = SelectedDiffTarget(
                                            filePath = filePath,
                                            lineLabel = lineLabel,
                                            snippet = line.text.take(120)
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffEmptyOrErrorState(
    isError: Boolean,
    title: String,
    subtitle: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isError) Icons.Filled.Warning else Icons.Filled.Description,
                contentDescription = null,
                tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DiffFileListContent(
    files: List<DiffFileItem>,
    useSplitView: Boolean,
    onSelectLine: (String, DiffLineItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(files, key = { "${it.filePath}_${it.statusLabel}_${it.lines.size}" }) { file ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = file.filePath,
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = file.statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    if (useSplitView) {
                        SplitDiffBody(
                            filePath = file.filePath,
                            lines = file.lines,
                            onSelectLine = onSelectLine
                        )
                    } else {
                        UnifiedDiffBody(
                            filePath = file.filePath,
                            lines = file.lines,
                            onSelectLine = onSelectLine
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedDiffBody(
    filePath: String,
    lines: List<DiffLineItem>,
    onSelectLine: (String, DiffLineItem) -> Unit
) {
    val hScroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(hScroll)
            .padding(vertical = 4.dp)
    ) {
        lines.forEach { line ->
            val (bg, fg, prefix) = diffLineColors(line.type)
            val lineNumText = when {
                line.newLineNumber != null -> line.newLineNumber.toString().padStart(4)
                line.oldLineNumber != null -> line.oldLineNumber.toString().padStart(4)
                else -> "    "
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 32.dp)
                    .background(bg)
                    .clickable { onSelectLine(filePath, line) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = lineNumText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Text(
                    text = "$prefix${line.text}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = fg,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun SplitDiffBody(
    filePath: String,
    lines: List<DiffLineItem>,
    onSelectLine: (String, DiffLineItem) -> Unit
) {
    val pairedRows = remember(lines) { buildSplitPairs(lines) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        pairedRows.forEach { (left, right) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .let { mod ->
                            if (left != null) {
                                val (bg, _, _) = diffLineColors(left.type)
                                mod
                                    .background(bg)
                                    .clickable { onSelectLine(filePath, left) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            } else {
                                mod.padding(horizontal = 6.dp, vertical = 4.dp)
                            }
                        }
                ) {
                    if (left != null) {
                        val (_, fg, prefix) = diffLineColors(left.type)
                        val num = left.oldLineNumber?.toString()?.padStart(3) ?: "   "
                        Text(
                            text = "$num $prefix${left.text}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = fg,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .let { mod ->
                            if (right != null) {
                                val (bg, _, _) = diffLineColors(right.type)
                                mod
                                    .background(bg)
                                    .clickable { onSelectLine(filePath, right) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            } else {
                                mod.padding(horizontal = 6.dp, vertical = 4.dp)
                            }
                        }
                ) {
                    if (right != null) {
                        val (_, fg, prefix) = diffLineColors(right.type)
                        val num = right.newLineNumber?.toString()?.padStart(3) ?: "   "
                        Text(
                            text = "$num $prefix${right.text}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = fg,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

private fun buildSplitPairs(lines: List<DiffLineItem>): List<Pair<DiffLineItem?, DiffLineItem?>> {
    val pairs = mutableListOf<Pair<DiffLineItem?, DiffLineItem?>>()
    val removedQueue = ArrayDeque<DiffLineItem>()
    val addedQueue = ArrayDeque<DiffLineItem>()

    fun flushQueues() {
        while (removedQueue.isNotEmpty() || addedQueue.isNotEmpty()) {
            val l = if (removedQueue.isNotEmpty()) removedQueue.removeFirst() else null
            val r = if (addedQueue.isNotEmpty()) addedQueue.removeFirst() else null
            pairs.add(l to r)
        }
    }

    for (line in lines) {
        when (line.type) {
            DiffLineType.REMOVED -> removedQueue.addLast(line)
            DiffLineType.ADDED -> addedQueue.addLast(line)
            else -> {
                flushQueues()
                pairs.add(line to line)
            }
        }
    }
    flushQueues()
    return pairs
}

@Composable
private fun diffLineColors(type: DiffLineType): Triple<Color, Color, String> {
    return when (type) {
        DiffLineType.ADDED -> Triple(
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f),
            MaterialTheme.colorScheme.secondary,
            "+ "
        )
        DiffLineType.REMOVED -> Triple(
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
            MaterialTheme.colorScheme.error,
            "- "
        )
        DiffLineType.HUNK_HEADER -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.25f),
            MaterialTheme.colorScheme.tertiary,
            ""
        )
        DiffLineType.META -> Triple(
            Color.Transparent,
            MaterialTheme.colorScheme.onSurfaceVariant,
            ""
        )
        DiffLineType.CONTEXT -> Triple(
            Color.Transparent,
            MaterialTheme.colorScheme.onSurface,
            "  "
        )
    }
}

@Composable
private fun DiffReviewBottomBar(
    selectedTarget: SelectedDiffTarget?,
    commentDraft: String,
    onCommentDraftChange: (String) -> Unit,
    onDismissComposer: () -> Unit,
    onAddComment: () -> Unit,
    reviewComments: List<DiffReviewComment>,
    onRemoveComment: (String) -> Unit,
    onSendComments: () -> Unit
) {
    Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = selectedTarget != null) {
                selectedTarget?.let { target ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AddComment,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "${target.filePath}:${target.lineLabel}",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = onDismissComposer,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Cancel comment"
                                )
                            }
                        }
                        OutlinedTextField(
                            value = commentDraft,
                            onValueChange = onCommentDraftChange,
                            placeholder = {
                                Text(
                                    text = "Write a review comment for this line…",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        )
                        Button(
                            onClick = onAddComment,
                            enabled = commentDraft.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Add Review Comment",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            if (reviewComments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    reviewComments.take(3).forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .padding(start = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${item.filePath}:${item.lineLabel} — ${item.comment}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { onRemoveComment(item.id) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Remove comment",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                    if (reviewComments.size > 3) {
                        Text(
                            text = "+${reviewComments.size - 3} more comment(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = onSendComments,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = "Send Comments to Chat (${reviewComments.size})",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            } else if (selectedTarget == null) {
                Text(
                    text = "Tap any diff line or hunk to add a review comment.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatReviewCommentsForChat(comments: List<DiffReviewComment>): String {
    return buildString {
        appendLine("Code review comments:")
        comments.forEachIndexed { index, item ->
            appendLine("${index + 1}. `${item.filePath}:${item.lineLabel}`: ${item.comment}")
            if (item.snippet.isNotBlank()) {
                appendLine("   > ${item.snippet.trim()}")
            }
        }
    }.trim()
}
