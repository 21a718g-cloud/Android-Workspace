package com.androidworkspace.ui.chat

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidworkspace.runtime.AlpineManager
import com.androidworkspace.runtime.ProotRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

private const val MAX_CODE_SEARCH_MATCHES = 100
private const val MAX_CODE_SEARCH_FILE_BYTES = 512 * 1024L

// Mirrors WorkspaceManager.DEFAULT_HOME_EXCLUDED_SEGMENTS plus standard VCS/build/deps dirs
private val CODE_SEARCH_EXCLUDED_SEGMENTS = setOf(
    ".git",
    "build",
    "node_modules",
    ".gemini",
    ".config",
    ".agents",
    ".agy_token",
    ".antigravity_token"
)

private val VIMGREP_LINE_REGEX = Regex("""^(.+?):(\d+):(\d+):(.*)$""")

data class CodeSearchMatch(
    val relativePath: String,
    val lineNumber: Int,
    val snippet: String,
    val column: Int = 1
)

/**
 * Searches workspace code for [query] on [Dispatchers.IO].
 * Prefers Alpine `rg` via [ProotRunner] when installed; falls back to Kotlin [File.walkTopDown].
 * Excludes `.git`, `build`, `node_modules`, and `WorkspaceManager.DEFAULT_HOME_EXCLUDED_SEGMENTS`,
 * enforces canonical containment inside [workspacePath], and caps at 100 matches and 512KB per file.
 */
suspend fun searchWorkspaceCode(
    context: Context,
    workspacePath: String,
    query: String,
    caseSensitive: Boolean,
    useRegex: Boolean
): List<CodeSearchMatch> = withContext(Dispatchers.IO) {
    val trimmedQuery = query.trim()
    if (trimmedQuery.isEmpty() || workspacePath.isBlank()) {
        return@withContext emptyList()
    }

    val canonicalRoot = runCatching { File(workspacePath).canonicalFile }.getOrNull()
        ?: return@withContext emptyList()
    if (!canonicalRoot.exists() || !canonicalRoot.isDirectory) {
        return@withContext emptyList()
    }

    val alpineManager = AlpineManager.getInstance(context)
    val rgBinary = File(alpineManager.alpineDir, "usr/bin/rg")
    val hasRg = alpineManager.isInstalled() &&
        (rgBinary.exists() || Files.isSymbolicLink(rgBinary.toPath()))

    if (hasRg) {
        val rgMatches = runRipgrepSearch(
            context = context,
            alpineDir = alpineManager.alpineDir,
            canonicalRoot = canonicalRoot,
            query = trimmedQuery,
            caseSensitive = caseSensitive,
            useRegex = useRegex
        )
        if (rgMatches != null) {
            return@withContext rgMatches
        }
    }

    runKotlinWalkSearch(
        canonicalRoot = canonicalRoot,
        query = trimmedQuery,
        caseSensitive = caseSensitive,
        useRegex = useRegex
    )
}

private suspend fun runRipgrepSearch(
    context: Context,
    alpineDir: File,
    canonicalRoot: File,
    query: String,
    caseSensitive: Boolean,
    useRegex: Boolean
): List<CodeSearchMatch>? {
    val guestWorkspace = "/mnt/code_search_ws"
    val args = mutableListOf(
        "/usr/bin/rg",
        "--vimgrep",
        "--no-heading",
        "--max-filesize", "512K",
        "--max-count", MAX_CODE_SEARCH_MATCHES.toString()
    )
    if (!caseSensitive) {
        args.add("--ignore-case")
    }
    if (!useRegex) {
        args.add("--fixed-strings")
    }
    for (segment in CODE_SEARCH_EXCLUDED_SEGMENTS) {
        args.add("--glob")
        args.add("!$segment/**")
        args.add("--glob")
        args.add("!$segment")
    }
    args.add("--")
    args.add(query)
    args.add(".")

    val result = runCatching {
        ProotRunner.execute(
            context = context,
            alpineDir = alpineDir,
            command = args,
            workingDir = guestWorkspace,
            extraBinds = listOf("${canonicalRoot.absolutePath}:$guestWorkspace"),
            timeoutMs = 15_000L
        )
    }.getOrNull() ?: return null

    // rg exits 0 on matches, 1 on no matches, >=2 on error
    if (result.exitCode != 0 && result.exitCode != 1) {
        return null
    }
    if (result.exitCode == 1 || result.stdout.isBlank()) {
        return emptyList()
    }

    val matches = mutableListOf<CodeSearchMatch>()
    val rootPrefix = canonicalRoot.path + File.separator
    for (line in result.stdout.lineSequence()) {
        if (matches.size >= MAX_CODE_SEARCH_MATCHES) break
        if (line.isBlank()) continue
        // --vimgrep format: path:line:column:text (safe when file paths contain ':')
        val match = VIMGREP_LINE_REGEX.matchEntire(line) ?: continue
        val rawRel = match.groupValues[1].removePrefix("./")
        val lineNum = match.groupValues[2].toIntOrNull() ?: continue
        val columnNum = match.groupValues[3].toIntOrNull() ?: 1
        val snippet = match.groupValues[4].trim()

        val resolved = runCatching { File(canonicalRoot, rawRel).canonicalFile }.getOrNull() ?: continue
        if (!resolved.path.startsWith(rootPrefix)) continue

        matches.add(
            CodeSearchMatch(
                relativePath = rawRel,
                lineNumber = lineNum,
                snippet = snippet,
                column = columnNum
            )
        )
    }
    return matches
}

