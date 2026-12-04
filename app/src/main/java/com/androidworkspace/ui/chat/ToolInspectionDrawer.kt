package com.androidworkspace.ui.chat

import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.ToolActionType
import com.androidworkspace.model.ToolCall
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.LocalIsDarkTheme
import com.androidworkspace.ui.theme.semanticSuccessColor
import com.androidworkspace.ui.theme.semanticSuccessContainerColor
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Inspection drawer tabs for structured tool inspection.
 */
enum class InspectionTab(val title: String) {
    OUTPUT("Output"),
    DIFF("Diff"),
    PARAMETERS("Parameters")
}

/**
 * Parsed edit_file diff representation.
 */
data class EditFileDiff(
    val path: String,
    val targetLines: List<String>,
    val replacementLines: List<String>
)

/**
 * Expandable inspection drawer for tool parameters, output, and command diffs.
 * Designed for embedding inside ActivityStepper nodes and ToolCallCard items.
 *
 * Features:
 * - Material Design 3 Expressive container tokens & surface styling
 * - Auto-detection of command / edit_file diffs vs execution output
 * - Monospace typography with optional line numbering gutter
 * - Copy action with dual Compose & View haptic feedback and visual confirmation
 * - 48dp minimum touch targets for WCAG 2.1 AA accessibility compliance
 * - Max height clipping with smooth vertical and horizontal scrollbars
 */
@Composable
fun ToolInspectionDrawer(
    toolCall: ToolCall,
    isExpanded: Boolean,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 240.dp
) {
    AnimatedVisibility(
        visible = isExpanded,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier
    ) {
        ToolInspectionDrawerContent(
            toolCall = toolCall,
            maxHeight = maxHeight
        )
    }
}

/**
 * Content body of the inspection drawer, containing tab selector, header actions,
 * and the clipped monospace scrollable viewport.
 */
