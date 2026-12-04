package com.androidworkspace.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.androidworkspace.model.ResolvedAction
import com.androidworkspace.model.ToolActionType
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.ToolCluster
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.LocalReducedMotion

/**
 * Connected Activity Stepper: Renders sequential tool executions within an agent turn
 * as a sleek, progressive vertical timeline.
 *
 * Features:
 * - Material Design 3 Expressive styling (surfaceContainer cluster, 16dp rounded corners)
 * - Seamless connected vertical track line (2dp) connecting step node badges
 * - Pulsing status indicator for executing actions
 * - Secondary container checkmarks for completed actions
 * - Error badges with clear diagnostic cues for failed actions
 * - Distinct MD3 iconography & humanized verbs per action type
 * - Expandable inspection drawer (ToolInspectionDrawer) for parameters, output, and diffs
 * - Full WCAG 2.1 AA accessibility compliance (48dp touch targets, TalkBack semantics)
 * - Granular recomposition optimization with derivedStateOf and keys
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityStepper(
    cluster: ToolCluster,
    modifier: Modifier = Modifier
) {
    if (cluster.toolCalls.isEmpty()) return

    // Closed by default to eliminate action box spam in the timeline.
    // Expands only when explicitly tapped by the user.
    var isClusterExpanded by rememberSaveable(cluster.id) {
        mutableStateOf(false)
    }

    // Set of individual expanded step IDs (closed by default; never auto-expands on execution)
    var expandedStepIds by rememberSaveable(cluster.id) { mutableStateOf(emptyList<String>()) }

    val executingStep = remember(cluster.toolCalls, cluster.isExecuting) {
        if (cluster.isExecuting) cluster.toolCalls.findLast { it.isExecuting } else null
    }

    val executingHeadline = remember(executingStep) {
        executingStep?.let { ActionResolver.resolve(it).headline } ?: "Running action..."
    }

    val actionCountText = remember(cluster.count) {
        if (cluster.count == 1) "1 Action" else "${cluster.count} Actions"
    }

    val durationText = remember(cluster.isExecuting, cluster.totalDurationSeconds) {
        if (cluster.isExecuting) "Running..."
        else ActionResolver.formatDuration(cluster.totalDurationSeconds)
    }

    val headerTitle = remember(cluster.isExecuting, executingHeadline, actionCountText, durationText, cluster.count) {
        if (cluster.isExecuting) {
            "⚡ $executingHeadline (${cluster.count} actions)"
        } else if (durationText.isNotBlank()) {
            "$actionCountText ($durationText)"
        } else {
            actionCountText
        }
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (isClusterExpanded) 180f else 0f,
        animationSpec = AgyMotion.buttonSquish(),
        label = "cluster_chevron_rotation"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .animateContentSize(animationSpec = AgyMotion.cardMorphIntSize()),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (cluster.hasError) MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
            else if (cluster.isExecuting) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val headerShape = if (isClusterExpanded) RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
            else RoundedCornerShape(14.dp)

            // Cluster Header Bar (Compact 44dp clickable pill)
            Surface(
                shape = headerShape,
                color = if (cluster.isExecuting) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(headerShape)
                        .clickable { isClusterExpanded = !isClusterExpanded }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            stateDescription = if (isClusterExpanded) "Expanded" else "Collapsed"
                            contentDescription = "$headerTitle, double tap to ${if (isClusterExpanded) "collapse" else "expand"}"
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Leading status indicator
                        if (cluster.isExecuting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else if (cluster.hasError) {
                            Icon(
                                imageVector = Icons.Default.Error,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(15.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        // Header title & count (+ flush failed badge within full remaining width)
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = headerTitle,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )

                            // Failed badge if errors occurred (only displayed once cluster has settled)
                            if (!cluster.isExecuting && cluster.hasError && cluster.errorCount > 0) {
                                Text(
                                    text = "• ${cluster.errorCount} failed",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }

                        // Expand / Collapse Chevron
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            modifier = Modifier
                                .size(18.dp)
                                .rotate(chevronRotation)
                        )
                    }

                    // Compact breakdown chips when cluster has multiple actions
                    if (cluster.count >= 2) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (cluster.commandCount > 0) {
                                ActionCountBadge(icon = Icons.Default.Terminal, count = cluster.commandCount, label = "Ran")
                            }
                            if (cluster.readCount > 0) {
                                ActionCountBadge(icon = Icons.AutoMirrored.Filled.MenuBook, count = cluster.readCount, label = "Read")
                            }
                            if (cluster.editCount > 0) {
                                ActionCountBadge(icon = Icons.Default.Edit, count = cluster.editCount, label = "Edited")
                            }
                            if (cluster.writeCount > 0) {
                                ActionCountBadge(icon = Icons.Default.PostAdd, count = cluster.writeCount, label = "Wrote")
                            }
                            if (cluster.searchCount > 0) {
                                ActionCountBadge(icon = Icons.Default.Search, count = cluster.searchCount, label = "Searched")
                            }
                            if (cluster.subagentCount > 0) {
                                ActionCountBadge(icon = Icons.Default.SmartToy, count = cluster.subagentCount, label = "Delegated")
                            }
                        }
                    }
                }
            }

            // Timeline Items
            AnimatedVisibility(
                visible = isClusterExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 8.dp)
                ) {
                    val stepCount = cluster.toolCalls.size
                    cluster.toolCalls.forEachIndexed { index, toolCall ->
                        key(toolCall.id) {
                            val stepId = toolCall.id
                            val isStepExpanded = expandedStepIds.contains(stepId)
                            val onToggle: () -> Unit = remember(stepId) {
                                {
                                    expandedStepIds = if (expandedStepIds.contains(stepId)) {
                                        expandedStepIds - stepId
                                    } else {
                                        expandedStepIds + stepId
                                    }
                                }
                            }
                            ActivityStepRow(
                                toolCall = toolCall,
                                stepNumber = index + 1,
                                isFirst = index == 0,
                                isLast = index == stepCount - 1,
                                isExpanded = isStepExpanded,
                                onToggleExpand = onToggle
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Overload for list of ToolCalls, grouping them into a ToolCluster.
 */
