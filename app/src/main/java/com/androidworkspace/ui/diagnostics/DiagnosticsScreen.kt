package com.androidworkspace.ui.diagnostics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.runtime.CommandResult
import com.androidworkspace.runtime.DiagnosticsInfo
import com.androidworkspace.ui.components.LoadingMorphIndicator
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.LocalIsDarkTheme
import com.androidworkspace.ui.theme.LocalReducedMotion
import com.androidworkspace.ui.theme.semanticSuccessColor

private val ANSI_OSC_REGEX = Regex("""\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)""")
private val ANSI_DCS_PM_APC_REGEX = Regex("""\x1b[PX^_][^\x1b]*(?:\x1b\\|\x07)""")
private val ANSI_CSI_REGEX = Regex("""\x1b\[[0-9;?]*[ -/]*[@-~]""")
private val ANSI_ESC_REGEX = Regex("""\x1b(?:[@-Z\\-_]|[()][A-Z0-9])""")

private fun stripAnsiSequences(raw: String): String {
    if (raw.indexOf('\u001B') == -1 && raw.indexOf('\r') == -1) return raw
    val noOsc = ANSI_OSC_REGEX.replace(raw, "")
    val noDcs = ANSI_DCS_PM_APC_REGEX.replace(noOsc, "")
    val noCsi = ANSI_CSI_REGEX.replace(noDcs, "")
    return ANSI_ESC_REGEX.replace(noCsi, "")
        .replace("\r\n", "\n")
        .replace("\r", "")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    viewModel: DiagnosticsViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    val scrollState = rememberScrollState()
    val snackbarHostState = remember { SnackbarHostState() }
    var inputCommand by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(uiState.clipboardNotice) {
        uiState.clipboardNotice?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissClipboardNotice()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(WindowInsets.displayCutout),
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Settings"
                            )
                        }
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "Agya Diagnostics",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "System, Hardware Compatibility & PTY Layer",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshDiagnostics() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Diagnostics"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Hardware & System Compatibility Card
            DiagnosticsCard(diagnostics = uiState.diagnostics)

            // 2. Proof of Life Execution Button
            Button(
                onClick = { viewModel.runVersionCommand() },
                enabled = uiState.diagnostics.isSupported && !uiState.isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 54.dp),
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                if (uiState.isRunning) {
                    if (LocalReducedMotion.current) {
                        CircularProgressIndicator(
                            progress = { 0.75f },
                            modifier = Modifier.size(24.dp),
                            color = LocalContentColor.current,
                            strokeWidth = 2.5.dp
                        )
                    } else {
                        LoadingMorphIndicator(
                            size = 24.dp,
                            color = LocalContentColor.current
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Executing agy --version...",
                        style = MaterialTheme.typography.titleMedium
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Run agy --version",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            // 3. Error Banner (if any)
            AnimatedVisibility(visible = uiState.errorMessage != null) {
                uiState.errorMessage?.let { error ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Error,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = error,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            // 4. Output Console Panel (with Copy Log Button)
            uiState.result?.let { res ->
                OutputPanel(
                    result = res,
                    onCopy = { text -> viewModel.copyToClipboard(text, "agy output") }
                )
            }

            // 5. PHASE 2: Interactive PTY Session Card
            PtySessionCard(
                uiState = uiState,
                onStartPty = { viewModel.startPtySession(listOf("--help")) },
                onSendInput = {
                    if (inputCommand.isNotBlank()) {
                        viewModel.sendPtyInput(inputCommand)
                        inputCommand = ""
                    }
                },
                onInterrupt = { viewModel.sendPtyInterrupt() },
                onTerminate = { viewModel.terminatePty() },
                onCopy = { text -> viewModel.copyToClipboard(text, "PTY Log") },
                inputCommand = inputCommand,
                onInputChanged = { inputCommand = it }
            )
        }
    }
}

@Composable
fun DiagnosticsCard(diagnostics: DiagnosticsInfo) {
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "System Diagnostics",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (diagnostics.isSupported) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    }
                ) {
                    Text(
                        text = if (diagnostics.isSupported) "COMPATIBLE" else "UNSUPPORTED",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (diagnostics.isSupported) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        }
                    )
                }
            }

            DiagnosticRow(label = "Primary ABI", value = diagnostics.primaryAbi, isOk = diagnostics.primaryAbi == "arm64-v8a")
            DiagnosticRow(label = "Kernel Release", value = diagnostics.kernelRelease, isOk = true)
            DiagnosticRow(label = "Virtual Address Width", value = "${diagnostics.vaBits}-bit VA", isOk = true)
            DiagnosticRow(label = "ARMv8.1 LSE Atomics", value = if (diagnostics.hasLseAtomics) "Supported (Direct execution)" else "Missing (QEMU required)", isOk = diagnostics.hasLseAtomics)
            DiagnosticRow(label = "Android SDK", value = "API ${diagnostics.androidSdk}", isOk = diagnostics.androidSdk >= 29)
            DiagnosticRow(label = "PRoot W^X Engine", value = if (diagnostics.isProotAvailable) "Available (nativeLibraryDir)" else "Not Found", isOk = diagnostics.isProotAvailable)
            DiagnosticRow(label = "Alpine Linux Environment", value = if (diagnostics.isAlpineInstalled) "Ready (ARM64 rootfs)" else "Not Installed", isOk = diagnostics.isAlpineInstalled)

            diagnostics.unsupportedReason?.let { reason ->
                Text(
                    text = reason,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

@Composable
fun DiagnosticRow(label: String, value: String, isOk: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(6.dp))
            val isDark = LocalIsDarkTheme.current
            Icon(
                imageVector = if (isOk) Icons.Default.CheckCircle else Icons.Default.Error,
                contentDescription = if (isOk) "Supported" else "Issue detected",
                modifier = Modifier.size(16.dp),
                tint = if (isOk) semanticSuccessColor(isDark) else MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
fun OutputPanel(
    result: CommandResult,
    onCopy: (String) -> Unit
) {
    val rawOutputText = when {
        result.stdout.isNotBlank() -> result.stdout
        result.stderr.isNotBlank() -> result.stderr
        else -> "(No standard output received)"
    }
    val displayOutputText = remember(rawOutputText) {
        stripAnsiSequences(rawOutputText)
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = AgyMotion.cardMorphIntSize())
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "STDOUT / STDERR (${result.durationMs}ms)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "Exit Code: ${result.exitCode}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (result.exitCode == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }

                // Copy Log Button (User Requested)
                FilledTonalButton(
                    onClick = { onCopy(rawOutputText) },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = "Copy Log", style = MaterialTheme.typography.labelSmall)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = displayOutputText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        ),
                        color = if (result.exitCode == 0) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun PtySessionCard(
    uiState: DiagnosticsUiState,
    onStartPty: () -> Unit,
    onSendInput: () -> Unit,
    onInterrupt: () -> Unit,
    onTerminate: () -> Unit,
    onCopy: (String) -> Unit,
    inputCommand: String,
    onInputChanged: (String) -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Phase 2: Interactive PTY Layer",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = if (uiState.isPtyRunning) "PID: ${uiState.ptyPid} (FD: ${uiState.ptyFd}) • RUNNING"
                        else if (uiState.ptyExitCode != null) "Exited with code ${uiState.ptyExitCode}"
                        else "No active PTY session",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (uiState.isPtyRunning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (uiState.isPtyRunning) {
                    FilledTonalButton(
                        onClick = onTerminate,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    ) {
                        Icon(imageVector = Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Kill")
                    }
                }
            }

            if (!uiState.isPtyRunning) {
                Button(
                    onClick = onStartPty,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                    shape = MaterialTheme.shapes.large
                ) {
                    Icon(imageVector = Icons.Default.Terminal, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Spawn PTY Session (agy --help)")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onInterrupt,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Ctrl+C")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inputCommand,
                        onValueChange = onInputChanged,
                        placeholder = { Text("Send stdin command...") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (inputCommand.isNotBlank()) {
                                    onSendInput()
                                }
                            }
                        ),
                        shape = MaterialTheme.shapes.small
                    )
                    Button(
                        onClick = onSendInput,
                        enabled = inputCommand.isNotBlank(),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Send")
                    }
                }
            }

            // Real-time PTY Terminal Window
            if (uiState.ptyOutput.isNotEmpty()) {
                val strippedPtyOutput = remember(uiState.ptyOutput) {
                    stripAnsiSequences(uiState.ptyOutput)
                }
                var isPtyOutputExpanded by rememberSaveable { mutableStateOf(false) }
                val ptyLines = remember(strippedPtyOutput) { strippedPtyOutput.lines() }
                val maxPreviewLines = 24
                val maxPreviewChars = 4000
                val isTruncated = ptyLines.size > maxPreviewLines || strippedPtyOutput.length > maxPreviewChars
                val displayedPtyOutput = remember(strippedPtyOutput, isPtyOutputExpanded, ptyLines) {
                    if (isPtyOutputExpanded || !isTruncated) {
                        strippedPtyOutput
                    } else {
                        val tailLines = if (ptyLines.size > maxPreviewLines) {
                            ptyLines.takeLast(maxPreviewLines).joinToString("\n")
                        } else {
                            strippedPtyOutput
                        }
                        if (tailLines.length > maxPreviewChars) {
                            "…\n" + tailLines.takeLast(maxPreviewChars)
                        } else {
                            tailLines
                        }
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(animationSpec = AgyMotion.cardMorphIntSize())
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "PTY STREAM OUTPUT",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() }
                            )
                            IconButton(onClick = { onCopy(uiState.ptyOutput) }) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy Terminal",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp)
                        ) {
                            SelectionContainer {
                                Text(
                                    text = displayedPtyOutput,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        if (isTruncated) {
                            TextButton(
                                onClick = { isPtyOutputExpanded = !isPtyOutputExpanded },
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(
                                    text = if (isPtyOutputExpanded) {
                                        "Show latest $maxPreviewLines lines"
                                    } else {
                                        "Show full output (${ptyLines.size} lines)"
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
