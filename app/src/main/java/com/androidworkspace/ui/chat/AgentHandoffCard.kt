package com.androidworkspace.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.ToolCall
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.LocalReducedMotion
import org.json.JSONObject

/**
 * Visual card representing an autonomous agent handoff or subagent delegation
 * in multi-agent swarms and workflow pipelines.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentHandoffCard(
    toolCall: ToolCall,
    modifier: Modifier = Modifier,
    onOpenTranscript: ((workerName: String, logUri: String) -> Unit)? = null
) {
    val details = remember(toolCall.parametersJson, toolCall.toolName) {
        parseHandoffDetails(toolCall.toolName, toolCall.parametersJson)
    }
    val canOpenTranscript = details.logUri.isNotBlank() && onOpenTranscript != null

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (canOpenTranscript) {
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Tap to view transcript"
                        ) {
                            onOpenTranscript?.invoke(details.target, details.logUri)
                        }
                } else {
                    Modifier
                }
            )
            .animateContentSize(AgyMotion.cardMorphIntSize()),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (toolCall.isError) MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            else if (toolCall.isExecuting) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            val statusText = when {
                toolCall.isExecuting -> "in progress"
                toolCall.isError -> "failed"
                !details.isLifecycleAction -> "completed"
                else -> ""
            }
            val headerDescription = buildString {
                if (details.isLifecycleAction) {
                    val actionPhrase = when {
                        details.target.startsWith("swarm (") -> "swarm action ${details.actionLabel}"
                        details.target == details.actionLabel -> "managed subagents: ${details.actionLabel}"
                        details.actionLabel.isNotBlank() -> "${details.actionLabel} ${details.target}"
                        else -> details.target
                    }
                    append("@${details.sender} $actionPhrase")
                } else {
                    append("@${details.sender} delegated to @${details.target}")
                }
                if (statusText.isNotEmpty()) append(", $statusText")
            }

            // Handoff Header Row: Sender ➔ Target
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentDescription = headerDescription
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Sender Chip
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Hub,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "@${details.sender}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Directional Arrow with pulse animation during active handoff
                    val reducedMotion = LocalReducedMotion.current
                    if (toolCall.isExecuting && !reducedMotion) {
                        val infiniteTransition = rememberInfiniteTransition(label = "handoff_arrow_pulse")
                        val arrowAlpha by infiniteTransition.animateFloat(
                            initialValue = 0.35f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(700, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "arrow_alpha"
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(15.dp)
                                .graphicsLayer { alpha = arrowAlpha }
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = if (toolCall.isExecuting) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(if (toolCall.isExecuting) 15.dp else 14.dp)
                        )
                    }

                    // Target Agent Chip
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SmartToy,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = if (details.isLifecycleAction) details.target else "@${details.target}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Execution Status Icon
                when {
                    toolCall.isExecuting -> {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier
                                .size(14.dp)
                                .semantics { contentDescription = "Delegating" }
                        )
                    }
                    toolCall.isError -> {
                        Icon(
                            imageVector = Icons.Default.Error,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    !details.isLifecycleAction -> {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Role & Workspace Meta Badges
            val hasMetaBadges = details.actionLabel.isNotBlank() ||
                details.role.isNotBlank() ||
                details.modelTier.isNotBlank() ||
                (details.workspaceMode.isNotBlank() && details.workspaceMode != "inherit") ||
                details.convId.isNotBlank() ||
                details.logUri.isNotBlank()

            if (hasMetaBadges) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (details.actionLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = details.actionLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (details.role.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest
                        ) {
                            Text(
                                text = details.role,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (details.modelTier.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = details.modelTier,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (details.workspaceMode.isNotBlank() && details.workspaceMode != "inherit") {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = "workspace: ${details.workspaceMode}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (details.convId.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = "id: ${details.convId.take(8)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (details.logUri.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = "transcript",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            // Assignment Brief Preview (in subtle blockquote)
            if (details.brief.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Text(
                        text = if (details.isLifecycleAction) details.brief else "\"${details.brief}\"",
                        fontSize = 12.sp,
                        fontStyle = if (details.isLifecycleAction) FontStyle.Normal else FontStyle.Italic,
                        lineHeight = 16.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            if (canOpenTranscript) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Tap to view transcript",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}

/**
 * Parsed handoff metadata for display.
 */
data class HandoffDetails(
    val sender: String = "coordinator",
    val target: String = "worker",
    val role: String = "",
    val brief: String = "",
    val modelTier: String = "",
    val workspaceMode: String = "inherit",
    val convId: String = "",
    val logUri: String = "",
    val isLifecycleAction: Boolean = false,
    val actionLabel: String = ""
)

private fun JSONObject.optNonNullString(key: String, fallback: String = ""): String {
    if (isNull(key)) return fallback
    val value = optString(key, "")
    return if (value.isEmpty() || value == "null") fallback else value
}