@Composable
fun ActivityStepper(
    toolCalls: List<ToolCall>,
    modifier: Modifier = Modifier,
    isExecuting: Boolean = false
) {
    val cluster = remember(toolCalls, isExecuting) {
        val clusters = ActionResolver.clusterAdjacentToolCalls(toolCalls)
        if (clusters.isNotEmpty()) {
            clusters.first().copy(isExecuting = isExecuting || toolCalls.any { it.isExecuting })
        } else {
            ToolCluster(toolCalls = toolCalls, isExecuting = isExecuting)
        }
    }
    ActivityStepper(cluster = cluster, modifier = modifier)
}

/**
 * Convenience overload for a single ToolCall item.
 */
@Composable
fun ActivityStepper(
    toolCall: ToolCall,
    modifier: Modifier = Modifier
) {
    ActivityStepper(
        toolCalls = remember(toolCall) { listOf(toolCall) },
        modifier = modifier,
        isExecuting = toolCall.isExecuting
    )
}

/**
 * ActionStepper aliases for ActivityStepper.
 */
@Composable
fun ActionStepper(
    cluster: ToolCluster,
    modifier: Modifier = Modifier
) = ActivityStepper(cluster = cluster, modifier = modifier)

@Composable
fun ActionStepper(
    toolCalls: List<ToolCall>,
    modifier: Modifier = Modifier,
    isExecuting: Boolean = false
) = ActivityStepper(toolCalls = toolCalls, modifier = modifier, isExecuting = isExecuting)

@Composable
fun ActionStepper(
    toolCall: ToolCall,
    modifier: Modifier = Modifier
) = ActivityStepper(toolCall = toolCall, modifier = modifier)

/**
 * Individual step item along the connected vertical timeline.
 */
