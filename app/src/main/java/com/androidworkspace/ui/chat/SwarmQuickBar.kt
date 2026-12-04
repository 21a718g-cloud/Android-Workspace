package com.androidworkspace.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Quick-command horizontal toolbar above prompt input for Teamwork, Swarm,
 * Workflow, and Multi-Agent slash commands.
 */
@Composable
fun SwarmQuickBar(
    onCommandClick: (String) -> Unit,
    onOpenSwarmBoard: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SwarmChip(
            icon = Icons.Default.Groups,
            label = "Swarm Board",
            description = "Open Swarm Board",
            isPrimary = true,
            onClick = onOpenSwarmBoard
        )

        SwarmChip(
            icon = Icons.Default.Hub,
            label = "/teamwork",
            onClick = { onCommandClick("/teamwork ") }
        )

        SwarmChip(
            icon = Icons.Default.Bolt,
            label = "/teamwork (auto)",
            onClick = { onCommandClick("/teamwork [skip-interview] ") }
        )

        SwarmChip(
            icon = Icons.Default.Groups,
            label = "/swarm",
            onClick = { onCommandClick("/swarm ") }
        )

        SwarmChip(
            icon = Icons.Default.AccountTree,
            label = "/workflow",
            onClick = { onCommandClick("/workflow ") }
        )

        SwarmChip(
            icon = Icons.Default.Description,
            label = "/plan",
            onClick = { onCommandClick("/plan ") }
        )

        SwarmChip(
            icon = Icons.Default.Bolt,
            label = "/boost",
            onClick = { onCommandClick("/boost ") }
        )
    }
}

@Composable
private fun SwarmChip(
    icon: ImageVector,
    label: String,
    description: String = "$label command",
    isPrimary: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        AssistChip(
            onClick = onClick,
            label = {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.Medium
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
            },
            shape = RoundedCornerShape(8.dp),
            colors = AssistChipDefaults.assistChipColors(
                containerColor = if (isPrimary) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
                labelColor = if (isPrimary) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
                leadingIconContentColor = if (isPrimary) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.primary
            ),
            border = BorderStroke(
                0.5.dp,
                if (isPrimary) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            modifier = Modifier.semantics {
                contentDescription = description
            }
        )
    }
}
