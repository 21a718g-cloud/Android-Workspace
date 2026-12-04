package com.androidworkspace.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.ToolCall
import org.json.JSONObject
import java.util.Locale

/**
 * Antigravity / Gemini-style compact thought badge for tool executions.
 * Displays "Thought for 3m (Initial find) ⌵" or "Thinking (Initial find)..."
 * instead of bulky command execution boxes, with an expandable inspection drawer.
 */
@Composable
fun ToolCallCard(
    toolCall: ToolCall,
    modifier: Modifier = Modifier
) {
    var isExpanded by rememberSaveable(toolCall.id) { mutableStateOf(false) }

    val bracketText = remember(toolCall.toolName, toolCall.parametersJson) {
        extractBracketText(toolCall.toolName, toolCall.parametersJson)
    }
    val durationText = remember(toolCall.durationSeconds) {
        formatThoughtDuration(toolCall.durationSeconds)
    }

    val thoughtTitle = remember(toolCall.isExecuting, toolCall.isError, durationText, bracketText) {
        when {
            toolCall.isExecuting -> "Thinking ($bracketText)..."
            toolCall.isError -> {
                if (durationText.isNotBlank()) "Thought for $durationText ($bracketText - Failed)"
                else "Thought ($bracketText - Failed)"
            }
            else -> {
                if (durationText.isNotBlank()) "Thought for $durationText ($bracketText)"
                else "Thought ($bracketText)"
            }
        }
    }

    Surface(
        modifier = modifier
            .padding(vertical = 2.dp)
            .animateContentSize(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (toolCall.isError) MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            else if (toolCall.isExecuting) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { isExpanded = !isExpanded }
                    .padding(vertical = 4.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        stateDescription = if (isExpanded) "Expanded" else "Collapsed"
                        contentDescription = "$thoughtTitle, ${if (isExpanded) "collapse" else "expand"}"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Leading status: Spinner if executing, error icon if failed, sparkle if thought/completed
                if (toolCall.isExecuting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else if (toolCall.isError) {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                }

                // Thought label: e.g. "Thought for 3m (Initial find)"
                Text(
                    text = thoughtTitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    fontWeight = if (toolCall.isExecuting) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (toolCall.isExecuting) MaterialTheme.colorScheme.primary
                    else if (toolCall.isError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Expand/Collapse Chevron
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.size(15.dp)
                )
            }

            // Refactored inspection drawer (parameters, output, and command diffs)
            ToolInspectionDrawer(
                toolCall = toolCall,
                isExpanded = isExpanded,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Formats duration in seconds to Antigravity-style representation:
 * >= 60s -> "3m" or "3m 12s"
 * < 60s -> "15s"
 */
fun formatThoughtDuration(seconds: Double): String = ActionResolver.formatDuration(seconds)

/**
 * Extracts clean, human-readable bracket text from tool parameters,
 * prioritizing toolSummary, Description, Role, query, Path basename, or CommandLine.
 */
fun extractBracketText(toolName: String, paramsJson: String): String = ActionResolver.extractBracketText(toolName, paramsJson)

fun humanizeToolName(toolName: String): String = ActionResolver.humanizeToolName(toolName)
