package com.androidworkspace.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.SwarmSession
import com.androidworkspace.model.SwarmWorkerState
import com.androidworkspace.ui.theme.LocalReducedMotion

/**
 * Floating status pill indicating active background swarm / multi-agent tasks,
 * featuring live radar pulsing and direct one-tap opening to the Swarm Board sheet.
 */
@Composable
fun SwarmActivityPill(
    swarmSession: SwarmSession,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasSwarmContent = swarmSession.isActive ||
        swarmSession.activeWorkerCount > 0 ||
        swarmSession.workers.isNotEmpty() ||
        swarmSession.board.isNotEmpty()

    AnimatedVisibility(
        visible = hasSwarmContent,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier
    ) {
        val activeCount = swarmSession.activeWorkerCount
        val waitingCount = swarmSession.workers.count { it.state == SwarmWorkerState.WAITING }
        val completedCount = swarmSession.workers.count { it.state == SwarmWorkerState.COMPLETED }
        val failedCount = swarmSession.workers.count { it.state == SwarmWorkerState.FAILED }
        val stoppedCount = swarmSession.workers.count {
            it.state == SwarmWorkerState.STOPPED || it.state == SwarmWorkerState.KILLED
        }
        val boardCount = swarmSession.board.size

        val baseLabel = when {
            activeCount > 0 -> if (activeCount == 1) "Swarm: 1 agent active" else "Swarm: $activeCount agents active"
            waitingCount > 0 -> if (waitingCount == 1) "Swarm: 1 agent waiting" else "Swarm: $waitingCount agents waiting"
            failedCount > 0 && completedCount == 0 -> if (failedCount == 1) "Swarm: 1 agent failed" else "Swarm: $failedCount agents failed"
            completedCount > 0 -> {
                if (failedCount > 0) "Swarm: $completedCount done, $failedCount failed"
                else if (completedCount == 1) "Swarm: 1 agent finished"
                else "Swarm: $completedCount agents finished"
            }
            stoppedCount > 0 -> if (stoppedCount == 1) "Swarm: 1 agent stopped" else "Swarm: $stoppedCount agents stopped"
            boardCount > 0 -> if (boardCount == 1) "Swarm Board: 1 post" else "Swarm Board: $boardCount posts"
            else -> "Swarm ready"
        }

        val fullLabel = if (boardCount > 0 && swarmSession.workers.isNotEmpty()) {
            "$baseLabel • $boardCount board"
        } else {
            baseLabel
        }

        val dotColor = when {
            activeCount > 0 -> MaterialTheme.colorScheme.secondary
            failedCount > 0 -> MaterialTheme.colorScheme.error
            waitingCount > 0 -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        }

        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp,
            border = BorderStroke(
                1.dp,
                if (failedCount > 0 && activeCount == 0) MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            ),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .defaultMinSize(minHeight = 36.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$fullLabel. Open team roster and shared board."
                }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (activeCount > 0 && !LocalReducedMotion.current) {
                    // Pulsing radar dot only while agents are actively working
                    val infiniteTransition = rememberInfiniteTransition(label = "swarm_pill_pulse")
                    val pulseAlpha by infiniteTransition.animateFloat(
                        initialValue = 0.35f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(800, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "pulse_alpha"
                    )
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .graphicsLayer { alpha = pulseAlpha }
                            .background(dotColor, CircleShape)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(dotColor, CircleShape)
                    )
                }

                Icon(
                    imageVector = Icons.Default.Groups,
                    contentDescription = null,
                    tint = if (failedCount > 0 && activeCount == 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp)
                )

                Text(
                    text = fullLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