@Composable
fun ToolInspectionDrawerContent(
    toolCall: ToolCall,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 240.dp
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val hapticFeedback = LocalHapticFeedback.current
    val view = LocalView.current

    // Detect diffs from edit_file parameters or unified diff in output
    val editDiff = remember(toolCall.toolName, toolCall.parametersJson) {
        extractEditDiff(toolCall.toolName, toolCall.parametersJson)
    }
    val hasUnifiedDiff = remember(toolCall.output) {
        isUnifiedDiffOutput(toolCall.output)
    }
    val hasDiff = editDiff != null || hasUnifiedDiff

    // Formatted parameters JSON
    val formattedParams = remember(toolCall.parametersJson) {
        formatJsonParameters(toolCall.parametersJson)
    }

    // Determine available tabs
    val availableTabs = remember(toolCall.output.isNotBlank(), toolCall.parametersJson.isNotBlank(), hasDiff) {
        val tabs = mutableListOf<InspectionTab>()
        if (hasDiff) tabs.add(InspectionTab.DIFF)
        if (toolCall.output.isNotBlank()) tabs.add(InspectionTab.OUTPUT)
        if (toolCall.parametersJson.isNotBlank()) tabs.add(InspectionTab.PARAMETERS)
        if (tabs.isEmpty()) tabs.add(InspectionTab.PARAMETERS)
        tabs
    }

    val defaultTab = when {
        toolCall.isError && toolCall.output.isNotBlank() -> InspectionTab.OUTPUT
        hasDiff -> InspectionTab.DIFF
        toolCall.output.isNotBlank() -> InspectionTab.OUTPUT
        else -> InspectionTab.PARAMETERS
    }

    // Track user-initiated tab switches per toolCall so streaming updates only auto-switch once
    var userSelectedTab by rememberSaveable(toolCall.id) { mutableStateOf(false) }
    var selectedTab by rememberSaveable(toolCall.id) { mutableStateOf(defaultTab) }

    LaunchedEffect(toolCall.id, toolCall.isError, hasDiff, toolCall.output.isNotBlank()) {
        if (!userSelectedTab) {
            selectedTab = defaultTab.takeIf { it in availableTabs } ?: availableTabs.first()
        }
    }

    LaunchedEffect(availableTabs) {
        if (selectedTab !in availableTabs) {
            selectedTab = availableTabs.first()
        }
    }

    // Visual copy feedback state
    var isCopied by remember { mutableStateOf(false) }
    LaunchedEffect(isCopied) {
        if (isCopied) {
            delay(1500)
            isCopied = false
        }
    }

    // Resolve current text to copy
    val contentToCopy = when (selectedTab) {
        InspectionTab.DIFF -> {
            if (editDiff != null) {
                buildString {
                    appendLine("--- a/${editDiff.path}")
                    appendLine("+++ b/${editDiff.path}")
                    editDiff.targetLines.forEach { appendLine("-$it") }
                    editDiff.replacementLines.forEach { appendLine("+$it") }
                }
            } else {
                toolCall.output
            }
        }
        InspectionTab.OUTPUT -> toolCall.output
        InspectionTab.PARAMETERS -> formattedParams.ifBlank { toolCall.parametersJson }
    }

    val verticalScrollState = rememberScrollState()
    val horizontalScrollState = rememberScrollState()

    // Reset scroll positions when tab switches
    LaunchedEffect(selectedTab) {
        verticalScrollState.scrollTo(0)
        horizontalScrollState.scrollTo(0)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .animateContentSize(animationSpec = AgyMotion.cardMorphIntSize()),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header Row: Tabs / Section Title + Copy Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Segmented Tabs or Single Title
                if (availableTabs.size > 1) {
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(end = 4.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        availableTabs.forEach { tab ->
                            val isSelected = tab == selectedTab
                            val tabLabel = when (tab) {
                                InspectionTab.OUTPUT -> if (toolCall.isError) "Error Output" else "Output"
                                InspectionTab.DIFF -> "Diff"
                                InspectionTab.PARAMETERS -> "Parameters"
                            }
                            val tabIcon = when (tab) {
                                InspectionTab.OUTPUT -> Icons.Default.Terminal
                                InspectionTab.DIFF -> Icons.Default.Difference
                                InspectionTab.PARAMETERS -> Icons.Default.Tune
                            }
                            val tabShape = RoundedCornerShape(8.dp)

                            Surface(
                                shape = tabShape,
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(tabShape)
                                    .clickable {
                                        selectedTab = tab
                                        userSelectedTab = true
                                        try {
                                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        } catch (_: Exception) {}
                                    }
                                    .semantics {
                                        role = Role.Tab
                                        selected = isSelected
                                        contentDescription = "$tabLabel tab"
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = tabIcon,
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                        tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = tabLabel,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Single label header
                    val singleLabel = when {
                        toolCall.isError -> "Error Output"
                        availableTabs.firstOrNull() == InspectionTab.DIFF -> "Diff Inspection"
                        availableTabs.firstOrNull() == InspectionTab.OUTPUT -> "Tool Output"
                        else -> "Parameters"
                    }
                    Text(
                        text = singleLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (toolCall.isError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = 4.dp),
                        maxLines = 1
                    )
                }

                // Copy Action Button with 48dp Minimum Touch Target & Haptic Feedback
                IconButton(
                    onClick = {
                        if (contentToCopy.isNotBlank()) {
                            clipboardManager.setText(AnnotatedString(contentToCopy))
                            // Dual haptic feedback: Compose platform + Android View
                            try {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            } catch (_: Exception) {}
                            try {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            } catch (_: Exception) {}

                            val tabName = when (selectedTab) {
                                InspectionTab.DIFF -> "diff"
                                InspectionTab.OUTPUT -> if (toolCall.isError) "error output" else "output"
                                InspectionTab.PARAMETERS -> "parameters"
                            }
                            Toast.makeText(context, "Copied $tabName to clipboard", Toast.LENGTH_SHORT).show()
                            isCopied = true
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = if (isCopied) "Copied to clipboard" else "Copy content to clipboard"
                        }
                ) {
                    Icon(
                        imageVector = if (isCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = null,
                        tint = if (isCopied) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )

            // Viewport Box with Monospace Typography, Max Height, and Custom Scrollbars
            val scrollbarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)

            val density = LocalDensity.current
            var viewportWidthPx by remember { mutableIntStateOf(0) }
            val viewportContentMinWidth = remember(viewportWidthPx, density) {
                if (viewportWidthPx > 0) {
                    with(density) { (viewportWidthPx.toDp() - 16.dp).coerceAtLeast(0.dp) }
                } else {
                    0.dp
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .onSizeChanged { viewportWidthPx = it.width }
                    .clip(RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawInspectionScrollbars(
                            verticalScrollState = verticalScrollState,
                            horizontalScrollState = horizontalScrollState,
                            thumbColor = scrollbarColor
                        )
                        .verticalScroll(verticalScrollState)
                        .horizontalScroll(horizontalScrollState)
                        .padding(8.dp)
                ) {
                    SelectionContainer {
                        when (selectedTab) {
                            InspectionTab.DIFF -> {
                                if (editDiff != null) {
                                    EditFileDiffView(
                                        diff = editDiff,
                                        modifier = Modifier.widthIn(min = viewportContentMinWidth)
                                    )
                                } else {
                                    UnifiedDiffOutputView(
                                        output = toolCall.output,
                                        modifier = Modifier.widthIn(min = viewportContentMinWidth)
                                    )
                                }
                            }
                            InspectionTab.OUTPUT -> {
                                OutputMonospaceView(
                                    output = toolCall.output,
                                    isError = toolCall.isError
                                )
                            }
                            InspectionTab.PARAMETERS -> {
                                ParametersMonospaceView(parametersText = formattedParams)
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_OUTPUT_DISPLAY_LINES = 500
private const val MAX_OUTPUT_LINE_CHARS = 2_000

private data class OutputDisplayData(
    val normalizedOutput: String,
    val lineNumbersText: String,
    val lineCount: Int,
    val isTruncated: Boolean
)

/**
 * Monospace output viewer with line numbering gutter and high contrast text.
 */
@Composable
fun OutputMonospaceView(
    output: String,
    isError: Boolean,
    modifier: Modifier = Modifier
) {
    if (output.isBlank()) {
        Text(
            text = "(No output)",
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(4.dp)
        )
        return
    }

    val displayData = remember(output) {
        val taken = output.lineSequence().take(MAX_OUTPUT_DISPLAY_LINES + 1).toList()
        val truncatedByLines = taken.size > MAX_OUTPUT_DISPLAY_LINES
        val visibleRaw = if (truncatedByLines) taken.take(MAX_OUTPUT_DISPLAY_LINES) else taken
        var truncatedByChars = false
        val visibleLines = visibleRaw.map { line ->
            if (line.length > MAX_OUTPUT_LINE_CHARS) {
                truncatedByChars = true
                "${line.take(MAX_OUTPUT_LINE_CHARS)}…"
            } else {
                line
            }
        }
        OutputDisplayData(
            normalizedOutput = visibleLines.joinToString("\n"),
            lineNumbersText = (1..visibleLines.size).joinToString("\n"),
            lineCount = visibleLines.size,
            isTruncated = truncatedByLines || truncatedByChars
        )
    }
    val textColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val gutterColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier = modifier) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            // Line numbers gutter if multi-line
            if (displayData.lineCount > 1) {
                Text(
                    text = displayData.lineNumbersText,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    color = gutterColor,
                    textAlign = TextAlign.End,
                    softWrap = false,
                    modifier = Modifier.padding(end = 8.dp)
                )
                // Vertical gutter divider
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .padding(vertical = 1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            // Output lines
            Text(
                text = displayData.normalizedOutput,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace,
                color = textColor,
                softWrap = false
            )
        }

        if (displayData.isTruncated) {
            Text(
                text = "… Output truncated (use Copy for full text)",
                fontSize = 10.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = false,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

/**
 * Parameters JSON monospace viewer with clean formatting and indentation.
 */
@Composable
fun ParametersMonospaceView(
    parametersText: String,
    modifier: Modifier = Modifier
) {
    if (parametersText.isBlank()) {
        Text(
            text = "(Empty parameters)",
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(4.dp)
        )
        return
    }

    Text(
        text = parametersText,
        fontSize = 10.5.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
    )
}

/**
 * Structured diff viewer for edit_file operations showing Target (removed) vs Replacement (added).
 */
@Composable
fun EditFileDiffView(
    diff: EditFileDiff,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDarkTheme.current
    val emeraldBg = semanticSuccessContainerColor(isDark).copy(alpha = 0.25f)
    val emeraldText = semanticSuccessColor(isDark)
    val redBg = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
    val redText = MaterialTheme.colorScheme.error

    Column(modifier = modifier.width(IntrinsicSize.Max)) {
        // File path header
        if (diff.path.isNotBlank()) {
            Text(
                text = "File: ${diff.path}",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
                softWrap = false,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }

        // Target lines (Removed)
        diff.targetLines.forEach { line ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(redBg)
                    .padding(horizontal = 4.dp, vertical = 0.5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "- $line",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    color = redText,
                    softWrap = false
                )
            }
        }

        // Replacement lines (Added)
        diff.replacementLines.forEach { line ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(emeraldBg)
                    .padding(horizontal = 4.dp, vertical = 0.5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "+ $line",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    color = emeraldText,
                    softWrap = false
                )
            }
        }
    }
}

private data class UnifiedDiffDisplayData(
    val lines: List<String>,
    val isTruncated: Boolean
)

/**
 * Unified diff viewer rendering diff markers:
 * `--- / +++` (meta), `@@` (chunk header), `-` (removed), `+` (added).
 */
@Composable
fun UnifiedDiffOutputView(
    output: String,
    modifier: Modifier = Modifier
) {
    val displayData = remember(output) {
        val taken = output.lineSequence().take(MAX_OUTPUT_DISPLAY_LINES + 1).toList()
        val truncatedByLines = taken.size > MAX_OUTPUT_DISPLAY_LINES
        val visibleRaw = if (truncatedByLines) taken.take(MAX_OUTPUT_DISPLAY_LINES) else taken
        var truncatedByChars = false
        val visibleLines = visibleRaw.map { line ->
            if (line.length > MAX_OUTPUT_LINE_CHARS) {
                truncatedByChars = true
                "${line.take(MAX_OUTPUT_LINE_CHARS)}…"
            } else {
                line
            }
        }
        UnifiedDiffDisplayData(
            lines = visibleLines,
            isTruncated = truncatedByLines || truncatedByChars
        )
    }
    val isDark = LocalIsDarkTheme.current
    val emeraldBg = semanticSuccessContainerColor(isDark).copy(alpha = 0.25f)
    val emeraldText = semanticSuccessColor(isDark)
    val redBg = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
    val redText = MaterialTheme.colorScheme.error
    val chunkBg = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.25f)
    val chunkText = MaterialTheme.colorScheme.tertiary
    val metaText = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier = modifier.width(IntrinsicSize.Max)) {
        displayData.lines.forEach { line ->
            val isAdd = line.startsWith("+") && !line.startsWith("+++")
            val isRemove = line.startsWith("-") && !line.startsWith("---")
            val isChunk = line.startsWith("@@")
            val isMeta = line.startsWith("---") || line.startsWith("+++") || line.startsWith("diff ")

            val rowBg = when {
                isAdd -> emeraldBg
                isRemove -> redBg
                isChunk -> chunkBg
                else -> Color.Transparent
            }

            val rowTextColor = when {
                isAdd -> emeraldText
                isRemove -> redText
                isChunk -> chunkText
                isMeta -> metaText
                else -> MaterialTheme.colorScheme.onSurface
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(rowBg)
                    .padding(horizontal = 4.dp, vertical = 0.5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = line,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    color = rowTextColor,
                    softWrap = false
                )
            }
        }

        if (displayData.isTruncated) {
            Text(
                text = "… Diff truncated (use Copy for full text)",
                fontSize = 10.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = false,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

/**
 * Custom canvas modifier that draws vertical and horizontal scrollbars
 * when content exceeds the viewport dimensions.
 */
fun Modifier.drawInspectionScrollbars(
    verticalScrollState: ScrollState,
    horizontalScrollState: ScrollState,
    thumbColor: Color,
    thickness: Dp = 3.dp,
    padding: Dp = 2.dp
): Modifier = this.drawWithContent {
    drawContent()

    // Draw vertical scrollbar if content exceeds vertical viewport
    if (verticalScrollState.maxValue > 0) {
        val viewHeight = size.height
        val totalHeight = viewHeight + verticalScrollState.maxValue
        val thumbHeight = (viewHeight / totalHeight * viewHeight).coerceIn(16.dp.toPx(), viewHeight)
        val scrollProgress = verticalScrollState.value.toFloat() / verticalScrollState.maxValue
        val thumbOffsetY = scrollProgress * (viewHeight - thumbHeight)

        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(size.width - thickness.toPx() - padding.toPx(), thumbOffsetY),
            size = Size(thickness.toPx(), thumbHeight),
            cornerRadius = CornerRadius(thickness.toPx() / 2)
        )
    }

    // Draw horizontal scrollbar if content exceeds horizontal viewport
    if (horizontalScrollState.maxValue > 0) {
        val viewWidth = size.width
        val totalWidth = viewWidth + horizontalScrollState.maxValue
        val thumbWidth = (viewWidth / totalWidth * viewWidth).coerceIn(16.dp.toPx(), viewWidth)
        val scrollProgress = horizontalScrollState.value.toFloat() / horizontalScrollState.maxValue
        val thumbOffsetX = scrollProgress * (viewWidth - thumbWidth)

        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(thumbOffsetX, size.height - thickness.toPx() - padding.toPx()),
            size = Size(thumbWidth, thickness.toPx()),
            cornerRadius = CornerRadius(thickness.toPx() / 2)
        )
    }
}

private val DIFF_PATH_KEYS = arrayOf(
    "Path", "path", "TargetFile", "targetFile", "target_file",
    "file_path", "filePath", "file", "filename"
)
private val DIFF_TARGET_KEYS = arrayOf(
    "Target", "target", "TargetContent", "targetContent", "target_content",
    "old_string", "oldString", "old_text", "oldText"
)
private val DIFF_REPLACEMENT_KEYS = arrayOf(
    "Replacement", "replacement", "ReplacementContent", "replacementContent", "replacement_content",
    "new_string", "newString", "new_text", "newText"
)

private fun JSONObject.optNonBlankString(vararg keys: String): String {
    for (key in keys) {
        if (has(key) && !isNull(key)) {
            val value = optString(key, "")
            if (value.isNotBlank()) return value
        }
    }
    return ""
}

/**
 * Safely parses target and replacement fields from edit tool parameter JSON.
 */
fun extractEditDiff(toolName: String, parametersJson: String): EditFileDiff? {
    if (parametersJson.isBlank()) return null
    val isEdit = ActionResolver.resolveActionType(toolName) == ToolActionType.EDIT ||
        ActionResolver.resolveActionType(toolName.trim().lowercase(Locale.US)) == ToolActionType.EDIT
    if (!isEdit) return null

    var path = ""
    var target = ""
    var replacement = ""

    runCatching {
        val obj = JSONObject(parametersJson)
        path = obj.optNonBlankString(*DIFF_PATH_KEYS)
        target = obj.optNonBlankString(*DIFF_TARGET_KEYS)
        replacement = obj.optNonBlankString(*DIFF_REPLACEMENT_KEYS)

        if (target.isBlank() && replacement.isBlank()) {
            val chunks = obj.optJSONArray("ReplacementChunks")
                ?: obj.optJSONArray("replacementChunks")
                ?: obj.optJSONArray("replacement_chunks")
            if (chunks != null && chunks.length() > 0) {
                val targetChunks = mutableListOf<String>()
                val replacementChunks = mutableListOf<String>()
                for (i in 0 until chunks.length()) {
                    val chunk = chunks.optJSONObject(i) ?: continue
                    chunk.optNonBlankString(*DIFF_TARGET_KEYS).takeIf { it.isNotBlank() }?.let(targetChunks::add)
                    chunk.optNonBlankString(*DIFF_REPLACEMENT_KEYS).takeIf { it.isNotBlank() }?.let(replacementChunks::add)
                }
                target = targetChunks.joinToString("\n")
                replacement = replacementChunks.joinToString("\n")
            }
        }
    }

    if (target.isBlank() && replacement.isBlank()) {
        path = ActionResolver.extractJsonStringField(parametersJson, *DIFF_PATH_KEYS) ?: ""
        target = ActionResolver.extractJsonStringField(parametersJson, *DIFF_TARGET_KEYS) ?: ""
        replacement = ActionResolver.extractJsonStringField(parametersJson, *DIFF_REPLACEMENT_KEYS) ?: ""
    }

    return if (target.isNotBlank() || replacement.isNotBlank()) {
        EditFileDiff(
            path = path,
            targetLines = if (target.isNotBlank()) target.lines() else emptyList(),
            replacementLines = if (replacement.isNotBlank()) replacement.lines() else emptyList()
        )
    } else null
}

/**
 * Checks whether an output string conforms to unified diff format.
 */
fun isUnifiedDiffOutput(output: String): Boolean {
    if (output.isBlank()) return false
    val lines = output.lineSequence().take(20)
    var markers = 0
    for (line in lines) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("--- ") || trimmed.startsWith("+++ ") ||
            trimmed.startsWith("@@ ") || trimmed.startsWith("diff --git")
        ) {
            markers++
        }
    }
    return markers >= 2
}

/**
 * Formats JSON parameters with 2-space indentation, falling back to raw text.
 */
fun formatJsonParameters(rawJson: String): String {
    if (rawJson.isBlank()) return ""
    return runCatching {
        val trimmed = rawJson.trim()
        val formatted = when {
            trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
            trimmed.startsWith("[") -> JSONArray(trimmed).toString(2)
            else -> rawJson
        }
        if (!formatted.isNullOrBlank()) formatted else rawJson
    }.getOrNull() ?: rawJson
}
