package com.androidworkspace.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import android.content.Context
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidworkspace.model.ArtifactItem
import com.androidworkspace.service.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val MERMAID_BLOCK_REGEX = Regex("```mermaid\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)

private val ARTIFACT_BLOCKED_SEGMENTS = setOf(
    ".config",
    ".agents",
    ".agy_token",
    ".antigravity_token",
    "shared_prefs",
    "databases",
    "glibc-rt",
    "updates",
    "alpine",
    "bin",
    "etc"
)

private fun isArtifactPathAllowed(context: Context, targetFile: File): Boolean {
    return runCatching {
        val canonicalPath = targetFile.canonicalFile.toPath()
        val canonicalStr = canonicalPath.toString().lowercase(Locale.US)

        val homeDir = File(context.filesDir, "home")
        val brainDir = File(homeDir, ".gemini/antigravity-cli/brain")
        val brainCanonical = brainDir.canonicalFile.toPath()
        val inBrainDir = canonicalPath.startsWith(brainCanonical)

        for (i in 0 until canonicalPath.nameCount) {
            val seg = canonicalPath.getName(i).toString()
            if (seg in ARTIFACT_BLOCKED_SEGMENTS) return@runCatching false
            if (seg == ".gemini" && !inBrainDir) return@runCatching false
        }
        if (canonicalStr.contains("/.cache/antigravity") ||
            canonicalStr.contains("credentials") ||
            canonicalStr.contains("oauth-token") ||
            canonicalStr.contains("antigravity-oauth-token")
        ) {
            return@runCatching false
        }

        val allowedBases = mutableListOf(
            brainDir,
            File(homeDir, "workspaces"),
            File(homeDir, "workspace"),
            File(context.filesDir, "workspaces"),
            homeDir
        )
        val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
        if (activeWorkspace.isNotBlank()) {
            val wsFile = File(activeWorkspace)
            if (wsFile.exists()) {
                allowedBases.add(wsFile)
            }
        }
        context.getExternalFilesDir(null)?.let { allowedBases.add(it) }
        for (extRoot in listOf(File("/storage/emulated/0"), File("/sdcard"))) {
            if (extRoot.exists() && extRoot.canRead()) {
                allowedBases.add(extRoot)
            }
        }

        allowedBases.any { base ->
            runCatching { canonicalPath.startsWith(base.canonicalFile.toPath()) }.getOrDefault(false)
        }
    }.getOrDefault(false)
}

private sealed class ArtifactBodySegment {
    data class Markdown(val content: String) : ArtifactBodySegment()
    data class Mermaid(val source: String) : ArtifactBodySegment()
}

private fun splitArtifactMarkdownAndMermaid(content: String): List<ArtifactBodySegment> {
    val matches = MERMAID_BLOCK_REGEX.findAll(content).toList()
    if (matches.isEmpty()) return listOf(ArtifactBodySegment.Markdown(content))

    return buildList {
        var cursor = 0
        for (match in matches) {
            if (match.range.first > cursor) {
                val md = content.substring(cursor, match.range.first).trim()
                if (md.isNotEmpty()) add(ArtifactBodySegment.Markdown(md))
            }
            val source = match.groupValues.getOrElse(1) { "" }.trim()
            if (source.isNotEmpty()) add(ArtifactBodySegment.Mermaid(source))
            cursor = match.range.last + 1
        }
        if (cursor < content.length) {
            val tail = content.substring(cursor).trim()
            if (tail.isNotEmpty()) add(ArtifactBodySegment.Markdown(tail))
        }
    }
}

/**
 * Material 3 bottom sheet drawer for inspecting generated [ArtifactItem]s and
 * submitting inline Proceed / Review feedback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactsSheet(
    artifacts: List<ArtifactItem>,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    selectedArtifact: ArtifactItem? = null,
    onProceed: (ArtifactItem) -> Unit = {},
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
) {
    val context = LocalContext.current
    var selectedPath by rememberSaveable(selectedArtifact?.path) {
        mutableStateOf(selectedArtifact?.path ?: artifacts.firstOrNull()?.path.orEmpty())
    }

    val activeArtifact = remember(artifacts, selectedPath, selectedArtifact) {
        artifacts.firstOrNull { it.path == selectedPath }
            ?: selectedArtifact?.let { sel ->
                artifacts.firstOrNull { it.path == sel.path } ?: sel
            }
            ?: artifacts.firstOrNull()
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = BottomSheetDefaults.ContainerColor,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .windowInsetsPadding(
                    WindowInsets.displayCutout
                        .union(WindowInsets.navigationBars)
                        .only(WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = if (artifacts.isEmpty()) "Artifacts" else "Artifacts (${artifacts.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = onDismissRequest,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close artifacts drawer"
                    )
                }
            }

            if (activeArtifact == null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                ) {
                    Text(
                        text = "No artifacts generated in this session yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                }
                return@Column
            }

            // Artifact selector tabs when multiple artifacts exist
            if (artifacts.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(
                        items = artifacts,
                        key = { index, item -> "${index}:${item.id.ifBlank { item.path }}" }
                    ) { _, item ->
                        val isSelected = item.path == activeArtifact.path
                        val labelText = item.title.ifBlank {
                            item.path.substringAfterLast('/').ifBlank { "Artifact" }
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedPath = item.path },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            label = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = labelText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    if (item.extension.isNotBlank()) {
                                        Text(
                                            text = item.extension.uppercase(Locale.US),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            },
                            leadingIcon = if (item.isReviewed) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "Reviewed",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Active artifact metadata header
            ArtifactDetailHeader(artifact = activeArtifact)

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            // File-read fallback when artifact.content is blank
            var loadedFileContent by remember(activeArtifact.path, activeArtifact.content) {
                mutableStateOf<String?>(null)
            }
            var isLoadingFile by remember(activeArtifact.path, activeArtifact.content) {
                mutableStateOf(false)
            }
            var fileFallbackNote by remember(activeArtifact.path, activeArtifact.content) {
                mutableStateOf<String?>(null)
            }

            LaunchedEffect(activeArtifact.path, activeArtifact.content) {
                if (activeArtifact.content.isBlank() && activeArtifact.path.isNotBlank()) {
                    isLoadingFile = true
                    fileFallbackNote = null
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val cleanPath = activeArtifact.path.removePrefix("file://").trim()
                            val candidate = if (cleanPath.startsWith("/")) {
                                File(cleanPath)
                            } else {
                                val ws = AppSettings.getInstance(context).activeWorkspace.value
                                if (ws.isNotBlank()) File(ws, cleanPath) else File(cleanPath)
                            }
                            if (!isArtifactPathAllowed(context, candidate) ||
                                !candidate.exists() ||
                                !candidate.isFile ||
                                candidate.length() > 512 * 1024L
                            ) {
                                null
                            } else {
                                candidate.readText()
                            }
                        }
                    }
                    loadedFileContent = result.getOrNull()
                    if (loadedFileContent == null) {
                        fileFallbackNote = "Preview unavailable (file missing, unreadable, outside allowed workspace/brain roots, or exceeds 512 KB)."
                    }
                    isLoadingFile = false
                } else {
                    loadedFileContent = null
                    fileFallbackNote = null
                    isLoadingFile = false
                }
            }

            val effectiveContent = activeArtifact.content.ifBlank { loadedFileContent.orEmpty() }
            val isMermaidFile = activeArtifact.extension.equals("mmd", ignoreCase = true) ||
                activeArtifact.extension.equals("mermaid", ignoreCase = true)

            // Body
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when {
                    isLoadingFile -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    effectiveContent.isBlank() -> {
                        Text(
                            text = fileFallbackNote ?: "No content available.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    isMermaidFile -> {
                        MermaidSourcePreview(source = effectiveContent)
                    }
                    else -> {
                        val segments = remember(effectiveContent) {
                            splitArtifactMarkdownAndMermaid(effectiveContent)
                        }
                        segments.forEach { segment ->
                            when (segment) {
                                is ArtifactBodySegment.Markdown -> {
                                    MarkdownContent(content = segment.content)
                                }
                                is ArtifactBodySegment.Mermaid -> {
                                    MermaidSourcePreview(source = segment.source)
                                }
                            }
                        }
                    }
                }
            }

            // Action footer
            if (activeArtifact.requestFeedback || activeArtifact.isReviewed) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (activeArtifact.isReviewed) {
                        ArtifactReviewedChip()
                    } else if (activeArtifact.requestFeedback) {
                        FilledTonalButton(
                            onClick = { onProceed(activeArtifact) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Proceed")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtifactDetailHeader(artifact: ArtifactItem) {
    val displayTitle = artifact.title.ifBlank {
        artifact.path.substringAfterLast('/').ifBlank { artifact.path }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (artifact.extension.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = artifact.extension.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
        if (artifact.summary.isNotBlank()) {
            Text(
                text = artifact.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MermaidSourcePreview(source: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AccountTree,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Mermaid",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            SelectionContainer {
                Text(
                    text = source,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                )
            }
        }
    }
}

@Composable
internal fun ArtifactReviewedChip(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Proceeded / Reviewed",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}