private fun parseHandoffDetails(toolName: String, parametersJson: String): HandoffDetails {
    val cleanTool = toolName.removePrefix("default_api:").removePrefix("tools:").lowercase()
    if (parametersJson.isBlank()) return HandoffDetails(target = cleanTool)

    return try {
        val json = JSONObject(parametersJson)
        val action = json.optNonNullString("action").ifEmpty {
            json.optNonNullString("Action")
        }.trim()
        val actionLower = action.lowercase()

        val sender = json.optNonNullString("sender").ifEmpty {
            json.optNonNullString("Sender", "coordinator")
        }.trim().removePrefix("@").ifEmpty { "coordinator" }
        val model = json.optNonNullString("model").ifEmpty {
            json.optNonNullString("Model")
        }
        val ws = json.optNonNullString("workspace").ifEmpty {
            json.optNonNullString("Workspace", "inherit")
        }
        val convId = json.optNonNullString("conversation_id")
        val logUri = json.optNonNullString("log_uri")

        if (cleanTool == "swarm" && actionLower in setOf("status", "models", "kill", "title", "model")) {
            val workerName = json.optNonNullString("name").ifEmpty { json.optNonNullString("Name") }
                .trim().removePrefix("@")
            val titleText = json.optNonNullString("title")
            val targetLabel = when {
                workerName.isNotBlank() -> workerName
                else -> "swarm ($actionLower)"
            }
            return HandoffDetails(
                sender = sender,
                target = targetLabel,
                brief = titleText,
                modelTier = model,
                workspaceMode = ws,
                convId = convId,
                logUri = logUri,
                isLifecycleAction = true,
                actionLabel = actionLower
            )
        }

        if (cleanTool == "manage_subagents") {
            val convIdsArray = json.optJSONArray("ConversationIds")
                ?: json.optJSONArray("conversationIds")
                ?: json.optJSONArray("conversation_ids")
            val convIds = convIdsArray?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    if (arr.isNull(idx)) null
                    else arr.optString(idx).takeIf { id -> id.isNotBlank() && id != "null" }
                }
            }.orEmpty()
            val targetLabel = actionLower.ifEmpty { "subagents" }
            val briefText = if (convIds.isNotEmpty()) convIds.joinToString(", ") { it.take(8) } else ""
            return HandoffDetails(
                sender = sender,
                target = targetLabel,
                brief = briefText,
                modelTier = model,
                workspaceMode = ws,
                convId = convIds.firstOrNull()?.takeIf { it.isNotBlank() } ?: convId,
                logUri = logUri,
                isLifecycleAction = true,
                actionLabel = actionLower.ifEmpty { "manage" }
            )
        }

        if (cleanTool == "define_subagent") {
            val name = json.optNonNullString("Name").ifEmpty { json.optNonNullString("name", "subagent") }
                .trim().removePrefix("@").ifEmpty { "subagent" }
            val desc = json.optNonNullString("Description").ifEmpty { json.optNonNullString("description") }
            return HandoffDetails(
                sender = sender,
                target = name,
                role = desc,
                modelTier = model,
                workspaceMode = ws,
                convId = convId,
                logUri = logUri,
                actionLabel = "define"
            )
        }

        val name = json.optNonNullString("name").ifEmpty {
            json.optNonNullString("TypeName").ifEmpty {
                json.optNonNullString("Name").ifEmpty {
                    json.optNonNullString("Recipient").ifEmpty {
                        json.optNonNullString("recipient", "worker")
                    }
                }
            }
        }.trim().removePrefix("@")
        val role = json.optNonNullString("Role").ifEmpty {
            json.optNonNullString("role").ifEmpty {
                json.optNonNullString("Description").ifEmpty {
                    json.optNonNullString("description")
                }
            }
        }.trim()
        val usedRoleAsTarget = (name == "self" || name.isBlank()) && role.isNotBlank()
        val target = if (usedRoleAsTarget) role.removePrefix("@") else name.ifEmpty { "worker" }
        val brief = json.optNonNullString("brief").ifEmpty {
            json.optNonNullString("Prompt").ifEmpty {
                json.optNonNullString("prompt").ifEmpty {
                    json.optNonNullString("initial_prompt").ifEmpty {
                        json.optNonNullString("Message").ifEmpty {
                            json.optNonNullString("message").ifEmpty {
                                json.optNonNullString("text")
                            }
                        }
                    }
                }
            }
        }

        HandoffDetails(
            sender = sender,
            target = target,
            role = if (usedRoleAsTarget) "" else role,
            brief = brief,
            modelTier = model,
            workspaceMode = ws,
            convId = convId,
            logUri = logUri,
            actionLabel = actionLower
        )
    } catch (_: Exception) {
        HandoffDetails(target = cleanTool)
    }
}