@Composable
fun ActivityStepRow(
    toolCall: ToolCall,
    stepNumber: Int,
    isFirst: Boolean,
    isLast: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val resolvedAction = remember(
        toolCall.toolName,
        toolCall.parametersJson,
        toolCall.isExecuting,
        toolCall.isError,
        toolCall.durationSeconds
    ) {
        ActionResolver.resolve(toolCall)
    }

    val stepBgColor = when {
        toolCall.isExecuting -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.12f)
        toolCall.isError -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.16f)
        else -> Color.Transparent
    }

    val primaryTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
    val idleTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(8.dp))
            .background(stepBgColor)
            .padding(horizontal = 6.dp)
    ) {
        // Left Column: Connected Vertical Track + Node Badge
        Box(
            modifier = Modifier
                .width(36.dp)
                .fillMaxHeight()
                .drawBehind {
                    val centerX = size.width / 2f
                    val strokeWidthPx = 2.dp.toPx()
                    val trackColor = if (toolCall.isExecuting) primaryTrackColor else idleTrackColor
                    val nodeCenterY = 24.dp.toPx()
                    val nodeRadius = 12.dp.toPx()

                    if (!isFirst) {
                        drawLine(
                            color = trackColor,
                            start = Offset(centerX, 0f),
                            end = Offset(centerX, nodeCenterY - nodeRadius),
                            strokeWidth = strokeWidthPx
                        )
                    }
                    if (!isLast) {
                        drawLine(
                            color = trackColor,
                            start = Offset(centerX, nodeCenterY + nodeRadius),
                            end = Offset(centerX, size.height),
                            strokeWidth = strokeWidthPx
                        )
                    }
                }
                .padding(top = 12.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            StepNodeBadge(
                isExecuting = toolCall.isExecuting,
                isError = toolCall.isError,
                stepNumber = stepNumber
            )
        }

        // Right Column: Step Header & Collapsible Drawer
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 4.dp)
        ) {
            // Interactive Step Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleExpand)
                    .padding(vertical = 10.dp, horizontal = 4.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        stateDescription = if (isExpanded) "Expanded" else "Collapsed"
                        contentDescription = "Step $stepNumber: ${resolvedAction.headline}"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Action Icon
                val actionIcon = resolveActionIcon(resolvedAction.type)
                val iconTint = when {
                    toolCall.isExecuting -> MaterialTheme.colorScheme.primary
                    toolCall.isError -> MaterialTheme.colorScheme.error
                    else -> resolveActionIconTint(resolvedAction.type)
                }
                Icon(
                    imageVector = actionIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp)
                )

                // Verb
                Text(
                    text = resolvedAction.verb,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        toolCall.isExecuting -> MaterialTheme.colorScheme.primary
                        toolCall.isError -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                )

                // Target
                if (resolvedAction.target.isNotBlank()) {
                    Text(
                        text = resolvedAction.target,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }

                // Status or duration
                val statusText = when {
                    toolCall.isExecuting -> "Running..."
                    toolCall.isError -> if (resolvedAction.durationText.isNotBlank()) "Failed (${resolvedAction.durationText})" else "Failed"
                    else -> resolvedAction.durationText
                }
                val statusColor = when {
                    toolCall.isExecuting -> MaterialTheme.colorScheme.primary
                    toolCall.isError -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                if (statusText.isNotBlank()) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        fontWeight = FontWeight.Medium,
                        color = statusColor
                    )
                }

                // Step Chevron
                val stepChevronRotation by animateFloatAsState(
                    targetValue = if (isExpanded) 180f else 0f,
                    animationSpec = AgyMotion.buttonSquish(),
                    label = "step_chevron_$stepNumber"
                )
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(stepChevronRotation)
                )
            }

            // Embedded Inspection Drawer
            ToolInspectionDrawer(
                toolCall = toolCall,
                isExpanded = isExpanded,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            )
        }
    }
}

/**
 * Node Badge for timeline steps.
 */
@Composable
fun StepNodeBadge(
    isExecuting: Boolean,
    isError: Boolean,
    stepNumber: Int,
    modifier: Modifier = Modifier
) {
    when {
        isExecuting -> {
            val reducedMotion = LocalReducedMotion.current
            val pulseAlphaState = if (reducedMotion) {
                null
            } else {
                val infiniteTransition = rememberInfiniteTransition(label = "pulse_transition_$stepNumber")
                infiniteTransition.animateFloat(
                    initialValue = 0.45f,
                    targetValue = 0.95f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(900, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "pulse_alpha"
                )
            }
            val containerColor = MaterialTheme.colorScheme.primaryContainer
            Surface(
                shape = CircleShape,
                color = Color.Transparent,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                modifier = modifier.size(24.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.drawBehind {
                        drawCircle(
                            color = containerColor,
                            alpha = pulseAlphaState?.value ?: 0.75f
                        )
                    }
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        isError -> {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                modifier = modifier.size(24.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = "Failed",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        else -> {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
                modifier = modifier.size(24.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Completed",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

/**
 * Maps ToolActionType to corresponding Material Icons Extended image vectors.
 */
fun resolveActionIcon(type: ToolActionType): ImageVector = when (type) {
    ToolActionType.READ -> Icons.AutoMirrored.Filled.MenuBook
    ToolActionType.EDIT -> Icons.Default.Edit
    ToolActionType.WRITE -> Icons.Default.PostAdd
    ToolActionType.COMMAND -> Icons.Default.Terminal
    ToolActionType.SEARCH -> Icons.Default.Search
    ToolActionType.SUBAGENT -> Icons.Default.SmartToy
    ToolActionType.GENERIC -> Icons.Default.AutoAwesome
}

/**
 * Returns the recommended MD3 accent tint for an action category.
 */
@Composable
fun resolveActionIconTint(type: ToolActionType): Color = when (type) {
    ToolActionType.READ -> MaterialTheme.colorScheme.primary
    ToolActionType.EDIT -> MaterialTheme.colorScheme.tertiary
    ToolActionType.WRITE -> MaterialTheme.colorScheme.secondary
    ToolActionType.COMMAND -> MaterialTheme.colorScheme.primary
    ToolActionType.SEARCH -> MaterialTheme.colorScheme.primary
    ToolActionType.SUBAGENT -> MaterialTheme.colorScheme.tertiary
    ToolActionType.GENERIC -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * Compact tonal pill showing category icon, count, and action verb.
 */
@Composable
fun ActionCountBadge(
    icon: ImageVector,
    count: Int,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.8f),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(11.dp)
            )
            Text(
                text = "$count $label",
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
