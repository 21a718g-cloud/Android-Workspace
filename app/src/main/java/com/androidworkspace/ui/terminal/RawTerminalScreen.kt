package com.androidworkspace.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.androidworkspace.service.AgySessionService
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File

// Modern Terminal Dark Palette (scoped strictly to the inner terminal card)
private val TerminalBackgroundColor = Color(0xFF0D1117)
private val TerminalHeaderColor = Color(0xFF161B22)
private val TerminalBorderColor = Color(0xFF30363D)
private val TerminalTextColor = Color(0xFFE6EDF3)
private val TerminalMutedTextColor = Color(0xFF8B949E)
private val TerminalRunningColor = Color(0xFF3FB950)
private val TerminalExitedColor = Color(0xFFF85149)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawTerminalScreen(
    viewModel: TerminalViewModel,
    modifier: Modifier = Modifier,
    onOpenDrawer: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    val session by viewModel.sessionFlow.collectAsState()
    val isCurrentSessionRunning by viewModel.currentSessionRunningFlow.collectAsState()
    val sessionTitle by viewModel.sessionTitleFlow.collectAsState()
    val isCtrlActive by viewModel.isCtrlActive.collectAsState()
    val isAltActive by viewModel.isAltActive.collectAsState()
    val ctrlState by viewModel.ctrlState.collectAsState()
    val altState by viewModel.altState.collectAsState()
    val fontSizeSp by viewModel.fontSizeSp.collectAsState()
    val sessionType by viewModel.sessionTypeFlow.collectAsState()
    val pendingMultilinePaste by viewModel.pendingMultilinePaste.collectAsState()
    val pendingDirectorySwitch by viewModel.pendingDirectorySwitch.collectAsState()
    val textSizePx = with(density) { fontSizeSp.sp.roundToPx() }

    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }
    var showOptionsMenu by remember { mutableStateOf(false) }
    var showSnippetsMenu by remember { mutableStateOf(false) }
    var showKillConfirmDialog by remember { mutableStateOf(false) }
    var isCopyMode by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val quickSnippets = remember {
        listOf(
            "ls -la",
            "git status",
            "git diff",
            "agy --version",
            "agy changelog",
            "pwd",
            "clear"
        )
    }

    val copyTerminalLog: () -> Unit = {
        val transcript = try {
            session?.emulator?.screen?.transcriptText ?: ""
        } catch (_: Exception) {
            ""
        }

        if (transcript.isBlank()) {
            viewModel.emitFeedback("No terminal output to copy")
        } else {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null) {
                val trimmed = transcript.trimEnd()
                try {
                    val clip = ClipData.newPlainText("Antigravity Terminal Log", trimmed)
                    clipboard.setPrimaryClip(clip)
                    viewModel.emitFeedback("Terminal transcript copied to clipboard")
                } catch (_: Exception) {
                    val maxChars = 80_000
                    val truncated = if (trimmed.length > maxChars) {
                        trimmed.takeLast(maxChars)
                    } else {
                        trimmed
                    }
                    try {
                        val fallbackClip = ClipData.newPlainText("Antigravity Terminal Log", truncated)
                        clipboard.setPrimaryClip(fallbackClip)
                        viewModel.emitFeedback("Copied last ${truncated.length} chars (log truncated)")
                    } catch (_: Exception) {
                        viewModel.emitFeedback("Failed to copy terminal log to clipboard")
                    }
                }
            }
        }
    }

    LaunchedEffect(snackbarHostState) {
        viewModel.feedbackEvents.collect { event ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = event.message,
                actionLabel = event.actionLabel,
                duration = if (event.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed && event.isRestartAction) {
                viewModel.restartSession()
            }
        }
    }

    // Ensure session and foreground service are initiated, and observe screen updates via SharedFlow
    LaunchedEffect(Unit) {
        AgySessionService.startService(context)
        viewModel.getOrCreateSession()
        viewModel.screenUpdates.collect {
            terminalViewRef?.let { view ->
                view.post {
                    view.onScreenUpdated()
                }
            }
        }
    }

    LaunchedEffect(session) {
        isCopyMode = false
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            // --- Top Bar ---
            TopAppBar(
            windowInsets = TopAppBarDefaults.windowInsets.union(
                WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            ),
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                } else if (onOpenDrawer != null) {
                    IconButton(onClick = onOpenDrawer) {
                        Icon(
                            imageVector = Icons.Default.Menu,
                            contentDescription = "Open navigation menu",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            title = {
                Column {
                    Text(
                        text = "Terminal",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (sessionType == TerminalSessionType.ALPINE_SHELL) "Alpine Linux (PRoot)" else "Agya Engine CLI",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            actions = {
                // Quick Snippets Menu
                Box {
                    IconButton(
                        onClick = { showSnippetsMenu = true },
                        enabled = session != null && isCurrentSessionRunning
                    ) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = "Quick snippets",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    DropdownMenu(
                        expanded = showSnippetsMenu,
                        onDismissRequest = { showSnippetsMenu = false }
                    ) {
                        quickSnippets.forEach { snippet ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = snippet,
                                        fontFamily = FontFamily.Monospace
                                    )
                                },
                                onClick = {
                                    showSnippetsMenu = false
                                    viewModel.sendText(snippet)
                                }
                            )
                        }
                    }
                }

                // Overflow Menu
                Box {
                    IconButton(onClick = { showOptionsMenu = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "More terminal actions",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    DropdownMenu(
                        expanded = showOptionsMenu,
                        onDismissRequest = { showOptionsMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Copy Log") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showOptionsMenu = false
                                copyTerminalLog()
                            }
                        )

                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (fontSizeSp < 28) "Increase Font (${fontSizeSp + 1}sp)"
                                    else "Increase Font (${fontSizeSp}sp Max)"
                                )
                            },
                            leadingIcon = { Icon(Icons.Default.TextIncrease, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            enabled = fontSizeSp < 28,
                            onClick = {
                                viewModel.increaseFontSize()
                            }
                        )

                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (fontSizeSp > 8) "Decrease Font (${fontSizeSp - 1}sp)"
                                    else "Decrease Font (${fontSizeSp}sp Min)"
                                )
                            },
                            leadingIcon = { Icon(Icons.Default.TextDecrease, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            enabled = fontSizeSp > 8,
                            onClick = {
                                viewModel.decreaseFontSize()
                            }
                        )

                        DropdownMenuItem(
                            text = { Text("Restart Session") },
                            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showOptionsMenu = false
                                viewModel.restartSession()
                            }
                        )

                        DropdownMenuItem(
                            text = { Text("Terminate Process", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.Close, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) },
                            enabled = isCurrentSessionRunning,
                            onClick = {
                                showOptionsMenu = false
                                showKillConfirmDialog = true
                            }
                        )
                    }
                }
            }
        )
        },
        bottomBar = {
            // --- Bottom Extra Keys Bar with Unified WindowInsets ---
            ExtraKeysToolbar(
                isCtrlActive = isCtrlActive,
                onCtrlToggle = { viewModel.toggleCtrl() },
                onKey = { key -> viewModel.sendSpecialKey(key) },
                onCopyLog = copyTerminalLog,
                onToggleKeyboard = {
                    terminalViewRef?.let { view ->
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        val isImeVisible = ViewCompat.getRootWindowInsets(view)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                        if (isImeVisible) {
                            imm?.hideSoftInputFromWindow(view.windowToken, 0)
                        } else {
                            if (isCopyMode) {
                                view.stopTextSelectionMode()
                                isCopyMode = false
                            }
                            view.requestFocus()
                            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                },
                isAltActive = isAltActive,
                onAltToggle = { viewModel.toggleAlt() },
                onPaste = {
                    if (!viewModel.pasteFromClipboard()) {
                        viewModel.emitFeedback("Clipboard is empty")
                    }
                },
                ctrlState = ctrlState,
                altState = altState,
                enabled = session != null && isCurrentSessionRunning,
                canCopyLog = session != null,
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.ime
                        .union(WindowInsets.navigationBars)
                        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {

        // --- Dedicated One-Tap Session Switcher Row ---
        val isAlpine = sessionType == TerminalSessionType.ALPINE_SHELL
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.navigationBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            SegmentedButton(
                selected = !isAlpine,
                onClick = { viewModel.switchSession(TerminalSessionType.AGY_CLI) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                icon = {
                    SegmentedButtonDefaults.Icon(active = !isAlpine) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = null,
                            modifier = Modifier.size(SegmentedButtonDefaults.IconSize)
                        )
                    }
                },
                label = {
                    Text(
                        text = "Engine",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
            SegmentedButton(
                selected = isAlpine,
                onClick = { viewModel.switchSession(TerminalSessionType.ALPINE_SHELL) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                icon = {
                    SegmentedButtonDefaults.Icon(active = isAlpine) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = null,
                            modifier = Modifier.size(SegmentedButtonDefaults.IconSize)
                        )
                    }
                },
                label = {
                    Text(
                        text = "Alpine",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }

        // --- Modern Terminal Window Container Card ---
        Surface(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.navigationBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 8.dp, vertical = 2.dp),
            shape = MaterialTheme.shapes.large,
            color = TerminalBackgroundColor,
            border = androidx.compose.foundation.BorderStroke(1.dp, TerminalBorderColor)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Window Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(TerminalHeaderColor)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Accessible Running/Exited Status Badge
                    val badgeIconTint = if (isCurrentSessionRunning) {
                        TerminalRunningColor
                    } else {
                        TerminalExitedColor
                    }
                    val badgeContainerColor = badgeIconTint.copy(alpha = 0.22f)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeContainerColor
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (isCurrentSessionRunning) Icons.Rounded.PlayArrow else Icons.Rounded.Stop,
                                contentDescription = null,
                                tint = badgeIconTint,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = if (isCurrentSessionRunning) "Running" else "Exited",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = TerminalTextColor
                            )
                        }
                    }

                    // Window Center Title bound to sessionTitleFlow
                    Text(
                        text = sessionTitle,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        ),
                        color = TerminalTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                    )

                    // Font Size Badge
                    Text(
                        text = "${fontSizeSp}sp",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        color = TerminalMutedTextColor
                    )
                }

                // Copy-Mode Feedback Banner
                if (isCopyMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Copy mode active — drag to select text",
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                terminalViewRef?.stopTextSelectionMode()
                                isCopyMode = false
                            },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        ) {
                            Text(
                                text = "Done",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Inline Restart Banner on Exited Sessions
                if (session != null && !isCurrentSessionRunning) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Session exited. Output preserved.",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { viewModel.restartSession() }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Restart",
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Native Terminal View
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, bottom = 4.dp)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TerminalView(ctx, null).apply {
                                isFocusable = true
                                isFocusableInTouchMode = true
                                setTextSize(textSizePx)
                                tag = textSizePx
                                setTypeface(Typeface.MONOSPACE)

                                session?.let { attachSession(it) }

                                setTerminalViewClient(object : TerminalViewClient {
                                    private var scaleAccumulator = 1.0f

                                    override fun onScale(scale: Float): Float {
                                        scaleAccumulator *= scale
                                        return when {
                                            scaleAccumulator >= 1.15f -> {
                                                viewModel.increaseFontSize()
                                                scaleAccumulator = 1.0f
                                                1.0f
                                            }
                                            scaleAccumulator <= 0.85f -> {
                                                viewModel.decreaseFontSize()
                                                scaleAccumulator = 1.0f
                                                1.0f
                                            }
                                            else -> scale
                                        }
                                    }

                                    override fun onSingleTapUp(e: MotionEvent) {
                                        requestFocus()
                                        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                        imm?.showSoftInput(this@apply, InputMethodManager.SHOW_IMPLICIT)
                                    }

                                    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
                                    override fun shouldEnforceCharBasedInput(): Boolean = true
                                    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
                                    override fun isTerminalViewSelected(): Boolean = true
                                    override fun copyModeChanged(copyMode: Boolean) {
                                        isCopyMode = copyMode
                                    }
                                    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
                                        if (!KeyEvent.isModifierKey(keyCode)) {
                                            post {
                                                viewModel.unlatchCtrl()
                                                viewModel.unlatchAlt()
                                            }
                                        }
                                        return false
                                    }
                                    override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
                                    override fun onLongPress(event: MotionEvent): Boolean = false

                                    override fun readControlKey(): Boolean =
                                        viewModel.ctrlState.value != ModifierState.OFF

                                    override fun readAltKey(): Boolean =
                                        viewModel.altState.value != ModifierState.OFF
                                    override fun readShiftKey(): Boolean = false
                                    override fun readFnKey(): Boolean = false
                                    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
                                        viewModel.unlatchCtrl()
                                        viewModel.unlatchAlt()
                                        return false
                                    }
                                    override fun onEmulatorSet() {}
                                    override fun logError(tag: String, message: String) {}
                                    override fun logWarn(tag: String, message: String) {}
                                    override fun logInfo(tag: String, message: String) {}
                                    override fun logDebug(tag: String, message: String) {}
                                    override fun logVerbose(tag: String, message: String) {}
                                    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
                                    override fun logStackTrace(tag: String, e: Exception) {}
                                })

                                terminalViewRef = this
                                post {
                                    requestFocus()
                                    onScreenUpdated()
                                }
                            }
                        },
                        update = { view ->
                            if (view.tag != textSizePx) {
                                view.setTextSize(textSizePx)
                                view.tag = textSizePx
                            }
                            session?.let { activeSess ->
                                if (view.currentSession != activeSess) {
                                    view.stopTextSelectionMode()
                                    view.attachSession(activeSess)
                                    view.post { view.onScreenUpdated() }
                                }
                            }
                        },
                        onRelease = { view ->
                            if (terminalViewRef === view) {
                                terminalViewRef = null
                            }
                        }
                    )
                }
            }
        }
        }
    }

    if (pendingMultilinePaste != null) {
        val pastePreview = pendingMultilinePaste.orEmpty().let { text ->
            if (text.length > 200) "${text.take(200)}…" else text
        }
        AlertDialog(
            onDismissRequest = { viewModel.dismissMultilinePaste() },
            title = { Text("Paste Multi-line Text?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The clipboard contains newlines, which may execute commands immediately in the shell:")
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = pastePreview,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmMultilinePaste(flattenNewlines = false) }) {
                    Text("Paste Anyway", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { viewModel.dismissMultilinePaste() }) {
                        Text("Cancel")
                    }
                    TextButton(onClick = { viewModel.confirmMultilinePaste(flattenNewlines = true) }) {
                        Text("Single Line")
                    }
                }
            }
        )
    }

    if (showKillConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showKillConfirmDialog = false },
            title = { Text("Terminate Session?") },
            text = {
                Text(
                    "This will stop the running ${if (sessionType == TerminalSessionType.ALPINE_SHELL) "Alpine Linux" else "Agya Engine"} process."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showKillConfirmDialog = false
                        viewModel.killSession()
                    }
                ) {
                    Text("Terminate", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showKillConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingDirectorySwitch?.let { targetPath ->
        val folderName = remember(targetPath) {
            File(targetPath).name.ifBlank { targetPath }
        }
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingDirectorySwitch() },
            title = { Text("Restart terminal in $folderName?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("An active terminal session is currently running. Restart it in this directory?")
                    Text(
                        text = targetPath,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmOpenInDirectory() }) {
                    Text("Restart")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissPendingDirectorySwitch() }) {
                    Text("Keep Current")
                }
            }
        )
    }
}