private fun runKotlinWalkSearch(
    canonicalRoot: File,
    query: String,
    caseSensitive: Boolean,
    useRegex: Boolean
): List<CodeSearchMatch> {
    val compiledRegex = if (useRegex) {
        val options = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        runCatching { Regex(query, options) }.getOrNull() ?: return emptyList()
    } else null

    val rootPrefix = canonicalRoot.path + File.separator
    val matches = mutableListOf<CodeSearchMatch>()

    val walker = canonicalRoot.walkTopDown()
        .onEnter { dir ->
            if (dir == canonicalRoot) return@onEnter true
            if (dir.name in CODE_SEARCH_EXCLUDED_SEGMENTS) return@onEnter false
            val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return@onEnter false
            canonicalDir.path.startsWith(rootPrefix)
        }

    for (file in walker) {
        if (matches.size >= MAX_CODE_SEARCH_MATCHES) break
        if (!file.isFile) continue
        if (file.length() > MAX_CODE_SEARCH_FILE_BYTES) continue
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: continue
        if (!canonicalFile.path.startsWith(rootPrefix)) continue
        if (isLikelyBinaryFile(canonicalFile)) continue

        val relativePath = canonicalFile.path.removePrefix(rootPrefix)
        var lineIndex = 0
        runCatching {
            canonicalFile.bufferedReader().useLines { lines ->
                for (lineText in lines) {
                    lineIndex++
                    val hit = if (compiledRegex != null) {
                        compiledRegex.containsMatchIn(lineText)
                    } else {
                        lineText.contains(query, ignoreCase = !caseSensitive)
                    }
                    if (hit) {
                        matches.add(
                            CodeSearchMatch(
                                relativePath = relativePath,
                                lineNumber = lineIndex,
                                snippet = lineText.trim()
                            )
                        )
                        if (matches.size >= MAX_CODE_SEARCH_MATCHES) break
                    }
                }
            }
        }
    }

    return matches
}

private fun isLikelyBinaryFile(file: File): Boolean {
    return runCatching {
        file.inputStream().use { input ->
            val buf = ByteArray(512)
            val read = input.read(buf)
            for (i in 0 until read) {
                if (buf[i] == 0.toByte()) return@use true
            }
            false
        }
    }.getOrDefault(true)
}

/**
 * Material 3 ModalBottomSheet for searching workspace code and inserting `@file:line` mentions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeSearchSheet(
    workspacePath: String,
    onInsertMention: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    initialQuery: String = ""
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var caseSensitive by rememberSaveable { mutableStateOf(false) }
    var useRegex by rememberSaveable { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var regexError by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<CodeSearchMatch>>(emptyList()) }

    LaunchedEffect(query, caseSensitive, useRegex, workspacePath) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            results = emptyList()
            regexError = null
            isSearching = false
            return@LaunchedEffect
        }
        if (useRegex) {
            val valid = runCatching { Regex(trimmed) }.isSuccess
            if (!valid) {
                regexError = "Invalid regular expression."
                results = emptyList()
                isSearching = false
                return@LaunchedEffect
            }
        }
        regexError = null
        isSearching = true
        delay(250L)
        results = searchWorkspaceCode(
            context = context,
            workspacePath = workspacePath,
            query = trimmed,
            caseSensitive = caseSensitive,
            useRegex = useRegex
        )
        isSearching = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Search Workspace Code",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close code search"
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = "Search symbols, text, or patterns…",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear search query"
                            )
                        }
                    }
                },
                isError = regexError != null,
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = caseSensitive,
                    onClick = { caseSensitive = !caseSensitive },
                    label = {
                        Text(
                            text = "Case",
                            style = MaterialTheme.typography.labelLarge
                        )
                    },
                    leadingIcon = if (caseSensitive) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize)
                            )
                        }
                    } else null,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )

                FilterChip(
                    selected = useRegex,
                    onClick = { useRegex = !useRegex },
                    label = {
                        Text(
                            text = "Regex",
                            style = MaterialTheme.typography.labelLarge
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (useRegex) Icons.Filled.Check else Icons.Filled.Code,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )

                Spacer(modifier = Modifier.weight(1f))

                if (results.isNotEmpty() && !isSearching) {
                    Text(
                        text = if (results.size >= MAX_CODE_SEARCH_MATCHES) {
                            "${results.size}+ matches"
                        } else {
                            "${results.size} matches"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 420.dp)
            ) {
                when {
                    regexError != null -> {
                        CodeSearchStatusView(
                            isError = true,
                            title = "Invalid Regex",
                            subtitle = regexError ?: "Check your regular expression syntax."
                        )
                    }
                    query.trim().isEmpty() -> {
                        CodeSearchStatusView(
                            isError = false,
                            title = "Type to Search",
                            subtitle = "Matches up to $MAX_CODE_SEARCH_MATCHES results across workspace files (<= 512KB)."
                        )
                    }
                    isSearching -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = "Searching workspace…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    results.isEmpty() -> {
                        CodeSearchStatusView(
                            isError = false,
                            title = "No Matches Found",
                            subtitle = "Try another query or toggle Case / Regex filters."
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(
                                items = results,
                                key = { index, item -> "${index}:${item.relativePath}:${item.lineNumber}:${item.column}" }
                            ) { _, match ->
                                CodeSearchResultRow(
                                    match = match,
                                    onInsertMention = {
                                        onInsertMention("@${match.relativePath}:${match.lineNumber}")
                                        onDismiss()
                                    }
                                )
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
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
private fun CodeSearchStatusView(
    isError: Boolean,
    title: String,
    subtitle: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp)
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isError) Icons.Filled.Warning else Icons.Filled.Search,
                contentDescription = null,
                tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CodeSearchResultRow(
    match: CodeSearchMatch,
    onInsertMention: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onInsertMention)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = match.relativePath,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = ":${match.lineNumber}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = match.snippet,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        IconButton(
            onClick = onInsertMention,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "Insert @${match.relativePath}:${match.lineNumber}",
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}
