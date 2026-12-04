package com.androidworkspace.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Error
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.WorkflowPhase
import com.androidworkspace.ui.theme.AgyMotion
import org.json.JSONArray
import org.json.JSONObject

private val VERIFIED_PARALLEL_COUNT_REGEX = Regex(
    """\b(\d+)\s+(?:concurrent|parallel)\s+(?:agents?|workers?|tasks?)\b""",
    RegexOption.IGNORE_CASE
)

/**
 * Visual staged pipeline and parallel fan-out indicator for dynamic Python
 * workflow orchestration (run_workflow tool).
 */
@Composable
fun WorkflowPipelineCard(
    toolCall: ToolCall,
    modifier: Modifier = Modifier
) {
    var isExpanded by rememberSaveable(toolCall.id) { mutableStateOf(false) }

    val details = remember(toolCall.id, toolCall.parametersJson, toolCall.output) {
        parseWorkflowDetails(toolCall.parametersJson, toolCall.output)
    }
    val scriptName = remember(details.scriptPath) {
        ActionResolver.extractFileName(details.scriptPath)
    }
    val durationText = remember(toolCall.durationSeconds) {
        ActionResolver.formatDuration(toolCall.durationSeconds)
    }
    val titleText = details.description.ifBlank { "Dynamic Workflow Pipeline" }
    val statusText = when {
        toolCall.isExecuting -> "Running"
        toolCall.isError -> if (durationText.isNotBlank()) "Failed • $durationText" else "Failed"
        durationText.isNotBlank() -> durationText
        else -> ""
    }
    val borderColor = when {
        toolCall.isError -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
        toolCall.isExecuting -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .animateContentSize(animationSpec = AgyMotion.cardMorphIntSize()),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            // Workflow Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { isExpanded = !isExpanded }
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        stateDescription = if (isExpanded) "Expanded" else "Collapsed"
                        contentDescription = buildString {
                            append(titleText)
                            if (statusText.isNotBlank()) {
                                append(", ")
                                append(statusText)
                            }
                            append(", ")
                            append(if (isExpanded) "collapse" else "expand")
                            append(" workflow details")
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (toolCall.isError && !toolCall.isExecuting) {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.AccountTree,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = if (toolCall.isError && !toolCall.isExecuting) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (toolCall.isExecuting) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                } else if (statusText.isNotBlank()) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        fontWeight = FontWeight.Medium,
                        color = if (toolCall.isError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                val chevronRotation by animateFloatAsState(
                    targetValue = if (isExpanded) 180f else 0f,
                    animationSpec = AgyMotion.buttonSquish(),
                    label = "workflow_chevron"
                )
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(chevronRotation)
                )
            }

            if (scriptName.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Text(
                        text = scriptName,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Verified Staged Phase Progress Bar (only rendered when phases are explicitly provided)
            if (details.phases.isNotEmpty()) {
                val scrollState = rememberScrollState()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(top = 10.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    details.phases.forEachIndexed { index, phase ->
                        PhaseNode(phase = phase, stepIndex = index + 1)
                        if (index < details.phases.size - 1) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }

            // Verified Parallel Task Fan-Out Indicator
            if (details.parallelCount > 1) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = "Parallel execution",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Parallel Fan-Out: ${details.parallelCount} concurrent agents",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Bounded inspection drawer for script output & parameters with Copy/scroll/error styling
            ToolInspectionDrawer(
                toolCall = toolCall,
                isExpanded = isExpanded,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun PhaseNode(
    phase: WorkflowPhase,
    stepIndex: Int
) {
    val bgColor = when {
        phase.isCurrent -> MaterialTheme.colorScheme.primaryContainer
        phase.isCompleted -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainer
    }

    val textColor = when {
        phase.isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
        phase.isCompleted -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = BorderStroke(
            1.dp,
            if (phase.isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (phase.isCompleted) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Completed",
                    tint = textColor,
                    modifier = Modifier.size(11.dp)
                )
            } else if (phase.isCurrent) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                )
            }
            Text(
                text = "${stepIndex}. ${phase.name}",
                fontSize = 11.sp,
                fontWeight = if (phase.isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = textColor
            )
        }
    }
}

data class WorkflowDetails(
    val description: String = "",
    val scriptPath: String = "",
    val parallelCount: Int = 0,
    val phases: List<WorkflowPhase> = emptyList()
)

internal fun parseWorkflowDetails(parametersJson: String, output: String): WorkflowDetails {
    val parsedJson = if (parametersJson.isNotBlank()) {
        runCatching { JSONObject(parametersJson) }.getOrNull()
    } else {
        null
    }

    val desc = parsedJson?.let { json ->
        json.optString("Description").ifEmpty {
            json.optString("description", "")
        }
    }.orEmpty()

    val scriptPath = parsedJson?.let { json ->
        json.optString("ScriptPath").ifEmpty {
            json.optString("scriptPath", "")
        }
    }.orEmpty()

    val outputJson = if (output.trimStart().startsWith("{")) {
        runCatching { JSONObject(output) }.getOrNull()
    } else {
        null
    }

    val phases = extractVerifiedPhases(parsedJson, outputJson)
    val parallelCount = extractVerifiedParallelCount(parsedJson, outputJson, output)

    return WorkflowDetails(
        description = desc,
        scriptPath = scriptPath,
        parallelCount = parallelCount,
        phases = phases
    )
}

private fun extractVerifiedPhases(
    paramsJson: JSONObject?,
    outputJson: JSONObject?
): List<WorkflowPhase> {
    val argsObj = paramsJson?.optJSONObject("Args") ?: paramsJson?.optJSONObject("args")
    val array: JSONArray = outputJson?.optJSONArray("phases")
        ?: outputJson?.optJSONArray("stages")
        ?: paramsJson?.optJSONArray("phases")
        ?: paramsJson?.optJSONArray("stages")
        ?: argsObj?.optJSONArray("phases")
        ?: argsObj?.optJSONArray("stages")
        ?: return emptyList()

    val phases = mutableListOf<WorkflowPhase>()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i)
        if (obj != null) {
            val name = obj.optString("name").ifBlank {
                obj.optString("title").ifBlank { obj.optString("label") }
            }.trim()
            if (name.isNotBlank()) {
                phases.add(
                    WorkflowPhase(
                        name = name,
                        isCurrent = obj.optBoolean("isCurrent", false),
                        isCompleted = obj.optBoolean("isCompleted", false),
                        activeAgents = obj.optInt("activeAgents", 0),
                        totalAgents = obj.optInt("totalAgents", 0)
                    )
                )
            }
        } else {
            val label = array.optString(i).trim()
            if (label.isNotBlank() && label != "null") {
                phases.add(WorkflowPhase(name = label))
            }
        }
    }
    return phases
}

private fun extractVerifiedParallelCount(
    paramsJson: JSONObject?,
    outputJson: JSONObject?,
    rawOutput: String
): Int {
    val argsObj = paramsJson?.optJSONObject("Args") ?: paramsJson?.optJSONObject("args")
    val candidates = listOfNotNull(
        outputJson?.extractPositiveInt("parallelCount", "parallel_count", "agentCount", "agent_count", "workers"),
        paramsJson?.extractPositiveInt("parallelCount", "parallel_count", "agentCount", "agent_count", "workers"),
        argsObj?.extractPositiveInt("parallelCount", "parallel_count", "agentCount", "agent_count", "workers", "n"),
        argsObj?.optJSONArray("tasks")?.length()?.takeIf { it > 1 },
        VERIFIED_PARALLEL_COUNT_REGEX.find(rawOutput)?.groupValues?.getOrNull(1)?.toIntOrNull()
    )
    return candidates.firstOrNull { it > 1 } ?: 0
}

private fun JSONObject.extractPositiveInt(vararg keys: String): Int? {
    for (key in keys) {
        if (has(key)) {
            val value = optInt(key, 0)
            if (value > 0) return value
        }
    }
    return null
}
